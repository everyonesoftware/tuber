package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.graphics.Rect;
import android.os.Build;
import android.text.Editable;
import android.text.InputFilter;
import android.text.InputType;
import android.text.TextUtils;
import android.text.TextWatcher;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.inputmethod.EditorInfo;
import android.view.inputmethod.InputMethodManager;
import android.view.textclassifier.TextClassifier;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.everyonesoftware.tuber.tv.R;
import java.text.Collator;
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

import java.util.function.BiFunction;
import java.util.function.Consumer;
import java.util.function.IntSupplier;

/** An activity-owned visit to one private feed with explicit continuation paging. */
public final class TvVideoFeedPanel {
    public enum Feed {
        HISTORY(R.string.no_history,
                R.string.feed_history_failed, R.string.feed_history_signed_out),
        SUBSCRIPTIONS(R.string.no_subscriptions, R.string.feed_subscriptions_failed, R.string.feed_subscriptions_signed_out);

        final int empty, failed, signedOut;
        Feed(int empty, int failed, int signedOut) {
            this.empty = empty;
            this.failed = failed;
            this.signedOut = signedOut;
        }
    }

    private static final int MATCH = -1, WRAP = -2;
    private static final int CARD_LIMIT = 250, PAGE_LIMIT = 12;
    private static final int SUBSCRIPTION_COLUMNS = 3;
    private static final int CHANNEL_LIST_WIDTH = 185, CHANNEL_ICON_WIDTH = 52;
    private final Activity host;
    private final ScrollView viewport;
    private final TvAccounts accounts;
    private final BiFunction<Integer, Runnable, TextView> action;
    private final Runnable revalidate;
    private final Runnable manageAccount;
    private final IntSupplier accentColor, borderColor;
    private final VideoThumbnails thumbnails;
    private final TvVideoCard.Publications publications;
    private final Consumer<EditText> styleSearch;
    // A retired transport can still be draining when the other destination is opened.
    private final ExecutorService reads = Executors.newFixedThreadPool(2);

    private Visit visit;

    private record Request(TvAccounts.Selection selection, YouTubeAuth.SubscriptionChannel channel,
                           TvAccounts.FeedCursor cursor, AtomicBoolean retired) {
        Request(TvAccounts.Selection selection, YouTubeAuth.SubscriptionChannel channel, TvAccounts.FeedCursor cursor) {
            this(selection, channel, cursor, new AtomicBoolean());
        }
    }

    private record Page(List<YouTubeAuth.Video> videos, TvAccounts.FeedCursor next,
                        List<YouTubeAuth.SubscriptionChannel> catalog) {
        Page(List<YouTubeAuth.Video> videos, String token, String target, List<YouTubeAuth.SubscriptionChannel> catalog) {
            this(videos, token == null ? null : new TvAccounts.FeedCursor(token, target), catalog);
        }
    }
    private record Card(YouTubeAuth.Video video, View row, View action) { }
    private record QueryDraft(String text, int start, int end) { }

    // Only the active filter has mounted card views; other filters retain their data and cursors.
    private static final class Snapshot {
        final List<YouTubeAuth.Video> videos = new ArrayList<>();
        final HashSet<String> shownIds = new HashSet<>(), consumedTokens = new HashSet<>();
        TvAccounts.FeedCursor next;
        String lastFocusedVideo;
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
        final LinearLayout channelColumn, channelRows, subscriptionBody;
        final List<TextView> channelChoices = new ArrayList<>();
        List<YouTubeAuth.SubscriptionChannel> renderedChannels;
        final TextView reconnect, footer, status = new TextView(host);
        final List<Card> cards = new ArrayList<>();
        final IdentityHashMap<YouTubeAuth.SubscriptionChannel, Snapshot> channelPages = new IdentityHashMap<>();

        List<YouTubeAuth.SubscriptionChannel> channels = Collections.emptyList();
        boolean catalogLoaded;
        YouTubeAuth.SubscriptionChannel channel;
        Snapshot all = new Snapshot(), state = all;

        final EditText editor;
        final TextView noMatches;
        QueryDraft suspendedQuery;
        TvAccounts.Selection selection;
        boolean verified;
        Request pending;
        Future<?> reading;
        View back, returnFocus, lastChannelChoice;
        final View railButton;
        View loadingChoice, pagingOrigin;
        boolean previewRows;
        boolean channelsCompact;
        int railId;

        Visit(Feed feed, View railButton) {
            this.feed = feed;
            this.railButton = railButton;
            if (feed == Feed.HISTORY) {
                reconnect = action.apply(R.string.manage_accounts, () -> refresh(this));
                reconnect.setVisibility(View.GONE);
                var controls = new LinearLayout(host);
                controls.setGravity(Gravity.CENTER_VERTICAL);
                controls.addView(reconnect, new LinearLayout.LayoutParams(WRAP, dp(44)));
                channelColumn = channelRows = subscriptionBody = null;
                editor = historyEditor(this);
                controls.addView(editor, new LinearLayout.LayoutParams(0, dp(50), 1));
                root.addView(controls, new LinearLayout.LayoutParams(MATCH, WRAP));

                noMatches = new TextView(host);
                noMatches.setText(R.string.feed_history_no_matches);
                noMatches.setTextColor(0xffc5cbba);
                noMatches.setTextSize(17);
                noMatches.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                noMatches.setVisibility(View.GONE);
            } else {
                reconnect = null;
                channelColumn = column();
                channelRows = column();
                subscriptionBody = new LinearLayout(host);
                editor = null;
                noMatches = null;
            }
            status.setTextColor(0xffc5cbba);
            status.setTextSize(17);
            status.setPadding(0, dp(5), 0, dp(7));
            status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            root.addView(status);
            if (noMatches != null) root.addView(noMatches);
            if (channelColumn == null) {
                footer = action.apply(R.string.feed_history_load_older, () -> loadMore(this));
                footer.setVisibility(View.GONE);
                footer.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                root.addView(rows, new LinearLayout.LayoutParams(MATCH, WRAP));
                root.addView(footer, new LinearLayout.LayoutParams(WRAP, dp(44)));
            } else {
                footer = null;
                channelColumn.addView(scrollPane(channelRows), new LinearLayout.LayoutParams(MATCH, MATCH));
                channelColumn.setVisibility(View.GONE);

                subscriptionBody.setBaselineAligned(false);
                var channelSize = new LinearLayout.LayoutParams(dp(CHANNEL_LIST_WIDTH), MATCH);
                channelSize.setMarginEnd(dp(14));
                subscriptionBody.addView(channelColumn, channelSize);
                subscriptionBody.addView(scrollPane(rows), new LinearLayout.LayoutParams(0, MATCH, 1));
                root.addView(subscriptionBody, new LinearLayout.LayoutParams(MATCH, 0));
                subscriptionBody.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> sizeSubscriptionPanes(this));
            }

            showStatus(this, R.string.feed_checking_account);
        }
    }

    public TvVideoFeedPanel(Activity host, TvAccounts accounts, ScrollView viewport,
                            BiFunction<Integer, Runnable, TextView> action, Runnable revalidate, Runnable manageAccount,
                            IntSupplier accentColor, IntSupplier borderColor, TvVideoCard.Publications publications,
                            Consumer<EditText> styleSearch) {
        this.host = host;
        this.viewport = viewport;
        this.accounts = accounts;
        this.action = action;
        this.revalidate = revalidate;
        this.manageAccount = manageAccount;
        this.accentColor = accentColor;
        this.borderColor = borderColor;
        this.publications = publications;
        this.styleSearch = styleSearch;
        thumbnails = new VideoThumbnails(viewport, R.id.image_binding);
        thumbnails.setActive(false);
        viewport.addOnLayoutChangeListener((v, l, t, r, b, ol, ot, or, ob) -> sizeSubscriptionPanes(visit));
        viewport.getViewTreeObserver().addOnGlobalFocusChangeListener((before, after) -> {
            var current = visit;
            if (current != null && current.channelColumn != null) setChannelsCompact(current, current.rows.hasFocus());
        });
        // A fast player Back may regain this window before the Activity ever stops.
        viewport.getViewTreeObserver().addOnWindowFocusChangeListener(focused -> {
            var current = visit;
            if (!focused && current != null) clearPagingOrigin(current);
            if (focused && current != null && current.verified && current.returnFocus != null) {
                if (current.selection != null && current.selection.isCurrent()) restoreFocus(current);
                else recheckSelection();
            }
        });
    }

    public void mount(LinearLayout parent, Feed feed, View railButton) {
        visit = new Visit(feed, railButton);
        parent.addView(visit.root, new LinearLayout.LayoutParams(MATCH, WRAP));
    }

    private ScrollView scrollPane(View content) {
        var pane = new ScrollView(host);
        pane.setFocusable(false);
        pane.addView(content, new FrameLayout.LayoutParams(MATCH, WRAP));
        return pane;
    }

    private void sizeSubscriptionPanes(Visit current) {
        if (current == null || current != visit || current.subscriptionBody == null || !current.root.isShown()) return;
        // Bound both inner scrollers to the viewport below the status, not to the length of either list.
        int height = 0;
        if (current.channelColumn.getVisibility() == View.VISIBLE) {
            var origin = new Rect();
            viewport.offsetDescendantRectToMyCoords(current.subscriptionBody, origin);
            height = Math.max(0, viewport.getHeight() - origin.top
                    - viewport.getChildAt(0).getPaddingBottom());
        }
        var size = current.subscriptionBody.getLayoutParams();
        if (size.height != height) {
            size.height = height;
            current.subscriptionBody.setLayoutParams(size);
        }
    }

    public void unmount() {
        var old = visit;
        visit = null;
        if (old == null) return;
        retire(old);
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
        retire(current);
        thumbnails.setActive(false);
        hideEditor(current);
        current.rows.setVisibility(View.GONE);
        if (current.reconnect != null) current.reconnect.setVisibility(View.GONE);
        updateChannelColumn(current);
        updatePagingAction(current);
        showStatus(current, R.string.feed_checking_account);
        wireFocus(current);
    }

    public void setSelection(TvAccounts.Selection next) {
        var current = visit;
        if (current == null) return;
        if (!Objects.equals(current.selection, next)) {
            boolean hadCardFocus = current.rows.hasFocus() || current.footer != null && current.footer.hasFocus()
                    || current.channelColumn != null && current.channelColumn.hasFocus()
                    || current.editor != null && current.editor.hasFocus();
            current.verified = false;
            retire(current);
            current.returnFocus = null;
            clearFilters(current);
            current.selection = next;
            if (hadCardFocus) fallback(current).requestFocus();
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
        updateChannelColumn(current);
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

    private static View fallback(Visit current) {
        return current.back == null ? current.railButton : current.back;
    }

    public View entry(View fallback) {
        var current = visit;
        if (current == null || !current.verified || current.selection == null) return fallback;
        if (current.editor != null) return current.reconnect.isShown() ? current.reconnect : current.editor;
        return current.channelChoices.isEmpty() ? fallback : selectedChannelChoice(current);
    }

    public View subscriptionRailReturn(View fallback) {
        var current = visit;
        if (current == null || current.feed != Feed.SUBSCRIPTIONS || !current.verified
                || current.channelChoices.isEmpty()) return fallback;
        View choice = rememberedChannelChoice(current);
        return choice.isShown() ? choice : fallback;
    }

    public void refreshActiveFeed() {
        var current = visit;
        if (current != null && current.verified && current.selection != null) refresh(current);
    }

    private void refresh(Visit current) {
        if (current.state.status == R.string.account_reconnect) manageAccount.run();
        else load(current, null);
    }

    private void updateChannelColumn(Visit current) {
        if (current.channelColumn == null) return;
        boolean show = current.verified && current.selection != null && current.catalogLoaded;
        current.channelColumn.setVisibility(show ? View.VISIBLE : View.GONE);
        sizeSubscriptionPanes(current);
        if (!show) return;
        if (current.renderedChannels != current.channels) {
            int focused = current.channelChoices.indexOf(current.channelRows.findFocus());
            int remembered = current.channelChoices.indexOf(current.lastChannelChoice);
            var oldRoutes = focused > 0 || remembered > 0 ? uniqueRoutes(current.renderedChannels) : Collections.<String, YouTubeAuth.SubscriptionChannel>emptyMap();
            var newRoutes = oldRoutes.isEmpty() ? Collections.<String, YouTubeAuth.SubscriptionChannel>emptyMap() : uniqueRoutes(current.channels);
            var focusedChannel = retainedChannel(current, focused, oldRoutes, newRoutes);
            var rememberedChannel = retainedChannel(current, remembered, oldRoutes, newRoutes);
            current.lastChannelChoice = null;
            current.channelRows.removeAllViews();
            current.channelChoices.clear();
            current.renderedChannels = current.channels;
            addChannelChoice(current, null);
            for (var channel : current.channels) addChannelChoice(current, channel);
            if (remembered == 0 || rememberedChannel != null) {
                current.lastChannelChoice = current.channelChoices.get(channelChoiceIndex(current, rememberedChannel));
            }
            if (focused >= 0) {
                current.channelChoices.get(channelChoiceIndex(current, focusedChannel)).requestFocus();
            }
        }
        int selected = channelChoiceIndex(current, current.channel);
        for (int i = 0; i < current.channelChoices.size(); i++) current.channelChoices.get(i).setSelected(i == selected);
        if (current.loadingChoice != null && current.loadingChoice != current.railButton
                && current.loadingChoice != current.channelChoices.get(selected)) {
            showLoadingBorder(current, current.channelChoices.get(selected));
        }
    }

    private static YouTubeAuth.SubscriptionChannel retainedChannel(Visit current, int index,
            java.util.Map<String, YouTubeAuth.SubscriptionChannel> oldRoutes,
            java.util.Map<String, YouTubeAuth.SubscriptionChannel> newRoutes) {
        if (index <= 0) return null;
        String route = current.renderedChannels.get(index - 1).reload();
        return oldRoutes.containsKey(route) ? newRoutes.get(route) : null;
    }

    private void setChannelsCompact(Visit current, boolean compact) {
        if (current.channelsCompact == compact) return;
        current.channelsCompact = compact;
        var size = current.channelColumn.getLayoutParams();
        size.width = dp(compact ? CHANNEL_ICON_WIDTH : CHANNEL_LIST_WIDTH);
        current.channelColumn.setLayoutParams(size);
        for (var choice : current.channelChoices) updateChannelLabel(choice, compact);
    }

    private static void updateChannelLabel(TextView choice, boolean compact) {
        // Keep the same button, focus links, artwork, and accessible name in both widths.
        choice.setText(compact ? "" : choice.getContentDescription());
    }

    private void addChannelChoice(Visit current, YouTubeAuth.SubscriptionChannel channel) {
        var catalog = current.channels;
        var owner = current.selection;
        var choice = action.apply(R.string.feed_subscriptions_all, () -> {});
        if (channel != null) {
            choice.setContentDescription(channel.name());
            choice.setMaxLines(2);
        } else {
            choice.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_rail_subscriptions, 0, 0, 0);
            choice.setCompoundDrawablePadding(dp(8));
            choice.setMaxLines(1);
            choice.setAutoSizeTextTypeUniformWithConfiguration(12, 17, 1, TypedValue.COMPLEX_UNIT_SP);
        }
        updateChannelLabel(choice, current.channelsCompact);
        choice.setEllipsize(TextUtils.TruncateAt.END);
        choice.setOnKeyListener((view, key, event) -> key == KeyEvent.KEYCODE_DPAD_RIGHT
                && current.cards.isEmpty() && pageSubscriptions(current, view, event));
        choice.setOnFocusChangeListener((view, focused) -> {
            if (!focused && view == current.pagingOrigin) clearPagingOrigin(current);
            if (focused && visit == current && current.verified && current.channels == catalog) {
                current.lastChannelChoice = view;
                if (current.channelChoices.contains(view)) wireFocus(current);
            }
        });
        choice.setOnClickListener(clicked -> {
            if (visit != current || !current.verified || current.selection != owner || current.channels != catalog
                    || current.returnFocus != null || !clicked.isShown() || host.isFinishing()) return;
            if (!owner.isCurrent()) { recheckSelection(); return; }
            chooseFilter(current, channel);
        });
        var size = new LinearLayout.LayoutParams(MATCH, dp(49));
        size.bottomMargin = dp(5);
        if (channel == null) current.channelRows.addView(choice, size);
        else {
            var row = new FrameLayout(host);
            choice.setPaddingRelative(dp(49), 0, dp(9), 0);
            row.addView(choice, new FrameLayout.LayoutParams(MATCH, MATCH));
            var image = new ImageView(host);
            image.setScaleType(ImageView.ScaleType.CENTER_CROP);
            image.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            image.setBackgroundResource(R.drawable.ic_channel_avatar);
            image.setOutlineProvider(new android.view.ViewOutlineProvider() {
                @Override public void getOutline(View view, android.graphics.Outline outline) {
                    outline.setOval(0, 0, view.getWidth(), view.getHeight());
                }
            });
            image.setClipToOutline(true);
            var imageSize = new FrameLayout.LayoutParams(dp(28), dp(28), Gravity.START | Gravity.CENTER_VERTICAL);
            imageSize.setMarginStart(dp(12));
            row.addView(image, imageSize);
            current.channelRows.addView(row, size);
            thumbnails.bindAvatar(image, channel.avatarUrl());
        }
        current.channelChoices.add(choice);
    }

    private static int channelChoiceIndex(Visit current, YouTubeAuth.SubscriptionChannel selected) {
        if (selected != null) for (int i = 0; i < current.channels.size(); i++) {
            if (current.channels.get(i) == selected) return i + 1;
        }
        return 0;
    }

    private static View selectedChannelChoice(Visit current) {
        return current.channelChoices.get(channelChoiceIndex(current, current.channel));
    }

    private static View rememberedChannelChoice(Visit current) {
        return current.channelChoices.contains(current.lastChannelChoice)
                ? current.lastChannelChoice : selectedChannelChoice(current);
    }

    private void chooseFilter(Visit current, YouTubeAuth.SubscriptionChannel channel) {
        if (channel == current.channel) {
            // Activating the already-visible filter is an explicit refresh, not navigation.
            if (current.state.status == R.string.account_reconnect) manageAccount.run();
            else load(current, null, selectedChannelChoice(current));
            return;
        }
        retire(current);
        current.channel = channel;
        current.state = channel == null ? current.all : current.channelPages.computeIfAbsent(channel, key -> new Snapshot());
        // Keep the previous grid as a non-interactive preview until the new channel replies.
        setPreviewRows(current, !current.state.settled && !current.cards.isEmpty());
        if (!current.previewRows) {
            current.rows.removeAllViews();
            current.cards.clear();
            for (var video : current.state.videos) addCard(current, current.selection, video);
        }
        updateAction(current);
        updateChannelColumn(current);
        presentRows(current);
        if (current.state.settled) showStatus(current, current.state.status);
        else load(current, null, selectedChannelChoice(current));
    }

    private void installCatalog(Visit current, List<YouTubeAuth.SubscriptionChannel> catalog) {
        var channels = new ArrayList<YouTubeAuth.SubscriptionChannel>();
        for (var tab : catalog) if (tab.reload() != null) channels.add(tab);
        var alphabetical = Collator.getInstance(host.getResources().getConfiguration().getLocales().get(0));
        alphabetical.setStrength(Collator.PRIMARY);
        channels.sort((left, right) -> alphabetical.compare(left.name(), right.name()));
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
        current.catalogLoaded = true;
        updateChannelColumn(current);
    }

    private static HashMap<String, YouTubeAuth.SubscriptionChannel> uniqueRoutes(List<YouTubeAuth.SubscriptionChannel> channels) {
        var routes = new HashMap<String, YouTubeAuth.SubscriptionChannel>();
        var duplicate = new HashSet<String>();
        for (var channel : channels) if (routes.putIfAbsent(channel.reload(), channel) != null) duplicate.add(channel.reload());
        routes.keySet().removeAll(duplicate);
        return routes;
    }

    private static void clearFilters(Visit current) {
        setPreviewRows(current, false);
        current.lastChannelChoice = null;
        if (current.channelRows != null) {
            current.channelRows.removeAllViews();
            current.channelChoices.clear();
            current.renderedChannels = null;
        }
        current.channels = Collections.emptyList();
        current.catalogLoaded = false;
        current.channelPages.clear();
        current.channel = null;
        current.all = new Snapshot();
        current.state = current.all;
    }


    public void wireFocus(View back, int railId) {
        var current = visit;
        if (current == null) return;
        current.back = back;
        current.railId = railId;

        wireFocus(current);
    }

    private void wireFocus(Visit current) {
        if (!current.verified || current.selection == null) return;
        if (current.feed == Feed.SUBSCRIPTIONS) {
            wireSubscriptionFocus(current);
            return;
        }
        if (current.back == null) return;
        var editor = current.editor;
        View previous = editor;
        for (var item : current.cards) {
            if (item.row().getVisibility() != View.VISIBLE) continue;
            View card = item.action();

            previous.setNextFocusDownId(card.getId());
            card.setNextFocusUpId(previous.getId());
            card.setNextFocusLeftId(current.railId);
            card.setNextFocusRightId(card.getId());
            previous = card;
        }

        if (current.footer.getVisibility() == View.VISIBLE) {
            var footer = current.footer;

            previous.setNextFocusDownId(footer.getId());
            footer.setNextFocusUpId(previous.getId());
            footer.setNextFocusLeftId(current.railId);
            footer.setNextFocusRightId(footer.getId());
            previous = footer;
        }
        previous.setNextFocusDownId(current.back.getId());
        current.back.setNextFocusUpId(previous.getId());

        var reconnect = current.reconnect;
        reconnect.setNextFocusLeftId(current.railId);
        reconnect.setNextFocusRightId(editor.getId());
        reconnect.setNextFocusUpId(reconnect.getId());
        reconnect.setNextFocusDownId(editor.getNextFocusDownId());
        editor.setNextFocusUpId(editor.getId());
        editor.setNextFocusLeftId(reconnect.isShown() ? reconnect.getId() : current.railId);
        editor.setNextFocusRightId(editor.getId());
    }

    private static void wireSubscriptionFocus(Visit current) {
        var cards = current.cards;
        var choices = current.channelChoices;
        if (choices.isEmpty()) return;
        var channel = rememberedChannelChoice(current);
        int videoEntry = View.NO_ID;
        if (!cards.isEmpty() && !current.previewRows) {
            videoEntry = cards.get(0).action().getId();
            for (var card : cards) if (card.video().videoId().equals(current.state.lastFocusedVideo)) {
                videoEntry = card.action().getId();
                break;
            }
        }

        for (int i = 0; i < choices.size(); i++) {
            var choice = choices.get(i);
            choice.setNextFocusUpId(i == 0 ? choice.getId() : choices.get(i - 1).getId());
            choice.setNextFocusDownId(i + 1 < choices.size() ? choices.get(i + 1).getId() : choice.getId());
            choice.setNextFocusLeftId(current.railId);
            choice.setNextFocusRightId(videoEntry == View.NO_ID ? choice.getId() : videoEntry);
        }
        for (int i = 0; i < cards.size(); i++) {
            var card = cards.get(i).action();
            int col = i % SUBSCRIPTION_COLUMNS;
            int up = i - SUBSCRIPTION_COLUMNS;
            int down = i + SUBSCRIPTION_COLUMNS;
            boolean hasNextRow = down - col < cards.size();
            card.setNextFocusUpId(up < 0 ? card.getId() : cards.get(up).action().getId());
            card.setNextFocusDownId(hasNextRow ? cards.get(Math.min(down, cards.size() - 1)).action().getId() : card.getId());
            card.setNextFocusLeftId(col == 0 ? channel.getId() : cards.get(i - 1).action().getId());
            card.setNextFocusRightId(col + 1 < SUBSCRIPTION_COLUMNS && i + 1 < cards.size()
                    ? cards.get(i + 1).action().getId() : card.getId());
        }

    }

    private boolean pageSubscriptions(Visit current, View origin, KeyEvent event) {
        if (!origin.isFocused() || !origin.hasWindowFocus() || current.previewRows || current.state.next == null) return false;
        if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
            load(current, current.state.next, origin);
        }
        return true;
    }

    private void loadMore(Visit current) {
        if (!filtering(current) && current.state.next != null) load(current, current.state.next);
    }

    private void load(Visit current, TvAccounts.FeedCursor cursor) {
        load(current, cursor, current.railButton);
    }

    private void load(Visit current, TvAccounts.FeedCursor cursor, View loadingChoice) {
        if (visit != current || !current.verified || current.selection == null || current.pending != null
                || host.isFinishing()) return;
        if (!current.selection.isCurrent()) { recheckSelection(); return; }
        var request = new Request(current.selection, current.channel, cursor);
        current.pending = request;
        if (cursor == null) {
            showStatus(current, 0);
            showLoadingBorder(current, loadingChoice);
        } else if (current.feed == Feed.SUBSCRIPTIONS) {
            current.pagingOrigin = loadingChoice;
            showStatus(current, 0);
            SubscriptionLoadingBorder.show(loadingChoice, accentColor.getAsInt(), borderColor.getAsInt());
        } else updatePagingAction(current);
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
                    var page = admitted.subscriptions(request.channel(), request.cursor(), request.retired()::get);
                    if (page != null) result = new Page(page.videos(), page.next(), page.target(),
                            aggregate ? page.channels() : null);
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
        if (current.reconnect == null) return;
        current.reconnect.setVisibility(current.selection != null && current.state.status == R.string.account_reconnect
                ? View.VISIBLE : View.GONE);
    }


    private void updatePagingAction(Visit current) {
        if (current.footer == null) return;
        var state = current.state;
        int label = current.pending != null && current.pending.cursor() != null ? R.string.feed_history_loading_older
                : state.retry ? R.string.feed_history_retry_older : R.string.feed_history_load_older;
        current.footer.setText(label);
        current.footer.setContentDescription(host.getText(label));
        current.footer.setVisibility(current.verified && state.next != null && !filtering(current) ? View.VISIBLE : View.GONE);
    }

    private void showLoadingBorder(Visit current, View choice) {
        clearLoadingBorder(current);
        current.loadingChoice = choice;
        SubscriptionLoadingBorder.show(choice, accentColor.getAsInt(), borderColor.getAsInt());
        if (choice != current.railButton) current.rows.setAlpha(.55f);
    }

    private static void clearLoadingBorder(Visit current) {
        SubscriptionLoadingBorder.hide(current.loadingChoice);
        current.loadingChoice = null;
        current.rows.setAlpha(current.previewRows ? .55f : 1f);
    }

    private static void clearPagingOrigin(Visit current) {
        SubscriptionLoadingBorder.hide(current.pagingOrigin);
        current.pagingOrigin = null;
    }

    private static void setPreviewRows(Visit current, boolean preview) {
        if (current.feed != Feed.SUBSCRIPTIONS) return;
        current.previewRows = preview;
        current.rows.setAlpha(preview || (current.loadingChoice != null && current.loadingChoice != current.railButton) ? .55f : 1f);
        current.rows.setDescendantFocusability(preview ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        current.rows.setImportantForAccessibility(preview ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
    }

    private void complete(Visit current, Request request, TvAccounts.AccountRead admitted,
                          Page page, int error) {
        if (!owns(current, request)) return;
        if (!request.selection().isCurrent()) { recheckSelection(); return; }
        if (admitted != null && !admitted.isCurrent()) page = null;
        current.pending = null;
        current.reading = null;
        clearLoadingBorder(current);
        View pagingOrigin = current.pagingOrigin;
        clearPagingOrigin(current);
        var state = current.state;
        state.settled = true;
        boolean append = request.cursor() != null;
        String focusVideo = null;
        if (page == null) {
            if (append) {
                state.retry = true;
                if (error == R.string.account_reconnect) state.status = error;
                else if (current.feed == Feed.SUBSCRIPTIONS) state.status = current.cards.isEmpty()
                        ? error : R.string.feed_subscriptions_retry_more;
            } else state.status = error;
        } else {
            boolean footerFocused = current.footer != null && current.footer.hasFocus();
            if (!append) {
                if (filtering(current)) for (var card : current.cards) {
                    if (card.action().hasFocus()) focusVideo = card.video().videoId();
                }
                if (current.rows.hasFocus() || footerFocused) entry(fallback(current)).requestFocus();
                current.rows.removeAllViews();
                current.cards.clear();
                setPreviewRows(current, false);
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
                    (current.cards.isEmpty() ? entry(fallback(current)) : current.cards.get(current.cards.size() - 1).action()).requestFocus();
                }
            } else if (append && pagingOrigin != null && pagingOrigin.isFocused() && pagingOrigin.hasWindowFocus()
                    && firstNewCard < current.cards.size()) {
                current.cards.get(firstNewCard).action().requestFocus();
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
        clearLoadingBorder(current);
        clearPagingOrigin(current);
        if (current.reading != null) current.reading.cancel(true);
        current.reading = null;
    }

    private void addCard(Visit current, TvAccounts.Selection owner, YouTubeAuth.Video video) {
        boolean tile = current.feed == Feed.SUBSCRIPTIONS;
        var card = action.apply(R.string.playback_open, () -> {});
        var frame = new TvVideoCard(host, thumbnails, video, card, tile ? TvVideoCard.Layout.GRID : TvVideoCard.Layout.ROW,
                current.channel == null ? null : current.channel.name());
        card.setOnClickListener(clicked -> {
            if (visit != current || !current.verified || !owner.equals(current.selection)
                    || current.returnFocus != null || current.previewRows || !card.isShown() || !ownsCard(current, frame)
                    || host.isFinishing()) return;
            if (!owner.isCurrent()) { recheckSelection(); return; }
            // Pin this row snapshot before starting Player; a pending refresh could otherwise
            // replace the originating card in the interval before the browse Activity stops.
            retire(current);
            updatePagingAction(current);
            showStatus(current, current.state.status);
            current.returnFocus = card;
            TvPlaybackActivity.open(host, video);
        });
        if (tile) {
            var snapshot = current.state;
            card.setOnKeyListener((view, key, event) -> key == KeyEvent.KEYCODE_DPAD_DOWN
                    && view.getNextFocusDownId() == view.getId() && pageSubscriptions(current, view, event));
            card.setOnFocusChangeListener((view, focused) -> {
                if (!focused && view == current.pagingOrigin) clearPagingOrigin(current);
                if (focused && visit == current && current.verified && current.state == snapshot && !current.previewRows) {
                    snapshot.lastFocusedVideo = video.videoId();
                    wireFocus(current);
                }
            });
            TvVideoCard.addGridTile(current.rows, frame, current.cards.size(), SUBSCRIPTION_COLUMNS);
        } else {
            var size = new LinearLayout.LayoutParams(MATCH, WRAP);
            size.topMargin = dp(4);
            current.rows.addView(frame, size);
        }
        publications.bind(frame);
        current.cards.add(new Card(video, frame, card));
    }

    private static boolean ownsCard(Visit current, View frame) {
        return current.feed == Feed.HISTORY ? frame.getParent() == current.rows
                : frame.getParent() instanceof LinearLayout row && row.getParent() == current.rows;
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
        styleSearch.accept(editor);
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
