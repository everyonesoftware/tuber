using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using YourTube.Playback;

namespace YourTube.App;

internal sealed partial class MainWindow
{
    private const string CaptionLoadingText = "Loading captions…";
    private const string CaptionErrorText = "Could not load captions. Try the track again.";
    private PlaybackMedia? captionCatalog;
    private CaptionTrack? captionTrack;
    private CaptionTimeline? captionTimeline;
    private CancellationTokenSource? captionRequest;
    private long captionErrorUntil;
    private bool captionsClosing;

    private bool OwnsCaptionCatalog(PlaybackMedia catalog) => !closed && !captionsClosing && !settingsVisible && !downloadsVisible &&
        ReferenceEquals(captionCatalog, catalog) &&
        playback.Active is { IsOpened: true, HasFailed: false } active && ReferenceEquals(active.Catalog, catalog);

    private void RefreshCaptionCatalog(PlaybackMedia? catalog)
    {
        if (captionsClosing) catalog = null;
        // Quality swaps keep the original catalog; a new video or retry does not.
        if (ReferenceEquals(captionCatalog, catalog)) return;
        captionCatalog = catalog;
        ResetCaptionSelection();
    }

    private void RetireCaptionsForClose()
    {
        captionsClosing = true;
        RefreshCaptionCatalog(null);
    }

    private void ResetCaptionSelection()
    {
        var previous = captionRequest;
        captionRequest = null;
        previous?.Cancel();
        captionTrack = null;
        captionTimeline = null;
        captionErrorUntil = 0;
        UpdateCaptionButton();
        ShowCaptionText(null);
    }

    private void UpdateCaptionButton()
    {
        if (closed) return;
        C<Border>("PlayerCaptionsIndicator").Visibility = ToVisibility(captionTimeline is not null);
        AutomationProperties.SetItemStatus(C<Button>("PlayerCaptionsButton"), captionTrack is null ? "Off" :
            captionRequest is not null ? "Loading" : captionTimeline is null ? "Could not load" : "On");
    }

    private void PopulateCaptionFlyout(MenuFlyout flyout, NativePlaybackSession active)
    {
        var catalog = active.Catalog;
        if (!OwnsCaptionCatalog(catalog)) return;
        var tracks = playbackResolver.GetCaptionTracks(catalog);
        if (tracks.Count == 0)
        {
            flyout.Items.Add(new MenuFlyoutItem { Text = "Captions unavailable", IsEnabled = false });
            return;
        }
        if (captionTrack is not null && captionRequest is null && captionTimeline is null)
            flyout.Items.Add(new MenuFlyoutItem { Text = CaptionErrorText, IsEnabled = false });
        AddChoice("Off", null);
        foreach (var track in tracks) AddChoice(CaptionLabel(track), track);

        void AddChoice(string label, CaptionTrack? track)
        {
            // The list is rebuilt on each opening; only this exact session can accept a choice.
            var item = new ToggleMenuFlyoutItem { Text = label, IsChecked = track is null
                ? captionTrack is null : ReferenceEquals(track, captionTrack) };
            item.Click += async (_, _) =>
            {
                if (!ReferenceEquals(InteractivePlayer, active) || !OwnsCaptionCatalog(catalog)) return;
                if (track is null) ResetCaptionSelection();
                else if (!ReferenceEquals(captionTrack, track) || (captionRequest is null && captionTimeline is null))
                    await LoadCaptionsAsync(catalog, track);
            };
            flyout.Items.Add(item);
        }
    }

    private static string CaptionLabel(CaptionTrack track)
    {
        const string autoSuffix = " (auto-generated)";
        var name = string.IsNullOrWhiteSpace(track.Name) ? track.LanguageCode : track.Name;
        return track.IsAutomatic && !name.EndsWith(autoSuffix, StringComparison.OrdinalIgnoreCase) ? name + autoSuffix : name;
    }

    private async Task LoadCaptionsAsync(PlaybackMedia catalog, CaptionTrack track)
    {
        ResetCaptionSelection();
        captionTrack = track;
        using var request = new CancellationTokenSource();
        captionRequest = request;
        UpdateCaptionButton();
        ShowCaptionText(CaptionLoadingText);

        CaptionTimeline? timeline = null;
        try { timeline = await playbackResolver.GetCaptionCuesAsync(catalog, track, request.Token); }
        catch (Exception error) when (error is PlaybackException or OperationCanceledException) { }

        // Off, a different track or navigation can supersede a request even if its transport returns successfully.
        if (!ReferenceEquals(captionRequest, request)) return;
        captionRequest = null;
        if (!OwnsCaptionCatalog(catalog)) return;
        captionTimeline = timeline;
        UpdateCaptionButton();
        if (captionTimeline is null)
        {
            captionErrorUntil = Environment.TickCount64 + 4_000;
            ShowCaptionText(CaptionErrorText);
        }
        else UpdatePlayerOverlay();
    }

    private void UpdateCaptionText(TimeSpan position)
    {
        if (captionTrack is null) return;
        var text = captionRequest is not null ? CaptionLoadingText :
            Environment.TickCount64 < captionErrorUntil ? CaptionErrorText :
            playback.QualityBusy ? null : captionTimeline?.TextAt(position);
        ShowCaptionText(text);
    }

    private void ShowCaptionText(string? text)
    {
        if (closed) return;
        var label = C<TextBlock>("PlayerCaptionText");
        if (label.Text == (text ?? "")) return;
        label.Text = text ?? "";
        C<Border>("PlayerCaptionOverlay").Visibility = ToVisibility(!string.IsNullOrEmpty(text));
    }

    private void UpdateCaptionPlacement()
    {
        // Reserve space for transport even during its fade so text never crosses or jumps over the controls.
        var caption = C<Border>("PlayerCaptionOverlay");
        var margin = new Thickness(16, 0, 16, C<StackPanel>("PlayerTransport").ActualHeight + 8);
        if (caption.Margin != margin) caption.Margin = margin;
    }
}
