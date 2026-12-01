using System.Collections.ObjectModel;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation;
using Microsoft.UI.Xaml.Controls;
using YourTube.Core;

namespace YourTube.App;

internal sealed partial class MainWindow
{
    private readonly ObservableCollection<SavedListSummary> savedListRows = new();
    private IReadOnlyList<SavedListSummary>? displayedSavedLists;

    private void WireSavedListsView()
    {
        var index = C<ListView>("SavedListsIndex");
        index.ItemsSource = savedListRows;
        index.ContainerContentChanging += (_, args) => RenderSavedListRow(args);
        index.ItemClick += async (_, args) =>
        {
            if (controller is not { SelectedAccount: { } account, SelectedSavedList: null } current ||
                !OwnsSavedListsRoute(current, account) || current is { Busy: true, Appending: false } ||
                args.ClickedItem is not SavedListSummary list || !current.SavedLists.Any(item => ReferenceEquals(item, list))) return;
            var opening = current.SelectSavedListAsync(list);
            DispatcherQueue.TryEnqueue(() =>
            {
                if (OwnsSavedListsRoute(current, account) && ReferenceEquals(current.SelectedSavedList, list))
                    C<Button>("SavedListsBackButton").Focus(FocusState.Programmatic);
            });
            await opening;
        };
        C<Button>("SavedListsBackButton").Click += async (_, _) =>
        {
            if (controller is not { SelectedAccount: { } account, SelectedSavedList: { } list } current ||
                !OwnsSavedListsRoute(current, account)) return;
            await current.SelectSavedListAsync(null);
            RestoreSavedListFocus(current, account, list.Id);
        };
        C<Button>("SavedListsPageButton").Click += async (_, _) =>
        {
            if (controller is { SelectedAccount: { } account, SelectedSavedList: null, Busy: false, Continuation: not null } current &&
                OwnsSavedListsRoute(current, account)) await current.LoadHistoryAsync(append: true);
        };
    }

    private bool OwnsSavedListsRoute(SessionController current, YouTubeAccount account) =>
        !closed && !playerFlyoutsClosing && !settingsVisible && !downloadsVisible && playback.Selected is null &&
        ReferenceEquals(controller, current) && current is { Phase: SessionPhase.SignedIn, View: BrowseView.SavedLists } &&
        ReferenceEquals(current.SelectedAccount, account);

    private void RenderSavedListsView(SessionController current, SavedListSummary? selected)
    {
        var onRoute = current is { Phase: SessionPhase.SignedIn, View: BrowseView.SavedLists };
        var index = onRoute && selected is null;
        var hasAccount = current.SelectedAccount is not null;
        C<ListView>("SavedListsIndex").Visibility = ToVisibility(index);
        C<Button>("SavedListsBackButton").Visibility = ToVisibility(onRoute && selected is not null && hasAccount);
        var paging = C<Button>("SavedListsPageButton");
        paging.Visibility = ToVisibility(index && hasAccount && current.Continuation is not null);
        paging.Content = current.AppendFailed ? "Retry loading more saved lists" : "Load more saved lists";

        var items = onRoute && hasAccount ? current.SavedLists : null;
        if (ReferenceEquals(displayedSavedLists, items)) return;
        displayedSavedLists = items;
        if (items is null || savedListRows.Count > items.Count ||
            savedListRows.Where((item, i) => !ReferenceEquals(item, items[i])).Any()) savedListRows.Clear();
        if (items is not null)
            for (var i = savedListRows.Count; i < items.Count; i++) savedListRows.Add(items[i]);
    }

    private static void RenderSavedListRow(ContainerContentChangingEventArgs args)
    {
        var container = args.ItemContainer;
        AutomationProperties.SetName(container, "");
        if (container.ContentTemplateRoot is not Grid host) return;
        host.Children.Clear();
        if (args.InRecycleQueue || args.Item is not SavedListSummary item) return;
        host.Children.Add(new TextBlock
        {
            Text = item.Title, TextWrapping = TextWrapping.Wrap, Margin = new Thickness(4, 8, 4, 8),
            FontSize = 14, VerticalAlignment = VerticalAlignment.Center
        });
        AutomationProperties.SetName(container, item.Title);
        args.Handled = true;
    }

    private void RestoreSavedListFocus(SessionController current, YouTubeAccount account, string listId)
    {
        var items = current.SavedLists;
        bool CanRestore() => OwnsSavedListsRoute(current, account) && current.SelectedSavedList is null &&
            ReferenceEquals(items, current.SavedLists);
        DispatcherQueue.TryEnqueue(() =>
        {
            if (!CanRestore()) return;
            var index = C<ListView>("SavedListsIndex");
            if (items.FirstOrDefault(list => list.Id == listId) is { } target)
            {
                index.ScrollIntoView(target);
                index.UpdateLayout();
                if (!CanRestore()) return;
                if (index.ContainerFromItem(target) is Control row && row.Focus(FocusState.Programmatic)) return;
            }
            if (!index.Focus(FocusState.Programmatic)) C<Button>("SavedListsButton").Focus(FocusState.Programmatic);
        });
    }
}
