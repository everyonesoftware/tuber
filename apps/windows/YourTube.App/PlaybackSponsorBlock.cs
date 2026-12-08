using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Data;
using Windows.Media.Playback;
using YourTube.Playback;

namespace YourTube.App;

internal sealed partial class MainWindow
{
    private readonly SponsorBlockClient sponsorBlock = new();
    private readonly SponsorBlockVisit sponsorVisit = new();
    private SponsorBlockPreference sponsorPreference = new();
    private double sponsorDuration;
    private long sponsorSeekQuietUntil;
    private (NativePlaybackSession Owner, SponsorSegment? Ask, bool Undo)? sponsorPrompt;

    private void WireSponsorBlock()
    {
        var path = SponsorBlockPreference.SettingsPath;
        sponsorPreference = SponsorBlockPreference.Load(path);
        var master = C<ToggleSwitch>("SponsorBlockEnabled");
        var status = C<TextBlock>("SponsorBlockSettingsStatus");
        var modes = C<StackPanel>("SponsorBlockModes");
        var choices = new Dictionary<string, ComboBox>(StringComparer.Ordinal);
        bool rendering = false;
        foreach (var (id, label) in SponsorBlockClient.Categories)
        {
            var choice = new ComboBox { Header = label, MinWidth = 180 };
            foreach (var text in new[] { "Off", "Ask to skip", "Auto-skip" }) choice.Items.Add(text);
            choices.Add(id, choice);
            modes.Children.Add(choice);
            choice.SelectionChanged += (_, _) =>
            {
                if (!rendering && !closed && master.IsOn && choice.SelectedIndex is >= 0 and <= 2)
                    Save(sponsorPreference.WithMode(id, (SponsorMode)choice.SelectedIndex));
            };
        }
        master.Toggled += (_, _) => { if (!rendering && !closed) Save(sponsorPreference with { Enabled = master.IsOn }); };
        C<Button>("SponsorBlockAction").Click += (_, _) => ApplySponsorPrompt(undo: false);
        C<Button>("SponsorBlockUndo").Click += (_, _) => ApplySponsorPrompt(undo: true);
        RenderSettings();

        void RenderSettings()
        {
            rendering = true;
            try
            {
                master.IsOn = sponsorPreference.Enabled;
                foreach (var (id, choice) in choices)
                {
                    choice.SelectedIndex = (int)sponsorPreference.Mode(id);
                    choice.IsEnabled = sponsorPreference.Enabled;
                }
            }
            finally { rendering = false; }
        }

        void Save(SponsorBlockPreference choice)
        {
            if (choice == sponsorPreference) return;
            bool saved = choice.TrySave(path);
            if (saved)
            {
                sponsorPreference = choice;
                BindSponsorBlock(null);
            }
            status.Text = saved ? "" : "Couldn't save SponsorBlock settings. Your previous settings are still in use.";
            status.Visibility = ToVisibility(!saved);
            RenderSettings();
        }
    }

    private void BindSponsorBlock(PlaybackMedia? catalog)
    {
        if (!sponsorVisit.Bind(!playerFlyoutsClosing && sponsorPreference.Enabled ? catalog : null)) return;
        sponsorDuration = 0;
        sponsorSeekQuietUntil = 0;
        ShowSponsorPrompt(null);
        UpdateSponsorMarks();
    }

    private bool CanUseSponsorBlock(NativePlaybackSession active) => sponsorPreference.Enabled && !downloadsVisible &&
        channelDetailsName is null && !playback.Busy && ReferenceEquals(active, InteractivePlayer);

    private void UpdateSponsorPlayback(NativePlaybackSession active, MediaPlaybackSession view)
    {
        if (!CanUseSponsorBlock(active) || !view.CanSeek || seekPointer is not null)
        {
            ShowSponsorPrompt(null);
            return;
        }
        double duration = view.NaturalDuration.TotalSeconds;
        if (!double.IsFinite(duration) || duration <= 0)
        {
            ShowSponsorPrompt(null);
            return;
        }
        if (!sponsorVisit.LookupStarted && sponsorPreference.LookupCategories() is { Length: > 0 } categories)
            _ = LoadSponsorSegmentsAsync(active.Catalog, duration, categories);
        if (sponsorDuration != duration)
        {
            sponsorDuration = duration;
            UpdateSponsorMarks();
        }
        long now = Environment.TickCount64;
        bool undo = sponsorVisit.CanUndo(now);
        if (now < sponsorSeekQuietUntil && watchProgress.IsSeeking)
        {
            ShowSponsorPrompt(undo ? (active, null, true) : null);
            return;
        }
        double position = view.Position.TotalSeconds;
        var segment = sponsorVisit.Find(sponsorPreference, position, duration,
            canAutoSkip: view.PlaybackState == MediaPlaybackState.Playing);
        if (segment is not null && sponsorPreference.Mode(segment.Category) == SponsorMode.Auto)
        {
            SkipSponsorSegment(active, view, segment, now);
            return;
        }
        var ask = segment is not null && sponsorPreference.Mode(segment.Category) == SponsorMode.Ask ? segment : null;
        ShowSponsorPrompt(ask is not null || undo ? (active, ask, undo) : null);
    }

    private async Task LoadSponsorSegmentsAsync(PlaybackMedia catalog, double duration, string[] categories)
    {
        if (await sponsorVisit.LoadAsync(catalog, token => sponsorBlock.FetchAsync(catalog.VideoId, duration, categories, token)) && !closed)
            UpdateSponsorMarks();
    }

    private void ShowSponsorPrompt((NativePlaybackSession Owner, SponsorSegment? Ask, bool Undo)? prompt)
    {
        if (sponsorPrompt == prompt) return;
        sponsorPrompt = prompt;
        C<Border>("SponsorBlockNotice").Visibility = ToVisibility(prompt is not null);
        if (prompt is not { } current) return;
        var action = C<Button>("SponsorBlockAction");
        action.Visibility = ToVisibility(current.Ask is not null);
        C<Button>("SponsorBlockUndo").Visibility = ToVisibility(current.Undo);
        string text = "SponsorBlock skipped a segment.";
        if (current.Ask is { } segment)
        {
            var label = SponsorBlockClient.Categories.First(c => c.Id == segment.Category).Label;
            text = $"SponsorBlock · {label}";
            AutomationProperties.SetName(action, $"Skip segment: {label}");
        }
        var notice = C<TextBlock>("SponsorBlockNoticeText");
        if (notice.Text != text) notice.Text = text;
    }

    private void ApplySponsorPrompt(bool undo)
    {
        if (sponsorPrompt is not { } prompt || seekPointer is not null || !CanUseSponsorBlock(prompt.Owner)) return;
        var active = prompt.Owner;
        NativePlaybackSource.Attempt(() =>
        {
            var view = active.Player.PlaybackSession;
            if (!view.CanSeek || view.NaturalDuration <= TimeSpan.Zero) return;
            long now = Environment.TickCount64;
            if (undo)
            {
                if (prompt.Undo && sponsorVisit.Undo(now) is { } target && target < view.NaturalDuration.TotalSeconds)
                    SetUserPlaybackPosition(active, view, TimeSpan.FromSeconds(target));
                ShowSponsorPrompt(null);
            }
            else if (prompt.Ask is { } segment && sponsorPreference.Mode(segment.Category) == SponsorMode.Ask)
                SkipSponsorSegment(active, view, segment, now);
        });
    }

    private void SkipSponsorSegment(NativePlaybackSession active, MediaPlaybackSession view, SponsorSegment segment, long now)
    {
        if (sponsorVisit.TrySkip(segment, view.Position.TotalSeconds, view.NaturalDuration.TotalSeconds, now) is not { } end) return;
        bool issued = NativePlaybackSource.Attempt(() => SetUserPlaybackPosition(active, view, TimeSpan.FromSeconds(end)));
        if (!issued) sponsorVisit.ClearUndo();
        ShowSponsorPrompt(issued ? (active, null, true) : null);
    }

    private void UpdateSponsorMarks()
    {
        var canvas = C<Canvas>("SponsorBlockMarks");
        canvas.Children.Clear();
        double width = C<Border>("PlayerSeekHitArea").ActualWidth;
        if (width > 0 && sponsorDuration > 0)
        {
            var slider = C<Slider>("PlayerSeek");
            foreach (var segment in sponsorVisit.Segments)
            {
                if (segment.End > sponsorDuration) continue;
                var mark = new Border { Width = width * (segment.End - segment.Start) / sponsorDuration, Height = canvas.Height };
                mark.SetBinding(Border.BackgroundProperty, new Binding { Source = slider, Path = new PropertyPath(nameof(slider.Foreground)) });
                Canvas.SetLeft(mark, width * segment.Start / sponsorDuration);
                canvas.Children.Add(mark);
            }
        }
        canvas.Visibility = ToVisibility(canvas.Children.Count > 0);
    }
}
