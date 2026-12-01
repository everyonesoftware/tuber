using YourTube.Core;

namespace YourTube.App;

internal sealed partial class SessionController
{
    private readonly SemaphoreSlim videoActionGate = new(1);

    public Task<VideoAccountState?> GetVideoAccountStateAsync(string videoId, CancellationToken cancellationToken = default) =>
        RunVideoAccountActionAsync(videoId, null, null, cancellationToken);

    public Task<VideoAccountState?> GetVideoAccountStateAsync(string videoId, VideoAccountAction action, CancellationToken cancellationToken = default) =>
        RunVideoAccountActionAsync(videoId, action, null, cancellationToken);

    public Task<VideoAccountState?> SetVideoAccountActionAsync(string videoId, VideoAccountAction action, bool enabled, CancellationToken cancellationToken = default) =>
        RunVideoAccountActionAsync(videoId, action, enabled, cancellationToken);

    private async Task<VideoAccountState?> RunVideoAccountActionAsync(string videoId, VideoAccountAction? action,
        bool? enabled, CancellationToken playbackToken)
    {
        var owner = epoch.Snapshot();
        if (SelectedAccount is not { } account || BrowserPolicy.VideoUri(videoId) is null) return null;
        bool Retired() => owner.Token.IsCancellationRequested || playbackToken.IsCancellationRequested ||
            Phase != SessionPhase.SignedIn || View == BrowseView.Settings || !ReferenceEquals(account, SelectedAccount);
        if (Retired()) return null;

        using var lifetime = CancellationTokenSource.CreateLinkedTokenSource(owner.Token, playbackToken);
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(lifetime.Token);
        deadline.CancelAfter(TimeSpan.FromSeconds(15));
        var ct = deadline.Token;
        bool entered = false;
        try
        {
            await videoActionGate.WaitAsync(ct);
            entered = true;
            var current = await EnsureFreshAsync((owner.Id, ct)).WaitAsync(ct);
            ct.ThrowIfCancellationRequested();
            if (current is null || Retired()) return null;

            if (action is not { } requested)
            {
                // Core has its own shared read deadline so a slow endpoint cannot erase its healthy sibling.
                var initial = await api.GetVideoAccountStateAsync(current, account, videoId, lifetime.Token).WaitAsync(lifetime.Token);
                return Retired() ? null : initial;
            }

            var previous = await api.GetVideoAccountValueAsync(current, account, videoId, requested, ct).WaitAsync(ct);
            ct.ThrowIfCancellationRequested();
            if (Retired()) return null;
            if (enabled is not { } desired) return StateFor(requested, previous);
            if (previous is null)
                throw new YouTubeException("video_action_unavailable", "YouTube did not provide this video’s account status.");
            if (previous == desired) return StateFor(requested, previous);

            Task? write = null;
            try
            {
                if (!epoch.Commit(owner.Id, () =>
                {
                    ct.ThrowIfCancellationRequested();
                    if (!Retired()) write = api.SetVideoAccountActionAsync(current, account, videoId, requested, desired, ct);
                }) || write is null) return null;
                await write;
            }
            catch (YouTubeException) when (!ct.IsCancellationRequested)
            {
                // The server may have applied a write even when its response was lost. Read back; never replay it.
            }

            ct.ThrowIfCancellationRequested();
            var observed = await api.GetVideoAccountValueAsync(current, account, videoId, requested, ct).WaitAsync(ct);
            ct.ThrowIfCancellationRequested();
            if (Retired()) return null;
            if (observed != desired)
                throw new YouTubeException("video_action_unconfirmed", "YouTube did not confirm the change. Check the status before trying again.");
            return StateFor(requested, observed);
        }
        catch (Exception) when (Retired()) { return null; }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw new YouTubeException("video_action_timeout", "YouTube account actions timed out. Check the status before trying again.");
        }
        catch (Exception error) when (IsIdentityStorageFailure(error))
        {
            throw new YouTubeException("video_action_account", "YourTube could not access the selected account.");
        }
        finally { if (entered) videoActionGate.Release(); }
    }

    private static VideoAccountState StateFor(VideoAccountAction action, bool? value) =>
        action == VideoAccountAction.Like ? new(value, null) : new(null, value);
}
