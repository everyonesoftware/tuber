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
    public static void Apply(GridView feed, IReadOnlyList<HistoryVideo> videos, double textScale)
    {
        var caption = textScale > 1 ? Math.Ceiling(FullCaptionHeight * textScale) :
            FitsOneLinePerTitle(videos) ? FullCaptionHeight - TitleLineHeight : FullCaptionHeight;
        var height = NonCaptionHeight + caption;
        if (feed.Height == height) return;
        feed.Height = height;
        ApplyItemHeight(feed);
        if (feed.ItemsPanelRoot is ItemsWrapGrid panel)
            foreach (var child in panel.Children)
                if (child is GridViewItem { ContentTemplateRoot: Grid card } && card.RowDefinitions.Count == 2)
                    card.RowDefinitions[1].Height = new GridLength(caption);
    }

    public static double CaptionHeight(GridView feed) => feed.Height - NonCaptionHeight;

    public static void ApplyItemHeight(GridView feed)
    {
        // Resize the existing panel; replacing it would disturb the shelf's scroll and input wiring.
        if (feed.ItemsPanelRoot is ItemsWrapGrid panel && panel.ItemHeight != feed.Height - ViewportAllowance)
            panel.ItemHeight = feed.Height - ViewportAllowance;
    }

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
