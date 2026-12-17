package com.everyonesoftware.yourtube;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.Handler;
import android.os.Looper;
import android.util.TypedValue;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import java.util.function.Consumer;

/** Timeline-only preview; playback, focus navigation and provider credentials stay outside this view. */
final class TvSeekPreview {
    @FunctionalInterface interface FrameSource {
        /** Main-thread request for a bounded, already cropped frame. Return a main-thread cancel action
         * (or null). Complete at most once, on any thread, with a bitmap or null; do not recycle the bitmap. */
        Runnable request(long positionMs, Consumer<Bitmap> completion);
    }

    private static final long PREVIEW_MS = 1800;
    private static final long FRAME_DEBOUNCE_MS = 90;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final TvSeekPreviewState state = new TvSeekPreviewState();
    private final Card card;
    private final Runnable dismiss = this::hide;
    private FrameSource source;
    private TvSeekPreviewState.Target target;
    private Bitmap frame;
    private Runnable queuedFrame;
    private Runnable cancelFrame;

    TvSeekPreview(FrameLayout stage, View seekBar, int accentColor, int trackInsetPx) {
        card = new Card(stage, seekBar, accentColor, trackInsetPx);
        stage.addView(card, new FrameLayout.LayoutParams(-1, -1));
    }

    /** Rebind on every source change; null keeps timestamps available without requesting images. */
    void bind(FrameSource source) {
        hide();
        this.source = source;
    }

    /** Feed the selected scrub target, not the native playback clock. Main thread only. */
    void show(long positionMs, long durationMs) {
        var next = state.target(positionMs, durationMs);
        if (next == null) { hide(); return; }
        main.removeCallbacks(dismiss);
        main.postDelayed(dismiss, PREVIEW_MS);
        if (next == target) return;
        target = next;
        clearPendingFrame();
        card.invalidate();
        var provider = source;
        if (provider != null) {
            queuedFrame = () -> {
                queuedFrame = null;
                cancelFrame = provider.request(next.positionMs(), bitmap -> main.post(() -> {
                    if (!state.owns(next)) return;
                    cancelFrame = null;
                    frame = bitmap;
                    card.invalidate();
                }));
            };
            main.postDelayed(queuedFrame, FRAME_DEBOUNCE_MS);
        }
    }

    void hide() {
        state.clear();
        target = null;
        main.removeCallbacks(dismiss);
        clearPendingFrame();
        card.invalidate();
    }

    private void clearPendingFrame() {
        if (queuedFrame != null) main.removeCallbacks(queuedFrame);
        queuedFrame = null;
        var cancel = cancelFrame;
        cancelFrame = null;
        frame = null;
        if (cancel != null) cancel.run();
    }

    /** Route before the Activity's normal dispatch. The action can commit Media3's pending scrub first. */
    boolean dispatchToggle(KeyEvent event, boolean eligible, Runnable toggle) {
        int key = event.getKeyCode();
        if (key != KeyEvent.KEYCODE_ENTER && key != KeyEvent.KEYCODE_NUMPAD_ENTER && key != KeyEvent.KEYCODE_DPAD_CENTER) return false;
        int action = event.getAction();
        if (action != KeyEvent.ACTION_DOWN && action != KeyEvent.ACTION_UP) return false;
        return state.activation(key, event.getDownTime(), action == KeyEvent.ACTION_DOWN,
                event.getRepeatCount() == 0 && !event.isCanceled() && event.hasNoModifiers(), eligible, () -> {
                    toggle.run();
                    hide();
                });
    }

    private final class Card extends View {
        private final FrameLayout stage;
        private final View seekBar;
        private final int accent, inset;
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        private final Rect anchor = new Rect();
        private final RectF bounds = new RectF(), image = new RectF(), fitted = new RectF();
        private final Path clip = new Path();

        Card(FrameLayout stage, View seekBar, int accent, int inset) {
            super(stage.getContext());
            this.stage = stage;
            this.seekBar = seekBar;
            this.accent = accent;
            this.inset = Math.max(0, inset);
            setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO);
            setFocusable(false);
            setElevation(dp(4));
            paint.setTextSize(TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_SP, 14, getResources().getDisplayMetrics()));
            paint.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            paint.setTextAlign(Paint.Align.CENTER);
        }

        @Override protected void onDetachedFromWindow() {
            hide();
            super.onDetachedFromWindow();
        }

        @Override protected void onDraw(Canvas canvas) {
            var active = target;
            if (active == null || getWidth() == 0 || seekBar.getWidth() == 0) return;
            anchor.set(0, 0, seekBar.getWidth(), seekBar.getHeight());
            stage.offsetDescendantRectToMyCoords(seekBar, anchor);
            int margin = dp(8), gap = dp(6), pad = dp(4);
            String time = active.time();
            int textHeight = Math.max(dp(24), (int) Math.ceil(paint.descent() - paint.ascent()) + dp(4));
            int bottom = Math.min(getHeight() - margin, anchor.top - gap);
            int availableWidth = getWidth() - 2 * margin;
            int imageWidth = Math.min(dp(152), Math.min(availableWidth - 2 * pad,
                    (bottom - margin - textHeight - 2 * pad) * 16 / 9));
            var bitmap = frame;
            boolean hasFrame = bitmap != null && !bitmap.isRecycled() && imageWidth >= dp(48);
            int width = hasFrame ? imageWidth + 2 * pad : Math.max(dp(72), (int) Math.ceil(paint.measureText(time)) + dp(20));
            int height = textHeight + (hasFrame ? imageWidth * 9 / 16 + 2 * pad : 0);
            if (availableWidth < width || bottom - margin < height) return;
            int trackStart = anchor.left + seekBar.getPaddingLeft() + inset;
            int trackEnd = anchor.right - seekBar.getPaddingRight() - inset;
            int left = active.left(trackStart, Math.max(trackStart, trackEnd), getWidth(), width, margin);
            bounds.set(left, bottom - height, left + width, bottom);
            paint.setColor(accent);
            canvas.drawRoundRect(bounds, dp(7), dp(7), paint);
            bounds.inset(dp(2), dp(2));
            paint.setColor(0xff130e15);
            canvas.drawRoundRect(bounds, dp(5), dp(5), paint);
            if (hasFrame) {
                image.set(left + pad, bottom - height + pad, left + pad + imageWidth, bottom - textHeight - pad);
                clip.rewind();
                clip.addRoundRect(image, dp(4), dp(4), Path.Direction.CW);
                int save = canvas.save();
                canvas.clipPath(clip);
                paint.setColor(Color.BLACK);
                canvas.drawRect(image, paint);
                float scale = Math.min(image.width() / bitmap.getWidth(), image.height() / bitmap.getHeight());
                float w = bitmap.getWidth() * scale / 2, h = bitmap.getHeight() * scale / 2;
                fitted.set(image.centerX() - w, image.centerY() - h, image.centerX() + w, image.centerY() + h);
                canvas.drawBitmap(bitmap, null, fitted, paint);
                canvas.restoreToCount(save);
            }
            paint.setColor(Color.WHITE);
            canvas.drawText(time, bounds.centerX(), bottom - (textHeight + paint.ascent() + paint.descent()) / 2, paint);
        }

        private int dp(int value) { return Math.round(getResources().getDisplayMetrics().density * value); }
    }
}
