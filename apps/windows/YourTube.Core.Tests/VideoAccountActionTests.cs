using System.Net;
using System.Text.Json;
using YourTube.Core;
using Xunit;

namespace YourTube.Core.Tests;

public sealed class VideoAccountActionTests
{
    private const string VideoId = "abcdefghijk";
    private const string OtherId = "abcdefghijl";
    private static readonly YouTubeSession Session = new("fixture-access", "fixture-refresh", DateTimeOffset.MaxValue);

    // Reduced from the pinned next_signed, next_sub_9.03.2022 and next/v2 fixtures.
    private static string Next(string fields = "", string controls = "{}", string metadataId = VideoId, string replayId = VideoId) => $$$$$"""
        {"contents":{"singleColumnWatchNextResults":{
          "results":{"results":{"contents":[{"itemSectionRenderer":{"contents":[
            {"videoMetadataRenderer":{"videoId":"{{{{{metadataId}}}}}"{{{{{fields}}}}}}}
          ]}}]}},
          "autoplay":{"autoplay":{"replayVideoRenderer":{"pivotVideoRenderer":{"videoId":"{{{{{replayId}}}}}"}}}},
          "pivot":{"videoMetadataRenderer":{"videoId":"{{{{{VideoId}}}}}","likeStatus":"LIKE"}}
        }},"transportControls":{"transportControlsRenderer":{{{{{controls}}}}}}}
        """;

    private static string Playlists(string options) => $$$"""
        {"contents":[{"addToPlaylistRenderer":{"playlists":[{{{options}}}]}}],
         "decoy":{"playlistAddToOptionRenderer":{"playlistId":"WL","containsSelectedVideos":"ALL"}} }
        """;

    private static string Option(string id, string? status) => $$$"""
        {"playlistAddToOptionRenderer":{"playlistId":"{{{id}}}"{{{(status is null ? "" : ",\"containsSelectedVideos\":" + JsonSerializer.Serialize(status))}}}}}
        """;

    [Theory]
    [InlineData(true, 503, "{}")]
    [InlineData(false, 503, "{}")]
    [InlineData(true, 200, "not-json")]
    [InlineData(false, 200, "not-json")]
    public async Task OpeningPreservesHealthyStateWhenOtherEndpointFails(bool failLike, int status, string body)
    {
        const string likePath = "/youtubei/v1/next";
        const string playlistPath = "/youtubei/v1/playlist/get_add_to_playlist";
        var healthy = failLike ? Playlists(Option("WL", "ALL")) : Next(",\"likeStatus\":\"LIKE\"");
        using var transport = new ClientTests.Transport();
        transport.Responses.Enqueue(failLike ? ((HttpStatusCode)status, body) : (HttpStatusCode.OK, healthy));
        transport.Responses.Enqueue(failLike ? (HttpStatusCode.OK, healthy) : ((HttpStatusCode)status, body));
        using var http = new HttpClient(transport);
        var observed = await new YouTubeClient(http).GetVideoAccountStateAsync(Session, new("Brand", null, "fixture-brand"), VideoId);
        Assert.Equal(failLike ? new VideoAccountState(null, true) : new VideoAccountState(true, null), observed);
        Assert.Equal([likePath, playlistPath], transport.Requests.Select(request => new Uri(request.Url).AbsolutePath));
    }

    [Theory]
    [InlineData(VideoAccountAction.Like, "next")]
    [InlineData(VideoAccountAction.WatchLater, "playlist/get_add_to_playlist")]
    public async Task ScopedReadRequestsOnlyItsEndpoint(VideoAccountAction action, string path)
    {
        var response = action == VideoAccountAction.Like ? Next(",\"likeStatus\":\"LIKE\"") : Playlists(Option("WL", "ALL"));
        using var transport = new ClientTests.Transport(response);
        using var http = new HttpClient(transport);
        Assert.True(await new YouTubeClient(http).GetVideoAccountValueAsync(Session, new("Brand", null, "fixture-brand"), VideoId, action));
        Assert.Single(transport.Requests);
        using var body = AssertRequest(transport, 0, path, "fixture-brand");
        Assert.Equal(VideoId, (action == VideoAccountAction.Like ? body.RootElement.GetProperty("videoId") :
            body.RootElement.GetProperty("videoIds").EnumerateArray().Single()).GetString());
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task OpeningDeadlineKeepsResponsiveEndpointEvenIfSiblingIgnoresCancellation(bool holdLike)
    {
        using var transport = new HeldEndpoint(holdLike);
        using var http = new HttpClient(transport) { Timeout = Timeout.InfiniteTimeSpan };
        var client = new YouTubeClient(http);
        try
        {
            var observed = await client.GetVideoAccountStateAsync(Session, new("Owner", null, null), VideoId,
                TimeSpan.FromSeconds(1), CancellationToken.None).WaitAsync(TimeSpan.FromSeconds(5));
            Assert.True(transport.HeldEntered.Task.IsCompletedSuccessfully);
            Assert.Equal(holdLike ? new VideoAccountState(null, true) : new VideoAccountState(true, null), observed);
        }
        finally { transport.Release.SetResult(); }
    }

    [Fact]
    public async Task ExplicitOpeningCancellationDoesNotReturnPartialState()
    {
        using var transport = new HeldEndpoint(holdLike: false);
        using var http = new HttpClient(transport);
        using var cancellation = new CancellationTokenSource();
        var opening = new YouTubeClient(http).GetVideoAccountStateAsync(Session, new("Owner", null, null), VideoId, cancellation.Token);
        try
        {
            await transport.HeldEntered.Task.WaitAsync(TimeSpan.FromSeconds(5));
            cancellation.Cancel();
            var error = await Assert.ThrowsAnyAsync<OperationCanceledException>(() => opening.WaitAsync(TimeSpan.FromSeconds(5)));
            Assert.Equal(cancellation.Token, error.CancellationToken);
        }
        finally { transport.Release.SetResult(); }
    }

    private sealed class HeldEndpoint(bool holdLike) : HttpMessageHandler
    {
        public TaskCompletionSource HeldEntered { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        public TaskCompletionSource Release { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            var isLike = request.RequestUri!.AbsolutePath switch
            {
                "/youtubei/v1/next" => true,
                "/youtubei/v1/playlist/get_add_to_playlist" => false,
                _ => throw new ArgumentOutOfRangeException(nameof(request))
            };
            if (isLike == holdLike)
            {
                HeldEntered.SetResult();
                await Release.Task;
            }
            return new(HttpStatusCode.OK) { Content = new StringContent(isLike ? Next(",\"likeStatus\":\"LIKE\"") : Playlists(Option("WL", "ALL"))) };
        }
    }

    [Theory]
    [InlineData("LIKE", "ALL", true, true, "fixture-brand")]
    [InlineData("INDIFFERENT", "NONE", false, false, null)]
    [InlineData("DISLIKE", null, false, null, "fixture-brand")]
    [InlineData("UNRECOGNIZED", "SOME", null, null, null)]
    [InlineData(null, "ALL", null, true, null)]
    public async Task ReadsOnlyExplicitStateFromTheCurrentVideoAndWatchLaterOption(
        string? rating, string? membership, bool? liked, bool? saved, string? pageId)
    {
        var fields = rating is null ? "" : ",\"likeStatus\":" + JsonSerializer.Serialize(rating);
        using var transport = new ClientTests.Transport(Next(fields), Playlists(Option("PLfixture", "ALL") + "," + Option("WL", membership)));
        using var http = new HttpClient(transport);
        var state = await new YouTubeClient(http).GetVideoAccountStateAsync(Session, new("Fixture", null, pageId), VideoId);
        Assert.Equal(new VideoAccountState(liked, saved), state);
        Assert.Equal(2, transport.Requests.Count);
        using var next = AssertRequest(transport, 0, "next", pageId);
        Assert.Equal(VideoId, next.RootElement.GetProperty("videoId").GetString());
        using var playlists = AssertRequest(transport, 1, "playlist/get_add_to_playlist", pageId);
        Assert.Equal(VideoId, Assert.Single(playlists.RootElement.GetProperty("videoIds").EnumerateArray()).GetString());
        Assert.False(playlists.RootElement.TryGetProperty("playlistId", out _));
    }

    [Theory]
    [InlineData("metadata-button", true)]
    [InlineData("legacy-toggle", false)]
    [InlineData("typed-rating", true)]
    [InlineData("typed-toggle", true)]
    [InlineData("other-video", null)]
    [InlineData("other-replay", null)]
    [InlineData("conflict", null)]
    [InlineData("duplicate", null)]
    [InlineData("other-action-target", null)]
    [InlineData("decoy", null)]
    public async Task LimitsLikeToScopedConsistentVideoEvidence(string shape, bool? expected)
    {
        const string Typed = "TRANSPORT_CONTROLS_BUTTON_TYPE_LIKE_BUTTON";
        var next = shape switch
        {
            "metadata-button" => Next(",\"likeButton\":{\"likeButtonRenderer\":{\"likeStatus\":\"LIKE\"}}"),
            "legacy-toggle" => Next(controls: "{\"likeButton\":{\"toggleButtonRenderer\":{\"isToggled\":false}}}"),
            "typed-rating" => Next(controls: $$$$"""{"buttons":[{"type":"{{{{Typed}}}}","button":{"likeButtonRenderer":{"likeStatus":"LIKE"}}}]}"""),
            "typed-toggle" => Next(controls: $$$$"""{"buttons":[{"type":"{{{{Typed}}}}","button":{"toggleButtonRenderer":{"isToggled":true}}}]}""", metadataId: ""),
            "other-video" => Next(",\"likeStatus\":\"LIKE\"", metadataId: OtherId),
            "other-replay" => Next(",\"likeStatus\":\"LIKE\"", replayId: OtherId),
            "conflict" => Next(",\"likeStatus\":\"LIKE\"", "{\"likeButton\":{\"toggleButtonRenderer\":{\"isToggled\":false}}}"),
            "duplicate" => Next(",\"likeStatus\":\"INDIFFERENT\",\"likeStatus\":\"LIKE\""),
            "other-action-target" => Next(",\"likeStatus\":\"LIKE\"", $$$$$"""
                {"likeButton":{"toggleButtonRenderer":{"isToggled":true,"toggledServiceEndpoint":
                  {"authDeterminedCommand":{"authenticatedCommand":{"likeEndpoint":{"target":{"videoId":"{{{{{OtherId}}}}}"}} }} }} }}
                """),
            _ => Next(controls: "{\"buttons\":[{\"type\":\"OTHER\",\"button\":{\"likeButtonRenderer\":{\"likeStatus\":\"LIKE\"}}}]}"),
        };
        if (shape == "typed-toggle") next = next.Replace("\"videoMetadataRenderer\":{\"videoId\":\"\"}", "\"videoMetadataRenderer\":{}", StringComparison.Ordinal);
        using var transport = new ClientTests.Transport(next, Playlists(Option("PLfixture", "ALL")));
        using var http = new HttpClient(transport);
        var state = await new YouTubeClient(http).GetVideoAccountStateAsync(Session, new("Fixture", null, null), VideoId);
        Assert.Equal(new VideoAccountState(expected, null), state);
    }

    [Theory]
    [InlineData("duplicate-options")]
    [InlineData("duplicate-field")]
    [InlineData("wrong-type")]
    public async Task RejectsAmbiguousOrMalformedWatchLaterEvidenceWithoutLosingLike(string defect)
    {
        string option = defect switch
        {
            "duplicate-options" => Option("WL", "ALL") + "," + Option("WL", "NONE"),
            "duplicate-field" => "{\"playlistAddToOptionRenderer\":{\"playlistId\":\"WL\",\"containsSelectedVideos\":\"NONE\",\"containsSelectedVideos\":\"ALL\"}}",
            _ => "{\"playlistAddToOptionRenderer\":{\"playlistId\":\"WL\",\"containsSelectedVideos\":false}}"
        };
        using var transport = new ClientTests.Transport(Next(",\"likeStatus\":\"LIKE\""), Playlists(option));
        using var http = new HttpClient(transport);
        Assert.Equal(new VideoAccountState(true, null), await new YouTubeClient(http).GetVideoAccountStateAsync(
            Session, new("Fixture", null, null), VideoId));
    }

    [Theory]
    [InlineData(VideoAccountAction.Like, true, "fixture-brand")]
    [InlineData(VideoAccountAction.Like, false, null)]
    [InlineData(VideoAccountAction.WatchLater, true, null)]
    [InlineData(VideoAccountAction.WatchLater, false, "fixture-brand")]
    public async Task WritesOnlyTheRequestedVideoAndAction(VideoAccountAction action, bool enabled, string? pageId)
    {
        using var transport = new ClientTests.Transport("{\"responseContext\":{}}");
        using var http = new HttpClient(transport);
        await new YouTubeClient(http).SetVideoAccountActionAsync(Session, new("Fixture", null, pageId), VideoId, action, enabled);
        Assert.Single(transport.Requests);
        if (action == VideoAccountAction.Like)
        {
            using var body = AssertRequest(transport, 0, enabled ? "like/like" : "like/removelike", pageId);
            var target = body.RootElement.GetProperty("target");
            Assert.Equal(VideoId, target.GetProperty("videoId").GetString());
            Assert.Single(target.EnumerateObject());
            Assert.False(body.RootElement.TryGetProperty("actions", out _));
        }
        else
        {
            using var body = AssertRequest(transport, 0, "browse/edit_playlist", pageId);
            Assert.Equal("WL", body.RootElement.GetProperty("playlistId").GetString());
            var edit = Assert.Single(body.RootElement.GetProperty("actions").EnumerateArray());
            Assert.Equal(enabled ? "ACTION_ADD_VIDEO" : "ACTION_REMOVE_VIDEO_BY_VIDEO_ID", edit.GetProperty("action").GetString());
            Assert.Equal(VideoId, edit.GetProperty(enabled ? "addedVideoId" : "removedVideoId").GetString());
            Assert.False(edit.TryGetProperty(enabled ? "removedVideoId" : "addedVideoId", out _));
        }
    }

    [Theory]
    [InlineData(VideoAccountAction.Like, 302, "{}", "request_failed")]
    [InlineData(VideoAccountAction.WatchLater, 403, "private-fixture", "auth_required")]
    [InlineData(VideoAccountAction.WatchLater, 200, "{\"error\":{\"message\":\"private-fixture\"}}", "request_failed")]
    [InlineData(VideoAccountAction.WatchLater, 200, "private-fixture", "invalid_response")]
    [InlineData(VideoAccountAction.Like, 200, "[]", "invalid_response")]
    [InlineData(VideoAccountAction.Like, 200, "{}", "invalid_response")]
    [InlineData(VideoAccountAction.Like, 200, "{\"responseContext\":{\"mainAppWebResponseContext\":{\"loggedOut\":true}}}", "auth_required")]
    [InlineData(VideoAccountAction.WatchLater, 200, "{\"status\":\"STATUS_FAILED\",\"responseContext\":{}}", "request_failed")]
    public async Task RejectsFailedMutationsWithoutRetryOrProviderDetails(VideoAccountAction action, int status, string response, string code)
    {
        using var transport = new ClientTests.Transport();
        transport.Responses.Enqueue(((HttpStatusCode)status, response));
        using var http = new HttpClient(transport);
        var error = await Assert.ThrowsAsync<YouTubeException>(() => new YouTubeClient(http).SetVideoAccountActionAsync(
            Session, new("Owner", null, null), VideoId, action, true));
        Assert.Equal(code, error.Code);
        Assert.Null(error.InnerException);
        Assert.DoesNotContain("private-fixture", error.ToString());
        Assert.Single(transport.Requests);
    }

    [Fact]
    public async Task RejectsInvalidTargetsInvalidActionsAndCancelledRequestsBeforeDispatch()
    {
        using var transport = new ClientTests.Transport();
        using var http = new HttpClient(transport);
        using var cancellation = new CancellationTokenSource();
        var client = new YouTubeClient(http);
        var account = new YouTubeAccount("Brand", null, "fixture-brand");
        Assert.Equal("invalid_argument", (await Assert.ThrowsAsync<YouTubeException>(() => client.GetVideoAccountStateAsync(
            Session, account, VideoId + "\n"))).Code);
        Assert.Equal("invalid_argument", (await Assert.ThrowsAsync<YouTubeException>(() => client.SetVideoAccountActionAsync(
            Session, account, VideoId + "\n", VideoAccountAction.Like, true))).Code);
        Assert.Equal("invalid_argument", (await Assert.ThrowsAsync<YouTubeException>(() => client.SetVideoAccountActionAsync(
            Session, account, VideoId, (VideoAccountAction)42, true))).Code);
        cancellation.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => client.GetVideoAccountStateAsync(Session, account, VideoId, cancellation.Token));
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => client.SetVideoAccountActionAsync(Session, account, VideoId, VideoAccountAction.Like, true, cancellation.Token));
        Assert.Empty(transport.Requests);
    }

    [Fact]
    public async Task CancellationDuringNextDoesNotDispatchPlaylistLookup()
    {
        using var cancellation = new CancellationTokenSource();
        using var transport = new CancelAfterFirstRequest(cancellation);
        using var http = new HttpClient(transport);
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => new YouTubeClient(http).GetVideoAccountStateAsync(
            Session, new("Owner", null, null), VideoId, cancellation.Token));
        Assert.Equal(1, transport.RequestCount);
    }

    private sealed class CancelAfterFirstRequest(CancellationTokenSource cancellation) : HttpMessageHandler
    {
        public int RequestCount { get; private set; }

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            RequestCount++;
            cancellation.Cancel();
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK) { Content = new StringContent(Next()) });
        }
    }

    private static JsonDocument AssertRequest(ClientTests.Transport transport, int index, string path, string? pageId)
    {
        var request = transport.Requests[index];
        Assert.Equal("POST", request.Method);
        Assert.Equal("https://www.youtube.com/youtubei/v1/" + path, request.Url);
        Assert.Equal("Bearer fixture-access", request.Auth);
        Assert.Equal(pageId, request.Page);
        Assert.Contains("Cobalt", request.Agent);
        Assert.DoesNotContain("Cookie", transport.RequestHeaders[index].Keys);
        var body = JsonDocument.Parse(request.Body);
        var context = body.RootElement.GetProperty("context");
        Assert.Equal("TVHTML5", context.GetProperty("client").GetProperty("clientName").GetString());
        var user = context.GetProperty("user");
        if (pageId is null) Assert.False(user.TryGetProperty("onBehalfOfUser", out _));
        else Assert.Equal(pageId, user.GetProperty("onBehalfOfUser").GetString());
        Assert.True(body.RootElement.GetProperty("racyCheckOk").GetBoolean());
        Assert.True(body.RootElement.GetProperty("contentCheckOk").GetBoolean());
        return body;
    }
}
