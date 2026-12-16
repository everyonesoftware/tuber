using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml.Controls;
using Windows.Media.Playback;
using YourTube.Playback;

namespace YourTube.App;

// One owner for the adapter, player and element attachment. Always open and dispose on the UI thread.
internal sealed class NativePlaybackSession(NativePlaybackSource source, MediaPlayerElement element, PlaybackMedia? catalog = null) : IDisposable
{
    private readonly DispatcherQueue dispatcher = element.DispatcherQueue;
    private DispatcherQueueTimer? expiryTimer;
    private MediaPlayer? player;
    private const int FailedBit = 1;
    private const int RetiredBit = 2;
    private int state;
    private bool attached;
    private long diagnosticPlayStartTicks = -1;
    private int diagnosticProgressRecorded;
    private Action? restoreTransport;
    private bool IsRetired => (Volatile.Read(ref state) & RetiredBit) != 0;
    private readonly TaskCompletionSource<bool> opened = new(TaskCreationOptions.RunContinuationsAsynchronously);
    private readonly TaskCompletionSource failed = new(TaskCreationOptions.RunContinuationsAsynchronously);
    public PlaybackMedia Media => source.Media;
    public PlaybackTiming? Timing => source.Timing;
    public PlaybackMedia Catalog { get; } = catalog ?? source.Media;
    public bool IsOpened => opened.Task.IsCompletedSuccessfully && opened.Task.Result;
    public bool StartingFromPosition { get; private set; }
    public MediaPlayer Player => player ?? throw new InvalidOperationException("No active native player.");
    public MediaPlaybackItem Item { get; private set; } = null!;
    public bool HasFailed => source.HasFailed || (Volatile.Read(ref state) & FailedBit) != 0;
    public bool CallbackFailed => source.HasFailed;
    public bool StartupRetryAllowed => source.StartupRetryAllowed;
    public int OutstandingDownloads => source.OutstandingDownloads;
    public int SuccessfulDownloads => source.SuccessfulDownloads;
    private bool playerClosedCleanly;
    public bool TeardownCompleted => playerClosedCleanly && source.TeardownCompleted;
    public event Action? Failed;

    public MediaPlayer Prepare(bool muted = false)
    {
        player = new MediaPlayer { AutoPlay = false, IsMuted = muted };
        return player;
    }

    public void Open(bool attach = true)
    {
        var current = Player;
        Timing?.Mark(PlaybackTimingStage.NativePlayerOpening);
        if (!attach) current.CommandManager.IsEnabled = false;
        source.Failed += ReportFailure;
        current.MediaFailed += MediaFailed;
        current.MediaOpened += MediaOpened;
        current.MediaEnded += MediaEnded;
        if (Timing is { IsRecordingFile: true })
            NativePlaybackSource.Attempt(() => current.PlaybackSession.PositionChanged += PositionChanged);
        if (Timing is { IsRecordingFile: true } or { TracksStartup: true })
        {
            NativePlaybackSource.Attempt(() => current.PlaybackSession.BufferingStarted += BufferingStarted);
            NativePlaybackSource.Attempt(() => current.PlaybackSession.BufferingEnded += BufferingEnded);
        }
        if (source.HasFailed) { ReportFailure(); return; }
        Item = new MediaPlaybackItem(source.Source);
        if (attach) Attach();
        current.Source = Item;
        expiryTimer = dispatcher.CreateTimer();
        expiryTimer.Interval = TimeSpan.FromSeconds(10);
        expiryTimer.Tick += (_, _) =>
        {
            if (Media.ExpiresAt > DateTimeOffset.UtcNow) return;
            if (ReportFailureOnce()) Timing?.Mark(PlaybackTimingStage.NativeSourceExpired);
        };
        expiryTimer.Start();
    }

    private void Attach()
    {
        attached = true;
        element.SetMediaPlayer(Player);
        Timing?.Mark(PlaybackTimingStage.NativePlayerAttached);
    }

    public void Play()
    {
        var current = Player;
        if (Timing is { IsRecordingFile: true })
            NativePlaybackSource.Attempt(() => Volatile.Write(ref diagnosticPlayStartTicks, current.PlaybackSession.Position.Ticks));
        Timing?.Mark(PlaybackTimingStage.NativePlayRequested);
        current.Play();
    }

    public async Task<bool> StartFromPositionAsync(TimeSpan position, Func<bool> ownsStartup, Action? beforePlay = null)
    {
        StartingFromPosition = true;
        var commands = Player.CommandManager;
        var commandsEnabled = commands.IsEnabled;
        commands.IsEnabled = false;
        Open();
        if (!await opened.Task || !CanStart()) return false;
        if (position > TimeSpan.FromMilliseconds(250))
        {
            if (position >= Player.PlaybackSession.NaturalDuration) return false;
            using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(5));
            try { await SeekAndConfirmAsync(position, deadline.Token); }
            catch { return false; } // Never play a source that may still be processing an unconfirmed seek.
        }
        if (!CanStart()) return false;
        beforePlay?.Invoke();
        Play();
        commands.IsEnabled = commandsEnabled;
        StartingFromPosition = false;
        return true;

        bool CanStart() => !IsRetired && !HasFailed && ownsStartup();
    }

    private void PositionChanged(MediaPlaybackSession sender, object args)
    {
        var start = Volatile.Read(ref diagnosticPlayStartTicks);
        if (start < 0 || IsRetired || Volatile.Read(ref diagnosticProgressRecorded) != 0) return;
        NativePlaybackSource.Attempt(() =>
        {
            var position = sender.Position.Ticks;
            if (sender.PlaybackState == MediaPlaybackState.Playing && position > start &&
                Interlocked.Exchange(ref diagnosticProgressRecorded, 1) == 0)
            {
                var positionMs = position / TimeSpan.TicksPerMillisecond;
                Timing?.Mark(PlaybackTimingStage.NativeFirstPlaybackProgress, positionMs);
                source.MarkCurrentBitrates(positionMs);
            }
        });
    }

    private void BufferingStarted(MediaPlaybackSession sender, object args)
    {
        bool interruption = false;
        NativePlaybackSource.Attempt(() => interruption = args is MediaPlaybackSessionBufferingStartedEventArgs { IsPlaybackInterruption: true });
        MarkBuffering(PlaybackTimingStage.NativeBufferingStarted, sender, includeInStartup: !interruption);
    }
    private void BufferingEnded(MediaPlaybackSession sender, object args) => MarkBuffering(PlaybackTimingStage.NativeBufferingEnded, sender);

    private void MarkBuffering(PlaybackTimingStage stage, MediaPlaybackSession sender, bool includeInStartup = true)
    {
        if (IsRetired) return;
        if (Timing is { IsRecordingFile: false } startup)
        {
            startup.Mark(stage, includeInStartup: includeInStartup);
            return;
        }
        long? position = null;
        NativePlaybackSource.Attempt(() => position = sender.Position.Ticks / TimeSpan.TicksPerMillisecond);
        Timing?.Mark(stage, position, includeInStartup: includeInStartup);
    }

    private void MediaOpened(MediaPlayer sender, object args)
    {
        if (opened.TrySetResult(true))
        {
            Timing?.Mark(PlaybackTimingStage.NativePlayerOpened);
            dispatcher.TryEnqueue(() => { if ((Volatile.Read(ref state) & RetiredBit) == 0 && !HasFailed) Ready?.Invoke(); });
        }
    }

    public event Action? Ready;
    public event Action? Ended;

    private void MediaEnded(MediaPlayer sender, object args)
    {
        if (IsRetired || HasFailed) return;
        if (Timing is { TracksStartup: true } timing) timing.Mark(PlaybackTimingStage.NativePlaybackEnded);
        dispatcher.TryEnqueue(() => { if (!IsRetired && !HasFailed) Ended?.Invoke(); });
    }

    public async Task PrepareHandoffAsync(CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        Prepare(muted: true);
        Open(attach: false);
        if (!await opened.Task.WaitAsync(token) || HasFailed)
            throw new InvalidOperationException("The quality source did not open.");
    }

    private async Task SeekAndConfirmAsync(TimeSpan target, CancellationToken token)
    {
        var session = Player.PlaybackSession;
        if (target > TimeSpan.FromMilliseconds(250))
        {
            if (!session.CanSeek) throw new InvalidOperationException("The video source cannot seek.");
            var completed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            void SeekCompleted(MediaPlaybackSession sender, object args) => completed.TrySetResult();
            session.SeekCompleted += SeekCompleted;
            try
            {
                session.Position = target;
                var result = await Task.WhenAny(completed.Task, failed.Task).WaitAsync(token);
                if (result != completed.Task || HasFailed || (session.Position - target).Duration() > TimeSpan.FromSeconds(1))
                    throw new InvalidOperationException("The video source did not reach the playback position.");
            }
            finally { NativePlaybackSource.Attempt(() => session.SeekCompleted -= SeekCompleted); }
        }
    }

    public async Task ConfirmHandoffAsync(NativePlaybackSession previous, CancellationToken token, Action? accept = null)
    {
        CheckHandoff();
        var old = previous.Player;
        var replacement = Player;
        var oldSession = old.PlaybackSession;
        var session = replacement.PlaybackSession;
        if (!ReferenceEquals(element.MediaPlayer, old)) throw new PlaybackController<NativePlaybackSession>.QualityRollbackException();
        var commandsEnabled = old.CommandManager.IsEnabled;
        var transport = element.TransportControls;
        var transportEnabled = transport?.IsEnabled ?? false;
        var resume = oldSession.PlaybackState is MediaPlaybackState.Playing or MediaPlaybackState.Buffering;
        bool pauseRequested = false, attaching = false;
        try
        {
            if (transport is not null)
            {
                previous.restoreTransport = () => transport.IsEnabled = transportEnabled;
                transport.IsEnabled = false;
            }
            old.CommandManager.IsEnabled = false;
            if (resume)
            {
                pauseRequested = true;
                old.Pause();
                await UntilAsync(() => oldSession.PlaybackState == MediaPlaybackState.Paused);
            }

            // Sample only after the running clock is stopped, at any playback rate.
            var target = oldSession.Position;
            await SeekAndConfirmAsync(target, token);
            CheckHandoff();
            if ((oldSession.Position - target).Duration() > TimeSpan.FromSeconds(1))
                throw new InvalidOperationException("Playback position changed during quality handoff.");

            replacement.Volume = old.Volume;
            replacement.IsMuted = old.IsMuted;
            session.PlaybackRate = oldSession.PlaybackRate;
            attaching = true;
            Attach();
            CheckHandoff();
            var start = session.Position;
            if (!ReferenceEquals(element.MediaPlayer, replacement) || (start - target).Duration() > TimeSpan.FromSeconds(1))
                throw new InvalidOperationException("The quality player did not attach at the playback position.");
            if (resume)
            {
                Play();
                await UntilAsync(() => session.PlaybackState == MediaPlaybackState.Playing &&
                    session.Position >= start + TimeSpan.FromMilliseconds(100));
            }
            else
            {
                await UntilAsync(() => session.PlaybackState == MediaPlaybackState.Paused &&
                    (session.Position - target).Duration() <= TimeSpan.FromSeconds(1));
            }
            if (!ReferenceEquals(element.MediaPlayer, replacement)) throw new InvalidOperationException("The quality player did not attach.");
            replacement.CommandManager.IsEnabled = commandsEnabled;
            previous.RestoreTransport();
            CheckHandoff();
            accept?.Invoke();
        }
        catch
        {
            // Navigation disposes the previous owner before canceling this operation. In that case,
            // its disposal already restored the controls; never reattach an obsolete player.
            if (!previous.IsRetired)
            {
                var restored = true;
                if (attaching)
                {
                    var silenced = NativePlaybackSource.Attempt(() => replacement.IsMuted = true);
                    restored &= NativePlaybackSource.Attempt(replacement.Pause) || silenced;
                    restored &= NativePlaybackSource.Attempt(() =>
                    {
                        if (!ReferenceEquals(element.MediaPlayer, old)) previous.Attach();
                        if (!ReferenceEquals(element.MediaPlayer, old)) throw new InvalidOperationException();
                    });
                }
                if (restored && pauseRequested)
                {
                    try
                    {
                        var recoveryStart = oldSession.Position;
                        old.Play();
                        // The failed switch's deadline may already be canceled. Verify recovery
                        // separately, but stop inspecting the old owner immediately on navigation.
                        var recoveryClock = System.Diagnostics.Stopwatch.StartNew();
                        while (!previous.IsRetired && !previous.HasFailed && ReferenceEquals(element.MediaPlayer, old))
                        {
                            if (oldSession.PlaybackState == MediaPlaybackState.Playing &&
                                oldSession.Position >= recoveryStart + TimeSpan.FromMilliseconds(100)) break;
                            if (recoveryClock.Elapsed >= TimeSpan.FromSeconds(3)) { restored = false; break; }
                            await Task.WhenAny(previous.failed.Task, Task.Delay(25));
                        }
                    }
                    catch { restored = false; }
                }
                if (previous.IsRetired) throw;
                restored &= ReferenceEquals(element.MediaPlayer, old);
                restored &= NativePlaybackSource.Attempt(() => old.CommandManager.IsEnabled = commandsEnabled);
                restored &= NativePlaybackSource.Attempt(previous.RestoreTransport);
                if (!restored || previous.HasFailed) throw new PlaybackController<NativePlaybackSession>.QualityRollbackException();
            }
            throw;
        }

        void CheckHandoff()
        {
            token.ThrowIfCancellationRequested();
            if (IsRetired || previous.IsRetired || HasFailed || previous.HasFailed)
                throw new InvalidOperationException("The quality handoff could not complete.");
        }

        async Task UntilAsync(Func<bool> ready)
        {
            while (true)
            {
                CheckHandoff();
                if (ready()) return;
                await Task.WhenAny(failed.Task, previous.failed.Task, Task.Delay(25, token));
            }
        }
    }

    private void RestoreTransport()
    {
        restoreTransport?.Invoke();
        restoreTransport = null;
    }

    private void MediaFailed(MediaPlayer sender, MediaPlayerFailedEventArgs args)
    {
        // A callback failure already has its own notification, not an incidental MediaFailed.
        if (!source.HasFailed && ReportFailureOnce() && Timing is { } timing)
            NativePlaybackSource.Attempt(() => timing.Mark(PlaybackTimingStage.NativePlayerFailed, reasonCode: (int)args.Error));
    }

    private void ReportFailure() => ReportFailureOnce();

    private bool ReportFailureOnce()
    {
        if (Interlocked.CompareExchange(ref state, FailedBit, 0) != 0) return false;
        Timing?.FailStartup();
        opened.TrySetResult(false);
        failed.TrySetResult();
        dispatcher.TryEnqueue(() => { if ((Volatile.Read(ref state) & RetiredBit) == 0) Failed?.Invoke(); });
        return true;
    }

    public void Dispose()
    {
        if ((Interlocked.Or(ref state, RetiredBit) & RetiredBit) != 0) return;
        source.Failed -= ReportFailure;
        Failed = null;
        Ready = null;
        Ended = null;
        opened.TrySetResult(false);
        failed.TrySetResult();
        source.StopDownloads();
        playerClosedCleanly = NativePlaybackSource.Attempt(RestoreTransport)
            & NativePlaybackSource.Attempt(() => expiryTimer?.Stop());
        expiryTimer = null;
        var current = player; player = null;
        if (current is not null)
        {
            if (Timing is { IsRecordingFile: true })
                NativePlaybackSource.Attempt(() => current.PlaybackSession.PositionChanged -= PositionChanged);
            if (Timing is { IsRecordingFile: true } or { TracksStartup: true })
            {
                NativePlaybackSource.Attempt(() => current.PlaybackSession.BufferingStarted -= BufferingStarted);
                NativePlaybackSource.Attempt(() => current.PlaybackSession.BufferingEnded -= BufferingEnded);
            }
            playerClosedCleanly &= NativePlaybackSource.Attempt(() => current.MediaFailed -= MediaFailed)
                & NativePlaybackSource.Attempt(() => current.MediaOpened -= MediaOpened)
                & NativePlaybackSource.Attempt(() => current.MediaEnded -= MediaEnded)
                & NativePlaybackSource.Attempt(() => { if (current.PlaybackSession.CanPause) current.Pause(); })
                & NativePlaybackSource.Attempt(() => current.Source = null)
                & NativePlaybackSource.Attempt(() => { if (attached && ReferenceEquals(element.MediaPlayer, current)) element.SetMediaPlayer(null); })
                & NativePlaybackSource.Attempt(current.Dispose);
        }
        source.Dispose();
    }
}
