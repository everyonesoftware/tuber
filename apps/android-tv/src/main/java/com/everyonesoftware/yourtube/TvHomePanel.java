package com.everyonesoftware.yourtube;

import com.everyonesoftware.tuber.tv.TvDiagnostics;

import android.app.Activity;

import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.HorizontalScrollView;

import android.widget.LinearLayout;
import android.view.KeyEvent;
import android.widget.TextView;
import com.everyonesoftware.tuber.tv.R;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BiConsumer;
import java.util.function.BiFunction;
import java.util.function.IntSupplier;

/** Recommendations for the committed active profile. */
public final class TvHomePanel {
    private static final int MAX_SHELVES = 24;
    private static final int MAX_CONTINUATIONS = 8;
    private static final int CARD_WIDTH_DP = 185;

    private final Activity host;
    private final TvAccounts accounts;
    private final Runnable revalidate;
    private final ExecutorService reads = Executors.newSingleThreadExecutor();
    private final BiFunction<Integer, Runnable, TextView> action;
    private final LinearLayout root, shelves;
    private final TextView status, pagingStatus, paging;

    private final Runnable entryChanged;
    private final BiConsumer<TvAccounts.Selection, String> ownerPhotoReady;
    private final VideoThumbnails thumbnails;
    private final View publicationViewport;
    private final VideoPublicationDates publicationDates;
    private final ViewTreeObserver.OnPreDrawListener beforeDraw = this::beforeDraw;
    private final ViewTreeObserver.OnGlobalFocusChangeListener pagingFocus = (before, after) -> onPagingFocus(after);
    private final LinkedHashMap<TextView, YouTubeAuth.Video> undatedCards = new LinkedHashMap<>();
    private final List<List<View>> rows = new ArrayList<>();
    private final List<View> shelfHeadings = new ArrayList<>();
    private final List<ShelfPaging> shelfPaging = new ArrayList<>();
    private final Set<String> shownVideos = new HashSet<>();
    private final Set<String> usedCursors = new HashSet<>();
    private String nextCursor;
    private boolean retryPage;

    private TvAccounts.Selection selection;
    private AtomicBoolean pending;
    private ShelfPaging pendingShelf;
    private boolean pagingInFlight;
    private Future<?> reading;
    private View suspendedFocus;
    private View loadingVideo, advanceFrom, lastFocusedCard;
    private View rail;
    private boolean mounted;
    private boolean requestedThisVisit;
    private final IntSupplier accentColor, borderColor;

    public TvHomePanel(Activity host, TvAccounts accounts, BiFunction<Integer, Runnable, TextView> action,
                       Runnable revalidate, Runnable entryChanged, BiConsumer<TvAccounts.Selection, String> ownerPhotoReady,
                       IntSupplier accentColor, IntSupplier borderColor) {
        this.host = host;

        this.accounts = accounts;
        this.action = action;
        this.revalidate = revalidate;
        this.entryChanged = entryChanged;
        this.ownerPhotoReady = ownerPhotoReady;
        this.accentColor = accentColor;
        this.borderColor = borderColor;
        root = new LinearLayout(host) {
            @Override public void onWindowFocusChanged(boolean focused) {
                super.onWindowFocusChanged(focused);
                if (focused) maybeLoad();
                onPagingFocus(focused ? findFocus() : null);
            }
        };
        root.setOrientation(LinearLayout.VERTICAL);
        thumbnails = new VideoThumbnails(root, R.id.image_binding);
        // Unlike the Home subtree, the activity content stays attached through destination changes.
        publicationViewport = host.findViewById(android.R.id.content);
        publicationViewport.getViewTreeObserver().addOnPreDrawListener(beforeDraw);
        publicationViewport.getViewTreeObserver().addOnGlobalFocusChangeListener(pagingFocus);
        publicationDates = new VideoPublicationDates(publicationViewport);
        status = new TextView(host);
        status.setTextSize(17);
        status.setVisibility(View.GONE);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status);
        shelves = column();
        root.addView(shelves, new LinearLayout.LayoutParams(-1, -2));
        pagingStatus = new TextView(host);
        pagingStatus.setText(R.string.recommendations_loading_more);
        pagingStatus.setTextSize(17);
        pagingStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        pagingStatus.setVisibility(View.GONE);
        root.addView(pagingStatus);
        paging = action.apply(R.string.recommendations_retry_page, this::retryMore);
        paging.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        paging.setVisibility(View.GONE);
        root.addView(paging, new LinearLayout.LayoutParams(-2, dp(44)));
        root.setVisibility(View.GONE);
    }

    public void mount(LinearLayout parent) {
        parent.addView(root, new LinearLayout.LayoutParams(-1, -2));
        mounted = true;
        thumbnails.setActive(true);
        var owner = selection;
        if (owner != null && owner.isCurrent()) {
            // A temporary detach retires the phone loader's bindings, not the existing shelf cards.
            for (var entry : new LinkedHashMap<>(undatedCards).entrySet()) {
                bindPublication(entry.getKey(), entry.getValue(), owner);
            }
        }
    }

    public void unmount() {
        if (mounted) {
            // Only an actual destination change ends the visit; suspension for playback does not.
            // Keep the same-profile cached rows and their cursor until a fresh first page succeeds.
            host.getWindow().getDecorView().post(() -> { if (!mounted) requestedThisVisit = false; });
        }
        mounted = false;
        lastFocusedCard = null;
        retire();
        thumbnails.setActive(false);
        publicationDates.setActive(false);
        rail = null;
        suspendedFocus = null;
    }

    public void suspend() {
        retire();
        if (root.hasFocus()) suspendedFocus = root.findFocus();
        root.setVisibility(View.GONE);
        thumbnails.setActive(false);
        publicationDates.setActive(false);
    }

    public void destroy() {
        unmount();
        reads.shutdownNow();
        publicationViewport.getViewTreeObserver().removeOnPreDrawListener(beforeDraw);
        publicationViewport.getViewTreeObserver().removeOnGlobalFocusChangeListener(pagingFocus);
    }

    public void setSelection(TvAccounts.Selection next) {
        if (Objects.equals(selection, next)) {
            root.setVisibility(next == null ? View.GONE : View.VISIBLE);
            if (mounted && next != null) {
                thumbnails.setActive(true);
                if (suspendedFocus != null && suspendedFocus.isShown()) suspendedFocus.requestFocus();
            }
            suspendedFocus = null;
            return;
        }
        if (rail != null && (root.hasFocus() || (next == null && suspendedFocus != null))) rail.requestFocus();
        suspendedFocus = null;
        retire();
        lastFocusedCard = null;
        selection = next;
        requestedThisVisit = false;
        publicationDates.setActive(false);
        publicationDates.clearCache();
        undatedCards.clear();
        rows.clear();
        shelfHeadings.clear();
        shownVideos.clear();
        shelfPaging.clear();
        resetPaging();
        shelves.removeAllViews();
        updatePagingFooter();
        thumbnails.clearCache();
        status.setVisibility(View.GONE);
        root.setVisibility(next == null ? View.GONE : View.VISIBLE);
        if (mounted && next != null) thumbnails.setActive(true);
        wireFocus();
    }

    public boolean isTopShelfCard(View view) {
        return mounted && root.isShown() && !rows.isEmpty() && rows.get(0).contains(view);
    }

    public View shelfHeadingFor(View card) {
        if (card != null && mounted && root.isShown()) {
            for (int i = 0; i < rows.size(); i++) {
                if (rows.get(i).contains(card)) return shelfHeadings.get(i);
            }
        }
        return null;
    }

    public View entry(View fallback) {
        if (!root.isShown()) return fallback;
        if (!rows.isEmpty()) return rows.get(0).get(0);
        return paging.isShown() ? paging : fallback;
    }

    public View railReturn(View fallback) {
        return shelfHeadingFor(lastFocusedCard) == null ? fallback : lastFocusedCard;
    }

    public boolean isPagingAction(View view) { return view == paging && paging.isShown(); }

    public void wireFocus(View rail) {
        this.rail = rail;
        wireFocus();
        // The host wires this panel only after the committed account snapshot is ready on Home.
        root.post(this::maybeLoad);
    }

    private void wireFocus() {
        if (rail == null || selection == null) return;
        int railId = rail.getId();
        boolean showRetry = paging.isShown();
        int last = rows.isEmpty() ? paging.getId() : nearest(rows.get(rows.size() - 1), 0);
        paging.setNextFocusUpId(last);
        paging.setNextFocusLeftId(railId);
        paging.setNextFocusRightId(paging.getId());
        paging.setNextFocusDownId(paging.getId());
        for (int r = 0; r < rows.size(); r++) {
            List<View> row = rows.get(r);
            for (int c = 0; c < row.size(); c++) {
                View card = row.get(c);
                card.setNextFocusLeftId(c == 0 ? railId : row.get(c - 1).getId());
                card.setNextFocusRightId(c == row.size() - 1 ? card.getId() : row.get(c + 1).getId());
                card.setNextFocusUpId(r == 0 ? card.getId() : nearest(rows.get(r - 1), c));
                card.setNextFocusDownId(r == rows.size() - 1 ? (showRetry ? paging.getId() : card.getId())
                        : nearest(rows.get(r + 1), c));
            }
        }
    }

    private static int nearest(List<View> row, int column) { return row.get(Math.min(column, row.size() - 1)).getId(); }

    private void retire() {
        advanceFrom = null;
        showPagingBorder(null);
        SubscriptionLoadingBorder.hide(rail);
        if (pending == null) return;
        pending.set(true);
        pending = null;
        pendingShelf = null;
        pagingInFlight = false;
        if (reading != null) { reading.cancel(true); reading = null; }
        status.setVisibility(View.GONE);
        updatePagingFooter();
    }

    private void maybeLoad() {
        if (!requestedThisVisit && root.hasWindowFocus()) request(null);
    }

    public void refreshFromRail() {
        if (rail == null || !root.isShown()) return;
        // Join an in-flight first page, but replace paging work with a fresh first page.
        if (pagingInFlight) retire();
        request(null);
    }

    private void retryMore() {
        if (retryPage && nextCursor != null) request(nextCursor);
    }

    private boolean pageAtEdge(View card, int key, KeyEvent event, ShelfPaging shelf) {
        if (!card.isFocused() || !root.hasWindowFocus() || shelfPaging.isEmpty()) return false;
        boolean horizontal = key == KeyEvent.KEYCODE_DPAD_RIGHT && shelf.next != null
                && shelf.cards.get(shelf.cards.size() - 1) == card;
        boolean vertical = key == KeyEvent.KEYCODE_DPAD_DOWN && nextCursor != null && !retryPage
                && shelfPaging.get(shelfPaging.size() - 1) == shelf;
        if (!horizontal && !vertical) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            request(horizontal ? shelf.next : nextCursor, horizontal ? shelf : null);
        }
        return true;
    }

    private void request(String cursor) {
        request(cursor, null);
    }

    private void request(String cursor, ShelfPaging shelf) {
        if (!mounted || rail == null || !root.isShown() || selection == null || pending != null
                || host.isFinishing()) return;
        if (!selection.isCurrent()) { recheckSelection(); return; }
        if (cursor == null) requestedThisVisit = true;
        var owner = new AtomicBoolean();
        var expected = selection;
        pending = owner;
        pendingShelf = shelf;
        pagingInFlight = cursor != null;
        if (cursor == null) {
            status.setVisibility(View.GONE);
            SubscriptionLoadingBorder.show(rail, accentColor.getAsInt(), borderColor.getAsInt());
        } else {
            updatePagingFooter();
            View focused = root.findFocus();
            var origin = shelf == null ? (rows.isEmpty() ? List.of() : rows.get(rows.size() - 1)) : shelf.cards;
            if (focused != null && root.hasWindowFocus() && origin.contains(focused)) advanceFrom = focused;
            onPagingFocus(focused);
        }
        TvAccounts.WORKER.execute(() -> {
            try {
                var admitted = accounts.prepareHome(expected, owner::get);
                host.runOnUiThread(() -> startRead(owner, cursor, admitted));
            } catch (TvAccounts.Failure failure) {
                int message = failure.reason() == TvAccounts.Failure.Reason.RECONNECT
                        ? R.string.recommendations_reconnect : R.string.recommendations_failed;
                host.runOnUiThread(() -> complete(owner, cursor, null, message));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                host.runOnUiThread(() -> complete(owner, cursor, null, R.string.recommendations_failed));
            }
        });
    }

    private void startRead(AtomicBoolean owner, String cursor, TvAccounts.HomeRead admitted) {
        if (pending != owner || !mounted || host.isFinishing()) return;
        if (admitted == null || !admitted.isCurrent()) {
            // The saved identity changed before admission. Private rows are not stale-network data.
            recheckSelection();
            return;
        }
        var expected = selection;
        boolean horizontal = pendingShelf != null;
        reading = reads.submit(() -> {
            try {
                var page = horizontal ? shelfResult(admitted.readShelf(cursor, owner::get)) : admitted.read(cursor, owner::get);
                host.runOnUiThread(() -> complete(owner, cursor, admitted.isCurrent() ? page : null, R.string.recommendations_failed));
                if (cursor == null && page != null) admitted.loadOwnerPhoto(owner::get,
                        source -> host.runOnUiThread(() -> ownerPhotoReady.accept(expected, source)));
            } catch (TvAccounts.Failure failure) {
                host.runOnUiThread(() -> complete(owner, cursor, null, R.string.recommendations_failed));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                host.runOnUiThread(() -> complete(owner, cursor, null, R.string.recommendations_failed));
            }
        });
    }

    private void recheckSelection() {
        setSelection(null);
        revalidate.run();
    }

    private static YouTubeAuth.HomePage shelfResult(YouTubeAuth.HomeShelf shelf) {
        return shelf == null ? null : new YouTubeAuth.HomePage(List.of(shelf), shelf.next());
    }

    private void complete(AtomicBoolean owner, String cursor, YouTubeAuth.HomePage page, int failure) {
        if (pending != owner || !mounted || host.isFinishing()) return;
        if (!selection.isCurrent()) { recheckSelection(); return; }
        if (page == null) TvDiagnostics.record(TvDiagnostics.Event.HOME_ERROR);
        pending = null;
        var pagedShelf = pendingShelf;
        pendingShelf = null;
        pagingInFlight = false;
        reading = null;
        View previousCard = advanceFrom;
        advanceFrom = null;
        showPagingBorder(null);
        SubscriptionLoadingBorder.hide(rail);
        if (pagedShelf != null) {
            finishShelfPage(pagedShelf, cursor, page, previousCard);
            if (page == null && failure == R.string.recommendations_reconnect) showStatus(failure);
            return;
        }
        if (page == null) {
            if (cursor == null || failure == R.string.recommendations_reconnect) showStatus(failure);
            if (cursor != null) {
                retryPage = true;
            }
            updatePagingFooter();
            entryChanged.run();
            return;
        }
        View oldFocus = cursor == null ? root.findFocus() : null;
        Object focusedVideo = oldFocus == null ? null : oldFocus.getTag();
        if (cursor == null) {
            if (oldFocus != null) rail.requestFocus();
            lastFocusedCard = null;
            undatedCards.clear();
            shelves.removeAllViews();
            rows.clear();
            shelfHeadings.clear();
            shownVideos.clear();
            shelfPaging.clear();
            resetPaging();
        } else {
            usedCursors.add(cursor);
        }
        int firstNewRow = rows.size();
        int column = previousCard == null || rows.isEmpty() ? -1 : rows.get(firstNewRow - 1).indexOf(previousCard);
        for (var shelf : page.shelves()) {
            if (rows.size() >= MAX_SHELVES) break;
            var unique = new ArrayList<YouTubeAuth.Video>();
            for (var video : shelf.videos()) {
                if (shownVideos.add(video.videoId())) unique.add(video);
            }
            if (!unique.isEmpty()) addShelf(new YouTubeAuth.HomeShelf(shelf.title(), unique, shelf.next()));
        }
        nextCursor = page.next();
        if (rows.size() >= MAX_SHELVES || usedCursors.size() >= MAX_CONTINUATIONS
                || usedCursors.contains(nextCursor)) nextCursor = null;
        retryPage = false;
        if (rows.isEmpty() && nextCursor == null) showStatus(R.string.no_recommendations);
        else status.setVisibility(View.GONE);
        updatePagingFooter();
        entryChanged.run();
        if (oldFocus != null) {
            View replacement = focusedVideo == null ? null : shelves.findViewWithTag(focusedVideo);
            (replacement == null ? entry(rail) : replacement).requestFocus();
        } else if (column >= 0 && firstNewRow < rows.size() && previousCard.isFocused() && root.hasWindowFocus()) {
            var row = rows.get(firstNewRow);
            row.get(Math.min(column, row.size() - 1)).requestFocus();
        }
        // A cursor-only page has no last card to initiate directional paging.
        if (rows.isEmpty() && nextCursor != null) request(nextCursor);
    }

    private void resetPaging() {
        nextCursor = null;
        usedCursors.clear();
        retryPage = false;
    }

    private void updatePagingFooter() {
        boolean showRetry = nextCursor != null && retryPage && !pagingInFlight;
        if (!showRetry && paging.hasFocus()) {
            View previous = rows.isEmpty() ? rail : rows.get(rows.size() - 1).get(0);
            if (previous != null) previous.requestFocus();
        }
        paging.setVisibility(showRetry ? View.VISIBLE : View.GONE);
        pagingStatus.setVisibility(pagingInFlight ? View.VISIBLE : View.GONE);
        wireFocus();
    }

    private void onPagingFocus(View focused) {
        if (advanceFrom != focused) advanceFrom = null;
        boolean onCard = shelfHeadingFor(focused) != null;
        if (onCard) lastFocusedCard = focused;
        showPagingBorder(pagingInFlight && root.hasWindowFocus() && onCard ? focused : null);
    }

    private void showPagingBorder(View card) {
        if (card == loadingVideo) return;
        SubscriptionLoadingBorder.hide(loadingVideo);
        loadingVideo = card;
        if (card != null) SubscriptionLoadingBorder.show(card, accentColor.getAsInt(), borderColor.getAsInt());
    }

    private void addShelf(YouTubeAuth.HomeShelf shelf) {
        var heading = shelfHeading();
        heading.setText(shelf.title().isBlank() ? host.getText(R.string.recommended) : shelf.title());
        shelves.addView(heading);
        shelfHeadings.add(heading);
        var scroll = new HorizontalScrollView(host);
        scroll.setFocusable(false);
        scroll.setHorizontalScrollBarEnabled(false);
        var row = new LinearLayout(host);
        scroll.addView(row);
        shelves.addView(scroll);
        var paging = new ShelfPaging(row, shelf.next());
        rows.add(paging.cards);
        shelfPaging.add(paging);
        appendVideos(paging, shelf.videos());
    }

    private static final class ShelfPaging {
        final LinearLayout row;
        final List<View> cards = new ArrayList<>();
        final Set<String> used = new HashSet<>();
        final Set<String> videos = new HashSet<>();
        String next;

        ShelfPaging(LinearLayout row, String next) { this.row = row; this.next = next; }
    }

    private void finishShelfPage(ShelfPaging shelf, String cursor, YouTubeAuth.HomePage page, View previous) {
        int firstNew = shelf.cards.size();
        if (page != null) {
            shelf.used.add(cursor);
            appendVideos(shelf, page.shelves().get(0).videos());
            shelf.next = shelf.used.size() >= MAX_CONTINUATIONS || shelf.used.contains(page.next()) ? null : page.next();
        }
        updatePagingFooter();
        if (previous != null && previous.isFocused() && root.hasWindowFocus() && firstNew < shelf.cards.size()) {
            shelf.cards.get(firstNew).requestFocus();
        }
    }

    private void appendVideos(ShelfPaging shelf, List<YouTubeAuth.Video> videos) {
        var owner = selection;
        for (var video : videos) {
            if (!shelf.videos.add(video.videoId())) continue;
            shownVideos.add(video.videoId());
            var card = action.apply(R.string.playback_open, () -> {
                if (owner == selection && owner.isCurrent()) TvPlaybackActivity.open(host, video);
                else recheckSelection();
            });
            card.setTag(video.videoId());
            card.setOnKeyListener((view, key, event) -> pageAtEdge(view, key, event, shelf));
            var cell = new TvVideoCard(host, thumbnails, video, card, TvVideoCard.Layout.SHELF, null);
            var size = new LinearLayout.LayoutParams(dp(CARD_WIDTH_DP), -2);
            size.rightMargin = dp(10);
            shelf.row.addView(cell, size);
            shelf.cards.add(card);
            if (!cell.hasPublication()) {
                undatedCards.put(card, video);
                bindPublication(card, video, owner);
            }
        }
    }

    private TextView shelfHeading() {
        var heading = new TextView(host);
        heading.setTextSize(23);
        heading.setPadding(0, dp(12), dp(8), dp(5));
        if (android.os.Build.VERSION.SDK_INT >= 28) heading.setAccessibilityHeading(true);
        return heading;
    }

    private boolean beforeDraw() {
        publicationDates.setActive(mounted && root.isShown()
                && selection != null && selection.isCurrent() && !host.isFinishing());

        return true;
    }

    private void bindPublication(TextView card, YouTubeAuth.Video video, TvAccounts.Selection owner) {
        // The thumbnail and text are one card. Clipping only the text during D-pad scroll
        // must not cancel a lookup while the rest of that card is still visible.
        publicationDates.bind((View) card.getParent(), video, date -> {
            if (mounted && owner == selection && owner.isCurrent() && undatedCards.get(card) == video) {
                ((TvVideoCard) card.getParent()).showPublication(date);
                undatedCards.remove(card);
            }
        });
    }

    private void showStatus(int message) {
        status.setText(message);
        status.setVisibility(View.VISIBLE);
    }

    private LinearLayout column() {
        var column = new LinearLayout(host);
        column.setOrientation(LinearLayout.VERTICAL);
        return column;
    }

    private int dp(int value) { return Math.round(host.getResources().getDisplayMetrics().density * value); }
}
