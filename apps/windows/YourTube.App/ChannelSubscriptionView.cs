using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Windows.System;
using YourTube.Core;

namespace YourTube.App;

internal sealed partial class MainWindow
{
    private sealed record SubscriptionContext(SessionController Controller, YouTubeAccount Account, HistoryVideo Video, CancellationTokenSource Lifetime);
    private SubscriptionContext? subscriptionContext;
    private VideoChannelSubscription? videoSubscription;
    private string? channelDetailsName;
    private string? subscriptionNotice;
    private bool subscriptionBusy;
    private bool subscriptionChanging;
    private RollingAccountIcon subscriptionArtwork = null!;
    private ContentDialog? subscriptionDialog;

    private void QueueSubscriptionFeedRefresh(HistoryVideo? origin, bool restoreFocus = true)
    {
        if (controller is not { View: BrowseView.Subscriptions, SelectedAccount: { } account } current) return;
        var originalRoute = current.SelectedSubscriptionChannel;
        string query = search.Query;
        bool OwnsFeed() => !closed && !playerFlyoutsClosing && !settingsVisible && !downloadsVisible &&
            playback.Selected is null && ReferenceEquals(controller, current) && ReferenceEquals(current.SelectedAccount, account) &&
            current.View == BrowseView.Subscriptions;
        // Back already queued ordinary focus restoration; do not wait for the network to restore focus.
        DispatcherQueue.TryEnqueue(async () =>
        {
            if (!OwnsFeed()) return;
            var route = current.SelectedSubscriptionChannel;
            var focused = root.XamlRoot is { } before ? FocusManager.GetFocusedElement(before) : null;
            var snapshot = await current.RefreshChangedSubscriptionsAsync(() => OwnsFeed() && ReferenceEquals(current.SelectedSubscriptionChannel, route));
            if (!restoreFocus || !ReferenceEquals(route, originalRoute) || snapshot is null) return;
            bool OwnsRefresh() => OwnsFeed() && search.Query == query && current.OwnsSubscriptionRefresh(snapshot);
            if (!OwnsRefresh()) return;
            var after = root.XamlRoot is { } live ? FocusManager.GetFocusedElement(live) : null;
            if (after is not null && !ReferenceEquals(focused, after) && focused is FrameworkElement { IsLoaded: true }) return;
            var refreshedRoute = snapshot.Channel;
            bool sameRoute = route is null ? refreshedRoute is null : refreshedRoute is not null && route.MatchesRoute(refreshedRoute);

            if (route is not null && refreshedRoute is null)
            {
                DispatcherQueue.TryEnqueue(() =>
                {
                    if (!OwnsRefresh()) return;
                    if (root.XamlRoot is { } xamlRoot && FocusManager.GetFocusedElement(xamlRoot) is { } latestFocus &&
                        !ReferenceEquals(after, latestFocus)) return;
                    var list = C<ListView>("ChannelsList");
                    if (!ReferenceEquals(list.SelectedItem, AllSubscriptions)) return;
                    list.ScrollIntoView(AllSubscriptions);
                    list.UpdateLayout();
                    if (list.ContainerFromItem(AllSubscriptions) is Control item && item.Focus(FocusState.Programmatic)) return;
                    RestoreLibraryFocus(null, ownsRefresh: OwnsRefresh);
                });
                return;
            }
            RestoreLibraryFocus(sameRoute ? origin : null, matchVideoId: true, ownsRefresh: OwnsRefresh);
        });
    }

    private void WireChannelSubscriptions()
    {
        subscriptionArtwork = CreateRollingArtwork("Subscription");
        C<Grid>("PlayerSubscriptionArtwork").Children.Add(subscriptionArtwork.View);
        C<Button>("PlayerSubscriptionButton").Click += async (sender, _) => await UseSubscriptionActionAsync((Button)sender);
        C<Button>("ChannelSubscriptionButton").Click += async (sender, _) => await UseSubscriptionActionAsync((Button)sender);
        C<Button>("PlayerChannelButton").Click += (_, _) =>
        {
            if (subscriptionContext is not { } context || !OwnsSubscription(context) || videoSubscription is not { } channel ||
                fullscreen || playback.Busy || playback.QualityBusy || subscriptionDialog is not null) return;
            if (playback.Active is { IsOpened: true } active)
                NativePlaybackSource.Attempt(() => { if (active.Player.PlaybackSession.CanPause) active.Player.Pause(); });
            channelDetailsName = channel.Name;
            RenderPlayback();
            C<ScrollViewer>("ChannelDetailsPanel").ChangeView(null, 0, null, disableAnimation: true);
            C<Button>("ChannelBackButton").Focus(FocusState.Programmatic);
        };
        C<Button>("ChannelBackButton").Click += (_, _) => BackFromChannelDetails();
        C<ScrollViewer>("ChannelDetailsPanel").KeyDown += (_, args) =>
        {
            if (args.Key != VirtualKey.Escape || subscriptionDialog is not null) return;
            args.Handled = true;
            BackFromChannelDetails();
        };
        foreach (string prefix in new[] { "Player", "Channel" })
            C<Button>($"{prefix}SubscriptionDismiss").Click += (_, _) =>
            {
                subscriptionNotice = null;
                RenderSubscriptionActions();
                if (!C<Button>($"{prefix}SubscriptionButton").Focus(FocusState.Programmatic))
                    C<Button>(prefix == "Player" ? "PlayerChannelButton" : "ChannelBackButton").Focus(FocusState.Programmatic);
            };
    }

    private void BackFromChannelDetails()
    {
        if (channelDetailsName is null) return;
        channelDetailsName = null;
        RenderPlayback();
        if (!C<Button>("PlayerChannelButton").Focus(FocusState.Programmatic))
            C<Button>("PlayerSubscriptionButton").Focus(FocusState.Programmatic);
    }

    private bool OwnsSubscription(SubscriptionContext context) =>
        !closed && !playerFlyoutsClosing && !closingTheater && !settingsVisible && !downloadsVisible &&
        ReferenceEquals(subscriptionContext, context) && !context.Lifetime.IsCancellationRequested &&
        ReferenceEquals(controller, context.Controller) && ReferenceEquals(controller.SelectedAccount, context.Account) &&
        ReferenceEquals(playback.Selected, context.Video);

    private void RetireSubscriptionContext()
    {
        var previous = subscriptionContext;
        subscriptionContext = null;
        if (previous is null) return;
        previous.Lifetime.Cancel();
        previous.Lifetime.Dispose();
        subscriptionDialog?.Hide();
        subscriptionDialog = null;
        videoSubscription = null;
        channelDetailsName = null;
        subscriptionNotice = null;
        subscriptionBusy = subscriptionChanging = false;
        subscriptionArtwork.SetState(null, working: false, animate: false);
    }

    private void UpdateSubscriptionContext(HistoryVideo? selected)
    {
        if (subscriptionContext is { } existing && OwnsSubscription(existing) && ReferenceEquals(existing.Video, selected)) return;
        RetireSubscriptionContext();
        if (closed || closingTheater || playerFlyoutsClosing || selected is null ||
            controller is not { CanPlayFeed: true, SelectedAccount: { } account } current)
        {
            RenderSubscriptionActions();
            return;
        }
        var context = subscriptionContext = new(current, account, selected, new());
        _ = ReadSubscriptionAsync(context);
    }

    private async Task ReadSubscriptionAsync(SubscriptionContext context)
    {
        subscriptionBusy = true;
        subscriptionNotice = null;
        RenderSubscriptionActions();
        var channel = await context.Controller.ReadVideoSubscriptionAsync(context.Account, context.Video.VideoId, context.Lifetime.Token);
        if (!OwnsSubscription(context)) return;
        subscriptionBusy = false;
        videoSubscription = channel;
        if (channel is null) subscriptionNotice = "Couldn’t check this channel’s subscription status.";
        RenderSubscriptionActions();
    }

    private void RenderSubscriptionActions()
    {
        var current = subscriptionContext;
        var channel = videoSubscription;
        var author = C<Button>("PlayerChannelButton");
        author.Visibility = ToVisibility(channel is not null && current is not null);
        C<TextBlock>("PlayerAuthor").Visibility = ToVisibility(author.Visibility != Visibility.Visible);
        C<TextBlock>("PlayerChannelName").Text = channel?.Name ?? "";
        C<TextBlock>("ChannelDetailsName").Text = channelDetailsName ?? "";
        C<TextBlock>("ChannelOriginVideo").Text = current is null ? "" : $"Video: {current.Video.Title}";
        var player = C<Button>("PlayerSubscriptionButton");
        bool subscribed = channel is { IsSubscribed: true };
        var action = subscriptionChanging ? (subscribed ? "Unsubscribing…" : "Subscribing…") : subscriptionBusy ? "Checking subscription status…" :
            channel is null ? "Retry subscription check" : subscribed ? "Unsubscribe" : "Subscribe";
        subscriptionArtwork.SetState(channel?.IsSubscribed, subscriptionChanging, volumeMotionSettings.AnimationsEnabled);
        AutomationProperties.SetName(player, channel is not null && !subscriptionBusy
            ? subscribed ? $"Unsubscribe from {channel.Name}" : $"Subscribe to {channel.Name}" : action);
        AutomationProperties.SetItemStatus(player, subscriptionBusy ? "Busy" : channel is null ? "Unknown" : subscribed ? "Subscribed" : "Not subscribed");
        ToolTipService.SetToolTip(player, action);
        player.IsEnabled = current is not null && !subscriptionBusy;
        player.Visibility = ToVisibility(current is not null);
        UpdatePlayerControlsVisibility();

        var button = C<Button>("ChannelSubscriptionButton");
        var label = channel is null ? (subscriptionBusy ? "Checking…" : "Retry subscription check") : subscribed ? "Subscribed" : "Subscribe";
        button.Content = subscribed ? "✓  Subscribed" : label;
        button.Style = channel is { IsSubscribed: false } ? (Style)root.Resources["ChannelSubscribeAction"] : null;
        AutomationProperties.SetName(button, label);
        ToolTipService.SetToolTip(button, subscribed ? "Unsubscribe from this channel" : null);
        button.IsEnabled = current is not null && !subscriptionBusy;
        button.Visibility = ToVisibility(current is not null && (channel is not null || !subscriptionBusy));

        foreach (string prefix in new[] { "Player", "Channel" })
        {
            C<TextBlock>($"{prefix}SubscriptionStatus").Text = subscriptionNotice ?? "";
            C<Grid>($"{prefix}SubscriptionNotice").Visibility = ToVisibility(subscriptionNotice is not null);
        }
    }

    private async Task UseSubscriptionActionAsync(Button trigger)
    {
        if (subscriptionContext is not { } context || !OwnsSubscription(context) || subscriptionBusy || subscriptionDialog is not null) return;
        if (videoSubscription is not { } channel)
        {
            await ReadSubscriptionAsync(context);
            if (OwnsSubscription(context)) trigger.Focus(FocusState.Programmatic);
            return;
        }

        bool subscribe = !channel.IsSubscribed;
        if (!subscribe)
        {
            var confirmed = await ConfirmUnsubscribeAsync(channel);
            if (!OwnsSubscription(context) || !ReferenceEquals(videoSubscription, channel)) return;
            if (!confirmed)
            {
                trigger.Focus(FocusState.Programmatic);
                return;
            }
        }

        subscriptionBusy = subscriptionChanging = true;
        subscriptionNotice = null;
        RenderSubscriptionActions();
        var result = await context.Controller.ChangeVideoSubscriptionAsync(context.Account, context.Video.VideoId, channel, subscribe, context.Lifetime.Token);
        if (!OwnsSubscription(context)) return;
        subscriptionBusy = subscriptionChanging = false;
        videoSubscription = result is { Confirmed: true } ? result.Channel : null;
        subscriptionNotice = result is { Confirmed: true }
            ? null
            : "YouTube didn’t confirm the change. Check subscription status before trying again.";
        RenderSubscriptionActions();
        if (trigger.Visibility == Visibility.Visible) trigger.Focus(FocusState.Programmatic);
    }

    private async Task<bool> ConfirmUnsubscribeAsync(VideoChannelSubscription channel)
    {
        if (subscriptionDialog is not null || root.XamlRoot is not { } xamlRoot) return false;
        var dialog = new ContentDialog
        {
            XamlRoot = xamlRoot,
            RequestedTheme = root.ActualTheme,
            Title = $"Unsubscribe from {channel.Name}?",
            Content = new TextBlock { Text = "Their videos will no longer appear in Subscriptions. This won’t remove anything from History.", TextWrapping = TextWrapping.Wrap },
            PrimaryButtonText = "Unsubscribe",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Close
        };
        subscriptionDialog = dialog;
        try { return await dialog.ShowAsync() == ContentDialogResult.Primary; }
        catch (InvalidOperationException) { return false; }
        finally { if (ReferenceEquals(subscriptionDialog, dialog)) subscriptionDialog = null; }
    }
}
