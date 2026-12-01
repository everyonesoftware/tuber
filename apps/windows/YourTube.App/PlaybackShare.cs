using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Windows.ApplicationModel.DataTransfer;
using Windows.System;
using YourTube.Core;

namespace YourTube.App;

internal sealed partial class MainWindow
{
    private bool playerShareOpen;
    private Flyout PlayerShareFlyout => (Flyout)C<Button>("PlayerShareButton").Flyout;

    private void WireVideoShare()
    {
        var button = C<Button>("PlayerShareButton");
        var flyout = PlayerShareFlyout;
        var panel = (ScrollViewer)((DataTemplate)root.Resources["PlayerShareTemplate"]).LoadContent();
        var url = (TextBox)panel.FindName("ShareUrl");
        var copy = (Button)panel.FindName("ShareCopy");
        var includePosition = (CheckBox)panel.FindName("ShareIncludePosition");
        var shortLink = (CheckBox)panel.FindName("ShareShortLink");
        var clock = (TextBlock)panel.FindName("SharePosition");
        var feedback = (TextBlock)panel.FindName("ShareFeedback");
        flyout.Content = panel;
        NativePlaybackSession? owner = null;
        HistoryVideo? video = null;
        TimeSpan? snapshot = null;
        bool restoreFocus = false;

        bool IsCurrent() => playerShareOpen && owner is not null && video is not null &&
            ReferenceEquals(owner, InteractivePlayer) && ReferenceEquals(video, playback.Selected);

        void RefreshLink()
        {
            string? link = IsCurrent() ? VideoShareLink.Build(video!.VideoId, shortLink.IsChecked == true,
                includePosition.IsChecked == true ? snapshot : null) : null;
            url.Text = link ?? string.Empty;
            copy.IsEnabled = link is not null;
            feedback.Text = link is null ? "Link unavailable." : string.Empty;
        }

        void SizePanel()
        {
            var stage = C<Grid>("PlayerStage");
            panel.Width = Math.Clamp(stage.ActualWidth - 40, 100, 444);
            panel.MaxHeight = Math.Max(80, (root.XamlRoot?.Size.Height ?? stage.ActualHeight) - 80);
        }

        C<Grid>("PlayerStage").SizeChanged += (_, _) => { if (playerShareOpen) SizePanel(); };
        flyout.Opening += (_, _) =>
        {
            playerShareOpen = true;
            restoreFocus = false;
            owner = InteractivePlayer;
            video = playback.Selected;
            snapshot = null;
            if (owner is { } active && !watchProgress.IsSeeking)
                NativePlaybackSource.Attempt(() =>
                {
                    var position = active.Player.PlaybackSession.Position;
                    if (position >= TimeSpan.Zero) snapshot = position;
                });
            if (snapshot is null) includePosition.IsChecked = false;
            includePosition.IsEnabled = snapshot.HasValue;
            clock.Text = snapshot is { } time ? FormatTime(time.TotalSeconds) : "Unavailable";
            AutomationProperties.SetName(includePosition, $"Include playback position, {clock.Text}");
            SizePanel();
            RefreshLink();
            UpdatePlayerControlsVisibility();
        };
        flyout.Opened += (_, _) => { if (IsCurrent()) url.Focus(FocusState.Programmatic); else flyout.Hide(); };
        flyout.Closed += (_, _) =>
        {
            bool focusButton = restoreFocus && IsCurrent();
            playerShareOpen = false;
            owner = null;
            video = null;
            snapshot = null;
            url.Text = clock.Text = feedback.Text = string.Empty;
            copy.IsEnabled = false;
            if (focusButton) button.Focus(FocusState.Keyboard);
            if (!closed && !playerFlyoutsClosing) lastPlayerActivity = Environment.TickCount64;
            UpdatePlayerControlsVisibility();
        };
        void Dismiss() { restoreFocus = true; flyout.Hide(); }
        ((Button)panel.FindName("ShareClose")).Click += (_, _) => Dismiss();
        panel.KeyDown += (_, args) =>
        {
            if (args.Key != VirtualKey.Escape) return;
            args.Handled = true;
            Dismiss();
        };
        includePosition.Checked += (_, _) => RefreshLink();
        includePosition.Unchecked += (_, _) => RefreshLink();
        shortLink.Checked += (_, _) => RefreshLink();
        shortLink.Unchecked += (_, _) => RefreshLink();
        copy.Click += (_, _) =>
        {
            if (!IsCurrent() || url.Text.Length == 0) return;
            bool copied;
            try
            {
                var package = new DataPackage();
                package.SetText(url.Text);
                copied = Clipboard.SetContentWithOptions(package, new ClipboardContentOptions { IsAllowedInHistory = false, IsRoamable = false });
            }
            catch (Exception) { copied = false; }
            if (!copied) { url.Focus(FocusState.Programmatic); url.SelectAll(); }
            feedback.Text = copied ? "Link copied" : "Couldn’t copy automatically. Copy the selected link.";
            if (AutomationPeer.ListenerExists(AutomationEvents.LiveRegionChanged))
                FrameworkElementAutomationPeer.CreatePeerForElement(feedback)?.RaiseAutomationEvent(AutomationEvents.LiveRegionChanged);
        };
    }
}
