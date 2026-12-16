using YourTube.Core;
using YourTube.Playback;

namespace YourTube.App;

// UI-thread state machine; injected resources make cancellation races testable without WinRT.
internal sealed class PlaybackController<T>(Func<string, CancellationToken, PlaybackTiming?, Task<T>> create,
    Func<PlaybackTiming?> startTiming) : IDisposable where T : class, IDisposable
{
    public PlaybackController(Func<string, CancellationToken, Task<T>> create) : this((id, ct, _) => create(id, ct), () => null) { }

    public PlaybackController(IPlaybackResolver resolver, Func<PlaybackMedia, CancellationToken, Task<T>> attach)
        : this((id, ct, _) => resolver.ResolveAsync(id, ct), (media, ct, _) => attach(media, ct), () => null) { }

    public PlaybackController(Func<string, CancellationToken, PlaybackTiming?, Task<PlaybackMedia>> resolve,
        Func<PlaybackMedia, CancellationToken, PlaybackTiming?, Task<T>> attach, Func<PlaybackTiming?> startTiming)
        : this(async (id, ct, timing) =>
        {
            timing?.Mark(PlaybackTimingStage.ResolveStarted);
            PlaybackMedia media;
            try
            {
                media = await resolve(id, ct, timing);
                ct.ThrowIfCancellationRequested();
                timing?.Mark(PlaybackTimingStage.ResolveCompleted);
            }
            catch (OperationCanceledException) when (ct.IsCancellationRequested)
            {
                timing?.Mark(PlaybackTimingStage.ResolveCanceled);
                throw;
            }
            catch (Exception error)
            {
                timing?.Mark(PlaybackTimingStage.ResolveFailed);
                throw new StreamLoadFailure(error is PlaybackException { Code: "unsupported_media" }
                    ? "No compatible stream was found for native playback. Retry, or open it on YouTube."
                    : "Couldn’t load the video stream. Retry, or open it on YouTube.", IsRetryable(error));
            }
            if (media.ExpiresAt <= DateTimeOffset.UtcNow)
                throw new StreamLoadFailure("The video stream expired. Retry, or open it on YouTube.", true);
            return await attach(media, ct, timing);
        }, startTiming) { }

    private sealed class StreamLoadFailure(string message, bool retryable) : Exception(message)
    {
        public bool Retryable { get; } = retryable;
    }

    private static bool IsRetryable(Exception error) => error is
        StreamLoadFailure { Retryable: true } or HttpRequestException or TimeoutException or OperationCanceledException or
        PlaybackException { Code: "unavailable" or "network_error" or "media_unavailable" or "expired" or "source_expired" or "native_source" };

    public HistoryVideo? Selected { get; private set; }
    public Func<string, CancellationToken, Task<int?>>? FindRecentProgressAsync { get; init; }
    public Func<TimeSpan, CancellationToken, Task>? StartupRetryDelay { get; init; }
    public TimeSpan? HistoryResumePosition(TimeSpan duration)
    {
        if (!resumeHistory || duration <= TimeSpan.Zero || Active is null || Selected is not { } video) return null;
        if (resumePositions.TryGetValue(video.VideoId, out var position))
            return position > TimeSpan.Zero && position < duration ? position : null;
        return (video.PercentWatched ?? recentProgress) is int percent && percent is > 0 and < 100
            ? duration * (percent / 100.0) : null;
    }

    public void RememberPosition(T source, TimeSpan position)
    {
        if (!ReferenceEquals(source, Active) || Selected is not { } video || position < TimeSpan.Zero) return;
        if (!resumePositions.ContainsKey(video.VideoId) && resumePositions.Count >= 256)
            resumePositions.Remove(resumePositions.Keys.First());
        resumePositions[video.VideoId] = position;
    }
    public T? Active { get; private set; }
    public bool Busy { get; private set; }
    public PlaybackTiming? StartupTiming { get; private set; }
    public int StartupRetryCount { get; private set; }
    public bool StartupAttemptIsAutomatic { get; private set; }
    public const int MaxAutomaticStartupRetries = 2;
    public int AutomaticStartupRetryNumber { get; private set; }
    public bool RetryingStartup => AutomaticStartupRetryNumber > 0 && Error is null &&
        (Busy || StartupTiming?.ReadStartup() is { IsFinal: false });
    public PlaybackStartupSnapshot? PreviousStartup { get; private set; }
    public string? Error { get; private set; }
    public bool QualityBusy => qualityCancellation is not null;
    public int? QualityHeight { get; private set; }
    public string? QualityError { get; private set; }
    public IReadOnlyList<HistoryVideo> Queue => Selected is null ? [] : feed.Where(v => v.VideoId != Selected.VideoId).ToArray();
    public event Action? Changed;
    private object? account;
    private BrowseView view;
    private IReadOnlyList<HistoryVideo> feed = [];
    private bool eligible;
    private bool resumeHistory;
    private int? recentProgress;
    private readonly Dictionary<string, TimeSpan> resumePositions = new(StringComparer.Ordinal);
    private bool disposed;
    private bool windowClosing;
    private long generation;
    private CancellationTokenSource? cancellation;
    private CancellationTokenSource? qualityCancellation;
    private T? qualityCandidate;

    public void SetContext(bool eligible, object? account, BrowseView view, IReadOnlyList<HistoryVideo> feed)
    {
        if (disposed) return;
        if (!ReferenceEquals(this.account, account) || account is null) resumePositions.Clear();
        if (!eligible || !ReferenceEquals(this.account, account) || this.view != view ||
            (!ReferenceEquals(this.feed, feed) && !IsFeedAppend(feed))) Back();
        this.eligible = eligible && account is not null && view != BrowseView.Settings;
        this.account = account; this.view = view; this.feed = feed;
    }

    private bool IsFeedAppend(IReadOnlyList<HistoryVideo> next)
    {
        if (feed.Count == 0 || next.Count <= feed.Count) return false;
        for (var i = 0; i < feed.Count; i++)
            if (!ReferenceEquals(feed[i], next[i])) return false;
        return true;
    }

    private bool CanSelect(HistoryVideo video) => !disposed && !windowClosing && eligible && feed.Any(v => ReferenceEquals(v, video)) && BrowserPolicy.VideoUri(video.VideoId) is not null;
    public Task SelectAsync(HistoryVideo video) => SelectAsync(video, resume: true);

    private async Task SelectAsync(HistoryVideo video, bool resume, bool retry = false, bool automatic = false)
    {
        if (!CanSelect(video)) return;
        var previousStartup = retry ? StartupTiming?.ReadStartup() : null;
        Stop();
        if (!automatic) AutomaticStartupRetryNumber = 0;
        StartupRetryCount = retry ? StartupRetryCount + 1 : 0;
        StartupAttemptIsAutomatic = automatic;
        PreviousStartup = previousStartup;
        Selected = video; Busy = true; Error = null; resumeHistory = resume; recentProgress = null;
        var timing = StartupTiming = startTiming();
        cancellation = new CancellationTokenSource();
        var token = cancellation.Token;
        var id = generation;
        Changed?.Invoke();
        try
        {
            token.ThrowIfCancellationRequested();
            // Run the optional selected-account lookup alongside the credential-free resolver.
            var loading = create(video.VideoId, token, timing);
            var progress = resume && view != BrowseView.History && video.PercentWatched is null &&
                !resumePositions.ContainsKey(video.VideoId) ? FindRecentProgressAsync?.Invoke(video.VideoId, token) : null;
            T? resource = await loading;
            try
            {
                if (id != generation || !CanSelect(video)) return;
                var percent = progress is null ? null : await progress.WaitAsync(token);
                if (id != generation || !CanSelect(video)) return;
                recentProgress = percent;
                Active = resource;
                resource = null;
            }
            finally { resource?.Dispose(); }
        }
        catch (Exception error)
        {
            if (id == generation)
            {
                timing?.FailStartup();
                if (IsRetryable(error) && ScheduleStartupRetry(video, resume) is { } recovery)
                {
                    await recovery;
                    return;
                }
                Error = error is StreamLoadFailure streamError ? streamError.Message
                    : "Couldn’t start native playback. Retry, or open it on YouTube.";
            }
        }
        finally
        {
            if (id == generation) { Busy = false; Changed?.Invoke(); }
        }
    }
    public Task RetryAsync() => Selected is { } video && !Busy ? SelectAsync(video, resumeHistory, retry: true) : Task.CompletedTask;
    public Task NextAsync() => Queue.FirstOrDefault() is { } video ? SelectAsync(video) : Task.CompletedTask;

    private Task? ScheduleStartupRetry(HistoryVideo video, bool resume)
    {
        if (StartupRetryDelay is not { } delay || AutomaticStartupRetryNumber >= MaxAutomaticStartupRetries || !CanSelect(video)) return null;
        Stop(); // Invalidate native callbacks and release the failed source before notifying the view.
        Busy = true;
        var number = ++AutomaticStartupRetryNumber;
        var token = (cancellation = new CancellationTokenSource()).Token;
        var owner = generation;
        Changed?.Invoke();
        return RetryWhenCurrentAsync();

        async Task RetryWhenCurrentAsync()
        {
            try { await delay(TimeSpan.FromMilliseconds(number == 1 ? 500 : 1500), token); }
            catch (OperationCanceledException) when (token.IsCancellationRequested) { return; }
            if (owner == generation && !token.IsCancellationRequested && ReferenceEquals(Selected, video))
                await SelectAsync(video, resume, retry: true, automatic: true);
        }
    }

    internal sealed class QualityRollbackException : Exception;

    // Preparation must not disturb the visible player. Confirmation owns native rollback and calls
    // accept synchronously only after the new attachment is ready; until then the old owner stays active.
    public async Task ChangeQualityAsync(T expected, int? height, Func<T, int?, CancellationToken, CancellationToken, Task<T>> prepare,
        Func<T, T, CancellationToken, Action, Task> confirm, TimeSpan? timeout = null)
    {
        if (Busy || QualityBusy || Selected is not { } video || !CanSelect(video)
            || !ReferenceEquals(Active, expected) || height is <= 0 || height == QualityHeight) return;

        var id = generation;
        var pending = new CancellationTokenSource();
        var token = pending.Token;
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(token);
        deadline.CancelAfter(timeout ?? TimeSpan.FromSeconds(15));
        qualityCancellation = pending;
        QualityError = null;
        var oldCancellation = cancellation;
        T? prepared = null;
        bool accepted = false;
        bool OwnsSwitch() => id == generation && ReferenceEquals(qualityCancellation, pending) && ReferenceEquals(Active, expected);
        try
        {
            Changed?.Invoke();
            if (!OwnsSwitch()) return;
            var operation = deadline.Token;
            prepared = await prepare(expected, height, token, operation);
            if (ReferenceEquals(prepared, expected)) prepared = null;
            if (!OwnsSwitch()) return;
            operation.ThrowIfCancellationRequested();
            if (prepared is null) throw new InvalidOperationException();
            // Confirmation may attach and start this source before accepting it. Let Stop
            // retire it synchronously rather than waiting for that continuation to unwind.
            var candidate = qualityCandidate = prepared;
            prepared = null;
            await confirm(expected, candidate, operation, () =>
            {
                if (!OwnsSwitch()) throw new OperationCanceledException();
                operation.ThrowIfCancellationRequested();

                // Transfer ownership before disposal/cancellation can report an old native failure.
                StartupTiming?.ReplaceStartupSource();
                cancellation = pending;
                qualityCancellation = null;
                Active = candidate;
                QualityHeight = height;
                qualityCandidate = null;
                accepted = true;
            });
            if (!accepted) throw new InvalidOperationException();
        }
        catch (QualityRollbackException)
        {
            if (OwnsSwitch()) Fail(expected);
            return;
        }
        catch (Exception)
        {
            if (OwnsSwitch()) QualityError = "Couldn’t change video quality. Try again.";
            return;
        }
        finally
        {
            try { prepared?.Dispose(); }
            finally
            {
                if (OwnsSwitch())
                {
                    qualityCancellation = null;
                    var abandoned = qualityCandidate; qualityCandidate = null;
                    try { abandoned?.Dispose(); }
                    finally
                    {
                        try { Cancel(pending); }
                        finally { if (id == generation && !QualityBusy) Changed?.Invoke(); }
                    }
                }
            }
        }

        try { expected.Dispose(); }
        finally
        {
            try { Cancel(oldCancellation); }
            finally { if (id == generation && ReferenceEquals(cancellation, pending)) Changed?.Invoke(); }
        }
    }

    public void Fail(T source) => Fail(source, historyResume: false);

    public void FailHistoryResume(T source) => Fail(source, historyResume: true);

    public Task FailInitialPlaybackAsync(T source, bool historyResume = false, bool canRetry = true)
    {
        if (!ReferenceEquals(source, Active)) return Task.CompletedTask;
        if (StartupTiming?.ReadStartup() is { Completed: < PlaybackStartupSnapshot.StepCount, EndedUnconfirmed: false, SourceReplaced: false } &&
            Selected is { } video)
        {
            StartupTiming.FailStartup();
            if (historyResume) resumeHistory = false;
            if (canRetry && ScheduleStartupRetry(video, resumeHistory) is { } recovery) return recovery;
            Fail(source, historyResume, duringStartup: true);
            return Task.CompletedTask;
        }
        Fail(source, historyResume);
        return Task.CompletedTask;
    }

    private void Fail(T source, bool historyResume, bool duringStartup = false)
    {
        if (!ReferenceEquals(source, Active)) return;
        StartupTiming?.FailStartup();
        Stop(); Busy = false;
        if (historyResume) resumeHistory = false;
        Error = historyResume
            ? "Couldn’t resume playback. Retry to start from the beginning, or open YouTube."
            : duringStartup ? "Couldn’t start native playback. Retry, or open it on YouTube."
            : "Playback stopped or its source expired. Retry to request a fresh source, or open YouTube.";
        Changed?.Invoke();
    }
    private void Stop()
    {
        generation++;
        var pending = cancellation; cancellation = null;
        var switching = qualityCancellation; qualityCancellation = null;
        var candidate = qualityCandidate; qualityCandidate = null;
        var old = Active; Active = null;
        QualityHeight = null; QualityError = null;
        try { old?.Dispose(); }
        finally
        {
            try { candidate?.Dispose(); }
            finally
            {
                try { Cancel(switching); }
                finally { Cancel(pending); }
            }
        }
    }
    private static void Cancel(CancellationTokenSource? source)
    {
        try { source?.Cancel(); }
        finally { source?.Dispose(); }
    }
    public void BeginWindowClose()
    {
        if (windowClosing) return;
        windowClosing = true;
        // Established playback remains available for the final History drain; pending startup cannot commit.
        if (Busy || StartupTiming?.ReadStartup() is { IsFinal: false }) StopForClose();
    }

    // Keep the selected card (and its History reporting owner) until the close drain ends.
    public void StopForClose()
    {
        Stop(); Busy = false; AutomaticStartupRetryNumber = 0;
        Changed?.Invoke();
    }

    public void Back()
    {
        var notify = Selected is not null || Active is not null || Busy || Error is not null;
        Stop(); Selected = null; Busy = false; Error = null; StartupTiming = null;
        StartupRetryCount = 0; StartupAttemptIsAutomatic = false; AutomaticStartupRetryNumber = 0; PreviousStartup = null;
        if (notify) Changed?.Invoke();
    }
    public void Dispose()
    {
        if (disposed) return;
        disposed = true; eligible = false; Back(); feed = []; resumePositions.Clear(); account = null; Changed = null;
    }
}
