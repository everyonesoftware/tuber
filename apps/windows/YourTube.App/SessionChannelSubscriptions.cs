using YourTube.Core;

namespace YourTube.App;

internal sealed record ChannelSubscriptionOutcome(VideoChannelSubscription? Channel, bool Confirmed);
internal sealed record SubscriptionFeedRefresh(long Generation, YouTubeAccount Account, SubscribedChannel? Channel);

internal sealed partial class SessionController
{
    private readonly SemaphoreSlim subscriptionWriteGate = new(1);
    private YouTubeAccount? dirtySubscriptions;

    public Task<VideoChannelSubscription?> ReadVideoSubscriptionAsync(YouTubeAccount account, string videoId, CancellationToken token) =>
        RunChannelSubscriptionAsync(account, videoId, (fresh, _, ct) => api.GetVideoChannelSubscriptionAsync(fresh, account, videoId, ct), token);

    public Task<ChannelSubscriptionOutcome?> ChangeVideoSubscriptionAsync(YouTubeAccount account, string videoId,
        VideoChannelSubscription expected, bool subscribe, CancellationToken token, Func<bool>? canDispatch = null) =>
        RunChannelSubscriptionAsync<ChannelSubscriptionOutcome>(account, videoId, async (fresh, generation, ct) =>
        {
            await subscriptionWriteGate.WaitAsync(ct);
            try
            {
                ct.ThrowIfCancellationRequested();
                // Re-check after admission and confirmation: the state or owner may have changed since the button rendered.
                var channel = await api.GetVideoChannelSubscriptionAsync(fresh, account, videoId, ct);
                ct.ThrowIfCancellationRequested();
                if (channel is null || channel.ChannelId != expected.ChannelId || canDispatch?.Invoke() == false) return new(null, false);
                if (channel.IsSubscribed == subscribe)
                {
                    // The provider can already match the request while the visible rail still reflects the old state.
                    if (expected.IsSubscribed != subscribe)
                        epoch.Commit(generation, () =>
                        {
                            ct.ThrowIfCancellationRequested();
                            if (ReferenceEquals(account, SelectedAccount)) dirtySubscriptions = account;
                        });
                    return new(channel, true);
                }

                Task? write = null;
                try
                {
                    if (!epoch.Commit(generation, () =>
                    {
                        ct.ThrowIfCancellationRequested();
                        if (!ReferenceEquals(account, SelectedAccount) || canDispatch?.Invoke() == false) return;
                        dirtySubscriptions = account;
                        write = api.SetChannelSubscriptionAsync(fresh, account, channel, subscribe, ct);
                    }) || write is null) return new(null, false);
                    await write;
                }
                catch (YouTubeException) when (!ct.IsCancellationRequested)
                {
                    // A transport or provider error may arrive after a write. Reconcile, never replay it.
                }
                ct.ThrowIfCancellationRequested();
                var observed = await api.GetVideoChannelSubscriptionAsync(fresh, account, videoId, ct);
                if (observed?.ChannelId != expected.ChannelId) return new(null, false);
                return new(observed, observed.IsSubscribed == subscribe);
            }
            finally { subscriptionWriteGate.Release(); }
        }, token);

    private async Task<T?> RunChannelSubscriptionAsync<T>(YouTubeAccount account, string videoId,
        Func<YouTubeSession, long, CancellationToken, Task<T?>> operation, CancellationToken token) where T : class
    {
        bool Eligible() => CanPlayFeed && ReferenceEquals(account, SelectedAccount);
        if (!Eligible() || BrowserPolicy.VideoUri(videoId) is null || token.IsCancellationRequested) return null;
        var op = epoch.Snapshot();
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(op.Token, token);
        deadline.CancelAfter(TimeSpan.FromSeconds(15));
        try
        {
            var fresh = await EnsureFreshAsync((op.Id, deadline.Token));
            deadline.Token.ThrowIfCancellationRequested();
            if (fresh is null || !Eligible()) return null;
            var result = await operation(fresh, op.Id, deadline.Token);
            return deadline.IsCancellationRequested || !Eligible() ? null : result;
        }
        catch (OperationCanceledException) when (deadline.IsCancellationRequested) { return null; }
        catch (YouTubeException) { return null; }
        catch (Exception error) when (IsIdentityStorageFailure(error)) { return null; }
    }

    public bool OwnsSubscriptionRefresh(SubscriptionFeedRefresh snapshot) => View == BrowseView.Subscriptions &&
        ReferenceEquals(SelectedAccount, snapshot.Account) && ReferenceEquals(SelectedSubscriptionChannel, snapshot.Channel) &&
        epoch.Snapshot().Id == snapshot.Generation;

    public async Task<SubscriptionFeedRefresh?> RefreshChangedSubscriptionsAsync(Func<bool>? canStart = null)
    {
        if (Phase != SessionPhase.SignedIn || View != BrowseView.Subscriptions ||
            SelectedAccount is not { } account || !ReferenceEquals(dirtySubscriptions, account)) return null;
        var op = epoch.Snapshot();
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(op.Token);
        deadline.CancelAfter(TimeSpan.FromSeconds(15));
        try
        {
            await subscriptionWriteGate.WaitAsync(deadline.Token);
            subscriptionWriteGate.Release();
            if (!deadline.IsCancellationRequested && View == BrowseView.Subscriptions && ReferenceEquals(SelectedAccount, account) &&
                ReferenceEquals(dirtySubscriptions, account) && (canStart?.Invoke() ?? true))
            {
                SubscriptionFeedRefresh? committed = null;
                await FetchHistoryAsync(account, append: false, switching: false, onSubscriptionsReconciled: snapshot => committed = snapshot);
                return committed is not null && OwnsSubscriptionRefresh(committed) ? committed : null;
            }
        }
        catch (OperationCanceledException) when (deadline.IsCancellationRequested) { }
        return null;
    }
}
