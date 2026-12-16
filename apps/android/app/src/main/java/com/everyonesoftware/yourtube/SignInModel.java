package com.everyonesoftware.yourtube;

import android.os.Handler;
import android.os.Looper;
import androidx.lifecycle.ViewModel;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Main-thread state, retained while Android recreates the activity. */
public final class SignInModel extends ViewModel {
    enum Screen { RESTORE, WELCOME, REQUEST, CODE, BROWSER, APPROVAL, WAITING, ACCOUNTS, CHOOSE, HISTORY, ERROR }
    enum Retry { BEGIN, RESTORE, ACCOUNTS, HISTORY, HOME, SUBSCRIPTIONS, SIGN_OUT }
    enum HistoryOperation { INITIAL, REFRESH, OLDER }

    // One ordered lane for credential operations, including when an activity is closed/reopened.
    private static final ExecutorService WORK = Executors.newSingleThreadExecutor();
    // WORK only. The store's stable device ID survives a new store instance; only the
    // replacement refresh grant is held here, never an access token or identity selection.
    private static final HashMap<String, String> PENDING_ROTATIONS = new HashMap<>();
    private static final ExecutorService WATCH_WORK = Executors.newSingleThreadExecutor();
    private static final ExecutorService VIDEO_WORK = Executors.newFixedThreadPool(2);
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable expiry = this::expireCode;
    private YouTubeAuth api;
    private YouTubeLoginStore store;
    private String credentialScope; // WORK only
    private Future<?> pending;
    private boolean finishOnClose;
    private boolean automaticApproval;
    private volatile long generation;
    private Runnable observer;
    private Runnable homeObserver;
    private volatile YouTubeAuth.Session session;
    private volatile long watchAccountEpoch;
    private static final int MAX_PLAYBACK_POSITIONS = 256;
    private final LinkedHashMap<String, Long> playbackPositions = new LinkedHashMap<>(16, .75f, true);
    private boolean saved;
    private boolean hasSelection;
    private boolean persistSelection;
    private boolean clearing;
    private Restored pendingRestore;
    Screen screen = Screen.RESTORE;
    Retry retry;
    int message;
    YouTubeAuth.ApprovalDiagnostic approvalDiagnostic;
    YouTubeAuth.Authorization authorization;
    List<YouTubeAuth.Identity> identities = Collections.emptyList();
    YouTubeAuth.Identity selected;
    final HistoryPages history = new HistoryPages();
    HistoryOperation historyOperation = HistoryOperation.INITIAL;
    int historyStatus;
    boolean historyAppendFailed;
    String historyQuery = "";
    boolean historySearchOpen;
    int historyBrowseOffset;
    boolean loading;
    List<YouTubeAuth.HomeShelf> homeShelves = Collections.emptyList();
    String homeNext;
    boolean homeLoaded;
    boolean homeLoading;
    boolean homeFailed;
    private final HashSet<String> homePages = new HashSet<>();
    final HistoryPages subscriptions = new HistoryPages();
    List<YouTubeAuth.SubscriptionChannel> subscriptionChannels = Collections.emptyList();
    YouTubeAuth.SubscriptionChannel subscriptionChannel;
    boolean subscriptionsLoading;
    boolean subscriptionsFailed;
    boolean subscriptionsAppendFailed;
    private boolean subscriptionsAppend;
    private boolean subscriptionsVisible;
    private long subscriptionsRoute;
    private long subscriptionActionRevision;
    private boolean subscriptionCatalogDirty;

    void connect(YouTubeAuth provider, YouTubeLoginStore loginStore, Runnable redraw, Runnable redrawHome) {
        observer = redraw;
        homeObserver = redrawHome;
        if (api != null) { redraw.run(); return; }
        api = provider;
        store = loginStore;
        restore();
    }

    void detach() { observer = homeObserver = null; }

    boolean isSigningOut() { return clearing; }

    private void restore() {
        show(Screen.RESTORE);
        if (pendingRestore != null) {
            saveRotation(pendingRestore);
            return;
        }
        run(Retry.RESTORE, true, owner -> {
            var record = store.load();
            if (record == null) return null;
            current(owner);
            String replacement = PENDING_ROTATIONS.get(credentialScope());
            if (replacement != null) {
                record = new YouTubeLoginStore.Saved(replacement, record.hasSelection(), record.pageId());
                saveRecord(record);
            }
            current(owner);
            var restored = api.refresh(record.refreshToken());
            var updated = new YouTubeLoginStore.Saved(restored.refreshToken(), record.hasSelection(), record.pageId());
            boolean stored = record.refreshToken().equals(restored.refreshToken()) || trySave(updated, true);
            return new Restored(restored, updated, stored);
        }, result -> {
            if (result == null) { show(Screen.WELCOME); return; }
            if (result.stored) finishRestore(result);
            else {
                pendingRestore = result;
                error(Retry.RESTORE, R.string.auth_storage_error);
            }
        });
    }

    private void saveRotation(Restored result) {
        run(Retry.RESTORE, true, owner -> {
            saveRecord(result.record);
            return result;
        }, this::finishRestore);
    }

    private void finishRestore(Restored result) {
        pendingRestore = null;
        saved = true;
        session = result.session;
        listAccounts(result.record);
    }

    private record Restored(YouTubeAuth.Session session, YouTubeLoginStore.Saved record, boolean stored) { }

    private String credentialScope() throws YouTubeLoginStore.Failure {
        if (credentialScope == null) credentialScope = store.deviceId();
        return credentialScope;
    }

    private void saveRecord(YouTubeLoginStore.Saved record) throws YouTubeLoginStore.Failure {
        store.save(record);
        PENDING_ROTATIONS.remove(credentialScope);
    }

    private boolean trySave(YouTubeLoginStore.Saved record, boolean rotated) {
        try { saveRecord(record); return true; }
        catch (YouTubeLoginStore.Failure ignored) {
            if (rotated) PENDING_ROTATIONS.put(credentialScope, record.refreshToken());
            return false;
        }
    }

    void begin() {
        if (screen != Screen.WELCOME && !(screen == Screen.ERROR && retry == Retry.BEGIN)) return;
        show(Screen.REQUEST);
        run(Retry.BEGIN, owner -> api.begin(credentialScope()), result -> {
            authorization = result;
            if (expireCode()) return;
            show(Screen.CODE);
            main.postDelayed(expiry, Math.max(0, result.expiresAtMs() - System.currentTimeMillis()));
        });
    }

    private boolean expireCode() {
        if (authorization == null || authorization.expiresAtMs() > System.currentTimeMillis()) return false;
        // A dispatched poll may already have accepted approval; the provider loop owns its expiry.
        if (screen == Screen.WAITING) return false;
        invalidate();
        authorization = null;
        error(Retry.BEGIN, R.string.auth_expired);
        return true;
    }

    boolean canOpenBrowser() {
        return (screen == Screen.CODE || screen == Screen.BROWSER || screen == Screen.APPROVAL)
                && authorization != null && !expireCode();
    }

    void browserOpening() {
        // CODE and BROWSER have the same layout. Keep the exact views in place
        // for the outgoing app transition; only a visible fallback needs hiding.
        if (screen == Screen.APPROVAL) show(Screen.BROWSER);
        else screen = Screen.BROWSER;
    }

    void browserLaunchFailed(Screen previous) {
        if (screen != Screen.BROWSER) return;
        if (previous == Screen.APPROVAL) show(previous);
        else screen = previous;
    }

    void offerManualApproval() {
        if (screen == Screen.BROWSER && !expireCode()) show(Screen.APPROVAL);
    }

    void checkApproval(boolean automatic) {
        if (screen != (automatic ? Screen.BROWSER : Screen.APPROVAL) || authorization == null || expireCode()) return;
        var request = authorization;
        automaticApproval = automatic;
        show(Screen.WAITING);
        run(Retry.BEGIN, owner -> api.complete(request), result -> {
            authorization = null;
            main.removeCallbacks(expiry);
            session = result;
            listAccounts(null);
        });
    }

    private YouTubeLoginStore.Saved restoreChoice;
    private void listAccounts(YouTubeLoginStore.Saved choice) {
        restoreChoice = choice;
        show(Screen.ACCOUNTS);
        var snapshot = session;
        run(Retry.ACCOUNTS, owner -> new ArrayList<>(api.identities(snapshot)), accounts -> {
            identities = accounts;
            if (identities.isEmpty()) { error(Retry.ACCOUNTS, R.string.auth_no_accounts); return; }
            restoreChoice = null;
            if (choice != null && choice.hasSelection()) {
                var matches = identities.stream().filter(i -> Objects.equals(i.pageId(), choice.pageId())).toArray(YouTubeAuth.Identity[]::new);
                if (matches.length == 1) {
                    selected = matches[0];
                    hasSelection = true;
                    show(Screen.HISTORY);
                    return;
                }
            }
            if (identities.size() == 1) {
                selectIdentity(identities.get(0));
                return;
            }
            show(Screen.CHOOSE);
        });
    }

    void choose(YouTubeAuth.Identity identity) {
        if (screen != Screen.CHOOSE || !identities.contains(identity)) return;
        selectIdentity(identity);
    }

    private void selectIdentity(YouTubeAuth.Identity identity) {
        selected = identity;
        hasSelection = true;
        persistSelection = true;
        saveSelection();
    }

    private void saveSelection() {
        loading = true;
        withFeedSession(Retry.HISTORY, active -> {
            loading = false;
            show(Screen.HISTORY);
        });
        show(Screen.HISTORY);
    }

    void switchIdentity() {
        if (!canSwitchIdentity()) return;
        invalidate();
        clearHistory();
        clearHome();
        clearSubscriptions();
        loading = false;
        resetHistorySearch();
        show(Screen.CHOOSE);
    }

    boolean canSwitchIdentity() {
        return identities.size() > 1 && !persistSelection && !((homeLoading || subscriptionsLoading) && finishOnClose)
                && ((screen == Screen.HISTORY && (!loading || (history.videos() != null && !finishOnClose)))
                || (screen == Screen.ERROR && retry == Retry.HISTORY));
    }

    private void reloadHistory() {
        if (!hasSelection || selected == null || session == null) return;
        clearHistory();
        requestHistory(HistoryOperation.INITIAL);
    }

    void ensureHistory() {
        if (screen == Screen.HISTORY && selected != null && session != null && !loading && !homeLoading && !subscriptionsLoading
                && history.videos() == null) requestHistory(HistoryOperation.INITIAL);
    }

    void refreshHistory() {
        if (screen == Screen.HISTORY && !loading && !homeLoading && !subscriptionsLoading && history.videos() != null) requestHistory(HistoryOperation.REFRESH);
    }

    void loadOlderHistory() {
        if (screen == Screen.HISTORY && !loading && !homeLoading && !subscriptionsLoading && history.next() != null) requestHistory(HistoryOperation.OLDER);
    }

    private void requestHistory(HistoryOperation operation) {
        historyOperation = operation;
        historyStatus = 0;
        loading = true;
        var cursor = operation == HistoryOperation.OLDER ? history.next() : null;
        var identity = selected;
        withFeedSession(Retry.HISTORY, active -> readHistory(active, identity, cursor));
        show(Screen.HISTORY);
    }

    private void withFeedSession(Retry recovery, Consumer<YouTubeAuth.Session> ready) {
        var snapshot = session;
        var identity = selected;
        if (snapshot.expiresAtMs() <= System.currentTimeMillis() + 60_000) {
            boolean persist = persistSelection;
            run(recovery, true, owner -> {
                current(owner);
                var active = api.refresh(snapshot.refreshToken());
                boolean rotated = !snapshot.refreshToken().equals(active.refreshToken());
                boolean stored = !(persist || rotated)
                        || trySave(new YouTubeLoginStore.Saved(active.refreshToken(), true, identity.pageId()), rotated);
                return new Refreshed(active, stored);
            }, result -> {
                session = result.session;
                persistSelection = !result.stored;
                if (persistSelection) error(recovery, R.string.auth_storage_error);
                else {
                    saved = true;
                    ready.accept(session);
                }
            });
        } else if (persistSelection) {
            run(recovery, true, owner -> {
                saveRecord(new YouTubeLoginStore.Saved(snapshot.refreshToken(), true, identity.pageId()));
                return null;
            }, ignored -> {
                saved = true;
                persistSelection = false;
                ready.accept(snapshot);
            });
        } else ready.accept(snapshot);
    }

    private record Refreshed(YouTubeAuth.Session session, boolean stored) { }


    interface WatchWork<T> {
        T run(YouTubeAuth api, YouTubeAuth.Session session, BooleanSupplier cancelled)
                throws YouTubeAuth.Failure, InterruptedException;
    }

    <T> void reportWatch(YouTubeAuth.Identity identity, BooleanSupplier retired, WatchWork<T> work, Consumer<T> done) {
        var snapshot = session;
        if (identity != selected || snapshot == null || !saved || persistSelection || screen != Screen.HISTORY) {
            main.post(() -> done.accept(null));
            return;
        }
        long owner = watchAccountEpoch;
        BooleanSupplier cancelled = () -> retired.getAsBoolean() || watchAccountEpoch != owner
                || session != snapshot;
        WATCH_WORK.execute(() -> {
            T result = null;
            try {
                // Optional writes do not refresh or rotate the grant. The normal account/feed
                // lane owns credential recovery; a stale access token is not worth risking it.
                if (snapshot.expiresAtMs() > System.currentTimeMillis() + 60_000 && !cancelled.getAsBoolean())
                    result = work.run(api, snapshot, cancelled);
            } catch (YouTubeAuth.Failure | InterruptedException ignored) {
                // Never replay a write whose result was ambiguous or sign out on failure.
            }
            T completed = result;
            main.post(() -> done.accept(cancelled.getAsBoolean() ? null : completed));
        });
    }

    interface VideoWork<T> {
        T run(YouTubeAuth.Session session, BooleanSupplier cancelled) throws YouTubeAuth.Failure, InterruptedException;
    }

    <T> void runVideoAction(YouTubeAuth.Identity identity, BooleanSupplier retired, boolean explicit,
                            VideoWork<T> work, Consumer<T> done) {
        var snapshot = session;
        if (identity != selected || snapshot == null || !saved || screen != Screen.HISTORY || retired.getAsBoolean()) {
            main.post(() -> done.accept(null));
            return;
        }
        if (explicit && (persistSelection || snapshot.expiresAtMs() <= System.currentTimeMillis() + 60_000)) {
            renewForVideoAction(identity, retired, snapshot, work, done);
            return;
        }
        if (persistSelection) {
            main.post(() -> done.accept(null));
            return;
        }
        long owner = watchAccountEpoch;
        VIDEO_WORK.execute(() -> {
            T result = null;
            // The credential lane alone may rotate grants. Every step uses this identity
            // and the session admitted on the main thread, never a queued replacement.
            BooleanSupplier cancelled = () -> retired.getAsBoolean() || watchAccountEpoch != owner
                    || session != snapshot || snapshot.expiresAtMs() <= System.currentTimeMillis();
            try { if (!cancelled.getAsBoolean()) result = work.run(snapshot, cancelled); }
            catch (YouTubeAuth.Failure | InterruptedException ignored) { }
            T delivered = result;
            main.post(() -> done.accept(cancelled.getAsBoolean() ? null : delivered));
        });
    }

    void runChannelSubscriptionWrite(YouTubeAuth.Identity identity, VideoAccountClient.SubscriptionWrite write,
                                     VideoWork<VideoAccountClient.ChannelSubscription> work,
                                     Consumer<VideoAccountClient.ChannelSubscription> done) {
        long owner = watchAccountEpoch;
        runVideoAction(identity, write::launcherCancelled, true, work, result -> {
            done.accept(result); // Only the still-current card or player may display confirmation.
            if (owner == watchAccountEpoch && selected == identity && (write.wasAdmitted() || result != null)) {
                // Refresh from the provider even when an admitted request's outcome is unknown.
                // The active rail is reconciled independently of the launching view and its filter.
                subscriptionActionRevision++;
                subscriptionCatalogDirty = true;
                if (subscriptionsVisible) refreshSubscriptions();
            }
        });
    }

    private <T> void renewForVideoAction(YouTubeAuth.Identity identity, BooleanSupplier retired,
                                         YouTubeAuth.Session snapshot, VideoWork<T> work, Consumer<T> done) {
        // Do not take over an existing credential/feed operation. Keep feed dispatch and identity
        // switching gated during renewal, just as during their own durable credential writes.
        if (pending != null || loading || homeLoading || subscriptionsLoading) {
            main.post(() -> done.accept(null));
            return;
        }
        loading = true;
        boolean needsStorage = persistSelection;
        run(Retry.HISTORY, true, generation -> {
            current(generation);
            if (retired.getAsBoolean()) return new Refreshed(null, false);
            if (needsStorage) return new Refreshed(snapshot,
                    trySave(new YouTubeLoginStore.Saved(snapshot.refreshToken(), true, identity.pageId()), false));
            YouTubeAuth.Session active = snapshot;
            try {
                if (snapshot.expiresAtMs() <= System.currentTimeMillis() + 60_000)
                    active = api.refresh(snapshot.refreshToken());
            } catch (YouTubeAuth.Failure | InterruptedException ignored) {
                return new Refreshed(null, false);
            }
            // Once refresh was dispatched, persist any rotated grant even if its picker closed.
            boolean mustSave = !snapshot.refreshToken().equals(active.refreshToken());
            return new Refreshed(active, !mustSave
                    || trySave(new YouTubeLoginStore.Saved(active.refreshToken(), true, identity.pageId()), true));
        }, renewed -> {
            loading = false;
            finishOnClose = false;
            if (renewed.session() != null) {
                session = renewed.session();
                persistSelection = !renewed.stored();
            }
            if (!renewed.stored() || retired.getAsBoolean()) done.accept(null);
            else runVideoAction(identity, retired, false, work, done);
        });
    }

    void ensureHome() {
        if (hasSelectionSaveError()) return;
        if (!homeLoaded && !homeFailed) refreshHome();
    }

    boolean hasSelectionSaveError() {
        return screen == Screen.ERROR && retry == Retry.HISTORY && persistSelection;
    }

    void refreshHome() { requestHome(null); }

    void moreHome() { if (homeNext != null) requestHome(homeNext); }

    private void requestHome(String cursor) {
        if (selected == null || session == null || loading || homeLoading || subscriptionsLoading
                || !(screen == Screen.HISTORY || screen == Screen.ERROR && retry == Retry.HISTORY)) return;
        homeLoading = true;
        homeFailed = false;
        var identity = selected;
        withFeedSession(Retry.HOME, active -> run(Retry.HOME, owner -> api.homePage(active, identity, cursor), page -> {
            var shelves = new ArrayList<>(cursor == null ? Collections.<YouTubeAuth.HomeShelf>emptyList() : homeShelves);
            if (cursor == null) homePages.clear();
            else homePages.add(cursor);
            for (var shelf : page.shelves()) {
                if (shelves.size() >= 24) break;
                shelves.add(shelf);
            }
            homeShelves = Collections.unmodifiableList(shelves);
            homeNext = shelves.size() < 24 && homePages.size() < 8 && !homePages.contains(page.next()) ? page.next() : null;
            homeLoaded = true;
            homeLoading = false;
            redrawHome();
        }));
        redrawHome();
    }

    private void clearHome() {
        homeShelves = Collections.emptyList();
        homeNext = null;
        homePages.clear();
        homeLoading = homeLoaded = homeFailed = false;
    }

    void showSubscriptions(boolean visible, boolean leaveTab) {
        if (!visible && subscriptionsVisible) retireSubscriptionRequest();
        subscriptionsVisible = visible;
        if (leaveTab) clearSubscriptions();
    }

    private void retireSubscriptionRequest() {
        subscriptionsRoute++;
        // Credential rotation and its vault replacement cannot be interrupted by a tab change.
        if (!subscriptionsLoading || pending == null || finishOnClose) return;
        generation++;
        pending.cancel(true);
        pending = null;
        subscriptionsLoading = false;
    }

    void ensureSubscriptions() {
        if (!subscriptionsFailed && (subscriptionCatalogDirty || subscriptions.videos() == null)) loadSubscriptions(false);
    }

    void selectSubscription(YouTubeAuth.SubscriptionChannel channel) {
        if (!subscriptionsVisible || channel == subscriptionChannel
                || channel != null && (channel.reload() == null || subscriptionChannels.stream().noneMatch(c -> c == channel))) return;
        retireSubscriptionRequest();
        subscriptionChannel = channel;
        subscriptions.clear();
        subscriptionsFailed = subscriptionsAppendFailed = false;
        redrawHome();
    }

    void refreshSubscriptions() { loadSubscriptions(false); }

    void moreSubscriptions() { if (subscriptions.next() != null) loadSubscriptions(true); }

    private void loadSubscriptions(boolean append) {
        if (!subscriptionsVisible || selected == null || session == null || loading || homeLoading || subscriptionsLoading
                || !(screen == Screen.HISTORY || screen == Screen.ERROR && retry == Retry.HISTORY && !persistSelection)) return;
        if (append && subscriptionCatalogDirty) return;
        String reload = subscriptionChannel == null ? null : subscriptionChannel.reload();
        String cursor = append ? subscriptions.next() : reload;
        String target = append ? subscriptions.target() : null;
        long route = subscriptionsRoute;
        long revision = subscriptionActionRevision;
        boolean reconcile = !append && subscriptionCatalogDirty;
        var identity = selected;
        subscriptionsLoading = true;
        subscriptionsFailed = false;
        subscriptionsAppend = append;
        withFeedSession(Retry.SUBSCRIPTIONS, active -> {
            if (route != subscriptionsRoute || !subscriptionsVisible) {
                subscriptionsLoading = false;
                redrawHome();
                return;
            }
            run(Retry.SUBSCRIPTIONS, owner -> {
                if (!reconcile) return new SubscriptionView(api.subscriptionsPage(active, identity, cursor, target), null, null);
                var aggregate = api.subscriptionsPage(active, identity, null, null);
                YouTubeAuth.SubscriptionChannel retained = null;
                if (reload != null) for (var channel : aggregate.channels()) {
                    if (!reload.equals(channel.reload())) continue;
                    if (retained != null) { retained = null; break; } // An ambiguous filter cannot be retained.
                    retained = channel;
                }
                current(owner);
                var page = retained == null ? aggregate : api.subscriptionsPage(active, identity, retained.reload(), null);
                return new SubscriptionView(page, aggregate.channels(), retained);
            }, view -> {
                var result = view.page();
                if (reconcile) {
                    subscriptionChannels = view.channels();
                    subscriptionChannel = view.filter();
                    if (subscriptionActionRevision == revision) subscriptionCatalogDirty = false;
                } else if (!append && reload == null) subscriptionChannels = result.channels();
                String updatedReload = subscriptionChannel == null ? null : subscriptionChannel.reload();
                String next = Objects.equals(updatedReload, result.next()) ? null : result.next();
                subscriptions.accept(append ? cursor : null, new YouTubeAuth.HistoryPage(result.videos(), next, result.target()));
                subscriptionsLoading = subscriptionsAppendFailed = false;
                redrawHome();
            });
        });
        redrawHome();
    }

    private void clearSubscriptions() {
        subscriptions.clear();
        subscriptionChannels = Collections.emptyList();
        subscriptionChannel = null;
        subscriptionCatalogDirty = false;
        subscriptionsFailed = subscriptionsAppendFailed = false;
    }

    private record SubscriptionView(YouTubeAuth.SubscriptionsPage page, List<YouTubeAuth.SubscriptionChannel> channels,
                                    YouTubeAuth.SubscriptionChannel filter) { }

    private void readHistory(YouTubeAuth.Session active, YouTubeAuth.Identity identity, String cursor) {
        String target = cursor == null ? null : history.target();
        run(Retry.HISTORY, owner -> {
            try { return api.historyPage(active, identity, cursor, target); }
            catch (YouTubeAuth.Failure failure) {
                // A browse denial isn't evidence that the refresh grant is invalid.
                if (failure.problem == YouTubeAuth.Problem.AUTH_REQUIRED) return null;
                throw failure;
            }
        }, result -> {
            if (result == null) {
                // Renew the access token on an explicit retry, without deleting the saved grant.
                session = new YouTubeAuth.Session(active.accessToken(), active.refreshToken(), 0);
                error(Retry.HISTORY, R.string.auth_history_denied);
                return;
            }
            loading = false;
            history.accept(cursor, result);
            historyAppendFailed = false;
            show(Screen.HISTORY);
        });
    }

    private void clearHistory() {
        history.clear();
        historyStatus = 0;
        historyAppendFailed = false;
    }

    void cancel() {
        if (saved && screen == Screen.CHOOSE && hasSelection) {
            // The last confirmed identity was not changed by opening the chooser.
            show(Screen.HISTORY);
            return;
        }
        if (saved || screen == Screen.RESTORE || retry == Retry.RESTORE || retry == Retry.SIGN_OUT) {
            signOut();
            return;
        }
        invalidate();
        clearMemory();
        show(Screen.WELCOME);
    }

    void signOut() {
        if (clearing) return;
        invalidate();
        clearMemory();
        clearing = true;
        show(Screen.RESTORE);
        run(Retry.SIGN_OUT, true, owner -> {
            if (!PENDING_ROTATIONS.isEmpty()) {
                try { PENDING_ROTATIONS.remove(credentialScope()); }
                catch (YouTubeLoginStore.Failure ignored) { /* Still revoke the encrypted login. */ }
            }
            store.clear();
            return null;
        }, ignored -> {
            clearing = false;
            show(Screen.WELCOME);
        });
    }

    void retry() {
        if (screen != Screen.ERROR || homeLoading || subscriptionsLoading) return;
        switch (retry) {
            case BEGIN -> begin();
            case RESTORE -> restore();
            case ACCOUNTS -> listAccounts(restoreChoice);
            case HISTORY -> {
                if (persistSelection) saveSelection();
                else reloadHistory();
            }
            case HOME -> refreshHome();
            case SUBSCRIPTIONS -> refreshSubscriptions();
            case SIGN_OUT -> signOut();
        }
    }

    private void clearMemory() {
        authorization = null;
        session = null;
        identities = Collections.emptyList();
        selected = null;
        restoreChoice = null;
        pendingRestore = null;
        clearHistory();
        clearHome();
        clearSubscriptions();
        resetHistorySearch();
        hasSelection = false;
        persistSelection = false;
        saved = false;
        loading = false;
    }

    void resetHistorySearch() {
        historySearchOpen = false;
        historyQuery = "";
        historyBrowseOffset = 0;
    }

    Long playbackPosition(String id) {
        return playbackPositions.get(id);
    }

    void rememberPlaybackPosition(YouTubeAuth.Identity owner, String id, long position) {
        if (owner == null || owner != selected) return;
        playbackPositions.put(id, position);
        if (playbackPositions.size() > MAX_PLAYBACK_POSITIONS)
            playbackPositions.remove(playbackPositions.keySet().iterator().next());
    }

    private void invalidate() {
        playbackPositions.clear();
        watchAccountEpoch++;
        generation++;
        if (pending != null) pending.cancel(true);
        pending = null;
        finishOnClose = false;
        subscriptionsLoading = false;
        main.removeCallbacks(expiry);
    }

    private void current(long owner) throws InterruptedException {
        if (generation != owner || Thread.currentThread().isInterrupted()) throw new InterruptedException();
    }

    private interface Work<T> { T run(long owner) throws YouTubeAuth.Failure, YouTubeLoginStore.Failure, InterruptedException; }
    private <T> void run(Retry recovery, Work<T> action, Consumer<T> done) {
        run(recovery, false, action, done);
    }

    private <T> void run(Retry recovery, boolean durable, Work<T> action, Consumer<T> done) {
        long owner = ++generation;
        finishOnClose = durable;
        pending = WORK.submit(() -> {
            try {
                if (!durable) current(owner);
                T result = action.run(owner);
                main.post(() -> { if (generation == owner) { pending = null; done.accept(result); } });
            } catch (InterruptedException ignored) {
                Thread.currentThread().interrupt();
            } catch (YouTubeAuth.Failure failure) {
                main.post(() -> { if (generation == owner) handleFailure(recovery, failure); });
            } catch (YouTubeLoginStore.Failure failure) {
                main.post(() -> { if (generation == owner) error(recovery, R.string.auth_storage_error); });
            }
        });
    }

    private void handleFailure(Retry recovery, YouTubeAuth.Failure failure) {
        var problem = failure.problem;
        if (problem == YouTubeAuth.Problem.REFRESH_GRANT_REJECTED) {
            signOut();
            return;
        }
        if ((recovery == Retry.HOME || recovery == Retry.SUBSCRIPTIONS) && problem == YouTubeAuth.Problem.AUTH_REQUIRED) {
            session = new YouTubeAuth.Session(session.accessToken(), session.refreshToken(), 0);
        }
        int text = switch (problem) {
            case EXPIRED -> R.string.auth_expired;
            case DECLINED -> R.string.auth_declined;
            case AUTH_REQUIRED, REFRESH_GRANT_REJECTED -> R.string.auth_rejected;
            case HISTORY_DENIED -> R.string.auth_history_denied;
            case NETWORK, POLL_TRANSIENT, BROWSE_BACKOFF -> switch (screen) {
                case WAITING -> R.string.auth_approval_connection_error;
                case ACCOUNTS -> R.string.auth_identity_connection_error;
                default -> R.string.auth_network_error;
            };
            case INVALID_RESPONSE -> R.string.auth_response_error;
        };
        var diagnostic = text == R.string.auth_approval_connection_error ? failure.approvalDiagnostic : null;
        if (screen == Screen.WAITING && automaticApproval && text == R.string.auth_approval_connection_error
                && authorization != null && authorization.expiresAtMs() > System.currentTimeMillis()) {
            pending = null;
            approvalDiagnostic = diagnostic;
            message = text;
            show(Screen.APPROVAL);
            return;
        }
        error(recovery, text, diagnostic);
    }

    private void error(Retry recovery, int text) {
        error(recovery, text, null);
    }

    private void error(Retry recovery, int text, YouTubeAuth.ApprovalDiagnostic diagnostic) {
        if (recovery == Retry.SUBSCRIPTIONS) {
            pending = null;
            finishOnClose = false;
            subscriptionsLoading = false;
            if (subscriptionsVisible) {
                subscriptionsFailed = true;
                subscriptionsAppendFailed |= subscriptionsAppend;
            }
            redrawHome();
            return;
        }
        if (recovery == Retry.HOME) {
            pending = null;
            finishOnClose = false;
            homeLoading = false;
            homeFailed = true;
            redrawHome();
            return;
        }
        if (recovery == Retry.HISTORY && history.videos() != null) {
            loading = false;
            pending = null;
            finishOnClose = false;
            boolean appendFailed = historyOperation == HistoryOperation.OLDER;
            // A failed refresh keeps the old cursor, including its explicit retry requirement.
            historyAppendFailed |= appendFailed;
            historyStatus = text == R.string.auth_storage_error ? text : appendFailed
                    ? R.string.auth_history_older_failed : R.string.auth_history_refresh_failed;
            show(Screen.HISTORY);
            return;
        }
        authorization = null;
        main.removeCallbacks(expiry);
        loading = false;
        if (recovery == Retry.SIGN_OUT) clearing = false;
        retry = recovery;
        message = text;
        approvalDiagnostic = diagnostic;
        show(Screen.ERROR);
    }

    private void show(Screen next) {
        screen = next;
        if (next != Screen.ERROR) {
            retry = null;
            if (next != Screen.APPROVAL) {
                approvalDiagnostic = null;
                message = 0;
            }
        }
        redraw();
    }

    private void redraw() { if (observer != null) observer.run(); }
    private void redrawHome() { if (homeObserver != null) homeObserver.run(); }

    @Override protected void onCleared() {
        detach();
        watchAccountEpoch++;
        // Close drops UI results, not an ordered credential mutation. Explicit sign-out still
        // cancels the current operation and queues its clear after any already-running save.
        if (finishOnClose) {
            generation++;
            pending = null;
            main.removeCallbacks(expiry);
        } else invalidate();
        clearMemory();
    }
}
