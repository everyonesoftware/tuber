using YourTube.App;
using YourTube.Core;
using static StateTests;

internal static class AccountLibraryStateTests
{
    public static async Task Run()
    {
        var first = new SavedListSummary("WL", "Watch Later");
        var second = new SavedListSummary("PLabcdefghijklmnopqrstuvwxzy1234", "Example");
        var a = new HistoryVideo("abcdefghijk", "A", "Channel", "1:00", null);
        var b = new HistoryVideo("bcdefghijkl", "B", "Channel", "2:00", null);
        var calls = new List<string>();
        var hold = new TaskCompletionSource<HistoryPage>(TaskCreationOptions.RunContinuationsAsynchronously);
        bool held = false, failAppend = true;
        var api = new TestApi
        {
            LikedVideos = (account, cursor, _) =>
            {
                Verify(ReferenceEquals(account, TestApi.B), "Likes uses the selected brand");
                calls.Add("likes:" + cursor);
                if (cursor is not null && failAppend) throw new YouTubeException("request_failed", "Fixture failure.");
                return Task.FromResult(cursor is null ? new HistoryPage([a], "liked-2", null) : new HistoryPage([a, b], "liked-2", null));
            },
            SavedListIndex = (account, cursor, _) =>
            {
                calls.Add($"lists:{account.Name}:{cursor}");
                if (ReferenceEquals(account, TestApi.A)) return Task.FromResult(new SavedListsPage([], null, null));
                return Task.FromResult(cursor is null ? new SavedListsPage([first], "lists-2", null) : new SavedListsPage([first, second], null, null));
            },
            SavedListVideos = (account, list, cursor, _) =>
            {
                Verify(ReferenceEquals(account, TestApi.B), "selected list videos use the selected brand");
                calls.Add($"videos:{list.Id}:{cursor}");
                return held ? hold.Task : Task.FromResult(new HistoryPage([b], null, null));
            }
        };
        var view = new SessionController(api, new TestStore { Value = "fixture-refresh" }, "fixture-device");
        await view.InitializeAsync();
        await view.SelectAccountAsync(TestApi.B);
        await view.NavigateAsync(BrowseView.Likes);
        Verify(view.CanPlayFeed && view.Videos.SequenceEqual([a]) && view.Continuation == "liked-2" && calls.SequenceEqual(["likes:"]), "Likes loads real fixtures into the shared playable grid");
        await view.LoadHistoryAsync(append: true);
        Verify(view.AppendFailed && view.Videos.SequenceEqual([a]) && view.Continuation == "liked-2", "failed liked-video append preserves prior cards and cursor for retry");
        failAppend = false;
        await view.LoadHistoryAsync(append: true);
        Verify(!view.AppendFailed && view.Videos.SequenceEqual([a, b]) && view.Continuation is null, "Likes appends unique cards and retires cyclic cursor");

        await view.NavigateAsync(BrowseView.SavedLists);
        Verify(view.SavedLists.SequenceEqual([first]) && view.Videos.Count == 0 && !view.CanPlayFeed, "Saved Lists opens a non-playable index without fetching videos");
        await view.LoadHistoryAsync(append: true);
        Verify(view.SavedLists.SequenceEqual([first, second]) && view.Continuation is null, "index paging retains rows and rejects duplicate IDs");
        await view.SelectSavedListAsync(first with { });
        Verify(view.SelectedSavedList is null && !calls.Any(call => call.StartsWith("videos:")), "detached rows cannot dispatch lookup even with a matching ID");
        await view.SelectSavedListAsync(second);
        Verify(ReferenceEquals(view.SelectedSavedList, second) && view.CanPlayFeed && view.Videos.SequenceEqual([b]) && calls[^1] == $"videos:{second.Id}:", "selecting a row opens that list's playable videos");
        await view.SelectSavedListAsync(null);
        Verify(view.SelectedSavedList is null && view.SavedLists.SequenceEqual([first, second]) && view.Videos.Count == 0, "back returns to the prior index snapshot without losing appended rows");
        held = true;
        var stale = view.SelectSavedListAsync(first);
        await view.SelectAccountAsync(TestApi.A);
        hold.SetResult(new([a], null, null));
        await stale;
        Verify(view.SelectedSavedList is null && view.SavedLists.Count == 0 && view.Videos.Count == 0 && !view.CanPlayFeed, "identity change clears old list rows and suppresses stale list contents");
        Console.WriteLine("PASS: Likes and Saved Lists browse, page, and retire state under the selected identity.");
    }
}
