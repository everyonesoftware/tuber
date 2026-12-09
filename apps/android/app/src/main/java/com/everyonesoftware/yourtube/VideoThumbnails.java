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
import java.net.URI;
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

/** Optional public images. Video URLs are canonical; avatars have a separate exact-host policy. */
public final class VideoThumbnails {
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
    private final int bindingTag;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Map<ImageView, Entry> attached = new LinkedHashMap<>();
    private final Rect visible = new Rect();
    private final LruCache<String, Bitmap> cache = new LruCache<>(8 * 1024 * 1024) {
        @Override protected int sizeOf(String key, Bitmap bitmap) { return bitmap.getAllocationByteCount(); }
    };
    private int pending;
    private boolean active = true;

    public VideoThumbnails(View viewport, int bindingTag) {
        this.viewport = viewport;
        this.bindingTag = bindingTag;
        http = httpForTest == null ? HTTP : httpForTest;
        viewport.getViewTreeObserver().addOnPreDrawListener(() -> {
            if (active && viewport.isShown()) loadVisible();
            return true;
        });
    }

    public void setActive(boolean active) {
        if (this.active == active) return;
        this.active = active;
        if (active) viewport.invalidate();
        else for (Entry entry : attached.values()) entry.cancel();
    }

    public void clearCache() { cache.evictAll(); }

    void bind(ImageView image, String videoId) {
        if (!HistoryResults.isVideoId(videoId)) return;
        bindImage(image, "https://i.ytimg.com/vi/" + videoId + "/mqdefault.jpg", false);
    }

    public void bindAvatar(ImageView image, String url) {
        String validated = TvYouTubeAuth.subscriptionAvatarUrl(url);
        bindImage(image, validated != null && URI.create(validated).getRawQuery() == null ? validated : null, true);
    }

    private void bindImage(ImageView image, String url, boolean avatar) {
        Object previous = image.getTag(bindingTag);
        if (previous instanceof View.OnAttachStateChangeListener listener) image.removeOnAttachStateChangeListener(listener);
        unbind(image);
        image.setTag(bindingTag, null);
        if (url == null) return;
        var binding = new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) { attached.put(image, new Entry(url, avatar)); }
            @Override public void onViewDetachedFromWindow(View view) { unbind(image); }
        };
        image.setTag(bindingTag, binding);
        image.addOnAttachStateChangeListener(binding);
        if (image.isAttachedToWindow()) {
            binding.onViewAttachedToWindow(image);
            // A late binding on an idle header must schedule the visibility check itself.
            viewport.invalidate();
        }
    }

    private void unbind(ImageView image) {
        Entry entry = attached.remove(image);
        if (entry != null) entry.cancel();
        image.setImageDrawable(null);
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
            Bitmap cached = cache.get(entry.url);
            if (cached != null) {
                image.setImageBitmap(cached);
            } else if (pending < MAX_PENDING) {
                pending++;
                entry.retired = false;
                entry.call = http.newCall(new Request.Builder().url(entry.url).build());
                entry.call.enqueue(new Callback() {
                    @Override public void onFailure(Call call, IOException e) { complete(call, null); }
                    @Override public void onResponse(Call call, Response response) {
                        Bitmap bitmap = null;
                        try (response) {
                            if (!call.isCanceled()) bitmap = decode(response, entry.avatar);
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
                                        cache.put(entry.url, bitmap);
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

    private static Bitmap decode(Response response, boolean avatar) throws IOException {
        var body = response.body();
        if (!response.isSuccessful() || body == null || body.contentLength() > MAX_BYTES) return null;
        var type = body.contentType();
        if (type == null || !type.type().equals("image") || !(type.subtype().equals("jpeg")
                || avatar && (type.subtype().equals("png") || type.subtype().equals("webp")))) return null;
        BufferedSource source = body.source();
        if (source.request(MAX_BYTES + 1L)) return null;
        byte[] bytes = source.readByteArray();
        var options = new BitmapFactory.Options();
        options.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(bytes, 0, bytes.length, options);
        if (!("image/" + type.subtype()).equals(options.outMimeType) || options.outWidth <= 0 || options.outHeight <= 0
                || options.outWidth > 640 || options.outHeight > 480) return null;
        return BitmapFactory.decodeByteArray(bytes, 0, bytes.length);
    }

    private static final class Entry {
        final String url;
        final boolean avatar;
        boolean failed;
        boolean retired;
        Call call;
        Entry(String url, boolean avatar) { this.url = url; this.avatar = avatar; }
        void cancel() {
            if (call == null || retired) return;
            retired = true;
            call.cancel();
        }
    }
}
