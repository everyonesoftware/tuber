package com.everyonesoftware.tuber.tv;

import android.util.JsonReader;
import android.util.JsonToken;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.StringReader;
import java.nio.ByteBuffer;
import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.security.NoSuchAlgorithmException;
import java.util.HashSet;
import java.util.concurrent.TimeUnit;
import java.util.regex.Pattern;
import net.everyonesoftware.android.updates.GitHubApkOffer;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Selects the TV lane. Android Common 0.1.15's index discovery selects the phone lane only. */
final class TvUpdateFeed {
    static final String OWNER = "everyonesoftware";
    static final String REPO = "tuber";
    static final String APK_PREFIX = "Tuber-android-tv";
    private static final String RELEASES = "https://github.com/" + OWNER + "/" + REPO + "/releases/";
    private static final String ASSETS = RELEASES + "download/";
    private static final String API = "https://api.github.com/repos/" + OWNER + "/" + REPO;
    private static final String INDEX = "release-index.json";
    private static final String LATEST = RELEASES + "latest/download/" + INDEX;
    private static final String VERSION = "0\\.1\\.[1-9][0-9]{0,8}";
    private static final Pattern INDEX_URL = Pattern.compile(Pattern.quote(ASSETS) + "(v" + VERSION
            + "(?:-android)?)/" + Pattern.quote(INDEX));
    private static final Pattern CHECKSUM = Pattern.compile("([0-9a-f]{64}) [ *]([A-Za-z0-9_.-]+)(?:\\r?\\n)?");
    private static final String SOURCE = "[0-9a-f]{40}";
    private static final int MAX_CHECKSUM = 256;
    private static final long MAX_APK = 512L * 1024 * 1024;
    private static final OkHttpClient HTTP = new OkHttpClient.Builder().followRedirects(false)
            .followSslRedirects(false).callTimeout(20, TimeUnit.SECONDS).build();
    private final Call.Factory http;

    TvUpdateFeed() { this(HTTP); }
    TvUpdateFeed(Call.Factory http) { this.http = http; }

    /** Null means a valid TV inventory record with no newer build, not a failed request. */
    GitHubApkOffer check(long installedBuild) throws IOException, InterruptedException {
        try {
            Body latest = get(LATEST, 64 * 1024, true);
            JSONObject index = json(latest.bytes());
            String indexTag = string(index, "tag");
            String indexSha = string(index, "sourceSha");
            require(Integer.valueOf(1).equals(index.opt("schema")) && indexTag.matches("v" + VERSION + "(?:-android)?")
                    && indexSha.matches(SOURCE) && (latest.indexTag() == null || indexTag.equals(latest.indexTag())));
            JSONObject tv = index.getJSONObject("platforms").getJSONObject("android-tv");
            String version = string(tv, "version");
            String tag = string(tv, "tag");
            String source = string(tv, "sourceSha");
            require(version.matches(VERSION) && tag.equals("v" + version) && source.matches(SOURCE)
                    && (!tag.equals(indexTag) || source.equals(indexSha)));
            String apk = APK_PREFIX + "-" + version + ".apk";
            String checksum = apk + ".sha256";
            require(apk.equals(string(tv, "download")) && checksum.equals(string(tv, "checksum")));
            long build = Long.parseLong(version.substring(4));
            if (build <= installedBuild) return null;

            JSONObject release = json(get(API + "/releases/tags/" + tag, 1024 * 1024, false).bytes());
            require(tag.equals(string(release, "tag_name")) && Boolean.FALSE.equals(release.opt("draft"))
                    && Boolean.FALSE.equals(release.opt("prerelease")));
            JSONArray assets = release.getJSONArray("assets");
            String root = ASSETS + tag + "/";
            Asset apkAsset = asset(assets, root, apk, MAX_APK);
            Asset sidecar = asset(assets, root, checksum, MAX_CHECKSUM);
            requireSource(tag, source);
            byte[] bytes = get(root + checksum, MAX_CHECKSUM, false).bytes();
            require(bytes.length == sidecar.size() && (sidecar.digest() == null
                    || MessageDigest.isEqual(sha256(bytes), sidecar.digest())));
            var line = CHECKSUM.matcher(StandardCharsets.US_ASCII.newDecoder().decode(ByteBuffer.wrap(bytes)));
            require(line.matches() && apk.equals(line.group(2)) && (apkAsset.digest() == null
                    || MessageDigest.isEqual(hex(line.group(1)), apkAsset.digest())));
            return new GitHubApkOffer(version, build, apkAsset.size(), line.group(1), null, tag);
        } catch (JSONException invalid) {
            throw new IOException("Invalid TV release inventory");
        }
    }

    private void requireSource(String tag, String source) throws IOException, JSONException, InterruptedException {
        String ref = "refs/tags/" + tag;
        JSONObject lookup = json(get(API + "/git/ref/tags/" + tag, 64 * 1024, false).bytes());
        require(ref.equals(string(lookup, "ref")));
        JSONObject object = lookup.getJSONObject("object");
        var visited = new HashSet<String>();
        for (int depth = 0; depth <= 4; depth++) {
            String type = string(object, "type");
            String sha = string(object, "sha");
            require(sha.matches(SOURCE));
            if ("commit".equals(type)) {
                require(source.equals(sha));
                return;
            }
            require("tag".equals(type) && depth < 4 && visited.add(sha));
            JSONObject annotation = json(get(API + "/git/tags/" + sha, 64 * 1024, false).bytes());
            require(sha.equals(string(annotation, "sha")));
            object = annotation.getJSONObject("object");
        }
        throw new IOException("Invalid TV release tag source");
    }

    private record Asset(long size, byte[] digest) { }

    private static Asset asset(JSONArray inventory, String root, String name, long limit)
            throws IOException, JSONException {
        Asset found = null;
        for (int i = 0; i < inventory.length(); i++) {
            JSONObject entry = inventory.getJSONObject(i);
            if (!name.equals(string(entry, "name"))) continue;
            Object raw = entry.opt("size");
            require(found == null && "uploaded".equals(string(entry, "state"))
                    && (root + name).equals(string(entry, "browser_download_url"))
                    && (raw instanceof Integer || raw instanceof Long));
            long size = ((Number) raw).longValue();
            require(size > 0 && size <= limit);
            byte[] digest = null;
            if (!entry.isNull("digest")) {
                String sha = string(entry, "digest");
                require(sha.matches("sha256:[0-9a-f]{64}"));
                digest = hex(sha.substring(7));
            }
            found = new Asset(size, digest);
        }
        require(found != null);
        return found;
    }

    private record Body(byte[] bytes, String indexTag) { }

    private Body get(String url, int limit, boolean index) throws IOException, InterruptedException {
        String current = url;
        String indexTag = null;
        boolean asset = url.startsWith(ASSETS);
        for (int step = 0; step < 5; step++) {
            if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
            var request = new Request.Builder().url(current).header("Accept-Encoding", "identity")
                    .header("Accept", current.startsWith(API + "/") ? "application/vnd.github+json" : "*/*")
                    .header("User-Agent", "Tuber-Android-TV").build();
            try (var response = http.newCall(request).execute()) {
                if (response.code() == 200) {
                    var body = response.body();
                    require(body != null && body.contentLength() <= limit);
                    String encoding = response.header("Content-Encoding");
                    require(encoding == null || "identity".equalsIgnoreCase(encoding));
                    var output = new ByteArrayOutputStream();
                    var in = body.byteStream();
                    byte[] buffer = new byte[4096];
                    for (int n; (n = in.read(buffer)) != -1; ) {
                        if (Thread.currentThread().isInterrupted()) throw new InterruptedException();
                        require(output.size() + n <= limit);
                        output.write(buffer, 0, n);
                    }
                    require(body.contentLength() < 0 || body.contentLength() == output.size());
                    return new Body(output.toByteArray(), indexTag);
                }
                int code = response.code();
                require(code == 301 || code == 302 || code == 303 || code == 307 || code == 308);
                String location = response.header("Location");
                require(location != null);
                if (index && step == 0) {
                    var tagged = INDEX_URL.matcher(location);
                    require(tagged.matches());
                    indexTag = tagged.group(1);
                    asset = true;
                } else {
                    var next = request.url().resolve(location);
                    require(asset && next != null && next.isHttps() && next.port() == 443
                            && next.username().isEmpty() && next.password().isEmpty() && next.fragment() == null
                            && (next.host().equals("release-assets.githubusercontent.com")
                                || next.host().equals("objects.githubusercontent.com")));
                    location = next.toString();
                }
                current = location;
            }
        }
        throw new IOException("Too many TV release redirects");
    }

    private static JSONObject json(byte[] bytes) throws IOException, JSONException {
        String source = StandardCharsets.UTF_8.newDecoder().decode(ByteBuffer.wrap(bytes)).toString();
        try (var reader = new JsonReader(new StringReader(source))) {
            Object value = jsonValue(reader, 0);
            require(value instanceof JSONObject && reader.peek() == JsonToken.END_DOCUMENT);
            return (JSONObject) value;
        } catch (IllegalStateException invalid) {
            throw new IOException("Invalid TV release response");
        }
    }

    private static Object jsonValue(JsonReader reader, int depth) throws IOException, JSONException {
        require(depth <= 24);
        return switch (reader.peek()) {
            case BEGIN_OBJECT -> {
                var value = new JSONObject();
                reader.beginObject();
                while (reader.hasNext()) {
                    String key = reader.nextName();
                    require(!value.has(key));
                    value.put(key, jsonValue(reader, depth + 1));
                }
                reader.endObject();
                yield value;
            }
            case BEGIN_ARRAY -> {
                var value = new JSONArray();
                reader.beginArray();
                while (reader.hasNext()) value.put(jsonValue(reader, depth + 1));
                reader.endArray();
                yield value;
            }
            case BOOLEAN -> reader.nextBoolean();
            case STRING -> reader.nextString();
            case NUMBER -> {
                String literal = reader.nextString();
                // Inventory fields that carry numbers require integral JSON literals.
                try {
                    long value = Long.parseLong(literal);
                    if (value >= Integer.MIN_VALUE && value <= Integer.MAX_VALUE) yield Integer.valueOf((int) value);
                    yield Long.valueOf(value);
                } catch (NumberFormatException otherNumber) {
                    yield JSONObject.NULL;
                }
            }
            case NULL -> { reader.nextNull(); yield JSONObject.NULL; }
            default -> throw new IOException("Invalid TV release response");
        };
    }

    private static String string(JSONObject value, String field) throws IOException {
        Object raw = value.opt(field);
        require(raw instanceof String);
        return (String) raw;
    }

    private static void require(boolean valid) throws IOException {
        if (!valid) throw new IOException("Invalid TV release response");
    }

    private static byte[] sha256(byte[] bytes) {
        try { return MessageDigest.getInstance("SHA-256").digest(bytes); }
        catch (NoSuchAlgorithmException impossible) { throw new AssertionError(impossible); }
    }

    private static byte[] hex(String value) {
        byte[] result = new byte[value.length() / 2];
        for (int i = 0; i < result.length; i++) result[i] = (byte) Integer.parseInt(value.substring(2 * i, 2 * i + 2), 16);
        return result;
    }
}
