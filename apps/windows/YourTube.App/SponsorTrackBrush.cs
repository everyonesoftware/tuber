using Microsoft.UI.Xaml.Media;
using Windows.Foundation;
using Windows.UI;

namespace YourTube.App;

internal static class SponsorTrackBrush
{
    internal static LinearGradientBrush? Create(SponsorTrackMarks.Band[] bands, ChapterTrackLayout.Segment chapter)
    {
        if (bands.Length == 0) return null;
        var brush = new LinearGradientBrush { StartPoint = new Point(0, .5), EndPoint = new Point(1, .5) };
        double position = chapter.Left;
        foreach (var band in bands)
        {
            if (position < band.Start) AddBand(position, band.Start, default);
            // Keep the theme's played/remaining contrast visible through each category.
            AddBand(band.Start, band.End, Color.FromArgb(210, (byte)(band.Rgb >> 16), (byte)(band.Rgb >> 8), (byte)band.Rgb));
            position = band.End;
        }
        if (position < chapter.Right) AddBand(position, chapter.Right, default);
        return brush;

        // Coincident stops give hard edges inside the rounded track.
        void AddBand(double start, double end, Color color)
        {
            brush.GradientStops.Add(new GradientStop { Color = color, Offset = (start - chapter.Left) / chapter.Width });
            brush.GradientStops.Add(new GradientStop { Color = color, Offset = (end - chapter.Left) / chapter.Width });
        }
    }
}