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
    interface ResultListener {
        void onResult(boolean success, String confirmedCode);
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
        try {
            scanner.process(InputImage.fromMediaImage(image, frame.getImageInfo().getRotationDegrees()))
                .addOnCompleteListener(completionExecutor, task -> {
                    releaseFrame(frame);
                    if (closed) return;

                    if (!task.isSuccessful()) {
                        listener.onResult(false, null);
                        return;
                    }
                    String code = uniqueCode(task.getResult());
                    String confirmed = code != null && code.equals(previousCode) ? code : null;
                    previousCode = code;
                    listener.onResult(true, confirmed);
                });
        } catch (RuntimeException error) {
            releaseFrame(frame);
            if (!closed) listener.onResult(false, null);
        }
    }

    private String uniqueCode(List<Barcode> detected) {
        String code = null;
        for (Barcode item : detected) {
            String candidate = item.getRawValue();
            if (candidate == null || candidate.isEmpty()) continue;
            if (code != null && !code.equals(candidate)) return null;
            code = candidate;
        }
        return code;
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
