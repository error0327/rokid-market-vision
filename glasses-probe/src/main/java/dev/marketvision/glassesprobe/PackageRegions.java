package dev.marketvision.glassesprobe;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.stream.Collectors;

final class PackageRegions {
    record Box(double left, double top, double right, double bottom) {
        double width() { return right - left; }
        double height() { return bottom - top; }
        double area() { return width() * height(); }

        HudCalibration.Point center() {
            return new HudCalibration.Point((left + right) / 2, (top + bottom) / 2);
        }

        boolean contains(HudCalibration.Point point) {
            return point.x() >= left && point.x() <= right && point.y() >= top && point.y() <= bottom;
        }

        Box union(Box other) {
            return new Box(Math.min(left, other.left), Math.min(top, other.top),
                Math.max(right, other.right), Math.max(bottom, other.bottom));
        }

        Box padded(double horizontal, double vertical) {
            return new Box(Math.max(.01, left - horizontal), Math.max(.01, top - vertical),
                Math.min(.99, right + horizontal), Math.min(.99, bottom + vertical));
        }

        double overlap(Box other) {
            double width = Math.max(0, Math.min(right, other.right) - Math.max(left, other.left));
            double height = Math.max(0, Math.min(bottom, other.bottom) - Math.max(top, other.top));
            return width * height / Math.min(area(), other.area());
        }
    }

    record Line(String text, Box bounds) {}
    record Proposal(Box bounds, Integer detectorId) {}
    record Region(Box bounds, String title, List<String> queries, Integer detectorId, List<String> readings) {}

    static List<Region> find(List<Line> lines, List<Proposal> proposals) {
        return findCandidates(lines, proposals).stream().limit(2)
            .sorted(Comparator.comparingDouble(region -> region.bounds().center().x()))
            .collect(Collectors.toList());
    }

    static List<Region> findCandidates(List<Line> lines, List<Proposal> proposals) {
        List<Line> remaining = new ArrayList<>(lines);
        List<Region> regions = new ArrayList<>();
        proposals.stream().filter(proposal -> {
            var box = proposal.bounds();
            return box.width() > .07 && box.height() > .07 && box.area() < .55;
        }).sorted(Comparator.comparingDouble(proposal -> proposal.bounds().area())).forEach(proposal -> {
                var box = proposal.bounds();
                if (regions.stream().anyMatch(region -> region.bounds().overlap(box) > .55)) return;
                List<Line> inside = remaining.stream().filter(line -> box.contains(line.bounds().center()))
                    .collect(Collectors.toList());
                regions.add(region(box, inside, proposal.detectorId()));
                remaining.removeAll(inside);
            });
        remaining.sort(Comparator.comparingDouble((Line line) -> line.bounds().area()).reversed());
        while (!remaining.isEmpty()) {
            Line seed = remaining.remove(0);
            List<Line> group = new ArrayList<>();
            group.add(seed);
            Box bounds = seed.bounds();
            for (var it = remaining.iterator(); it.hasNext();) {
                Line next = it.next();
                if (neighbors(seed.bounds(), next.bounds())) {
                    group.add(next);
                    bounds = bounds.union(next.bounds());
                    it.remove();
                }
            }
            Box labelArea = bounds.padded(.035, .06);
            if (regions.stream().noneMatch(region -> region.bounds().overlap(labelArea) > .65)) {
                regions.add(region(labelArea, group, null));
            }
        }
        return regions.stream()
            .sorted(Comparator.comparing((Region region) -> region.detectorId() == null)
                .thenComparing(region -> region.title().isBlank())
                .thenComparing(Comparator.comparingDouble((Region region) -> region.bounds().area()).reversed()))
            .collect(Collectors.toList());
    }

    private static boolean neighbors(Box first, Box second) {
        return Math.min(first.right(), second.right()) - Math.max(first.left(), second.left()) > -.012
            && Math.max(first.top(), second.top()) - Math.min(first.bottom(), second.bottom()) < .075
            && Math.abs(first.center().x() - second.center().x()) < .22;
    }

    static Region region(Box bounds, List<Line> evidence, Integer detectorId) {
        if (evidence.isEmpty()) return new Region(bounds, "", List.of(), detectorId, List.of());
        List<Line> main = evidence.stream().sorted(Comparator.comparingDouble((Line row) -> row.bounds().area())
            .reversed()).limit(3).collect(Collectors.toList());
        main.sort(Comparator.comparingDouble(row -> row.bounds().top()));
        String title = main.stream().map(Line::text).distinct().limit(2).collect(Collectors.joining(" "));
        LinkedHashSet<String> queries = new LinkedHashSet<>();
        if (title.length() <= 96) queries.add(title);
        main.forEach(line -> queries.add(line.text()));
        if (title.length() > 96) title = main.get(0).text();
        List<String> readings = evidence.stream().sorted(Comparator.comparingDouble(line -> line.bounds().top()))
            .map(Line::text).distinct().limit(16).collect(Collectors.toList());
        return new Region(bounds, title, List.copyOf(queries), detectorId, readings);
    }
}
