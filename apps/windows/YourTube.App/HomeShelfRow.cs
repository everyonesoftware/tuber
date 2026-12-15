using EveryoneSoftware.WindowsCommon;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using YourTube.Core;

namespace YourTube.App;

// One binding per recycled row visual. The repeaters own realization on each axis.
internal sealed class HomeShelfRow
{
    private readonly ScrollView view;
    private readonly ItemsRepeater cards;
    private readonly TextBlock heading;
    private readonly HorizontalShelf arrows;
    private readonly Dictionary<Button, HistoryVideo> realized = new();
    private readonly Action<ScrollView, Button, Grid, HistoryVideo, double> prepareCard;
    private readonly Action<Button> clearCard;
    private readonly Action<HomeShelf, HistoryVideo> activate;
    private double captionHeight = HomeShelfLayout.FullCaptionHeight;

    public HomeShelfRow(Grid row, ShelfScrollHost host,
        Action<ScrollView, Button, Grid, HistoryVideo, double> prepareCard,
        Action<Button> clearCard, Action<HomeShelf, HistoryVideo> activate)
    {
        this.prepareCard = prepareCard;
        this.clearCard = clearCard;
        this.activate = activate;
        view = (ScrollView)row.Children[1];
        cards = (ItemsRepeater)view.Content;
        heading = new TextBlock
        {
            Margin = new Thickness(6, 0, 0, 0), FontSize = 18, FontWeight = FontWeights.SemiBold,
            TextWrapping = TextWrapping.Wrap, VerticalAlignment = VerticalAlignment.Center
        };
        AutomationProperties.SetHeadingLevel(heading, AutomationHeadingLevel.Level2);
        arrows = new HorizontalShelf(heading);
        arrows.Bind(view, host);
        ((ContentControl)row.Children[0]).Content = arrows.Header;
        cards.ElementPrepared += PrepareCard;
        cards.ElementClearing += (_, args) => ClearCard((Button)args.Element);
    }

    public HomeShelf? Shelf { get; private set; }
    public void Bind(HomeShelf shelf, double textScale)
    {
        Clear();
        Shelf = shelf;
        heading.Text = shelf.Title;
        AutomationProperties.SetName(view, shelf.Title);
        arrows.SetTitle(shelf.Videos.Count > 0 ? shelf.Title : null);
        ApplyTextScale(textScale);
        cards.ItemsSource = shelf.Videos;
    }

    public void Clear()
    {
        Shelf = null;
        foreach (var card in realized.Keys.ToArray()) ClearCard(card);
        cards.ItemsSource = null;
        if (view.HorizontalOffset != 0)
            view.ScrollTo(0, 0, new ScrollingScrollOptions(ScrollingAnimationMode.Disabled, ScrollingSnapPointsMode.Ignore));
        heading.Text = "";
        AutomationProperties.SetName(view, "");
        arrows.SetTitle(null);
    }

    public void ApplyTextScale(double textScale)
    {
        if (Shelf is not { } shelf) return;
        captionHeight = HomeShelfLayout.CaptionHeight(shelf.Videos, textScale);
        view.Height = HomeShelfLayout.ViewportHeight(captionHeight);
        foreach (var card in realized.Keys) ResizeCard(card);
    }

    public bool RestoreFocus(HistoryVideo video)
    {
        if (Shelf is not { } shelf) return false;
        for (var index = 0; index < shelf.Videos.Count; index++)
        {
            if (!ReferenceEquals(shelf.Videos[index], video)) continue;
            var card = (Button)cards.GetOrCreateElement(index);
            card.UpdateLayout();
            if (!realized.TryGetValue(card, out var current) || !ReferenceEquals(current, video)) return false;
            card.StartBringIntoView(new BringIntoViewOptions { AnimationDesired = false });
            return card.Focus(FocusState.Programmatic);
        }
        return false;
    }

    private void PrepareCard(ItemsRepeater sender, ItemsRepeaterElementPreparedEventArgs args)
    {
        if (Shelf is not { } shelf || args.Index < 0 || args.Index >= shelf.Videos.Count) return;
        var button = (Button)args.Element;
        ClearCard(button);
        var video = shelf.Videos[args.Index];
        realized.Add(button, video);
        prepareCard(view, button, (Grid)button.Content, video, captionHeight);
        ResizeCard(button);
        AutomationProperties.SetPositionInSet(button, args.Index + 1);
        AutomationProperties.SetSizeOfSet(button, shelf.Videos.Count);
        button.IsEnabled = true;
        // Do not activate through a retired binding.
        RoutedEventHandler handler = (_, _) =>
        {
            if (ReferenceEquals(Shelf, shelf) && realized.TryGetValue(button, out var current) && ReferenceEquals(current, video))
                activate(shelf, video);
        };
        button.Tag = handler;
        button.Click += handler;
    }

    private void ClearCard(Button button)
    {
        if (!realized.Remove(button)) return;
        if (button.Tag is RoutedEventHandler handler) button.Click -= handler;
        button.Tag = null;
        button.IsEnabled = false;
        clearCard(button);
        AutomationProperties.SetName(button, "");
        button.ClearValue(AutomationProperties.PositionInSetProperty);
        button.ClearValue(AutomationProperties.SizeOfSetProperty);
        var content = (Grid)button.Content;
        content.Children.Clear();
        content.RowDefinitions.Clear();
    }

    private void ResizeCard(Button card)
    {
        card.Height = HomeShelfLayout.ItemHeight(captionHeight);
        var grid = (Grid)card.Content;
        if (grid.RowDefinitions.Count == 2) grid.RowDefinitions[1].Height = new GridLength(captionHeight);
    }
}
