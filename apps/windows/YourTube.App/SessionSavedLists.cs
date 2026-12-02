using YourTube.Core;

namespace YourTube.App;

internal sealed partial class SessionController
{
    private readonly SemaphoreSlim savedListGate = new(1);

    public Task<IReadOnlyList<SavedList>?> GetSavedListsAsync(string videoId, CancellationToken cancellationToken = default) =>
        RunSavedListOperationAsync(videoId, async (session, account, _, _, ct) => await ReadSavedListsAsync(session, account, videoId, ct), cancellationToken);

    public Task<IReadOnlyList<SavedList>?> SetSavedListMembershipAsync(string videoId, string listId, bool enabled,
        CancellationToken cancellationToken = default) => RunSavedListOperationAsync(videoId, async (session, account, owner, active, ct) =>
        {
            var before = await ReadSavedListsAsync(session, account, videoId, ct);
            if (!active()) return null;
            var previous = before.FirstOrDefault(row => row.Id == listId)?.ContainsVideo;
            if (previous is null)
                throw new YouTubeException("saved_list_unavailable", "YouTube did not provide this playlist’s status. Refresh the playlist before trying again.");
            if (previous == enabled) return before;

            var write = DispatchSavedListWrite(owner, active, ct, () => api.SetSavedListMembershipAsync(session, account, videoId, listId, enabled, ct));
            if (write is null) return null;
            try { await write; }
            catch (YouTubeException) when (!ct.IsCancellationRequested) { /* It may have arrived. Read back; never replay. */ }

            ct.ThrowIfCancellationRequested();
            if (!active()) return null;
            try
            {
                var after = await ReadSavedListsAsync(session, account, videoId, ct);
                if (after.FirstOrDefault(row => row.Id == listId)?.ContainsVideo == enabled) return after;
            }
            catch (YouTubeException) when (!ct.IsCancellationRequested) { }
            throw new YouTubeException("saved_list_unconfirmed", "YouTube did not confirm the change. Refresh the playlists before trying again.");
        }, cancellationToken);

    public Task<IReadOnlyList<SavedList>?> CreateSavedListAsync(string videoId, string title, SavedListVisibility visibility,
        CancellationToken cancellationToken = default) => RunSavedListOperationAsync(videoId, async (session, account, owner, active, ct) =>
        {
            var create = DispatchSavedListWrite(owner, active, ct, () => api.CreateSavedListAsync(session, account, videoId, title, visibility, ct));
            if (create is null) return null;
            try
            {
                var createdId = await create;
                ct.ThrowIfCancellationRequested();
                if (!active()) return null;
                var rows = await ReadSavedListsAsync(session, account, videoId, ct);
                if (rows.Any(row => row.Id == createdId && row.ContainsVideo == true && row.Visibility == visibility)) return rows;
            }
            catch (YouTubeException error) when (!ct.IsCancellationRequested && error.Code != "invalid_argument") { }
            catch (OperationCanceledException) when (ct.IsCancellationRequested && active()) { }
            // Only a server-provided ID can identify the new list. Titles need not be unique.
            throw new YouTubeException("saved_list_create_unconfirmed", "YouTube may have created the playlist. Check its visibility and whether the video was saved before creating it again.");
        }, cancellationToken);

    private T? DispatchSavedListWrite<T>(long owner, Func<bool> active, CancellationToken ct, Func<T> send) where T : Task
    {
        T? request = null;
        epoch.Commit(owner, () =>
        {
            ct.ThrowIfCancellationRequested();
            if (active()) request = send();
        });
        return request;
    }

    private Task<IReadOnlyList<SavedList>> ReadSavedListsAsync(YouTubeSession session, YouTubeAccount account,
        string videoId, CancellationToken ct) => api.GetSavedListsAsync(session, account, videoId, ct).WaitAsync(ct);

    private async Task<IReadOnlyList<SavedList>?> RunSavedListOperationAsync(string videoId,
        Func<YouTubeSession, YouTubeAccount, long, Func<bool>, CancellationToken, Task<IReadOnlyList<SavedList>?>> run,
        CancellationToken playbackToken)
    {
        var owner = epoch.Snapshot();
        if (SelectedAccount is not { } account || BrowserPolicy.VideoUri(videoId) is null) return null;
        bool Active() => !owner.Token.IsCancellationRequested && !playbackToken.IsCancellationRequested &&
            Phase == SessionPhase.SignedIn && View != BrowseView.Settings && ReferenceEquals(account, SelectedAccount);
        if (!Active()) return null;

        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(owner.Token, playbackToken);
        deadline.CancelAfter(TimeSpan.FromSeconds(15));
        var ct = deadline.Token;
        bool entered = false;
        try
        {
            await savedListGate.WaitAsync(ct);
            entered = true;
            var session = await EnsureFreshAsync((owner.Id, ct)).WaitAsync(ct);
            ct.ThrowIfCancellationRequested();
            if (session is null || !Active()) return null;
            var rows = await run(session, account, owner.Id, Active, ct);
            ct.ThrowIfCancellationRequested();
            return Active() ? rows : null;
        }
        catch (Exception) when (!Active()) { return null; }
        catch (OperationCanceledException) when (ct.IsCancellationRequested)
        {
            throw new YouTubeException("saved_lists_timeout", "The YouTube playlist request timed out. Refresh the playlists to check their status.");
        }
        catch (Exception error) when (IsIdentityStorageFailure(error))
        {
            throw new YouTubeException("saved_lists_account", "YourTube could not access the selected account.");
        }
        finally { if (entered) savedListGate.Release(); }
    }
}
