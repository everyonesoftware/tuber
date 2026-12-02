using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Input;
using Windows.System;
using YourTube.Core;

namespace YourTube.App;

internal sealed partial class MainWindow
{
    private sealed class SavedListOpening(VideoAccountContext context)
    {
        public VideoAccountContext Context { get; } = context;
        public CancellationTokenSource Lifetime { get; } = new();
        public bool Busy { get; set; }
        public bool Loaded { get; set; }
        public bool RestoreLauncherFocus { get; set; }
        public bool Updating { get; set; }
        public RollingAccountIcon? PendingRow { get; set; }
    }

    private SavedListOpening? savedListOpening;
    private bool playerSaveOpen;
    private Flyout PlayerSaveFlyout => (Flyout)C<Button>("PlayerSaveButton").Flyout;
    private const string UnconfirmedCreate = "YouTube may have created the playlist with this video, and its visibility may differ from what you chose. Check the playlist and its visibility before creating another.";

    private bool OwnsSavedListOpening(SavedListOpening opening) => playerSaveOpen &&
        ReferenceEquals(savedListOpening, opening) && OwnsVideoAccountContext(opening.Context);

    private void RetireSavedListOpening()
    {
        if (savedListOpening is not { } previous) return;
        savedListOpening = null;
        StopSavedListUpdate(previous);
        previous.Lifetime.Cancel();
        previous.Lifetime.Dispose();
    }

    private void StopSavedListUpdate(SavedListOpening opening)
    {
        if (!opening.Updating) return;
        // A dismissed edit may already have reached YouTube. Reopen the picker for a fresh read.
        opening.Context.IsSaved = null;
        SetSavedListUpdate(opening, false);
    }

    private void SetSavedListUpdate(SavedListOpening opening, bool updating, RollingAccountIcon? rowIcon = null)
    {
        if (!updating) opening.PendingRow?.SetState(null, working: false, animate: false);
        opening.Updating = updating;
        opening.PendingRow = rowIcon;
        rowIcon?.SetState(null, working: updating, animate: volumeMotionSettings.AnimationsEnabled);
        if (!closed) RenderVideoSave();
    }

    private void HideSavedListFlyout()
    {
        RetireSavedListOpening();
        if (playerSaveOpen) PlayerSaveFlyout.Hide();
    }

    private void WireSavedLists()
    {
        var button = C<Button>("PlayerSaveButton");
        var flyout = PlayerSaveFlyout;
        var panel = (ScrollViewer)((DataTemplate)root.Resources["PlayerSavedListsTemplate"]).LoadContent();
        var picker = (StackPanel)panel.FindName("SavedListPicker");
        var editor = (StackPanel)panel.FindName("SavedListEditor");
        var rows = (StackPanel)panel.FindName("SavedListRows");
        var status = (TextBlock)panel.FindName("SavedListStatus");
        var editorStatus = (TextBlock)panel.FindName("SavedListEditorStatus");
        var close = (Button)panel.FindName("SavedListClose");
        var retry = (Button)panel.FindName("SavedListRetry");
        var add = (Button)panel.FindName("SavedListNew");
        var title = (TextBox)panel.FindName("SavedListTitle");
        var visibility = (ComboBox)panel.FindName("SavedListVisibility");
        var cancel = (Button)panel.FindName("SavedListCancel");
        var create = (Button)panel.FindName("SavedListCreate");
        flyout.Content = panel;

        bool editing = false;
        VideoAccountContext? closedFocusContext = null;
        var stage = C<Grid>("PlayerStage");
        void SizePanel()
        {
            var viewport = root.XamlRoot?.Size;
            panel.Width = Math.Clamp((viewport?.Width ?? stage.ActualWidth) - 44, 156, 386);
            double above = button.XamlRoot is not null
                ? button.TransformToVisual(root).TransformPoint(new Windows.Foundation.Point(0, 0)).Y
                : stage.ActualHeight;
            panel.MaxHeight = Math.Clamp(above - 24, 64, 428);
        }
        root.SizeChanged += (_, _) => { if (playerSaveOpen) SizePanel(); };
        stage.SizeChanged += (_, _) => { if (playerSaveOpen) SizePanel(); };

        flyout.Opening += (_, _) =>
        {
            RetireSavedListOpening();
            playerSaveOpen = true;
            closedFocusContext = null;
            SizePanel();
            ShowEditor(false);
            rows.Children.Clear();
            if (videoAccountContext is { } context && OwnsVideoAccountContext(context))
            {
                var opening = savedListOpening = new(context);
                _ = ReloadAsync(opening, context.SavedListCreateUnconfirmed ? UnconfirmedCreate : null);
            }
            UpdatePlayerControlsVisibility();
        };
        flyout.Opened += (_, _) =>
        {
            // Establish focus even if the provider is still loading.
            if (savedListOpening is { } opening && OwnsSavedListOpening(opening)) close.Focus(FocusState.Programmatic);
            else flyout.Hide();
        };
        flyout.Closing += (_, _) =>
        {
            closedFocusContext = savedListOpening is { RestoreLauncherFocus: true } opening && OwnsSavedListOpening(opening)
                ? opening.Context : null;
            RetireSavedListOpening();
            visibility.IsDropDownOpen = false;
        };
        flyout.Closed += (_, _) =>
        {
            bool focusButton = closedFocusContext is { } context && OwnsVideoAccountContext(context);
            closedFocusContext = null;
            playerSaveOpen = false;
            ShowEditor(false);
            rows.Children.Clear();
            SetStatus(status, null);
            if (focusButton) button.Focus(FocusState.Keyboard);
            if (!closed && !playerFlyoutsClosing) lastPlayerActivity = Environment.TickCount64;
            UpdatePlayerControlsVisibility();
        };

        void Dismiss()
        {
            if (savedListOpening is { } opening) opening.RestoreLauncherFocus = true;
            flyout.Hide();
        }
        close.Click += (_, _) => Dismiss();
        panel.KeyDown += (_, args) =>
        {
            if (args.Key != VirtualKey.Escape || args.Handled || visibility.IsDropDownOpen) return;
            args.Handled = true;
            if (editing && savedListOpening is { Busy: false } opening && OwnsSavedListOpening(opening))
                ReturnToPicker(opening);
            else Dismiss();
        };
        retry.Click += async (_, _) =>
        {
            if (savedListOpening is not { } opening || !OwnsSavedListOpening(opening) || editing || opening.Busy) return;
            await ReloadAsync(opening, opening.Context.SavedListCreateUnconfirmed ? UnconfirmedCreate : null);
        };
        add.Click += (_, _) =>
        {
            if (savedListOpening is not { Loaded: true, Busy: false } opening || !OwnsSavedListOpening(opening) || editing) return;
            ShowEditor(true);
            SetStatus(editorStatus, opening.Context.SavedListCreateUnconfirmed ? UnconfirmedCreate : null);
            UpdateCommands(opening);
            title.Focus(FocusState.Programmatic);
        };
        cancel.Click += (_, _) =>
        {
            if (savedListOpening is { Busy: false } opening && OwnsSavedListOpening(opening) && editing)
                ReturnToPicker(opening);
        };
        title.TextChanged += (_, _) => { if (savedListOpening is { } opening) UpdateCommands(opening); };
        visibility.SelectionChanged += (_, _) => { if (savedListOpening is { } opening) UpdateCommands(opening); };
        create.Click += async (_, _) =>
        {
            if (savedListOpening is { } opening && OwnsSavedListOpening(opening)) await CreateAsync(opening);
        };

        void ShowEditor(bool show)
        {
            editing = show;
            visibility.IsDropDownOpen = false;
            title.Text = string.Empty;
            visibility.SelectedIndex = 0;
            SetStatus(editorStatus, null);
            picker.Visibility = ToVisibility(!show);
            editor.Visibility = ToVisibility(show);
            panel.ChangeView(null, 0, null, disableAnimation: true);
        }

        void ReturnToPicker(SavedListOpening opening)
        {
            ShowEditor(false);
            UpdateCommands(opening);
            FocusPickerAction();
        }

        void FocusPickerAction() => (add.IsEnabled ? add : retry.Visibility == Visibility.Visible ? retry : close).Focus(FocusState.Programmatic);

        void UpdateCommands(SavedListOpening opening)
        {
            add.IsEnabled = opening.Loaded && !opening.Busy;
            title.IsEnabled = visibility.IsEnabled = cancel.IsEnabled = !opening.Busy;
            create.IsEnabled = editing && opening.Loaded && !opening.Busy &&
                !string.IsNullOrWhiteSpace(title.Text) && SelectedSavedListVisibility(visibility.SelectedIndex).HasValue;
        }

        async Task ReloadAsync(SavedListOpening opening, string? warning = null)
        {
            if (!OwnsSavedListOpening(opening) || opening.Busy) return;
            var token = opening.Lifetime.Token;
            var context = opening.Context;
            opening.Busy = true;
            UpdateCommands(opening);
            SetStatus(status, WithNotice(warning, "Loading playlists…"));
            try
            {
                var result = await context.Controller.GetSavedListsAsync(context.Video.VideoId, token);
                if (!OwnsSavedListOpening(opening)) return;
                if (result is null) { Dismiss(); return; }
                ShowLists(opening, result, warning);
            }
            catch (OperationCanceledException) when (token.IsCancellationRequested) { }
            catch (YouTubeException)
            {
                if (!OwnsSavedListOpening(opening)) return;
                bool restoreRowFocus = FocusedSavedListId() is not null;
                opening.Busy = opening.Loaded = false;
                context.IsSaved = null;
                SetSavedListUpdate(opening, false);
                UpdateCommands(opening);
                rows.Children.Clear();
                retry.Visibility = Visibility.Visible;
                SetStatus(status, WithNotice(warning, "Could not load playlists."));
                if (restoreRowFocus) retry.Focus(FocusState.Programmatic);
            }
        }

        async Task ToggleMembershipAsync(SavedListOpening opening, SavedList list, Button row, RollingAccountIcon rowIcon)
        {
            if (!OwnsSavedListOpening(opening) || editing || opening.Busy || !opening.Loaded || !rows.Children.Contains(row)) return;
            var context = opening.Context;
            var warning = context.SavedListCreateUnconfirmed ? UnconfirmedCreate : null;
            if (list.ContainsVideo is not { } contains)
            {
                await ReloadAsync(opening, warning);
                return;
            }
            var token = opening.Lifetime.Token;
            opening.Busy = true;
            UpdateCommands(opening);
            SetStatus(status, warning);
            AutomationProperties.SetItemStatus(row, "Updating playlist");
            SetSavedListUpdate(opening, true, rowIcon);
            try
            {
                var result = await context.Controller.SetSavedListMembershipAsync(context.Video.VideoId, list.Id, !contains, token);
                if (!OwnsSavedListOpening(opening)) return;
                if (result is null) { Dismiss(); return; }
                var confirmed = result.Any(item => item.Id == list.Id && item.ContainsVideo == !contains);
                ShowLists(opening, result, WithNotice(warning, confirmed ? null : "YouTube did not confirm the change. Check the current membership before trying again."));
            }
            catch (OperationCanceledException) when (token.IsCancellationRequested) { }
            catch (YouTubeException)
            {
                if (!OwnsSavedListOpening(opening)) return;
                opening.Busy = false;
                await ReloadAsync(opening, WithNotice(warning, "Could not confirm the change. Check the current membership before trying again."));
            }
        }

        async Task CreateAsync(SavedListOpening opening)
        {
            var name = title.Text.Trim();
            if (!editing || !opening.Loaded || opening.Busy || name.Length == 0 ||
                SelectedSavedListVisibility(visibility.SelectedIndex) is not { } privacy) return;
            var context = opening.Context;
            var token = opening.Lifetime.Token;
            bool priorWarning = context.SavedListCreateUnconfirmed;
            opening.Busy = true;
            UpdateCommands(opening);
            SetStatus(editorStatus, "Creating playlist…");
            SetSavedListUpdate(opening, true);
            context.SavedListCreateUnconfirmed = true;
            try
            {
                var result = await context.Controller.CreateSavedListAsync(context.Video.VideoId, name, privacy, token);
                if (!OwnsSavedListOpening(opening)) return;
                if (result is null) { Dismiss(); return; }
                context.SavedListCreateUnconfirmed = false;
                ShowEditor(false);
                ShowLists(opening, result, "Playlist created and video saved.");
                FocusPickerAction();
            }
            catch (OperationCanceledException) when (token.IsCancellationRequested) { }
            catch (YouTubeException error) when (error.Code == "invalid_argument")
            {
                if (!OwnsSavedListOpening(opening)) return;
                context.SavedListCreateUnconfirmed = priorWarning;
                opening.Busy = false;
                SetSavedListUpdate(opening, false);
                UpdateCommands(opening);
                SetStatus(editorStatus, WithNotice(priorWarning ? UnconfirmedCreate : null,
                    "YouTube could not use that title. Choose another title."));
                title.Focus(FocusState.Programmatic);
            }
            catch (YouTubeException)
            {
                if (!OwnsSavedListOpening(opening)) return;
                ShowEditor(false);
                opening.Busy = false;
                close.Focus(FocusState.Programmatic);
                // Could not confirm the write; refresh the picker without automatically repeating it.
                await ReloadAsync(opening, UnconfirmedCreate);
            }
        }

        void ShowLists(SavedListOpening opening, IReadOnlyList<SavedList> lists, string? notice)
        {
            opening.Context.UpdateSaveMembership(lists);
            SetSavedListUpdate(opening, false);
            var focusListId = FocusedSavedListId();
            bool restoreRetryFocus = retry.FocusState != FocusState.Unfocused;
            opening.Loaded = true;
            opening.Busy = false;
            rows.Children.Clear();
            Button? focusRow = null;
            foreach (var list in lists)
            {
                var row = MakeSavedListRow(list, out var rowIcon);
                row.Click += async (_, _) => await ToggleMembershipAsync(opening, list, row, rowIcon);
                rows.Children.Add(row);
                if (list.Id == focusListId) focusRow = row;
            }
            retry.Visibility = Visibility.Collapsed;
            UpdateCommands(opening);
            SetStatus(status, WithNotice(notice, lists.Count == 0 ? "No editable playlists yet." : null));
            if (focusRow is not null) focusRow.Focus(FocusState.Programmatic);
            else if (restoreRetryFocus || focusListId is not null) FocusPickerAction();
        }

        string? FocusedSavedListId() => panel.XamlRoot is { } xr &&
            FocusManager.GetFocusedElement(xr) is Button focused && rows.Children.Contains(focused) ? focused.Tag as string : null;

        static string? WithNotice(string? first, string? second) => first is null ? second : second is null ? first : $"{first} {second}";
        static void SetStatus(TextBlock target, string? text)
        {
            target.Text = text ?? string.Empty;
            target.Visibility = ToVisibility(text is not null);
            if (text is not null && AutomationPeer.ListenerExists(AutomationEvents.LiveRegionChanged))
                FrameworkElementAutomationPeer.CreatePeerForElement(target)?.RaiseAutomationEvent(AutomationEvents.LiveRegionChanged);
        }
    }

    private static SavedListVisibility? SelectedSavedListVisibility(int index) => index switch
    {
        0 => SavedListVisibility.Private,
        1 => SavedListVisibility.Unlisted,
        2 => SavedListVisibility.Public,
        _ => null
    };

    private Button MakeSavedListRow(SavedList list, out RollingAccountIcon rowIcon)
    {
        var grid = new Grid { ColumnSpacing = 8 };
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        grid.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var fallback = new FontIcon { Glyph = "\uE8FD", FontSize = 20, Width = 30, VerticalAlignment = VerticalAlignment.Center };
        AutomationProperties.SetAccessibilityView(fallback, AccessibilityView.Raw);
        grid.Children.Add(fallback);
        var labels = new StackPanel { VerticalAlignment = VerticalAlignment.Center };
        labels.Children.Add(new TextBlock { Text = list.Title, TextWrapping = TextWrapping.Wrap });
        var membership = list.ContainsVideo switch { true => "Saved", false => "Not saved", _ => "Membership unknown" };
        var details = list.Visibility is { } privacy ? $"{privacy} · {membership}" : membership;
        labels.Children.Add(new TextBlock { Text = details, FontSize = 12, TextWrapping = TextWrapping.Wrap });
        Grid.SetColumn(labels, 1);
        grid.Children.Add(labels);
        var mark = new StackPanel { Orientation = Orientation.Horizontal, VerticalAlignment = VerticalAlignment.Center, Spacing = 2 };
        rowIcon = CreateRollingArtwork("Save");
        rowIcon.View.Width = rowIcon.View.Height = 16;
        rowIcon.SetState(list.ContainsVideo, working: false, animate: false);
        mark.Children.Add(rowIcon.View);
        if (list.ContainsVideo is null)
            mark.Children.Add(new FontIcon { Glyph = "\uE897", FontSize = 11 });
        AutomationProperties.SetAccessibilityView(mark, AccessibilityView.Raw);
        Grid.SetColumn(mark, 2);
        grid.Children.Add(mark);
        var row = new Button { Content = grid, Tag = list.Id, Padding = new Thickness(6), HorizontalAlignment = HorizontalAlignment.Stretch,
            HorizontalContentAlignment = HorizontalAlignment.Stretch };
        AutomationProperties.SetName(row, $"{list.Title}, {details}");
        AutomationProperties.SetItemStatus(row, membership);
        AutomationProperties.SetHelpText(row, list.ContainsVideo switch
        {
            true => "Remove this video from the playlist", false => "Save this video to the playlist", _ => "Check whether this video is saved to the playlist"
        });
        return row;
    }
}
