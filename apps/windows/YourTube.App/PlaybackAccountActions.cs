using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using YourTube.Core;

namespace YourTube.App;

internal sealed partial class MainWindow
{
    // One owner for the selected video, independent of native rendition and presenter.
    private sealed class VideoAccountContext(SessionController controller, YouTubeAccount account, HistoryVideo video)
    {
        public SessionController Controller { get; } = controller;
        public string? LoginId { get; } = controller.ActiveLoginId;
        public YouTubeAccount Account { get; } = account;
        public HistoryVideo Video { get; } = video;
        public CancellationTokenSource Lifetime { get; } = new();
        public VideoAccountState? State { get; set; }
        public bool Busy { get; set; }
        public bool UserOperation { get; set; }
    }

    private VideoAccountContext? videoAccountContext;

    private void WireVideoAccountActions()
    {
        C<Button>("PlayerLikeButton").Click += async (_, _) => await UseVideoAccountActionAsync(VideoAccountAction.Like);
        C<Button>("PlayerWatchLaterButton").Click += async (_, _) => await UseVideoAccountActionAsync(VideoAccountAction.WatchLater);
    }

    private bool OwnsVideoAccountContext(VideoAccountContext context) =>
        !closed && !playerFlyoutsClosing && !closingTheater && !settingsVisible && !downloadsVisible && channelDetailsName is null &&
        ReferenceEquals(videoAccountContext, context) && !context.Lifetime.IsCancellationRequested &&
        controller is { Phase: SessionPhase.SignedIn } && ReferenceEquals(controller, context.Controller) &&
        ReferenceEquals(controller.SelectedAccount, context.Account) && controller.ActiveLoginId == context.LoginId &&
        ReferenceEquals(playback.Selected, context.Video);

    private void UpdateVideoAccountContext(HistoryVideo? selected)
    {
        if (videoAccountContext is { } existing && ReferenceEquals(existing.Video, selected) && OwnsVideoAccountContext(existing)) return;
        RetireVideoAccountContext();
        if (closed || playerFlyoutsClosing || closingTheater || selected is null ||
            controller is not { Phase: SessionPhase.SignedIn, SelectedAccount: { } account } current) return;
        videoAccountContext = new(current, account, selected);
        _ = UseVideoAccountActionAsync(null);
    }

    private void RetireVideoAccountContext()
    {
        if (videoAccountContext is not { } previous) return;
        videoAccountContext = null;
        previous.Lifetime.Cancel();
        previous.Lifetime.Dispose();
        if (!closed) RenderVideoAccountActions(null);
    }

    private static bool? VideoAccountValue(VideoAccountState? state, VideoAccountAction? action) => action switch
    {
        VideoAccountAction.Like => state?.IsLiked,
        VideoAccountAction.WatchLater => state?.IsInWatchLater,
        _ => null
    };

    private async Task UseVideoAccountActionAsync(VideoAccountAction? action)
    {
        if (videoAccountContext is not { } context || !OwnsVideoAccountContext(context) || context.Busy) return;
        var token = context.Lifetime.Token;
        var known = VideoAccountValue(context.State, action);
        var subject = action == VideoAccountAction.Like ? "Like" : "Watch Later";
        context.Busy = true;
        context.UserOperation = action.HasValue;
        RenderVideoAccountActions(action is null ? "Checking Like and Watch Later status…" :
            known is null ? $"Checking {subject} status…" : $"Updating {subject}…");
        if (!OwnsVideoAccountContext(context)) return;
        if (context.UserOperation) UpdatePlayerControlsVisibility();
        VideoAccountState? result = null;
        string? notice;
        try
        {
            if (action is not { } requested)
            {
                result = await context.Controller.GetVideoAccountStateAsync(context.Video.VideoId, token);
                notice = result switch
                {
                    { IsLiked: not null, IsInWatchLater: not null } => null,
                    { IsLiked: null, IsInWatchLater: not null } => "Like status unavailable. Use Like to check again.",
                    { IsLiked: not null, IsInWatchLater: null } => "Watch Later status unavailable. Use Save to Watch Later to check again.",
                    _ => "Like and Watch Later status unavailable. Use either button to check again."
                };
            }
            else if (known is null)
            {
                // An unknown button rechecks only its own state. Changing it requires another click.
                result = await context.Controller.GetVideoAccountStateAsync(context.Video.VideoId, requested, token);
                notice = VideoAccountValue(result, requested) is null ? $"{subject} status unavailable. Use the button to check again." : null;
            }
            else
            {
                bool desired = !known.Value;
                result = await context.Controller.SetVideoAccountActionAsync(context.Video.VideoId, requested, desired, token);
                notice = VideoAccountValue(result, requested) == desired
                    ? (requested, desired) switch
                    {
                        (VideoAccountAction.Like, true) => "Video liked.",
                        (VideoAccountAction.Like, false) => "Like removed.",
                        (VideoAccountAction.WatchLater, true) => "Saved to Watch Later.",
                        _ => "Removed from Watch Later."
                    }
                    : "YouTube did not confirm the change. Check the status before trying again.";
            }
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested) { return; }
        catch (YouTubeException)
        {
            notice = action is null ? "Couldn’t check Like and Watch Later status. Use either button to retry." : known is null
                ? $"Couldn’t check {subject} status. Use the button to retry."
                : $"YouTube did not confirm the {subject} change. Check its status before trying again.";
        }
        if (!OwnsVideoAccountContext(context)) return;
        var previous = context.State ?? new VideoAccountState(null, null);
        context.State = action switch
        {
            VideoAccountAction.Like => previous with { IsLiked = result?.IsLiked },
            VideoAccountAction.WatchLater => previous with { IsInWatchLater = result?.IsInWatchLater },
            _ => result
        };
        context.Busy = false;
        if (context.UserOperation) lastPlayerActivity = Environment.TickCount64;
        context.UserOperation = false;
        RenderVideoAccountActions(notice);
        UpdatePlayerControlsVisibility();
    }

    private void RenderVideoAccountActions(string? notice)
    {
        var context = videoAccountContext;
        Render(C<Button>("PlayerLikeButton"), C<Border>("PlayerLikeIndicator"), context?.State?.IsLiked,
            "Like video", "Remove like", "Liked", "Not liked", "Retry checking like status");
        Render(C<Button>("PlayerWatchLaterButton"), C<Border>("PlayerWatchLaterIndicator"), context?.State?.IsInWatchLater,
            "Save to Watch Later", "Remove from Watch Later", "In Watch Later", "Not in Watch Later", "Retry checking Watch Later status");
        var status = C<TextBlock>("PlayerVideoAccountStatus");
        status.Text = notice ?? "";
        status.Visibility = ToVisibility(notice is not null);
        if (notice is not null && AutomationPeer.ListenerExists(AutomationEvents.LiveRegionChanged))
            FrameworkElementAutomationPeer.CreatePeerForElement(status)?.RaiseAutomationEvent(AutomationEvents.LiveRegionChanged);

        void Render(Button button, Border indicator, bool? value, string add, string remove, string present, string absent, string retry)
        {
            var label = value == true ? remove : add;
            // The command guard suppresses duplicate clicks without ejecting keyboard focus.
            bool enabled = context is not null;
            if (enabled && value is null) label = retry;
            AutomationProperties.SetName(button, label);
            AutomationProperties.SetItemStatus(button, value is null ? "Unknown" : value.Value ? present : absent);
            ToolTipService.SetToolTip(button, label);
            button.IsEnabled = enabled;
            indicator.Visibility = ToVisibility(value == true);
        }
    }
}
