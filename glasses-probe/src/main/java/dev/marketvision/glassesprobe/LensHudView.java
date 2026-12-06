package dev.marketvision.glassesprobe;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.text.Layout;
import android.text.StaticLayout;
import android.text.TextDirectionHeuristics;
import android.text.TextPaint;
import android.text.TextUtils;
import android.view.View;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.stream.Collectors;

final class LensHudView extends View {
    private static final int GREEN = Color.rgb(130, 255, 168);
    private static final int SOFT_GREEN = Color.rgb(105, 214, 137);
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final float density;
    private final TextPaint title = textPaint(GREEN, Typeface.BOLD);
    private final TextPaint price = textPaint(GREEN, Typeface.BOLD);
    private final TextPaint fact = textPaint(GREEN, Typeface.NORMAL);
    private final TextPaint small = textPaint(SOFT_GREEN, Typeface.NORMAL);
    private final Map<Line, StaticLayout> layouts = new HashMap<>();
    private HudCalibration.Point anchor;
    private List<Card> cards = List.of();
    private Runnable afterDraw;
    private float verticalOffset;

    record Sources(String code, WearableClient.Offer offer, WearableClient.WebFacts web,
                   WearableClient.Product catalog) {}

    record Card(int slot, String name, String primary, boolean hasPrice, String secondary, String footnote,
                Sources sources) {
        String description() {
            return String.join("\n", name, primary, secondary, footnote).strip();
        }
    }

    private record Line(String text, TextPaint paint, int lines) {}

    LensHudView(Context context) {
        super(context);
        density = getResources().getDisplayMetrics().density;
    }

    void setVerticalOffset(float offset) {
        verticalOffset = offset;
        invalidate();
    }

    void showGuide(HudCalibration.Point point) {
        if (Objects.equals(anchor, point) && cards.isEmpty()) return;
        anchor = point;
        afterDraw = null;
        cards = List.of();
        layouts.clear();
        setContentDescription(null);
        invalidate();
    }

    void showCards(List<Card> next, Runnable onDrawn) {
        if (anchor == null && cards.equals(next) && next.isEmpty()) return;
        afterDraw = onDrawn;
        if (anchor == null && cards.equals(next)) {
            if (onDrawn != null) invalidate();
            return;
        }
        anchor = null;
        cards = List.copyOf(next);
        layouts.clear();
        String description = cards.isEmpty() ? null
            : cards.stream().map(Card::description).collect(Collectors.joining("\n\n"));
        setContentDescription(description);
        invalidate();
    }

    @Override
    protected void onSizeChanged(int width, int height, int oldWidth, int oldHeight) {
        layouts.clear();
        // Keep the layout readable in the optical viewport as well as in the phone emulator.
        float unit = Math.min(density, Math.min(width / 300f, height / 225f));
        title.setTextSize(16 * unit);
        price.setTextSize(25 * unit);
        fact.setTextSize(14 * unit);
        small.setTextSize(12 * unit);
    }

    @Override
    protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        paint.setColor(GREEN);
        paint.setStrokeWidth(Math.max(1, density));
        if (anchor != null) {
            float x = (float) anchor.x() * getWidth();
            float y = (float) anchor.y() * getHeight();
            float arm = 12 * density;
            canvas.drawLine(x - arm, y, x + arm, y, paint);
            canvas.drawLine(x, y - arm, x, y + arm, paint);
            return;
        }

        float margin = getWidth() * .05f;
        float gap = getWidth() * .04f;
        float width = (getWidth() - 2 * margin - gap) / 2;
        float pad = Math.min(8 * density, width * .08f);
        float height = 2 * pad + 2 * lineHeight(title) + 2 * lineHeight(fact) + 2 * lineHeight(small);
        float top = getHeight() * (.46f + verticalOffset) - height / 2;
        top = Math.max(getHeight() * .11f, Math.min(top, getHeight() * .79f - height));
        int textWidth = (int) (width - 2 * pad);
        if (textWidth <= 0) return;

        for (var card : cards) {
            float left = margin + card.slot() * (width + gap);
            drawCard(canvas, card, new RectF(left, top, left + width, top + height), pad, textWidth);
        }
        if (afterDraw != null) {
            var callback = afterDraw;
            afterDraw = null;
            post(callback);
        }
    }

    private void drawCard(Canvas canvas, Card card, RectF bounds, float pad, int width) {
        paint.setColor(GREEN);
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawRoundRect(bounds, pad, pad, paint);
        paint.setStyle(Paint.Style.FILL);
        boolean rtl = getLayoutDirection() == View.LAYOUT_DIRECTION_RTL;
        float x = bounds.left + pad;
        float y = bounds.top + pad;
        drawLine(canvas, card.name(), title, 2, x, y, width, rtl);
        y += 2 * lineHeight(title);
        drawLine(canvas, card.primary(), card.hasPrice() ? price : fact, card.hasPrice() ? 1 : 2,
            x, y, width, rtl);
        y += 2 * lineHeight(fact);
        drawLine(canvas, card.secondary(), small, 1, x, y, width, rtl);
        y += lineHeight(small);
        drawLine(canvas, card.footnote(), small, 1, x, y, width, rtl);
    }

    private void drawLine(Canvas canvas, String text, TextPaint style, int lines,
                          float x, float y, int width, boolean rtl) {
        if (text.isBlank()) return;
        var layout = layouts.computeIfAbsent(new Line(text, style, lines), line ->
            StaticLayout.Builder.obtain(text, 0, text.length(), style, width)
                .setTextDirection(rtl ? TextDirectionHeuristics.FIRSTSTRONG_RTL : TextDirectionHeuristics.FIRSTSTRONG_LTR)
                .setAlignment(Layout.Alignment.ALIGN_NORMAL)
                .setEllipsize(TextUtils.TruncateAt.END).setMaxLines(lines).setIncludePad(false).build());
        int save = canvas.save();
        canvas.translate(x, y);
        layout.draw(canvas);
        canvas.restoreToCount(save);
    }

    private static TextPaint textPaint(int color, int style) {
        var paint = new TextPaint(Paint.ANTI_ALIAS_FLAG);
        paint.setColor(color);
        paint.setTypeface(Typeface.defaultFromStyle(style));
        return paint;
    }

    private static float lineHeight(TextPaint paint) {
        return (float) Math.ceil(paint.getFontSpacing());
    }
}
