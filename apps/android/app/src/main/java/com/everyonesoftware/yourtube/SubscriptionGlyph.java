package com.everyonesoftware.yourtube;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.widget.ImageButton;

/** The playback toolbar's stacked play tile, in the approved 18 × 18 coordinate space. */
final class SubscriptionGlyph extends Drawable {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Path tile = new Path();
    private final Path triangle = new Path();
    private final RollingAccountGlyph.Band band = new RollingAccountGlyph.Band();
    private final Runnable frame = this::invalidateSelf;
    private int outline, accent, contrast, alpha = 255;
    private boolean subscribed;
    private long workingSince = -1;

    private SubscriptionGlyph() {
        tile.moveTo(2.5f, 6.5f); tile.lineTo(15.5f, 6.5f);
        tile.quadTo(16.5f, 6.5f, 16.5f, 7.5f); tile.lineTo(16.5f, 15.5f);
        tile.quadTo(16.5f, 16.5f, 15.5f, 16.5f); tile.lineTo(2.5f, 16.5f);
        tile.quadTo(1.5f, 16.5f, 1.5f, 15.5f); tile.lineTo(1.5f, 7.5f);
        tile.quadTo(1.5f, 6.5f, 2.5f, 6.5f); tile.close();
        triangle.moveTo(7.5f, 9); triangle.lineTo(11.5f, 11.5f); triangle.lineTo(7.5f, 14); triangle.close();
        paint.setStrokeWidth(1.25f);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
    }

    static SubscriptionGlyph attach(ImageButton button) {
        var glyph = new SubscriptionGlyph();
        button.setImageTintList(null);
        button.setImageDrawable(glyph);
        return glyph;
    }

    void setState(int outline, int accent, int contrast, boolean subscribed, long workingSince) {
        if (this.outline == outline && this.accent == accent && this.contrast == contrast
                && this.subscribed == subscribed && this.workingSince == workingSince) return;
        this.outline = outline;
        this.accent = accent;
        this.contrast = contrast;
        this.subscribed = subscribed;
        this.workingSince = workingSince;
        if (workingSince < 0) unscheduleSelf(frame);
        invalidateSelf();
    }

    @Override public void draw(Canvas canvas) {
        long now = SystemClock.uptimeMillis();
        boolean motion = workingSince >= 0 && ValueAnimator.areAnimatorsEnabled();
        drawFrame(canvas, now - workingSince, motion);
        if (motion && isVisible()) {
            unscheduleSelf(frame);
            scheduleSelf(frame, now + 16);
        }
    }

    void drawFrame(Canvas canvas, long elapsed, boolean motion) {
        var bounds = getBounds();
        float side = Math.min(bounds.width(), bounds.height());
        if (side <= 0) return;
        int depth = canvas.save();
        canvas.translate(bounds.exactCenterX() - side / 2, bounds.exactCenterY() - side / 2);
        canvas.scale(side / 18, side / 18);
        boolean pending = workingSince >= 0;
        boolean filled = subscribed && !pending;
        paint.setAlpha(alpha);
        if (pending) band.draw(canvas, paint, tile, accent, 18f / 24, elapsed, motion);
        paint.setColor(filled ? accent : outline);
        paint.setAlpha(alpha);
        paint.setStrokeWidth(1.25f);
        paint.setStyle(Paint.Style.STROKE);
        canvas.drawLine(5, 1.5f, 13, 1.5f, paint);
        canvas.drawLine(3.5f, 4, 14.5f, 4, paint);
        if (filled) paint.setStyle(Paint.Style.FILL_AND_STROKE);
        canvas.drawPath(tile, paint);
        paint.setStyle(Paint.Style.STROKE);
        if (pending) {
            // Keep the stroke readable when the bright band is directly behind it.
            paint.setStrokeWidth(2.25f);
            paint.setColor(contrast);
            paint.setAlpha(alpha);
            canvas.drawPath(triangle, paint);
            paint.setStrokeWidth(1.25f);
        }
        paint.setColor(filled ? contrast : outline);
        paint.setAlpha(alpha);
        canvas.drawPath(triangle, paint);
        canvas.restoreToCount(depth);
    }

    @Override public int getIntrinsicWidth() { return 18; }
    @Override public int getIntrinsicHeight() { return 18; }
    @Override public void setAlpha(int alpha) { this.alpha = alpha; invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
