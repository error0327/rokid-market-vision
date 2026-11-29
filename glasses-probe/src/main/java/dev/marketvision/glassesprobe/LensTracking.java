package dev.marketvision.glassesprobe;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import android.widget.Button;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.Function;

final class LensTracking {
    private static final String CALIBRATION = "optical_calibration_v1";
    private static final long OBSERVATION_LIFETIME_MS = 400;

    private final LensHudView overlay;
    private final Button action;
    private final TextView status;
    private final SharedPreferences preferences;
    private final Handler handler;
    private final Function<String, String> label;
    private final Runnable updateControls;
    private final List<HudCalibration.Point> samples = new ArrayList<>(HudCalibration.TARGETS.size());
    private final Map<String, Track> tracks = new LinkedHashMap<>();
    private HudCalibration calibration;
    private HudCalibration.Geometry geometry;
    private BarcodeProbeAnalyzer.Observation candidate;
    private long candidateAt;
    private String calibrationCode;
    private boolean calibrating;
    private record Track(HudCalibration.Point point, long expires) {}
    private final Runnable expire = this::expireObservations;

    LensTracking(LensHudView overlay, Button action, TextView status,
                 SharedPreferences preferences, Handler handler, Function<String, String> label,
                 Runnable updateControls) {
        this.overlay = overlay;
        this.action = action;
        this.status = status;
        this.preferences = preferences;
        this.handler = handler;
        this.label = label;
        this.updateControls = updateControls;
        calibration = HudCalibration.decode(preferences.getString(CALIBRATION, null));
    }

    void observe(HudCalibration.Geometry measured, BarcodeProbeAnalyzer.Read read) {
        if (!measured.valid()) return;
        if (!measured.equals(geometry)) {
            geometry = measured;
            clearObservation();
            if (calibration == null || !calibration.geometry().equals(measured)) {
                beginCalibration();
            } else {
                calibrating = false;
                overlay.show(null, null);
                action.setText(R.string.follow_calibrate);
                action.setEnabled(true);
                status.setText(R.string.scan_aim);
            }
        }
        if (calibrating) {
            BarcodeProbeAnalyzer.Observation observation = read.single();
            if (observation == null || observation.point() == null
                    || (calibrationCode != null && !calibrationCode.equals(observation.code()))) {
                candidate = null;
                action.setEnabled(false);
                return;
            }
            candidate = observation;
            candidateAt = SystemClock.elapsedRealtime();
            if (!action.isEnabled()) {
                action.setEnabled(true);
                action.requestFocus();
            }
        } else {
            long now = SystemClock.elapsedRealtime();
            boolean wasTracking = !tracks.isEmpty();
            tracks.entrySet().removeIf(item -> item.getValue().expires() <= now);
            for (BarcodeProbeAnalyzer.Observation observation : read.confirmed()) {
                String code = observation.code();
                HudCalibration.Point point = observation.point();
                HudCalibration.Point mapped = point == null ? null : calibration.map(point);
                if (mapped == null || !mapped.inViewport()) {
                    tracks.remove(code);
                    continue;
                }
                Track previous = tracks.get(code);
                if (previous == null && tracks.size() >= 2) continue;
                tracks.put(code, new Track(previous == null ? mapped : previous.point().follow(mapped),
                    now + OBSERVATION_LIFETIME_MS));
            }
            if (wasTracking != !tracks.isEmpty()) updateTrackingStatus();
            redraw();
        }
        scheduleExpiry();
    }

    List<String> codes() {
        return List.copyOf(tracks.keySet());
    }

    void redraw() {
        updateControls.run();
        if (calibrating || geometry == null) return;
        var cards = new ArrayList<LensHudView.Tag>(tracks.size());
        tracks.forEach((code, track) -> cards.add(new LensHudView.Tag(track.point(), label.apply(code))));
        overlay.showLabels(cards);
    }

    void handleAction() {
        if (geometry == null) return;
        if (!calibrating) {
            beginCalibration();
            return;
        }
        if (candidate == null || SystemClock.elapsedRealtime() - candidateAt >= OBSERVATION_LIFETIME_MS) return;

        HudCalibration.Point point = candidate.point();
        for (HudCalibration.Point sample : samples) {
            if (Math.hypot(sample.x() - point.x(), sample.y() - point.y()) < .035) {
                status.setText(R.string.follow_move);
                return;
            }
        }
        if (calibrationCode == null) calibrationCode = candidate.code();
        samples.add(point);
        clearObservation();
        if (samples.size() < HudCalibration.TARGETS.size()) {
            showGuide();
            return;
        }

        HudCalibration next = HudCalibration.fit(geometry, samples);
        if (next == null) {
            beginCalibration();
            status.setText(R.string.follow_retry_calibration);
        } else {
            calibration = next;
            preferences.edit().putString(CALIBRATION, next.encode()).apply();
            calibrating = false;
            overlay.show(null, null);
            action.setText(R.string.follow_calibrate);
            action.setEnabled(true);
            status.setText(R.string.scan_aim);
        }
    }

    void stop() {
        handler.removeCallbacks(expire);
        geometry = null;
        calibrating = false;
        samples.clear();
        calibrationCode = null;
        clearObservation();
    }

    private void beginCalibration() {
        calibrating = true;
        samples.clear();
        calibrationCode = null;
        clearObservation();
        action.setText(R.string.follow_set_point);
        showGuide();
        updateControls.run();
    }

    private void showGuide() {
        int step = samples.size();
        overlay.show(HudCalibration.TARGETS.get(step), null);
        status.setText(status.getContext().getString(R.string.follow_guide, step + 1, HudCalibration.TARGETS.size()));
    }

    private void clearObservation() {
        candidate = null;
        tracks.clear();
        if (calibrating) {
            action.setEnabled(false);
        } else {
            overlay.show(null, null);
            if (geometry != null) status.setText(R.string.scan_aim);
        }
    }

    private void updateTrackingStatus() {
        status.setText(tracks.isEmpty() ? R.string.scan_aim : R.string.follow_tracking);
    }

    private void scheduleExpiry() {
        handler.removeCallbacks(expire);
        long next = candidate == null ? Long.MAX_VALUE : candidateAt + OBSERVATION_LIFETIME_MS;
        for (Track track : tracks.values()) next = Math.min(next, track.expires());
        if (next != Long.MAX_VALUE) handler.postDelayed(expire, Math.max(1, next - SystemClock.elapsedRealtime()));
    }

    private void expireObservations() {
        long now = SystemClock.elapsedRealtime();
        if (candidate != null && now >= candidateAt + OBSERVATION_LIFETIME_MS) {
            candidate = null;
            action.setEnabled(false);
        }
        if (tracks.entrySet().removeIf(item -> item.getValue().expires() <= now)) {
            updateTrackingStatus();
            redraw();
        }
        scheduleExpiry();
    }
}
