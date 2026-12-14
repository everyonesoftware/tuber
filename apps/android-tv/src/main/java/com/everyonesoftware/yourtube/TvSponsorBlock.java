package com.everyonesoftware.yourtube;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.net.Proxy;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;
import okhttp3.Authenticator;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.CookieJar;
import okhttp3.HttpUrl;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONArray;
import org.json.JSONException;

/** TV port of the phone's bounded, read-only SponsorBlock client. */
final class TvSponsorBlock {
    static final URI HOME = URI.create("https://sponsor.ajay.app/");
    private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final long MAX_BYTES = 256 * 1024;
    private static final int MAX_SEGMENTS = 128;
    private static final double MAX_SECONDS = 24 * 60 * 60;
    private static final long DURATION_TOLERANCE_MS = 2000;
    private static final OkHttpClient HTTP = new OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(4, TimeUnit.SECONDS).build();
    static volatile Call.Factory httpForTest;

    enum Category {
        SPONSOR("sponsor"), INTRO("intro"), OUTRO("outro"), SELFPROMO("selfpromo"),
        INTERACTION("interaction"), PREVIEW("preview"), FILLER("filler"), MUSIC_OFFTOPIC("music_offtopic");

        final String key;
        Category(String key) { this.key = key; }
        static Category fromKey(Object key) {
            for (Category value : values()) if (value.key.equals(key)) return value;
            return null;
        }
    }

    record Segment(Category category, long startMs, long endMs, long videoDurationMs) {
        boolean matchesDuration(long durationMs) {
            return durationMs > 0 && endMs <= durationMs
                    && (videoDurationMs == 0 || Math.abs(videoDurationMs - durationMs) <= DURATION_TOLERANCE_MS);
        }
        boolean contains(long position) { return startMs <= position && position < endMs; }
    }

    static OkHttpClient http() { return HTTP; }

    static Request request(String videoId, Set<Category> enabled) {
        if (enabled.isEmpty() || videoId == null || !VIDEO_ID.matcher(videoId).matches()) return null;
        byte[] hash;
        try { hash = MessageDigest.getInstance("SHA-256").digest(videoId.getBytes(StandardCharsets.US_ASCII)); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
        String hex = "0123456789abcdef";
        String prefix = new String(new char[] { hex.charAt((hash[0] & 0xff) >> 4), hex.charAt(hash[0] & 15),
                hex.charAt((hash[1] & 0xff) >> 4), hex.charAt(hash[1] & 15) });
        var categories = new JSONArray();
        for (Category category : Category.values()) if (enabled.contains(category)) categories.put(category.key);
        var url = HttpUrl.get(HOME).newBuilder().addPathSegment("api").addPathSegment("skipSegments")
                .addPathSegment(prefix).addQueryParameter("categories", categories.toString())
                .addQueryParameter("actionTypes", "[\"skip\"]").build();
        return new Request.Builder().url(url).get().build();
    }

    // Completion runs off-main. The owning player checks Call and source identity on delivery.
    static Call lookup(String videoId, Set<Category> enabled, BiConsumer<Call, List<Segment>> complete) {
        Request request = request(videoId, enabled);
        if (request == null) return null;
        Call.Factory transport = httpForTest;
        Call call = (transport == null ? http() : transport).newCall(request);
        call.enqueue(new Callback() {
            @Override public void onFailure(Call call, IOException failure) { complete.accept(call, Collections.emptyList()); }
            @Override public void onResponse(Call call, Response response) {
                List<Segment> segments = Collections.emptyList();
                try (response) {
                    var body = response.body();
                    if (!call.isCanceled() && response.code() == 200 && body != null
                            && body.contentLength() <= MAX_BYTES && !body.source().request(MAX_BYTES + 1)) {
                        segments = parse(body.source().readUtf8(), videoId, enabled);
                    }
                } catch (IOException | JSONException | IllegalArgumentException ignored) {
                    // This is optional; do not surface provider response details.
                }
                complete.accept(call, segments);
            }
        });
        return call;
    }

    static List<Segment> parse(String source, String videoId, Set<Category> enabled) throws JSONException {
        validateStrings(source);
        Object root;
        try (var json = new JsonReader(new StringReader(source))) {
            root = readValue(json, 0);
            if (json.peek() != JsonToken.END_DOCUMENT) throw invalidJson();
        } catch (IOException | NumberFormatException malformed) { throw invalidJson(); }
        if (!(root instanceof List<?> bucket)) return Collections.emptyList();
        List<?> rows = null;
        for (Object entry : bucket) {
            if (!(entry instanceof Map<?, ?> video) || !videoId.equals(video.get("videoID"))) continue;
            if (rows != null || !(video.get("segments") instanceof List<?> matches)) return Collections.emptyList();
            rows = matches;
        }
        if (rows == null) return Collections.emptyList();
        var result = new ArrayList<Segment>();
        int enabledRows = 0;
        for (Object entry : rows) {
            if (!(entry instanceof Map<?, ?> row)) continue;
            Category category = Category.fromKey(row.get("category"));
            if (category == null || !enabled.contains(category)) continue;
            if (++enabledRows > MAX_SEGMENTS) return Collections.emptyList();
            if (!"skip".equals(row.get("actionType"))
                    || !(row.get("segment") instanceof List<?> times) || times.size() != 2) continue;
            long start = millis(times.get(0)), end = millis(times.get(1));
            long duration = row.containsKey("videoDuration") ? millis(row.get("videoDuration")) : 0;
            if (start < 0 || end <= start || duration < 0) continue;
            var segment = new Segment(category, start, end, duration);
            if (!result.contains(segment)) result.add(segment);
        }
        result.sort(Comparator.comparingLong(Segment::startMs).thenComparingLong(Segment::endMs));
        return Collections.unmodifiableList(result);
    }

    private static long millis(Object value) {
        if (!(value instanceof Number number)) return -1;
        double seconds = number.doubleValue();
        return Double.isFinite(seconds) && seconds >= 0 && seconds <= MAX_SECONDS ? Math.round(seconds * 1000) : -1;
    }

    // Like PublicVideoSearch, reject invalid escapes and raw controls even in JsonReader's strict mode.
    private static void validateStrings(String source) throws JSONException {
        if (source.length() > MAX_BYTES) throw new JSONException("SponsorBlock response too large");
        boolean quoted = false;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '"') { quoted = !quoted; continue; }
            if (!quoted) {
                if (c < 0x20 && c != '\t' && c != '\n' && c != '\r') throw invalidJson();
                continue;
            }
            if (c < 0x20) throw invalidJson();
            if (c != '\\') continue;
            if (++i >= source.length()) throw invalidJson();
            char escape = source.charAt(i);
            if (escape == 'u') {
                for (int n = 0; n < 4; n++) {
                    if (++i >= source.length() || "0123456789abcdefABCDEF".indexOf(source.charAt(i)) < 0) throw invalidJson();
                }
            } else if ("\"\\/bfnrt".indexOf(escape) < 0) throw invalidJson();
        }
        if (quoted) throw invalidJson();
    }

    private static Object readValue(JsonReader json, int depth) throws IOException, JSONException {
        return switch (json.peek()) {
            case BEGIN_OBJECT -> {
                if (depth >= 12) throw invalidJson();
                var object = new HashMap<String, Object>();
                json.beginObject();
                while (json.hasNext()) {
                    String name = json.nextName();
                    if (object.containsKey(name)) throw invalidJson();
                    object.put(name, readValue(json, depth + 1));
                }
                json.endObject();
                yield object;
            }
            case BEGIN_ARRAY -> {
                if (depth >= 12) throw invalidJson();
                var array = new ArrayList<>();
                json.beginArray();
                while (json.hasNext()) array.add(readValue(json, depth + 1));
                json.endArray();
                yield array;
            }
            case STRING -> json.nextString();
            case NUMBER -> Double.valueOf(json.nextString());
            case BOOLEAN -> json.nextBoolean();
            case NULL -> { json.nextNull(); yield null; }
            default -> throw invalidJson();
        };
    }

    private static JSONException invalidJson() { return new JSONException("Invalid SponsorBlock response"); }
}
