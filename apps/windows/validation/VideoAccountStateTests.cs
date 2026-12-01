using YourTube.App;
using YourTube.Core;
using static StateTests;

internal static class VideoAccountStateTests
{
    private const string VideoId = "abcdefghijk";

    public static async Task Run()
    {
        await ChecksOnlyTheRequestedAction();
        var state = new VideoAccountState(false, false);
        var requests = new List<string>();
        bool apply = true, ambiguous = false;
        Task<bool?> Read(YouTubeAccount account, string videoId, VideoAccountAction action, CancellationToken _)
        {
            Verify(ReferenceEquals(account, TestApi.B) && videoId == VideoId, "video state uses the selected brand and correct video");
            requests.Add("read");
            return Task.FromResult(action == VideoAccountAction.Like ? state.IsLiked : state.IsInWatchLater);
        }
        var api = new TestApi
        {
            VideoAccount = (_, _, _) => { requests.Add("open"); return Task.FromResult(state); },
            VideoAccountValue = Read,
            WriteVideoAccount = (account, videoId, action, enabled, _) =>
            {
                Verify(ReferenceEquals(account, TestApi.B) && videoId == VideoId, "video writes use the selected brand and correct video");
                requests.Add("write");
                if (apply) state = action == VideoAccountAction.Like ? state with { IsLiked = enabled } : state with { IsInWatchLater = enabled };
                return ambiguous ? Task.FromException(new YouTubeException("test_network", "Fixture network failure.")) : Task.CompletedTask;
            }
        };
        var controller = new SessionController(api, new TestStore { Value = "fixture-refresh" }, "fixture-device");
        Verify(await controller.GetVideoAccountStateAsync(VideoId) is null, "no account lookup before sign-in");
        await controller.InitializeAsync();
        await controller.SelectAccountAsync(TestApi.B);
        Verify(await controller.GetVideoAccountStateAsync("../bad") is null && requests.Count == 0, "invalid video ID never reaches the account API");
        Verify(await controller.GetVideoAccountStateAsync(VideoId) == state && requests.SequenceEqual(["open"]), "opening a video reads both states without making a write");

        foreach (var (action, enabled) in new[] { (VideoAccountAction.Like, true), (VideoAccountAction.WatchLater, true), (VideoAccountAction.Like, false), (VideoAccountAction.WatchLater, false) })
        {
            requests.Clear();
            var observed = await controller.SetVideoAccountActionAsync(VideoId, action, enabled);
            Verify(observed == (action == VideoAccountAction.Like ? new VideoAccountState(enabled, null) : new VideoAccountState(null, enabled)) &&
                requests.SequenceEqual(["read", "write", "read"]), "set action checks state, sends exactly one write, and reads it back");
        }

        requests.Clear();
        Verify(await controller.SetVideoAccountActionAsync(VideoId, VideoAccountAction.WatchLater, false) == new VideoAccountState(null, false) && requests.SequenceEqual(["read"]),
            "already matching state does not dispatch a write");
        state = state with { IsInWatchLater = null };
        requests.Clear();
        await ExpectFailure(controller.SetVideoAccountActionAsync(VideoId, VideoAccountAction.WatchLater, true), "video_action_unavailable");
        Verify(requests.SequenceEqual(["read"]), "unknown state never dispatches a blind toggle");

        state = state with { IsInWatchLater = false };
        requests.Clear();
        apply = false;
        await ExpectFailure(controller.SetVideoAccountActionAsync(VideoId, VideoAccountAction.Like, true), "video_action_unconfirmed");
        Verify(requests.SequenceEqual(["read", "write", "read"]), "acknowledgement alone is not account persistence");

        requests.Clear();
        apply = ambiguous = true;
        Verify(await controller.SetVideoAccountActionAsync(VideoId, VideoAccountAction.WatchLater, true) is { IsInWatchLater: true } &&
            requests.SequenceEqual(["read", "write", "read"]), "ambiguous response is reconciled, never retried");

        requests.Clear();
        var preflight = new TaskCompletionSource<bool?>(TaskCreationOptions.RunContinuationsAsynchronously);
        api.VideoAccountValue = (_, _, _, _) => preflight.Task;
        using var playbackLifetime = new CancellationTokenSource();
        var retired = controller.SetVideoAccountActionAsync(VideoId, VideoAccountAction.WatchLater, false, playbackLifetime.Token);
        playbackLifetime.Cancel();
        preflight.SetResult(state.IsInWatchLater);
        Verify(await retired is null && requests.Count == 0, "closed playback cannot send a write even if preflight ignores cancellation");

        var afterWrite = new TaskCompletionSource<bool?>(TaskCreationOptions.RunContinuationsAsynchronously);
        var readbackEntered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        api.VideoAccountValue = (account, videoId, action, token) =>
        {
            if (requests.Count == 0) return Read(account, videoId, action, token);
            readbackEntered.SetResult();
            return afterWrite.Task;
        };
        var stale = controller.SetVideoAccountActionAsync(VideoId, VideoAccountAction.WatchLater, false);
        await readbackEntered.Task.WaitAsync(TimeSpan.FromSeconds(3));
        await controller.SelectAccountAsync(TestApi.A);
        afterWrite.SetResult(state.IsInWatchLater);
        Verify(await stale is null && requests.SequenceEqual(["read", "write"]), "late readback cannot repopulate a replacement identity");
        Console.WriteLine("PASS: video account actions use explicit selected-identity writes and provider readback.");
    }

    private static async Task ChecksOnlyTheRequestedAction()
    {
        foreach (var requested in new[] { VideoAccountAction.Like, VideoAccountAction.WatchLater })
        {
            bool applied = false, failReadback = false;
            var requests = new List<string>();
            var api = new TestApi
            {
                VideoAccount = (_, _, _) => throw new YouTubeException("fixture_other_failed", "The unrelated endpoint failed."),
                VideoAccountValue = (account, video, action, _) =>
                {
                    Verify(ReferenceEquals(account, TestApi.B) && video == VideoId && action == requested, "reads only the requested action for the selected identity");
                    requests.Add("read");
                    if (applied && failReadback) throw new YouTubeException("fixture_readback_failed", "The requested endpoint failed.");
                    return Task.FromResult<bool?>(applied);
                },
                WriteVideoAccount = (_, _, action, enabled, _) =>
                {
                    Verify(action == requested && enabled, "writes only the requested action");
                    requests.Add("write");
                    applied = true;
                    return Task.CompletedTask;
                }
            };
            var controller = new SessionController(api, new TestStore { Value = "fixture-refresh" }, "fixture-device");
            await controller.InitializeAsync();
            await controller.SelectAccountAsync(TestApi.B);
            Verify(await controller.GetVideoAccountStateAsync(VideoId, requested) ==
                (requested == VideoAccountAction.Like ? new VideoAccountState(false, null) : new VideoAccountState(null, false)) &&
                requests.SequenceEqual(["read"]), "retrying an unknown button just reads the requested endpoint");
            requests.Clear();
            var confirmed = await controller.SetVideoAccountActionAsync(VideoId, requested, true);
            Verify(confirmed == (requested == VideoAccountAction.Like ? new VideoAccountState(true, null) : new VideoAccountState(null, true)) &&
                requests.SequenceEqual(["read", "write", "read"]), "failure of the unrelated endpoint must not prevent a confirmed update");
            requests.Clear();
            applied = false;
            failReadback = true;
            await ExpectFailure(controller.SetVideoAccountActionAsync(VideoId, requested, true), "fixture_readback_failed");
            Verify(requests.SequenceEqual(["read", "write", "read"]), "failed requested readback is never confirmed or retried");
        }
    }

    private static async Task ExpectFailure(Task<VideoAccountState?> operation, string code)
    {
        try { await operation; }
        catch (YouTubeException error) when (error.Code == code) { return; }
        throw new InvalidOperationException($"Expected safe video action error: {code}");
    }
}
