package com.everyonesoftware.yourtube;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.function.LongSupplier;
import java.util.regex.Pattern;
import okhttp3.Authenticator;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.CookieJar;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import org.json.JSONObject;

/** One TV playback attempt's optional, in-memory YouTube seek thumbnails. */
final class TvStoryboardProvider {
    private static final String ORIGIN = "https://i.ytimg.com/sb/";
    private static final Pattern ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private static final Pattern SQP = Pattern.compile("sqp=[A-Za-z0-9_-]+(?:=|%3[Dd]){0,2}");
    private static final Pattern SIGNATURE = Pattern.compile("rs\\$[A-Za-z0-9_-]{1,256}");
    private static final int MAX_BYTES = 2 * 1024 * 1024;
    private static final int MAX_PIXELS = 2 * 1024 * 1024;
    private static final OkHttpClient HTTP = client().build();

    private final String id;
    private final OkHttpClient http;
    private final LongSupplier seconds;
    private Catalog catalog;
    private boolean published;
    private boolean retired;
    private Call pending;

    TvStoryboardProvider(String id) { this(id, HTTP, () -> System.currentTimeMillis() / 1000); }

    TvStoryboardProvider(String id, Consumer<OkHttpClient.Builder> fixture, LongSupplier seconds) {
        this(id, fixtureClient(fixture), seconds);
    }

    private TvStoryboardProvider(String id, OkHttpClient http, LongSupplier seconds) {
        this.id = id;
        this.http = http;
        this.seconds = seconds;
    }

    private static OkHttpClient.Builder client() {
        return new OkHttpClient.Builder().cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE)
                .proxyAuthenticator(Authenticator.NONE).followRedirects(false).followSslRedirects(false)
                .retryOnConnectionFailure(false).callTimeout(3, TimeUnit.SECONDS);
    }

    private static OkHttpClient fixtureClient(Consumer<OkHttpClient.Builder> fixture) {
        var builder = client();
        fixture.accept(builder);
        return builder.build();
    }

    /** Consumes only optional metadata from the existing assembly reply; does not start any I/O. */
    synchronized void acceptPlayerResponse(JSONObject player, long expires) {
        if (published || retired) return;
        published = true;
        if (expires > seconds.getAsLong()) catalog = discover(player, id, expires);
    }

    synchronized Frame frameAt(long positionMs) {
        if (!available() || positionMs < 0) return null;
        long index = positionMs / catalog.interval;
        if (index >= catalog.count) return null;
        int perSheet = catalog.columns * catalog.rows;
        int tile = (int) index % perSheet;
        return new Frame(catalog, (int) index / perSheet, tile % catalog.columns * catalog.width,
                tile / catalog.columns * catalog.height);
    }

    /**
     * Starts only the explicitly requested sheet. Returns null when not admitted, else an opaque
     * cancellation action. Callback runs on OkHttp's worker with JPEG bytes or null on failure.
     * Post delivery to the UI and check the current seek/frame again after posting or decoding.
     */
    synchronized Runnable load(Frame frame, Consumer<byte[]> complete) {
        if (!available() || frame == null || frame.owner != catalog) return null;
        if (pending != null) cancel(pending);
        String url = ORIGIN + id + "/storyboard3_L" + catalog.level + "/M" + frame.sheet + ".jpg?" + catalog.query;
        var request = new Request.Builder().url(url).header("Accept", "image/jpeg")
                .header("Accept-Encoding", "identity").build();
        var call = http.newCall(request);
        pending = call;
        call.enqueue(new Callback() {
            @Override public void onFailure(Call failed, IOException ignored) { finish(failed, complete, null); }

            @Override public void onResponse(Call loaded, Response response) {
                byte[] bytes = null;
                try (response) {
                    if (!loaded.isCanceled()) bytes = read(response, loaded, frame);
                } catch (IOException ignored) {
                    // Optional artwork never owns playback failure or exposes provider diagnostics.
                }
                finish(loaded, complete, bytes);
            }
        });
        return () -> cancel(call);
    }

    synchronized void retire() {
        retired = true;
        catalog = null;
        if (pending != null) cancel(pending);
    }

    private synchronized void cancel(Call call) {
        if (pending != call) return;
        pending = null;
        call.cancel();
    }

    private void finish(Call call, Consumer<byte[]> complete, byte[] bytes) {
        synchronized (this) {
            if (pending != call) return;
            pending = null;
            // Expiry during a request is an optional failure, not a delivery of an old sheet.
            if (!available()) bytes = null;
        }
        // Decode/posting belongs to the callback; do not hold the provider lock across it.
        complete.accept(bytes);
    }

    private boolean available() { return catalog != null && seconds.getAsLong() < catalog.expires; }

    static final class Frame {
        private final Catalog owner;
        private final int sheet, x, y;

        private Frame(Catalog owner, int sheet, int x, int y) {
            this.owner = owner;
            this.sheet = sheet;
            this.x = x;
            this.y = y;
        }

        int sheet() { return sheet; }
        int x() { return x; }
        int y() { return y; }
        int width() { return owner.width; }
        int height() { return owner.height; }
    }

    private record Catalog(String query, int level, int width, int height, int count, int columns,
                           int rows, int interval, long expires) {
        @Override public String toString() { return "Storyboard catalog"; }
    }

    private static Catalog discover(JSONObject player, String id, long expires) {
        if (player == null || id == null || !ID.matcher(id).matches()) return null;
        var details = player.optJSONObject("videoDetails");
        var playability = player.optJSONObject("playabilityStatus");
        if (details == null || !id.equals(details.opt("videoId")) || playability == null
                || !"OK".equals(playability.opt("status"))) return null;
        for (String flag : new String[]{"isLive", "isLiveContent", "isUpcoming"}) {
            if (details.has(flag) && !Boolean.FALSE.equals(details.opt(flag))) return null;
        }
        var storyboards = player.optJSONObject("storyboards");
        var renderer = storyboards == null ? null : storyboards.optJSONObject("playerStoryboardSpecRenderer");
        if (renderer == null || !(renderer.opt("spec") instanceof String spec) || spec.length() > 8192) return null;
        String[] parts = spec.split("\\|", -1);
        String template = ORIGIN + id + "/storyboard3_L$L/$N.jpg?";
        if (parts.length < 2 || parts.length > 9 || !parts[0].startsWith(template)) return null;
        String query = parts[0].substring(template.length());
        if (!SQP.matcher(query).matches()) return null;

        Catalog best = null;
        for (int i = 1; i < parts.length; i++) {
            String[] level = parts[i].split("#", -1);
            if (level.length != 8 || !"M$M".equals(level[6]) || !SIGNATURE.matcher(level[7]).matches()) continue;
            // The CDN pads odd nominal widths (for example, 159 -> 160) per tile.
            int width = (number(level[0], 512) + 1) & ~1;
            int height = number(level[1], 512);
            int count = number(level[2], 100_000);
            int columns = number(level[3], 20);
            int rows = number(level[4], 20);
            int interval = number(level[5], 3_600_000);
            if (width == 0 || height == 0 || count == 0 || columns == 0 || rows == 0 || interval == 0
                    || width * columns > 2048 || height * rows > 2048
                    || width * columns * height * rows > MAX_PIXELS) continue;
            if (best == null || width * height > best.width * best.height) {
                best = new Catalog(query + "&sigh=" + level[7], i - 1, width, height, count, columns, rows,
                        interval, expires);
            }
        }
        return best;
    }

    private static int number(String text, int max) {
        if (text.isEmpty() || text.length() > 7) return 0;
        int value = 0;
        for (int i = 0; i < text.length(); i++) {
            int digit = text.charAt(i) - '0';
            if (digit < 0 || digit > 9) return 0;
            value = value * 10 + digit;
        }
        return value <= max ? value : 0;
    }

    private static byte[] read(Response response, Call call, Frame frame) throws IOException {
        var body = response.body();
        if (response.code() != 200 || body == null || !response.headers("Content-Encoding").isEmpty()) return null;
        var contentType = body.contentType();
        if (contentType == null || !"image".equals(contentType.type()) || !"jpeg".equals(contentType.subtype())) return null;
        long length = body.contentLength();
        if (length > MAX_BYTES || length >= 0 && length < 4) return null;
        var input = body.byteStream();
        var output = new ByteArrayOutputStream();
        var chunk = new byte[16 * 1024];
        while (!call.isCanceled()) {
            int count = input.read(chunk, 0, Math.min(chunk.length, MAX_BYTES + 1 - output.size()));
            if (count == -1) break;
            if (count > MAX_BYTES - output.size()) return null;
            output.write(chunk, 0, count);
        }
        if (call.isCanceled() || length >= 0 && length != output.size()) return null;
        byte[] bytes = output.toByteArray();
        return fitsJpeg(bytes, frame) ? bytes : null;
    }

    // Gate format and dimensions before native decode. Partial last sheets need only fit the requested tile.
    private static boolean fitsJpeg(byte[] bytes, Frame frame) {
        int end = bytes.length - 2;
        if (end < 2 || u16(bytes, 0) != 0xffd8 || u16(bytes, end) != 0xffd9) return false;
        for (int offset = 2; offset < end;) {
            if ((bytes[offset++] & 0xff) != 0xff) return false;
            while (offset < end && (bytes[offset] & 0xff) == 0xff) offset++;
            if (offset > end - 3) return false;
            int marker = bytes[offset++] & 0xff;
            if (marker < 2 || marker >= 0xd0 && marker <= 0xda) return false;
            int length = u16(bytes, offset);
            if (length < 2 || length > end - offset) return false;
            if (marker >= 0xc0 && marker <= 0xcf && marker != 0xc4 && marker != 0xc8 && marker != 0xcc) {
                if (marker > 0xc2 || length < 11 || bytes[offset + 2] != 8) return false;
                int height = u16(bytes, offset + 3);
                int width = u16(bytes, offset + 5);
                return width >= frame.x + frame.width() && height >= frame.y + frame.height()
                        && width <= frame.owner.width * frame.owner.columns && height <= frame.owner.height * frame.owner.rows;
            }
            offset += length;
        }
        return false;
    }

    private static int u16(byte[] bytes, int offset) {
        return ((bytes[offset] & 0xff) << 8) | (bytes[offset + 1] & 0xff);
    }
}
