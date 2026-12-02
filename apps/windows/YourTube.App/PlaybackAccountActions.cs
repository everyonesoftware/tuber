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
        public bool? IsSaved { get; set; }
        public bool Busy { get; set; }
        public bool UserOperation { get; set; }
        // A dismissal can interrupt confirmation after dispatch. Carry the warning, not the draft, to the next opening.
        public bool SavedListCreateUnconfirmed { get; set; }

        public void UpdateSaveMembership(IReadOnlyList<SavedList> lists) => IsSaved =
            lists.Any(list => list.ContainsVideo == true) ? true : lists.Any(list => list.ContainsVideo is null) ? null : false;
    }

    private VideoAccountContext? videoAccountContext;
    private RollingAccountIcon likeArtwork = null!;
    private RollingAccountIcon saveArtwork = null!;

    private RollingAccountIcon CreateRollingArtwork(string action) =>
        new((DataTemplate)root.Resources[$"Player{action}ArtworkTemplate"], action);

    private void WireVideoAccountActions()
    {
        likeArtwork = CreateRollingArtwork("Like");
        saveArtwork = CreateRollingArtwork("Save");
        C<Grid>("PlayerLikeArtwork").Children.Add(likeArtwork.View);
        C<Grid>("PlayerSaveArtwork").Children.Add(saveArtwork.View);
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
        RenderVideoSave();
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
            RenderVideoSave();
        }
    }

    private async Task UseVideoLikeAsync(bool userOperation)
    {
        if (videoAccountContext is not { } context || !OwnsVideoAccountContext(context)) return;
        if (context.Busy)
        {
            // A click can join the initial read, but unknown state must not send a write.
            if (userOperation && !context.UserOperation)
            {
                context.UserOperation = true;
                RenderVideoLike(null);
                UpdatePlayerControlsVisibility();
            }
            return;
        }
        var token = context.Lifetime.Token;
        var known = context.IsLiked;
        bool? desired = userOperation && known is { } value ? !value : null;
        context.Busy = true;
        context.UserOperation = userOperation;
        RenderVideoLike(null);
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
                    : null;
            }
        }
        catch (OperationCanceledException) when (token.IsCancellationRequested) { return; }
        catch (YouTubeException)
        {
            notice = desired is null ? "Couldn’t check Like status. Use Like to retry."
                : "YouTube did not confirm the Like change. Check its status before trying again.";
        }
        if (!OwnsVideoAccountContext(context)) return;
        userOperation = context.UserOperation;
        context.IsLiked = liked;
        context.Busy = false;
        if (userOperation) lastPlayerActivity = Environment.TickCount64;
        context.UserOperation = false;
        RenderVideoLike(userOperation ? notice : null);
        UpdatePlayerControlsVisibility();
    }

    private void RenderVideoLike(string? notice)
    {
        var button = C<Button>("PlayerLikeButton");
        var context = videoAccountContext;
        bool? value = context?.IsLiked;
        var label = value == true ? "Remove like" : value is null && context is not null
            ? context.Busy ? "Check Like status" : "Retry checking like status" : "Like video";
        AutomationProperties.SetName(button, label);
        AutomationProperties.SetItemStatus(button, context?.UserOperation == true ? "Working" : value is null ? "Unknown" : value.Value ? "Liked" : "Not liked");
        ToolTipService.SetToolTip(button, label);
        // The command guard suppresses duplicate clicks without ejecting keyboard focus.
        button.IsEnabled = context is not null;
        likeArtwork.SetState(value, context?.UserOperation == true, volumeMotionSettings.AnimationsEnabled);
        var status = C<TextBlock>("PlayerVideoAccountStatus");
        status.Text = notice ?? "";
        status.Visibility = ToVisibility(notice is not null);
        if (notice is not null && AutomationPeer.ListenerExists(AutomationEvents.LiveRegionChanged))
            FrameworkElementAutomationPeer.CreatePeerForElement(status)?.RaiseAutomationEvent(AutomationEvents.LiveRegionChanged);
    }

    private void RenderVideoSave()
    {
        var button = C<Button>("PlayerSaveButton");
        var context = videoAccountContext;
        bool working = savedListOpening is { Updating: true } opening && ReferenceEquals(opening.Context, context);
        bool? saved = context?.IsSaved;
        saveArtwork.SetState(saved, working, volumeMotionSettings.AnimationsEnabled);
        AutomationProperties.SetItemStatus(button, working ? "Updating playlists" : saved switch
        {
            true => "Saved to a playlist", false => "Not saved to a playlist", _ => "Membership unknown"
        });
    }
}
