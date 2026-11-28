package dev.marketvision.glassesprobe;

import androidx.annotation.OptIn;
import androidx.camera.core.ExperimentalGetImage;
import androidx.camera.core.ImageProxy;
import com.google.mlkit.vision.barcode.BarcodeScanner;
import com.google.mlkit.vision.barcode.BarcodeScannerOptions;
import com.google.mlkit.vision.barcode.BarcodeScanning;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.common.InputImage;
import java.util.List;
import java.util.concurrent.Executor;

final class BarcodeProbeAnalyzer implements AutoCloseable {
    record Observation(String code, HudCalibration.Point point) {}

    interface ResultListener {
        void onResult(boolean success, Observation confirmed);
    }

    private final BarcodeScanner scanner = BarcodeScanning.getClient(
        new BarcodeScannerOptions.Builder()
            .setBarcodeFormats(Barcode.FORMAT_EAN_13, Barcode.FORMAT_EAN_8, Barcode.FORMAT_UPC_A)
            .build());
    private boolean closed;
    private boolean processing;
    private String previousCode;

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
                    Observation observed = uniqueObservation(task.getResult(), width, height);
                    String code = observed == null ? null : observed.code();
                    Observation confirmed = code != null && code.equals(previousCode) ? observed : null;
                    previousCode = code;
                    listener.onResult(true, confirmed);
                });
        } catch (RuntimeException error) {
            releaseFrame(frame);
            if (!closed) listener.onResult(false, null);
        }
    }

    private Observation uniqueObservation(List<Barcode> detected, int width, int height) {
        String code = null;
        HudCalibration.Point point = null;
        boolean multiple = false;
        for (Barcode item : detected) {
            String candidate = item.getRawValue();
            if (candidate == null || candidate.isEmpty()) continue;
            if (code != null) {
                if (!code.equals(candidate)) return null;
                multiple = true;
            }
            code = candidate;
            var box = item.getBoundingBox();
            if (box != null) {
                point = new HudCalibration.Point(box.exactCenterX() / width, box.exactCenterY() / height);
            }
        }
        return code == null ? null : new Observation(code, multiple ? null : point);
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
