package dev.marketvision.glassesprobe;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import android.widget.Button;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;

final class LensTracking {
    private static final String CALIBRATION = "optical_calibration_v1";
    private static final long OBSERVATION_LIFETIME_MS = 400;

    private final LensHudView overlay;
    private final Button action;
    private final TextView status;
    private final SharedPreferences preferences;
    private final Handler handler;
    private final List<HudCalibration.Point> samples = new ArrayList<>(HudCalibration.TARGETS.size());
    private HudCalibration calibration;
    private HudCalibration.Geometry geometry;
    private BarcodeProbeAnalyzer.Observation candidate;
    private long candidateAt;
    private String calibrationCode;
    private boolean calibrating;
    private String trackedCode;
    private HudCalibration.Point smoothed;
    private final Runnable expire = this::clearObservation;

    LensTracking(LensHudView overlay, Button action, TextView status,
                 SharedPreferences preferences, Handler handler) {
        this.overlay = overlay;
        this.action = action;
        this.status = status;
        this.preferences = preferences;
        this.handler = handler;
        calibration = HudCalibration.decode(preferences.getString(CALIBRATION, null));
    }

    void observe(HudCalibration.Geometry measured, BarcodeProbeAnalyzer.Observation observation) {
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
        if (observation == null || observation.point() == null) return;

        if (calibrating) {
            if (calibrationCode != null && !calibrationCode.equals(observation.code())) return;
            candidate = observation;
            candidateAt = SystemClock.elapsedRealtime();
            if (!action.isEnabled()) {
                action.setEnabled(true);
                action.requestFocus();
            }
        } else {
            HudCalibration.Point mapped = calibration.map(observation.point());
            if (!mapped.inViewport()) {
                clearObservation();
                status.setText(R.string.follow_outside);
                return;
            }
            boolean alreadyTracking = trackedCode != null;
            smoothed = observation.code().equals(trackedCode) && smoothed != null
                ? smoothed.follow(mapped) : mapped;
            trackedCode = observation.code();
            overlay.show(smoothed, trackedCode);
            if (!alreadyTracking) status.setText(R.string.follow_tracking);
        }

        handler.removeCallbacks(expire);
        handler.postDelayed(expire, OBSERVATION_LIFETIME_MS);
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
    }

    private void showGuide() {
        int step = samples.size();
        overlay.show(HudCalibration.TARGETS.get(step), null);
        status.setText(status.getContext().getString(R.string.follow_guide, step + 1, HudCalibration.TARGETS.size()));
    }

    private void clearObservation() {
        candidate = null;
        trackedCode = null;
        smoothed = null;
        if (calibrating) {
            action.setEnabled(false);
        } else {
            overlay.show(null, null);
            if (geometry != null) status.setText(R.string.scan_aim);
        }
    }
}
