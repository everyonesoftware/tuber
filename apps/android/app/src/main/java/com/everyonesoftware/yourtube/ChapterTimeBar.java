package com.everyonesoftware.yourtube;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.DefaultTimeBar;
import java.util.Collections;
import java.util.List;

/** Paints chapter gaps and category marks without replacing Media3's native input or scrubber. */
@UnstableApi
final class ChapterTimeBar extends DefaultTimeBar {
    private static final int BUFFERED_COLOR = 0xff998b96;
    private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
    private List<VideoChapters.Chapter> chapters = Collections.emptyList();
    private List<SponsorBlock.Segment> sponsorSegments = Collections.emptyList();
    private long duration, position, bufferedPosition;
    private Long preview;
    private int accent, track;
    private boolean segmented, marked;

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
        applyColors();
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

    @Override public void setBufferedPosition(long bufferedPosition) {
        this.bufferedPosition = bufferedPosition;
        super.setBufferedPosition(bufferedPosition);
    }

    private void applyColors() {
        segmented = chapters.size() > 1 && chapters.get(chapters.size() - 1).startMs() < duration;
        marked = false;
        for (var segment : sponsorSegments) if (segment.matchesDuration(duration)) {
            marked = true;
            break;
        }
        // Paint the custom track first, then let Media3 draw the native thumb above it.
        boolean customTrack = segmented || marked;
        setPlayedColor(customTrack ? Color.TRANSPARENT : accent);
        setBufferedColor(customTrack ? Color.TRANSPARENT : BUFFERED_COLOR);
        setUnplayedColor(customTrack ? Color.TRANSPARENT : track);
        invalidate();
    }

    @Override public void onDraw(Canvas canvas) {
        if (segmented || marked) {
            // DefaultTimeBar reserves half the largest scrubber at each end of the hit range.
            int inset = (PhoneTheme.dp(this, DEFAULT_SCRUBBER_DRAGGED_SIZE_DP) + 1) / 2;
            int left = getPaddingLeft() + inset;
            int width = getWidth() - getPaddingRight() - inset - left;
            if (width > 0) {
                long cursor = preview == null ? position : preview;
                if (segmented) drawChapterTrack(canvas, left, width, cursor);
                else drawContinuousTrack(canvas, left, width, cursor);
            }
        }
        super.onDraw(canvas);
    }

    private void drawContinuousTrack(Canvas canvas, int left, int width, long cursor) {
        // DefaultTimeBar(Context) uses BAR_GRAVITY_CENTER, integer bounds and no vertical padding.
        int height = PhoneTheme.dp(this, DEFAULT_BAR_HEIGHT_DP);
        int top = (getHeight() - height) / 2;
        int bottom = top + height;
        int played = progressEdge(left, width, cursor);
        int buffered = Math.max(played, progressEdge(left, width, bufferedPosition));
        paint.setColor(track);
        canvas.drawRect(buffered, top, left + width, bottom, paint);
        paint.setColor(BUFFERED_COLOR);
        canvas.drawRect(played, top, buffered, bottom, paint);
        paint.setColor(accent);
        canvas.drawRect(left, top, played, bottom, paint);
        drawMarks(canvas, left, width, left, top, left + width, bottom, 0);
    }

    private int progressEdge(int left, int width, long timeMs) {
        return left + (int) (width * Math.max(0, Math.min(duration, timeMs)) / duration);
    }

    private void drawChapterTrack(Canvas canvas, int left, int width, long cursor) {
        float y = (getPaddingTop() + getHeight() - getPaddingBottom()) / 2f;
        float radius = PhoneTheme.dp(this, 2);
        float top = y - radius, bottom = y + radius;
        for (int i = 0; i < chapters.size(); i++) {
            float start = timeX(left, width, chapters.get(i).startMs());
            long endMs = i + 1 < chapters.size() ? chapters.get(i + 1).startMs() : duration;
            float end = timeX(left, width, endMs);
            float gap = Math.min(radius / 2, (end - start) / 4);
            if (i != 0) start += gap;
            if (i + 1 < chapters.size()) end -= gap;
            paint.setColor(track);
            canvas.drawRoundRect(start, top, end, bottom, radius, radius, paint);
            float played = Math.min(end, timeX(left, width, cursor));
            if (played > start) {
                int save = canvas.save();
                canvas.clipRect(start, top, played, bottom);
                paint.setColor(accent);
                canvas.drawRoundRect(start, top, end, bottom, radius, radius, paint);
                canvas.restoreToCount(save);
            }
            if (marked) drawMarks(canvas, left, width, start, top, end, bottom, radius);
        }
    }

    private void drawMarks(Canvas canvas, int left, int width, float start, float top, float end, float bottom, float radius) {
        // Earliest eligible entry wins; paint it last over later overlapping entries.
        for (int i = sponsorSegments.size() - 1; i >= 0; i--) {
            var segment = sponsorSegments.get(i);
            if (!segment.matchesDuration(duration)) continue;
            float markStart = timeX(left, width, segment.startMs());
            float markEnd = Math.max(markStart + 1, timeX(left, width, segment.endMs()));
            float from = Math.max(start, markStart), to = Math.min(end, markEnd);
            if (from >= to) continue;
            paint.setColor(markColor(segment.category()));
            if (radius == 0) canvas.drawRect(from, top, to, bottom, paint);
            else {
                int save = canvas.save();
                canvas.clipRect(from, top, to, bottom);
                canvas.drawRoundRect(start, top, end, bottom, radius, radius, paint);
                canvas.restoreToCount(save);
            }
        }
    }

    private float timeX(int left, int width, long timeMs) {
        return left + width * ((float) timeMs / duration);
    }

    private static int markColor(SponsorBlock.Category category) {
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
}
