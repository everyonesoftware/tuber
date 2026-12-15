package com.everyonesoftware.yourtube;

import android.app.Activity;

import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.HorizontalScrollView;

import android.widget.LinearLayout;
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
    private final TextView status, paging;
    private final Runnable entryChanged;
    private final BiConsumer<TvAccounts.Selection, String> ownerPhotoReady;
    private final VideoThumbnails thumbnails;
    private final View publicationViewport;
    private final VideoPublicationDates publicationDates;
    private final ViewTreeObserver.OnPreDrawListener publicationVisibility = this::updatePublicationVisibility;
    private final LinkedHashMap<TextView, YouTubeAuth.Video> undatedCards = new LinkedHashMap<>();
    private final List<List<View>> rows = new ArrayList<>();
    private final List<View> shelfHeadings = new ArrayList<>();
    private final Set<String> shownVideos = new HashSet<>();
    private final Set<String> usedCursors = new HashSet<>();
    private String nextCursor;
    private boolean retryPage;
    private TvAccounts.Selection selection;
    private AtomicBoolean pending;
    private boolean pagingInFlight;
    private boolean focusAfterRefresh;
    private Future<?> reading;
    private View suspendedFocus;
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
            }
        };
        root.setOrientation(LinearLayout.VERTICAL);
        thumbnails = new VideoThumbnails(root, R.id.image_binding);
        // Unlike the Home subtree, the activity content stays attached through destination changes.
        publicationViewport = host.findViewById(android.R.id.content);
        publicationViewport.getViewTreeObserver().addOnPreDrawListener(publicationVisibility);
        publicationDates = new VideoPublicationDates(publicationViewport);
        status = new TextView(host);
        status.setTextSize(17);
        status.setVisibility(View.GONE);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status);
        shelves = column();
        root.addView(shelves, new LinearLayout.LayoutParams(-1, -2));
        paging = action.apply(R.string.recommendations_load_more, this::loadMore);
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
        publicationViewport.getViewTreeObserver().removeOnPreDrawListener(publicationVisibility);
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
        selection = next;
        requestedThisVisit = false;
        publicationDates.setActive(false);
        publicationDates.clearCache();
        undatedCards.clear();
        rows.clear();
        shelfHeadings.clear();
        shownVideos.clear();
        resetPaging();
        updatePagingAction(false);
        shelves.removeAllViews();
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

    public void wireFocus(View rail) {
        this.rail = rail;
        wireFocus();
        // The host wires this panel only after the committed account snapshot is ready on Home.
        root.post(this::maybeLoad);
    }

    private void wireFocus() {
        if (rail == null || selection == null) return;
        int railId = rail.getId();
        boolean hasMore = nextCursor != null;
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
                card.setNextFocusDownId(r == rows.size() - 1 ? (hasMore ? paging.getId() : card.getId())
                        : nearest(rows.get(r + 1), c));
            }
        }
    }

    private static int nearest(List<View> row, int column) { return row.get(Math.min(column, row.size() - 1)).getId(); }

    private void retire() {
        focusAfterRefresh = false;
        SubscriptionLoadingBorder.hide(rail);
        if (pending == null) return;
        pending.set(true);
        pending = null;
        pagingInFlight = false;
        if (reading != null) { reading.cancel(true); reading = null; }
        status.setVisibility(View.GONE);
        updatePagingAction(false);
    }

    private void maybeLoad() {
        if (!requestedThisVisit && root.hasWindowFocus()) request(null);
    }

    public void refreshFromRail() {
        if (rail == null || !root.isShown()) return;
        // Join an in-flight first page, but replace paging work with a fresh first page.
        if (pagingInFlight) retire();
        focusAfterRefresh = true;
        request(null);
    }

    private void loadMore() {
        if (nextCursor != null) request(nextCursor);
    }

    private void request(String cursor) {
        if (!mounted || rail == null || !root.isShown() || selection == null || pending != null
                || host.isFinishing()) return;
        if (!selection.isCurrent()) { recheckSelection(); return; }
        if (cursor == null) requestedThisVisit = true;
        var owner = new AtomicBoolean();
        var expected = selection;
        pending = owner;
        pagingInFlight = cursor != null;
        if (cursor == null) {
            status.setVisibility(View.GONE);
            SubscriptionLoadingBorder.show(rail, accentColor.getAsInt(), borderColor.getAsInt());
        } else updatePagingAction(true);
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
        reading = reads.submit(() -> {
            try {
                var page = admitted.read(cursor, owner::get);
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

    private void complete(AtomicBoolean owner, String cursor, YouTubeAuth.HomePage page, int failure) {
        if (pending != owner || !mounted || host.isFinishing()) return;
        if (!selection.isCurrent()) { recheckSelection(); return; }
        pending = null;
        pagingInFlight = false;
        reading = null;
        SubscriptionLoadingBorder.hide(rail);
        // Don't take focus back from another control the user moved to while waiting.
        boolean fromRail = cursor == null && focusAfterRefresh && rail.isFocused() && rail.hasWindowFocus();
        focusAfterRefresh = false;
        if (page == null) {
            if (cursor == null || failure == R.string.recommendations_reconnect) showStatus(failure);
            if (cursor != null) {
                retryPage = true;
                updatePagingAction(false);
            }
            if (fromRail) entry(rail).requestFocus();
            return;
        }
        View oldFocus = cursor == null ? root.findFocus() : null;
        Object focusedVideo = oldFocus == null ? null : oldFocus.getTag();
        if (cursor == null) {
            if (oldFocus != null) rail.requestFocus();
            undatedCards.clear();
            shelves.removeAllViews();
            rows.clear();
            shelfHeadings.clear();
            shownVideos.clear();
            resetPaging();
        } else {
            usedCursors.add(cursor);
        }
        int firstNewRow = rows.size();
        for (var shelf : page.shelves()) {
            if (rows.size() >= MAX_SHELVES) break;
            var unique = new ArrayList<YouTubeAuth.Video>();
            for (var video : shelf.videos()) {
                if (shownVideos.add(video.videoId())) unique.add(video);
            }
            if (!unique.isEmpty()) addShelf(new YouTubeAuth.HomeShelf(shelf.title(), unique));
        }
        nextCursor = page.next();
        if (rows.size() >= MAX_SHELVES || usedCursors.size() >= MAX_CONTINUATIONS
                || usedCursors.contains(nextCursor)) nextCursor = null;
        retryPage = false;
        if (rows.isEmpty() && nextCursor == null) showStatus(R.string.no_recommendations);
        else status.setVisibility(View.GONE);
        if (cursor != null && paging.hasFocus()) {
            if (firstNewRow < rows.size()) rows.get(firstNewRow).get(0).requestFocus();
            else if (nextCursor == null) {
                (rows.isEmpty() ? rail : rows.get(rows.size() - 1).get(0)).requestFocus();
            }
        }
        updatePagingAction(false);
        entryChanged.run();
        if (oldFocus != null) {
            View replacement = focusedVideo == null ? null : shelves.findViewWithTag(focusedVideo);
            (replacement == null ? entry(rail) : replacement).requestFocus();
        } else if (fromRail) {
            entry(rail).requestFocus();
        }
    }

    private void resetPaging() {
        nextCursor = null;
        usedCursors.clear();
        retryPage = false;
    }

    private void updatePagingAction(boolean loading) {
        int label = loading ? R.string.recommendations_loading_more
                : retryPage ? R.string.recommendations_retry_page : R.string.recommendations_load_more;
        paging.setText(label);
        paging.setContentDescription(host.getText(label));
        paging.setVisibility(nextCursor == null ? View.GONE : View.VISIBLE);
    }

    private void addShelf(YouTubeAuth.HomeShelf shelf) {
        var owner = selection;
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
        var cards = new ArrayList<View>();
        rows.add(cards);
        for (var video : shelf.videos()) {
            var card = action.apply(R.string.playback_open, () -> {
                if (owner == selection && owner.isCurrent()) TvPlaybackActivity.open(host, video);
                else recheckSelection();
            });
            card.setTag(video.videoId());
            var cell = new TvVideoCard(host, thumbnails, video, card, TvVideoCard.Layout.SHELF, null);
            var size = new LinearLayout.LayoutParams(dp(CARD_WIDTH_DP), -2);
            size.rightMargin = dp(10);
            row.addView(cell, size);
            cards.add(card);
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

    private boolean updatePublicationVisibility() {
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
