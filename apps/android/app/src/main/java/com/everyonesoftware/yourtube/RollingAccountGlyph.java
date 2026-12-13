package com.everyonesoftware.yourtube;

import android.animation.ValueAnimator;
import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.LinearGradient;
import android.graphics.Matrix;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Shader;
import android.graphics.drawable.Drawable;
import android.os.SystemClock;
import android.widget.ImageView;

/** Windows Tuber's repeating stripe in the same coordinate space as the outline and fill. */
final class RollingAccountGlyph extends Drawable {
    static final long PERIOD_MS = 800;
    private static final float CYCLE = 22f;
    private final Path shape = new Path();
    private final Path check = new Path();
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private final Band band = new Band();
    private final boolean bookmark;
    private final Runnable frame = this::invalidateSelf;

    private int outline, accent, backdrop;
    private boolean confirmed, pending;
    private long started;

    RollingAccountGlyph(boolean bookmark) {
        this.bookmark = bookmark;
        paint.setStrokeWidth(1.55f);
        paint.setStrokeJoin(Paint.Join.ROUND);
        paint.setStrokeCap(Paint.Cap.ROUND);
        if (bookmark) {
            shape.moveTo(5.6f, 4); shape.lineTo(18.4f, 4); shape.lineTo(18.4f, 20);
            shape.lineTo(12, 15.6f); shape.lineTo(5.6f, 20); shape.close();
            check.moveTo(9, 10); check.lineTo(11, 12); check.lineTo(15, 8);
        } else {
            shape.moveTo(7.8f, 10.2f); shape.lineTo(12, 3.5f);
            shape.cubicTo(12.4f, 2.8f, 13.6f, 3.1f, 13.6f, 4.1f);
            shape.lineTo(13.6f, 9.1f); shape.lineTo(18.7f, 9.1f);
            shape.cubicTo(20, 9.1f, 20.95f, 10.25f, 20.7f, 11.5f);
            shape.lineTo(19.3f, 18.9f); shape.cubicTo(19.1f, 19.9f, 18.3f, 20.5f, 17.3f, 20.5f);
            shape.lineTo(10.8f, 20.5f); shape.lineTo(7.8f, 19.4f); shape.close();
            shape.addRoundRect(3, 10, 7.8f, 20.5f, 1, 1, Path.Direction.CW);
        }
    }

    static RollingAccountGlyph attach(ImageView target, boolean bookmark) {
        var glyph = new RollingAccountGlyph(bookmark);
        target.setImageTintList(null);
        target.setImageDrawable(glyph);
        return glyph;
    }

    void setState(int outlineColor, int accentColor, int background, boolean selected, boolean working) {
        outline = outlineColor;
        accent = accentColor;
        backdrop = background;
        confirmed = selected && !working;
        if (working && !pending) started = SystemClock.uptimeMillis();
        pending = working;
        if (!working) unscheduleSelf(frame);
        invalidateSelf();
    }

    static float offsetAt(long elapsedMs) { return -CYCLE * (elapsedMs % PERIOD_MS) / PERIOD_MS; }

    /** Paints the same loop into any account glyph's front shape, at that glyph's scale. */
    static final class Band {
        private final Matrix transform = new Matrix();
        private LinearGradient stripe;
        private int color;

        void draw(Canvas canvas, Paint paint, Path shape, int accent, float scale, long elapsed, boolean motion) {
            if (stripe == null || color != accent) {
                color = accent;
                int clear = accent & 0x00ffffff;
                stripe = new LinearGradient(0, 0, 0, CYCLE,
                        new int[]{clear, clear, accent, accent, clear, clear},
                        new float[]{0, 8/CYCLE, 9/CYCLE, 16/CYCLE, 17/CYCLE, 1}, Shader.TileMode.REPEAT);
            }
            transform.setScale(scale, scale);
            transform.postTranslate(0, motion ? scale * offsetAt(elapsed) : 0);
            stripe.setLocalMatrix(transform);
            paint.setStyle(Paint.Style.FILL);
            paint.setShader(stripe);
            canvas.drawPath(shape, paint);
            paint.setShader(null);
        }
    }

    @Override public void draw(Canvas canvas) {
        long now = SystemClock.uptimeMillis();
        boolean motion = pending && ValueAnimator.areAnimatorsEnabled();
        drawFrame(canvas, now - started, motion);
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
        canvas.scale(side / 24, side / 24);
        paint.setStrokeWidth(1.55f);
        if (pending) band.draw(canvas, paint, shape, accent, 1, elapsed, motion);
        paint.setColor(confirmed ? accent : outline);
        paint.setStyle(confirmed ? Paint.Style.FILL_AND_STROKE : Paint.Style.STROKE);
        canvas.drawPath(shape, paint);
        if (bookmark && confirmed) {
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(2f);
            paint.setColor(backdrop);
            canvas.drawPath(check, paint);
        }
        canvas.restoreToCount(depth);
    }

    @Override public int getIntrinsicWidth() { return 24; }
    @Override public int getIntrinsicHeight() { return 24; }
    @Override public void setAlpha(int alpha) { }
    @Override public void setColorFilter(ColorFilter filter) { }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
