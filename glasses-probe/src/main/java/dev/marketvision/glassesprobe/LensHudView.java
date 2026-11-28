package dev.marketvision.glassesprobe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.util.TypedValue;
import android.view.View;
import java.util.Objects;

final class LensHudView extends View {
    private static final int GREEN = Color.rgb(130, 255, 168);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private HudCalibration.Point anchor;
    private String label;

    LensHudView(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
        paint.setStrokeWidth(2 * density);
        paint.setTextSize(TypedValue.applyDimension(
            TypedValue.COMPLEX_UNIT_SP, 15, getResources().getDisplayMetrics()));
    }

    void show(HudCalibration.Point point, String text) {
        if (Objects.equals(anchor, point) && Objects.equals(label, text)) return;
        if (!Objects.equals(label, text)) setContentDescription(text);
        anchor = point;
        label = text;
        invalidate();
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        if (anchor == null) return;
        float x = (float) anchor.x() * getWidth();
        float y = (float) anchor.y() * getHeight();

        paint.setColor(GREEN);
        if (label == null) {
            float arm = 12 * density;
            canvas.drawLine(x - arm, y, x + arm, y, paint);
            canvas.drawLine(x, y - arm, x, y + arm, paint);
            return;
        }

        float margin = 4 * density;
        float pad = 7 * density;
        float reach = 12 * density;
        float width = Math.min(paint.measureText(label) + 2 * pad, getWidth() - 2 * margin);
        if (width <= 2 * pad) return;
        float height = paint.descent() - paint.ascent() + 2 * pad;
        float left = Math.max(margin, Math.min(getWidth() - width - margin, x - width / 2));
        float top = y - reach - height;
        if (top < margin) top = Math.min(y + reach, getHeight() - height - margin);
        top = Math.max(margin, top);
        float lineX = Math.max(left + pad, Math.min(left + width - pad, x));
        float lineY = top < y ? top + height : top;

        canvas.drawCircle(x, y, 3 * density, paint);
        canvas.drawLine(x, y, lineX, lineY, paint);
        paint.setColor(Color.BLACK);
        canvas.drawRoundRect(left, top, left + width, top + height, pad, pad, paint);
        paint.setColor(GREEN);
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawRoundRect(left, top, left + width, top + height, pad, pad, paint);
        paint.setStyle(Paint.Style.FILL);
        int save = canvas.save();
        canvas.clipRect(left + pad, top, left + width - pad, top + height);
        canvas.drawText(label, left + pad, top + pad - paint.ascent(), paint);
        canvas.restoreToCount(save);
    }
}
