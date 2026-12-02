using System.Net;
using System.Net.Http.Json;
using System.Runtime.CompilerServices;
using System.Text.Json;

namespace YourTube.Core;

public sealed partial class YouTubeClient
{
    private const string SavedListsBrowseId = "FEplaylist_aggregation";
    private const string LikedVideosPlaylistId = "LL";
    private const int MaxLibraryBrowseBytes = 4 * 1024 * 1024;
    private const int MaxLibraryBrowseItems = 512;
    private const string LibraryCursorPrefix = "yourtube-library:";
    private static readonly JsonElement EmptyLibraryRows = JsonElement.Parse("[]");
    private readonly ConditionalWeakTable<YouTubeAccount, LibraryCursors> libraryCursors = new();

    public Task<SavedListsPage> GetSavedListsPageAsync(YouTubeSession session, YouTubeAccount account,
        string? continuation = null, CancellationToken cancellationToken = default) => SafeAsync(async () =>
    {
        ValidateLibraryBrowse(session, account, cancellationToken);
        var cursor = ResolveLibraryCursor(account, SavedListsBrowseId, continuation);
        var response = await BrowseLibraryAsync(session, account, SavedListsBrowseId, cursor, cancellationToken);
        var (rows, next) = cursor is null ? InitialLibraryBody(response, playlistId: null) : ContinuedLibraryBody(response, null);
        var lists = new List<SavedListSummary>();
        var seen = new HashSet<string>(StringComparer.Ordinal);
        foreach (var item in rows.EnumerateArray())
        {
            if (ReadLibraryList(item) is { } list && seen.Add(list.Id)) lists.Add(list);
        }
        if (lists.Count == 0 && rows.GetArrayLength() != 0 && next is null && !rows.EnumerateArray().All(IsLikedListRow)) throw Invalid();
        cancellationToken.ThrowIfCancellationRequested();
        return new SavedListsPage(lists, IssueLibraryCursor(account, SavedListsBrowseId, next),
            lists.Count == 0 && next is null ? "No saved lists were returned." : null);
    }, cancellationToken);

    private async Task<JsonElement> BrowseLibraryAsync(YouTubeSession session, YouTubeAccount account,
        string browseId, string? cursor, CancellationToken ct)
    {
        await BootstrapAsync(ct);
        ct.ThrowIfCancellationRequested();
        var payload = new Dictionary<string, object?>
        {
            ["context"] = Context(account.PageId), ["racyCheckOk"] = true, ["contentCheckOk"] = true,
            [cursor is null ? "browseId" : "continuation"] = cursor ?? browseId
        };
        using var request = new HttpRequestMessage(HttpMethod.Post, "https://www.youtube.com/youtubei/v1/browse")
            { Content = JsonContent.Create(payload) };
        request.Headers.Referrer = new Uri("https://www.youtube.com/tv");
        request.Headers.TryAddWithoutValidation("User-Agent", UserAgent);
        request.Headers.Authorization = new("Bearer", session.AccessToken);
        if (account.PageId is { } pageId) request.Headers.Add("X-Goog-PageId", pageId);

        // ResponseHeadersRead lets us enforce a byte cap on chunked bodies as well as advertised lengths.
        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(ct);
        deadline.CancelAfter(http.Timeout);
        using var response = await http.SendAsync(request, HttpCompletionOption.ResponseHeadersRead, deadline.Token);
        if (response.StatusCode is HttpStatusCode.Unauthorized or HttpStatusCode.Forbidden) throw AuthRequired();
        if ((int)response.StatusCode == 429) throw new YouTubeException("rate_limited", "YouTube is rate limiting requests. Try again later.");
        if ((int)response.StatusCode >= 500) throw new YouTubeException("service_unavailable", "YouTube is temporarily unavailable.");
        if (response.Content.Headers.ContentLength > MaxLibraryBrowseBytes) throw Invalid();
        using var stream = await response.Content.ReadAsStreamAsync(deadline.Token);
        using var bytes = new MemoryStream();
        var buffer = new byte[16 * 1024];
        int read;
        while ((read = await stream.ReadAsync(buffer, deadline.Token)) != 0)
        {
            if (bytes.Length + read > MaxLibraryBrowseBytes) throw Invalid();
            bytes.Write(buffer, 0, read);
        }
        ct.ThrowIfCancellationRequested();
        bytes.Position = 0;
        using var document = await JsonDocument.ParseAsync(bytes, new JsonDocumentOptions { MaxDepth = 64 }, deadline.Token);
        var root = document.RootElement;
        var error = LibraryField(root, "error");
        if (LibraryString(LibraryField(error, "status")) is "UNAUTHENTICATED" or "PERMISSION_DENIED" ||
            LibraryString(error) is "invalid_grant" or "access_denied" or "expired_token" or "invalid_token" or "authorization_required" ||
            At(root, "responseContext", "mainAppWebResponseContext", "loggedOut").ValueKind == JsonValueKind.True ||
            LibraryField(root, "tvSignInRenderer").ValueKind == JsonValueKind.Object ||
            At(root, "contents", "tvBrowseRenderer", "content", "tvSignInRenderer").ValueKind == JsonValueKind.Object ||
            At(root, "contents", "tvBrowseRenderer", "content", "tvSurfaceContentRenderer", "content", "tvSignInRenderer").ValueKind == JsonValueKind.Object)
            throw AuthRequired();
        if (error.ValueKind != JsonValueKind.Undefined || !response.IsSuccessStatusCode)
            throw new YouTubeException("request_failed", "YouTube rejected the request.");
        if (root.ValueKind != JsonValueKind.Object) throw Invalid();
        ct.ThrowIfCancellationRequested();
        return root.Clone();
    }

    private void ValidateLibraryBrowse(YouTubeSession session, YouTubeAccount account, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        ValidateSession(session);
        if (account is null || account.PageId is { } pageId && (pageId.Length is 0 or > 256 || !IsSavedListToken(pageId)))
            throw InvalidArgument();
    }

    private sealed record LibraryBody(JsonElement Rows, string? Cursor);

    private static LibraryBody InitialLibraryBody(JsonElement response, string? playlistId)
    {
        var surface = LibraryPath(response, "contents", "tvBrowseRenderer", "content", "tvSurfaceContentRenderer", "content");
        // The pinned TV playlist fixture uses the right column; the left column is metadata/actions.
        var columns = playlistId is null ? default : LibraryField(surface, "twoColumnRenderer");
        if (columns.ValueKind != JsonValueKind.Undefined)
        {
            var right = LibraryField(columns, "rightColumn");
            // Only a blank Likes column qualifies. An unknown renderer or competing body isn't an empty playlist.
            if (playlistId == LikedVideosPlaylistId && right.ValueKind == JsonValueKind.Object && !right.EnumerateObject().MoveNext() &&
                MissingLibraryFields(surface, "gridRenderer", "sectionListRenderer", "continuations") &&
                MissingLibraryFields(columns, "continuations") &&
                MissingLibraryFields(response, "continuationContents", "onResponseReceivedActions", "onResponseReceivedEndpoints", "onResponseReceivedCommands"))
            {
                ValidateLibraryPlaylist(columns, LikedVideosPlaylistId);
                return new(EmptyLibraryRows, null);
            }
            var playlist = LibraryField(right, "playlistVideoListRenderer");
            return ReadLibraryBody(playlist, ReadLibraryRows(playlist, "contents"), playlistId);
        }
        return LibrarySurfaceBody(surface, playlistId);
    }

    private static bool MissingLibraryFields(JsonElement body, params string[] keys) =>
        keys.All(key => LibraryField(body, key).ValueKind == JsonValueKind.Undefined);

    private static LibraryBody LibrarySurfaceBody(JsonElement surface, string? playlistId)
    {
        var grid = LibraryField(surface, "gridRenderer");
        if (grid.ValueKind != JsonValueKind.Undefined)
            return ReadLibraryBody(grid, ReadLibraryRows(grid, "items"), playlistId);
        return ReadLibrarySection(LibraryField(surface, "sectionListRenderer"), playlistId);
    }

    private static LibraryBody ReadLibrarySection(JsonElement section, string? playlistId)
    {
        var rows = ReadLibraryRows(section, "contents");
        var outer = ReadLibraryBody(section, rows, playlistId);
        // The pinned TV browse fallback uses the first actual shelf, not every promo/recommended row.
        foreach (var row in rows.EnumerateArray())
        {
            if (row.ValueKind != JsonValueKind.Object) throw Invalid();
            var shelf = LibraryField(row, "shelfRenderer");
            if (shelf.ValueKind == JsonValueKind.Undefined) continue;
            var content = LibraryField(shelf, "content");
            foreach (var key in new[] { "horizontalListRenderer", "expandedShelfContentsRenderer", "gridRenderer" })
            {
                var body = LibraryField(content, key);
                if (body.ValueKind == JsonValueKind.Undefined) continue;
                var inner = ReadLibraryBody(body, ReadLibraryRows(body, "items"), playlistId);
                return inner with { Cursor = outer.Cursor ?? inner.Cursor };
            }
            throw Invalid();
        }
        return outer;
    }

    private static LibraryBody ReadLibraryBody(JsonElement body, JsonElement rows, string? playlistId)
    {
        if (rows.ValueKind != JsonValueKind.Array || rows.GetArrayLength() > MaxLibraryBrowseItems) throw Invalid();
        if (playlistId is not null) ValidateLibraryPlaylist(body, playlistId);
        return new(rows, ReadLibraryCursor(body, rows));
    }

    private static void ValidateLibraryPlaylist(JsonElement body, string playlistId)
    {
        var supplied = LibraryField(body, "playlistId");
        if (supplied.ValueKind != JsonValueKind.Undefined && LibraryString(supplied) != playlistId) throw Invalid();
    }

    private static JsonElement ReadLibraryRows(JsonElement body, string key)
    {
        var items = LibraryField(body, key);
        if (items.ValueKind != JsonValueKind.Array || items.GetArrayLength() > MaxLibraryBrowseItems) throw Invalid();
        return items;
    }

    private static LibraryBody ContinuedLibraryBody(JsonElement response, string? playlistId)
    {
        // Do not fall back to co-present initial contents or accept a header/action as a page body.
        var wrapper = LibraryField(response, "continuationContents");
        if (wrapper.ValueKind is not (JsonValueKind.Undefined or JsonValueKind.Object)) throw Invalid();
        LibraryBody? selected = null;
        void Select(LibraryBody candidate)
        {
            if (selected is not null) throw Invalid();
            selected = candidate;
        }
        LibraryBody ReadCommandBody(JsonElement command)
        {
            var target = LibraryField(command, "targetId");
            if (target.ValueKind != JsonValueKind.Undefined)
            {
                var value = LibraryString(target);
                bool matches = playlistId is null ? value == SavedListsBrowseId :
                    value == playlistId || value == "VL" + playlistId || value == "playlist-video-list-" + playlistId;
                if (!matches) throw Invalid();
            }
            return ReadLibraryBody(command, ReadLibraryRows(command, "continuationItems"), playlistId);
        }
        foreach (var key in new[] { "horizontalListContinuation", "gridContinuation", "playlistVideoListContinuation", "sectionListContinuation" })
        {
            var body = LibraryField(wrapper, key);
            if (body.ValueKind == JsonValueKind.Undefined) continue;
            if (playlistId is null && key == "playlistVideoListContinuation") throw Invalid();
            Select(key == "sectionListContinuation" ? ReadLibrarySection(body, playlistId) :
                ReadLibraryBody(body, LibraryRowsFromContainer(body), playlistId));
        }
        var surface = LibraryField(wrapper, "tvSurfaceContentContinuation");
        if (surface.ValueKind != JsonValueKind.Undefined)
            Select(LibrarySurfaceBody(LibraryField(surface, "content"), playlistId));
        if (selected is not null) return selected;

        foreach (var key in new[] { "onResponseReceivedActions", "onResponseReceivedEndpoints", "onResponseReceivedCommands" })
        {
            var actions = LibraryField(response, key);
            if (actions.ValueKind == JsonValueKind.Undefined) continue;
            if (actions.ValueKind != JsonValueKind.Array || actions.GetArrayLength() > 32) throw Invalid();
            foreach (var action in actions.EnumerateArray())
            {
                if (action.ValueKind != JsonValueKind.Object) throw Invalid();
                var append = LibraryField(action, "appendContinuationItemsAction");
                if (append.ValueKind != JsonValueKind.Undefined)
                    Select(ReadCommandBody(append));
                var reload = LibraryField(action, "reloadContinuationItemsCommand");
                if (reload.ValueKind == JsonValueKind.Undefined) continue;
                switch (LibraryString(LibraryField(reload, "slot")))
                {
                    case "RELOAD_CONTINUATION_SLOT_HEADER": break;
                    case "RELOAD_CONTINUATION_SLOT_BODY": Select(ReadCommandBody(reload)); break;
                    default: throw Invalid();
                }
            }
        }
        return selected ?? throw Invalid();
    }

    private static JsonElement LibraryRowsFromContainer(JsonElement body)
    {
        var items = LibraryField(body, "items");
        var contents = LibraryField(body, "contents");
        if (items.ValueKind != JsonValueKind.Undefined && contents.ValueKind != JsonValueKind.Undefined) throw Invalid();
        return items.ValueKind == JsonValueKind.Undefined ? contents : items;
    }

    private static string? ReadLibraryCursor(JsonElement body, JsonElement rows)
    {
        string? cursor = null;
        void Accept(JsonElement value)
        {
            if (LibraryString(value) is not { Length: > 0 and <= 4096 } token ||
                token.Any(c => !char.IsAsciiLetterOrDigit(c) && c is not ('_' or '-' or '.' or '%' or '=' or '+' or '/')) ||
                cursor is not null && cursor != token) throw Invalid();
            cursor = token;
        }
        var continuations = LibraryField(body, "continuations");
        if (continuations.ValueKind != JsonValueKind.Undefined)
        {
            if (continuations.ValueKind != JsonValueKind.Array || continuations.GetArrayLength() > 16) throw Invalid();
            foreach (var item in continuations.EnumerateArray())
                Accept(LibraryPath(item, "nextContinuationData", "continuation"));
        }
        foreach (var row in rows.EnumerateArray())
        {
            var item = LibraryField(row, "continuationItemRenderer");
            if (item.ValueKind == JsonValueKind.Undefined) continue;
            var command = LibraryPath(item, "continuationEndpoint", "continuationCommand");
            var request = LibraryField(command, "request");
            if (request.ValueKind != JsonValueKind.Undefined && LibraryString(request) != "CONTINUATION_REQUEST_TYPE_BROWSE") throw Invalid();
            Accept(LibraryField(command, "token"));
        }
        return cursor;
    }

    private string? ResolveLibraryCursor(YouTubeAccount account, string route, string? handle)
    {
        if (handle is null) return null;
        if (handle.Length == LibraryCursorPrefix.Length + 32 && handle.StartsWith(LibraryCursorPrefix, StringComparison.Ordinal) &&
            libraryCursors.TryGetValue(account, out var cursors) && cursors.Resolve(route, handle) is { } token) return token;
        throw InvalidArgument();
    }

    private string? IssueLibraryCursor(YouTubeAccount account, string route, string? cursor) =>
        cursor is null ? null : libraryCursors.GetValue(account, _ => new()).Issue(route, cursor);

    // Scoped to the client's exact account snapshot, not a display name or reusable null owner page ID.
    // That snapshot can survive access-token renewal, but account enumeration creates new objects.
    private sealed class LibraryCursors
    {
        private readonly object gate = new();
        private readonly Dictionary<string, (string Route, string Token)> handles = new(StringComparer.Ordinal);
        private readonly Dictionary<(string Route, string Token), string> tokens = [];
        private readonly Queue<string> order = new();

        internal string? Resolve(string route, string handle)
        {
            lock (gate) return handles.TryGetValue(handle, out var entry) && entry.Route == route ? entry.Token : null;
        }

        internal string Issue(string route, string token)
        {
            lock (gate)
            {
                if (tokens.TryGetValue((route, token), out var handle)) return handle;
                if (order.Count == 256)
                {
                    var retired = order.Dequeue();
                    handles.Remove(retired, out var old);
                    tokens.Remove(old);
                }
                handle = LibraryCursorPrefix + Guid.NewGuid().ToString("N");
                handles.Add(handle, (route, token));
                tokens.Add((route, token), handle);
                order.Enqueue(handle);
                return handle;
            }
        }
    }

    private static SavedListSummary? ReadLibraryList(JsonElement item)
    {
        if (item.ValueKind != JsonValueKind.Object) throw Invalid();
        var tile = LibraryField(item, "tileRenderer");
        var grid = LibraryField(item, "gridPlaylistRenderer");
        var playlist = LibraryField(item, "playlistRenderer");
        var lockup = LibraryField(item, "lockupViewModel");
        var rich = LibraryPath(item, "richItemRenderer", "content");
        if (rich.ValueKind != JsonValueKind.Undefined) lockup = LibraryField(rich, "lockupViewModel");
        if (tile.ValueKind != JsonValueKind.Undefined && tile.ValueKind != JsonValueKind.Object) throw Invalid();
        string? id;
        string title;
        if (LibraryString(LibraryField(tile, "contentType")) == "TILE_CONTENT_TYPE_PLAYLIST")
        {
            id = LibraryListId(LibraryField(tile, "onSelectCommand"));
            title = Text(LibraryPath(tile, "metadata", "tileMetadataRenderer", "title"));
        }
        else if (grid.ValueKind != JsonValueKind.Undefined || playlist.ValueKind != JsonValueKind.Undefined)
        {
            var renderer = grid.ValueKind != JsonValueKind.Undefined ? grid : playlist;
            id = LibraryString(LibraryField(renderer, "playlistId"));
            var routedId = LibraryListId(LibraryField(renderer, "navigationEndpoint"));
            if (routedId is not null && id != routedId) throw Invalid();
            title = Text(LibraryField(renderer, "title"));
        }
        else if (LibraryString(LibraryField(lockup, "contentType")) == "LOCKUP_CONTENT_TYPE_PLAYLIST")
        {
            id = LibraryString(LibraryField(lockup, "contentId"));
            var routedId = LibraryListId(LibraryPath(lockup, "rendererContext", "commandContext", "onTap", "innertubeCommand"));
            if (routedId is not null && id != routedId) throw Invalid();
            title = Text(LibraryPath(lockup, "metadata", "lockupMetadataViewModel", "title"));
        }
        else return null;
        if (id == LikedVideosPlaylistId) return null;
        if (!IsLibrarySavedListId(id) || string.IsNullOrWhiteSpace(title) || title.Length > 512) throw Invalid();
        return new(id!, title);
    }

    private static bool IsLibrarySavedListId(string? id) => IsMutableSavedListId(id) ||
        (id is { Length: 18 } && id.StartsWith("PL", StringComparison.Ordinal) && IsSavedListToken(id.AsSpan(2)));

    private static bool IsLikedListRow(JsonElement item) =>
        LibraryString(LibraryPath(item, "gridPlaylistRenderer", "playlistId")) == LikedVideosPlaylistId ||
        LibraryString(LibraryPath(item, "playlistRenderer", "playlistId")) == LikedVideosPlaylistId ||
        LibraryString(LibraryPath(item, "tileRenderer", "contentType")) == "TILE_CONTENT_TYPE_PLAYLIST" &&
            LibraryListId(LibraryPath(item, "tileRenderer", "onSelectCommand")) == LikedVideosPlaylistId;

    private static string? LibraryListId(JsonElement endpoint)
    {
        var browse = LibraryPath(endpoint, "browseEndpoint", "browseId");
        string? id = null;
        if (browse.ValueKind != JsonValueKind.Undefined)
        {
            var value = LibraryString(browse);
            if (value is null || !value.StartsWith("VL", StringComparison.Ordinal)) throw Invalid();
            id = value[2..];
        }
        foreach (var key in new[] { "watchPlaylistEndpoint", "watchEndpoint" })
        {
            var playlistId = LibraryPath(endpoint, key, "playlistId");
            if (playlistId.ValueKind == JsonValueKind.Undefined) continue;
            if (LibraryString(playlistId) is not { } current || id is not null && id != current) throw Invalid();
            id = current;
        }
        return id;
    }

    private static string? LibraryString(JsonElement item) => item.ValueKind == JsonValueKind.String ? item.GetString() : null;

    private static JsonElement LibraryPath(JsonElement item, params string[] keys)
    {
        foreach (var key in keys) item = LibraryField(item, key);
        return item;
    }

    private static JsonElement LibraryField(JsonElement item, string key)
    {
        if (item.ValueKind != JsonValueKind.Object) return default;
        var value = default(JsonElement);
        foreach (var property in item.EnumerateObject())
        {
            if (!property.NameEquals(key)) continue;
            if (value.ValueKind != JsonValueKind.Undefined) throw Invalid();
            value = property.Value;
        }
        return value;
    }

    public Task<HistoryPage> GetLikedVideosAsync(YouTubeSession session, YouTubeAccount account,
        string? continuation = null, CancellationToken cancellationToken = default) =>
        GetLibraryVideosAsync(session, account, LikedVideosPlaylistId, continuation, cancellationToken);

    public Task<HistoryPage> GetSavedListVideosAsync(YouTubeSession session, YouTubeAccount account,
        SavedListSummary list, string? continuation = null, CancellationToken cancellationToken = default) =>
        GetLibraryVideosAsync(session, account, list?.Id, continuation, cancellationToken, requireSavedList: true);

    private Task<HistoryPage> GetLibraryVideosAsync(YouTubeSession session, YouTubeAccount account,
        string? playlistId, string? continuation, CancellationToken ct, bool requireSavedList = false) => SafeAsync(async () =>
    {
        ValidateLibraryBrowse(session, account, ct);
        if (requireSavedList && !IsLibrarySavedListId(playlistId)) throw InvalidArgument();
        var browseId = "VL" + playlistId;
        var cursor = ResolveLibraryCursor(account, browseId, continuation);
        JsonElement response = default, rows = default;
        var stage = "R";
        try
        {
            response = await BrowseLibraryAsync(session, account, browseId, cursor, ct);
            stage = "C";
            var body = cursor is null ? InitialLibraryBody(response, playlistId) : ContinuedLibraryBody(response, playlistId);
            rows = body.Rows;
            var next = body.Cursor;
            stage = "I";
            var videos = new List<HistoryVideo>();
            foreach (var item in rows.EnumerateArray())
                if (ReadLibraryVideo(item, playlistId!) is { } video) videos.Add(video);

            if (videos.Count == 0 && rows.GetArrayLength() != 0 && next is null && !rows.EnumerateArray().All(IsUnavailableLibraryVideo)) throw Invalid();
            if (!requireSavedList && cursor is null && videos.Count == 0 && next is not null &&
                !rows.EnumerateArray().All(row => LibraryField(row, "continuationItemRenderer").ValueKind == JsonValueKind.Object ||
                    IsUnavailableLibraryVideo(row))) throw Invalid();
            ct.ThrowIfCancellationRequested();
            return new HistoryPage(videos, IssueLibraryCursor(account, browseId, next), videos.Count != 0 || next is not null ? null : requireSavedList
                ? "No videos were returned for this saved list." : "No liked videos yet.");
        }
        catch (Exception error) when (!requireSavedList && cursor is null && !ct.IsCancellationRequested &&
            error is (YouTubeException { Code: "invalid_response" } or JsonException or InvalidOperationException))
        {
            throw LikesBrowseFailure(stage, response, rows);
        }
    }, ct);

    private static YouTubeException LikesBrowseFailure(string stage, JsonElement response, JsonElement rows)
    {
        // Only fixed paths and JSON kinds; no titles, arbitrary keys, or provider values.
        var parts = new List<string> { "LK-" + stage };
        void Add(string label, JsonElement value)
        {
            if (value.ValueKind == JsonValueKind.Undefined) return;
            parts.Add(label + ":" + (value.ValueKind switch
            {
                JsonValueKind.Object => "o",
                JsonValueKind.Array => "a",
                JsonValueKind.Null => "n",
                _ => "v"
            }));
        }

        var contents = At(response, "contents");
        var tv = At(contents, "tvBrowseRenderer", "content");
        var surface = At(tv, "tvSurfaceContentRenderer", "content");
        var columns = At(surface, "twoColumnRenderer");
        var right = At(columns, "rightColumn");
        var playlist = At(right, "playlistVideoListRenderer");
        var grid = At(surface, "gridRenderer");
        var section = At(surface, "sectionListRenderer");
        Add("F", contents);
        Add("T", tv);
        Add("N", At(tv, "tvSecondaryNavRenderer"));
        Add("S", surface);
        Add("W", columns);
        Add("Q", right);
        Add("P", playlist);
        Add("V", At(playlist, "contents"));
        Add("G", grid);
        Add("GI", At(grid, "items"));
        Add("L", section);
        Add("LI", At(section, "contents"));
        Add("K", At(response, "continuationContents"));
        foreach (var (label, container) in new[] { ("T", tv), ("S", surface), ("Q", right) })
        {
            Add(label + "M", At(container, "messageRenderer"));
            Add(label + "B", At(container, "backgroundPromoRenderer"));
        }
        if (rows.ValueKind == JsonValueKind.Array)
        {
            foreach (var (key, label) in new[] { ("messageRenderer", "IM"), ("backgroundPromoRenderer", "IB") })
            {
                Add(label, rows.EnumerateArray().Take(4).Select(row => At(row, key))
                    .FirstOrDefault(value => value.ValueKind != JsonValueKind.Undefined));
            }
        }
        if (stage == "C" && right.ValueKind == JsonValueKind.Object && playlist.ValueKind == JsonValueKind.Undefined)
        {
            Add("QT", At(right, "trackingParams"));
            // Record only the kinds of up to four other fields, not their names, values or order.
            var unknown = right.EnumerateObject().Take(5).ToArray();
            if (unknown.Length == 5) parts.Add("U:many");
            else
            {
                var contentFields = unknown.Where(field => !field.NameEquals("trackingParams")).ToArray();
                var kinds = contentFields.Select(field => field.Value.ValueKind switch
                    {
                        JsonValueKind.Object => 'o', JsonValueKind.Array => 'a', JsonValueKind.Null => 'n', _ => 'v'
                    }).ToArray();
                if (kinds.Length != 0)
                    parts.Add("U:" + string.Concat("oanv".Select(kind => (Kind: kind, Count: kinds.Count(value => value == kind)))
                        .Where(bucket => bucket.Count != 0).Select(bucket => $"{bucket.Count}{bucket.Kind}")));
                if (contentFields is [{ Value.ValueKind: JsonValueKind.Object } only])
                    AddLikesSingleColumnMarkers(parts, only);
            }
            Add("SK", At(surface, "continuations"));
            Add("WK", At(columns, "continuations"));
            Add("A", At(response, "onResponseReceivedActions"));
            Add("E", At(response, "onResponseReceivedEndpoints"));
            Add("D", At(response, "onResponseReceivedCommands"));
            var id = At(columns, "playlistId");
            if (id.ValueKind != JsonValueKind.Undefined)
            {
                bool matches = false;
                try { matches = id.ValueKind == JsonValueKind.String && id.ValueEquals(LikedVideosPlaylistId); }
                catch (InvalidOperationException) { /* An undecodable string is not a match. */ }
                parts.Add(matches ? "WI:m" : "WI:x");
            }
        }
        return new YouTubeException("invalid_response", "YouTube returned an unsupported response. Likes diagnostic: " + string.Join('/', parts));
    }

    private static void AddLikesSingleColumnMarkers(List<string> parts, JsonProperty field)
    {
        parts.Add(field.NameEquals("genericPromoRenderer") ? "QR:g" : "QR:u");
        bool emptyCopy = false, textSeen = false;
        foreach (var key in new[] { "title", "text", "message", "subtitle", "description", "bodyText", "headline" })
        {
            var text = At(field.Value, key);
            var candidate = text.ValueKind == JsonValueKind.String ? text : At(text, "simpleText");
            var runs = At(text, "runs");
            if (candidate.ValueKind != JsonValueKind.String && runs.ValueKind == JsonValueKind.Array && runs.GetArrayLength() == 1)
                candidate = At(runs[0], "text");
            if (candidate.ValueKind != JsonValueKind.String) continue;
            textSeen = true;
            try
            {
                emptyCopy |= candidate.ValueEquals("No videos in this playlist yet") ||
                    candidate.ValueEquals("No videos in this playlist yet.") || candidate.ValueEquals("This playlist has no videos") ||
                    candidate.ValueEquals("This playlist has no videos.") || candidate.ValueEquals("No liked videos yet") ||
                    candidate.ValueEquals("No liked videos yet.");
            }
            catch (InvalidOperationException) { /* Never report malformed provider text. */ }
        }
        parts.Add(emptyCopy ? "QZ:e" : textSeen ? "QZ:n" : "QZ:x");
    }

    private static bool IsUnavailableLibraryVideo(JsonElement item) =>
        new[] { "playlistVideoRenderer", "tileRenderer", "gridVideoRenderer", "videoRenderer" }.Any(key =>
            LibraryPath(item, key, "isPlayable").ValueKind == JsonValueKind.False);

    private static HistoryVideo? ReadLibraryVideo(JsonElement item, string playlistId)
    {
        if (item.ValueKind != JsonValueKind.Object) throw Invalid();
        var rich = LibraryPath(item, "richItemRenderer", "content");
        if (rich.ValueKind == JsonValueKind.Object) item = rich;
        foreach (var kind in new[] { "tileRenderer", "playlistVideoRenderer", "gridVideoRenderer", "videoRenderer", "lockupViewModel", "shortsLockupViewModel" })
        {
            var card = LibraryField(item, kind);
            if (card.ValueKind == JsonValueKind.Undefined) continue;
            if (card.ValueKind != JsonValueKind.Object) throw Invalid();
            if (LibraryField(card, "isPlayable").ValueKind == JsonValueKind.False) return null;
            var type = LibraryString(LibraryField(card, "contentType"));
            if (kind == "tileRenderer" && type is not ("TILE_CONTENT_TYPE_VIDEO" or "TILE_CONTENT_TYPE_SHORTS") ||
                kind == "lockupViewModel" && type != "LOCKUP_CONTENT_TYPE_VIDEO") return null;

            var endpoint = kind switch
            {
                "tileRenderer" => LibraryField(card, "onSelectCommand"),
                "lockupViewModel" => LibraryPath(card, "rendererContext", "commandContext", "onTap", "innertubeCommand"),
                "shortsLockupViewModel" => LibraryPath(card, "onTap", "innertubeCommand"),
                _ => LibraryField(card, "navigationEndpoint")
            };
            ValidateLibraryPlaylist(LibraryField(endpoint, "watchEndpoint"), playlistId);
            var watchId = LibraryField(LibraryField(endpoint, "watchEndpoint"), "videoId");
            var shortsId = LibraryPath(endpoint, "reelWatchEndpoint", "videoId");
            var id = LibraryString(kind switch
            {
                "tileRenderer" => type == "TILE_CONTENT_TYPE_SHORTS" ? shortsId : watchId,
                "lockupViewModel" => LibraryField(card, "contentId"),
                "shortsLockupViewModel" => shortsId,
                _ => LibraryField(card, "videoId")
            });
            var title = Text(kind switch
            {
                "tileRenderer" => LibraryPath(card, "metadata", "tileMetadataRenderer", "title"),
                "lockupViewModel" => LibraryPath(card, "metadata", "lockupMetadataViewModel", "title"),
                "shortsLockupViewModel" => LibraryPath(card, "overlayMetadata", "primaryText"),
                _ => LibraryField(card, "title")
            });
            if (id is null || !IsWatchVideoId(id) || watchId.ValueKind != JsonValueKind.Undefined && LibraryString(watchId) != id ||
                string.IsNullOrWhiteSpace(title) || title.Length > 1024) throw Invalid();
            // Keep the shared card metadata mapping, but only after the card's typed ID and title are proven.
            var parsed = ParseVideoCards([(kind, card)], includeShortTiles: true, allowTileStatsFirst: true).SingleOrDefault();
            return parsed is not null ? parsed with { VideoId = id, Title = title } : new(id, title, "", "", null);
        }
        return null;
    }
}
