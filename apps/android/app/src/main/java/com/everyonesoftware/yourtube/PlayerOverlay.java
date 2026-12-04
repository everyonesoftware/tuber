package com.everyonesoftware.yourtube;

import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;

import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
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
        CAPTIONS("captions", R.string.player_captions, R.drawable.player_captions),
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
    private final LinearLayout center, dock, corner, primary, row, buttons, first, second, portraitTransport;
    private final ImageButton play, rewind, forward, progress, close, fullscreen, volume, more;
    private final ImageButton[] actionButtons = new ImageButton[ACTIONS.length];
    private final ChapterTimeBar seek;
    private final TextView time;
    private final Button chapter;
    private final int target;
    private PlayerView stage;
    private Player player, scrubOwner;
    private PhoneTheme theme;
    private List<VideoChapters.Chapter> chapters = Collections.emptyList();
    private VideoChapters.Chapter currentChapter;
    private Consumer<VideoChapters.Chapter> chapterChanged;
    private boolean shown = true, full, active, playable, failed;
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
        dock.addView(portraitTransport, new LinearLayout.LayoutParams(-1, -2));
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
        bringChildToFront(corner);
        stage.setOnClickListener(v -> { if (active && full) setControls(!shown); });
        theme.bind(this, p -> paintPalette());
        chapter.setOnClickListener(v -> toggleChapters.run());
        more.setOnClickListener(openMore);
        progress.setOnClickListener(v -> { removeCallbacks(hide); openProgress.onClick(v); });
        close.setOnClickListener(v -> closePlayer.run());
        play.setOnClickListener(v -> { togglePlay.run(); armHide(); });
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
        time.setTextColor(full ? Color.WHITE : p.muted);
        PhoneTheme.styleAction(chapter, p, false);
        play.setImageTintList(ColorStateList.valueOf(full ? Color.WHITE : p.background));
        play.setBackground(full ? ripple(false) : PhoneTheme.actionBackground(play, p, true, false));
        for (ImageButton button : new ImageButton[]{rewind, forward, more, progress, close, fullscreen}) {
            button.setImageTintList(ColorStateList.valueOf(full ? Color.WHITE : p.text));
            button.setBackground(ripple(full && (button == progress || button == close)));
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
        boolean replaced = this.player != player || this.active != active || this.full != full;
        if (replaced) { scrubOwner = null; seek.preview(null); shown = true; playable = false; }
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

    void setChapters(List<VideoChapters.Chapter> next) {
        if (chapters.equals(next)) return;
        chapters = next;
        seek.chapters(next);
        currentChapter = null;
        updateTime();
        paintVisibility();
    }

    boolean canChooseChapter() {
        return active && playable && !full && !failed && !chapters.isEmpty() && seek.isEnabled()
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
        center.removeAllViews();
        corner.removeAllViews();
        first.removeAllViews();
        second.removeAllViews();
        if (buttons.getParent() instanceof ViewGroup parent) parent.removeView(buttons);
        columns = compact = 0;
        portraitTransport.setVisibility(wide ? GONE : VISIBLE);
        row.addView(primary, new LinearLayout.LayoutParams(0, target, 1));
        if (wide) {
            place(primary, play, target, target, 0);
            place(primary, volume, target, target, 0);
            place(primary, time, 0, -2, 1);
            place(corner, progress, target, target, 0);
            place(corner, close, target, target, 0);
            dock.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0x18000000, 0xfa000000}));
            dock.addView(buttons, new LinearLayout.LayoutParams(-2, -2));
        } else {
            place(primary, time, -2, -2, 0);
            place(primary, chapter, 0, target, 1);
            place(primary, more, target, target, 0);
            place(primary, fullscreen, target, target, 0);
            place(portraitTransport, progress, target, target, 0);
            place(center, rewind, target, target, 0);
            place(center, play, dp(54), target, 0);
            place(center, forward, target, target, 0);
            place(portraitTransport, center, 0, target, 1);
            place(portraitTransport, close, target, target, 0);
            dock.setBackground(null);
        }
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
        if (!pause) shown = true;
        paintVisibility();
        updateTime();
    }

    void armHide() {
        removeCallbacks(hide);
        if (active && full && shown && playable && player.isPlaying()) postDelayed(hide, 3200);
    }

    private void setControls(boolean visible) {
        shown = visible;
        paintVisibility();
        updateTime();
        armHide();
    }

    private void paintVisibility() {
        if (stage != null) {
            stage.setClickable(active && full);
            stage.setContentDescription(active && full ? getContext().getString(R.string.player_toggle_controls) : null);
        }
        center.setVisibility(active && playable ? VISIBLE : INVISIBLE);
        dock.setVisibility(active && (!full || playable && shown) ? VISIBLE : INVISIBLE);
        corner.setVisibility(full && active ? VISIBLE : GONE);
        progress.setVisibility(full && !shown ? INVISIBLE : VISIBLE);
        seek.setVisibility(playable ? VISIBLE : GONE);
        row.setVisibility(playable ? VISIBLE : GONE);
        chapter.setVisibility(canChooseChapter() ? VISIBLE : INVISIBLE);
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

    @Override protected void onMeasure(int widthSpec, int heightSpec) {
        int width = MeasureSpec.getSize(widthSpec);
        if (full) fitDock(width);
        if (!full && stage != null) {
            dock.measure(widthSpec, MeasureSpec.makeMeasureSpec(0, MeasureSpec.UNSPECIFIED));
            int below = dock.getMeasuredHeight();
            boolean shortWindow = getResources().getConfiguration().screenHeightDp < 420;
            int picture = Math.min(width * 9 / 16, dp(shortWindow && failed ? 48 : shortWindow ? 112 : 320));
            super.onMeasure(widthSpec, MeasureSpec.makeMeasureSpec(picture + below, MeasureSpec.EXACTLY));
            stage.measure(MeasureSpec.makeMeasureSpec(width, MeasureSpec.EXACTLY),
                    MeasureSpec.makeMeasureSpec(picture, MeasureSpec.EXACTLY));
        } else super.onMeasure(widthSpec, heightSpec);
    }

    @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
        super.onLayout(changed, left, top, right, bottom);
        if (stage == null || full) return;
        int width = right - left;
        int height = bottom - top;
        int below = dock.getMeasuredHeight();
        if (active) {
            int picture = stage.getMeasuredHeight();
            stage.layout(0, 0, width, picture);
            dock.layout(0, picture, width, Math.min(height, picture + below));
            View loading = findViewById(R.id.loading_video);
            if (loading.getVisibility() == VISIBLE) {
                int x = (width - loading.getMeasuredWidth()) / 2;
                int y = Math.max(0, (picture - loading.getMeasuredHeight()) / 2);
                loading.layout(x, y, x + loading.getMeasuredWidth(), y + loading.getMeasuredHeight());
            }
        }
    }

    @Override public void onWindowFocusChanged(boolean hasWindowFocus) {
        super.onWindowFocusChanged(hasWindowFocus);
        if (hasWindowFocus) armHide();
        else removeCallbacks(hide);
    }

    @Override protected void onDetachedFromWindow() {
        removeCallbacks(tick);
        removeCallbacks(hide);
        super.onDetachedFromWindow();
    }

    private int dp(int value) { return PhoneTheme.dp(this, value); }
}
