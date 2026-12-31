package com.everyonesoftware.yourtube;

import com.everyonesoftware.yourtube.YouTubeAuth.Failure;
import com.everyonesoftware.yourtube.YouTubeAuth.Identity;
import com.everyonesoftware.yourtube.YouTubeAuth.Problem;
import com.everyonesoftware.yourtube.YouTubeAuth.Session;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.regex.Pattern;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.CookieJar;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Phone account actions; MediaServiceCore c1d202fc21bd97d800a5f92d058cd8f5fbbd65d8 (MIT), see THIRD-PARTY-NOTICES.md. */
final class VideoAccountClient {
    enum Visibility { PRIVATE, UNLISTED, PUBLIC }
    record Playlist(String id, String title, Visibility visibility, Boolean member) {
        @Override public String toString() { return "Playlist[redacted]"; }
    }
    // Null rows mean the picker readback failed, not that the picker was empty.
    record PlaylistChange(List<Playlist> rows, boolean confirmed) { }
    record ChannelSubscription(String id, String name, boolean subscribed) {
        @Override public String toString() { return "ChannelSubscription[redacted]"; }
    }

    /** One mutation's admission. Retirement and the last transport gate are mutually exclusive. */
    static class MutationWrite {
        private boolean retired, admitted;
        synchronized boolean retire() { retired = true; return admitted; }
        synchronized boolean retiredBeforeAdmission() { return retired && !admitted; }
        synchronized boolean wasAdmitted() { return admitted; }
        synchronized boolean admit() {
            if (retired || admitted) return false;
            admitted = true;
            return true;
        }
    }

    static final class SubscriptionWrite extends MutationWrite {
        void retireLauncher() { retire(); }
        boolean launcherCancelled() { return retiredBeforeAdmission(); }
    }

    /** Retains only validated creation evidence, even if picker readback is interrupted. */
    static final class CreationWrite extends MutationWrite {
        private final Visibility visibility;
        private volatile String verifiedId;

        CreationWrite(Visibility visibility) { this.visibility = visibility; }

        boolean targets(String id) { return id.equals(verifiedId); }

        boolean confirmedBy(List<Playlist> rows) { return confirmsCreation(rows, verifiedId, visibility); }
    }

    private enum Endpoint {
        NEXT("next", false), PICKER("playlist/get_add_to_playlist", false),
        LIKE("like/like", true), UNLIKE("like/removelike", true), EDIT("browse/edit_playlist", true), CREATE("playlist/create", true),
        SUBSCRIBE("subscription/subscribe", true), UNSUBSCRIBE("subscription/unsubscribe", true);
        final String path;
        final boolean write;
        Endpoint(String path, boolean write) { this.path = "/youtubei/v1/" + path; this.write = write; }
    }

    private static final String ORIGIN = "https://www.youtube.com";
    private static final String TV_VERSION = "7.20260901.15.00", WEB_VERSION = "2.20260907.06.00";
    private static final String COBALT = "22.lts.3.306369-gold", CHROME = "124.0.0.0";
    private static final String TV_AGENT = "Mozilla/5.0 (Linux armeabi-v7a; Android 7.1.2; Fire OS 6.0) Cobalt/22.lts.3.306369-gold (unlike Gecko) v8/8.8.278.8-jit gles Starboard/13, Amazon_ATV_mediatek8695_2019/NS6294 (Amazon, AFTMM, Wireless) com.amazon.firetv.youtube/22.3.r2.v66.0";
    private static final String WEB_AGENT = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/124.0.0.0 Safari/537.36";
    private static final String ADD = "ACTION_ADD_VIDEO", REMOVE = "ACTION_REMOVE_VIDEO_BY_VIDEO_ID";
    private static final String LIKE_BUTTON = "TRANSPORT_CONTROLS_BUTTON_TYPE_LIKE_BUTTON";
    private static final Pattern VIDEO = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Pattern CHANNEL = Pattern.compile("UC[A-Za-z0-9_-]{22}");
    private static final Pattern PAGE = Pattern.compile("[A-Za-z0-9_-]{1,128}");
    private static final Pattern CUSTOM = Pattern.compile("PL[A-Za-z0-9_-]{32}");
    private static final Pattern FAVORITE = Pattern.compile("FL[A-Za-z0-9_-]{22}");
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final int MAX_BODY = 4 * 1024 * 1024, MAX_TITLE = 500;
    private static final java.util.concurrent.locks.ReentrantLock SUBSCRIPTION_WRITE = new java.util.concurrent.locks.ReentrantLock();
    private final Call.Factory http;

    VideoAccountClient() { this(transport()); }
    VideoAccountClient(Call.Factory http) { this.http = http; }

    Boolean readLike(Session s, Identity i, String video, BooleanSupplier cancelled) throws Failure, InterruptedException {
        validate(s, i, video, cancelled);
        var root = post(Endpoint.NEXT, s, i, object("videoId", video), cancelled);
        var evidence = new Evidence();
        var next = evidence.at(root, "contents", "singleColumnWatchNextResults");
        var section = evidence.first(evidence.at(next, "results", "results", "contents"));
        var entry = evidence.first(evidence.at(section, "itemSectionRenderer", "contents"));
        var metadata = evidence.at(entry, "videoMetadataRenderer");
        var replay = evidence.at(next, "autoplay", "autoplay", "replayVideoRenderer", "pivotVideoRenderer");
        Object primary = evidence.at(metadata, "videoId"), fallback = evidence.at(replay, "videoId");
        if ((!video.equals(primary) && !video.equals(fallback)) || (primary != null && !video.equals(primary))
                || (fallback != null && !video.equals(fallback))) {
            checkCancelled(cancelled);
            return null;
        }
        var controls = evidence.at(root, "transportControls", "transportControlsRenderer");
        evidence.rating(evidence.at(metadata, "likeStatus"));
        evidence.rating(evidence.at(metadata, "likeButton", "likeButtonRenderer", "likeStatus"));
        readToggle(evidence, evidence.at(controls, "likeButton", "toggleButtonRenderer"), video);
        for (var item : evidence.items(evidence.at(controls, "buttons"))) {
            if (!LIKE_BUTTON.equals(evidence.at(item, "type"))) continue;
            var button = evidence.at(item, "button");
            evidence.rating(evidence.at(button, "likeButtonRenderer", "likeStatus"));
            readToggle(evidence, evidence.at(button, "toggleButtonRenderer"), video);
        }
        checkCancelled(cancelled);
        return evidence.invalid ? null : evidence.state;
    }

    Boolean changeLike(Session s, Identity i, String video, boolean wanted, BooleanSupplier cancelled)
            throws Failure, InterruptedException {
        return changeLike(s, i, video, wanted, cancelled, null);
    }

    Boolean changeLike(Session s, Identity i, String video, boolean wanted, BooleanSupplier cancelled, MutationWrite write)
            throws Failure, InterruptedException {
        Boolean before = readLike(s, i, video, cancelled);
        if (before == null || before == wanted) return before;
        attemptWrite(wanted ? Endpoint.LIKE : Endpoint.UNLIKE, s, i, object("target", object("videoId", video)), cancelled, write);
        if (write != null && !write.retire()) return null;
        Boolean after;
        try { after = readLike(s, i, video, cancelled); }
        catch (Failure ignored) { checkCancelled(cancelled); return null; }
        return Boolean.valueOf(wanted).equals(after) ? after : null;
    }

    ChannelSubscription readSubscription(Session s, Identity i, String video, BooleanSupplier cancelled)
            throws Failure, InterruptedException {
        validate(s, i, video, cancelled);
        var root = post(Endpoint.NEXT, s, i, object("videoId", video), cancelled);
        var result = new SubscriptionEvidence().parse(root, video);
        checkCancelled(cancelled);
        return result;
    }

    ChannelSubscription changeSubscription(Session s, Identity i, String video, ChannelSubscription expected,
                                           boolean wanted, BooleanSupplier cancelled) throws Failure, InterruptedException {
        return changeSubscription(s, i, video, expected, wanted, cancelled, new SubscriptionWrite());
    }

    ChannelSubscription changeSubscription(Session s, Identity i, String video, ChannelSubscription expected,
                                           boolean wanted, BooleanSupplier cancelled, SubscriptionWrite write)
            throws Failure, InterruptedException {
        checkCancelled(cancelled);
        if (expected == null || !matches(CHANNEL, expected.id())) throw invalid();
        // An Activity can retire while the admitted provider request is still unwinding.
        while (!SUBSCRIPTION_WRITE.tryLock(50, TimeUnit.MILLISECONDS)) checkCancelled(cancelled);
        try {
            var before = readSubscription(s, i, video, cancelled);
            if (before == null || !expected.id().equals(before.id())) return null;
            if (before.subscribed() == wanted) return before;
            attemptWrite(wanted ? Endpoint.SUBSCRIBE : Endpoint.UNSUBSCRIBE, s, i,
                    object("channelIds", new JSONArray().put(before.id()), "params", ""), cancelled, write);
            ChannelSubscription after;
            try { after = readSubscription(s, i, video, cancelled); }
            catch (Failure ignored) { checkCancelled(cancelled); return null; }
            return after != null && expected.id().equals(after.id()) && after.subscribed() == wanted ? after : null;
        } finally { SUBSCRIPTION_WRITE.unlock(); }
    }

    /** Only the current video's primary metadata and its typed TV transport controls are evidence. */
    private static final class SubscriptionEvidence extends Evidence {
        private String id, primary, primaryTitle, replayName, transport;

        ChannelSubscription parse(Object root, String video) {
            Object loggedOut = at(root, "loggedOut");
            if (loggedOut != null && !Boolean.FALSE.equals(loggedOut) || at(root, "tvSignInRenderer") != null
                    || at(root, "contents", "tvSignInRenderer") != null) return null;
            Object next = at(root, "contents", "singleColumnWatchNextResults");
            Object section = first(at(next, "results", "results", "contents"));
            Object entry = first(at(section, "itemSectionRenderer", "contents"));
            Object metadata = at(entry, "videoMetadataRenderer");
            Object replay = at(next, "autoplay", "autoplay", "replayVideoRenderer", "pivotVideoRenderer");
            Object replayId = at(replay, "videoId");
            if (!video.equals(at(metadata, "videoId")) || replayId != null && !video.equals(replayId)) return null;
            owner(at(metadata, "owner", "videoOwnerRenderer"), true);
            Object controls = at(root, "transportControls", "transportControlsRenderer");
            owner(at(controls, "channelButton", "videoOwnerRenderer"), false);
            toggle(at(controls, "subscribeButton", "toggleButtonRenderer"), false);
            for (Object item : items(at(controls, "buttons"))) {
                Object type = at(item, "type");
                if ("TRANSPORT_CONTROLS_BUTTON_TYPE_CHANNEL_BUTTON".equals(type)) owner(at(item, "button", "videoOwnerRenderer"), false);
                if ("TRANSPORT_CONTROLS_BUTTON_TYPE_SUBSCRIBE".equals(type)) {
                    Object button = at(item, "button", "subscribeButtonRenderer");
                    membership(at(button, "subscribed"), buttonTarget(button).id);
                }
            }
            if (video.equals(replayId)) {
                for (Object run : items(at(replay, "shortBylineText", "runs"))) {
                    Object target = at(run, "navigationEndpoint", "browseEndpoint", "browseId");
                    if (target == null) continue; // Text alone cannot identify the channel.
                    channel(target);
                    String name = text(at(run, "text"));
                    if (validTitle(name)) replayName = agree(replayName, name.trim());
                }
            }
            String name = primary != null ? primary : replayName != null ? replayName : transport;
            if (name != null && primaryTitle != null) agree(name, primaryTitle);
            if (primary != null) {
                if (replayName != null) agree(primary, replayName);
                else if (transport != null) agree(primary, transport);
            }
            return !invalid && id != null && name != null && state != null ? new ChannelSubscription(id, name, state) : null;
        }

        private String agree(String old, String value) {
            if (old != null && !old.equals(value)) invalid = true;
            return old == null ? value : old;
        }

        private void owner(Object owner, boolean isPrimary) {
            Object navigation = at(owner, "navigationEndpoint");
            Object button = at(owner, "subscribeButton", "subscribeButtonRenderer");
            Target bound = buttonTarget(button);
            bound.add(at(navigation, "browseEndpoint", "browseId"));
            membership(at(owner, "subscribed"), bound.id);
            membership(at(owner, "subscriptionButton", "subscribed"), bound.id);
            membership(at(button, "subscribed"), bound.id);
            Object overlayItems = at(navigation, "openPopupAction", "popup", "overlaySectionRenderer", "overlay",
                    "overlayTwoPanelRenderer", "actionPanel", "overlayPanelRenderer", "content", "overlayPanelItemListRenderer", "items");
            for (Object item : items(overlayItems)) {
                toggle(at(item, "toggleButtonRenderer"), true);
                Object overlayButton = at(item, "subscribeButtonRenderer");
                var target = buttonTarget(overlayButton);
                membership(at(overlayButton, "subscribed"), target.id != null ? target.id : bound.id);
            }
            // Share the bounded text parser, but propagate duplicate or malformed title evidence.
            String title = readTitle(owner, this);
            if (title == null) return;
            title = title.trim();
            if (isPrimary) primaryTitle = title;
            if (bound.id != null) {
                if (isPrimary) primary = agree(primary, title);
                else transport = agree(transport, title);
            }
        }

        private Target buttonTarget(Object button) {
            var target = new Target();
            target.add(at(button, "channelId"));
            for (Object command : items(at(button, "serviceEndpoints"))) targets(command, target);
            return target;
        }

        private void toggle(Object toggle, boolean inOverlay) {
            var target = new Target();
            targets(at(toggle, "defaultServiceEndpoint"), target);
            targets(at(toggle, "toggledServiceEndpoint"), target);
            // The channel overlay may contain unrelated toggles. Only a typed action identifies these rows.
            if (!inOverlay || target.id != null) membership(at(toggle, "isToggled"), target.id);
        }

        private void targets(Object command, Target target) {
            readTarget(at(command, "subscribeEndpoint"), target);
            readTarget(at(command, "unsubscribeEndpoint"), target);
            Object authenticated = at(command, "authDeterminedCommand", "authenticatedCommand");
            readTarget(at(authenticated, "subscribeEndpoint"), target);
            readTarget(at(authenticated, "unsubscribeEndpoint"), target);
        }

        private void readTarget(Object endpoint, Target target) {
            if (endpoint == null) return;
            var targets = items(at(endpoint, "channelIds"));
            if (targets.size() != 1) invalid = true;
            else target.add(targets.get(0));
        }

        private final class Target {
            private String id;

            void add(Object value) {
                channel(value);
                if (value instanceof String typed && matches(CHANNEL, typed)) id = agree(id, typed);
            }
        }

        private void channel(Object value) {
            if (value == null) return;
            String target = text(value);
            if (!matches(CHANNEL, target)) invalid = true;
            else id = agree(id, target);
        }

        private void membership(Object value, String boundChannel) {
            if (value != null) accept(boundChannel != null && value instanceof Boolean member ? member : null);
        }
    }

    List<Playlist> readPlaylists(Session s, Identity i, String video, BooleanSupplier cancelled) throws Failure, InterruptedException {
        return picker(s, i, video, cancelled).rows();
    }

    PlaylistChange changeMembership(Session s, Identity i, String video, String id, boolean wanted, BooleanSupplier cancelled)
            throws Failure, InterruptedException {
        return changeMembership(s, i, video, id, wanted, cancelled, null);
    }

    PlaylistChange changeMembership(Session s, Identity i, String video, String id, boolean wanted, BooleanSupplier cancelled,
                                    MutationWrite write) throws Failure, InterruptedException {
        checkCancelled(cancelled);
        if (!mutableId(id)) throw invalid();
        var prior = picker(s, i, video, cancelled).rows();
        var row = find(prior, id);
        if (row == null || row.member() == null) return new PlaylistChange(prior, false);
        if (row.member() == wanted) return new PlaylistChange(prior, true);
        var action = object("action", wanted ? ADD : REMOVE, wanted ? "addedVideoId" : "removedVideoId", video);
        Object acknowledgement = attemptWrite(Endpoint.EDIT, s, i,
                object("playlistId", id, "actions", new JSONArray().put(action)), cancelled, write);
        if (write != null && !write.retire()) return new PlaylistChange(prior, false);
        var after = reconcilePicker(s, i, video, cancelled);
        row = find(after, id);
        // A successful HTTP exchange is not confirmation. Give an explicitly stale row one
        // more read; never replay an edit, or extend an already failed/timed-out picker read.
        if (acknowledgement != null && row != null && row.member() != null && row.member() != wanted) {
            checkCancelled(cancelled);
            Thread.sleep(350);
            checkCancelled(cancelled);
            var later = reconcilePicker(s, i, video, cancelled);
            if (later != null) after = later;
            row = find(after, id);
        }
        return new PlaylistChange(after, row != null && Boolean.valueOf(wanted).equals(row.member()));
    }

    PlaylistChange createPlaylist(Session s, Identity i, String video, String title, Visibility visibility, BooleanSupplier cancelled)
            throws Failure, InterruptedException {
        return createPlaylist(s, i, video, title, visibility, cancelled, null);
    }

    PlaylistChange createPlaylist(Session s, Identity i, String video, String title, BooleanSupplier cancelled,
                                  CreationWrite write) throws Failure, InterruptedException {
        return createPlaylist(s, i, video, title, write.visibility, cancelled, write);
    }

    private PlaylistChange createPlaylist(Session s, Identity i, String video, String title, Visibility visibility,
                                          BooleanSupplier cancelled, CreationWrite write) throws Failure, InterruptedException {
        checkCancelled(cancelled);
        if (!validTitle(title) || visibility == null) throw invalid();
        var before = picker(s, i, video, cancelled);
        var ack = attemptWrite(Endpoint.CREATE, s, i, object("title", title, "privacyStatus", visibility.name(),
                "videoIds", new JSONArray().put(video)), cancelled, write);
        if (write != null && !write.retire()) return new PlaylistChange(before.rows(), false);
        var fields = new Evidence();
        String id = text(fields.at(ack, "playlistId"));
        Object status = fields.at(ack, "status");
        if (fields.invalid || !matches(CUSTOM, id) || (status != null && !"STATUS_SUCCEEDED".equals(status))
                || before.declaredIds().contains(id)) id = null;
        if (write != null) write.verifiedId = id;
        // Refresh even if the acknowledgement lost the ID; never infer creation by title.
        var after = reconcilePicker(s, i, video, cancelled);
        return new PlaylistChange(after, confirmsCreation(after, id, visibility));
    }

    private static boolean confirmsCreation(List<Playlist> rows, String id, Visibility visibility) {
        var row = id == null ? null : find(rows, id);
        return row != null && Boolean.TRUE.equals(row.member()) && row.visibility() == visibility;
    }

    private Object attemptWrite(Endpoint endpoint, Session s, Identity i, JSONObject body, BooleanSupplier cancelled,
                                MutationWrite write) throws InterruptedException {
        try { return post(endpoint, s, i, body, cancelled, write); }
        catch (Failure ignored) { checkCancelled(cancelled); return null; } // Possible commit; read only, never repeat the write.
    }

    private List<Playlist> reconcilePicker(Session s, Identity i, String video, BooleanSupplier cancelled) throws InterruptedException {
        try { return picker(s, i, video, cancelled).rows(); }
        catch (Failure ignored) { checkCancelled(cancelled); return null; }
    }

    private static Playlist find(List<Playlist> rows, String id) {
        if (rows != null) for (var row : rows) if (id.equals(row.id())) return row;
        return null;
    }

    private static void readToggle(Evidence evidence, Object toggle, String video) {
        for (String name : new String[] {"defaultServiceEndpoint", "toggledServiceEndpoint"}) {
            Object command = evidence.at(toggle, name);
            for (Object endpoint : new Object[] {evidence.at(command, "likeEndpoint"),
                    evidence.at(command, "authDeterminedCommand", "authenticatedCommand", "likeEndpoint")}) {
                if (endpoint != null && !video.equals(evidence.at(endpoint, "target", "videoId"))) evidence.invalid = true;
            }
        }
        Object value = evidence.at(toggle, "isToggled");
        if (value != null) evidence.accept(value instanceof Boolean state ? state : null);
    }

    private record Picker(List<Playlist> rows, Set<String> declaredIds) { }

    private Picker picker(Session s, Identity i, String video, BooleanSupplier cancelled) throws Failure, InterruptedException {
        validate(s, i, video, cancelled);
        Object root = post(Endpoint.PICKER, s, i, object("videoIds", new JSONArray().put(video)), cancelled);
        var envelope = new Evidence();
        var contents = envelope.items(envelope.at(root, "contents"));
        Object options = envelope.at(contents.isEmpty() ? null : contents.get(0), "addToPlaylistRenderer", "playlists");
        if (envelope.invalid || !(options instanceof List<?> entries)) throw invalid();
        for (int n = 1; n < contents.size(); n++) if (!named(contents.get(n), "addToPlaylistRenderer").isEmpty()) throw invalid();
        var seen = new HashSet<String>();
        var excluded = new HashSet<String>();
        var rows = new ArrayList<Playlist>();
        for (Object entry : entries) {
            var renderers = named(entry, "playlistAddToOptionRenderer");
            var ids = new ArrayList<Object>();
            for (Object renderer : renderers) ids.addAll(named(renderer, "playlistId"));
            // Even malformed rows can disqualify another row with the same ID.
            for (Object rawId : ids) {
                String id = text(rawId);
                if (mutableId(id) && (!seen.add(id) || renderers.size() != 1 || ids.size() != 1)) excluded.add(id);
            }
            if (renderers.size() != 1 || ids.size() != 1 || !mutableId(text(ids.get(0)))) continue;
            String id = text(ids.get(0));
            Object option = renderers.get(0);
            if (!commandMatches(option, id, video, true) || !commandMatches(option, id, video, false)) {
                excluded.add(id);
                continue;
            }
            String title = readTitle(option);
            if (title == null) continue;
            Visibility visibility = "WL".equals(id) ? Visibility.PRIVATE : switch (uniqueText(option, "privacy")) {
                case "PRIVATE" -> Visibility.PRIVATE;
                case "UNLISTED" -> Visibility.UNLISTED;
                case "PUBLIC" -> Visibility.PUBLIC;
                default -> null;
            };
            Boolean member = switch (uniqueText(option, "containsSelectedVideos")) {
                case "ALL" -> true;
                case "NONE" -> false;
                default -> null;
            };
            rows.add(new Playlist(id, title, visibility, member));
        }
        rows.removeIf(row -> excluded.contains(row.id()));
        checkCancelled(cancelled);
        return new Picker(Collections.unmodifiableList(rows), Collections.unmodifiableSet(seen));
    }

    private static String readTitle(Object option) {
        return readTitle(option, new Evidence());
    }

    private static String readTitle(Object option, Evidence fields) {
        var title = fields.at(option, "title");
        var simple = fields.at(title, "simpleText");
        var runs = fields.at(title, "runs");
        if (fields.invalid) return null;
        if (simple != null) return validTitle(text(simple)) ? text(simple) : null;
        if (!(runs instanceof List<?> parts)) return null;
        var result = new StringBuilder();
        for (Object part : parts) {
            String word = text(fields.at(part, "text"));
            if (fields.invalid || word == null || word.length() > MAX_TITLE - result.length()) return null;
            result.append(word);
        }
        String value = result.toString();
        return validTitle(value) ? value : null;
    }

    private static boolean commandMatches(Object option, String id, String video, boolean add) {
        var fields = new Evidence();
        Object service = fields.at(option, add ? "addToPlaylistServiceEndpoint" : "removeFromPlaylistServiceEndpoint");
        if (service == null) return !fields.invalid;
        var edit = fields.at(service, "playlistEditEndpoint");
        var actions = fields.items(fields.at(edit, "actions"));
        if (!id.equals(fields.at(edit, "playlistId")) || actions.size() != 1) return false;
        var action = actions.get(0);
        return (add ? ADD : REMOVE).equals(fields.at(action, "action"))
                && video.equals(fields.at(action, add ? "addedVideoId" : "removedVideoId"))
                && fields.at(action, add ? "removedVideoId" : "addedVideoId") == null && !fields.invalid;
    }

    private static String uniqueText(Object node, String key) {
        var values = named(node, key);
        return values.size() == 1 && values.get(0) instanceof String value ? value : "";
    }

    private static String text(Object node) { return node instanceof String value ? value : null; }
    private static boolean matches(Pattern pattern, String value) { return value != null && pattern.matcher(value).matches(); }
    private static boolean mutableId(String id) { return "WL".equals(id) || matches(CUSTOM, id) || matches(FAVORITE, id); }

    private static boolean validTitle(String value) {
        if (value == null || value.length() > MAX_TITLE) return false;
        boolean nonblank = false;
        for (int n = 0; n < value.length();) {
            int c = value.codePointAt(n);
            if (Character.isISOControl(c) || (c >= Character.MIN_SURROGATE && c <= Character.MAX_SURROGATE)) return false;
            if (!Character.isWhitespace(c) && !Character.isSpaceChar(c)) nonblank = true;
            n += Character.charCount(c);
        }
        return nonblank;
    }

    private static void validate(Session s, Identity i, String video, BooleanSupplier cancelled) throws Failure, InterruptedException {
        checkCancelled(cancelled);
        if (s == null || s.expiresAtMs() <= System.currentTimeMillis() || !validHeader(s.accessToken())) throw new Failure(Problem.AUTH_REQUIRED);
        if (i == null || !matches(VIDEO, video) || (i.pageId() != null && !matches(PAGE, i.pageId()))) throw invalid();
    }

    private static boolean validHeader(String value) {
        if (value == null || value.isEmpty() || value.length() > 8192) return false;
        for (int n = 0; n < value.length(); n++) if (value.charAt(n) < 33 || value.charAt(n) > 126) return false;
        return true;
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws InterruptedException {
        if (Thread.interrupted() || cancelled == null || cancelled.getAsBoolean()) throw new InterruptedException();
    }

    private static Failure invalid() { return new Failure(Problem.INVALID_RESPONSE); }

    private static JSONObject object(Object... entries) throws Failure {
        var result = new JSONObject();
        try {
            for (int n = 0; n < entries.length; n += 2) result.put((String) entries[n], entries[n + 1]);
        } catch (JSONException ignored) { throw invalid(); }
        return result;
    }

    private static JSONObject context(boolean web, String page) throws Failure, JSONException {
        var user = object("enableSafetyMode", false, "lockedSafetyMode", false);
        if (page != null) user.put("onBehalfOfUser", page);
        var client = object("clientName", web ? "WEB" : "TVHTML5", "clientVersion", web ? WEB_VERSION : TV_VERSION,
                "clientScreen", "WATCH", "userAgent", web ? WEB_AGENT : TV_AGENT, "browserName", web ? "Chrome" : "Cobalt",
                "browserVersion", web ? CHROME : COBALT, "hl", "en", "gl", "US", "acceptLanguage", "en",
                "acceptRegion", "US", "utcOffsetMinutes", "0");
        if (!web) {
            client.put("webpSupport", false).put("animatedWebpSupport", true);
            client.put("tvAppInfo", object("appQuality", "TV_APP_QUALITY_FULL_ANIMATION", "zylonLeftNav", true));
        }
        return object("client", client, "user", user);
    }

    private record Admission(Endpoint endpoint, BooleanSupplier cancelled, AtomicBoolean sent, MutationWrite mutation) { }

    static OkHttpClient transport() {
        return new OkHttpClient.Builder().followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .cookieJar(CookieJar.NO_COOKIES).callTimeout(15, TimeUnit.SECONDS)
                .addNetworkInterceptor(chain -> {
                    var request = chain.request();
                    var gate = request.tag(Admission.class);
                    if (gate == null || gate.cancelled().getAsBoolean() || !"POST".equals(request.method())
                            || !(ORIGIN + gate.endpoint().path).equals(request.url().toString()) || request.header("Cookie") != null
                            || (gate.endpoint().write && !gate.sent().compareAndSet(false, true))
                            || (gate.mutation() != null && !gate.mutation().admit())) throw new IOException();
                    var response = chain.proceed(request);
                    // OkHttp can follow a 503 with Retry-After: 0 despite disabled connection retries.
                    return response.code() == 503 ? response.newBuilder().removeHeader("Retry-After").build() : response;
                }).build();
    }

    private record Reply(int code, String body) { }

    private Object post(Endpoint endpoint, Session s, Identity i, JSONObject payload, BooleanSupplier cancelled)
            throws Failure, InterruptedException {
        return post(endpoint, s, i, payload, cancelled, null);
    }

    private Object post(Endpoint endpoint, Session s, Identity i, JSONObject payload, BooleanSupplier cancelled,
                        MutationWrite mutation) throws Failure, InterruptedException {
        checkCancelled(cancelled);
        if (s.expiresAtMs() <= System.currentTimeMillis()) throw new Failure(Problem.AUTH_REQUIRED);
        boolean web = endpoint == Endpoint.CREATE;
        Call call;
        try {
            payload.put("context", context(web, i.pageId())).put("racyCheckOk", true).put("contentCheckOk", true);
            var request = new Request.Builder().url(ORIGIN + endpoint.path)
                    .header("Authorization", "Bearer " + s.accessToken()).header("Origin", ORIGIN)
                    .header("Referer", ORIGIN + (web ? "/" : "/tv")).header("User-Agent", web ? WEB_AGENT : TV_AGENT)
                    .header("X-Youtube-Client-Name", web ? "1" : "7").header("X-Youtube-Client-Version", web ? WEB_VERSION : TV_VERSION)
                    .tag(Admission.class, new Admission(endpoint, cancelled, new AtomicBoolean(), mutation)).post(RequestBody.create(payload.toString(), JSON));
            if (i.pageId() != null) request.header("X-Goog-PageId", i.pageId());
            call = http.newCall(request.build());
        } catch (JSONException | IllegalArgumentException ignored) { throw invalid(); }
        checkCancelled(cancelled);
        var pending = new CompletableFuture<Reply>();
        call.enqueue(new Callback() {
            @Override public void onFailure(Call ignored, IOException error) {
                pending.completeExceptionally(new Failure(Problem.NETWORK));
            }
            @Override public void onResponse(Call ignored, Response response) {
                try (Response closeable = response) {
                    int status = closeable.code();
                    if (status < 200 || status >= 300) { pending.complete(new Reply(status, null)); return; }
                    var body = closeable.body();
                    if (body == null || body.contentLength() > MAX_BODY) throw invalid();
                    var source = body.source();
                    if (source.request(MAX_BODY + 1L)) throw invalid();
                    pending.complete(new Reply(status, source.readUtf8()));
                } catch (IOException ignoredError) {
                    pending.completeExceptionally(new Failure(Problem.NETWORK));
                } catch (Failure safe) { pending.completeExceptionally(safe); }
            }
        });
        Reply reply;
        try {
            while (true) {
                checkCancelled(cancelled);
                try { reply = pending.get(50, TimeUnit.MILLISECONDS); break; }
                catch (TimeoutException ignored) { /* Observe retirement without a thread interrupt. */ }
            }
        } catch (InterruptedException interrupted) {
            call.cancel();
            throw interrupted;
        } catch (ExecutionException failed) {
            checkCancelled(cancelled);
            if (failed.getCause() instanceof Failure safe) throw safe;
            throw new Failure(Problem.NETWORK);
        }
        checkCancelled(cancelled);
        if (reply.code() == 401 || reply.code() == 403) throw new Failure(Problem.AUTH_REQUIRED);
        if (reply.code() < 200 || reply.code() >= 300) throw new Failure(Problem.NETWORK);
        var root = new ResponseJson(reply.body()).root();
        var fields = new Evidence();
        var error = fields.at(root, "error");
        var status = fields.at(error, "status");
        var loggedOut = fields.at(root, "responseContext", "mainAppWebResponseContext", "loggedOut");
        if (fields.invalid) throw invalid();
        if (Boolean.TRUE.equals(loggedOut) || "UNAUTHENTICATED".equals(status) || "PERMISSION_DENIED".equals(status))
            throw new Failure(Problem.AUTH_REQUIRED);
        if (error != null || (loggedOut != null && !Boolean.FALSE.equals(loggedOut))) throw invalid();
        checkCancelled(cancelled);
        return root;
    }

    private static List<?> named(Object node, String key) {
        if (node instanceof Map<?, ?> fields && fields.get(key) instanceof List<?> values) return values;
        return Collections.emptyList();
    }

    private static class Evidence {
        boolean invalid;
        Boolean state;
        Object at(Object node, String... keys) {
            for (String key : keys) {
                if (node == null) return null;
                if (!(node instanceof Map<?, ?>)) { invalid = true; return null; }
                var values = named(node, key);
                if (values.size() > 1) invalid = true;
                node = values.isEmpty() ? null : values.get(0);
            }
            return node;
        }
        List<?> items(Object node) {
            if (node instanceof List<?> values) return values;
            if (node != null) invalid = true;
            return Collections.emptyList();
        }
        Object first(Object node) {
            var values = items(node);
            return values.isEmpty() ? null : values.get(0);
        }
        void rating(Object node) {
            if (node == null) return;
            if ("LIKE".equals(node)) accept(true);
            else if ("INDIFFERENT".equals(node) || "DISLIKE".equals(node)) accept(false);
            else accept(null);
        }
        void accept(Boolean value) {
            if (value == null || (state != null && !state.equals(value))) invalid = true;
            else state = value;
        }
    }

    /** Strict bounded response reader; Android JSONObject loses duplicate keys before ownership is checked. */
    private static final class ResponseJson {
        private static final Object NULL = new Object(), NUMBER = new Object();
        private static final Pattern NUMERIC = Pattern.compile("-?(?:0|[1-9][0-9]*)(?:\\.[0-9]+)?(?:[eE][+-]?[0-9]+)?");
        private final String source;
        private int pos, nodes;
        ResponseJson(String source) { this.source = source; }
        Object root() throws Failure {
            Object result = value(0);
            whitespace();
            if (!(result instanceof Map<?, ?>) || pos != source.length()) throw invalid();
            return result;
        }
        private Object value(int depth) throws Failure {
            whitespace();
            if (depth > 64 || ++nodes > 100_000 || pos == source.length()) throw invalid();
            char c = source.charAt(pos);
            if (c == '{') {
                pos++;
                var fields = new HashMap<String, List<Object>>();
                if (take('}')) return fields;
                do {
                    whitespace();
                    String key = quoted();
                    if (!take(':')) throw invalid();
                    fields.computeIfAbsent(key, ignored -> new ArrayList<>(1)).add(value(depth + 1));
                } while (take(','));
                if (!take('}')) throw invalid();
                return fields;
            }
            if (c == '[') {
                pos++;
                var entries = new ArrayList<Object>();
                if (take(']')) return entries;
                do { entries.add(value(depth + 1)); } while (take(','));
                if (!take(']')) throw invalid();
                return entries;
            }
            if (c == '"') return quoted();
            if (literal("true")) return Boolean.TRUE;
            if (literal("false")) return Boolean.FALSE;
            if (literal("null")) return NULL;
            var number = NUMERIC.matcher(source).region(pos, source.length());
            if (!number.lookingAt()) throw invalid();
            pos = number.end();
            return NUMBER;
        }
        private String quoted() throws Failure {
            if (pos == source.length() || source.charAt(pos++) != '"') throw invalid();
            var result = new StringBuilder();
            while (pos < source.length()) {
                char c = source.charAt(pos++);
                if (c == '"') return result.toString();
                if (c < ' ') throw invalid();
                if (c != '\\') { result.append(c); continue; }
                if (pos == source.length()) throw invalid();
                c = source.charAt(pos++);
                result.append(switch (c) {
                    case '"', '/', '\\' -> c;
                    case 'b' -> '\b'; case 'f' -> '\f'; case 'n' -> '\n'; case 'r' -> '\r'; case 't' -> '\t';
                    case 'u' -> hex();
                    default -> throw invalid();
                });
            }
            throw invalid();
        }
        private char hex() throws Failure {
            int value = 0;
            for (int n = 0; n < 4; n++) {
                if (pos == source.length()) throw invalid();
                char c = source.charAt(pos++);
                int digit = c >= '0' && c <= '9' ? c - '0' : c >= 'a' && c <= 'f' ? c - 'a' + 10
                        : c >= 'A' && c <= 'F' ? c - 'A' + 10 : -1;
                if (digit < 0) throw invalid();
                value = 16 * value + digit;
            }
            return (char) value;
        }
        private boolean literal(String literal) {
            if (!source.startsWith(literal, pos)) return false;
            pos += literal.length();
            return true;
        }
        private boolean take(char c) {
            whitespace();
            if (pos == source.length() || source.charAt(pos) != c) return false;
            pos++;
            return true;
        }
        private void whitespace() {
            while (pos < source.length()) {
                char c = source.charAt(pos);
                if (c != ' ' && c != '\t' && c != '\r' && c != '\n') return;
                pos++;
            }
        }
    }
}
