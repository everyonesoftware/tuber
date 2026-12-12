package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.os.PersistableBundle;
import android.view.ActionMode;
import android.view.ContextMenu;
import android.view.Gravity;
import android.view.InputDevice;
import android.view.Menu;
import android.view.MenuItem;
import android.view.MotionEvent;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.view.textclassifier.TextClassifier;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageButton;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.TextView;
import androidx.core.view.OneShotPreDrawListener;
import androidx.core.view.ViewCompat;
import androidx.core.widget.NestedScrollView;
import androidx.recyclerview.widget.RecyclerView;
import androidx.swiperefreshlayout.widget.SwipeRefreshLayout;
import java.net.URI;
import java.util.IdentityHashMap;
import java.util.function.BiConsumer;
import java.util.function.Consumer;
import java.util.function.ToIntFunction;

/** Native browsing, external-browser sign-in, and Settings account controls. */
final class SignInScreen {
    private static final ToIntFunction<PhoneTheme.Palette> TEXT = p -> p.text;
    private static final ToIntFunction<PhoneTheme.Palette> MUTED = p -> p.muted;
    private static final ToIntFunction<PhoneTheme.Palette> ACCENT = p -> p.accent;
    private final Context context;
    private final NestedScrollView scroll;
    private final SwipeRefreshLayout refresh;
    private final View settings;
    private final Runnable checkFeedBottom = this::loadAtBottom;
    private View pagingAnchor;
    private int refreshAction = View.NO_ID;
    private int refreshActionLabel;
    private final LinearLayout content;
    private final SignInModel model;
    private final Consumer<URI> launchBrowser;
    private final Consumer<YouTubeAuth.Video> playVideo;
    private final BiConsumer<View, YouTubeAuth.Video> openChannelActions;
    private final Runnable local;

    private final PhoneTheme theme;
    private final VideoThumbnails thumbnails;
    private final VideoPublicationDates publicationDates;
    private final HomeSearchPanel homeSearch;
    private final BrowseSearchField historySearch;
    private final ImageButton searchToggle;
    private LinearLayout historyResults;
    private View playedHistoryCard;
    private final TextView subscriptionHeading;
    private final SubscriptionStrip subscriptionStrip;
    private YouTubeAuth.SubscriptionChannel renderedChannel;
    private TextView browserError;
    private YouTubeAuth.Identity renderedFeed;
    private PhoneTabs.Page renderedPage;
    private final IdentityHashMap<YouTubeAuth.HomeShelf, HomeShelfRow> homeRows = new IdentityHashMap<>();
    private YouTubeAuth.Identity thumbnailOwner;

    SignInScreen(Activity activity, SignInModel model, Consumer<URI> launchBrowser,
            Consumer<YouTubeAuth.Video> playVideo, Runnable local, PhoneTheme theme, VideoPublicationDates publicationDates,
            BiConsumer<View, YouTubeAuth.Video> openChannelActions) {
        context = activity;
        scroll = activity.findViewById(R.id.account_scroll);
        refresh = activity.findViewById(R.id.account_refresh);
        settings = activity.findViewById(R.id.theme_settings);
        content = activity.findViewById(R.id.account_content);
        this.model = model;
        this.launchBrowser = launchBrowser;
        this.playVideo = playVideo;
        this.openChannelActions = openChannelActions;
        this.local = local;

        this.theme = theme;
        this.publicationDates = publicationDates;
        thumbnails = new VideoThumbnails(scroll, R.id.image_binding);
        subscriptionHeading = activity.findViewById(R.id.subscriptions_heading);
        ViewCompat.setAccessibilityHeading(subscriptionHeading, true);
        theme.bind(subscriptionHeading, p -> subscriptionHeading.setTextColor(p.text));
        subscriptionStrip = new SubscriptionStrip(activity.<RecyclerView>findViewById(R.id.subscription_strip),
                theme, thumbnails, model::selectSubscription);
        searchToggle = activity.findViewById(R.id.browse_search_toggle);
        BrowseSearchField.styleAction(searchToggle, theme);
        homeSearch = new HomeSearchPanel(activity, theme, publicationDates, playVideo, searchToggle, this::scheduleBottomCheck, openChannelActions);
        historySearch = new BrowseSearchField(activity, theme, R.id.history_search_bar, "historySearch",
                R.string.auth_history_search, 256, EditorInfo.IME_ACTION_DONE);
        historySearch.onChange(this::filterHistory);
        searchToggle.setOnClickListener(v -> toggleSearch());
        theme.bind(refresh, p -> {
            refresh.setProgressBackgroundColorSchemeColor(p.surface);
            refresh.setColorSchemeColors(p.accent);
        });
        refresh.setOnRefreshListener(this::requestRefresh);
        scroll.setOnScrollChangeListener((NestedScrollView view, int x, int y, int oldX, int oldY) -> {
            if (pagingAnchor != null && y > oldY && !view.canScrollVertically(1)) scheduleBottomCheck();
        });
        scroll.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> {
            scheduleBottomCheck();
        });
    }

    private void scheduleBottomCheck() {
        if (pagingAnchor == null) return;
        // Paging redraws the feed, so wait until the scroll/layout callback has returned.
        scroll.removeCallbacks(checkFeedBottom);
        scroll.post(checkFeedBottom);
    }

    private void watchFeedBottom() {
        // A short feed or an empty continuation can lay out without scrolling.
        pagingAnchor = content.getChildAt(content.getChildCount() - 1);
        pagingAnchor.addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) -> scheduleBottomCheck());
    }

    private void loadAtBottom() {
        if (pagingAnchor == null || !pagingAnchor.isLaidOut() || scroll.isLayoutRequested() || !scroll.isShown()
                || scroll.getWindowVisibility() != View.VISIBLE || settings.isShown() || scroll.canScrollVertically(1)) return;
        if (canRefreshHome() && !model.homeFailed) {
            model.moreHome();
        } else if (canRefreshHistory() && !model.historyAppendFailed
                && model.historyQuery.trim().isEmpty()) {
            model.loadOlderHistory();
        } else if (canRefreshSubscriptions() && !model.subscriptionsFailed && !model.subscriptionsAppendFailed) {
            model.moreSubscriptions();
        }
    }

    private boolean canRefreshHome() {
        return renderedPage == PhoneTabs.Page.Home && renderedFeed == model.selected
                && renderedFeed != null && !model.hasSelectionSaveError() && !model.loading && !model.homeLoading && !model.subscriptionsLoading
                && (model.homeLoaded || model.homeFailed);
    }

    private boolean canRefreshHistory() {
        return renderedPage == PhoneTabs.Page.History && renderedFeed != null && renderedFeed == model.selected
                && model.screen == SignInModel.Screen.HISTORY && !model.loading && !model.homeLoading && !model.subscriptionsLoading
                && model.history.videos() != null;
    }

    private boolean canRefreshSubscriptions() {
        return renderedPage == PhoneTabs.Page.Subscriptions && renderedFeed != null && renderedFeed == model.selected
                && !model.hasSelectionSaveError() && !model.loading && !model.homeLoading && !model.subscriptionsLoading
                && (model.subscriptions.videos() != null || model.subscriptionsFailed);
    }

    private int refreshLabel() {
        if (canRefreshHome()) return R.string.home_refresh;
        if (canRefreshHistory()) return R.string.auth_history_refresh;
        if (canRefreshSubscriptions()) return R.string.subscriptions_refresh;
        return 0;
    }

    private boolean requestRefresh() {
        if (!refresh.isShown() || settings.isShown() || refreshLabel() == 0) {
            refresh.setRefreshing(false);
            return false;
        }
        refresh.setRefreshing(true);
        if (renderedPage == PhoneTabs.Page.History) model.refreshHistory();
        else if (renderedPage == PhoneTabs.Page.Subscriptions) model.refreshSubscriptions();
        else model.refreshHome();
        return true;
    }

    private void updateRefresh() {
        boolean loading = renderedPage == PhoneTabs.Page.Home && model.homeLoading
                || renderedPage == PhoneTabs.Page.History && model.loading
                && model.historyOperation == SignInModel.HistoryOperation.REFRESH
                || renderedPage == PhoneTabs.Page.Subscriptions && model.subscriptionsLoading;
        if (!loading) refresh.setRefreshing(false);
        int label = refreshLabel();
        refresh.setEnabled(label != 0 || refresh.isRefreshing());
        if (label != refreshActionLabel) {
            if (refreshAction != View.NO_ID) ViewCompat.removeAccessibilityAction(scroll, refreshAction);
            refreshAction = label == 0 ? View.NO_ID : ViewCompat.addAccessibilityAction(scroll,
                    context.getString(label), (v, args) -> requestRefresh());
            refreshActionLabel = label;
        }
    }

    void setFeedVisible(boolean visible) {
        homeSearch.setVisible(visible);
        updateSearchChrome(visible);
        thumbnails.setActive(visible);
        if (visible) {
            if (playedHistoryCard != null) {
                View card = playedHistoryCard;
                playedHistoryCard = null;
                if (!card.isInTouchMode() && card.isShown()) card.requestFocus();
            }
            scheduleBottomCheck();
        }
    }

    private boolean historySearchAvailable() {
        return renderedPage == PhoneTabs.Page.History && renderedFeed != null && renderedFeed == model.selected
                && model.screen == SignInModel.Screen.HISTORY && model.history.videos() != null;
    }

    private void updateSearchChrome(boolean visible) {
        boolean home = homeSearch.available();
        boolean history = historySearchAvailable();
        boolean expanded = home && homeSearch.active() || history && model.historySearchOpen;
        searchToggle.setVisibility(visible && (home || history) ? View.VISIBLE : View.GONE);
        searchToggle.setImageResource(expanded ? R.drawable.player_close : R.drawable.ic_history_search);
        BrowseSearchField.describe(searchToggle, expanded ? R.string.browse_search_close
                : home ? R.string.home_search : R.string.auth_history_search);
        searchToggle.setSelected(expanded);
        theme.applyTo(searchToggle);
        historySearch.show(history && model.historySearchOpen);
    }

    private void toggleSearch() {
        if (!searchToggle.isShown() || closeSearch()) return;
        if (homeSearch.available()) homeSearch.open();
        else if (historySearchAvailable()) {
            model.historyBrowseOffset = scroll.getScrollY();
            model.historySearchOpen = true;
            historySearch.show(true);
            historySearch.focus();
        }
        updateSearchChrome(true);
    }

    boolean closeSearch() {
        if (!searchToggle.isShown()) return false;
        if (!homeSearch.close(true)) {
            if (!model.historySearchOpen) return false;
            int offset = model.historyBrowseOffset;
            historySearch.hideKeyboard();
            searchToggle.requestFocus();
            model.resetHistorySearch();
            historySearch.input.setText("");
            renderHistoryResults();
            restoreHistoryOffset(offset);
        }
        updateSearchChrome(true);
        return true;
    }

    boolean isEditingSearch() { return homeSearch.fieldFocused() || historySearch.input.hasFocus(); }

    void dispose() {
        pagingAnchor = null;
        scroll.removeCallbacks(checkFeedBottom);
        homeSearch.close(false);
    }


    void renderAccountSettings(LinearLayout group, Runnable closeSettings, Runnable viewHistory) {
        group.removeAllViews();
        boolean available = model.selected != null && (model.screen == SignInModel.Screen.HISTORY
                || model.screen == SignInModel.Screen.ERROR && model.retry == SignInModel.Retry.HISTORY);
        group.setVisibility(available ? View.VISIBLE : View.GONE);
        if (!available) return;

        ViewCompat.setAccessibilityHeading(text(group, context.getString(R.string.account_title), 20, TEXT, true), true);
        text(group, model.selected.name(), 17, TEXT, true);
        if (model.hasSelectionSaveError()) {
            showSelectionSaveError(group);
            accountAction(group, "accountRetry", R.string.auth_retry, closeSettings, model::retry).setEnabled(!model.homeLoading);
        }
        if (model.canSwitchIdentity()) {
            accountAction(group, "switch", R.string.auth_switch, closeSettings, model::switchIdentity);
        }
        accountAction(group, "signout", R.string.auth_signout, closeSettings, model::signOut);
        accountAction(group, "viewHistory", R.string.nav_view_history, closeSettings, viewHistory);
    }

    private Button accountAction(LinearLayout group, String tag, int title, Runnable closeSettings, Runnable action) {
        return addButton(group, tag, context.getString(title), false, true, () -> {
            closeSettings.run();
            action.run();
        });
    }

    void render(PhoneTabs.Page page) {
        scroll.removeCallbacks(checkFeedBottom);
        pagingAnchor = null;
        historyResults = null;
        playedHistoryCard = null;
        var horizontalOffsets = new IdentityHashMap<YouTubeAuth.HomeShelf, Integer>();
        if (page == PhoneTabs.Page.Home && page == renderedPage && renderedFeed == model.selected) {
            homeRows.forEach((shelf, row) -> horizontalOffsets.put(shelf, row.savedScrollX()));
        }
        homeRows.clear();
        content.removeAllViews();
        if (thumbnailOwner != model.selected) {
            thumbnails.clearCache();
            publicationDates.clearCache();
            thumbnailOwner = model.selected;
        }
        boolean browsing = model.screen == SignInModel.Screen.HISTORY || model.screen == SignInModel.Screen.ERROR
                && model.retry == SignInModel.Retry.HISTORY;
        var visibleFeed = browsing ? model.selected : null;
        boolean sameFeed = page == renderedPage && visibleFeed != null && visibleFeed == renderedFeed
                && (page != PhoneTabs.Page.Subscriptions || renderedChannel == model.subscriptionChannel);
        if (page != PhoneTabs.Page.History || renderedPage != null && !sameFeed) model.resetHistorySearch();
        if (!sameFeed) {
            scroll.scrollTo(0, 0);
            refresh.setRefreshing(false);
        }
        renderedFeed = visibleFeed;
        renderedPage = page;
        renderedChannel = model.subscriptionChannel;
        boolean subscriptionPage = page == PhoneTabs.Page.Subscriptions && (browsing || model.screen == SignInModel.Screen.WELCOME);
        subscriptionHeading.setVisibility(subscriptionPage ? View.VISIBLE : View.GONE);
        subscriptionStrip.render(subscriptionPage && visibleFeed != null && !model.hasSelectionSaveError()
                && (model.subscriptions.videos() != null || !model.subscriptionChannels.isEmpty()),
                model.subscriptionChannels, renderedChannel);
        homeSearch.setOwner(page == PhoneTabs.Page.Home ? visibleFeed : null);
        if (!historySearch.input.getText().toString().equals(model.historyQuery)) {
            historySearch.input.setText(model.historyQuery);
            historySearch.input.setSelection(historySearch.input.length());
        }
        updateRefresh();
        actionAtBottom = null;
        browserError = null;
        int inset = subscriptionPage ? 0 : dp(4);
        content.setPadding(inset, dp(visibleFeed != null ? 8 : 28), inset, dp(12));
        if (model.screen == SignInModel.Screen.HISTORY || model.screen == SignInModel.Screen.WELCOME
                || model.screen == SignInModel.Screen.ERROR && model.retry == SignInModel.Retry.HISTORY) {
            if (page == PhoneTabs.Page.Subscriptions) {
                if (model.screen == SignInModel.Screen.WELCOME) {
                    body(R.string.subscriptions_sign_in);
                    action("signin", R.string.auth_signin, true, model::begin);
                } else showSubscriptions();
                return;
            }

            if (model.selected != null && page == PhoneTabs.Page.Home) {
                showHome(horizontalOffsets);
                return;
            }
        }
        switch (model.screen) {
            case WELCOME -> {
                eyebrow(R.string.auth_welcome);
                heading(R.string.auth_connect_title);
                body(R.string.auth_connect_body);
                action("signin", R.string.auth_signin, true, model::begin);
                action("local", R.string.auth_skip, false, local);
            }
            case RESTORE -> {
                progress(model.isSigningOut() ? R.string.auth_signout_wait : R.string.auth_restore);
                action("local", R.string.auth_local, false, local);
            }
            case REQUEST -> {
                progress(R.string.auth_request);
                cancel();
            }
            case CODE, BROWSER, APPROVAL, WAITING -> {
                eyebrow(R.string.auth_step_browser);
                heading(R.string.auth_browser_title);
                boolean ready = model.screen == SignInModel.Screen.APPROVAL;
                if (model.screen != SignInModel.Screen.WAITING) {
                    body(ready ? R.string.auth_browser_return : R.string.auth_browser_instructions);
                }
                showConnectCode();
                if (model.screen != SignInModel.Screen.WAITING) {
                    browserError = body(R.string.auth_browser_error);
                    browserError.setVisibility(View.GONE);
                    browserError.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                    if (ready) {
                        if (model.approvalDiagnostic != null) text(context.getString(R.string.auth_approval_diagnostic,
                                model.approvalDiagnostic.label), 15, MUTED, false);
                        else if (model.message != 0) body(model.message);
                        action("checkApproval", R.string.auth_check_approval, true, () -> model.checkApproval(false));
                    }
                    action("browser", R.string.auth_open_browser, !ready, this::openBrowser);
                } else {
                    progress(R.string.auth_wait);
                }
                cancel();
            }
            case ACCOUNTS -> { progress(R.string.auth_accounts_wait); cancel(); }
            case CHOOSE -> {
                eyebrow(R.string.auth_step_identity);
                heading(R.string.auth_choose);
                body(R.string.auth_choose_body);
                for (int i = 0; i < model.identities.size(); i++) {
                    var identity = model.identities.get(i);
                    String label = identity.byline() == null || identity.byline().trim().isEmpty() ? identity.name()
                            : context.getString(R.string.auth_identity, identity.name(), identity.byline());
                    addButton(content, "identity" + i, label, false, true, () -> model.choose(identity));
                }
                cancel();
            }
            case HISTORY -> {
                if (model.history.videos() == null) {
                    progress(R.string.auth_history_wait);
                    break;
                }
                historyResults = new LinearLayout(context);
                historyResults.setOrientation(LinearLayout.VERTICAL);
                renderHistoryResults();
                if (model.loading && model.historyOperation == SignInModel.HistoryOperation.REFRESH && !refresh.isRefreshing()) {
                    progress(R.string.auth_history_refreshing);
                }
                boolean statusAtBottom = model.historyOperation == SignInModel.HistoryOperation.OLDER;
                if (!statusAtBottom) historyStatus();
                content.addView(historyResults, params(0));
                if (statusAtBottom) historyStatus();
                if (model.loading && model.historyOperation == SignInModel.HistoryOperation.OLDER) {
                    progress(R.string.auth_history_older_wait);
                } else if (!model.loading && model.history.next() != null) {
                    if (model.historyAppendFailed) {
                        inlineAction("historyMore", R.string.auth_history_older_retry, model::loadOlderHistory);
                    } else watchFeedBottom();
                }
                if (model.history.limited()) body(R.string.auth_history_limit);
                setHistoryActionsEnabled();
            }
            case ERROR -> {
                heading(R.string.auth_error_title);
                TextView error = body(model.message);
                if (model.approvalDiagnostic != null) {
                    error.setText(context.getString(R.string.auth_approval_diagnostic, model.approvalDiagnostic.label));
                }
                error.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                int retryLabel = model.message == R.string.auth_expired ? R.string.auth_new_code : R.string.auth_retry;
                action("retry", retryLabel, true, model::retry);
                if (model.retry == SignInModel.Retry.HISTORY) setHistoryActionsEnabled();
                if (model.retry == SignInModel.Retry.SIGN_OUT) action("local", R.string.auth_local, false, local);
                else if (model.retry != SignInModel.Retry.HISTORY) cancel();
            }
        }
    }

    private void historyStatus() {
        if (model.historyStatus != 0) body(model.historyStatus).setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    void updateHistoryControls() {
        updateRefresh();
        setHistoryActionsEnabled();
        scheduleBottomCheck();
    }

    private void setHistoryActionsEnabled() {
        for (String tag : new String[] {"historyMore", "retry"}) {
            View action = content.findViewWithTag(tag);
            if (action != null) action.setEnabled(!model.homeLoading);
        }
    }

    private void showSelectionSaveError(LinearLayout group) {
        text(group, context.getString(model.message), 16, MUTED, false)
                .setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    private void showSubscriptions() {
        if (model.hasSelectionSaveError()) {
            showSelectionSaveError(content);
            inlineAction("retry", R.string.auth_retry, model::retry);
            return;
        }
        var videos = model.subscriptions.videos();
        var owner = model.selected;
        if (videos != null) for (var video : videos) {
            if (!HistoryResults.isVideoId(video.videoId())) continue;
            var card = new BrowseVideoCard(context, theme, thumbnails, publicationDates, video, false);
            card.setTag("subscriptionVideo:" + video.videoId());
            card.addSubscriptionOverflow(theme, video, anchor -> openChannelActions.accept(anchor, video));
            content.addView(card, params(dp(12)));
            card.setOnClickListener(v -> {
                if (card.getParent() == content && card.isAttachedToWindow() && card.isShown()
                        && !settings.isShown() && model.selected == owner && model.subscriptions.videos() == videos) {
                    playVideo.accept(video);
                }
            });
        }
        if (model.subscriptionsLoading || videos == null && !model.subscriptionsFailed) {
            if (!refresh.isRefreshing()) progress(R.string.subscriptions_loading);
        } else {
            if (model.subscriptionsFailed) {
                body(R.string.subscriptions_failed).setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
                if (videos == null || !model.subscriptionsAppendFailed) inlineAction("subscriptionRetry", R.string.auth_retry, model::refreshSubscriptions);
            } else if (videos.isEmpty()) body(R.string.subscriptions_empty);
            if (model.subscriptionsAppendFailed) inlineAction("subscriptionMore", R.string.subscriptions_more_failed, model::moreSubscriptions);
            else if (model.subscriptions.next() != null && !model.subscriptionsFailed && content.getChildCount() > 0) watchFeedBottom();
        }
    }

    private void showHome(IdentityHashMap<YouTubeAuth.HomeShelf, Integer> horizontalOffsets) {
        if (model.hasSelectionSaveError()) {
            showSelectionSaveError(content);
            inlineAction("retry", R.string.auth_retry, model::retry);
            return;
        }
        if (model.homeFailed) body(R.string.home_load_failed).setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        else if (model.homeLoaded && model.homeShelves.isEmpty() && !model.homeLoading) body(R.string.home_empty);

        for (var shelf : model.homeShelves) {
            var title = text(shelf.title().isEmpty() ? context.getString(R.string.home_more_videos) : shelf.title(), 20, TEXT, true);
            ViewCompat.setAccessibilityHeading(title, true);
            var horizontal = new HomeShelfRow(context, horizontalOffsets.getOrDefault(shelf, 0));
            horizontal.setHorizontalScrollBarEnabled(false);
            homeRows.put(shelf, horizontal);
            var cards = new LinearLayout(context);
            cards.setOrientation(LinearLayout.HORIZONTAL);
            horizontal.addView(cards);
            content.addView(horizontal, params(dp(12)));
            for (var video : shelf.videos()) videoCard(cards, video, false);
        }
        if (model.homeLoading || model.loading) {
            if (!refresh.isRefreshing()) progress(R.string.home_loading);
        } else if (model.homeNext != null && model.homeFailed) {
            inlineAction("homeMore", R.string.home_more_rows_retry, model::moreHome);
        } else if (model.homeNext != null) {
            watchFeedBottom();
        }
    }

    private static final class HomeShelfRow extends HorizontalScrollView {
        private final int initialScrollX;
        private boolean restored;

        HomeShelfRow(Context context, int initialScrollX) {
            super(context);
            this.initialScrollX = initialScrollX;
        }

        // Fast paging can render both loading and success before the intermediate row is laid out.
        int savedScrollX() { return restored ? getScrollX() : initialScrollX; }

        @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
            super.onLayout(changed, left, top, right, bottom);
            if (!restored) scrollTo(initialScrollX, 0);
            restored = true;
        }
    }

    private void filterHistory(String query) {
        if (!model.historySearchOpen || !historySearch.input.isShown() || !historySearchAvailable()
                || model.historyQuery.equals(query)) return;
        model.historyQuery = query;
        renderHistoryResults();
        if (query.trim().isEmpty()) restoreHistoryOffset(model.historyBrowseOffset);
        else scroll.scrollTo(0, 0);
    }

    private void restoreHistoryOffset(int offset) {
        var owner = renderedFeed;
        OneShotPreDrawListener.add(scroll, () -> {
            if (renderedPage == PhoneTabs.Page.History && renderedFeed == owner && model.historyQuery.trim().isEmpty()) {
                scroll.scrollTo(0, offset);
                scheduleBottomCheck();
            }
        });
    }

    private void renderHistoryResults() {
        if (historyResults == null) return;
        historyResults.removeAllViews();
        var matches = HistoryResults.filter(model.history.videos(), model.historyQuery);
        if (matches.isEmpty()) {
            int message = model.historyQuery.trim().isEmpty() ? R.string.auth_history_empty : R.string.auth_history_no_matches;
            text(historyResults, context.getString(message), 16, MUTED, false)
                    .setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        }
        for (var video : matches) videoCard(historyResults, video, true);
    }

    private void videoCard(LinearLayout parent, YouTubeAuth.Video video, boolean compact) {
        if (!HistoryResults.isVideoId(video.videoId())) return;
        var card = new BrowseVideoCard(context, theme, thumbnails, publicationDates, video, compact);
        card.setTag((compact ? "historyVideo:" : "homeVideo:") + video.videoId());
        card.addSubscriptionOverflow(theme, video, anchor -> openChannelActions.accept(anchor, video));
        var layout = params(dp(compact ? 4 : 12));
        if (!compact) {
            layout.width = dp(240);
            layout.setMarginEnd(dp(12));
        }
        parent.addView(card, layout);
        card.setOnClickListener(v -> {
            if (card.getParent() != parent || !card.isAttachedToWindow() || !card.isShown()) return;
            if (compact && model.historySearchOpen) playedHistoryCard = card;
            playVideo.accept(video);
        });
    }

    private void showConnectCode() {
        var authorization = model.authorization;
        TextView code = new TextView(context) {
            @Override public boolean onTouchEvent(MotionEvent event) {
                if (event.getActionMasked() == MotionEvent.ACTION_MOVE
                        && event.isFromSource(InputDevice.SOURCE_MOUSE) && hasSelection()) {
                    int start = Math.min(getSelectionStart(), getSelectionEnd());
                    int end = Math.max(getSelectionStart(), getSelectionEnd());
                    int offset = getOffsetForPosition(event.getX(), event.getY());
                    // Editor can start a global drag when a mouse move enters the selection,
                    // even if the original press was outside it.
                    if (offset >= start && offset <= end) return true;
                }
                return super.onTouchEvent(event);
            }

            @Override protected void onCreateContextMenu(ContextMenu menu) {
                super.onCreateContextMenu(menu);
                restrictCodeMenu(menu);
            }

            @Override public boolean onTextContextMenuItem(int id) {
                if (id == android.R.id.selectAll) return super.onTextContextMenuItem(id);
                if (id != android.R.id.copy) return false;
                int start = Math.min(getSelectionStart(), getSelectionEnd());
                int end = Math.max(getSelectionStart(), getSelectionEnd());
                return isShown() && start >= 0 && start < end && end <= length()
                        && copyConnectCode(authorization, getText().subSequence(start, end).toString());
            }
        };
        code.setTag("connectCode");
        code.setText(authorization.userCode());
        code.setTextSize(27);
        theme.bind(code, p -> {
            code.setTextColor(p.accent);
            code.setHighlightColor(p.selected);
        });
        code.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        code.setGravity(Gravity.CENTER);
        code.setPadding(dp(52), dp(14), dp(52), dp(14));
        code.setMinHeight(dp(48));
        code.setSaveEnabled(false);
        code.setTextIsSelectable(true);
        code.setTextClassifier(TextClassifier.NO_OP);
        // Let TextView consume the following finger release without starting a drag.
        code.setOnLongClickListener(view -> code.hasSelection());
        code.setCustomSelectionActionModeCallback(new ActionMode.Callback() {
            @Override public boolean onCreateActionMode(ActionMode mode, Menu menu) { return true; }
            @Override public boolean onPrepareActionMode(ActionMode mode, Menu menu) {
                // Do not offer code sharing or third-party text processors from the selection menu.
                restrictCodeMenu(menu);
                return true;
            }
            @Override public boolean onActionItemClicked(ActionMode mode, MenuItem item) {
                if (item.getItemId() == android.R.id.selectAll) return false;
                if (item.getItemId() == android.R.id.copy && code.onTextContextMenuItem(android.R.id.copy)) mode.finish();
                return true;
            }
            @Override public void onDestroyActionMode(ActionMode mode) { }
        });
        code.setContentDescription(context.getString(R.string.auth_code_label) + ": " + authorization.userCode());
        var box = new FrameLayout(context);
        theme.bind(box, p -> box.setBackground(PhoneTheme.shape(box, p.surface, p.border, 1)));
        box.addView(code, new FrameLayout.LayoutParams(-1, -2));
        var copy = new ConnectCodeCopyButton(context);
        theme.bind(copy, copy::applyPalette);
        var target = new FrameLayout.LayoutParams(dp(48), dp(48), Gravity.END | Gravity.CENTER_VERTICAL);
        target.setMarginEnd(dp(4));
        box.addView(copy, target);
        copy.setOnClickListener(view -> {
            if (!copy.isShown() || !copy.hasWindowFocus()) return;
            if (copyConnectCode(authorization, authorization.userCode())) copy.copied();
            else copy.announceForAccessibility(context.getString(R.string.auth_code_copy_failed));
        });
        content.addView(box, params(dp(10)));
    }

    private static void restrictCodeMenu(Menu menu) {
        for (int i = menu.size() - 1; i >= 0; i--) {
            int id = menu.getItem(i).getItemId();
            if (id != android.R.id.copy && id != android.R.id.selectAll) menu.removeItem(id);
        }
    }

    private boolean copyConnectCode(YouTubeAuth.Authorization authorization, String text) {
        if (model.authorization != authorization || authorization.expiresAtMs() <= System.currentTimeMillis()) return false;
        var clipboard = context.getSystemService(ClipboardManager.class);
        if (clipboard == null) return false;
        var clip = ClipData.newPlainText(context.getString(R.string.auth_code_label), text);
        var extras = new PersistableBundle();
        extras.putBoolean("android.content.extra.IS_SENSITIVE", true);
        clip.getDescription().setExtras(extras);
        try {
            clipboard.setPrimaryClip(clip);
            return true;
        } catch (SecurityException ignored) {
            return false;
        }
    }

    private void openBrowser() {
        if (!model.canOpenBrowser()) return;
        URI uri = model.authorization.verificationUri();
        var previous = model.screen;
        try {
            if (!YouTubeAuth.allowedActivation(uri)) throw new ActivityNotFoundException();
            model.browserOpening();
            launchBrowser.accept(uri);
        } catch (ActivityNotFoundException | SecurityException ignored) {
            model.browserLaunchFailed(previous);
            if (browserError != null) {
                browserError.setVisibility(View.VISIBLE);

            }
        }
    }

    private void cancel() { action("cancel", R.string.auth_cancel, false, model::cancel); }

    private void inlineAction(String tag, int title, Runnable press) {
        addButton(content, tag, context.getString(title), false, false, press);
    }

    private void eyebrow(int value) {
        TextView label = text(context.getString(value), 12, ACCENT, true);
        label.setLetterSpacing(.12f);
        label.setAllCaps(true);
    }

    private void heading(int value) {
        ViewCompat.setAccessibilityHeading(text(context.getString(value), 27, TEXT, true), true);
    }

    private TextView body(int value) { return text(context.getString(value), 16, MUTED, false); }

    private TextView text(String value, int sp, ToIntFunction<PhoneTheme.Palette> color, boolean bold) {
        return text(content, value, sp, color, bold);
    }

    private TextView text(LinearLayout group, String value, int sp, ToIntFunction<PhoneTheme.Palette> color, boolean bold) {
        TextView view = new TextView(context);
        view.setText(value);
        view.setTextSize(sp);
        theme.bind(view, p -> view.setTextColor(color.applyAsInt(p)));
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        group.addView(view, params(dp(10)));
        return view;
    }

    private void progress(int label) {
        ProgressBar indicator = new ProgressBar(context);
        theme.bind(indicator, p -> indicator.setIndeterminateTintList(ColorStateList.valueOf(p.accent)));
        indicator.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(dp(24), dp(24));
        size.bottomMargin = dp(10);
        content.addView(indicator, size);
        body(label).setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
    }

    private LinearLayout actionAtBottom;
    private void action(String tag, int title, boolean primary, Runnable press) {
        if (actionAtBottom == null) {
            actionAtBottom = new LinearLayout(context);
            actionAtBottom.setOrientation(LinearLayout.VERTICAL);
            var space = new View(context);
            space.setMinimumHeight(dp(16));
            content.addView(space, new LinearLayout.LayoutParams(1, dp(16), 1));
            content.addView(actionAtBottom, params(0));
        }
        addButton(actionAtBottom, tag, context.getString(title), primary, false, press);
    }

    private Button addButton(LinearLayout group, String tag, String title, boolean primary, boolean alignStart, Runnable press) {
        Button button = new Button(context);
        button.setAllCaps(false);
        button.setText(title);
        button.setTextSize(15);
        button.setTag(tag);
        button.setMinHeight(dp(48));
        button.setMinimumHeight(dp(48));
        button.setPadding(dp(12), dp(6), dp(12), dp(6));
        button.setGravity(Gravity.CENTER_VERTICAL | (alignStart ? Gravity.START : Gravity.CENTER_HORIZONTAL));
        theme.bind(button, p -> PhoneTheme.styleAction(button, p, primary));
        button.setOnClickListener(v -> { if (button.isShown()) press.run(); });
        group.addView(button, params(dp(8)));
        return button;
    }

    private static LinearLayout.LayoutParams params(int bottom) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.bottomMargin = bottom;
        return p;
    }

    private int dp(int value) { return Math.round(value * context.getResources().getDisplayMetrics().density); }
}
