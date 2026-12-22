using System.Globalization;
using YourTube.App;
using YourTube.Playback;

internal static class PlaybackProgressSummaryTests
{
    public static void Run()
    {
        var originalCulture = CultureInfo.CurrentCulture;
        try
        {
            CultureInfo.CurrentCulture = CultureInfo.GetCultureInfo("fr-FR");
            var version = new Version(1, 2, 3, 456);
            const int autoHeight = 720;
            var diagnostics = new StreamReachabilityDiagnostics(4, ReachabilityMode.Mixed, ReachabilityFallback.MissingLength,
                19, 3, 1, 2, 1, 1, 84, 315, 123) { PrefetchedTailRequests = 12, RepeatedFormatEntriesInPlan = 2 };
            var discovery = new StreamDiscoverySnapshot(null, [450, 1000, 50])
            {
                ReachabilityProgress = new(20, 20),
                ReachabilityDiagnostics = diagnostics
            };
            var success = new PlaybackStartupSnapshot(5, 2680, [1500, 180, 300, 400, 300], false, false) { Discovery = discovery };

            Equal("""
                Tuber 1.2.3 — Playback progress
                Startup: Playback started
                Total startup time: 2.680 s
                Auto startup quality preference: 720p
                Find video streams: 1.500 s
                  Get stream list from YouTube: 0.450 s
                  Check that streams are reachable: 1.000 s
                  Confirm compatible audio and video: 0.050 s
                  Streams checked: 20/20
                  Actual mode: Mixed · Peak in flight: 4
                  Fallback reason: Missing stream length
                  CDN requests: 19 tail · 3 size · 1 other · 2 redirect hops
                  Retries: 1 probe · 1 player
                  Prefetched tail requests: 12 · Repeated format entries in latest plan: 2
                  Median check: 84 ms · Slowest check: 315 ms
                  Final quarter: 123 ms
                Prepare stream data: 0.180 s
                Set up the player: 0.300 s
                Player ready: 0.400 s
                  Parent time ends at Media opened. Details cover startup up to advancing playback.
                  Milestones are from attempt start. Durations can overlap; do not add them.
                  Media opened: Not observed
                  Play requested: Not observed
                  First audio read: Not observed
                  First video read: Not observed
                  Initial buffering: Not observed
                  Decoder initialization: Not exposed by Windows
                  Read retries: No app-managed retries on native reads; Windows and HTTP-internal retries are not exposed.
                Start playback: 0.300 s
                """.ReplaceLineEndings("\n"), PlaybackProgressSummary.Format(success, autoHeight, version), "exact allowlisted summary and invariant timing");

            var observed = success with { PlayerReady = new(2060, 1740, new(1900, 1910, 2030), new(1880, 2000, 2190), 2100, 2350) };
            var observedText = PlaybackProgressSummary.Format(observed, autoHeight, version);
            Check(observedText.Contains("  Media opened: 2.060 s\n  Play requested: 1.740 s\n" +
                "  First audio read: requested at 1.900 s · first byte: 1.910 s · validated completion: 2.030 s (0.130 s duration)\n" +
                "  First video read: requested at 1.880 s · first byte: 2.000 s · validated completion: 2.190 s (0.310 s duration)\n" +
                "  Initial buffering: started at 2.100 s · ended at 2.350 s (0.250 s duration)\n"),
                "copy always includes ordered labels and overlapping numeric milestones, even with no disclosure state");

            var failed = new PlaybackStartupSnapshot(0, 890, [890, null, null, null, null], true, false)
            {
                Discovery = new(StreamDiscoveryStep.Reachability, [450, 440, null])
                {
                    ReachabilityProgress = new(8, 20),
                    ReachabilityDiagnostics = diagnostics with { MedianCheckMs = null }
                }
            };
            var partial = PlaybackProgressSummary.Format(failed, 0, version);
            const string videoId = "Abc_def-123";
            var initial = PlaybackProgressSummary.Format(failed, 0, version, videoId);
            Check(initial.Contains("YouTube video ID: Abc_def-123\nPlayback attempt: Initial\n" +
                "CPU load before/after retry (if known): [add here]\nStartup: Couldn’t start playback") &&
                !initial.Contains("Previous startup:"), "first copy identifies the video and asks for CPU context without guessing it");
            var retry = PlaybackProgressSummary.Format(success, autoHeight, version, videoId, 2, failed);
            Check(retry.Contains("YouTube video ID: Abc_def-123\nPlayback attempt: Retry 2\n" +
                "Previous startup: Couldn’t start playback (0.890 s)\n" +
                "Previous failed step: Find video streams\n" +
                "CPU load before/after retry (if known): [add here]\nStartup: Playback started"),
                "a successful retry copies both startup outcomes without copying arbitrary diagnostics from the prior attempt");
            Equal(retry.Replace("Playback attempt: Retry 2", "Playback attempt: Automatic retry 2", StringComparison.Ordinal),
                PlaybackProgressSummary.Format(success, autoHeight, version, videoId, 2, failed, automatic: true),
                "automatic recovery is distinguishable without losing the immediate prior outcome");
            var denied = new PlaybackStartupSnapshot(1, 1200, [100, 1100, null, null, null], true, false)
                { PreparationHttpError = new(PlaybackTimingStage.PreparationIndexVerificationHttpError, 403) };
            const string rejection = "Verify last indexed media byte · HTTP 403";
            Check(PlaybackProgressSummary.Format(denied, autoHeight, version).Contains("Prepare stream data: 1.100 s (failed)\n  Last HTTP error: " + rejection),
                "the current attempt includes its sanitized request stage and status");
            var recovered = PlaybackProgressSummary.Format(success, autoHeight, version, videoId, 1, denied, automatic: true);
            Check(recovered.Contains("Previous failed step: Prepare stream data\nPrevious stream preparation HTTP error: " + rejection) &&
                !recovered.Contains("Last HTTP error:"), "a recovered attempt retains the previous rejection without attributing it to the current attempt");
            foreach (var error in new[] { new PreparationHttpErrorSnapshot(PlaybackTimingStage.PreparationPrefixHttpError, 200), new((PlaybackTimingStage)999, 403) })
                Check(!PlaybackProgressSummary.Format(denied with { PreparationHttpError = error }, autoHeight, version).Contains("Last HTTP error:"),
                    "invalid statuses and unknown stages are never copied");
            foreach (var invalidId in new[] { videoId + "\n", "https://www.youtube.com/watch?v=" + videoId, "aaaaaaaaaaé" })
                Equal(partial, PlaybackProgressSummary.Format(failed, 0, version, invalidId), "no arbitrary source identity or raw URL in the copy");
            Check(partial.Contains("Startup: Couldn’t start playback\nTotal startup time: 0.890 s") &&
                partial.Contains("Auto startup quality preference: Let Windows decide") &&
                partial.Contains("Find video streams: 0.890 s (failed)") &&
                partial.Contains("Check that streams are reachable: 0.440 s (failed)") &&
                partial.Contains("Streams checked: 8/20") && partial.Contains("Slowest check: 315 ms") &&
                !partial.Contains("Median check") && !partial.Contains("Final quarter") &&
                partial.Contains("Prepare stream data: Not run"), "a partial failure keeps observed details without a final-quarter claim");

            var loading = failed with { Failed = false, Discovery = failed.Discovery with { ReachabilityProgress = null, ReachabilityDiagnostics = null } };
            var loadingText = PlaybackProgressSummary.Format(loading, autoHeight, version);
            Check(loadingText.Contains("Startup: 0 of 5 steps complete") &&
                loadingText.Contains("Find video streams: 0.890 s (so far)") &&
                loadingText.Contains("Prepare stream data: Waiting") && !loadingText.Contains("Streams checked") &&
                !loadingText.Contains("Actual mode") && !loadingText.Contains("Final quarter"), "missing data has no fabricated counts, mode, or timings");
            var ended = PlaybackProgressSummary.Format(loading with { EndedUnconfirmed = true }, autoHeight, version);
            Check(ended.Contains("Startup: Video ended before startup was confirmed") &&
                ended.Contains("Find video streams: 0.890 s (not confirmed)") && !ended.Contains("so far"),
                "ended but unconfirmed is distinct from active and failed");

            var smallList = PlaybackProgressSummary.ReachabilityLines(discovery with { ReachabilityProgress = new(3, 3) });
            Check(!smallList.Any(line => line.StartsWith("Final quarter:", StringComparison.Ordinal)), "fewer than four checks cannot show a final quarter");
            var visibleDetails = PlaybackProgressSummary.ReachabilityLines(discovery, includeCount: false);
            Check(!visibleDetails.Contains("Streams checked: 20/20") && visibleDetails.Contains("Actual mode: Mixed · Peak in flight: 4"),
                "the disclosure retains diagnostics without repeating the checked count shown by its reachability row");

            var specific = discovery with { ReachabilityDiagnostics = diagnostics with { Fallback = ReachabilityFallback.ExistingLanguageParameter } };
            const string specificLabel = "Fallback reason: Stream URL already has a language parameter";
            Check(PlaybackProgressSummary.ReachabilityLines(specific).Contains(specificLabel), "the disclosure shows the fixed eligibility label");
            Equal(PlaybackProgressSummary.Format(success, autoHeight, version).Replace("Fallback reason: Missing stream length", specificLabel, StringComparison.Ordinal),
                PlaybackProgressSummary.Format(success with { Discovery = specific }, autoHeight, version), "the eligibility label is the only copied change");

            foreach (var (mode, label) in new[] { (ReachabilityMode.Sequential, "Sequential"), (ReachabilityMode.Parallel, "Parallel"), ((ReachabilityMode)999, "Unknown") })
            {
                var lines = PlaybackProgressSummary.ReachabilityLines(discovery with
                {
                    ReachabilityDiagnostics = diagnostics with { Mode = mode, Fallback = (ReachabilityFallback)999 }
                });
                Check(lines.Contains($"Actual mode: {label} · Peak in flight: 4") && lines.Contains("Fallback reason: Unknown"),
                    "unknown enum values are not interpolated");
            }
            Console.WriteLine("Playback progress summary tests passed.");
        }
        finally { CultureInfo.CurrentCulture = originalCulture; }
    }

    static void Check(bool condition, string description)
    {
        if (!condition) throw new InvalidOperationException(description);
    }

    static void Equal(string expected, string actual, string description) => Check(expected == actual, $"{description}\nExpected:\n{expected}\nActual:\n{actual}");
}
