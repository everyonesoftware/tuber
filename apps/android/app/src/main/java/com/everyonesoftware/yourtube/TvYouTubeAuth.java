package com.everyonesoftware.yourtube;

import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.SocketException;
import java.net.URI;
import java.net.UnknownHostException;
import java.security.SecureRandom;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.Base64;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.TimeoutException;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.locks.ReentrantLock;
import java.util.function.BooleanSupplier;
import java.util.function.LongSupplier;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import javax.net.ssl.SSLException;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.CookieJar;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.BufferedSource;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONTokener;

/** Unsupported TV protocol reference: MediaServiceCore c1d202fc21bd97d800a5f92d058cd8f5fbbd65d8 (MIT); see THIRD-PARTY-NOTICES.md. */
final class TvYouTubeAuth implements YouTubeAuth {
    private static final URI ORIGIN = URI.create("https://www.youtube.com");
    private static final String AGENT = "Mozilla/5.0 (Linux armeabi-v7a; Android 7.1.2; Fire OS 6.0) Cobalt/22.lts.3.306369-gold (unlike Gecko) v8/8.8.278.8-jit gles Starboard/13, Amazon_ATV_mediatek8695_2019/NS6294 (Amazon, AFTMM, Wireless) com.amazon.firetv.youtube/22.3.r2.v66.0";
    private static final String BROWSER_VERSION = "22.lts.3.306369-gold";
    private static final String TOKEN_PATH = "/o/oauth2/token";
    private static final String HISTORY_PATH = "/youtubei/v1/browse";
    private static final String PLAYER_PATH = "/youtubei/v1/player";
    private static final String WATCH_START_PATH = "/api/stats/playback";
    private static final String WATCH_PROGRESS_PATH = "/api/stats/watchtime";
    // TV_DOWNGRADED profile used by Windows, not the regular TV browse profile.
    private static final String WATCH_PLAYER_VERSION = "5.20260901";
    private static final String WATCH_PLAYER_AGENT = "Mozilla/5.0 (DirectFB; Linux x86_64) Cobalt/4.13031-qa (unlike Gecko) Starboard/1";
    private static final SecureRandom RANDOM = new SecureRandom();
    private static final BooleanSupplier ACTIVE = () -> false;
    private static final int HEADERS_ONLY = 0;
    private static final int MAX_BOOTSTRAP = 8 * 1024 * 1024;
    private static final int MAX_PRIVATE = 4 * 1024 * 1024;
    private static final int MAX_DEPTH = 64;
    private static final Pattern[] SCRIPT_PATHS = {
            Pattern.compile("id=\"base-js\"\\s+src=\"([^\"\\r\\n]{1,4096})\""),
            Pattern.compile("\\.src\\s*=\\s*'([^'\\r\\n]{1,4096}m=base)'"),
            Pattern.compile("\\.src\\s*=\\s*'([^'\\r\\n]{1,4096})';\\s*[$\\w]+\\.id\\s*=\\s*'base-js'")
    };
    private static final Pattern CREDENTIALS = Pattern.compile("clientId:\"([-\\w]{1,256}\\.apps\\.googleusercontent\\.com)\",\\s{0,100}[$\\w]{1,100}:\"(\\w{1,256})\"");
    private static final Pattern VERSION = Pattern.compile("\"INNERTUBE_CLIENT_VERSION\"\\s*:\\s*\"([0-9.]{1,40})\"");
    private static final Pattern VISITOR = Pattern.compile("\"visitorData\"\\s*:\\s*\"([A-Za-z0-9_%=+/-]{1,512})\"");


    interface Transport {
        Reply fetch(URI uri, Map<String, String> headers, String body, int limit)
                throws IOException, InterruptedException, Failure;

        default Reply fetch(URI uri, Map<String, String> headers, String body, int limit, BooleanSupplier cancelled)
                throws IOException, InterruptedException, Failure {
            checkCancelled(cancelled);
            return fetch(uri, headers, body, limit);
        }
    }
    interface Delay { void sleep(long millis) throws InterruptedException; }
    record Reply(int status, String body, boolean hasRetryAfter) {
        Reply(int status, String body) { this(status, body, false); }
        @Override public String toString() { return "Reply[redacted]"; }
    }
    private record Client(String id, String secret, String version, String visitor) {
        @Override public String toString() { return "Client[redacted]"; }
    }

    private final Transport transport;
    private final LongSupplier now;
    private final Delay delay;
    private final ReentrantLock discoveryLock = new ReentrantLock();
    private volatile Client discovered;

    TvYouTubeAuth() { this(new HttpTransport(), System::currentTimeMillis, Thread::sleep); }

    TvYouTubeAuth(Transport transport, LongSupplier now, Delay delay) {
        this.transport = transport;
        this.now = now;
        this.delay = delay;
    }

    @Override public Authorization begin(String deviceId) throws Failure, InterruptedException {
        if (!present(deviceId)) throw invalid();
        Client client = bootstrap();
        JSONObject result = post("/o/oauth2/device/code", object("client_id", client.id(), "device_id", deviceId,
                "model_name", "ytlr::", "scope", "http://gdata.youtube.com https://www.googleapis.com/auth/youtube-paid-content"), null, null, false);
        URI activation = parseUri(required(result, result.has("verification_url") ? "verification_url" : "verification_uri"));
        if (!YouTubeAuth.allowedActivation(activation)) throw invalid();
        return new Authorization(required(result, "user_code"), activation, required(result, "device_code"),
                expiry(result), positive(result, "interval"));
    }

    @Override public Session complete(Authorization authorization) throws Failure, InterruptedException {
        if (authorization == null || authorization.intervalSeconds() <= 0 || !present(authorization.deviceCode())) throw invalid();
        checkInterrupted();
        if (now.getAsLong() >= authorization.expiresAtMs()) throw new Failure(Problem.EXPIRED);
        Client client = bootstrap();
        JSONObject query = object("code", authorization.deviceCode(), "client_id", client.id(), "client_secret", client.secret(),
                "grant_type", "http://oauth.net/grant_type/device/1.0");
        long interval = authorization.intervalSeconds() * 1000L;
        int consecutiveFailures = 0;
        while (true) {
            long remaining = authorization.expiresAtMs() - now.getAsLong();
            if (remaining <= 0) throw new Failure(Problem.EXPIRED);
            delay.sleep(Math.min(remaining, interval));
            checkInterrupted();
            if (remaining <= interval || now.getAsLong() >= authorization.expiresAtMs()) throw new Failure(Problem.EXPIRED);
            JSONObject result;
            try {
                result = post(TOKEN_PATH, query, null, null, true);
                consecutiveFailures = 0;
            } catch (Failure failure) {
                if (failure.problem != Problem.POLL_TRANSIENT) throw failure;
                if (now.getAsLong() >= authorization.expiresAtMs()) throw new Failure(Problem.EXPIRED);
                if (++consecutiveFailures == 3) throw new Failure(Problem.NETWORK, failure.approvalDiagnostic);
                interval *= 2;
                continue;
            }
            if (now.getAsLong() >= authorization.expiresAtMs()) throw new Failure(Problem.EXPIRED);
            switch (string(result.opt("error"))) {
                case "slow_down": interval += 5000L; break;
                case "authorization_pending": break;
                default: return session(result, null);
            }
        }
    }

    @Override public Session refresh(String token) throws Failure, InterruptedException {
        if (!present(token)) throw invalid();
        Client client = bootstrap();
        return session(post(TOKEN_PATH, object("refresh_token", token, "client_id", client.id(), "client_secret", client.secret(),
                "grant_type", "refresh_token"), null, null, false), token);
    }

    @Override public List<Identity> identities(Session session) throws Failure, InterruptedException {
        validateSession(session);
        Client client = bootstrap();
        JSONObject result = post("/youtubei/v1/account/accounts_list", object("context", context(client, null), "accountReadMask",
                object("returnOwner", true, "returnBrandAccounts", true, "returnPersonaAccounts", false)), session, null, false);
        List<Identity> accounts = new ArrayList<>();
        JSONArray contents = array(result.opt("contents"));
        boolean recognized = contents.length() == 0;
        for (int i = 0; i < contents.length(); i++) {
            Object wrapper = at(contents.opt(i), "accountSectionListRenderer", "contents");
            if (wrapper != null) {
                JSONArray sections = array(wrapper);
                for (int j = 0; j < sections.length(); j++) recognized |= readIdentities(sections.opt(j), accounts);
            } else {
                recognized |= readIdentities(contents.opt(i), accounts);
            }
        }
        if (!recognized) throw invalid();
        checkInterrupted();
        return Collections.unmodifiableList(accounts);
    }

    private static boolean readIdentities(Object section, List<Identity> accounts) throws Failure {
        Object items = at(section, "accountItemSectionRenderer");
        if (items == null) return false;
        JSONArray entries = array(at(items, "contents"));
        for (int i = 0; i < entries.length(); i++) {
            Object account = at(entries.opt(i), "accountItem");
            if (account == null || Boolean.TRUE.equals(at(account, "isDisabled"))) continue;
            String name = text(at(account, "accountName"));
            if (!present(name)) continue;
            String byline = text(at(account, "accountByline"));
            String pageId = null;
            JSONObject endpoint = optionalObject(account, "serviceEndpoint");
            JSONObject selection = optionalObject(endpoint, "selectActiveIdentityEndpoint");
            Object supported = at(selection, "supportedTokens");
            if (supported != null) {
                JSONArray tokens = array(supported);
                for (int j = 0; j < tokens.length(); j++) {
                    if (!(tokens.opt(j) instanceof JSONObject token)) throw invalid();
                    JSONObject page = optionalObject(token, "pageIdToken");
                    if (page == null) continue; // accountStateToken and Gaia IDs are not page IDs.
                    String candidate = string(page.opt("pageId"));
                    if (!validHeader(candidate)) throw invalid();
                    if (pageId == null) pageId = candidate;
                }
            }
            accounts.add(new Identity(name, present(byline) ? byline : null, pageId,
                    avatarUrl(at(account, "accountPhoto", "thumbnails"), false)));
        }
        return true;
    }

    private record RecordedWatch(TvYouTubeAuth owner, Identity identity, String videoId,
                                 long durationMs, String nonce, String trackingQuery) implements WatchRecord {
        @Override public String toString() { return "WatchRecord[redacted]"; }
    }

    @Override public WatchRecord recordWatchStart(Session session, Identity identity, String videoId, long durationMs,
                                                 long positionMs, BooleanSupplier cancelled) throws Failure, InterruptedException {
        checkCancelled(cancelled);
        validateSession(session);
        if (identity == null || (identity.pageId() != null && !validHeader(identity.pageId()))
                || !HistoryResults.isVideoId(videoId) || durationMs <= 0 || positionMs < 0 || positionMs > durationMs) throw invalid();

        Client client = bootstrap(cancelled);
        int timestamp = discoverWatchContext(videoId, cancelled);
        checkCancelled(cancelled);
        validateSession(session);
        byte[] nonceBytes = new byte[12];
        RANDOM.nextBytes(nonceBytes);
        String nonce = Base64.getUrlEncoder().withoutPadding().encodeToString(nonceBytes);
        String pageId = identity.pageId();
        JSONObject playerClient = object("clientName", "TVHTML5", "clientVersion", WATCH_PLAYER_VERSION,
                "clientScreen", "WATCH", "userAgent", WATCH_PLAYER_AGENT, "acceptLanguage", "en",
                "acceptRegion", "US", "utcOffsetMinutes", "0", "visitorData", client.visitor());
        JSONObject payload = object("context", object("client", playerClient, "user", tvUser(pageId)), "videoId", videoId,
                "cpn", nonce, "playbackContext", object("contentPlaybackContext", object("html5Preference", "HTML5_PREF_WANTS",
                        "lactMilliseconds", 60000, "signatureTimestamp", timestamp), "devicePlaybackCapabilities",
                        object("supportsVp9Encoding", true, "supportXhr", false)));
        var headers = watchHeaders(session, pageId, WATCH_PLAYER_AGENT);
        headers.put("X-Youtube-Client-Name", "7");
        headers.put("X-Youtube-Client-Version", WATCH_PLAYER_VERSION);
        if (!client.visitor().isEmpty()) headers.put("X-Goog-Visitor-Id", client.visitor());
        Reply reply = exchange(ORIGIN.resolve(PLAYER_PATH), Collections.unmodifiableMap(headers), payload.toString(), MAX_PRIVATE, false, cancelled);
        if (!successful(reply)) throw invalid();
        JSONObject player = json(reply.body());
        if (player.has("error") || watchLookupSignedOut(player)
                || !"OK".equals(at(player, "playabilityStatus", "status"))
                || !videoId.equals(at(player, "videoDetails", "videoId"))) throw invalid();
        String query = WatchPlayerContext.trackingQuery(string(at(player, "playbackTracking", "videostatsWatchtimeUrl", "baseUrl")));
        if (query == null) throw invalid();
        var record = new RecordedWatch(this, identity, videoId, durationMs, nonce, query);
        sendWatchTracking(session, record, WATCH_START_PATH, "&cmt=" + watchSeconds(positionMs), cancelled);
        return record;
    }

    private static boolean watchLookupSignedOut(Object value) {
        if (value instanceof JSONObject object) {
            if (Boolean.TRUE.equals(object.opt("loggedOut")) || object.has("tvSignInRenderer")) return true;
            for (var keys = object.keys(); keys.hasNext();) {
                String key = keys.next();
                Object child = object.opt(key);
                if ("tabRenderer".equals(key) && Boolean.FALSE.equals(at(child, "selected"))) continue;
                if (watchLookupSignedOut(child)) return true;
            }
        } else if (value instanceof JSONArray array) {
            for (int i = 0; i < array.length(); i++) if (watchLookupSignedOut(array.opt(i))) return true;
        }
        return false;
    }

    @Override public void recordWatchProgress(Session session, Identity identity, WatchRecord handle, long startMs,
                                              long endMs, BooleanSupplier cancelled) throws Failure, InterruptedException {
        checkCancelled(cancelled);
        validateSession(session);
        // A rotated session is allowed; a value-equal Identity from another selection is not.
        if (!(handle instanceof RecordedWatch record) || record.owner() != this || record.identity() != identity
                || startMs < 0 || endMs <= startMs || endMs > record.durationMs()) throw invalid();
        String end = watchSeconds(endMs);
        sendWatchTracking(session, record, WATCH_PROGRESS_PATH,
                "&st=" + watchSeconds(startMs) + "&et=" + end + "&cmt=" + end, cancelled);
    }

    private int discoverWatchContext(String videoId, BooleanSupplier cancelled) throws Failure, InterruptedException {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(25);
        // Distinguish the discovery budget from retirement of the caller's attempt.
        var timedOut = new AtomicBoolean();
        BooleanSupplier stop = () -> {
            if (cancelled.getAsBoolean()) return true;
            if (System.nanoTime() - deadline < 0) return false;
            timedOut.set(true);
            return true;
        };
        try {
            String path = WatchPlayerContext.scriptPath(watchPublic("/watch?v=" + videoId, stop));
            if (path == null) throw invalid();
            int timestamp = WatchPlayerContext.signatureTimestamp(watchPublic(path, stop));
            checkCancelled(stop);
            if (timestamp <= 0) throw invalid();
            return timestamp;
        } catch (InterruptedException interrupted) {
            if (timedOut.get() && !cancelled.getAsBoolean()) throw new Failure(Problem.NETWORK);
            throw interrupted;
        }
    }

    private String watchPublic(String path, BooleanSupplier cancelled) throws Failure, InterruptedException {
        Reply reply = exchange(ORIGIN.resolve(path), Collections.emptyMap(), null, MAX_BOOTSTRAP, false, cancelled);
        if (!successful(reply)) throw invalid();
        return reply.body();
    }

    private void sendWatchTracking(Session session, RecordedWatch record, String path, String position,
                                   BooleanSupplier cancelled) throws Failure, InterruptedException {
        checkCancelled(cancelled);
        validateSession(session);
        URI target = ORIGIN.resolve(path + "?ns=yt&ver=2&docid=" + record.videoId() + "&len=" + watchSeconds(record.durationMs())
                + position + "&cpn=" + record.nonce() + record.trackingQuery());
        var headers = Collections.unmodifiableMap(watchHeaders(session, record.identity().pageId(), AGENT));
        if (!successful(exchange(target, headers, null, HEADERS_ONLY, false, cancelled))) throw invalid();
    }

    private static LinkedHashMap<String, String> watchHeaders(Session session, String pageId, String agent) {
        var headers = new LinkedHashMap<String, String>();
        headers.put("User-Agent", agent);
        headers.put("Referer", ORIGIN + "/tv");
        headers.put("Authorization", "Bearer " + session.accessToken());
        if (pageId != null) headers.put("X-Goog-PageId", pageId);
        return headers;
    }

    private static boolean successful(Reply reply) { return reply.status() >= 200 && reply.status() < 300; }

    private static String watchSeconds(long millis) {
        return java.math.BigDecimal.valueOf(millis, 3).stripTrailingZeros().toPlainString();
    }

    private JSONObject browse(Session session, Identity identity, String browseId, String cursor) throws Failure, InterruptedException {
        validateSession(session);
        if (identity == null || (identity.pageId() != null && !validHeader(identity.pageId()))) throw invalid();
        if (cursor != null) historyCursor(cursor);
        Client client = bootstrap();
        String pageId = identity.pageId();
        return post(HISTORY_PATH, object("context", context(client, pageId),
                cursor == null ? "browseId" : "continuation", cursor == null ? browseId : cursor,
                "racyCheckOk", true, "contentCheckOk", true), session, pageId, false);
    }

    @Override public HomePage homePage(Session session, Identity identity, String cursor) throws Failure, InterruptedException {
        var result = browse(session, identity, "default", cursor);
        var section = cursor == null ? initialHomeSection(result.opt("contents")) : continuationHomeSection(result);
        var rows = section.rows();
        var shelves = new ArrayList<HomeShelf>();
        var flatVideos = new LinkedHashMap<String, Video>();
        String next = section.next();
        boolean signIn = false;
        boolean unsupported = false;
        for (int i = 0; i < rows.length(); i++) {
            if (!(rows.opt(i) instanceof JSONObject row)) throw invalid();
            if (row.has("tvSignInRenderer")) { signIn = true; continue; }
            if (row.has("continuationItemRenderer")) {
                String command = historyCursor(at(row, "continuationItemRenderer", "continuationEndpoint", "continuationCommand", "token"));
                if (next != null && !next.equals(command)) throw invalid();
                next = command;
                continue;
            }
            if (row.has("messageRenderer") || row.has("adSlotRenderer")) continue;
            var direct = readVideo(row, true);
            if (direct != null) {
                if (flatVideos.size() < 24) flatVideos.putIfAbsent(direct.videoId(), direct);
                continue;
            }
            if (knownNonVideoHomeItem(row)) continue;
            var shelf = row.opt("shelfRenderer");
            var header = at(shelf, "headerRenderer", "shelfHeaderRenderer");
            String title = text(at(shelf, "title")).trim();
            if (title.isEmpty()) title = text(at(header, "avatarLockup", "avatarLockupRenderer", "title")).trim();
            boolean shorts = "TVHTML5_SHELF_RENDERER_TYPE_SHORTS".equals(at(shelf, "tvhtml5ShelfRendererType"))
                    || "YOUTUBE_SHORTS_FILL_24".equals(at(header, "icon", "iconType")) || "Shorts".equalsIgnoreCase(title);
            Object items = at(shelf, "content", "horizontalListRenderer", "items");
            if (items == null) items = at(shelf, "content", "gridRenderer", "items");
            if (!(items instanceof JSONArray entries)) { unsupported = true; continue; }
            var videos = new LinkedHashMap<String, Video>();
            for (int j = 0; j < entries.length() && videos.size() < 24; j++) {
                if (!(entries.opt(j) instanceof JSONObject item)) { unsupported = true; continue; }
                var video = readVideo(item, true);
                if (video != null) videos.putIfAbsent(video.videoId(), video);
                else if (!knownNonVideoHomeItem(item)) unsupported = true;
            }
            if (!videos.isEmpty() && shelves.size() < 16) {
                shelves.add(new HomeShelf(shorts ? "Shorts" : title,
                        Collections.unmodifiableList(new ArrayList<>(videos.values()))));
            }
        }
        if (shelves.isEmpty()) {
            if (!flatVideos.isEmpty()) shelves.add(new HomeShelf("", Collections.unmodifiableList(new ArrayList<>(flatVideos.values()))));
            else if (signIn) throw new Failure(Problem.AUTH_REQUIRED);
            else if (unsupported) throw invalid();
        }
        if (cursor == null) {
            int recommended = -1, untitled = -1;
            for (int i = 0; i < shelves.size(); i++) {
                String title = shelves.get(i).title();
                if ("Recommended".equalsIgnoreCase(title)) { recommended = i; break; }
                if (title.isEmpty() && untitled < 0) untitled = i;
            }
            if (recommended < 0) recommended = untitled;
            int offset = recommended < 0 ? 0 : 1;
            if (recommended >= 0) shelves.add(0, new HomeShelf("Recommended", shelves.remove(recommended).videos()));
            for (int i = offset; i < shelves.size(); i++) {
                if ("Shorts".equals(shelves.get(i).title())) { shelves.add(offset, shelves.remove(i)); break; }
            }
        }
        checkInterrupted();
        return new HomePage(Collections.unmodifiableList(shelves), next);
    }

    private record HomeSection(JSONArray rows, String next) { }

    private static HomeSection initialHomeSection(Object surface) throws Failure {
        if (at(surface, "tvBrowseRenderer") != null) surface = at(surface, "tvBrowseRenderer", "content");
        if (at(surface, "tvSurfaceContentRenderer") != null) surface = at(surface, "tvSurfaceContentRenderer", "content");
        if (at(surface, "tvSignInRenderer") instanceof JSONObject) throw new Failure(Problem.AUTH_REQUIRED);
        if (at(surface, "sectionListRenderer") != null) return homeSection(at(surface, "sectionListRenderer"), "contents");
        if (at(surface, "gridRenderer") != null) return homeSection(at(surface, "gridRenderer"), "items");
        return homeSection(at(surface, "horizontalListRenderer"), "items");
    }

    private static HomeSection continuationHomeSection(JSONObject result) throws Failure {
        Object contents = result.opt("continuationContents");
        HomeSection empty = contents instanceof JSONObject envelope && envelope.length() == 0
                ? new HomeSection(new JSONArray(), null) : null;
        for (String key : new String[] {"sectionListContinuation", "gridContinuation", "horizontalListContinuation"}) {
            Object legacy = at(contents, key);
            if (legacy == null) continue;
            var section = homeSection(legacy, "sectionListContinuation".equals(key) ? "contents" : "items");
            if (section.rows().length() > 0 || section.next() != null) return section;
            empty = section;
        }
        var surface = at(contents, "tvSurfaceContentContinuation", "content");
        if (surface != null) return initialHomeSection(surface);
        var paging = pagingBody(result, null, true);
        if (paging.rows() != null) return new HomeSection(paging.rows(), null);
        if (empty != null && !paging.sawCommand()) return empty;
        throw invalid();
    }

    private static HomeSection homeSection(Object section, String rows) throws Failure {
        return new HomeSection(historyRows(section, rows), readLegacyNext(section));
    }

    private static boolean knownNonVideoHomeItem(JSONObject item) {
        if (item.has("adSlotRenderer") || item.has("continuationItemRenderer")) return true;
        return switch (string(at(item, "tileRenderer", "contentType"))) {
            case "TILE_CONTENT_TYPE_CHANNEL", "TILE_CONTENT_TYPE_PLAYLIST" -> true;
            default -> false;
        };
    }

    @Override public SubscriptionsPage subscriptionsPage(Session session, Identity identity, String cursor, String target)
            throws Failure, InterruptedException {
        if (target != null && (cursor == null || !present(target) || target.length() > 256)) throw invalid();
        JSONObject result = browse(session, identity, "FEsubscriptions", cursor);
        var page = new HistoryBody(target, true);
        var channels = new ArrayList<SubscriptionChannel>();
        if (cursor == null) readInitialSubscriptions(result, channels, page);
        else readHistoryContinuation(result, page);
        if (page.sawSignInRow && page.videos.isEmpty()) throw new Failure(Problem.AUTH_REQUIRED);
        if (page.hasUnsupportedItems && page.videos.isEmpty()) throw invalid();
        checkInterrupted();
        return new SubscriptionsPage(Collections.unmodifiableList(channels), Collections.unmodifiableList(page.videos),
                page.next, page.nextTarget);
    }

    private static void readInitialSubscriptions(JSONObject result, List<SubscriptionChannel> channels, HistoryBody page)
            throws Failure, InterruptedException {
        Object surface = at(result, "contents", "tvBrowseRenderer", "content");
        if (at(surface, "tvSignInRenderer") instanceof JSONObject) throw new Failure(Problem.AUTH_REQUIRED);
        if (at(surface, "tvSurfaceContentRenderer", "content", "tvSignInRenderer") instanceof JSONObject)
            throw new Failure(Problem.AUTH_REQUIRED);
        // The first secondary-nav section is the feed. Channel tabs may all have FEsubscriptions as browseId.
        JSONArray sections = array(at(surface, "tvSecondaryNavRenderer", "sections"));
        JSONArray tabs = array(at(sections.opt(0), "tvSecondaryNavSectionRenderer", "tabs"));
        if (tabs.length() == 0) return;
        var ordered = new ArrayList<JSONObject>();
        JSONObject aggregate = null;
        for (int i = 0; i < tabs.length(); i++) {
            Object tab = at(tabs.opt(i), "tabRenderer");
            if (tab == null) tab = at(tabs.opt(i), "expandableTabRenderer");
            if (!(tab instanceof JSONObject item)) throw invalid();
            ordered.add(item);
            if (aggregate == null && "FEsubscriptions".equals(at(item, "endpoint", "browseEndpoint", "browseId")))
                aggregate = item;
        }
        if (aggregate == null) aggregate = ordered.get(0);
        readHistory(aggregate.opt("content"), page);
        var seenChannels = new HashSet<String>();
        for (int i = 0; i < ordered.size(); i++) {
            checkInterrupted();
            JSONObject tab = ordered.get(i);
            if (i == 0 && (tab.opt("thumbnail") == null || tab.isNull("thumbnail"))) continue;
            String name = string(tab.opt("title"));
            if (!present(name)) throw invalid();
            String reload = tab == aggregate ? null : subscriptionReload(tab);
            if (reload != null && !seenChannels.add(subscriptionChannelKey(tab, reload))) continue;
            channels.add(new SubscriptionChannel(name, reload, subscriptionAvatar(tab)));
        }
    }

    private static String subscriptionChannelKey(JSONObject tab, String reload) {
        String browseId = string(at(tab, "endpoint", "browseEndpoint", "browseId"));
        if (browseId != null && browseId.matches("UC[A-Za-z0-9_-]{22}")) return "channel:" + browseId;
        // TV commonly uses the same browseId on every tab. Only matching nonempty params
        // identify the same browse target; otherwise fall back to the exact reload route.
        String params = string(at(tab, "endpoint", "browseEndpoint", "params"));
        if ("FEsubscriptions".equals(browseId) && present(params)) return "browse:" + params;
        return "reload:" + reload;
    }

    private static String subscriptionReload(JSONObject tab) throws Failure {
        Object continuation = at(tab, "content", "tvSurfaceContentRenderer", "continuation");
        for (String kind : new String[] {"nextContinuationData", "nextRadioContinuationData", "reloadContinuationData"}) {
            Object value = at(continuation, kind);
            if (value != null) return historyCursor(at(value, "continuation"));
        }
        return null;
    }

    private static String subscriptionAvatar(JSONObject tab) {
        return avatarUrl(at(tab, "thumbnail", "thumbnails"), true);
    }

    private static String avatarUrl(Object thumbnails, boolean allowQuery) {
        if (!(thumbnails instanceof JSONArray images)) return null;
        for (int i = 0; i < images.length(); i++) {
            String url = subscriptionAvatarUrl(string(at(images.opt(i), "url")));
            if (url != null && (allowQuery || URI.create(url).getRawQuery() == null)) return url;
        }
        return null;
    }

    /** Normalizes an optional provider thumbnail URL; not a video thumbnail or playback allowlist. */
    static String subscriptionAvatarUrl(String url) {
        if (url == null || url.length() > 2048) return null;
        if (url.startsWith("//")) url = "https:" + url;
        try {
            URI uri = URI.create(url);
            if (!"https".equalsIgnoreCase(uri.getScheme()) || (uri.getPort() != -1 && uri.getPort() != 443)
                    || uri.getRawUserInfo() != null || uri.getRawFragment() != null
                    || uri.getRawPath() == null || uri.getRawPath().isEmpty()) return null;
            String host = uri.getHost();
            if ("yt3.googleusercontent.com".equalsIgnoreCase(host) || "yt3.ggpht.com".equalsIgnoreCase(host)
                    || "lh3.googleusercontent.com".equalsIgnoreCase(host)) {
                String ascii = uri.toASCIIString();
                if (ascii.length() <= 2048) return ascii;
            }
        } catch (IllegalArgumentException ignored) { /* Keep the channel without an image. */ }
        return null;
    }

    @Override public HistoryPage historyPage(Session session, Identity identity, String cursor, String target) throws Failure, InterruptedException {
        JSONObject result = browse(session, identity, "FEhistory", cursor);
        var page = new HistoryBody(cursor == null ? null : target);
        if (cursor == null) readHistory(result.opt("contents"), page);
        else readHistoryContinuation(result, page);
        // With a sign-in row present, a token alone does not prove History was returned.
        if (page.sawSignInRow && page.videos.isEmpty()) throw new Failure(Problem.AUTH_REQUIRED);
        if (page.hasUnsupportedItems && page.videos.isEmpty()) throw invalid();
        checkInterrupted();
        return new HistoryPage(Collections.unmodifiableList(page.videos), page.next, page.nextTarget);
    }

    private static final class HistoryBody {
        final List<Video> videos = new ArrayList<>();
        final String expectedTarget;
        final boolean subscriptions;
        String next;
        String nextTarget;
        String scope;
        boolean hasUnsupportedItems;
        boolean sawSignInRow;

        HistoryBody(String expectedTarget) { this(expectedTarget, false); }

        HistoryBody(String expectedTarget, boolean subscriptions) {
            this.expectedTarget = scope = expectedTarget;
            this.subscriptions = subscriptions;
        }

        void addCursor(Object value) throws Failure {
            String cursor = historyCursor(value);
            if (next != null && (!next.equals(cursor) || !java.util.Objects.equals(nextTarget, scope))) throw invalid();
            next = cursor;
            nextTarget = scope;
        }
    }

    private static String historyCursor(Object value) throws Failure {
        if (!(value instanceof String cursor) || cursor.isEmpty() || cursor.length() > 8192) throw invalid();
        for (int i = 0; i < cursor.length(); i++) {
            char ch = cursor.charAt(i);
            if (ch < '!' || ch > '~') throw invalid();
        }
        return cursor;
    }

    private static void readHistoryContinuation(JSONObject result, HistoryBody page) throws Failure {
        Object containers = result.opt("continuationContents");
        boolean emptyLegacy = containers instanceof JSONObject envelope && envelope.length() == 0;
        String[][] legacy = {{"gridContinuation", "items"}, {"sectionListContinuation", "contents"},
                {"horizontalListContinuation", "items"}, {"playlistVideoListContinuation", "contents"}};
        for (var route : legacy) {
            Object container = at(containers, route[0]);
            if (container == null) continue;
            String target = historyTarget(container);
            if (target != null && page.expectedTarget != null && !page.expectedTarget.equals(target)) continue;
            var rows = historyRows(container, route[1]);
            if (rows.length() == 0 && readLegacyNext(container) == null) {
                emptyLegacy = true;
                continue;
            }
            readContainer(container, route[1], page);
            return;
        }
        Object surface = at(containers, "tvSurfaceContentContinuation", "content");
        if (surface != null) {
            readHistory(surface, page);
            return;
        }
        var body = pagingBody(result, page.expectedTarget, page.subscriptions && page.expectedTarget == null);
        if (body.rows() != null) {
            if (page.subscriptions && body.target() != null) page.scope = body.target();
            readItems(body.rows(), page);
        } else if (body.sawCommand() || !emptyLegacy) throw invalid();
    }

    private record PagingBody(JSONArray rows, boolean sawCommand, String target) { }

    private static PagingBody pagingBody(JSONObject result, String expectedTarget, boolean acceptUnscopedTarget) throws Failure {
        JSONArray selected = null;
        String selectedTarget = null;
        boolean sawPagingCommand = false;
        for (String envelope : new String[] {"onResponseReceivedActions", "onResponseReceivedEndpoints", "onResponseReceivedCommands"}) {
            if (!result.has(envelope)) continue;
            JSONArray commands = array(result.opt(envelope));
            for (int i = 0; i < commands.length(); i++) {
                if (!(commands.opt(i) instanceof JSONObject entry)) throw invalid();
                for (String kind : new String[] {"appendContinuationItemsAction", "reloadContinuationItemsCommand", "reloadContinuationItemsAction"}) {
                    if (!entry.has(kind)) continue;
                    Object command = entry.opt(kind);
                    String target = historyTarget(command);
                    if (target != null && !target.equals(expectedTarget) && !acceptUnscopedTarget) continue;
                    sawPagingCommand = true;
                    Object slot = at(command, "slot");
                    if ("RELOAD_CONTINUATION_SLOT_HEADER".equals(slot)) continue;
                    boolean append = "appendContinuationItemsAction".equals(kind);
                    if ((!append || slot != null) && !"RELOAD_CONTINUATION_SLOT_BODY".equals(slot)) throw invalid();
                    if (selected != null) throw invalid();
                    selected = array(at(command, "continuationItems"));
                    selectedTarget = target;
                }
            }
        }
        return new PagingBody(selected, sawPagingCommand, selectedTarget);
    }

    private static void readHistory(Object value, HistoryBody page) throws Failure {
        if (!(value instanceof JSONObject node)) throw invalid();
        if (node.has("tvBrowseRenderer")) {
            readHistory(at(node, "tvBrowseRenderer", "content"), page);
        } else if (node.has("tvSurfaceContentRenderer")) {
            readHistory(at(node, "tvSurfaceContentRenderer", "content"), page);
        } else if (node.has("tvSecondaryNavRenderer")) {
            JSONArray sections = array(at(node, "tvSecondaryNavRenderer", "sections"));
            JSONObject active = null;
            for (int i = 0; i < sections.length(); i++) {
                Object section = at(sections.opt(i), "tvSecondaryNavSectionRenderer");
                if (section == null) continue;
                JSONObject selected = selectedTab(array(at(section, "tabs")));
                if (selected == null) continue;
                if (active != null) throw invalid();
                active = selected;
            }
            readHistory(at(active, "content"), page);
        } else if (node.has("tabs")) {
            readHistory(at(selectedTab(array(node.opt("tabs"))), "content"), page);
        } else if (node.has("twoColumnRenderer")) {
            readHistory(at(node, "twoColumnRenderer", "rightColumn"), page);
        } else if (node.has("gridRenderer")) {
            readContainer(node.opt("gridRenderer"), "items", page);
        } else if (node.has("horizontalListRenderer")) {
            readContainer(node.opt("horizontalListRenderer"), "items", page);
        } else if (node.has("sectionListRenderer")) {
            readContainer(node.opt("sectionListRenderer"), "contents", page);
        } else if (node.has("itemSectionRenderer")) {
            readContainer(node.opt("itemSectionRenderer"), "contents", page);
        } else if (node.has("playlistVideoListRenderer")) {
            readContainer(node.opt("playlistVideoListRenderer"), "contents", page);
        } else if (node.has("shelfRenderer")) {
            readHistory(at(node, "shelfRenderer", "content"), page);
        } else if (node.has("items")) {
            readContainer(node, "items", page);
        } else if (node.opt("tvSignInRenderer") instanceof JSONObject) {
            throw new Failure(Problem.AUTH_REQUIRED);
        } else if (!(node.opt("messageRenderer") instanceof JSONObject)) {
            throw invalid();
        }
    }

    private static JSONObject selectedTab(JSONArray tabs) throws Failure {
        JSONObject active = null;
        for (int i = 0; i < tabs.length(); i++) {
            if (at(tabs.opt(i), "tabRenderer") instanceof JSONObject tab && Boolean.TRUE.equals(tab.opt("selected"))) {
                if (active != null) throw invalid();
                active = tab;
            }
        }
        return active;
    }

    private static JSONArray historyRows(Object container, String key) throws Failure {
        Object rows = at(container, key);
        if (rows == null && at(container, "tvSignInRenderer") instanceof JSONObject) throw new Failure(Problem.AUTH_REQUIRED);
        return array(rows);
    }

    private static void readContainer(Object container, String items, HistoryBody page) throws Failure {
        JSONArray rows = historyRows(container, items);
        String outer = page.scope;
        String target = historyTarget(container);
        if (target != null) {
            String expected = page.subscriptions ? outer : page.expectedTarget;
            if (expected != null && !expected.equals(target)) throw invalid();
            page.scope = target;
        }
        String next = readLegacyNext(container);
        if (next != null) page.addCursor(next);
        readItems(rows, page);
        page.scope = outer;
    }

    private static String historyTarget(Object container) throws Failure {
        Object target = at(container, "targetId");
        if (target == null) return null;
        if (!(target instanceof String id) || !present(id) || id.length() > 256) throw invalid();
        return id;
    }

    private static String readLegacyNext(Object container) throws Failure {
        Object continuations = at(container, "continuations");
        if (continuations == null) return null;
        String next = null;
        JSONArray entries = array(continuations);
        for (int i = 0; i < entries.length(); i++) {
            if (!(entries.opt(i) instanceof JSONObject entry)) throw invalid();
            if (!entry.has("nextContinuationData")) continue;
            String token = historyCursor(at(entry, "nextContinuationData", "continuation"));
            if (next != null && !next.equals(token)) throw invalid();
            next = token;
        }
        return next;
    }

    private static void readItems(Object value, HistoryBody page) throws Failure {
        JSONArray items = array(value);
        // Pinned TV subscriptions show a long Most relevant/Shorts shelf alongside 3-card chronological rows.
        boolean useThreeCardRows = false;
        if (page.subscriptions) for (int i = 0; i < items.length(); i++) {
            if (subscriptionRowSize(items.opt(i)) == 3) { useThreeCardRows = true; break; }
        }
        for (int i = 0; i < items.length(); i++) {
            if (!(items.opt(i) instanceof JSONObject item)) throw invalid();
            if (useThreeCardRows && !item.has("continuationItemRenderer") && subscriptionRowSize(item) != 3) continue;
            if (item.has("shelfRenderer") || item.has("itemSectionRenderer") || item.has("gridRenderer")
                    || item.has("horizontalListRenderer") || item.has("sectionListRenderer")) {
                readHistory(item, page);
                continue;
            }
            if (item.has("continuationItemRenderer")) {
                page.addCursor(at(item, "continuationItemRenderer", "continuationEndpoint", "continuationCommand", "token"));
                continue;
            }
            Video video = readVideo(item, false);
            if (video != null) page.videos.add(video);
            else if (item.opt("tvSignInRenderer") instanceof JSONObject) page.sawSignInRow = true;
            else if (!(item.opt("messageRenderer") instanceof JSONObject)) page.hasUnsupportedItems = true;
        }
    }

    private static int subscriptionRowSize(Object row) {
        Object items = at(row, "gridRenderer", "items");
        if (items == null) items = at(row, "shelfRenderer", "content", "horizontalListRenderer", "items");
        if (items == null) items = at(row, "shelfRenderer", "content", "gridRenderer", "items");
        return items instanceof JSONArray array ? array.length() : 0;
    }

    private static final Pattern PUBLICATION_AGE = Pattern.compile(
            "(?:(?:Streamed |Premiered )?[0-9]{1,6} (?:second|minute|hour|day|week|month|year)s? ago|Just now)",
            Pattern.CASE_INSENSITIVE);

    private static Video readVideo(JSONObject item, boolean includeShortTiles) {
        Object card;
        String id;
        String title;
        String channel = "";
        String statsAge = null;
        Object progress = null;
        if ((card = item.opt("tileRenderer")) instanceof JSONObject) {
            boolean shortTile = includeShortTiles && "TILE_CONTENT_TYPE_SHORTS".equals(at(card, "contentType"));
            if (!shortTile && !"TILE_CONTENT_TYPE_VIDEO".equals(at(card, "contentType"))) return null;
            id = string(at(card, "onSelectCommand", shortTile ? "reelWatchEndpoint" : "watchEndpoint", "videoId"));

            Object meta = at(card, "metadata", "tileMetadataRenderer");
            title = text(at(meta, "title"));
            if (shortTile && title.isEmpty()) {
                Object overlays = at(card, "header", "tileHeaderRenderer", "thumbnailOverlays");
                title = text(at(find(overlays, "tileMetadataRenderer"), "title"));
            }
            Object lines = at(meta, "lines");
            if (!shortTile && lines instanceof JSONArray rows) {
                Object parts = at(rows.opt(0), "lineRenderer", "items");
                if (parts instanceof JSONArray entries) channel = text(at(entries.opt(0), "lineItemRenderer", "text"));
            }
            statsAge = statsAge(lines, shortTile ? 0 : 1, "lineRenderer", "items");
            progress = overlayProgress(at(card, "header", "tileHeaderRenderer", "thumbnailOverlays"));
        } else if ((card = item.opt("lockupViewModel")) instanceof JSONObject) {
            if (!"LOCKUP_CONTENT_TYPE_VIDEO".equals(at(card, "contentType"))) return null;
            id = string(at(card, "contentId"));
            Object meta = at(card, "metadata", "lockupMetadataViewModel");
            title = text(at(meta, "title"));
            Object rows = at(meta, "metadata", "contentMetadataViewModel", "metadataRows");
            if (rows instanceof JSONArray entries) {
                Object parts = at(entries.opt(0), "metadataParts");
                if (parts instanceof JSONArray byline) channel = text(at(byline.opt(0), "text"));
            }
            statsAge = statsAge(rows, 1, "metadataParts");
            progress = find(at(card, "contentImage"), "startPercent");
        } else if ((card = item.opt("shortsLockupViewModel")) instanceof JSONObject) {
            id = string(at(card, "onTap", "innertubeCommand", "reelWatchEndpoint", "videoId"));
            title = text(at(card, "overlayMetadata", "primaryText"));
        } else {
            card = item.has("gridVideoRenderer") ? item.opt("gridVideoRenderer") : item.opt("videoRenderer");
            if (!(card instanceof JSONObject)) return null;
            id = string(at(card, "videoId"));
            title = text(at(card, "title"));
            channel = text(at(card, "shortBylineText"));
            if (channel.isEmpty()) channel = text(at(card, "longBylineText"));
            progress = overlayProgress(at(card, "thumbnailOverlays"));
        }
        if (!HistoryResults.isVideoId(id) || !present(title)) return null;
        Integer watched = null;
        if (progress instanceof Number number) {
            double value = number.doubleValue();
            if (Double.isFinite(value) && value == Math.rint(value)) watched = (int) Math.max(0, Math.min(100, value));
        }
        String age = publicationAge(at(card, "publishedTimeText"));
        return new Video(id, title, channel, watched, age != null ? age : statsAge,
                publicationDate(at(card, "publishDate")), cardDuration(card));
    }

    private static String cardDuration(Object card) {
        String duration = Video.readDuration(at(card, "lengthText"));
        if (!duration.isEmpty()) return duration;
        for (Object overlays : new Object[] { at(card, "thumbnailOverlays"), at(card, "header", "tileHeaderRenderer", "thumbnailOverlays") }) {
            if (!(overlays instanceof JSONArray entries)) continue;
            for (int i = 0; i < entries.length(); i++) {
                duration = Video.readDuration(at(entries.opt(i), "thumbnailOverlayTimeStatusRenderer", "text"));
                if (!duration.isEmpty()) return duration;
            }
        }
        for (String image : new String[] { "contentImage", "thumbnail" }) {
            if (!(at(card, image, "thumbnailViewModel", "overlays") instanceof JSONArray entries)) continue;
            for (int i = 0; i < entries.length(); i++) {
                if (!(at(entries.opt(i), "thumbnailOverlayBadgeViewModel", "thumbnailBadges") instanceof JSONArray badges)) continue;
                for (int j = 0; j < badges.length(); j++) {
                    duration = Video.readDuration(at(badges.opt(j), "thumbnailBadgeViewModel", "text"));
                    if (!duration.isEmpty()) return duration;
                }
            }
        }
        return "";
    }

    private static String statsAge(Object rows, int firstStatsRow, String... partsPath) {
        if (!(rows instanceof JSONArray entries)) return null;
        for (int i = firstStatsRow; i < entries.length(); i++) {
            if (!(at(entries.opt(i), partsPath) instanceof JSONArray parts)) continue;
            for (int j = 0; j < parts.length(); j++) {
                Object part = parts.opt(j);
                if (partsPath.length == 2) part = at(part, "lineItemRenderer");
                String age = publicationAge(at(part, "text"));
                if (age != null) return age;
            }
        }
        return null;
    }

    private static String publicationAge(Object field) {
        String label = text(field).trim();
        return label.length() <= 64 && PUBLICATION_AGE.matcher(label).matches() ? label : null;
    }

    private static LocalDate publicationDate(Object field) {
        if (!(field instanceof String date) || date.length() != 10) return null;
        try { return LocalDate.parse(date); }
        catch (DateTimeParseException ignored) { return null; }
    }

    private static Object overlayProgress(Object overlays) {
        if (overlays instanceof JSONArray entries) {
            for (int i = 0; i < entries.length(); i++) {
                Object watched = at(entries.opt(i), "thumbnailOverlayResumePlaybackRenderer", "percentDurationWatched");
                if (watched instanceof Number) return watched;
            }
        }
        return null;
    }

    private Client bootstrap() throws Failure, InterruptedException { return bootstrap(ACTIVE); }

    private Client bootstrap(BooleanSupplier cancelled) throws Failure, InterruptedException {
        checkCancelled(cancelled);
        Client cached = discovered;
        if (cached != null) return cached;
        discoveryLock.lockInterruptibly();
        try {
            checkCancelled(cancelled);
            cached = discovered;
            if (cached != null) return cached;
            String html = get(ORIGIN.resolve("/tv"), cancelled);
            String path = "";
            for (Pattern pattern : SCRIPT_PATHS) {
                path = match(pattern, html);
                if (!path.isEmpty()) break;
            }
            if (path.isEmpty()) throw invalid();
            URI script = ORIGIN.resolve(parseUri(path));
            if (!"https".equalsIgnoreCase(script.getScheme()) || !"www.youtube.com".equalsIgnoreCase(script.getHost())
                    || (script.getPort() != -1 && script.getPort() != 443) || script.getRawUserInfo() != null
                    || script.getRawFragment() != null || script.getPath().isEmpty()) throw invalid();
            Matcher credentials = CREDENTIALS.matcher(get(script, cancelled));
            if (!credentials.find()) throw invalid();
            String version = match(VERSION, html);
            checkCancelled(cancelled);
            cached = new Client(credentials.group(1), credentials.group(2), version.isEmpty() ? "7.20260901.15.00" : version,
                    match(VISITOR, html));
            discovered = cached;
            return cached;
        } finally {
            discoveryLock.unlock();
        }
    }

    private String get(URI uri, BooleanSupplier cancelled) throws Failure, InterruptedException {
        Reply reply = exchange(uri, Collections.singletonMap("User-Agent", AGENT), null, MAX_BOOTSTRAP, false, cancelled);
        if (reply.status() != 200) throw new Failure(reply.status() >= 500 || reply.status() == 429 ? Problem.NETWORK : Problem.INVALID_RESPONSE);
        return reply.body();
    }

    private JSONObject post(String path, JSONObject payload, Session session, String pageId, boolean polling)
            throws Failure, InterruptedException {
        var headers = new LinkedHashMap<String, String>();
        boolean history = HISTORY_PATH.equals(path);
        headers.put("User-Agent", AGENT);
        if (session != null) headers.put("Authorization", "Bearer " + session.accessToken());
        if (pageId != null) headers.put("X-Goog-PageId", pageId);
        if (history) headers.put("Referer", ORIGIN + "/tv");
        Reply reply = exchange(ORIGIN.resolve(path), Collections.unmodifiableMap(headers), payload.toString(), MAX_PRIVATE, polling);
        int status = reply.status();
        if (status == 401) throw new Failure(Problem.AUTH_REQUIRED);
        if (status == 403) {
            throw new Failure(!history || explicitlyUnauthenticated(reply.body())
                    ? Problem.AUTH_REQUIRED : Problem.HISTORY_DENIED);
        }
        if (polling && !reply.hasRetryAfter() && (status == 502 || status == 504)) {
            throw new Failure(Problem.POLL_TRANSIENT, ApprovalDiagnostic.SERVER);
        }
        if (status == 429 || status >= 500) {
            throw new Failure(Problem.NETWORK,
                    !polling ? null : status == 429 ? ApprovalDiagnostic.THROTTLED : ApprovalDiagnostic.SERVER);
        }
        if (status < 200 || (status >= 300 && status < 400)) throw invalid();
        JSONObject result = json(reply.body());
        Object error = result.opt("error");
        if (error != null) {
            String code = string(error);
            Object providerStatus = at(error, "status");
            if (polling && (status == 200 || status == 400)) {
                switch (code) {
                    case "authorization_pending", "slow_down": return result;
                    case "access_denied": throw new Failure(Problem.DECLINED);
                    case "expired_token": throw new Failure(Problem.EXPIRED);
                }
            }
            if (status == 400 && TOKEN_PATH.equals(path) && !polling && "refresh_token".equals(payload.opt("grant_type"))
                    && "invalid_grant".equals(code)) throw new Failure(Problem.REFRESH_GRANT_REJECTED);
            if ("invalid_grant".equals(code) || "invalid_token".equals(code) || "authorization_required".equals(code)
                    || "access_denied".equals(code) || "expired_token".equals(code)
                    || "UNAUTHENTICATED".equals(providerStatus)) {
                throw new Failure(Problem.AUTH_REQUIRED);
            }
            if ("PERMISSION_DENIED".equals(providerStatus)) {
                throw new Failure(history ? Problem.HISTORY_DENIED : Problem.AUTH_REQUIRED);
            }
            throw invalid();
        }
        if (status >= 300) throw invalid();
        if (session != null && (Boolean.TRUE.equals(at(result, "responseContext", "mainAppWebResponseContext", "loggedOut"))
                || Boolean.TRUE.equals(result.opt("loggedOut")) || (!history && find(result.opt("contents"), "tvSignInRenderer") != null))) {
            throw new Failure(Problem.AUTH_REQUIRED);
        }
        return result;
    }

    private static boolean explicitlyUnauthenticated(String body) {
        try {
            return "UNAUTHENTICATED".equals(at(json(body), "error", "status"));
        } catch (Failure ignored) {
            return false; // A bare or non-JSON History 403 is not evidence of expired authorization.
        }
    }

    private Reply exchange(URI uri, Map<String, String> headers, String body, int limit, boolean polling)
            throws Failure, InterruptedException {
        return exchange(uri, headers, body, limit, polling, ACTIVE);
    }

    private Reply exchange(URI uri, Map<String, String> headers, String body, int limit, boolean polling, BooleanSupplier cancelled)
            throws Failure, InterruptedException {
        checkCancelled(cancelled);
        try {
            Reply reply = transport.fetch(uri, headers, body, limit, cancelled);
            checkCancelled(cancelled);
            return reply;
        } catch (IOException problem) {
            checkCancelled(cancelled);
            var diagnostic = problem instanceof TransportFailure safe ? safe.diagnostic : transportDiagnostic(problem, false);
            throw new Failure(polling && diagnostic == ApprovalDiagnostic.TIMEOUT ? Problem.POLL_TRANSIENT : Problem.NETWORK,
                    polling ? diagnostic : null);
        } catch (IllegalArgumentException ignored) {
            checkCancelled(cancelled);
            throw new Failure(Problem.NETWORK, polling ? ApprovalDiagnostic.REQUEST : null);
        }
    }

    private static ApprovalDiagnostic transportDiagnostic(IOException problem, boolean readingResponse) {
        if (problem instanceof InterruptedIOException) return ApprovalDiagnostic.TIMEOUT;
        if (readingResponse) return ApprovalDiagnostic.READ;
        if (problem instanceof UnknownHostException) return ApprovalDiagnostic.DNS;
        if (problem instanceof SSLException) return ApprovalDiagnostic.TLS;
        if (problem instanceof ConnectException) return ApprovalDiagnostic.CONNECT;
        if (problem instanceof SocketException) return ApprovalDiagnostic.SOCKET;
        return ApprovalDiagnostic.REQUEST;
    }

    // Only the allowlisted category crosses the asynchronous boundary: never the raw cause.
    private static final class TransportFailure extends IOException {
        final ApprovalDiagnostic diagnostic;
        TransportFailure(IOException problem, boolean readingResponse) {
            diagnostic = transportDiagnostic(problem, readingResponse);
        }
    }

    static final class HttpTransport implements Transport {
        private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
        private final Call.Factory client;
        HttpTransport() { this(new OkHttpClient.Builder()
                .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
                .cookieJar(CookieJar.NO_COOKIES).callTimeout(20, TimeUnit.SECONDS)
                .addNetworkInterceptor(chain -> {
                    // An enqueued call can outlive its attempt before OkHttp reaches the socket.
                    var cancelled = chain.request().tag(BooleanSupplier.class);
                    if (cancelled != null && cancelled.getAsBoolean()) throw new IOException();
                    var sent = chain.request().tag(WatchWrite.class);
                    if (sent != null && !sent.admitted.compareAndSet(false, true)) throw new IOException();
                    Response response = chain.proceed(chain.request());
                    // OkHttp can replay a 503 with Retry-After: 0 even with connection retries off.
                    return response.code() == 503 ? response.newBuilder().removeHeader("Retry-After").build() : response;
                }).build()); }

        HttpTransport(Call.Factory client) { this.client = client; }

        // Tracking is a mutation despite the method being GET. Refuse any second network hop
        // even if OkHttp proposes a follow-up that is not controlled by retryOnConnectionFailure.
        private static final class WatchWrite {
            final AtomicBoolean admitted = new AtomicBoolean();
        }

        @Override public Reply fetch(URI uri, Map<String, String> headers, String body, int limit)
                throws IOException, InterruptedException, Failure { return fetch(uri, headers, body, limit, ACTIVE); }

        @Override public Reply fetch(URI uri, Map<String, String> headers, String body, int limit, BooleanSupplier cancelled)
                throws IOException, InterruptedException, Failure {
            Request.Builder request = new Request.Builder().url(uri.toASCIIString());
            if (cancelled != ACTIVE) request.tag(BooleanSupplier.class, cancelled);
            if (limit == HEADERS_ONLY) request.tag(WatchWrite.class, new WatchWrite());
            headers.forEach(request::header);
            if (body != null) request.post(RequestBody.create(body, JSON));
            Call call = client.newCall(request.build());
            var pending = new CompletableFuture<Reply>();
            checkCancelled(cancelled);
            call.enqueue(new Callback() {
                @Override public void onFailure(Call ignored, IOException problem) {
                    pending.completeExceptionally(new TransportFailure(problem, false));
                }
                @Override public void onResponse(Call ignored, Response response) {
                    try (Response closeable = response) {
                        int status = closeable.code();
                        boolean historyForbidden = status == 403 && HISTORY_PATH.equals(uri.getRawPath());
                        if (limit == HEADERS_ONLY || (status >= 300 && status < 400) || status == 401 || (status == 403 && !historyForbidden)
                                || status == 429 || status >= 500) {
                            pending.complete(new Reply(status, "", closeable.header("Retry-After") != null));
                            return;
                        }
                        ResponseBody responseBody = closeable.body();
                        if (responseBody == null || responseBody.contentLength() > limit) {
                            if (!historyForbidden) throw invalid();
                            pending.complete(new Reply(status, ""));
                            return;
                        }
                        BufferedSource source = responseBody.source();
                        // Limit decoded bytes, including transparent gzip, rather than trusting Content-Length.
                        boolean oversized = source.request(limit + 1L);
                        if (oversized && !historyForbidden) throw invalid();
                        pending.complete(new Reply(status, oversized ? "" : source.readUtf8()));
                    } catch (IOException problem) {
                        pending.completeExceptionally(new TransportFailure(problem, true));
                    } catch (Failure problem) {
                        pending.completeExceptionally(problem);
                    }
                }
            });
            try {
                if (cancelled == ACTIVE) return pending.get();
                while (true) {
                    checkCancelled(cancelled);
                    try { return pending.get(50, TimeUnit.MILLISECONDS); }
                    catch (TimeoutException ignored) { /* Recheck ownership without waiting for network completion. */ }
                }
            } catch (InterruptedException interrupted) {
                call.cancel();
                throw interrupted;
            } catch (ExecutionException failed) {
                if (failed.getCause() instanceof Failure safe) throw safe;
                if (failed.getCause() instanceof TransportFailure safe) throw safe;
                throw new IOException();
            }
        }
    }

    private static JSONObject context(Client client, String pageId) throws Failure {
        JSONObject info = object("clientName", "TVHTML5", "clientVersion", client.version(), "clientScreen", "WATCH",
                "userAgent", AGENT, "browserName", "Cobalt", "browserVersion", BROWSER_VERSION, "hl", "en", "gl", "US",
                "acceptLanguage", "en", "acceptRegion", "US", "utcOffsetMinutes", "0", "webpSupport", false,
                "animatedWebpSupport", true, "tvAppInfo", object("appQuality", "TV_APP_QUALITY_FULL_ANIMATION", "zylonLeftNav", true));
        if (!client.visitor().isEmpty()) put(info, "visitorData", client.visitor());
        return object("client", info, "user", tvUser(pageId));
    }

    private static JSONObject tvUser(String pageId) throws Failure {
        JSONObject user = object("enableSafetyMode", false, "lockedSafetyMode", false);
        if (pageId != null) put(user, "onBehalfOfUser", pageId);
        return user;
    }

    private void validateSession(Session session) throws Failure, InterruptedException {
        checkInterrupted();
        if (session == null || !validHeader(session.accessToken()) || session.expiresAtMs() <= now.getAsLong()) {
            throw new Failure(Problem.AUTH_REQUIRED);
        }
    }

    private Session session(JSONObject result, String previousRefresh) throws Failure {
        if (result.has("token_type") && !"Bearer".equalsIgnoreCase(string(result.opt("token_type")))) throw invalid();
        String access = required(result, "access_token");
        if (!validHeader(access)) throw invalid();
        String refresh = result.has("refresh_token") || previousRefresh == null ? required(result, "refresh_token") : previousRefresh;
        return new Session(access, refresh, expiry(result));
    }

    private long expiry(JSONObject result) throws Failure { return now.getAsLong() + positive(result, "expires_in") * 1000L; }

    private static int positive(JSONObject result, String field) throws Failure {
        Object value = result.opt(field);
        if (value instanceof Number n) {
            double d = n.doubleValue();
            if (d > 0 && d <= Integer.MAX_VALUE && d == Math.rint(d)) return (int) d;
        }
        throw invalid();
    }

    private static String required(JSONObject result, String field) throws Failure {
        String value = string(result.opt(field));
        if (!present(value)) throw invalid();
        return value;
    }

    private static boolean validHeader(String value) {
        if (!present(value)) return false;
        for (int i = 0; i < value.length(); i++) if (value.charAt(i) < 33 || value.charAt(i) > 126) return false;
        return true;
    }

    private static boolean present(String value) { return value != null && !value.trim().isEmpty(); }
    private static String string(Object value) { return value instanceof String text ? text : ""; }
    private static Failure invalid() { return new Failure(Problem.INVALID_RESPONSE); }
    private static void checkInterrupted() throws InterruptedException {
        if (Thread.interrupted()) throw new InterruptedException();
    }

    private static void checkCancelled(BooleanSupplier cancelled) throws InterruptedException {
        checkInterrupted();
        if (cancelled == null || cancelled.getAsBoolean()) throw new InterruptedException();
    }

    private static URI parseUri(String value) throws Failure {
        try { return URI.create(value); }
        catch (IllegalArgumentException ignored) { throw invalid(); }
    }

    private static String match(Pattern pattern, String source) {
        Matcher matcher = pattern.matcher(source);
        return matcher.find() ? matcher.group(1) : "";
    }

    private static JSONObject json(String body) throws Failure {
        // Android's JSONTokener is recursive and lenient; bound nesting before invoking it.
        int depth = 0;
        boolean quoted = false;
        boolean escaped = false;
        for (int i = 0; i < body.length(); i++) {
            char c = body.charAt(i);
            if (quoted) {
                if (escaped) escaped = false;
                else if (c == '\\') escaped = true;
                else if (c == '"') quoted = false;
            } else if (c == '"') {
                quoted = true;
            } else if (c == '[' || c == '{') {
                if (++depth > MAX_DEPTH) throw invalid();
            } else if (c == ']' || c == '}') {
                if (--depth < 0) throw invalid();
            } else if (c == '\'' || c == '/' || c == '#' || c == '\0') {
                throw invalid(); // Exclude alternate quote/comment syntax before parsing/counting structure.
            }
        }
        if (depth != 0 || quoted) throw invalid();
        try {
            JSONTokener parser = new JSONTokener(body);
            Object root = parser.nextValue();
            if (root instanceof JSONObject object && parser.nextClean() == 0) return object;
        } catch (JSONException ignored) { /* Do not retain parser text. */ }
        throw invalid();
    }

    private static JSONObject object(Object... entries) throws Failure {
        JSONObject result = new JSONObject();
        for (int i = 0; i < entries.length; i += 2) put(result, (String) entries[i], entries[i + 1]);
        return result;
    }

    private static void put(JSONObject target, String key, Object value) throws Failure {
        try { target.put(key, value); }
        catch (JSONException ignored) { throw invalid(); }
    }

    private static Object at(Object node, String... keys) {
        for (String key : keys) {
            if (!(node instanceof JSONObject object)) return null;
            node = object.opt(key);
        }
        return node;
    }

    private static JSONArray array(Object node) throws Failure {
        if (node instanceof JSONArray items) return items;
        throw invalid();
    }

    private static JSONObject optionalObject(Object parent, String key) throws Failure {
        Object value = at(parent, key);
        if (value == null) return null; // Missing is allowed; explicit JSON null is not.
        if (value instanceof JSONObject object) return object;
        throw invalid();
    }

    private static String text(Object value) {
        if (value instanceof String direct) return direct;
        if (at(value, "content") instanceof String content) return content;
        if (at(value, "simpleText") instanceof String simple) return simple;
        if (!(at(value, "runs") instanceof JSONArray runs)) return "";
        StringBuilder joined = new StringBuilder();
        for (int i = 0; i < runs.length(); i++) joined.append(string(at(runs.opt(i), "text")));
        return joined.toString();
    }

    private static Object find(Object value, String key) {
        if (value instanceof JSONObject object) {
            if (object.has(key)) return object.opt(key);
            for (var keys = object.keys(); keys.hasNext();) {
                Object found = find(object.opt(keys.next()), key);
                if (found != null) return found;
            }
        } else if (value instanceof JSONArray array) {
            for (int i = 0; i < array.length(); i++) {
                Object found = find(array.opt(i), key);
                if (found != null) return found;
            }
        }
        return null;
    }
}
