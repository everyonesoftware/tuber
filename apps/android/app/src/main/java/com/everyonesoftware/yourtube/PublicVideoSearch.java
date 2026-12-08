package com.everyonesoftware.yourtube;

import android.os.Handler;
import android.os.Looper;
import android.util.JsonReader;
import android.util.JsonToken;
import java.io.IOException;
import java.io.StringReader;
import java.net.Proxy;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.function.BiConsumer;
import java.util.regex.Pattern;
import okhttp3.Authenticator;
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

/** Public, first-page video search. Never shares transport or state with device authorization. */
final class PublicVideoSearch {
    static final int MAX_QUERY = 256;
    private static final int MAX_RESULTS = 50;
    private static final long MAX_BYTES = 4 * 1024 * 1024;
    private static final String SEARCH_URL = "https://www.youtube.com/youtubei/v1/search";
    private static final MediaType JSON = MediaType.get("application/json; charset=utf-8");
    private static final Pattern LINK = Pattern.compile(
            "(?i)(?:[a-z][a-z0-9+.-]*+:[\\s]*+[/\\\\]|//|(?:https?|file|data|intent|mailto|tel|sms|magnet|blob|youtube|vnd\\.youtube)\\s*:|www\\.|(?:[a-z0-9-]++\\.)*youtube\\.com(?:[/?#:]|$)|youtu\\.be(?:[/?#:]|$)|[^\\s/?#]+\\.[^\\s./?#]++[/?#])");
    private static final Pattern DURATION = Pattern.compile("(?:[0-9]{1,3}:)?[0-9]{1,2}:[0-5][0-9]");
    private static final OkHttpClient HTTP = new OkHttpClient.Builder().proxy(Proxy.NO_PROXY)
            .cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
            .followRedirects(false).followSslRedirects(false).retryOnConnectionFailure(false)
            .callTimeout(10, TimeUnit.SECONDS).build();
    static Call.Factory httpForTest;

    private final Call.Factory http = httpForTest == null ? HTTP : httpForTest;
    private final Handler main = new Handler(Looper.getMainLooper());

    record Result(YouTubeAuth.Video video, String duration) { }

    static String normalize(String query) {
        int start = 0, end = query.length();
        while (start < end && edgeSpace(query.charAt(start))) start++;
        while (end > start && edgeSpace(query.charAt(end - 1))) end--;
        return query.substring(start, end);
    }

    private static boolean edgeSpace(char c) {
        return Character.isWhitespace(c) || Character.isSpaceChar(c) || c == '\ufeff' || c == '\u200b';
    }

    static boolean accepts(String query) {
        return !query.isEmpty() && query.length() <= MAX_QUERY && query.equals(normalize(query)) && !LINK.matcher(query).lookingAt();
    }

    Call search(String query, BiConsumer<Call, List<Result>> complete) {
        if (!accepts(query)) throw new IllegalArgumentException("Invalid search query");
        // Keep this separate from the authenticated TV request envelope. The WEB video
        // filter and first-page shape are also used by Tuber's Windows public search.
        String payload = "{\"context\":{\"client\":{\"clientName\":\"WEB\",\"clientVersion\":\"2.20210408.08.00\","
                + "\"hl\":\"en\",\"gl\":\"US\",\"utcOffsetMinutes\":0}},\"params\":\"EgIQAQ%3D%3D\",\"query\":"
                + JSONObject.quote(query) + "}";
        var call = http.newCall(new Request.Builder().url(SEARCH_URL).post(RequestBody.create(payload, JSON)).build());
        call.enqueue(new Callback() {
            @Override public void onFailure(Call request, IOException failure) { deliver(null); }
            @Override public void onResponse(Call request, Response response) {
                List<Result> result = null;
                try (response) {
                    var body = response.body();
                    if (!request.isCanceled() && response.isSuccessful() && body != null
                            && body.contentLength() <= MAX_BYTES && !body.source().request(MAX_BYTES + 1)) {
                        result = parse(body.source().readUtf8());
                    }
                } catch (IOException | JSONException | NumberFormatException ignored) {
                    // Never surface provider bodies or exceptions.
                }
                deliver(result);
            }
            private void deliver(List<Result> result) {
                // OkHttp also cancels the Call on deadline expiry. The UI checks
                // ownership, not the transport's cancellation flag, on delivery.
                main.post(() -> complete.accept(call, result));
            }
        });
        return call;
    }

    private static List<Result> parse(String source) throws IOException, JSONException {
        validateStrings(source);
        JSONObject page;
        try (var json = new JsonReader(new StringReader(source))) {
            if (!(readValue(json, 0) instanceof JSONObject object) || object.has("error") || json.peek() != JsonToken.END_DOCUMENT) {
                throw new JSONException("Invalid search response");
            }
            page = object;
        }
        var sections = page.getJSONObject("contents").getJSONObject("twoColumnSearchResultsRenderer")
                .getJSONObject("primaryContents").getJSONObject("sectionListRenderer").getJSONArray("contents");
        var videos = new ArrayList<Result>();
        var seen = new HashSet<String>();
        boolean invalidVideo = false;
        for (int i = 0; i < sections.length() && videos.size() < MAX_RESULTS; i++) {
            JSONObject section = sections.getJSONObject(i);
            if (!section.has("itemSectionRenderer")) continue;
            var items = section.getJSONObject("itemSectionRenderer").getJSONArray("contents");
            invalidVideo |= addVideos(items, seen, videos);
        }
        if (videos.isEmpty() && invalidVideo) throw new JSONException("Invalid search videos");
        return List.copyOf(videos);
    }

    // Android JsonReader accepts some invalid escapes and literal controls even in strict mode.
    private static void validateStrings(String source) throws JSONException {
        boolean inString = false;
        for (int i = 0; i < source.length(); i++) {
            char c = source.charAt(i);
            if (c == '"') { inString = !inString; continue; }
            if (!inString) continue;
            if (c < 0x20) throw new JSONException("Invalid search string");
            if (c != '\\') continue;
            if (++i >= source.length()) throw new JSONException("Incomplete search escape");
            char escape = source.charAt(i);
            if (escape == 'u') {
                for (int n = 0; n < 4; n++) {
                    if (++i >= source.length() || "0123456789abcdefABCDEF".indexOf(source.charAt(i)) < 0) {
                        throw new JSONException("Invalid search Unicode escape");
                    }
                }
            } else if ("\"\\/bfnrt".indexOf(escape) < 0) throw new JSONException("Invalid search escape");
        }
        if (inString) throw new JSONException("Incomplete search string");
    }

    private static Object readValue(JsonReader json, int depth) throws IOException, JSONException {
        if (depth > 64) throw new JSONException("Search response depth");
        return switch (json.peek()) {
            case BEGIN_OBJECT -> {
                var object = new JSONObject();
                json.beginObject();
                while (json.hasNext()) {
                    String key = json.nextName();
                    if (object.has(key)) throw new JSONException("Duplicate search field");
                    object.put(key, readValue(json, depth + 1));
                }
                json.endObject();
                yield object;
            }
            case BEGIN_ARRAY -> {
                var array = new JSONArray();
                json.beginArray();
                while (json.hasNext()) array.put(readValue(json, depth + 1));
                json.endArray();
                yield array;
            }
            case STRING -> json.nextString();
            case NUMBER -> { json.nextString(); yield JSONObject.NULL; }
            case BOOLEAN -> json.nextBoolean();
            case NULL -> { json.nextNull(); yield JSONObject.NULL; }
            default -> throw new JSONException("Invalid search JSON");
        };
    }

    private static boolean addVideos(JSONArray items, HashSet<String> seen, List<Result> videos) throws JSONException {
        boolean invalidVideo = false;
        for (int j = 0; j < items.length() && videos.size() < MAX_RESULTS; j++) {
            JSONObject item = items.getJSONObject(j);
            if (!item.has("videoRenderer")) continue;
            JSONObject video = item.getJSONObject("videoRenderer");
            String id = string(video.opt("videoId"));
            String title = text(video.optJSONObject("title"), 512);
            if (!HistoryResults.isVideoId(id) || title.isEmpty()) {
                invalidVideo = true;
                continue;
            }
            if (!seen.add(id)) continue;
            String channel = text(video.optJSONObject("longBylineText"), 256);
            if (channel.isEmpty()) channel = text(video.optJSONObject("ownerText"), 256);
            String age = text(video.optJSONObject("publishedTimeText"), 64);
            String duration = text(video.optJSONObject("lengthText"), 16);
            videos.add(new Result(new YouTubeAuth.Video(id, title, channel, null, age.isEmpty() ? null : age, null),
                    DURATION.matcher(duration).matches() ? duration : ""));
        }
        return invalidVideo;
    }

    private static String text(JSONObject node, int limit) {
        if (node == null) return "";
        String value = string(node.opt("simpleText"));
        JSONArray runs = node.optJSONArray("runs");
        if (value.isEmpty() && runs != null) {
            var joined = new StringBuilder();
            for (int i = 0; i < runs.length() && joined.length() < limit; i++) {
                JSONObject run = runs.optJSONObject(i);
                if (run == null) continue;
                String part = string(run.opt("text"));
                joined.append(part, 0, Math.min(part.length(), limit - joined.length()));
            }
            value = joined.toString();
        }
        int end = Math.min(limit, value.length());
        if (end > 0 && Character.isHighSurrogate(value.charAt(end - 1))) end--;
        return value.substring(0, end).trim();
    }

    private static String string(Object value) { return value instanceof String text ? text : ""; }
}
