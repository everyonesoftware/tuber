package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.app.AlertDialog;
import android.os.Build;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.view.textclassifier.TextClassifier;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.everyonesoftware.tuber.tv.R;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.IdentityHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicLong;
import java.util.function.BiFunction;

/** An activity-owned visit to one private feed with explicit continuation paging. */
public final class TvVideoFeedPanel {
    public enum Feed {
        HISTORY(R.string.feed_refresh_history, R.string.feed_loading_history, R.string.no_history,
                R.string.feed_history_failed, R.string.feed_history_signed_out,
                R.string.feed_history_load_older, R.string.feed_history_loading_older, R.string.feed_history_retry_older),
        SUBSCRIPTIONS(R.string.feed_refresh_subscriptions, R.string.feed_loading_subscriptions,
                R.string.no_subscriptions, R.string.feed_subscriptions_failed, R.string.feed_subscriptions_signed_out,
                R.string.feed_subscriptions_load_more, R.string.feed_subscriptions_loading_more, R.string.feed_subscriptions_retry_more);

        final int refresh, loading, empty, failed, signedOut;
        final int loadMore, loadingMore, retryMore;
        Feed(int refresh, int loading, int empty, int failed, int signedOut, int loadMore, int loadingMore, int retryMore) {
            this.refresh = refresh;
            this.loading = loading;
            this.empty = empty;
            this.failed = failed;
            this.signedOut = signedOut;
            this.loadMore = loadMore;
            this.loadingMore = loadingMore;
            this.retryMore = retryMore;
        }
    }

    private static final int MATCH = -1, WRAP = -2;
    private static final int CARD_LIMIT = 250, PAGE_LIMIT = 12;
    private final Activity host;
    private final TvAccounts accounts;
    private final BiFunction<Integer, Runnable, TextView> action;
    private final Runnable revalidate;
    private final Runnable manageAccount;
    private final VideoThumbnails thumbnails;
    // A retired transport can still be draining when the other destination is opened.
    private final ExecutorService reads = Executors.newFixedThreadPool(2);
    private final TvChannelActions channelActions;
    private Visit visit;

    private record Request(TvAccounts.Selection selection, YouTubeAuth.SubscriptionChannel channel,
                           TvAccounts.FeedCursor cursor, AtomicBoolean retired) {
        Request(TvAccounts.Selection selection, YouTubeAuth.SubscriptionChannel channel, TvAccounts.FeedCursor cursor) {
            this(selection, channel, cursor, new AtomicBoolean());
        }
    }

    private record Page(List<YouTubeAuth.Video> videos, TvAccounts.FeedCursor next,
                        TvChannelActions.Catalog catalog) {
        Page(List<YouTubeAuth.Video> videos, String token, String target, TvChannelActions.Catalog catalog) {
            this(videos, token == null ? null : new TvAccounts.FeedCursor(token, target), catalog);
        }
    }
    private record Card(YouTubeAuth.Video video, View row, View action, View channelOptions) { }
    private record QueryDraft(String text, int start, int end) { }

    // Only the active filter has mounted card views; other filters retain their data and cursors.
    private static final class Snapshot {
        final List<YouTubeAuth.Video> videos = new ArrayList<>();
        final HashSet<String> shownIds = new HashSet<>(), consumedTokens = new HashSet<>();
        TvAccounts.FeedCursor next;
        boolean retry, settled;
        int status;

        void clearPage() {
            videos.clear();
            shownIds.clear();
            consumedTokens.clear();
            next = null;
            retry = false;
        }
    }

    private final class Visit {
        final Feed feed;
        final LinearLayout root = column(), rows = column();
        final TextView refresh, filter, footer, status = new TextView(host);
        final List<Card> cards = new ArrayList<>();
        final IdentityHashMap<YouTubeAuth.SubscriptionChannel, Snapshot> channelPages = new IdentityHashMap<>();
        final AtomicLong catalogReads = new AtomicLong(); // Shared by aggregate feed and post-edit reads.
        long appliedCatalogRead; // Main thread only; failed reads do not advance it.
        AtomicBoolean channelVisitRetired = new AtomicBoolean();
        List<YouTubeAuth.SubscriptionChannel> channels = Collections.emptyList();
        YouTubeAuth.SubscriptionChannel channel;
        Snapshot all = new Snapshot(), state = all;
        AlertDialog picker;
        final EditText editor;
        final TextView noMatches;
        QueryDraft suspendedQuery;
        TvAccounts.Selection selection;
        boolean verified;
        Request pending;
        Future<?> reading;
        View back, returnFocus;
        int railId, headerId;

        Visit(Feed feed) {
            this.feed = feed;
            refresh = action.apply(feed.refresh, () -> {
                if (state.status == R.string.account_reconnect) manageAccount.run();
                else load(this, null);
            });
            refresh.setVisibility(View.GONE);
            var controls = new LinearLayout(host);
            controls.setGravity(Gravity.CENTER_VERTICAL);
            controls.addView(refresh, new LinearLayout.LayoutParams(WRAP, dp(44)));
            if (feed == Feed.HISTORY) {
                filter = null;
                editor = historyEditor(this);
                var inputSize = new LinearLayout.LayoutParams(0, dp(50), 1);
                inputSize.setMarginStart(dp(12));
                controls.addView(editor, inputSize);

                noMatches = new TextView(host);
                noMatches.setText(R.string.feed_history_no_matches);
                noMatches.setTextColor(0xffc5cbba);
                noMatches.setTextSize(17);
                noMatches.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                noMatches.setVisibility(View.GONE);
            } else {
                editor = null;
                noMatches = null;
                filter = action.apply(R.string.feed_subscriptions_all, () -> openFilters(this));
                filter.setVisibility(View.GONE);
                filter.setSingleLine(true);
                filter.setEllipsize(TextUtils.TruncateAt.END);
                filter.setMaxWidth(dp(490));
                var filterSize = new LinearLayout.LayoutParams(WRAP, dp(44));
                filterSize.setMarginStart(dp(12));
                controls.addView(filter, filterSize);
            }
            root.addView(controls, new LinearLayout.LayoutParams(MATCH, WRAP));
            status.setTextColor(0xffc5cbba);
            status.setTextSize(17);
            status.setPadding(0, dp(5), 0, dp(7));
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            root.addView(status);
            if (noMatches != null) root.addView(noMatches);
            root.addView(rows, new LinearLayout.LayoutParams(MATCH, WRAP));
            footer = action.apply(feed.loadMore, () -> loadMore(this));
            footer.setVisibility(View.GONE);
            footer.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            root.addView(footer, new LinearLayout.LayoutParams(WRAP, dp(44)));

            showStatus(this, R.string.feed_checking_account);
        }
    }

    public TvVideoFeedPanel(Activity host, TvAccounts accounts, View viewport,
                            BiFunction<Integer, Runnable, TextView> action, Runnable revalidate, Runnable manageAccount) {
        this.host = host;
        this.accounts = accounts;
        this.action = action;
        this.revalidate = revalidate;
        this.manageAccount = manageAccount;
        channelActions = new TvChannelActions(host, accounts, reads);
        thumbnails = new VideoThumbnails(viewport, R.id.image_binding);
        thumbnails.setActive(false);
        // A fast player Back may regain this window before the Activity ever stops.
        viewport.getViewTreeObserver().addOnWindowFocusChangeListener(focused -> {
            var current = visit;
            if (focused && current != null && current.verified && current.returnFocus != null) {
                if (current.selection != null && current.selection.isCurrent()) restoreFocus(current);
                else recheckSelection();
            }
        });
    }

    public void mount(LinearLayout parent, Feed feed) {
        visit = new Visit(feed);
        parent.addView(visit.root, new LinearLayout.LayoutParams(MATCH, WRAP));
    }

    public void unmount() {
        var old = visit;
        visit = null;
        if (old == null) return;
        retireChannelVisit(old);
        retire(old);
        dismissFilters(old);
        thumbnails.setActive(false);
        thumbnails.clearCache();
        old.verified = false;
        clearQuery(old);
        old.cards.clear();
        old.rows.removeAllViews();
        clearFilters(old);
        old.returnFocus = null;
    }

    public void destroy() {
        unmount();
        reads.shutdownNow();
    }

    public void suspend() {
        var current = visit;
        if (current == null) return;
        if (current.returnFocus == null && current.root.hasFocus()) current.returnFocus = current.root.findFocus();
        if (current.verified && current.editor != null) {
            // Keep only a visit-local draft, never a populated input view while ownership is unverified.
            var editor = current.editor;
            current.suspendedQuery = new QueryDraft(editor.getText().toString(), editor.getSelectionStart(), editor.getSelectionEnd());
        }
        current.verified = false;
        retireChannelVisit(current);
        retire(current);
        dismissFilters(current);
        thumbnails.setActive(false);
        hideEditor(current);
        current.rows.setVisibility(View.GONE);
        current.refresh.setVisibility(View.GONE);
        updateFilterAction(current);
        updatePagingAction(current);
        showStatus(current, R.string.feed_checking_account);
        wireFocus(current);
    }

    public void setSelection(TvAccounts.Selection next) {
        var current = visit;
        if (current == null) return;
        if (!Objects.equals(current.selection, next)) {
            boolean hadCardFocus = current.rows.hasFocus() || current.footer.hasFocus()
                    || current.filter != null && current.filter.hasFocus()
                    || current.editor != null && current.editor.hasFocus();
            current.verified = false;
            retireChannelVisit(current);
            retire(current);
            dismissFilters(current);
            current.returnFocus = null;
            clearFilters(current);
            current.selection = next;
            if (hadCardFocus && current.back != null) current.back.requestFocus();
            clearQuery(current);
            current.rows.removeAllViews();
            current.cards.clear();

            thumbnails.clearCache();
        }
        if (current.editor != null && next != null) {
            var draft = current.suspendedQuery;
            current.suspendedQuery = null;
            if (draft != null) {
                current.editor.setText(draft.text());
                if (draft.start() >= 0 && draft.end() >= 0) current.editor.setSelection(draft.start(), draft.end());
            }
            current.editor.setVisibility(View.VISIBLE);
        }
        current.verified = true;
        updateAction(current);
        updateFilterAction(current);
        current.rows.setVisibility(next == null ? View.GONE : View.VISIBLE);
        presentRows(current);
        if (next != null) restoreFocus(current);
        if (next == null) showStatus(current, current.feed.signedOut);
        else if (current.pending == null) {
            if (current.state.settled) showStatus(current, current.state.status);
            else load(current, null);
        }
    }

    private static void restoreFocus(Visit current) {
        var target = current.returnFocus;
        current.returnFocus = null;
        if (target != null && target.isShown()) target.requestFocus();
    }

    public View entry(View fallback) {
        var current = visit;
        return current != null && current.verified && current.selection != null ? current.refresh : fallback;
    }

    private void updateFilterAction(Visit current) {
        if (current.filter == null) return;
        boolean show = current.verified && current.selection != null && !current.channels.isEmpty();
        CharSequence name = show && current.channel != null ? current.channel.name() : host.getText(R.string.feed_subscriptions_all);
        current.filter.setText(name);
        current.filter.setContentDescription(host.getString(R.string.feed_subscriptions_filter, name));
        if (!show && current.verified && current.filter.hasFocus()) current.refresh.requestFocus();
        current.filter.setVisibility(show ? View.VISIBLE : View.GONE);
    }

    private void openFilters(Visit current) {
        if (visit != current || !current.verified || current.selection == null || host.isFinishing()
                || current.returnFocus != null || current.picker != null || !current.filter.isShown()) return;
        var owner = current.selection;
        if (!owner.isCurrent()) { recheckSelection(); return; }
        var channels = current.channels;
        var choices = new CharSequence[channels.size() + 1];
        choices[0] = host.getText(R.string.feed_subscriptions_all);
        int selected = 0;
        for (int i = 0; i < channels.size(); i++) {
            var channel = channels.get(i);
            choices[i + 1] = channel.name();
            if (channel == current.channel) selected = i + 1;
        }
        var dialog = new AlertDialog.Builder(host).setTitle(R.string.feed_subscriptions_channels)
                .setSingleChoiceItems(choices, selected, (window, index) -> {
                    if (current.picker == window && visit == current && current.verified
                            && owner.equals(current.selection) && channels == current.channels && !host.isFinishing()) {
                        if (!owner.isCurrent()) recheckSelection();
                        else chooseFilter(current, index == 0 ? null : channels.get(index - 1));
                    }
                    window.dismiss();
                }).create();
        current.picker = dialog;
        dialog.setOnDismissListener(window -> {
            if (current.picker != dialog) return;
            current.picker = null;
            if (visit == current && current.verified && owner.equals(current.selection) && owner.isCurrent()
                    && !host.isFinishing()) {
                (current.filter.isShown() ? current.filter : current.refresh).requestFocus();
            }
        });
        dialog.show();
        var list = dialog.getListView();
        list.requestFocus();
        list.setSelection(selected);
    }

    private void chooseFilter(Visit current, YouTubeAuth.SubscriptionChannel channel) {
        if (channel == current.channel) return;
        channelActions.close();
        retire(current);
        current.channel = channel;
        current.state = channel == null ? current.all : current.channelPages.computeIfAbsent(channel, key -> new Snapshot());
        current.rows.removeAllViews();
        current.cards.clear();
        for (var video : current.state.videos) addCard(current, current.selection, video);
        updateAction(current);
        updateFilterAction(current);
        presentRows(current);
        if (current.state.settled) showStatus(current, current.state.status);
        else load(current, null);
    }

    private boolean installCatalog(Visit current, TvChannelActions.Catalog catalog) {
        if (catalog.order() <= current.appliedCatalogRead) return false;
        var channels = new ArrayList<YouTubeAuth.SubscriptionChannel>();
        for (var tab : catalog.channels()) if (tab.reload() != null) channels.add(tab);
        // A successful aggregate refresh may replace tab objects. Retain cached pages only for a
        // one-to-one opaque route match, never for a matching display name or an ambiguous route.
        var oldRoutes = uniqueRoutes(current.channels);
        var retained = new IdentityHashMap<YouTubeAuth.SubscriptionChannel, Snapshot>();
        for (var entry : uniqueRoutes(channels).entrySet()) {
            var page = current.channelPages.get(oldRoutes.get(entry.getKey()));
            if (page != null) retained.put(entry.getValue(), page);
        }
        current.channelPages.clear();
        current.channelPages.putAll(retained);
        current.channels = Collections.unmodifiableList(channels);
        current.appliedCatalogRead = catalog.order();
        if (current.picker != null) current.picker.dismiss();
        updateFilterAction(current);
        return true;
    }

    private void reconcileCatalog(Visit current, TvAccounts.Selection owner, AtomicBoolean epoch,
                                  TvChannelActions.Catalog fresh) {
        if (visit != current || !current.verified || current.selection != owner || !owner.isCurrent()
                || epoch.get() || current.returnFocus != null || host.isFinishing()) return;
        var old = current.channel;
        boolean uniquelySelected = old != null && uniqueRoutes(current.channels).get(old.reload()) == old;
        if (!installCatalog(current, fresh) || old == null) return;
        var retained = uniquelySelected ? uniqueRoutes(current.channels).get(old.reload()) : null;
        if (retained != null) {
            current.channel = retained; // Keep the current snapshot, row instances, cursor and focus.
            updateFilterAction(current);
        } else {
            boolean hadFeedFocus = current.rows.hasFocus() || current.footer.hasFocus() || current.filter.hasFocus();
            chooseFilter(current, null);
            if (hadFeedFocus) (current.filter.isShown() ? current.filter : current.refresh).requestFocus();
        }
    }

    private void retireChannelVisit(Visit current) {
        current.channelVisitRetired.set(true);
        current.channelVisitRetired = new AtomicBoolean();
        channelActions.close();
    }

    private static HashMap<String, YouTubeAuth.SubscriptionChannel> uniqueRoutes(List<YouTubeAuth.SubscriptionChannel> channels) {
        var routes = new HashMap<String, YouTubeAuth.SubscriptionChannel>();
        var duplicate = new HashSet<String>();
        for (var channel : channels) if (routes.putIfAbsent(channel.reload(), channel) != null) duplicate.add(channel.reload());
        routes.keySet().removeAll(duplicate);
        return routes;
    }

    private static void clearFilters(Visit current) {
        current.channels = Collections.emptyList();
        current.channelPages.clear();
        current.channel = null;
        current.all = new Snapshot();
        current.state = current.all;
    }

    private static void dismissFilters(Visit current) {
        var dialog = current.picker;
        current.picker = null;
        if (dialog != null) dialog.dismiss();
    }

    public void wireFocus(View back, int railId, int headerId) {
        var current = visit;
        if (current == null) return;
        current.back = back;
        current.railId = railId;
        current.headerId = headerId;
        wireFocus(current);
    }

    private void wireFocus(Visit current) {
        if (current.back == null || !current.verified || current.selection == null) return;
        var editor = current.editor;
        View previous = filtering(current) ? editor : current.refresh;
        View firstRow = null;
        current.refresh.setNextFocusUpId(current.headerId);
        for (var item : current.cards) {
            if (item.row().getVisibility() != View.VISIBLE) continue;
            View card = item.action();
            if (firstRow == null) firstRow = card;
            previous.setNextFocusDownId(card.getId());
            card.setNextFocusUpId(previous.getId());
            card.setNextFocusLeftId(current.railId);
            var options = item.channelOptions();
            card.setNextFocusRightId(options == null ? card.getId() : options.getId());
            if (options != null) {
                options.setNextFocusLeftId(card.getId());
                options.setNextFocusRightId(options.getId());
                options.setNextFocusUpId(previous.getId());
            }
            previous = card;
        }
        current.refresh.setNextFocusLeftId(current.railId);
        var filter = current.filter;
        boolean hasFilter = filter != null && filter.getVisibility() == View.VISIBLE;
        current.refresh.setNextFocusRightId(editor != null ? editor.getId()
                : hasFilter ? filter.getId() : current.refresh.getId());
        if (current.footer.getVisibility() == View.VISIBLE) {
            var footer = current.footer;
            if (firstRow == null) firstRow = footer;
            previous.setNextFocusDownId(footer.getId());
            footer.setNextFocusUpId(previous.getId());
            footer.setNextFocusLeftId(current.railId);
            footer.setNextFocusRightId(footer.getId());
            previous = footer;
        }
        previous.setNextFocusDownId(current.back.getId());
        for (var item : current.cards) if (item.channelOptions() != null) {
            item.channelOptions().setNextFocusDownId(item.action().getNextFocusDownId());
        }
        current.back.setNextFocusUpId(previous.getId());
        if (hasFilter) {
            filter.setNextFocusUpId(current.headerId);
            filter.setNextFocusDownId(firstRow == null ? current.back.getId() : firstRow.getId());
            filter.setNextFocusLeftId(current.refresh.getId());
            filter.setNextFocusRightId(filter.getId());
        }
        if (editor != null) {
            int down = firstRow == null ? current.back.getId() : firstRow.getId();
            current.refresh.setNextFocusDownId(down);
            editor.setNextFocusUpId(current.headerId);
            editor.setNextFocusDownId(down);
            editor.setNextFocusLeftId(current.refresh.getId());
            editor.setNextFocusRightId(editor.getId());
        }
    }

    private void loadMore(Visit current) {
        if (!filtering(current) && current.state.next != null) load(current, current.state.next);
    }

    private void load(Visit current, TvAccounts.FeedCursor cursor) {
        if (visit != current || !current.verified || current.selection == null || current.pending != null
                || host.isFinishing()) return;
        if (!current.selection.isCurrent()) { recheckSelection(); return; }
        var request = new Request(current.selection, current.channel, cursor);
        current.pending = request;
        if (cursor == null) showStatus(current, current.feed.loading);
        else updatePagingAction(current);
        TvAccounts.WORKER.execute(() -> {
            try {
                var admitted = accounts.prepareRead(request.selection(), request.retired()::get);
                host.runOnUiThread(() -> startRead(current, request, admitted));
            } catch (TvAccounts.Failure failure) {
                int message = failure.reason() == TvAccounts.Failure.Reason.RECONNECT
                        ? R.string.account_reconnect : current.feed.failed;
                host.runOnUiThread(() -> complete(current, request, null, null, message));
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                host.runOnUiThread(() -> complete(current, request, null, null, current.feed.failed));
            }
        });
    }

    private boolean owns(Visit current, Request request) {
        return visit == current && current.verified && current.pending == request
                && current.selection.equals(request.selection()) && !host.isFinishing();
    }

    private void startRead(Visit current, Request request, TvAccounts.AccountRead admitted) {
        if (!owns(current, request)) return;
        if (admitted == null || !admitted.isCurrent()) {
            // A different committed identity won admission: don't display this selection's snapshot.
            recheckSelection();
            return;
        }
        current.reading = reads.submit(() -> {
            Page result = null;
            int error = current.feed.failed;
            try {
                if (current.feed == Feed.HISTORY) {
                    var page = admitted.history(request.cursor(), request.retired()::get);
                    if (page != null) result = new Page(page.videos(), page.next(), page.target(), null);
                } else {
                    boolean aggregate = request.channel() == null && request.cursor() == null;
                    long order = aggregate ? current.catalogReads.incrementAndGet() : 0;
                    var page = admitted.subscriptions(request.channel(), request.cursor(), request.retired()::get);
                    if (page != null) result = new Page(page.videos(), page.next(), page.target(),
                            aggregate ? new TvChannelActions.Catalog(order, page.channels()) : null);
                }
            }
            catch (TvAccounts.Failure failure) {
                if (failure.reason() == TvAccounts.Failure.Reason.RECONNECT) error = R.string.account_reconnect;
            }
            catch (InterruptedException interrupted) { Thread.currentThread().interrupt(); }
            var page = result;
            int message = error;
            host.runOnUiThread(() -> complete(current, request, admitted, page, message));
        });
    }

    private void recheckSelection() {
        setSelection(null);
        revalidate.run();
    }

    private void updateAction(Visit current) {
        int label = current.state.status == R.string.account_reconnect
                ? R.string.manage_accounts : current.feed.refresh;
        current.refresh.setText(label);
        current.refresh.setContentDescription(host.getText(label));
        current.refresh.setVisibility(current.selection == null ? View.GONE : View.VISIBLE);
    }

    private void updatePagingAction(Visit current) {
        var state = current.state;
        int label = current.pending != null && current.pending.cursor() != null ? current.feed.loadingMore
                : state.retry ? current.feed.retryMore : current.feed.loadMore;
        current.footer.setText(label);
        current.footer.setContentDescription(host.getText(label));
        current.footer.setVisibility(current.verified && state.next != null && !filtering(current) ? View.VISIBLE : View.GONE);
    }

    private void complete(Visit current, Request request, TvAccounts.AccountRead admitted,
                          Page page, int error) {
        if (!owns(current, request)) return;
        if (!request.selection().isCurrent()) { recheckSelection(); return; }
        if (admitted != null && !admitted.isCurrent()) page = null;
        current.pending = null;
        current.reading = null;
        var state = current.state;
        state.settled = true;
        boolean append = request.cursor() != null;
        String focusVideo = null;
        if (page == null) {
            if (append) {
                state.retry = true;
                if (error == R.string.account_reconnect) state.status = error;
            } else state.status = error;
        } else {
            boolean footerFocused = current.footer.hasFocus();
            if (!append) {
                channelActions.close();
                if (filtering(current)) for (var card : current.cards) {
                    if (card.action().hasFocus()) focusVideo = card.video().videoId();
                }
                if (current.rows.hasFocus() || footerFocused) current.refresh.requestFocus();
                current.rows.removeAllViews();
                current.cards.clear();
                state.clearPage();
                if (page.catalog() != null) installCatalog(current, page.catalog());
            } else state.consumedTokens.add(request.cursor().token());
            int firstNewCard = current.cards.size();
            for (var video : page.videos()) {
                if (current.cards.size() >= CARD_LIMIT) break;
                if (!state.shownIds.add(video.videoId())) continue;
                state.videos.add(video);
                addCard(current, request.selection(), video);
            }
            var next = page.next();
            state.next = next != null && state.videos.size() < CARD_LIMIT
                    && state.consumedTokens.size() + 1 < PAGE_LIMIT
                    && (current.channel == null || !current.channel.reload().equals(next.token()))
                    && !state.consumedTokens.contains(next.token()) ? next : null;
            state.retry = false;
            if (append && footerFocused) {
                if (firstNewCard < current.cards.size()) current.cards.get(firstNewCard).action().requestFocus();
                else if (state.next == null) {
                    (current.cards.isEmpty() ? current.refresh : current.cards.get(current.cards.size() - 1).action()).requestFocus();
                }
            }
            state.status = current.cards.isEmpty() && state.next == null ? current.feed.empty : 0;
        }
        updateAction(current);
        presentRows(current);
        if (focusVideo != null) {
            boolean restored = false;
            for (var card : current.cards) {
                if (focusVideo.equals(card.video().videoId()) && card.row().isShown()) {
                    restored = card.action().requestFocus();
                    break;
                }
            }
            if (!restored) current.editor.requestFocus();
        }
        showStatus(current, state.status);
    }

    private static void retire(Visit current) {
        if (current.pending != null) current.pending.retired().set(true);
        current.pending = null;
        if (current.reading != null) current.reading.cancel(true);
        current.reading = null;
    }

    private void addCard(Visit current, TvAccounts.Selection owner, YouTubeAuth.Video video) {
        var frame = new FrameLayout(host);
        var card = action.apply(R.string.playback_open, () -> {});
        card.setOnClickListener(clicked -> {
            if (visit != current || !current.verified || !owner.equals(current.selection)
                    || current.returnFocus != null || !card.isShown() || frame.getParent() != current.rows
                    || host.isFinishing()) return;
            if (!owner.isCurrent()) { recheckSelection(); return; }
            // Pin this row snapshot before starting Player; a pending refresh could otherwise
            // replace the originating card in the interval before the browse Activity stops.
            channelActions.close();
            retire(current);
            updatePagingAction(current);
            showStatus(current, current.state.status);
            current.returnFocus = card;
            TvPlaybackActivity.open(host, video);
        });
        var metadata = new ArrayList<String>();
        for (var value : new String[]{video.channel(), video.publishedAge(), video.duration()}) {
            if (value != null && !value.isBlank()) metadata.add(value);
        }
        if (video.percentWatched() != null) {
            metadata.add(host.getString(R.string.feed_percent_watched, video.percentWatched()));
        }
        card.setText(metadata.isEmpty() ? video.title() : video.title() + "\n" + String.join(" · ", metadata));
        metadata.add(0, video.title());
        card.setContentDescription(String.join(", ", metadata));
        card.setMaxLines(3);
        card.setEllipsize(TextUtils.TruncateAt.END);
        card.setPaddingRelative(dp(134), 0, dp(12), 0);
        var cardSize = new FrameLayout.LayoutParams(MATCH, MATCH);
        TextView options = null;
        if (current.feed == Feed.SUBSCRIPTIONS) {
            cardSize.setMarginEnd(dp(64));
            options = action.apply(R.string.tv_channel_more, () -> {});
            options.setGravity(Gravity.CENTER);
            options.setContentDescription(host.getString(R.string.tv_channel_options_for, video.title()));
            options.setOnClickListener(anchor -> {
                var epoch = current.channelVisitRetired;
                channelActions.open(owner, video.videoId(), anchor, epoch::get,
                        () -> visit == current && current.verified && current.selection == owner && !epoch.get()
                                && current.returnFocus == null && !host.isFinishing() && anchor.isShown()
                                && frame.getParent() == current.rows,
                        current.catalogReads::incrementAndGet,
                        (selection, catalog) -> reconcileCatalog(current, selection, epoch, catalog));
            });
        }
        frame.addView(card, cardSize);
        if (options != null) frame.addView(options, new FrameLayout.LayoutParams(dp(58), MATCH, Gravity.END));
        var artwork = new ImageView(host);
        artwork.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        artwork.setScaleType(ImageView.ScaleType.CENTER_CROP);
        artwork.setBackgroundColor(0xff34412c);
        var artworkSize = new FrameLayout.LayoutParams(dp(112), dp(63), Gravity.START | Gravity.CENTER_VERTICAL);
        artworkSize.setMarginStart(dp(9));
        frame.addView(artwork, artworkSize);
        thumbnails.bind(artwork, video.videoId());
        var size = new LinearLayout.LayoutParams(MATCH, dp(76));
        size.topMargin = dp(7);
        current.rows.addView(frame, size);
        current.cards.add(new Card(video, frame, card, options));
    }

    private EditText historyEditor(Visit current) {
        var editor = new EditText(host) {
            @Override public boolean onKeyPreIme(int code, KeyEvent event) {
                // An IME can still have an input connection after its window is dismissed.
                if (Build.VERSION.SDK_INT >= 30 && event.getAction() == KeyEvent.ACTION_DOWN) {
                    var insets = getRootWindowInsets();
                    if (insets != null && !insets.isVisible(WindowInsets.Type.ime()) && moveFocus(code)) return true;
                }
                return super.onKeyPreIme(code, event);
            }

            @Override public boolean onKeyDown(int code, KeyEvent event) {
                return moveFocus(code) || super.onKeyDown(code, event);
            }

            private boolean moveFocus(int code) {
                int target = switch (code) {
                    case KeyEvent.KEYCODE_DPAD_UP -> getNextFocusUpId();
                    case KeyEvent.KEYCODE_DPAD_DOWN -> getNextFocusDownId();
                    case KeyEvent.KEYCODE_DPAD_LEFT -> getSelectionStart() == 0 && getSelectionEnd() == 0
                            ? getNextFocusLeftId() : View.NO_ID;
                    default -> View.NO_ID;
                };
                if (target > 0) {
                    View next = getRootView().findViewById(target);
                    if (next != null && next.requestFocus()) return true;
                }
                return false;
            }
        };
        editor.setId(View.generateViewId());
        editor.setSingleLine(true);
        editor.setTextSize(20);
        editor.setHint(R.string.feed_history_search);
        editor.setContentDescription(host.getText(R.string.feed_history_search));
        editor.setSaveEnabled(false);
        editor.setImportantForAutofill(View.IMPORTANT_FOR_AUTOFILL_NO);
        editor.setTextClassifier(TextClassifier.NO_OP);
        editor.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS);
        editor.setFilters(new InputFilter[]{new InputFilter.LengthFilter(200)});
        editor.setImeOptions(EditorInfo.IME_ACTION_DONE | EditorInfo.IME_FLAG_NO_PERSONALIZED_LEARNING
                | EditorInfo.IME_FLAG_NO_EXTRACT_UI);
        editor.setOnEditorActionListener((view, action, event) -> {
            if (action != EditorInfo.IME_ACTION_DONE) return false;
            hideKeyboard(editor);
            return true;
        });
        editor.setOnClickListener(view -> {
            var keyboard = host.getSystemService(InputMethodManager.class);
            if (keyboard != null) keyboard.showSoftInput(editor, InputMethodManager.SHOW_IMPLICIT);
        });
        editor.setOnFocusChangeListener((view, focused) -> {
            if (!focused) hideKeyboard(editor);
            if (visit == current) updateArtwork(current);
        });
        editor.addTextChangedListener(new TextWatcher() {
            @Override public void beforeTextChanged(CharSequence s, int start, int count, int after) { }
            @Override public void onTextChanged(CharSequence s, int start, int before, int count) { }
            @Override public void afterTextChanged(Editable text) {
                if (visit != current || !current.verified || current.selection == null) return;
                if (!current.selection.isCurrent()) { setSelection(null); return; }
                if (filtering(current) && current.pending != null && current.pending.cursor() != null) retire(current);
                presentRows(current);
            }
        });
        editor.setVisibility(View.GONE);
        return editor;
    }

    private static boolean filtering(Visit current) {
        return current.editor != null && !current.editor.getText().toString().trim().isEmpty();
    }

    private void presentRows(Visit current) {
        updateArtwork(current);
        if (current.editor != null) {
            boolean filtering = filtering(current);
            var loaded = new ArrayList<YouTubeAuth.Video>(current.cards.size());
            if (filtering) for (var card : current.cards) loaded.add(card.video());
            var matches = new HashSet<>(HistoryResults.filter(loaded, current.editor.getText().toString()));
            for (var card : current.cards) {
                boolean show = !filtering || matches.contains(card.video());
                if (!show && card.action().hasFocus()) current.editor.requestFocus();
                card.row().setVisibility(show ? View.VISIBLE : View.GONE);
            }
            if (filtering && current.footer.hasFocus()) current.editor.requestFocus();
            boolean noMatches = filtering && matches.isEmpty() && current.state.settled
                    && (current.state.status == 0 || !current.cards.isEmpty());
            current.noMatches.setVisibility(noMatches ? View.VISIBLE : View.GONE);
        }
        updatePagingAction(current);
        wireFocus(current);
    }

    private void updateArtwork(Visit current) {
        // Reuse rendered artwork while filtering. The new viewport must not dispatch any lookups.
        thumbnails.setActive(current.verified && current.selection != null
                && !filtering(current) && (current.editor == null || !current.editor.hasFocus()));
    }

    private void hideKeyboard(EditText editor) {
        var keyboard = host.getSystemService(InputMethodManager.class);
        if (keyboard != null && editor.getWindowToken() != null) keyboard.hideSoftInputFromWindow(editor.getWindowToken(), 0);
    }

    private void hideEditor(Visit current) {
        if (current.editor == null) return;
        hideKeyboard(current.editor);
        current.editor.setVisibility(View.GONE);
        current.editor.setText("");
        current.noMatches.setVisibility(View.GONE);
    }

    private void clearQuery(Visit current) {
        current.suspendedQuery = null;
        hideEditor(current);
    }

    private void showStatus(Visit current, int message) {
        if (message != 0) current.status.setText(message);
        else current.status.setText("");
        current.status.setVisibility(message == 0 ? View.GONE : View.VISIBLE);
    }

    private LinearLayout column() {
        var value = new LinearLayout(host);
        value.setOrientation(LinearLayout.VERTICAL);
        return value;
    }

    private int dp(int value) { return Math.round(host.getResources().getDisplayMetrics().density * value); }
}
