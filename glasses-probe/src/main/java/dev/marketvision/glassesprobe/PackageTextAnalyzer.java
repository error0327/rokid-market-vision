package dev.marketvision.glassesprobe;

import android.content.Context;
import android.graphics.Rect;
import android.os.SystemClock;
import androidx.annotation.OptIn;
import androidx.camera.core.ExperimentalGetImage;
import androidx.camera.core.ImageProxy;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
import com.google.mlkit.vision.barcode.BarcodeScanner;
import com.google.mlkit.vision.barcode.BarcodeScannerOptions;
import com.google.mlkit.vision.barcode.BarcodeScanning;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.objects.DetectedObject;
import com.google.mlkit.vision.objects.ObjectDetection;
import com.google.mlkit.vision.objects.ObjectDetector;
import com.google.mlkit.vision.objects.defaults.ObjectDetectorOptions;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.function.Supplier;
import java.util.stream.Collectors;

final class PackageTextAnalyzer implements AutoCloseable {
    private static final long TEXT_INTERVAL_MS = 550;
    private record BarcodeRead(String code, PackageRegions.Box bounds) {}
    record Sample(List<HeldPackages.Grip> grips, List<HeldPackages.Candidate> candidates,
                  boolean handDetectionAvailable, boolean textSampled) {}

    private final com.google.mlkit.vision.text.TextRecognizer recognizer =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
    private final BarcodeScanner scanner = BarcodeScanning.getClient(new BarcodeScannerOptions.Builder()
        .setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A).build());
    private final ObjectDetector detector = createDetector();
    private final ExecutorService handWorker = Executors.newSingleThreadExecutor();
    private final Context context;
    // Only the hand worker creates, reads and closes the native hand detector.
    private HandGripDetector hands;
    private boolean handUnavailable;
    private boolean processing;
    private boolean closed;
    private long nextTextAt;

    PackageTextAnalyzer(Context context) { this.context = context.getApplicationContext(); }

    private static ObjectDetector createDetector() {
        try {
            return ObjectDetection.getClient(new ObjectDetectorOptions.Builder()
                .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
                .enableMultipleObjects().build());
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    void analyze(ImageProxy frame, Executor completion, Consumer<Sample> result) {
        if (closed || processing) {
            frame.close();
            return;
        }
        processing = true;
        handWorker.execute(() -> {
            List<HeldPackages.Grip> grips = null;
            if (!handUnavailable) {
                try {
                    if (hands == null) hands = new HandGripDetector(context);
                } catch (RuntimeException | LinkageError unavailable) {
                    handUnavailable = true;
                }
                if (hands != null) {
                    try {
                        grips = hands.read(frame);
                    } catch (RuntimeException | LinkageError badFrame) {
                        // Drop an unreadable sample without allowing a full-frame product scan.
                    }
                }
            }
            var observed = grips;
            boolean available = !handUnavailable;
            completion.execute(() -> {
                if (closed || observed == null || observed.isEmpty()) {
                    finish(frame, result, new Sample(List.of(), List.of(), available, false));
                } else {
                    readProducts(frame, observed, completion, result);
                }
            });
        });
    }

    @OptIn(markerClass = ExperimentalGetImage.class)
    private void readProducts(ImageProxy frame, List<HeldPackages.Grip> grips, Executor executor,
                              Consumer<Sample> result) {
        var image = frame.getImage();
        if (image == null) {
            finish(frame, result, new Sample(grips, List.of(), true, false));
            return;
        }
        int rotation = frame.getImageInfo().getRotationDegrees();
        boolean sideways = rotation == 90 || rotation == 270;
        int width = sideways ? frame.getHeight() : frame.getWidth();
        int height = sideways ? frame.getWidth() : frame.getHeight();
        InputImage input;
        try {
            input = InputImage.fromMediaImage(image, rotation);
        } catch (RuntimeException error) {
            finish(frame, result, new Sample(grips, List.of(), true, false));
            return;
        }
        long now = SystemClock.elapsedRealtime();
        boolean readText = now >= nextTextAt;
        if (readText) nextTextAt = now + TEXT_INTERVAL_MS;
        Task<Text> text = readText ? tryRead(() -> recognizer.process(input), null) : Tasks.forResult(null);
        var objects = detector == null ? Tasks.<List<DetectedObject>>forResult(List.of())
            : tryRead(() -> detector.process(input), List.of());
        var barcodes = tryRead(() -> scanner.process(input), List.<Barcode>of());
        Tasks.whenAllComplete(text, objects, barcodes).addOnCompleteListener(executor, ignored -> {
            if (closed) {
                finish(frame, result, null);
                return;
            }
            var boxes = objects.isSuccessful() ? proposals(objects.getResult(), width, height)
                : List.<PackageRegions.Proposal>of();
            var lines = text.isSuccessful() && text.getResult() != null ? readings(text.getResult(), width, height)
                : List.<PackageRegions.Line>of();
            var codes = barcodes.isSuccessful() ? barcodes.getResult().stream()
                .filter(item -> item.getRawValue() != null && item.getRawValue().matches("[0-9]{8,13}")
                    && item.getBoundingBox() != null)
                .map(item -> new BarcodeRead(item.getRawValue(), bounds(item.getBoundingBox(), width, height)))
                .collect(Collectors.toList()) : List.<BarcodeRead>of();
            finish(frame, result, new Sample(grips, candidates(lines, boxes, codes), true, readText));
        });
    }

    private static <T> Task<T> tryRead(Supplier<Task<T>> read, T fallback) {
        try {
            return read.get();
        } catch (RuntimeException | LinkageError unavailable) {
            return Tasks.forResult(fallback);
        }
    }

    private static List<HeldPackages.Candidate> candidates(List<PackageRegions.Line> lines,
            List<PackageRegions.Proposal> boxes, List<BarcodeRead> codes) {
        var candidates = new ArrayList<HeldPackages.Candidate>();
        var regions = PackageRegions.findCandidates(lines, boxes);
        for (var region : regions) {
            var inside = codes.stream().filter(item -> region.bounds().contains(item.bounds().center())).collect(Collectors.toList());
            var barcode = inside.size() == 1 ? inside.get(0) : null;
            candidates.add(new HeldPackages.Candidate(region, region.bounds().center(),
                barcode == null ? null : barcode.code(), barcode == null ? null : barcode.bounds().center()));
        }
        for (var code : codes) {
            if (regions.stream().anyMatch(region -> region.bounds().contains(code.bounds().center()))) continue;
            var labelArea = code.bounds().padded(.10, .13);
            // The barcode center is measured, while the padded area only lets us test proximity to the grip.
            var region = PackageRegions.region(labelArea, List.of(), null);
            candidates.add(new HeldPackages.Candidate(region, code.bounds().center(), code.code(), code.bounds().center()));
        }
        return candidates;
    }

    private static List<PackageRegions.Proposal> proposals(List<DetectedObject> objects, int width, int height) {
        return objects.stream().map(object -> new PackageRegions.Proposal(
            bounds(object.getBoundingBox(), width, height), object.getTrackingId())).collect(Collectors.toList());
    }

    private static List<PackageRegions.Line> readings(Text text, int width, int height) {
        var items = new ArrayList<PackageRegions.Line>();
        for (Text.TextBlock block : text.getTextBlocks()) {
            for (Text.Line line : block.getLines()) {
                Rect box = line.getBoundingBox();
                String value = line.getText().strip().replaceAll("\\s+", " ");
                if (box == null || value.length() > 96 || box.height() < height * .009
                        || value.codePoints().filter(Character::isLetter).count() < 3) continue;
                var rectangle = bounds(box, width, height);
                if (rectangle.area() > 0) items.add(new PackageRegions.Line(value, rectangle));
            }
        }
        return items;
    }

    private static PackageRegions.Box bounds(Rect box, int width, int height) {
        return new PackageRegions.Box(Math.max(0, box.left / (double) width), Math.max(0, box.top / (double) height),
            Math.min(1, box.right / (double) width), Math.min(1, box.bottom / (double) height));
    }

    private void finish(ImageProxy frame, Consumer<Sample> result, Sample sample) {
        frame.close();
        processing = false;
        if (closed) closeProductModels();
        else result.accept(sample);
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        handWorker.execute(() -> {
            if (hands != null) hands.close();
        });
        handWorker.shutdown();
        if (!processing) closeProductModels();
    }

    private void closeProductModels() {
        scanner.close();
        recognizer.close();
        if (detector != null) detector.close();
    }
}
