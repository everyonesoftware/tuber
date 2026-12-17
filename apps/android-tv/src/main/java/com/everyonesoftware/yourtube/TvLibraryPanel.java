package com.everyonesoftware.yourtube;

import com.everyonesoftware.tuber.tv.TvDiagnostics;

import android.app.Activity;
import android.graphics.Color;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.everyonesoftware.tuber.tv.R;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiFunction;

/** The read-only Likes and Playlists destinations. All view state belongs to one mounted visit. */
public final class TvLibraryPanel {
    private static final String LIKES = "LL";
    private static final int MATCH = -1, WRAP = -2;
    private static final int COLUMNS = 3, ROW_LIMIT = 250, PAGE_LIMIT = 12;
    private static final int SELECTOR_WIDTH = 248, SELECTOR_COMPACT_WIDTH = 120;
    private static final long[] PLAYLIST_RETRY_DELAYS_MS = {350, 1000};

    private final Activity host;
    private final ScrollView viewport;
    private final TvAccounts accounts;
    private final BiFunction<Integer, Runnable, TextView> action;
    private final Runnable revalidate, focusChanged;
    private final Handler main = new Handler(Looper.getMainLooper());
    // Account admission stays on the credential worker; a retired read can drain on its own thread.
    private final ExecutorService reads = Executors.newFixedThreadPool(2);
    private final ViewTreeObserver.OnWindowFocusChangeListener windowFocus = this::windowFocusChanged;
    private final ViewTreeObserver.OnPreDrawListener beforeDraw = this::beforeDraw;
    private final ViewTreeObserver.OnGlobalFocusChangeListener paneFocus = (before, after) -> updateSelector();
    private View window;
    private VideoThumbnails thumbnails;
    private Visit visit;
    private boolean closed;

    private record Request(TvAccounts.Selection owner, TvAccounts.FeedCursor cursor, AtomicBoolean retired) {
        Request(TvAccounts.Selection owner, TvAccounts.FeedCursor cursor) {
            this(owner, cursor, new AtomicBoolean());
        }
    }

    private record Page(List<YouTubeAuth.SavedPlaylist> playlists, List<YouTubeAuth.Video> videos,
                        String token, String target) { }
    private record Item(String id, View focus) { }

    private final class Visit {
        final View rail;
        final boolean likes;
        final LinearLayout root = column();
        final TextView signedOut = message();
        final LinearLayout panes;
        final ScrollView selector, grid;
        TvAccounts.Selection owner;
        boolean verified;
        Screen base, detail;
        View playbackReturn;
        boolean windowDeparted;
        boolean compact;

        Visit(boolean likes, View rail) {
            this.likes = likes;
            this.rail = rail;
            signedOut.setText(likes ? R.string.library_likes_signed_out : R.string.library_playlists_signed_out);
            root.addView(signedOut);
            if (likes) {
                panes = null;
                selector = grid = null;
            } else {
                panes = new LinearLayout(host);
                panes.setBaselineAligned(false);
                selector = scrollPane();
                grid = scrollPane();
                var size = new LinearLayout.LayoutParams(dp(SELECTOR_WIDTH), MATCH);
                size.setMarginEnd(dp(14));
                panes.addView(selector, size);
                panes.addView(grid, new LinearLayout.LayoutParams(0, MATCH, 1));
                panes.setVisibility(View.GONE);
                root.addView(panes, new LinearLayout.LayoutParams(MATCH, 0));
            }
        }

        Screen screen() { return detail == null ? base : detail; }
        boolean contains(Screen candidate) { return candidate != null && (candidate == base || candidate == detail); }
    }

    private final class Screen {
        final String playlistId; // null denotes the playlist index; LL denotes the Likes feed.
        final boolean drilldown;
        final LinearLayout root = column(), items = column();
        final TextView status = message(), footer;
        final List<Item> shown = new ArrayList<>();
        final HashSet<String> ids = new HashSet<>(), consumed = new HashSet<>();
        TvAccounts.FeedCursor next;
        Request pending;
        Future<?> reading;
        Runnable retryRead;
        View remembered;
        View pageFrom;
        int resultStatus;
        boolean settled, retryMore;

        Screen(Visit current, String playlistId, String title) {
            this.playlistId = playlistId;
            drilldown = title != null;

            if (title != null) {
                var heading = message();
                heading.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_NONE);
                if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
                heading.setTextSize(23);
                heading.setText(title);
                root.addView(heading);
            }
            root.addView(status);
            root.addView(items, new LinearLayout.LayoutParams(MATCH, WRAP));
            footer = current.likes ? action.apply(R.string.library_load_more, () -> {
                if (next != null && active(current, this)) load(current, this, next);
            }) : null;
            if (footer != null) {
                footer.setVisibility(View.GONE);
                root.addView(footer, controlSize());
            }
        }

        int empty() {
            return drilldown ? R.string.library_playlist_empty
                    : playlistId == null ? R.string.library_playlists_empty : R.string.library_likes_empty;
        }

        int failure() {
            return drilldown ? R.string.library_playlist_failed
                    : playlistId == null ? R.string.library_playlists_failed : R.string.library_likes_failed;
        }
    }

    public TvLibraryPanel(Activity host, TvAccounts accounts, ScrollView viewport,
                          BiFunction<Integer, Runnable, TextView> action, Runnable revalidate, Runnable focusChanged) {
        this.host = host;
        this.viewport = viewport;
        this.accounts = accounts;
        this.action = action;
        this.revalidate = revalidate;
        this.focusChanged = focusChanged;
        // Render supplied publication metadata only. No public watch-page lookup for these private rows.
    }

    public void mount(LinearLayout parent, boolean likes, View rail) {
        if (closed) return;
        unmount();
        if (window == null) {
            window = host.getWindow().getDecorView();
            window.getViewTreeObserver().addOnWindowFocusChangeListener(windowFocus);
            window.getViewTreeObserver().addOnPreDrawListener(beforeDraw);
            window.getViewTreeObserver().addOnGlobalFocusChangeListener(paneFocus);
            thumbnails = new VideoThumbnails(window, R.id.image_binding);
            thumbnails.setActive(false);
        }
        var current = new Visit(likes, rail);
        visit = current;
        parent.addView(current.root, new LinearLayout.LayoutParams(MATCH, WRAP));
    }

    public void unmount() {
        var old = visit;
        visit = null;
        if (old == null) return;
        discard(old);
        if (old.root.getParent() instanceof LinearLayout parent) parent.removeView(old.root);
    }

    public void close() {
        if (closed) return;
        closed = true;
        unmount();
        if (window != null && window.getViewTreeObserver().isAlive()) {
            window.getViewTreeObserver().removeOnWindowFocusChangeListener(windowFocus);
            window.getViewTreeObserver().removeOnPreDrawListener(beforeDraw);
            window.getViewTreeObserver().removeOnGlobalFocusChangeListener(paneFocus);
        }
        reads.shutdownNow();
    }

    public void setSelection(TvAccounts.Selection selection) {
        var current = visit;
        if (current == null) return;
        boolean verified = selection != null && selection.isCurrent();
        if (!verified) {
            current.verified = false;
            retire(current.base);
            retire(current.detail);
            if (current.base != null) {
                View body = current.likes ? current.base.root : current.panes;
                if (body.hasFocus()) current.rail.requestFocus();
                body.setVisibility(View.GONE);
            }
            thumbnails.setActive(false);
            if (current.playbackReturn != null) current.windowDeparted = true;
            // A null also means foreground verification is pending. Only a still-current owner may
            // keep a hidden snapshot across that interval; a committed change can never revive it.
            if (current.owner != null && !current.owner.isCurrent()) discard(current);
            current.signedOut.setVisibility(View.VISIBLE);
        } else {
            if (current.owner != selection) {
                discard(current);
                current.owner = selection;
                current.base = new Screen(current, current.likes ? LIKES : null, null);
                if (current.likes) current.root.addView(current.base.root);
                else attachPane(current.selector, current.base.root);
            }
            current.verified = true;
            current.signedOut.setVisibility(View.GONE);
            (current.likes ? current.base.root : current.panes).setVisibility(View.VISIBLE);
            thumbnails.setActive(true);
            restorePlaybackFocus(current);
            for (var screen : new Screen[]{current.base, current.detail}) {
                if (screen == null) continue;
                present(current, screen);
                if (!screen.settled) load(current, screen, null);
            }
        }
        focusChanged.run();
    }

    public View entry(View rail) {
        var current = visit;
        if (current == null || !current.verified || !current.owner.isCurrent()) return rail;
        View target = preferred(current, current.base);
        return target.isShown() ? target : rail;
    }

    public boolean back() {
        var current = visit;
        if (current == null || current.detail == null) return false;
        var old = current.detail;
        if (current.verified && current.owner.isCurrent()) preferred(current, current.base).requestFocus();
        current.detail = null;
        current.playbackReturn = null;
        retire(old);
        current.grid.removeAllViews();
        updatePlaylistSelection(current);
        if (current.verified && current.owner.isCurrent()) {
            present(current, current.base);
        } else if (current.verified) recheck();
        focusChanged.run();
        return true;
    }

    public void refresh() {
        var current = visit;
        if (current != null && active(current, current.screen())) reload(current, current.screen());
    }

    private void reload(Visit current, Screen screen) {
        // An empty pane has no last row from which to retry its retained continuation.
        load(current, screen, !current.likes && screen.shown.isEmpty() && screen.retryMore ? screen.next : null);
    }

    private void openPlaylist(Visit current, Screen index, YouTubeAuth.SavedPlaylist playlist, View choice) {
        if (!active(current, index) || !contains(index, choice)) return;
        choice.requestFocus();
        index.remembered = choice;
        if (current.detail != null && playlist.id().equals(current.detail.playlistId)) {
            reload(current, current.detail);
            return;
        }
        retire(current.detail);
        current.grid.removeAllViews();
        var detail = new Screen(current, playlist.id(), playlist.title());
        current.detail = detail;
        attachPane(current.grid, detail.root);
        updatePlaylistSelection(current);
        load(current, detail, null);
        focusChanged.run();
    }

    private void load(Visit current, Screen screen, TvAccounts.FeedCursor cursor) {
        if (visit != current || !current.verified || !current.contains(screen) || screen.pending != null
                || current.playbackReturn != null || host.isFinishing()) return;
        if (!current.owner.isCurrent()) { recheck(); return; }
        var request = new Request(current.owner, cursor);
        screen.pending = request;
        present(current, screen);
        TvAccounts.WORKER.execute(() -> {
            if (request.retired().get()) return;
            try {
                var admitted = accounts.prepareRead(request.owner(), request.retired()::get);
                host.runOnUiThread(() -> startRead(current, screen, request, admitted, 0));
            } catch (TvAccounts.Failure failure) {
                int error = failure.reason() == TvAccounts.Failure.Reason.RECONNECT
                        ? R.string.account_reconnect : screen.failure();
                host.runOnUiThread(() -> complete(current, screen, request, null, null, error));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                host.runOnUiThread(() -> complete(current, screen, request, null, null, screen.failure()));
            }
        });
    }

    private void startRead(Visit current, Screen screen, Request request, TvAccounts.AccountRead admitted, int attempt) {
        if (!owns(current, screen, request)) return;
        if (!request.owner().isCurrent() || admitted == null || !admitted.isCurrent()) { recheck(); return; }
        screen.reading = reads.submit(() -> {
            Page result = null;
            int error = screen.failure();
            try {
                if (screen.playlistId == null) {
                    var page = admitted.savedPlaylists(request.cursor(), request.retired()::get);
                    if (page != null) result = new Page(page.playlists(), List.of(), page.continuation(), page.target());
                } else {
                    var page = admitted.libraryVideos(screen.playlistId, request.cursor(), request.retired()::get);
                    if (page != null) result = new Page(List.of(), page.videos(), page.next(), page.target());
                }
            } catch (TvAccounts.Failure failure) {
                if (!current.likes && failure.reason() == TvAccounts.Failure.Reason.OFFLINE
                        && attempt < PLAYLIST_RETRY_DELAYS_MS.length) {
                    main.post(() -> retryPlaylistRead(current, screen, request, admitted, attempt));
                    return;
                }
                if (failure.reason() == TvAccounts.Failure.Reason.RECONNECT) error = R.string.account_reconnect;
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
            }
            var page = result;
            int message = error;
            host.runOnUiThread(() -> complete(current, screen, request, admitted, page, message));
        });
    }

    private void retryPlaylistRead(Visit current, Screen screen, Request request, TvAccounts.AccountRead admitted, int attempt) {
        if (!owns(current, screen, request)) return;
        screen.reading = null;
        // Keep the request pending without holding a worker or repeating credential renewal.
        screen.retryRead = () -> {
            screen.retryRead = null;
            startRead(current, screen, request, admitted, attempt + 1);
        };
        main.postDelayed(screen.retryRead, PLAYLIST_RETRY_DELAYS_MS[attempt]);
    }

    private boolean owns(Visit current, Screen screen, Request request) {
        return visit == current && current.verified && current.contains(screen) && screen.pending == request
                && current.owner == request.owner() && !host.isFinishing();
    }

    private void complete(Visit current, Screen screen, Request request, TvAccounts.AccountRead admitted,
                          Page page, int error) {
        if (!owns(current, screen, request)) return;
        if (!request.owner().isCurrent()) { recheck(); return; }
        screen.pending = null;
        screen.reading = null;
        screen.settled = true;
        boolean append = request.cursor() != null;
        if (page == null || admitted == null || !admitted.isCurrent()) {
            TvDiagnostics.record(TvDiagnostics.Event.LIBRARY_ERROR);
            screen.pageFrom = null;
            if (append) screen.retryMore = true;
            if (!current.likes && !screen.shown.isEmpty() && error == screen.failure()) {
                screen.resultStatus = append ? R.string.library_more_failed
                        : screen.drilldown ? R.string.library_playlist_stale : R.string.library_playlists_stale;
            } else screen.resultStatus = error;
            present(current, screen);
            return;
        }

        // A failed refresh leaves the existing rows and cursor usable. Only success replaces them.
        boolean footerFocused = screen.footer != null && screen.footer.hasFocus();
        boolean rowFocused = screen.items.hasFocus();
        View pageFrom = screen.pageFrom;
        screen.pageFrom = null;
        String rememberedId = null;
        if (!append) {
            for (var item : screen.shown) if (item.focus() == screen.remembered) rememberedId = item.id();
            if (rowFocused) (screen == current.detail ? preferred(current, current.base) : current.rail).requestFocus();
            screen.remembered = null;
            screen.items.removeAllViews();
            screen.shown.clear();
            screen.ids.clear();
            screen.consumed.clear();
        } else screen.consumed.add(request.cursor().token());
        int firstNew = screen.shown.size();
        for (var playlist : page.playlists()) {
            if (screen.shown.size() == ROW_LIMIT) break;
            if (screen.ids.add(playlist.id())) addPlaylist(current, screen, playlist);
        }
        for (var video : page.videos()) {
            if (screen.shown.size() == ROW_LIMIT) break;
            if (HistoryResults.isVideoId(video.videoId()) && screen.ids.add(video.videoId())) addVideo(current, screen, video);
        }
        screen.next = page.token() != null && screen.shown.size() < ROW_LIMIT
                && screen.consumed.size() + 1 < PAGE_LIMIT && !screen.consumed.contains(page.token())
                ? new TvAccounts.FeedCursor(page.token(), page.target()) : null;
        screen.retryMore = false;
        screen.resultStatus = screen.shown.isEmpty() && screen.next == null ? screen.empty() : 0;
        if (!append && rememberedId != null) {
            for (var item : screen.shown) if (item.id().equals(rememberedId)) screen.remembered = item.focus();
        }
        if ((footerFocused || (pageFrom != null && pageFrom.hasFocus())) && append && firstNew < screen.shown.size()) {
            screen.shown.get(firstNew).focus().requestFocus();
        } else if (footerFocused && screen.next == null) {
            (screen.shown.isEmpty() ? current.rail : screen.shown.get(screen.shown.size() - 1).focus()).requestFocus();
        } else if (rowFocused && !append) {
            (screen == current.detail && screen.shown.isEmpty() ? preferred(current, current.base)
                    : preferred(current, screen)).requestFocus();
        }
        if (screen == current.base && !current.likes) updatePlaylistSelection(current);
        present(current, screen);
        focusChanged.run();
        if (screen.footer == null && screen.next != null && firstNew == screen.shown.size()
                && (screen.shown.isEmpty() || pageFrom != null)) {
            screen.pageFrom = pageFrom;
            load(current, screen, screen.next);
        }
    }

    private void addPlaylist(Visit current, Screen screen, YouTubeAuth.SavedPlaylist playlist) {
        var choice = action.apply(R.string.library_open_playlist, () -> {});
        choice.setText(current.compact ? "" : playlist.title());
        choice.setContentDescription(playlist.title());
        choice.setSelected(current.detail != null && playlist.id().equals(current.detail.playlistId));
        choice.setMaxLines(2);
        choice.setEllipsize(TextUtils.TruncateAt.END);
        choice.setPaddingRelative(dp(118), choice.getPaddingTop(), choice.getPaddingEnd(), choice.getPaddingBottom());
        choice.setOnClickListener(v -> openPlaylist(current, screen, playlist, v));
        var row = new FrameLayout(host);
        row.addView(choice, new FrameLayout.LayoutParams(MATCH, MATCH));
        var art = new FrameLayout.LayoutParams(dp(96), dp(56), Gravity.START | Gravity.CENTER_VERTICAL);
        art.setMarginStart(dp(12));
        row.addView(playlistStack(playlist.coverVideoId()), art);
        var size = new LinearLayout.LayoutParams(MATCH, dp(66));
        size.bottomMargin = dp(5);
        screen.items.addView(row, size);
        bindItemFocus(current, screen, playlist.id(), choice);
    }

    private View playlistStack(String coverVideoId) {
        var stack = new FrameLayout(host);
        stack.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS);
        addStackCard(stack, new View(host), 10, 0, 0xff544b58, 0xff9b8c9e);
        addStackCard(stack, new View(host), 5, 4, 0xff685b6c, 0xffa595a9);

        var front = new FrameLayout(host);
        addStackCard(stack, front, 0, 8, 0xff3b343e, 0);
        front.setClipToOutline(true);
        var fallback = new ImageView(host);
        fallback.setImageResource(R.drawable.ic_rail_playlists);
        fallback.setImageTintList(android.content.res.ColorStateList.valueOf(0xffe8deea));
        front.addView(fallback, new FrameLayout.LayoutParams(dp(22), dp(22), Gravity.CENTER));
        var cover = new ImageView(host);
        cover.setScaleType(ImageView.ScaleType.CENTER_CROP);
        front.addView(cover, new FrameLayout.LayoutParams(MATCH, MATCH));
        thumbnails.bind(cover, coverVideoId);
        return stack;
    }

    private void addStackCard(FrameLayout stack, View card, int start, int top, int fill, int edge) {
        var shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(4));
        if (edge != 0) shape.setStroke(dp(1), edge);
        card.setBackground(shape);
        var bounds = new FrameLayout.LayoutParams(dp(86), dp(48), Gravity.START | Gravity.TOP);
        bounds.setMarginStart(dp(start));
        bounds.topMargin = dp(top);
        stack.addView(card, bounds);
    }

    private void addVideo(Visit current, Screen screen, YouTubeAuth.Video video) {
        var button = action.apply(R.string.playback_open, () -> {});
        var card = new TvVideoCard(host, thumbnails, video, button, TvVideoCard.Layout.GRID, null);
        button.setOnClickListener(v -> {
            if (!active(current, screen) || !contains(screen, v)) return;
            retire(screen);
            present(current, screen);
            current.playbackReturn = v;
            current.windowDeparted = false;
            TvPlaybackActivity.open(host, video);
        });
        TvVideoCard.addGridTile(screen.items, card, screen.shown.size(), COLUMNS);
        bindItemFocus(current, screen, video.videoId(), button);
    }

    private void bindItemFocus(Visit current, Screen screen, String id, View view) {
        screen.shown.add(new Item(id, view));
        view.setOnFocusChangeListener((focused, hasFocus) -> {
            if (hasFocus && visit == current && current.verified && current.contains(screen)
                    && contains(screen, focused)) {
                screen.remembered = focused;
                if (!current.likes) wirePanes(current);
                focusChanged.run();
            }
        });
    }

    private boolean active(Visit current, Screen screen) {
        if (visit != current || !current.verified || !current.contains(screen)
                || current.playbackReturn != null || !screen.root.isShown() || host.isFinishing()) return false;
        if (!current.owner.isCurrent()) { recheck(); return false; }
        return true;
    }

    private void recheck() {
        setSelection(null);
        revalidate.run();
    }

    private boolean beforeDraw() {
        var current = visit;
        if (current != null && current.verified) {
            if (!current.owner.isCurrent()) recheck();
            else {
                sizePlaylistPanes(current);
                restorePlaybackFocus(current);
            }
        }
        return true;
    }

    private void windowFocusChanged(boolean focused) {
        var current = visit;
        if (current == null || current.playbackReturn == null) return;
        if (!focused) current.windowDeparted = true;
        else if (current.verified && !current.owner.isCurrent()) recheck();
        else restorePlaybackFocus(current);
    }

    private static void restorePlaybackFocus(Visit current) {
        View target = current.playbackReturn;
        if (target == null || !current.windowDeparted || !current.verified || !current.owner.isCurrent()
                || !target.isShown() || !target.hasWindowFocus()) return;
        if (target.requestFocus()) current.playbackReturn = null;
    }

    private void discard(Visit current) {
        current.verified = false;
        current.playbackReturn = null;
        thumbnails.setActive(false);
        retire(current.base);
        retire(current.detail);
        if (current.root.hasFocus()) current.rail.requestFocus();
        if (current.likes) {
            if (current.base != null) current.root.removeView(current.base.root);
        } else {
            current.panes.setVisibility(View.GONE);
            current.selector.removeAllViews();
            current.grid.removeAllViews();
        }
        current.owner = null;
        current.base = current.detail = null;
        thumbnails.clearCache();
    }

    private void retire(Screen screen) {
        if (screen == null) return;
        screen.pageFrom = null;
        if (screen.pending != null) screen.pending.retired().set(true);
        screen.pending = null;
        if (screen.reading != null) screen.reading.cancel(true);
        screen.reading = null;
        if (screen.retryRead != null) main.removeCallbacks(screen.retryRead);
        screen.retryRead = null;
    }

    private void present(Visit current, Screen screen) {
        boolean appending = screen.pending != null && screen.pending.cursor() != null;
        int status = appending && screen.footer != null ? 0
                : screen.pending != null ? R.string.library_loading : screen.resultStatus;
        screen.status.setText(status == 0 ? "" : host.getText(status));
        screen.status.setVisibility(status == 0 ? View.GONE : View.VISIBLE);
        if (screen.footer != null) {
            int label = appending ? R.string.library_loading
                    : screen.retryMore ? R.string.library_retry_more : R.string.library_load_more;
            screen.footer.setText(label);
            screen.footer.setContentDescription(host.getText(label));
            boolean hadFooterFocus = screen.footer.hasFocus();
            screen.footer.setVisibility(screen.next == null ? View.GONE : View.VISIBLE);
            if (hadFooterFocus && screen.next == null) preferred(current, screen).requestFocus();
        }
        wirePanes(current);
    }

    private static boolean contains(Screen screen, View view) {
        for (var item : screen.shown) if (item.focus() == view) return true;
        return false;
    }

    private static View preferred(Visit current, Screen screen) {
        if (screen.remembered != null) return screen.remembered;
        if (!screen.shown.isEmpty()) return screen.shown.get(0).focus();
        return screen.footer != null && screen.next != null ? screen.footer : current.rail;
    }

    private void wirePanes(Visit current) {
        wireFocus(current, current.base);
        if (current.detail != null) wireFocus(current, current.detail);
    }

    private void wireFocus(Visit current, Screen screen) {
        boolean index = screen.playlistId == null;
        int left = screen == current.detail ? preferred(current, current.base).getId() : current.rail.getId();
        View gridEntry = index && current.detail != null && !current.detail.shown.isEmpty()
                ? preferred(current, current.detail) : null;
        var items = screen.shown;
        boolean more = screen.next != null && screen.footer != null;
        if (more) link(screen.footer, left, screen.footer.getId(),
                items.isEmpty() ? screen.footer : items.get(items.size() - 1).focus(), screen.footer);
        int columns = index ? 1 : COLUMNS;
        for (int i = 0; i < items.size(); i++) {
            View view = items.get(i).focus();
            int col = i % columns;
            int down = i + columns;
            boolean lastRow = down - col >= items.size();
            int right = col + 1 < columns && i + 1 < items.size() ? items.get(i + 1).focus().getId()
                    : gridEntry == null ? view.getId() : gridEntry.getId();
            link(view, col == 0 ? left : items.get(i - 1).focus().getId(), right,
                    i >= columns ? items.get(i - columns).focus() : view,
                    !lastRow ? items.get(Math.min(down, items.size() - 1)).focus()
                            : more ? screen.footer : view);
            if (screen.footer == null) view.setOnKeyListener(lastRow && screen.next != null ? (v, key, event) -> {
                if (key != android.view.KeyEvent.KEYCODE_DPAD_DOWN || !active(current, screen)) return false;
                if (event.getAction() == android.view.KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0
                        && screen.pending == null) {
                    screen.pageFrom = view;
                    load(current, screen, screen.next);
                }
                return true;
            } : null);
        }
    }

    private void updateSelector() {
        var current = visit;
        if (current == null || current.likes || current.base == null) return;
        boolean compact = current.grid.hasFocus();
        if (current.compact == compact) return;
        current.compact = compact;
        var size = current.selector.getLayoutParams();
        size.width = dp(compact ? SELECTOR_COMPACT_WIDTH : SELECTOR_WIDTH);
        current.selector.setLayoutParams(size);
        for (var item : current.base.shown) {
            var choice = (TextView) item.focus();
            choice.setText(compact ? "" : choice.getContentDescription());
        }
    }

    private static void updatePlaylistSelection(Visit current) {
        for (var item : current.base.shown) {
            item.focus().setSelected(current.detail != null && item.id().equals(current.detail.playlistId));
        }
    }

    private void sizePlaylistPanes(Visit current) {
        if (current.panes == null || !current.panes.isShown()) return;
        // Fit the two independent scrollers inside the activity's content viewport.
        var origin = new Rect();
        viewport.offsetDescendantRectToMyCoords(current.panes, origin);
        int height = Math.max(0, viewport.getHeight() - origin.top - viewport.getChildAt(0).getPaddingBottom());
        var size = current.panes.getLayoutParams();
        if (size.height != height) {
            size.height = height;
            current.panes.setLayoutParams(size);
        }
    }

    private ScrollView scrollPane() {
        var pane = new ScrollView(host);
        pane.setFocusable(false);
        return pane;
    }

    private static void attachPane(ScrollView pane, View content) {
        pane.addView(content, new FrameLayout.LayoutParams(MATCH, WRAP));
    }

    private static void link(View view, int left, int right, View up, View down) {
        view.setNextFocusLeftId(left);
        view.setNextFocusRightId(right);
        view.setNextFocusUpId(up.getId());
        view.setNextFocusDownId(down.getId());
    }

    private LinearLayout column() {
        var layout = new LinearLayout(host);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private TextView message() {
        var label = new TextView(host);
        label.setTextSize(17);
        label.setTextColor(Color.WHITE);
        label.setAlpha(.85f);
        label.setPadding(0, dp(5), 0, dp(7));
        label.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        return label;
    }

    private LinearLayout.LayoutParams controlSize() {
        var size = new LinearLayout.LayoutParams(WRAP, dp(44));
        size.bottomMargin = dp(5);
        size.setMarginEnd(dp(8));
        return size;
    }

    private int dp(int value) { return Math.round(value * host.getResources().getDisplayMetrics().density); }
}
