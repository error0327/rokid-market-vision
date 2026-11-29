package dev.marketvision.glassesprobe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextDirectionHeuristics;
import android.text.TextPaint;
import android.text.TextUtils;
import android.util.TypedValue;
import android.view.View;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

final class LensHudView extends View {
    private static final int GREEN = Color.rgb(130, 255, 168);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final TextPaint textPaint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
    private final Map<String, StaticLayout> layouts = new HashMap<>();
    private final float density;
    private HudCalibration.Point anchor;
    private List<Tag> tags = List.of();

    record Tag(HudCalibration.Point point, String label, PackageRegions.Box box) {}

    LensHudView(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        paint.setStrokeWidth(2 * density);
        textPaint.setColor(GREEN);
        textPaint.setTextSize(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 15, getResources().getDisplayMetrics()));
    }

    void show(HudCalibration.Point point, String text) {
        if (point != null && text != null) {
            showLabels(List.of(new Tag(point, text, null)));
            return;
        }
        if (Objects.equals(anchor, point) && tags.isEmpty()) return;
        anchor = point;
        tags = List.of();
        layouts.clear();
        setContentDescription(null);
        invalidate();
    }

    void showLabels(List<Tag> next) {
        if (anchor == null && tags.equals(next)) return;
        anchor = null;
        tags = List.copyOf(next);
        List<String> names = tags.stream().map(Tag::label).collect(Collectors.toList());
        layouts.keySet().retainAll(names);
        String description = names.isEmpty() ? null : String.join("\n", names);
        if (!TextUtils.equals(description, getContentDescription())) setContentDescription(description);
        invalidate();
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        layouts.clear();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        paint.setColor(GREEN);
        if (anchor != null) {
            float x = (float) anchor.x() * getWidth();
            float y = (float) anchor.y() * getHeight();
            float arm = 12 * density;
            canvas.drawLine(x - arm, y, x + arm, y, paint);
            canvas.drawLine(x, y - arm, x, y + arm, paint);
            return;
        }

        RectF previous = null;
        for (Tag tag : tags) {
            if (tag.box() != null) drawCorners(canvas, tag.box());
            previous = drawTag(canvas, tag, previous);
        }
    }

    private void drawCorners(Canvas canvas, PackageRegions.Box box) {
        float left = (float) box.left() * getWidth();
        float top = (float) box.top() * getHeight();
        float right = (float) box.right() * getWidth();
        float bottom = (float) box.bottom() * getHeight();
        float arm = Math.min(14 * density, Math.min(right - left, bottom - top) / 3);
        paint.setColor(GREEN);
        canvas.drawLines(new float[] {
            left, top, left + arm, top, left, top, left, top + arm,
            right, top, right - arm, top, right, top, right, top + arm,
            left, bottom, left + arm, bottom, left, bottom, left, bottom - arm,
            right, bottom, right - arm, bottom, right, bottom, right, bottom - arm
        }, paint);
    }

    private RectF drawTag(Canvas canvas, Tag tag, RectF previous) {
        float x = (float) tag.point().x() * getWidth();
        float y = (float) (tag.box() == null ? tag.point().y() : tag.box().top()) * getHeight();
        float margin = 4 * density;
        float pad = 7 * density;
        float reach = 12 * density;
        int limit = (int) (getWidth() * .64f - 2 * pad);
        if (limit <= 0) return previous;
        StaticLayout layout = layouts.computeIfAbsent(tag.label(), label -> {
            int width = Math.max(1, Math.min(limit, (int) Math.ceil(Layout.getDesiredWidth(label, textPaint))));
            return StaticLayout.Builder.obtain(label, 0, label.length(), textPaint, width)
                .setTextDirection(TextDirectionHeuristics.FIRSTSTRONG_LTR).setEllipsize(TextUtils.TruncateAt.END)
                .setMaxLines(3).setIncludePad(false).build();
        });
        float width = layout.getWidth() + 2 * pad;
        float height = layout.getHeight() + 2 * pad;
        float left = Math.max(margin, Math.min(getWidth() - width - margin, x - width / 2));
        float lastTop = getHeight() - height - margin;
        float top = y - reach - height;
        if (top < margin) top = Math.min(y + reach, lastTop);
        top = Math.max(margin, top);
        RectF bounds = new RectF(left, top, left + width, top + height);
        if (previous != null && RectF.intersects(previous, bounds)) {
            top = previous.bottom + margin <= lastTop
                ? previous.bottom + margin : Math.max(margin, previous.top - height - margin);
            bounds.offsetTo(left, top);
        }
        float lineX = Math.max(left + pad, Math.min(left + width - pad, x));
        float lineY = top < y ? top + height : top;

        canvas.drawCircle(x, y, 3 * density, paint);
        canvas.drawLine(x, y, lineX, lineY, paint);
        paint.setColor(Color.BLACK);
        canvas.drawRoundRect(bounds, pad, pad, paint);
        paint.setColor(GREEN);
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawRoundRect(bounds, pad, pad, paint);
        paint.setStyle(Paint.Style.FILL);
        int save = canvas.save();
        canvas.translate(left + pad, top + pad);
        layout.draw(canvas);
        canvas.restoreToCount(save);
        return bounds;
    }
}
