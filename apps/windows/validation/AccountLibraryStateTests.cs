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
        HistoryPage? refreshedLikes = null;
        const string likesDiagnostic = "YouTube returned an unsupported response. Likes diagnostic: LK-C/F:o/T:o/S:o/W:o/Q:o";
        bool failRefresh = false;
        var api = new TestApi
        {
            LikedVideos = (account, cursor, _) =>
            {
                Verify(ReferenceEquals(account, TestApi.B), "Likes uses the selected brand");
                calls.Add("likes:" + cursor);
                if (cursor is not null && failAppend) throw new YouTubeException("request_failed", "Fixture failure.");
                if (cursor is null && failRefresh) throw new YouTubeException("invalid_response", likesDiagnostic);
                if (cursor is null && refreshedLikes is not null) return Task.FromResult(refreshedLikes);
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
        failRefresh = true;
        await view.LoadHistoryAsync(append: false);
        Verify(view.Status == likesDiagnostic && view.Videos.SequenceEqual([a]) && view.Continuation == "liked-2", "unsupported Likes refresh shows a safe code and retains the prior cards and cursor");
        failRefresh = false;
        await view.LoadHistoryAsync(append: true);
        Verify(view.AppendFailed && view.Videos.SequenceEqual([a]) && view.Continuation == "liked-2", "failed liked-video append preserves prior cards and cursor for retry");
        failAppend = false;
        await view.LoadHistoryAsync(append: true);
        Verify(!view.AppendFailed && view.Videos.SequenceEqual([a, b]) && view.Continuation is null, "Likes appends unique cards and retires cyclic cursor");

        await view.LoadHistoryAsync(append: false);
        Verify(view.Continuation == "liked-2", "successful nonempty Likes refresh restores a pageable snapshot");
        refreshedLikes = new([], null, "No liked videos were returned.");
        await view.LoadHistoryAsync(append: false);
        Verify(view.Status == refreshedLikes.Message && view.Videos.Count == 0 && view.Continuation is null, "confirmed empty Likes refresh clears the old cards and cursor");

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
