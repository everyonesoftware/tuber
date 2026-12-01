using System.Text.Json;
using System.Text.RegularExpressions;

namespace YourTube.Core;

public sealed partial class YouTubeClient
{
    private const string SavedListPickerPath = "youtubei/v1/playlist/get_add_to_playlist";
    private const string SavedListEditPath = "youtubei/v1/browse/edit_playlist";
    private const string SavedListCreatePath = "youtubei/v1/playlist/create";

    // Pinned MediaServiceCore PlaylistApiHelper uses AppClient.WEB for creation, not the TV picker profile.
    private const string SavedListWebVersion = "2.20260907.06.00";
    private const string SavedListWebAgent = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private const string AddSavedVideo = "ACTION_ADD_VIDEO";
    private const string RemoveSavedVideo = "ACTION_REMOVE_VIDEO_BY_VIDEO_ID";

    public Task<IReadOnlyList<SavedList>> GetSavedListsAsync(YouTubeSession session, YouTubeAccount account,
        string videoId, CancellationToken cancellationToken = default) => SafeAsync<IReadOnlyList<SavedList>>(async () =>
    {
        ValidateSavedListRequest(session, account, videoId, cancellationToken);
        var response = await PostSavedListPickerAsync(session, account.PageId, videoId, cancellationToken);
        cancellationToken.ThrowIfCancellationRequested();
        return ReadSavedLists(response, videoId);
    }, cancellationToken);

    public Task SetSavedListMembershipAsync(YouTubeSession session, YouTubeAccount account,
        string videoId, string listId, bool enabled, CancellationToken cancellationToken = default) => SafeAsync(async () =>
    {
        ValidateSavedListRequest(session, account, videoId, cancellationToken);
        if (!IsMutableSavedListId(listId)) throw InvalidArgument();
        await EditSavedListAsync(session, account.PageId, videoId, listId, enabled, cancellationToken);
        return true;
    }, cancellationToken);

    public Task<string> CreateSavedListAsync(YouTubeSession session, YouTubeAccount account,
        string videoId, string title, SavedListVisibility visibility, CancellationToken cancellationToken = default) => SafeAsync(async () =>
    {
        ValidateSavedListRequest(session, account, videoId, cancellationToken);
        if (string.IsNullOrWhiteSpace(title) || title.Any(char.IsControl)) throw InvalidArgument();
        // ytmusicapi's playlist/create corroborates the privacyStatus field and uppercase values.
        var privacyStatus = visibility switch
        {
            SavedListVisibility.Private => "PRIVATE",
            SavedListVisibility.Unlisted => "UNLISTED",
            SavedListVisibility.Public => "PUBLIC",
            _ => throw InvalidArgument()
        };
        var response = await PostAsync(SavedListCreatePath, new
        {
            context = SavedListWebContext(account.PageId), racyCheckOk = true, contentCheckOk = true,
            title, videoIds = new[] { videoId }, privacyStatus
        }, cancellationToken, session: session, pageId: account.PageId);
        cancellationToken.ThrowIfCancellationRequested();
        var fields = new VideoActionEvidence();
        var listId = SubscriptionString(fields.At(response, "playlistId"));
        var status = fields.At(response, "status");
        if (fields.Invalid) throw Invalid();
        RequireSuccessfulStatus(status);
        return listId is not null && IsCustomSavedListId(listId) ? listId : throw Invalid();
    }, cancellationToken);

    private void ValidateSavedListRequest(YouTubeSession session, YouTubeAccount account, string videoId, CancellationToken ct)
    {
        ct.ThrowIfCancellationRequested();
        ValidateSession(session);
        if (account is null || videoId is null || !IsWatchVideoId(videoId) ||
            (account.PageId is { } pageId && (pageId.Length == 0 || !IsSavedListToken(pageId.AsSpan())))) throw InvalidArgument();
    }

    private static object SavedListWebContext(string? pageId) => new
    {
        client = new
        {
            clientName = "WEB", clientVersion = SavedListWebVersion, clientScreen = "WATCH", userAgent = SavedListWebAgent,
            browserName = "Chrome", browserVersion = "124.0.0.0", hl = "en", gl = "US",
            acceptLanguage = "en", acceptRegion = "US", utcOffsetMinutes = "0"
        },
        user = TvUser(pageId)
    };

    private Task<JsonElement> PostSavedListPickerAsync(YouTubeSession session, string? pageId, string videoId, CancellationToken ct) =>
        PostAsync(SavedListPickerPath, new
        {
            context = Context(pageId), racyCheckOk = true, contentCheckOk = true, videoIds = new[] { videoId }
        }, ct, session: session, pageId: pageId);

    private async Task EditSavedListAsync(YouTubeSession session, string? pageId, string videoId, string listId, bool enabled, CancellationToken ct)
    {
        var response = await PostAsync(SavedListEditPath, new
        {
            context = Context(pageId), racyCheckOk = true, contentCheckOk = true, playlistId = listId,
            actions = new[]
            {
                enabled ? (object)new { action = AddSavedVideo, addedVideoId = videoId }
                    : new { action = RemoveSavedVideo, removedVideoId = videoId }
            }
        }, ct, session: session, pageId: pageId);
        ct.ThrowIfCancellationRequested();
        RequireVideoAccountActionAcknowledgement(response);
    }

    private static bool IsMutableSavedListId(string? id) => id is not null && (id == WatchLaterPlaylistId ||
        IsCustomSavedListId(id) || (id.Length == 24 && id.StartsWith("FL", StringComparison.Ordinal) && IsSavedListToken(id.AsSpan(2))));

    private static bool IsCustomSavedListId(string id) =>
        id.Length == 34 && id.StartsWith("PL", StringComparison.Ordinal) && IsSavedListToken(id.AsSpan(2));

    private static bool IsSavedListToken(ReadOnlySpan<char> token)
    {
        foreach (var c in token)
            if (!char.IsAsciiLetterOrDigit(c) && c is not ('_' or '-')) return false;
        return true;
    }

    private static IReadOnlyList<SavedList> ReadSavedLists(JsonElement response, string videoId)
    {
        var envelope = new VideoActionEvidence();
        var contents = envelope.At(response, "contents");
        var entry = ArrayItems(contents).FirstOrDefault();
        var options = envelope.At(entry, "addToPlaylistRenderer", "playlists");
        if (envelope.Invalid || options.ValueKind != JsonValueKind.Array ||
            ArrayItems(contents).Skip(1).Any(item => NamedFields(item, "addToPlaylistRenderer").Any())) throw Invalid();

        var rows = new List<SavedList>();
        var seen = new HashSet<string>(StringComparer.Ordinal);
        var excluded = new HashSet<string>(StringComparer.Ordinal);
        foreach (var item in options.EnumerateArray())
        {
            // Register every declared ID before rejecting a row, so duplicate/malformed rows cannot leave
            // a second occurrence writable depending on JSON property or row order.
            var renderers = NamedFields(item, "playlistAddToOptionRenderer").ToArray();
            var ids = renderers.SelectMany(renderer => NamedFields(renderer, "playlistId")).ToArray();
            foreach (var id in ids.Select(SubscriptionString).OfType<string>().Where(IsMutableSavedListId))
                if (!seen.Add(id) || renderers.Length != 1 || ids.Length != 1) excluded.Add(id);
            if (renderers.Length != 1 || ids.Length != 1 || SubscriptionString(ids[0]) is not { } listId || !IsMutableSavedListId(listId)) continue;

            var option = renderers[0];
            if (!SavedListActionMatches(option, listId, videoId, true) || !SavedListActionMatches(option, listId, videoId, false))
            {
                excluded.Add(listId);
                continue;
            }
            var title = ReadSavedListTitle(option);
            if (string.IsNullOrWhiteSpace(title)) continue;
            var visibility = listId == WatchLaterPlaylistId ? SavedListVisibility.Private : UniqueSavedListString(option, "privacy") switch
            {
                "PRIVATE" => SavedListVisibility.Private,
                "UNLISTED" => SavedListVisibility.Unlisted,
                "PUBLIC" => SavedListVisibility.Public,
                _ => (SavedListVisibility?)null
            };
            bool? containsVideo = UniqueSavedListString(option, "containsSelectedVideos") switch
            {
                "ALL" => true, "NONE" => false, _ => null
            };
            rows.Add(new(listId, title, visibility, containsVideo) { ThumbnailUri = ReadSavedListThumbnail(option) });
        }
        return rows.Where(row => !excluded.Contains(row.Id)).ToArray();
    }

    private static IEnumerable<JsonElement> NamedFields(JsonElement node, string key) => node.ValueKind == JsonValueKind.Object
        ? node.EnumerateObject().Where(property => property.NameEquals(key)).Select(property => property.Value) : [];

    private static string? UniqueSavedListString(JsonElement node, string key)
    {
        var fields = new VideoActionEvidence();
        var value = fields.At(node, key);
        return fields.Invalid ? null : SubscriptionString(value);
    }

    private static string? ReadSavedListTitle(JsonElement option)
    {
        var fields = new VideoActionEvidence();
        var title = fields.At(option, "title");
        var simple = fields.At(title, "simpleText");
        var runs = fields.At(title, "runs");
        if (fields.Invalid) return null;
        if (simple.ValueKind != JsonValueKind.Undefined) return SubscriptionString(simple);
        if (runs.ValueKind != JsonValueKind.Array) return null;
        var parts = runs.EnumerateArray().Select(run => UniqueSavedListString(run, "text")).ToArray();
        return parts.Any(part => part is null) ? null : string.Concat(parts);
    }

    private static bool SavedListActionMatches(JsonElement option, string listId, string videoId, bool add)
    {
        var fields = new VideoActionEvidence();
        var service = fields.At(option, add ? "addToPlaylistServiceEndpoint" : "removeFromPlaylistServiceEndpoint");
        if (service.ValueKind == JsonValueKind.Undefined) return !fields.Invalid;
        // A present command is only corroborating evidence; never send its path, tracking or payload.
        var edit = fields.At(service, "playlistEditEndpoint");
        var actions = fields.At(edit, "actions");
        if (SubscriptionString(fields.At(edit, "playlistId")) != listId ||
            actions.ValueKind != JsonValueKind.Array || actions.GetArrayLength() != 1) return false;
        var action = actions[0];
        var verb = SubscriptionString(fields.At(action, "action"));
        var target = SubscriptionString(fields.At(action, add ? "addedVideoId" : "removedVideoId"));
        var oppositeTarget = fields.At(action, add ? "removedVideoId" : "addedVideoId");
        return !fields.Invalid && verb == (add ? AddSavedVideo : RemoveSavedVideo) && target == videoId &&
            oppositeTarget.ValueKind == JsonValueKind.Undefined;
    }

    private static Uri? ReadSavedListThumbnail(JsonElement option)
    {
        var fields = new VideoActionEvidence();
        var thumbnails = fields.At(option, "thumbnailRenderer", "playlistVideoThumbnailRenderer", "thumbnail", "thumbnails");
        if (fields.Invalid) return null;
        foreach (var candidate in ArrayItems(thumbnails))
        {
            if (UniqueSavedListString(candidate, "url") is not { } url || url.Length > 100) continue;
            if (url.StartsWith("//", StringComparison.Ordinal)) url = "https:" + url;
            if (Regex.IsMatch(url, @"\Ahttps://i\.ytimg\.com/vi/[A-Za-z0-9_-]{11}/(?:default|mqdefault|hqdefault)\.jpg\z"))
                return new Uri(url);
        }
        return null;
    }
}
