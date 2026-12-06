package dev.marketvision.glassesprobe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.regex.Pattern;
import java.util.stream.Collectors;

final class PackageTracks {
    private static final int LIMIT = 2;
    private static final long HOLD_MS = 2_400;
    private static final long CAMERA_STALL_MS = 8_000;
    private static final Pattern NAME_SEPARATOR = Pattern.compile("[^\\p{L}\\p{N}]+");
    private final List<Track> tracks = new ArrayList<>(LIMIT);
    private long nextId;

    record Query(long id, String title, List<String> candidates, String code, String name) {}

    static final class Track {
        private final long id;
        private final LinkedHashMap<String, String> readings = new LinkedHashMap<>();
        private final LinkedHashMap<String, String> candidates = new LinkedHashMap<>();
        private PackageRegions.Box bounds;
        private Integer detectorId;
        private String title = "";
        private String researchTitle = "";
        private String code;
        private String name;
        private boolean barcode;
        private LensMarket.SceneCard result;
        private long seen;
        private long barcodeSeen;
        private int missedSamples;
        private boolean presented;

        private Track(long id, PackageRegions.Region region, long now) {
            this.id = id;
            bounds = region.bounds();
            update(region, now);
        }

        long id() { return id; }
        PackageRegions.Box bounds() { return bounds; }
        String title() { return title; }
        String researchTitle() { return researchTitle; }
        List<String> readings() { return List.copyOf(readings.values()); }
        String code() { return code; }
        String name() { return name; }
        LensMarket.SceneCard result() { return result; }
        boolean seenAt(long now) { return seen == now || barcodeSeen == now; }
        boolean claimPresentation() {
            if (presented || (code == null && researchTitle.isBlank())) return false;
            presented = true;
            return true;
        }
        long expires() {
            // A slow OCR response is not evidence that the item left the camera view.
            return Math.max(seen, barcodeSeen) + (missedSamples >= 2 ? HOLD_MS : CAMERA_STALL_MS);
        }

        Query query() {
            return new Query(id, researchTitle, List.copyOf(candidates.values()), code, name);
        }

        void resolve(LensMarket.SceneCard reply) {
            if (code != null && reply.code() != null && !sameCode(code, reply.code())) return;
            if (code != null && reply.code() == null && reply.web() != null) return;
            if (reply.code() != null) {
                if (code == null) code = reply.code();
                if (reply.name() != null) name = reply.name();
            }
            result = reply;
        }

        private void update(PackageRegions.Region region, long now) {
            var next = region.bounds();
            if (region.detectorId() != null) {
                detectorId = region.detectorId();
                bounds = next;
            } else if (detectorId == null) {
                // A fragment carries less position information than the package area already seen.
                bounds = next.area() >= bounds.area() * .75 && next.overlap(bounds) >= .35
                    ? next : bounds.union(next);
            }
            if (title.isEmpty()) title = region.title();
            for (String line : region.readings()) {
                if (readings.size() == 16) break;
                readings.putIfAbsent(key(line), line);
            }
            for (String query : region.queries()) {
                if (!usableName(query)) continue;
                if (researchTitle.isEmpty()) researchTitle = query;
                if (candidates.size() == 16) break;
                candidates.putIfAbsent(key(query), query);
            }
            seen = now;
            missedSamples = 0;
        }
    }

    static boolean usableName(String value) {
        if (value == null || value.length() < 7 || value.length() > 96) return false;
        String words = NAME_SEPARATOR.matcher(value).replaceAll(" ").strip();
        return words.contains(" ") && words.replace(" ", "").length() >= 6
            && words.codePoints().filter(Character::isLetter).count() >= 3;
    }

    void observe(List<PackageRegions.Region> regions, long now, boolean readingComplete) {
        expire(now);
        var unmatched = new ArrayList<PackageRegions.Region>();
        for (var region : regions) {
            var exact = region.detectorId() == null ? null : tracks.stream()
                .filter(track -> region.detectorId().equals(track.detectorId)).findFirst().orElse(null);
            if (exact == null) unmatched.add(region);
            else exact.update(region, now);
        }

        unmatched.sort(Comparator.comparing(region -> region.detectorId() == null));
        var arrivals = new ArrayList<PackageRegions.Region>();
        for (var region : unmatched) {
            var best = tracks.stream().filter(track -> compatible(track, region, now))
                .max(Comparator.comparingDouble(track -> proximity(track.bounds, region.bounds())))
                .orElse(null);
            if (best == null) arrivals.add(region);
            else best.update(region, now);
        }

        for (var region : arrivals) {
            if (region.detectorId() != null) {
                if (!readingComplete && tracks.stream().anyMatch(track -> track.seen != now
                        && track.bounds.overlap(region.bounds()) > .55)) continue;
                tracks.removeIf(track -> track.seen != now && track.bounds.overlap(region.bounds()) > .55);
            }
            if (tracks.size() == LIMIT) {
                var unseen = tracks.stream().filter(track -> track.seen != now)
                    .min(Comparator.comparingLong(track -> track.seen)).orElse(null);
                if (unseen == null) continue;
                tracks.remove(unseen);
            }
            tracks.add(new Track(++nextId, region, now));
        }
        if (readingComplete) {
            for (var track : tracks) {
                if (track.seen != now && track.missedSamples < 2) track.missedSamples++;
            }
            expire(now);
        }
    }

    private static boolean compatible(Track track, PackageRegions.Region region, long now) {
        var old = track.bounds;
        var next = region.bounds();
        if (track.detectorId != null && region.detectorId() != null) return false;
        if (track.seen == now) {
            return region.detectorId() == null && old.contains(next.center())
                && (track.detectorId != null || (next.area() <= old.area() * .65 && old.overlap(next) >= .75));
        }
        if (old.overlap(next) >= .35) return true;
        if (track.detectorId != null || region.detectorId() != null) return false;
        double across = Math.min(old.right(), next.right()) - Math.max(old.left(), next.left());
        double down = Math.min(old.bottom(), next.bottom()) - Math.max(old.top(), next.top());
        return (across >= Math.min(old.width(), next.width()) * .6 && down >= -.05)
            || (down >= Math.min(old.height(), next.height()) * .65 && across >= -.04);
    }

    private static double proximity(PackageRegions.Box a, PackageRegions.Box b) {
        return a.overlap(b) - Math.hypot(a.center().x() - b.center().x(), a.center().y() - b.center().y());
    }

    void confirmBarcodes(List<BarcodeProbeAnalyzer.Observation> barcodes, long now, boolean newRead) {
        if (barcodes.isEmpty() || tracks.isEmpty()) return;
        var matches = new LinkedHashMap<Track, List<String>>();
        for (var barcode : barcodes) {
            if (barcode.point() == null) continue;
            tracks.stream().filter(item -> item.expires() > now && item.bounds.contains(barcode.point()))
                .min(Comparator.comparingDouble(item -> item.bounds.area()))
                .ifPresent(track -> matches.computeIfAbsent(track, ignored -> new ArrayList<>(2)).add(barcode.code()));
        }
        for (var entry : matches.entrySet()) {
            var track = entry.getKey();
            if (!newRead && track.code != null) continue;
            var codes = entry.getValue();
            if (codes.size() == 1) confirmBarcode(track, codes.get(0), now);
            else if (track.code != null && codes.stream().anyMatch(code -> sameCode(track.code, code))) {
                confirmBarcode(track, track.code, now);
            }
        }
    }

    void confirmHeldBarcode(Integer detectionId, String code, long now) {
        if (code == null) return;
        for (var track : tracks) {
            if (!detectionId.equals(track.detectorId)) continue;
            confirmBarcode(track, code, now);
            return;
        }
    }

    private void confirmBarcode(Track track, String code, long now) {
        if (track.code != null && !sameCode(track.code, code)) {
            if (track.barcode) {
                tracks.remove(track);
                track = new Track(++nextId, new PackageRegions.Region(track.bounds, "", List.of(),
                    track.detectorId, List.of()), now);
                tracks.add(track);
            }
            track.name = null;
            track.result = null;
        }
        // Keep the current lookup key for equivalent GTIN encodings.
        if (track.code == null || !sameCode(track.code, code)) track.code = code;
        track.barcode = true;
        track.barcodeSeen = now;
        track.missedSamples = 0;
    }

    static boolean sameCode(String first, String second) {
        return BarcodeProbeAnalyzer.identity(first).equals(BarcodeProbeAnalyzer.identity(second));
    }

    List<Track> visible() {
        return tracks.stream().sorted(Comparator.comparingDouble(track -> track.bounds.center().x()))
            .collect(Collectors.toList());
    }

    boolean expire(long now) { return tracks.removeIf(track -> track.expires() <= now); }

    void clear() { tracks.clear(); }

    private static String key(String text) { return text.toLowerCase(Locale.ROOT); }
}
