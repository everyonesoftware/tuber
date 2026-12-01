using System.Net;
using System.Text.Json;
using YourTube.Core;
using Xunit;

namespace YourTube.Core.Tests;

public sealed class VideoChannelSubscriptionTests
{
    private const string VideoId = "abcdefghijk";
    private const string ChannelId = "UCabcdefghijklmnopqrstuv";
    private const string OtherId = "UCabcdefghijklmnopqrstuw";
    private static readonly YouTubeSession Session = new("fixture-access", "fixture-refresh", DateTimeOffset.MaxValue);

    // Reduced TV fixture structure from MediaServiceCore next/v2/next_2023.11.25.json.
    private static string Next(string owner, string controls = "{}", string video = VideoId, string replay = "{}") => $$"""
        {
          "contents": { "singleColumnWatchNextResults": {
            "results": { "results": { "contents": [
              { "itemSectionRenderer": { "contents": [ { "videoMetadataRenderer": {
                  "videoId": "{{video}}", "owner": {{owner}}
              } } ] } }
            ] } },
            "autoplay": { "autoplay": { "replayVideoRenderer": { "pivotVideoRenderer": {{replay}} } } },
            "pivot": { "videoOwnerRenderer": { "subscribed": true,
              "navigationEndpoint": { "browseEndpoint": { "browseId": "{{OtherId}}" } } } }
          } },
          "transportControls": { "transportControlsRenderer": {{controls}} }
        }
        """;

    private static string Owner(string subscriptionFields, string id = ChannelId) => $$"""
        { "videoOwnerRenderer": {
          "title": { "simpleText": "Fixture channel" },
          "navigationEndpoint": { "browseEndpoint": { "browseId": "{{id}}" } } {{subscriptionFields}}
        } }
        """;

    [Theory]
    [InlineData(null, false)]
    [InlineData("fixture-brand", true)]
    public async Task ReadsOnlyTheSelectedVideosTypedOwnerAndBoolean(string? pageId, bool subscribed)
    {
        var owner = Owner(", \"subscribeButton\": { \"subscribeButtonRenderer\": {\"subscribed\":" +
            (subscribed ? "true" : "false") + ",\"channelId\":\"" + ChannelId + "\"} }");
        using var transport = new ClientTests.Transport(Next(owner).Replace("\"pivot\": {",
            "\"pivot\": { \"loggedOut\":true, \"tvSignInRenderer\":{},", StringComparison.Ordinal));
        using var http = new HttpClient(transport);
        var state = await new YouTubeClient(http).GetVideoChannelSubscriptionAsync(Session, new("Account", null, pageId), VideoId);
        Assert.NotNull(state);
        Assert.Equal(ChannelId, state.ChannelId);
        Assert.Equal("Fixture channel", state.Name);
        Assert.Equal(subscribed, state.IsSubscribed);
        using var body = AssertRequest(transport, "next", pageId);
        Assert.Equal(VideoId, body.RootElement.GetProperty("videoId").GetString());
    }

    [Theory]
    [InlineData(true, "fixture-brand")]
    [InlineData(false, null)]
    public async Task WritesOnlyTheRequestedChannelAndDoesNotFabricateReadback(bool subscribed, string? pageId)
    {
        using var transport = new ClientTests.Transport("{\"responseContext\":{}, \"subscribed\": false}");
        using var http = new HttpClient(transport);
        var state = new VideoChannelSubscription(ChannelId, "Fixture channel", !subscribed);
        await new YouTubeClient(http).SetChannelSubscriptionAsync(Session, new("Account", null, pageId), state, subscribed);
        Assert.Equal(!subscribed, state.IsSubscribed);
        using var body = AssertRequest(transport, subscribed ? "subscription/subscribe" : "subscription/unsubscribe", pageId);
        Assert.Equal(ChannelId, Assert.Single(body.RootElement.GetProperty("channelIds").EnumerateArray()).GetString());
        Assert.Equal("", body.RootElement.GetProperty("params").GetString());
        Assert.False(body.RootElement.TryGetProperty("videoId", out _));
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task ReadsExplicitLegacyStateFromTheCurrentVideosControls(bool useOverlay)
    {
        // Reduced from next_signed.json and next_sub_9.03.2022.json respectively.
        var toggle = $$$$"""
            {"isToggled":false,"toggledServiceEndpoint":{"unsubscribeEndpoint":{"channelIds":["{{{{ChannelId}}}}"]}}}
            """;
        var controls = useOverlay ? """
            {"channelButton":{"videoOwnerRenderer":{"navigationEndpoint":{
              "openPopupAction":{"popup":{"overlaySectionRenderer":{"overlay":{"overlayTwoPanelRenderer":{
                "actionPanel":{"overlayPanelRenderer":{"content":{"overlayPanelItemListRenderer":{"items":[
                  {"toggleButtonRenderer":{"isToggled":true}}, {"toggleButtonRenderer":TOGGLE}
                ]}}}}
              }}}}}
            }}}}
            """.Replace("TOGGLE", toggle, StringComparison.Ordinal) : $$$$"""
            {"channelButton":{{{{Owner("")}}}},"subscribeButton":{"toggleButtonRenderer":{{{{toggle}}}}}}
            """;
        using var transport = new ClientTests.Transport(Next(useOverlay ? Owner("") : "{}", controls));
        using var http = new HttpClient(transport);
        var state = await new YouTubeClient(http).GetVideoChannelSubscriptionAsync(Session, new("Owner", null, null), VideoId);
        Assert.NotNull(state);
        Assert.Equal(ChannelId, state.ChannelId);
        Assert.False(state.IsSubscribed);
    }

    [Theory]
    [InlineData("channel-id")]
    [InlineData("boolean")]
    [InlineData("non-boolean")]
    [InlineData("missing")]
    [InlineData("byline-only")]
    [InlineData("other-video")]
    [InlineData("duplicate-field")]
    [InlineData("other-action-target")]
    [InlineData("other-authenticated-action-target")]
    public async Task DoesNotResolveUnknownOrConflictingState(string defect)
    {
        var fields = defect switch
        {
            "channel-id" => $"\"subscribed\":true,\"channelId\":\"{OtherId}\"",
            "boolean" => "\"subscribed\":true",
            "non-boolean" => "\"subscribed\":\"true\"",
            "duplicate-field" => "\"subscribed\":false,\"subscribed\":true",
            "other-action-target" => $"\"subscribed\":true,\"serviceEndpoints\":[{{\"unsubscribeEndpoint\":{{\"channelIds\":[\"{OtherId}\"]}}}}]",
            "other-authenticated-action-target" => $"\"subscribed\":false,\"serviceEndpoints\":[{{\"authDeterminedCommand\":{{\"authenticatedCommand\":{{\"subscribeEndpoint\":{{\"channelIds\":[\"{OtherId}\"]}}}}}}}}]",
            _ => "\"subscribed\":true"
        };
        var owner = defect == "missing" ? Owner("") : Owner(", \"subscribeButton\":{\"subscribeButtonRenderer\":{" + fields + "}}" +
            (defect is "boolean" or "non-boolean" ? ",\"subscriptionButton\":{\"subscribed\":false}" : ""),
            defect == "byline-only" ? "FEsubscriptions" : ChannelId);
        using var transport = new ClientTests.Transport(Next(owner, video: defect == "other-video" ? "abcdefghijl" : VideoId));
        using var http = new HttpClient(transport);
        var state = await new YouTubeClient(http).GetVideoChannelSubscriptionAsync(Session, new("Owner", null, null), VideoId);
        Assert.Null(state);
        Assert.Single(transport.Requests);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task NeverPairsOneOwnerNameWithAnotherOwnersChannel(bool primaryHasId)
    {
        var primary = primaryHasId ? Owner("") : "{\"videoOwnerRenderer\":{\"title\":{\"simpleText\":\"Fixture channel\"}}}";
        var transportOwner = Owner(", \"subscribed\":false").Replace("Fixture channel", "Different channel", StringComparison.Ordinal);
        using var transport = new ClientTests.Transport(Next(primary, "{\"channelButton\":" + transportOwner + "}"));
        using var http = new HttpClient(transport);
        Assert.Null(await new YouTubeClient(http).GetVideoChannelSubscriptionAsync(Session, new("Owner", null, null), VideoId));
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task MatchesTheReplayBylineToTheTransportChannelInsteadOfUsingItsGenericLabel(bool wrongChannel)
    {
        string id = wrongChannel ? OtherId : ChannelId;
        var replay = $$$$"""
            {"videoId":"{{{{VideoId}}}}","shortBylineText":{"runs":[{"text":"Fixture owner","navigationEndpoint":{"browseEndpoint":{"browseId":"{{{{id}}}}"}}}]}}
            """;
        var controls = "{\"channelButton\":" + Owner(", \"subscribed\":true").Replace("Fixture channel", "Channel", StringComparison.Ordinal) + "}";
        using var transport = new ClientTests.Transport(Next("{}", controls, replay: replay));
        using var http = new HttpClient(transport);
        var result = await new YouTubeClient(http).GetVideoChannelSubscriptionAsync(Session, new("Owner", null, null), VideoId);
        if (wrongChannel) Assert.Null(result);
        else Assert.Equal("Fixture owner", result?.Name);
    }

    [Fact]
    public async Task UnnamedReplayChannelStillConstrainsTheWriteTarget()
    {
        var replay = $$$$"""
            {"videoId":"{{{{VideoId}}}}","shortBylineText":{"runs":[{"navigationEndpoint":{"browseEndpoint":{"browseId":"{{{{OtherId}}}}"}}}]}}
            """;
        var controls = "{\"channelButton\":" + Owner(", \"subscribed\":true") + "}";
        using var transport = new ClientTests.Transport(Next("{}", controls, replay: replay));
        using var http = new HttpClient(transport);
        Assert.Null(await new YouTubeClient(http).GetVideoChannelSubscriptionAsync(Session, new("Owner", null, null), VideoId));
    }

    [Theory]
    [InlineData(302, "{}", "request_failed")]
    [InlineData(403, "private-fixture", "auth_required")]
    [InlineData(200, "{\"error\":{\"message\":\"private-fixture\"}}", "request_failed")]
    [InlineData(200, "private-fixture", "invalid_response")]
    [InlineData(200, "[]", "invalid_response")]
    [InlineData(200, "{\"responseContext\":{\"mainAppWebResponseContext\":{\"loggedOut\":true}}}", "auth_required")]
    public async Task RejectsUnacknowledgedMutationsWithoutRetryOrProviderDetails(int status, string response, string code)
    {
        using var transport = new ClientTests.Transport();
        transport.Responses.Enqueue(((HttpStatusCode)status, response));
        using var http = new HttpClient(transport);
        var error = await Assert.ThrowsAsync<YouTubeException>(() => new YouTubeClient(http).SetChannelSubscriptionAsync(
            Session, new("Owner", null, null), new(ChannelId, "Fixture channel", false), true));
        Assert.Equal(code, error.Code);
        Assert.Null(error.InnerException);
        Assert.DoesNotContain("private-fixture", error.ToString());
        Assert.Single(transport.Requests);
    }

    [Fact]
    public async Task InvalidTargetsAndCancellationDoNotDispatch()
    {
        using var transport = new ClientTests.Transport();
        using var http = new HttpClient(transport);
        using var cancellation = new CancellationTokenSource();
        var client = new YouTubeClient(http);
        var account = new YouTubeAccount("Brand", null, "fixture-brand");
        var channel = new VideoChannelSubscription(ChannelId, "Fixture channel", false);
        Assert.Equal("invalid_argument", (await Assert.ThrowsAsync<YouTubeException>(() => client.GetVideoChannelSubscriptionAsync(
            Session, account, VideoId + "\n"))).Code);
        Assert.Equal("invalid_argument", (await Assert.ThrowsAsync<YouTubeException>(() => client.SetChannelSubscriptionAsync(
            Session, account, new(ChannelId + "\n", "Fixture channel", false), true))).Code);
        cancellation.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => client.GetVideoChannelSubscriptionAsync(Session, account, VideoId, cancellation.Token));
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => client.SetChannelSubscriptionAsync(Session, account, channel, true, cancellation.Token));
        Assert.Empty(transport.Requests);
    }

    private static JsonDocument AssertRequest(ClientTests.Transport transport, string path, string? pageId)
    {
        var request = Assert.Single(transport.Requests);
        Assert.Equal("POST", request.Method);
        Assert.Equal("https://www.youtube.com/youtubei/v1/" + path, request.Url);
        Assert.Equal("Bearer fixture-access", request.Auth);
        Assert.Equal(pageId, request.Page);
        Assert.Contains("Cobalt", request.Agent);
        Assert.DoesNotContain("Cookie", Assert.Single(transport.RequestHeaders).Keys);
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
