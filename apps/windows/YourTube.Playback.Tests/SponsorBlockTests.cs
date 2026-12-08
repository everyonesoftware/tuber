using System.Net;
using System.Text;
using YourTube.Playback;
using Xunit;
using Xunit.Abstractions;

namespace YourTube.Playback.Tests;

public sealed class SponsorBlockTests(ITestOutputHelper output)
{
    private const string Id = "dQw4w9WgXcQ";
    private sealed class Reply(string body, HttpStatusCode status = HttpStatusCode.OK) : HttpMessageHandler
    {
        public int Calls { get; private set; }
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Calls++;
            Assert.Equal(HttpMethod.Get, request.Method);
            Assert.Equal("https://sponsor.ajay.app/api/skipSegments/5f6b", request.RequestUri!.GetLeftPart(UriPartial.Path));
            Assert.Contains("actionTypes=[\"skip\"]", Uri.UnescapeDataString(request.RequestUri.Query));
            Assert.DoesNotContain(Id, request.RequestUri.AbsoluteUri);
            Assert.Null(request.Content);
            Assert.Null(request.Headers.Authorization);
            Assert.False(request.Headers.Contains("Cookie"));
            return Task.FromResult(new HttpResponseMessage(status) { Content = new StringContent(body, Encoding.UTF8, "application/json") });
        }
    }

    [Fact]
    public async Task LookupUsesHashAndOnlyReturnsValidExactMatch()
    {
        using var reply = new Reply("""
            [{"videoID":"DQw4w9WgXcQ","segments":[{"category":"sponsor","actionType":"skip","segment":[0,8]}]},
             {"videoID":"dQw4w9WgXcQ","segments":[
                {"category":"sponsor","actionType":"skip","segment":[1,8],"videoDuration":100},
                {"category":"intro","actionType":"skip","segment":[0,1],"videoDuration":0},
                {"category":"sponsor","actionType":"skip","segment":[9,10],"videoDuration":110},
                {"category":"sponsor","actionType":"skip","segment":[9,1e999]},
                {"category":"sponsor","actionType":"skip","segment":[9,101]},
                {"category":"sponsor","actionType":"skip","segment":[-1,3]},
                {"category":"sponsor","actionType":"skip","segment":[7,7]},
                {"category":"sponsor","actionType":"mute","segment":[9,10]},
                {"category":"unknown","actionType":"skip","segment":[9,10]}]}]
            """);
        using var client = new SponsorBlockClient(reply);
        var found = await client.FetchAsync(Id, 100, ["sponsor", "intro"]);
        Assert.Equal(1, reply.Calls);
        Assert.Equal([new SponsorSegment("intro", 0, 1), new SponsorSegment("sponsor", 1, 8)], found);
    }

    [Fact]
    public async Task InvalidLookupConditionsNeverDispatch()
    {
        using var reply = new Reply("[]");
        using var client = new SponsorBlockClient(reply);
        Assert.Empty(await client.FetchAsync("../5f6b", 100, ["sponsor"]));
        Assert.Empty(await client.FetchAsync(Id, double.NaN, ["sponsor"]));
        Assert.Empty(await client.FetchAsync(Id, 100, []));
        Assert.Equal(0, reply.Calls);
    }

    [Theory]
    [InlineData(HttpStatusCode.NotFound, "[]")]
    [InlineData(HttpStatusCode.Redirect, "[]")]
    [InlineData(HttpStatusCode.OK, "{")]
    [InlineData(HttpStatusCode.OK, "[{\"videoID\":\"DQw4w9WgXcQ\",\"videoID\":\"dQw4w9WgXcQ\",\"segments\":[{\"category\":\"sponsor\",\"actionType\":\"skip\",\"segment\":[1,8]}]}]")]
    public async Task FailureIsAnEmptyOptionalResult(HttpStatusCode status, string body)
    {
        using var client = new SponsorBlockClient(new Reply(body, status));
        Assert.Empty(await client.FetchAsync(Id, 100, ["sponsor"]));
    }

    [Fact]
    public async Task OversizedResponseIsRejected()
    {
        using var client = new SponsorBlockClient(new Reply(new string(' ', 1_048_577) + "[]"));
        Assert.Empty(await client.FetchAsync(Id, 100, ["sponsor"]));
    }

    [SponsorBlockLiveFact]
    public async Task LiveHashBucketReturnsExactVideoSkipSegments()
    {
        // Known public sample from SponsorBlock's hash-prefix documentation.
        using var client = new SponsorBlockClient();
        var segments = await client.FetchAsync("ifI_fwg55k8", 1163, ["intro"]);
        Assert.NotEmpty(segments);
        Assert.All(segments, segment => Assert.Equal("intro", segment.Category));
        output.WriteLine($"Exact-video intro skip segments validated: {segments.Count}");
    }

    private sealed class SponsorBlockLiveFactAttribute : FactAttribute
    {
        public SponsorBlockLiveFactAttribute()
        {
            if (Environment.GetEnvironmentVariable("YOURTUBE_SPONSORBLOCK_LIVE_PROOF") != "1")
                Skip = "Live SponsorBlock proof requires explicit network opt-in.";
        }
    }
}
