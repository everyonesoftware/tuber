using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Automation.Provider;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Markup;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.Foundation;
using Windows.Media.Playback;
using Windows.Storage.Streams;
using YourTube.App;
using static YourTube.Playback.NativeValidation.ProofApplication;

namespace YourTube.Playback.NativeValidation;

internal static class SponsorBlockProof
{
    internal static async Task<object> CheckUndoAsync(MediaPlayerElement element, IPlaybackResolver resolver, PlaybackMedia catalog)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(30));
        using var native = new NativePlaybackSession(await NativePlaybackSource.CreateAsync(resolver, catalog, deadline.Token), element);
        MediaPlayer player = native.Prepare(muted: true);
        native.Open();
        await Until(() => native.IsOpened && player.PlaybackSession.CanSeek, native, deadline.Token);
        var view = player.PlaybackSession;
        var segment = new SponsorSegment("sponsor", 2, 12);
        double duration = view.NaturalDuration.TotalSeconds;
        return new { ask = await ExerciseAsync(auto: false), auto = await ExerciseAsync(auto: true) };

        async Task<object> ExerciseAsync(bool auto)
        {
            player.Pause();
            await SeekAsync(TimeSpan.FromSeconds(6.125));
            if (auto)
            {
                player.Play();
                await Until(() => view.PlaybackState == MediaPlaybackState.Playing && view.Position.TotalSeconds >= 6.35,
                    native, deadline.Token);
            }
            else Require(view.PlaybackState == MediaPlaybackState.Paused);

            var visit = new SponsorBlockVisit();
            visit.Bind(catalog);
            await visit.LoadAsync(catalog, _ => Task.FromResult<IReadOnlyList<SponsorSegment>>([segment]));
            var preference = new SponsorBlockPreference(Enabled: true).WithMode("sponsor", auto ? SponsorMode.Auto : SponsorMode.Ask);
            TimeSpan origin = view.Position;
            Require(origin.TotalSeconds > segment.Start + 2 && visit.Find(preference, origin.TotalSeconds, duration, auto) == segment);
            long now = Environment.TickCount64;
            double? skip = visit.TrySkip(segment, origin, view.NaturalDuration, now);
            Require(skip == segment.End);
            await SeekAsync(TimeSpan.FromSeconds(skip.GetValueOrDefault()));
            player.Pause();
            await Until(() => view.PlaybackState == MediaPlaybackState.Paused, native, deadline.Token);
            double skipped = view.Position.TotalSeconds;
            Require(Math.Abs(skipped - segment.End) <= .75);

            TimeSpan? target = visit.Undo(Environment.TickCount64);
            Require(target == origin);
            await SeekAsync(target.GetValueOrDefault());
            var landing = view.Position;
            Require((landing - origin).Duration().TotalSeconds <= .75 && visit.Find(preference, landing.TotalSeconds, duration, auto) is null);
            return new { originTicks = origin.Ticks, targetTicks = target.GetValueOrDefault().Ticks, skipped, landing = landing.TotalSeconds };
        }

        async Task SeekAsync(TimeSpan target)
        {
            var completed = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
            void SeekCompleted(MediaPlaybackSession sender, object args) => completed.TrySetResult();
            view.SeekCompleted += SeekCompleted;
            try
            {
                view.Position = target;
                await completed.Task.WaitAsync(deadline.Token);
            }
            finally { view.SeekCompleted -= SeekCompleted; }
        }
    }

    internal static async Task<object> CheckTrackColorsAsync(Window window, Action<string> stage)
    {
        stage("sponsorblock-track-layout");
        const int width = 500, height = 22;
        var black = new SolidColorBrush(Microsoft.UI.Colors.Black);
        var track = new Canvas { Width = width, Height = height, Background = black };
        window.Content = new Grid { Background = black, Children = { track } };
        var chapters = VideoChapters.Parse("0:00 Intro\n0:20 First\n1:00 Last", TimeSpan.FromSeconds(100));
        SponsorSegment[] segments = [new("sponsor", 10, 30), new("intro", 34, 46)];
        foreach (var span in ChapterTrackLayout.Create(chapters, 100, width))
        {
            Add(span, new SolidColorBrush(Microsoft.UI.Colors.White));
            if (SponsorTrackBrush.Create(SponsorTrackMarks.Create(segments, span, 5, 100), span) is { } brush)
                Add(span, brush);
        }
        void Add(ChapterTrackLayout.Segment span, Brush brush)
        {
            var border = new Border { Width = span.Width, Height = 4, CornerRadius = new CornerRadius(2), Background = brush };
            Canvas.SetLeft(border, span.Left);
            Canvas.SetTop(border, 9);
            track.Children.Add(border);
        }

        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        await Until(() => track.IsLoaded && track.ActualWidth == width, null, deadline.Token);
        stage("sponsorblock-track-render");
        var bitmap = new RenderTargetBitmap();
        await bitmap.RenderAsync(track, width, height).AsTask(deadline.Token);
        var buffer = await bitmap.GetPixelsAsync().AsTask(deadline.Token);
        using var reader = DataReader.FromBuffer(buffer);
        var pixels = new byte[buffer.Length];
        reader.ReadBytes(pixels);
        int pixelWidth = bitmap.PixelWidth, pixelHeight = bitmap.PixelHeight;
        stage($"sponsorblock-track-bitmap-size-{pixelWidth}x{pixelHeight}");
        Require(pixelWidth > 0 && pixelHeight > 0 && pixels.Length == pixelWidth * pixelHeight * 4);
        // The compositor can return physical rather than requested logical pixels at non-100% DPI.
        (byte R, byte G, byte B) Pixel(int x, int y)
        {
            int offset = ((int)((y + .5) * pixelHeight / height) * pixelWidth + (int)((x + .5) * pixelWidth / width)) * 4;
            return (pixels[offset + 2], pixels[offset + 1], pixels[offset]);
        }
        var sponsor = Pixel(75, 11);
        var intro = Pixel(200, 11);
        stage("sponsorblock-track-category-pixels");
        Require(sponsor.G > sponsor.R && sponsor.G > sponsor.B && intro.B > intro.G && intro.G > intro.R);
        stage("sponsorblock-track-gap-and-row");
        Require(Pixel(125, 11) == sponsor && Pixel(100, 11) == (0, 0, 0) && Pixel(75, 15) == (0, 0, 0));
        Require(Pixel(20, 11) == (255, 255, 255) && Pixel(157, 11) == (255, 255, 255));
        return new { distinctCategoryPixels = true, chapterGapOpen = true, noSecondRow = true, baseVisible = true };
    }

    internal static async Task<object> CheckActionLayoutAsync(Window window, Action<string> stage)
    {
        stage("sponsorblock-action-shell");
        using var stream = typeof(SponsorBlockProof).Assembly.GetManifestResourceStream("PlayerShell.xaml")!;
        using var reader = new StreamReader(stream);
        var root = (Grid)XamlReader.Load(reader.ReadToEnd());
        T Named<T>(string name) where T : FrameworkElement => (T)root.FindName(name);
        var playerStage = Named<Grid>("PlayerStage");
        var transport = Named<StackPanel>("PlayerTransport");
        var action = Named<Button>("SponsorBlockAction");
        var caption = Named<Border>("PlayerCaptionOverlay");
        var label = Named<TextBlock>("SponsorBlockActionText");
        var icon = Named<SymbolIcon>("SponsorBlockActionIcon");
        playerStage.Height = 300;
        Named<ScrollViewer>("TheaterPanel").Visibility = Visibility.Visible;
        Named<Grid>("PlayerOverlay").Visibility = Visibility.Visible;
        transport.Visibility = Visibility.Visible;
        Named<TextBlock>("PlayerCaptionText").Text = "Controlled caption";
        caption.Visibility = Visibility.Visible;
        window.Content = root;

        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        await Until(() => transport.ActualHeight > 0 && playerStage.ActualWidth > 0, null, deadline.Token);
        SetAction("intro", Symbol.Next);
        action.Visibility = Visibility.Visible;
        root.UpdateLayout();
        SponsorBlockActionLayout.Place(action, caption, transport.ActualHeight);
        root.UpdateLayout();

        stage("sponsorblock-action-bounds");
        Rect Bounds(FrameworkElement element) => element.TransformToVisual(playerStage)
            .TransformBounds(new Rect(0, 0, element.ActualWidth, element.ActualHeight));
        var pill = Bounds(action);
        Require(Math.Abs(playerStage.ActualWidth - pill.Right - 12) < 1 && pill.Bottom <= Bounds(transport).Top - 7 &&
            Bounds(caption).Bottom <= pill.Top - 7);

        stage("sponsorblock-action-focus-and-invoke");
        Require(action.Focus(FocusState.Keyboard) && action.FocusState == FocusState.Keyboard);
        var peer = FrameworkElementAutomationPeer.CreatePeerForElement(action)!;
        int activations = 0;
        action.Click += (_, _) => { activations++; SetAction(null, Symbol.Undo); };
        Require(peer.GetName() == "Skip intro" && peer.GetPattern(PatternInterface.Invoke) is IInvokeProvider);
        ((IInvokeProvider)peer.GetPattern(PatternInterface.Invoke)!).Invoke();
        await Until(() => activations != 0, null, deadline.Token);
        Require(activations == 1 && action.FocusState == FocusState.Keyboard && peer.GetName() == "Undo skip" && icon.Symbol == Symbol.Undo);
        return new { lowerRight = true, clearOfTransportAndCaptions = true, keyboardFocus = true, automationInvoke = true };

        void SetAction(string? category, Symbol symbol)
        {
            label.Text = SponsorBlockVisit.ActionText(category);
            icon.Symbol = symbol;
            AutomationProperties.SetName(action, label.Text);
        }
    }
}