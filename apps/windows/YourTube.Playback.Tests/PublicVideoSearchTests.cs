using System.Net;
using System.Text.Json;
using Xunit;

namespace YourTube.Playback.Tests;

public sealed class PublicVideoSearchTests
{
    [Fact]
    public async Task SearchesTheFirstVideoBatchInProviderOrderWithoutContinuing()
    {
        using var handler = new Fixture(async (request, token) =>
        {
            Assert.Equal(HttpMethod.Post, request.Method);
            Assert.Equal("https://www.youtube.com/youtubei/v1/search", request.RequestUri!.AbsoluteUri);
            Assert.False(request.Headers.Contains("Authorization"));
            Assert.False(request.Headers.Contains("Cookie"));
            using var body = JsonDocument.Parse(await request.Content!.ReadAsStringAsync(token));
            Assert.Equal("orbit + café \"test\"", body.RootElement.GetProperty("query").GetString());
            Assert.Equal("EgIQAQ%3D%3D", body.RootElement.GetProperty("params").GetString());
            Assert.Equal(JsonValueKind.Null, body.RootElement.GetProperty("continuation").ValueKind);
            return Ok(Page(Video("bbbbbbbbbb2", "Second alphabetically", "1:02:03"),
                Video("aaaaaaaaaa1", "First alphabetically"),
                Video("bbbbbbbbbb2", "Duplicate")));
        });
        using var http = PublicVideoSearch.CreateClient(handler);
        var results = await new PublicVideoSearch(http).SearchAsync("  orbit + café \"test\"  ");
        Assert.Equal(1, handler.Requests);
        Assert.Equal(new[]
        {
            new PublicVideoSearchResult("bbbbbbbbbb2", "Second alphabetically", "Fixture channel", "1:02:03"),
            new PublicVideoSearchResult("aaaaaaaaaa1", "First alphabetically", "Fixture channel", ""),
        }, results);
    }

    [Theory]
    [InlineData(" https://www.youtube.com/watch?v=aaaaaaaaaa1&list=PL123&t=45s ")]
    [InlineData("https://m.youtube.com/watch?feature=share&v=aaaaaaaaaa1#t=10")]
    [InlineData("https://youtu.be/aaaaaaaaaa1?si=sharing-marker")]
    [InlineData("https://www.youtube.com/shorts/aaaaaaaaaa1")]
    [InlineData("https://www.youtube.com/live/aaaaaaaaaa1")]
    [InlineData("https://www.youtube.com/embed/aaaaaaaaaa1")]
    [InlineData("youtu.be/aaaaaaaaaa1")]
    [InlineData("http://youtube.com/watch?v=aaaaaaaaaa1")]
    public async Task LooksUpTheExactVideoWithoutSendingThePastedUrl(string url)
    {
        using var handler = new Fixture((request, _) =>
        {
            Assert.Equal(HttpMethod.Get, request.Method);
            Assert.Equal("https://www.youtube.com/watch?v=aaaaaaaaaa1", request.RequestUri!.AbsoluteUri);
            Assert.False(request.Headers.Contains("Authorization"));
            Assert.False(request.Headers.Contains("Cookie"));
            return Task.FromResult(WatchPage("aaaaaaaaaa1"));
        });
        using var http = PublicVideoSearch.CreateClient(handler);
        var results = await new PublicVideoSearch(http).SearchAsync(url);
        Assert.Equal(new PublicVideoSearchResult("aaaaaaaaaa1", "Exact title", "Exact channel", "1:02:03"), Assert.Single(results));
        Assert.Equal(1, handler.Requests);
    }

    [Fact]
    public async Task AcceptsLinksLongerThanTheKeywordLimit()
    {
        using var handler = new Fixture((request, _) =>
        {
            Assert.Equal("https://www.youtube.com/watch?v=aaaaaaaaaa1", request.RequestUri!.AbsoluteUri);
            return Task.FromResult(WatchPage("aaaaaaaaaa1"));
        });
        using var http = PublicVideoSearch.CreateClient(handler);
        var url = "https://www.youtube.com/watch?ignored=" + new string('a', 300) + "&v=aaaaaaaaaa1";
        Assert.Equal("aaaaaaaaaa1", Assert.Single(await new PublicVideoSearch(http).SearchAsync(url)).VideoId);
        Assert.Equal(1, handler.Requests);
    }

    [Theory]
    [InlineData(302, "<html>redirect</html>")]
    [InlineData(200, "<script>var ytInitialPlayerResponse = {\"playabilityStatus\":{\"status\":\"ERROR\"}};</script>")]
    public async Task UnavailableVideoDoesNotFallBackToKeywordSearch(int status, string body)
    {
        using var handler = new Fixture((request, _) =>
        {
            Assert.Equal(HttpMethod.Get, request.Method);
            return Task.FromResult(new HttpResponseMessage((HttpStatusCode)status)
            {
                Headers = { Location = new Uri("https://example.invalid/") },
                Content = new StringContent(body, System.Text.Encoding.UTF8, "text/html"),
            });
        });
        using var http = PublicVideoSearch.CreateClient(handler);
        var error = await Assert.ThrowsAsync<PlaybackException>(() =>
            new PublicVideoSearch(http).SearchAsync("https://youtu.be/aaaaaaaaaa1"));
        Assert.Equal("search_unavailable", error.Code);
        Assert.Equal(1, handler.Requests);
    }

    [Theory]
    [InlineData("https://www.youtube.com.evil.invalid/watch?v=aaaaaaaaaa1")]
    [InlineData("https://www.youtube.com@evil.invalid/watch?v=aaaaaaaaaa1")]
    [InlineData("https://name@www.youtube.com/watch?v=aaaaaaaaaa1")]
    [InlineData("https://www.youtube.com:8443/watch?v=aaaaaaaaaa1")]
    [InlineData("https://www.youtube.com/watch?v=aaaaaaaaaa1&v=bbbbbbbbbb2")]
    [InlineData("https://www.youtube.com/watch?v=aaaaaaaaaa1&%76=bbbbbbbbbb2")]
    [InlineData("https://www.youtube.com/watch?v=éaaaaaaaaa1")]
    [InlineData("https://www.youtube.com/playlist?list=PL123")]
    [InlineData("https://youtu.be/aaaaaaaaaa1/extra")]
    public async Task RejectsUnsupportedLinksBeforeSendingAnything(string url)
    {
        using var handler = new Fixture((_, _) => Task.FromResult(Ok(Page())));
        using var http = PublicVideoSearch.CreateClient(handler);
        var error = await Assert.ThrowsAsync<PlaybackException>(() => new PublicVideoSearch(http).SearchAsync(url));
        Assert.Equal("search_invalid_url", error.Code);
        Assert.Equal(0, handler.Requests);
    }

    [Theory]
    [InlineData("//www.youtube.com/playlist?list=PL123")]
    [InlineData("//youtu.be/aaaaaaaaaa1")]
    [InlineData("example.invalid/watch?v=aaaaaaaaaa1")]
    [InlineData("media.example.invalid:8443/path")]
    [InlineData("www.example.invalid")]
    [InlineData("example.invalid?private=marker")]
    [InlineData("[2001:db8::1]/private?marker=fixture")]
    [InlineData("build@intranet.example/private?marker=fixture")]
    [InlineData("build:fixture@intranet.example/private?marker=fixture")]
    [InlineData("sms:+15550100101?body=private-marker")]
    [InlineData("tel:+15550100101")]
    [InlineData("magnet:?xt=urn:btih:fixture")]
    [InlineData("blob:https://example.invalid/private-marker")]
    [InlineData("https: //example.invalid/private?marker=fixture")]
    [InlineData("file: ///C:/Users/fixture/private.txt")]
    [InlineData("data: text/plain,private-marker")]
    [InlineData("vnd.youtube:aaaaaaaaaa1")]
    [InlineData("youtube://watch?v=aaaaaaaaaa1")]
    [InlineData("https:/www.youtube.com/watch?v=aaaaaaaaaa1")]
    public async Task UnsupportedUrlLikeInputNeverReachesTheTransport(string url)
    {
        using var handler = new Fixture((_, _) => Task.FromResult(Ok(Page())));
        using var http = PublicVideoSearch.CreateClient(handler);
        var error = await Record.ExceptionAsync(() => new PublicVideoSearch(http).SearchAsync(url));
        Assert.Equal(0, handler.Requests);
        Assert.Equal("search_invalid_url", Assert.IsType<PlaybackException>(error).Code);
    }

    [Theory]
    [InlineData("https://www.youtube.com/watch??v=aaaaaaaaaa1")]
    [InlineData("https://www.youtube.com/watch??feature=share&v=aaaaaaaaaa1")]
    public async Task RepeatedWatchQueryDelimiterNeverReachesTheTransport(string url)
    {
        using var handler = new Fixture((_, _) => Task.FromResult(WatchPage("aaaaaaaaaa1")));
        using var http = PublicVideoSearch.CreateClient(handler);
        var error = await Record.ExceptionAsync(() => new PublicVideoSearch(http).SearchAsync(url));
        Assert.Equal(0, handler.Requests);
        Assert.Equal("search_invalid_url", Assert.IsType<PlaybackException>(error).Code);
    }

    [Theory]
    [InlineData("node.js tutorial")]
    [InlineData("foo/bar")]
    [InlineData("node.js")]
    [InlineData("tutorial: C# basics")]
    [InlineData("re:Invent keynote")]
    [InlineData("re:Invent")]
    [InlineData("data: visualization")]
    [InlineData("file: permissions tutorial")]
    public async Task PunctuatedKeywordsStillUsePublicSearch(string query)
    {
        using var handler = new Fixture(async (request, token) =>
        {
            Assert.Equal(HttpMethod.Post, request.Method);
            using var body = JsonDocument.Parse(await request.Content!.ReadAsStringAsync(token));
            Assert.Equal(query, body.RootElement.GetProperty("query").GetString());
            return Ok(Page());
        });
        using var http = PublicVideoSearch.CreateClient(handler);
        Assert.Empty(await new PublicVideoSearch(http).SearchAsync(query));
        Assert.Equal(1, handler.Requests);
    }

    [Fact]
    public async Task NeverShowsMetadataFromADifferentVideo()
    {
        using var handler = new Fixture((request, _) =>
        {
            Assert.Equal(HttpMethod.Get, request.Method);
            return Task.FromResult(WatchPage("bbbbbbbbbb2"));
        });
        using var http = PublicVideoSearch.CreateClient(handler);
        var error = await Assert.ThrowsAsync<PlaybackException>(() =>
            new PublicVideoSearch(http).SearchAsync("https://youtu.be/aaaaaaaaaa1"));
        Assert.Equal("search_invalid_response", error.Code);
        Assert.Equal(1, handler.Requests);
    }

    [Theory]
    [InlineData("https://www.youtube.com/watch?v=aaaaaaaaaa1")]
    [InlineData("ébbbbbbbbb2")]
    public async Task DoesNotNormalizeNoncanonicalProviderVideoIds(string id)
    {
        using var handler = new Fixture((_, _) => Task.FromResult(Ok(Page(Video(id, "Noncanonical")))));
        using var http = PublicVideoSearch.CreateClient(handler);
        var error = await Assert.ThrowsAsync<PlaybackException>(() => new PublicVideoSearch(http).SearchAsync("test"));
        Assert.Equal("search_invalid_response", error.Code);
    }

    [Fact]
    public async Task LimitsResultsWithoutReordering()
    {
        using var handler = new Fixture((_, _) => Task.FromResult(Ok(Page(Enumerable.Range(0, 51)
            .Select(i => Video($"aaaaaaaaa{i:D2}", "Fixture title", "3:05")).ToArray()))));
        using var http = PublicVideoSearch.CreateClient(handler);
        var results = await new PublicVideoSearch(http).SearchAsync("test");
        Assert.Equal(50, results.Count);
        Assert.Equal("aaaaaaaaa49", results[^1].VideoId);
        Assert.Equal("3:05", results[^1].Duration);
        Assert.Equal(1, handler.Requests);
    }

    [Fact]
    public async Task RejectsInvalidQueriesWithoutSending()
    {
        using var handler = new Fixture((_, _) => Task.FromResult(Ok(Page())));
        using var http = PublicVideoSearch.CreateClient(handler);
        var provider = new PublicVideoSearch(http);
        foreach (var query in new[] { " \t ", new string('a', 257) })
            Assert.Equal("search_invalid_query", (await Assert.ThrowsAsync<PlaybackException>(() => provider.SearchAsync(query))).Code);
        Assert.Equal(0, handler.Requests);
    }

    [Fact]
    public async Task RecognizedEmptyPageDoesNotFollowContinuation()
    {
        using var handler = new Fixture((_, _) => Task.FromResult(Ok(Page("""{"backgroundPromoRenderer":{}}"""))));
        using var http = PublicVideoSearch.CreateClient(handler);
        Assert.Empty(await new PublicVideoSearch(http).SearchAsync("test"));
        Assert.Equal(1, handler.Requests);
    }

    [Theory]
    [InlineData("null")]
    [InlineData("{}")]
    [InlineData("[null]")]
    public async Task MalformedItemSectionIsNotAnEmptyResult(string contents)
    {
        using var handler = new Fixture((_, _) => Task.FromResult(Ok(Page().Replace("\"contents\":[]", $"\"contents\":{contents}", StringComparison.Ordinal))));
        using var http = PublicVideoSearch.CreateClient(handler);
        var error = await Assert.ThrowsAsync<PlaybackException>(() => new PublicVideoSearch(http).SearchAsync("test"));
        Assert.Equal("search_invalid_response", error.Code);
    }

    [Theory]
    [InlineData(200, "{private-provider-marker", "search_invalid_response")]
    [InlineData(200, "{\"error\":{\"message\":\"private-provider-marker\"}}", "search_invalid_response")]
    [InlineData(302, "private-provider-marker", "search_unavailable")]
    [InlineData(429, "private-provider-marker", "search_unavailable")]
    [InlineData(503, "private-provider-marker", "search_unavailable")]
    public async Task ResponseFailuresAreSafeAndNeverRetried(int status, string body, string code)
    {
        using var handler = new Fixture((_, _) => Task.FromResult(new HttpResponseMessage((HttpStatusCode)status)
        {
            Headers = { Location = new Uri("https://example.invalid/private-provider-marker") },
            Content = new StringContent(body),
        }));
        using var http = PublicVideoSearch.CreateClient(handler);
        var error = await Assert.ThrowsAsync<PlaybackException>(() => new PublicVideoSearch(http).SearchAsync("test"));
        Assert.Equal(code, error.Code);
        Assert.DoesNotContain("private-provider-marker", error.ToString());
        Assert.Null(error.InnerException);
        Assert.Equal(1, handler.Requests);
    }

    [Fact]
    public async Task RejectsOversizedBodyWithoutContentLength()
    {
        using var handler = new Fixture((_, _) => Task.FromResult(new HttpResponseMessage(HttpStatusCode.OK)
        {
            Content = new StreamContent(new UnseekableBody(new byte[4 * 1024 * 1024 + 1])),
        }));
        using var http = PublicVideoSearch.CreateClient(handler);
        var error = await Assert.ThrowsAsync<PlaybackException>(() => new PublicVideoSearch(http).SearchAsync("test"));
        Assert.Equal("search_invalid_response", error.Code);
    }

    [Theory]
    [InlineData("test")]
    [InlineData("https://youtu.be/aaaaaaaaaa1")]
    public async Task PreservesCallerCancellationWhileWaitingForAResponse(string query)
    {
        var started = new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously);
        using var handler = new Fixture(async (_, token) =>
        {
            started.SetResult();
            await Task.Delay(Timeout.InfiniteTimeSpan, token);
            return Ok(Page());
        });
        using var http = PublicVideoSearch.CreateClient(handler);
        using var canceled = new CancellationTokenSource();
        var pending = new PublicVideoSearch(http).SearchAsync(query, canceled.Token);
        await started.Task.WaitAsync(TimeSpan.FromSeconds(5));
        canceled.Cancel();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => pending.WaitAsync(TimeSpan.FromSeconds(5)));
        Assert.Equal(1, handler.Requests);
    }

    [Fact]
    public async Task TransportTimeoutIsNotCallerCancellation()
    {
        using var handler = new Fixture((_, _) => throw new TaskCanceledException("private-provider-marker"));
        using var http = PublicVideoSearch.CreateClient(handler);
        var error = await Assert.ThrowsAsync<PlaybackException>(() => new PublicVideoSearch(http).SearchAsync("test"));
        Assert.Equal("search_timeout", error.Code);
        Assert.Null(error.InnerException);
    }

    private sealed class UnseekableBody(byte[] bytes) : MemoryStream(bytes)
    {
        public override bool CanSeek => false;
    }

    private static string Video(string id, string title, string? duration = null) =>
        JsonSerializer.Serialize(new { videoRenderer = new
        {
            videoId = id,
            title = new { simpleText = title },
            longBylineText = new { runs = new[] { new { text = "Fixture channel", navigationEndpoint = new { browseEndpoint = new { browseId = "UCabcdefghijklmnopqrstuv" } } } } },
            lengthText = duration is null ? null : new { simpleText = duration },
        } });

    private static string Page(params string[] items) => """
        {"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{"contents":[
        {"itemSectionRenderer":{"contents":[ITEMS]}},
        {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"fixture-cursor"}}}}
        ]}}}}}
        """.Replace("ITEMS", string.Join(',', items), StringComparison.Ordinal);

    private static HttpResponseMessage WatchPage(string id) => new(HttpStatusCode.OK)
    {
        Content = new StringContent($$$"""
            <html><script>var ytInitialPlayerResponse = {"videoDetails":{"videoId":"{{{id}}}","title":"Exact title","author":"Exact channel","lengthSeconds":"3723"}}; var other = {};</script></html>
            """, System.Text.Encoding.UTF8, "text/html"),
    };

    private static HttpResponseMessage Ok(string body) => new(HttpStatusCode.OK) { Content = new StringContent(body) };

    private sealed class Fixture(Func<HttpRequestMessage, CancellationToken, Task<HttpResponseMessage>> send) : HttpMessageHandler
    {
        internal int Requests { get; private set; }

        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
        {
            Requests++;
            return send(request, cancellationToken);
        }
    }
}
