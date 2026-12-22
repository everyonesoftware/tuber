namespace YourTube.Playback;

public sealed record PlaybackStartupSnapshot(int Completed, long ElapsedMs, IReadOnlyList<long?> StepDurations, bool Failed, bool EndedUnconfirmed)
{
    public const int StepCount = 5;
    public bool IsFinal => Completed == StepCount || Failed || EndedUnconfirmed || SourceReplaced;
    public bool SourceReplaced { get; init; }
    public StreamDiscoverySnapshot Discovery { get; init; } = new(null, new long?[StreamDiscoverySnapshot.StepCount]);
    public PlayerReadySnapshot PlayerReady { get; init; } = new();
    public PreparationHttpErrorSnapshot? PreparationHttpError { get; init; }
}

public readonly record struct PreparationHttpErrorSnapshot(PlaybackTimingStage Stage, int HttpStatus);
public readonly record struct StartupReadSnapshot(long? StartedMs, long? FirstByteMs, long? CompletedMs);
public sealed record PlayerReadySnapshot(long? MediaOpenedMs = null, long? PlayRequestedMs = null,
    StartupReadSnapshot Audio = default, StartupReadSnapshot Video = default,
    long? BufferingStartedMs = null, long? BufferingEndedMs = null);

public enum StreamDiscoveryStep { StreamList, Reachability, Compatibility }
public readonly record struct StreamCheckProgress(int Checked, int Total);
public enum ReachabilityMode { Sequential, Parallel, Mixed }
public enum ReachabilityFallback
{
    None, MissingLength, ExternalManifest, CipheredUrl, UnpredictableRequests, RequestMismatch,
    NoPlayerResponse, NoStreamList, UnreadablePlayerResponse, PlayerNotConfirmedPlayable, InvalidStreamEntry,
    UnsupportedStreamUrl, ExistingRangeParameter, DuplicateStreamUrl, NoDirectCandidates,
    MissingDirectUrl, InvalidFormatId, DuplicateFormatId, InvalidLength, ExistingLanguageParameter
}
public sealed record StreamReachabilityDiagnostics(int PeakInFlight, ReachabilityMode Mode, ReachabilityFallback Fallback,
    int TailRequests, int SizeRequests, int OtherRequests, int RedirectHops, int ProbeRetries, int PlayerRetries,
    long? MedianCheckMs, long? SlowestCheckMs, long? FinalQuarterMs)
{
    public int PrefetchedTailRequests { get; init; }
    public int? RepeatedFormatEntriesInPlan { get; init; }
}
public sealed record StreamDiscoverySnapshot(StreamDiscoveryStep? Current, IReadOnlyList<long?> Durations)
{
    public const int StepCount = 3;
    public StreamCheckProgress? ReachabilityProgress { get; init; }
    public StreamReachabilityDiagnostics? ReachabilityDiagnostics { get; init; }
}

// One small in-memory timeline per startup attempt, shared by resolver and native callbacks.
internal sealed class PlaybackStartup
{
    private readonly object gate = new();
    private readonly long?[] started = new long?[PlaybackStartupSnapshot.StepCount + 1];
    private readonly long?[] discoveryStarted = new long?[StreamDiscoverySnapshot.StepCount];
    private StreamDiscoveryStep? discoveryStep;
    private StreamCheckProgress? reachabilityProgress;
    private StreamReachabilityDiagnostics? reachabilityDiagnostics;
    private int current;
    private long? stoppedAt;
    private bool failed;
    private bool sourceReplaced;
    private (TimeSpan Position, long Elapsed)? previousSample;
    private int forwardSamples;
    private long firstForwardSample;
    private PlayerReadySnapshot playerReady = new();
    private PreparationHttpErrorSnapshot? preparationHttpError;

    public PlaybackStartup() => started[0] = 0;

    public void RecordReachabilityProgress(StreamCheckProgress? progress)
    {
        lock (gate)
            if (stoppedAt is null && current == 0 && discoveryStep != StreamDiscoveryStep.Compatibility)
                reachabilityProgress = progress;
    }

    public void RecordReachabilityDiagnostics(StreamReachabilityDiagnostics diagnostics)
    {
        lock (gate)
            if (stoppedAt is null && current == 0 && discoveryStep != StreamDiscoveryStep.Compatibility)
                reachabilityDiagnostics = diagnostics;
    }

    public void RecordPreparationHttpError(PreparationHttpErrorSnapshot error)
    {
        lock (gate)
            if (stoppedAt is null && current == 1)
                preparationHttpError = error;
    }

    public void Record(PlaybackTimingStage stage, long elapsed)
    {
        if (stage == PlaybackTimingStage.NativePlaybackEnded) { Stop(elapsed, isFailure: false); return; }
        lock (gate)
        {
            if (!IsCollecting) return;
            playerReady = stage switch
            {
                PlaybackTimingStage.NativePlayerOpened when playerReady.MediaOpenedMs is null => playerReady with { MediaOpenedMs = elapsed },
                PlaybackTimingStage.NativePlayRequested when playerReady.PlayRequestedMs is null => playerReady with { PlayRequestedMs = elapsed },
                PlaybackTimingStage.NativeBufferingStarted when playerReady.BufferingStartedMs is null => playerReady with { BufferingStartedMs = elapsed },
                PlaybackTimingStage.NativeBufferingEnded when playerReady.BufferingStartedMs is long start && elapsed >= start && playerReady.BufferingEndedMs is null =>
                    playerReady with { BufferingEndedMs = elapsed },
                _ => playerReady
            };
            if (current == 0)
            {
                var step = stage switch
                {
                    PlaybackTimingStage.StreamManifestStarted => StreamDiscoveryStep.StreamList,
                    PlaybackTimingStage.StreamReachabilityStarted => StreamDiscoveryStep.Reachability,
                    PlaybackTimingStage.StreamManifestCompleted => StreamDiscoveryStep.Compatibility,
                    _ => (StreamDiscoveryStep?)null
                };
                if (step is { } next && (discoveryStep is null || next > discoveryStep))
                {
                    discoveryStarted[(int)next] = Math.Max(elapsed, discoveryStep is { } prior ? discoveryStarted[(int)prior]!.Value : 0);
                    discoveryStep = next;
                }
            }
            Advance(stage switch
            {
                PlaybackTimingStage.CompatibleStreamsFound => 1,
                PlaybackTimingStage.NativeSourceStarted => 2,
                PlaybackTimingStage.NativeSourceCreated => 3,
                PlaybackTimingStage.NativePlayerOpened => 4,
                _ => -1
            }, elapsed);
        }
    }

    private bool IsCollecting => stoppedAt is null && current < PlaybackStartupSnapshot.StepCount;

    public bool BeginRead(bool video, long elapsed)
    {
        lock (gate)
        {
            if (!IsCollecting || (video ? playerReady.Video : playerReady.Audio).StartedMs is not null) return false;
            var read = new StartupReadSnapshot(elapsed, null, null);
            playerReady = video ? playerReady with { Video = read } : playerReady with { Audio = read };
            return true;
        }
    }

    public void ReadProgress(bool video, bool completed, long elapsed)
    {
        lock (gate)
        {
            if (!IsCollecting) return;
            var read = video ? playerReady.Video : playerReady.Audio;
            if (read.StartedMs is not long start || elapsed < start) return;
            read = completed ? read with { CompletedMs = read.CompletedMs ?? elapsed } : read with { FirstByteMs = read.FirstByteMs ?? elapsed };
            playerReady = video ? playerReady with { Video = read } : playerReady with { Audio = read };
        }
    }

    private void Advance(int next, long elapsed)
    {
        if (next < 0) return;
        lock (gate)
        {
            if (stoppedAt is not null || next <= current) return;
            started[next] = Math.Max(started[current]!.Value, elapsed);
            current = next;
        }
    }

    public void ObserveClock(TimeSpan? playingPosition, long elapsed, double rate = 1)
    {
        lock (gate)
        {
            if (current != PlaybackStartupSnapshot.StepCount - 1 || stoppedAt is not null) return;
            var previous = previousSample;
            previousSample = playingPosition is { } sample ? (sample, elapsed) : null;
            if (playingPosition is not { } position || previous is not { } prior)
            {
                forwardSamples = 0;
                return;
            }
            var delta = (position - prior.Position).TotalMilliseconds;
            var interval = elapsed - prior.Elapsed;
            if (interval <= 0 || interval > 2000 || !double.IsFinite(rate) || rate <= 0 || delta < 0 || delta > interval * rate + 250)
            {
                forwardSamples = 0;
                return;
            }
            // One position jump is not playback. Don't depend on a separate seek-complete event.
            if (delta > 0)
            {
                if (++forwardSamples == 1) firstForwardSample = elapsed;
                else Advance(PlaybackStartupSnapshot.StepCount, elapsed);
            }
        }
    }

    public void Fail(long elapsed) => Stop(elapsed, isFailure: true);

    public void ReplaceSource(long elapsed) => Stop(elapsed, isFailure: false, replaced: true);

    private void Stop(long elapsed, bool isFailure, bool replaced = false)
    {
        lock (gate)
        {
            if (current == PlaybackStartupSnapshot.StepCount || stoppedAt is not null) return;
            stoppedAt = Math.Max(started[current]!.Value, elapsed);
            failed = isFailure;
            sourceReplaced = replaced;
        }
    }

    public PlaybackStartupSnapshot Read(long elapsed)
    {
        lock (gate)
        {
            long total = stoppedAt ?? (current == PlaybackStartupSnapshot.StepCount ? started[current]!.Value : Math.Max(started[current]!.Value, elapsed));
            var durations = new long?[PlaybackStartupSnapshot.StepCount];
            for (int i = 0; i < durations.Length; i++)
                if (started[i] is long start) durations[i] = i == current ? total - start : started[i + 1] - start;
            var discovery = new long?[StreamDiscoverySnapshot.StepCount];
            long end = started[1] ?? total;
            for (int i = discovery.Length - 1; i >= 0; i--)
                if (discoveryStarted[i] is long start)
                {
                    discovery[i] = Math.Max(0, end - start);
                    end = start;
                }
            // Confirm sustained movement before freezing, but exclude events after its first advancing sample.
            long cutoff = current == PlaybackStartupSnapshot.StepCount ? firstForwardSample : total;
            long? BeforeCutoff(long? timestamp) => timestamp <= cutoff ? timestamp : null;
            StartupReadSnapshot InitialRead(StartupReadSnapshot read) => new(BeforeCutoff(read.StartedMs),
                BeforeCutoff(read.FirstByteMs), BeforeCutoff(read.CompletedMs));
            return new(current, total, durations, failed, stoppedAt is not null && !failed && !sourceReplaced)
            {
                SourceReplaced = sourceReplaced,
                PreparationHttpError = preparationHttpError,
                PlayerReady = new(BeforeCutoff(playerReady.MediaOpenedMs), BeforeCutoff(playerReady.PlayRequestedMs),
                    InitialRead(playerReady.Audio), InitialRead(playerReady.Video), BeforeCutoff(playerReady.BufferingStartedMs),
                    BeforeCutoff(playerReady.BufferingEndedMs)),
                Discovery = new(current == 0 ? discoveryStep : null, discovery)
                    { ReachabilityProgress = reachabilityProgress, ReachabilityDiagnostics = reachabilityDiagnostics }
            };
        }
    }
}
