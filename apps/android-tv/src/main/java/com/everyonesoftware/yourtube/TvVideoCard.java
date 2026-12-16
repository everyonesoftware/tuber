package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.graphics.Color;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.everyonesoftware.tuber.tv.R;
import java.time.LocalDate;

/** One full-card playback target with a separate, non-focusable metadata line. */
public final class TvVideoCard extends FrameLayout {
    enum Layout { SHELF, GRID, ROW }

    static void addGridTile(LinearLayout rows, TvVideoCard tile, int index, int columns) {
        int col = index % columns;
        LinearLayout row;
        if (col == 0) {
            row = new LinearLayout(rows.getContext());
            row.setBaselineAligned(false);
            row.setWeightSum(columns);
            rows.addView(row, new LinearLayout.LayoutParams(-1, -2));
        } else row = (LinearLayout) rows.getChildAt(rows.getChildCount() - 1);
        var size = new LinearLayout.LayoutParams(0, -2, 1);
        // Reserve the unused gutters so partial and full rows share the same widths.
        int gap = tile.dp(8);
        row.setPaddingRelative(0, 0, (columns - col - 1) * gap, 0);
        size.setMarginEnd(gap);
        size.bottomMargin = gap;
        row.addView(tile, size);
    }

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
        int textStart = dp(row ? 132 : 10);
        action.setGravity(Gravity.BOTTOM | Gravity.START);
        action.setPaddingRelative(textStart, 0, dp(10), row ? 0 : dp(26));
        action.setMaxLines(2);
        action.setEllipsize(TextUtils.TruncateAt.END);
        addView(action, new LayoutParams(-1, -1));

        var artwork = TvVideoThumbnail.create(host, thumbnails, video);
        var artworkSize = new LayoutParams(row ? dp(112) : -1,
                row ? dp(63) : layout == Layout.SHELF ? dp(104) : -1,
                (row ? Gravity.CENTER_VERTICAL : Gravity.TOP) | Gravity.START);
        artworkSize.setMarginStart(dp(row ? 9 : 5));
        if (!row) artworkSize.setMarginEnd(dp(5));
        artworkSize.topMargin = row ? 0 : dp(5);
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
        metadataSize.setMarginStart(textStart);
        metadataSize.setMarginEnd(dp(10));
        metadataSize.bottomMargin = row ? 0 : dp(4);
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
            case ROW -> dp(78);
        };
        int exactHeight = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY);
        super.onMeasure(widthSpec, exactHeight);
        if (layout != Layout.ROW || action.getLayout() == null) return;

        // Center the measured text stack while leaving the entire row as the playback target.
        int metadataHeight = byline.getVisibility() == GONE ? 0 : byline.getMeasuredHeight();
        int bottom = Math.max(0, (height - action.getLayout().getHeight() - metadataHeight) / 2);
        var metadataSize = (LayoutParams) byline.getLayoutParams();
        metadataSize.bottomMargin = bottom;
        if (action.getPaddingBottom() != bottom + metadataHeight) {
            action.setPaddingRelative(action.getPaddingStart(), 0, action.getPaddingEnd(), bottom + metadataHeight);
            super.onMeasure(widthSpec, exactHeight);
        }
    }

    @Override protected void onSizeChanged(int w, int h, int oldw, int oldh) {
        super.onSizeChanged(w, h, oldw, oldh);
        updateByline();
    }

    private void updateByline() {
        String publisher = channel;
        if (nonblank(publisher) && nonblank(age) && getWidth() > 0) {
            float remaining = getWidth() - action.getPaddingStart() - dp(10) - byline.getPaint().measureText(" · " + age);
            publisher = TextUtils.ellipsize(publisher, byline.getPaint(), Math.max(0, remaining),
                    TextUtils.TruncateAt.END).toString();
        }
        String text = join(" · ", publisher, age);
        if (!TextUtils.equals(byline.getText(), text)) byline.setText(text);
        if (layout == Layout.ROW) byline.setVisibility(text.isEmpty() ? GONE : VISIBLE);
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
