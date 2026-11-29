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
