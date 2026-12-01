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
        public bool? IsLiked { get; set; }
        public bool Busy { get; set; }
        public bool UserOperation { get; set; }
        // A dismissal can interrupt confirmation after dispatch. Carry the warning, not the draft, to the next opening.
        public bool SavedListCreateUnconfirmed { get; set; }
    }

    private VideoAccountContext? videoAccountContext;

    private void WireVideoAccountActions()
    {
        C<Button>("PlayerLikeButton").Click += async (_, _) => await UseVideoLikeAsync(userOperation: true);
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
        C<Button>("PlayerSaveButton").IsEnabled = true;
        _ = UseVideoLikeAsync(userOperation: false);
    }

    private void RetireVideoAccountContext()
    {
        if (videoAccountContext is not { } previous) return;
        videoAccountContext = null;
        HideSavedListFlyout();
        previous.Lifetime.Cancel();
        previous.Lifetime.Dispose();
        if (!closed)
        {
            C<Button>("PlayerSaveButton").IsEnabled = false;
            RenderVideoLike(null);
        }
    }

    private async Task UseVideoLikeAsync(bool userOperation)
    {
        if (videoAccountContext is not { } context || !OwnsVideoAccountContext(context) || context.Busy) return;
        var token = context.Lifetime.Token;
        var known = context.IsLiked;
        bool? desired = userOperation && known is { } value ? !value : null;
        context.Busy = true;
        context.UserOperation = userOperation;
        RenderVideoLike(desired is null ? "Checking Like status…" : "Updating Like…");
        if (!OwnsVideoAccountContext(context)) return;
        if (userOperation) UpdatePlayerControlsVisibility();
        bool? liked = null;
        string? notice;
        try
        {
            if (desired is null)
            {
                // Startup and explicit retries never ask for saved-list membership.
                liked = (await context.Controller.GetVideoAccountStateAsync(context.Video.VideoId, VideoAccountAction.Like, token))?.IsLiked;
                notice = liked is null ? "Like status unavailable. Use Like to check again." : null;
            }
            else
            {
                liked = (await context.Controller.SetVideoAccountActionAsync(context.Video.VideoId, VideoAccountAction.Like, desired.Value, token))?.IsLiked;
                notice = liked != desired ? "YouTube did not confirm the Like change. Check its status before trying again."
                    : liked == true ? "Video liked." : "Like removed.";
            }
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested) { return; }
        catch (YouTubeException)
        {
            notice = desired is null ? "Couldn’t check Like status. Use Like to retry."
                : "YouTube did not confirm the Like change. Check its status before trying again.";
        }
        if (!OwnsVideoAccountContext(context)) return;
        context.IsLiked = liked;
        context.Busy = false;
        if (userOperation) lastPlayerActivity = Environment.TickCount64;
        context.UserOperation = false;
        RenderVideoLike(notice);
        UpdatePlayerControlsVisibility();
    }

    private void RenderVideoLike(string? notice)
    {
        var button = C<Button>("PlayerLikeButton");
        var context = videoAccountContext;
        bool? value = context?.IsLiked;
        var label = value == true ? "Remove like" : context is not null && value is null ? "Retry checking like status" : "Like video";
        AutomationProperties.SetName(button, label);
        AutomationProperties.SetItemStatus(button, value is null ? "Unknown" : value.Value ? "Liked" : "Not liked");
        ToolTipService.SetToolTip(button, label);
        // The command guard suppresses duplicate clicks without ejecting keyboard focus.
        button.IsEnabled = context is not null;
        C<Border>("PlayerLikeIndicator").Visibility = ToVisibility(value == true);
        var status = C<TextBlock>("PlayerVideoAccountStatus");
        status.Text = notice ?? "";
        status.Visibility = ToVisibility(notice is not null);
        if (notice is not null && AutomationPeer.ListenerExists(AutomationEvents.LiveRegionChanged))
            FrameworkElementAutomationPeer.CreatePeerForElement(status)?.RaiseAutomationEvent(AutomationEvents.LiveRegionChanged);
    }
}
