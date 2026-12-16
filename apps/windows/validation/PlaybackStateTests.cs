using YourTube.App;
using YourTube.Core;
using YourTube.Playback;

internal static class PlaybackStateTests
{
    private static readonly HistoryVideo A = new("aaaaaaaaaaa", "A", "Author", "1:00", null);
    private static readonly HistoryVideo B = new("bbbbbbbbbbb", "B", "Author", "2:00", null);
    public static async Task Run()
    {
        var handle = new Handle();
        using var player = new PlaybackController<Handle>((_, _) => Task.FromResult(handle));
        player.SetContext(true, new object(), BrowseView.History, [A, B]);
        await player.SelectAsync(A);
        StateTests.Verify(player.Selected == A && ReferenceEquals(player.Active, handle), "actual current feed selection opens native resource");
        StateTests.Verify(player.Queue.SequenceEqual([B]), "Up next is actual feed excluding current item");
        player.Back();
        StateTests.Verify(handle.Disposed && player.Selected is null, "Back disposes playback and restores browse");
        await player.NextAsync();
        StateTests.Verify(player.Selected is null, "Next cannot activate a hidden player after Back");
        Console.WriteLine("PASS: playback selection, actual-feed queue and Back disposal.");
        await Races();
        await ReplacementRetiresOwnerBeforeCancellation();
        await ResolverContract();
        await HistoryResume();
        await LocalResumeAcrossViews();
        await ExpiredRecentHistoryFallback();
        await HomeAppendSharesResumeRefresh();
        await RecentHistoryRefreshTimeout();
        await RecentHistoryFallback();
        await SubscriptionPlaybackRetriesFailedPrefetch();
        await AutomaticRetryRecoversStreamPreparation();
        await AutomaticRetryRetiresNativeFailure();
        await AutomaticRetryStopsOrCancels();
        await StartupTracksOnlyTheCurrentAttempt();
        await QualitySwitchCommitsOnlyWhenPrepared();
        await QualityFailuresPreserveCommittedPlayback();
        await QualityRaces();
        await QualityConfirmationFailure();
        await QualityConfirmationAfterBack();
        await QualityRetiresBeforeTheaterDrain();
        await QualityDeadline();
        Console.WriteLine("PASS: quality commit, rollback, lifetime transfer and stale completion rejection.");
    }
    private static async Task AutomaticRetryRecoversStreamPreparation()
    {
        int attempts = 0, attached = 0;
        var waiting = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var proceed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var media = new PlaybackMedia(A.VideoId, A.Title, A.Channel, "", TimeSpan.FromMinutes(1), DateTimeOffset.UtcNow.AddHours(1), [], new("https://www.youtube.com/fixture.mpd"), []);
        using var player = new PlaybackController<Handle>((_, _, timing) =>
        {
            timing?.Mark(PlaybackTimingStage.CompatibleStreamsFound);
            return ++attempts == 1
                ? Task.FromException<PlaybackMedia>(new PlaybackException("media_unavailable", "fixture"))
                : Task.FromResult(media);
        }, (_, _, _) =>
        {
            attached++;
            return Task.FromResult(new Handle());
        }, PlaybackTiming.StartForStartup)
        {
            StartupRetryDelay = (_, token) => { waiting.SetResult(); return proceed.Task.WaitAsync(token); }
        };
        player.SetContext(true, new object(), BrowseView.History, [A]);
        var startup = player.SelectAsync(A);
        await Task.WhenAny(startup, waiting.Task);
        StateTests.Verify(waiting.Task.IsCompletedSuccessfully && player.Busy && player.RetryingStartup && player.Error is null && attached == 0,
            "a failed media preparation enters visible retry wait instead of showing the terminal error");
        proceed.SetResult();
        await startup;
        StateTests.Verify(attempts == 2 && attached == 1 && player.Active is not null && player.Error is null &&
            player.StartupRetryCount == 1 && player.StartupAttemptIsAutomatic && player.PreviousStartup is { Failed: true, Completed: 1 },
            "automatic retry resolves fresh media and retains the failed preparation timing");
        Console.WriteLine("PASS: failed stream preparation retries automatically with fresh media and scoped diagnostics.");
    }

    private static async Task AutomaticRetryRetiresNativeFailure()
    {
        var proceed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var partial = A with { PercentWatched = 25 };
        using var player = new PlaybackController<Handle>((_, _, timing) =>
        {
            timing!.Mark(PlaybackTimingStage.CompatibleStreamsFound);
            timing.Mark(PlaybackTimingStage.DashAssemblyCompleted);
            timing.Mark(PlaybackTimingStage.NativePlayRequested);
            return Task.FromResult(new Handle());
        }, PlaybackTiming.StartForStartup) { StartupRetryDelay = (_, token) => proceed.Task.WaitAsync(token) };
        player.SetContext(true, new object(), BrowseView.History, [partial]);
        await player.SelectAsync(partial);
        var failed = player.Active!;
        var recovery = player.FailInitialPlaybackAsync(failed, historyResume: true);
        StateTests.Verify(failed.Disposed && player.Active is null && player.RetryingStartup && player.Error is null,
            "native startup failure retires the player before entering retry");
        await player.FailInitialPlaybackAsync(failed, historyResume: true);
        proceed.SetResult();
        await recovery;
        var active = player.Active!;
        StateTests.Verify(active is not null && !ReferenceEquals(failed, active) && player.StartupRetryCount == 1 &&
            player.HistoryResumePosition(TimeSpan.FromMinutes(1)) is null && player.RetryingStartup,
            "stale callbacks do not schedule another retry and the replacement starts at zero after a failed resume");
        player.StartupTiming!.Mark(PlaybackTimingStage.NativePlaybackEnded);
        await player.FailInitialPlaybackAsync(active!);
        StateTests.Verify(!player.RetryingStartup && player.Error is not null && player.StartupRetryCount == 1,
            "native errors after startup has ended do not reopen the video");
        Console.WriteLine("PASS: native startup retry retires the failed source, ignores stale callbacks and preserves resume fallback.");
    }

    private static async Task AutomaticRetryStopsOrCancels()
    {
        foreach (var code in new[] { "network_error", "unsupported_media", "unsafe_resource" })
        {
            var delays = new List<TimeSpan>();
            int attempts = 0;
            using var player = new PlaybackController<Handle>((_, _, _) =>
            {
                attempts++;
                return Task.FromException<Handle>(new PlaybackException(code, "fixture"));
            }, PlaybackTiming.StartForStartup)
            {
                StartupRetryDelay = (duration, _) => { delays.Add(duration); return Task.CompletedTask; }
            };
            player.SetContext(true, new object(), BrowseView.History, [A]);
            await player.SelectAsync(A);
            StateTests.Verify(player.Error is not null && !player.RetryingStartup && !player.Busy,
                "permanent or exhausted startup failure offers manual action instead of spinning");
            StateTests.Verify(code == "network_error" ? attempts == 3 && delays.Count == 2 && delays[1] > delays[0]
                : attempts == 1 && delays.Count == 0, "startup retry backoff is bounded and never retries unsupported or unsafe sources");
        }
        foreach (var close in new[] { false, true })
        {
            var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            CancellationToken backoff = default;
            var requests = new List<string>();
            using var player = new PlaybackController<Handle>((id, _, _) =>
            {
                requests.Add(id);
                return id == A.VideoId ? Task.FromException<Handle>(new PlaybackException("network_error", "fixture")) : Task.FromResult(new Handle());
            }, PlaybackTiming.StartForStartup) { StartupRetryDelay = (_, token) => { backoff = token; return release.Task; } };
            player.SetContext(true, new object(), BrowseView.History, [A, B]);
            var pending = player.SelectAsync(A);
            StateTests.Verify(player.RetryingStartup, "a held automatic retry is visible");
            if (close)
            {
                player.BeginWindowClose();
                await player.SelectAsync(B); // The window can remain open while its History/export drain runs.
            }
            else await player.SelectAsync(B);
            release.SetResult();
            await pending;
            StateTests.Verify(backoff.IsCancellationRequested && requests.Count(id => id == A.VideoId) == 1 && !player.RetryingStartup &&
                (close ? player.Active is null && requests.Count == 1 : player.Selected == B && player.Active is not null),
                "retired retry cannot reopen a closed or superseded video even if backoff ignores cancellation");
        }
        Console.WriteLine("PASS: automatic retry is bounded, skips terminal sources, and is canceled on close or replacement.");
    }

    private static async Task HistoryResume()
    {
        var account = new object();
        var partial = A with { PercentWatched = 42, Duration = "" };
        using var player = new PlaybackController<Handle>((_, _) => Task.FromResult(new Handle()));
        var duration = TimeSpan.FromSeconds(150);
        player.SetContext(true, account, BrowseView.History, [partial, B]);
        await player.SelectAsync(partial);
        StateTests.Verify(player.HistoryResumePosition(duration) == TimeSpan.FromSeconds(63),
            "partially watched History cards derive the resume target from the actual media duration");
        StateTests.Verify(player.HistoryResumePosition(TimeSpan.Zero) is null, "unknown duration cannot produce a seek");
        await player.RetryAsync();
        StateTests.Verify(player.HistoryResumePosition(duration) == TimeSpan.FromSeconds(63), "retry keeps the selected card's resume target");
        player.FailHistoryResume(player.Active!);
        StateTests.Verify(player.Active is null && player.Error?.Contains("start from the beginning") == true,
            "an unconfirmed seek retires the old source and offers a normal start");
        await player.RetryAsync();
        StateTests.Verify(player.Active is not null && player.HistoryResumePosition(duration) is null, "retry after an unconfirmed seek starts fresh at zero");
        await player.SelectAsync(partial);
        StateTests.Verify(player.HistoryResumePosition(duration) == TimeSpan.FromSeconds(63), "a new selection tries History resume again");
        await player.NextAsync();
        StateTests.Verify(player.HistoryResumePosition(duration) is null, "next video does not inherit the preceding card's progress");
        foreach (int? percent in new int?[] { null, -1, 0, 100, 101 })
        {
            var video = A with { PercentWatched = percent };
            player.SetContext(true, account, BrowseView.History, [video]);
            await player.SelectAsync(video);
            StateTests.Verify(player.HistoryResumePosition(duration) is null, "only partial progress produces a resume target");
        }
        foreach (var view in new[] { BrowseView.Home, BrowseView.Subscriptions })
        {
            player.SetContext(true, account, view, [partial]);
            await player.SelectAsync(partial);
            StateTests.Verify(player.HistoryResumePosition(duration) == TimeSpan.FromSeconds(63), $"{view} uses watch progress supplied with the selected card");
        }
        player.SetContext(true, account, BrowseView.History, [partial]);
        await player.SelectAsync(partial);
        player.SetContext(true, new object(), BrowseView.History, [partial]);
        StateTests.Verify(player.HistoryResumePosition(duration) is null, "account changes retire the prior resume target");
        Console.WriteLine("PASS: History resumes only the current partially watched selection using resolved duration.");
    }

    private static async Task LocalResumeAcrossViews()
    {
        using var player = new PlaybackController<Handle>((_, _) => Task.FromResult(new Handle()));
        var account = new object();
        var duration = TimeSpan.FromMinutes(17);
        var watched = TimeSpan.FromSeconds(160);
        var staleHistory = A with { PercentWatched = 10 };
        player.SetContext(true, account, BrowseView.History, [staleHistory]);
        await player.SelectAsync(staleHistory);
        var old = player.Active!;
        player.RememberPosition(old, watched);
        player.Back();
        await player.SelectAsync(staleHistory);
        StateTests.Verify(player.HistoryResumePosition(duration) == watched, "reopening after X prefers the observed 2:40 to the stale card");

        foreach (var view in new[] { BrowseView.Home, BrowseView.Subscriptions })
        {
            player.SetContext(true, account, view, [B, A]);
            await player.SelectAsync(B);
            StateTests.Verify(player.HistoryResumePosition(duration) is null, "another video does not pick up this position");
            await player.NextAsync();
            player.RememberPosition(old, TimeSpan.FromSeconds(20));
            StateTests.Verify(player.HistoryResumePosition(duration) == watched, $"{view} Up next resumes by video ID and rejects a retired source");
        }
        player.RememberPosition(player.Active!, TimeSpan.Zero);
        player.SetContext(true, account, BrowseView.History, [staleHistory]);
        await player.SelectAsync(staleHistory);
        StateTests.Verify(player.HistoryResumePosition(duration) is null, "completion suppresses a stale partial percentage");
        player.SetContext(true, new object(), BrowseView.History, [staleHistory]);
        await player.SelectAsync(staleHistory);
        StateTests.Verify(player.HistoryResumePosition(duration) == TimeSpan.FromSeconds(102), "another identity does not inherit the local completion");
        Console.WriteLine("PASS: exact session resume survives feed changes and rejects stale sources and identities.");
    }

    private static async Task ExpiredRecentHistoryFallback()
    {
        var initial = TestApi.Fresh;
        var now = initial.ExpiresAt.AddMinutes(-2);
        var partial = A with { PercentWatched = 29 };
        var api = new TestApi
        {
            Complete = () => Task.FromResult(initial),
            Refresh = () => Task.FromResult(new YouTubeSession("fixture-fresh", "fixture-new-rotation", now.AddHours(1)))
        };
        var store = new TestStore();
        var session = new SessionController(api, store, "fixture") { UtcNow = () => now };
        await session.SignInAsync();
        await session.SelectAccountAsync(TestApi.A);
        now = initial.ExpiresAt.AddMinutes(1);
        var attempts = 0;
        api.History = (account, cursor) =>
        {
            StateTests.Verify(ReferenceEquals(account, TestApi.A) && cursor is null && api.RefreshCalls == 1 &&
                store.Load() == "fixture-new-rotation", "expired Home resume refreshes under the selected identity before reading History");
            if (++attempts == 1) throw new YouTubeException("auth_required", "Fixture optional lookup failure");
            return Task.FromResult(new HistoryPage([partial], null, null));
        };
        StateTests.Verify(await session.FindRecentProgressAsync(A.VideoId, default) is null && session.SelectedAccount == TestApi.A,
            "optional Home History failure neither interrupts playback nor signs out");
        StateTests.Verify(await session.FindRecentProgressAsync(A.VideoId, default) == 29 && attempts == 2,
            "a later selection can retry a failed first-page lookup");
        StateTests.Verify(await session.FindRecentProgressAsync(B.VideoId, default) is null && attempts == 2,
            "a successfully read page is reused even when it confirms no match");
        Console.WriteLine("PASS: expired resume refreshes in the current identity, retries a failed lookup and caches a successful miss.");
    }

    private static async Task HomeAppendSharesResumeRefresh()
    {
        var initial = TestApi.Fresh;
        var now = initial.ExpiresAt.AddMinutes(-2);
        var heldRefresh = new TaskCompletionSource<YouTubeSession>(TaskCreationOptions.RunContinuationsAsynchronously);
        var api = new TestApi
        {
            Complete = () => Task.FromResult(initial),
            Home = (_, cursor) => Task.FromResult(cursor is null
                ? new HomePage([new HomeShelf("Initial", [A])], "more", null)
                : new HomePage([new HomeShelf("Append", [B])], null, null)),
            History = (_, _) => Task.FromResult(new HistoryPage([A with { PercentWatched = 32 }], null, null))
        };
        api.Refresh = () => api.RefreshCalls == 1 ? heldRefresh.Task
            : Task.FromException<YouTubeSession>(new YouTubeException("auth_required", "Fixture rejected reuse of a rotating token"));
        var store = new TestStore();
        var session = new SessionController(api, store, "fixture") { UtcNow = () => now };
        await session.SignInAsync();
        await session.SelectAccountAsync(TestApi.A);
        now = initial.ExpiresAt.AddMinutes(1);
        var append = session.LoadHistoryAsync(append: true);
        StateTests.Verify(session.Appending && api.RefreshCalls == 1 && !append.IsCompleted,
            "Home append holds a refresh after the current session expires");
        var resume = session.FindRecentProgressAsync(A.VideoId, default);
        var rotated = new YouTubeSession("fixture-appended", "fixture-append-rotation", now.AddHours(1));
        heldRefresh.SetResult(rotated);
        await append.WaitAsync(TimeSpan.FromSeconds(5));
        StateTests.Verify(await resume.WaitAsync(TimeSpan.FromSeconds(5)) == 32 && api.RefreshCalls == 1 &&
            session.Phase == SessionPhase.SignedIn && ReferenceEquals(session.SelectedAccount, TestApi.A) &&
            store.Load() == rotated.RefreshToken && session.Videos.SequenceEqual([A, B]),
            "Home append and resume share one refresh and retain the rotated login and appended feed");
        Console.WriteLine("PASS: Home append and resume share one held refresh and retain the rotated login.");
    }

    private static async Task RecentHistoryRefreshTimeout()
    {
        var initial = TestApi.Fresh;
        var now = initial.ExpiresAt.AddMinutes(-2);
        var heldRefresh = new TaskCompletionSource<YouTubeSession>();
        var historyCalls = 0;
        var api = new TestApi
        {
            Complete = () => Task.FromResult(initial),
            Refresh = () => heldRefresh.Task,
            History = (_, _) =>
            {
                historyCalls++;
                return Task.FromResult(new HistoryPage([A with { PercentWatched = 27 }], null, null));
            }
        };
        var store = new TestStore();
        var session = new SessionController(api, store, "fixture") { UtcNow = () => now };
        await session.SignInAsync();
        await session.SelectAccountAsync(TestApi.A);
        now = initial.ExpiresAt.AddMinutes(1);
        using var selection = new CancellationTokenSource();
        var canceled = session.FindRecentProgressAsync(A.VideoId, selection.Token);
        var current = session.FindRecentProgressAsync(A.VideoId, default);
        selection.Cancel();
        StateTests.Verify(await canceled is null && api.RefreshCalls == 1 && !heldRefresh.Task.IsCompleted,
            "canceling a selection does not cancel a shared current-identity lookup");
        StateTests.Verify(await current.WaitAsync(TimeSpan.FromSeconds(5)) is null && historyCalls == 0,
            "an unresponsive refresh is bounded and never dispatches History using an expired session");
        var fresh = new YouTubeSession("fixture-success", "fixture-current-rotation", now.AddHours(1));
        api.Refresh = () =>
        {
            StateTests.Verify(store.Load() == initial.RefreshToken, "a timed-out rotation cannot persist before a later refresh");
            return Task.FromResult(fresh);
        };
        var retry = session.FindRecentProgressAsync(A.VideoId, default);
        StateTests.Verify(!retry.IsCompleted && api.RefreshCalls == 1, "a timed-out refresh must drain before a retry can refresh again");
        heldRefresh.SetResult(new YouTubeSession("fixture-late", "fixture-retired-rotation", now.AddHours(1)));
        StateTests.Verify(await retry.WaitAsync(TimeSpan.FromSeconds(5)) == 27 && api.RefreshCalls == 2 && historyCalls == 1,
            "after the timed-out request drains, a new selection can succeed");
        StateTests.Verify(store.Load() == fresh.RefreshToken, "a refresh completed after the budget cannot overwrite the current login");
        Console.WriteLine("PASS: resume refresh is bounded, selection cancellation is isolated, and late rotation cannot persist.");
    }

    private static async Task RecentHistoryFallback()
    {
        var calls = 0;
        var partial = A with { PercentWatched = 15 };
        var api = new TestApi
        {
            History = (account, cursor) =>
            {
                calls++;
                StateTests.Verify(ReferenceEquals(account, TestApi.A) && cursor is null, "resume only reads the selected identity's first History page");
                return Task.FromResult(new HistoryPage([partial], "never-fetch-this", null));
            }
        };
        var session = new SessionController(api, new TestStore(), "fixture");
        await session.SignInAsync();
        await session.SelectAccountAsync(TestApi.A);
        using var player = new PlaybackController<Handle>((_, _) => Task.FromResult(new Handle()))
        {
            FindRecentProgressAsync = session.FindRecentProgressAsync
        };
        player.SetContext(true, TestApi.A, BrowseView.Home, [A, B]);
        await player.SelectAsync(A);
        StateTests.Verify(player.HistoryResumePosition(TimeSpan.FromSeconds(1000)) == TimeSpan.FromSeconds(150),
            "a search or Home card without progress resumes from matching recent History");
        await player.NextAsync();
        StateTests.Verify(calls == 1 && player.HistoryResumePosition(TimeSpan.FromSeconds(1000)) is null,
            "another video reuses the same History lookup and missing progress starts normally");
        await session.LoadHistoryAsync();
        var held = new TaskCompletionSource<HistoryPage>(TaskCreationOptions.RunContinuationsAsynchronously);
        api.History = (_, _) => held.Task;
        var retired = session.FindRecentProgressAsync(A.VideoId, default);
        await session.SelectAccountAsync(TestApi.B);
        held.SetResult(new HistoryPage([partial], null, null));
        StateTests.Verify(await retired is null, "a stale History lookup cannot return the previous identity's resume position");
        Console.WriteLine("PASS: missing resume data uses one bounded selected-identity History page and rejects stale results.");
    }

    private static async Task SubscriptionPlaybackRetriesFailedPrefetch()
    {
        foreach (var failed in new[] { true, false })
        {
            var channel = new SubscribedChannel("Fixture channel", false);
            var historyCalls = 0;
            var api = new TestApi
            {
                Subscriptions = (_, _) => Task.FromResult(new SubscriptionsPage([channel], [A], null, null)),
                SubscriptionChannel = (_, _, _) => Task.FromResult(new SubscriptionsPage([], [A], null, null)),
                History = (account, cursor) =>
                {
                    StateTests.Verify(ReferenceEquals(account, TestApi.A) && cursor is null,
                        "subscription resume only reads the selected identity's first History page");
                    if (++historyCalls == 1)
                    {
                        if (failed) throw new YouTubeException("service_unavailable", "Fixture History failed");
                        return Task.FromResult(new HistoryPage([], null, null));
                    }
                    return Task.FromResult(new HistoryPage([A with { PercentWatched = 37 }], null, null));
                }
            };
            var session = new SessionController(api, new TestStore(), "fixture");
            await session.SignInAsync();
            await session.SelectAccountAsync(TestApi.A);
            await session.NavigateAsync(BrowseView.Subscriptions);
            await session.SelectSubscriptionChannelAsync(channel);
            StateTests.Verify(historyCalls == 1 && ReferenceEquals(session.Videos.Single(), A),
                "a channel switch does not repeat optional prefetch or turn unknown progress into zero");
            using var player = new PlaybackController<Handle>((_, _) => Task.FromResult(new Handle()))
            {
                FindRecentProgressAsync = session.FindRecentProgressAsync
            };
            player.SetContext(true, TestApi.A, BrowseView.Subscriptions, session.Videos);
            await player.SelectAsync(A);
            var position = player.HistoryResumePosition(TimeSpan.FromSeconds(100));
            StateTests.Verify(failed ? position == TimeSpan.FromSeconds(37) && historyCalls == 2
                : position is null && historyCalls == 1,
                "explicit subscription playback retries a failed prefetch but reuses a successful empty page");
        }
        Console.WriteLine("PASS: explicit subscription playback retries failed prefetch, not a successful empty page.");
    }

    private static async Task StartupTracksOnlyTheCurrentAttempt()
    {
        var late = new TaskCompletionSource<Handle>();
        var attempts = 0;
        using var player = new PlaybackController<Handle>((_, _, timing) =>
        {
            timing!.Mark(PlaybackTimingStage.CompatibleStreamsFound);
            return ++attempts == 1 ? late.Task : attempts == 2
                ? Task.FromException<Handle>(new Exception("untrusted detail")) : Task.FromResult(new Handle());
        }, PlaybackTiming.StartForStartup);
        player.SetContext(true, new object(), BrowseView.History, [A, B]);
        var obsolete = player.SelectAsync(A);
        var first = player.StartupTiming!;
        StateTests.Verify(first.ReadStartup()!.Completed == 1, "pending resolution exposes current startup steps");
        await player.SelectAsync(B);
        var second = player.StartupTiming!;
        StateTests.Verify(second.ReadStartup() is { Completed: 1, Failed: true }, "current failure freezes the actual step");
        StateTests.Verify(player.StartupRetryCount == 0 && player.PreviousStartup is null, "a different video does not inherit a preceding startup");
        late.SetResult(new Handle());
        await obsolete;
        StateTests.Verify(ReferenceEquals(second, player.StartupTiming), "late completion never replaces the visible attempt");
        await player.RetryAsync();
        StateTests.Verify(!ReferenceEquals(second, player.StartupTiming) && player.StartupTiming?.ReadStartup() is { Failed: false },
            "retry gets a fresh timeline");
        StateTests.Verify(player.StartupRetryCount == 1 && player.PreviousStartup is { Failed: true, Completed: 1 },
            "retry keeps only the immediately preceding startup outcome for this video");
        player.Fail(player.Active!);
        StateTests.Verify(player.StartupTiming?.ReadStartup() is { Failed: true }, "native failure before progress is visible");
        await player.RetryAsync();
        StateTests.Verify(player.StartupRetryCount == 2 && player.PreviousStartup is { Failed: true }, "explicit retries are numbered");
        await player.SelectAsync(B);
        StateTests.Verify(player.StartupRetryCount == 0 && player.PreviousStartup is null, "a fresh selection of the same video is not a retry");
        player.Back();
        StateTests.Verify(player.StartupTiming is null, "closing clears the current timeline");
        Console.WriteLine("PASS: startup progress is scoped to the current video attempt, with failure and retry.");
    }

    private static async Task QualitySwitchCommitsOnlyWhenPrepared()
    {
        var original = new Handle();
        var candidate = new Handle();
        var ready = new TaskCompletionSource<Handle>();
        var originalToken = default(CancellationToken);
        var candidateToken = default(CancellationToken);
        using var player = new PlaybackController<Handle>((_, ct) => { originalToken = ct; return Task.FromResult(original); });
        var changes = new List<(bool Busy, int? Height, Handle? Active)>();
        player.Changed += () => changes.Add((player.QualityBusy, player.QualityHeight, player.Active));
        player.SetContext(true, new object(), BrowseView.History, [A, B]);
        await player.SelectAsync(A);
        changes.Clear();
        using var retiring = originalToken.Register(() => player.Fail(original));
        var operation = player.ChangeQualityAsync(original, 720, (old, height, ct) =>
        {
            StateTests.Verify(old == original && height == 720, "preparation receives exact owner and requested height");
            candidateToken = ct;
            return ready.Task;
        }, (old, next) => StateTests.Verify(player.Active == old && next == candidate && !old.Disposed,
            "commit attaches the candidate before retiring the old owner"));
        StateTests.Verify(player.QualityBusy && !player.Busy && player.QualityHeight is null && player.Active == original && !original.Disposed,
            "pending quality leaves initial playback and Auto selected");
        ready.SetResult(candidate);
        await operation;
        StateTests.Verify(player.Active == candidate && player.QualityHeight == 720 && !player.QualityBusy && player.Error is null,
            "successful quality commits the candidate and height despite old failure callback");
        StateTests.Verify(original.Disposed && originalToken.IsCancellationRequested && !candidateToken.IsCancellationRequested,
            "quality commit retires only the old lifetime");
        StateTests.Verify(changes.SequenceEqual([(true, null, original), (false, 720, candidate)]), "quality publishes pending and committed states");
        player.Back();
        StateTests.Verify(candidate.Disposed && candidateToken.IsCancellationRequested && player.QualityHeight is null,
            "Back retires the committed candidate lifetime and resets the choice");
    }
    private static async Task QualityFailuresPreserveCommittedPlayback()
    {
        var original = new Handle();
        var active = new Handle();
        var activeToken = default(CancellationToken);
        using var player = new PlaybackController<Handle>((_, _) => Task.FromResult(original));
        player.SetContext(true, new object(), BrowseView.History, [A]);
        await player.SelectAsync(A);
        await player.ChangeQualityAsync(original, 720, (_, _, ct) => { activeToken = ct; return Task.FromResult(active); }, (_, _) => { });

        foreach (var failOnCommit in new[] { false, true })
        {
            var candidate = new Handle();
            var token = default(CancellationToken);
            var commits = 0;
            await player.ChangeQualityAsync(active, null, (_, _, ct) =>
            {
                token = ct;
                return failOnCommit ? Task.FromResult(candidate) : Task.FromException<Handle>(new Exception("secret URL"));
            }, (_, _) => { commits++; throw new Exception("secret URL"); });
            StateTests.Verify(player.Active == active && player.QualityHeight == 720 && !active.Disposed && !activeToken.IsCancellationRequested,
                "failed quality change preserves the exact owner and committed manual choice");
            StateTests.Verify(token.IsCancellationRequested && commits == (failOnCommit ? 1 : 0) && candidate.Disposed == failOnCommit,
                "failed quality cancels only its own token and disposes any returned candidate");
            StateTests.Verify(!player.QualityBusy && player.Error is null && player.QualityError == "Couldn’t change video quality. Try again.",
                "quality failure is separate, sanitized, and retryable");
        }

        var ready = new TaskCompletionSource<Handle>();
        var unexpected = 0;
        Task<Handle> Unexpected(Handle _, int? __, CancellationToken ___) { unexpected++; return Task.FromResult(new Handle()); }
        await player.ChangeQualityAsync(original, 360, Unexpected, (_, _) => { });
        await player.ChangeQualityAsync(active, 720, Unexpected, (_, _) => { });
        await player.ChangeQualityAsync(active, 0, Unexpected, (_, _) => { });
        var retry = player.ChangeQualityAsync(active, null, (_, _, _) => ready.Task, (_, _) => { });
        await player.ChangeQualityAsync(active, 360, Unexpected, (_, _) => { });
        StateTests.Verify(unexpected == 0 && player.QualityBusy && player.QualityError is null, "stale, unchanged, invalid and overlapping menu selections are ignored");
        var automatic = new Handle();
        ready.SetResult(automatic);
        await retry;
        StateTests.Verify(player.Active == automatic && player.QualityHeight is null && player.QualityError is null,
            "explicit retry can commit Auto after a failure");
    }

    private static async Task QualityConfirmationFailure()
    {
        foreach (var restoreFails in new[] { false, true })
        {
            var original = new Handle();
            var candidate = new Handle();
            using var player = new PlaybackController<Handle>((_, _) => Task.FromResult(original));
            player.SetContext(true, new object(), BrowseView.History, [A]);
            await player.SelectAsync(A);
            var confirmation = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            var operation = player.ChangeQualityAsync(original, 720, (_, _, _, _) => Task.FromResult(candidate), (_, _, _, _) => confirmation.Task);
            StateTests.Verify(player.Active == original && !original.Disposed && !candidate.Disposed && player.QualityBusy && player.QualityHeight is null,
                "pending attach/start confirmation retains the old owner and choice");
            confirmation.SetException(restoreFails ? new PlaybackController<Handle>.QualityRollbackException() : new InvalidOperationException());
            await operation;
            StateTests.Verify(candidate.Disposed && !player.QualityBusy, "confirmation failure retires the candidate");
            if (restoreFails)
                StateTests.Verify(original.Disposed && player.Active is null && player.Error is not null && player.QualityError is null,
                    "failed restoration must surface a playback failure, not claim the old player is recoverable");
            else
                StateTests.Verify(player.Active == original && !original.Disposed && player.Error is null && player.QualityError is not null,
                    "successful rollback preserves the old player and offers another quality choice");
        }
    }

    private static async Task QualityConfirmationAfterBack()
    {
        var original = new Handle();
        var candidate = new Handle();
        using var player = new PlaybackController<Handle>((_, _) => Task.FromResult(original));
        player.SetContext(true, new object(), BrowseView.History, [A]);
        await player.SelectAsync(A);
        var finish = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var operation = player.ChangeQualityAsync(original, 720, (_, _, _, _) => Task.FromResult(candidate), async (_, _, _, accept) =>
        {
            await finish.Task;
            accept();
        });
        player.Back();
        finish.SetResult();
        await operation;
        StateTests.Verify(original.Disposed && candidate.Disposed && player.Active is null && player.Selected is null &&
            !player.QualityBusy && player.QualityHeight is null && player.QualityError is null,
            "late confirmation cannot restore playback or publish an error after Back");
    }

    private static async Task QualityRetiresBeforeTheaterDrain()
    {
        foreach (var duringConfirmation in new[] { false, true })
        {
            var original = new Handle();
            var candidate = new Handle();
            using var player = new PlaybackController<Handle>((_, _) => Task.FromResult(original.Disposed ? new Handle() : original));
            player.SetContext(true, new object(), BrowseView.History, [A]);
            await player.SelectAsync(A);
            var tracker = new WatchProgress();
            var duration = TimeSpan.FromSeconds(60);
            var pausedPosition = TimeSpan.FromSeconds(47);
            tracker.SourceChanged(original);
            tracker.Observe(TimeSpan.FromSeconds(10), duration, 1000, 1);
            tracker.Observe(TimeSpan.FromSeconds(11), duration, 2000, 1);
            tracker.BeginSeek();
            tracker.CompleteSeek(original);
            var release = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            var preparingToken = default(CancellationToken);
            var confirmations = 0;
            var restored = false;
            var operation = player.ChangeQualityAsync(original, 720, async (_, _, lifetime, _) =>
            {
                preparingToken = lifetime;
                if (!duringConfirmation) await release.Task;
                return candidate;
            }, async (old, _, _, accept) =>
            {
                confirmations++;
                await release.Task;
                try { accept(); }
                catch (OperationCanceledException) { restored = !old.Disposed; throw; }
            });
            var retiredBeforeCancellation = false;
            using var canceled = preparingToken.Register(() => retiredBeforeCancellation = original.Disposed &&
                (!duringConfirmation || candidate.Disposed) && player.Active is null && !player.QualityBusy);
            StateTests.Verify(player.QualityBusy && ReferenceEquals(player.Active, original) && !release.Task.IsCompleted,
                "a settled paused seek belongs to the old source while handoff is held");
            if (tracker.SettledPosition(player.Active!, pausedPosition, duration) is { } position)
                player.RememberPosition(player.Active!, position);
            player.StopForClose();
            StateTests.Verify(retiredBeforeCancellation && player.Selected == A && player.Active is null &&
                !player.QualityBusy && candidate.Disposed == duringConfirmation,
                "Theater X stops both native owners before cancellation but retains the selection during History drain");
            release.SetResult();
            await operation;
            StateTests.Verify(!restored && candidate.DisposeCount == 1 && confirmations == (duringConfirmation ? 1 : 0) &&
                player.Active is null && player.Selected == A && player.QualityHeight is null && player.QualityError is null,
                "late preparation cannot attach and late confirmation cannot commit or restart the retired source during the drain");
            player.Back();
            await player.SelectAsync(A);
            StateTests.Verify(player.HistoryResumePosition(duration) == pausedPosition,
                "reopening after Theater X resumes the settled paused seek, not the pre-seek clock or candidate");
        }
        Console.WriteLine("PASS: Theater close saves a settled paused seek and retires detached and confirming quality candidates before the History drain.");
    }

    private static async Task QualityDeadline()
    {
        foreach (var timeoutDuringCreation in new[] { true, false })
        {
            var original = new Handle();
            var candidate = new Handle();
            using var player = new PlaybackController<Handle>((_, _) => Task.FromResult(original));
            player.SetContext(true, new object(), BrowseView.History, [A]);
            await player.SelectAsync(A);
            CancellationToken lifetime = default, deadline = default, confirmationToken = default;
            var confirmations = 0;
            var operation = player.ChangeQualityAsync(original, 720, async (_, _, owner, operation) =>
            {
                lifetime = owner;
                deadline = operation;
                if (timeoutDuringCreation) await Task.Delay(Timeout.Infinite, operation);
                return candidate;
            }, async (_, _, operation, _) =>
            {
                confirmations++;
                confirmationToken = operation;
                await Task.Delay(Timeout.Infinite, operation);
            }, TimeSpan.FromMilliseconds(250));
            await operation.WaitAsync(TimeSpan.FromSeconds(5));
            StateTests.Verify(timeoutDuringCreation || confirmationToken == deadline, "one deadline spans creation and confirmation");
            StateTests.Verify(deadline.IsCancellationRequested && lifetime.IsCancellationRequested && confirmations == (timeoutDuringCreation ? 0 : 1),
                "deadline ends quality change during the blocked native stage");
            StateTests.Verify(candidate.Disposed != timeoutDuringCreation && player.Active == original && !original.Disposed &&
                !player.QualityBusy && player.QualityHeight is null && player.Error is null && player.QualityError is not null,
                "quality timeout keeps old playback and disposes any created candidate");
        }
    }

    private static async Task QualityRaces()
    {
        foreach (var invalidation in new[] { "next", "back", "failure", "settings", "close" })
        {
            var original = new Handle();
            var replacement = new Handle();
            var ready = new TaskCompletionSource<Handle>();
            var token = default(CancellationToken);
            var commits = 0;
            var account = new object();
            IReadOnlyList<HistoryVideo> feed = [A, B];
            using var player = new PlaybackController<Handle>((id, _) => Task.FromResult(id == A.VideoId ? original : replacement));
            player.SetContext(true, account, BrowseView.History, feed);
            await player.SelectAsync(A);
            var change = player.ChangeQualityAsync(original, 360, (_, _, ct) => { token = ct; return ready.Task; }, (_, _) => commits++);
            using var obsolete = token.Register(() => player.Fail(original));
            switch (invalidation)
            {
                case "next": await player.NextAsync(); break;
                case "back": player.Back(); break;
                case "failure": player.Fail(original); break;
                case "settings": player.SetContext(true, account, BrowseView.Settings, feed); break;
                case "close": player.Dispose(); break;
            }

            var notifications = 0;
            player.Changed += () => notifications++;
            var late = new Handle();
            ready.SetResult(late);
            await change;
            StateTests.Verify(original.Disposed && token.IsCancellationRequested && late.Disposed && commits == 0,
                "late quality preparation cannot attach after " + invalidation);
            StateTests.Verify(player.Active == (invalidation == "next" ? replacement : null) && player.QualityHeight is null
                && !player.QualityBusy && player.QualityError is null && notifications == 0 && (player.Error is not null) == (invalidation == "failure"),
                "late quality preparation cannot alter current state after " + invalidation);
        }
    }

    private static async Task ReplacementRetiresOwnerBeforeCancellation()
    {
        var old = new Handle();
        var replacement = new Handle();
        PlaybackController<Handle> player = null!;
        var retiredBeforeCancellation = false;
        player = new PlaybackController<Handle>((id, ct) =>
        {
            if (id != A.VideoId) return Task.FromResult(replacement);
            ct.Register(() =>
            {
                retiredBeforeCancellation = old.Disposed && player.Active is null;
                player.Fail(old); // An obsolete cancellation callback must not reenter Stop.
            });
            return Task.FromResult(old);
        });
        using var lifetime = player;
        player.SetContext(true, new object(), BrowseView.History, [A, B]);
        await player.SelectAsync(A);
        await player.SelectAsync(B);
        StateTests.Verify(retiredBeforeCancellation, "old native owner is retired and disposed before external cancellation can report failure");
        StateTests.Verify(old.Disposed && player.Active == replacement, "replacement uses the old owner's disposal path");
    }
    private static async Task Races()
    {
        foreach (var invalidation in new[] { "account", "settings", "navigation", "feed", "signout", "back", "close", "reselect" })
        {
            var late = new TaskCompletionSource<Handle>();
            var calls = 0;
            CancellationToken captured = default;
            var account = new object();
            IReadOnlyList<HistoryVideo> feed = [A, B];
            using var player = new PlaybackController<Handle>((_, ct) => { captured = ct; return ++calls == 1 ? late.Task : Task.FromResult(new Handle()); });
            player.SetContext(true, account, BrowseView.History, feed);
            var task = player.SelectAsync(A);
            var oldToken = captured;
            switch (invalidation)
            {
                case "account": player.SetContext(true, new object(), BrowseView.History, feed); break;
                case "settings": player.SetContext(true, account, BrowseView.Settings, feed); break;
                case "navigation": player.SetContext(true, account, BrowseView.Subscriptions, feed); break;
                case "feed": player.SetContext(true, account, BrowseView.History, [B]); break;
                case "signout": player.SetContext(false, null, BrowseView.History, []); break;
                case "back": player.Back(); break;
                case "close": player.Dispose(); break;
                case "reselect": await player.SelectAsync(B); break;
            }
            var stale = new Handle(); late.SetResult(stale); await task;
            StateTests.Verify(stale.Disposed && oldToken.IsCancellationRequested && !player.Busy, "stale native resource disposed and loading reset after " + invalidation);
            StateTests.Verify(player.Selected == (invalidation == "reselect" ? B : null), "stale selection cannot return after " + invalidation);
        }
        var attempts = 0;
        var current = new object();
        using var single = new PlaybackController<Handle>((_, _) => ++attempts == 1 ? Task.FromException<Handle>(new Exception("secret URL")) : Task.FromResult(new Handle()));
        single.SetContext(true, current, BrowseView.History, [A]);
        await single.SelectAsync(B);
        await single.SelectAsync(A with { Title = "stale copy" });
        StateTests.Verify(attempts == 0, "removed and copied cards cannot activate");
        await single.SelectAsync(A);
        StateTests.Verify(single.Error is not null && !single.Error.Contains("secret") && attempts == 1, "safe failure has no automatic retry loop");
        StateTests.Verify(single.Queue.Count == 0, "single video has no invented Up next");
        await single.NextAsync();
        StateTests.Verify(attempts == 1, "single video Next does not loop");
        await single.RetryAsync();
        var resource = single.Active!;
        single.Fail(new Handle());
        StateTests.Verify(single.Active == resource, "old native failure cannot stop replacement");
        single.Fail(resource);
        StateTests.Verify(resource.Disposed && single.Error is not null && attempts == 2, "native error offers explicit bounded retry");
        await single.RetryAsync();
        StateTests.Verify(single.Active is not null && attempts == 3, "single video retry requests fresh source");
        single.Back();
        await single.RetryAsync();
        StateTests.Verify(attempts == 3, "hidden retry cannot resurrect playback");
        Console.WriteLine("PASS: playback cancellation/stale completion matrix, membership, single-item retry and safe failures.");
    }
    private static async Task ResolverContract()
    {
        var resolver = new Resolver();
        var attachments = 0;
        bool failAttachment = false;
        using var player = new PlaybackController<Handle>(resolver, (media, ct) =>
        {
            attachments++;
            if (failAttachment) throw new PlaybackException("unsafe_resource", "secret URL");
            return Task.FromResult(new Handle());
        });
        var account = new object();
        IReadOnlyList<HistoryVideo> feed = [A];
        player.SetContext(true, account, BrowseView.History, feed);
        var pending = player.SelectAsync(A);
        player.Back();
        resolver.Completion.SetResult(Media());
        await pending;
        StateTests.Verify(attachments == 0 && resolver.Token.IsCancellationRequested, "late resolver cannot even create native source after Back");
        StateTests.Verify(resolver.Id == A.VideoId && resolver.Reads == 0, "selection passes only public ID to exact resolver API");
        resolver.Completion = new();
        var ready = player.SelectAsync(A);
        resolver.Completion.SetResult(Media()); await ready;
        StateTests.Verify(attachments == 1 && player.Active is not null, "resolved source attaches once through production factory");
        resolver.Completion = new();
        var expired = player.SelectAsync(A);
        resolver.Completion.SetResult(new PlaybackMedia(A.VideoId, "Expired", "Author", "", TimeSpan.FromMinutes(1), DateTimeOffset.MinValue, [], new Uri("https://www.youtube.com/yourtube-playback.mpd"), []));
        await expired;
        StateTests.Verify(attachments == 1 && player.Active is null && player.Error is not null, "expired resolver result offers retry without creating native source or looping");
        resolver.Completion = new();
        var unavailable = player.SelectAsync(A);
        resolver.Completion.SetException(new PlaybackException("unsafe_resource", "secret URL"));
        await unavailable;
        StateTests.Verify(attachments == 1 && player.Active is null && player.Error == "Couldn’t load the video stream. Retry, or open it on YouTube.", "stream failure does not imply a visibility restriction or expose details");
        resolver.Completion = new();
        var unsupported = player.SelectAsync(A);
        resolver.Completion.SetException(new PlaybackException("unsupported_media", "secret URL"));
        await unsupported;
        StateTests.Verify(attachments == 1 && player.Error == "No compatible stream was found for native playback. Retry, or open it on YouTube.", "unsupported stream is reported before native attachment");
        failAttachment = true;
        resolver.Completion = new();
        var attachFailed = player.SelectAsync(A);
        resolver.Completion.SetResult(Media());
        await attachFailed;
        StateTests.Verify(attachments == 2 && player.Error == "Couldn’t start native playback. Retry, or open it on YouTube.", "attachment failure is not mistaken for resolver failure with the same error code");
        Console.WriteLine("PASS: frozen IPlaybackResolver contract and canceled-resolution native-creation guard.");
    }
    private static PlaybackMedia Media() => new(A.VideoId, "Resolved title", "Resolved author", "Resolved description", TimeSpan.FromMinutes(1), DateTimeOffset.UtcNow.AddHours(1), [], new Uri("https://www.youtube.com/yourtube-playback.mpd"), []);
    private sealed class Resolver : IPlaybackResolver
    {
        public TaskCompletionSource<PlaybackMedia> Completion = new();
        public CancellationToken Token;
        public string? Id;
        public int Reads;
        public Task<PlaybackMedia> ResolveAsync(string videoId, CancellationToken cancellationToken = default) { Id = videoId; Token = cancellationToken; return Completion.Task; }
        public Task<PlaybackResource> ReadResourceAsync(PlaybackMedia media, Uri uri, ulong? offset, ulong? length, CancellationToken cancellationToken = default) { Reads++; throw new InvalidOperationException("state tests must not read native media"); }
    }
    private static Task ChangeQualityAsync(this PlaybackController<Handle> player, Handle owner, int? height,
        Func<Handle, int?, CancellationToken, Task<Handle>> prepare, Action<Handle, Handle> attach) =>
        player.ChangeQualityAsync(owner, height, (old, choice, lifetime, _) => prepare(old, choice, lifetime),
            (old, candidate, _, accept) => { attach(old, candidate); accept(); return Task.CompletedTask; });

    private sealed class Handle : IDisposable
    {
        public int DisposeCount { get; private set; }
        public bool Disposed => DisposeCount != 0;
        public void Dispose() => DisposeCount++;
    }
}
