package dev.marketvision.glassesprobe;

import android.graphics.Rect;
import androidx.annotation.OptIn;
import androidx.camera.core.ExperimentalGetImage;
import androidx.camera.core.ImageProxy;
import com.google.android.gms.tasks.Task;
import com.google.android.gms.tasks.Tasks;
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
import java.util.function.Consumer;
import java.util.stream.Collectors;

final class PackageTextAnalyzer implements AutoCloseable {
    private final com.google.mlkit.vision.text.TextRecognizer recognizer =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
    private final ObjectDetector detector = createDetector();
    private boolean processing;
    private boolean closed;

    private static ObjectDetector createDetector() {
        try {
            return ObjectDetection.getClient(new ObjectDetectorOptions.Builder()
                .setDetectorMode(ObjectDetectorOptions.STREAM_MODE)
                .enableMultipleObjects().build());
        } catch (RuntimeException | LinkageError unavailable) {
            return null;
        }
    }

    @OptIn(markerClass = ExperimentalGetImage.class)
    void analyze(ImageProxy frame, Executor executor, Consumer<List<PackageRegions.Region>> detected,
                 Consumer<List<PackageRegions.Region>> result) {
        var image = frame.getImage();
        if (closed || processing || image == null) {
            frame.close();
            return;
        }
        processing = true;
        int rotation = frame.getImageInfo().getRotationDegrees();
        boolean sideways = rotation == 90 || rotation == 270;
        int width = sideways ? frame.getHeight() : frame.getWidth();
        int height = sideways ? frame.getWidth() : frame.getHeight();
        Task<Text> text;
        InputImage input;
        try {
            input = InputImage.fromMediaImage(image, rotation);
            text = recognizer.process(input);
        } catch (RuntimeException error) {
            release(frame);
            return;
        }
        var objects = detect(input);
        objects.addOnSuccessListener(executor, found -> {
            if (!closed && !text.isComplete() && !found.isEmpty()) {
                detected.accept(PackageRegions.find(List.of(), boxes(found, width, height)));
            }
        });
        Tasks.whenAllComplete(text, objects).addOnCompleteListener(executor, ignored -> {
            release(frame);
            if (closed) return;
            List<PackageRegions.Box> boxes = objects.isSuccessful()
                ? boxes(objects.getResult(), width, height) : List.of();
            var lines = text.isSuccessful() ? readings(text.getResult(), width, height) : List.<PackageRegions.Line>of();
            result.accept(PackageRegions.find(lines, boxes));
        });
    }

    private static List<PackageRegions.Box> boxes(List<DetectedObject> objects, int width, int height) {
        return objects.stream().map(object -> bounds(object.getBoundingBox(), width, height))
            .collect(Collectors.toList());
    }

    private Task<List<DetectedObject>> detect(InputImage input) {
        if (detector != null) {
            try {
                return detector.process(input);
            } catch (RuntimeException | LinkageError unavailable) {
                // Some glasses firmware builds cannot load the dynamic detector.
            }
        }
        return Tasks.forResult(List.of());
    }

    private static List<PackageRegions.Line> readings(Text text, int width, int height) {
        List<PackageRegions.Line> items = new ArrayList<>();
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

    private void release(ImageProxy frame) {
        frame.close();
        processing = false;
        if (closed) closeModels();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (!processing) closeModels();
    }

    private void closeModels() {
        recognizer.close();
        if (detector != null) detector.close();
    }
}
