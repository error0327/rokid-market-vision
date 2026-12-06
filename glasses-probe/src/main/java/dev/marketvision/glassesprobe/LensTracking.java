package dev.marketvision.glassesprobe;

import android.content.SharedPreferences;
import android.os.Handler;
import android.os.SystemClock;
import android.widget.Button;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.function.BiConsumer;
import java.util.function.Function;
import java.util.stream.Collectors;

final class LensTracking {
    private static final String CALIBRATION = "optical_calibration_v1";
    private static final long CALIBRATION_READ_MS = 350;
    private static final String CARD_DURATION = "product_card_seconds";

    private final LensHudView overlay;
    private final Button action;
    private final TextView status;
    private final SharedPreferences preferences;
    private final Handler handler;
    private final Function<ProductCards.Slot, LensHudView.Card> card;
    private final Runnable updateControls;
    private final BiConsumer<ProductCards.Slot, LensHudView.Card> onShown;
    private final List<HudCalibration.Point> samples = new ArrayList<>(HudCalibration.TARGETS.size());
    private final HeldPackages held = new HeldPackages();
    private final PackageTracks packages = new PackageTracks();
    private final ProductCards productCards = new ProductCards();
    private int displaySeconds;
    private HudCalibration.Geometry geometry;
    private BarcodeProbeAnalyzer.Observation candidate;
    private long candidateAt;
    private String calibrationCode;
    private boolean calibrating;
    private boolean handDetectionAvailable = true;
    private List<DrawnCard> scheduled = List.of();
    private record DrawnCard(ProductCards.Slot slot, LensHudView.Card card) {}
    private int grips;
    private final Runnable expire = this::expireObservations;

    LensTracking(LensHudView overlay, Button action, TextView status,
                 SharedPreferences preferences, Handler handler, Function<ProductCards.Slot, LensHudView.Card> card,
                 Runnable updateControls, BiConsumer<ProductCards.Slot, LensHudView.Card> onShown) {
        this.overlay = overlay;
        this.action = action;
        this.status = status;
        this.preferences = preferences;
        this.handler = handler;
        this.card = card;
        this.updateControls = updateControls;
        this.onShown = onShown;
        int saved = preferences.getInt(CARD_DURATION, ProductCards.DEFAULT_SECONDS);
        displaySeconds = ProductCards.DURATION_SECONDS.contains(saved) ? saved : ProductCards.DEFAULT_SECONDS;
    }

    int displaySeconds() { return displaySeconds; }

    void setDisplaySeconds(int seconds) {
        if (!ProductCards.DURATION_SECONDS.contains(seconds)) return;
        displaySeconds = seconds;
        preferences.edit().putInt(CARD_DURATION, seconds).apply();
    }

    void observeCalibration(HudCalibration.Geometry measured, BarcodeProbeAnalyzer.Read read) {
        if (!calibrating || !measured.valid()) return;
        updateGeometry(measured);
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
        scheduleExpiry();
    }

    List<PackageTracks.Query> observeScene(HudCalibration.Geometry measured, PackageTextAnalyzer.Sample sample) {
        if (calibrating || !measured.valid()) return List.of();
        updateGeometry(measured);
        long now = SystemClock.elapsedRealtime();
        handDetectionAvailable = sample.handDetectionAvailable();
        grips = sample.grips().size();
        var detections = held.observe(sample.grips(), sample.candidates(), now);
        boolean readable = detections.stream().anyMatch(item -> item.code() != null || !item.region().queries().isEmpty());
        packages.observe(detections.stream().map(HeldPackages.Detection::region).collect(Collectors.toList()),
            now, sample.textSampled() || grips == 0 || readable);
        for (var detection : detections) {
            packages.confirmHeldBarcode(detection.region().detectorId(), detection.code(), now);
        }
        productCards.expire(now);
        for (var track : packages.visible()) {
            if (track.seenAt(now)) productCards.show(track, now, displaySeconds * 1_000L);
        }
        redraw();
        scheduleExpiry();
        return visiblePackages().stream().map(PackageTracks.Track::query).collect(Collectors.toList());
    }

    void resolveScene(List<LensMarket.SceneCard> cards) {
        if (calibrating || geometry == null) return;
        long now = SystemClock.elapsedRealtime();
        productCards.expire(now);
        for (var result : cards) productCards.resolve(result);
        redraw();
        scheduleExpiry();
    }

    private void updateGeometry(HudCalibration.Geometry measured) {
        if (measured.equals(geometry)) return;
        geometry = measured;
        clearObservation();
        if (calibrating) beginCalibration();
    }

    List<String> codes() {
        var unique = new LinkedHashMap<String, String>();
        for (var track : visiblePackages()) {
            if (track.code() != null) unique.putIfAbsent(BarcodeProbeAnalyzer.identity(track.code()), track.code());
        }
        return List.copyOf(unique.values());
    }

    List<String> provisionalDetails() {
        var context = status.getContext();
        return visiblePackages().stream().map(track -> {
            var result = track.result();
            String text = String.join("\n", track.readings());
            String details = result != null && result.web() != null ? result.webDetails(context)
                : track.code() == null ? sceneMessage(track) : "";
            if (text.isBlank()) return details;
            return details.isBlank() ? text : text + "\n" + details;
        }).filter(text -> !text.isBlank()).collect(Collectors.toList());
    }

    boolean hasScene() { return !productCards.visible().isEmpty(); }

    void redraw() {
        updateControls.run();
        if (calibrating || geometry == null) return;
        var slots = productCards.visible();
        var cards = slots.stream().map(card).collect(Collectors.toList());
        updateTrackingStatus(cards.size());
        var draw = new ArrayList<DrawnCard>(slots.size());
        for (int i = 0; i < slots.size(); i++) draw.add(new DrawnCard(slots.get(i), cards.get(i)));
        if (!draw.equals(scheduled)) {
            scheduled = draw;
            overlay.showCards(cards, draw.isEmpty() ? null : () -> {
                for (var shown : draw) onShown.accept(shown.slot(), shown.card());
            });
        }
    }

    private List<PackageTracks.Track> visiblePackages() {
        return productCards.visible().stream().map(ProductCards.Slot::track).collect(Collectors.toList());
    }

    private String sceneMessage(PackageTracks.Track track) {
        var result = track.result();
        return result == null ? status.getContext().getString(R.string.scene_reading) : result.message(status.getContext());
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
            preferences.edit().putString(CALIBRATION, next.encode()).apply();
            calibrating = false;
            overlay.showGuide(null);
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
        overlay.showGuide(HudCalibration.TARGETS.get(step));
        status.setText(status.getContext().getString(R.string.follow_guide, step + 1, HudCalibration.TARGETS.size()));
    }

    private void clearObservation() {
        candidate = null;
        held.clear();
        packages.clear();
        productCards.clear();
        scheduled = List.of();
        grips = 0;
        handDetectionAvailable = true;
        if (!calibrating) {
            overlay.showGuide(null);
            if (geometry != null) updateTrackingStatus(0);
        }
    }

    private void updateTrackingStatus(int count) {
        int message = count == 2 ? R.string.scene_two
            : count == 1 ? R.string.scene_one
            : !handDetectionAvailable ? R.string.scene_hand_unavailable
            : grips > 0 ? R.string.scene_lift
            : R.string.scene_looking;
        if (!status.getText().equals(status.getContext().getString(message))) status.setText(message);
    }

    private void scheduleExpiry() {
        handler.removeCallbacks(expire);
        long next = candidate == null ? Long.MAX_VALUE : candidateAt + CALIBRATION_READ_MS;
        for (var slot : productCards.visible()) next = Math.min(next, slot.expiresAt());
        if (next != Long.MAX_VALUE) handler.postDelayed(expire, Math.max(1, next - SystemClock.elapsedRealtime()));
    }

    private void expireObservations() {
        long now = SystemClock.elapsedRealtime();
        if (candidate != null && now >= candidateAt + CALIBRATION_READ_MS) candidate = null;
        if (productCards.expire(now)) redraw();
        scheduleExpiry();
    }
}
