using System.Collections.ObjectModel;
using Microsoft.UI;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Input;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.Storage.Streams;
using Windows.System;
using YourTube.Core;

namespace YourTube.App;

internal sealed partial class MainWindow
{
    private readonly LibraryThumbnails libraryThumbnails = new();
    private readonly HistoryPublicationDates publicationDates = new();
    private HistoryVideo? playerPublicationVideo;
    private CancellationTokenSource? playerPublicationRequest;
    private readonly Dictionary<FrameworkElement, (FrameworkElement Feed, CancellationTokenSource Request)> libraryImages = new();
    private readonly ObservableCollection<HistoryVideo> libraryVideos = new();
    private HistoryVideo? libraryOrigin;
    private bool? compactLibrary;

    private static bool IsVideoGridRoute(BrowseView view, SavedListSummary? list) =>
        view is BrowseView.Likes or BrowseView.History or BrowseView.Subscriptions ||
        (view == BrowseView.SavedLists && list is not null);

    private void WireLibrary()
    {
        var feed = C<GridView>("HistoryList");
        feed.ItemsSource = libraryVideos;
        WireFeedPaging(feed);
        C<Grid>("BrowseAndSettings").SizeChanged += (_, args) => ArrangeLibraryNavigation(args.NewSize.Width);
        feed.SizeChanged += (_, _) => SizeLibraryCards(feed);
        feed.Loaded += (_, _) => SizeLibraryCards(feed);
        feed.ContainerContentChanging += (_, args) => RenderLibraryCard(feed, args);
        WireHome();
    }

    private void WireFeedPaging(ListViewBase feed)
    {
        ScrollViewer? scroller = null;
        double offset = 0;
        var queuePage = CreateFeedPaging(
            view => feed.Visibility == Visibility.Visible && IsVideoGridRoute(view, controller?.SelectedSavedList),
            () => scroller is { } candidate ? (candidate, candidate.ViewportHeight, candidate.ScrollableHeight, candidate.VerticalOffset) : null);
        feed.Loaded += (_, _) =>
        {
            feed.ApplyTemplate();
            if (FindFeedScroller(feed) is not { } found || ReferenceEquals(scroller, found)) return;
            Detach();
            scroller = found;
            offset = found.VerticalOffset;
            found.ViewChanged += ViewChanged;
        };
        feed.Unloaded += (_, _) => Detach();
        feed.LayoutUpdated += (_, _) => queuePage(true);
        ObservePagingInput(feed, queuePage);

        void Detach()
        {
            if (scroller is not null) scroller.ViewChanged -= ViewChanged;
            scroller = null;
        }

        void ViewChanged(object? sender, ScrollViewerViewChangedEventArgs args)
        {
            if (scroller is null) return;
            var movedDown = scroller.VerticalOffset > offset;
            offset = scroller.VerticalOffset;
            if (movedDown) queuePage(false);
        }
    }

    private static void ObservePagingInput(FrameworkElement feed, Action<bool> queuePage)
    {
        // A downward gesture may not change the offset at the end of a short page.
        feed.AddHandler(UIElement.PointerWheelChangedEvent, new PointerEventHandler((_, args) =>
        {
            var wheel = args.GetCurrentPoint(feed).Properties;
            if (!wheel.IsHorizontalMouseWheel && wheel.MouseWheelDelta < 0 && (args.KeyModifiers & VirtualKeyModifiers.Shift) == 0)
                queuePage(false);
        }), handledEventsToo: true);
        feed.AddHandler(UIElement.KeyDownEvent, new KeyEventHandler((_, args) =>
        {
            if (args.Key is VirtualKey.Down or VirtualKey.PageDown or VirtualKey.End) queuePage(false);
        }), handledEventsToo: true);
    }

    private Action<bool> CreateFeedPaging(Func<BrowseView, bool> isVisibleRoute,
        Func<(FrameworkElement Scroller, double Viewport, double Scrollable, double Offset)?> measure)
    {
        bool queued = false;
        return QueuePage;

        static bool NearEnd(double viewport, double scrollable, double offset, bool underfilled) => viewport > 0 &&
            (underfilled ? scrollable == 0 : scrollable - offset <= viewport / 2);
        bool IsActive(BrowseView view) => !closed && !settingsVisible && !downloadsVisible && !search.Active && playback.Selected is null &&
            isVisibleRoute(view);

        void QueuePage(bool underfilled)
        {
            if (queued || measure() is not { } candidate || !NearEnd(candidate.Viewport, candidate.Scrollable, candidate.Offset, underfilled) ||
                controller is not { Busy: false, Phase: SessionPhase.SignedIn, AppendFailed: false,
                    SelectedAccount: { } account, Continuation: { } cursor } current || !IsActive(current.View)) return;
            var view = current.View;
            var videos = current.Videos;
            var selectedList = current.SelectedSavedList;
            // Don't mutate the collection inside a native scroll/input callback.
            queued = DispatcherQueue.TryEnqueue(async () =>
            {
                queued = false;
                if (measure() is not { } latest || !ReferenceEquals(candidate.Scroller, latest.Scroller) ||
                    !NearEnd(latest.Viewport, latest.Scrollable, latest.Offset, underfilled) ||
                    !ReferenceEquals(current, controller) || current is not { Busy: false, Phase: SessionPhase.SignedIn, AppendFailed: false } ||
                    current.View != view || !IsActive(view) || !ReferenceEquals(account, current.SelectedAccount) ||
                    !ReferenceEquals(videos, current.Videos) || !ReferenceEquals(selectedList, current.SelectedSavedList) ||
                    cursor != current.Continuation) return;
                await current.LoadHistoryAsync(append: true);
            });
        }
    }

    private void ArrangeLibraryNavigation(double width)
    {
        if (width <= 0) return;
        var compact = width < 640;
        if (compactLibrary == compact) return;
        compactLibrary = compact;
        var rail = C<Border>("NavigationRail");
        var railScroll = C<ScrollViewer>("NavigationRailScroll");
        var nav = C<StackPanel>("LibraryNavigation");
        var account = C<Button>("AccountButton");
        var content = C<Grid>("WorkspaceContent");
        rail.Width = compact ? double.NaN : 166;
        rail.Padding = compact ? new Thickness(6, 6, 6, 6) : new Thickness(11, 16, 11, 8);
        rail.BorderThickness = compact ? new Thickness(0, 0, 0, 1) : new Thickness(0, 0, 1, 0);
        nav.Orientation = compact ? Orientation.Horizontal : Orientation.Vertical;
        railScroll.HorizontalScrollMode = compact ? ScrollMode.Enabled : ScrollMode.Disabled;
        railScroll.HorizontalScrollBarVisibility = compact ? ScrollBarVisibility.Auto : ScrollBarVisibility.Disabled;
        railScroll.VerticalScrollMode = compact ? ScrollMode.Disabled : ScrollMode.Enabled;
        railScroll.VerticalScrollBarVisibility = compact ? ScrollBarVisibility.Disabled : ScrollBarVisibility.Auto;
        Grid.SetRow(account, compact ? 0 : 1);
        Grid.SetColumn(account, compact ? 1 : 0);
        account.Margin = compact ? new Thickness(5, 0, 0, 0) : new Thickness(0, 5, 0, 0);
        account.Flyout.Hide();
        account.Flyout.Placement = compact ? FlyoutPlacementMode.BottomEdgeAlignedRight : FlyoutPlacementMode.TopEdgeAlignedLeft;
        C<FontIcon>("AccountChevron").Glyph = compact ? "\uE70D" : "\uE70E";
        Grid.SetRow(rail, compact ? 0 : 1);
        Grid.SetColumnSpan(rail, compact ? 2 : 1);
        Grid.SetColumn(content, compact ? 0 : 1);
        Grid.SetColumnSpan(content, compact ? 2 : 1);
    }

    private static void SizeLibraryCards(GridView feed)
    {
        if (feed.ItemsPanelRoot is not ItemsWrapGrid panel || feed.ActualWidth <= 24) return;
        var available = feed.ActualWidth - feed.Padding.Left - feed.Padding.Right - 2;
        var columns = Math.Clamp((int)(available / 190), 1, 4);
        var width = Math.Max(1, Math.Min(328, Math.Floor(available / columns)));
        var height = Math.Ceiling(Math.Max(1, width - 12) * 9 / 16) + 76;
        if (panel.ItemWidth != width) panel.ItemWidth = width;
        if (panel.ItemHeight != height) panel.ItemHeight = height;
    }

    private void SetLibraryDestination(Button button, string title, bool enabled, bool active)
    {
        button.IsEnabled = enabled;
        button.Background = active ? activeRailBackground : new SolidColorBrush(Colors.Transparent);
        if (active) button.Foreground = activeRailText;
        else button.ClearValue(Control.ForegroundProperty);
        AutomationProperties.SetName(button, active ? $"{title}, selected" : title);
    }

    private void RestoreLibraryFocus(HistoryVideo? origin, bool matchVideoId = false, Func<bool>? ownsRefresh = null)
    {
        var owner = controller;
        var account = owner?.SelectedAccount;
        var view = owner?.View;
        var route = owner?.SelectedSubscriptionChannel;
        var savedList = owner?.SelectedSavedList;
        var query = search.Query;
        HistoryVideo? Match(IReadOnlyList<HistoryVideo> videos) => videos.FirstOrDefault(video => ReferenceEquals(video, origin)) ??
            (matchVideoId && origin is not null && BrowserPolicy.VideoUri(origin.VideoId) is not null
                ? videos.FirstOrDefault(video => video.VideoId == origin.VideoId) : null);
        DispatcherQueue.TryEnqueue(() =>
        {
            if (closed || settingsVisible || downloadsVisible || playback.Selected is not null || owner is not { CanPlayFeed: true } ||
                !ReferenceEquals(controller, owner) || !ReferenceEquals(owner.SelectedAccount, account) || owner.View != view ||
                !ReferenceEquals(owner.SelectedSubscriptionChannel, route) || !ReferenceEquals(owner.SelectedSavedList, savedList) ||
                search.Query != query || ownsRefresh?.Invoke() == false) return;
            if (search.Active)
            {
                var results = C<GridView>("SearchResultsList");
                if (Match(search.Videos) is { } result)
                {
                    results.ScrollIntoView(result);
                    results.UpdateLayout();
                    if (results.ContainerFromItem(result) is Control item && item.Focus(FocusState.Programmatic)) return;
                }
                C<TextBox>("BrowseSearchBox").Focus(FocusState.Programmatic);
                return;
            }
            if (owner.View == BrowseView.Home)
            {
                RestoreHomeFocus(origin);
                return;
            }
            var feed = C<GridView>("HistoryList");
            if (Match(owner.Videos) is { } target)
            {
                feed.ScrollIntoView(target);
                feed.UpdateLayout();
                if (feed.ContainerFromItem(target) is Control item && item.Focus(FocusState.Programmatic)) return;
            }
            if (feed.Focus(FocusState.Programmatic)) return;
            if (savedList is not null && C<Button>("SavedListsBackButton").Focus(FocusState.Programmatic)) return;
            C<Button>(owner.View switch
            {
                BrowseView.Subscriptions => "SubscriptionsButton",
                BrowseView.Likes => "LikesButton",
                BrowseView.SavedLists => "SavedListsButton",
                _ => "HistoryButton"
            }).Focus(FocusState.Programmatic);
        });
    }

    private void RenderLibraryVideos(IReadOnlyList<HistoryVideo>? videos)
    {
        if (ReferenceEquals(displayedVideos, videos)) return;
        displayedVideos = videos;
        var keepsPrefix = videos is not null && libraryVideos.Count <= videos.Count &&
            libraryVideos.Select((video, i) => ReferenceEquals(video, videos[i])).All(same => same);
        if (!keepsPrefix)
        {
            libraryOrigin = null;
            CancelLibraryImages(C<GridView>("HistoryList"));
            libraryVideos.Clear();
        }
        if (videos is not null)
            for (var i = libraryVideos.Count; i < videos.Count; i++) libraryVideos.Add(videos[i]);
    }

    private static ScrollViewer? FindFeedScroller(DependencyObject parent)
    {
        for (var i = 0; i < VisualTreeHelper.GetChildrenCount(parent); i++)
        {
            var child = VisualTreeHelper.GetChild(parent, i);
            if (child is ScrollViewer scroller) return scroller;
            if (FindFeedScroller(child) is { } descendant) return descendant;
        }
        return null;
    }

    private void RenderLibraryCard(GridView feed, ContainerContentChangingEventArgs args)
    {
        var container = args.ItemContainer;
        CancelLibraryImage(container);
        AutomationProperties.SetName(container, "");
        if (container.ContentTemplateRoot is not Grid host) return;
        foreach (var child in host.Children.OfType<Button>())
            if (child.Tag is Action detach) detach();
        host.Children.Clear();
        host.RowDefinitions.Clear();
        if (closed || args.InRecycleQueue || args.Item is not HistoryVideo video) return;
        SizeLibraryCards(feed);
        BindLibraryCard(feed, container, host, video);
        args.Handled = true;
    }

    private void BindLibraryCard(FrameworkElement feed, FrameworkElement container, Grid host, HistoryVideo video, double? shelfCaptionHeight = null)
    {
        var accent = cardAccent;
        var muted = cardMuted;
        var image = new Image { Stretch = Stretch.UniformToFill };
        var art = new Grid { Background = cardRaised, IsHitTestVisible = false };
        art.Children.Add(new FontIcon { Glyph = PlayGlyph, FontSize = 26, Foreground = accent });
        art.Children.Add(image);
        if (!string.IsNullOrWhiteSpace(video.Duration))
        {
            var badge = new Border
            {
                HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Bottom,
                Margin = new Thickness(0, 0, 6, 6), Padding = new Thickness(5, 2, 5, 2), CornerRadius = new CornerRadius(4),
                Background = new SolidColorBrush(ColorHelper.FromArgb(255, 21, 18, 22)),
                Child = new TextBlock
                {
                    Text = video.Duration, FontSize = 12,
                    Foreground = new SolidColorBrush(Colors.White), FontWeight = Microsoft.UI.Text.FontWeights.SemiBold
                }
            };
            AutomationProperties.SetAccessibilityView(badge, AccessibilityView.Raw);
            art.Children.Add(badge);
        }
        var progress = controller?.View is BrowseView.History or BrowseView.Subscriptions ? video.PercentWatched : null;
        if (progress is > 0)
        {
            var bar = new ProgressBar { Value = Math.Clamp(progress.Value, 0, 100), Foreground = accent, Height = 4, VerticalAlignment = VerticalAlignment.Bottom };
            AutomationProperties.SetAccessibilityView(bar, AccessibilityView.Raw);
            art.Children.Add(bar);
        }
        var cover = new Border { CornerRadius = new CornerRadius(7), Child = art };
        var labels = new StackPanel { Spacing = 2, Margin = new Thickness(3, 6, 3, 0) };
        labels.Children.Add(HomeShelfLayout.CreateTitle(video.Title));
        var metadata = new Grid { HorizontalAlignment = HorizontalAlignment.Left };
        var hasChannel = !string.IsNullOrWhiteSpace(video.Channel);
        var ageLabel = new TextBlock { FontSize = 12, Foreground = muted, Visibility = Visibility.Collapsed };
        var separator = new TextBlock { Text = "·", FontSize = 12, Foreground = muted, Margin = new Thickness(5, 0, 5, 0), Visibility = Visibility.Collapsed };
        if (hasChannel)
        {
            metadata.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
            metadata.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            metadata.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
            metadata.Children.Add(new TextBlock { Text = video.Channel, FontSize = 12, Foreground = muted, TextTrimming = TextTrimming.CharacterEllipsis });
            Grid.SetColumn(separator, 1);
            metadata.Children.Add(separator);
            Grid.SetColumn(ageLabel, 2);
        }
        metadata.Children.Add(ageLabel);
        labels.Children.Add(metadata);
        host.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
        host.RowDefinitions.Add(new RowDefinition { Height = new GridLength(shelfCaptionHeight ?? HomeShelfLayout.FullCaptionHeight) });
        host.Children.Add(cover);
        Grid.SetRow(labels, 1);
        host.Children.Add(labels);
        if (container is GridViewItem && controller?.View is BrowseView.Home or BrowseView.History or BrowseView.Subscriptions)
        {
            var actions = new Button { HorizontalAlignment = HorizontalAlignment.Right, VerticalAlignment = VerticalAlignment.Top };
            labels.Margin = new Thickness(3, 6, 35, 0);
            Grid.SetRow(actions, 1);
            host.Children.Add(actions);
            BindBrowseSubscriptionAction(actions, video, ReferenceEquals(feed, C<GridView>("SearchResultsList")));
        }
        else if (container is Button && controller?.View == BrowseView.Home)
            labels.Margin = new Thickness(3, 6, 35, 0);
        var identity = controller?.SelectedAccount;
        var age = video.PublishedAge ?? FormatPublicationAge(video.PublishedDate);
        SetPublication(age, video.PublishedDate);
        var request = new CancellationTokenSource();
        libraryImages.Add(container, (feed, request));
        _ = LoadCardDetailsAsync();

        void SetPublication(string? label, DateOnly? date)
        {
            var publication = SetPublicationLabel(ageLabel, label, date);
            separator.Visibility = ToVisibility(hasChannel && label is not null);
            var description = string.Join(", ", new[] { video.Title, video.Channel, publication, video.Duration, progress is int value ? $"{Math.Clamp(value, 0, 100)}% watched" : "" }.Where(part => !string.IsNullOrWhiteSpace(part)));
            AutomationProperties.SetName(container, $"{description}. Play video.");
        }

        async Task LoadCardDetailsAsync()
        {
            try
            {
                var thumbnail = LoadLibraryImageAsync(container, image, video.VideoId, request);
                // The feed may omit the age even for public videos. Never use a watch date.
                var publication = identity is not null && age is null ? LoadPublicationAsync() : Task.CompletedTask;
                await Task.WhenAll(thumbnail, publication);
            }
            catch (OperationCanceledException) { }
            finally
            {
                if (libraryImages.TryGetValue(container, out var current) && ReferenceEquals(request, current.Request)) libraryImages.Remove(container);
                request.Dispose();
            }
        }

        async Task LoadPublicationAsync()
        {
            var date = await publicationDates.LoadAsync(video.VideoId, request.Token);
            if (date is { } published && !closed && !request.IsCancellationRequested &&
                ReferenceEquals(identity, controller?.SelectedAccount) && libraryImages.TryGetValue(container, out var current) && ReferenceEquals(request, current.Request))
                SetPublication(FormatPublicationAge(published), published);
        }
    }

    private static string? FormatPublicationAge(DateOnly? date) => date is { } published
        ? HistoryPublicationDates.FormatAge(published, DateOnly.FromDateTime(DateTime.Today)) : null;

    private static string? SetPublicationLabel(TextBlock label, string? age, DateOnly? date)
    {
        label.Text = age ?? "";
        label.Visibility = ToVisibility(age is not null);
        var exact = age is not null && date is { } published ? $"Published {published:D}" : null;
        ToolTipService.SetToolTip(label, exact);
        if (age is null) return null;
        var description = age.StartsWith("Streamed ", StringComparison.OrdinalIgnoreCase) ||
            age.StartsWith("Premiered ", StringComparison.OrdinalIgnoreCase) ? age : $"Published {age}";
        return exact is null ? description : $"{description} ({exact})";
    }

    private void BindPlayerPublication(HistoryVideo? video)
    {
        if (ReferenceEquals(playerPublicationVideo, video)) return;
        playerPublicationVideo = video;
        playerPublicationRequest?.Cancel();
        playerPublicationRequest = null;
        var label = C<TextBlock>("PlayerPublication");
        var age = video?.PublishedAge ?? FormatPublicationAge(video?.PublishedDate);
        SetLabel(age, video?.PublishedDate);
        if (age is null && video is not null && controller?.SelectedAccount is { } identity)
        {
            var request = playerPublicationRequest = new();
            _ = LoadAsync(request, video, identity);
        }

        void SetLabel(string? value, DateOnly? date) =>
            AutomationProperties.SetName(label, SetPublicationLabel(label, value, date) ?? "");

        async Task LoadAsync(CancellationTokenSource request, HistoryVideo video, YouTubeAccount identity)
        {
            try
            {
                var date = await publicationDates.LoadAsync(video.VideoId, request.Token);
                if (date is { } published && !closed && !request.IsCancellationRequested &&
                    ReferenceEquals(playerPublicationRequest, request) && ReferenceEquals(playback.Selected, video) &&
                    ReferenceEquals(controller?.SelectedAccount, identity))
                    SetLabel(FormatPublicationAge(published), published);
            }
            catch (OperationCanceledException) { }
            finally
            {
                if (ReferenceEquals(playerPublicationRequest, request)) playerPublicationRequest = null;
                request.Dispose();
            }
        }
    }

    private async Task LoadLibraryImageAsync(FrameworkElement container, Image image, string videoId, CancellationTokenSource request)
    {
        try
        {
            var bytes = await libraryThumbnails.LoadAsync(videoId, request.Token);
            if (closed || request.IsCancellationRequested || bytes is null) return;
            var bitmap = await DecodeImageAsync(bytes, 480);
            if (!closed && !request.IsCancellationRequested && libraryImages.TryGetValue(container, out var current) && ReferenceEquals(request, current.Request))
                image.Source = bitmap;
        }
        catch (System.Runtime.InteropServices.COMException) { } // An unavailable or undecodable image leaves the placeholder.
    }

    private static async Task<BitmapImage> DecodeImageAsync(byte[] bytes, int width)
    {
        using var stream = new InMemoryRandomAccessStream();
        using var writer = new DataWriter(stream);
        writer.WriteBytes(bytes);
        await writer.StoreAsync();
        writer.DetachStream();
        stream.Seek(0);
        var bitmap = new BitmapImage();
        if (width > 0) bitmap.DecodePixelWidth = width;
        await bitmap.SetSourceAsync(stream);
        return bitmap;
    }

    private void CancelLibraryImage(FrameworkElement container)
    {
        if (libraryImages.Remove(container, out var entry)) entry.Request.Cancel();
    }

    private void CancelLibraryImages(GridView? feed = null)
    {
        foreach (var (container, entry) in libraryImages.Where(pair => feed is null || ReferenceEquals(pair.Value.Feed, feed)).ToArray())
        {
            libraryImages.Remove(container);
            entry.Request.Cancel();
        }
    }

    private void DisposeLibrary()
    {
        DisposeHome();
        CancelLibraryImages();
        libraryThumbnails.Dispose();
        playerPublicationRequest?.Cancel();
        publicationDates.Dispose();
    }
}
