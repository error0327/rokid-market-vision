package dev.marketvision.glassesprobe;

import androidx.annotation.OptIn;
import androidx.camera.core.ExperimentalGetImage;
import androidx.camera.core.ImageProxy;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.text.Text;
import com.google.mlkit.vision.text.TextRecognition;
import com.google.mlkit.vision.text.latin.TextRecognizerOptions;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.concurrent.Executor;
import java.util.function.Consumer;
import java.util.stream.Collectors;

final class PackageTextAnalyzer implements AutoCloseable {
    record Reading(String text, HudCalibration.Point center, long area) {}

    private final com.google.mlkit.vision.text.TextRecognizer recognizer =
        TextRecognition.getClient(TextRecognizerOptions.DEFAULT_OPTIONS);
    private boolean processing;
    private boolean closed;

    @OptIn(markerClass = ExperimentalGetImage.class)
    void analyze(ImageProxy frame, Executor executor, Consumer<List<Reading>> result) {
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
        try {
            recognizer.process(InputImage.fromMediaImage(image, rotation)).addOnCompleteListener(executor, task -> {
                release(frame);
                if (!closed && task.isSuccessful()) result.accept(readings(task.getResult(), width, height));
            });
        } catch (RuntimeException error) {
            release(frame);
        }
    }

    private static List<Reading> readings(Text text, int width, int height) {
        List<Reading> items = new ArrayList<>();
        for (Text.TextBlock block : text.getTextBlocks()) {
            add(items, block.getText(), block.getBoundingBox(), width, height);
            if (block.getLines().size() > 1) {
                for (Text.Line line : block.getLines()) {
                    add(items, line.getText(), line.getBoundingBox(), width, height);
                }
            }
        }
        return items.stream().sorted(Comparator.comparingLong(Reading::area).reversed()).limit(8)
            .collect(Collectors.toList());
    }

    private static void add(List<Reading> items, String value, android.graphics.Rect box, int width, int height) {
        String text = value.trim().replaceAll("\\s+", " ");
        if (box == null || text.length() < 7 || text.length() > 96 || !text.contains(" ")) return;
        var center = new HudCalibration.Point(box.exactCenterX() / width, box.exactCenterY() / height);
        if (center.inViewport()) items.add(new Reading(text, center, (long) box.width() * box.height()));
    }

    private void release(ImageProxy frame) {
        frame.close();
        processing = false;
        if (closed) recognizer.close();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (!processing) recognizer.close();
    }
}
