using Microsoft.UI.Text;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using YourTube.Core;

namespace YourTube.App;

internal sealed partial class MainWindow
{
    private async Task ShowIdentityManagerAsync(SessionController current, SavedLogin login)
    {
        var accounts = current.Accounts;
        bool OwnsDialog() => !playerFlyoutsClosing && CanChangeAccount(current) && current.Phase == SessionPhase.SignedIn &&
            !login.RemovalPending && current.ActiveLoginId == login.Id && ContainsLogin(current, login) &&
            ReferenceEquals(current.Accounts, accounts);

        if (identityManagerDialog is not null || accountSignOutDialog is not null || !OwnsDialog() ||
            accounts.Count == 0 || root.XamlRoot is not { } xamlRoot) return;

        AccountSwitcherFlyout.Hide();
        var content = new StackPanel { Spacing = 8 };
        var muted = (Brush)root.Resources["Muted"];
        content.Children.Add(new TextBlock { Text = $"{login.Label} · Google login", TextWrapping = TextWrapping.Wrap, Foreground = muted });
        content.Children.Add(new TextBlock { Text = "Default is used when you switch to this Google login.", TextWrapping = TextWrapping.Wrap, Foreground = muted });
        var rows = new StackPanel { Spacing = 6, Margin = new Thickness(0, 0, 8, 0) };
        content.Children.Add(new ScrollViewer
        {
            Content = rows, MaxHeight = Math.Clamp(xamlRoot.Size.Height - 260, 100, 400), IsTabStop = false,
            HorizontalScrollMode = ScrollMode.Disabled, HorizontalScrollBarVisibility = ScrollBarVisibility.Disabled,
            VerticalScrollMode = ScrollMode.Enabled, VerticalScrollBarVisibility = ScrollBarVisibility.Auto
        });
        var status = new TextBlock { TextWrapping = TextWrapping.Wrap, Visibility = Visibility.Collapsed };
        AutomationProperties.SetLiveSetting(status, AutomationLiveSetting.Polite);
        content.Children.Add(status);
        var dialog = new ContentDialog
        {
            XamlRoot = xamlRoot, RequestedTheme = root.ActualTheme, Title = "Manage identities", Content = content,
            CloseButtonText = "Done", DefaultButton = ContentDialogButton.Close
        };

        void RenderRows(YouTubeAccount? edited = null)
        {
            CancelPickerAvatars(ref identityManagerAvatars);
            identityManagerAvatars = new CancellationTokenSource();
            var avatarToken = identityManagerAvatars.Token;
            rows.Children.Clear();
            var snapshot = current.Identities;
            Button? focus = null;
            AddGroup("Shown in account picker", snapshot.Shown, shown: true);
            if (snapshot.Hidden.Count > 0) AddGroup("Hidden from account picker", snapshot.Hidden, shown: false);
            if (focus is not null) focus.Focus(FocusState.Programmatic);
            else if (edited is not null) dialog.Focus(FocusState.Programmatic);

            void AddGroup(string title, IReadOnlyList<YouTubeAccount> identities, bool shown)
            {
                var heading = new TextBlock { Text = title, Foreground = muted, FontSize = 12, FontWeight = FontWeights.SemiBold,
                    Margin = new Thickness(0, 7, 0, 0) };
                AutomationProperties.SetHeadingLevel(heading, AutomationHeadingLevel.Level2);
                rows.Children.Add(heading);
                foreach (var account in identities)
                {
                    var details = ReferenceEquals(account, snapshot.Default) ? "Default" : shown ? "Shown in picker" : "Hidden from picker";
                    var name = new TextBlock { Text = account.Name, FontWeight = FontWeights.SemiBold, TextWrapping = TextWrapping.Wrap };
                    var secondary = new TextBlock { Text = string.IsNullOrWhiteSpace(account.Handle) ? details : $"{account.Handle} · {details}",
                        Foreground = muted, FontSize = 12, TextWrapping = TextWrapping.Wrap };
                    var copy = new StackPanel { Spacing = 3, VerticalAlignment = VerticalAlignment.Center };
                    copy.Children.Add(name);
                    copy.Children.Add(secondary);
                    var entry = new Grid { ColumnSpacing = 10 };
                    entry.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                    entry.ColumnDefinitions.Add(new ColumnDefinition { Width = new GridLength(1, GridUnitType.Star) });
                    entry.ColumnDefinitions.Add(new ColumnDefinition { Width = GridLength.Auto });
                    entry.Children.Add(BuildPickerAvatar(account.Name, account.AvatarUri, 26, avatarToken));
                    Grid.SetColumn(copy, 1);
                    entry.Children.Add(copy);
                    var actions = new StackPanel { Orientation = Orientation.Horizontal, Spacing = 6 };
                    if (snapshot.CanEdit(account, IdentityEdit.MakeDefault))
                        actions.Children.Add(Command("Make default", $"Make {account.Name} default", IdentityEdit.MakeDefault, account));
                    var visibilityEdit = shown ? IdentityEdit.Hide : IdentityEdit.Show;
                    if (snapshot.CanEdit(account, visibilityEdit))
                    {
                        var label = shown ? "Hide" : "Show";
                        var toggle = Command(label, $"{label} {account.Name}", visibilityEdit, account);
                        actions.Children.Add(toggle);
                        if (ReferenceEquals(edited, account)) focus = toggle;
                    }
                    else if (shown && snapshot.Shown.Count == 1)
                        copy.Children.Add(new TextBlock { Text = "Only visible identity", Foreground = muted, FontSize = 12, TextWrapping = TextWrapping.Wrap });
                    if (actions.Children.Count > 0)
                    {
                        Grid.SetColumn(actions, 2);
                        actions.VerticalAlignment = VerticalAlignment.Center;
                        entry.Children.Add(actions);
                    }
                    rows.Children.Add(new Border { Child = entry, Padding = new Thickness(10, 6, 10, 6), CornerRadius = new CornerRadius(6),
                        BorderThickness = new Thickness(1), BorderBrush = AccountBrush(0x465b48) });
                }
            }

            Button Command(string label, string accessible, IdentityEdit edit, YouTubeAccount account)
            {
                var button = new Button { Content = label };
                AutomationProperties.SetName(button, accessible);
                button.Click += async (_, _) =>
                {
                    if (!ReferenceEquals(identityManagerDialog, dialog) || !OwnsDialog() || !ReferenceEquals(current.Identities, snapshot)) return;
                    status.Visibility = Visibility.Collapsed;
                    var pending = current.EditIdentityAsync(login.Id, snapshot, account, edit);
                    // The preference commit is synchronous. Do not wait for the
                    // replacement feed before updating the modal or accepting input.
                    var applied = current.Identities;
                    if (OwnsDialog() && !ReferenceEquals(applied, snapshot)) RenderRows(account);
                    var failure = await pending;
                    if (failure is not null && ReferenceEquals(identityManagerDialog, dialog) && OwnsDialog() && ReferenceEquals(applied, current.Identities))
                    {
                        status.Text = failure;
                        status.Visibility = Visibility.Visible;
                    }
                };
                return button;
            }
        }

        identityManagerDialog = dialog;
        identityManagerOwner = OwnsDialog;
        try
        {
            RenderRows();
            await dialog.ShowAsync();
        }
        finally
        {
            CancelPickerAvatars(ref identityManagerAvatars);
            identityManagerDialog = null;
            identityManagerOwner = null;
            if (OwnsDialog()) _ = DispatcherQueue.TryEnqueue(() =>
            {
                if (!OwnsDialog() || identityManagerDialog is not null || accountSignOutDialog is not null ||
                    AccountLauncher.XamlRoot != xamlRoot) return;
                AccountLauncher.Focus(FocusState.Programmatic);
                identityManagerReturnLogin = login.Id;
                AccountSwitcherFlyout.ShowAt(AccountLauncher);
            });
        }
    }
}
