using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using YourTube.Core;

namespace YourTube.App;

internal sealed partial class MainWindow
{
    private sealed record BrowseSubscriptionOperation(Func<bool> IsCurrent, Action Retire);
    private BrowseSubscriptionOperation? browseSubscription;
    private Func<bool>? ownsBrowseSubscriptionNotice;

    private void CheckBrowseSubscriptionOwner()
    {
        if (browseSubscription is { } operation && !operation.IsCurrent()) operation.Retire();
        if (ownsBrowseSubscriptionNotice?.Invoke() == false) SetBrowseSubscriptionNotice(null);
    }

    private void SetBrowseSubscriptionNotice(string? message, Func<bool>? owns = null)
    {
        ownsBrowseSubscriptionNotice = owns;
        var notice = C<InfoBar>("BrowseSubscriptionNotice");
        notice.Message = message ?? "";
        notice.IsOpen = message is not null;
    }

    private void BindBrowseSubscriptionAction(Button trigger, HistoryVideo video, bool fromSearch)
    {
        if (controller is not { SelectedAccount: { } account } current || BrowserPolicy.VideoUri(video.VideoId) is null) return;
        var view = current.View;
        var route = current.SelectedSubscriptionChannel;
        var command = new Button { HorizontalAlignment = HorizontalAlignment.Stretch, MinWidth = 145 };
        var flyout = new Flyout { Content = command };
        trigger.Width = 34;
        trigger.Height = 34;
        trigger.Padding = new Thickness(0);
        trigger.Content = new FontIcon { Glyph = "\uE712", FontSize = 16 };
        trigger.Visibility = Visibility.Visible;
        trigger.Flyout = flyout;
        AutomationProperties.SetName(trigger, $"More actions for {video.Title}");
        ToolTipService.SetToolTip(trigger, "More actions");

        var query = "";
        bool OwnsVisit() => !closed && !playerFlyoutsClosing && !settingsVisible && !downloadsVisible &&
            playback.Selected is null && ReferenceEquals(controller, current) && current.Phase == SessionPhase.SignedIn &&
            ReferenceEquals(current.SelectedAccount, account) && current.View == view;
        bool OwnsSearch() => search.Active == fromSearch && search.Query == query;
        bool OwnsRoute() => OwnsVisit() && ReferenceEquals(current.SelectedSubscriptionChannel, route);
        bool OwnsNotice() => OwnsVisit() && OwnsSearch() && (route is { } previous
            ? current.SelectedSubscriptionChannel is { } selected && previous.MatchesRoute(selected)
            : current.SelectedSubscriptionChannel is null);
        bool OwnsCard() => OwnsRoute() && OwnsSearch() && current.CanPlayFeed && trigger.IsLoaded && ReferenceEquals(trigger.Flyout, flyout) &&
            PlaybackFeed.Any(candidate => ReferenceEquals(candidate, video));

        CancellationTokenSource? lifetime = null;
        VideoChannelSubscription? channel = null;
        bool activated = false;
        bool changing = false;
        BrowseSubscriptionOperation? operation = null;
        operation = new(() => changing ? OwnsVisit() : OwnsCard(), Retire);
        void Retire()
        {
            if (lifetime is not { } previous || !ReferenceEquals(browseSubscription, operation)) return;
            browseSubscription = null;
            lifetime = null;
            channel = null;
            previous.Cancel();
            previous.Dispose();
            flyout.Hide();
            if (activated) subscriptionDialog?.Hide();
            activated = false;
            changing = false;
        }

        async Task ReadAsync(CancellationTokenSource owner)
        {
            command.Content = "Checking subscription…";
            AutomationProperties.SetName(command, "Checking subscription");
            command.IsEnabled = false;
            var result = await current.ReadVideoSubscriptionAsync(account, video.VideoId, owner.Token);
            if (!ReferenceEquals(lifetime, owner) || !OwnsCard()) return;
            channel = result;
            command.Content = channel is null ? "Retry subscription check" : channel.IsSubscribed ? "Unsubscribe" : "Subscribe";
            AutomationProperties.SetName(command, channel is null ? "Retry subscription check" :
                $"{(channel.IsSubscribed ? "Unsubscribe from" : "Subscribe to")} {channel.Name}");
            command.IsEnabled = true;
            command.Focus(FocusState.Programmatic);
        }

        flyout.Opening += (_, _) =>
        {
            command.IsEnabled = false;
            command.Content = "Checking subscription…";
            AutomationProperties.SetName(command, "Checking subscription");
        };
        flyout.Opened += async (_, _) =>
        {
            query = search.Query;
            if (!OwnsCard() || browseSubscription is not null || subscriptionDialog is not null)
            {
                flyout.Hide();
                return;
            }
            SetBrowseSubscriptionNotice(null);
            browseSubscription = operation;
            await ReadAsync(lifetime = new());
        };
        flyout.Closed += (_, _) => { if (!activated) Retire(); };
        void RetireCard() { if (!changing) Retire(); }
        RoutedEventHandler unloaded = (_, _) => RetireCard();
        trigger.Unloaded += unloaded;
        trigger.Tag = (Action)(() => { RetireCard(); trigger.Unloaded -= unloaded; });

        command.Click += async (_, _) =>
        {
            if (activated || lifetime is not { } owner || !OwnsCard()) return;
            if (channel is not { } expected) { await ReadAsync(owner); return; }
            activated = true;
            flyout.Hide();
            var subscribe = !expected.IsSubscribed;
            try
            {
                if (!subscribe)
                {
                    var confirmed = await ConfirmUnsubscribeAsync(expected);
                    if (ReferenceEquals(lifetime, owner) && OwnsCard()) trigger.Focus(FocusState.Programmatic);
                    if (!confirmed) return;
                }
                if (!ReferenceEquals(lifetime, owner) || !OwnsCard()) return;
                changing = true;
                // The exact card gates dispatch. Once sent, readback and rail reconciliation belong to the visit.
                var result = await current.ChangeVideoSubscriptionAsync(account, video.VideoId, expected, subscribe, owner.Token, OwnsCard);
                if (!ReferenceEquals(lifetime, owner) || !OwnsVisit()) return;
                if (result is not { Confirmed: true } && OwnsNotice())
                    SetBrowseSubscriptionNotice("YouTube didn’t confirm the change. Reopen the video’s menu to check the current subscription.", OwnsNotice);
                QueueSubscriptionFeedRefresh(video, restoreFocus: OwnsRoute() && OwnsSearch());
            }
            finally
            {
                if (ReferenceEquals(lifetime, owner))
                {
                    Retire();
                    if (OwnsCard() && (root.XamlRoot is not { } xamlRoot ||
                        Microsoft.UI.Xaml.Input.FocusManager.GetFocusedElement(xamlRoot) is not FrameworkElement { IsLoaded: true }))
                        trigger.Focus(FocusState.Programmatic);
                }
            }
        };
    }
}
