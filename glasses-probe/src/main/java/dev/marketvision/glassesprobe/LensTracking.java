package dev.marketvision.glassesprobe;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import android.widget.Button;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.function.BiFunction;

final class LensTracking {
    private static final String CALIBRATION = "optical_calibration_v1";
    private static final long CALIBRATION_READ_MS = 350;
    private static final long BARCODE_HOLD_MS = 800;
    private static final long NAME_HOLD_MS = 2_400;
    private static final long COMPARISON_HOLD_MS = 5_000;

    private final LensHudView overlay;
    private final Button action;
    private final TextView status;
    private final SharedPreferences preferences;
    private final Handler handler;
    private final BiFunction<String, String, String> label;
    private final Runnable updateControls;
    private final List<HudCalibration.Point> samples = new ArrayList<>(HudCalibration.TARGETS.size());
    private final Map<String, Track> tracks = new LinkedHashMap<>();
    private HudCalibration calibration;
    private HudCalibration.Geometry geometry;
    private BarcodeProbeAnalyzer.Observation candidate;
    private long candidateAt;
    private String calibrationCode;
    private boolean calibrating;
    private List<String> comparison = List.of();
    private long comparisonUntil;
    private record Track(String code, String name, HudCalibration.Point point, boolean barcode, long expires) {}
    private final Runnable expire = this::expireObservations;

    LensTracking(LensHudView overlay, Button action, TextView status,
                 SharedPreferences preferences, Handler handler, BiFunction<String, String, String> label,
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
            if (calibrating) beginCalibration();
            else status.setText(R.string.scene_looking);
        }
        if (calibrating) {
            BarcodeProbeAnalyzer.Observation observation = read.single();
            if (observation == null || observation.point() == null
                    || (calibrationCode != null && !calibrationCode.equals(observation.code()))) {
                if (read.distinctCodes() != 0 && candidate != null) {
                    candidate = null;
                    showGuide();
                }
            } else {
                candidate = observation;
                candidateAt = SystemClock.elapsedRealtime();
            }
        } else {
            long now = SystemClock.elapsedRealtime();
            tracks.entrySet().removeIf(item -> item.getValue().expires() <= now);
            for (BarcodeProbeAnalyzer.Observation observation : read.confirmed()) {
                track(observation.code(), null, observation.point(), true, now);
            }
            rememberComparison(now);
            updateTrackingStatus();
            redraw();
        }
        scheduleExpiry();
    }

    void observeNames(HudCalibration.Geometry measured, List<LensMarket.NamedProduct> products) {
        if (calibrating || geometry == null || !geometry.equals(measured) || products.isEmpty()) return;
        long now = SystemClock.elapsedRealtime();
        tracks.entrySet().removeIf(item -> item.getValue().expires() <= now);
        for (var product : products) {
            track(product.code(), product.name(), product.point(), false, now);
        }
        rememberComparison(now);
        updateTrackingStatus();
        redraw();
        scheduleExpiry();
    }

    private void track(String code, String name, HudCalibration.Point point, boolean barcode, long now) {
        String key = BarcodeProbeAnalyzer.identity(code);
        Track previous = tracks.get(key);
        if (!barcode && previous != null && previous.barcode()) return;
        if (point != null && calibration != null && calibration.geometry().equals(geometry)) {
            point = calibration.map(point);
        }
        if (point == null || !point.inViewport()) {
            if (barcode) tracks.remove(key);
            return;
        }
        if (previous == null && tracks.size() >= 2) return;
        String displayName = name != null || previous == null ? name : previous.name();
        String lookupCode = previous == null ? code : previous.code();
        var position = previous == null ? point : previous.point().follow(point);
        tracks.put(key, new Track(lookupCode, displayName, position, barcode,
            now + (barcode ? BARCODE_HOLD_MS : NAME_HOLD_MS)));
    }

    List<String> codes() {
        return tracks.values().stream().sorted(Comparator.comparingDouble(track -> track.point().x()))
            .map(Track::code).collect(java.util.stream.Collectors.toList());
    }

    List<String> actionCodes() {
        return SystemClock.elapsedRealtime() < comparisonUntil ? comparison : codes();
    }

    private void rememberComparison(long now) {
        List<String> visible = codes();
        if (visible.size() == 2) {
            comparison = visible;
            comparisonUntil = now + COMPARISON_HOLD_MS;
        } else if (!comparison.containsAll(visible)) {
            comparison = List.of();
            comparisonUntil = 0;
        }
    }

    void redraw() {
        updateControls.run();
        if (calibrating || geometry == null) return;
        var cards = new ArrayList<LensHudView.Tag>(tracks.size());
        tracks.values().forEach(track -> cards.add(new LensHudView.Tag(track.point(),
            label.apply(track.code(), track.name()))));
        overlay.showLabels(cards);
    }

    void handleAction() {
        if (geometry == null || !calibrating) return;
        if (candidate == null || SystemClock.elapsedRealtime() - candidateAt >= CALIBRATION_READ_MS) {
            status.setText(R.string.follow_hold_barcode);
            return;
        }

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
            updateTrackingStatus();
            updateControls.run();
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

    void beginCalibration() {
        calibrating = true;
        samples.clear();
        calibrationCode = null;
        clearObservation();
        action.setText(R.string.follow_set_point);
        action.setEnabled(true);
        showGuide();
        updateControls.run();
        action.requestFocus();
    }

    boolean isCalibrating() { return calibrating; }

    private void showGuide() {
        int step = samples.size();
        overlay.show(HudCalibration.TARGETS.get(step), null);
        status.setText(status.getContext().getString(R.string.follow_guide, step + 1, HudCalibration.TARGETS.size()));
    }

    private void clearObservation() {
        candidate = null;
        tracks.clear();
        comparison = List.of();
        comparisonUntil = 0;
        if (!calibrating) {
            overlay.show(null, null);
            if (geometry != null) updateTrackingStatus();
        }
    }

    private void updateTrackingStatus() {
        int message = tracks.isEmpty() ? R.string.scene_looking
            : tracks.size() == 1 ? R.string.scene_one : R.string.scene_two;
        if (!status.getText().equals(status.getContext().getString(message))) status.setText(message);
    }

    private void scheduleExpiry() {
        handler.removeCallbacks(expire);
        long next = candidate == null ? Long.MAX_VALUE : candidateAt + CALIBRATION_READ_MS;
        if (comparisonUntil > 0) next = Math.min(next, comparisonUntil);
        for (Track track : tracks.values()) next = Math.min(next, track.expires());
        if (next != Long.MAX_VALUE) handler.postDelayed(expire, Math.max(1, next - SystemClock.elapsedRealtime()));
    }

    private void expireObservations() {
        long now = SystemClock.elapsedRealtime();
        if (candidate != null && now >= candidateAt + CALIBRATION_READ_MS) {
            candidate = null;
        }
        boolean changed = tracks.entrySet().removeIf(item -> item.getValue().expires() <= now);
        if (comparisonUntil > 0 && now >= comparisonUntil) {
            comparisonUntil = 0;
            comparison = List.of();
            changed = true;
        }
        if (changed) {
            updateTrackingStatus();
            redraw();
        }
        scheduleExpiry();
    }
}
