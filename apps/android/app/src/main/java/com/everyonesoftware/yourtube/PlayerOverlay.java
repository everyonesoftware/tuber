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
    private final ImageButton play, rewind, forward, progress, close, fullscreen, volume, more;
    private final ImageButton[] actionButtons = new ImageButton[ACTIONS.length];
    private final ChapterTimeBar seek;
    private final TextView time;
    private final Button chapter;
    private Button sponsorAction;
    private int subtitleBottomPadding;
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
        more = button(R.drawable.player_more, R.string.player_more, "playerMore", false);
        portraitTransport = layout(false, Gravity.CENTER_VERTICAL);
        portraitTransport.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        portraitTransport.setPadding(dp(12), 0, dp(12), 0);
        chapterSlot = layout(false, Gravity.START | Gravity.CENTER_VERTICAL);
        portraitActions = layout(false, Gravity.END | Gravity.CENTER_VERTICAL);
        place(chapterSlot, chapter, -2, target, 0);
        chapter.setMaxWidth(dp(212));
        addView(portraitTransport, new LayoutParams(-1, LayoutParams.WRAP_CONTENT, Gravity.BOTTOM));
        addView(center, new LayoutParams(-2, -2, Gravity.CENTER));
        buttons = layout(true, Gravity.END);
        first = layout(false, Gravity.END);
        second = layout(false, Gravity.END);
        buttons.addView(first, new LinearLayout.LayoutParams(-2, -2));
        buttons.addView(second, new LinearLayout.LayoutParams(-2, -2));
        for (Action action : ACTIONS) actionButtons[action.ordinal()] = button(action.icon, action.label,
                "playerAction:" + action.key, false);
        fullscreen = actionButtons[Action.FULLSCREEN.ordinal()];
        addView(dock, new LayoutParams(-1, -2, Gravity.BOTTOM));

        corner = layout(false, Gravity.RIGHT);
        corner.setLayoutDirection(View.LAYOUT_DIRECTION_LTR);
        progress = button(R.drawable.player_menu, R.string.playback_progress_title, "playbackProgress", true);
        close = button(R.drawable.player_close, R.string.nav_close_player, "closePlayer", true);
        addView(corner, new LayoutParams(-2, -2, Gravity.TOP | Gravity.RIGHT));
        arrange(false);
        paintVisibility();
    }

    void bind(PlayerView stage, PhoneTheme theme, View.OnClickListener openProgress, Runnable closePlayer,
              Runnable togglePlay, Actions actions, Runnable openVolume, View.OnClickListener openMore,
              Runnable toggleChapters, Consumer<VideoChapters.Chapter> chapterChanged) {
        this.stage = stage;
        this.theme = theme;
        this.chapterChanged = chapterChanged;
        // XML inflation appends the video; move the existing chrome above it once.
        bringChildToFront(dock);
        bringChildToFront(center);
        bringChildToFront(portraitTransport);
        bringChildToFront(corner);
        bringChildToFront(findViewById(R.id.loading_video));
        bindSponsorAction(theme);
        stage.setOnClickListener(v -> {
            if (active && full) setControls(!shown);
            else if (active && playable) {
                if (inPortraitPlayer()) setControls(true);
                togglePlay.run();
                flashWindowTransport();
            }
        });
        theme.bind(this, p -> paintPalette());
        chapter.setOnClickListener(v -> toggleChapters.run());
        more.setOnClickListener(openMore);

        progress.setOnClickListener(v -> {
            if (inPortraitPlayer()) setControls(true);
            removeCallbacks(hide);
            openProgress.onClick(v);
        });
        close.setOnClickListener(v -> closePlayer.run());
        play.setOnClickListener(v -> { togglePlay.run(); flashWindowTransport(); armHide(); });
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

    private void paintPalette() {
        if (theme == null) return;
        var p = theme.current();
        seek.palette(p.accent, full ? 0xff807781 : p.border);
        time.setTextColor(Color.WHITE);
        PhoneTheme.styleAction(chapter, p, false);
        play.setImageTintList(ColorStateList.valueOf(Color.WHITE));
        play.setBackground(ripple(!full));
        for (ImageButton button : new ImageButton[]{rewind, forward, more, progress, close, fullscreen}) {
            button.setImageTintList(ColorStateList.valueOf(Color.WHITE));
            button.setBackground(ripple(!full || button == progress || button == close));
        }
        for (Action action : WINDOWED_ACTIONS) {
            actionButtons[action.ordinal()].setImageTintList(ColorStateList.valueOf(full ? Color.WHITE : p.text));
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
            this.full = full;
            var size = (LinearLayout.LayoutParams) getLayoutParams();
            size.height = full ? 0 : LayoutParams.WRAP_CONTENT;
            size.weight = full ? 1 : 0;
            setLayoutParams(size);
            fullscreen.setImageResource(full ? R.drawable.player_exit_fullscreen : R.drawable.player_fullscreen);
            describe(fullscreen, full ? R.string.player_exit_fullscreen : R.string.player_fullscreen);
            arrange(full);
            paintPalette();
        }
        refresh();
        if (replaced) armHide();
    }

    private void bindSponsorAction(PhoneTheme theme) {
        var subtitles = stage.getSubtitleView();
        if (subtitles != null) subtitleBottomPadding = subtitles.getPaddingBottom();
        sponsorAction = new Button(getContext());
        sponsorAction.setTag("sponsorBlockAction");
        sponsorAction.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        sponsorAction.setAllCaps(false);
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
        if (!full && top < center.getBottom() && bottom > center.getTop()
                && left < center.getRight() && right > center.getLeft()) {
            // On compact portrait pictures the two rows can meet. Keep the transport targets above the action.
            int y = Math.max(stage.getTop(), top - gap - center.getHeight());
            center.layout(center.getLeft(), y, center.getRight(), y + center.getHeight());
        }
        sponsorAction.layout(left, top, right, bottom);
        var subtitles = stage.getSubtitleView();
        if (subtitles != null) {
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

    private void arrange(boolean wide) {
        primary.removeAllViews();
        row.removeAllViews();
        portraitTransport.removeAllViews();
        portraitActions.removeAllViews();
        center.removeAllViews();
        corner.removeAllViews();
        first.removeAllViews();
        second.removeAllViews();
        if (buttons.getParent() instanceof ViewGroup parent) parent.removeView(buttons);
        columns = compact = 0;
        dock.removeView(seek);
        dock.addView(seek, wide ? 0 : 1);
        row.addView(primary, new LinearLayout.LayoutParams(0, target, 1));
        if (wide) {
            time.setMaxWidth(Integer.MAX_VALUE);
            place(primary, play, target, target, 0);
            place(primary, volume, target, target, 0);
            place(primary, time, 0, -2, 1);
            place(corner, progress, target, target, 0);
            place(corner, close, target, target, 0);
            dock.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x18000000, 0xfa000000}));
            dock.addView(buttons, new LinearLayout.LayoutParams(-2, -2));
        } else {
            place(primary, time, -2, -2, 0);
            place(row, fullscreen, target, target, 0);
            if (landscape) place(corner, more, target, target, 0);
            place(corner, progress, target, target, 0);
            place(corner, close, target, target, 0);
            place(center, rewind, target, target, 0);
            place(center, play, dp(60), dp(60), 0);
            place(center, forward, target, target, 0);
            portraitTransport.addView(chapterSlot);
            portraitTransport.addView(portraitActions);
            for (Action action : WINDOWED_ACTIONS) place(portraitActions, actionButtons[action.ordinal()], target, target, 0);
            fitPortraitTransport(getWidth());
            dock.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0, 0x90000000}));
        }
    }

    private void flashWindowTransport() {
        if (full) return;
        removeCallbacks(endFeedback);
        feedback = true;
        paintVisibility();
        postDelayed(endFeedback, 420);
    }

    private void updateOrientation() {
        boolean next = getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
        if (landscape != next) {
            landscape = next;
            if (!full) { shown = true; arrange(false); }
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
        play.setImageResource(pause ? PAUSE : PLAY);
        describe(play, pause ? R.string.nav_pause : R.string.nav_play);
        rewind.setEnabled(player != null && player.isCommandAvailable(Player.COMMAND_SEEK_BACK));
        forward.setEnabled(player != null && player.isCommandAvailable(Player.COMMAND_SEEK_FORWARD));
        seek.setEnabled(player != null && player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM));
        if (!pause || inPortraitPlayer() && !playable) shown = true;
        paintVisibility();
        updateTime();
    }

    void armHide() {
        removeCallbacks(hide);
        if (active && (full || inPortraitPlayer()) && shown && playable && player.isPlaying()) postDelayed(hide, 3200);
    }

    private void setControls(boolean visible) {
        shown = visible;
        if (!visible && inPortraitPlayer()) fadePortraitChrome();
        paintVisibility();
        updateTime();
        armHide();
    }

    private boolean inPortraitPlayer() { return !full && !landscape; }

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
        boolean quiet = !full && player != null && player.getPlayWhenReady() && player.getPlaybackState() != Player.STATE_ENDED;
        boolean portrait = inPortraitPlayer();
        if (shown || !active || !portrait) resetPortraitFade();
        boolean inlineSponsor = active && portrait && playable && !quiet;
        if (sponsorBesideFullscreen != inlineSponsor) {
            sponsorBesideFullscreen = inlineSponsor;
            if (sponsorAction != null && sponsorAction.isShown()) requestLayout();
        }
        if (stage != null) {
            stage.setClickable(active && (full || playable));
            stage.setContentDescription(!active ? null : full ? getContext().getText(R.string.player_toggle_controls)
                    : playable ? play.getContentDescription() : null);
        }
        center.setVisibility(!full && active && playable && (!quiet || feedback || center.hasFocus()) ? VISIBLE : INVISIBLE);
        dock.setVisibility(active && (!full || playable && shown) ? VISIBLE : INVISIBLE);
        boolean chromeVisible = !portrait || portraitChromeVisible();
        corner.setVisibility(!active ? GONE : chromeVisible ? VISIBLE : INVISIBLE);
        progress.setVisibility(full && !shown ? INVISIBLE : VISIBLE);
        fullscreen.setVisibility(chromeVisible ? VISIBLE : INVISIBLE);
        seek.setVisibility(playable ? VISIBLE : GONE);
        row.setVisibility(playable ? VISIBLE : GONE);
        time.setVisibility(quiet ? INVISIBLE : VISIBLE);
        portraitTransport.setVisibility(active && !full && !landscape && playable ? VISIBLE : GONE);
        chapter.setVisibility(canChooseChapter() ? VISIBLE : INVISIBLE);
        chapterSlot.setVisibility(splitPortraitTransport && chapter.getVisibility() != VISIBLE ? GONE : VISIBLE);
    }

    private long duration() { return player == null ? C.TIME_UNSET : player.getDuration(); }
    private void updateTime() {
        removeCallbacks(tick);
        if (!active || !playable || full && !shown || player == null) return;
        long duration = duration();
        seek.setDuration(duration);
        if (scrubOwner == null) {
            long position = player.getCurrentPosition();
            seek.setPosition(position);
            seek.setBufferedPosition(player.getBufferedPosition());
            paintTime(position, duration);
            updateChapter(position, duration);
        }
        if (player.isPlaying()) postDelayed(tick, 250);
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

    private int columns, compact;
    private void fitDock(int width) {
        int next = width >= 8 * target ? 8 : 4;
        int beside = full && width >= 8 * target + dp(175) ? 1 : 0;
        if (columns == next && compact == beside) return;
        columns = next;
        compact = beside;
        first.removeAllViews();
        second.removeAllViews();
        for (int i = 0; i < ACTIONS.length; i++) {
            (i < columns ? first : second).addView(actionButtons[i], new LinearLayout.LayoutParams(target, target));
        }
        second.setVisibility(columns == ACTIONS.length ? GONE : VISIBLE);
        if (buttons.getParent() == row && beside == 0) {
            row.removeView(buttons);
            dock.addView(buttons, new LinearLayout.LayoutParams(-2, -2));
        } else if (buttons.getParent() == dock && beside == 1) {
            dock.removeView(buttons);
            row.addView(buttons, new LinearLayout.LayoutParams(-2, -2));
        }
    }

    private void fitPortraitTransport(int width) {
        int actionWidth = WINDOWED_ACTIONS.length * target;
        int padding = Math.min(dp(12), Math.max(0, (width - actionWidth) / 2));
        boolean split = width < actionWidth + 2 * padding + dp(96);
        if (portraitTransport.getPaddingLeft() != padding) portraitTransport.setPadding(padding, 0, padding, 0);
        if (chapterSlot.getLayoutParams().height != target || splitPortraitTransport != split) {
            splitPortraitTransport = split;
            portraitTransport.setOrientation(split ? LinearLayout.VERTICAL : LinearLayout.HORIZONTAL);
            chapterSlot.setLayoutParams(new LinearLayout.LayoutParams(split ? -1 : 0, target, split ? 0 : 1));
            portraitActions.setLayoutParams(new LinearLayout.LayoutParams(split ? -1 : -2, target));
        }
        chapterSlot.setVisibility(split && chapter.getVisibility() != VISIBLE ? GONE : VISIBLE);
    }

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        if (full) fitDock(width);
        if (!full && stage != null) {
            float aspect = 16f / 9f;
            if (player != null) {
                var video = player.getVideoSize();
                if (video.width > 0 && video.height > 0) aspect = video.width * video.pixelWidthHeightRatio / video.height;
            }
            int heightDp = getResources().getConfiguration().screenHeightDp;
            // A failed session needs room for its message and recovery buttons below the picture.
            int detailsSpace = failed ? 160 : 100;
            int limit = dp(landscape ? Math.max(128, heightDp - detailsSpace) : 380);
            boolean sponsorVisible = sponsorAction != null && sponsorAction.getVisibility() == VISIBLE;
            int picture = Math.max(dp(sponsorVisible ? 176 : 128), Math.min(Math.round(width / aspect), limit));
            int below = 0;
            if (portraitTransport.getVisibility() == VISIBLE) {
                fitPortraitTransport(width);
                below = splitPortraitTransport && chapterSlot.getVisibility() == VISIBLE ? 2 * target : target;
            }
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(picture + below, MeasureSpec.EXACTLY));
            int pictureWidth = windowedPictureWidth(width, picture, aspect);
            measureWindowedDock(pictureWidth, sponsorVisible);
            if (sponsorVisible) {
                int minimum = sponsorPictureMinimum(width, pictureWidth);
                if (picture < minimum) {
                    picture = minimum;
                    super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(picture + below, MeasureSpec.EXACTLY));
                    pictureWidth = windowedPictureWidth(width, picture, aspect);
                    measureWindowedDock(pictureWidth, true);
                }
            }
            stage.measure(MeasureSpec.makeMeasureSpec(pictureWidth, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(picture, MeasureSpec.EXACTLY));
        } else super.onMeasure(widthSpec, heightSpec);
    }

    private int windowedPictureWidth(int width, int picture, float aspect) {
        return landscape ? Math.min(width, Math.max(dp(240), Math.round(picture * aspect))) : width;
    }

    private void measureWindowedDock(int pictureWidth, boolean sponsorVisible) {
        int naturalHeight = MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED);
        int budget = Math.max(0, pictureWidth - dp(16) - (inPortraitPlayer() ? target : 0));
        if (sponsorVisible) sponsorAction.measure(
                MeasureSpec.makeMeasureSpec(budget, MeasureSpec.AT_MOST), naturalHeight);
        int timeWidth = sponsorVisible && sponsorBesideFullscreen ? budget - sponsorAction.getMeasuredWidth() : Integer.MAX_VALUE;
        if (time.getMaxWidth() != timeWidth) time.setMaxWidth(timeWidth);
        dock.measure(MeasureSpec.makeMeasureSpec(pictureWidth, MeasureSpec.EXACTLY), naturalHeight);
    }

    private int sponsorPictureMinimum(int width, int pictureWidth) {
        int gap = dp(8);
        int pictureRight = (width - pictureWidth) / 2 + pictureWidth;
        int centerLeft = (width - center.getMeasuredWidth()) / 2;
        int centerRight = centerLeft + center.getMeasuredWidth();
        int actionRight = sponsorActionRight(pictureRight);
        if (actionRight <= centerLeft || actionRight - sponsorAction.getMeasuredWidth() >= centerRight) return 0;
        // Where both groups cross the transport's horizontal span, reserve separate vertical rows.
        int cornerRow = pictureRight - corner.getMeasuredWidth() < centerRight ? corner.getMeasuredHeight() + gap : 0;
        return cornerRow + center.getMeasuredHeight() + gap + sponsorAction.getMeasuredHeight() + gap
                + dock.getMeasuredHeight();
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (stage == null || !active) return;
        int width = right - left;
        if (!full) {
            int picture = stage.getMeasuredHeight();
            int pictureWidth = stage.getMeasuredWidth(), offset = (width - pictureWidth) / 2;
            stage.layout(offset, 0, offset + pictureWidth, picture);
            dock.layout(offset, picture - dock.getMeasuredHeight(), offset + pictureWidth, picture);
            corner.layout(offset + pictureWidth - corner.getMeasuredWidth(), 0, offset + pictureWidth, corner.getMeasuredHeight());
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
