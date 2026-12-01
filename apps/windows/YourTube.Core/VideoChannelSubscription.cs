using System.Text.Json;

namespace YourTube.Core;

public sealed class VideoChannelSubscription(string channelId, string name, bool isSubscribed)
{
    public string ChannelId { get; } = channelId;
    public string Name { get; } = name;
    public bool IsSubscribed { get; } = isSubscribed;
}

public sealed partial class YouTubeClient
{
    private const string SubscriptionWatchNextPath = "youtubei/v1/next";

    public Task<VideoChannelSubscription?> GetVideoChannelSubscriptionAsync(YouTubeSession session, YouTubeAccount account,
        string videoId, CancellationToken cancellationToken = default) => SafeAsync<VideoChannelSubscription?>(async () =>
    {
        cancellationToken.ThrowIfCancellationRequested();
        ValidateSession(session);
        if (account is null || videoId is null || !IsWatchVideoId(videoId)) throw InvalidArgument();
        var json = await PostAsync(SubscriptionWatchNextPath, new
        {
            context = Context(account.PageId), racyCheckOk = true, contentCheckOk = true, videoId
        }, cancellationToken, session: session, pageId: account.PageId);
        cancellationToken.ThrowIfCancellationRequested();
        return ReadVideoChannelSubscription(json, videoId);
    }, cancellationToken);

    public Task SetChannelSubscriptionAsync(YouTubeSession session, YouTubeAccount account,
        VideoChannelSubscription channel, bool subscribed, CancellationToken cancellationToken = default) => SafeAsync(async () =>
    {
        cancellationToken.ThrowIfCancellationRequested();
        ValidateSession(session);
        if (account is null || !IsSubscriptionChannelId(channel?.ChannelId)) throw InvalidArgument();
        // Upstream uses empty params when not configuring mobile notifications.
        await PostAsync(subscribed ? "youtubei/v1/subscription/subscribe" : "youtubei/v1/subscription/unsubscribe", new
        {
            context = Context(account.PageId), racyCheckOk = true, contentCheckOk = true,
            channelIds = new[] { channel!.ChannelId }, @params = ""
        }, cancellationToken, session: session, pageId: account.PageId);
        cancellationToken.ThrowIfCancellationRequested();
        // The action response is an acknowledgement, not authoritative state.
        return true;
    }, cancellationToken);

    private static bool WatchNextLoggedOut(JsonElement response) =>
        At(response, "loggedOut").ValueKind == JsonValueKind.True ||
        At(response, "responseContext", "mainAppWebResponseContext", "loggedOut").ValueKind == JsonValueKind.True ||
        At(response, "tvSignInRenderer").ValueKind == JsonValueKind.Object ||
        At(response, "contents", "tvSignInRenderer").ValueKind == JsonValueKind.Object;

    private static VideoChannelSubscription? ReadVideoChannelSubscription(JsonElement json, string videoId)
    {
        bool ambiguous = false;
        // Inspect only the pinned primary metadata slot and the current player's controls, not pivot/autoplay suggestions.
        var next = Field(json, "contents", "singleColumnWatchNextResults");
        var section = ArrayItems(Field(next, "results", "results", "contents")).FirstOrDefault();
        var entry = ArrayItems(Field(section, "itemSectionRenderer", "contents")).FirstOrDefault();
        var metadata = Field(entry, "videoMetadataRenderer");
        if (metadata.ValueKind != JsonValueKind.Object) return null;
        var replay = Field(next, "autoplay", "autoplay", "replayVideoRenderer", "pivotVideoRenderer");
        if (SubscriptionString(Field(metadata, "videoId")) != videoId) return null;
        var replayId = Field(replay, "videoId");
        if (replayId.ValueKind != JsonValueKind.Undefined && SubscriptionString(replayId) != videoId) return null;

        string? channelId = null;
        string? primaryName = null, primaryTitle = null, transportName = null, replayName = null;
        bool? subscribed = null;
        ReadOwner(Field(metadata, "owner", "videoOwnerRenderer"), primary: true);

        var controls = Field(json, "transportControls", "transportControlsRenderer");
        ReadOwner(Field(controls, "channelButton", "videoOwnerRenderer"));
        ReadToggle(Field(controls, "subscribeButton", "toggleButtonRenderer"), requireAction: false);
        foreach (var item in ArrayItems(Field(controls, "buttons")))
        {
            switch (SubscriptionString(Field(item, "type")))
            {
                case "TRANSPORT_CONTROLS_BUTTON_TYPE_CHANNEL_BUTTON":
                    ReadOwner(Field(item, "button", "videoOwnerRenderer"));
                    break;
                case "TRANSPORT_CONTROLS_BUTTON_TYPE_SUBSCRIBE":
                    ReadSubscribeButton(Field(item, "button", "subscribeButtonRenderer"));
                    break;
            }
        }
        if (replayId.ValueKind == JsonValueKind.String)
        {
            foreach (var byline in ArrayItems(Field(replay, "shortBylineText", "runs")))
            {
                var id = Field(byline, "navigationEndpoint", "browseEndpoint", "browseId");
                if (id.ValueKind == JsonValueKind.Undefined) continue;
                ReadChannel(id);
                var title = SubscriptionString(Field(byline, "text"))?.Trim();
                if (!string.IsNullOrEmpty(title)) SetName(ref replayName, title);
            }
        }
        // Some TV transport buttons are labeled “Channel” even when they contain a typed ID.
        // Prefer the primary owner and the matching replay byline, not the transport label.
        var name = primaryName ?? replayName ?? transportName;
        if (primaryTitle is not null && name is not null) SetName(ref name, primaryTitle);
        if (replayName is not null && primaryName is not null) SetName(ref name, replayName);
        if (replayName is null && transportName is not null && primaryName is not null) SetName(ref name, transportName);
        return !ambiguous && channelId is not null && name is not null && subscribed is { } state
            ? new(channelId, name, state) : null;

        void SetName(ref string? destination, string title)
        {
            if (destination is not null && !string.Equals(destination, title, StringComparison.Ordinal)) ambiguous = true;
            destination ??= title;
        }

        void ReadOwner(JsonElement owner, bool primary = false)
        {
            if (owner.ValueKind != JsonValueKind.Object) return;
            var navigation = Field(owner, "navigationEndpoint");
            var browseId = Field(navigation, "browseEndpoint", "browseId");
            var button = Field(owner, "subscribeButton", "subscribeButtonRenderer");
            ReadChannel(browseId);
            ReadState(Field(owner, "subscribed"));
            ReadState(Field(owner, "subscriptionButton", "subscribed"));
            ReadSubscribeButton(button);

            // This is the channel button's own overlay, not a result-wide renderer search.
            var items = Field(navigation, "openPopupAction", "popup", "overlaySectionRenderer", "overlay", "overlayTwoPanelRenderer",
                "actionPanel", "overlayPanelRenderer", "content", "overlayPanelItemListRenderer", "items");
            foreach (var item in ArrayItems(items))
            {
                ReadToggle(Field(item, "toggleButtonRenderer"), requireAction: true);
                ReadSubscribeButton(Field(item, "subscribeButtonRenderer"));
            }
            var title = Text(Field(owner, "title")).Trim();
            if (title.Length == 0) return;
            if (primary) primaryTitle = title;
            if (IsSubscriptionChannelId(SubscriptionString(browseId)) || IsSubscriptionChannelId(SubscriptionString(Field(button, "channelId"))))
            {
                if (primary) SetName(ref primaryName, title);
                else SetName(ref transportName, title);
            }
        }

        void ReadSubscribeButton(JsonElement button)
        {
            ReadChannel(Field(button, "channelId"));
            ReadState(Field(button, "subscribed"));
            foreach (var command in ArrayItems(Field(button, "serviceEndpoints"))) ReadSubscriptionTargets(command);
        }

        void ReadToggle(JsonElement toggle, bool requireAction)
        {
            var off = Field(toggle, "defaultServiceEndpoint");
            var on = Field(toggle, "toggledServiceEndpoint");
            var hasDefaultAction = ReadSubscriptionTargets(off);
            var hasToggledAction = ReadSubscriptionTargets(on);
            if (!requireAction || hasDefaultAction || hasToggledAction) ReadState(Field(toggle, "isToggled"));
        }

        bool ReadSubscriptionTargets(JsonElement command)
        {
            // Check targets in both documented command slots without following the commands or forwarding their params.
            var directSubscribe = ReadTarget(Field(command, "subscribeEndpoint"));
            var directUnsubscribe = ReadTarget(Field(command, "unsubscribeEndpoint"));
            var authenticatedSubscribe = ReadTarget(Field(command, "authDeterminedCommand", "authenticatedCommand", "subscribeEndpoint"));
            return directSubscribe || directUnsubscribe || authenticatedSubscribe;
        }

        bool ReadTarget(JsonElement action)
        {
            if (action.ValueKind == JsonValueKind.Undefined) return false;
            var targets = Field(action, "channelIds");
            if (targets.ValueKind != JsonValueKind.Array || targets.GetArrayLength() != 1) ambiguous = true;
            else ReadChannel(targets[0]);
            return true;
        }

        void ReadChannel(JsonElement value)
        {
            if (value.ValueKind == JsonValueKind.Undefined) return;
            var id = SubscriptionString(value);
            if (!IsSubscriptionChannelId(id) || (channelId is not null && channelId != id)) ambiguous = true;
            else channelId = id;
        }

        void ReadState(JsonElement value)
        {
            if (value.ValueKind == JsonValueKind.Undefined) return;
            if (value.ValueKind is not (JsonValueKind.True or JsonValueKind.False)) ambiguous = true;
            else if (subscribed is { } previous && previous != value.GetBoolean()) ambiguous = true;
            else subscribed = value.GetBoolean();
        }

        JsonElement Field(JsonElement value, params string[] path)
        {
            foreach (var key in path)
            {
                if (value.ValueKind != JsonValueKind.Object) return default;
                var found = false;
                var field = default(JsonElement);
                foreach (var property in value.EnumerateObject())
                {
                    if (!property.NameEquals(key)) continue;
                    if (found) ambiguous = true;
                    field = property.Value;
                    found = true;
                }
                value = field;
            }
            return value;
        }
    }

    private static string? SubscriptionString(JsonElement value) => value.ValueKind == JsonValueKind.String ? value.GetString() : null;

    private static bool IsSubscriptionChannelId(string? id) => id is { Length: 24 } && id.StartsWith("UC", StringComparison.Ordinal)
        && id.All(c => char.IsAsciiLetterOrDigit(c) || c is '_' or '-');
}
