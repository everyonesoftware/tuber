package com.everyonesoftware.yourtube;

import java.io.IOException;
import java.net.URI;
import java.util.regex.Pattern;
import okhttp3.HttpUrl;
import okhttp3.Response;
import org.json.JSONException;
import org.json.JSONObject;

/** Reads only the Android entry in Tuber's published release index. Does not fetch APKs. */
final class AndroidReleaseIndex {
    private static final String RELEASES = "https://github.com/everyonesoftware/tuber/releases/";
    private static final String ASSET = "/release-index.json";
    static final HttpUrl LATEST = HttpUrl.get(RELEASES + "latest/download" + ASSET);
    private static final Pattern VERSION = Pattern.compile("0\\.1\\.([1-9][0-9]{0,8})");
    private static final Pattern TAG = Pattern.compile("v0\\.1\\.[1-9][0-9]{0,8}(?:-android)?");
    private static final Pattern SHA = Pattern.compile("[a-f0-9]{40}");
    private static final long MAX_INDEX_BYTES = 64 * 1024;

    private AndroidReleaseIndex() { }

    record Release(String version, int number, URI page) { }

    static int versionNumber(String version) {
        if ("0.1.0-dev".equals(version)) return 0;
        var matcher = VERSION.matcher(version == null ? "" : version);
        return matcher.matches() ? Integer.parseInt(matcher.group(1)) : -1;
    }

    static String indexTag(HttpUrl url) {
        String prefix = "/everyonesoftware/tuber/releases/download/";
        String path = url.encodedPath();
        if (!url.host().equals("github.com") || url.query() != null || path.length() <= prefix.length() + ASSET.length()
                || !path.startsWith(prefix) || !path.endsWith(ASSET)) {
            return null;
        }
        String tag = path.substring(prefix.length(), path.length() - ASSET.length());
        return TAG.matcher(tag).matches() ? tag : null;
    }

    static HttpUrl redirect(HttpUrl from, String location) throws IOException {
        HttpUrl target = location == null ? null : from.resolve(location);
        if (target != null && target.isHttps() && target.port() == 443 && target.username().isEmpty()
                && target.password().isEmpty() && target.fragment() == null) {
            if (from.equals(LATEST) && indexTag(target) != null) return target;
            if (indexTag(from) != null && target.host().equals("release-assets.githubusercontent.com")
                    && target.encodedPath().startsWith("/github-production-release-asset/")) return target;
        }
        throw new IOException("Unexpected release-index redirect");
    }

    static Release read(Response response, String expectedTag) throws IOException, JSONException {
        var body = response.body();
        if (expectedTag == null || response.code() != 200 || body == null
                || body.contentLength() > MAX_INDEX_BYTES || body.source().request(MAX_INDEX_BYTES + 1)) {
            throw new IOException("Release index unavailable");
        }
        var index = new JSONObject(body.source().readUtf8());
        var android = index.getJSONObject("platforms").getJSONObject("android");
        String version = android.getString("version");
        int number = versionNumber(version);
        String tag = android.getString("tag");
        String apk = "Tuber-" + version + ".apk";
        if (!Integer.valueOf(1).equals(index.get("schema")) || !expectedTag.equals(index.getString("tag"))
                || !SHA.matcher(index.getString("sourceSha")).matches() || number <= 0
                || !(tag.equals("v" + version) || tag.equals("v" + version + "-android"))
                || !SHA.matcher(android.getString("sourceSha")).matches()
                || !apk.equals(android.getString("download")) || !(apk + ".sha256").equals(android.getString("checksum"))) {
            throw new IOException("Invalid Android release index");
        }
        return new Release(version, number, URI.create(RELEASES + "tag/" + tag));
    }
}
