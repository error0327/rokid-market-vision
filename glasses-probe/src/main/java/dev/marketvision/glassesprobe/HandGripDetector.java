package dev.marketvision.glassesprobe;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Matrix;
import androidx.camera.core.ImageProxy;
import com.google.mediapipe.framework.image.BitmapImageBuilder;
import com.google.mediapipe.tasks.core.BaseOptions;
import com.google.mediapipe.tasks.vision.core.RunningMode;
import com.google.mediapipe.tasks.vision.handlandmarker.HandLandmarker;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

/** Runs on the camera analysis worker. Its coordinates use the same rotation as ML Kit. */
final class HandGripDetector implements AutoCloseable {
    private static final int INPUT_EDGE = 384;
    private static final int[] FINGERTIPS = {8, 12, 16, 20};
    private final HandLandmarker model;
    private long timestamp = -1;

    HandGripDetector(Context context) {
        var options = HandLandmarker.HandLandmarkerOptions.builder()
            .setBaseOptions(BaseOptions.builder().setModelAssetPath("hand_landmarker.task").build())
            .setRunningMode(RunningMode.VIDEO).setNumHands(2).build();
        model = HandLandmarker.createFromOptions(context, options);
    }

    List<HeldPackages.Grip> read(ImageProxy frame) {
        Bitmap original = frame.toBitmap();
        Bitmap upright = original;
        try {
            int rotation = frame.getImageInfo().getRotationDegrees();
            float scale = Math.min(1f, INPUT_EDGE / (float) Math.max(original.getWidth(), original.getHeight()));
            if (rotation != 0 || scale != 1) {
                var transform = new Matrix();
                transform.setScale(scale, scale);
                transform.postRotate(rotation);
                upright = Bitmap.createBitmap(original, 0, 0, original.getWidth(), original.getHeight(), transform, true);
            }
            var input = new BitmapImageBuilder(upright).build();
            try {
                timestamp = Math.max(timestamp + 1, frame.getImageInfo().getTimestamp() / 1_000_000);
                var detected = model.detectForVideo(input, timestamp);
                var result = new ArrayList<HeldPackages.Grip>(2);
                for (int index = 0; index < detected.landmarks().size(); index++) {
                    if (detected.handedness().get(index).isEmpty()) continue;
                    var landmarks = detected.landmarks().get(index);
                    if (landmarks.size() < 21) continue;
                    var points = landmarks.stream()
                        .map(p -> new HudCalibration.Point(p.x(), p.y())).collect(Collectors.toList());
                    var grip = grip(detected.handedness().get(index).get(0).categoryName(), points);
                    if (grip != null) result.add(grip);
                }
                return result;
            } finally {
                input.close();
            }
        } finally {
            if (upright != original) upright.recycle();
            original.recycle();
        }
    }

    private static HeldPackages.Grip grip(String side, List<HudCalibration.Point> points) {
        var wrist = points.get(0);
        var palm = points.get(9);
        var thumb = points.get(4);
        double scale = HeldPackages.distance(wrist, palm);
        if (scale < .04 || !palm.inViewport()) return null;
        var tips = new ArrayList<HudCalibration.Point>(4);
        for (int index : FINGERTIPS) {
            var base = points.get(index - 3);
            var joint = points.get(index - 2);
            var tip = points.get(index);
            if (!tip.inViewport()) continue;
            double reach = HeldPackages.distance(thumb, tip);
            boolean curved = HeldPackages.distance(base, tip)
                < (HeldPackages.distance(base, joint) + HeldPackages.distance(joint, tip)) * .90;
            if (reach <= scale * .65 || (curved && reach <= scale * 1.60)) tips.add(tip);
        }
        return tips.isEmpty() ? null : new HeldPackages.Grip(side, wrist, palm, thumb, tips);
    }

    @Override
    public void close() { model.close(); }
}
