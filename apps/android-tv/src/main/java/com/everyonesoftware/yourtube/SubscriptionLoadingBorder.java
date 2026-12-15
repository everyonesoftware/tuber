package com.everyonesoftware.yourtube;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PathMeasure;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.drawable.Drawable;
import android.view.View;
import android.view.animation.LinearInterpolator;

/** A loading lap drawn independently of the button's selection and focus styling. */
final class SubscriptionLoadingBorder extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path outline = new Path(), highlight = new Path();
    private final PathMeasure perimeter = new PathMeasure();
    private final float density;
    private final int accentColor, trackColor;
    private ValueAnimator animation;
    private float phase;

    static void show(View button, int accentColor, int trackColor) {
        hide(button);
        var border = new SubscriptionLoadingBorder(button.getResources().getDisplayMetrics().density, accentColor, trackColor);
        button.setForeground(border);
        border.start();
    }

    static void hide(View button) {
        if (button != null && button.getForeground() instanceof SubscriptionLoadingBorder border) {
            border.stop();
            button.setForeground(null);
        }
    }

    private SubscriptionLoadingBorder(float density, int accentColor, int trackColor) {
        this.density = density;
        this.accentColor = accentColor;
        this.trackColor = trackColor;
        paint.setStyle(Paint.Style.STROKE);
        paint.setStrokeWidth(2.5f * density);
        paint.setStrokeCap(Paint.Cap.ROUND);
    }

    private void start() {
        if (!ValueAnimator.areAnimatorsEnabled()) { invalidateSelf(); return; }
        animation = ValueAnimator.ofFloat(0f, 1f);
        animation.setDuration(1350);
        animation.setInterpolator(new LinearInterpolator());
        animation.setRepeatCount(ValueAnimator.INFINITE);
        animation.addUpdateListener(value -> {
            phase = (float) value.getAnimatedValue();
            invalidateSelf();
        });
        animation.start();
    }

    private void stop() {
        if (animation != null) animation.cancel();
        animation = null;
    }

    @Override protected void onBoundsChange(Rect bounds) {
        var inset = new RectF(bounds);
        inset.inset(1.5f * density, 1.5f * density);
        outline.reset();
        outline.addRoundRect(inset, 10 * density, 10 * density, Path.Direction.CW);
        perimeter.setPath(outline, true);
    }

    @Override public void draw(Canvas canvas) {
        if (animation == null) {
            paint.setColor(accentColor);
            canvas.drawPath(outline, paint);
            return;
        }
        paint.setColor(trackColor);
        canvas.drawPath(outline, paint);
        float length = perimeter.getLength();
        float start = length * phase, end = start + length * .21f;
        highlight.reset();
        perimeter.getSegment(start, Math.min(end, length), highlight, true);
        if (end > length) perimeter.getSegment(0, end - length, highlight, false);
        paint.setColor(accentColor);
        canvas.drawPath(highlight, paint);
    }

    @Override public void setAlpha(int alpha) { }
    @Override public void setColorFilter(ColorFilter filter) { }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
