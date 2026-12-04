package com.everyonesoftware.yourtube;

import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.view.View;
import android.widget.ImageView;
import java.io.IOException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.concurrent.TimeUnit;
import okhttp3.Authenticator;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.CookieJar;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;
import okio.BufferedSource;

/** Optional public images; never uses the signed-in client or provider-supplied URLs. */
final class VideoThumbnails {
    private static final int MAX_PENDING = 4;
    private static final int MAX_BYTES = 256 * 1024;
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES)
            .authenticator(Authenticator.NONE)
            .proxyAuthenticator(Authenticator.NONE)
            .followRedirects(false)
            .followSslRedirects(false)
            .retryOnConnectionFailure(false)
            .callTimeout(8, TimeUnit.SECONDS)
            .build();
    static Call.Factory httpForTest;
    private final Call.Factory http;
    private final View viewport;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<ImageView, Entry> attached = new LinkedHashMap<>();
    private final Rect visible = new Rect();
    private final LruCache<String, Bitmap> cache = new LruCache<>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };
    private int pending;
    private boolean active = true;

    VideoThumbnails(View viewport) {
        this.viewport = viewport;
        http = httpForTest == null ? HTTP : httpForTest;
        viewport.getViewTreeObserver().addOnPreDrawListener(() -> {
            if (active && viewport.isShown()) loadVisible();
            return true;
        });
    }

    void setActive(boolean active) {
        if (this.active == active) return;
        this.active = active;
        if (active) viewport.invalidate();
        else for (Entry entry : attached.values()) entry.cancel();
    }

    void clearCache() { cache.evictAll(); }

    void bind(ImageView image, String videoId) {
        if (!HistoryResults.isVideoId(videoId)) return;
        image.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) {
                attached.put(image, new Entry(videoId));
            }
            @Override public void onViewDetachedFromWindow(View view) {
                Entry entry = attached.remove(image);
                if (entry != null) entry.cancel();
                image.setImageDrawable(null);
            }
        });
    }

    private void loadVisible() {
        for (var item : attached.entrySet()) {
            ImageView image = item.getKey();
            Entry entry = item.getValue();
            if (!image.getLocalVisibleRect(visible)) {
                entry.cancel();
                if (image.getDrawable() != null) image.setImageDrawable(null);
                continue;
            }
            if (entry.call != null || entry.failed || image.getDrawable() != null) continue;
            Bitmap cached = cache.get(entry.videoId);
            if (cached != null) {
                image.setImageBitmap(cached);
            } else if (pending < MAX_PENDING) {
                pending++;
                entry.retired = false;
                entry.call = http.newCall(new Request.Builder()
                        .url("https://i.ytimg.com/vi/" + entry.videoId + "/mqdefault.jpg").build());
                entry.call.enqueue(new Callback() {
                    @Override public void onFailure(Call call, IOException e) { complete(call, null); }
                    @Override public void onResponse(Call call, Response response) {
                        Bitmap bitmap = null;
                        try (response) {
                            if (!call.isCanceled()) bitmap = decode(response);
                        } catch (IOException ignored) {
                            // Artwork failure leaves the placeholder and does not affect browsing.
                        }
                        complete(call, bitmap);
                    }
                    private void complete(Call call, Bitmap bitmap) {
                        main.post(() -> {
                            pending--;
                            if (attached.get(image) == entry && entry.call == call) {
                                entry.call = null;
                                if (!entry.retired) {
                                    entry.failed = bitmap == null;
                                    if (bitmap != null) {
                                        cache.put(entry.videoId, bitmap);
                                        if (active && image.getLocalVisibleRect(visible)) image.setImageBitmap(bitmap);
                                    }
                                }
                            }
                            if (active && viewport.isShown()) viewport.invalidate();
                        });
                    }
                });
            }
        }
    }

    private static Bitmap decode(Response response) throws IOException {
        var body = response.body();
        if (!response.isSuccessful() || body == null || body.contentLength() > MAX_BYTES) return null;
        var type = body.contentType();
        if (type == null || !type.type().equals("image") || !type.subtype().equals("jpeg")) return null;
        BufferedSource source = body.source();
        if (source.request(MAX_BYTES + 1L)) return null;
        byte[] bytes = source.readByteArray();
        var options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (!"image/jpeg".equals(options.outMimeType) || options.outWidth <= 0 || options.outHeight <= 0
                || options.outWidth > 640 || options.outHeight > 480) return null;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
    }

    private static final class Entry {
        final String videoId;
        boolean failed;
        boolean retired;
        Call call;
        Entry(String videoId) { this.videoId = videoId; }
        void cancel() {
            if (call == null || retired) return;
            retired = true;
            call.cancel();
        }
    }
}
