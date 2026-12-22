using System.Collections.Concurrent;
using System.Net;
using System.Text.Json;
using Xunit;

namespace YourTube.Playback.Tests;

public sealed class ReachabilityConcurrencyTests
{
    private const string VideoId = "jNQXAC9IVRw";
    private static readonly TimeSpan Deadline = TimeSpan.FromSeconds(3);

    [Theory]
    [InlineData(28)]
    [InlineData(32)]
    [InlineData(129)]
    public async Task LibraryProbePathQueuesBeyondThirtyTwoAndRefillsBeforeTheFirstCheckFinishes(int streamCount)
    {
        using var fixture = new ProbeFixture(streamCount: streamCount);
        using var resolver = new PlaybackResolver(fixture, TimeProvider.System, useDirectTracks: false);
        using var cancel = new CancellationTokenSource();
        var timing = PlaybackTiming.StartForStartup();
        var resolve = resolver.ResolveAsync(VideoId, cancel.Token, timing);
        try
        {
            int initial = Math.Min(32, streamCount);
            await Task.WhenAll(fixture.Entered.Take(initial).Select(gate => gate.Task)).WaitAsync(Deadline);
            Assert.Equal(initial, fixture.Calls.Count);
            Assert.Equal(new StreamCheckProgress(0, streamCount), timing.ReadStartup()!.Discovery.ReachabilityProgress);
            if (streamCount > initial)
            {
                fixture.Release[1].TrySetResult();
                await fixture.Entered[initial].Task.WaitAsync(Deadline);
                Assert.False(fixture.Exited[0].Task.IsCompleted);
                Assert.Equal(initial + 1, fixture.Calls.Count);

                // A held first result must not let completed lookahead grow with the list.
                for (int i = 2; i < 64; i++) fixture.Release[i].TrySetResult();
                await Task.WhenAll(fixture.Exited.Skip(1).Take(63).Select(gate => gate.Task)).WaitAsync(Deadline);
                Assert.Equal(64, fixture.Calls.Count);
                Assert.False(fixture.Entered[64].Task.IsCompleted);
            }
            fixture.ReleaseAll();
            var media = await resolve.WaitAsync(Deadline);
            Assert.Equal(initial, fixture.Peak);
            Assert.Equal(new[] { 144, 360, 720 }, media.Qualities.Select(q => q.Height));
            Assert.Equal(Enumerable.Range(0, streamCount), fixture.Calls.Order());
            Assert.Equal(new StreamCheckProgress(streamCount, streamCount), timing.ReadStartup()!.Discovery.ReachabilityProgress);
        }
        finally
        {
            cancel.Cancel();
            fixture.ReleaseAll();
            await Task.WhenAny(resolve, Task.Delay(Deadline));
        }
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task OutOfOrderProbeCompletionKeepsTheFullOrderedCatalog(bool repeatFormatId)
    {
        const int count = 4;
        using var fixture = new ProbeFixture(repeatFormatId: repeatFormatId);
        using var resolver = new PlaybackResolver(fixture, TimeProvider.System, useDirectTracks: false);
        var timing = PlaybackTiming.StartForStartup();
        var resolve = resolver.ResolveAsync(VideoId, CancellationToken.None, timing);
        try
        {
            // Hold the first candidate while the other admitted checks finish out of order.
            await fixture.Entered[count - 1].Task.WaitAsync(Deadline);
            Assert.Equal(count, fixture.Calls.Count);
            Assert.Equal(count, timing.ReadStartup()!.Discovery.ReachabilityDiagnostics?.PeakInFlight);
            Assert.Equal(new StreamCheckProgress(0, count), timing.ReadStartup()!.Discovery.ReachabilityProgress);
            for (int i = 1; i < count; i++) fixture.Release[i].TrySetResult();
            for (int i = 1; i < count; i++) await fixture.Exited[i].Task.WaitAsync(Deadline);
            using var progressDeadline = new CancellationTokenSource(Deadline);
            while (timing.ReadStartup()!.Discovery.ReachabilityProgress != new StreamCheckProgress(count - 1, count))
                await Task.Delay(10, progressDeadline.Token);
            Assert.Equal(count, fixture.Calls.Count);
            Assert.False(resolve.IsCompleted);
            fixture.Release[0].TrySetResult();
            fixture.ReleaseAll();
            var media = await resolve.WaitAsync(Deadline);
            Assert.Equal(new[] { new PlaybackQuality(144, 250_000), new PlaybackQuality(360, 1_000_000), new PlaybackQuality(720, 2_000_000) }, media.Qualities);
            Assert.Equal(new StreamCheckProgress(4, 4), timing.ReadStartup()!.Discovery.ReachabilityProgress);
            var diagnostics = Assert.IsType<StreamReachabilityDiagnostics>(timing.ReadStartup()!.Discovery.ReachabilityDiagnostics);
            Assert.Equal(ReachabilityMode.Parallel, diagnostics.Mode);
            Assert.Equal(ReachabilityFallback.None, diagnostics.Fallback);
            Assert.Equal((4, 0, 0, 0, 0, 0), (diagnostics.TailRequests, diagnostics.SizeRequests, diagnostics.OtherRequests,
                diagnostics.RedirectHops, diagnostics.ProbeRetries, diagnostics.PlayerRetries));
            Assert.Equal(count, diagnostics.PrefetchedTailRequests);
            Assert.Equal(repeatFormatId ? 1 : 0, diagnostics.RepeatedFormatEntriesInPlan);
            Assert.NotNull(diagnostics.FinalQuarterMs);
            Assert.True(diagnostics.MedianCheckMs >= 0 && diagnostics.SlowestCheckMs >= diagnostics.MedianCheckMs);
            Assert.Equal(new[] { 0, 1, 2, 3 }, fixture.Calls.Order());
            Assert.Equal(count, fixture.Peak);

            using var immediateFixture = new ProbeFixture(repeatFormatId: repeatFormatId);
            immediateFixture.ReleaseAll();
            using var immediate = new PlaybackResolver(immediateFixture);
            var baseline = await immediate.ResolveAsync(VideoId).WaitAsync(Deadline);
            Assert.True(baseline.Manifest.AsSpan().SequenceEqual(media.Manifest), "Direct and library discovery produced different DASH manifests.");
            Assert.Empty(immediateFixture.Calls);
        }
        finally
        {
            fixture.ReleaseAll();
            await Task.WhenAny(resolve, Task.Delay(Deadline));
        }
    }

    [Fact]
    public async Task RepeatedFormatPlanFallsBackWhenFirstRequestDoesNotMatch()
    {
        using var fixture = new ProbeFixture(repeatFormatId: true);
        using var transport = new PublicTransport(fixture);
        using var http = new HttpClient(transport);
        using var deadline = new CancellationTokenSource(Deadline);
        var token = deadline.Token;
        var timing = PlaybackTiming.StartForStartup();
        fixture.ReleaseAll();
        await transport.DiscoverAsync(VideoId, timing, token, async () =>
        {
            using var player = await http.PostAsync("https://www.youtube.com/youtubei/v1/player", null, token);
            foreach (int i in new[] { 1, 0, 2, 3 })
            {
                using var probe = await http.GetAsync(fixture.TailUri(i), token);
                Assert.Equal(HttpStatusCode.OK, probe.StatusCode);
            }
            return true;
        });
        Assert.Equal(new[] { 1, 0, 2, 3 }, fixture.Calls);
        var discovery = timing.ReadStartup()!.Discovery;
        Assert.Equal(new StreamCheckProgress(4, 4), discovery.ReachabilityProgress);
        var diagnostics = Assert.IsType<StreamReachabilityDiagnostics>(discovery.ReachabilityDiagnostics);
        Assert.Equal((ReachabilityFallback.RequestMismatch, 1, 4, 0, (int?)1),
            (diagnostics.Fallback, diagnostics.PeakInFlight, diagnostics.TailRequests,
                diagnostics.PrefetchedTailRequests, diagnostics.RepeatedFormatEntriesInPlan));
    }

    [Fact]
    public async Task ExistingLanguageParameterExplainsSerialChecksWithoutChangingTheCatalog()
    {
        using var fixture = new ProbeFixture(existingLanguage: true);
        fixture.ReleaseAll();
        using var resolver = new PlaybackResolver(fixture);
        var timing = PlaybackTiming.StartForStartup();
        var media = await resolver.ResolveAsync(VideoId, CancellationToken.None, timing).WaitAsync(Deadline);
        var discovery = timing.ReadStartup()!.Discovery;
        var diagnostics = Assert.IsType<StreamReachabilityDiagnostics>(discovery.ReachabilityDiagnostics);
        Assert.Equal(new StreamCheckProgress(4, 4), discovery.ReachabilityProgress);
        Assert.Equal((1, ReachabilityMode.Sequential, 4, 0, 0),
            (diagnostics.PeakInFlight, diagnostics.Mode, diagnostics.TailRequests, diagnostics.SizeRequests, diagnostics.ProbeRetries));
        Assert.Equal(new[] { 0, 1, 2, 3 }, fixture.Calls);
        Assert.Equal(new[] { 144, 360, 720 }, media.Qualities.Select(q => q.Height));
        Assert.Equal(ReachabilityFallback.ExistingLanguageParameter, diagnostics.Fallback);
    }

    [Fact]
    public async Task CancellationDrainsEveryInFlightCheckWithoutDispatchingQueuedChecks()
    {
        using var fixture = new ProbeFixture(streamCount: 129);
        using var resolver = new PlaybackResolver(fixture);
        using var cancel = new CancellationTokenSource();
        var resolve = resolver.ResolveAsync(VideoId, cancel.Token);
        try
        {
            await fixture.Entered[31].Task.WaitAsync(Deadline);
            cancel.Cancel();
            await Assert.ThrowsAnyAsync<OperationCanceledException>(() => resolve.WaitAsync(Deadline));
            Assert.All(fixture.Exited.Take(32), exit => Assert.True(exit.Task.IsCompletedSuccessfully));
            Assert.Equal(Enumerable.Range(0, 32), fixture.Calls.Order());
        }
        finally
        {
            cancel.Cancel();
            fixture.ReleaseAll();
            await Task.WhenAny(resolve, Task.Delay(Deadline));
        }
    }

    [Fact]
    public async Task UnsafeRedirectStillFailsAndDrainsTheOtherProbes()
    {
        using var fixture = new ProbeFixture(unsafeRedirect: true);
        using var resolver = new PlaybackResolver(fixture, TimeProvider.System, useDirectTracks: false);
        var resolve = resolver.ResolveAsync(VideoId);
        try
        {
            await fixture.Entered[^1].Task.WaitAsync(Deadline);
            fixture.Release[0].TrySetResult();
            var error = await Assert.ThrowsAsync<PlaybackException>(() => resolve.WaitAsync(Deadline));
            Assert.Equal("unsafe_resource", error.Code);
            Assert.All(fixture.Exited, exit => Assert.True(exit.Task.IsCompletedSuccessfully));
            Assert.Equal(new[] { 0, 1, 2, 3 }, fixture.Calls.Order());
        }
        finally
        {
            fixture.ReleaseAll();
            await Task.WhenAny(resolve, Task.Delay(Deadline));
        }
    }

    [Fact]
    public async Task PlayerRetryUsesOnlyItsOwnProbeResultsAndProgress()
    {
        using var fixture = new ProbeFixture();
        using var transport = new PublicTransport(fixture);
        using var http = new HttpClient(transport);
        using var cancel = new CancellationTokenSource(Deadline);
        var token = cancel.Token;
        var timing = PlaybackTiming.StartForStartup();
        const string player = "https://www.youtube.com/youtubei/v1/player";
        await transport.DiscoverAsync(VideoId, timing, token, async () =>
        {
            using var firstPlayer = await http.PostAsync(player, null, token);
            fixture.Release[0].TrySetResult();
            using var firstProbe = await http.GetAsync(fixture.TailUri(0), token);
            await fixture.Entered[1].Task.WaitAsync(token);
            Assert.Equal(new StreamCheckProgress(1, 4), timing.ReadStartup()!.Discovery.ReachabilityProgress);

            using var secondPlayer = await http.PostAsync(player, null, token);
            Assert.True(fixture.Exited[1].Task.IsCompletedSuccessfully);
            Assert.Equal(new StreamCheckProgress(0, 4), timing.ReadStartup()!.Discovery.ReachabilityProgress);
            fixture.ReleaseAll();
            for (int i = 0; i < 4; i++)
            {
                using var probe = await http.GetAsync(fixture.TailUri(i), token);
                Assert.Equal(HttpStatusCode.OK, probe.StatusCode);
            }
            return true;
        });
        Assert.Equal(new StreamCheckProgress(4, 4), timing.ReadStartup()!.Discovery.ReachabilityProgress);
        Assert.Equal(new[] { 0, 0, 1, 1, 2, 2, 3, 3 }, fixture.Calls.Order());
        var diagnostics = Assert.IsType<StreamReachabilityDiagnostics>(timing.ReadStartup()!.Discovery.ReachabilityDiagnostics);
        Assert.Equal(8, diagnostics.TailRequests);
        Assert.Equal(1, diagnostics.PlayerRetries);
        Assert.Equal(0, diagnostics.ProbeRetries);
    }

    [Theory]
    [InlineData(false)]
    [InlineData(true)]
    public async Task AbandonedSpeculativeProbeIsRetriedOnDemand(bool timeout)
    {
        using var fixture = new ProbeFixture(abandonFirstSecondProbe: true, timeout: timeout);
        using var transport = new PublicTransport(fixture);
        using var http = new HttpClient(transport);
        using var cancel = new CancellationTokenSource(Deadline);
        var token = cancel.Token;
        var timing = PlaybackTiming.StartForStartup();
        await transport.DiscoverAsync(VideoId, timing, token, async () =>
        {
            using var player = await http.PostAsync("https://www.youtube.com/youtubei/v1/player", null, token);
            fixture.ReleaseAll();
            for (int i = 0; i < 4; i++)
            {
                using var probe = await http.GetAsync(fixture.TailUri(i), token);
                Assert.Equal(HttpStatusCode.OK, probe.StatusCode);
                Assert.Equal(2, (await probe.Content.ReadAsByteArrayAsync(token)).Length);
            }
            return true;
        });
        Assert.Equal(new[] { 0, 1, 1, 2, 3 }, fixture.Calls.Order());
        Assert.Equal(new StreamCheckProgress(4, 4), timing.ReadStartup()!.Discovery.ReachabilityProgress);
        var diagnostics = Assert.IsType<StreamReachabilityDiagnostics>(timing.ReadStartup()!.Discovery.ReachabilityDiagnostics);
        Assert.Equal(5, diagnostics.TailRequests);
        Assert.Equal(1, diagnostics.ProbeRetries);
    }

    [Fact]
    public async Task DemandedRetryUsesItsSlotBeforeQueuedSpeculation()
    {
        using var fixture = new ProbeFixture(streamCount: 64, abandonFirstProbe: true);
        using var resolver = new PlaybackResolver(fixture, TimeProvider.System, useDirectTracks: false);
        using var cancel = new CancellationTokenSource();
        var resolve = resolver.ResolveAsync(VideoId, cancel.Token);
        try
        {
            await fixture.Entered[31].Task.WaitAsync(Deadline);
            fixture.Release[0].TrySetResult();
            await fixture.FirstRetryEntered.Task.WaitAsync(Deadline);
            Assert.False(fixture.Entered[32].Task.IsCompleted);
            fixture.ReleaseAll();
            await resolve.WaitAsync(Deadline);
            Assert.Equal(32, fixture.Peak);
        }
        finally
        {
            cancel.Cancel();
            fixture.ReleaseAll();
            await Task.WhenAny(resolve, Task.Delay(Deadline));
        }
    }

    [Fact]
    public async Task SpeculativeTimerLeavesTimeForTheFirstDemandedProbeToRetry()
    {
        using var fixture = new ProbeFixture(holdFirstProbeUntilCanceled: true);
        var budget = TimeSpan.FromMilliseconds(800);
        using var transport = new PublicTransport(fixture, budget);
        using var http = new HttpClient(transport) { Timeout = budget };
        using var deadline = new CancellationTokenSource(Deadline);
        var token = deadline.Token;
        await transport.DiscoverAsync(VideoId, null, token, async () =>
        {
            using var player = await http.PostAsync("https://www.youtube.com/youtubei/v1/player", null, token);
            fixture.ReleaseAll();
            using var probe = await http.GetAsync(fixture.TailUri(0), token);
            Assert.Equal(2, (await probe.Content.ReadAsByteArrayAsync(token)).Length);
            return true;
        });
        Assert.Equal(new[] { 0, 0, 1, 2, 3 }, fixture.Calls.Order());
    }

    private sealed class ProbeFixture(bool unsafeRedirect = false, bool abandonFirstSecondProbe = false, bool timeout = false,
        bool holdFirstProbeUntilCanceled = false, bool existingLanguage = false, bool repeatFormatId = false, int streamCount = 4,
        bool abandonFirstProbe = false) : HttpMessageHandler
    {
        internal TaskCompletionSource[] Entered { get; } = Signals(streamCount);
        internal TaskCompletionSource[] Exited { get; } = Signals(streamCount);
        internal TaskCompletionSource[] Release { get; } = Signals(streamCount);
        internal ConcurrentQueue<int> Calls { get; } = new();
        internal TaskCompletionSource FirstRetryEntered { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        internal TaskCompletionSource ReleaseFirstRetry { get; } = new(TaskCreationOptions.RunContinuationsAsynchronously);
        private readonly byte[] video = [..IndexTests.Header(), ..new byte[100]];
        private readonly byte[] audio = [..IndexTests.Header(true), ..new byte[100]];
        private int active, peak;
        private int firstProbeCalls, secondProbeCalls;
        internal int Peak => Volatile.Read(ref peak);
        private static bool IsAudio(int index) => index >= 3;
        private string StreamUrl(int index) => $"https://a.googlevideo.com/videoplayback?expire=4102444800&id={index}" +
            (existingLanguage && index == 0 ? "&hl=fixture-private-marker" : "");
        internal Uri TailUri(int index)
        {
            int length = (IsAudio(index) ? audio : video).Length;
            return new($"{StreamUrl(index)}&range={length - 2}-{length - 1}&hl=en");
        }

        private static TaskCompletionSource[] Signals(int count) => Enumerable.Range(0, count)
            .Select(_ => new TaskCompletionSource(TaskCreationOptions.RunContinuationsAsynchronously)).ToArray();

        internal void ReleaseAll()
        {
            ReleaseFirstRetry.TrySetResult();
            foreach (var gate in Release) gate.TrySetResult();
        }

        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            var uri = request.RequestUri!;
            if (uri.AbsolutePath == "/sw.js_data")
                return new(HttpStatusCode.OK) { Content = new StringContent("[[null,null,[[[null,null,null,null,null,null,null,null,null,null,null,null,null,\"fixture-visitor\"]]]]]") };
            if (uri.AbsolutePath == "/youtubei/v1/player")
            {

                int[] heights = [720, 360, 144];
                int[] widths = [1280, 640, 256];
                int[] bitrates = [2_000_000, 1_000_000, 250_000];
                // Alternate audio candidates keep the fixture above the old probe
                // ceiling without exceeding the separate assembled-track bound.
                var streams = Enumerable.Range(0, streamCount).Select(i => new {
                    itag = repeatFormatId && i == 1 ? 134 : 134 + i, url = StreamUrl(i),
                    mimeType = IsAudio(i) ? "audio/mp4; codecs=\"mp4a.40.2\"" : "video/mp4; codecs=\"avc1.64001f\"",
                    contentLength = (IsAudio(i) ? audio : video).Length.ToString(),
                    bitrate = IsAudio(i) ? 128_000 : bitrates[i], height = IsAudio(i) ? 0 : heights[i],
                    width = IsAudio(i) ? 0 : widths[i], qualityLabel = IsAudio(i) ? "" : $"{heights[i]}p"
                });
                var body = JsonSerializer.Serialize(new {
                    playabilityStatus = new { status = "OK" },
                    videoDetails = new { videoId = VideoId, title = "Fixture", author = "Fixture author", lengthSeconds = "1", shortDescription = "Fixture description" },
                    streamingData = new { adaptiveFormats = streams }
                });
                return new(HttpStatusCode.OK) { Content = new StringContent(body) };
            }
            Assert.True(PublicTransport.IsCdn(uri));
            Assert.Null(request.Headers.Authorization);
            Assert.Null(request.Headers.Range);
            Assert.False(request.Headers.Contains("Cookie"));
            var query = uri.Query[1..].Split('&').ToDictionary(p => p.Split('=')[0], p => p.Split('=')[1]);
            int index = int.Parse(query["id"]);
            byte[] bytes = IsAudio(index) ? audio : video;
            if (query["range"] == $"{bytes.Length - 2}-{bytes.Length - 1}")
            {
                Assert.Equal(existingLanguage && index == 0 ? "fixture-private-marker" : "en", query["hl"]);
                Calls.Enqueue(index);
                int count = Interlocked.Increment(ref active);
                for (int old; count > (old = Peak) && Interlocked.CompareExchange(ref peak, count, old) != old;) { }
                Entered[index].TrySetResult();
                bool abandoned = abandonFirstProbe && index == 0 && Interlocked.Increment(ref firstProbeCalls) == 1;
                try
                {
                    if (abandonFirstProbe && index == 0 && !abandoned)
                    {
                        FirstRetryEntered.TrySetResult();
                        await ReleaseFirstRetry.Task.WaitAsync(token);
                    }
                    if (holdFirstProbeUntilCanceled && index == 0 && Interlocked.Increment(ref firstProbeCalls) == 1)
                        await Task.Delay(Timeout.InfiniteTimeSpan, token);
                    await Release[index].Task.WaitAsync(token);
                }
                finally { Interlocked.Decrement(ref active); Exited[index].TrySetResult(); }
                if (abandoned) return new(HttpStatusCode.OK) { Content = new ByteArrayContent(new byte[8192]) };
                if (unsafeRedirect && index == 0)
                    return new(HttpStatusCode.Found) { Headers = { Location = new Uri("https://untrusted.example/") } };

                if (abandonFirstSecondProbe && index == 1 && Interlocked.Increment(ref secondProbeCalls) == 1)
                {
                    if (timeout) throw new OperationCanceledException("Synthetic probe timeout");
                    return new(HttpStatusCode.OK) { Content = new ByteArrayContent(new byte[8192]) };
                }

                bytes = bytes[^2..];
            }
            else Assert.Equal($"0-{bytes.Length - 1}", query["range"]);
            return new(HttpStatusCode.OK) { Content = new ByteArrayContent(bytes) };
        }
    }
}
