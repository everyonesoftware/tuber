using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Animation;
using Windows.Foundation;
using XamlPath = Microsoft.UI.Xaml.Shapes.Path;

namespace YourTube.App;

// The same 24-unit silhouette is used for the outline, rolling band, and confirmed fill.
internal sealed class RollingAccountIcon
{
    private const double CycleHeight = 22;
    private readonly XamlPath outline;
    private readonly XamlPath confirmed;
    private readonly XamlPath band;
    private readonly XamlPath? check;
    private Storyboard? roll;
    private bool pending;
    private bool pendingMotion;

    public RollingAccountIcon(DataTemplate template, string name)
    {
        var drawing = (Grid)template.LoadContent();
        outline = (XamlPath)drawing.FindName(name + "Outline");
        confirmed = (XamlPath)drawing.FindName(name + "Confirmed");
        band = (XamlPath)drawing.FindName(name + "Band");
        check = drawing.FindName(name + "Check") as XamlPath;
        View = new Viewbox { Stretch = Stretch.Uniform, Child = drawing, IsHitTestVisible = false };
        View.Loaded += (_, _) =>
        {
            if (pending && pendingMotion && band.Fill is LinearGradientBrush { Transform: TranslateTransform offset }) StartRoll(offset);
        };
        View.Unloaded += (_, _) => StopRoll();
    }

    public Viewbox View { get; }

    public void SetState(bool? selected, bool working, bool animate)
    {
        if (!working)
        {
            StopRoll();
            band.Visibility = Visibility.Collapsed;
            band.Fill = null;
            pending = false;
        }
        else if (!pending)
        {
            pending = true;
            pendingMotion = animate;
            ShowRoll(animate);
        }
        bool filled = !working && selected == true;
        outline.Visibility = filled ? Visibility.Collapsed : Visibility.Visible;
        confirmed.Visibility = filled ? Visibility.Visible : Visibility.Collapsed;
        if (check is not null) check.Visibility = confirmed.Visibility;
    }

    private void ShowRoll(bool animate)
    {
        var color = ((SolidColorBrush)confirmed.Fill).Color;
        var offset = new TranslateTransform();
        var brush = new LinearGradientBrush
        {
            MappingMode = BrushMappingMode.Absolute,
            StartPoint = new Point(0, 0),
            EndPoint = new Point(0, CycleHeight),
            SpreadMethod = GradientSpreadMethod.Repeat,
            Transform = offset
        };
        // Only the 9-unit stripe is painted. Its two faded edges suggest a rolling surface.
        AddStop(0, 0);
        AddStop(8 / CycleHeight, 0);
        AddStop(9 / CycleHeight, color.A);
        AddStop(16 / CycleHeight, color.A);
        AddStop(17 / CycleHeight, 0);
        AddStop(1, 0);
        band.Fill = brush;
        band.Visibility = Visibility.Visible;
        if (animate && View.IsLoaded) StartRoll(offset);

        void AddStop(double position, byte opacity)
        {
            var stop = color;
            stop.A = opacity;
            brush.GradientStops.Add(new GradientStop { Color = stop, Offset = position });
        }
    }

    private void StartRoll(TranslateTransform offset)
    {
        if (roll is not null) return;
        var motion = new DoubleAnimation
        {
            From = 0, To = -CycleHeight, Duration = TimeSpan.FromMilliseconds(800),
            EnableDependentAnimation = true
        };
        Storyboard.SetTarget(motion, offset);
        Storyboard.SetTargetProperty(motion, nameof(TranslateTransform.Y));
        roll = new Storyboard { RepeatBehavior = RepeatBehavior.Forever };
        roll.Children.Add(motion);
        roll.Begin();
    }

    private void StopRoll()
    {
        roll?.Stop();
        roll = null;
    }
}
