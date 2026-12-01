using System.Text.Json;
using YourTube.Core;
using Xunit;

namespace YourTube.Core.Tests;

public sealed class SavedListTests
{
    private const string VideoId = "abcdefghijk";
    private const string Custom = "PL0123456789abcdefghijklmnopqrstuv";
    private const string Other = "PL0123456789ABCDEFGHIJKLMNOPQRSTUV";
    private const string Favorite = "FL0123456789abcdefghijkl";
    private static readonly YouTubeSession Session = new("fixture-access", "fixture-refresh", DateTimeOffset.MaxValue);
    private static readonly YouTubeAccount Brand = new("Brand", null, "fixture-brand");
    private static readonly YouTubeAccount Owner = new("Owner", null, null);

    private static string Picker(params string[] rows) =>
        "{\"contents\":[{\"addToPlaylistRenderer\":{\"playlists\":[" + string.Join(',', rows) + "]}}]," +
        "\"decoy\":{\"playlistAddToOptionRenderer\":{\"playlistId\":\"WL\",\"containsSelectedVideos\":\"ALL\"}}}";

    private static string Row(string id, string fields = "", string title = "List") => $$$"""
        {"playlistAddToOptionRenderer":{"playlistId":"{{{id}}}","title":{"simpleText":"{{{title}}}"}{{{fields}}}}}
        """;

    [Fact]
    public async Task PickerPreservesOrderedRowsAndExplicitStateWithoutInferringPrivacy()
    {
        // Reduced and sanitized from the pinned get_add_to_playlist.json renderer.
        using var transport = new ClientTests.Transport(Picker(
            Row("WL", ",\"containsSelectedVideos\":\"NONE\"", "Watch later"),
            Row(Custom, """
                ,"privacy":"UNLISTED","containsSelectedVideos":"ALL","addToPlaylistServiceEndpoint":{"playlistEditEndpoint":{"playlistId":"PL0123456789abcdefghijklmnopqrstuv","actions":[{"action":"ACTION_ADD_VIDEO","addedVideoId":"abcdefghijk"}]}},"thumbnailRenderer":{"playlistVideoThumbnailRenderer":{"thumbnail":{"thumbnails":[{"url":"//i.ytimg.com/vi/abcdefghijk/mqdefault.jpg"},{"url":"https://i.ytimg.com.evil.example/vi/abcdefghijk/hqdefault.jpg"}]}}}
                """),
            Row(Other, ",\"privacy\":\"SOME_VARIANT\",\"containsSelectedVideos\":\"SOME\"", "Private by name only"),
            Row(Favorite, ",\"privacy\":\"PUBLIC\"", "Favorites")));
        using var http = new HttpClient(transport);
        var rows = await new YouTubeClient(http).GetSavedListsAsync(Session, Brand, VideoId);
        Assert.Equal(new SavedList("WL", "Watch later", SavedListVisibility.Private, false), rows[0]);
        Assert.Equal(new SavedList(Custom, "List", SavedListVisibility.Unlisted, true)
            { ThumbnailUri = new("https://i.ytimg.com/vi/abcdefghijk/mqdefault.jpg") }, rows[1]);
        Assert.Equal(new SavedList(Other, "Private by name only", null, null), rows[2]);
        Assert.Equal(new SavedList(Favorite, "Favorites", SavedListVisibility.Public, null), rows[3]);
        Assert.Equal(4, rows.Count);
        using var body = Request(transport, "playlist/get_add_to_playlist", Brand, "TVHTML5");
        Assert.Equal(VideoId, Assert.Single(body.RootElement.GetProperty("videoIds").EnumerateArray()).GetString());
        Assert.False(body.RootElement.TryGetProperty("playlistId", out _));
    }

    [Fact]
    public async Task PickerExcludesAmbiguousAndWrongTargetIdsWithoutHidingHealthySibling()
    {
        using var transport = new ClientTests.Transport(Picker(
            Row(Custom, ",\"containsSelectedVideos\":\"ALL\""),
            Row(Custom, ",\"containsSelectedVideos\":\"NONE\""),
            Row(Other, $",\"playlistId\":\"{Favorite}\""),
            Row(Favorite),
            Row("LL"), Row("VL" + Custom), Row("PLnot-valid"),
            Row("PL1123456789abcdefghijklmnopqrstuv", """
                ,"removeFromPlaylistServiceEndpoint":{"playlistEditEndpoint":{"playlistId":"PL1123456789abcdefghijklmnopqrstuv","actions":[{"action":"ACTION_REMOVE_VIDEO_BY_VIDEO_ID","removedVideoId":"abcdefghijl"}]}}
                """),
            Row("PL2123456789abcdefghijklmnopqrstuv", """
                ,"addToPlaylistServiceEndpoint":{"playlistEditEndpoint":{"playlistId":"PL0123456789abcdefghijklmnopqrstuv","actions":[{"action":"ACTION_ADD_VIDEO","addedVideoId":"abcdefghijk"}]}}
                """),
            Row("WL", ",\"containsSelectedVideos\":\"NONE\",\"containsSelectedVideos\":\"ALL\"", "Watch later")));
        using var http = new HttpClient(transport);
        var row = Assert.Single(await new YouTubeClient(http).GetSavedListsAsync(Session, Owner, VideoId));
        Assert.Equal(new SavedList("WL", "Watch later", SavedListVisibility.Private, null), row);
    }

    [Fact]
    public async Task PickerDistinguishesEmptyOptionsFromMalformedOrUnrelatedResponse()
    {
        using var transport = new ClientTests.Transport(Picker(), "{\"contents\":[{\"addToPlaylistRenderer\":{\"playlists\":null}}]}",
            "{\"contents\":[{}, {\"addToPlaylistRenderer\":{\"playlists\":[]}}]}");
        using var http = new HttpClient(transport);
        var client = new YouTubeClient(http);
        Assert.Empty(await client.GetSavedListsAsync(Session, Owner, VideoId));
        for (var i = 0; i < 2; i++)
            Assert.Equal("invalid_response", (await Assert.ThrowsAsync<YouTubeException>(() => client.GetSavedListsAsync(Session, Owner, VideoId))).Code);
    }

    [Theory]
    [InlineData(true, Custom)]
    [InlineData(false, Custom)]
    [InlineData(false, "WL")]
    public async Task MembershipUsesOneFixedEditForExactVideoListAndIdentity(bool enabled, string listId)
    {
        using var transport = new ClientTests.Transport("{\"status\":\"STATUS_SUCCEEDED\",\"responseContext\":{}}");
        using var http = new HttpClient(transport);
        var account = enabled ? Owner : Brand;
        await new YouTubeClient(http).SetSavedListMembershipAsync(Session, account, VideoId, listId, enabled);
        using var body = Request(transport, "browse/edit_playlist", account, "TVHTML5");
        Assert.Equal(listId, body.RootElement.GetProperty("playlistId").GetString());
        var action = Assert.Single(body.RootElement.GetProperty("actions").EnumerateArray());
        Assert.Equal(enabled ? "ACTION_ADD_VIDEO" : "ACTION_REMOVE_VIDEO_BY_VIDEO_ID", action.GetProperty("action").GetString());
        Assert.Equal(VideoId, action.GetProperty(enabled ? "addedVideoId" : "removedVideoId").GetString());
        Assert.Equal(2, action.EnumerateObject().Count());
    }

    [Theory]
    [InlineData(SavedListVisibility.Private, "PRIVATE", true)]
    [InlineData(SavedListVisibility.Unlisted, "UNLISTED", false)]
    [InlineData(SavedListVisibility.Public, "PUBLIC", true)]
    public async Task CreationSendsExplicitPrivacyAndVideoOnceUsingWebContext(SavedListVisibility visibility, string privacy, bool useBrand)
    {
        using var transport = new ClientTests.Transport($$"""{"playlistId":"{{Custom}}"}""");
        using var http = new HttpClient(transport);
        var account = useBrand ? Brand : Owner;
        const string title = "quotes \" road \\ trip / café";
        Assert.Equal(Custom, await new YouTubeClient(http).CreateSavedListAsync(Session, account, VideoId, title, visibility));
        using var body = Request(transport, "playlist/create", account, "WEB");
        Assert.Equal(title, body.RootElement.GetProperty("title").GetString());
        Assert.Equal(privacy, body.RootElement.GetProperty("privacyStatus").GetString());
        Assert.Equal(VideoId, Assert.Single(body.RootElement.GetProperty("videoIds").EnumerateArray()).GetString());
        Assert.False(body.RootElement.TryGetProperty("actions", out _));
        Assert.Equal("1", transport.RequestHeaders[0]["X-Youtube-Client-Name"]);
        Assert.Equal(body.RootElement.GetProperty("context").GetProperty("client").GetProperty("clientVersion").GetString(),
            transport.RequestHeaders[0]["X-Youtube-Client-Version"]);
        Assert.Equal("https://www.youtube.com/", transport.Requests[0].Referer);
        Assert.Equal(transport.Requests[0].Agent, body.RootElement.GetProperty("context").GetProperty("client").GetProperty("userAgent").GetString());
    }

    [Theory]
    [InlineData("{\"nested\":{\"playlistId\":\"" + Custom + "\"}}", "invalid_response")]
    [InlineData("{\"playlistId\":\"WL\"}", "invalid_response")]
    [InlineData("{\"playlistId\":\"" + Custom + "\",\"playlistId\":\"" + Other + "\"}", "invalid_response")]
    [InlineData("{\"playlistId\":\"" + Custom + "\",\"status\":\"STATUS_FAILED\"}", "request_failed")]
    [InlineData("{\"error\":{\"message\":\"private-fixture\"}}", "request_failed")]
    public async Task CreationRejectsAmbiguousOrFailedAcknowledgementWithoutRetry(string response, string code)
    {
        using var transport = new ClientTests.Transport(response);
        using var http = new HttpClient(transport);
        var error = await Assert.ThrowsAsync<YouTubeException>(() => new YouTubeClient(http)
            .CreateSavedListAsync(Session, Brand, VideoId, "List", SavedListVisibility.Private));
        Assert.Equal(code, error.Code);
        Assert.DoesNotContain("private-fixture", error.ToString());
        Assert.Null(error.InnerException);
        Assert.Single(transport.Requests);
    }

    [Fact]
    public async Task RejectsInvalidInputsAndCancellationBeforeDispatch()
    {
        using var transport = new ClientTests.Transport();
        using var http = new HttpClient(transport);
        using var cancellation = new CancellationTokenSource();
        cancellation.Cancel();
        var client = new YouTubeClient(http);
        Assert.Equal("invalid_argument", (await Assert.ThrowsAsync<YouTubeException>(() =>
            client.GetSavedListsAsync(Session, Brand, VideoId + "\n"))).Code);
        foreach (var badId in new[] { "LL", "VL" + Custom, Custom + "\n", "https://www.youtube.com/", "pl" + Custom[2..], "PL" })
            Assert.Equal("invalid_argument", (await Assert.ThrowsAsync<YouTubeException>(() =>
                client.SetSavedListMembershipAsync(Session, Brand, VideoId, badId, true))).Code);
        foreach (var (title, privacy) in new[] { ("   ", SavedListVisibility.Private), ("List", (SavedListVisibility)99), ("List\nName", SavedListVisibility.Private) })
            Assert.Equal("invalid_argument", (await Assert.ThrowsAsync<YouTubeException>(() =>
                client.CreateSavedListAsync(Session, Brand, VideoId, title, privacy))).Code);
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => client.GetSavedListsAsync(Session, Brand, VideoId, cancellation.Token));
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => client.SetSavedListMembershipAsync(Session, Brand, VideoId, Custom, true, cancellation.Token));
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => client.CreateSavedListAsync(Session, Brand, VideoId, "List", SavedListVisibility.Private, cancellation.Token));
        Assert.Empty(transport.Requests);
    }

    private static JsonDocument Request(ClientTests.Transport transport, string path, YouTubeAccount account, string expectedClient)
    {
        var request = Assert.Single(transport.Requests);
        Assert.Equal("POST", request.Method);
        Assert.Equal("https://www.youtube.com/youtubei/v1/" + path, request.Url);
        Assert.Equal("Bearer fixture-access", request.Auth);
        Assert.Equal(account.PageId, request.Page);
        Assert.DoesNotContain("Cookie", transport.RequestHeaders[0].Keys);
        var body = JsonDocument.Parse(request.Body);
        var context = body.RootElement.GetProperty("context");
        Assert.Equal(expectedClient, context.GetProperty("client").GetProperty("clientName").GetString());
        var user = context.GetProperty("user");
        if (account.PageId is null) Assert.False(user.TryGetProperty("onBehalfOfUser", out _));
        else Assert.Equal(account.PageId, user.GetProperty("onBehalfOfUser").GetString());
        return body;
    }
}
