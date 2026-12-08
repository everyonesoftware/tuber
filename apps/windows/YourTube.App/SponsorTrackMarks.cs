using YourTube.Playback;

namespace YourTube.App;

internal static class SponsorTrackMarks
{
    internal readonly record struct Band(double Start, double End, uint Rgb);

    internal static Band[] Create(IReadOnlyList<SponsorSegment> segments, ChapterTrackLayout.Segment chapter,
        double pixelsPerSecond, double duration)
    {
        if (segments.Count == 0) return [];
        var clipped = new List<Band>();
        foreach (var segment in segments)
        {
            if (segment.End > duration || Color(segment.Category) is not { } color) continue;
            double start = Math.Max(chapter.Left, segment.Start * pixelsPerSecond);
            double end = Math.Min(chapter.Right, segment.End * pixelsPerSecond);
            if (end > start) clipped.Add(new(start, end, color));
        }

        // Earlier matching segments own the overlap in the ordered segment list.
        double[] edges = clipped.SelectMany(band => new[] { band.Start, band.End }).Distinct().Order().ToArray();
        var bands = new List<Band>();
        for (int i = 1; i < edges.Length; i++)
        {
            double start = edges[i - 1], end = edges[i];
            var owner = clipped.Find(band => band.Start <= start && end <= band.End);
            if (owner == default) continue;
            if (bands.Count > 0 && bands[^1].End == start && bands[^1].Rgb == owner.Rgb)
                bands[^1] = bands[^1] with { End = end };
            else bands.Add(new(start, end, owner.Rgb));
        }
        return bands.ToArray();
    }

    private static uint? Color(string category) => category switch
    {
        "sponsor" => 0x6EE2A0,
        "intro" => 0x49DCE9,
        "outro" => 0x789EFF,
        "selfpromo" => 0xFFC95D,
        "interaction" => 0xD390FF,
        "preview" => 0x63E4CC,
        "filler" => 0xF38CAB,
        "music_offtopic" => 0xFF9A64,
        _ => null
    };
}