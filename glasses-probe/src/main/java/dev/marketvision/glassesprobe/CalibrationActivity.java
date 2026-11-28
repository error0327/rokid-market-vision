package dev.marketvision.glassesprobe;

import android.Manifest;
import android.content.pm.PackageManager;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.activity.ComponentActivity;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import java.util.concurrent.ExecutionException;

public final class CalibrationActivity extends ComponentActivity {
    private static final int GREEN = Color.rgb(130, 255, 168);
    private static final long START_TIMEOUT_MS = 10_000;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ProcessCameraProvider provider;
    private ImageAnalysis analysis;
    private Button toggle;
    private TextView status;
    private boolean running;
    private int session;
    private long startedAt;
    private long firstFrameDelay;
    private long sampleStart;
    private int frames;
    private int frameWidth;
    private int frameHeight;

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().getDecorView().setKeepScreenOn(true);

        var permission = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            if (granted) startCamera();
            else status.setText(R.string.camera_denied);
        });

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER_HORIZONTAL);
        layout.setBackgroundColor(Color.BLACK);
        int inset = Math.round(8 * getResources().getDisplayMetrics().density);
        layout.setPadding(inset, inset, inset, inset);

        TextView title = text(18);
        title.setText(R.string.title);
        layout.addView(title);
        TextView viewport = text(12);
        layout.addView(viewport);
        layout.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != oldRight - oldLeft || bottom - top != oldBottom - oldTop) {
                viewport.setText(getString(R.string.viewport, right - left, bottom - top));
            }
        });

        layout.addView(new CalibrationMarks(), new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        status = text(14);
        status.setMinLines(2);
        status.setText(R.string.camera_off);
        layout.addView(status);

        toggle = new Button(this);
        toggle.setTextColor(GREEN);
        toggle.setText(R.string.camera_start);
        toggle.setOnClickListener(view -> {
            if (running) {
                stopCamera(R.string.camera_off);
            } else if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                startCamera();
            } else {
                permission.launch(Manifest.permission.CAMERA);
            }
        });
        layout.addView(toggle);
        setContentView(layout);
        toggle.requestFocus();
    }

    @Override
    public void onWindowFocusChanged(boolean focused) {
        super.onWindowFocusChanged(focused);
        WindowInsetsController insets = getWindow().getInsetsController();
        if (focused && insets != null) {
            insets.setSystemBarsBehavior(WindowInsetsController.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            insets.hide(WindowInsets.Type.systemBars());
        }
    }

    @Override
    protected void onPause() {
        stopCamera(R.string.camera_off);
        super.onPause();
    }

    private TextView text(int sizeSp) {
        TextView view = new TextView(this);
        view.setTextColor(GREEN);
        view.setTextSize(sizeSp);
        view.setGravity(Gravity.CENTER);
        return view;
    }

    private void startCamera() {
        if (running) return;
        running = true;
        int token = ++session;
        startedAt = SystemClock.elapsedRealtime();
        firstFrameDelay = -1;
        frames = 0;
        toggle.setText(R.string.camera_stop);
        status.setText(R.string.camera_waiting);

        var main = ContextCompat.getMainExecutor(this);
        var pending = ProcessCameraProvider.getInstance(this);
        pending.addListener(() -> {
            if (token != session) return;
            try {
                provider = pending.get();
                analysis = new ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                    .build();
                analysis.setAnalyzer(main, frame -> inspectFrame(token, frame));
                provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, analysis);
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                stopCamera(R.string.camera_unavailable);
            } catch (ExecutionException | RuntimeException error) {
                stopCamera(R.string.camera_unavailable);
            }
        }, main);
        mainHandler.postDelayed(() -> {
            if (token == session && firstFrameDelay < 0) stopCamera(R.string.camera_timed_out);
        }, START_TIMEOUT_MS);
    }

    private void inspectFrame(int token, ImageProxy frame) {
        int width = frame.getWidth();
        int height = frame.getHeight();
        frame.close();
        if (token != session) return;

        frameWidth = width;
        frameHeight = height;
        if (firstFrameDelay < 0) {
            long now = SystemClock.elapsedRealtime();
            firstFrameDelay = now - startedAt;
            sampleStart = now;
            mainHandler.postDelayed(() -> reportRate(token), 1_000);
        } else {
            frames++;
        }
    }

    private void reportRate(int token) {
        if (token != session) return;
        long now = SystemClock.elapsedRealtime();
        double fps = frames * 1_000.0 / (now - sampleStart);
        status.setText(getString(R.string.camera_running, frameWidth, frameHeight, fps, firstFrameDelay));
        sampleStart = now;
        frames = 0;
        mainHandler.postDelayed(() -> reportRate(token), 1_000);
    }

    private void stopCamera(int message) {
        ++session;
        mainHandler.removeCallbacksAndMessages(null);
        running = false;
        if (analysis != null) {
            analysis.clearAnalyzer();
            if (provider != null) provider.unbind(analysis);
            analysis = null;
        }
        status.setText(message);
        toggle.setText(R.string.camera_start);
    }

    private final class CalibrationMarks extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);

        CalibrationMarks() {
            super(CalibrationActivity.this);
            paint.setColor(GREEN);
            paint.setStrokeWidth(2 * getResources().getDisplayMetrics().density);
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            float arm = Math.min(w, h) * .055f;
            cross(canvas, w * .5f, h * .5f, arm);
            float cornerArm = arm * .6f;
            cross(canvas, w * .18f, h * .22f, cornerArm);
            cross(canvas, w * .82f, h * .22f, cornerArm);
            cross(canvas, w * .18f, h * .78f, cornerArm);
            cross(canvas, w * .82f, h * .78f, cornerArm);
        }

        private void cross(Canvas canvas, float x, float y, float arm) {
            canvas.drawLine(x - arm, y, x + arm, y, paint);
            canvas.drawLine(x, y - arm, x, y + arm, paint);
        }
    }
}
