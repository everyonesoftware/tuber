package com.everyonesoftware.yourtube;

import android.graphics.Canvas;
import android.graphics.ColorFilter;
import android.graphics.Paint;
import android.graphics.PixelFormat;
import android.graphics.drawable.Drawable;
import android.view.ViewGroup;
import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.DefaultTimeBar;
import java.util.Collections;
import java.util.List;

/** A drawable on the existing Media3 time bar, never a focus or input target. */
@OptIn(markerClass = UnstableApi.class)
final class TvSponsorBlockMarkers extends Drawable {
    private final DefaultTimeBar bar;
    private final Paint paint = new Paint();
    private List<TvSponsorBlock.Segment> segments = Collections.emptyList();
    private long duration;
    private int alpha = 255;

    TvSponsorBlockMarkers(DefaultTimeBar bar) {
        this.bar = bar;
        bar.addOnLayoutChangeListener((view, left, top, right, bottom, oldLeft, oldTop, oldRight, oldBottom) -> {
            setBounds(0, 0, right - left, bottom - top);
            invalidateSelf();
        });
    }

    void update(long duration, List<TvSponsorBlock.Segment> segments) {
        if (this.duration == duration && this.segments.equals(segments)) return;
        boolean hadMarkers = !this.segments.isEmpty();
        this.duration = duration;
        this.segments = segments;
        if (segments.isEmpty()) {
            if (hadMarkers) bar.getOverlay().remove(this);
        } else {
            if (!hadMarkers) {
                setBounds(0, 0, bar.getWidth(), bar.getHeight());
                bar.getOverlay().add(this);
            }
            invalidateSelf();
        }
    }

    @Override public void draw(Canvas canvas) {
        if (segments.isEmpty() || duration <= 0) return;
        // Our programmatic PlayerView passes no XML attributes: Media3 1.8.0
        // uses the centered DefaultTimeBar defaults. Compact mode drops the thumb inset.
        boolean compact = bar.getLayoutParams() instanceof ViewGroup.MarginLayoutParams params && params.bottomMargin == 0;
        int thumbRadius = (dp(DefaultTimeBar.DEFAULT_SCRUBBER_DRAGGED_SIZE_DP) + 1) / 2;
        int inset = compact ? 0 : thumbRadius;
        int left = bar.getPaddingLeft() + inset;
        int right = getBounds().width() - bar.getPaddingRight() - inset;
        int barHeight = dp(DefaultTimeBar.DEFAULT_BAR_HEIGHT_DP);
        int trackTop = (getBounds().height() - barHeight) / 2;
        int bottom = trackTop - (compact ? 0 : thumbRadius - barHeight / 2) - dp(1);
        if (left >= right || bottom <= 0) return;
        int top = Math.max(0, bottom - Math.max(1, dp(2)));
        // Paint earliest eligible entry last, as on phone. Leave the native track
        // and its largest scrubber untouched, including during D-pad scrubbing.
        for (int i = segments.size() - 1; i >= 0; i--) {
            var segment = segments.get(i);
            float start = left + (right - left) * ((float) segment.startMs() / duration);
            float end = left + (right - left) * ((float) segment.endMs() / duration);
            paint.setColor(color(segment.category()));
            paint.setAlpha(alpha);
            canvas.drawRect(Math.min(start, right - 1), top, Math.min(right, Math.max(start + 1, end)), bottom, paint);
        }
    }

    private int dp(int value) { return Math.round(value * bar.getResources().getDisplayMetrics().density); }

    private static int color(TvSponsorBlock.Category category) {
        return switch (category) {
            case SPONSOR -> 0xff6ee2a0;
            case INTRO -> 0xff49dce9;
            case OUTRO -> 0xff789eff;
            case SELFPROMO -> 0xffffc95d;
            case INTERACTION -> 0xffd390ff;
            case PREVIEW -> 0xff63e4cc;
            case FILLER -> 0xfff38cab;
            case MUSIC_OFFTOPIC -> 0xffff9a64;
        };
    }

    @Override public void setAlpha(int alpha) { this.alpha = alpha; invalidateSelf(); }
    @Override public void setColorFilter(ColorFilter filter) { paint.setColorFilter(filter); invalidateSelf(); }
    @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
}
