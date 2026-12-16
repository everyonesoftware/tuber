package com.everyonesoftware.yourtube;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.TextView;

/** Artwork, duration, and watched progress for the card's single playback action. */
final class TvVideoThumbnail {
    private TvVideoThumbnail() { }

    static FrameLayout create(Context host, VideoThumbnails thumbnails, YouTubeAuth.Video video) {
        var frame = new FrameLayout(host);
        frame.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        var image = new ImageView(host);
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        image.setBackgroundColor(0xff2b3528);
        frame.addView(image, new FrameLayout.LayoutParams(-1, -1));
        thumbnails.bind(image, video.videoId());

        String duration = video.duration();
        if (duration != null && !duration.isBlank()) {
            var badge = new TextView(host);
            badge.setText(duration);
            badge.setTextColor(Color.WHITE);
            badge.setTextSize(12);
            badge.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            badge.setSingleLine(true);
            badge.setPadding(dp(host, 4), dp(host, 1), dp(host, 4), dp(host, 1));
            var background = new GradientDrawable();
            background.setColor(0xdd101010);
            background.setCornerRadius(dp(host, 3));
            badge.setBackground(background);
            var size = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
            size.setMarginEnd(dp(host, 4));
            size.bottomMargin = dp(host, 4);
            frame.addView(badge, size);
        }
        Integer watched = video.percentWatched();
        if (watched != null && watched > 0) {
            var strip = new WatchedStrip(host, Math.min(100, watched));
            frame.addView(strip, new FrameLayout.LayoutParams(-1, dp(host, 3), Gravity.BOTTOM));
        }
        return frame;
    }

    private static final class WatchedStrip extends View {
        private final Paint paint = new Paint();
        private final int percent;

        WatchedStrip(Context context, int percent) {
            super(context);
            this.percent = percent;
        }

        @Override protected void onDraw(Canvas canvas) {
            int width = getWidth(), height = getHeight();
            int filled = Math.min(width, Math.max(1, Math.round(width * percent / 100f)));
            paint.setColor(0xff373737);
            canvas.drawRect(filled, 0, width, height, paint);
            paint.setColor(0xffff0033);
            canvas.drawRect(0, 0, filled, height, paint);
        }
    }

    private static int dp(Context host, int value) {
        return Math.round(host.getResources().getDisplayMetrics().density * value);
    }
}
