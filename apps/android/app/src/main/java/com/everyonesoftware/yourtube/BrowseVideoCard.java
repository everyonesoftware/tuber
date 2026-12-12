package com.everyonesoftware.yourtube;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.text.TextUtils;
import android.view.Gravity;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;

/** One native, focusable action for the artwork, metadata and optional watch progress. */
final class BrowseVideoCard extends LinearLayout {
    private final LinearLayout details;
    @android.annotation.SuppressLint("RtlHardcoded") // The badge stays in the physical bottom-right corner.
    BrowseVideoCard(Context context, PhoneTheme theme, VideoThumbnails thumbnails, VideoPublicationDates dates,
            YouTubeAuth.Video video, boolean compact) {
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
        String duration = video.duration();
        if (!duration.isEmpty()) {
            var badge = new TextView(context);
            badge.setText(duration);
            badge.setTextColor(Color.WHITE);
            badge.setTextSize(12);
            badge.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
            badge.setTextDirection(TEXT_DIRECTION_LTR);
            badge.setIncludeFontPadding(false);
            badge.setPadding(dp(5), dp(2), dp(5), dp(2));
            var background = new GradientDrawable();
            background.setColor(0xff151216);
            background.setCornerRadius(dp(4));
            badge.setBackground(background);
            var badgeLayout = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.RIGHT);
            badgeLayout.rightMargin = dp(6);
            badgeLayout.bottomMargin = dp(6);
            artwork.addView(badge, badgeLayout);
        }
        addView(artwork, new LinearLayout.LayoutParams(compact ? dp(112) : -1, -2));

        String label = context.getString(R.string.auth_history_open_video, video.title());
        Integer percent = video.percentWatched();
        boolean hasProgress = percent != null && percent >= 0 && percent <= 100;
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
        if (compact) details = this;
        else {
            details = new LinearLayout(context);
            details.setGravity(Gravity.CENTER_VERTICAL);
            addView(details, new LayoutParams(-1, -2));
        }
        details.addView(metadata, new LayoutParams(0, -2, 1));
        var title = new TextView(context);
        title.setText(video.title());
        title.setTextSize(compact ? 15 : 17);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        title.setMaxLines(compact ? 3 : 4);
        title.setEllipsize(TextUtils.TruncateAt.END);
        theme.bind(title, p -> title.setTextColor(p.text));
        metadata.addView(title);
        var byline = new LinearLayout(context);
        metadata.addView(byline, new LayoutParams(LayoutParams.WRAP_CONTENT, LayoutParams.WRAP_CONTENT));
        var channel = new TextView(context);
        boolean hasChannel = video.channel() != null && !video.channel().trim().isEmpty();
        if (hasChannel) {
            channel.setText(video.channel());
            channel.setTextSize(compact ? 13 : 14);
            channel.setMaxLines(1);
            channel.setEllipsize(TextUtils.TruncateAt.END);
            theme.bind(channel, p -> channel.setTextColor(p.muted));
            byline.addView(channel, new LayoutParams(-2, -2, 1));
            label = context.getString(R.string.video_card_details, label, video.channel());
        }
        int size = compact ? 13 : 14;
        var separator = new TextView(context);
        if (hasChannel) {
            separator.setText(R.string.video_age_separator);
            separator.setTextSize(size);
            theme.bind(separator, p -> separator.setTextColor(p.muted));
            byline.addView(separator);
        }
        var publication = new TextView(context);
        publication.setTextSize(size);
        publication.setMaxLines(1);
        publication.setEllipsize(TextUtils.TruncateAt.END);
        theme.bind(publication, p -> publication.setTextColor(p.muted));
        byline.addView(publication);
        String baseLabel = label;
        java.util.function.Consumer<java.time.LocalDate> showAge = fallback -> {
            String age = VideoPublication.age(context, video, fallback);
            separator.setVisibility(age != null && hasChannel ? VISIBLE : GONE);
            publication.setVisibility(age != null ? VISIBLE : GONE);
            publication.setText(age);
            setTooltipText(VideoPublication.tooltip(context, video, age, fallback));
            String description = age == null ? baseLabel : context.getString(R.string.video_card_details, baseLabel, age);
            if (!duration.isEmpty()) description = context.getString(R.string.video_card_details, description, duration);
            if (hasProgress) description = context.getString(R.string.video_card_details, description,
                    context.getString(R.string.auth_percent, percent));
            setContentDescription(description);
        };
        showAge.accept(null);
        dates.bind(this, video, showAge);
    }

    void addSubscriptionOverflow(PhoneTheme theme, YouTubeAuth.Video video, OnClickListener open) {
        var more = new ImageButton(getContext());
        more.setImageResource(R.drawable.player_account_more);
        more.setContentDescription(getContext().getString(R.string.card_subscription_more_for, video.title()));
        more.setTooltipText(getContext().getText(R.string.card_subscription_more));
        more.setTag("subscriptionMore:" + video.videoId());
        more.setFocusable(true);
        more.setOnClickListener(open);
        theme.bind(more, p -> {
            more.setImageTintList(ColorStateList.valueOf(p.text));
            var focus = new StateListDrawable();
            focus.addState(new int[]{android.R.attr.state_focused}, PhoneTheme.shape(more, p.surface, p.accent, 2));
            focus.addState(new int[0], PhoneTheme.shape(more, Color.TRANSPARENT, Color.TRANSPARENT, 0));
            more.setBackground(new RippleDrawable(ColorStateList.valueOf(p.selected), focus,
                    PhoneTheme.shape(more, Color.WHITE, Color.WHITE, 0)));
        });
        details.addView(more, new LayoutParams(dp(48), dp(48)));
    }

    @Override public CharSequence getAccessibilityClassName() { return Button.class.getName(); }

    private int dp(int value) { return PhoneTheme.dp(this, value); }
}
