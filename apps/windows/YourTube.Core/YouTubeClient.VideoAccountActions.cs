using System.Text.Json;

namespace YourTube.Core;

public sealed partial class YouTubeClient
{
    private const string WatchLaterPlaylistId = "WL";
    private const string VideoLikeButtonType = "TRANSPORT_CONTROLS_BUTTON_TYPE_LIKE_BUTTON";

    public Task<VideoAccountState> GetVideoAccountStateAsync(YouTubeSession session, YouTubeAccount account,
        string videoId, CancellationToken cancellationToken = default) =>
        GetVideoAccountStateAsync(session, account, videoId, TimeSpan.FromSeconds(10), cancellationToken);

    internal async Task<VideoAccountState> GetVideoAccountStateAsync(YouTubeSession session, YouTubeAccount account,
        string videoId, TimeSpan budget, CancellationToken cancellationToken)
    {
        cancellationToken.ThrowIfCancellationRequested();
        ValidateSession(session);
        if (account is null || videoId is null || !IsWatchVideoId(videoId)) throw InvalidArgument();

        using var deadline = CancellationTokenSource.CreateLinkedTokenSource(cancellationToken);
        deadline.CancelAfter(budget);
        var ct = deadline.Token;
        var like = TryReadAsync(VideoAccountAction.Like);
        var watchLater = TryReadAsync(VideoAccountAction.WatchLater);
        await Task.WhenAll(like, watchLater);
        cancellationToken.ThrowIfCancellationRequested();
        return new(await like, await watchLater);

        async Task<bool?> TryReadAsync(VideoAccountAction action)
        {
            try { return await GetVideoAccountValueAsync(session, account, videoId, action, ct).WaitAsync(ct); }
            catch (YouTubeException) { return null; }
            catch (OperationCanceledException) when (ct.IsCancellationRequested) { return null; }
        }
    }

    public Task<bool?> GetVideoAccountValueAsync(YouTubeSession session, YouTubeAccount account, string videoId,
        VideoAccountAction action, CancellationToken cancellationToken = default) => SafeAsync(async () =>
    {
        cancellationToken.ThrowIfCancellationRequested();
        ValidateSession(session);
        if (account is null || videoId is null || !IsWatchVideoId(videoId)) throw InvalidArgument();

        if (action == VideoAccountAction.Like)
        {
            var next = await PostAsync(SubscriptionWatchNextPath, new
            {
                context = Context(account.PageId), racyCheckOk = true, contentCheckOk = true, videoId
            }, cancellationToken, session: session, pageId: account.PageId);
            cancellationToken.ThrowIfCancellationRequested();
            return ReadVideoLikeState(next, videoId);
        }
        if (action == VideoAccountAction.WatchLater)
        {
            // The TV Add to playlist button opens a picker; it does not report Watch Later membership.
            var playlists = await PostAsync("youtubei/v1/playlist/get_add_to_playlist", new
            {
                context = Context(account.PageId), racyCheckOk = true, contentCheckOk = true, videoIds = new[] { videoId }
            }, cancellationToken, session: session, pageId: account.PageId);
            cancellationToken.ThrowIfCancellationRequested();
            return ReadWatchLaterState(playlists);
        }
        throw InvalidArgument();
    }, cancellationToken);

    public Task SetVideoAccountActionAsync(YouTubeSession session, YouTubeAccount account,
        string videoId, VideoAccountAction action, bool enabled, CancellationToken cancellationToken = default) => SafeAsync(async () =>
    {
        cancellationToken.ThrowIfCancellationRequested();
        ValidateSession(session);
        if (account is null || videoId is null || !IsWatchVideoId(videoId)) throw InvalidArgument();

        // Only fixed action paths and the supplied, validated video ID; no provider command is replayed.
        var payload = new Dictionary<string, object?>
        {
            ["context"] = Context(account.PageId), ["racyCheckOk"] = true, ["contentCheckOk"] = true
        };
        string path;
        switch (action)
        {
            case VideoAccountAction.Like:
                path = enabled ? "youtubei/v1/like/like" : "youtubei/v1/like/removelike";
                payload["target"] = new { videoId };
                break;
            case VideoAccountAction.WatchLater:
                path = "youtubei/v1/browse/edit_playlist";
                payload["playlistId"] = WatchLaterPlaylistId;
                payload["actions"] = new[]
                {
                    enabled ? (object)new { action = "ACTION_ADD_VIDEO", addedVideoId = videoId }
                        : new { action = "ACTION_REMOVE_VIDEO_BY_VIDEO_ID", removedVideoId = videoId }
                };
                break;
            default:
                throw InvalidArgument();
        }
        var response = await PostAsync(path, payload, cancellationToken, session: session, pageId: account.PageId);
        cancellationToken.ThrowIfCancellationRequested();

        // Upstream ActionResult models responseContext, not persisted state. Some edits also return a status.
        var fields = new VideoActionEvidence();
        var responseContext = fields.At(response, "responseContext");
        var status = fields.At(response, "status");
        if (fields.Invalid || responseContext.ValueKind != JsonValueKind.Object) throw Invalid();
        if (status.ValueKind != JsonValueKind.Undefined && SubscriptionString(status) != "STATUS_SUCCEEDED")
            throw new YouTubeException("request_failed", "YouTube rejected the request.");
        return true;
    }, cancellationToken);

    private static bool? ReadVideoLikeState(JsonElement response, string videoId)
    {
        var evidence = new VideoActionEvidence();
        var next = evidence.At(response, "contents", "singleColumnWatchNextResults");
        var section = ArrayItems(evidence.At(next, "results", "results", "contents")).FirstOrDefault();
        var entry = ArrayItems(evidence.At(section, "itemSectionRenderer", "contents")).FirstOrDefault();
        var metadata = evidence.At(entry, "videoMetadataRenderer");
        var replay = evidence.At(next, "autoplay", "autoplay", "replayVideoRenderer", "pivotVideoRenderer");
        var primaryId = evidence.At(metadata, "videoId");
        var replayId = evidence.At(replay, "videoId");
        var primaryMatches = SubscriptionString(primaryId) == videoId;
        var replayMatches = SubscriptionString(replayId) == videoId;
        if (!(primaryMatches || replayMatches) ||
            (!primaryMatches && primaryId.ValueKind != JsonValueKind.Undefined) ||
            (!replayMatches && replayId.ValueKind != JsonValueKind.Undefined)) return null;

        var controls = evidence.At(response, "transportControls", "transportControlsRenderer");
        var legacyLike = evidence.At(controls, "likeButton");
        evidence.ReadLikeStatus(evidence.At(metadata, "likeStatus"));
        evidence.ReadLikeStatus(evidence.At(metadata, "likeButton", "likeButtonRenderer", "likeStatus"));
        ReadToggle(evidence.At(legacyLike, "toggleButtonRenderer"));
        foreach (var item in ArrayItems(evidence.At(controls, "buttons")))
        {
            if (SubscriptionString(evidence.At(item, "type")) != VideoLikeButtonType) continue;
            var button = evidence.At(item, "button");
            evidence.ReadLikeStatus(evidence.At(button, "likeButtonRenderer", "likeStatus"));
            ReadToggle(evidence.At(button, "toggleButtonRenderer"));
        }
        return evidence.State;

        void ReadToggle(JsonElement toggle)
        {
            foreach (var key in new[] { "defaultServiceEndpoint", "toggledServiceEndpoint" })
            {
                var command = evidence.At(toggle, key);
                ReadTarget(evidence.At(command, "likeEndpoint"));
                ReadTarget(evidence.At(command, "authDeterminedCommand", "authenticatedCommand", "likeEndpoint"));
            }
            var toggled = evidence.At(toggle, "isToggled");
            if (toggled.ValueKind != JsonValueKind.Undefined)
                evidence.ReadState(toggled.ValueKind switch { JsonValueKind.True => true, JsonValueKind.False => false, _ => null });
        }

        void ReadTarget(JsonElement endpoint)
        {
            if (endpoint.ValueKind != JsonValueKind.Undefined &&
                SubscriptionString(evidence.At(endpoint, "target", "videoId")) != videoId)
                evidence.Invalid = true;
        }
    }

    private static bool? ReadWatchLaterState(JsonElement response)
    {
        // PlaylistInfoItem: only ALL/NONE state on built-in WL for this one selected video.
        // If the service omits WL, no membership claim can be made.
        var evidence = new VideoActionEvidence();
        var entry = ArrayItems(evidence.At(response, "contents")).FirstOrDefault();
        var options = evidence.At(entry, "addToPlaylistRenderer", "playlists");
        var matched = false;
        foreach (var item in ArrayItems(options))
        {
            var option = evidence.At(item, "playlistAddToOptionRenderer");
            if (SubscriptionString(evidence.At(option, "playlistId")) != WatchLaterPlaylistId) continue;
            if (matched) return null;
            matched = true;
            evidence.ReadState(SubscriptionString(evidence.At(option, "containsSelectedVideos")) switch
            {
                "ALL" => true, "NONE" => false, _ => null
            });
        }
        return evidence.State;
    }

    private sealed class VideoActionEvidence
    {
        private bool? state;
        public bool? State => Invalid ? null : state;
        public bool Invalid { get; set; }

        public void ReadLikeStatus(JsonElement rating)
        {
            if (rating.ValueKind == JsonValueKind.Undefined) return;
            ReadState(SubscriptionString(rating) switch { "LIKE" => true, "INDIFFERENT" or "DISLIKE" => false, _ => null });
        }

        public void ReadState(bool? value)
        {
            if (value is null || (state is not null && state != value)) Invalid = true;
            else state = value;
        }

        // Reject duplicate properties in the scoped evidence instead of accepting JsonElement's last value.
        public JsonElement At(JsonElement node, params string[] path)
        {
            foreach (var key in path)
            {
                if (node.ValueKind != JsonValueKind.Object) return default;
                var match = default(JsonElement);
                foreach (var property in node.EnumerateObject())
                {
                    if (!property.NameEquals(key)) continue;
                    if (match.ValueKind != JsonValueKind.Undefined) Invalid = true;
                    match = property.Value;
                }
                node = match;
            }
            return node;
        }
    }
}
