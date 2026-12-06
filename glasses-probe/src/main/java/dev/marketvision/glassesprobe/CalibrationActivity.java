package dev.marketvision.glassesprobe;

import android.Manifest;
import android.app.AlertDialog;
import android.content.Context;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.drawable.InsetDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.Size;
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
import androidx.annotation.OptIn;
import androidx.camera.core.CameraSelector;
import androidx.camera.core.ExperimentalGetImage;
import androidx.camera.core.FocusMeteringAction;
import androidx.camera.core.ImageAnalysis;
import androidx.camera.core.ImageProxy;
import androidx.camera.core.SurfaceOrientedMeteringPointFactory;
import androidx.camera.core.resolutionselector.ResolutionSelector;
import androidx.camera.core.resolutionselector.ResolutionStrategy;
import androidx.camera.lifecycle.ProcessCameraProvider;
import androidx.core.content.ContextCompat;
import androidx.core.view.WindowCompat;
import androidx.activity.result.ActivityResultLauncher;
import com.google.mlkit.vision.barcode.BarcodeScanner;
import com.google.mlkit.vision.barcode.BarcodeScannerOptions;
import com.google.mlkit.vision.barcode.BarcodeScanning;
import com.google.mlkit.vision.barcode.ZoomSuggestionOptions;
import com.google.mlkit.vision.barcode.common.Barcode;
import com.google.mlkit.vision.common.InputImage;
import dev.marketvision.link.HotspotOffer;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executor;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class CalibrationActivity extends ComponentActivity {
    static final String SHOW_PAIRING = "dev.marketvision.glassesprobe.SHOW_PAIRING";
    private static final int GREEN = Color.rgb(130, 255, 168);
    private static final long START_TIMEOUT_MS = 10_000;
    private static final long HELD_SCAN_INTERVAL_MS = 160;
    private static final long PAIRING_PREVIEW_INTERVAL_MS = 90;
    private static final long QR_FALLBACK_INTERVAL_MS = 500;
    private static final String DISPLAY_POSITION = "display_position";
    private static final int MAX_POSITION_STEPS = 4;
    private static final int DEFAULT_POSITION_STEPS = -2;
    private static final int STEP_PERCENT = 3;
    private static final int TRAVEL_PERCENT = MAX_POSITION_STEPS * STEP_PERCENT;
    private static final String UI_PREFERENCES = "market_ui";
    private static final String UI_LANGUAGE = "language";
    private static final String WEB_SEARCH = "web_search";
    private static final List<String> LANGUAGES = List.of("", "en", "he", "ar", "ru");

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private final Handler cameraHandler = new Handler(Looper.getMainLooper());
    private final ExecutorService qrFallbackWorker = Executors.newSingleThreadExecutor();
    private final HudNavigation navigation = new HudNavigation();
    private final List<Button> hudButtons = new ArrayList<>();
    private ProcessCameraProvider provider;
    private ImageAnalysis analysis;
    private BarcodeProbeAnalyzer barcodeAnalyzer;
    private BarcodeScanner qrScanner;
    private PackageTextAnalyzer packageTextAnalyzer;
    private long nextHeldScanAt;
    private long nextPairingPreviewAt;
    private long nextQrFallbackAt;
    private boolean qrFallbackPending;
    private boolean autoScene = true;
    private boolean cameraPermissionPending;
    private Runnable requestCameraPermission;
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
    private Button details;
    private Button pairPhone;
    private Button pairWithCode;
    private Button language;
    private CalibrationMarks marks;
    private LensHudView lensOverlay;
    private LensTracking lensTracking;
    private WearableSession wearable;
    private LensMarket market;
    private LensVoice voice;
    private ActivityResultLauncher<String> voicePermission;
    private List<String> voiceCodes = List.of();
    private boolean pairing;
    private boolean scanningQr;
    private boolean usingPairCode;
    private HotspotOffer scannedOffer;
    private ActivityResultLauncher<String[]> wifiPermission;
    private LinearLayout adjustments;
    private LinearLayout webControls;
    private Button webSetting;
    private Button durationSetting;
    private Button settings;
    private Button alignmentSettings;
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
    private enum CameraMode { OFF, FRAMES, BARCODE, FOLLOW, PAIR_QR }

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
    protected void attachBaseContext(Context context) {
        String selected = context.getSharedPreferences(UI_PREFERENCES, MODE_PRIVATE).getString(UI_LANGUAGE, "");
        if (selected == null || selected.isEmpty()) {
            super.attachBaseContext(context);
        } else {
            var configuration = new Configuration(context.getResources().getConfiguration());
            configuration.setLocale(Locale.forLanguageTag(selected));
            super.attachBaseContext(context.createConfigurationContext(configuration));
        }
    }

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        WindowCompat.setDecorFitsSystemWindows(getWindow(), false);
        getWindow().getDecorView().setKeepScreenOn(true);
        positionSteps = clampPosition(getPreferences(MODE_PRIVATE).getInt(DISPLAY_POSITION, DEFAULT_POSITION_STEPS));
        getOnBackPressedDispatcher().addCallback(this, closeSettings);

        var permission = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            cameraPermissionPending = false;
            if (granted) startCamera(pendingMode);
            else {
                autoScene = false;
                if (pendingMode == CameraMode.PAIR_QR) cancelPairing();
                status.setText(R.string.camera_denied);
            }
        });
        requestCameraPermission = () -> {
            cameraPermissionPending = true;
            permission.launch(Manifest.permission.CAMERA);
        };
        voicePermission = registerForActivityResult(new ActivityResultContracts.RequestPermission(), granted -> {
            if (granted) voice.listen();
            else status.setText(R.string.voice_denied);
        });
        wifiPermission = registerForActivityResult(new ActivityResultContracts.RequestMultiplePermissions(), result -> {
            var offer = scannedOffer;
            scannedOffer = null;
            if (offer == null || !pairing) return;
            if (wifiAllowed()) joinPhoneHotspot(offer);
            else finishPairing(R.string.pair_hotspot_permission);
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
        toggle = control(actions, R.string.camera_start, () -> toggleCamera(CameraMode.FRAMES));
        toggle.setFocusableInTouchMode(true);
        scan = control(actions, R.string.scan_start, () -> toggleCamera(CameraMode.BARCODE));

        followActions = controls(layout);
        follow = control(followActions, R.string.scene_start, () -> {
            autoScene = mode != CameraMode.FOLLOW;
            toggleCamera(CameraMode.FOLLOW);
        });
        align = control(followActions, R.string.follow_calibrate, () -> lensTracking.handleAction());
        details = control(followActions, R.string.market_details, this::showMarketDetails);
        details.setOnLongClickListener(view -> {
            requestVoice(lensTracking.codes());
            return true;
        });
        settings = control(followActions, R.string.settings, () -> setPositionEditing(true));
        pairPhone = control(followActions, R.string.pair_phone, this::pairPhone);
        pairWithCode = control(followActions, R.string.pair_with_code, this::startCodePairing);
        language = control(followActions, R.string.language_setting, this::chooseLanguage);

        adjustments = controls(layout);
        up = control(adjustments, R.string.position_up, () -> changePosition(positionSteps - 1));
        center = control(adjustments, R.string.position_center, () -> changePosition(0));
        down = control(adjustments, R.string.position_down, () -> changePosition(positionSteps + 1));
        alignmentSettings = control(adjustments, R.string.follow_calibrate, () -> {
            setPositionEditing(false);
            if (mode == CameraMode.FOLLOW) lensTracking.beginCalibration();
        });
        done = control(adjustments, R.string.position_done, () -> setPositionEditing(false));
        done.setFocusableInTouchMode(true);
        adjustments.setVisibility(View.GONE);
        webControls = controls(layout);
        webSetting = control(webControls, R.string.scene_enable_web, this::toggleWebSearch);
        durationSetting = control(webControls, R.string.scene_card_duration_title, this::chooseDisplayDuration);
        webControls.setVisibility(View.GONE);

        topSpace = new View(this);
        bottomSpace = new View(this);
        screen.addView(topSpace, weightedHeight(TRAVEL_PERCENT));
        screen.addView(layout, weightedHeight(100 - 2 * TRAVEL_PERCENT));
        screen.addView(bottomSpace, weightedHeight(TRAVEL_PERCENT));
        FrameLayout root = new HudFrame();
        root.addView(screen, new FrameLayout.LayoutParams(-1, -1));
        lensOverlay = new LensHudView(this);
        root.addView(lensOverlay, new FrameLayout.LayoutParams(-1, -1));
        wearable = new WearableSession(getPreferences(MODE_PRIVATE), mainHandler);
        voice = new LensVoice(this, mainHandler, this::handleVoiceCommand, status::setText);
        market = new LensMarket(this, wearable, () -> lensTracking.redraw());
        updateWebSetting();
        lensTracking = new LensTracking(lensOverlay, align, status, getPreferences(MODE_PRIVATE), mainHandler,
            market::card, this::updateMarketControls, wearable::recordActivity);
        updateDurationSetting();
        updatePosition();
        updateCameraControls();
        setContentView(root);
        toggle.requestFocus();
        handleSetupIntent(getIntent());
    }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        handleSetupIntent(intent);
    }

    @Override
    protected void onResume() {
        super.onResume();
        wearable.setActivityVisible(true);
        if (scanningQr && !cameraPermissionPending && mode == CameraMode.OFF) toggleCamera(CameraMode.PAIR_QR);
        if (!pairing && wearable.usesHotspot() && wifiAllowed()) {
            wearable.restoreHotspot(this, ready -> {
                if (ready) market.reset();
                else if (!pairing) status.setText(R.string.pair_hotspot_reopen);
            });
        }
        resumeShopping();
    }

    private void resumeShopping() {
        if (autoScene && !pairing && !cameraPermissionPending && mode == CameraMode.OFF) {
            toggleCamera(CameraMode.FOLLOW);
        }
    }

    private void handleSetupIntent(Intent intent) {
        if (!intent.getBooleanExtra(SHOW_PAIRING, false)) return;
        intent.removeExtra(SHOW_PAIRING);
        if (!wearable.isPaired() && !pairing) {
            if (mode != CameraMode.OFF) stopCamera(R.string.camera_off);
            if (editingPosition) setPositionEditing(false);
            pairPhone();
        } else if (mode == CameraMode.OFF && !pairing) {
            status.setText(R.string.pair_success);
        }
    }

    private boolean navigateHud(KeyEvent event) {
        int step = direction(event);
        if (step == 0) return false;
        if (startsStep(event, step)) {
            int current = hudButtons.indexOf(getCurrentFocus());
            if (current < 0) current = step > 0 ? -1 : hudButtons.size();
            for (int index = current + step; index >= 0 && index < hudButtons.size(); index += step) {
                Button button = hudButtons.get(index);
                if (button.isEnabled() && button.isShown() && button.requestFocus()) break;
            }
        }
        return true;
    }

    private int direction(KeyEvent event) {
        // RV101 reports a new temple contact before emitting its direction keys.
        if (event.getKeyCode() == KeyEvent.KEYCODE_NOTIFICATION && event.getScanCode() == 204
                && event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            navigation.reset();
        }
        return HudNavigation.direction(event.getKeyCode());
    }

    private boolean startsStep(KeyEvent event, int step) {
        return event.getAction() == KeyEvent.ACTION_DOWN
            && navigation.step(step, event.getRepeatCount(), event.getEventTime());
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
        wearable.setActivityVisible(false);
        navigation.reset();
        voice.pause();
        if (usingPairCode) cancelPairing();
        if (mode != CameraMode.OFF) stopCamera(R.string.camera_off);
        super.onPause();
    }

    @Override
    protected void onDestroy() {
        wearable.close();
        voice.close();
        qrFallbackWorker.shutdownNow();
        super.onDestroy();
    }

    private void pairPhone() {
        if (pairing) {
            cancelPairing();
            return;
        }
        if (wearable.isPaired()) {
            showHudDialog(new AlertDialog.Builder(this)
                .setMessage(R.string.pair_manage_message)
                .setNeutralButton(R.string.pair_scan_qr, (dialog, button) -> startQrPairing())
                .setPositiveButton(R.string.pair_disconnect, (dialog, button) -> {
                    pairPhone.setEnabled(false);
                    wearable.disconnect(success -> {
                        pairPhone.setEnabled(true);
                        if (success) market.reset();
                        status.setText(success ? R.string.pair_disconnected : R.string.market_unavailable);
                        updateCameraControls();
                    });
                })
                .setNegativeButton(android.R.string.cancel, null), AlertDialog.BUTTON_NEGATIVE);
            return;
        }
        startQrPairing();
    }

    private void startQrPairing() {
        if (mode != CameraMode.OFF) stopCamera(R.string.camera_off);
        pairing = true;
        scanningQr = true;
        updateCameraControls();
        pairPhone.requestFocus();
        toggleCamera(CameraMode.PAIR_QR);
    }

    private void startCodePairing() {
        if (mode != CameraMode.OFF) stopCamera(R.string.camera_off);
        scanningQr = false;
        usingPairCode = true;
        pairing = true;
        updateCameraControls();
        pairPhone.requestFocus();
        status.setText(R.string.pair_starting);
        wearable.start(new WearableSession.PairListener() {
            @Override
            public void code(String pairingCode) {
                status.setText(getString(R.string.pair_waiting, pairingCode));
            }

            @Override
            public void finished(int message) {
                finishPairing(message);
            }
        });
    }

    private void acceptPairingQr(HotspotOffer offer) {
        scanningQr = false;
        stopCamera(R.string.pair_hotspot_joining);
        if (wifiAllowed()) {
            joinPhoneHotspot(offer);
        } else {
            scannedOffer = offer;
            wifiPermission.launch(Build.VERSION.SDK_INT >= 33
                ? new String[]{Manifest.permission.NEARBY_WIFI_DEVICES}
                : new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION});
        }
    }

    private boolean wifiAllowed() {
        String permission = Build.VERSION.SDK_INT >= 33 ? Manifest.permission.NEARBY_WIFI_DEVICES
            : Manifest.permission.ACCESS_FINE_LOCATION;
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void joinPhoneHotspot(HotspotOffer offer) {
        status.setText(R.string.pair_hotspot_joining);
        wearable.startHotspot(this, offer, this::finishPairing);
    }

    private void finishPairing(int message) {
        pairing = false;
        scanningQr = false;
        usingPairCode = false;
        market.reset();
        updateCameraControls();
        status.setText(message);
        if (message == R.string.pair_success) resumeShopping();
    }

    private void cancelPairing() {
        pairing = false;
        scanningQr = false;
        usingPairCode = false;
        scannedOffer = null;
        wearable.cancel();
        if (mode == CameraMode.PAIR_QR) stopCamera(R.string.camera_off);
        else status.setText(R.string.camera_off);
        updateCameraControls();
    }

    private void chooseLanguage() {
        var settings = getSharedPreferences(UI_PREFERENCES, MODE_PRIVATE);
        int selected = LANGUAGES.indexOf(settings.getString(UI_LANGUAGE, ""));
        CharSequence[] choices = {getString(R.string.language_system), "English", "עברית", "العربية", "Русский"};
        showHudDialog(new AlertDialog.Builder(this)
            .setTitle(R.string.language_setting)
            .setSingleChoiceItems(choices, selected, (dialog, index) -> {
                dialog.dismiss();
                if (index != selected) {
                    settings.edit().putString(UI_LANGUAGE, LANGUAGES.get(index)).apply();
                    recreate();
                }
            }).setNegativeButton(android.R.string.cancel, null), 0);
    }

    private void showMarketDetails() {
        showMarketDetails(lensTracking.codes(), false);
    }

    private void chooseDisplayDuration() {
        var options = ProductCards.DURATION_SECONDS;
        int selected = options.indexOf(lensTracking.displaySeconds());
        CharSequence[] choices = options.stream().map(seconds -> getString(R.string.scene_card_seconds, seconds))
            .toArray(CharSequence[]::new);
        showHudDialog(new AlertDialog.Builder(this)
            .setTitle(R.string.scene_card_duration_title)
            .setSingleChoiceItems(choices, selected, (dialog, index) -> {
                lensTracking.setDisplaySeconds(options.get(index));
                updateDurationSetting();
                dialog.dismiss();
            }).setNegativeButton(android.R.string.cancel, null), 0);
    }

    private void updateDurationSetting() {
        durationSetting.setText(getString(R.string.scene_card_duration, lensTracking.displaySeconds()));
    }

    private void showMarketDetails(List<String> codes, boolean spoken) {
        String provisional = String.join("\n\n", lensTracking.provisionalDetails());
        if (codes.isEmpty() && provisional.isBlank()) return;
        var dialog = showHudDialog(new AlertDialog.Builder(this)
            .setTitle(codes.size() > 1 ? R.string.market_compare : R.string.market_details)
            .setMessage(codes.isEmpty() ? provisional : getString(R.string.market_loading_details))
            .setPositiveButton(R.string.position_done, null)
            .setNeutralButton(R.string.voice_action, (ignored, button) -> requestVoice(codes)),
            AlertDialog.BUTTON_POSITIVE);
        if (codes.isEmpty()) return;
        market.details(codes, result -> {
            if (!dialog.isShowing()) return;
            dialog.setMessage(provisional.isBlank() ? result : result + "\n\n" + provisional);
            if (spoken) voice.speak(result.substring(0, Math.min(result.length(), 360)));
        });
    }

    private AlertDialog showHudDialog(AlertDialog.Builder builder, int preferredButton) {
        AlertDialog dialog = builder.create();
        dialog.show();
        for (int which : new int[] {AlertDialog.BUTTON_NEGATIVE, AlertDialog.BUTTON_NEUTRAL, AlertDialog.BUTTON_POSITIVE}) {
            Button button = dialog.getButton(which);
            if (button != null) styleHudButton(button);
        }
        var list = dialog.getListView();
        if (list != null) {
            list.setSelector(R.drawable.hud_list_cursor);
            list.setDrawSelectorOnTop(true);
            list.requestFocus();
            if (list.getCheckedItemPosition() >= 0) list.setSelection(list.getCheckedItemPosition());
        } else {
            Button button = dialog.getButton(preferredButton);
            if (button != null) {
                button.setFocusableInTouchMode(true);
                button.requestFocus();
            }
        }
        dialog.setOnKeyListener((ignored, key, event) -> {
            int step = direction(event);
            if (step == 0) return false;
            if (!startsStep(event, step)) return true;
            boolean vertical = list != null && (list.hasFocus() || step < 0);
            int normalized = vertical
                ? (step > 0 ? KeyEvent.KEYCODE_DPAD_DOWN : KeyEvent.KEYCODE_DPAD_UP)
                : (step > 0 ? KeyEvent.KEYCODE_DPAD_RIGHT : KeyEvent.KEYCODE_DPAD_LEFT);
            KeyEvent moved = new KeyEvent(event.getDownTime(), event.getEventTime(),
                KeyEvent.ACTION_DOWN, normalized, 0, event.getMetaState());
            var window = dialog.getWindow();
            if (window != null && !window.superDispatchKeyEvent(moved)) dialog.onKeyDown(normalized, moved);
            return true;
        });
        return dialog;
    }

    private void requestVoice(List<String> codes) {
        voiceCodes = codes;
        if (checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) {
            voice.listen();
        } else {
            voicePermission.launch(Manifest.permission.RECORD_AUDIO);
        }
    }

    private void handleVoiceCommand(LensVoice.Command command) {
        var live = lensTracking.codes();
        var codes = live.isEmpty() ? voiceCodes : live;
        switch (command) {
            case COMPARE -> showMarketDetails(codes, true);
            case CHEAPEST -> {
                if (codes.isEmpty()) {
                    status.setText(R.string.voice_no_result);
                } else {
                    market.cheapest(codes.get(0), result -> {
                        if (!isFinishing() && hasWindowFocus()) {
                            status.setText(result);
                            voice.speak(result);
                        }
                    });
                }
            }
            case REPEAT -> voice.repeat();
            case STOP -> stopCamera(R.string.camera_off);
        }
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
        styleHudButton(button);
        button.setText(label);
        button.setAllCaps(false);
        button.setOnClickListener(view -> action.run());
        row.addView(button, new LinearLayout.LayoutParams(
            0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        hudButtons.add(button);
        return button;
    }

    private void styleHudButton(Button button) {
        int gap = Math.round(3 * getResources().getDisplayMetrics().density);
        button.setBackgroundTintList(null);
        button.setBackground(new InsetDrawable(ContextCompat.getDrawable(this, R.drawable.hud_button), gap));
        button.setTextColor(getColorStateList(R.color.hud_button_text));
        button.setDefaultFocusHighlightEnabled(false);
    }

    private final class HudFrame extends FrameLayout {
        HudFrame() {
            super(CalibrationActivity.this);
        }

        @Override
        public boolean dispatchKeyEvent(KeyEvent event) {
            return navigateHud(event) || super.dispatchKeyEvent(event);
        }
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
        lensOverlay.setVerticalOffset(offset / 100f);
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

    private void toggleWebSearch() {
        var settings = getSharedPreferences(UI_PREFERENCES, MODE_PRIVATE);
        if (settings.getBoolean(WEB_SEARCH, false)) {
            settings.edit().putBoolean(WEB_SEARCH, false).apply();
            updateWebSetting();
            return;
        }
        showHudDialog(new AlertDialog.Builder(this)
            .setTitle(R.string.scene_enable_web)
            .setMessage(R.string.scene_web_notice)
            .setPositiveButton(R.string.scene_enable_web, (dialog, button) -> {
                settings.edit().putBoolean(WEB_SEARCH, true).apply();
                updateWebSetting();
            })
            .setNegativeButton(android.R.string.cancel, null), AlertDialog.BUTTON_NEGATIVE);
    }

    private void updateWebSetting() {
        boolean enabled = getSharedPreferences(UI_PREFERENCES, MODE_PRIVATE).getBoolean(WEB_SEARCH, false);
        webSetting.setText(enabled ? R.string.scene_disable_web : R.string.scene_enable_web);
        market.setWebEnabled(enabled);
    }

    private void toggleCamera(CameraMode requested) {
        if (mode == requested) {
            stopCamera(R.string.camera_off);
        } else if (mode == CameraMode.OFF && !cameraPermissionPending) {
            if (checkSelfPermission(Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
                startCamera(requested);
            } else {
                pendingMode = requested;
                requestCameraPermission.run();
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
        nextHeldScanAt = 0;
        nextPairingPreviewAt = 0;
        nextQrFallbackAt = 0;
        qrFallbackPending = false;
        updateCameraControls();
        if (mode == CameraMode.FOLLOW) follow.requestFocus();
        status.setText(R.string.camera_waiting);

        var main = ContextCompat.getMainExecutor(this);
        var pending = ProcessCameraProvider.getInstance(this);
        pending.addListener(() -> {
            if (token != session) return;
            try {
                provider = pending.get();
                var builder = new ImageAnalysis.Builder()
                    .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST);
                if (mode == CameraMode.BARCODE || mode == CameraMode.FOLLOW || mode == CameraMode.PAIR_QR) {
                    builder.setResolutionSelector(new ResolutionSelector.Builder()
                        .setResolutionStrategy(new ResolutionStrategy(new Size(1440, 1080),
                            ResolutionStrategy.FALLBACK_RULE_CLOSEST_LOWER_THEN_HIGHER))
                        .build());
                    if (mode != CameraMode.PAIR_QR) barcodeAnalyzer = new BarcodeProbeAnalyzer();
                }
                if (mode == CameraMode.FOLLOW) packageTextAnalyzer = new PackageTextAnalyzer(this);
                analysis = builder.build();
                analysis.setAnalyzer(main, frame -> inspectFrame(token, frame, main));
                var camera = provider.bindToLifecycle(this, CameraSelector.DEFAULT_BACK_CAMERA, analysis);
                if (mode == CameraMode.PAIR_QR) {
                    var options = new BarcodeScannerOptions.Builder().setBarcodeFormats(Barcode.FORMAT_QR_CODE)
                        .enableAllPotentialBarcodes();
                    var zoom = camera.getCameraInfo().getZoomState().getValue();
                    if (zoom != null && zoom.getMaxZoomRatio() > 1f) {
                        options.setZoomSuggestionOptions(new ZoomSuggestionOptions.Builder(ratio -> {
                            if (token != session || mode != CameraMode.PAIR_QR) return false;
                            camera.getCameraControl().setZoomRatio(ratio);
                            return true;
                        }).setMaxSupportedZoomRatio(Math.min(zoom.getMaxZoomRatio(), 2f)).build());
                    }
                    qrScanner = BarcodeScanning.getClient(options.build());
                    var center = new SurfaceOrientedMeteringPointFactory(1f, 1f).createPoint(.5f, .5f);
                    var focus = new FocusMeteringAction.Builder(center, FocusMeteringAction.FLAG_AF).build();
                    if (camera.getCameraInfo().isFocusMeteringSupported(focus)) {
                        camera.getCameraControl().startFocusAndMetering(focus);
                    }
                }
            } catch (InterruptedException error) {
                Thread.currentThread().interrupt();
                cameraFailed(R.string.camera_unavailable);
            } catch (ExecutionException | RuntimeException error) {
                cameraFailed(R.string.camera_unavailable);
            }
        }, main);
        cameraHandler.postDelayed(() -> {
            if (token == session && firstFrameDelay < 0) cameraFailed(R.string.camera_timed_out);
        }, START_TIMEOUT_MS);
    }

    private void inspectFrame(int token, ImageProxy frame, Executor completionExecutor) {
        if (token != session) {
            frame.close();
            return;
        }
        frameWidth = frame.getWidth();
        frameHeight = frame.getHeight();
        long now = SystemClock.elapsedRealtime();
        if (firstFrameDelay < 0) {
            firstFrameDelay = now - startedAt;
            sampleStart = now;
            if (mode == CameraMode.BARCODE) status.setText(R.string.scan_aim);
            if (mode == CameraMode.FOLLOW) status.setText(R.string.scene_looking);
            if (mode == CameraMode.PAIR_QR) {
                status.setText(R.string.pair_qr_aim);
                cameraHandler.postDelayed(() -> {
                    if (token == session && mode == CameraMode.PAIR_QR) status.setText(R.string.pair_qr_move);
                }, 7_000);
            }
            else if (mode != CameraMode.FOLLOW) cameraHandler.postDelayed(() -> reportRate(token), 1_000);
        }

        if (mode == CameraMode.PAIR_QR) {
            if (now >= nextPairingPreviewAt) {
                nextPairingPreviewAt = now + PAIRING_PREVIEW_INTERVAL_MS;
                marks.showCameraFrame(frame);
            }
            inspectPairingQr(token, frame, completionExecutor);
            return;
        }

        if (mode == CameraMode.FOLLOW && !lensTracking.isCalibrating()) {
            if (editingPosition || viewportWidth <= 0 || viewportHeight <= 0 || now < nextHeldScanAt) {
                frame.close();
                return;
            }
            nextHeldScanAt = now + HELD_SCAN_INTERVAL_MS;
            var geometry = new HudCalibration.Geometry(frameWidth, frameHeight,
                frame.getImageInfo().getRotationDegrees(), viewportWidth, viewportHeight);
            packageTextAnalyzer.analyze(frame, completionExecutor, sample -> {
                if (token != session || editingPosition || lensTracking.isCalibrating()) return;
                var queries = lensTracking.observeScene(geometry, sample);
                market.identify(queries, cards -> {
                    if (token == session) lensTracking.resolveScene(cards);
                });
            });
            return;
        }
        if (barcodeAnalyzer == null) {
            frames++;
            frame.close();
        } else {
            int width = frameWidth;
            int height = frameHeight;
            int rotation = frame.getImageInfo().getRotationDegrees();
            barcodeAnalyzer.analyze(frame, completionExecutor, (success, read) -> {
                if (token != session) return;
                if (!success) {
                    stopCamera(R.string.scan_error);
                    return;
                }
                if (mode == CameraMode.FOLLOW) {
                    lensTracking.observeCalibration(new HudCalibration.Geometry(
                        width, height, rotation, viewportWidth, viewportHeight), read);
                } else {
                    frames++;
                    BarcodeProbeAnalyzer.Observation observation = read.single();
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
        cameraHandler.postDelayed(() -> reportRate(token), 1_000);
    }

    @OptIn(markerClass = ExperimentalGetImage.class)
    private void inspectPairingQr(int token, ImageProxy frame, Executor executor) {
        var image = frame.getImage();
        if (image == null || qrScanner == null) {
            frame.close();
            return;
        }
        try {
            qrScanner.process(InputImage.fromMediaImage(image, frame.getImageInfo().getRotationDegrees()))
                .addOnCompleteListener(executor, task -> {
                    HotspotOffer offer = null;
                    try {
                        if (token != session) return;
                        if (task.isSuccessful()) {
                            for (Barcode value : task.getResult()) {
                                offer = HotspotOffer.parse(value.getRawValue());
                                if (offer != null) break;
                            }
                        }
                        if (offer == null) queueQrFallback(token, frame);
                    } finally {
                        frame.close();
                    }
                    if (offer != null) acceptPairingQr(offer);
                });
        } catch (RuntimeException error) {
            try {
                queueQrFallback(token, frame);
            } finally {
                frame.close();
            }
        }
    }

    private void queueQrFallback(int token, ImageProxy frame) {
        long now = SystemClock.elapsedRealtime();
        if (token != session || qrFallbackPending || now < nextQrFallbackAt) return;
        var luma = frame.getPlanes()[0];
        int width = frame.getWidth();
        int height = frame.getHeight();
        byte[] pixels = PairingCameraFrame.copyLuma(luma.getBuffer(), luma.getRowStride(), luma.getPixelStride(),
            width, height);
        qrFallbackPending = true;
        nextQrFallbackAt = now + QR_FALLBACK_INTERVAL_MS;
        qrFallbackWorker.execute(() -> {
            var offer = PairingQrDecoder.decode(pixels, width, height);
            mainHandler.post(() -> {
                if (token != session) return;
                qrFallbackPending = false;
                if (offer != null) acceptPairingQr(offer);
            });
        });
    }

    private void cameraFailed(int message) {
        if (mode == CameraMode.PAIR_QR) {
            cancelPairing();
            status.setText(message);
        } else stopCamera(message);
    }

    private void updateCameraControls() {
        boolean following = mode == CameraMode.FOLLOW;
        actions.setVisibility(editingPosition || following || pairing ? View.GONE : View.VISIBLE);
        followActions.setVisibility(!editingPosition && (following || pairing || mode == CameraMode.OFF)
            ? View.VISIBLE : View.GONE);
        adjustments.setVisibility(editingPosition ? View.VISIBLE : View.GONE);
        webControls.setVisibility(editingPosition ? View.VISIBLE : View.GONE);
        marks.setVisibility((following && !editingPosition) || (pairing && !scanningQr)
            ? View.INVISIBLE : View.VISIBLE);
        marks.invalidate();
        lensOverlay.setVisibility(following && !editingPosition ? View.VISIBLE : View.INVISIBLE);
        boolean aligning = following && lensTracking.isCalibrating();
        align.setVisibility(aligning ? View.VISIBLE : View.GONE);
        alignmentSettings.setVisibility(following ? View.VISIBLE : View.GONE);
        viewport.setVisibility((!following || editingPosition) && !pairing ? View.VISIBLE : View.GONE);
        settings.setVisibility(!pairing && !aligning ? View.VISIBLE : View.GONE);
        follow.setVisibility(pairing ? View.GONE : View.VISIBLE);
        follow.setText(following ? R.string.scene_pause : R.string.scene_start);
        language.setVisibility(mode == CameraMode.OFF && !pairing ? View.VISIBLE : View.GONE);
        toggle.setEnabled(mode != CameraMode.BARCODE);
        toggle.setText(mode == CameraMode.FRAMES ? R.string.camera_stop : R.string.camera_start);
        scan.setEnabled(mode != CameraMode.FRAMES);
        scan.setText(mode == CameraMode.BARCODE ? R.string.scan_stop : R.string.scan_start);
        updateMarketControls();
    }

    private void updateMarketControls() {
        boolean available = mode == CameraMode.FOLLOW && (wearable.isPaired() || lensTracking.hasScene());
        int pairVisibility = pairing || mode == CameraMode.OFF
            || (mode == CameraMode.FOLLOW && !lensTracking.isCalibrating() && !wearable.isPaired())
            ? View.VISIBLE : View.GONE;
        if (pairPhone.getVisibility() != pairVisibility) pairPhone.setVisibility(pairVisibility);
        pairWithCode.setVisibility(scanningQr && !wearable.isPaired() ? View.VISIBLE : View.GONE);
        if (pairVisibility == View.VISIBLE) {
            int pairLabel = pairing ? R.string.pair_cancel
                : wearable.isPaired() ? R.string.pair_manage : R.string.pair_phone;
            if (!pairPhone.getText().equals(getString(pairLabel))) pairPhone.setText(pairLabel);
        }
        int visibility = available ? View.VISIBLE : View.GONE;
        if (details.getVisibility() != visibility) details.setVisibility(visibility);
        int codes = available && wearable.isPaired() ? lensTracking.codes().size() : 0;
        boolean hasDetails = available && (codes > 0 || lensTracking.hasScene());
        if (details.isEnabled() != hasDetails) details.setEnabled(hasDetails);
        int text = codes > 1 ? R.string.market_compare : R.string.market_details;
        if (!details.getText().equals(getString(text))) details.setText(text);
    }

    private void stopCamera(int message) {
        ++session;
        cameraHandler.removeCallbacksAndMessages(null);
        lensTracking.stop();
        market.reset();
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
        if (qrScanner != null) {
            qrScanner.close();
            qrScanner = null;
        }
        marks.clearCameraFrame();
        if (packageTextAnalyzer != null) {
            packageTextAnalyzer.close();
            packageTextAnalyzer = null;
        }
        status.setText(message);
        updateCameraControls();
    }

    private final class CalibrationMarks extends View {
        private static final int PREVIEW_SIZE = 192;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Paint cameraPaint = new Paint(Paint.FILTER_BITMAP_FLAG);
        private final RectF aimingBox = new RectF();
        private Bitmap cameraFrame;
        private int[] cameraPixels;
        private boolean hasCameraFrame;

        CalibrationMarks() {
            super(CalibrationActivity.this);
            paint.setColor(GREEN);
            paint.setStrokeWidth(2 * getResources().getDisplayMetrics().density);
        }

        void showCameraFrame(ImageProxy frame) {
            var luma = frame.getPlanes()[0];
            if (cameraFrame == null) {
                cameraFrame = Bitmap.createBitmap(PREVIEW_SIZE, PREVIEW_SIZE, Bitmap.Config.ARGB_8888);
                cameraPixels = new int[PREVIEW_SIZE * PREVIEW_SIZE];
            }
            PairingCameraFrame.preview(luma.getBuffer(), luma.getRowStride(), luma.getPixelStride(),
                frame.getWidth(), frame.getHeight(), frame.getImageInfo().getRotationDegrees(), cameraPixels, PREVIEW_SIZE);
            cameraFrame.setPixels(cameraPixels, 0, PREVIEW_SIZE, 0, 0, PREVIEW_SIZE, PREVIEW_SIZE);
            hasCameraFrame = true;
            invalidate();
        }

        void clearCameraFrame() {
            if (!hasCameraFrame) return;
            hasCameraFrame = false;
            invalidate();
        }

        @Override
        protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            float w = getWidth();
            float h = getHeight();
            if (scanningQr) {
                float half = Math.min(w, h) * .42f;
                aimingBox.set(w * .5f - half, h * .5f - half, w * .5f + half, h * .5f + half);
                if (hasCameraFrame) canvas.drawBitmap(cameraFrame, null, aimingBox, cameraPaint);
                paint.setStyle(Paint.Style.STROKE);
                canvas.drawRect(aimingBox, paint);
                paint.setStyle(Paint.Style.FILL);
                return;
            }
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
