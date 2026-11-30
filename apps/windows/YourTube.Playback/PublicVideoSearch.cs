using System.Globalization;
using System.Net;
using System.Text;
using System.Text.Json;
using System.Text.RegularExpressions;
using YoutubeExplode.Exceptions;
using YoutubeExplode.Search;

namespace YourTube.Playback;

public sealed record PublicVideoSearchResult(string VideoId, string Title, string Channel, string Duration);

public sealed class PublicVideoSearch
{
    public const int MaxInputLength = 2048;
    private const int MaxQueryLength = 256;
    private const int MaxResponseBytes = 4 * 1024 * 1024;
    private const int MaxResults = 50;
    private const string WatchUrl = "https://www.youtube.com/watch?v=";
    private static readonly Regex PlayerAssignment = new(@"<script\b[^>]*>\s*var\s+ytInitialPlayerResponse\s*=\s*",
        RegexOptions.CultureInvariant | RegexOptions.NonBacktracking, TimeSpan.FromMilliseconds(500));
    private static readonly string[] SearchEnvelopePath =
        ["twoColumnSearchResultsRenderer", "primaryContents", "sectionListRenderer", "contents"];
    private static readonly TimeSpan SearchBudget = TimeSpan.FromSeconds(10);
    private static readonly HttpClient PublicClient = CreateClient(new SocketsHttpHandler
    {
        AllowAutoRedirect = false,
        UseCookies = false,
        Credentials = null,
        UseProxy = false,
        MaxResponseDrainSize = 0,
        AutomaticDecompression = DecompressionMethods.GZip | DecompressionMethods.Brotli,
        PooledConnectionLifetime = TimeSpan.FromMinutes(5),
    });
    private readonly HttpClient http;
    private readonly SearchClient search;

    public PublicVideoSearch() : this(PublicClient) { }
    internal PublicVideoSearch(HttpClient http)
    {
        this.http = http;
        search = new SearchClient(http);
    }
    internal static HttpClient CreateClient(HttpMessageHandler handler) => new(new SearchTransport(handler))
    {
        Timeout = Timeout.InfiniteTimeSpan, // SearchAsync provides a single deadline through parsing.
        MaxResponseContentBufferSize = MaxResponseBytes,
    };

    /// <summary>Looks up a pasted YouTube video link or returns the first batch of public keyword results.</summary>
    public async Task<IReadOnlyList<PublicVideoSearchResult>> SearchAsync(string query, CancellationToken cancellationToken = default)
    {
        cancellationToken.ThrowIfCancellationRequested();
        var text = query?.Trim();
        if (text is null || text.Length is 0 or > MaxInputLength)
            throw new PlaybackException("search_invalid_query", "Enter a search query of 1–256 characters.");

        using var budget = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        budget.CancelAfter(SearchBudget);
        try
        {
            if (GetLinkVideoId(text) is { } id)
                return [await LookupAsync(id, budget.Token).ConfigureAwait(false)];
            if (text.Length > MaxQueryLength)
                throw new PlaybackException("search_invalid_query", "Enter a search query of 1–256 characters.");

            // GetVideosAsync flattens batches; when a first batch is empty it can
            // advance the cursor before yielding even one video. Stop at the batch boundary.
            await foreach (var batch in search.GetResultBatchesAsync(text, SearchFilter.Video, budget.Token).ConfigureAwait(false))
            {
                var results = batch.Items.OfType<VideoSearchResult>()
                    .Take(MaxResults)
                    .Select(video => new PublicVideoSearchResult(video.Id.Value, video.Title, video.Author.ChannelTitle, FormatDuration(video.Duration)))
                    .ToArray();
                budget.Token.ThrowIfCancellationRequested();
                return Array.AsReadOnly(results);
            }
            throw InvalidResponse();
        }
        catch (OperationCanceledException)
        {
            cancellationToken.ThrowIfCancellationRequested();
            throw new PlaybackException("search_timeout", "YouTube search timed out. Try again.");
        }
        catch (Exception ex) when (ex is PlaybackException or JsonException or YoutubeExplodeException or
            ArgumentException or InvalidOperationException or FormatException or OverflowException or HttpRequestException or IOException or RegexMatchTimeoutException)
        {
            cancellationToken.ThrowIfCancellationRequested();
            if (ex is PlaybackException) throw;
            if (ex is HttpRequestException or IOException) throw Unavailable();
            throw InvalidResponse();
        }
    }

    private static string? GetLinkVideoId(string text)
    {
        var slash = text.IndexOf('/');
        if (slash > 0 && IsYouTubeHost(text[..slash].ToLowerInvariant())) text = "https://" + text;
        else if (!text.StartsWith("https://", StringComparison.OrdinalIgnoreCase) &&
                 !text.StartsWith("http://", StringComparison.OrdinalIgnoreCase))
            return LooksLikeLink(text) ? throw InvalidLink() : null;

        if (text.Any(c => char.IsWhiteSpace(c) || char.IsControl(c) || c == '\\') ||
            !Uri.TryCreate(text, UriKind.Absolute, out var uri) || !uri.IsWellFormedOriginalString() ||
            !IsYouTubeHost(uri.Host) || !uri.IsDefaultPort || uri.UserInfo.Length != 0)
            throw InvalidLink();

        string? id = null;
        var path = uri.AbsolutePath;
        if (uri.Host == "youtu.be") id = path[1..];
        else if (path == "/watch")
        {
            var query = uri.Query;
            if (query.Length < 2 || query[1] == '?') throw InvalidLink();
            foreach (var entry in query[1..].Split('&'))
            {
                var parts = entry.Split('=', 2);
                if (Uri.UnescapeDataString(parts[0]) != "v") continue;
                if (id is not null || parts.Length != 2) throw InvalidLink();
                id = parts[1];
            }
        }
        else
        {
            var parts = path.Split('/');
            if (parts.Length == 3 && parts[1] is "shorts" or "live" or "embed") id = parts[2];
        }
        return IsVideoId(id) ? id : throw InvalidLink();
    }

    private static bool LooksLikeLink(string text)
    {
        if (text.StartsWith("//", StringComparison.Ordinal)) return true;

        // An arbitrary prefix followed by a colon can be a search term (e.g. re:Invent).
        var colon = text.IndexOf(':');
        if (colon > 0 && Uri.CheckSchemeName(text[..colon]))
        {
            var scheme = text[..colon].ToLowerInvariant();
            var payload = text.AsSpan(colon + 1);
            var trimmed = payload.TrimStart();
            if (trimmed.StartsWith("//", StringComparison.Ordinal)) return true;
            if (!payload.IsEmpty && payload.Length == trimmed.Length &&
                scheme is "http" or "https" or "ftp" or "file" or "mailto" or "data" or
                    "youtube" or "vnd.youtube" or "intent" or "sms" or "smsto" or "mms" or "mmsto" or
                    "tel" or "geo" or "magnet" or "blob") return true;
            // Whitespace makes a URI malformed, but a clear path or data payload still isn't a keyword.
            if (!trimmed.IsEmpty && trimmed[0] is '/' or '\\' && scheme is "http" or "https" or "ftp" or "file") return true;
            var comma = trimmed.IndexOf(',');
            if (scheme == "data" && (comma == 0 || comma > 0 &&
                trimmed[..comma].IndexOfAny("/;") >= 0 && trimmed[..comma].IndexOfAny(" \t\r\n") < 0)) return true;
        }

        // Let Uri separate the host from user info, ports, and IPv6 brackets. Require
        // another URL cue for an ordinary dotted word, so node.js still searches.
        if (!Uri.TryCreate("https://" + text, UriKind.Absolute, out var uri)) return false;
        var host = uri.Host;
        return uri.HostNameType is UriHostNameType.IPv4 or UriHostNameType.IPv6 ||
            (uri.HostNameType == UriHostNameType.Dns &&
             (IsYouTubeHost(host) || host.StartsWith("www.", StringComparison.OrdinalIgnoreCase) ||
              uri.UserInfo.Length != 0 && text.AsSpan().IndexOfAny("/?#\\") >= 0 ||
              (host.Contains('.') || host == "localhost") && text.AsSpan().IndexOfAny("/:?#\\") >= 0));
    }

    private static bool IsYouTubeHost(string host) => host is "youtube.com" or "www.youtube.com" or "m.youtube.com" or "youtu.be";
    private static bool IsVideoId(string? id) => id is { Length: 11 } && id.All(c => char.IsAsciiLetterOrDigit(c) || c is '-' or '_');

    private async Task<PublicVideoSearchResult> LookupAsync(string id, CancellationToken token)
    {
        using var request = new HttpRequestMessage(HttpMethod.Get, WatchUrl + id);
        request.Headers.UserAgent.ParseAdd("Mozilla/5.0");
        using var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, token).ConfigureAwait(false);
        if (response.Content.Headers.ContentType?.MediaType != "text/html") throw InvalidResponse();
        var html = await response.Content.ReadAsStringAsync(token).ConfigureAwait(false);
        var match = PlayerAssignment.Match(html);
        if (!match.Success) throw Unavailable();

        // Read only the JSON value, not the JavaScript following it. Never retain media URLs or scripts.
        var reader = new Utf8JsonReader(Encoding.UTF8.GetBytes(html.AsSpan(match.Index + match.Length).ToString()));
        using var player = JsonDocument.ParseValue(ref reader);
        token.ThrowIfCancellationRequested();
        var root = player.RootElement;
        if (root.ValueKind != JsonValueKind.Object || !root.TryGetProperty("videoDetails", out var details)) throw Unavailable();
        var title = Text(details, "title");
        var channel = Text(details, "author");
        if (Text(details, "videoId") != id || string.IsNullOrWhiteSpace(title) || string.IsNullOrWhiteSpace(channel))
            throw InvalidResponse();
        var duration = int.TryParse(Text(details, "lengthSeconds"), NumberStyles.None, CultureInfo.InvariantCulture, out int seconds) && seconds > 0
            ? TimeSpan.FromSeconds(seconds) : (TimeSpan?)null;
        return new(id, title, channel, FormatDuration(duration));
    }

    private static string? Text(JsonElement obj, string name) => obj.ValueKind == JsonValueKind.Object &&
        obj.TryGetProperty(name, out var value) && value.ValueKind == JsonValueKind.String ? value.GetString() : null;

    private static string FormatDuration(TimeSpan? duration) => duration switch
    {
        null => "",
        { TotalHours: >= 1 } value => string.Create(CultureInfo.InvariantCulture, $"{(long)value.TotalHours}:{value.Minutes:D2}:{value.Seconds:D2}"),
        { Ticks: >= 0 } value => value.ToString(@"m\:ss", CultureInfo.InvariantCulture),
        _ => "",
    };

    private static PlaybackException InvalidResponse() => new("search_invalid_response", "YouTube returned an unsupported search response.");
    private static PlaybackException Unavailable() => new("search_unavailable", "YouTube search is unavailable. Try again.");
    private static PlaybackException InvalidLink() => new("search_invalid_url", "Enter a link to a single YouTube video.");

    // Match the pinned library's video discovery scope, but inspect raw IDs before
    // its VideoId type can interpret URLs or accept non-ASCII letters as IDs.
    private static void ValidateVideoIds(JsonElement item, CancellationToken token)
    {
        token.ThrowIfCancellationRequested();
        if (item.ValueKind == JsonValueKind.Array)
            foreach (var child in item.EnumerateArray()) ValidateVideoIds(child, token);
        if (item.ValueKind != JsonValueKind.Object) return;
        foreach (var property in item.EnumerateObject())
        {
            if (property.NameEquals("videoRenderer") &&
                (property.Value.ValueKind != JsonValueKind.Object ||
                 !property.Value.TryGetProperty("videoId", out var field) || field.ValueKind != JsonValueKind.String ||
                 !IsVideoId(field.GetString())))
                throw InvalidResponse();
            ValidateVideoIds(property.Value, token);
        }
    }

    private sealed class SearchTransport(HttpMessageHandler inner) : DelegatingHandler(inner)
    {
        protected override async Task<HttpResponseMessage> SendAsync(HttpRequestMessage request, CancellationToken token)
        {
            var target = request.RequestUri?.AbsoluteUri;
            var watch = request.Method == HttpMethod.Get && target is not null &&
                target.StartsWith(WatchUrl, StringComparison.Ordinal) && IsVideoId(target[WatchUrl.Length..]);
            if ((!watch && (request.Method != HttpMethod.Post || target != "https://www.youtube.com/youtubei/v1/search")) ||
                request.Headers.Contains("Authorization") || request.Headers.Contains("Proxy-Authorization") || request.Headers.Contains("Cookie"))
                throw Unavailable();

            var response = await base.SendAsync(request, token).ConfigureAwait(false);
            try
            {
                if (!response.IsSuccessStatusCode) throw Unavailable();
                await response.Content.LoadIntoBufferAsync(MaxResponseBytes, token).ConfigureAwait(false);
                if (watch) return response;
                using var body = await response.Content.ReadAsStreamAsync(token).ConfigureAwait(false);
                using var document = await JsonDocument.ParseAsync(body, new() { AllowDuplicateProperties = false }, token).ConfigureAwait(false);
                // The library treats unknown envelopes as empty; only expose an
                // empty result for a recognized first-page search envelope.
                var root = document.RootElement;
                if (root.ValueKind != JsonValueKind.Object || root.TryGetProperty("error", out _) || !root.TryGetProperty("contents", out var contents))
                    throw InvalidResponse();
                var section = contents;
                foreach (var name in SearchEnvelopePath)
                {
                    if (section.ValueKind != JsonValueKind.Object || !section.TryGetProperty(name, out section))
                        throw InvalidResponse();
                }
                if (section.ValueKind != JsonValueKind.Array) throw InvalidResponse();
                foreach (var entry in section.EnumerateArray())
                {
                    if (entry.ValueKind != JsonValueKind.Object) throw InvalidResponse();
                    if (entry.TryGetProperty("itemSectionRenderer", out var itemSection) &&
                        (itemSection.ValueKind != JsonValueKind.Object ||
                         !itemSection.TryGetProperty("contents", out var items) || items.ValueKind != JsonValueKind.Array ||
                         items.EnumerateArray().Any(item => item.ValueKind != JsonValueKind.Object)))
                        throw InvalidResponse();
                }
                ValidateVideoIds(contents, token);
                return response;
            }
            catch (HttpRequestException ex) when (ex.HttpRequestError == HttpRequestError.ConfigurationLimitExceeded)
            {
                response.Dispose();
                throw InvalidResponse();
            }
            catch
            {
                response.Dispose();
                throw;
            }
        }
    }
}
