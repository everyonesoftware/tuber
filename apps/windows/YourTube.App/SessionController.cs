using System.Security.Cryptography;
using System.Text;
using YourTube.Core;

namespace YourTube.App;

internal interface ITokenStore
{
    string? Load();
    void Save(string refreshToken);
    bool Rotate(string expected, string replacement) { Save(replacement); return true; }
    string? LoadAccountSelection();
    void SaveAccountSelection(string selection);
    bool TrySaveAccountSelection(string expected, string selection)
    {
        if (Load() != expected) return false;
        SaveAccountSelection(selection);
        return true;
    }
    void Clear();
    bool ClearIfMatches(string expected)
    {
        if (Load() != expected) return false;
        Clear();
        return true;
    }
}

internal interface IYouTubeApi
{
    Task<DeviceAuthorization> BeginSignInAsync(string deviceId, CancellationToken cancellationToken);
    Task<YouTubeSession> CompleteSignInAsync(DeviceAuthorization authorization, CancellationToken cancellationToken);
    Task<YouTubeSession> RefreshSessionAsync(string refreshToken, CancellationToken cancellationToken);
    Task<IReadOnlyList<YouTubeAccount>> GetAccountsAsync(YouTubeSession session, CancellationToken cancellationToken);
    Task<HistoryPage> GetHistoryAsync(YouTubeSession session, YouTubeAccount account, string? continuation, CancellationToken cancellationToken);
    Task<SubscriptionsPage> GetSubscriptionsAsync(YouTubeSession session, YouTubeAccount account, string? continuation, CancellationToken cancellationToken);
    Task<SubscriptionsPage> GetSubscriptionChannelAsync(YouTubeSession session, YouTubeAccount account, SubscribedChannel channel, string? continuation, CancellationToken cancellationToken);
    Task<VideoChannelSubscription?> GetVideoChannelSubscriptionAsync(YouTubeSession session, YouTubeAccount account, string videoId, CancellationToken cancellationToken);
    Task SetChannelSubscriptionAsync(YouTubeSession session, YouTubeAccount account, VideoChannelSubscription channel, bool subscribed, CancellationToken cancellationToken);
    Task<VideoAccountState> GetVideoAccountStateAsync(YouTubeSession session, YouTubeAccount account, string videoId, CancellationToken cancellationToken);
    Task<bool?> GetVideoAccountValueAsync(YouTubeSession session, YouTubeAccount account, string videoId, VideoAccountAction action, CancellationToken cancellationToken);
    Task SetVideoAccountActionAsync(YouTubeSession session, YouTubeAccount account, string videoId, VideoAccountAction action, bool enabled, CancellationToken cancellationToken);
    Task<IReadOnlyList<SavedList>> GetSavedListsAsync(YouTubeSession session, YouTubeAccount account, string videoId, CancellationToken cancellationToken);
    Task SetSavedListMembershipAsync(YouTubeSession session, YouTubeAccount account, string videoId, string listId, bool enabled, CancellationToken cancellationToken);
    Task<string> CreateSavedListAsync(YouTubeSession session, YouTubeAccount account, string videoId, string title, SavedListVisibility visibility, CancellationToken cancellationToken);
    Task<HistoryPage> GetLikedVideosAsync(YouTubeSession session, YouTubeAccount account, string? continuation, CancellationToken cancellationToken);
    Task<SavedListsPage> GetSavedListsPageAsync(YouTubeSession session, YouTubeAccount account, string? continuation, CancellationToken cancellationToken);
    Task<HistoryPage> GetSavedListVideosAsync(YouTubeSession session, YouTubeAccount account, SavedListSummary list, string? continuation, CancellationToken cancellationToken);
    Task<HomePage> GetHomeAsync(YouTubeSession session, YouTubeAccount account, string? continuation, CancellationToken cancellationToken);
    Task<YouTubeClient.WatchRecord> RecordWatchStartAsync(YouTubeSession session, YouTubeAccount account, string videoId, TimeSpan duration, TimeSpan position, CancellationToken cancellationToken);
    Task RecordWatchProgressAsync(YouTubeSession session, YouTubeAccount account, YouTubeClient.WatchRecord record, TimeSpan start, TimeSpan end, CancellationToken cancellationToken);
    Task<WatchLookupComparison> CompareWatchLookupsAsync(YouTubeSession session, YouTubeAccount account, string videoId, CancellationToken cancellationToken);
}

internal enum SessionPhase { Restoring, SignedOut, Authorizing, SignedIn }

internal sealed partial class SessionController
{
    private readonly IYouTubeApi api;
    private readonly ITokenStore legacyStore;
    private ITokenStore store;
    private readonly string deviceId;
    private readonly ILoginDirectory? loginDirectory;

    public SessionController(IYouTubeApi api, ITokenStore store, string deviceId, ILoginDirectory? loginDirectory = null)
    {
        this.api = api;
        this.store = legacyStore = store;
        this.deviceId = deviceId;
        this.loginDirectory = loginDirectory;
    }

    public SessionPhase Phase { get; private set; } = SessionPhase.Restoring;
    public bool Busy { get; private set; }
    public string Status { get; private set; } = "Restoring your session…";
    public DeviceAuthorization? Authorization { get; private set; }
    public IReadOnlyList<YouTubeAccount> Accounts { get; private set; } = [];
    public YouTubeAccount? SelectedAccount { get; private set; }
    public IReadOnlyList<HistoryVideo> Videos { get; private set; } = [];
    public IReadOnlyList<SavedListSummary> SavedLists { get; private set; } = [];
    public SavedListSummary? SelectedSavedList { get; private set; }
    private (string? Cursor, string[] Consumed, bool AppendFailed, string Status) savedListIndex;
    public IReadOnlyList<SubscribedChannel> Channels { get; private set; } = [];
    public SubscribedChannel? SelectedSubscriptionChannel { get; private set; }
    public IReadOnlyList<HomeShelf> HomeShelves { get; private set; } = [];
    public bool Appending { get; private set; }
    public bool AppendFailed { get; private set; }
    public BrowseView View { get; private set; } = BrowseView.Home;
    public bool CanPlayFeed => Phase == SessionPhase.SignedIn && View != BrowseView.Settings &&
        (View != BrowseView.SavedLists || SelectedSavedList is not null) && (!Busy || Appending);
    public async Task NavigateAsync(BrowseView view)
    {
        if (Phase != SessionPhase.SignedIn || View == view) return;
        var op = epoch.Begin();
        epoch.Commit(op.Id, () => { View = view; ClearFeed(); Busy = false; Status = view == BrowseView.Settings ? "Settings" : "Choose an account to load this view."; Changed?.Invoke(); });
        if (view != BrowseView.Settings && SelectedAccount is not null)
            await FetchHistoryAsync(SelectedAccount, append: false, switching: false);
    }
    public string? Continuation { get; private set; }
    public event Action? Changed;
    public Func<DateTimeOffset> UtcNow { get; set; } = () => DateTimeOffset.UtcNow;
    private readonly RequestEpoch epoch = new();
    private YouTubeSession? session;
    private string? restoringToken;
    private readonly SemaphoreSlim watchGate = new(1);
    private readonly SemaphoreSlim refreshGate = new(1);
    private readonly HashSet<string> consumedCursors = new(StringComparer.Ordinal);
    private bool subscriptionProgressAttempted;
    private IReadOnlyDictionary<string, int>? subscriptionProgress;
    private (long Epoch, Task<IReadOnlyDictionary<string, int>?> Result)? resumeLookup;

    public Task InitializeAsync() => RestoreAsync(null, BrowseView.Home);

    private async Task RestoreAsync(IReadOnlyList<string>? targets, BrowseView view, bool tryRemaining = false)
    {
        var op = epoch.Begin();
        void SetRestoring()
        {
            ClearPrivateState(); View = view; Busy = true; Phase = SessionPhase.Restoring; Status = "Restoring your session…";
        }
        epoch.Commit(op.Id, () => { SetRestoring(); Changed?.Invoke(); });
        try
        {
            IReadOnlyList<string?> candidates = [null];
            if (loginDirectory is not null)
            {
                if (!epoch.Commit(op.Id, () =>
                {
                    var previous = SavedLogins;
                    SavedLogins = loginDirectory.LoadLogins().Select(login => !CanRestoreLogin(login)
                        ? login with { RemovalPending = true, AvatarUri = null }
                        : login with { AvatarUri = previous.FirstOrDefault(saved => saved.Id == login.Id &&
                            (saved.Label == login.Label || SavedLogin.NormalizeLabel(saved.Label) == login.Label))?.AvatarUri })
                        .ToArray();
                    var available = SavedLogins.Where(CanRestoreLogin).Select(login => login.Id).ToHashSet(StringComparer.Ordinal);
                    candidates = targets is null
                        ? SavedLogins.Where(CanRestoreLogin).Take(1).Select(login => login.Id).ToArray()
                        : targets.Where(available.Contains).ToArray();
                })) return;
            }

            foreach (var candidate in candidates)
            {
                if (!epoch.Commit(op.Id, () =>
                {
                    SetRestoring();
                    ActiveLoginId = candidate;
                    store = candidate is null ? legacyStore : loginDirectory!.Open(candidate);
                })) return;
                try
                {
                    if (await RestoreCandidateAsync(op, view, tryRemaining)) return;
                    if (!epoch.Commit(op.Id, () =>
                        SavedLogins = SavedLogins.Where(login => login.Id != candidate).ToArray())) return;
                    if (!tryRemaining) break;
                }
                catch (YouTubeException error) when (tryRemaining && error.Code == "refresh_grant_rejected")
                {
                    // A changed credential or failed removal is not a confirmed rejection of the saved login.
                    if (!Fail(op.Id, error)) return;
                }
            }
            epoch.Commit(op.Id, () =>
            {
                ClearPrivateState();
                Status = "Sign in to load your YouTube feeds.";
            });
        }
        catch (Exception error) { Fail(op.Id, error); }
        finally { Finish(op.Id); }
    }

    // False means no credential was found. Cancellation invalidates the epoch and retires the whole walk.
    private async Task<bool> RestoreCandidateAsync((long Id, CancellationToken Token) op, BrowseView view, bool tryRemaining)
    {
        var restored = await EnsureFreshAsync(op, restore: true);
        if (restored is null) return false;
        restored = await EnsureFreshAsync(op);
        if (restored is null) return true;
        var accounts = await api.GetAccountsAsync(restored, op.Token);
        YouTubeAccount? remembered = null;
        if (!epoch.Commit(op.Id, () =>
        {
            var selection = ReadSelection(restored.RefreshToken);
            if (selection is not null)
            {
                var matches = accounts.Where(account => IdentityPreferences.Key(account) == selection).Take(2).ToArray();
                if (matches.Length == 1) remembered = matches[0];
            }
            Accounts = accounts;
            if (ActiveLoginId is not null)
            {
                Identities = IdentityPreferences.FromSaved(accounts, selection);
                remembered = Identities.Default;
            }
            SelectedAccount = remembered;
            RememberLogin(LoginLabelIdentity(accounts));
            if (!tryRemaining) Phase = SessionPhase.SignedIn;
            Status = accounts.Count == 0 ? "No accounts returned. Sign out to try another login." : "Choose an account to load this view.";
        })) return true;
        if (remembered is not null && view != BrowseView.Settings)
        {
            try { await FetchHistoryAsync(remembered, append: false, switching: false, restoring: op, propagateRestoreFailure: tryRemaining); }
            catch (YouTubeException error) when (tryRemaining && error.Code is not ("refresh_grant_rejected" or "saved_login_changed"))
            {
                // The authorization was validated. A feed-specific failure does
                // not invalidate the saved login or justify falling through to another.
                epoch.Commit(op.Id, () => Status = error.Message);
            }
        }
        if (tryRemaining) epoch.Commit(op.Id, () => Phase = SessionPhase.SignedIn);
        return true;
    }

    private bool Fail(long id, Exception error)
    {
        bool removed = false;
        epoch.Commit(id, () =>
        {
            Authorization = null;
            if (error is OperationCanceledException)
            {
                if (Phase is SessionPhase.Restoring or SessionPhase.Authorizing) ClearPrivateState();
                Status = "The operation was interrupted. Retry, or sign out to clear the saved login.";
                return;
            }
            if (error is YouTubeException { Code: "refresh_grant_rejected" } ||
                loginDirectory is null && error is YouTubeException { Code: "auth_required" })
            {
                var expiredLogin = ActiveLoginId;
                var expiredToken = session?.RefreshToken ?? restoringToken;
                ClearPrivateState();
                try
                {
                    if (loginDirectory is null) store.Clear();
                    else if (expiredLogin is not null && expiredToken is not null)
                    {
                        removed = RemoveExpiredLogin(expiredLogin, expiredToken);
                        if (!removed)
                        {
                            Status = "This saved login changed. Retry saved login to continue.";
                            return;
                        }
                    }
                }
                catch (LoginRemovalPendingException) { Status = "This login is signed out. Try Sign out again to finish removing it from Windows."; return; }
                catch { Status = "The login expired, but Windows could not remove the saved credential. Try Sign out again."; return; }
            }
            else if (Phase is SessionPhase.Restoring or SessionPhase.Authorizing || error is YouTubeException { Code: "saved_login_changed" })
                ClearPrivateState();
            Status = error is YouTubeException safe ? safe.Message : "This operation could not be completed. Check your connection or Windows credential storage, then retry.";
        });
        return removed;
    }

    private void Finish(long id) => epoch.Commit(id, () => { Busy = false; Appending = false; Changed?.Invoke(); });
    private void ClearPrivateState()
    {
        session = null; Authorization = null; Accounts = []; SelectedAccount = null; Identities = IdentityPreferences.Empty;
        dirtySubscriptions = null;
        ActiveLoginId = null; addingLogin = false; restoringToken = null;
        ClearFeed(); View = BrowseView.Home; Phase = SessionPhase.SignedOut;
    }
    private void ClearFeed()
    {
        subscriptionProgressAttempted = false;
        subscriptionProgress = null;
        resumeLookup = null;
        Channels = []; HomeShelves = []; SelectedSubscriptionChannel = null;
        SavedLists = []; SelectedSavedList = null; savedListIndex = default;
        ClearVideoPage();
    }
    private void ClearVideoPage()
    {
        consumedCursors.Clear();
        Appending = false;
        AppendFailed = false;
        Videos = []; Continuation = null;
    }
    public async Task SignInAsync()
    {
        if (loginDirectory is not null) { await AddLoginAsync(); return; }
        var op = epoch.Begin();
        epoch.Commit(op.Id, () => { ClearPrivateState(); Busy = true; Phase = SessionPhase.Authorizing; Status = "Requesting a device code…"; Changed?.Invoke(); });
        try
        {
            // Clear a previous stored session before allowing a different login.
            if (!epoch.Commit(op.Id, store.Clear)) return;
            var authorization = await api.BeginSignInAsync(deviceId, op.Token);
            if (!epoch.Commit(op.Id, () => { Authorization = authorization; Status = "Enter this code on the activation page. Waiting for your authorization…"; Changed?.Invoke(); })) return;
            var signedIn = await api.CompleteSignInAsync(authorization, op.Token);
            if (!epoch.Commit(op.Id, () => { store.Save(signedIn.RefreshToken); session = signedIn; Authorization = null; })) return;
            signedIn = await EnsureFreshAsync(op);
            if (signedIn is null) return;
            var accounts = await api.GetAccountsAsync(signedIn, op.Token);
            epoch.Commit(op.Id, () => { Accounts = accounts; Phase = SessionPhase.SignedIn; Status = accounts.Count == 0 ? "No accounts returned. Sign out to try another login." : "Choose an account to load Home."; });
        }
        catch (Exception error) { Fail(op.Id, error); }
        finally { Finish(op.Id); }
    }
    public Task SelectAccountAsync(YouTubeAccount account)
    {
        var selectable = ActiveLoginId is null ? Accounts : Identities.Shown;
        if (View == BrowseView.Settings || Phase != SessionPhase.SignedIn || !selectable.Any(item => ReferenceEquals(item, account))) return Task.CompletedTask;
        return FetchHistoryAsync(account, append: false, switching: true);
    }

    // Qualify even the default owner by the login that supplied the account list.
    private static string SelectionPrefix(string refreshToken) =>
        Convert.ToHexString(SHA256.HashData(Encoding.UTF8.GetBytes(refreshToken))) + ":";

    private string? ReadSelection(string refreshToken)
    {
        var saved = store.LoadAccountSelection();
        var prefix = SelectionPrefix(refreshToken);
        return saved?.StartsWith(prefix, StringComparison.Ordinal) == true ? saved[prefix.Length..] : null;
    }

    private void SaveSelection(YouTubeSession current, YouTubeAccount account) =>
        store.SaveAccountSelection(SelectionPrefix(current.RefreshToken) + IdentityPreferences.Key(account));

    private void CommitRefresh(string previousToken, YouTubeSession fresh)
    {
        var selection = previousToken != fresh.RefreshToken ? ReadSelection(previousToken) : null;
        if (!store.Rotate(previousToken, fresh.RefreshToken))
            throw new YouTubeException("saved_login_changed", "This saved login changed. Retry saved login to continue.");
        if (selection is not null)
        {
            try { store.TrySaveAccountSelection(fresh.RefreshToken, SelectionPrefix(fresh.RefreshToken) + selection); }
            catch (Exception error) when (IsIdentityStorageFailure(error)) { }
        }
        session = fresh;
        restoringToken = null;
    }

    public Task LoadHistoryAsync(bool append = false, CancellationToken historySearch = default)
    {
        if (View == BrowseView.Settings || Busy || Phase != SessionPhase.SignedIn || SelectedAccount is null || (append && Continuation is null)) return Task.CompletedTask;
        if (historySearch.CanBeCanceled && (!append || View != BrowseView.History || historySearch.IsCancellationRequested)) return Task.CompletedTask;
        return FetchHistoryAsync(SelectedAccount, append, switching: false, historySearch: historySearch);
    }

    public Task SelectSubscriptionChannelAsync(SubscribedChannel? channel)
    {
        if (View != BrowseView.Subscriptions || Phase != SessionPhase.SignedIn || SelectedAccount is not { } account ||
            ReferenceEquals(channel, SelectedSubscriptionChannel) ||
            (channel is not null && !Channels.Any(item => ReferenceEquals(item, channel)))) return Task.CompletedTask;
        return FetchHistoryAsync(account, append: false, switching: false, changingSubscription: true, subscriptionChoice: channel);
    }

    public async Task SelectSavedListAsync(SavedListSummary? list)
    {
        if (View != BrowseView.SavedLists || Phase != SessionPhase.SignedIn || SelectedAccount is not { } account ||
            ReferenceEquals(list, SelectedSavedList) || (list is not null && !SavedLists.Any(row => ReferenceEquals(row, list)))) return;

        var op = epoch.Begin();
        if (!epoch.Commit(op.Id, () =>
        {
            if (SelectedSavedList is null)
                savedListIndex = (Continuation, consumedCursors.ToArray(), AppendFailed, Busy ? "" : Status);
            SelectedSavedList = list;
            ClearVideoPage();
            if (list is null)
            {
                Continuation = savedListIndex.Cursor;
                consumedCursors.UnionWith(savedListIndex.Consumed);
                AppendFailed = savedListIndex.AppendFailed;
                Status = savedListIndex.Status;
                savedListIndex = default;
                Busy = false;
                Changed?.Invoke();
            }
        }) || list is null) return;
        try { await FetchHistoryAsync(account, append: false, switching: false, restoring: op); }
        finally { Finish(op.Id); }
    }

    private async Task FetchHistoryAsync(YouTubeAccount account, bool append, bool switching,
        (long Id, CancellationToken Token)? restoring = null, bool changingSubscription = false, SubscribedChannel? subscriptionChoice = null,
        bool propagateRestoreFailure = false, Action<SubscriptionFeedRefresh>? onSubscriptionsReconciled = null,
        CancellationToken historySearch = default)
    {
        var op = restoring ?? epoch.Begin();
        YouTubeSession? captured = null;
        string? continuation = null;
        SubscribedChannel? channel = null;
        SavedListSummary? savedList = null;
        IReadOnlyDictionary<string, int>? progress = null;
        var view = View;
        var previousStatus = Status;
        epoch.Commit(op.Id, () =>
        {
            captured = session;
            if (switching)
            {
                if (captured is not null)
                {
                    if (ActiveLoginId is null) SaveSelection(captured, account);
                    else SeedIdentityDefault(captured, account);
                }
                SelectedAccount = account;
                dirtySubscriptions = null;
                ClearFeed();
            }
            if (changingSubscription)
            {
                SelectedSubscriptionChannel = subscriptionChoice;
                ClearVideoPage();
            }
            channel = SelectedSubscriptionChannel;
            savedList = SelectedSavedList;
            continuation = append ? Continuation : null;
            if (view == BrowseView.Subscriptions)
            {
                if (!append && !changingSubscription)
                {
                    subscriptionProgressAttempted = false;
                    subscriptionProgress = null;
                }
                progress = subscriptionProgress;
            }
            var label = view switch
            {
                BrowseView.Home => "Home videos", BrowseView.Subscriptions => "subscriptions", BrowseView.Likes => "liked videos",
                BrowseView.SavedLists => savedList is null ? "playlists" : "playlist videos", _ => "history"
            };
            Appending = append;
            Busy = true; Status = append ? $"Loading more {label}…" : $"Loading {label}…"; Changed?.Invoke();
        });
        try
        {
            if (captured is null) return;
            captured = await EnsureFreshAsync(op);
            if (captured is null) return;
            historySearch.ThrowIfCancellationRequested();
            if (view == BrowseView.Home)
            {
                var home = await api.GetHomeAsync(captured, account, continuation, op.Token);
                epoch.Commit(op.Id, () =>
                {
                    if (!append || home.Shelves.Count > 0)
                    {
                        HomeShelves = append ? HomeShelves.Concat(home.Shelves).ToArray() : home.Shelves;
                        Videos = HomeShelves.SelectMany(shelf => shelf.Videos).ToArray();
                    }
                    var stopped = SetContinuation(continuation, home.Continuation, home.Shelves.Count > 0);
                    Status = stopped ? "YouTube repeated a Home page. Refresh to try again." : home.Message ?? "";
                });
                return;
            }
            if (view == BrowseView.Subscriptions)
            {
                var aggregate = onSubscriptionsReconciled is not null
                    ? await api.GetSubscriptionsAsync(captured, account, null, op.Token) : null;
                if (aggregate is not null && channel is { } previous)
                {
                    var matching = aggregate.Channels.Where(previous.MatchesRoute).Take(2).ToArray();
                    channel = matching.Length == 1 ? matching[0] : null;
                }
                op.Token.ThrowIfCancellationRequested();
                var subscriptions = channel is null
                    ? aggregate ?? await api.GetSubscriptionsAsync(captured, account, continuation, op.Token)
                    : await api.GetSubscriptionChannelAsync(captured, account, channel, continuation, op.Token);
                op.Token.ThrowIfCancellationRequested();
                if (progress is null && subscriptions.Videos.Any(video => video.PercentWatched is null))
                {
                    // Reserve the visit's prefetch separately from its result. A failed
                    // or canceled prefetch can be retried only by explicit playback.
                    bool prefetch = false;
                    if (!epoch.Commit(op.Id, () =>
                    {
                        prefetch = !subscriptionProgressAttempted;
                        subscriptionProgressAttempted = true;
                    })) return;
                    if (prefetch) progress = await ReadRecentProgressAsync(captured, account, op.Token);
                }
                epoch.Commit(op.Id, () =>
                {
                    subscriptionProgress = progress;
                    if (!append && (aggregate is not null || channel is null))
                    {
                        Channels = (aggregate ?? subscriptions).Channels;
                        if (aggregate is not null) SelectedSubscriptionChannel = channel;
                        if (ReferenceEquals(dirtySubscriptions, account)) dirtySubscriptions = null;
                    }
                    var videos = progress is { Count: > 0 }
                        ? subscriptions.Videos.Select(video => video.PercentWatched is null && progress.TryGetValue(video.VideoId, out var percent)
                            ? video with { PercentWatched = percent } : video).ToArray()
                        : subscriptions.Videos;
                    var added = UpdateVideos(videos, append);
                    var stopped = SetContinuation(continuation, subscriptions.Continuation, added);
                    Status = stopped ? "YouTube repeated a subscription page. Refresh to try again." : subscriptions.Message ?? (Videos.Count == 0 ? "No subscription videos were returned for this account." : "");
                    if (aggregate is not null) onSubscriptionsReconciled?.Invoke(new(op.Id, account, channel));
                });
                return;
            }
            if (view == BrowseView.SavedLists && savedList is null)
            {
                var lists = await api.GetSavedListsPageAsync(captured, account, continuation, op.Token);
                epoch.Commit(op.Id, () =>
                {
                    var before = append ? SavedLists : [];
                    var seen = before.Select(row => row.Id).ToHashSet(StringComparer.Ordinal);
                    var fresh = lists.Lists.Where(row => seen.Add(row.Id)).ToArray();
                    if (!append || fresh.Length > 0) SavedLists = before.Concat(fresh).ToArray();
                    var stopped = SetContinuation(continuation, lists.Continuation, fresh.Length > 0);
                    Status = stopped ? "YouTube repeated a page of playlists. Refresh to try again." : lists.Message ??
                        (SavedLists.Count == 0 ? "No playlists were returned for this account." : "");
                });
                return;
            }
            using var searchPage = historySearch.CanBeCanceled ? CancellationTokenSource.CreateLinkedTokenSource(op.Token, historySearch) : null;
            var page = view switch
            {
                BrowseView.Likes => await api.GetLikedVideosAsync(captured, account, continuation, op.Token),
                BrowseView.SavedLists when savedList is not null => await api.GetSavedListVideosAsync(captured, account, savedList, continuation, op.Token),
                _ => await api.GetHistoryAsync(captured, account, continuation, searchPage?.Token ?? op.Token)
            };
            epoch.Commit(op.Id, () =>
            {
                historySearch.ThrowIfCancellationRequested();
                var added = UpdateVideos(page.Videos, append);
                var stopped = SetContinuation(continuation, page.Continuation, added || historySearch.CanBeCanceled);
                Status = stopped ? "YouTube repeated a video page. Refresh to try again." : page.Message ?? (Videos.Count > 0 ? "" : view switch
                {
                    BrowseView.Likes => "No liked videos yet.",
                    BrowseView.SavedLists => "No videos were returned for this playlist.",
                    _ => "No history cards were returned for this account."
                });
            });
        }
        catch (Exception error) when (!propagateRestoreFailure)
        {
            if (historySearch.IsCancellationRequested && error is not YouTubeException { Code: "refresh_grant_rejected" })
            {
                epoch.Commit(op.Id, () => Status = previousStatus);
                return;
            }
            if (append) epoch.Commit(op.Id, () => AppendFailed = true);
            Fail(op.Id, error);
        }
        finally { if (restoring is null) Finish(op.Id); }
    }

    public async Task<int?> FindRecentProgressAsync(string videoId, CancellationToken cancellationToken)
    {
        if (cancellationToken.IsCancellationRequested || !CanPlayFeed || SelectedAccount is not { } account || session is not { } captured) return null;
        if (View == BrowseView.Subscriptions && subscriptionProgress is { } progress)
            return progress.TryGetValue(videoId, out var supplied) ? supplied : null;
        var op = epoch.Snapshot();
        // Share in-flight work and successful pages, but allow a later selection to retry failures.
        var lookup = resumeLookup is { } existing && existing.Epoch == op.Id &&
            (!existing.Result.IsCompleted || existing.Result is { IsCompletedSuccessfully: true, Result: not null })
            ? existing.Result : ReadRecentProgressAsync(captured, account, op.Token, refreshEpoch: op.Id);
        resumeLookup = (op.Id, lookup);
        try
        {
            var recent = await lookup.WaitAsync(cancellationToken);
            return !cancellationToken.IsCancellationRequested && !op.Token.IsCancellationRequested && ReferenceEquals(account, SelectedAccount) &&
                recent is not null && recent.TryGetValue(videoId, out var percent)
                ? percent : null;
        }
        catch (OperationCanceledException) { return null; }
    }

    private async Task<IReadOnlyDictionary<string, int>?> ReadRecentProgressAsync(
        YouTubeSession captured, YouTubeAccount account, CancellationToken cancellationToken, long? refreshEpoch = null)
    {
        // Optional progress must not hold the feed or playback behind a full History timeout.
        using var budget = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        budget.CancelAfter(TimeSpan.FromSeconds(2));
        var token = budget.Token;
        try
        {
            token.ThrowIfCancellationRequested();
            if (refreshEpoch is long id)
            {
                // Subscription feeds already obtained a fresh session. A standalone resume
                // lookup must fit both refresh and History into the same deadline.
                var fresh = await EnsureFreshAsync((id, token)).WaitAsync(token);
                token.ThrowIfCancellationRequested();
                if (fresh is null || !ReferenceEquals(account, SelectedAccount)) return null;
                captured = fresh;
            }
            var history = await api.GetHistoryAsync(captured, account, null, token).WaitAsync(token);
            token.ThrowIfCancellationRequested();
            var progress = new Dictionary<string, int>(StringComparer.Ordinal);
            foreach (var video in history.Videos)
                if (video.PercentWatched is int percent) progress.TryAdd(video.VideoId, percent);
            return progress;
        }
        catch (YouTubeException) { } // The feed succeeded; missing progress is still unknown.
        catch (OperationCanceledException) when (!cancellationToken.IsCancellationRequested) { }
        catch (Exception) when (refreshEpoch is not null && !cancellationToken.IsCancellationRequested) { } // Optional refresh can also fail in the vault.
        return null;
    }

    private bool UpdateVideos(IReadOnlyList<HistoryVideo> page, bool append)
    {
        var updated = (append ? Videos.Concat(page) : page).DistinctBy(v => v.VideoId).ToArray();
        var added = updated.Length > Videos.Count;
        if (!append || added) Videos = updated;
        return added;
    }

    private bool SetContinuation(string? requested, string? next, bool addedItems)
    {
        if (requested is null) consumedCursors.Clear();
        else consumedCursors.Add(requested);
        var repeated = next is not null && consumedCursors.Contains(next);
        Continuation = repeated || string.IsNullOrWhiteSpace(next) ? null : next;
        // A page that makes no visual progress must not automatically chain into more requests.
        AppendFailed = requested is not null && !addedItems && Continuation is not null;
        return repeated;
    }

    public async Task<string?> TryRecordWatchStartAsync(YouTubeAccount account, string videoId, TimeSpan duration, TimeSpan position, CancellationToken playbackToken = default, Action<YouTubeClient.WatchRecord>? onStarted = null)
    {
        YouTubeClient.WatchRecord? record = null;
        var result = await RunWatchOperationAsync(account, async (fresh, ct) =>
        {
            record = await api.RecordWatchStartAsync(fresh, account, videoId, duration, position, ct);
            return "watch_sent";
        }, playbackToken);
        if (result == "watch_sent" && record is not null && !playbackToken.IsCancellationRequested && ReferenceEquals(account, SelectedAccount))
            onStarted?.Invoke(record);
        return result;
    }

    public Task<string?> TryRecordWatchProgressAsync(YouTubeAccount account, YouTubeClient.WatchRecord record, TimeSpan start, TimeSpan end, CancellationToken playbackToken) =>
        RunWatchOperationAsync(account, async (fresh, ct) =>
        {
            await api.RecordWatchProgressAsync(fresh, account, record, start, end, ct);
            return "watch_progress_sent";
        }, playbackToken);

    public Task<string?> TryCompareWatchLookupsAsync(YouTubeAccount account, string videoId, CancellationToken playbackToken = default) =>
        RunWatchOperationAsync(account, async (fresh, ct) =>
        {
            var result = await api.CompareWatchLookupsAsync(fresh, account, videoId, ct);
            return $"Baseline: {Describe(result.Baseline)}. TV fallback: {Describe(result.Candidate)}.";
        }, playbackToken);

    private static string Describe(WatchLookupResult result) => $"{result.Status}, tracking {(result.TrackingUsable ? "usable" : "not usable")}";

    private async Task<string?> RunWatchOperationAsync(YouTubeAccount account, Func<YouTubeSession, CancellationToken, Task<string>> run, CancellationToken playbackToken)
    {
        bool IsCurrent() => Phase == SessionPhase.SignedIn && !Busy && View != BrowseView.Settings && ReferenceEquals(account, SelectedAccount);
        if (!IsCurrent() || playbackToken.IsCancellationRequested) return null;
        var op = epoch.Snapshot();
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(op.Token, playbackToken);
        deadline.CancelAfter(TimeSpan.FromSeconds(15));
        bool entered = false;
        bool preparingAccount = false;
        bool Retired() => op.Token.IsCancellationRequested || playbackToken.IsCancellationRequested;
        try
        {
            await watchGate.WaitAsync(deadline.Token);
            entered = true;
            deadline.Token.ThrowIfCancellationRequested();
            if (!IsCurrent() || session is null) return null;
            preparingAccount = true;
            var fresh = await EnsureFreshAsync((op.Id, deadline.Token));
            deadline.Token.ThrowIfCancellationRequested();
            if (fresh is null || !IsCurrent()) return null;
            preparingAccount = false;
            var result = await run(fresh, deadline.Token);
            return Retired() ? null : deadline.IsCancellationRequested ? "watch_timed_out" : result;
        }
        catch (Exception) when (Retired()) { return null; }
        catch (Exception) when (preparingAccount) { return "watch_account_failed"; }
        catch (YouTubeException error) { return error.Code; }
        catch (OperationCanceledException) when (deadline.IsCancellationRequested) { return "watch_timed_out"; }
        catch (Exception) { return "watch_failed"; }
        finally { if (entered) watchGate.Release(); }
    }

    private async Task<YouTubeSession?> EnsureFreshAsync((long Id, CancellationToken Token) op, bool restore = false)
    {
        await refreshGate.WaitAsync(op.Token);
        try
        {
            // Read after admission: another operation may already have rotated the token.
            YouTubeSession? current = null;
            string? token = null;
            if (!epoch.Commit(op.Id, () =>
            {
                op.Token.ThrowIfCancellationRequested();
                current = session;
                token = restore ? store.Load() : current?.RefreshToken;
                if (restore) restoringToken = token;
            })) return null;
            op.Token.ThrowIfCancellationRequested();
            if (!restore && current is not null && current.ExpiresAt > UtcNow().AddSeconds(60)) return current;
            if (string.IsNullOrEmpty(token)) return null;

            // Keep the gate until the transport actually settles, even if an optional
            // caller has already stopped waiting on its own deadline.
            var fresh = await api.RefreshSessionAsync(token, op.Token);
            return epoch.Commit(op.Id, () =>
            {
                op.Token.ThrowIfCancellationRequested();
                CommitRefresh(token, fresh);
            }) ? fresh : null;
        }
        finally { refreshGate.Release(); }
    }

    public void SignOut()
    {
        if (loginDirectory is not null)
        {
            if ((ActiveLoginId ?? removalPending.FirstOrDefault()) is { } login) _ = SignOutLoginAsync(login);
            return;
        }
        var op = epoch.Begin();
        epoch.Commit(op.Id, () =>
        {
            ClearPrivateState(); Busy = false; Status = "Signed out on this device.";
            try { store.Clear(); }
            catch { Status = "Signed out, but Windows could not remove the saved login. Try Sign out again."; }
            Changed?.Invoke();
        });
    }
    public void Close()
    {
        var op = epoch.Begin();
        epoch.Commit(op.Id, () =>
        {
            ClearPrivateState();
            SavedLogins = SavedLogins.Select(login => login with { AvatarUri = null }).ToArray();
            Busy = false;
        });
        Changed = null;
    }
    public void Cancel()
    {
        if (loginDirectory is null) { SignOut(); return; }
        var op = epoch.Begin();
        epoch.Commit(op.Id, () =>
        {
            var canceledAdd = addingLogin;
            if (Phase == SessionPhase.Restoring) ClearPrivateState();
            else if (addingLogin) Phase = session is null ? SessionPhase.SignedOut : SessionPhase.SignedIn;
            addingLogin = false; Authorization = null; Busy = false; Appending = false;
            Status = canceledAdd && Phase == SessionPhase.SignedIn
                ? SelectedAccount is null ? "Choose an account to load this view." : ""
                : "Canceled.";
            Changed?.Invoke();
        });
    }
}
