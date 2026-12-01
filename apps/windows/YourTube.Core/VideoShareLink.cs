namespace YourTube.Core;

public static class VideoShareLink
{
    public static string? Build(string videoId, bool shortLink, TimeSpan? position)
    {
        if (videoId is null || !YouTubeClient.IsWatchVideoId(videoId)) return null;
        var link = shortLink ? $"https://youtu.be/{videoId}" : $"https://www.youtube.com/watch?v={videoId}";
        if (position is not { } start) return link;

        var seconds = Math.Max(0, start.Ticks) / TimeSpan.TicksPerSecond;
        return FormattableString.Invariant($"{link}{(shortLink ? '?' : '&')}t={seconds}s");
    }
}
