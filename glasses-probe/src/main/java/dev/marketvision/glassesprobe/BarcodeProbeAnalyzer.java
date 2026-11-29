package dev.marketvision.glassesprobe;

import android.os.SystemClock;
import androidx.annotation.OptIn;
import androidx.camera.core.ExperimentalGetImage;
import androidx.camera.core.ImageProxy;
import com.google.mlkit.vision.barcode.BarcodeScanner;
import com.google.mlkit.vision.barcode.BarcodeScannerOptions;
import com.google.mlkit.vision.barcode.BarcodeScanning;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.common.InputImage;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;

final class BarcodeProbeAnalyzer implements AutoCloseable {
    record Observation(String code, HudCalibration.Point point) {}
    record Read(List<Observation> confirmed, int distinctCodes) {
        Observation single() {
            return distinctCodes == 1 && confirmed.size() == 1 ? confirmed.get(0) : null;
        }
    }

    interface ResultListener {
        void onResult(boolean success, Read read);
    }

    private final BarcodeScanner scanner = BarcodeScanning.getClient(
        new BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A)
            .build());
    private boolean closed;
    private boolean processing;
    private final Confirmation confirmation = new Confirmation();

    static final class Confirmation {
        private static final long WINDOW_MS = 450;
        private record Seen(String code, long at) {}
        private final Map<String, Seen> recent = new LinkedHashMap<>();

        Read observe(Map<String, Observation> observed, long now) {
            recent.values().removeIf(seen -> now - seen.at() >= WINDOW_MS);
            List<Observation> confirmed = new ArrayList<>(observed.size());
            observed.forEach((identity, reading) -> {
                Seen previous = recent.get(identity);
                String code = previous == null ? reading.code() : previous.code();
                recent.put(identity, new Seen(code, now));
                if (previous != null) confirmed.add(new Observation(code, reading.point()));
            });
            return new Read(confirmed, observed.size());
        }
    }

    @OptIn(markerClass = ExperimentalGetImage.class)
    void analyze(ImageProxy frame, Executor completionExecutor, ResultListener listener) {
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
            scanner.process(InputImage.fromMediaImage(image, rotation))
                .addOnCompleteListener(completionExecutor, task -> {
                    releaseFrame(frame);
                    if (closed) return;

                    if (!task.isSuccessful()) {
                        listener.onResult(false, null);
                        return;
                    }
                    Map<String, Observation> observed = observations(task.getResult(), width, height);
                    listener.onResult(true, confirmation.observe(observed, SystemClock.elapsedRealtime()));
                });
        } catch (RuntimeException error) {
            releaseFrame(frame);
            if (!closed) listener.onResult(false, null);
        }
    }

    private Map<String, Observation> observations(List<Barcode> detected, int width, int height) {
        Map<String, Observation> readings = new LinkedHashMap<>();
        for (Barcode item : detected) {
            String code = item.getRawValue();
            if (code == null || code.isEmpty()) continue;
            String identity = identity(code);
            var box = item.getBoundingBox();
            HudCalibration.Point point = box == null || readings.containsKey(identity) ? null
                : new HudCalibration.Point(box.exactCenterX() / width, box.exactCenterY() / height);
            readings.put(identity, new Observation(code, point));
        }
        return readings;
    }

    static String identity(String code) {
        return "0".repeat(Math.max(0, 14 - code.length())) + code;
    }

    private void releaseFrame(ImageProxy frame) {
        frame.close();
        processing = false;
        if (closed) scanner.close();
    }

    @Override
    public void close() {
        if (closed) return;
        closed = true;
        if (!processing) scanner.close();
    }
}
