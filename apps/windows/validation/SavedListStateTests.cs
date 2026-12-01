using YourTube.App;
using YourTube.Core;
using static StateTests;

internal static class SavedListStateTests
{
    private const string VideoId = "abcdefghijk";
    private const string First = "PLabcdefghijklmnopqrstuvwxzy1234";
    private const string Created = "PLabcdefghijklmnopqrstuvwxzy4321";

    public static async Task Run()
    {
        var changes = new List<string>();
        var first = new SavedList(First, "Fixture", SavedListVisibility.Private, false);
        IReadOnlyList<SavedList> rows = [first, new("WL", "Watch Later", SavedListVisibility.Private, true)];
        bool publish = true;
        SavedListVisibility? createdVisibility = SavedListVisibility.Private;
        bool loseWrite = false;
        void Own(YouTubeAccount account, string videoId) => Verify(ReferenceEquals(account, TestApi.B) && videoId == VideoId,
            "Saved Lists always request the selected identity and exact video");
        var api = new TestApi
        {
            SavedLists = (account, videoId, _) => { Own(account, videoId); changes.Add("read"); return Task.FromResult(rows); },
            WriteSavedList = (account, videoId, listId, enabled, _) =>
            {
                Own(account, videoId);
                Verify(listId == First, "write is scoped to the explicitly chosen list");
                changes.Add("write");
                if (publish) rows = [first with { ContainsVideo = enabled }, rows[1]];
                return loseWrite ? Task.FromException(new YouTubeException("network_error", "YouTube did not respond.")) : Task.CompletedTask;
            },
            CreateSavedList = (account, videoId, title, visibility, _) =>
            {
                Own(account, videoId);
                Verify(title == "New fixture" && visibility == SavedListVisibility.Private, "create passes the exact title, visibility and current video");
                changes.Add("create");
                if (loseWrite) return Task.FromException<string>(new YouTubeException("network_error", "YouTube did not respond."));
                if (publish) rows = [.. rows.Where(row => row.Id != Created), new(Created, title, createdVisibility, true)];
                return Task.FromResult(Created);
            }
        };
        var controller = new SessionController(api, new TestStore { Value = "fixture-refresh" }, "fixture-device");
        Verify(await controller.GetSavedListsAsync(VideoId) is null && changes.Count == 0, "signed-out picker does not make requests");
        await controller.InitializeAsync();
        await controller.SelectAccountAsync(TestApi.B);
        Verify(await controller.GetSavedListsAsync(VideoId) == rows && changes.SequenceEqual(["read"]), "opening Saved Lists sends only a read");
        changes.Clear();
        Verify(await controller.SetSavedListMembershipAsync(VideoId, First, true) == rows && rows[0].ContainsVideo == true &&
            changes.SequenceEqual(["read", "write", "read"]), "membership checks, dispatches once and confirms the exact list by readback");
        changes.Clear();
        Verify(await controller.SetSavedListMembershipAsync(VideoId, First, true) == rows && changes.SequenceEqual(["read"]), "an already matching list does not dispatch");
        changes.Clear();
        await Fails(controller.SetSavedListMembershipAsync(VideoId, Created, true), "saved_list_unavailable");
        Verify(changes.SequenceEqual(["read"]), "list missing from current picker cannot be edited");
        rows = [first with { ContainsVideo = null }, rows[1]];
        changes.Clear();
        await Fails(controller.SetSavedListMembershipAsync(VideoId, First, true), "saved_list_unavailable");
        Verify(changes.SequenceEqual(["read"]), "unknown membership does not make a write");
        rows = [first with { ContainsVideo = true }, rows[1]];
        changes.Clear();
        publish = false;
        await Fails(controller.SetSavedListMembershipAsync(VideoId, First, false), "saved_list_unconfirmed");
        Verify(changes.SequenceEqual(["read", "write", "read"]), "an acknowledgement is not membership proof");
        changes.Clear();
        publish = loseWrite = true;
        Verify(await controller.SetSavedListMembershipAsync(VideoId, First, false) == rows && rows[0].ContainsVideo == false &&
            changes.SequenceEqual(["read", "write", "read"]), "uncertain edit reconciles without replay");
        changes.Clear();
        await Fails(controller.CreateSavedListAsync(VideoId, "New fixture", SavedListVisibility.Private), "saved_list_create_unconfirmed");
        Verify(changes.SequenceEqual(["create"]), "an uncertain create is never replayed or confirmed using a title match");
        changes.Clear();
        loseWrite = publish = false;
        await Fails(controller.CreateSavedListAsync(VideoId, "New fixture", SavedListVisibility.Private), "saved_list_create_unconfirmed");
        Verify(changes.SequenceEqual(["create", "read"]), "a create ID alone does not prove the video is saved");
        changes.Clear();
        publish = true;
        foreach (var unexpectedVisibility in new SavedListVisibility?[] { SavedListVisibility.Public, null })
        {
            createdVisibility = unexpectedVisibility;
            await Fails(controller.CreateSavedListAsync(VideoId, "New fixture", SavedListVisibility.Private), "saved_list_create_unconfirmed");
            Verify(changes.SequenceEqual(["create", "read"]), "wrong or unknown visibility is never confirmed or retried");
            changes.Clear();
        }
        createdVisibility = SavedListVisibility.Private;
        Verify(await controller.CreateSavedListAsync(VideoId, "New fixture", SavedListVisibility.Private) == rows && rows[^1].Id == Created &&
            changes.SequenceEqual(["create", "read"]), "confirmed create uses the fresh provider ID and matching membership");
        changes.Clear();
        var preflight = new TaskCompletionSource<IReadOnlyList<SavedList>>(TaskCreationOptions.RunContinuationsAsynchronously);
        api.SavedLists = (_, _, _) => preflight.Task;
        var obsolete = controller.SetSavedListMembershipAsync(VideoId, First, true);
        await controller.SelectAccountAsync(TestApi.A);
        preflight.SetResult(rows);
        Verify(await obsolete is null && changes.Count == 0, "a retired identity cannot dispatch the admitted list edit");
        Console.WriteLine("PASS: Save to lists is selected-identity scoped, confirms exact IDs, and never repeats writes.");
    }

    private static async Task Fails(Task<IReadOnlyList<SavedList>?> operation, string code)
    {
        try { await operation; }
        catch (YouTubeException error) when (error.Code == code) { return; }
        throw new InvalidOperationException($"Expected safe saved-list error: {code}");
    }
}
