package com.everyonesoftware.yourtube;

import android.app.Dialog;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.Window;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import androidx.annotation.OptIn;
import androidx.media3.common.util.UnstableApi;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Player-owned account actions. Neither reads nor writes go through the media resolver. */
@OptIn(markerClass = UnstableApi.class)
final class PlaybackAccountActions {
    interface Backend {
        Boolean readLike(YouTubeAuth.Session session, YouTubeAuth.Identity identity, String video, BooleanSupplier retired)
                throws YouTubeAuth.Failure, InterruptedException;
        Boolean changeLike(YouTubeAuth.Session session, YouTubeAuth.Identity identity, String video, boolean wanted, BooleanSupplier retired)
                throws YouTubeAuth.Failure, InterruptedException;
        List<VideoAccountClient.Playlist> readPlaylists(YouTubeAuth.Session session, YouTubeAuth.Identity identity, String video, BooleanSupplier retired)
                throws YouTubeAuth.Failure, InterruptedException;
        VideoAccountClient.PlaylistChange changeMembership(YouTubeAuth.Session session, YouTubeAuth.Identity identity, String video,
                                                           String id, boolean wanted, BooleanSupplier retired)
                throws YouTubeAuth.Failure, InterruptedException;
        VideoAccountClient.PlaylistChange createPlaylist(YouTubeAuth.Session session, YouTubeAuth.Identity identity, String video,
                                                         String title, VideoAccountClient.Visibility visibility, BooleanSupplier retired)
                throws YouTubeAuth.Failure, InterruptedException;
    }

    static Backend provider() { return new NetworkBackend(new VideoAccountClient()); }

    private record NetworkBackend(VideoAccountClient client) implements Backend {
        public Boolean readLike(YouTubeAuth.Session s, YouTubeAuth.Identity i, String video, BooleanSupplier guard)
                throws YouTubeAuth.Failure, InterruptedException { return client.readLike(s, i, video, guard); }
        public Boolean changeLike(YouTubeAuth.Session s, YouTubeAuth.Identity i, String video, boolean wanted, BooleanSupplier guard)
                throws YouTubeAuth.Failure, InterruptedException { return client.changeLike(s, i, video, wanted, guard); }
        public List<VideoAccountClient.Playlist> readPlaylists(YouTubeAuth.Session s, YouTubeAuth.Identity i, String video, BooleanSupplier guard)
                throws YouTubeAuth.Failure, InterruptedException { return client.readPlaylists(s, i, video, guard); }
        public VideoAccountClient.PlaylistChange changeMembership(YouTubeAuth.Session s, YouTubeAuth.Identity i, String video,
                                                                String id, boolean wanted, BooleanSupplier guard)
                throws YouTubeAuth.Failure, InterruptedException { return client.changeMembership(s, i, video, id, wanted, guard); }
        public VideoAccountClient.PlaylistChange createPlaylist(YouTubeAuth.Session s, YouTubeAuth.Identity i, String video, String title,
                                                               VideoAccountClient.Visibility visibility, BooleanSupplier guard)
                throws YouTubeAuth.Failure, InterruptedException { return client.createPlaylist(s, i, video, title, visibility, guard); }
    }

    private final MainActivity activity;
    private final PhoneTheme theme;
    private final LinearLayout portrait;
    private final TextView notice;
    private final View noticeBar;
    private final ViewGroup portraitFeedback;
    private final ImageButton dismissNotice;
    private final PlayerOverlay dock;
    private final Backend backend;
    private final ImageButton like, save, more, subscribe;
    private final RollingAccountGlyph likeGlyph, saveGlyph;
    private final Runnable onDismiss;
    private Owner owner;
    private Opening picker;
    private PlayerFlyout menu;
    private Button menuLike, menuSave;

    private static final class Owner {
        final YouTubeAuth.Identity identity;
        final YouTubeAuth.Video video;
        volatile boolean retired;
        Boolean liked, saved;
        final Map<String, Boolean> unconfirmedMembership = new HashMap<>();
        boolean readingLike, likePending, likeStarted, savePending, uncertainCreate;
        int likeNotice;
        Owner(YouTubeAuth.Identity identity, YouTubeAuth.Video video) { this.identity = identity; this.video = video; }
    }

    PlaybackAccountActions(MainActivity activity, PhoneTheme theme, LinearLayout portrait, TextView notice,
                           ImageButton dismissNotice, PlayerOverlay dock, Backend backend, Runnable onDismiss) {
        this.activity = activity;
        this.theme = theme;
        this.portrait = portrait;
        this.notice = notice;
        noticeBar = (View) notice.getParent();
        portraitFeedback = (ViewGroup) noticeBar.getParent();
        this.dismissNotice = dismissNotice;
        this.dock = dock;
        this.backend = backend;
        this.onDismiss = onDismiss;
        like = icon(portrait, R.string.player_like, "portraitLike");
        save = icon(portrait, R.string.player_save, "portraitSave");
        more = icon(portrait, R.string.playback_account_more, "portraitAccountMore");
        more.setImageResource(R.drawable.player_account_more);
        more.setOnClickListener(activity::openPortraitAccountMenu);
        subscribe = icon(portrait, R.string.channel_subscribe, "portraitSubscribe");
        subscribe.setVisibility(View.GONE);
        likeGlyph = RollingAccountGlyph.attach(like, false);
        saveGlyph = RollingAccountGlyph.attach(save, true);
        like.setOnClickListener(v -> activity.openAccountAction(false, v));
        save.setOnClickListener(v -> activity.openAccountAction(true, v));
        dismissNotice.setOnClickListener(v -> {
            if (owner != null) owner.likeNotice = 0;
            if (!v.isInTouchMode()) {
                if (like.isShown()) like.requestFocus();
                else if (more.isShown()) more.requestFocus();
                else dock.focusAccountLike();
            }
            paint();
        });
        theme.bind(portrait, p -> paint());
    }

    ImageButton subscriptionButton() { return subscribe; }
    boolean showing() { return picker != null; }
    void dismiss() {
        if (menu != null) menu.dismiss();
        if (picker != null) close(picker, false);
    }

    void clear() {
        if (owner != null) owner.retired = true;
        owner = null;
        portrait.setVisibility(View.GONE);
        dock.setAccountActionsVisible(false);
        dismiss();
        paint();
    }

    void render(YouTubeAuth.Video video, YouTubeAuth.Identity identity, boolean ready, boolean portraitVisible,
                boolean inline, SignInModel model) {
        if (owner != null && (owner.video != video || owner.identity != identity)) clear();
        if (ready && video != null && identity != null && owner == null) owner = new Owner(identity, video);
        portrait.setVisibility(ready && portraitVisible && owner != null ? View.VISIBLE : View.GONE);
        more.setVisibility(inline ? View.VISIBLE : View.GONE);
        like.setVisibility(inline ? View.GONE : View.VISIBLE);
        save.setVisibility(inline ? View.GONE : View.VISIBLE);
        if (menu != null && (!inline || !more.isShown())) menu.dismiss();
        dock.setAccountActionsVisible(ready && !portraitVisible && owner != null);
        positionNotice(ready && !portraitVisible);
        paint();
        if (ready && owner != null && !owner.likeStarted) readLike(owner, model, false);
    }

    void openMenu(View anchor) {
        var active = owner;
        if (active == null || !owns(active, null) || anchor != more || !anchor.isShown()) return;
        var palette = theme.current();
        var opening = new PlayerFlyout(anchor, palette, R.string.playback_account_more, 228, false);
        menuLike = menuAction(opening, palette, "menuLike", () -> {
            if (menu == opening && owns(active, null)) activity.openAccountAction(false, anchor);
        });
        menuSave = menuAction(opening, palette, "menuSave", () -> {
            if (menu == opening && owns(active, null)) activity.openAccountAction(true, anchor);
        });
        menu = opening;
        paint();
        if (!opening.open(true, () -> clearMenu(opening))) clearMenu(opening);
    }

    private Button menuAction(PlayerFlyout opening, PhoneTheme.Palette palette, String tag, Runnable command) {
        var button = new Button(activity);
        button.setAllCaps(false);
        button.setTag(tag);
        button.setMinHeight(dp(48));
        button.setOnClickListener(v -> command.run());
        PhoneTheme.styleAction(button, palette, false);
        opening.body.addView(button, new LinearLayout.LayoutParams(-1, -2));
        return button;
    }

    private void clearMenu(PlayerFlyout opening) {
        if (menu != opening) return;
        menu = null;
        menuLike = menuSave = null;
    }

    void invoke(boolean playlists, View anchor, SignInModel model, boolean docked) {
        Owner active = owner;
        if (active == null || active.retired || active.identity != model.selected || !anchor.isShown()) return;
        if (playlists) {
            if (picker == null) open(active, anchor, model, docked);
        } else if (active.readingLike) {
            // Join the read and show feedback; never enqueue a blind write for an unknown state.
            active.likePending = true;
            paint();
        } else if (!active.likePending) {
            if (active.liked == null) readLike(active, model, true);
            else {
                boolean wanted = !active.liked;
                active.likePending = true;
                active.likeNotice = 0;
                paint();
                dispatch(active, null, model, true, (session, guard) -> backend.changeLike(session, active.identity,
                        active.video.videoId(), wanted, guard), result -> finishLike(active, result, true, true));
            }
        }
    }

    private void readLike(Owner active, SignInModel model, boolean explicit) {
        active.likeStarted = active.readingLike = true;
        if (explicit) {
            active.likePending = true;
            active.likeNotice = 0;
            paint();
        }
        dispatch(active, null, model, explicit, (session, guard) -> backend.readLike(session, active.identity,
                active.video.videoId(), guard), result -> finishLike(active, result, active.likePending, false));
    }

    private void finishLike(Owner active, Boolean result, boolean explicit, boolean edit) {
        active.readingLike = active.likePending = false;
        active.liked = result;
        if (explicit && result == null) active.likeNotice = edit ? R.string.playback_like_unconfirmed : R.string.playback_like_unavailable;
        paint();
    }

    private void paint() {
        if (likeGlyph == null) return;
        var p = theme.current();
        var active = owner;
        Boolean liked = active == null ? null : active.liked, saved = active == null ? null : active.saved;
        boolean liking = active != null && active.likePending, saving = active != null && active.savePending;
        paintIcon(like, likeGlyph, p.text, p, false, liked, liking);
        paintIcon(save, saveGlyph, p.text, p, true, saved, saving);
        more.setImageTintList(ColorStateList.valueOf(p.text));
        if (menuLike != null) {
            menuLike.setText(Boolean.TRUE.equals(liked) ? R.string.playback_unlike : R.string.player_like);
            ViewCompat.setStateDescription(menuLike, activity.getText(liking ? R.string.playback_action_working
                    : liked == null ? R.string.playback_action_unknown : liked ? R.string.playback_liked : R.string.playback_not_liked));
            menuSave.setText(R.string.playback_save_to_playlist);
            ViewCompat.setStateDescription(menuSave, activity.getText(saving ? R.string.playback_action_working
                    : saved == null ? R.string.playback_action_unknown : saved ? R.string.playback_saved : R.string.playback_not_saved));
        }
        dock.paintAccountActions(p, liked, saved, liking, saving);
        int message = active == null ? 0 : active.likeNotice;
        notice.setText(message == 0 ? null : activity.getText(message));
        notice.setTextColor(p.text);
        noticeBar.setVisibility(message != 0 ? View.VISIBLE : View.GONE);
        dismissNotice.setImageTintList(ColorStateList.valueOf(p.text));
    }

    private void positionNotice(boolean docked) {
        ViewGroup parent = docked ? dock : portraitFeedback;
        if (noticeBar.getParent() == parent) return;
        ((ViewGroup) noticeBar.getParent()).removeView(noticeBar);
        var size = new FrameLayout.LayoutParams(-1, -2, Gravity.TOP | Gravity.START);
        if (docked) {
            size.setMarginStart(dp(8));
            size.setMarginEnd(dp(104));
            size.topMargin = dp(8);
        }
        noticeBar.setPaddingRelative(docked ? dp(9) : 0, 0, 0, 0);
        var p = theme.current();
        noticeBar.setBackground(docked ? PhoneTheme.shape(noticeBar, p.surface, p.border, 1) : null);
        parent.addView(noticeBar, size);
    }

    static void paintIcon(ImageButton button, RollingAccountGlyph glyph, int outline, PhoneTheme.Palette p,
                          boolean bookmark, Boolean selected, boolean busy) {
        glyph.setState(outline, p.accent, p.background, Boolean.TRUE.equals(selected), busy);
        int name = bookmark ? R.string.player_save : Boolean.TRUE.equals(selected) ? R.string.playback_unlike :
                selected == null && !busy ? R.string.playback_recheck_like : R.string.player_like;
        button.setContentDescription(button.getContext().getText(name));
        button.setTooltipText(button.getContentDescription());
        int state = busy ? R.string.playback_action_working : selected == null ? R.string.playback_action_unknown :
                bookmark ? selected ? R.string.playback_saved : R.string.playback_not_saved :
                selected ? R.string.playback_liked : R.string.playback_not_liked;
        ViewCompat.setStateDescription(button, button.getContext().getText(state));
    }

    private <T> void dispatch(Owner active, Opening opening, SignInModel model, boolean explicit,
                              SignInModel.VideoWork<T> work, Consumer<T> done) {
        if (backend == null) {
            activity.getWindow().getDecorView().post(() -> { if (owns(active, opening)) done.accept(null); });
            return; // Fixtures without an account-action provider must never contact YouTube.
        }
        model.runVideoAction(active.identity, () -> active.retired || opening != null && opening.retired, explicit, work,
                value -> { if (owns(active, opening) && model.selected == active.identity) done.accept(value); });
    }

    private boolean owns(Owner active, Opening opening) {
        return owner == active && !active.retired && (opening == null || picker == opening && !opening.retired);
    }

    private void open(Owner active, View anchor, SignInModel model, boolean docked) {
        var opening = new Opening(active, anchor, model, docked);
        picker = opening;
        opening.dialog.setOnDismissListener(ignored -> {
            if (picker == null) {
                if (opening.restoreFocus && owns(opening.active, null) && opening.anchor.isShown() && !opening.anchor.isInTouchMode())
                    opening.anchor.requestFocus();
                onDismiss.run();
            }
        });
        opening.dialog.show();
        Window window = opening.dialog.getWindow();
        if (window != null) {
            var frame = new android.graphics.Rect();
            anchor.getWindowVisibleDisplayFrame(frame);
            window.setBackgroundDrawable(new ColorDrawable(Color.TRANSPARENT));
            window.addFlags(WindowManager.LayoutParams.FLAG_DIM_BEHIND);
            window.setDimAmount(.38f);
            window.setGravity(docked ? Gravity.END | Gravity.CENTER_VERTICAL : Gravity.BOTTOM);
            window.setLayout(docked ? Math.min(dp(340), frame.width()) : -1, -2);
            window.setSoftInputMode(WindowManager.LayoutParams.SOFT_INPUT_ADJUST_RESIZE
                    | WindowManager.LayoutParams.SOFT_INPUT_STATE_ALWAYS_HIDDEN);
        }
        opening.load();
    }

    private void close(Opening opening, boolean restoreFocus) {
        if (retire(opening, restoreFocus) && opening.dialog.isShowing()) opening.dialog.dismiss();
    }

    private boolean retire(Opening opening, boolean restoreFocus) {
        if (picker != opening) return false;
        picker = null;
        opening.retired = true;
        opening.restoreFocus = restoreFocus;
        if (opening.active.savePending) opening.active.saved = null;
        opening.active.savePending = false;
        paint();
        return true;
    }

    private final class Opening {
        final Owner active;
        final View anchor;
        final SignInModel model;
        final Dialog dialog;
        final LinearLayout body;
        final TextView heading;
        final ImageButton close;
        final PhoneTheme.Palette palette;
        List<VideoAccountClient.Playlist> rows = List.of();
        volatile boolean retired;
        boolean busy, editing, restoreFocus;
        String pendingRow;
        final Set<String> confirmedRemovals = new HashSet<>();
        boolean removing;

        Opening(Owner active, View anchor, SignInModel model, boolean docked) {
            this.active = active; this.anchor = anchor; this.model = model;
            palette = theme.current();
            dialog = new Dialog(activity, android.R.style.Theme_Material_Dialog_NoActionBar) {
                @Override public void dismiss() {
                    // Native outside touches and Back go through dismiss before OnDismiss.
                    retire(Opening.this, true);
                    super.dismiss();
                }
            };
            dialog.requestWindowFeature(Window.FEATURE_NO_TITLE);
            dialog.setCanceledOnTouchOutside(true);
            var surface = new LinearLayout(activity);
            surface.setOrientation(LinearLayout.VERTICAL);
            surface.setPadding(dp(14), dp(6), dp(14), dp(12));
            surface.setBackground(PhoneTheme.shape(surface, palette.surface, palette.border, 1));
            var header = new LinearLayout(activity);
            header.setGravity(Gravity.CENTER_VERTICAL);
            heading = label(0, 19, palette.text);
            heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
            ViewCompat.setAccessibilityHeading(heading, true);
            header.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
            close = icon(header, R.string.playback_close_save, "closeSavePicker");
            close.setImageResource(R.drawable.player_close);
            close.setImageTintList(ColorStateList.valueOf(palette.text));
            close.setOnClickListener(v -> PlaybackAccountActions.this.close(this, true));
            surface.addView(header);
            var identity = label(0, 12, palette.muted);
            identity.setText(active.identity.name());
            surface.addView(identity);
            body = new LinearLayout(activity);
            body.setOrientation(LinearLayout.VERTICAL);
            var scroll = new ScrollView(activity) {
                private final android.graphics.Rect frame = new android.graphics.Rect();
                @Override protected void onMeasure(int w, int h) {
                    anchor.getWindowVisibleDisplayFrame(frame);
                    int cap = Math.max(dp(48), frame.height() - dp(docked ? 120 : 140));
                    if (MeasureSpec.getMode(h) != MeasureSpec.UNSPECIFIED) cap = Math.min(cap, MeasureSpec.getSize(h));
                    super.onMeasure(w, MeasureSpec.makeMeasureSpec(cap, MeasureSpec.AT_MOST));
                }
            };
            scroll.addView(body);
            surface.addView(scroll, new LinearLayout.LayoutParams(-1, -2));
            dialog.setContentView(surface);
            dialog.setOnKeyListener((d, key, event) -> {
                if (key != KeyEvent.KEYCODE_ESCAPE && key != KeyEvent.KEYCODE_BACK) return false;
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) {
                    if (editing && !busy) showRows("", 0);
                    else PlaybackAccountActions.this.close(this, true);
                }
                return true;
            });
        }

        void load() {
            if (busy) return;
            busy = true;
            reset(R.string.playback_save_to);
            status(R.string.playback_loading_playlists);
            close.requestFocus();
            dispatch(active, this, model, true, (session, guard) -> backend.readPlaylists(session, active.identity,
                    active.video.videoId(), guard), result -> {
                busy = false;
                if (result != null) acceptPickerRead(result);
                else apply(null);
                showRows(null, result == null ? R.string.playback_playlists_unavailable : 0);
            });
        }

        void acceptPickerRead(List<VideoAccountClient.Playlist> result) {
            for (var row : result) {
                if (row.member() == null) continue;
                Boolean wanted = active.unconfirmedMembership.get(row.id());
                if (!row.member().equals(wanted)) continue;
                active.unconfirmedMembership.remove(row.id());
                if (!wanted) confirmedRemovals.add(row.id());
            }
            apply(result);
        }

        void apply(List<VideoAccountClient.Playlist> result) {
            rows = result;
            if (rows == null) active.saved = null;
            else if (rows.stream().anyMatch(row -> Boolean.TRUE.equals(row.member())
                    && !active.unconfirmedMembership.containsKey(row.id()))) active.saved = true;
            else active.saved = !active.unconfirmedMembership.isEmpty() || rows.stream().anyMatch(row -> row.member() == null) ? null : false;
            paint();
        }

        void markMembershipUnknown(String id) {
            if (rows == null) return;
            var retained = new ArrayList<VideoAccountClient.Playlist>(rows.size());
            for (var row : rows) {
                retained.add(id.equals(row.id())
                        ? new VideoAccountClient.Playlist(row.id(), row.title(), row.visibility(), null) : row);
            }
            apply(List.copyOf(retained));
        }

        void recheckMembership(String id) {
            if (busy || !owns(active, this)) return;
            busy = true;
            pendingRow = id;
            showRows(id, R.string.playback_checking_saved_list);
            dispatch(active, this, model, true, (session, guard) -> backend.readPlaylists(session, active.identity,
                    active.video.videoId(), guard), result -> {
                busy = false;
                pendingRow = null;
                if (result != null) acceptPickerRead(result);
                showRows(id, result == null && active.unconfirmedMembership.isEmpty() ? R.string.playback_playlists_unavailable : 0);
            });
        }

        void showRows(String focusId, int message) {
            editing = false;
            reset(R.string.playback_save_to);
            if (active.uncertainCreate) status(R.string.playback_create_unconfirmed);
            if (message != 0) status(message);
            else if (!active.unconfirmedMembership.isEmpty() && !busy) status(R.string.playback_save_unconfirmed);
            View focus = close;
            if (rows == null) focus = action(R.string.playback_reload_playlists, false, "reloadPlaylists", this::load);
            else {
                if (rows.isEmpty()) status(R.string.playback_no_editable_playlists);
                for (var item : rows) {
                    var row = new LinearLayout(activity);
                    row.setGravity(Gravity.CENTER_VERTICAL);
                    boolean working = busy && Objects.equals(item.id(), pendingRow);
                    boolean uncertain = active.unconfirmedMembership.containsKey(item.id());
                    var text = new LinearLayout(activity);
                    text.setOrientation(LinearLayout.VERTICAL);
                    text.setPaddingRelative(dp(7), dp(4), dp(4), dp(4));
                    TextView name = label(0, 14, palette.text);
                    name.setText(item.title());
                    text.addView(name);
                    if (item.visibility() != null) text.addView(label(visibilityLabel(item.visibility()), 12, palette.muted));
                    int feedback = working && active.savePending ? (removing ? R.string.playback_removing_playlist_video : R.string.playback_saving_playlist_video)
                            : uncertain ? R.string.playback_action_unknown
                            : confirmedRemovals.contains(item.id()) && Boolean.FALSE.equals(item.member()) ? R.string.playback_removed_from_playlist
                            : Boolean.TRUE.equals(item.member()) ? R.string.playback_saved : 0;
                    if (feedback != 0) {
                        var feedbackLabel = label(feedback, 12, palette.accent);
                        feedbackLabel.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                        text.addView(feedbackLabel);
                    }
                    row.addView(text, new LinearLayout.LayoutParams(0, -2, 1));
                    row.setMinimumHeight(dp(48));
                    var artwork = new ImageView(activity);
                    artwork.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
                    artwork.setPadding(dp(10), dp(10), dp(10), dp(10));
                    RollingAccountGlyph.attach(artwork, true).setState(palette.text, palette.accent,
                            palette.surface, !uncertain && Boolean.TRUE.equals(item.member()), working);
                    row.addView(artwork, new LinearLayout.LayoutParams(dp(42), dp(44)));
                    row.setContentDescription(item.title());
                    ViewCompat.setStateDescription(row, activity.getText(working ? R.string.playback_action_working :
                            uncertain || item.member() == null ? R.string.playback_action_unknown : item.member() ? R.string.playback_saved : R.string.playback_not_saved));
                    row.setBackground(new RippleDrawable(ColorStateList.valueOf(palette.selected), null,
                            new ColorDrawable(Color.WHITE)));
                    row.setFocusable(true);
                    row.setOnClickListener(v -> {
                        if (busy || !owns(active, this)) return;
                        if (active.unconfirmedMembership.containsKey(item.id()) || item.member() == null) {
                            recheckMembership(item.id());
                            return;
                        }
                        removing = item.member();
                        change(item.id(), false, (session, guard) -> backend.changeMembership(session, active.identity,
                                active.video.videoId(), item.id(), !item.member(), guard));
                    });
                    row.setTag("savedListRow");
                    body.addView(row, new LinearLayout.LayoutParams(-1, -2));
                    if (Objects.equals(focusId, item.id())) focus = row;
                    if (uncertain && !busy) {
                        recheckAction(item.id());
                    }
                }
                if (!busy && active.unconfirmedMembership.keySet().stream().anyMatch(id -> rows.stream().noneMatch(row -> id.equals(row.id()))))
                    focus = recheckAction(null);
                var add = action(R.string.playback_new_playlist, false, "newPlaylist", this::editor);
                add.setEnabled(!busy);
                if ("".equals(focusId)) focus = add;
            }
            if (focusId != null && !focus.isInTouchMode()) focus.requestFocus();
        }

        void editor() {
            if (busy) return;
            editing = true;
            reset(R.string.playback_new_playlist);
            var input = new EditText(activity);
            input.setSingleLine(true);
            input.setHint(R.string.playback_playlist_title);
            input.setTag("playlistTitle");
            input.setTextColor(palette.text);
            input.setHintTextColor(palette.muted);
            input.setFilters(new android.text.InputFilter[]{new android.text.InputFilter.LengthFilter(150)});
            body.addView(input, new LinearLayout.LayoutParams(-1, -2));
            status(R.string.playback_playlist_visibility);
            var choices = new android.widget.RadioGroup(activity);
            for (var value : VideoAccountClient.Visibility.values()) {
                var option = new android.widget.RadioButton(activity);
                option.setId(View.generateViewId());
                option.setTag(value.name());
                option.setText(visibilityLabel(value));
                option.setTextColor(palette.text);
                choices.addView(option);
                if (value == VideoAccountClient.Visibility.PRIVATE) choices.check(option.getId());
            }
            body.addView(choices);
            status(R.string.playback_create_disclosure);
            var buttons = new LinearLayout(activity);
            buttons.setGravity(Gravity.END);
            buttons.addView(buildAction(R.string.playback_cancel_playlist, false, "cancelPlaylist", () -> showRows("", 0)));
            var create = buildAction(R.string.playback_create_playlist, true, "createPlaylist", () -> {
                String title = input.getText().toString().trim();
                View selected = choices.findViewById(choices.getCheckedRadioButtonId());
                if (busy || selected == null || title.isEmpty() || title.codePoints().anyMatch(Character::isISOControl)) return;
                var visibility = VideoAccountClient.Visibility.valueOf((String) selected.getTag());
                change(null, true, (session, guard) -> backend.createPlaylist(session, active.identity,
                        active.video.videoId(), title, visibility, guard));
            });
            create.setEnabled(false);
            input.addTextChangedListener(new android.text.TextWatcher() {
                @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
                @Override public void onTextChanged(CharSequence s, int start, int before, int count) {
                    String value = s.toString().trim();
                    create.setEnabled(!value.isEmpty() && value.codePoints().noneMatch(Character::isISOControl));
                }
                @Override public void afterTextChanged(android.text.Editable s) { }
            });
            buttons.addView(create);
            body.addView(buttons);
            input.requestFocus();
        }

        void change(String id, boolean creating, SignInModel.VideoWork<VideoAccountClient.PlaylistChange> work) {
            if (!owns(active, this) || busy) return;
            busy = active.savePending = true;
            pendingRow = id;
            if (!creating) {
                confirmedRemovals.remove(id);
                active.unconfirmedMembership.put(id, !removing);
            }
            if (creating) {
                active.uncertainCreate = true;
                activity.getSystemService(android.view.inputmethod.InputMethodManager.class)
                        .hideSoftInputFromWindow(body.getWindowToken(), 0);
                reset(R.string.playback_new_playlist);
                status(R.string.playback_creating_playlist);
                close.requestFocus();
            } else showRows(id, 0);
            paint();
            dispatch(active, this, model, true, work, result -> {
                busy = active.savePending = false;
                pendingRow = null;
                boolean confirmed = result != null && result.confirmed();
                if (creating && confirmed) active.uncertainCreate = false;
                if (!creating && confirmed) {
                    Boolean wanted = active.unconfirmedMembership.remove(id);
                    if (Boolean.FALSE.equals(wanted)) confirmedRemovals.add(id);
                }
                List<VideoAccountClient.Playlist> updated = result == null ? null : result.rows();
                if (creating || updated != null) apply(updated);
                else markMembershipUnknown(id);
                showRows(creating ? "" : id, 0);
            });
        }

        Button recheckAction(String id) {
            return action(R.string.playback_recheck_saved_list, false, "recheckSavedList", () -> recheckMembership(id));
        }

        void reset(int text) { heading.setText(text); body.removeAllViews(); }
        void status(int text) {
            var message = label(text, 13, palette.muted);
            message.setPadding(0, dp(7), 0, dp(7));
            message.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            body.addView(message);
        }
        Button action(int text, boolean primary, String tag, Runnable command) {
            var button = buildAction(text, primary, tag, command);
            body.addView(button, new LinearLayout.LayoutParams(-1, -2));
            return button;
        }
        Button buildAction(int text, boolean primary, String tag, Runnable command) {
            var button = new Button(activity);
            button.setAllCaps(false);
            button.setTag(tag);
            button.setText(text);
            button.setMinHeight(dp(48));
            button.setOnClickListener(v -> command.run());
            PhoneTheme.styleAction(button, palette, primary);
            return button;
        }
    }

    private static int visibilityLabel(VideoAccountClient.Visibility visibility) {
        return switch (visibility) {
            case PRIVATE -> R.string.playback_visibility_private;
            case UNLISTED -> R.string.playback_visibility_unlisted;
            case PUBLIC -> R.string.playback_visibility_public;
        };
    }
    private TextView label(int resource, int sp, int color) {
        var label = new TextView(activity);
        if (resource != 0) label.setText(resource);
        label.setTextSize(sp);
        label.setTextColor(color);
        return label;
    }
    private ImageButton icon(LinearLayout parent, int label, String tag) {
        var icon = new ImageButton(activity);
        icon.setTag(tag);
        icon.setContentDescription(activity.getText(label));
        icon.setTooltipText(icon.getContentDescription());
        icon.setFocusable(true);
        icon.setScaleType(ImageView.ScaleType.FIT_CENTER);
        icon.setPadding(dp(12), dp(12), dp(12), dp(12));
        icon.setBackground(new RippleDrawable(ColorStateList.valueOf(0x50ffffff), null, new ColorDrawable(Color.WHITE)));
        parent.addView(icon, new LinearLayout.LayoutParams(dp(48), dp(48)));
        return icon;
    }
    private int dp(int size) { return PhoneTheme.dp(portrait, size); }
}
