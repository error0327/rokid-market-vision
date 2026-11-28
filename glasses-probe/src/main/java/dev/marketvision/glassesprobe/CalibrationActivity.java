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
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;

public final class CalibrationActivity extends ComponentActivity {
    private static final int GREEN = Color.rgb(130, 255, 168);
    private static final long START_TIMEOUT_MS = 10_000;
    private static final String DISPLAY_POSITION = "display_position";
    private static final int MAX_POSITION_STEPS = 4;
    private static final int DEFAULT_POSITION_STEPS = -2;
    private static final int STEP_PERCENT = 3;
    private static final int TRAVEL_PERCENT = MAX_POSITION_STEPS * STEP_PERCENT;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private ProcessCameraProvider provider;
    private ImageAnalysis analysis;
    private BarcodeProbeAnalyzer barcodeAnalyzer;
    private Button toggle;
    private Button scan;
    private TextView status;
    private TextView viewport;
    private View topSpace;
    private View bottomSpace;
    private LinearLayout actions;
    private LinearLayout followActions;
    private Button follow;
    private Button align;
    private CalibrationMarks marks;
    private LensTracking lensTracking;
    private LinearLayout adjustments;
    private Button settings;
    private Button up;
    private Button down;
    private Button center;
    private Button done;
    private int positionSteps;
    private int viewportWidth;
    private int viewportHeight;
    private boolean editingPosition;
    private final OnBackPressedCallback closeSettings = new OnBackPressedCallback(false) {
        @Override
        public void handleOnBackPressed() {
            setPositionEditing(false);
        }
    };
    private enum CameraMode { OFF, FRAMES, BARCODE, FOLLOW }

    private CameraMode mode = CameraMode.OFF;
    private CameraMode pendingMode = CameraMode.FRAMES;
    private String firstBarcode;
    private long firstReadDelay;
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
        positionSteps = clampPosition(getPreferences(MODE_PRIVATE).getInt(DISPLAY_POSITION, DEFAULT_POSITION_STEPS));
        getOnBackPressedDispatcher().addCallback(this, closeSettings);

        var permission = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            if (granted) startCamera(pendingMode);
            else status.setText(R.string.camera_denied);
        });

        LinearLayout screen = new LinearLayout(this);
        screen.setOrientation(LinearLayout.VERTICAL);
        screen.setBackgroundColor(Color.BLACK);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setGravity(Gravity.CENTER_HORIZONTAL);
        int inset = Math.round(8 * getResources().getDisplayMetrics().density);
        layout.setPadding(inset, inset, inset, inset);

        TextView title = text(18);
        title.setText(R.string.title);
        layout.addView(title);
        viewport = text(12);
        layout.addView(viewport);
        screen.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            if (right - left != viewportWidth || bottom - top != viewportHeight) {
                viewportWidth = right - left;
                viewportHeight = bottom - top;
                updatePositionLabel();
            }
        });

        marks = new CalibrationMarks();
        layout.addView(marks, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, 0, 1f));

        status = text(14);
        status.setMinLines(2);
        status.setText(R.string.camera_off);
        layout.addView(status);

        actions = controls(layout);
        Runnable requestPermission = () -> permission.launch(Manifest.permission.CAMERA);
        toggle = control(actions, R.string.camera_start, () -> toggleCamera(CameraMode.FRAMES, requestPermission));
        scan = control(actions, R.string.scan_start, () -> toggleCamera(CameraMode.BARCODE, requestPermission));
        settings = control(actions, R.string.settings, () -> setPositionEditing(true));

        followActions = controls(layout);
        follow = control(followActions, R.string.follow_start, () -> toggleCamera(CameraMode.FOLLOW, requestPermission));
        align = control(followActions, R.string.follow_calibrate, () -> lensTracking.handleAction());

        adjustments = controls(layout);
        up = control(adjustments, R.string.position_up, () -> changePosition(positionSteps - 1));
        center = control(adjustments, R.string.position_center, () -> changePosition(0));
        down = control(adjustments, R.string.position_down, () -> changePosition(positionSteps + 1));
        done = control(adjustments, R.string.position_done, () -> setPositionEditing(false));
        done.setFocusableInTouchMode(true);
        for (Button button : new Button[] {up, center, down, done}) {
            button.setOnKeyListener((view, key, event) -> handlePositionKey(key, event));
        }
        adjustments.setVisibility(View.GONE);

        topSpace = new View(this);
        bottomSpace = new View(this);
        screen.addView(topSpace, weightedHeight(TRAVEL_PERCENT));
        screen.addView(layout, weightedHeight(100 - 2 * TRAVEL_PERCENT));
        screen.addView(bottomSpace, weightedHeight(TRAVEL_PERCENT));
        FrameLayout root = new FrameLayout(this);
        root.addView(screen, new FrameLayout.LayoutParams(-1, -1));
        LensHudView overlay = new LensHudView(this);
        root.addView(overlay, new FrameLayout.LayoutParams(-1, -1));
        lensTracking = new LensTracking(overlay, align, status, getPreferences(MODE_PRIVATE), mainHandler);
        updatePosition();
        updateCameraControls();
        setContentView(root);
        toggle.requestFocus();
    }

    private boolean handlePositionKey(int key, KeyEvent event) {
        int step = switch (key) {
            case KeyEvent.KEYCODE_DPAD_LEFT, KeyEvent.KEYCODE_DPAD_UP -> -1;
            case KeyEvent.KEYCODE_DPAD_RIGHT, KeyEvent.KEYCODE_DPAD_DOWN -> 1;
            default -> 0;
        };
        boolean select = key == KeyEvent.KEYCODE_ENTER || key == KeyEvent.KEYCODE_DPAD_CENTER;
        if (step == 0 && !select) return false;
        if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
            if (select) setPositionEditing(false);
            else changePosition(positionSteps + step);
        }
        return true;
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

    private LinearLayout controls(LinearLayout parent) {
        LinearLayout row = new LinearLayout(this);
        row.setGravity(Gravity.CENTER);
        parent.addView(row, new LinearLayout.LayoutParams(
            LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
        return row;
    }

    private Button control(LinearLayout row, int label, Runnable action) {
        Button button = new Button(this);
        button.setTextColor(GREEN);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(view -> action.run());
        row.addView(button, new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        return button;
    }

    private LinearLayout.LayoutParams weightedHeight(int percent) {
        return new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, 0, percent);
    }

    private int clampPosition(int steps) {
        return Math.max(-MAX_POSITION_STEPS, Math.min(MAX_POSITION_STEPS, steps));
    }

    private void changePosition(int steps) {
        int next = clampPosition(steps);
        if (positionSteps == next) return;
        positionSteps = next;
        getPreferences(MODE_PRIVATE).edit().putInt(DISPLAY_POSITION, positionSteps).apply();
        updatePosition();
    }

    private void updatePosition() {
        int offset = positionSteps * STEP_PERCENT;
        topSpace.setLayoutParams(weightedHeight(TRAVEL_PERCENT + offset));
        bottomSpace.setLayoutParams(weightedHeight(TRAVEL_PERCENT - offset));
        up.setEnabled(positionSteps > -MAX_POSITION_STEPS);
        down.setEnabled(positionSteps < MAX_POSITION_STEPS);
        center.setEnabled(positionSteps != 0);
        updatePositionLabel();
    }

    private void updatePositionLabel() {
        if (editingPosition) {
            viewport.setText(getString(R.string.position_label, positionSteps * STEP_PERCENT));
        } else if (viewportWidth > 0 && viewportHeight > 0) {
            viewport.setText(getString(R.string.viewport, viewportWidth, viewportHeight));
        }
    }

    private void setPositionEditing(boolean editing) {
        editingPosition = editing;
        closeSettings.setEnabled(editing);
        updateCameraControls();
        updatePositionLabel();
        if (editing) done.requestFocus();
        else settings.requestFocus();
    }

    private void toggleCamera(CameraMode requested, Runnable requestPermission) {
        if (mode == requested) {
            stopCamera(R.string.camera_off);
        } else if (mode == CameraMode.OFF) {
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                startCamera(requested);
            } else {
                pendingMode = requested;
                requestPermission.run();
            }
        }
    }

    private void startCamera(CameraMode requested) {
        if (mode != CameraMode.OFF) return;
        mode = requested;
        int token = ++session;
        startedAt = SystemClock.elapsedRealtime();
        firstFrameDelay = -1;
        firstReadDelay = -1;
        firstBarcode = null;
        frames = 0;
        align.setEnabled(false);
        updateCameraControls();
        if (mode == CameraMode.FOLLOW) follow.requestFocus();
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
                if (mode == CameraMode.BARCODE || mode == CameraMode.FOLLOW) {
                    barcodeAnalyzer = new BarcodeProbeAnalyzer();
                }
                analysis.setAnalyzer(main, frame -> inspectFrame(token, frame, main));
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

    private void inspectFrame(int token, ImageProxy frame, Executor completionExecutor) {
        if (token != session) {
            frame.close();
            return;
        }
        frameWidth = frame.getWidth();
        frameHeight = frame.getHeight();
        if (firstFrameDelay < 0) {
            long now = SystemClock.elapsedRealtime();
            firstFrameDelay = now - startedAt;
            sampleStart = now;
            if (mode == CameraMode.BARCODE) status.setText(R.string.scan_aim);
            if (mode != CameraMode.FOLLOW) mainHandler.postDelayed(() -> reportRate(token), 1_000);
        }

        if (barcodeAnalyzer == null) {
            frames++;
            frame.close();
        } else {
            int width = frameWidth;
            int height = frameHeight;
            int rotation = frame.getImageInfo().getRotationDegrees();
            barcodeAnalyzer.analyze(frame, completionExecutor, (success, observation) -> {
                if (token != session) return;
                if (!success) {
                    stopCamera(R.string.scan_error);
                    return;
                }
                if (mode == CameraMode.FOLLOW) {
                    lensTracking.observe(new HudCalibration.Geometry(
                        width, height, rotation, viewportWidth, viewportHeight), observation);
                } else {
                    frames++;
                    if (observation != null && firstBarcode == null) {
                        firstBarcode = observation.code();
                        firstReadDelay = SystemClock.elapsedRealtime() - startedAt - firstFrameDelay;
                        status.setText(getString(R.string.scan_result, firstBarcode, firstReadDelay));
                    }
                }
            });
        }
    }

    private void reportRate(int token) {
        if (token != session) return;
        long now = SystemClock.elapsedRealtime();
        double fps = frames * 1_000.0 / (now - sampleStart);
        if (mode == CameraMode.BARCODE) {
            String result = firstBarcode == null ? getString(R.string.scan_aim)
                : getString(R.string.scan_result, firstBarcode, firstReadDelay);
            status.setText(getString(R.string.scan_running, result, frameWidth, frameHeight, fps));
        } else {
            status.setText(getString(R.string.camera_running, frameWidth, frameHeight, fps, firstFrameDelay));
        }
        sampleStart = now;
        frames = 0;
        mainHandler.postDelayed(() -> reportRate(token), 1_000);
    }

    private void updateCameraControls() {
        boolean following = mode == CameraMode.FOLLOW;
        actions.setVisibility(editingPosition || following ? View.GONE : View.VISIBLE);
        followActions.setVisibility(!editingPosition && (following || mode == CameraMode.OFF) ? View.VISIBLE : View.GONE);
        adjustments.setVisibility(editingPosition ? View.VISIBLE : View.GONE);
        marks.setVisibility(following ? View.INVISIBLE : View.VISIBLE);
        align.setVisibility(following ? View.VISIBLE : View.GONE);
        follow.setText(following ? R.string.follow_stop : R.string.follow_start);
        toggle.setEnabled(mode != CameraMode.BARCODE);
        toggle.setText(mode == CameraMode.FRAMES ? R.string.camera_stop : R.string.camera_start);
        scan.setEnabled(mode != CameraMode.FRAMES);
        scan.setText(mode == CameraMode.BARCODE ? R.string.scan_stop : R.string.scan_start);
    }

    private void stopCamera(int message) {
        ++session;
        mainHandler.removeCallbacksAndMessages(null);
        lensTracking.stop();
        mode = CameraMode.OFF;
        if (analysis != null) {
            analysis.clearAnalyzer();
            if (provider != null) provider.unbind(analysis);
            analysis = null;
        }
        if (barcodeAnalyzer != null) {
            barcodeAnalyzer.close();
            barcodeAnalyzer = null;
        }
        status.setText(message);
        updateCameraControls();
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
