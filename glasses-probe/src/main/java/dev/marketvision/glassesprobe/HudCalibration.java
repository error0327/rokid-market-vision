package dev.marketvision.glassesprobe;

import java.util.List;

record HudCalibration(Geometry geometry, Point center, Point right, Point upper) {
    static final List<Point> TARGETS = List.of(
        new Point(.50, .42), new Point(.70, .42), new Point(.50, .24));

    record Point(double x, double y) {
        boolean inViewport() {
            return x >= 0 && x <= 1 && y >= 0 && y <= 1;
        }

        Point follow(Point next) {
            return new Point(x + .78 * (next.x - x), y + .78 * (next.y - y));
        }
    }

    record Geometry(int frameWidth, int frameHeight, int rotation, int viewportWidth, int viewportHeight) {
        boolean valid() {
            return frameWidth > 0 && frameHeight > 0 && viewportWidth > 0 && viewportHeight > 0
                && (rotation == 0 || rotation == 90 || rotation == 180 || rotation == 270);
        }
    }

    static HudCalibration fit(Geometry geometry, List<Point> observations) {
        if (!geometry.valid() || observations.size() != TARGETS.size()
            || observations.stream().anyMatch(p -> !p.inViewport())) {
            return null;
        }
        HudCalibration calibration = new HudCalibration(
            geometry, observations.get(0), observations.get(1), observations.get(2));
        return Math.abs(calibration.determinant()) < .001 ? null : calibration;
    }

    Point map(Point point) {
        double dx = point.x - center.x;
        double dy = point.y - center.y;
        double determinant = determinant();
        double horizontal = (dx * (upper.y - center.y) - dy * (upper.x - center.x)) / determinant;
        double vertical = ((right.x - center.x) * dy - (right.y - center.y) * dx) / determinant;
        Point target = TARGETS.get(0);
        return new Point(
            target.x + horizontal * (TARGETS.get(1).x - target.x),
            target.y + vertical * (TARGETS.get(2).y - target.y));
    }

    String encode() {
        return geometry.frameWidth + "," + geometry.frameHeight + "," + geometry.rotation
            + "," + geometry.viewportWidth + "," + geometry.viewportHeight
            + "," + center.x + "," + center.y + "," + right.x + "," + right.y
            + "," + upper.x + "," + upper.y;
    }

    static HudCalibration decode(String encoded) {
        if (encoded == null) return null;
        String[] fields = encoded.split(",", -1);
        if (fields.length != 11) return null;
        try {
            Geometry geometry = new Geometry(Integer.parseInt(fields[0]), Integer.parseInt(fields[1]),
                Integer.parseInt(fields[2]), Integer.parseInt(fields[3]), Integer.parseInt(fields[4]));
            return fit(geometry, List.of(
                new Point(Double.parseDouble(fields[5]), Double.parseDouble(fields[6])),
                new Point(Double.parseDouble(fields[7]), Double.parseDouble(fields[8])),
                new Point(Double.parseDouble(fields[9]), Double.parseDouble(fields[10]))));
        } catch (NumberFormatException error) {
            return null;
        }
    }

    private double determinant() {
        return (right.x - center.x) * (upper.y - center.y)
            - (right.y - center.y) * (upper.x - center.x);
    }
}
