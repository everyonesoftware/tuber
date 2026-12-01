using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Windows.Foundation;
using YourTube.Core;

namespace YourTube.App;

internal static class HomeShelfLayout
{
    private const double FullHeight = 218;
    internal const double FullCaptionHeight = 64;
    private const double TitleLineHeight = 20;
    private const double NonCaptionHeight = FullHeight - FullCaptionHeight;
    private const double ViewportAllowance = 13; // 218-DIP viewport minus its 205-DIP item slot.
    // The 240-DIP item slot minus the card's 6-DIP padding and label's 3-DIP margin on each side.
    private const double TitleWidth = 222;
    public static double CaptionHeight(IReadOnlyList<HistoryVideo> videos, double textScale) =>
        textScale > 1 ? Math.Ceiling(FullCaptionHeight * textScale) :
        FitsOneLinePerTitle(videos) ? FullCaptionHeight - TitleLineHeight : FullCaptionHeight;

    public static double ViewportHeight(double captionHeight) => NonCaptionHeight + captionHeight;
    public static double ItemHeight(double captionHeight) => ViewportHeight(captionHeight) - ViewportAllowance;

    public static TextBlock CreateTitle(string title) => new()
    {
        Text = title, FontFamily = new FontFamily("Segoe UI"), FontSize = 15, FontWeight = FontWeights.SemiBold,
        TextWrapping = TextWrapping.Wrap, MaxLines = 2, TextTrimming = TextTrimming.CharacterEllipsis
    };

    private static bool FitsOneLinePerTitle(IReadOnlyList<HistoryVideo> videos)
    {
        // Measure the unwrapped text of every card, including offscreen cards. A title that needs
        // more width or more than one line keeps the entire shelf at full height.
        if (videos.Count == 0) return false;
        var probe = CreateTitle("");
        probe.TextWrapping = TextWrapping.NoWrap;
        probe.TextTrimming = TextTrimming.None;
        probe.MaxLines = 0;
        probe.IsTextScaleFactorEnabled = false;
        foreach (var video in videos)
        {
            probe.Text = video.Title;
            probe.Measure(new Size(double.PositiveInfinity, double.PositiveInfinity));
            if (probe.DesiredSize.Width > TitleWidth || probe.DesiredSize.Height > TitleLineHeight) return false;
        }
        return true;
    }
}
