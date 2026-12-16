using System.Collections.ObjectModel;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Windows.System;
using YourTube.Core;
using YourTube.Playback;

namespace YourTube.App;

internal sealed partial class MainWindow
{
    private readonly PublicVideoSearch publicSearch = new();
    private ScopedSearch search = null!;
    private readonly ObservableCollection<HistoryVideo> searchResults = new();
    private Action? checkHistorySearchLayout;

    private void WireSearch()
    {
        search = new ScopedSearch(async (query, token) => (await publicSearch.SearchAsync(query, token))
            .Select(video => new HistoryVideo(video.VideoId, video.Title, video.Channel, video.Duration, null)).ToArray());
        var box = C<TextBox>("BrowseSearchBox");
        C<Grid>("BrowseHeader").SizeChanged += (_, args) => ArrangeSearch(args.NewSize.Width);
        box.TextChanged += (_, _) => UpdateSearchButtons();
        box.KeyDown += async (_, args) =>
        {
            if (args.Key == VirtualKey.Enter) { args.Handled = true; await SubmitSearchAsync(box.Text); }
            else if (args.Key == VirtualKey.Escape && (search.Active || box.Text.Length > 0))
            { args.Handled = true; ClearSearch(); }
        };
        C<Button>("BrowseSearchSubmit").Click += async (_, _) => await SubmitSearchAsync(box.Text);
        C<Button>("BrowseSearchClear").Click += (_, _) => ClearSearch();
        var feed = C<GridView>("SearchResultsList");
        feed.ItemsSource = searchResults;
        WireHistorySearchPaging(feed);
        feed.SizeChanged += (_, _) => SizeLibraryCards(feed);
        feed.Loaded += (_, _) => SizeLibraryCards(feed);
        feed.ContainerContentChanging += (_, args) => RenderLibraryCard(feed, args);
        feed.ItemClick += async (_, args) =>
        {
            if (!CanSearch() || !search.Active || args.ClickedItem is not HistoryVideo video ||
                !search.Videos.Any(item => ReferenceEquals(item, video))) return;
            libraryOrigin = video;
            await OpenVideoAsync(video);
        };
    }

    private static bool IsSearchRoute(BrowseView view) => view is BrowseView.Home or BrowseView.Subscriptions or BrowseView.History;

    private void WireHistorySearchPaging(GridView feed)
    {
        bool queued = false;
        void CheckLayout() => QueueHistorySearchPage(true);
        checkHistorySearchLayout = CheckLayout;
        feed.LayoutUpdated += (_, _) => CheckLayout();
        ObservePagingInput(feed, QueueHistorySearchPage);
        C<Button>("HistorySearchRetryButton").Click += (_, _) => QueuePage(false, retry: true);

        void QueueHistorySearchPage(bool layoutOnly) => QueuePage(layoutOnly, retry: false);

        void QueuePage(bool layoutOnly, bool retry)
        {
            if (queued || !CanSearch() || !search.Active || controller is not
                { View: BrowseView.History, Busy: false, Continuation: { } cursor, SelectedAccount: { } account } current ||
                current.AppendFailed != retry || (layoutOnly && !search.HasHistoryDemand) ||
                FindFeedScroller(feed) is not { ViewportHeight: > 0 } scroller) return;
            var remaining = scroller.ScrollableHeight - scroller.VerticalOffset;
            if (!layoutOnly && !retry && remaining > 1) return;
            var extent = SearchCardExtent(feed, scroller);
            if (!layoutOnly && !search.NeedHistoryPage(scroller.ViewportHeight, Math.Max(0, extent), retry ? 0 : remaining, edgeInput: true) && !retry) return;
            var token = search.HistoryPagingToken;
            queued = DispatcherQueue.TryEnqueue(Microsoft.UI.Dispatching.DispatcherQueuePriority.Low, async () =>
            {
                if (CanSearch() && !token.IsCancellationRequested && ReferenceEquals(current, controller) &&
                    current.View == BrowseView.History && !current.Busy && current.Continuation == cursor &&
                    current.AppendFailed == retry && ReferenceEquals(account, current.SelectedAccount) &&
                    ReferenceEquals(scroller, FindFeedScroller(feed)))
                {
                    feed.UpdateLayout();
                    var cardExtent = SearchCardExtent(feed, scroller);
                    var needed = retry || (cardExtent >= 0 && search.NeedHistoryPage(scroller.ViewportHeight,
                        cardExtent, scroller.ScrollableHeight - scroller.VerticalOffset, edgeInput: false));
                    queued = false;
                    if (!needed) return;
                    await current.LoadHistoryAsync(append: true, historySearch: token);
                }
                else queued = false;
                // A cursor can advance without adding any items or invalidating layout.
                QueueHistorySearchPage(true);
            });
        }
    }

    private double SearchCardExtent(GridView feed, ScrollViewer scroller)
    {
        if (searchResults.Count == 0) return 0;
        // The scroller can include empty space or the retry footer, not just cards.
        if (feed.ItemsPanelRoot is ItemsWrapGrid panel &&
            feed.ContainerFromIndex(searchResults.Count - 1) is FrameworkElement last && last.ActualHeight > 0)
            return last.TransformToVisual(panel).TransformPoint(default).Y + panel.ItemHeight;
        return scroller.ScrollableHeight > 0 ? scroller.ExtentHeight : -1;
    }

    private bool CanSearch() => !closed && !drainingWindowWatch && !settingsVisible && !downloadsVisible && playback.Selected is null &&
        controller is { CanPlayFeed: true, SelectedAccount: not null } current && IsSearchRoute(current.View);

    private void ArrangeSearch(double width)
    {
        if (width <= 0) return;
        var panel = C<Grid>("BrowseSearch");
        var compact = width < 650;
        Grid.SetRow(panel, compact ? 1 : 0);
        Grid.SetColumn(panel, compact ? 0 : 1);
        Grid.SetColumnSpan(panel, compact ? 3 : 1);
        panel.Width = compact ? Math.Min(430, width) : 430;
        panel.Margin = compact ? new Thickness(0, 8, 0, 0) : new Thickness(0);
    }

    private void BindSearch()
    {
        if (playback.Selected is not null) search.PauseHistoryPaging();
        var current = controller;
        var view = current?.View ?? BrowseView.Home;
        if (search.Bind(current is { Phase: SessionPhase.SignedIn } ? current.SelectedAccount : null,
            settingsVisible || downloadsVisible || !IsSearchRoute(view) ? BrowseView.Settings : view, current?.Videos ?? []))
            C<TextBox>("BrowseSearchBox").Text = "";
    }

    private void RenderSearch()
    {
        var box = C<TextBox>("BrowseSearchBox");
        var label = controller?.View switch
        {
            BrowseView.Subscriptions => "Search subscriptions",
            BrowseView.History => "Search history",
            _ => "Search YouTube or paste a video link"
        };
        var maxLength = controller?.View == BrowseView.Home ? PublicVideoSearch.MaxInputLength : 160;
        if (box.MaxLength != maxLength) box.MaxLength = maxLength;
        if (box.PlaceholderText != label) { box.PlaceholderText = label; AutomationProperties.SetName(box, label); }
        bool supportsSearch = IsSearchRoute(controller?.View ?? BrowseView.Home);
        var columns = C<Grid>("BrowseHeader").ColumnDefinitions;
        var titleWidth = supportsSearch ? GridLength.Auto : new GridLength(1, GridUnitType.Star);
        var searchWidth = supportsSearch ? new GridLength(1, GridUnitType.Star) : new GridLength(0);
        if (!columns[0].Width.Equals(titleWidth)) columns[0].Width = titleWidth;
        if (!columns[1].Width.Equals(searchWidth)) columns[1].Width = searchWidth;
        C<Grid>("BrowseSearch").Visibility = ToVisibility(supportsSearch && controller?.SelectedAccount is not null);
        box.IsEnabled = supportsSearch && controller is { CanPlayFeed: true, SelectedAccount: not null };
        UpdateSearchButtons();
        C<Grid>("SearchResultsPanel").Visibility = ToVisibility(search.Active);
        var feed = C<GridView>("SearchResultsList");
        var keepsPrefix = searchResults.Count <= search.Videos.Count &&
            searchResults.Select((video, i) => ReferenceEquals(video, search.Videos[i])).All(same => same);
        if (!keepsPrefix)
        {
            CancelLibraryImages(feed);
            searchResults.Clear();
            FindFeedScroller(feed)?.ChangeView(null, 0, null, disableAnimation: true);
        }
        for (var i = searchResults.Count; i < search.Videos.Count; i++) searchResults.Add(search.Videos[i]);
        var historySearch = search.Active && controller?.View == BrowseView.History;
        var retry = C<Button>("HistorySearchRetryButton");
        retry.Visibility = ToVisibility(historySearch && controller is { AppendFailed: true, Continuation: not null });
        retry.IsEnabled = controller is { Busy: false };
        var scope = controller?.View switch
        {
            BrowseView.History => "loaded history",
            BrowseView.Subscriptions => controller.SelectedSubscriptionChannel is { } channel ? $"loaded videos from {channel.Name}" : "loaded subscriptions",
            _ => "YouTube"
        };
        var status = !search.Active ? "" : search.Busy ? "Searching YouTube…" : search.Failed ?
            "Couldn’t search YouTube. Try again." : controller is { Busy: true, Appending: false } && controller.View != BrowseView.Home ?
            $"Loading {scope}…" : search.Videos.Count == 0 ? $"No matches in {scope}." :
            $"{search.Videos.Count} {(search.Videos.Count == 1 ? "result" : "results")} in {scope}";
        if (historySearch && controller is { } current)
        {
            var count = search.Videos.Count;
            var results = $"{count} {(count == 1 ? "result" : "results")}";
            status = current.Busy && current.Appending ? (count == 0 ? "Searching older history…" : $"{results} · Searching older history…") :
                !current.Busy && !string.IsNullOrWhiteSpace(current.Status) ? $"{results} · {current.Status}" :
                count > 0 ? results : current.Busy || (current.Continuation is not null && search.HasHistoryDemand) ? "Searching history…" :
                "No matches in the history YouTube returned.";
        }
        var statusText = C<TextBlock>("SearchResultsStatus");
        if (statusText.Text != status) statusText.Text = status;
        checkHistorySearchLayout?.Invoke();
    }

    private void UpdateSearchButtons()
    {
        bool hasText = !string.IsNullOrWhiteSpace(C<TextBox>("BrowseSearchBox").Text);
        C<Button>("BrowseSearchSubmit").IsEnabled = controller is { CanPlayFeed: true, SelectedAccount: not null } current && IsSearchRoute(current.View) && hasText;
        C<Button>("BrowseSearchClear").Visibility = ToVisibility(search.Active || hasText);
    }

    private async Task SubmitSearchAsync(string text)
    {
        if (!CanSearch()) return;
        var operation = search.SubmitAsync(text);
        Render();
        FindFeedScroller(C<GridView>("SearchResultsList"))?.ChangeView(null, 0, null, disableAnimation: true);
        await operation;
        Render();
    }

    private void ClearSearch()
    {
        if (closed || settingsVisible || downloadsVisible || playback.Selected is not null ||
            controller is not { SelectedAccount: not null } current || !IsSearchRoute(current.View)) return;
        search.Clear();
        var box = C<TextBox>("BrowseSearchBox");
        box.Text = "";
        Render();
        box.Focus(FocusState.Programmatic);
    }
}
