package com.everyonesoftware.yourtube;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;

/** One native, focusable action for the artwork, metadata and optional watch progress. */
final class BrowseVideoCard extends LinearLayout {
    BrowseVideoCard(Context context, PhoneTheme theme, VideoThumbnails thumbnails,
            YouTubeAuth.Video video, boolean compact) {
        this(context, theme, thumbnails, video, compact, false);
    }

    BrowseVideoCard(Context context, PhoneTheme theme, VideoThumbnails thumbnails,
            YouTubeAuth.Video video, boolean compact, boolean mini) {
        super(context);
        setOrientation(compact ? HORIZONTAL : VERTICAL);
        setGravity(Gravity.CENTER_VERTICAL);
        setFocusable(true);
        setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_YES);
        int inset = dp(compact ? 6 : 0);
        setPadding(inset, inset, inset, inset);
        theme.bind(this, p -> {
            var focus = new StateListDrawable();
            focus.addState(new int[]{android.R.attr.state_focused}, PhoneTheme.shape(this, Color.TRANSPARENT, p.accent, 2));
            focus.addState(new int[0], PhoneTheme.shape(this, Color.TRANSPARENT, Color.TRANSPARENT, 0));
            setForeground(new RippleDrawable(ColorStateList.valueOf((p.accent & 0xffffff) | 0x33000000),
                    focus, PhoneTheme.shape(this, Color.WHITE, Color.WHITE, 0)));
        });

        var artwork = new FrameLayout(context) {
            @Override protected void onMeasure(int widthSpec, int heightSpec) {
                int width = MeasureSpec.getSize(widthSpec);
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(Math.round(width * 9f / 16), MeasureSpec.EXACTLY));
            }
        };
        artwork.setClipToOutline(true);
        artwork.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        theme.bind(artwork, p -> artwork.setBackground(PhoneTheme.shape(artwork, p.surface, p.border, 0)));
        var placeholder = new ImageView(context);
        placeholder.setImageResource(R.drawable.ic_video_thumbnail);
        theme.bind(placeholder, p -> placeholder.setImageTintList(ColorStateList.valueOf(p.muted)));
        int icon = dp(compact ? 24 : 36);
        artwork.addView(placeholder, new FrameLayout.LayoutParams(icon, icon, Gravity.CENTER));
        var image = new ImageView(context);
        image.setTag("videoThumbnail");
        image.setScaleType(ImageView.ScaleType.CENTER_CROP);
        thumbnails.bind(image, video.videoId());
        artwork.addView(image, new FrameLayout.LayoutParams(-1, -1));
        addView(artwork, new LinearLayout.LayoutParams(mini ? dp(62) : compact ? dp(112) : -1, -2));

        String label = context.getString(R.string.auth_history_open_video, video.title());
        Integer percent = video.percentWatched();
        boolean hasProgress = !mini && percent != null && percent >= 0 && percent <= 100;
        if (hasProgress) {
            var progress = new ProgressBar(context, null, android.R.attr.progressBarStyleHorizontal);
            progress.setTag("videoProgress");
            progress.setMax(100);
            progress.setProgress(percent);
            theme.bind(progress, p -> {
                progress.setProgressTintList(ColorStateList.valueOf(p.accent));
                progress.setProgressBackgroundTintList(ColorStateList.valueOf(0xcc161616));
            });
            artwork.addView(progress, new FrameLayout.LayoutParams(-1, dp(4), Gravity.BOTTOM));
        }

        var metadata = new LinearLayout(context);
        metadata.setOrientation(VERTICAL);
        metadata.setImportantForAccessibility(IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        metadata.setPaddingRelative(dp(compact ? 12 : 2), dp(compact ? 0 : 8), dp(2), dp(compact ? 0 : 4));
        addView(metadata, compact ? new LayoutParams(0, -2, 1) : new LayoutParams(-1, -2));
        var title = new TextView(context);
        title.setText(video.title());
        title.setTextSize(mini ? 13 : compact ? 15 : 17);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setMaxLines(mini ? 1 : compact ? 3 : 4);
        title.setEllipsize(TextUtils.TruncateAt.END);
        theme.bind(title, p -> title.setTextColor(p.text));
        metadata.addView(title);
        if (video.channel() != null && !video.channel().trim().isEmpty()) {
            var channel = new TextView(context);
            channel.setText(video.channel());
            channel.setTextSize(mini ? 11 : compact ? 13 : 14);
            channel.setMaxLines(1);
            channel.setEllipsize(TextUtils.TruncateAt.END);
            theme.bind(channel, p -> channel.setTextColor(p.muted));
            metadata.addView(channel);
            label = context.getString(R.string.video_card_details, label, video.channel());
        }
        String age = mini ? null : publicationAge(context, video);
        if (age != null) {
            var publication = new TextView(context);
            publication.setText(age);
            publication.setTextSize(compact ? 13 : 14);
            theme.bind(publication, p -> publication.setTextColor(p.muted));
            metadata.addView(publication);
            label = context.getString(R.string.video_card_details, label, age);
        }
        if (hasProgress) {
            label = context.getString(R.string.video_card_details, label, context.getString(R.string.auth_percent, percent));
        }
        setContentDescription(label);
    }

    private static String publicationAge(Context context, YouTubeAuth.Video video) {
        if (video.publishedAge() != null) return video.publishedAge();
        LocalDate published = video.publishedDate();
        if (published == null) return null;
        LocalDate today = LocalDate.now();
        long days = ChronoUnit.DAYS.between(published, today);
        if (days < 0) return null;
        if (days == 0) return context.getString(R.string.video_published_today);
        long months = (today.getYear() - published.getYear()) * 12L + today.getMonthValue() - published.getMonthValue();
        if (published.plusMonths(months).isAfter(today)) months--;
        if (months >= 12) return ago(context, R.plurals.video_years_ago, months / 12);
        if (months >= 1) return ago(context, R.plurals.video_months_ago, months);
        if (days >= 7) return ago(context, R.plurals.video_weeks_ago, days / 7);
        return ago(context, R.plurals.video_days_ago, days);
    }

    private static String ago(Context context, int resource, long count) {
        return context.getResources().getQuantityString(resource, (int) count, count);
    }

    @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }

    private int dp(int value) { return PhoneTheme.dp(this, value); }
}
