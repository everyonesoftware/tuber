using System.Globalization;
using System.Net.Http.Headers;
using System.Text.Json;
using System.Text.Json.Nodes;
using System.Text.RegularExpressions;

namespace YourTube.Playback;

// YoutubeExplode 6.6.3 probes stream lengths before exposing stream metadata. Drop
// only known-incompatible entries from its public player JSON before it does that.
// The resolver's post-filter and media validation remain authoritative.
internal static class PlayerStreamFilter
{
    internal const string AvcPattern = "\\Aavc1\\.[0-9a-fA-F]{6}\\z";
    internal const string AacCodec = "mp4a.40.2";
    internal const int MaxHeight = 1080;
    internal const int MaxWidth = 1920;
    internal const int MaxVideoTracks = 32;
    internal const int MaxDirectTracks = 128;

    internal static byte[] Filter(byte[] original, bool measure, bool prefetch, bool tryDirect,
        out HashSet<string>? candidates, out Uri[]? probes, out ReachabilityFallback fallback, out int repeatedFormatEntries,
        out IReadOnlyList<MediaTrack>? directTracks)
    {
        candidates = null;
        probes = null;
        directTracks = null;
        repeatedFormatEntries = 0;
        fallback = ReachabilityFallback.NoStreamList;
        try
        {
            if (JsonNode.Parse(original) is not JsonObject root ||
                !root.TryGetPropertyValue("streamingData", out var data) || data is not JsonObject streaming)
                return original;

            bool changed = false;
            foreach (var name in new[] { "formats", "adaptiveFormats" })
            {
                if (!streaming.TryGetPropertyValue(name, out var value) || value is not JsonArray entries) continue;
                for (int i = entries.Count - 1; i >= 0; i--)
                {
                    if (entries[i] is not JsonObject entry || !IsUnsupported(entry)) continue;
                    entries.RemoveAt(i);
                    changed = true;
                }
            }
            var bytes = changed ? JsonSerializer.SerializeToUtf8Bytes(root) : original;
            if (measure || prefetch)
            {
                var direct = DirectCandidates(streaming, ref fallback);
                if (measure) candidates = direct;
                if (prefetch && direct is not null)
                {
                    if (root["playabilityStatus"] is JsonObject status && Text(status["status"]) == "OK")
                    {
                        probes = DirectTailProbes(streaming, direct.Count, ref fallback, out repeatedFormatEntries);
                        if (tryDirect && probes is not null) directTracks = ReadDirectTracks(streaming);
                    }
                    else
                        fallback = ReachabilityFallback.PlayerNotConfirmedPlayable;
                }
            }
            return bytes;
        }
        catch (JsonException) { fallback = ReachabilityFallback.UnreadablePlayerResponse; return original; }
        catch (ArgumentException) { fallback = ReachabilityFallback.UnreadablePlayerResponse; return original; } // E.g. duplicate property names.
    }

    // Admit only a fully understood adaptive list. The transport still waits for
    // the library's first exact probe before handing off to validated index reads.
    private static IReadOnlyList<MediaTrack>? ReadDirectTracks(JsonObject streaming)
    {
        // A sibling HLS URL is not used by this non-live adaptive MP4 path.
        if (streaming["formats"] is not (null or JsonArray { Count: 0 }) ||
            streaming.ContainsKey("licenseInfos") ||
            streaming["adaptiveFormats"] is not JsonArray { Count: >= 2 and <= MaxDirectTracks } entries) return null;

        var videos = new List<MediaTrack>();
        var audio = new List<(MediaTrack Track, bool IsDefault)>();
        foreach (var node in entries)
        {
            if (node is not JsonObject entry || entry.ContainsKey("drmFamilies") || entry.ContainsKey("licenseInfos") ||
                entry.ContainsKey("cipher") || entry.ContainsKey("signatureCipher") ||
                !Uri.TryCreate(Text(entry["url"]), UriKind.Absolute, out var uri) || !PublicTransport.IsCdn(uri) ||
                !ulong.TryParse(Text(entry["contentLength"]), NumberStyles.None, CultureInfo.InvariantCulture, out var size) || size < 8 || size > long.MaxValue ||
                !UInt(entry, "bitrate", out var bitrate) || bitrate == 0 ||
                !MediaTypeHeaderValue.TryParse(Text(entry["mimeType"]), out var mime) || mime.Parameters.Count != 1 ||
                mime.Parameters.Single() is not { Name: "codecs", Value: { } rawCodec }) return null;

            var codec = rawCodec.Trim('"');
            if (mime.MediaType == "video/mp4" && Regex.IsMatch(codec, AvcPattern, RegexOptions.CultureInvariant))
            {
                if (!UInt(entry, "width", out var width) || width is 0 or > MaxWidth ||
                    !UInt(entry, "height", out var height) || height is 0 or > MaxHeight) return null;
                videos.Add(new(uri, size, codec, bitrate, (int)width, (int)height));
            }
            else if (mime.MediaType == "audio/mp4" && codec == AacCodec)
            {
                bool isDefault = false;
                if (entry.ContainsKey("audioTrack"))
                {
                    if (entry["audioTrack"] is not JsonObject track || track["audioIsDefault"] is not JsonValue flag ||
                        !flag.TryGetValue<bool>(out isDefault)) return null;
                    if (!isDefault) continue;
                }
                audio.Add((new(uri, size, codec, bitrate, 0, 0), isDefault));
            }
            else return null;
        }
        return videos.Count is > 0 and <= MaxVideoTracks && audio.Count > 0
            ? [..videos.OrderBy(v => v.Height).ThenBy(v => v.Bitrate),
                ..audio.OrderByDescending(a => a.IsDefault).ThenByDescending(a => a.Track.Bitrate).Select(a => a.Track)]
            : null;
    }

    private static bool UInt(JsonObject entry, string key, out uint number)
    {
        number = 0;
        return entry[key] is JsonValue value && value.TryGetValue(out number);
    }

    // Only prefetch the pinned library's predictable direct-URL, known-length
    // tail checks. HEAD discovery, alternate providers and deciphering stay serial.
    private static Uri[]? DirectTailProbes(JsonObject streaming, int count, ref ReachabilityFallback fallback, out int repeatedFormatEntries)
    {
        repeatedFormatEntries = 0;
        var probes = new List<Uri>(count);
        var itags = new HashSet<int>();
        foreach (var name in new[] { "formats", "adaptiveFormats" })
        {
            if (streaming[name] is not JsonArray entries) continue;
            foreach (var node in entries)
            {
                if (node is not JsonObject entry) { fallback = ReachabilityFallback.InvalidStreamEntry; return null; }
                if (Text(entry["url"]) is not { Length: > 0 } url) { fallback = ReachabilityFallback.MissingDirectUrl; return null; }
                if (entry["itag"] is not JsonValue value || !value.TryGetValue<int>(out var itag) || itag <= 0)
                { fallback = ReachabilityFallback.InvalidFormatId; return null; }
                // Candidate URLs are already distinct. Replay matches exact requests in order, not format labels.
                if (!itags.Add(itag)) repeatedFormatEntries++;
                if (!long.TryParse(Text(entry["contentLength"]), NumberStyles.None, CultureInfo.InvariantCulture, out var length) || length < 2)
                {
                    fallback = entry["contentLength"] is null ? ReachabilityFallback.MissingLength : ReachabilityFallback.InvalidLength;
                    return null;
                }
                var uri = new Uri(url);
                if (uri.Query.TrimStart('?').Split('&').Any(p =>
                    string.Equals(System.Net.WebUtility.UrlDecode(p.Split('=', 2)[0]), "hl", StringComparison.OrdinalIgnoreCase)))
                { fallback = ReachabilityFallback.ExistingLanguageParameter; return null; }
                probes.Add(new Uri(uri.AbsoluteUri + (uri.Query.Length == 0 ? "?" : "&") +
                    FormattableString.Invariant($"range={length - 2}-{length - 1}&hl=en")));
            }
        }
        fallback = ReachabilityFallback.None;
        return probes.ToArray();
    }

    // Match the pinned library's two arrays. An external DASH manifest, a cipher,
    // or ambiguous URLs prevent an exact count from this response alone.
    private static HashSet<string>? DirectCandidates(JsonObject streaming, ref ReachabilityFallback fallback)
    {
        if (!string.IsNullOrWhiteSpace(Text(streaming["dashManifestUrl"])))
        {
            fallback = ReachabilityFallback.ExternalManifest;
            return null;
        }
        var urls = new HashSet<string>(StringComparer.Ordinal);
        foreach (var name in new[] { "formats", "adaptiveFormats" })
        {
            if (streaming[name] is not JsonArray entries) continue;
            foreach (var node in entries)
            {
                if (node is not JsonObject entry) { fallback = ReachabilityFallback.InvalidStreamEntry; return null; }
                if (entry["cipher"] is not null || entry["signatureCipher"] is not null)
                {
                    fallback = ReachabilityFallback.CipheredUrl;
                    return null;
                }
                var url = Text(entry["url"]);
                if (string.IsNullOrWhiteSpace(url)) continue;
                if (!Uri.TryCreate(url, UriKind.Absolute, out var uri) || !PublicTransport.IsCdn(uri))
                { fallback = ReachabilityFallback.UnsupportedStreamUrl; return null; }
                if (uri.Query.TrimStart('?').Split('&').Any(p => System.Net.WebUtility.UrlDecode(p.Split('=', 2)[0]) == "range"))
                { fallback = ReachabilityFallback.ExistingRangeParameter; return null; }
                if (!urls.Add(uri.AbsoluteUri)) { fallback = ReachabilityFallback.DuplicateStreamUrl; return null; }
            }
        }
        if (urls.Count > 0) return urls;
        fallback = ReachabilityFallback.NoDirectCandidates;
        return null;
    }

    private static string? Text(JsonNode? node) => node is JsonValue value && value.TryGetValue<string>(out var text) ? text : null;

    private static bool IsUnsupported(JsonObject entry)
    {
        if (!entry.TryGetPropertyValue("mimeType", out var value) || value is not JsonValue json ||
            !json.TryGetValue<string>(out var text) || !MediaTypeHeaderValue.TryParse(text, out var mime)) return false;
        var codecs = mime.Parameters.FirstOrDefault(p => p.Name.Equals("codecs", StringComparison.OrdinalIgnoreCase))?.Value?.Trim('"');
        if (string.IsNullOrWhiteSpace(codecs)) return false;
        return mime.MediaType switch
        {
            "video/mp4" => !Regex.IsMatch(codecs, AvcPattern, RegexOptions.CultureInvariant) ||
                OutsideRange(entry, "height", MaxHeight) || OutsideRange(entry, "width", MaxWidth),
            "audio/mp4" => codecs != AacCodec,
            "video/webm" or "audio/webm" => true,
            _ => false,
        };
    }

    private static bool OutsideRange(JsonObject entry, string key, int max) =>
        entry.TryGetPropertyValue(key, out var node) && node is JsonValue value &&
        value.TryGetValue<int>(out var dimension) && dimension > max;
}
