package dev.marketvision.glassesprobe;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import android.widget.Button;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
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
    private List<PositionedCard> regions = List.of();
    private HudCalibration calibration;
    private HudCalibration.Geometry geometry;
    private BarcodeProbeAnalyzer.Observation candidate;
    private long candidateAt;
    private String calibrationCode;
    private boolean calibrating;
    private List<String> comparison = List.of();
    private long comparisonUntil;
    private record Track(String code, String name, HudCalibration.Point point, boolean barcode, long expires) {}
    private record PositionedCard(LensMarket.SceneCard card, PackageRegions.Box box, long expires) {}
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
        updateGeometry(measured);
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
            redraw();
        }
        scheduleExpiry();
    }

    void observeScene(HudCalibration.Geometry measured, List<LensMarket.SceneCard> cards) {
        if (calibrating || !measured.valid()) return;
        updateGeometry(measured);
        long now = SystemClock.elapsedRealtime();
        tracks.entrySet().removeIf(item -> item.getValue().expires() <= now);
        List<PositionedCard> latest = new ArrayList<>(2);
        for (var card : cards) {
            var bounds = project(card.region().bounds());
            if (bounds == null) continue;
            latest.add(position(card, bounds, now));
            if (card.code() != null) {
                track(card.code(), card.name(), card.region().bounds().center(), false, now);
            }
        }
        for (var prior : regions) {
            if (latest.size() == 2) break;
            if (prior.expires() > now && latest.stream().noneMatch(current -> current.box().overlap(prior.box()) > .35)) {
                latest.add(prior);
            }
        }
        regions = latest;
        rememberComparison(now);
        redraw();
        scheduleExpiry();
    }

    void observeDetections(HudCalibration.Geometry measured, List<PackageRegions.Region> detections) {
        List<LensMarket.SceneCard> boxes = detections.stream()
            .map(box -> new LensMarket.SceneCard(box, null, null, R.string.scene_reading, null))
            .collect(java.util.stream.Collectors.toList());
        observeScene(measured, boxes);
    }

    private PositionedCard position(LensMarket.SceneCard card, PackageRegions.Box box, long now) {
        if (card.region().title().isBlank()) {
            for (var prior : regions) {
                if (prior.expires() > now && !prior.card().region().title().isBlank()
                        && box.overlap(prior.box()) > .55) {
                    return new PositionedCard(prior.card(), box, prior.expires());
                }
            }
        }
        return new PositionedCard(card, box, now + NAME_HOLD_MS);
    }

    private void updateGeometry(HudCalibration.Geometry measured) {
        if (measured.equals(geometry)) return;
        geometry = measured;
        clearObservation();
        if (calibrating) beginCalibration();
    }

    private PackageRegions.Box project(PackageRegions.Box box) {
        if (calibration == null || !calibration.geometry().equals(geometry)) return box;
        if (!calibration.map(box.center()).inViewport()) return null;
        var a = calibration.map(new HudCalibration.Point(box.left(), box.top()));
        var b = calibration.map(new HudCalibration.Point(box.right(), box.bottom()));
        var c = calibration.map(new HudCalibration.Point(box.left(), box.bottom()));
        var d = calibration.map(new HudCalibration.Point(box.right(), box.top()));
        var diagonal = new PackageRegions.Box(a.x(), a.y(), a.x(), a.y())
            .union(new PackageRegions.Box(b.x(), b.y(), b.x(), b.y()));
        var other = new PackageRegions.Box(c.x(), c.y(), c.x(), c.y())
            .union(new PackageRegions.Box(d.x(), d.y(), d.x(), d.y()));
        return diagonal.union(other).padded(0, 0);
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

    List<String> provisionalDetails() {
        var context = status.getContext();
        return regions.stream().filter(item -> matchingTrack(item) == null || item.card().web() != null)
            .sorted(Comparator.comparingDouble(item -> item.box().center().x()))
            .map(item -> item.card().web() == null ? item.card().label(context) : item.card().webDetails(context))
            .collect(java.util.stream.Collectors.toList());
    }

    boolean hasScene() { return !regions.isEmpty(); }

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
        var tags = new ArrayList<LensHudView.Tag>(2);
        var provisional = new ArrayList<LensHudView.Tag>(2);
        var rendered = new HashSet<String>();
        for (var item : regions) {
            var matched = matchingTrack(item);
            var context = status.getContext();
            if (matched == null) {
                provisional.add(new LensHudView.Tag(item.box().center(), item.card().label(context), item.box()));
            } else if (rendered.add(matched.code())) {
                String title = label.apply(matched.code(), matched.name());
                if (item.card().web() != null) title += "\n" + item.card().webLine(context);
                tags.add(new LensHudView.Tag(item.box().center(), title, item.box()));
            }
        }
        for (var track : tracks.values()) {
            if (tags.size() == 2) break;
            if (rendered.add(track.code())) {
                tags.add(new LensHudView.Tag(track.point(), label.apply(track.code(), track.name()), null));
            }
        }
        for (var tag : provisional) {
            if (tags.size() == 2) break;
            tags.add(tag);
        }
        tags.sort(Comparator.comparingDouble(tag -> tag.point().x()));
        updateTrackingStatus(tags.size());
        overlay.showLabels(tags);
    }

    private Track matchingTrack(PositionedCard item) {
        if (item.card().code() != null) {
            Track exact = tracks.get(BarcodeProbeAnalyzer.identity(item.card().code()));
            if (exact != null) return exact;
        }
        return tracks.values().stream().filter(track -> track.barcode() && item.box().contains(track.point()))
            .findFirst().orElse(null);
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
            redraw();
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
        regions = List.of();
        comparison = List.of();
        comparisonUntil = 0;
        if (!calibrating) {
            overlay.show(null, null);
            if (geometry != null) updateTrackingStatus(0);
        }
    }

    private void updateTrackingStatus(int count) {
        int message = count == 0 ? R.string.scene_looking : count == 1 ? R.string.scene_one : R.string.scene_two;
        if (!status.getText().equals(status.getContext().getString(message))) status.setText(message);
    }

    private void scheduleExpiry() {
        handler.removeCallbacks(expire);
        long next = candidate == null ? Long.MAX_VALUE : candidateAt + CALIBRATION_READ_MS;
        if (comparisonUntil > 0) next = Math.min(next, comparisonUntil);
        for (Track track : tracks.values()) next = Math.min(next, track.expires());
        for (PositionedCard card : regions) next = Math.min(next, card.expires());
        if (next != Long.MAX_VALUE) handler.postDelayed(expire, Math.max(1, next - SystemClock.elapsedRealtime()));
    }

    private void expireObservations() {
        long now = SystemClock.elapsedRealtime();
        if (candidate != null && now >= candidateAt + CALIBRATION_READ_MS) {
            candidate = null;
        }
        boolean changed = tracks.entrySet().removeIf(item -> item.getValue().expires() <= now);
        int previousSize = regions.size();
        regions = regions.stream().filter(item -> item.expires() > now).collect(java.util.stream.Collectors.toList());
        changed |= regions.size() != previousSize;
        if (comparisonUntil > 0 && now >= comparisonUntil) {
            comparisonUntil = 0;
            comparison = List.of();
            changed = true;
        }
        if (changed) {
            redraw();
        }
        scheduleExpiry();
    }
}
