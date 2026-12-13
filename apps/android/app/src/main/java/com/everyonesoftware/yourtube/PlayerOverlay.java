package com.everyonesoftware.yourtube;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.Configuration;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Rect;

import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.SystemClock;
import android.text.TextUtils;
import android.util.AttributeSet;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.view.accessibility.AccessibilityManager;
import androidx.media3.common.C;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.TimeBar;
import java.util.Collections;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.function.Consumer;

/** Owns the touch chrome, not the media surface or playback lifetime. */
@UnstableApi
public final class PlayerOverlay extends FrameLayout {
    enum Action {
        LIKE("like", R.string.player_like, R.drawable.player_like),
        SAVE("save", R.string.player_save, R.drawable.player_save),
        SUBSCRIBE("subscribe", R.string.channel_subscribe, 0),
        DOWNLOAD("download", R.string.player_download, R.drawable.player_download),
        SPEED("speed", R.string.player_speed, R.drawable.player_speed),
        QUALITY("quality", R.string.player_quality, R.drawable.player_quality),
        CAPTIONS("captions", R.string.player_closed_captioning, R.drawable.player_captions),
        SHARE("share", R.string.player_share, R.drawable.player_share),
        FULLSCREEN("fullscreen", R.string.player_fullscreen, R.drawable.player_fullscreen);

        final String key;
        final int label;
        final int icon;
        Action(String key, int label, int icon) { this.key = key; this.label = label; this.icon = icon; }
    }
    interface Actions { void open(Action action, View anchor); }

    private static final int PLAY = androidx.media3.ui.R.drawable.exo_icon_play;
    private static final int PAUSE = androidx.media3.ui.R.drawable.exo_icon_pause;
    private static final Action[] ACTIONS = Action.values();
    private static final Action[] WINDOWED_ACTIONS = {Action.SPEED, Action.QUALITY, Action.CAPTIONS, Action.SHARE};
    private final LinearLayout center, dock, corner, primary, row, buttons, first, second, portraitTransport;
    private final LinearLayout chapterSlot, portraitActions;
    private final HorizontalScrollView portraitActionScroll;
    private View portraitAccountActions;
    private FrameLayout accountActionsFallback;
    private final HorizontalScrollView overflow;
    private final LinearLayout overflowRow;
    private final ImageButton play, dockPlay, rewind, forward, progress, close, fullscreen, volume;
    private final ImageButton[] actionButtons = new ImageButton[ACTIONS.length];
    private final RollingAccountGlyph likeGlyph, saveGlyph;
    private final ChapterTimeBar seek;
    private final TextView time;
    private final TextView captionText;
    private final android.graphics.drawable.LayerDrawable captionUnderline;
    private PublicCaptions.Timeline captionTimeline;
    private int captionMessage;
    private final Button chapter;
    private Button sponsorAction;
    private int subtitleBottomPadding, viewportHeight;
    private final Rect subtitleBounds = new Rect();
    private final int target;
    private PlayerView stage;
    private Player player, scrubOwner;
    private PhoneTheme theme;
    private List<VideoChapters.Chapter> chapters = Collections.emptyList();
    private VideoChapters.Chapter currentChapter;
    private Consumer<VideoChapters.Chapter> chapterChanged;
    private boolean shown = true, full, active, playable, failed, landscape, feedback;
    private boolean splitPortraitTransport;
    private boolean fadingPortraitChrome, sponsorBesideFullscreen;
    private long sponsorUndoUntil;
    private final Runnable endFeedback = () -> { feedback = false; paintVisibility(); };
    private final Runnable fadeSponsorUndo = this::updateSponsorUndoOpacity;
    private final Runnable hide = () -> {
        var accessibility = getContext().getSystemService(AccessibilityManager.class);
        if (isShown() && player != null && player.isPlaying() && hasWindowFocus() && scrubOwner == null
                && (accessibility == null || !accessibility.isTouchExplorationEnabled())
                && (isInTouchMode() || !hasFocus())) setControls(false);
    };
    private final Runnable tick = this::updateTime;

    public PlayerOverlay(Context context, AttributeSet attrs) {
        super(context, attrs);
        target = dp(48);
        center = layout(false, Gravity.CENTER);
        rewind = button(R.drawable.player_rewind, R.string.player_rewind, "playerRewind", true);
        play = button(PLAY, R.string.nav_play, "playerPlay", true);
        forward = button(R.drawable.player_forward, R.string.player_forward, "playerForward", true);
        dockPlay = button(PLAY, R.string.nav_play, "playerDockPlay", false);
        place(center, rewind, target, target, 0);
        place(center, play, dp(60), dp(60), 0);
        place(center, forward, target, target, 0);
        dock = layout(true, Gravity.END);
        seek = new ChapterTimeBar(context);
        seek.setId(androidx.media3.ui.R.id.exo_progress);
        seek.setTag("playerSeek");
        seek.setContentDescription(context.getString(R.string.player_seek));
        seek.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        var seekSize = new LinearLayout.LayoutParams(-1, dp(24));
        seekSize.setMargins(dp(8), 0, dp(8), 0);
        dock.addView(seek, seekSize);
        row = layout(false, Gravity.CENTER_VERTICAL);
        row.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        dock.addView(row, new LinearLayout.LayoutParams(-1, -2));
        primary = layout(false, Gravity.CENTER_VERTICAL);
        time = new TextView(context);
        time.setTextColor(Color.WHITE);
        time.setTextSize(12);
        time.setMaxLines(1);
        time.setEllipsize(TextUtils.TruncateAt.END);
        time.setPadding(dp(4), 0, dp(4), 0);
        chapter = new Button(context);
        chapter.setTag("currentChapter");
        chapter.setAllCaps(false);
        chapter.setTextSize(12);
        chapter.setSingleLine(true);
        chapter.setEllipsize(TextUtils.TruncateAt.END);
        chapter.setPadding(dp(6), 0, dp(6), 0);
        chapter.setMinimumWidth(0);
        chapter.setMinWidth(0);
        volume = button(R.drawable.player_volume, R.string.player_volume, "playerVolume", false);

        portraitTransport = layout(false, Gravity.CENTER_VERTICAL);
        portraitTransport.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        portraitTransport.setPadding(dp(12), 0, dp(12), 0);
        chapterSlot = layout(false, Gravity.START | Gravity.CENTER_VERTICAL);
        portraitActions = layout(false, Gravity.END | Gravity.CENTER_VERTICAL);
        portraitActionScroll = new HorizontalScrollView(context);
        portraitActionScroll.setFocusable(false);
        portraitActionScroll.setHorizontalScrollBarEnabled(false);
        portraitActionScroll.setFillViewport(true);
        portraitActionScroll.addView(portraitActions, new FrameLayout.LayoutParams(-2, -1));
        place(chapterSlot, chapter, -2, target, 0);
        chapter.setMaxWidth(dp(212));
        addView(portraitTransport, new LayoutParams(-1, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        addView(center, new LayoutParams(-2, -2, Gravity.CENTER));
        buttons = layout(true, Gravity.END);
        first = layout(false, Gravity.END);
        second = layout(false, Gravity.END);
        buttons.addView(first, new LinearLayout.LayoutParams(-2, -2));
        buttons.addView(second, new LinearLayout.LayoutParams(-2, -2));
        overflow = new HorizontalScrollView(context);
        overflow.setFocusable(false);
        overflow.setHorizontalScrollBarEnabled(false);
        overflowRow = layout(false, Gravity.CENTER_VERTICAL);
        overflowRow.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        overflow.addView(overflowRow, new FrameLayout.LayoutParams(-2, -1));
        for (Action action : ACTIONS) actionButtons[action.ordinal()] = button(action.icon, action.label,
                "playerAction:" + action.key, false);
        likeGlyph = RollingAccountGlyph.attach(actionButtons[Action.LIKE.ordinal()], false);
        saveGlyph = RollingAccountGlyph.attach(actionButtons[Action.SAVE.ordinal()], true);
        subscriptionButton().setVisibility(GONE);
        setAccountActionsVisible(false);
        fullscreen = actionButtons[Action.FULLSCREEN.ordinal()];
        addView(dock, new LayoutParams(-1, -2, Gravity.BOTTOM));
        captionUnderline = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{
                new android.graphics.drawable.ColorDrawable(Color.WHITE)});
        captionUnderline.setLayerGravity(0, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        captionUnderline.setLayerSize(0, dp(18), dp(2));
        captionUnderline.setLayerInset(0, 0, 0, 0, dp(6));
        captionText = new TextView(context);
        captionText.setTag("playerCaptionText");
        captionText.setTextColor(Color.WHITE);
        captionText.setTextSize(16);
        captionText.setGravity(Gravity.CENTER);
        captionText.setMaxLines(4);
        captionText.setEllipsize(TextUtils.TruncateAt.END);
        captionText.setPadding(dp(8), dp(4), dp(8), dp(4));
        captionText.setBackgroundColor(0xe6000000);
        captionText.setVisibility(GONE);
        addView(captionText, new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL));

        corner = layout(false, Gravity.RIGHT);
        corner.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        progress = button(R.drawable.player_menu, R.string.playback_progress_title, "playbackProgress", true);
        close = button(R.drawable.player_close, R.string.nav_close_player, "closePlayer", true);
        addView(corner, new LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT));
        arrange(false);
        paintVisibility();
    }

    void bind(PlayerView stage, PhoneTheme theme, View.OnClickListener openProgress, Runnable closePlayer,
              Runnable togglePlay, Actions actions, Runnable openVolume,
              Runnable toggleChapters, Consumer<VideoChapters.Chapter> chapterChanged) {
        this.stage = stage;
        this.theme = theme;
        this.chapterChanged = chapterChanged;
        // XML inflation appends the video; move the existing chrome above it once.
        bringChildToFront(captionText);
        bringChildToFront(center);
        bringChildToFront(dock);
        bringChildToFront(portraitTransport);
        bringChildToFront(corner);
        bringChildToFront(findViewById(R.id.loading_video));
        bindSponsorAction(theme);
        stage.setOnClickListener(v -> {
            if (active && playable) {
                setControls(true);
                togglePlay.run();
                flashCenterTransport();
            }
        });
        theme.bind(this, p -> paintPalette());
        chapter.setOnClickListener(v -> toggleChapters.run());

        progress.setOnClickListener(v -> {
            if (inPortraitPlayer()) setControls(true);
            removeCallbacks(hide);
            openProgress.onClick(v);
        });
        close.setOnClickListener(v -> closePlayer.run());
        View.OnClickListener playPause = v -> { togglePlay.run(); flashCenterTransport(); armHide(); };
        play.setOnClickListener(playPause);
        dockPlay.setOnClickListener(playPause);
        volume.setOnClickListener(v -> { removeCallbacks(hide); openVolume.run(); });
        rewind.setOnClickListener(v -> { if (player != null) player.seekBack(); armHide(); });
        forward.setOnClickListener(v -> { if (player != null) player.seekForward(); armHide(); });
        for (Action action : ACTIONS) actionButtons[action.ordinal()].setOnClickListener(v -> {
            removeCallbacks(hide);
            actions.open(action, v);
        });
        seek.addListener(new TimeBar.OnScrubListener() {
            @Override public void onScrubStart(TimeBar bar, long position) {
                scrubOwner = player;
                if (inPortraitPlayer()) setControls(true);
                removeCallbacks(hide);
                onScrubMove(bar, position);
            }
            @Override public void onScrubMove(TimeBar bar, long position) {
                seek.preview(position);
                paintTime(position, duration());
            }
            @Override public void onScrubStop(TimeBar bar, long position, boolean canceled) {
                Player scrubbing = scrubOwner;
                scrubOwner = null;
                seek.preview(null);
                if (!canceled && scrubbing != null && scrubbing == player && playable) player.seekTo(position);
                updateTime();
                armHide();
            }
        });
    }

    void setAccountActionsVisible(boolean visible) {
        int visibility = visible ? VISIBLE : GONE;
        actionButtons[Action.LIKE.ordinal()].setVisibility(visibility);
        actionButtons[Action.SAVE.ordinal()].setVisibility(visibility);
    }

    ImageButton subscriptionButton() { return actionButtons[Action.SUBSCRIBE.ordinal()]; }

    void bindPortraitAccountActions(View actions, FrameLayout fallback) {
        portraitAccountActions = actions;
        accountActionsFallback = fallback;
    }

    void placePortraitAccountActions(boolean inline) {
        View actions = portraitAccountActions;
        ViewGroup destination = inline ? portraitActions : accountActionsFallback;
        if (actions.getParent() != destination) {
            if (actions.getParent() instanceof ViewGroup oldParent) oldParent.removeView(actions);
            if (inline) portraitActions.addView(actions, new LinearLayout.LayoutParams(-2, target));
            else accountActionsFallback.addView(actions, new FrameLayout.LayoutParams(-2, -2, Gravity.END));
        }
        paintVisibility();
    }

    private boolean hasInlineAccountActions() {
        return portraitAccountActions != null && portraitAccountActions.getParent() == portraitActions
                && portraitAccountActions.getVisibility() == VISIBLE;
    }

    void paintAccountActions(PhoneTheme.Palette p, Boolean liked, Boolean saved, boolean liking, boolean saving) {
        PlaybackAccountActions.paintIcon(actionButtons[Action.LIKE.ordinal()], likeGlyph, Color.WHITE, p, false, liked, liking);
        PlaybackAccountActions.paintIcon(actionButtons[Action.SAVE.ordinal()], saveGlyph, Color.WHITE, p, true, saved, saving);
    }

    void focusAccountLike() {
        var button = actionButtons[Action.LIKE.ordinal()];
        if (button.getVisibility() == VISIBLE) {
            setControls(true);
            button.requestFocus();
        }
    }

    private void paintPalette() {
        if (theme == null) return;
        var p = theme.current();
        boolean docked = usesDock();
        seek.palette(p.accent, docked ? 0xff807781 : p.border);
        time.setTextColor(Color.WHITE);
        PhoneTheme.styleAction(chapter, p, false);
        fullscreen.setBackground(ripple(!docked));
        for (Action action : WINDOWED_ACTIONS) {
            actionButtons[action.ordinal()].setImageTintList(ColorStateList.valueOf(docked ? Color.WHITE : p.text));
        }
    }

    private LinearLayout layout(boolean vertical, int gravity) {
        var layout = new LinearLayout(getContext());
        layout.setOrientation(vertical ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
        layout.setGravity(gravity);
        layout.setBaselineAligned(false);
        return layout;
    }

    private ImageButton button(int icon, int label, String tag, boolean round) {
        var view = new ImageButton(getContext());
        view.setImageResource(icon);
        view.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        view.setScaleType(android.widget.ImageView.ScaleType.FIT_CENTER);
        int inset = dp(round ? 12 : 14);
        view.setPadding(inset, inset, inset, inset);
        view.setBackground(ripple(round));
        describe(view, label);
        view.setTag(tag);
        view.setFocusable(true);
        return view;
    }

    private static RippleDrawable ripple(boolean round) {
        GradientDrawable mask = new GradientDrawable();
        mask.setColor(Color.WHITE);
        mask.setShape(round ? GradientDrawable.OVAL : GradientDrawable.RECTANGLE);
        GradientDrawable fill = null;
        if (round) {
            fill = new GradientDrawable();
            fill.setShape(GradientDrawable.OVAL);
            fill.setColor(0xcf0d0a0d);
        }
        return new RippleDrawable(ColorStateList.valueOf(0x50ffffff), fill, mask);
    }

    private void describe(View view, int label) {
        CharSequence text = getContext().getText(label);
        view.setContentDescription(text);
        view.setTooltipText(text);
    }

    void setSession(Player player, boolean active, boolean full, boolean failed) {
        updateOrientation();
        boolean replaced = this.player != player || this.active != active || this.full != full;
        if (replaced) { scrubOwner = null; seek.preview(null); shown = true; playable = false; removeCallbacks(endFeedback); feedback = false; }
        this.player = player;
        this.active = active;
        if (this.failed != failed) requestLayout();
        this.failed = failed;
        if (this.full != full) {
            boolean wasDocked = usesDock();
            this.full = full;
            var size = (LinearLayout.LayoutParams) getLayoutParams();
            size.height = full ? 0 : LayoutParams.WRAP_CONTENT;
            size.weight = full ? 1 : 0;
            setLayoutParams(size);
            fullscreen.setImageResource(full ? R.drawable.player_exit_fullscreen : R.drawable.player_fullscreen);
            describe(fullscreen, full ? R.string.player_exit_fullscreen : R.string.player_fullscreen);
            if (wasDocked != usesDock()) {
                arrange(usesDock());
                paintPalette();
            }
        }
        refresh();
        if (replaced) armHide();
    }

    void setViewportHeight(int height) {
        if (viewportHeight == height) return;
        viewportHeight = height;
        if (landscape && !full) requestLayout();
    }

    private void bindSponsorAction(PhoneTheme theme) {
        var subtitles = stage.getSubtitleView();
        if (subtitles != null) subtitleBottomPadding = subtitles.getPaddingBottom();
        sponsorAction = new Button(getContext());
        sponsorAction.setTag("sponsorBlockAction");
        sponsorAction.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        sponsorAction.setAllCaps(false);
        sponsorAction.setSingleLine();
        sponsorAction.setEllipsize(TextUtils.TruncateAt.END);
        sponsorAction.setMinWidth(target);
        sponsorAction.setMinHeight(target);
        sponsorAction.setTextSize(14);
        sponsorAction.setPaddingRelative(dp(14), dp(6), dp(14), dp(6));
        sponsorAction.setCompoundDrawablePadding(dp(7));
        sponsorAction.setStateListAnimator(null);
        theme.bind(sponsorAction, p -> {
            sponsorAction.setTextColor(p.text);
            sponsorAction.setCompoundDrawableTintList(ColorStateList.valueOf(p.text));
            var focused = PhoneTheme.shape(sponsorAction, p.surface, p.accent, 2);
            var normal = PhoneTheme.shape(sponsorAction, p.surface, p.border, 1);
            focused.setCornerRadius(dp(100));
            normal.setCornerRadius(dp(100));
            var background = new StateListDrawable();
            background.addState(new int[]{android.R.attr.state_focused}, focused);
            background.addState(new int[0], normal);
            sponsorAction.setBackground(new RippleDrawable(ColorStateList.valueOf(0x44ffffff), background, null));
        });
        sponsorAction.setVisibility(GONE);
        var params = new LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.RIGHT);
        params.leftMargin = params.rightMargin = dp(8);
        addView(sponsorAction, params);
    }

    void showSponsorAction(SponsorBlock.Category category, long undoUntil, Runnable action) {
        removeCallbacks(fadeSponsorUndo);
        sponsorUndoUntil = undoUntil;
        sponsorAction.setAlpha(1f);
        sponsorAction.setOnClickListener(action == null ? null : v -> action.run());
        if (category == null) {
            sponsorAction.setVisibility(GONE);
            reserveSubtitleSpace(0);
            return;
        }
        boolean undo = undoUntil != 0;
        sponsorAction.setText(undo ? R.string.sponsor_block_undo : switch (category) {
            case SPONSOR -> R.string.sponsor_block_skip_sponsor;
            case INTRO -> R.string.sponsor_block_skip_intro;
            case OUTRO -> R.string.sponsor_block_skip_outro;
            case SELFPROMO -> R.string.sponsor_block_skip_selfpromo;
            case INTERACTION -> R.string.sponsor_block_skip_interaction;
            case PREVIEW -> R.string.sponsor_block_skip_preview;
            case FILLER -> R.string.sponsor_block_skip_filler;
            case MUSIC_OFFTOPIC -> R.string.sponsor_block_skip_music_offtopic;
        });
        sponsorAction.setCompoundDrawablesRelativeWithIntrinsicBounds(
                undo ? R.drawable.player_undo_skip : R.drawable.player_skip_segment, 0, 0, 0);
        sponsorAction.setVisibility(VISIBLE);
        if (undo) updateSponsorUndoOpacity();
    }

    private void updateSponsorUndoOpacity() {
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        long remaining = sponsorUndoUntil - SystemClock.uptimeMillis();
        sponsorAction.setAlpha(Math.max(0f, Math.min(1f, (float) remaining / SponsorBlockPlayback.UNDO_MS)));
        if (remaining > 0) postOnAnimation(fadeSponsorUndo);
        else {
            sponsorAction.setVisibility(GONE);
            reserveSubtitleSpace(0);
        }
    }

    private void reserveSubtitleSpace(int bottom) {
        var subtitles = stage.getSubtitleView();
        if (subtitles != null && subtitles.getPaddingBottom() != subtitleBottomPadding + bottom) {
            subtitles.setPadding(subtitles.getPaddingLeft(), subtitles.getPaddingTop(),
                    subtitles.getPaddingRight(), subtitleBottomPadding + bottom);
        }
    }

    private void layoutSponsorAction() {
        if (sponsorAction == null || sponsorAction.getVisibility() != VISIBLE) return;
        int gap = dp(8);
        int right = sponsorActionRight(stage.getRight());
        int left = right - sponsorAction.getMeasuredWidth();
        // While playing, leave the fullscreen target's row reserved even after it fades.
        // A pending tap on Skip or Undo must not miss because the chrome timed out.
        int bottom = dock.getTop() - gap;
        if (sponsorBesideFullscreen) {
            int seekTop = dock.getTop() + seek.getTop();
            int rowCenter = dock.getTop() + row.getTop() + row.getHeight() / 2;
            bottom = Math.min(seekTop, rowCenter + sponsorAction.getMeasuredHeight() / 2);
        }
        int top = bottom - sponsorAction.getMeasuredHeight();
        boolean besideCorner = usesDock() && top < corner.getBottom();
        if (besideCorner) {
            // A short docked stage has room beside the corner controls, not another right-aligned row.
            int budget = Math.max(0, corner.getLeft() - 2 * gap);
            sponsorAction.measure(MeasureSpec.makeMeasureSpec(budget, MeasureSpec.AT_MOST),
                    MeasureSpec.makeMeasureSpec(target, MeasureSpec.EXACTLY));
            left = gap;
            right = left + sponsorAction.getMeasuredWidth();
            top = stage.getTop();
            bottom = top + sponsorAction.getMeasuredHeight();
        }
        if (inPortraitPlayer() && top < center.getBottom() && bottom > center.getTop()
                && left < center.getRight() && right > center.getLeft()) {
            // On compact portrait pictures the two rows can meet. Keep the transport targets above the action.
            int y = Math.max(stage.getTop(), top - gap - center.getHeight());
            center.layout(center.getLeft(), y, center.getRight(), y + center.getHeight());
        }
        sponsorAction.layout(left, top, right, bottom);
        var subtitles = stage.getSubtitleView();
        if (besideCorner) reserveSubtitleSpace(0);
        else if (subtitles != null) {
            // The subtitle viewport is inside the aspect-fitted content frame, not the whole stage.
            subtitleBounds.set(0, 0, subtitles.getWidth(), subtitles.getHeight());
            stage.offsetDescendantRectToMyCoords(subtitles, subtitleBounds);
            int covered = stage.getTop() + subtitleBounds.bottom - top + gap;
            reserveSubtitleSpace(Math.min(subtitles.getHeight(), Math.max(0, covered)));
        }
    }

    private int sponsorActionRight(int pictureRight) {
        return pictureRight - dp(8) - (sponsorBesideFullscreen ? target : 0);
    }

    boolean isScrubbing() { return scrubOwner != null; }

    void setSponsorSegments(List<SponsorBlock.Segment> segments) { seek.sponsorSegments(segments); }

    void setChapters(List<VideoChapters.Chapter> next) {
        if (chapters.equals(next)) return;
        chapters = next;
        seek.chapters(next);
        currentChapter = null;
        updateTime();
        paintVisibility();
    }

    boolean canChooseChapter() {
        return active && playable && !full && !landscape && !failed && !chapters.isEmpty() && seek.isEnabled()
                && chapters.get(chapters.size() - 1).startMs() < duration();
    }

    void focusChapter() { if (canChooseChapter() && !isInTouchMode()) chapter.requestFocus(); }

    void setChaptersExpanded(boolean expanded) { chapter.setSelected(expanded); }

    private static void place(LinearLayout parent, View child, int width, int height, float weight) {
        if (child.getParent() instanceof ViewGroup old) old.removeView(child);
        parent.addView(child, new LinearLayout.LayoutParams(width, height, weight));
    }

    private void arrange(boolean docked) {
        primary.removeAllViews();
        row.removeAllViews();
        overflowRow.removeAllViews();
        portraitTransport.removeAllViews();
        for (Action action : WINDOWED_ACTIONS) portraitActions.removeView(actionButtons[action.ordinal()]);
        corner.removeAllViews();
        first.removeAllViews();
        second.removeAllViews();
        if (buttons.getParent() instanceof ViewGroup parent) parent.removeView(buttons);
        columns = 0;
        dockLayout = null;
        dock.removeView(seek);
        dock.addView(seek, docked ? 0 : 1);
        row.addView(primary, new LinearLayout.LayoutParams(0, target, 1));
        if (docked) {
            time.setMaxWidth(Integer.MAX_VALUE);
            place(primary, dockPlay, target, target, 0);
            place(primary, volume, target, target, 0);
            place(primary, time, 0, -2, 1);
            place(corner, progress, target, target, 0);
            place(corner, close, target, target, 0);
            dock.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x18000000, 0xfa000000}));
            dock.addView(buttons, new LinearLayout.LayoutParams(-2, -2));
        } else {
            place(primary, time, -2, -2, 0);
            place(row, fullscreen, target, target, 0);
            place(corner, progress, target, target, 0);
            place(corner, close, target, target, 0);
            portraitTransport.addView(chapterSlot);
            portraitTransport.addView(portraitActionScroll);
            for (Action action : WINDOWED_ACTIONS) place(portraitActions, actionButtons[action.ordinal()], target, target, 0);
            if (portraitAccountActions != null && portraitAccountActions.getParent() == portraitActions)
                portraitAccountActions.bringToFront();
            fitPortraitTransport(getWidth());
            dock.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0, 0x90000000}));
        }
    }

    private void flashCenterTransport() {
        removeCallbacks(endFeedback);
        feedback = true;
        paintVisibility();
        postDelayed(endFeedback, 420);
    }

    private void updateOrientation() {
        boolean next = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        if (landscape != next) {
            boolean wasDocked = usesDock();
            landscape = next;
            if (wasDocked != usesDock()) {
                shown = true;
                arrange(usesDock());
                paintPalette();
            }
        }
    }

    @Override protected void onConfigurationChanged(Configuration configuration) {
        super.onConfigurationChanged(configuration);
        updateOrientation();
        paintVisibility();
        requestLayout();
        armHide();
    }

    void refresh() {
        boolean before = playable;
        playable = player != null && player.getPlayerError() == null && player.getDuration() != C.TIME_UNSET
                && (player.getPlaybackState() == Player.STATE_READY || player.getPlaybackState() == Player.STATE_ENDED
                    || (before && player.getPlaybackState() == Player.STATE_BUFFERING));
        if (before != playable) requestLayout();
        boolean pause = player != null && player.getPlayWhenReady() && player.getPlaybackState() != Player.STATE_ENDED;
        for (ImageButton button : new ImageButton[]{play, dockPlay}) {
            button.setImageResource(pause ? PAUSE : PLAY);
            describe(button, pause ? R.string.nav_pause : R.string.nav_play);
        }
        rewind.setEnabled(player != null && player.isCommandAvailable(Player.COMMAND_SEEK_BACK));
        forward.setEnabled(player != null && player.isCommandAvailable(Player.COMMAND_SEEK_FORWARD));
        seek.setEnabled(player != null && player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM));
        if (!pause || inPortraitPlayer() && !playable) shown = true;
        paintVisibility();
        updateTime();
    }

    void armHide() {
        removeCallbacks(hide);
        if (active && shown && playable && player.isPlaying()) postDelayed(hide, 3200);
    }

    private void setControls(boolean visible) {
        shown = visible;
        if (!visible && inPortraitPlayer()) fadePortraitChrome();
        paintVisibility();
        updateTime();
        armHide();
    }

    boolean usesDock() { return full || landscape; }

    private boolean inPortraitPlayer() { return !usesDock(); }

    private boolean portraitChromeVisible() { return shown || fadingPortraitChrome; }

    private void fadePortraitChrome() {
        if (!ValueAnimator.areAnimatorsEnabled()) return;
        fadingPortraitChrome = true;
        fullscreen.animate().alpha(0f).setDuration(200).start();
        corner.animate().alpha(0f).setDuration(200).withEndAction(() -> {
            fadingPortraitChrome = false;
            paintVisibility();
        }).start();
    }

    private void resetPortraitFade() {
        if (!fadingPortraitChrome && corner.getAlpha() == 1f && fullscreen.getAlpha() == 1f) return;
        corner.animate().cancel();
        fullscreen.animate().cancel();
        fadingPortraitChrome = false;
        corner.setAlpha(1f);
        fullscreen.setAlpha(1f);
    }

    private void paintVisibility() {
        boolean portrait = inPortraitPlayer();
        boolean playing = player != null && player.getPlayWhenReady() && player.getPlaybackState() != Player.STATE_ENDED;
        boolean quiet = portrait && playing;
        if (shown || !active || !portrait) resetPortraitFade();
        boolean inlineSponsor = active && portrait && playable && !quiet;
        if (sponsorBesideFullscreen != inlineSponsor) {
            sponsorBesideFullscreen = inlineSponsor;
            if (sponsorAction != null && sponsorAction.isShown()) requestLayout();
        }
        if (stage != null) {
            stage.setClickable(active && playable);
            stage.setContentDescription(active && playable ? play.getContentDescription() : null);
        }
        center.setVisibility(active && playable && (portrait || shown) && (!playing || feedback || center.hasFocus())
                ? VISIBLE : INVISIBLE);
        dock.setVisibility(active && (portrait || playable && shown) ? VISIBLE : INVISIBLE);
        boolean chromeVisible = !portrait || portraitChromeVisible();
        corner.setVisibility(!active ? GONE : chromeVisible ? VISIBLE : INVISIBLE);
        close.setVisibility(full ? GONE : VISIBLE);
        progress.setVisibility(!portrait && !shown && playable ? INVISIBLE : VISIBLE);
        fullscreen.setVisibility(chromeVisible ? VISIBLE : INVISIBLE);
        seek.setVisibility(playable ? VISIBLE : GONE);
        row.setVisibility(playable ? VISIBLE : GONE);
        time.setVisibility(quiet ? INVISIBLE : VISIBLE);
        portraitTransport.setVisibility(active && portrait && (playable || hasInlineAccountActions()) ? VISIBLE : GONE);
        for (Action action : WINDOWED_ACTIONS) {
            actionButtons[action.ordinal()].setVisibility(!portrait || playable ? VISIBLE : GONE);
        }
        chapter.setVisibility(canChooseChapter() ? VISIBLE : INVISIBLE);
        chapterSlot.setVisibility(splitPortraitTransport && chapter.getVisibility() != VISIBLE ? GONE : VISIBLE);
    }

    private long duration() { return player == null ? C.TIME_UNSET : player.getDuration(); }

    void setCaptionContent(PublicCaptions.Timeline timeline, int message, int state) {
        boolean reserveChanged = reservesCaptionSpace() != (timeline != null || message != 0);
        captionTimeline = timeline;
        captionMessage = message;
        if (reserveChanged) requestLayout();
        var button = actionButtons[Action.CAPTIONS.ordinal()];
        button.setForeground(timeline == null ? null : captionUnderline);
        androidx.core.view.ViewCompat.setStateDescription(button, state == 0 ? null : getContext().getText(state));
        updateTime();
    }

    private boolean reservesCaptionSpace() { return captionTimeline != null || captionMessage != 0; }

    private void updateCaptionText() {
        String value = null;
        if (active && playable && player != null) {
            if (captionMessage != 0) value = getContext().getString(captionMessage);
            else if (captionTimeline != null && player.getPlaybackState() != Player.STATE_ENDED)
                value = captionTimeline.textAt(player.getCurrentPosition());
        }
        if (!Objects.equals(value, captionText.length() == 0 ? null : captionText.getText().toString()))
            captionText.setText(value);
        captionText.setVisibility(value == null ? GONE : VISIBLE);
    }

    private void updateTime() {
        removeCallbacks(tick);
        updateCaptionText();
        boolean captionTick = active && playable && captionTimeline != null && player != null && player.isPlaying();
        if (captionTick) postDelayed(tick, 60);
        if (!active || !playable || usesDock() && !shown || player == null) return;
        long duration = duration();
        seek.setDuration(duration);
        if (scrubOwner == null) {
            long position = player.getCurrentPosition();
            seek.setPosition(position);
            seek.setBufferedPosition(player.getBufferedPosition());
            paintTime(position, duration);
            updateChapter(position, duration);
        }
        if (!captionTick && player.isPlaying()) postDelayed(tick, 250);
    }

    private void updateChapter(long position, long duration) {
        var next = VideoChapters.at(chapters, Math.min(position, duration) / 1000d);
        if (Objects.equals(currentChapter, next)) return;
        currentChapter = next;
        chapter.setText(next == null ? null : next.title() + "  ›");
        chapter.setContentDescription(next == null ? null : getContext().getString(R.string.player_chapter_action, next.title()));
        if (chapterChanged != null) chapterChanged.accept(next);
    }

    private void paintTime(long position, long duration) {
        String value = getContext().getString(R.string.player_time_pair, format(position), format(duration));
        if (!value.contentEquals(time.getText())) time.setText(value);
    }

    static String format(long ms) {
        if (ms == C.TIME_UNSET) return "–:––";
        long seconds = ms / 1000;
        return seconds >= 3600 ? String.format(Locale.getDefault(), "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.getDefault(), "%d:%02d", seconds / 60, seconds % 60);
    }

    private enum DockLayout { INLINE, WRAPPED, SCROLLING }
    private int columns;
    private int dockActionCount;
    private DockLayout dockLayout;

    private void fitDock(int width, int height) {
        ImageButton subscribe = subscriptionButton();
        boolean showSubscribe = subscribe.getVisibility() != GONE;
        // Retain the existing dock breakpoints without Subscribe, including the compact caption band.
        int count = ACTIONS.length - (showSubscribe ? 0 : 1);
        int next = width >= count * target ? count : showSubscribe ? Math.max(4, width / target) : 4;
        boolean inline = width >= count * target + dp(175);
        int wrappedRows = count <= next ? 2 : 3;
        // Keep a separate band above the dock for corner controls and up to three lines of captions.
        int captionBand = 0;
        if (reservesCaptionSpace()) {
            captionBand = captionHeight(3) + dp(8);
            if (sponsorAction != null && sponsorAction.getVisibility() == VISIBLE) {
                sponsorAction.measure(MeasureSpec.makeMeasureSpec(Math.max(0, width - dp(16)), MeasureSpec.AT_MOST),
                        MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
                captionBand += sponsorAction.getMeasuredHeight() + dp(8);
            }
        }
        int overhead = Math.max(target, captionBand);
        boolean scrolling = width < 4 * target || count > 2 * next
                || !inline && height < dp(24) + wrappedRows * target + overhead;
        DockLayout layout = inline ? DockLayout.INLINE : scrolling ? DockLayout.SCROLLING : DockLayout.WRAPPED;
        if (scrolling) next = count;
        if (columns == next && dockLayout == layout && dockActionCount == count) return;
        View focused = dock.findFocus();
        columns = next;
        dockActionCount = count;
        dockLayout = layout;
        first.removeAllViews();
        second.removeAllViews();
        int slot = 0;
        for (ImageButton button : actionButtons) {
            (slot < columns ? first : second).addView(button, new LinearLayout.LayoutParams(target, target));
            if (button != subscribe || showSubscribe) slot++;
        }
        second.setVisibility(columns == count ? GONE : VISIBLE);
        if (layout == DockLayout.SCROLLING) {
            place(overflowRow, primary, dp(175), target, 0);
            place(overflowRow, buttons, -2, target, 0);
            if (overflow.getParent() == null) place(row, overflow, -1, target, 0);
        } else {
            row.removeView(overflow);
            place(row, primary, 0, target, 1);
            place(layout == DockLayout.INLINE ? row : dock, buttons, -2, -2, 0);
        }
        // Reflow and inset changes can reparent the currently focused action. Let its new parent reveal it.
        if (focused != null) focused.requestFocus();
    }

    private void fitPortraitTransport(int width) {
        int actionCount = playable ? WINDOWED_ACTIONS.length : 0;
        if (hasInlineAccountActions() && portraitAccountActions instanceof ViewGroup accounts) {
            for (int i = 0; i < accounts.getChildCount(); i++) {
                if (accounts.getChildAt(i).getVisibility() != GONE) actionCount++;
            }
        }
        int actionWidth = actionCount * target;
        int padding = Math.min(dp(12), Math.max(0, (width - actionWidth) / 2));
        boolean split = width < actionWidth + 2 * padding + dp(96);
        if (portraitTransport.getPaddingLeft() != padding) portraitTransport.setPadding(padding, 0, padding, 0);
        var actionsSize = (LinearLayout.LayoutParams) portraitActionScroll.getLayoutParams();
        if (actionsSize.height != target || splitPortraitTransport != split) {
            splitPortraitTransport = split;
            portraitTransport.setOrientation(split ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            chapterSlot.setLayoutParams(new LinearLayout.LayoutParams(split ? -1 : 0, target, split ? 0 : 1));
            portraitActionScroll.setLayoutParams(new LinearLayout.LayoutParams(split ? -1 : -2, target));
        }
        chapterSlot.setVisibility(split && chapter.getVisibility() != VISIBLE ? GONE : VISIBLE);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        if (usesDock()) {
            if (!full && viewportHeight > 0) {
                // The scroll viewport excludes bars and cutouts. Keep recovery visible after a failed open.
                int height = failed ? Math.min(viewportHeight, Math.max(dp(128), viewportHeight - dp(160))) : viewportHeight;
                heightSpec = MeasureSpec.makeMeasureSpec(height, MeasureSpec.EXACTLY);
            }
            fitDock(width, MeasureSpec.getMode(heightSpec) == MeasureSpec.UNSPECIFIED
                    ? Integer.MAX_VALUE : MeasureSpec.getSize(heightSpec));
            super.onMeasure(widthSpec, heightSpec);
        } else if (stage != null) {
            float aspect = 16f / 9f;
            if (player != null) {
                var video = player.getVideoSize();
                if (video.width > 0 && video.height > 0) aspect = video.width * video.pixelWidthHeightRatio / video.height;
            }
            boolean sponsorVisible = sponsorAction != null && sponsorAction.getVisibility() == VISIBLE;
            int picture = Math.max(dp(sponsorVisible ? 176 : 128), Math.min(Math.round(width / aspect), dp(380)));
            int below = 0;
            if (portraitTransport.getVisibility() == VISIBLE) {
                fitPortraitTransport(width);
                below = splitPortraitTransport && chapterSlot.getVisibility() == VISIBLE ? 2 * target : target;
            }
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(picture + below, MeasureSpec.EXACTLY));
            measurePortraitDock(width, sponsorVisible);
            int minimum = sponsorVisible ? sponsorPictureMinimum(width) : 0;
            if (reservesCaptionSpace()) minimum = Math.max(minimum, captionPictureMinimum(sponsorVisible));
            if (picture < minimum) {
                picture = minimum;
                super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(picture + below, MeasureSpec.EXACTLY));
                measurePortraitDock(width, sponsorVisible);
            }
            stage.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(picture, MeasureSpec.EXACTLY));
        } else super.onMeasure(widthSpec, heightSpec);
    }

    private int captionPictureMinimum(boolean sponsorVisible) {
        int lowerControls = dock.getMeasuredHeight() + dp(16)
                + (sponsorVisible ? sponsorAction.getMeasuredHeight() + dp(8) : 0);
        // The center transport occupies half its height below the midpoint. Keep two full lines below it.
        return center.getMeasuredHeight() + 2 * (captionHeight(2) + lowerControls);
    }

    private int captionHeight(int lines) {
        var font = captionText.getPaint().getFontMetricsInt();
        return (lines - 1) * captionText.getLineHeight() + font.bottom - font.top
                + captionText.getCompoundPaddingTop() + captionText.getCompoundPaddingBottom();
    }

    private void measurePortraitDock(int pictureWidth, boolean sponsorVisible) {
        int naturalHeight = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        int budget = Math.max(0, pictureWidth - dp(16) - target);
        if (sponsorVisible) sponsorAction.measure(
                MeasureSpec.makeMeasureSpec(budget, MeasureSpec.AT_MOST), naturalHeight);
        int timeWidth = sponsorVisible && sponsorBesideFullscreen ? budget - sponsorAction.getMeasuredWidth() : Integer.MAX_VALUE;
        if (time.getMaxWidth() != timeWidth) time.setMaxWidth(timeWidth);
        dock.measure(MeasureSpec.makeMeasureSpec(pictureWidth, MeasureSpec.EXACTLY), naturalHeight);
    }

    private int sponsorPictureMinimum(int width) {
        int gap = dp(8);
        int centerLeft = (width - center.getMeasuredWidth()) / 2;
        int centerRight = centerLeft + center.getMeasuredWidth();
        int actionRight = sponsorActionRight(width);
        if (actionRight <= centerLeft || actionRight - sponsorAction.getMeasuredWidth() >= centerRight) return 0;
        // Where both groups cross the transport's horizontal span, reserve separate vertical rows.
        int cornerRow = width - corner.getMeasuredWidth() < centerRight ? corner.getMeasuredHeight() + gap : 0;
        return cornerRow + center.getMeasuredHeight() + gap + sponsorAction.getMeasuredHeight() + gap
                + dock.getMeasuredHeight();
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (stage == null || !active) return;
        int width = right - left;
        if (inPortraitPlayer()) {
            int picture = stage.getMeasuredHeight();
            stage.layout(0, 0, width, picture);
            dock.layout(0, picture - dock.getMeasuredHeight(), width, picture);
            corner.layout(width - corner.getMeasuredWidth(), 0, width, corner.getMeasuredHeight());
            int x = (width - center.getMeasuredWidth()) / 2, y = (picture - center.getMeasuredHeight()) / 2;
            center.layout(x, y, x + center.getMeasuredWidth(), y + center.getMeasuredHeight());
            if (portraitTransport.getVisibility() == VISIBLE) {
                portraitTransport.layout(0, picture, width, picture + portraitTransport.getMeasuredHeight());
            }
            View loading = findViewById(R.id.loading_video);
            if (loading.getVisibility() == VISIBLE) {
                int textX = (width - loading.getMeasuredWidth()) / 2;
                int textY = Math.max(0, (picture - loading.getMeasuredHeight()) / 2);
                loading.layout(textX, textY, textX + loading.getMeasuredWidth(), textY + loading.getMeasuredHeight());
            }
        }
        layoutSponsorAction();
        layoutCaptionText();
        if (usesDock()) layoutDockedCenter();
    }

    private boolean crossesCenter(View view) {
        return view.getVisibility() == VISIBLE && view.getLeft() < center.getRight()
                && view.getRight() > center.getLeft();
    }

    private void layoutDockedCenter() {
        int top = crossesCenter(corner) ? corner.getBottom() : stage.getTop();
        int bottom = dock.getTop();
        if (sponsorAction != null && crossesCenter(sponsorAction)) {
            // SponsorBlock uses the larger band beside the corner or above the dock.
            int above = sponsorAction.getTop() - top;
            int below = bottom - sponsorAction.getBottom();
            if (above > 0 && above >= below) bottom = Math.min(bottom, sponsorAction.getTop());
            else if (below > 0) top = Math.max(top, sponsorAction.getBottom());
        }
        int height = center.getHeight();
        int y = positionCenter(top, bottom, height);
        if (crossesCenter(captionText) && y < captionText.getBottom() && y + height > captionText.getTop()) {
            int above = captionText.getTop() - top;
            int below = bottom - captionText.getBottom();
            if (above >= below && above > 0) y = positionCenter(top, captionText.getTop(), height);
            else if (below > 0) y = positionCenter(captionText.getBottom(), bottom, height);
        }
        center.layout(center.getLeft(), y, center.getRight(), y + height);
    }

    private int positionCenter(int top, int bottom, int height) {
        // If the lane is shorter than the buttons, keep their tap centers in the unobstructed band.
        return bottom - top >= height ? Math.max(top, Math.min(center.getTop(), bottom - height))
                : Math.max(0, (top + bottom - height) / 2);
    }

    private void layoutCaptionText() {
        if (captionText.getVisibility() != VISIBLE) return;
        int gap = dp(8);
        int bottom = dock.getTop() - gap;
        boolean sponsorVisible = sponsorAction != null && sponsorAction.getVisibility() == VISIBLE;
        if (sponsorVisible && sponsorAction.getTop() >= stage.getTop() + gap)
            bottom = Math.min(bottom, sponsorAction.getTop() - gap);
        int top = stage.getTop();
        if (inPortraitPlayer()) top = center.getBottom() + gap;
        int maxHeight = Math.max(0, bottom - top);
        int maxWidth = Math.max(0, stage.getWidth() - 2 * gap);
        captionText.measure(MeasureSpec.makeMeasureSpec(maxWidth, MeasureSpec.AT_MOST),
                MeasureSpec.makeMeasureSpec(maxHeight, MeasureSpec.AT_MOST));
        int x = stage.getLeft() + (stage.getWidth() - captionText.getMeasuredWidth()) / 2;
        int y = Math.max(top, bottom - captionText.getMeasuredHeight());
        captionText.layout(x, y, x + captionText.getMeasuredWidth(), y + captionText.getMeasuredHeight());
    }

    @Override public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (hasWindowFocus) armHide();
        else removeCallbacks(hide);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        removeCallbacks(hide);
        removeCallbacks(endFeedback);
        removeCallbacks(fadeSponsorUndo);
        resetPortraitFade();
        super.onDetachedFromWindow();
    }

    private int dp(int value) { return PhoneTheme.dp(this, value); }
}
