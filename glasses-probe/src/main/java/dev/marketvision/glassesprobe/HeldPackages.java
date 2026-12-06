package dev.marketvision.glassesprobe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Associates nearby package evidence with a grip before allowing it into the live view. */
final class HeldPackages {
    private static final long GAP_MS = 2_400;
    private static final long MOTION_WINDOW_MS = 1_650;

    record Grip(String side, HudCalibration.Point wrist, HudCalibration.Point palm,
                HudCalibration.Point thumb, List<HudCalibration.Point> fingertips) {
        double size() { return distance(wrist, palm); }
    }

    record Candidate(PackageRegions.Region region, HudCalibration.Point center, String code,
                     HudCalibration.Point barcodePoint) {
        PackageRegions.Box bounds() { return region.bounds(); }
        Integer objectId() { return region.detectorId(); }
    }

    record Detection(PackageRegions.Region region, String code) {}

    private record Pair(Grip grip, Candidate candidate, double score, HudCalibration.Point cameraOffset) {}
    private record Sample(Pair pair, long at, Pair baseline, long baselineAt, Integer id, String code) {}

    private List<Sample> samples = List.of();
    private static final HudCalibration.Point ORIGIN = new HudCalibration.Point(0, 0);
    private Map<Integer, HudCalibration.Point> background = Map.of();
    private HudCalibration.Point cameraOffset = ORIGIN;
    private int nextId;

    List<Detection> observe(List<Grip> grips, List<Candidate> candidates, long now) {
        HudCalibration.Point drift = backgroundDrift(grips, candidates);
        if (drift != null) cameraOffset = new HudCalibration.Point(cameraOffset.x() + drift.x(),
            cameraOffset.y() + drift.y());
        var possible = new ArrayList<Pair>();
        for (var grip : grips) {
            for (var candidate : candidates) {
                double score = gripScore(grip, candidate.bounds());
                if (score > 0) possible.add(new Pair(grip, candidate, score + sourceBonus(candidate), cameraOffset));
            }
        }
        // A grip can touch two projections. Prefer the known package when the evidence is comparable.
        possible.sort(Comparator.comparingDouble((Pair pair) -> pair.score()
            + (previous(pair, now, Set.of()) != null ? .15 : 0)).reversed());
        var usedHands = new HashSet<String>();
        var usedSamples = new HashSet<Sample>();
        var chosen = new ArrayList<Pair>();
        var updated = new ArrayList<Sample>();
        var detected = new ArrayList<Detection>();
        for (var pair : possible) {
            if (usedHands.contains(pair.grip().side()) || chosen.stream().anyMatch(other ->
                    other.candidate().bounds().overlap(pair.candidate().bounds()) > .55)) continue;

            Sample prior = previous(pair, now, usedSamples);
            Integer id = prior == null ? null : prior.id();
            Pair baseline = prior == null || now - prior.baselineAt() > MOTION_WINDOW_MS ? pair : prior.baseline();
            long baselineAt = baseline == pair ? now : prior.baselineAt();
            boolean firmGrip = directGrip(pair) && possible.stream().noneMatch(other -> other != pair
                && other.grip().side().equals(pair.grip().side()) && directGrip(other)
                && other.candidate().bounds().overlap(pair.candidate().bounds()) <= .55);
            boolean newlyHeld = id == null && (firmGrip || (prior != null
                && (movesWithGrip(prior.pair(), pair, false)
                    || (baseline != pair && movesWithGrip(baseline, pair, false)))));
            if (newlyHeld) id = ++nextId;

            var region = pair.candidate().region();
            String code = pair.candidate().code();
            String confirmed = prior == null ? null : prior.code();
            var preceding = prior == null ? null : prior.pair().candidate();
            boolean sameObject = preceding != null && preceding.objectId() != null
                && preceding.objectId().equals(pair.candidate().objectId());
            boolean insideHeldObject = code != null && sameObject && prior.id() != null
                && preceding.code() == null && hasInteriorBarcode(pair.candidate());
            boolean movingBarcode = code != null && prior != null
                && (barcodeMoved(prior.pair(), pair) || (baseline != pair && barcodeMoved(baseline, pair)));
            if (id != null && code != null && (firmGrip || insideHeldObject || movingBarcode)) {
                if (confirmed != null && !sameCode(confirmed, code)) id = ++nextId;
                confirmed = code;
            }
            if (prior != null) usedSamples.add(prior);
            usedHands.add(pair.grip().side());
            chosen.add(pair);
            updated.add(new Sample(pair, now, baseline, baselineAt, id, confirmed));
            if (id != null) {
                var evidence = newlyHeld && sameObject && region.queries().isEmpty() ? preceding.region() : region;
                detected.add(new Detection(new PackageRegions.Region(region.bounds(), evidence.title(),
                    evidence.queries(), id, evidence.readings()), sameCode(confirmed, code) ? confirmed : null));
            }
        }
        for (var prior : samples) {
            if (!usedSamples.contains(prior) && !usedHands.contains(prior.pair().grip().side())
                    && now - prior.at() < GAP_MS) updated.add(prior);
        }
        samples = updated;
        detected.sort(Comparator.comparingDouble(item -> item.region().bounds().center().x()));
        return detected;
    }

    void clear() {
        samples = List.of();
        background = Map.of();
        cameraOffset = ORIGIN;
    }

    private Sample previous(Pair pair, long now, Set<Sample> used) {
        Sample best = null;
        int bestStrength = 0;
        for (var sample : samples) {
            if (used.contains(sample) || now - sample.at() >= GAP_MS) continue;
            var old = sample.pair().candidate();
            var next = pair.candidate();
            String oldCode = sample.code() != null ? sample.code() : old.code();
            boolean sameBarcode = sameCode(oldCode, next.code());
            boolean sameObject = old.objectId() != null && old.objectId().equals(next.objectId());
            boolean sameHand = sample.pair().grip().side().equals(pair.grip().side());
            boolean sameText = !old.region().title().isBlank()
                && old.region().title().equalsIgnoreCase(next.region().title());
            boolean handoff = sample.id() != null && sameText && old.bounds().overlap(next.bounds()) >= .65;
            if (oldCode != null && next.code() != null && !sameBarcode && !(sameHand && sameObject)) continue;
            if (!sameHand && !sameBarcode && !sameObject && !handoff) continue;
            if (old.objectId() != null && next.objectId() != null && !sameObject && !sameBarcode) continue;
            double dx = pair.grip().palm().x() - sample.pair().grip().palm().x();
            double dy = pair.grip().palm().y() - sample.pair().grip().palm().y();
            double residual = Math.hypot(next.center().x() - old.center().x() - dx,
                next.center().y() - old.center().y() - dy);
            if (!sameObject && !sameBarcode && !handoff) {
                // Switching between OCR and barcode evidence is safe only while the regions overlap.
                if (!sameText && old.bounds().overlap(next.bounds()) < .4) continue;
                if ((!sameText && residual > .10) || (sample.id() == null && residual > .14)) continue;
                if (!sameText && !old.region().title().isBlank() && !next.region().title().isBlank()
                        && old.objectId() == null && next.objectId() == null
                        && old.bounds().overlap(next.bounds()) < .65) continue;
            }
            int strength = sameBarcode ? 4 : sameObject ? 3 : sameText ? 2 : 1;
            if (strength > bestStrength) {
                best = sample;
                bestStrength = strength;
            }
        }
        return best;
    }

    private HudCalibration.Point backgroundDrift(List<Grip> grips, List<Candidate> candidates) {
        var next = new HashMap<Integer, HudCalibration.Point>();
        var dx = new ArrayList<Double>();
        var dy = new ArrayList<Double>();
        for (var item : candidates) {
            Integer id = item.objectId();
            if (id == null || grips.stream().anyMatch(grip -> gripScore(grip, item.bounds()) > 0)) continue;
            next.put(id, item.center());
            var old = background.get(id);
            if (old != null) {
                dx.add(item.center().x() - old.x());
                dy.add(item.center().y() - old.y());
            }
        }
        background = next;
        if (dx.size() < 2) return null;
        dx.sort(Double::compare);
        dy.sort(Double::compare);
        return new HudCalibration.Point(dx.get(dx.size() / 2), dy.get(dy.size() / 2));
    }

    private static boolean barcodeMoved(Pair prior, Pair next) {
        return sameCode(prior.candidate().code(), next.candidate().code())
            && movesWithGrip(prior, next, true);
    }

    private static boolean movesWithGrip(Pair prior, Pair next, boolean barcode) {
        var before = prior.grip().palm();
        var after = next.grip().palm();
        var a = barcode ? prior.candidate().barcodePoint() : prior.candidate().center();
        var b = barcode ? next.candidate().barcodePoint() : next.candidate().center();
        double hx = after.x() - before.x(), hy = after.y() - before.y();
        double px = b.x() - a.x(), py = b.y() - a.y();
        double dx = next.cameraOffset().x() - prior.cameraOffset().x();
        double dy = next.cameraOffset().y() - prior.cameraOffset().y();
        double lift = Math.hypot(hx - dx, hy - dy);
        double itemMotion = Math.hypot(px - dx, py - dy);
        return lift >= (barcode ? .011 : .016) && itemMotion >= (barcode ? .009 : .012)
            && Math.hypot(px - hx, py - hy) <= Math.max(.013, lift * .55);
    }

    private static double gripScore(Grip grip, PackageRegions.Box box) {
        double scale = grip.size();
        if (scale < .04 || box.area() <= 0 || box.area() > .50) return 0;
        double reach = Math.min(.075, Math.max(.021, scale * .55));
        double thumb = gap(grip.thumb(), box);
        double finger = grip.fingertips().stream().mapToDouble(tip -> gap(tip, box)).min().orElse(1);
        if (thumb > reach || finger > reach) return 0;
        if (box.contains(grip.wrist()) && box.contains(grip.palm())
                && distance(grip.palm(), box.center()) < scale * .65) return 0;
        return 1 - (thumb + finger) / (reach * 3);
    }

    private static boolean directGrip(Pair pair) {
        var candidate = pair.candidate();
        if (!hasInteriorBarcode(candidate)
                && candidate.region().queries().stream().noneMatch(PackageTracks::usableName)) return false;
        var box = candidate.bounds();
        var thumb = pair.grip().thumb();
        double contact = Math.min(.025, pair.grip().size() * .22);
        if (gap(thumb, box) > contact || box.contains(pair.grip().wrist())) return false;
        return pair.grip().fingertips().stream().anyMatch(finger -> gap(finger, box) <= contact
            && (opposite(thumb.x(), finger.x(), box.center().x(), box.width())
                || opposite(thumb.y(), finger.y(), box.center().y(), box.height())));
    }

    private static boolean hasInteriorBarcode(Candidate candidate) {
        var box = candidate.bounds();
        var point = candidate.barcodePoint();
        return candidate.code() != null && point != null
            && Math.abs(point.x() - box.center().x()) < box.width() * .43
            && Math.abs(point.y() - box.center().y()) < box.height() * .43;
    }

    private static boolean opposite(double first, double second, double center, double extent) {
        return Math.min(first, second) <= center - .18 * extent
            && Math.max(first, second) >= center + .18 * extent;
    }

    private static double sourceBonus(Candidate candidate) {
        return candidate.objectId() != null ? .34 : candidate.code() != null ? .14 : 0;
    }

    private static double gap(HudCalibration.Point point, PackageRegions.Box box) {
        return Math.hypot(Math.max(0, Math.max(box.left() - point.x(), point.x() - box.right())),
            Math.max(0, Math.max(box.top() - point.y(), point.y() - box.bottom())));
    }

    static double distance(HudCalibration.Point a, HudCalibration.Point b) {
        return Math.hypot(a.x() - b.x(), a.y() - b.y());
    }

    static boolean sameCode(String a, String b) {
        return a != null && b != null && PackageTracks.sameCode(a, b);
    }
}
