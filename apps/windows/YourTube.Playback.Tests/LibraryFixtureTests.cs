using System.Net;
using System.Text.Json;
using Xunit;
using YourTube.Playback;
namespace YourTube.Playback.Tests;

public sealed class LibraryFixtureTests
{
    [Fact]
    public async Task TerminalHeadWithNoContentLengthContributesATimingSample()
    {
        var timing = PlaybackTiming.StartForStartup();
        using var transport = new PublicTransport(new Handler(_ => new(HttpStatusCode.OK) { Content = new UnknownLengthContent() }));
        using var http = new HttpClient(transport);
        await transport.DiscoverAsync("jNQXAC9IVRw", timing, CancellationToken.None, async () =>
        {
            using var response = await http.SendAsync(new(HttpMethod.Head, ResolverTests.Url("no-length")));
            Assert.Null(response.Content.Headers.ContentLength);
            return true;
        });
        var diagnostics = Assert.IsType<StreamReachabilityDiagnostics>(timing.ReadStartup()!.Discovery.ReachabilityDiagnostics);
        Assert.Equal(1, diagnostics.SizeRequests);
        Assert.NotNull(diagnostics.MedianCheckMs);
        Assert.Equal(diagnostics.MedianCheckMs, diagnostics.SlowestCheckMs);
    }

    private sealed class UnknownLengthContent : HttpContent
    {
        protected override bool TryComputeLength(out long length) { length = 0; return false; }
        protected override Task SerializeToStreamAsync(Stream stream, TransportContext? context) => Task.CompletedTask;
    }

    // Synthetic public-shaped provider fixtures; never captured authenticated responses.
    [Theory]
    [InlineData("healthy")]
    [InlineData("missing-variant")]
    [InlineData("wrong-content-range")]
    [InlineData("missing-preferred-audio")]
    [InlineData("truncated-preferred-audio")]
    [InlineData("denied-preferred-audio")]
    [InlineData("healthy-preferred-audio")]
    [InlineData("invalid-preferred-audio-range")]
    [InlineData("unsafe-preferred-audio-redirect")]
    public async Task DirectPlaybackUsesValidatedMediaRangesWithoutTailProbes(string scenario)
    {
        const string id = "jNQXAC9IVRw";
        var mediaByName = new Dictionary<string, byte[]>
        {
            ["low"] = [..IndexTests.Header(), ..new byte[100]],
            ["high"] = [..IndexTests.Header(), ..new byte[100]],
            ["audio"] = [..IndexTests.Header(true), ..new byte[100]],
            ["preferred-audio"] = [..IndexTests.Header(true), ..new byte[100]],
            ["unused-audio"] = [..IndexTests.Header(true), ..new byte[100]]
        };
        const int prefix = 16 * 1024, firstOffset = 20_000;
        int preferredLastByte = 0;
        if (scenario is "truncated-preferred-audio" or "denied-preferred-audio")
        {
            byte[] header = IndexTests.Header(true);
            System.Buffers.Binary.BinaryPrimitives.WriteUInt32BigEndian(header.AsSpan(header.Length - 20), firstOffset);
            preferredLastByte = header.Length + firstOffset + 100 - 1;
            mediaByName["preferred-audio"] = new byte[64 * 1024];
            header.CopyTo(mediaByName["preferred-audio"], 0);
        }
        var tracks = new[] { ("low", 134, 360, 640, 800_000), ("high", 137, 1080, 1920, 3_000_000),
                ("audio", 140, 0, 0, 128_000), ("preferred-audio", 141, 0, 0, 96_000), ("unused-audio", 139, 0, 0, 64_000) }
            .Select(t => new { itag = t.Item2, url = ResolverTests.Url(t.Item1).AbsoluteUri,
                mimeType = t.Item3 == 0 ? "audio/mp4; codecs=\"mp4a.40.2\"" : "video/mp4; codecs=\"avc1.64001f\"",
                height = t.Item3, width = t.Item4, bitrate = t.Item5, contentLength = mediaByName[t.Item1].Length.ToString(), qualityLabel = $"{t.Item3}p",
                audioTrack = t.Item1 == "preferred-audio" ? new { audioIsDefault = true } : null });
        var audioScenario = scenario.Contains("preferred-audio", StringComparison.Ordinal);
        var player = JsonSerializer.Serialize(new { playabilityStatus = new { status = "OK" },
            videoDetails = new { videoId = id, title = "Fixture", author = "Author", lengthSeconds = "1" },
            streamingData = new { adaptiveFormats = audioScenario ? tracks : tracks.Take(3), hlsManifestUrl = "https://www.youtube.com/unused/manifest.m3u8" } },
            new JsonSerializerOptions { DefaultIgnoreCondition = System.Text.Json.Serialization.JsonIgnoreCondition.WhenWritingNull });
        var requests = new System.Collections.Concurrent.ConcurrentQueue<string>();
        using var resolver = new PlaybackResolver(new Handler(r =>
        {
            var uri = r.RequestUri!;
            if (uri.AbsolutePath == "/sw.js_data") return new(HttpStatusCode.OK) { Content = new StringContent("[[null,null,[[[null,null,null,null,null,null,null,null,null,null,null,null,null,\"fixture-visitor\"]]]]]") };
            if (uri.AbsolutePath == "/youtubei/v1/player")
            {
                requests.Enqueue("player");
                return new(HttpStatusCode.OK) { Content = new StringContent(player) };
            }
            if (!PublicTransport.IsCdn(uri)) return new(HttpStatusCode.NotFound);
            var fields = uri.Query.TrimStart('?').Split('&');
            var name = fields.Single(x => x.StartsWith("id=", StringComparison.Ordinal))[3..];
            var source = mediaByName[name];
            if (r.Method == HttpMethod.Get && scenario is ("truncated-preferred-audio" or "denied-preferred-audio") && name == "preferred-audio" &&
                fields.Contains($"range={preferredLastByte}-{preferredLastByte}"))
            {
                requests.Enqueue("preferred-audio-end");
                return new(scenario == "denied-preferred-audio" ? HttpStatusCode.Forbidden : HttpStatusCode.RequestedRangeNotSatisfiable);
            }
            var prefixSize = Math.Min(prefix, source.Length);
            if (r.Method != HttpMethod.Get || !fields.Contains($"range=0-{prefixSize - 1}"))
            {
                requests.Enqueue("unusable-probe");
                return new(HttpStatusCode.Forbidden);
            }
            requests.Enqueue(name);
            if (name == "high" && scenario == "missing-variant") return new(HttpStatusCode.NotFound);
            if (name == "preferred-audio" && scenario == "missing-preferred-audio") return new(HttpStatusCode.NotFound);
            if (name == "preferred-audio" && scenario == "unsafe-preferred-audio-redirect")
                return new(HttpStatusCode.Redirect) { Headers = { Location = ResolverTests.Url("audio") } };
            if ((name, scenario) is ("high", "wrong-content-range") or ("preferred-audio", "invalid-preferred-audio-range"))
            {
                var bad = new HttpResponseMessage(HttpStatusCode.PartialContent) { Content = new ByteArrayContent(source) };
                bad.Content.Headers.ContentRange = new(0, source.Length - 1, source.Length + 1);
                return bad;
            }
            return new(HttpStatusCode.OK) { Content = new ByteArrayContent(source[..prefixSize]) };
        }));
        var timing = PlaybackTiming.StartForStartup();
        if (scenario is "wrong-content-range" or "invalid-preferred-audio-range" or "unsafe-preferred-audio-redirect")
        {
            var error = await Assert.ThrowsAsync<PlaybackException>(() => resolver.ResolveAsync(id, CancellationToken.None, timing));
            Assert.Equal(scenario == "unsafe-preferred-audio-redirect" ? "unsafe_resource" : "invalid_range", error.Code);
            Assert.Equal(audioScenario ? ["player", "low", "high", "preferred-audio"] : new[] { "player", "low", "high" }, requests);
            return;
        }
        var result = await resolver.ResolveAsync(id, CancellationToken.None, timing);
        Assert.Equal(scenario == "missing-variant" ? [360] : new[] { 360, 1080 }, result.Qualities.Select(q => q.Height));
        Assert.Equal(scenario switch
        {
            "missing-preferred-audio" => ["player", "low", "high", "preferred-audio", "audio"],
            "truncated-preferred-audio" or "denied-preferred-audio" => ["player", "low", "high", "preferred-audio", "preferred-audio-end", "audio"],
            "healthy-preferred-audio" => ["player", "low", "high", "preferred-audio"],
            _ => new[] { "player", "low", "high", "audio" }
        }, requests);
        if (audioScenario)
        {
            var manifest = System.Xml.Linq.XDocument.Parse(System.Text.Encoding.UTF8.GetString(result.Manifest));
            var ns = manifest.Root!.Name.Namespace;
            var selected = Assert.Single(manifest.Descendants(ns + "AdaptationSet")
                .Single(set => (string?)set.Attribute("contentType") == "audio").Elements(ns + "Representation"));
            Assert.Equal(scenario == "healthy-preferred-audio" ? 96_000 : 128_000, (int)selected.Attribute("bandwidth")!);
        }
        Assert.Null(timing.ReadStartup()!.Discovery.Durations[(int)StreamDiscoveryStep.Reachability]);
    }

    [Theory]
    [InlineData("covered", true)]
    [InlineData("confirmed-total", true)]
    [InlineData("confirmed-before-expansion", true)]
    [InlineData("covered-after-expansion", true)]
    [InlineData("end-after-expansion", true)]
    [InlineData("end-present", true)]
    [InlineData("end-404", true)]
    [InlineData("end-416", true)]
    [InlineData("end-403", true)]
    [InlineData("end-403-only-video", true)]
    [InlineData("prefix-403", true)]
    [InlineData("end-invalid-range", true)]
    [InlineData("end-unsafe-redirect", true)]
    [InlineData("end-present", false)]
    public async Task IndexedMediaEndIsProvedOnlyWhenDirectPrefixLeavesItUnconfirmed(string scenario, bool direct)
    {
        const string id = "jNQXAC9IVRw";
        const int prefix = 16 * 1024, expandedPrefix = 1024 * 1024;
        byte[] header = IndexTests.Header();
        bool expand = scenario is "confirmed-before-expansion" or "covered-after-expansion" or "end-after-expansion";
        if (expand) header = [..header[..16], ..IndexTests.Box("free", new byte[prefix]), ..header[16..]];
        int offset = scenario switch
        {
            "covered" or "covered-after-expansion" => 0,
            "confirmed-before-expansion" or "end-after-expansion" => expandedPrefix,
            _ => 20_000
        };
        System.Buffers.Binary.BinaryPrimitives.WriteUInt32BigEndian(header.AsSpan(header.Length - 20), (uint)offset);
        int lastMediaByte = header.Length + offset + 100 - 1;
        var large = new byte[expand ? expandedPrefix + 64 * 1024 : 64 * 1024];
        header.CopyTo(large, 0);
        byte[] low = [..IndexTests.Header(), ..new byte[100]], audio = [..IndexTests.Header(true), ..new byte[100]];
        var sources = new Dictionary<string, byte[]> { ["low"] = low, ["high"] = large, ["audio"] = audio };
        var formats = new[] { ("low", 134, 360, 640, 800_000), ("high", 137, 1080, 1920, 3_000_000), ("audio", 140, 0, 0, 128_000) }
            .Where(t => scenario != "end-403-only-video" || t.Item1 != "low")
            .Select(t => new { itag = t.Item2, url = ResolverTests.Url(t.Item1).AbsoluteUri,
                mimeType = t.Item3 == 0 ? "audio/mp4; codecs=\"mp4a.40.2\"" : "video/mp4; codecs=\"avc1.64001f\"",
                height = t.Item3, width = t.Item4, bitrate = t.Item5, contentLength = sources[t.Item1].Length.ToString(), qualityLabel = $"{t.Item3}p" });
        var player = JsonSerializer.Serialize(new { playabilityStatus = new { status = "OK" },
            videoDetails = new { videoId = id, title = "Fixture", author = "Author", lengthSeconds = "1" },
            streamingData = new { adaptiveFormats = formats } });
        var leading = new System.Collections.Concurrent.ConcurrentQueue<(string, int, int)>();
        var tails = new System.Collections.Concurrent.ConcurrentQueue<string>();
        using var resolver = new PlaybackResolver(new Handler(r =>
        {
            var uri = r.RequestUri!;
            if (uri.AbsolutePath == "/sw.js_data") return new(HttpStatusCode.OK) { Content = new StringContent("[[null,null,[[[null,null,null,null,null,null,null,null,null,null,null,null,null,\"fixture-visitor\"]]]]]") };
            if (uri.AbsolutePath == "/youtubei/v1/player") return new(HttpStatusCode.OK) { Content = new StringContent(player) };
            if (!PublicTransport.IsCdn(uri) || r.Method != HttpMethod.Get || r.Headers.Range is not null) return new(HttpStatusCode.Forbidden);
            var fields = uri.Query.TrimStart('?').Split('&');
            var name = fields.Single(x => x.StartsWith("id=", StringComparison.Ordinal))[3..];
            var range = fields.Single(x => x.StartsWith("range=", StringComparison.Ordinal))[6..].Split('-');
            int start = int.Parse(range[0]), end = int.Parse(range[1]);
            var source = sources[name];
            if (start == source.Length - 2 && end == source.Length - 1) tails.Enqueue(name);
            else leading.Enqueue((name, start, end));
            if (name == "high" && start == 0 && scenario == "prefix-403") return new(HttpStatusCode.Forbidden);
            if (name == "high" && start == lastMediaByte && end == start)
            {
                if (scenario is "end-403" or "end-403-only-video") return new(HttpStatusCode.Forbidden);
                if (scenario == "end-404") return new(HttpStatusCode.NotFound);
                if (scenario == "end-416") return new(HttpStatusCode.RequestedRangeNotSatisfiable);
                if (scenario == "end-unsafe-redirect") return new(HttpStatusCode.Found) { Headers = { Location = new UriBuilder(uri) { Host = "b.googlevideo.com", Query = uri.Query[1..].Replace($"range={start}-{end}", $"range={start - 1}-{end - 1}") }.Uri } };
            }
            var response = new HttpResponseMessage(HttpStatusCode.OK) { Content = new ByteArrayContent(source[start..(end + 1)]) };
            bool confirmTotal = start == 0 && end == prefix - 1 && scenario is ("confirmed-total" or "confirmed-before-expansion");
            bool invalidTotal = start == lastMediaByte && scenario == "end-invalid-range";
            if (name == "high" && (confirmTotal || invalidTotal))
            {
                response.StatusCode = HttpStatusCode.PartialContent;
                response.Content.Headers.ContentRange = new(start, end, source.Length + (invalidTotal ? 1 : 0));
            }
            return response;
        }), TimeProvider.System, useDirectTracks: direct);

        List<(string, int, int)> expected = [("low", 0, low.Length - 1), ("high", 0, prefix - 1)];
        if (scenario == "end-403-only-video") expected.RemoveAt(0);
        if (expand) expected.Add(("high", 0, expandedPrefix - 1));
        if (direct && scenario.StartsWith("end-", StringComparison.Ordinal)) expected.Add(("high", lastMediaByte, lastMediaByte));
        var timing = PlaybackTiming.StartForStartup();
        if (scenario is "end-invalid-range" or "end-unsafe-redirect")
        {
            var error = await Assert.ThrowsAsync<PlaybackException>(() => resolver.ResolveAsync(id));
            Assert.Equal(scenario == "end-invalid-range" ? "invalid_range" : "unsafe_resource", error.Code);
        }
        else if (scenario is "end-403-only-video" or "prefix-403")
        {
            var error = await Assert.ThrowsAsync<PlaybackException>(() => resolver.ResolveAsync(id, CancellationToken.None, timing));
            Assert.Equal("media_unavailable", error.Code);
            if (scenario == "end-403-only-video") expected.Add(("audio", 0, audio.Length - 1));
        }
        else
        {
            var result = await resolver.ResolveAsync(id, CancellationToken.None, timing);
            Assert.Equal(scenario is "end-403" or "end-404" or "end-416" ? [360] : new[] { 360, 1080 }, result.Qualities.Select(q => q.Height));
            if (scenario == "end-403")
            {
                var error = await Assert.ThrowsAsync<PlaybackException>(() => resolver.ReadResourceAsync(result, ResolverTests.Url("high"), 0, 1));
                Assert.Equal("unsafe_resource", error.Code);
            }
            expected.Add(("audio", 0, audio.Length - 1));
        }
        Assert.Equal(expected.ToArray(), leading.ToArray());
        Assert.Equal(direct ? [] : new[] { "audio", "high", "low" }, tails.Order());
        var observed = timing.ReadStartup()!.PreparationHttpError;
        if (scenario is "end-403" or "end-403-only-video" or "prefix-403" or "end-404" or "end-416")
            Assert.Equal(new PreparationHttpErrorSnapshot(scenario == "prefix-403" ? PlaybackTimingStage.PreparationPrefixHttpError :
                PlaybackTimingStage.PreparationIndexVerificationHttpError, scenario switch { "end-404" => 404, "end-416" => 416, _ => 403 }), observed);
        else Assert.Null(observed);
    }

    [Theory][InlineData(true, "complete")][InlineData(false, "complete")]
    [InlineData(true, "wrong_id")][InlineData(true, "invalid_duration")][InlineData(true, "missing_description")][InlineData(true, "empty_description")]
    [InlineData(true, "malformed_description")][InlineData(true, "expired_description")][InlineData(true, "missing_audio")]
    [InlineData(true, "unreachable")][InlineData(false, "unreachable")]
    public async Task ActualPinnedLibraryResolvesMetadataStreamsAndValidityRedirect(bool includeLength, string scenario)
    {
        byte[] full = [..IndexTests.Header(), ..new byte[100]];
        byte[] fullAudio = [..IndexTests.Header(true), ..new byte[100]];
        var video = ResolverTests.Url("video"); var audio = ResolverTests.Url("audio");
        var streams = new[] {
            new { itag=160, url=ResolverTests.Url("missing").AbsoluteUri, mimeType="video/mp4; codecs=\"avc1.64001f\"", bitrate=250000, contentLength=includeLength ? full.Length.ToString() : null, width=256, height=144, qualityLabel="144p" },
            new { itag=248, url=ResolverTests.Url("decoy-vp9").AbsoluteUri, mimeType="video/webm; codecs=\"vp9\"", bitrate=2000000, contentLength=includeLength ? full.Length.ToString() : null, width=1920, height=1080, qualityLabel="1080p" },
            new { itag=315, url=ResolverTests.Url("decoy-high").AbsoluteUri, mimeType="video/mp4; codecs=\"avc1.64001f\"", bitrate=5000000, contentLength=includeLength ? full.Length.ToString() : null, width=3840, height=2160, qualityLabel="2160p" },
            new { itag=18, url=ResolverTests.Url("decoy-muxed").AbsoluteUri, mimeType="video/mp4; codecs=\"avc1.64001f, mp4a.40.2\"", bitrate=1000000, contentLength=includeLength ? full.Length.ToString() : null, width=640, height=360, qualityLabel="360p" },
            new { itag=134, url=video.AbsoluteUri, mimeType="video/mp4; codecs=\"avc1.64001f\"", bitrate=1000000, contentLength=includeLength ? full.Length.ToString() : null, width=640, height=360, qualityLabel="360p" },
            new { itag=140, url=audio.AbsoluteUri, mimeType="audio/mp4; codecs=\"mp4a.40.2\"", bitrate=128000, contentLength=includeLength ? fullAudio.Length.ToString() : null, width=0, height=0, qualityLabel="" }
        };
        string Player(string id, string duration, string? description) => JsonSerializer.Serialize(new { playabilityStatus = new { status="OK" }, videoDetails = new { videoId=id, title="Synthetic fixture title", author="Fixture author", channelId="UCaaaaaaaaaaaaaaaaaaaaaa", lengthSeconds=duration, shortDescription=description }, microformat = new { playerMicroformatRenderer = new { uploadDate="2020-01-01" } }, streamingData = new { adaptiveFormats=scenario switch { "missing_audio" => streams[1..^1], "unreachable" => streams, _ => streams[1..] } } });
        var watchPlayer = Player("jNQXAC9IVRw", "1", "Fixture description");
        var streamPlayer = Player(scenario == "wrong_id" ? "abcdefghijk" : "jNQXAC9IVRw", scenario == "invalid_duration" ? "0" : "1",
            scenario switch { "missing_description" or "expired_description" => null, "empty_description" => "", _ => "Fixture description" });
        if (scenario == "malformed_description") streamPlayer = streamPlayer.Replace("Fixture description", "\\uD800", StringComparison.Ordinal);
        if (scenario is "complete" or "invalid_duration")
            streamPlayer = streamPlayer[..^1] + ",\"storyboards\":{\"playerStoryboardSpecRenderer\":{\"spec\":\"https://i.ytimg.com/sb/jNQXAC9IVRw/storyboard3_L$L/$N.jpg?sqp=fixture|80#45#3#2#2#5000#M$M#rs$test\"}}}";
        if (scenario is "complete" or "invalid_duration")
            streamPlayer = streamPlayer[..^1] + """
                ,"captions":{"playerCaptionsTracklistRenderer":{"captionTracks":[
                    {"name":{"simpleText":"English"},"languageCode":"en","baseUrl":"https://www.youtube.com/api/timedtext?v=jNQXAC9IVRw&lang=en&sig=synthetic"},
                    {"name":{"runs":[{"text":"English"},{"text":" (auto-generated)"}]},"languageCode":"en","kind":"asr","baseUrl":"https://www.youtube.com/api/timedtext?v=jNQXAC9IVRw&lang=en&kind=asr"},
                    {"name":{"simpleText":"Wrong video"},"languageCode":"en","baseUrl":"https://www.youtube.com/api/timedtext?v=abcdefghijk&lang=en"}
                ]}}}
                """;
        var clock = new FixtureClock();
        var timing = PlaybackTiming.StartForStartup();
        int heads=0, tails=0, redirects=0, decoyRequests=0, watches=0, sheets=0, captions=0;
        CancellationTokenSource? cancelSheetOnDispatch = null;
        var probeSnapshots = new List<StreamDiscoverySnapshot>();
        var handler = new Handler(r => {
            var u = r.RequestUri!;
            if (u.Host == "i.ytimg.com")
            {
                Interlocked.Increment(ref sheets);
                Assert.Equal(HttpMethod.Get, r.Method);
                Assert.Equal("/sb/jNQXAC9IVRw/storyboard3_L0/M0.jpg", u.AbsolutePath);
                Assert.Equal("?sqp=fixture&sigh=rs$test", u.Query);
                Assert.Null(r.Headers.Authorization);
                Assert.False(r.Headers.Contains("Cookie"));
                cancelSheetOnDispatch?.Cancel();
                return StoryboardTests.ImageResponse();
            }
            if (u.Host == "www.youtube.com")
            {
                Assert.Null(r.Headers.Authorization);
                if (u.AbsolutePath == "/api/timedtext")
                {
                    int captionNumber = Interlocked.Increment(ref captions);
                    Assert.Equal(HttpMethod.Get, r.Method);
                    Assert.False(r.Headers.Contains("Cookie"));
                    Assert.Equal(captionNumber == 1 ? "?v=jNQXAC9IVRw&lang=en&sig=synthetic&format=3&fmt=3" :
                        "?v=jNQXAC9IVRw&lang=en&kind=asr&format=3&fmt=3", u.Query);
                    return new(HttpStatusCode.OK) { Content = new StringContent("""
                        <timedtext format="3"><head/><body><p t="100" d="500"><s>Hello &amp; welcome</s><s> back</s></p></body></timedtext>
                        """) };
                }
                if (u.AbsolutePath == "/watch") { Interlocked.Increment(ref watches); if (scenario == "expired_description") clock.Now = DateTimeOffset.MaxValue; return new(HttpStatusCode.OK) { Content = new StringContent("<html><head><meta property=\"og:url\" content=\"https://www.youtube.com/watch?v=jNQXAC9IVRw\"></head><body><div id=\"player\"></div><script>var ytInitialPlayerResponse = " + watchPlayer + ";</script></body></html>") }; }
                if (u.AbsolutePath == "/sw.js_data") return new(HttpStatusCode.OK) { Content = new StringContent("[[null,null,[[[null,null,null,null,null,null,null,null,null,null,null,null,null,\"fixture-visitor\"]]]]]") };
                if (u.AbsolutePath == "/youtubei/v1/player")
                {
                    Assert.Equal(StreamDiscoveryStep.StreamList, timing.ReadStartup()!.Discovery.Current);
                    return new(HttpStatusCode.OK) { Content = new StringContent(streamPlayer) };
                }
                return new(HttpStatusCode.NotFound);
            }
            Assert.True(PublicTransport.IsCdn(u)); Assert.Null(r.Headers.Authorization); Assert.False(r.Headers.Contains("Cookie"));
            var live = timing.ReadStartup()!;
            if (live.Completed == 0)
            {
                Assert.Equal(StreamDiscoveryStep.Reachability, live.Discovery.Current);
                lock (probeSnapshots) probeSnapshots.Add(live.Discovery);
            }
            else Assert.Null(live.Discovery.Current); // DASH index reads are not discovery.
            if (u.Query.Contains("id=decoy-", StringComparison.Ordinal))
            {
                Interlocked.Increment(ref decoyRequests);
                return new(HttpStatusCode.NotFound);
            }
            if (u.Query.Contains("id=missing", StringComparison.Ordinal)) return new(HttpStatusCode.NotFound);
            var source = u.Query.Contains("id=audio", StringComparison.Ordinal) ? fullAudio : full;
            if (r.Method == HttpMethod.Head) { Interlocked.Increment(ref heads); var h = new HttpResponseMessage(HttpStatusCode.OK); h.Content.Headers.ContentLength=source.Length; return h; }
            if (u.Host == "a.googlevideo.com") { Interlocked.Increment(ref redirects); var redirect = new HttpResponseMessage(HttpStatusCode.Found); redirect.Headers.Location = new UriBuilder(u) { Host="b.googlevideo.com" }.Uri; return redirect; }
            var range = u.Query.TrimStart('?').Split('&').Single(p => p.StartsWith("range=", StringComparison.Ordinal))[6..].Split('-');
            int start=int.Parse(range[0]), end=int.Parse(range[1]); if (end==source.Length-1 && start==source.Length-2) Interlocked.Increment(ref tails);
            return new(HttpStatusCode.OK) { Content = new ByteArrayContent(source[start..(end+1)]) };
        });
        using var resolver = new PlaybackResolver(handler, TimeProvider.System, useDirectTracks: !includeLength);
        PlaybackMedia? media = null; string? error = null;
        try { media = await resolver.ResolveAsync("jNQXAC9IVRw", CancellationToken.None, timing); } catch (PlaybackException e) { error=e.Code; timing.FailStartup(); }
        var discovery = Assert.IsType<PlaybackStartupSnapshot>(timing.ReadStartup()).Discovery;
        Assert.NotNull(discovery.Durations[0]);
        if (scenario == "missing_audio")
        {
            Assert.Null(media); Assert.Equal("unsupported_media", error);
            Assert.True(timing.ReadStartup() is { Completed: 0, Failed: true });
            Assert.Equal(StreamDiscoveryStep.Compatibility, discovery.Current);
            Assert.All(discovery.Durations, duration => Assert.NotNull(duration));
            return;
        }
        if (scenario == "wrong_id")
        {
            Assert.Null(media); Assert.Equal("unavailable", error);
            Assert.Equal(0, watches + tails + redirects + heads + decoyRequests);
            Assert.Equal(StreamDiscoveryStep.StreamList, discovery.Current);
            Assert.Null(discovery.Durations[1]);
            Assert.Null(discovery.Durations[2]);
            return;
        }
        Assert.True(media is not null, "Pinned library fixture resolution failed: " + (error ?? "unknown"));
        Assert.Null(discovery.Current);
        Assert.All(discovery.Durations, duration => Assert.NotNull(duration));
        if (scenario is "complete" or "unreachable")
        {
            int total = scenario == "unreachable" ? 3 : 2;
            int[] expected = includeLength ? [0, 0, 1, 1] : [0, 0, 0, 1, 1, 1];
            if (total == 3) expected = [0, .. expected.Select(n => n + 1)];
            if (!includeLength)
                Assert.Equal(expected.Select(n => (StreamCheckProgress?)new StreamCheckProgress(n, total)), probeSnapshots.Select(s => s.ReachabilityProgress));
            else
                Assert.Equal(expected.Length, probeSnapshots.Count); // No duplicate probes or redirect hops.
            Assert.Equal(new StreamCheckProgress(total, total), discovery.ReachabilityProgress);
            var diagnostics = Assert.IsType<StreamReachabilityDiagnostics>(discovery.ReachabilityDiagnostics);
            Assert.Equal(includeLength ? total : 2, diagnostics.TailRequests);
            Assert.Equal(includeLength ? 0 : total, diagnostics.SizeRequests);
            Assert.Equal(2, diagnostics.RedirectHops); // Excludes the two later index-read redirects.
            Assert.Equal(0, diagnostics.ProbeRetries + diagnostics.PlayerRetries + diagnostics.OtherRequests);
            if (!includeLength)
            {
                Assert.Equal(ReachabilityMode.Sequential, diagnostics.Mode);
                Assert.Equal(ReachabilityFallback.MissingLength, diagnostics.Fallback);
                Assert.Equal(1, diagnostics.PeakInFlight);
            }
        }
        Assert.Equal(scenario == "invalid_duration" ? 1 : 0, watches);
        Assert.Equal("Synthetic fixture title", media!.Title); Assert.Equal("Fixture author", media.Author);
        bool missing = scenario is "missing_description" or "malformed_description" or "expired_description";
        Assert.Equal(missing || scenario == "empty_description" ? "" : "Fixture description", media.Description);
        Assert.Single(media.Qualities); Assert.Equal(2, tails); Assert.Equal(4, redirects); Assert.Equal(includeLength ? 0 : 2, heads);
        var captionTracks = resolver.GetCaptionTracks(media);
        Assert.Equal(0, captions);
        if (scenario is "complete" or "invalid_duration")
        {
            Assert.Collection(captionTracks,
                track => { Assert.Equal("English", track.Name); Assert.Equal("en", track.LanguageCode); Assert.False(track.IsAutomatic); },
                track => { Assert.Equal("English (auto-generated)", track.Name); Assert.Equal("en", track.LanguageCode); Assert.True(track.IsAutomatic); });
            var projected = resolver.ForQuality(media, 360);
            Assert.Same(captionTracks[0], resolver.GetCaptionTracks(projected)[0]);
            var timeline = await resolver.GetCaptionCuesAsync(projected, captionTracks[0], CancellationToken.None);
            Assert.NotNull(timeline);
            Assert.Null(timeline.TextAt(TimeSpan.FromMilliseconds(99)));
            Assert.Equal("Hello & welcome back", timeline.TextAt(TimeSpan.FromMilliseconds(100)));
            Assert.Null(timeline.TextAt(TimeSpan.FromMilliseconds(600)));
            Assert.NotNull(await resolver.GetCaptionCuesAsync(media, captionTracks[1], CancellationToken.None));
            Assert.Equal(2, captions);
        }
        else Assert.Empty(captionTracks);
        var storyboard = await resolver.GetStoryboardAsync(media, CancellationToken.None);
        Assert.Equal(0, sheets);
        if (scenario is "complete" or "invalid_duration")
        {
            Assert.NotNull(storyboard);
            Assert.Same(storyboard, await resolver.GetStoryboardAsync(resolver.ForQuality(media, 360), CancellationToken.None));
            Assert.Null(await resolver.GetStoryboardSheetAsync(storyboard, 1, CancellationToken.None));
            using var other = new PlaybackResolver(new Handler(_ => throw new InvalidOperationException()));
            Assert.Null(await other.GetStoryboardAsync(media, CancellationToken.None));
            Assert.Null(await other.GetStoryboardSheetAsync(storyboard, 0, CancellationToken.None));
            Assert.Equal(StoryboardTests.Jpeg, await resolver.GetStoryboardSheetAsync(storyboard, 0, CancellationToken.None));
            Assert.Equal(1, sheets);
            using var sheetCancellation = new CancellationTokenSource();
            cancelSheetOnDispatch = sheetCancellation;
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => resolver.GetStoryboardSheetAsync(storyboard, 0, sheetCancellation.Token));
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => resolver.GetStoryboardSheetAsync(storyboard, 0, sheetCancellation.Token));
            Assert.Equal(2, sheets); // No publication after cancellation and no pre-canceled dispatch.
            cancelSheetOnDispatch = null;
        }
        else Assert.Null(storyboard);
        // The existing filter leaves unrewritable JSON untouched. Invalid optional
        // text must not make resolution fail or relax final codec selection.
        if (scenario != "malformed_description") Assert.Equal(0, decoyRequests);
        int beforeDeferred = watches;
        using var canceled = new CancellationTokenSource();
        canceled.Cancel();
        Assert.Null(await resolver.GetDeferredDescriptionAsync(media, canceled.Token));
        Assert.Equal(beforeDeferred, watches);
        var description = await resolver.GetDeferredDescriptionAsync(media, CancellationToken.None, clock);
        Assert.Equal(missing && scenario != "expired_description" ? "Fixture description" : null, description);
        Assert.Equal(beforeDeferred + (missing ? 1 : 0), watches);
        if (scenario == "expired_description")
        {
            Assert.Null(await resolver.GetDeferredDescriptionAsync(media, CancellationToken.None, clock));
            Assert.Equal(beforeDeferred + 1, watches);
        }
    }

    private sealed class FixtureClock : TimeProvider
    {
        internal DateTimeOffset Now { get; set; } = DateTimeOffset.UtcNow;
        public override DateTimeOffset GetUtcNow() => Now;
    }
}
