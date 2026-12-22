using YourTube.Playback;

namespace YourTube.App;

internal static class PlaybackProgressSummary
{
    public const int PlayerReadyStep = 3;
    public static IReadOnlyList<string> StartupLabels { get; } = Array.AsReadOnly(new[]
    {
        "Find video streams", "Prepare stream data", "Set up the player", "Player ready", "Start playback"
    });
    public static IReadOnlyList<string> DiscoveryLabels { get; } = Array.AsReadOnly(new[]
    {
        "Get stream list from YouTube", "Check that streams are reachable", "Confirm compatible audio and video"
    });

    // Only typed, non-identifying values enter the summary; never copy UI errors or provider text.
    public static IReadOnlyList<string> ReachabilityLines(StreamDiscoverySnapshot discovery, bool includeCount = true)
    {
        var lines = new List<string>();
        var progress = discovery.ReachabilityProgress;
        if (includeCount && progress is { } count)
            lines.Add(FormattableString.Invariant($"Streams checked: {count.Checked}/{count.Total}"));
        if (discovery.ReachabilityDiagnostics is not { } diagnostics) return lines;

        string mode = diagnostics.Mode switch
        {
            ReachabilityMode.Sequential => "Sequential",
            ReachabilityMode.Parallel => "Parallel",
            ReachabilityMode.Mixed => "Mixed",
            _ => "Unknown"
        };
        lines.Add(diagnostics.PeakInFlight == 0 ? "No CDN checks dispatched" :
            FormattableString.Invariant($"Actual mode: {mode} · Peak in flight: {diagnostics.PeakInFlight}"));
        if (diagnostics.Fallback != ReachabilityFallback.None)
            lines.Add("Fallback reason: " + (diagnostics.Fallback switch
            {
                ReachabilityFallback.MissingLength => "Missing stream length",
                ReachabilityFallback.ExternalManifest => "External manifest",
                ReachabilityFallback.CipheredUrl => "Ciphered stream URL",
                ReachabilityFallback.UnpredictableRequests => "Unpredictable requests",
                ReachabilityFallback.RequestMismatch => "Request mismatch",
                ReachabilityFallback.NoPlayerResponse => "No successful player response before checks",
                ReachabilityFallback.NoStreamList => "No stream list in player response",
                ReachabilityFallback.UnreadablePlayerResponse => "Unreadable or ambiguous player response",
                ReachabilityFallback.PlayerNotConfirmedPlayable => "Player response did not confirm playability",
                ReachabilityFallback.InvalidStreamEntry => "Invalid stream entry",
                ReachabilityFallback.UnsupportedStreamUrl => "Unsupported stream URL",
                ReachabilityFallback.ExistingRangeParameter => "Stream URL already has a byte-range parameter",
                ReachabilityFallback.DuplicateStreamUrl => "Duplicate stream URL",
                ReachabilityFallback.NoDirectCandidates => "No direct stream URLs",
                ReachabilityFallback.MissingDirectUrl => "A stream entry has no direct URL",
                ReachabilityFallback.InvalidFormatId => "Missing or invalid stream format ID",
                ReachabilityFallback.DuplicateFormatId => "Duplicate stream format ID",
                ReachabilityFallback.InvalidLength => "Invalid stream length",
                ReachabilityFallback.ExistingLanguageParameter => "Stream URL already has a language parameter",
                _ => "Unknown"
            }));
        lines.Add(FormattableString.Invariant($"CDN requests: {diagnostics.TailRequests} tail · {diagnostics.SizeRequests} size · {diagnostics.OtherRequests} other · {diagnostics.RedirectHops} redirect hops"));
        lines.Add(FormattableString.Invariant($"Retries: {diagnostics.ProbeRetries} probe · {diagnostics.PlayerRetries} player"));
        var prefetch = FormattableString.Invariant($"Prefetched tail requests: {diagnostics.PrefetchedTailRequests}");
        if (diagnostics.RepeatedFormatEntriesInPlan is int repeated)
            prefetch += FormattableString.Invariant($" · Repeated format entries in latest plan: {repeated}");
        lines.Add(prefetch);
        var samples = new List<string>(2);
        if (diagnostics.MedianCheckMs is long median) samples.Add(FormattableString.Invariant($"Median check: {median} ms"));
        if (diagnostics.SlowestCheckMs is long slowest) samples.Add(FormattableString.Invariant($"Slowest check: {slowest} ms"));
        if (samples.Count > 0) lines.Add(string.Join(" · ", samples));
        if (progress is { Total: >= 4 } full && full.Checked == full.Total && diagnostics.FinalQuarterMs is long finalQuarter)
            lines.Add(FormattableString.Invariant($"Final quarter: {finalQuarter} ms"));
        return lines;
    }

    public static IReadOnlyList<string> PlayerReadyLines(PlaybackStartupSnapshot state)
    {
        var ready = state.PlayerReady;
        var lines = new List<string>
        {
            "Parent time ends at Media opened. Details cover startup up to advancing playback.",
            "Milestones are from attempt start. Durations can overlap; do not add them.",
            "Media opened: " + Observed(ready.MediaOpenedMs),
            "Play requested: " + Observed(ready.PlayRequestedMs),
            Read("First audio read", ready.Audio),
            Read("First video read", ready.Video),
            ready.BufferingStartedMs is long start
                ? $"Initial buffering: started at {Seconds(start)} · " + (ready.BufferingEndedMs is long end
                    ? $"ended at {Seconds(end)} ({Seconds(end - start)} duration)" : "end " + Missing().ToLowerInvariant())
                : "Initial buffering: " + Missing(),
            "Decoder initialization: Not exposed by Windows",
            "Read retries: No app-managed retries on native reads; Windows and HTTP-internal retries are not exposed."
        };
        return lines;

        string Missing() => state.IsFinal ? "Not observed" : "Not yet observed";
        string Observed(long? elapsed) => elapsed is long ms ? Seconds(ms) : Missing();
        string Read(string label, StartupReadSnapshot read) => read.StartedMs is long dispatch
            ? $"{label}: requested at {Seconds(dispatch)} · first byte: {Observed(read.FirstByteMs)} · validated completion: {Observed(read.CompletedMs)}" +
                (read.CompletedMs is long completed ? $" ({Seconds(completed - dispatch)} duration)" : string.Empty)
            : $"{label}: {Missing()}";
    }

    private static string Result(PlaybackStartupSnapshot state) =>
        state.Failed ? "Couldn’t start playback" : state.EndedUnconfirmed ? "Video ended before startup was confirmed" :
        state.SourceReplaced ? "Original source replaced before startup was confirmed" :
        state.IsFinal ? "Playback started" : FormattableString.Invariant($"{state.Completed} of {PlaybackStartupSnapshot.StepCount} steps complete");

    public static string Format(PlaybackStartupSnapshot state, int autoHeight, Version version,
        string? videoId = null, int retryCount = 0, PlaybackStartupSnapshot? previous = null, bool automatic = false)
    {
        var lines = new List<string> { $"Tuber {version.ToString(3)} — Playback progress" };
        if (videoId is not null && BrowserPolicy.VideoUri(videoId) is not null)
        {
            lines.Add($"YouTube video ID: {videoId}");
            lines.Add(retryCount > 0
                ? FormattableString.Invariant($"Playback attempt: {(automatic ? "Automatic retry" : "Retry")} {retryCount}")
                : "Playback attempt: Initial");
            if (retryCount > 0 && previous is not null)
            {
                lines.Add($"Previous startup: {Result(previous)} ({Seconds(previous.ElapsedMs)})");
                if (previous.Failed && previous.Completed >= 0 && previous.Completed < StartupLabels.Count)
                    lines.Add($"Previous failed step: {StartupLabels[previous.Completed]}");
                if (PreparationHttpError(previous) is { } previousError)
                    lines.Add($"Previous stream preparation HTTP error: {previousError}");
            }
            lines.Add("CPU load before/after retry (if known): [add here]");
        }
        lines.Add($"Startup: {Result(state)}");
        lines.Add($"Total startup time: {Seconds(state.ElapsedMs)}");
        lines.Add("Auto startup quality preference: " + (autoHeight == 0 ? "Let Windows decide" : FormattableString.Invariant($"{autoHeight}p")));
        for (int i = 0; i < StartupLabels.Count; i++)
        {
            lines.Add($"{StartupLabels[i]}: {Stage(state, state.StepDurations[i], i == state.Completed)}");
            if (i == 1 && PreparationHttpError(state) is { } error)
                lines.Add($"  Last HTTP error: {error}");
            if (i == PlayerReadyStep) lines.AddRange(PlayerReadyLines(state).Select(line => "  " + line));
            if (i != 0) continue;
            for (int j = 0; j < DiscoveryLabels.Count; j++)
            {
                var duration = state.Discovery.Durations[j];
                string label = duration is null && state.Completed > 0 ? "Not needed" : Stage(state, duration, state.Discovery.Current == (StreamDiscoveryStep)j);
                lines.Add($"  {DiscoveryLabels[j]}: {label}");
            }
            lines.AddRange(ReachabilityLines(state.Discovery).Select(line => "  " + line));
        }
        return string.Join('\n', lines);
    }

    private static string? PreparationHttpError(PlaybackStartupSnapshot state)
    {
        if (state.PreparationHttpError is not { HttpStatus: >= 400 and <= 599 } error) return null;
        var stage = error.Stage switch
        {
            PlaybackTimingStage.PreparationPrefixHttpError => "Read MP4 header",
            PlaybackTimingStage.PreparationExpandedPrefixHttpError => "Read expanded MP4 header",
            PlaybackTimingStage.PreparationIndexVerificationHttpError => "Verify last indexed media byte",
            _ => null
        };
        return stage is null ? null : FormattableString.Invariant($"{stage} · HTTP {error.HttpStatus}");
    }

    private static string Stage(PlaybackStartupSnapshot state, long? elapsed, bool current)
    {
        if (elapsed is not long ms) return state.IsFinal ? "Not run" : "Waiting";
        return Seconds(ms) + (!current ? string.Empty : state.Failed ? " (failed)" : state.IsFinal ? " (not confirmed)" : " (so far)");
    }

    private static string Seconds(long ms) => FormattableString.Invariant($"{ms / 1000m:0.000} s");
}
