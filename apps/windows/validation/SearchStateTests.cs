using YourTube.App;
using YourTube.Core;

internal static class SearchStateTests
{
    public static async Task Run()
    {
        var entered = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        var reply = new TaskCompletionSource<IReadOnlyList<HistoryVideo>>(TaskCreationOptions.RunContinuationsAsynchronously);
        int publicRequests = 0;
        var owner = new object();
        var other = new object();
        var first = new HistoryVideo("abcdefghijk", "Northern Lights", "Field Notes", "1:00", 42);
        var second = new HistoryVideo("abcdefghij0", "Field recording", "Morning Show", "2:00", null);
        var third = new HistoryVideo("abcdefghij1", "Aurora", "Field Notes", "3:00", null);
        using var search = new ScopedSearch(async (_, _) => { publicRequests++; entered.TrySetResult(); return await reply.Task; });
        search.Bind(owner, BrowseView.History, [first, second]);
        await search.SubmitAsync(" FIELD lights ");
        Check(search.Videos.SequenceEqual([first]) && ReferenceEquals(search.Videos[0], first), "History only matches loaded titles/bylines, retaining progress and card ownership");
        using (var playback = new PlaybackController<SearchPlayback>((_, _) => Task.FromResult(new SearchPlayback())))
        {
            var append = new TaskCompletionSource<IReadOnlyList<HistoryVideo>>(TaskCreationOptions.RunContinuationsAsynchronously);
            async Task ReceiveAppendAsync()
            {
                search.Bind(owner, BrowseView.History, await append.Task);
                playback.SetContext(true, owner, BrowseView.History, search.Videos);
            }
            var appendTask = ReceiveAppendAsync();
            playback.SetContext(true, owner, BrowseView.History, search.Videos);
            await playback.SelectAsync(first);
            var active = playback.Active;
            Check(active is not null, "search result opens playback while the feed is appending");
            append.SetResult([first, second, third]);
            await appendTask;
            Check(ReferenceEquals(playback.Selected, first) && ReferenceEquals(playback.Active, active), "a late nonmatching page must not close Theater");
        }
        search.Bind(owner, BrowseView.Subscriptions, [second]);
        Check(!search.Active, "new route discards previous query");
        await search.SubmitAsync("Field");
        Check(search.Videos.SequenceEqual([second]) && publicRequests == 0, "subscription filtering never sends the query outside the app");
        search.Bind(owner, BrowseView.Subscriptions, [third]);
        Check(search.Videos.SequenceEqual([third]), "channel change projects the same query against the new feed only");
        search.Bind(owner, BrowseView.Home, [first]);
        var pending = search.SubmitAsync("Aurora");
        await entered.Task;
        Check(publicRequests == 1 && search.Busy, "Home explicitly uses public search");
        search.Bind(other, BrowseView.Home, []);
        reply.SetResult([third]);
        await pending;
        Check(!search.Active && !search.Busy && search.Videos.Count == 0, "late public results cannot cross an identity change");
        await search.SubmitAsync("Aurora");
        Check(search.Active && search.Videos.SequenceEqual([third]), "current public results are usable and not limited to Home feed");
        search.Clear();
        Check(!search.Active && search.Videos.Count == 0, "clear restores browse mode");
        await HistorySearchPaging();
        Console.WriteLine("PASS: scoped search matches membership, never sends private-feed queries, and rejects late results.");
    }

    private static async Task HistorySearchPaging()
    {
        var recent = new HistoryVideo("abcdefghijk", "Recent Taylor", "Channel", "1:00", 42);
        var older = recent with { VideoId = "abcdefghij0", Title = "Older Taylor" };
        var unrelated = recent with { VideoId = "abcdefghij2", Title = "Unrelated" };
        var api = new TestApi();
        var controller = new SessionController(api, new TestStore(), "fixture-device");
        var held = new TaskCompletionSource<HistoryPage>();
        var cursors = new List<string?>();
        CancellationToken request = default;
        api.ObserveHistoryToken = token => request = token;
        api.History = (account, cursor) =>
        {
            Check(ReferenceEquals(account, TestApi.A), "search pages under the selected identity");
            cursors.Add(cursor);
            return cursor switch
            {
                null => Task.FromResult(new HistoryPage([recent], "empty", null)),
                "empty" => Task.FromResult(new HistoryPage([], "older", null)),
                "older" => Task.FromResult(new HistoryPage([older, unrelated], "held", null)),
                _ => held.Task
            };
        };
        using var search = new ScopedSearch((_, _) => throw new InvalidOperationException("History query escaped local filtering"));
        string Status() => search.GetHistoryStatus(controller.Busy, controller.Continuation is not null, controller.AppendFailed, controller.Status);
        var searchStatusUpdates = new List<string>();
        void Bind()
        {
            search.Bind(controller.SelectedAccount, controller.View, controller.Videos);
            if (search.Active) searchStatusUpdates.Add(Status());
        }
        controller.Changed += Bind;
        await controller.SignInAsync();
        await controller.SelectAccountAsync(TestApi.A);
        await controller.NavigateAsync(BrowseView.History);
        await search.SubmitAsync("Taylor");
        const string starting = "Searching history… · 1 match · 1 video checked";
        Check(Status() == starting, "History search counts videos already checked and matches separately");
        Check(search.NeedHistoryPage(400, 200, 0, false), "a short initial search viewport requests an older page");
        await controller.LoadHistoryAsync(append: true, historySearch: search.HistoryPagingToken);
        Check(searchStatusUpdates.Count >= 2 && searchStatusUpdates.All(status => status == starting),
            "the same status survives both busy and idle renders around an empty continuation");
        Check(!controller.AppendFailed && search.NeedHistoryPage(400, 200, 0, false), "an empty page with a fresh cursor does not end an underfilled search");
        await controller.LoadHistoryAsync(append: true, historySearch: search.HistoryPagingToken);
        Check(Status() == "Searching history… · 2 matches · 3 videos checked", "the count includes nonmatching videos and changes only with results or coverage");
        Check(!search.NeedHistoryPage(400, 400, 0, false) && search.Videos.SequenceEqual([recent, older]), "an exactly full screen pauses and retains original results");
        Check(Status() == "2 matches · 3 videos checked · Scroll down at the bottom to search farther.", "the layout pause stops the searching label even without another app render");
        Check(search.GetHistoryStatus(false, false, false, "") == "2 matches · 3 videos checked · No more history returned by YouTube.", "end of provider pages is distinct from pausing");
        Check(!search.NeedHistoryPage(400, 400, 20, true) && !search.NeedHistoryPage(400, 400, 0, false), "scrolling short of the edge or layout at the edge does not page");
        Check(search.NeedHistoryPage(400, 400, 0, true) && search.NeedHistoryPage(400, 400, 0, false), "only edge input resumes, and filling the same row does not satisfy it");
        Check(!search.NeedHistoryPage(400, 600, 200, false), "another row satisfies resumed demand");
        Check(search.NeedHistoryPage(400, 600, 0, true), "a later bottom gesture requests again");
        Check(search.GetHistoryStatus(false, true, true, "Could not load the next page.").EndsWith("· Could not load the next page.", StringComparison.Ordinal), "a failed page does not hide its error behind pending demand");
        var pending = controller.LoadHistoryAsync(append: true, historySearch: search.HistoryPagingToken);
        Check(controller.Appending && controller.CanPlayFeed, "existing results are interactive during a held read");
        search.Clear();
        Check(request.IsCancellationRequested, "clearing the query cancels the actual browse request");
        held.SetResult(new([older with { VideoId = "abcdefghij1" }], null, null));
        await pending;
        Check(!controller.Busy && !controller.AppendFailed && controller.Continuation == "held" &&
            controller.Videos.SequenceEqual([recent, older, unrelated]) && cursors.SequenceEqual([null, "empty", "older", "held"]),
            "canceled provider reply cannot commit, consume its cursor or enqueue another read");
        await search.SubmitAsync("Taylor");
        var departed = search.HistoryPagingToken;
        await controller.NavigateAsync(BrowseView.Settings);
        Check(departed.IsCancellationRequested && !search.Active, "leaving History retires the query and its paging token");
        Console.WriteLine("PASS: History search fills one viewport, pauses, resumes at the edge, and rejects canceled replies.");
    }

    private sealed class SearchPlayback : IDisposable { public void Dispose() { } }

    private static void Check(bool condition, string message)
    {
        if (!condition) throw new InvalidOperationException(message);
    }
}
