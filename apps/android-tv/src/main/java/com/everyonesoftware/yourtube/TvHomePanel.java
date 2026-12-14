package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.view.ViewTreeObserver;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.everyonesoftware.tuber.tv.R;
import java.time.LocalDate;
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
import java.util.function.BiFunction;

/** Recommendations for the committed active profile; no request is made for account artwork. */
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
    private final TextView firstHeading, refresh, status, paging;
    private final VideoThumbnails thumbnails;
    private final View publicationViewport;
    private final VideoPublicationDates publicationDates;
    private final ViewTreeObserver.OnPreDrawListener publicationVisibility = this::updatePublicationVisibility;
    private final LinkedHashMap<TextView, YouTubeAuth.Video> undatedCards = new LinkedHashMap<>();
    private final List<List<View>> rows = new ArrayList<>();
    private final Set<String> shownVideos = new HashSet<>();
    private final Set<String> usedCursors = new HashSet<>();
    private String nextCursor;
    private boolean retryPage;
    private TvAccounts.Selection selection;
    private AtomicBoolean pending;
    private Future<?> reading;
    private View suspendedFocus;
    private View headerEntry, rail;
    private boolean mounted;
    private boolean requestedThisVisit;

    public TvHomePanel(Activity host, TvAccounts accounts, BiFunction<Integer, Runnable, TextView> action, Runnable revalidate) {
        this.host = host;
        this.accounts = accounts;
        this.action = action;
        this.revalidate = revalidate;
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
        var shelfHeader = new LinearLayout(host);
        shelfHeader.setGravity(Gravity.CENTER_VERTICAL);
        firstHeading = shelfHeading();
        firstHeading.setVisibility(View.INVISIBLE);
        shelfHeader.addView(firstHeading, new LinearLayout.LayoutParams(0, -2, 1));
        refresh = action.apply(R.string.refresh_recommendations, this::refresh);
        shelfHeader.addView(refresh, new LinearLayout.LayoutParams(-2, dp(44)));
        root.addView(shelfHeader, new LinearLayout.LayoutParams(-1, -2));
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
            // The host also remounts synchronously when the active Home rail item is reselected.
            // Only an actual destination change ends the visit; suspension for playback does not.
            host.getWindow().getDecorView().post(() -> {
                if (!mounted) {
                    requestedThisVisit = false;
                    resetPaging();
                    updatePagingAction(false);
                }
            });
        }
        mounted = false;
        retire();
        thumbnails.setActive(false);
        publicationDates.setActive(false);
        headerEntry = rail = null;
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
        if (next == null && rail != null && (root.hasFocus() || suspendedFocus != null)) rail.requestFocus();
        else if (shelves.hasFocus() || paging.hasFocus()) refresh.requestFocus();
        suspendedFocus = null;
        retire();
        selection = next;
        requestedThisVisit = false;
        publicationDates.setActive(false);
        publicationDates.clearCache();
        undatedCards.clear();
        rows.clear();
        shownVideos.clear();
        resetPaging();
        updatePagingAction(false);
        shelves.removeAllViews();
        firstHeading.setVisibility(View.INVISIBLE);
        thumbnails.clearCache();
        status.setVisibility(View.GONE);
        root.setVisibility(next == null ? View.GONE : View.VISIBLE);
        if (mounted && next != null) thumbnails.setActive(true);
        wireFocus();
    }

    public View entry(View fallback) {
        return root.isShown() ? refresh : fallback;
    }

    public void wireFocus(View headerEntry, View rail) {
        this.headerEntry = headerEntry;
        this.rail = rail;
        wireFocus();
        // The host wires this panel only after the committed account snapshot is ready on Home.
        root.post(this::maybeLoad);
    }

    private void wireFocus() {
        if (rail == null || selection == null) return;
        int railId = rail.getId();
        boolean hasMore = nextCursor != null;
        int last = rows.isEmpty() ? refresh.getId() : nearest(rows.get(rows.size() - 1), 0);
        refresh.setNextFocusUpId(headerEntry.getId());
        refresh.setNextFocusLeftId(railId);
        refresh.setNextFocusRightId(refresh.getId());
        refresh.setNextFocusDownId(rows.isEmpty() ? (hasMore ? paging.getId() : refresh.getId())
                : rows.get(0).get(0).getId());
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
                card.setNextFocusUpId(r == 0 ? refresh.getId() : nearest(rows.get(r - 1), c));
                card.setNextFocusDownId(r == rows.size() - 1 ? (hasMore ? paging.getId() : card.getId())
                        : nearest(rows.get(r + 1), c));
            }
        }
    }

    private static int nearest(List<View> row, int column) { return row.get(Math.min(column, row.size() - 1)).getId(); }

    private void retire() {
        if (pending == null) return;
        pending.set(true);
        pending = null;
        if (reading != null) { reading.cancel(true); reading = null; }
        status.setVisibility(View.GONE);
        updatePagingAction(false);
    }

    private void maybeLoad() {
        if (!requestedThisVisit && root.hasWindowFocus()) refresh();
    }

    private void refresh() { request(null); }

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
        if (cursor == null) showStatus(R.string.recommendations_loading);
        else updatePagingAction(true);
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
        reading = reads.submit(() -> {
            try {
                var page = admitted.read(cursor, owner::get);
                host.runOnUiThread(() -> complete(owner, cursor, admitted.isCurrent() ? page : null, R.string.recommendations_failed));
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
        reading = null;
        if (page == null) {
            if (cursor == null || failure == R.string.recommendations_reconnect) showStatus(failure);
            if (cursor != null) {
                retryPage = true;
                updatePagingAction(false);
            }
            return;
        }
        if (cursor == null) {
            if (shelves.hasFocus() || paging.hasFocus()) refresh.requestFocus();
            undatedCards.clear();
            shelves.removeAllViews();
            firstHeading.setVisibility(View.INVISIBLE);
            rows.clear();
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
        wireFocus();
        if (paging.hasFocus()) {
            if (firstNewRow < rows.size()) rows.get(firstNewRow).get(0).requestFocus();
            else if (nextCursor == null) {
                (rows.isEmpty() ? refresh : rows.get(rows.size() - 1).get(0)).requestFocus();
            }
        }
        updatePagingAction(false);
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
        var heading = rows.isEmpty() ? firstHeading : shelfHeading();
        heading.setText(shelf.title().isBlank() ? host.getText(R.string.recommended) : shelf.title());
        if (heading == firstHeading) heading.setVisibility(View.VISIBLE);
        else shelves.addView(heading);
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
            var image = new ImageView(host);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setBackgroundColor(0xff2b3528);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            thumbnails.bind(image, video.videoId());
            var cell = column();
            cell.addView(image, new LinearLayout.LayoutParams(-1, dp(104)));
            card.setMaxLines(3);
            card.setEllipsize(TextUtils.TruncateAt.END);
            cell.addView(card, new LinearLayout.LayoutParams(-1, dp(73)));
            var size = new LinearLayout.LayoutParams(dp(CARD_WIDTH_DP), -2);
            size.rightMargin = dp(10);
            row.addView(cell, size);
            cards.add(card);
            if (!showPublication(card, video, null)) {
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
                showPublication(card, video, date);
                undatedCards.remove(card);
            }
        });
    }

    private boolean showPublication(TextView card, YouTubeAuth.Video video, LocalDate fallback) {
        String age = VideoPublication.age(host, video, fallback);
        var details = new ArrayList<String>(3);
        for (String value : new String[]{video.channel(), age, video.duration()}) {
            if (value != null && !value.isBlank()) details.add(value);
        }
        String byline = String.join(" · ", details);
        if (age != null && video.channel() != null && !video.channel().isBlank()) {
            // Preserve the date on a narrow TV card by trimming the channel before the age.
            String dateAndDuration = String.join(" · ", details.subList(1, details.size()));
            String suffix = " · " + dateAndDuration;
            float available = dp(CARD_WIDTH_DP) - card.getTotalPaddingLeft() - card.getTotalPaddingRight()
                    - card.getPaint().measureText(suffix);
            CharSequence channel = TextUtils.ellipsize(video.channel(), card.getPaint(), Math.max(0, available),
                    TextUtils.TruncateAt.END);
            byline = channel.length() == 0 ? dateAndDuration : channel + suffix;
        }
        card.setText(byline.isEmpty() ? video.title() : video.title() + "\n" + byline);
        details.add(0, video.title());
        card.setContentDescription(String.join(", ", details));
        card.setTooltipText(VideoPublication.tooltip(host, video, age, fallback));
        return age != null;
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
