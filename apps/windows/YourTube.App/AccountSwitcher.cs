using System.Globalization;
using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Controls.Primitives;
using Microsoft.UI.Xaml.Media;
using YourTube.Core;
using Ellipse = Microsoft.UI.Xaml.Shapes.Ellipse;

namespace YourTube.App;

internal sealed partial class MainWindow
{
    private Button AccountLauncher => C<Button>("AccountButton");
    private Flyout AccountSwitcherFlyout => (Flyout)AccountLauncher.Flyout;
    private Func<bool>? accountSwitcherSnapshot;
    private CancellationTokenSource? accountSwitcherAvatars;
    private CancellationTokenSource? identityManagerAvatars;
    private ContentDialog? accountSignOutDialog;
    private ContentDialog? identityManagerDialog;
    private Func<bool>? identityManagerOwner;
    private Button? identityManagerReturnButton;
    private string? identityManagerReturnLogin;

    private void WireAccountSwitcher()
    {
        var flyout = AccountSwitcherFlyout;
        flyout.Opening += (_, _) => PopulateAccountSwitcher();
        flyout.Opened += (_, _) =>
        {
            identityManagerReturnButton?.Focus(FocusState.Programmatic);
            identityManagerReturnButton = null;
            identityManagerReturnLogin = null;
        };
        flyout.Closed += (_, _) =>
        {
            CancelPickerAvatars(ref accountSwitcherAvatars);
            accountSwitcherSnapshot = null;
            identityManagerReturnButton = null;
            identityManagerReturnLogin = null;
            flyout.Content = null;
        };
    }

    private bool CanUseAccountSwitcher(SessionController current) => !closed && !drainingWindowWatch &&
        ReferenceEquals(current, controller) && playback.Selected is null &&
        current.Phase is SessionPhase.SignedIn or SessionPhase.SignedOut;

    private bool CanChangeAccount(SessionController current) => CanUseAccountSwitcher(current) && !settingsVisible && !downloadsVisible;

    private void RefreshAccountSwitcher(SessionController current)
    {
        if (identityManagerOwner?.Invoke() == false)
        {
            CancelPickerAvatars(ref identityManagerAvatars);
            identityManagerDialog?.Hide();
        }
        if (!CanUseAccountSwitcher(current) || accountSwitcherSnapshot?.Invoke() == false)
        {
            CancelPickerAvatars(ref accountSwitcherAvatars);
            AccountSwitcherFlyout.Hide();
        }
    }

    private void PopulateAccountSwitcher()
    {
        if (controller is not { } current || !CanUseAccountSwitcher(current) || identityManagerDialog is not null) return;
        var flyout = AccountSwitcherFlyout;
        var logins = current.SavedLogins.ToArray();
        var activeLoginId = current.ActiveLoginId;
        var identities = current.Identities;
        var selected = current.SelectedAccount;
        var phase = current.Phase;
        var canChange = CanChangeAccount(current);
        accountSwitcherSnapshot = () => current.Phase == phase && current.ActiveLoginId == activeLoginId &&
            ReferenceEquals(current.Identities, identities) && ReferenceEquals(current.SelectedAccount, selected) &&
            canChange == CanChangeAccount(current) && current.SavedLogins.SequenceEqual(logins);

        if (AccountLauncher.XamlRoot is not { } xamlRoot) return;
        CancelPickerAvatars(ref accountSwitcherAvatars);
        accountSwitcherAvatars = new CancellationTokenSource();
        var avatarToken = accountSwitcherAvatars.Token;
        var size = xamlRoot.Size;
        var card = new StackPanel { Width = Math.Clamp(size.Width - 38, 160, 342), Spacing = 4 };
        var heading = new TextBlock { Text = "Accounts", FontSize = 14, FontWeight = FontWeights.SemiBold, Margin = new Thickness(9, 4, 0, 3) };
        AutomationProperties.SetHeadingLevel(heading, AutomationHeadingLevel.Level1);
        card.Children.Add(heading);

        if (logins.Length > 0)
        {
            var rows = new StackPanel { Spacing = 3, Margin = new Thickness(0, 0, 3, 0) };
            card.Children.Add(new ScrollViewer
            {
                Content = rows, MaxHeight = Math.Clamp(size.Height - 144, 64, 380), IsTabStop = false,
                HorizontalScrollMode = ScrollMode.Disabled, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
                VerticalScrollMode = ScrollMode.Enabled, VerticalScrollBarVisibility = ScrollBarVisibility.Auto
            });

            foreach (var login in logins)
            {
                bool active = phase == SessionPhase.SignedIn && login.Id == activeLoginId;
                bool showIdentities = active && identities.Shown.Count > 1;
                rows.Children.Add(BuildSavedLoginRow(current, login, active, canChange, identities, avatarToken));
                if (showIdentities) rows.Children.Add(BuildIdentityGroup(current, login.Id, identities, selected, canChange, avatarToken));
            }
            if (phase == SessionPhase.SignedOut || logins.Length < SessionController.MaxSavedLogins)
                card.Children.Add(new Border { Height = 1, Background = AccountBrush(0x3c483e), Margin = new Thickness(0, 3, 0, 0) });
        }

        if (logins.Length < SessionController.MaxSavedLogins && (logins.Length > 0 || phase == SessionPhase.SignedIn))
        {
            var add = AccountAction("Add another account", "\uE710");
            add.IsEnabled = canChange;
            add.Click += async (_, _) =>
            {
                if (!CanChangeAccount(current) || identityManagerDialog is not null) return;
                flyout.Hide();
                await current.AddLoginAsync();
            };
            card.Children.Add(add);
        }
        flyout.Content = card;
    }

    private FrameworkElement BuildSavedLoginRow(SessionController current, SavedLogin login, bool active, bool canChange,
        IdentityPreferences identities, CancellationToken avatarToken)
    {
        string label = login.Label;
        string detail = login.RemovalPending ? "Sign-out pending" : "Google login";
        var line = new Grid();
        line.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        line.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        var row = AccountRow(label, detail, active ? "Active" : null, login.AvatarUri, 52, avatarToken);
        if (!active)
        {
            AutomationProperties.SetName(row, login.RemovalPending ? $"{label}, {detail}" : $"Switch to {label}, {detail}");
            row.IsEnabled = canChange && !login.RemovalPending;
        }
        row.Click += async (_, _) =>
        {
            if (login.RemovalPending || !CanChangeAccount(current) || identityManagerDialog is not null || !ContainsLogin(current, login)) return;
            AccountSwitcherFlyout.Hide();
            if (current.ActiveLoginId != login.Id) await current.SwitchLoginAsync(login.Id);
        };
        line.Children.Add(row);

        var signOut = new MenuFlyoutItem { Text = login.RemovalPending ? "Retry sign-out" : "Sign out" };
        AutomationProperties.SetName(signOut, login.RemovalPending ? $"Retry sign-out for {label}" : $"Sign out of {label}");
        var options = new MenuFlyout { Placement = FlyoutPlacementMode.BottomEdgeAlignedRight };
        if (active && identities.Shown.Count > 0)
        {
            var manage = new MenuFlyoutItem { Text = "Manage identities", IsEnabled = canChange };
            manage.Click += async (_, _) =>
            {
                if (!ReferenceEquals(current.Identities, identities)) return;
                options.Hide();
                await ShowIdentityManagerAsync(current, login);
            };
            options.Items.Add(manage);
        }
        options.Items.Add(signOut);
        var more = FlatAccountButton(AccountIcon("\uE712"));
        more.Width = 32;
        more.Height = 34;
        more.Margin = new Thickness(0, 0, 2, 0);
        more.Padding = new Thickness(0);
        more.HorizontalContentAlignment = HorizontalAlignment.Center;
        more.Flyout = options;
        AutomationProperties.SetName(more, $"More options for {label}");
        ToolTipService.SetToolTip(more, $"More options for {label}");
        if (login.Id == identityManagerReturnLogin) identityManagerReturnButton = more;
        signOut.Click += async (_, _) =>
        {
            options.Hide();
            await ConfirmSignOutLoginAsync(current, login, label);
        };
        Grid.SetColumn(more, 1);
        line.Children.Add(more);
        return new Border
        {
            Background = active ? AccountBrush(0x344337) : null, BorderBrush = active ? AccountBrush(0x465b48) : null,
            BorderThickness = new Thickness(1), CornerRadius = new CornerRadius(6), Child = line
        };
    }

    private StackPanel BuildIdentityGroup(SessionController current, string loginId, IdentityPreferences identities,
        YouTubeAccount? selected, bool canChange, CancellationToken avatarToken)
    {
        var group = new StackPanel { Margin = new Thickness(18, 2, 0, 5), Spacing = 2 };
        var heading = new TextBlock { Text = "YouTube identities", FontSize = 12, Foreground = (Brush)root.Resources["Muted"],
            Margin = new Thickness(8, 0, 0, 0) };
        AutomationProperties.SetHeadingLevel(heading, AutomationHeadingLevel.Level2);
        group.Children.Add(heading);
        foreach (var account in identities.Shown)
        {
            bool isSelected = ReferenceEquals(account, selected);
            bool isDefault = ReferenceEquals(account, identities.Default);
            var badge = isSelected ? (isDefault ? "Default · Selected" : "Selected") : isDefault ? "Default" : null;
            var row = AccountRow(account.Name, account.Handle, badge, account.AvatarUri, 40, avatarToken);
            row.IsEnabled = canChange;
            row.Click += async (_, _) =>
            {
                if (!CanChangeAccount(current) || identityManagerDialog is not null || current.Phase != SessionPhase.SignedIn || current.ActiveLoginId != loginId ||
                    !ReferenceEquals(current.Identities, identities) || !IdentityPreferences.Contains(current.Identities.Shown, account)) return;
                AccountSwitcherFlyout.Hide();
                if (!ReferenceEquals(current.SelectedAccount, account)) await current.SelectAccountAsync(account);
            };
            group.Children.Add(row);
        }
        return group;
    }

    private static bool ContainsLogin(SessionController current, SavedLogin login) =>
        current.SavedLogins.Contains(login);

    private async Task ConfirmSignOutLoginAsync(SessionController current, SavedLogin login, string label)
    {
        if (accountSignOutDialog is not null || identityManagerDialog is not null || !CanUseAccountSwitcher(current) || !ContainsLogin(current, login)) return;
        var phase = current.Phase;
        var activeLoginId = current.ActiveLoginId;
        string localScope = "This signs out this Google login and its linked YouTube identities from YourTube on this device.";
        string next = login.Id != activeLoginId ? " Other saved logins are not signed out." :
            current.SavedLogins.Any(candidate => candidate.Id != login.Id && !candidate.RemovalPending)
                ? " YourTube will try the most recently used remaining login first."
                : " No other saved login is available to switch to. You'll return to the sign-in screen.";
        AccountSwitcherFlyout.Hide();
        var dialog = new ContentDialog
        {
            XamlRoot = root.XamlRoot,
            RequestedTheme = root.ActualTheme,
            Title = $"Sign out of {label}?",
            Content = new TextBlock { Text = localScope + next, TextWrapping = TextWrapping.Wrap },
            PrimaryButtonText = login.RemovalPending ? "Retry sign-out" : "Sign out",
            CloseButtonText = "Cancel",
            DefaultButton = ContentDialogButton.Close
        };
        accountSignOutDialog = dialog;
        bool signedOut = false;
        try
        {
            if (await dialog.ShowAsync() == ContentDialogResult.Primary && CanUseAccountSwitcher(current) &&
                current.Phase == phase && current.ActiveLoginId == activeLoginId && ContainsLogin(current, login))
            {
                var failure = await current.SignOutLoginAsync(login.Id);
                if (failure is not null && CanUseAccountSwitcher(current))
                {
                    var notice = new ContentDialog
                    {
                        XamlRoot = root.XamlRoot,
                        RequestedTheme = root.ActualTheme,
                        Title = $"Sign-out needs attention: {label}",
                        Content = new TextBlock { Text = failure, TextWrapping = TextWrapping.Wrap },
                        CloseButtonText = "OK",
                        DefaultButton = ContentDialogButton.Close
                    };
                    accountSignOutDialog = notice;
                    await notice.ShowAsync();
                }
                signedOut = current.SavedLogins.All(candidate => candidate.Id != login.Id);
                if (signedOut && phase == SessionPhase.SignedIn && CanUseAccountSwitcher(current) &&
                    current.Phase == SessionPhase.SignedOut && (settingsVisible || downloadsVisible))
                {
                    settingsVisible = downloadsVisible = settingsReturnToDownloads = false;
                    Render();
                }
            }
        }
        finally
        {
            accountSignOutDialog = null;
            if (CanUseAccountSwitcher(current))
            {
                var signIn = C<Button>("SignInButton");
                if (signedOut && phase == SessionPhase.SignedIn && current.Phase == SessionPhase.SignedOut &&
                    !settingsVisible && !downloadsVisible && signIn.IsEnabled)
                    signIn.Focus(FocusState.Programmatic);
                else AccountLauncher.Focus(FocusState.Programmatic);
            }
        }
    }

    private FrameworkElement BuildPickerAvatar(string label, Uri? photoUri, double size, CancellationToken token)
    {
        var avatar = new Grid { Width = size, Height = size, VerticalAlignment = VerticalAlignment.Center, IsHitTestVisible = false };
        AutomationProperties.SetAccessibilityView(avatar, AccessibilityView.Raw);
        var initial = string.IsNullOrWhiteSpace(label) ? "?" : StringInfo.GetNextTextElement(label.Trim()).ToUpperInvariant();
        avatar.Children.Add(new Ellipse { Fill = (Brush)root.Resources["AccentFillColorDefaultBrush"] });
        var fallback = new TextBlock { Text = initial, FontSize = 12, FontWeight = FontWeights.Bold, Foreground = AccountBrush(0x202923),
            HorizontalAlignment = HorizontalAlignment.Center, VerticalAlignment = VerticalAlignment.Center };
        AutomationProperties.SetAccessibilityView(fallback, AccessibilityView.Raw);
        avatar.Children.Add(fallback);
        if (photoUri is not null)
        {
            var photo = new Ellipse();
            avatar.Children.Add(photo);
            _ = LoadPickerAvatarAsync(photo, fallback, photoUri, (int)(size * 4), token);
        }
        return avatar;
    }

    private async Task LoadPickerAvatarAsync(Ellipse photo, TextBlock fallback, Uri uri, int width, CancellationToken token)
    {
        try
        {
            var bytes = await libraryThumbnails.LoadAvatarAsync(uri, token);
            if (closed || token.IsCancellationRequested || bytes is null) return;
            var bitmap = await DecodeImageAsync(bytes, width);
            if (closed || token.IsCancellationRequested) return;
            photo.Fill = new ImageBrush { ImageSource = bitmap, Stretch = Stretch.UniformToFill };
            fallback.Visibility = Visibility.Collapsed;
        }
        catch (OperationCanceledException) { }
        catch (System.Runtime.InteropServices.COMException) { } // Keep the initial if decoding fails.
    }

    private static void CancelPickerAvatars(ref CancellationTokenSource? owner)
    {
        var previous = owner;
        owner = null;
        if (previous is null) return;
        previous.Cancel();
        previous.Dispose();
    }

    private Button AccountRow(string label, string? detail, string? badge, Uri? photoUri, double minHeight, CancellationToken avatarToken)
    {
        var visuals = new Grid { ColumnSpacing = 8 };
        visuals.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        visuals.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
        visuals.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
        double avatarSize = minHeight >= 52 ? 34 : 26;
        visuals.Children.Add(BuildPickerAvatar(label, photoUri, avatarSize, avatarToken));
        var names = new StackPanel { VerticalAlignment = VerticalAlignment.Center, Spacing = 1 };
        names.Children.Add(new TextBlock { Text = label, FontSize = 13, FontWeight = FontWeights.SemiBold, TextTrimming = TextTrimming.CharacterEllipsis });
        if (!string.IsNullOrWhiteSpace(detail))
            names.Children.Add(new TextBlock { Text = detail, FontSize = 11, Foreground = (Brush)root.Resources["Muted"], TextTrimming = TextTrimming.CharacterEllipsis });
        Grid.SetColumn(names, 1);
        visuals.Children.Add(names);
        if (badge is not null)
        {
            var mark = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 4 };
            mark.Children.Add(AccountIcon("\uE73E", 10));
            mark.Children.Add(new TextBlock { Text = badge, FontSize = 11, FontWeight = FontWeights.SemiBold });
            var chip = new Border { Child = mark, VerticalAlignment = VerticalAlignment.Center, Padding = new Thickness(5, 2, 5, 2),
                CornerRadius = new CornerRadius(4), BorderThickness = new Thickness(1), BorderBrush = AccountBrush(0x506650), Background = AccountBrush(0x26362a) };
            AutomationProperties.SetAccessibilityView(chip, AccessibilityView.Raw);
            Grid.SetColumn(chip, 2);
            visuals.Children.Add(chip);
        }
        var row = FlatAccountButton(visuals);
        row.MinHeight = minHeight;
        string name = string.IsNullOrWhiteSpace(detail) ? label : $"{label}, {detail}";
        AutomationProperties.SetName(row, badge is null ? name : $"{name}, {badge}");
        return row;
    }

    private Button AccountAction(string label, string glyph)
    {
        var icon = AccountIcon(glyph);
        icon.Foreground = (Brush)root.Resources["AccentFillColorDefaultBrush"];
        var content = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 8 };
        content.Children.Add(icon);
        content.Children.Add(new TextBlock { Text = label, TextWrapping = TextWrapping.Wrap });
        var button = FlatAccountButton(content);
        button.MinHeight = 36;
        AutomationProperties.SetName(button, label);
        return button;
    }

    private static Button FlatAccountButton(object content) => new()
    {
        Content = content, HorizontalAlignment = HorizontalAlignment.Stretch, HorizontalContentAlignment = HorizontalAlignment.Stretch,
        VerticalAlignment = VerticalAlignment.Center, Background = new SolidColorBrush(Microsoft.UI.Colors.Transparent),
        BorderThickness = new Thickness(0), Padding = new Thickness(8, 4, 8, 4), CornerRadius = new CornerRadius(6)
    };

    private static FontIcon AccountIcon(string glyph, double size = 14)
    {
        var icon = new FontIcon { Glyph = glyph, FontSize = size };
        AutomationProperties.SetAccessibilityView(icon, AccessibilityView.Raw);
        return icon;
    }

    private static SolidColorBrush AccountBrush(int rgb) => new(Windows.UI.Color.FromArgb(255, (byte)(rgb >> 16), (byte)(rgb >> 8), (byte)rgb));
}
