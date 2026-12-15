package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.TextView;
import com.everyonesoftware.tuber.tv.R;
import java.time.LocalDate;

/** One full-card playback target with a separate, non-focusable metadata line. */
public final class TvVideoCard extends FrameLayout {
    enum Layout { SHELF, GRID, ROW }

    /** Shared, visible-only lookups for History, Subscriptions, and Search. */
    public static final class Publications {
        private final VideoPublicationDates dates;
        public Publications(View viewport) { dates = new VideoPublicationDates(viewport); }
        public void setActive(boolean active) { dates.setActive(active); }
        public void clearCache() { dates.clearCache(); }
        void bind(TvVideoCard card) { dates.bind(card, card.video, card::showPublication); }
    }

    private final TextView action, byline;
    private final YouTubeAuth.Video video;
    private final String channel, progress;
    private final Layout layout;
    private String age;

    TvVideoCard(Activity host, VideoThumbnails thumbnails, YouTubeAuth.Video video, TextView action,
                Layout layout, String channelFallback) {
        super(host);
        this.video = video;
        this.action = action;
        this.layout = layout;
        channel = nonblank(video.channel()) ? video.channel() : channelFallback;
        progress = video.percentWatched() == null ? null
                : host.getString(R.string.feed_percent_watched, video.percentWatched());

        boolean row = layout == Layout.ROW;
        action.setText(video.title());
        action.setGravity((row ? Gravity.CENTER_VERTICAL : Gravity.BOTTOM) | Gravity.START);
        action.setPaddingRelative(dp(row ? 132 : 10), 0, dp(10), dp(row ? 23 : 26));
        action.setMaxLines(2);
        action.setEllipsize(TextUtils.TruncateAt.END);
        addView(action, new LayoutParams(-1, -1));

        var artwork = TvVideoThumbnail.create(host, thumbnails, video);
        var artworkSize = new LayoutParams(row ? dp(112) : -1,
                row ? dp(63) : layout == Layout.SHELF ? dp(104) : -1, Gravity.TOP | Gravity.START);
        artworkSize.setMarginStart(dp(row ? 9 : 5));
        if (!row) artworkSize.setMarginEnd(dp(5));
        artworkSize.topMargin = dp(5);
        if (layout == Layout.GRID) artworkSize.bottomMargin = dp(77);
        addView(artwork, artworkSize);

        byline = new TextView(host);
        byline.setTextSize(13);
        byline.setTextColor(Color.WHITE);
        byline.setAlpha(.80f);
        byline.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        byline.setSingleLine(true);
        byline.setEllipsize(TextUtils.TruncateAt.END);
        byline.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        var metadataSize = new LayoutParams(-1, dp(21), Gravity.BOTTOM | Gravity.START);
        metadataSize.setMarginStart(dp(10));
        metadataSize.setMarginEnd(dp(10));
        metadataSize.bottomMargin = dp(4);
        addView(byline, metadataSize);
        showPublication(null);
    }

    boolean hasPublication() { return age != null; }

    void showPublication(LocalDate fallback) {
        age = VideoPublication.age(getContext(), video, fallback);
        action.setContentDescription(join(", ", video.title(), channel, age, video.duration(), progress));
        action.setTooltipText(VideoPublication.tooltip(getContext(), video, age, fallback));
        updateByline();
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        int height = switch (layout) {
            case SHELF -> dp(181);
            case GRID -> Math.max(0, width - dp(10)) * 9 / 16 + dp(82);
            case ROW -> dp(94);
        };
        super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY));
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateByline();
    }

    private void updateByline() {
        String details = join(" · ", age, progress);
        String publisher = channel;
        if (nonblank(publisher) && !details.isEmpty() && getWidth() > 0) {
            float remaining = getWidth() - dp(20) - byline.getPaint().measureText(" · " + details);
            publisher = TextUtils.ellipsize(publisher, byline.getPaint(), Math.max(0, remaining),
                    TextUtils.TruncateAt.END).toString();
        }
        String text = join(" · ", publisher, details);
        if (!TextUtils.equals(byline.getText(), text)) byline.setText(text);
    }

    private static String join(String separator, String... values) {
        var out = new StringBuilder();
        for (String value : values) if (nonblank(value)) {
            if (out.length() != 0) out.append(separator);
            out.append(value);
        }
        return out.toString();
    }

    private static boolean nonblank(String value) { return value != null && !value.isBlank(); }
    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
