package com.everyonesoftware.yourtube;

import android.util.Xml;
import java.io.IOException;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.PriorityQueue;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import okhttp3.Authenticator;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserException;

/** Optional public timed text, owned by one resolved video. No caption body is read during discovery. */
final class PublicCaptions {
    private static final int MAX_BYTES = 4 * 1024 * 1024;
    private static final int MAX_CUES = 50_000;
    private static final int MAX_CUE_CHARS = 4096;
    private static final long MAX_MS = TimeUnit.DAYS.toMillis(7);
    private static final String TIMED_TEXT = "/api/timedtext";

    static final class Track {
        final String name;
        final boolean automatic;
        private final HttpUrl target;
        private final long expirySeconds;

        private Track(String name, boolean automatic, HttpUrl target, long expirySeconds) {
            this.name = name;
            this.automatic = automatic;
            this.target = target;
            this.expirySeconds = expirySeconds;
        }

        @Override public String toString() { return "Caption track [redacted]"; }
    }

    static final class Catalog {
        final List<Track> tracks;
        private final OkHttpClient http;
        private final long expires;

        private Catalog(List<Track> tracks, OkHttpClient http, long expires) {
            this.tracks = Collections.unmodifiableList(tracks);
            this.http = http.newBuilder().cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE)
                    .proxyAuthenticator(Authenticator.NONE).followRedirects(false).followSslRedirects(false)
                    .retryOnConnectionFailure(false).cache(null).callTimeout(5, TimeUnit.SECONDS).build();
            this.expires = expires;
        }

        boolean available(Track track) {
            return track != null && tracks.contains(track)
                    && System.currentTimeMillis() / 1000 < Math.min(expires, track.expirySeconds);
        }

        Call request(Track track) {
            if (!available(track)) return null;
            return http.newCall(new Request.Builder().url(track.target).header("Accept-Encoding", "identity")
                    .header("User-Agent", "Mozilla/5.0").get().build());
        }
    }

    static Catalog discover(JSONObject player, String id, OkHttpClient http, long expires) {
        var details = player.optJSONObject("videoDetails");
        if (!HistoryResults.isVideoId(id) || details == null || !id.equals(details.opt("videoId"))) return null;
        var captions = player.optJSONObject("captions");
        var renderer = captions == null ? null : captions.optJSONObject("playerCaptionsTracklistRenderer");
        var entries = renderer == null ? null : renderer.optJSONArray("captionTracks");
        if (entries == null || entries.length() == 0 || entries.length() > 128) return null;
        var tracks = new ArrayList<Track>();
        var seen = new HashSet<HttpUrl>();
        for (int i = 0; i < entries.length(); i++) {
            var entry = entries.optJSONObject(i);
            if (entry == null || !(entry.opt("languageCode") instanceof String language)
                    || !language.matches("[a-zA-Z0-9-]{1,35}") || !(entry.opt("baseUrl") instanceof String raw)) continue;
            var track = track(raw, id, name(entry.optJSONObject("name"), language), "asr".equals(entry.opt("kind")));
            if (track != null && seen.add(track.target)) tracks.add(track);
        }
        return tracks.isEmpty() ? null : new Catalog(tracks, http, expires);
    }

    private static String name(JSONObject label, String fallback) {
        if (label == null) return fallback;
        String text = "";
        if (label.opt("simpleText") instanceof String simple && simple.length() <= 256) text = simple.trim();
        else {
            var runs = label.optJSONArray("runs");
            if (runs != null && runs.length() <= 32) {
                var joined = new StringBuilder();
                for (int i = 0; i < runs.length(); i++) {
                    var run = runs.optJSONObject(i);
                    if (run == null || !(run.opt("text") instanceof String part) || part.length() > 256 - joined.length())
                        return fallback;
                    joined.append(part);
                }
                text = joined.toString().trim();
            }
        }
        return text.isBlank() ? fallback : text;
    }

    private static Track track(String raw, String id, String name, boolean automatic) {
        int query = raw.indexOf('?');
        if (raw.length() > 8192 || query < 0 || raw.indexOf('#') >= 0) return null;
        for (int i = 0; i < raw.length(); i++) {
            char c = raw.charAt(i);
            if (Character.isWhitespace(c) || Character.isSpaceChar(c) || Character.isISOControl(c)) return null;
        }
        // Check the literal path/origin before HttpUrl normalizes dot segments or empty userinfo.
        String origin = raw.substring(0, query);
        if (!origin.equals("https://www.youtube.com" + TIMED_TEXT) && !origin.equals("https://youtube.com" + TIMED_TEXT)
                && !origin.equals("https://www.youtube.com:443" + TIMED_TEXT) && !origin.equals("https://youtube.com:443" + TIMED_TEXT)) return null;
        var url = HttpUrl.parse(raw);
        if (url == null || url.encodedQuery() == null) return null;
        String[] fields = url.encodedQuery().split("&", -1);
        var kept = new ArrayList<String>();
        var names = new HashSet<String>();
        boolean matched = false;
        long expires = Long.MAX_VALUE;
        for (int i = 0; i < fields.length; i++) {
            String field = fields[i];
            String key = url.queryParameterName(i);
            if (field.indexOf('=') <= 0 || field.indexOf(';') >= 0 || !key.matches("[a-zA-Z0-9_-]+")) return null;
            String lower = key.toLowerCase(Locale.ROOT);
            if (!names.add(lower)) return null;
            String value = url.queryParameterValue(i);
            if (lower.equals("v")) {
                if (!key.equals("v") || !id.equals(value)) return null;
                matched = true;
            } else if (lower.equals("expire")) {
                if (value == null || !value.matches("[0-9]+")) return null;
                try { expires = Long.parseLong(value); }
                catch (NumberFormatException ignored) { return null; }
                if (expires <= 0 || expires > 253402300799L) return null;
            }
            if (!lower.equals("fmt") && !lower.equals("format")) kept.add(field);
        }
        if (!matched) return null;
        // Windows uses this same XML format through the pinned caption controller.
        var target = url.newBuilder().encodedQuery(String.join("&", kept) + "&format=3&fmt=3").build();
        return new Track(name, automatic, target, expires);
    }

    static void load(Call call, Consumer<Timeline> complete) {
        call.enqueue(new Callback() {
            @Override public void onFailure(Call failed, IOException ignored) { complete.accept(null); }

            @Override public void onResponse(Call active, Response response) {
                Timeline result = null;
                try (response) {
                    var body = response.body();
                    if (response.code() == 200 && response.header("Content-Encoding") == null && body != null
                            && body.contentLength() != 0 && body.contentLength() <= MAX_BYTES
                            && !body.source().request(MAX_BYTES + 1L) && !active.isCanceled()) {
                        result = parse(body.byteStream(), active);
                    }
                } catch (IOException | XmlPullParserException ignored) { /* Caption failure is optional. */ }
                complete.accept(active.isCanceled() ? null : result);
            }
        });
    }

    private static Timeline parse(InputStream input, Call call) throws IOException, XmlPullParserException {
        var xml = Xml.newPullParser();
        xml.setFeature(XmlPullParser.FEATURE_PROCESS_DOCDECL, false);
        xml.setInput(input, null);
        var cues = new ArrayList<Cue>();
        boolean root = false, body = false, foundBody = false;
        StringBuilder text = null;
        long start = 0, end = 0;
        int visited = 0;
        for (int token = xml.nextToken(); token != XmlPullParser.END_DOCUMENT; token = xml.nextToken()) {
            int depth = xml.getDepth();
            if (call.isCanceled() || depth > 33 || token == XmlPullParser.DOCDECL) return null;
            switch (token) {
                case XmlPullParser.START_TAG -> {
                    boolean plain = xml.getNamespace().isEmpty();
                    if (depth == 1) {
                        if (root || !plain || !xml.getName().equals("timedtext")) return null;
                        root = true;
                    } else if (depth == 2 && plain && xml.getName().equals("body")) {
                        if (foundBody) return null;
                        body = foundBody = true;
                    } else if (body && depth == 3 && plain && xml.getName().equals("p")) {
                        if (++visited > MAX_CUES) return null;
                        start = ticks(xml.getAttributeValue("", "t"));
                        long duration = ticks(xml.getAttributeValue("", "d"));
                        end = start + duration;
                        if (start >= 0 && duration > 0 && end <= MAX_MS * 10_000) text = new StringBuilder();
                    } else if (text != null && plain && xml.getName().equals("br")) {
                        if (text.length() == MAX_CUE_CHARS) return null;
                        text.append('\n');
                    }
                }
                case XmlPullParser.END_TAG -> {
                    if (depth == 2) body = false;
                    if (depth == 3 && text != null) {
                        String value = text.toString().trim();
                        if (!value.isEmpty()) cues.add(new Cue(start, end, cues.size(), value));
                        text = null;
                    }
                }
                case XmlPullParser.TEXT, XmlPullParser.CDSECT, XmlPullParser.IGNORABLE_WHITESPACE, XmlPullParser.ENTITY_REF -> {
                    String value = xml.getText();
                    if (token == XmlPullParser.ENTITY_REF && value == null) return null;
                    if (text != null && value != null) {
                        if (value.length() > MAX_CUE_CHARS - text.length()) return null;
                        text.append(value);
                    }
                }
                default -> { }
            }
        }
        return cues.isEmpty() ? null : new Timeline(cues);
    }

    private static long ticks(String value) {
        if (value == null || value.length() > 40 || !value.matches("(?:[0-9]+(?:\\.[0-9]*)?|\\.[0-9]+)")) return -1;
        double ms = Double.parseDouble(value);
        return ms <= MAX_MS ? (long) Math.rint(ms * 10_000) : -1;
    }

    private record Cue(long start, long end, int order, String text) {}

    static final class Timeline {
        private final long[] boundaries;
        private final String[] texts;

        private Timeline(List<Cue> cues) {
            cues.sort(Comparator.comparingLong(Cue::start));
            boundaries = cues.stream().flatMapToLong(cue -> java.util.stream.LongStream.of(cue.start, cue.end))
                    .distinct().sorted().toArray();
            texts = new String[boundaries.length];
            var active = new PriorityQueue<>(Comparator.comparingLong(Cue::start).thenComparingInt(Cue::order).reversed());
            int next = 0;
            for (int i = 0; i < boundaries.length; i++) {
                long position = boundaries[i];
                while (next < cues.size() && cues.get(next).start == position) active.add(cues.get(next++));
                while (!active.isEmpty() && active.peek().end <= position) active.remove();
                if (!active.isEmpty()) texts[i] = active.peek().text;
            }
        }

        String textAt(long positionMs) {
            if (positionMs < 0 || positionMs > MAX_MS) return null;
            int index = Arrays.binarySearch(boundaries, positionMs * 10_000);
            if (index < 0) index = ~index - 1;
            return index < 0 ? null : texts[index];
        }
    }

    private PublicCaptions() {}
}
