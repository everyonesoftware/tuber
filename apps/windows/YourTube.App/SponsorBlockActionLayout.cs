using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;

namespace YourTube.App;

internal static class SponsorBlockActionLayout
{
    internal static void Place(Button action, Border caption, double transportHeight)
    {
        double actionBottom = transportHeight + 8;
        var actionMargin = new Thickness(12, 0, 12, actionBottom);
        if (action.Margin != actionMargin) action.Margin = actionMargin;
        double captionBottom = action.Visibility == Visibility.Visible
            ? actionBottom + Math.Max(action.MinHeight, action.ActualHeight) + 8 : actionBottom;
        var margin = new Thickness(16, 0, 16, captionBottom);
        if (caption.Margin != margin) caption.Margin = margin;
    }
}