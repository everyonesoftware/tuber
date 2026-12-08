package com.everyonesoftware.yourtube;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.DefaultTimeBar;
import java.util.Collections;
import java.util.List;

/** Paints chapter gaps without replacing Media3's native scrub, keyboard or accessibility behavior. */
@UnstableApi
final class ChapterTimeBar extends DefaultTimeBar {
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private List<VideoChapters.Chapter> chapters = Collections.emptyList();
    private List<SponsorBlock.Segment> sponsorSegments = Collections.emptyList();
    private long duration, position;
    private Long preview;
    private int accent, track;
    private boolean segmented;

    ChapterTimeBar(Context context) { super(context); }

    void chapters(List<VideoChapters.Chapter> next) {
        chapters = next;
        applyColors();
    }

    void palette(int played, int unplayed) {
        accent = played;
        track = unplayed;
        setScrubberColor(played);
        applyColors();
    }

    void preview(Long value) { preview = value; invalidate(); }

    void sponsorSegments(List<SponsorBlock.Segment> next) {
        sponsorSegments = next;
        invalidate();
    }

    @Override public void setDuration(long duration) {
        if (this.duration == duration) return;
        this.duration = duration;
        super.setDuration(duration);
        applyColors();
    }

    @Override public void setPosition(long position) {
        if (this.position == position) return;
        this.position = position;
        super.setPosition(position);
    }

    private void applyColors() {
        segmented = chapters.size() > 1 && chapters.get(chapters.size() - 1).startMs() < duration;
        setPlayedColor(segmented ? Color.TRANSPARENT : accent);
        setBufferedColor(segmented ? Color.TRANSPARENT : 0xff998b96);
        setUnplayedColor(segmented ? Color.TRANSPARENT : track);
        invalidate();
    }

    @Override public void onDraw(Canvas canvas) {
        if (segmented) {
            // DefaultTimeBar reserves half the largest scrubber at each end of the hit range.
            int inset = (PhoneTheme.dp(this, DEFAULT_SCRUBBER_DRAGGED_SIZE_DP) + 1) / 2;
            float left = getPaddingLeft() + inset;
            float width = getWidth() - getPaddingRight() - inset - left;
            float y = (getPaddingTop() + getHeight() - getPaddingBottom()) / 2f;
            float radius = PhoneTheme.dp(this, 2);
            long cursor = preview == null ? position : preview;
            for (int i = 0; i < chapters.size(); i++) {
                float start = left + width * ((float) chapters.get(i).startMs() / duration);
                long endMs = i + 1 < chapters.size() ? chapters.get(i + 1).startMs() : duration;
                float end = left + width * ((float) endMs / duration);
                float gap = Math.min(radius / 2, (end - start) / 4);
                if (i != 0) start += gap;
                if (i + 1 < chapters.size()) end -= gap;
                paint.setColor(track);
                canvas.drawRoundRect(start, y - radius, end, y + radius, radius, radius, paint);
                float played = Math.min(end, left + width * ((float) cursor / duration));
                if (played > start) {
                    int save = canvas.save();
                    canvas.clipRect(start, y - radius, played, y + radius);
                    paint.setColor(accent);
                    canvas.drawRoundRect(start, y - radius, end, y + radius, radius, radius, paint);
                    canvas.restoreToCount(save);
                }
            }
        }
        super.onDraw(canvas);
        if (duration > 0 && !sponsorSegments.isEmpty()) {
            int inset = (PhoneTheme.dp(this, DEFAULT_SCRUBBER_DRAGGED_SIZE_DP) + 1) / 2;
            float left = getPaddingLeft() + inset;
            float width = getWidth() - getPaddingRight() - inset - left;
            float y = (getPaddingTop() + getHeight() - getPaddingBottom()) / 2f - PhoneTheme.dp(this, 5);
            if (width <= 0) return;
            paint.setColor(0xff6ee2a0);
            for (var segment : sponsorSegments) if (segment.matchesDuration(duration)) {
                float start = left + width * ((float) segment.startMs() / duration);
                float end = left + width * ((float) segment.endMs() / duration);
                canvas.drawRect(start, y, Math.min(left + width, Math.max(start + 1, end)), y + PhoneTheme.dp(this, 2), paint);
            }
        }
    }
}
