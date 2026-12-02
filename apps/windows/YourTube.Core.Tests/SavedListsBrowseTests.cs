using System.Net;
using System.Text.Json;
using YourTube.Core;
using Xunit;

namespace YourTube.Core.Tests;

public sealed class SavedListsBrowseTests
{
    private const string Custom = "PL0123456789abcdefghijklmnopqrstuv";
    private const string Public = "PL1123456789abcdefghijklmnopqrstuv";
    private const string FirstVideo = "abcdefghijk";
    private const string NextVideo = "abcdefghijl";
    private static readonly YouTubeSession Session = new("fixture-access", "fixture-refresh", DateTimeOffset.MaxValue);
    private static readonly YouTubeAccount Brand = new("Brand", null, "fixture-brand");
    private static readonly YouTubeAccount Owner = new("Owner", null, null);

    [Fact]
    public async Task EnumeratesProviderPlaylistTilesFromTheTvAggregationBody()
    {
        using var transport = TvTransport(Grid("""
            {"tileRenderer":{"contentType":"TILE_CONTENT_TYPE_PLAYLIST","metadata":{"tileMetadataRenderer":{"title":{"simpleText":"Watch Later"}}},"onSelectCommand":{"browseEndpoint":{"browseId":"VLWL"}}}},
            {"tileRenderer":{"contentType":"TILE_CONTENT_TYPE_PLAYLIST","metadata":{"tileMetadataRenderer":{"title":{"simpleText":"Read later"}}},"onSelectCommand":{"browseEndpoint":{"browseId":"VLPL0123456789abcdefghijklmnopqrstuv"},"watchPlaylistEndpoint":{"playlistId":"PL0123456789abcdefghijklmnopqrstuv"}}}},
            {"gridPlaylistRenderer":{"playlistId":"PL1123456789abcdefghijklmnopqrstuv","title":{"runs":[{"text":"Read later"}]}}},
            {"gridPlaylistRenderer":{"playlistId":"LL","title":{"simpleText":"Liked videos"}}},
            {"tileRenderer":{"contentType":"TILE_CONTENT_TYPE_VIDEO","onSelectCommand":{"watchEndpoint":{"videoId":"abcdefghijk","playlistId":"PL0123456789abcdefghijklmnopqrstuv"}}}},
            {"promoRenderer":{"gridPlaylistRenderer":{"playlistId":"WL","title":{"simpleText":"Decoy"}}}}
            """));
        using var http = new HttpClient(transport);
        var page = await new YouTubeClient(http).GetSavedListsPageAsync(Session, Brand);
        Assert.Equal([new("WL", "Watch Later"), new(Custom, "Read later"), new(Public, "Read later")], page.Lists);
        Assert.Null(page.Continuation);
        Assert.Null(page.Message);
        using var body = AssertBrowse(Assert.Single(transport.Requests.Skip(2)), Brand);
        Assert.Equal("FEplaylist_aggregation", body.RootElement.GetProperty("browseId").GetString());
        Assert.False(body.RootElement.TryGetProperty("videoIds", out _));
    }

    [Theory]
    [InlineData("LL", "VLLL", false)]
    [InlineData("WL", "VLWL", true)]
    [InlineData(Custom, "VL" + Custom, true)]
    public async Task ReadsExactPlaylistRightColumnThroughTheSelectedIdentity(string playlistId, string browseId, bool brand)
    {
        // Reduced from the pinned public TV playlist response's two columns, not a signed-in capture.
        var response = Playlist(playlistId, $$$$$"""
            {"tileRenderer":{"contentType":"TILE_CONTENT_TYPE_VIDEO","metadata":{"tileMetadataRenderer":{"title":{"simpleText":"First"}}},"onSelectCommand":{"watchEndpoint":{"videoId":"abcdefghijk","playlistId":"{{{{{playlistId}}}}}"}}}},
            {"playlistVideoRenderer":{"videoId":"abcdefghijl","title":{"simpleText":"Second"},"shortBylineText":{"simpleText":"Channel"},"lengthText":{"simpleText":"3:45"}}},
            {"tileRenderer":{"contentType":"TILE_CONTENT_TYPE_PLAYLIST","onSelectCommand":{"watchEndpoint":{"videoId":"outside0001","playlistId":"WL"}}}},
            {"otherRenderer":{"videoRenderer":{"videoId":"outside0002","title":{"simpleText":"Decoy"}}}}
            """);
        using var transport = TvTransport(response);
        using var http = new HttpClient(transport);
        var client = new YouTubeClient(http);
        var account = brand ? Brand : Owner;
        var page = playlistId == "LL" ? await client.GetLikedVideosAsync(Session, account) :
            await client.GetSavedListVideosAsync(Session, account, new(playlistId, "Display name only"));
        Assert.Equal([FirstVideo, NextVideo], page.Videos.Select(video => video.VideoId));
        Assert.Equal(["First", "Second"], page.Videos.Select(video => video.Title));
        Assert.Equal("Channel", page.Videos[1].Channel);
        Assert.Equal("3:45", page.Videos[1].Duration);
        Assert.Null(page.Message);
        using var body = AssertBrowse(Assert.Single(transport.Requests.Skip(2)), account);
        Assert.Equal(browseId, body.RootElement.GetProperty("browseId").GetString());
        Assert.False(body.RootElement.TryGetProperty("params", out _));
    }

    [Theory]
    [InlineData("VLLL")]
    [InlineData("LL")]
    [InlineData("FEhistory")]
    [InlineData("https://example.test/playlist")]
    [InlineData("PL0123456789abcdefghijklmnopqrstuv\n")]
    public async Task RejectsRawBrowseTargetsBeforeAnyRequest(string invalidId)
    {
        using var transport = TvTransport();
        using var http = new HttpClient(transport);
        var client = new YouTubeClient(http);
        Assert.Equal("invalid_argument", (await Assert.ThrowsAsync<YouTubeException>(() =>
            client.GetSavedListVideosAsync(Session, Owner, new(invalidId, "List")))).Code);
        Assert.Empty(transport.Requests);
    }

    [Fact]
    public async Task LikesRefreshDistinguishesConfirmedEmptyFromUnsupportedResponses()
    {
        using var transport = TvTransport(
            Playlist("LL", """{"playlistVideoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Previous like"}}}"""),
            "{privateMarker",
            Surface("""{"twoColumnRenderer":{"leftColumn":{"privateMarker":true},"rightColumn":{"privateMarker":true}}}"""),
            Playlist("LL", """{"playlistVideoRenderer":{"title":{"simpleText":"privateMarker"}}}"""),
            Playlist("LL", ""));
        using var http = new HttpClient(transport);
        var client = new YouTubeClient(http);
        Assert.Equal(FirstVideo, Assert.Single((await client.GetLikedVideosAsync(Session, Brand)).Videos).VideoId);
        foreach (var diagnostic in new[] { "LK-R", "LK-C/F:o/T:o/S:o/W:o/Q:o/U:1v", "LK-I/F:o/T:o/S:o/W:o/Q:o/P:o/V:a" })
        {
            var error = await Assert.ThrowsAsync<YouTubeException>(() => client.GetLikedVideosAsync(Session, Brand));
            Assert.Equal("invalid_response", error.Code);
            Assert.Equal("YouTube returned an unsupported response. Likes diagnostic: " + diagnostic, error.Message);
            Assert.Null(error.InnerException);
        }
        var empty = await client.GetLikedVideosAsync(Session, Brand);
        Assert.Empty(empty.Videos);
        Assert.Null(empty.Continuation);
        Assert.Equal("No liked videos yet.", empty.Message);
        Assert.Equal(7, transport.Requests.Count);
        foreach (var request in transport.Requests.Skip(2))
        {
            using var payload = AssertBrowse(request, Brand);
            Assert.Equal("VLLL", payload.RootElement.GetProperty("browseId").GetString());
        }
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task LikesWithAnEmptyRightColumnShowsAnEmptyState(bool brand)
    {
        // Synthetic replay of the reported LK-C shape; the website confirmed the playlist was empty.
        using var transport = TvTransport(Surface("""
            {"twoColumnRenderer":{"leftColumn":{"entityMetadataRenderer":{"title":{"simpleText":"Fixture"}}},"rightColumn":{}}}
            """));
        using var http = new HttpClient(transport);
        var account = brand ? Brand : Owner;
        var page = await new YouTubeClient(http).GetLikedVideosAsync(Session, account);
        Assert.Empty(page.Videos);
        Assert.Null(page.Continuation);
        Assert.Equal("No liked videos yet.", page.Message);
        using var payload = AssertBrowse(Assert.Single(transport.Requests.Skip(2)), account);
        Assert.Equal("VLLL", payload.RootElement.GetProperty("browseId").GetString());
    }

    [Theory]
    [InlineData("{\"unknownRenderer\":{}}", "")]
    [InlineData("{\"playlistVideoListRenderer\":{}}", "")]
    [InlineData("null", "")]
    [InlineData("{}", ",\"gridRenderer\":{\"items\":[]}")]
    public async Task LikesDoesNotTreatMalformedOrCompetingBodiesAsEmpty(string column, string sibling)
    {
        using var transport = TvTransport(Surface("{\"twoColumnRenderer\":{\"rightColumn\":" + column + "}" + sibling + "}"));
        using var http = new HttpClient(transport);
        var error = await Assert.ThrowsAsync<YouTubeException>(() => new YouTubeClient(http).GetLikedVideosAsync(Session, Brand));
        Assert.Equal("invalid_response", error.Code);
        Assert.Contains("Likes diagnostic: LK-C", error.Message);
    }

    [Fact]
    public async Task LikesDiagnosticDistinguishesBlankColumnsFromMetadataAndUnknownContent()
    {
        var blank = Surface("""{"twoColumnRenderer":{"rightColumn":{}}}""");
        using var transport = TvTransport(
            blank[..^1] + """, "onResponseReceivedActions":[{"privateAction":"privateValue"}]}""",
            Surface("""{"twoColumnRenderer":{"playlistId":"privateId","rightColumn":{"trackingParams":"privateTracking","privateRenderer":{},"anotherPrivateRenderer":[]},"continuations":["privateCursor"]}}"""),
            Surface("""{"twoColumnRenderer":{"playlistId":"\uD800","rightColumn":{}}}"""));
        using var http = new HttpClient(transport);
        var client = new YouTubeClient(http);
        foreach (var diagnostic in new[] { "LK-C/F:o/T:o/S:o/W:o/Q:o/A:a", "LK-C/F:o/T:o/S:o/W:o/Q:o/QT:v/U:1o1a/WK:a/WI:x", "LK-C/F:o/T:o/S:o/W:o/Q:o/WI:x" })
        {
            var error = await Assert.ThrowsAsync<YouTubeException>(() => client.GetLikedVideosAsync(Session, Brand));
            Assert.Equal("invalid_response", error.Code);
            Assert.Equal("YouTube returned an unsupported response. Likes diagnostic: " + diagnostic, error.Message);
            Assert.Null(error.InnerException);
        }
        Assert.Equal(5, transport.Requests.Count);
    }

    [Fact]
    public async Task LikesSingleUnknownObjectReportsOnlyAllowlistedMarkers()
    {
        using var transport = TvTransport(
            Surface("""{"twoColumnRenderer":{"rightColumn":{"genericPromoRenderer":{"title":{"runs":[{"text":"No videos in this playlist yet"}]},"privateKey":"privateValue"}}}}"""),
            Surface("""{"twoColumnRenderer":{"rightColumn":{"privateRenderer":{"title":{"simpleText":"privateValue"},"navigationEndpoint":{"browseEndpoint":{"browseId":"privateId"}}}}}}"""),
            Surface("""{"twoColumnRenderer":{"rightColumn":{"genericPromoRenderer":{"title":"\uD800"}}}}"""),
            Surface("""{"twoColumnRenderer":{"rightColumn":{"privateRenderer":{"unrelated":"No liked videos yet."}}}}"""),
            Surface("""{"twoColumnRenderer":{"rightColumn":{"trackingParams":"privateTracking","genericPromoRenderer":{}}}}"""),
            Surface("""{"twoColumnRenderer":{"rightColumn":{"trackingParams":{"title":"No liked videos yet."}}}}"""));
        using var http = new HttpClient(transport);
        var client = new YouTubeClient(http);
        foreach (var suffix in new[] { "/U:1o/QR:g/QZ:e", "/U:1o/QR:u/QZ:n", "/U:1o/QR:g/QZ:n", "/U:1o/QR:u/QZ:x", "/QT:v/U:1o/QR:g/QZ:x", "/QT:o" })
        {
            var error = await Assert.ThrowsAsync<YouTubeException>(() => client.GetLikedVideosAsync(Session, Brand));
            Assert.Equal("invalid_response", error.Code);
            Assert.Equal("YouTube returned an unsupported response. Likes diagnostic: LK-C/F:o/T:o/S:o/W:o/Q:o" + suffix, error.Message);
        }
        Assert.Equal(8, transport.Requests.Count);
    }

    [Fact]
    public async Task EmptyRightColumnStillRequiresAListBodyForSavedLists()
    {
        using var transport = TvTransport(Surface("""{"twoColumnRenderer":{"rightColumn":{}}}"""));
        using var http = new HttpClient(transport);
        var client = new YouTubeClient(http);
        Assert.Equal("invalid_response", (await Assert.ThrowsAsync<YouTubeException>(() =>
            client.GetSavedListVideosAsync(Session, Brand, new(Custom, "List")))).Code);
    }

    [Fact]
    public async Task InitialLikesDoesNotAcceptUnrecognizedRowsJustBecauseACursorExists()
    {
        const string continuation = """{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"fixture-next"}}}}""";
        using var transport = TvTransport(Grid("""{"unknownRenderer":{"privateMarker":true}},""" + continuation), Grid(continuation));
        using var http = new HttpClient(transport);
        var client = new YouTubeClient(http);
        var error = await Assert.ThrowsAsync<YouTubeException>(() => client.GetLikedVideosAsync(Session, Brand));
        Assert.Equal("invalid_response", error.Code);
        Assert.Equal("YouTube returned an unsupported response. Likes diagnostic: LK-I/F:o/T:o/S:o/G:o/GI:a", error.Message);
        var next = await client.GetLikedVideosAsync(Session, Brand);
        Assert.Empty(next.Videos);
        Assert.NotNull(next.Continuation);
        Assert.Null(next.Message);
        Assert.Equal(4, transport.Requests.Count);
    }

    [Fact]
    public async Task RejectsPlaylistResponseThatExplicitlyNamesADifferentTarget()
    {
        using var transport = TvTransport(Playlist(Public, ""));
        using var http = new HttpClient(transport);
        var client = new YouTubeClient(http);
        Assert.Equal("invalid_response", (await Assert.ThrowsAsync<YouTubeException>(() =>
            client.GetSavedListVideosAsync(Session, Brand, new(Custom, "List")))).Code);
    }

    [Fact]
    public async Task SelectedPlaylistPagesUseOnlyTheirIssuedCursorAndContinuationBody()
    {
        using var transport = TvTransport(Playlist(Custom, "", "video-cursor"), """
            {"contents":{"tvBrowseRenderer":{"content":{"tvSurfaceContentRenderer":{"content":{"gridRenderer":{"items":[{"gridVideoRenderer":{"videoId":"outside0000","title":{"simpleText":"Browse decoy"}}}]}}}}}},
             "continuationContents":{"playlistVideoListContinuation":{"contents":[{"playlistVideoRenderer":{"videoId":"abcdefghijl","title":{"simpleText":"Next"}}}],"continuations":[{"nextContinuationData":{"continuation":"video-cursor"}}]}}}
            """);
        using var http = new HttpClient(transport);
        var client = new YouTubeClient(http);
        var list = new SavedListSummary(Custom, "Original title");
        var initial = await client.GetSavedListVideosAsync(Session, Brand, list);
        var cursor = Assert.IsType<string>(initial.Continuation);
        Assert.NotEqual("video-cursor", cursor);
        Assert.Null(initial.Message);
        foreach (var request in new Func<Task>[]
        {
            () => client.GetSavedListVideosAsync(Session, Owner, list, cursor),
            () => client.GetSavedListVideosAsync(Session, new(Brand.Name, Brand.Handle, Brand.PageId), list, cursor),
            () => client.GetSavedListVideosAsync(Session, Brand, new(Public, list.Title), cursor),
            () => client.GetSavedListVideosAsync(Session, Brand, list, "video-cursor"),
            () => client.GetLikedVideosAsync(Session, Brand, cursor),
            () => client.GetSavedListsPageAsync(Session, Brand, cursor)
        }) Assert.Equal("invalid_argument", (await Assert.ThrowsAsync<YouTubeException>(request)).Code);
        Assert.Equal(3, transport.Requests.Count);

        var page = await client.GetSavedListVideosAsync(Session, Brand, list with { Title = "Renamed" }, cursor);
        Assert.Equal(NextVideo, Assert.Single(page.Videos).VideoId);
        Assert.Equal(cursor, page.Continuation); // A repeated provider cursor stays detectable by the caller.
        using var body = AssertBrowse(transport.Requests[3], Brand);
        Assert.Equal("video-cursor", body.RootElement.GetProperty("continuation").GetString());
        Assert.False(body.RootElement.TryGetProperty("browseId", out _));
    }

    [Theory]
    [InlineData("appendContinuationItemsAction", "VLWL", false)]
    [InlineData("reloadContinuationItemsCommand", "VLWL", false)]
    [InlineData("appendContinuationItemsAction", "VLLL", true)]
    [InlineData("reloadContinuationItemsCommand", "playlist-video-list-LL", true)]
    public async Task LikesContinuationBindsCardsAndCursorToCommandTarget(string command, string target, bool matches)
    {
        using var transport = TvTransport(Playlist("LL", "", "liked-cursor"), $$"""
            { "onResponseReceivedActions": [ { "{{command}}": {
              "targetId": "{{target}}", "slot": "RELOAD_CONTINUATION_SLOT_BODY", "continuationItems": [
                { "playlistVideoRenderer": { "videoId": "abcdefghijl", "title": { "simpleText": "Continuation video" } } },
                { "continuationItemRenderer": { "continuationEndpoint": { "continuationCommand": { "token": "next-command-cursor" } } } }
              ] } } ] }
            """);
        using var http = new HttpClient(transport);
        var client = new YouTubeClient(http);
        var first = await client.GetLikedVideosAsync(Session, Brand);
        var cursor = Assert.IsType<string>(first.Continuation);
        if (!matches)
        {
            Assert.Equal("invalid_response", (await Assert.ThrowsAsync<YouTubeException>(() =>
                client.GetLikedVideosAsync(Session, Brand, cursor))).Code);
            Assert.Equal(4, transport.Requests.Count);
            return;
        }
        var next = await client.GetLikedVideosAsync(Session, Brand, cursor);
        Assert.Equal(NextVideo, Assert.Single(next.Videos).VideoId);
        Assert.NotEqual(cursor, Assert.IsType<string>(next.Continuation));
    }

    [Fact]
    public async Task ListContinuationUsesOnlyBodyReloadAndDirectCursor()
    {
        using var transport = TvTransport(Grid("""
            {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"list-cursor","request":"CONTINUATION_REQUEST_TYPE_BROWSE"}}}}
            """), """
            {"onResponseReceivedEndpoints":[
              {"reloadContinuationItemsCommand":{"slot":"RELOAD_CONTINUATION_SLOT_HEADER","continuationItems":[{"gridPlaylistRenderer":{"playlistId":"WL","title":{"simpleText":"Header decoy"}}}]}},
              {"reloadContinuationItemsCommand":{"slot":"RELOAD_CONTINUATION_SLOT_BODY","continuationItems":[{"gridPlaylistRenderer":{"playlistId":"PL0123456789abcdefghijklmnopqrstuv","title":{"simpleText":"Next page"},"decoy":{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"nested-decoy"}}}}}}]}}]}
            """);
        using var http = new HttpClient(transport);
        var client = new YouTubeClient(http);
        var cursor = Assert.IsType<string>((await client.GetSavedListsPageAsync(Session, Brand)).Continuation);
        var next = await client.GetSavedListsPageAsync(Session, Brand, cursor);
        Assert.Equal(new(Custom, "Next page"), Assert.Single(next.Lists));
        Assert.Null(next.Continuation);
        using var body = AssertBrowse(transport.Requests[3], Brand);
        Assert.Equal("list-cursor", body.RootElement.GetProperty("continuation").GetString());
        Assert.False(body.RootElement.TryGetProperty("browseId", out _));
    }

    [Fact]
    public async Task EmptyMalformedAndAuthResponsesRemainDistinct()
    {
        using var transport = TvTransport(Grid(""), Surface("""{"gridRenderer":{"items":null}}"""),
            Grid("""{"unknownRenderer":{"privateMarker":"hidden"}}"""),
            """{"error":{"status":"PERMISSION_DENIED","message":"privateMarker"}}""");
        transport.Responses.Enqueue((HttpStatusCode.Forbidden, "privateMarker"));
        using var http = new HttpClient(transport);
        var client = new YouTubeClient(http);
        var empty = await client.GetSavedListsPageAsync(Session, Owner);
        Assert.Empty(empty.Lists);
        Assert.NotNull(empty.Message);
        Assert.Null(empty.Continuation);
        foreach (var errorCode in new[] { "invalid_response", "invalid_response", "auth_required", "auth_required" })
        {
            var error = await Assert.ThrowsAsync<YouTubeException>(() => client.GetSavedListsPageAsync(Session, Owner));
            Assert.Equal(errorCode, error.Code);
            Assert.DoesNotContain("privateMarker", error.Message);
            Assert.Null(error.InnerException);
        }
    }

    [Fact]
    public async Task AggregationReadsFirstShelfWithoutBorrowingOtherShelvesOrTheirCursor()
    {
        using var transport = TvTransport(Surface("""
            {"sectionListRenderer":{"contents":[
              {"promoShelfRenderer":{"gridPlaylistRenderer":{"playlistId":"WL","title":{"simpleText":"Promo decoy"}}}},
              {"shelfRenderer":{"content":{"horizontalListRenderer":{"items":[{"gridPlaylistRenderer":{"playlistId":"PL0123456789abcdefghijklmnopqrstuv","title":{"simpleText":"Actual list"}}}]}}}},
              {"shelfRenderer":{"content":{"horizontalListRenderer":{"items":[{"gridPlaylistRenderer":{"playlistId":"WL","title":{"simpleText":"Other shelf"}}}],"continuations":[{"nextContinuationData":{"continuation":"decoy"}}]}}}}
            ]}}
            """));
        using var http = new HttpClient(transport);
        var result = await new YouTubeClient(http).GetSavedListsPageAsync(Session, Owner);
        Assert.Equal(new(Custom, "Actual list"), Assert.Single(result.Lists));
        Assert.Null(result.Continuation);
    }

    [Theory]
    [InlineData("CONTINUATION_REQUEST_TYPE_WATCH_NEXT", "wrong-endpoint")]
    [InlineData("CONTINUATION_REQUEST_TYPE_BROWSE", "invalid token")]
    public async Task InvalidProviderCursorIsNotSilentlyDiscarded(string requestType, string token)
    {
        var item = JsonSerializer.Serialize(new { continuationItemRenderer = new
        {
            continuationEndpoint = new { continuationCommand = new { request = requestType, token } }
        } });
        using var transport = TvTransport(Grid(item));
        using var http = new HttpClient(transport);
        var error = await Assert.ThrowsAsync<YouTubeException>(() => new YouTubeClient(http).GetSavedListsPageAsync(Session, Owner));
        Assert.Equal("invalid_response", error.Code);
        Assert.DoesNotContain(token, error.Message);
        Assert.Equal(3, transport.Requests.Count);
    }

    [Fact]
    public async Task OversizedBrowseResponseIsRejectedEvenWithValidRows()
    {
        var large = Grid("""
            {"gridPlaylistRenderer":{"playlistId":"WL","title":{"simpleText":"Watch Later"}}}
            """) + new string(' ', 4 * 1024 * 1024);
        using var transport = TvTransport(large);
        using var http = new HttpClient(transport);
        var error = await Assert.ThrowsAsync<YouTubeException>(() => new YouTubeClient(http).GetSavedListsPageAsync(Session, Owner));
        Assert.Equal("invalid_response", error.Code);
    }

    private static string Playlist(string id, string items, string? cursor = null) => Surface($$$$$"""
        {"twoColumnRenderer":{"leftColumn":{"gridRenderer":{"items":[{"gridVideoRenderer":{"videoId":"outside0003","title":{"simpleText":"Left decoy"}}}]}},
        "rightColumn":{"playlistVideoListRenderer":{"playlistId":"{{{{{id}}}}}","contents":[{{{{{items}}}}}]{{{{{(cursor is null ? "" : ",\"continuations\":[{\"nextContinuationData\":{\"continuation\":\"" + cursor + "\"}}]")}}}}}}}}}
        """);

    private static ClientTests.Transport TvTransport(params string[] bodies) => new([
        """<script id="base-js" src="/s/fixture/base.js"></script>""",
        """clientId:"fixture.apps.googleusercontent.com",secret:"fixtureSecret""" + "\"",
        .. bodies
    ]);

    private static string Grid(string items) => Surface("{\"gridRenderer\":{\"items\":[" + items + "]}}");
    private static string Surface(string content) => "{\"contents\":{\"tvBrowseRenderer\":{\"content\":{\"tvSurfaceContentRenderer\":{\"content\":" + content + "}}}}}";

    private static JsonDocument AssertBrowse((string Url, string Body, string? Auth, string? Page, string Agent, string? Referer, string Method) request, YouTubeAccount account)
    {
        Assert.Equal("POST", request.Method);
        Assert.Equal("https://www.youtube.com/youtubei/v1/browse", request.Url);
        Assert.Equal("https://www.youtube.com/tv", request.Referer);
        Assert.Equal("Bearer fixture-access", request.Auth);
        Assert.Equal(account.PageId, request.Page);
        var payload = JsonDocument.Parse(request.Body);
        var context = payload.RootElement.GetProperty("context");
        Assert.Equal("TVHTML5", context.GetProperty("client").GetProperty("clientName").GetString());
        var user = context.GetProperty("user");
        if (account.PageId is null) Assert.False(user.TryGetProperty("onBehalfOfUser", out _));
        else Assert.Equal(account.PageId, user.GetProperty("onBehalfOfUser").GetString());
        Assert.True(payload.RootElement.GetProperty("racyCheckOk").GetBoolean());
        Assert.True(payload.RootElement.GetProperty("contentCheckOk").GetBoolean());
        return payload;
    }
}
