using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Markup;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Shapes;
using Windows.Foundation;
using static YourTube.Playback.NativeValidation.ProofApplication;

namespace YourTube.Playback.NativeValidation;

internal static class SliderVisualProof
{
    internal static async Task<object> RunAsync(Window window, Action<string> stage)
    {
        stage("slider-load-shell");
        using var reader = new StreamReader(typeof(SliderVisualProof).Assembly.GetManifestResourceStream("PlayerShell.xaml")!);
        var root = (Grid)XamlReader.Load(reader.ReadToEnd());
        T Named<T>(string name) where T : FrameworkElement => (T)root.FindName(name);
        var slot = Named<Grid>("PlayerVolumeSlot");
        var overlay = Named<Grid>("PlayerOverlay");
        var reveal = Named<Border>("PlayerVolumeReveal");
        var seekThumb = Named<Thumb>("PlayerChapterThumb");
        var volume = Named<Slider>("PlayerVolume");
        Named<Grid>("PlayerStage").Height = 320;
        Named<ScrollViewer>("TheaterPanel").Visibility = Visibility.Visible;
        overlay.Visibility = Visibility.Visible;
        overlay.Opacity = 1;
        overlay.IsHitTestVisible = true;
        Named<StackPanel>("PlayerTransport").Visibility = Visibility.Visible;
        Named<Canvas>("PlayerChapterTrack").Visibility = Visibility.Visible;
        Canvas.SetLeft(seekThumb, 60);
        ((TranslateTransform)reveal.RenderTransform).X = 0;
        reveal.Visibility = Visibility.Visible;
        slot.IsHitTestVisible = true;
        volume.IsTabStop = true;
        window.Content = root;

        stage("slider-realize-templates");
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        await Until(() => seekThumb.ActualWidth > 0 && volume.ActualWidth > 0, null, timeout.Token);
        stage("subscription-toolbar-artwork");
        var subscribe = Named<Button>("PlayerSubscriptionButton");
        var artwork = new YourTube.App.RollingAccountIcon((DataTemplate)root.Resources["PlayerSubscriptionArtworkTemplate"], "Subscription");
        Named<Grid>("PlayerSubscriptionArtwork").Children.Add(artwork.View);
        subscribe.Visibility = Visibility.Visible;
        root.UpdateLayout();
        Require(subscribe.ActualWidth > 0 && Near(artwork.View.ActualWidth, 18));
        var drawing = (Grid)artwork.View.Child;
        Microsoft.UI.Xaml.Shapes.Path Part(string name) => (Microsoft.UI.Xaml.Shapes.Path)drawing.FindName("Subscription" + name);
        var outline = Part("Outline");
        var band = Part("Band");
        var filledCard = Part("Confirmed");
        var filledPlay = Part("Check");
        var likeTemplate = (DataTemplate)root.Resources["PlayerLikeArtworkTemplate"];
        var saveTemplate = (DataTemplate)root.Resources["PlayerSaveArtworkTemplate"];
        // Realize both neighboring templates in the same resource scope before comparing their theme brushes.
        var like = (Grid)likeTemplate.LoadContent();
        var save = (Grid)saveTemplate.LoadContent();
        Named<Grid>("PlayerLikeArtwork").Children.Add(like);
        Named<Grid>("PlayerSaveArtwork").Children.Add(save);
        artwork.SetState(false, false, true);
        Require(outline.Fill is null && outline.Stroke is SolidColorBrush && band.Visibility == Visibility.Collapsed);
        artwork.SetState(false, true, true);
        Require(outline.Visibility == Visibility.Visible && band.Visibility == Visibility.Visible && filledCard.Visibility == Visibility.Collapsed);
        var animatedOffset = (TranslateTransform)((LinearGradientBrush)band.Fill).Transform;
        await Until(() => animatedOffset.Y < -0.5, null, timeout.Token);
        artwork.SetState(true, false, true);
        Require(outline.Visibility == Visibility.Collapsed && band.Fill is null && filledCard.Visibility == Visibility.Visible && filledPlay.Visibility == Visibility.Visible);
        var accent = ((SolidColorBrush)filledCard.Fill).Color;
        Require(accent.Equals(((SolidColorBrush)((Microsoft.UI.Xaml.Shapes.Path)like.FindName("LikeConfirmed")).Fill).Color) &&
            accent.Equals(((SolidColorBrush)((Microsoft.UI.Xaml.Shapes.Path)save.FindName("SaveConfirmed")).Fill).Color) &&
            filledPlay.Fill is null && !accent.Equals(((SolidColorBrush)filledPlay.Stroke).Color));
        artwork.SetState(true, true, false);
        var staticOffset = (band.Fill as LinearGradientBrush)?.Transform as TranslateTransform
            ?? throw new InvalidOperationException("The reduced-motion subscription band has no gradient transform.");
        Require(band.Visibility == Visibility.Visible && outline.Visibility == Visibility.Visible && filledCard.Visibility == Visibility.Collapsed);
        await Task.Delay(100, timeout.Token);
        Require(staticOffset.Y == 0);
        artwork.SetState(false, false, false);
        Require(band.Fill is null && outline.Visibility == Visibility.Visible && filledCard.Visibility == Visibility.Collapsed);
        var trailing = Named<StackPanel>("PlayerTrailingControls");
        Require(Bounds(Named<Button>("PlayerSaveButton"), trailing).Right <= Bounds(subscribe, trailing).Left &&
            Bounds(subscribe, trailing).Right <= Bounds(Named<Button>("PlayerDownloadButton"), trailing).Left);
        var volumeThumb = Descendants(volume).OfType<Thumb>().Single(t => t.Name == "HorizontalThumb");
        var focusBorder = Descendants(volume).OfType<Border>().Single(b => b.Name == "FocusBorder");
        var expected = Descendants(seekThumb).OfType<Ellipse>().ToArray();
        var actual = Descendants(volumeThumb).OfType<Ellipse>().ToArray();
        Require(expected.Length == 2 && actual.Length == 2);

        async Task<double> CheckEndpoint(double value, string state)
        {
            stage("slider-" + state.ToLowerInvariant());
            volume.Value = value;
            Require(VisualStateManager.GoToState(volume, state, false));
            root.UpdateLayout();
            await Until(() => actual.All(e => e.ActualWidth > 0) && expected.All(e => e.ActualWidth > 0), null, timeout.Token);
            for (int i = 0; i < expected.Length; i++)
            {
                var seekBounds = Bounds(expected[i], root);
                var volumeBounds = Bounds(actual[i], root);
                double size = i == 0 ? 22 : 12;
                Require(Near(seekBounds.Width, size) && Near(seekBounds.Height, size));
                Require(Near(volumeBounds.Width, seekBounds.Width) && Near(volumeBounds.Height, seekBounds.Height));
                Require(expected[i].Visibility == Visibility.Visible && actual[i].Visibility == Visibility.Visible);
                Require(((SolidColorBrush)expected[i].Fill).Color.Equals(((SolidColorBrush)actual[i].Fill).Color));
            }
            Require(expected[0].StrokeThickness == 1 && actual[0].StrokeThickness == expected[0].StrokeThickness);
            Require(((SolidColorBrush)expected[0].Stroke).Color.Equals(((SolidColorBrush)actual[0].Stroke).Color));
            var ring = Bounds(actual[0], slot);
            var clip = ((RectangleGeometry)slot.Clip).Rect;
            Require(ring.Left >= clip.Left && ring.Right <= clip.Right && ring.Top >= clip.Top && ring.Bottom <= clip.Bottom);
            return ring.Left + ring.Width / 2;
        }

        double minimum = await CheckEndpoint(0, "Normal");
        double midpoint = await CheckEndpoint(50, "PointerOver");
        double maximum = await CheckEndpoint(100, "Pressed");
        stage("slider-endpoint-travel");
        Require(maximum - minimum > 40 && Near(midpoint, (minimum + maximum) / 2));
        stage("slider-keyboard-focus");
        Require(volume.Focus(FocusState.Keyboard) && volume.FocusState == FocusState.Keyboard);
        stage("slider-engaged-focus");
        Require(VisualStateManager.GoToState(volume, "FocusEngagedHorizontal", false));
        Require(Control.GetIsTemplateFocusTarget(volumeThumb) && !Control.GetIsTemplateFocusTarget(focusBorder));
        Require(VisualStateManager.GoToState(volume, "FocusDisengaged", false));
        Require(Control.GetIsTemplateFocusTarget(focusBorder) && !Control.GetIsTemplateFocusTarget(volumeThumb));
        return new { sharedVisual = true, thumbDiameter = 22, centerDiameter = 12, endpointsUnclipped = true, keyboardFocus = true, engagementFocusTargets = true, minimum, midpoint, maximum };
    }

    private static bool Near(double left, double right) => Math.Abs(left - right) <= 1;

    private static Rect Bounds(FrameworkElement element, UIElement host) => element.TransformToVisual(host)
        .TransformBounds(new Rect(0, 0, element.ActualWidth, element.ActualHeight));

    private static IEnumerable<DependencyObject> Descendants(DependencyObject parent)
    {
        for (int i = 0; i < VisualTreeHelper.GetChildrenCount(parent); i++)
        {
            var child = VisualTreeHelper.GetChild(parent, i);
            yield return child;
            foreach (var descendant in Descendants(child)) yield return descendant;
        }
    }
}
