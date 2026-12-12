using System.Collections.ObjectModel;
using EveryoneSoftware.WindowsCommon;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Windows.UI.ViewManagement;
using YourTube.Core;

namespace YourTube.App;

internal sealed partial class MainWindow
{
    private readonly ObservableCollection<HomeShelf> homeShelves = new();
    private readonly HashSet<HomeShelfRow> realizedHomeRows = new();
    private readonly UISettings libraryTextSettings = new();
    private ShelfScrollHost? homeScrollHost;
    private HomeShelf? homeOrigin;

    private void WireHome()
    {
        var page = C<ScrollView>("HomeShelvesList");
        var rows = C<ItemsRepeater>("HomeRows");
        var host = new ShelfScrollHost(page);
        homeScrollHost = host;
        rows.ElementPrepared += (_, args) =>
        {
            if (closed || args.Index < 0 || args.Index >= homeShelves.Count) return;
            var row = (Grid)args.Element;
            if (row.Tag is not HomeShelfRow binding)
                row.Tag = binding = new HomeShelfRow(row, host,
                    (feed, button, card, video, caption) => BindLibraryCard(feed, button, card, video, caption),
                    CancelLibraryImage, OpenHomeVideoAsync, (button, video) => BindBrowseSubscriptionAction(button, video, fromSearch: false));
            realizedHomeRows.Add(binding);
            binding.Bind(homeShelves[args.Index], libraryTextSettings.TextScaleFactor);
        };
        rows.ElementClearing += (_, args) =>
        {
            if (((Grid)args.Element).Tag is not HomeShelfRow binding) return;
            realizedHomeRows.Remove(binding);
            binding.Clear();
        };
        rows.ItemsSource = homeShelves;
        libraryTextSettings.TextScaleFactorChanged += OnLibraryTextScaleChanged;

        var offset = page.VerticalOffset;
        var queuePage = CreateFeedPaging(view => page.Visibility == Visibility.Visible && view == BrowseView.Home,
            () => page.IsLoaded ? (page, page.ViewportHeight, page.ScrollableHeight, page.VerticalOffset) : null);
        page.ViewChanged += (_, _) =>
        {
            var movedDown = page.VerticalOffset > offset;
            offset = page.VerticalOffset;
            if (movedDown) queuePage(false);
        };
        page.LayoutUpdated += (_, _) => queuePage(true);
        ObservePagingInput(page, queuePage);
    }

    private void OnLibraryTextScaleChanged(UISettings sender, object args) => DispatcherQueue.TryEnqueue(() =>
    {
        if (closed) return;
        var scale = libraryTextSettings.TextScaleFactor;
        foreach (var row in realizedHomeRows) row.ApplyTextScale(scale);
    });

    private void RenderHomeShelves(IReadOnlyList<HomeShelf> shelves)
    {
        // Continuations append new shelf objects to the existing snapshot, so don't reset its scroller.
        var keepsPrefix = homeShelves.Count <= shelves.Count && homeShelves.Select((shelf, i) => ReferenceEquals(shelf, shelves[i])).All(same => same);
        if (!keepsPrefix)
        {
            libraryOrigin = null;
            homeOrigin = null;
            var page = C<ScrollView>("HomeShelvesList");
            homeShelves.Clear();
            if (page.VerticalOffset != 0)
                page.ScrollTo(0, 0, new ScrollingScrollOptions(ScrollingAnimationMode.Disabled, ScrollingSnapPointsMode.Ignore));
        }
        for (var i = homeShelves.Count; i < shelves.Count; i++) homeShelves.Add(shelves[i]);
    }

    private async void OpenHomeVideoAsync(HomeShelf shelf, HistoryVideo video)
    {
        if (closed || settingsVisible || downloadsVisible || search.Active || playback.Selected is not null ||
            controller is not { CanPlayFeed: true, View: BrowseView.Home } current ||
            !current.HomeShelves.Any(candidate => ReferenceEquals(candidate, shelf)) ||
            !shelf.Videos.Any(candidate => ReferenceEquals(candidate, video))) return;
        libraryOrigin = video;
        homeOrigin = shelf;
        await OpenVideoAsync(video);
    }

    private void RestoreHomeFocus(HistoryVideo? origin)
    {
        if (homeOrigin is { } shelf && origin is not null)
        {
            for (var index = 0; index < homeShelves.Count; index++)
            {
                if (!ReferenceEquals(homeShelves[index], shelf)) continue;
                var rows = C<ItemsRepeater>("HomeRows");
                var row = (Grid)rows.GetOrCreateElement(index);
                row.UpdateLayout();
                if (row.Tag is HomeShelfRow binding && ReferenceEquals(binding.Shelf, shelf))
                {
                    row.StartBringIntoView(new BringIntoViewOptions { AnimationDesired = false });
                    if (binding.RestoreFocus(origin)) return;
                }
                break;
            }
        }
        C<Button>("HomeButton").Focus(FocusState.Programmatic);
    }

    private void DisposeHome()
    {
        libraryTextSettings.TextScaleFactorChanged -= OnLibraryTextScaleChanged;
        homeScrollHost?.Dispose();
    }
}
