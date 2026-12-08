using System.Net;
using System.Security.Cryptography;
using System.Text;
using System.Text.Json;

namespace YourTube.Playback;

public sealed record SponsorSegment(string Category, double Start, double End);

public sealed class SponsorBlockClient : IDisposable
{
    private const int MaxBytes = 1024 * 1024;
    private const int MaxSegments = 256;
    public static IReadOnlyList<(string Id, string Label)> Categories { get; } = Array.AsReadOnly(new[]
    {
        ("sponsor", "Sponsors"), ("intro", "Intros"), ("outro", "Outros"), ("selfpromo", "Self-promotion"),
        ("interaction", "Interaction reminders"), ("preview", "Previews and recaps"), ("filler", "Filler"),
        ("music_offtopic", "Non-music sections")
    });

    private readonly HttpClient http;

    public SponsorBlockClient(HttpMessageHandler? handler = null) => http = new HttpClient(handler ?? new SocketsHttpHandler
    {
        AllowAutoRedirect = false,
        UseCookies = false,
        UseProxy = false,
        Credentials = null,
        AutomaticDecompression = DecompressionMethods.None,
        MaxResponseHeadersLength = 16,
        MaxResponseDrainSize = 0
    }) { Timeout = Timeout.InfiniteTimeSpan };

    public async Task<IReadOnlyList<SponsorSegment>> FetchAsync(string videoId, double duration, IReadOnlyCollection<string> categories,
        CancellationToken cancellationToken = default)
    {
        if (videoId is not { Length: 11 } || !videoId.All(c => char.IsAsciiLetterOrDigit(c) || c is '-' or '_') ||
            !double.IsFinite(duration) || duration <= 0 || cancellationToken.IsCancellationRequested) return [];
        var requested = Categories.Select(c => c.Id).Where(id => categories.Contains(id, StringComparer.Ordinal)).ToArray();
        if (requested.Length == 0) return [];
        var hash = SHA256.HashData(Encoding.ASCII.GetBytes(videoId));
        string prefix = Convert.ToHexStringLower(hash.AsSpan(0, 2));
        string query = Uri.EscapeDataString(JsonSerializer.Serialize(requested));
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        deadline.CancelAfter(TimeSpan.FromSeconds(4));
        var token = deadline.Token;
        try
        {
            using var request = new HttpRequestMessage(HttpMethod.Get,
                $"https://sponsor.ajay.app/api/skipSegments/{prefix}?categories={query}&actionTypes=%5B%22skip%22%5D");
            using var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, token).ConfigureAwait(false);
            if (response.StatusCode != HttpStatusCode.OK || response.Content.Headers.ContentLength > MaxBytes) return [];
            using var body = await response.Content.ReadAsStreamAsync(token).ConfigureAwait(false);
            using var bytes = new MemoryStream();
            var buffer = new byte[8192];
            while (true)
            {
                int read = await body.ReadAsync(buffer.AsMemory(0, (int)Math.Min(buffer.Length, MaxBytes + 1 - bytes.Length)), token).ConfigureAwait(false);
                if (read == 0) break;
                if (bytes.Length + read > MaxBytes) return [];
                bytes.Write(buffer, 0, read);
            }
            token.ThrowIfCancellationRequested();
            return Parse(bytes.GetBuffer().AsMemory(0, (int)bytes.Length), videoId, duration, requested);
        }
        catch (Exception error) when (error is HttpRequestException or IOException or OperationCanceledException or JsonException or InvalidOperationException)
        { return []; }
    }

    private static IReadOnlyList<SponsorSegment> Parse(ReadOnlyMemory<byte> bytes, string id, double duration, string[] requested)
    {
        using var document = JsonDocument.Parse(bytes, new JsonDocumentOptions { MaxDepth = 12, AllowDuplicateProperties = false });
        var rows = document.RootElement;
        if (rows.ValueKind != JsonValueKind.Array) return [];
        var segments = new HashSet<SponsorSegment>();
        foreach (var row in rows.EnumerateArray())
        {
            if (!Field(row, "videoID", JsonValueKind.String, out var video) || !video.ValueEquals(id) ||
                !Field(row, "segments", JsonValueKind.Array, out var entries)) continue;
            foreach (var entry in entries.EnumerateArray())
            {
                if (!Field(entry, "category", JsonValueKind.String, out var category) ||
                    !Field(entry, "actionType", JsonValueKind.String, out var action) || !action.ValueEquals("skip") ||
                    !Field(entry, "segment", JsonValueKind.Array, out var bounds) || bounds.GetArrayLength() != 2 ||
                    !Number(bounds[0], out double start) || !Number(bounds[1], out double end) ||
                    start < 0 || end <= start || end > duration) continue;
                // Zero (legacy submissions) or absent means the submitted duration is unknown.
                if (entry.TryGetProperty("videoDuration", out var recorded) &&
                    (!Number(recorded, out double supplied) || supplied < 0 || (supplied > 0 && Math.Abs(supplied - duration) > 2))) continue;
                var name = category.GetString();
                if (name is null || !requested.Contains(name, StringComparer.Ordinal)) continue;
                segments.Add(new(name, start, end));
                if (segments.Count > MaxSegments) return [];
            }
        }
        return Array.AsReadOnly(segments.OrderBy(s => s.Start).ThenByDescending(s => s.End)
            .ThenBy(s => s.Category, StringComparer.Ordinal).ToArray());
    }

    private static bool Field(JsonElement element, string name, JsonValueKind kind, out JsonElement value)
    {
        value = default;
        return element.ValueKind == JsonValueKind.Object && element.TryGetProperty(name, out value) && value.ValueKind == kind;
    }

    private static bool Number(JsonElement element, out double value)
    {
        value = 0;
        return element.ValueKind == JsonValueKind.Number && element.TryGetDouble(out value) && double.IsFinite(value);
    }

    public void Dispose() => http.Dispose();
}
