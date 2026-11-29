package dev.marketvision.glassesprobe;

import androidx.annotation.OptIn;
import androidx.camera.core.ExperimentalGetImage;
import androidx.camera.core.ImageProxy;
import com.google.mlkit.vision.barcode.BarcodeScanner;
import com.google.mlkit.vision.barcode.BarcodeScannerOptions;
import com.google.mlkit.vision.barcode.BarcodeScanning;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.common.InputImage;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.Executor;
import java.util.stream.Collectors;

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
    private Map<String, Observation> previous = Map.of();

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
                    List<Observation> confirmed = observed.entrySet().stream()
                        .filter(entry -> previous.containsKey(entry.getKey()))
                        .map(Map.Entry::getValue).collect(Collectors.toList());
                    previous = observed;
                    listener.onResult(true, new Read(confirmed, observed.size()));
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
            String identity = "00000000000000".substring(Math.min(14, code.length())) + code;
            var box = item.getBoundingBox();
            HudCalibration.Point point = box == null || readings.containsKey(identity) ? null
                : new HudCalibration.Point(box.exactCenterX() / width, box.exactCenterY() / height);
            Observation prior = previous.get(identity);
            readings.put(identity, new Observation(prior == null ? code : prior.code(), point));
        }
        return readings;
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
