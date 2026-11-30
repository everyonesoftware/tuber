using System.Globalization;
using System.Net;
using System.Text;
using System.Text.Json;
using System.Xml;

namespace YourTube.Playback;

public sealed class CaptionTrack
{
    internal CaptionTrack(string name, string languageCode, bool isAutomatic, Uri url, DateTimeOffset expiresAt)
    {
        Name = name; LanguageCode = languageCode; IsAutomatic = isAutomatic; Url = url; ExpiresAt = expiresAt;
    }
    public string Name { get; }
    public string LanguageCode { get; }
    public bool IsAutomatic { get; }
    internal Uri Url { get; }
    internal DateTimeOffset ExpiresAt { get; }
    public override string ToString() => "CaptionTrack [redacted]";
}

public sealed class CaptionTimeline
{
    private readonly long[] boundaries;
    private readonly string?[] texts;

    internal CaptionTimeline(IReadOnlyList<CaptionCue> cues)
    {
        // Resolve overlaps once, preferring the most recent cue (later provider order
        // on ties). An older cue can resume after a shorter overlapping cue ends.
        var ordered = cues.Select((cue, index) => (cue, index)).OrderBy(pair => pair.cue.Start).ToArray();
        boundaries = cues.SelectMany(cue => new[] { cue.Start, cue.End }).Distinct().Order().ToArray();
        texts = new string?[boundaries.Length];
        var active = new PriorityQueue<CaptionCue, (long, int)>();
        int next = 0;
        for (int i = 0; i < boundaries.Length; i++)
        {
            long position = boundaries[i];
            while (next < ordered.Length && ordered[next].cue.Start == position)
            {
                var (cue, index) = ordered[next++];
                active.Enqueue(cue, (-cue.Start, -index));
            }
            while (active.TryPeek(out var expired, out _) && expired.End <= position) active.Dequeue();
            if (active.TryPeek(out var current, out _)) texts[i] = current.Text;
        }
    }

    public string? TextAt(TimeSpan position)
    {
        int index = Array.BinarySearch(boundaries, position.Ticks);
        if (index < 0) index = ~index - 1;
        return index >= 0 ? texts[index] : null;
    }
}

internal readonly record struct CaptionCue(long Start, long End, string Text);

internal static class CaptionProvider
{
    private const int MaxTracks = 128;
    private const int MaxBodyBytes = 4 * 1024 * 1024;
    private const int MaxCues = 50_000;
    private const int MaxCueCharacters = 4096;
    private const long MaxMilliseconds = 7 * 24 * 60 * 60 * 1000;

    internal static IReadOnlyList<CaptionTrack> ReadTracks(JsonElement root, string videoId)
    {
        if (!Property(root, "captions", out var captions) || !Property(captions, "playerCaptionsTracklistRenderer", out var renderer) ||
            !Property(renderer, "captionTracks", out var entries) || entries.ValueKind != JsonValueKind.Array ||
            entries.GetArrayLength() > MaxTracks) return [];
        var tracks = new List<CaptionTrack>();
        var seen = new HashSet<string>(StringComparer.Ordinal);
        foreach (var item in entries.EnumerateArray())
        {
            var language = String(item, "languageCode");
            if (language is not { Length: > 0 and <= 35 } || language.Any(c => !char.IsAsciiLetterOrDigit(c) && c != '-')) continue;
            if (!TryTarget(String(item, "baseUrl"), videoId, out var target, out var expiry) || !seen.Add(target.AbsoluteUri)) continue;
            var name = Property(item, "name", out var label) ? ReadName(label) : null;
            tracks.Add(new(string.IsNullOrWhiteSpace(name) ? language : name, language, String(item, "kind") == "asr", target, expiry));
        }
        return tracks.AsReadOnly();
    }

    private static string? ReadName(JsonElement label)
    {
        if (String(label, "simpleText") is { Length: <= 256 } simple) return simple.Trim();
        if (!Property(label, "runs", out var runs) || runs.ValueKind != JsonValueKind.Array || runs.GetArrayLength() > 32) return null;
        var text = new StringBuilder();
        foreach (var run in runs.EnumerateArray())
        {
            var part = String(run, "text");
            if (part is null || text.Length + part.Length > 256) return null;
            text.Append(part);
        }
        return text.ToString().Trim();
    }

    private static bool Property(JsonElement element, string name, out JsonElement result)
    {
        result = default;
        return element.ValueKind == JsonValueKind.Object && element.TryGetProperty(name, out result);
    }

    private static string? String(JsonElement parent, string name)
    {
        if (!Property(parent, name, out var value) || value.ValueKind != JsonValueKind.String) return null;
        try { return value.GetString(); }
        catch (InvalidOperationException) { return null; }
    }

    internal static bool TryTarget(string? raw, string videoId, out Uri target, out DateTimeOffset expiry)
    {
        target = null!;
        expiry = DateTimeOffset.MaxValue;
        if (raw is not { Length: > 0 and <= 8192 } || raw.Any(c => char.IsWhiteSpace(c) || char.IsControl(c)) ||
            !Uri.TryCreate(raw, UriKind.Absolute, out var uri) || !PublicTransport.IsYouTube(uri) ||
            uri.AbsolutePath != "/api/timedtext" || uri.Query.Length <= 1) return false;
        // Check the literal origin/path too: Uri normalizes dot segments and empty userinfo.
        if (raw[..raw.IndexOf('?')] is not ("https://www.youtube.com/api/timedtext" or "https://youtube.com/api/timedtext" or
            "https://www.youtube.com:443/api/timedtext" or "https://youtube.com:443/api/timedtext")) return false;
        var names = new HashSet<string>(StringComparer.OrdinalIgnoreCase);
        var targetQuery = new List<string>();
        bool matchedVideo = false;
        foreach (var field in uri.Query[1..].Split('&'))
        {
            int separator = field.IndexOf('=');
            if (separator <= 0 || field.Contains(';')) return false;
            string name = Uri.UnescapeDataString(field[..separator]);
            if (name.Length == 0 || name.Any(c => !char.IsAsciiLetterOrDigit(c) && c is not ('_' or '-')) || !names.Add(name)) return false;
            var value = field[(separator + 1)..];
            if (name.Equals("v", StringComparison.OrdinalIgnoreCase))
            {
                if (name != "v" || videoId.Length != 11 || videoId.Any(c => !char.IsAsciiLetterOrDigit(c) && c is not ('_' or '-')) ||
                    Uri.UnescapeDataString(value) != videoId) return false;
                matchedVideo = true;
            }
            if (name.Equals("expire", StringComparison.OrdinalIgnoreCase))
            {
                if (!long.TryParse(Uri.UnescapeDataString(value), NumberStyles.None, CultureInfo.InvariantCulture, out long seconds) ||
                    seconds is <= 0 or > 253402300799) return false;
                expiry = DateTimeOffset.FromUnixTimeSeconds(seconds);
            }
            if (!name.Equals("format", StringComparison.OrdinalIgnoreCase) && !name.Equals("fmt", StringComparison.OrdinalIgnoreCase))
                targetQuery.Add(field);
        }
        // Same two format parameters as the pinned YoutubeExplode caption controller.
        return matchedVideo && Uri.TryCreate(uri.GetLeftPart(UriPartial.Path) + "?" + string.Join('&', targetQuery) + "&format=3&fmt=3", UriKind.Absolute, out target!);
    }

    internal static async Task<CaptionTimeline?> ReadAsync(HttpMessageInvoker network, Uri uri, CancellationToken token)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, uri);
        request.Headers.TryAddWithoutValidation("User-Agent", "Mozilla/5.0");
        request.Headers.TryAddWithoutValidation("Accept-Encoding", "identity");
        using var response = await network.SendAsync(request, token).ConfigureAwait(false);
        if (response.StatusCode != HttpStatusCode.OK || response.Content.Headers.ContentEncoding.Count > 0 ||
            response.Content.Headers.ContentLength is 0 or > MaxBodyBytes) return null;
        await using var stream = await response.Content.ReadAsStreamAsync(token).ConfigureAwait(false);
        using var body = new MemoryStream();
        var buffer = new byte[32768];
        int count;
        while ((count = await stream.ReadAsync(buffer, token).ConfigureAwait(false)) != 0)
        {
            if (body.Length + count > MaxBodyBytes) return null;
            body.Write(buffer, 0, count);
        }
        token.ThrowIfCancellationRequested();
        if (body.Length == 0) return null;
        body.Position = 0;
        using var reader = XmlReader.Create(body, new XmlReaderSettings { DtdProcessing = DtdProcessing.Prohibit, XmlResolver = null, MaxCharactersInDocument = MaxBodyBytes });
        if (reader.MoveToContent() != XmlNodeType.Element || reader.Name != "timedtext" || reader.NamespaceURI.Length != 0) return null;
        var cues = new List<CaptionCue>();
        bool inBody = false, foundBody = false;
        int visited = 0;
        while (reader.Read())
        {
            token.ThrowIfCancellationRequested();
            if (reader.Depth > 32) return null;
            if (reader.Depth == 1 && reader.Name == "body" && reader.NamespaceURI.Length == 0)
            {
                if (reader.NodeType == XmlNodeType.Element)
                {
                    if (foundBody) return null;
                    foundBody = true;
                    inBody = !reader.IsEmptyElement;
                }
                else if (reader.NodeType == XmlNodeType.EndElement) inBody = false;
            }
            if (!inBody || reader.Depth != 2 || reader.NodeType != XmlNodeType.Element ||
                reader.Name != "p" || reader.NamespaceURI.Length != 0) continue;
            if (++visited > MaxCues) return null;
            if (!TryTicks(reader.GetAttribute("t"), out long start) || !TryTicks(reader.GetAttribute("d"), out long duration) ||
                duration <= 0 || start + duration > MaxMilliseconds * TimeSpan.TicksPerMillisecond) continue;
            var text = new StringBuilder();
            using var paragraph = reader.ReadSubtree();
            while (paragraph.Read())
            {
                token.ThrowIfCancellationRequested();
                if (paragraph.Depth > 30) return null;
                if (paragraph.NodeType is XmlNodeType.Text or XmlNodeType.CDATA or XmlNodeType.Whitespace or XmlNodeType.SignificantWhitespace)
                {
                    if (paragraph.Value.Length <= MaxCueCharacters - text.Length) text.Append(paragraph.Value);
                    else return null;
                }
                else if (paragraph.NodeType == XmlNodeType.Element && paragraph.Name == "br" && paragraph.NamespaceURI.Length == 0)
                {
                    if (text.Length == MaxCueCharacters) return null;
                    text.Append('\n');
                }
            }
            var caption = text.ToString().Trim();
            if (caption.Length > 0) cues.Add(new(start, start + duration, caption));
        }
        return cues.Count == 0 ? null : new(cues);
    }

    private static bool TryTicks(string? value, out long ticks)
    {
        ticks = 0;
        if (!double.TryParse(value, NumberStyles.AllowDecimalPoint, CultureInfo.InvariantCulture, out double milliseconds) ||
            !double.IsFinite(milliseconds) || milliseconds < 0 || milliseconds > MaxMilliseconds) return false;
        ticks = (long)Math.Round(milliseconds * TimeSpan.TicksPerMillisecond);
        return true;
    }
}

public sealed partial class PlaybackResolver
{
    private readonly SemaphoreSlim captionSlots = new(2);
    private static readonly TimeSpan CaptionTimeout = TimeSpan.FromSeconds(5);

    /// <summary>Reads caption metadata captured during stream discovery; never sends a request.</summary>
    public IReadOnlyList<CaptionTrack> GetCaptionTracks(PlaybackMedia media) =>
        !disposed && media is not null && media.ExpiresAt > exportClock.GetUtcNow() && ownership.TryGetValue(media, out var source)
            ? source.CaptionTracks ?? [] : [];

    /// <summary>Downloads an owned track on demand. Optional provider failures return null.</summary>
    public async Task<CaptionTimeline?> GetCaptionCuesAsync(PlaybackMedia media, CaptionTrack track, CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();
        if (track is null || !GetCaptionTracks(media).Contains(track) ||
            !CaptionProvider.TryTarget(track.Url.AbsoluteUri, media.VideoId, out var target, out var expiry) ||
            expiry != track.ExpiresAt || expiry <= exportClock.GetUtcNow()) return null;
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        deadline.CancelAfter(CaptionTimeout);
        try
        {
            await captionSlots.WaitAsync(deadline.Token).ConfigureAwait(false);
            try
            {
                if (disposed || media.ExpiresAt <= exportClock.GetUtcNow() || track.ExpiresAt <= exportClock.GetUtcNow()) return null;
                var timeline = await transport.ReadCaptionAsync(target, deadline.Token).ConfigureAwait(false);
                deadline.Token.ThrowIfCancellationRequested();
                return !disposed && media.ExpiresAt > exportClock.GetUtcNow() && track.ExpiresAt > exportClock.GetUtcNow() ? timeline : null;
            }
            finally { captionSlots.Release(); }
        }
        catch (Exception error) when (error is HttpRequestException or IOException or XmlException or InvalidOperationException or OperationCanceledException)
        {
            cancellationToken.ThrowIfCancellationRequested();
            return null;
        }
    }
}
