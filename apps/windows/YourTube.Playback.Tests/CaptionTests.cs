using System.Net;
using System.Text;
using System.Text.Json;
using Xunit;

namespace YourTube.Playback.Tests;

public sealed class CaptionTests
{
    private const string Id = "jNQXAC9IVRw";
    private const string Target = "https://www.youtube.com/api/timedtext?v=" + Id;
    private const string Valid = "<timedtext><body><p t='0' d='1000'>Caption</p></body></timedtext>";

    [Theory]
    [InlineData("http://www.youtube.com/api/timedtext?v=" + Id)]
    [InlineData("https://www.youtube.com.example.org/api/timedtext?v=" + Id)]
    [InlineData("https://name@www.youtube.com/api/timedtext?v=" + Id)]
    [InlineData("https://@www.youtube.com/api/timedtext?v=" + Id)]
    [InlineData("https://www.youtube.com:444/api/timedtext?v=" + Id)]
    [InlineData("https://www.youtube.com/extra/../api/timedtext?v=" + Id)]
    [InlineData("https://www.youtube.com/api/%74imedtext?v=" + Id)]
    [InlineData("https://www.youtube.com/api/timedtext/?v=" + Id)]
    [InlineData("https://www.youtube.com/api/timedtext?lang=en")]
    [InlineData("https://www.youtube.com/api/timedtext?v=abcdefghijk")]
    [InlineData(Target + "&%76=abcdefghijk")]
    [InlineData(Target + "&V=abcdefghijk")]
    [InlineData(Target + "&expire=999999999999")]
    [InlineData(Target + "&lang=en;v=abcdefghijk")]
    [InlineData(Target + "#fragment")]
    public void RejectsUnsafeCaptionTargets(string address) => Assert.False(CaptionProvider.TryTarget(address, Id, out _, out _));

    [Fact]
    public void OverwritesFormatParametersAndRetainsSignedFields()
    {
        Assert.True(CaptionProvider.TryTarget(Target + "&formats=other&fmt=vtt&signature=a%2Fb&format=foo&expire=300", Id, out var target, out var expiry));
        Assert.Equal("?v=" + Id + "&formats=other&signature=a%2Fb&expire=300&format=3&fmt=3", target.Query);
        Assert.Equal(DateTimeOffset.FromUnixTimeSeconds(300), expiry);
    }

    [Fact]
    public async Task LatestPlayerResponseCannotReuseTracksFromAnEarlierResponse()
    {
        const string details = "\"playabilityStatus\":{\"status\":\"OK\"},\"videoDetails\":{\"videoId\":\"" + Id + "\"}";
        int calls = 0;
        using var network = new Handler(_ => Text(++calls == 1
            ? "{" + details + ",\"captions\":{\"playerCaptionsTracklistRenderer\":{\"captionTracks\":[{\"languageCode\":\"en\",\"baseUrl\":\"" + Target + "\"}]}}}"
            : "{" + details + "}"));
        using var transport = new PublicTransport(network);
        using var http = new HttpClient(transport);
        var captured = await transport.DiscoverAsync(Id, null, CancellationToken.None, async () =>
        {
            for (int i = 0; i < 2; i++)
            {
                using var response = await http.PostAsync("https://www.youtube.com/youtubei/v1/player", new StringContent("{}"));
                Assert.Equal(HttpStatusCode.OK, response.StatusCode);
            }
            return true;
        });
        Assert.Equal(2, calls);
        Assert.Empty(captured.CaptionTracks);
    }

    [Fact]
    public async Task TextPreservesBreaksAndPreviousCueResumesAfterOverlap()
    {
        using var fixture = new Fixture(_ => Text("""
            <timedtext><head/><body>
              <p t='200' d='100'><s>Overlapping</s><br/><s>caption</s></p>
              <p t='100' d='300'><s>First</s> <s>caption</s></p>
              <p t='-20' d='500'>Negative</p><p t='250' d='NaN'>NaN</p>
              <p t='250' d='0'>Zero</p><p t='9e999' d='500'>Overflow</p><p t='250'>No duration</p>
              <p t='450.5' d='50'>Later</p>
            </body></timedtext>
            """));
        var (media, track) = await fixture.MakeAsync();
        var timeline = await fixture.Resolver.GetCaptionCuesAsync(media, track, CancellationToken.None);
        Assert.NotNull(timeline);
        Assert.Null(timeline.TextAt(TimeSpan.FromMilliseconds(99)));
        Assert.Equal("First caption", timeline.TextAt(TimeSpan.FromMilliseconds(100)));
        Assert.Equal("Overlapping\ncaption", timeline.TextAt(TimeSpan.FromMilliseconds(200)));
        Assert.Equal("First caption", timeline.TextAt(TimeSpan.FromMilliseconds(300)));
        Assert.Null(timeline.TextAt(TimeSpan.FromMilliseconds(400)));
        Assert.Null(timeline.TextAt(TimeSpan.FromMilliseconds(450)));
        Assert.Equal("Later", timeline.TextAt(TimeSpan.FromMilliseconds(450.5)));
    }

    [Theory]
    [InlineData("", HttpStatusCode.OK)]
    [InlineData("<timedtext><body><p t='0' d='-9'>Invalid</p></body></timedtext>", HttpStatusCode.OK)]
    [InlineData("<!DOCTYPE timedtext [<!ENTITY x 'no'>]><timedtext><body><p t='0' d='10'>&x;</p></body></timedtext>", HttpStatusCode.OK)]
    [InlineData("<timedtext><body><p t='0' d='10'>Bad XML</body></timedtext>", HttpStatusCode.OK)]
    [InlineData("<html><body><p t='0' d='10'>Not captions</p></body></html>", HttpStatusCode.OK)]
    [InlineData(Valid, HttpStatusCode.Forbidden)]
    [InlineData(Valid, HttpStatusCode.Found)]
    public async Task ProviderFailureDoesNotWithdrawMediaOrTracks(string body, HttpStatusCode status)
    {
        using var fixture = new Fixture(_ =>
        {
            var result = Text(body);
            result.StatusCode = status;
            if (status == HttpStatusCode.Found) result.Headers.Location = new Uri(Target + "&redirect=1");
            return result;
        });
        var (media, track) = await fixture.MakeAsync();
        Assert.Null(await fixture.Resolver.GetCaptionCuesAsync(media, track, CancellationToken.None));
        Assert.Equal(1, fixture.Requests);
        Assert.Same(track, Assert.Single(fixture.Resolver.GetCaptionTracks(media)));
        Assert.Single(fixture.Resolver.ForQuality(media, 360).Qualities);
    }

    [Theory]
    [InlineData(true)]
    [InlineData(false)]
    public async Task CapsUnknownLengthResponseBytesAndCueCount(bool oversizedBody)
    {
        using var fixture = new Fixture(_ => new(HttpStatusCode.OK)
        {
            Content = new UnknownLengthContent(new MemoryStream(Encoding.UTF8.GetBytes(oversizedBody
                ? Valid + new string(' ', 4 * 1024 * 1024)
                : "<timedtext><body>" + string.Concat(Enumerable.Repeat("<p t='0' d='1'>x</p>", 50_001)) + "</body></timedtext>")))
        });
        var (media, track) = await fixture.MakeAsync();
        Assert.Null(await fixture.Resolver.GetCaptionCuesAsync(media, track, CancellationToken.None));
    }

    [Fact]
    public async Task RequiresExactOwnedTrackAndMediaEvenForTheSameVideo()
    {
        using var fixture = new Fixture(_ => Text(Valid));
        using var foreignResolver = new Fixture(_ => Text(Valid));
        var (media, track) = await fixture.MakeAsync();
        var (otherAttempt, otherTrack) = await fixture.MakeAsync();
        Assert.Empty(foreignResolver.Resolver.GetCaptionTracks(media));
        Assert.Null(await foreignResolver.Resolver.GetCaptionCuesAsync(media, track, CancellationToken.None));
        Assert.Null(await fixture.Resolver.GetCaptionCuesAsync(media, otherTrack, CancellationToken.None));
        Assert.Null(await fixture.Resolver.GetCaptionCuesAsync(otherAttempt, track, CancellationToken.None));
        var copy = new PlaybackMedia(media.VideoId, media.Title, media.Author, media.Description, media.Duration, media.ExpiresAt, media.Manifest, media.ManifestUri, media.Qualities);
        Assert.Null(await fixture.Resolver.GetCaptionCuesAsync(copy, track, CancellationToken.None));
        Assert.Equal(0, fixture.Requests + foreignResolver.Requests);
    }

    [Fact]
    public async Task StaleSignedCaptionIsRejectedBeforeDispatchAndAfterInFlightExpiry()
    {
        var clock = new FixtureClock();
        using var fixture = new Fixture(_ => { clock.Now = clock.Now.AddMinutes(2); return Text(Valid); }, clock);
        var (media, track) = await fixture.MakeAsync(clock.Now.AddMinutes(1));
        Assert.Null(await fixture.Resolver.GetCaptionCuesAsync(media, track, CancellationToken.None));
        Assert.Null(await fixture.Resolver.GetCaptionCuesAsync(media, track, CancellationToken.None));
        Assert.Equal(1, fixture.Requests);
        Assert.Single(fixture.Resolver.GetCaptionTracks(media)); // Caption expiry is not media expiry.
    }

    [Fact]
    public async Task LateCaptionResultCannotEscapeCancellation()
    {
        using var cancellation = new CancellationTokenSource();
        using var fixture = new Fixture(_ => { cancellation.Cancel(); return Text(Valid); });
        var (media, track) = await fixture.MakeAsync();
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => fixture.Resolver.GetCaptionCuesAsync(media, track, cancellation.Token));
        await Assert.ThrowsAnyAsync<OperationCanceledException>(() => fixture.Resolver.GetCaptionCuesAsync(media, track, cancellation.Token));
        Assert.Equal(1, fixture.Requests);
    }

    [Fact]
    public async Task OptionalDeadlineCancelsHeldBodyWithoutCancelingCaller()
    {
        using var fixture = new Fixture(_ => new(HttpStatusCode.OK) { Content = new UnknownLengthContent(new HeldStream()) });
        var (media, track) = await fixture.MakeAsync();
        using var caller = new CancellationTokenSource(TimeSpan.FromSeconds(12));
        Assert.Null(await fixture.Resolver.GetCaptionCuesAsync(media, track, caller.Token));
        Assert.False(caller.IsCancellationRequested);
        Assert.Equal(1, fixture.Requests);
    }

    private sealed class HeldStream : MemoryStream
    {
        public override async ValueTask<int> ReadAsync(Memory<byte> buffer, CancellationToken cancellationToken = default)
        {
            await Task.Delay(Timeout.InfiniteTimeSpan, cancellationToken);
            return 0;
        }
    }

    private static HttpResponseMessage Text(string body) => new(HttpStatusCode.OK) { Content = new StringContent(body) };
    private sealed class UnknownLengthContent(Stream stream) : StreamContent(stream)
    {
        protected override bool TryComputeLength(out long length) { length = 0; return false; }
    }
    private sealed class FixtureClock : TimeProvider
    {
        internal DateTimeOffset Now { get; set; } = DateTimeOffset.UtcNow;
        public override DateTimeOffset GetUtcNow() => Now;
    }

    private sealed class Fixture : IDisposable
    {
        internal int Requests { get; private set; }
        internal PlaybackResolver Resolver { get; }
        internal Fixture(Func<HttpRequestMessage, HttpResponseMessage> captions, TimeProvider? clock = null)
        {
            var media = new HttpMessageInvoker(ResolverTests.Network());
            Resolver = new PlaybackResolver(new CaptionHandler(this, captions, media), clock ?? TimeProvider.System);
        }
        internal async Task<(PlaybackMedia Media, CaptionTrack Track)> MakeAsync(DateTimeOffset? expiresAt = null)
        {
            var url = expiresAt is null ? Target : Target + "&expire=" + expiresAt.Value.ToUnixTimeSeconds();
            using var json = JsonDocument.Parse($$$$"""
                {"captions":{"playerCaptionsTracklistRenderer":{"captionTracks":[{"languageCode":"en","baseUrl":"{{{{url}}}}"}]}}}
                """);
            var tracks = CaptionProvider.ReadTracks(json.RootElement, Id);
            var media = await Resolver.AssembleAsync(Id, "", "", "", TimeSpan.FromSeconds(1), [ResolverTests.Track(), ResolverTests.Track(true)], captionTracks: tracks);
            return (media, Assert.Single(Resolver.GetCaptionTracks(media)));
        }
        public void Dispose() => Resolver.Dispose();

        private sealed class CaptionHandler(Fixture fixture, Func<HttpRequestMessage, HttpResponseMessage> captions, HttpMessageInvoker media) : HttpMessageHandler
        {
            protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken cancellationToken)
            {
                if (request.RequestUri!.AbsolutePath != "/api/timedtext") return media.SendAsync(request, cancellationToken);
                fixture.Requests++;
                Assert.Equal(HttpMethod.Get, request.Method);
                Assert.Null(request.Headers.Authorization);
                Assert.False(request.Headers.Contains("Cookie"));
                return Task.FromResult(captions(request));
            }
            protected override void Dispose(bool disposing) { if (disposing) media.Dispose(); base.Dispose(disposing); }
        }
    }
}
