package com.everyonesoftware.yourtube;

import android.net.Uri;
import androidx.media3.common.MediaItem;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.dash.DashMediaSource;
import androidx.media3.exoplayer.dash.manifest.DashManifestParser;
import androidx.media3.exoplayer.source.MediaSource;
import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import okhttp3.Authenticator;
import okhttp3.Call;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.RequestBody;
import okhttp3.Response;
import org.json.JSONException;
import org.json.JSONObject;
import org.json.JSONArray;

/** Public discovery only. The account client, browser session and media URLs never reach Media3. */
@UnstableApi
final class PublicVideoSource {
    interface Resolver { MediaSource resolve(String videoId, Attempt attempt) throws Exception; }

    static final class Attempt {
        final StreamDiscovery discovery = new StreamDiscovery();
        final PlayerReadyTiming readyTiming;
        private final Set<Call> calls = new HashSet<>();
        private boolean cancelled;
        private List<VideoChapters.Chapter> chapters;
        private String description;
        private PublicCaptions.Catalog captions;
        private BiConsumer<JSONObject, Long> optionalPlayerMetadata;

        Attempt() { this(null); }
        Attempt(PlayerReadyTiming readyTiming) { this(readyTiming, null); }
        // Optional platform observers may parse the accepted player reply in memory, but must not start I/O.
        Attempt(PlayerReadyTiming readyTiming, BiConsumer<JSONObject, Long> optionalPlayerMetadata) {
            this.readyTiming = readyTiming;
            this.optionalPlayerMetadata = optionalPlayerMetadata;
        }

        synchronized boolean cancelled() { return cancelled; }

        /** Immutable chapter snapshot for this attempt's assembled source, if any. */
        synchronized List<VideoChapters.Chapter> chapters() {
            return chapters == null ? Collections.emptyList() : chapters;
        }

        synchronized String description() { return description; }
        synchronized PublicCaptions.Catalog captions() { return captions; }

        private synchronized void publishMetadata(List<VideoChapters.Chapter> result, String description,
                PublicCaptions.Catalog captions, JSONObject player, long expires) throws IOException {
            // Each attempt owns one source; a retired or reused attempt cannot replace its metadata.
            if (cancelled || chapters != null) throw unavailable();
            chapters = result;
            this.description = description;
            this.captions = captions;
            var observer = optionalPlayerMetadata;
            optionalPlayerMetadata = null;
            if (observer != null) observer.accept(player, expires);
        }

        synchronized void enter(Call call) throws IOException {
            if (cancelled) throw unavailable();
            calls.add(call);
        }

        synchronized void leave(Call call) { calls.remove(call); }

        synchronized void cancel() {
            if (readyTiming != null) readyTiming.freeze();
            cancelled = true;
            chapters = null;
            description = null;
            captions = null;
            optionalPlayerMetadata = null;
            for (Call call : calls) call.cancel();
            calls.clear();
        }
    }

    private static final String YOUTUBE = "https://www.youtube.com";
    private static final Uri MANIFEST_PATH = Uri.parse("https://tuber.invalid/public/manifest.mpd");
    private static final int JSON_LIMIT = 2 * 1024 * 1024;
    private static final int INDEX_LIMIT = 1024 * 1024;
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(8, TimeUnit.SECONDS).build();

    static MediaSource resolve(String id, Attempt attempt) throws IOException, JSONException {
        if (!HistoryResults.isVideoId(id)) throw unavailable();
        attempt.discovery.begin(StreamDiscovery.Step.STREAM_LIST);
        // Public bootstrap and VISIONOS profile from the repo-pinned YoutubeExplode VideoController.
        String bootstrap = fetch(new Request.Builder().url(YOUTUBE + "/sw.js_data")
                .header("Accept", "application/json")
                .header("User-Agent", "com.google.android.youtube/20.10.38 (Linux; U; ANDROID 11) gzip")
                .build(), attempt);
        if (bootstrap.startsWith(")]}'")) bootstrap = bootstrap.substring(4);
        String visitor = new JSONArray(bootstrap).getJSONArray(0).getJSONArray(2)
                .getJSONArray(0).getJSONArray(0).getString(13);
        if (visitor.isEmpty() || visitor.length() > 1024) throw unavailable();
        var client = new JSONObject().put("clientName", "VISIONOS").put("clientVersion", "1.02")
                .put("deviceMake", "Apple").put("deviceModel", "RealityDevice17,1")
                .put("osName", "visionOS").put("osVersion", "26.5.23O471").put("visitorData", visitor)
                .put("hl", "en").put("gl", "US").put("utcOffsetMinutes", 0);
        var request = new JSONObject().put("videoId", id).put("context", new JSONObject().put("client", client));
        var player = new JSONObject(fetch(new Request.Builder().url(YOUTUBE + "/youtubei/v1/player")
                .header("User-Agent", "Mozilla/5.0 (Macintosh; Intel Mac OS X 15_7_3) AppleWebKit/605.1.15 (KHTML, like Gecko) Version/26.0 Safari/605.1.15")
                .post(RequestBody.create(request.toString(), JSON)).build(), attempt));
        return assemble(id, player, attempt, HTTP);
    }

    static MediaSource assemble(String id, JSONObject player, Attempt attempt, OkHttpClient http)
            throws IOException, JSONException {
        attempt.discovery.begin(StreamDiscovery.Step.COMPATIBLE_TRACKS);
        Catalog catalog = catalog(id, player, attempt.discovery);
        attempt.discovery.begin(StreamDiscovery.Step.MEDIA_SOURCE);
        Map<Uri, DashIndexAlignment.VerifiedIndex> indexes;
        try {
            indexes = DashIndexAlignment.inspect(catalog, attempt, http);
        } catch (InterruptedException ignored) {
            Thread.currentThread().interrupt();
            throw unavailable();
        }
        var manifest = new DashManifestParser().parse(MANIFEST_PATH,
                new ByteArrayInputStream(catalog.manifest(indexes).getBytes(StandardCharsets.UTF_8)));
        var source = new DashMediaSource.Factory(() -> new PublicMediaDataSource(http, attempt, catalog, indexes, null))
                .createMediaSource(manifest, MediaItem.fromUri(MANIFEST_PATH));
        // The same bounded player reply supplied both the streams and the optional creator description.
        var details = player.getJSONObject("videoDetails");
        Object description = details.opt("shortDescription");
        String text = id.equals(details.opt("videoId")) && description instanceof String supplied && !supplied.isBlank()
                ? supplied : null;
        String display = text != null && text.length() <= 16_384 ? text : null;
        long expires = catalog.tracks().values().stream().mapToLong(Track::expires).min().orElse(0);
        attempt.publishMetadata(VideoChapters.parse(text, catalog.duration()), display,
                PublicCaptions.discover(player, id, http, expires), player, expires);
        attempt.discovery.finish();
        return source;
    }

    static Catalog catalog(String id, JSONObject player) throws IOException, JSONException {
        return catalog(id, player, null);
    }

    private static Catalog catalog(String id, JSONObject player, StreamDiscovery discovery) throws IOException, JSONException {
        var details = player.getJSONObject("videoDetails");
        if (!HistoryResults.isVideoId(id) || !id.equals(details.getString("videoId")) || details.optBoolean("isLiveContent")
                || !"OK".equals(player.getJSONObject("playabilityStatus").getString("status"))) throw unavailable();
        long duration = details.getLong("lengthSeconds");
        if (duration <= 0 || duration > 7 * 24 * 3600) throw unavailable();
        var formats = player.getJSONObject("streamingData").getJSONArray("adaptiveFormats");
        if (formats.length() > 128) throw unavailable();
        var videos = new ArrayList<Track>();
        Track audio = null;
        int videoCount = 0, audioCount = 0;
        for (int index = 0; index < formats.length(); index++) {
            var format = formats.optJSONObject(index);
            if (format == null || format.has("drmFamilies") || format.has("licenseInfos") || format.has("signatureCipher")) continue;
            String mime = format.optString("mimeType");
            boolean isVideo = mime.matches("video/mp4; codecs=\"avc1\\.[0-9a-fA-F]{6}\"");
            boolean isAudio = mime.equals("audio/mp4; codecs=\"mp4a.40.2\"");
            if (!isVideo && !isAudio) continue;
            JSONObject audioTrack = format.optJSONObject("audioTrack");
            if (isAudio && audioTrack != null && !audioTrack.optBoolean("audioIsDefault")) continue;
            Track track;
            try { track = track(format, mime, isVideo, index); }
            catch (IOException | JSONException ignored) { continue; }
            if (isVideo) videoCount++; else audioCount++;
            if (isVideo) videos.add(track);
            else if (audio == null || track.bitrate() > audio.bitrate()) audio = track;
        }
        if (discovery != null) discovery.counts(formats.length(), videoCount, audioCount);
        if (audio == null) throw unavailable();
        videos.sort(Comparator.comparingInt(Track::height).thenComparingLong(Track::bitrate).reversed());
        var urls = new HashSet<HttpUrl>();
        urls.add(audio.url());
        var tracks = new LinkedHashMap<Uri, Track>();
        for (Track video : videos) {
            if (urls.add(video.url())) tracks.put(resourceUri(video), video);
        }
        if (tracks.isEmpty()) throw unavailable();
        tracks.put(resourceUri(audio), audio);
        return new Catalog(duration, tracks);
    }

    private static Track track(JSONObject format, String mime, boolean video, int ordinal) throws IOException, JSONException {
        HttpUrl url = HttpUrl.parse(format.getString("url"));
        if (url == null || !url.isHttps() || url.port() != 443 || !url.username().isEmpty()
                || !url.password().isEmpty() || url.encodedFragment() != null
                || !url.host().endsWith(".googlevideo.com") || !url.encodedPath().equals("/videoplayback")
                || url.queryParameterNames().contains("range") || url.queryParameterValues("expire").size() != 1)
            throw unavailable();
        long expiry;
        try { expiry = Long.parseLong(url.queryParameter("expire")); }
        catch (NumberFormatException ignored) { throw unavailable(); }
        long size = format.getLong("contentLength");
        long bitrate = format.getLong("bitrate");
        int width = video ? format.getInt("width") : 0, height = video ? format.getInt("height") : 0;
        var init = format.getJSONObject("initRange");
        var index = format.getJSONObject("indexRange");
        long initEnd = init.getLong("end"), start = index.getLong("start"), end = index.getLong("end");
        if (expiry <= System.currentTimeMillis() / 1000 + 60 || expiry > 253402300799L
                || bitrate <= 0 || bitrate > 50_000_000 || video && (width <= 0 || width > 1920 || height <= 0 || height > 1080)
                || init.getLong("start") != 0 || initEnd < 7 || start <= initEnd || end < start
                || end >= size || end >= INDEX_LIMIT) throw unavailable();
        return new Track(url, expiry - 60, size, bitrate, width, height, ordinal,
                mime.substring(mime.indexOf('"') + 1, mime.length() - 1), initEnd, start, end);
    }

    private static String fetch(Request request, Attempt attempt) throws IOException {
        Call call = HTTP.newCall(request);
        attempt.enter(call);
        try (Response response = call.execute()) {
            var body = response.body();
            if (!response.isSuccessful() || body == null || body.contentLength() > JSON_LIMIT) throw unavailable();
            var stream = body.source();
            if (stream.request(JSON_LIMIT + 1L)) throw unavailable();
            return stream.readUtf8();
        } catch (IOException ignored) {
            throw unavailable();
        } finally {
            attempt.leave(call);
        }
    }

    record Track(HttpUrl url, long expires, long size, long bitrate, int width, int height, int ordinal, String codec,
            long initEnd, long indexStart, long indexEnd) {
        @Override public String toString() { return "Public track [redacted]"; }
    }

    private static String representationId(Track track) {
        return track.height() == 0 ? "audio" : "video-" + track.height() + "-" + track.ordinal();
    }

    private static Uri resourceUri(Track track) {
        return MANIFEST_PATH.buildUpon().path("/public/" + representationId(track) + ".mp4").build();
    }

    record Catalog(long duration, Map<Uri, Track> tracks) {
        Catalog {
            tracks = Collections.unmodifiableMap(new LinkedHashMap<>(tracks));
        }

        String manifest() {
            return manifest(Collections.emptyMap());
        }

        String manifest(Map<Uri, DashIndexAlignment.VerifiedIndex> indexes) {
            var groups = new LinkedHashMap<Object, StringBuilder>();
            var audio = new StringBuilder();
            for (var entry : tracks.entrySet()) {
                Track track = entry.getValue();
                Uri resource = entry.getKey();
                var index = indexes.get(resource);
                // Unverified or mismatched streams remain selectable, without ever switching into them mid-segment.
                var group = track.height() == 0 ? audio
                        : groups.computeIfAbsent(index == null ? resource : index.timeline, ignored -> new StringBuilder());
                group.append(representation(track, resource));
            }
            var video = new StringBuilder();
            for (var group : groups.values()) video.append("<AdaptationSet mimeType=\"video/mp4\">")
                    .append(group).append("</AdaptationSet>");
            return "<MPD xmlns=\"urn:mpeg:dash:schema:mpd:2011\" type=\"static\" mediaPresentationDuration=\"PT"
                    + duration + "S\" minBufferTime=\"PT1.5S\"><Period start=\"PT0S\">" + video
                    + "<AdaptationSet mimeType=\"audio/mp4\">" + audio + "</AdaptationSet></Period></MPD>";
        }

        private static String representation(Track track, Uri resource) {
            String dimensions = track.height() == 0 ? "" : String.format(Locale.ROOT,
                    " width=\"%d\" height=\"%d\"", track.width(), track.height());
            return String.format(Locale.ROOT,
                    "<Representation id=\"%s\" bandwidth=\"%d\" codecs=\"%s\"%s><BaseURL>%s</BaseURL>"
                    + "<SegmentBase indexRange=\"%d-%d\"><Initialization range=\"0-%d\"/></SegmentBase>"
                    + "</Representation>", representationId(track), track.bitrate(), track.codec(), dimensions,
                    resource, track.indexStart(), track.indexEnd(), track.initEnd());
        }
    }

    static IOException unavailable() { return new IOException("Public media unavailable"); }
    private PublicVideoSource() {}
}
