using System.Net;
using System.Net.Http.Headers;
using Microsoft.UI.Xaml.Controls;
using Windows.Media.Playback;
using YourTube.App;

namespace YourTube.Playback.NativeValidation;

// Unlike the generic native fixture, drive the production resolver's transport and exact byte
// validation with local media, so the real AdaptiveMediaSource callback also exercises first bytes.
internal static class PlayerReadyProof
{
    public static async Task<PlayerReadySnapshot> RunAsync(MediaPlayerElement element)
    {
        using var deadline = new CancellationTokenSource(TimeSpan.FromSeconds(20));
        var token = deadline.Token;
        var timing = PlaybackTiming.StartForStartup();
        var video = FixtureResolver.Load("video.mp4");
        var audio = FixtureResolver.Load("audio.mp4");
        using var resolver = new PlaybackResolver(new FixtureTransport(video, audio));
        var expiry = DateTimeOffset.UtcNow.AddHours(1).ToUnixTimeSeconds();
        var media = await resolver.AssembleAsync(FixtureResolver.PrimaryId, "", "", "", TimeSpan.FromSeconds(18),
            (MediaTrack[])[new(new($"https://fixture.googlevideo.com/video?expire={expiry}"), (ulong)video.Length, "avc1.4d400c", 210000, 320, 180),
             new(new($"https://fixture.googlevideo.com/audio?expire={expiry}"), (ulong)audio.Length, "mp4a.40.2", 50000, 0, 0)], token, timing);
        ProofApplication.Require(timing.ReadStartup()!.PlayerReady == new PlayerReadySnapshot());
        using var native = new NativePlaybackSession(await NativePlaybackSource.CreateAsync(resolver, media, token, timing), element);
        var player = native.Prepare(muted: true);
        native.Open();
        native.Play();
        await ProofApplication.Until(() =>
        {
            var session = player.PlaybackSession;
            timing.ObserveStartupClock(session.PlaybackState == MediaPlaybackState.Playing ? session.Position : null, session.PlaybackRate);
            return timing.ReadStartup() is { Completed: PlaybackStartupSnapshot.StepCount };
        }, native, token);
        var startup = timing.ReadStartup()!;
        var ready = startup.PlayerReady;
        ProofApplication.Require(ready.MediaOpenedMs is not null && ready.PlayRequestedMs is not null &&
            Ordered(ready.Audio) && Ordered(ready.Video) && player.PlaybackSession.NaturalVideoHeight == 180 &&
            native.Item.AudioTracks.Count > 0 && native.Item.VideoTracks.Count > 0);
        ProofApplication.Require(ready.BufferingEndedMs is null || ready.BufferingEndedMs >= ready.BufferingStartedMs);
        await Task.Delay(400, token);
        ProofApplication.Require(timing.ReadStartup()!.PlayerReady == ready);
        return ready;

        bool Ordered(StartupReadSnapshot read) => read.StartedMs is not null && read.FirstByteMs >= read.StartedMs &&
            read.CompletedMs >= read.FirstByteMs && read.CompletedMs <= startup.ElapsedMs;
    }

    private sealed class FixtureTransport(byte[] video, byte[] audio) : HttpMessageHandler
    {
        protected override Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            token.ThrowIfCancellationRequested();
            var bytes = request.RequestUri!.AbsolutePath switch
            {
                "/video" => video,
                "/audio" => audio,
                _ => throw new InvalidOperationException("Unexpected fixture track.")
            };
            var range = request.RequestUri.Query.Split('&').Single(part => part.StartsWith("range=", StringComparison.Ordinal))[6..].Split('-');
            int from = int.Parse(range[0], System.Globalization.CultureInfo.InvariantCulture);
            int to = int.Parse(range[1], System.Globalization.CultureInfo.InvariantCulture);
            return Task.FromResult(new HttpResponseMessage(HttpStatusCode.PartialContent)
            {
                Content = new ByteArrayContent(bytes, from, to - from + 1) { Headers = { ContentRange = new ContentRangeHeaderValue(from, to, bytes.Length) } }
            });
        }
    }
}
