package com.everyonesoftware.yourtube;

import android.graphics.Rect;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.util.LruCache;
import android.view.View;
import java.io.IOException;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.concurrent.TimeUnit;
import java.util.function.Consumer;
import java.util.regex.Pattern;
import okhttp3.Authenticator;
import okhttp3.Call;
import okhttp3.Callback;
import okhttp3.CookieJar;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Bounded, credential-free publication lookups for visible video bindings only. */
final class VideoPublicationDates {
    private static final String WATCH = "https://www.youtube.com/watch?v=";

    private static final int MAX_PENDING = 2;
    private static final long RETRY_DELAY_MS = 750;
    private static final int MAX_BYTES = 3 * 1024 * 1024;
    private static final Pattern ATTRIBUTE = Pattern.compile(
            "\\s*+([^\\s=/'\"<>]++)(?:\\s*+=\\s*+(?:\"([^\"]*+)\"|'([^']*+)'|([^\\s'\"=<>`]++)))?");
    private static final Pattern DATE = Pattern.compile("[0-9]{4}-[0-9]{2}-[0-9]{2}");
    private static final OkHttpClient HTTP = new OkHttpClient.Builder()
            .cookieJar(CookieJar.NO_COOKIES).authenticator(Authenticator.NONE).proxyAuthenticator(Authenticator.NONE)
            .proxy(java.net.Proxy.NO_PROXY).followRedirects(false).followSslRedirects(false)
            .retryOnConnectionFailure(false).callTimeout(8, TimeUnit.SECONDS).build();
    static Call.Factory httpForTest;

    private final Call.Factory http = httpForTest == null ? HTTP : httpForTest;
    private final View root;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Rect visible = new Rect();
    private final LinkedHashMap<View, Binding> bindings = new LinkedHashMap<>();
    private final HashMap<String, Lookup> pending = new HashMap<>();
    private final HashMap<String, Long> retryAt = new HashMap<>();
    private final LruCache<String, LocalDate> cache = new LruCache<>(256);
    private boolean active;

    VideoPublicationDates(View root) {
        this.root = root;
        root.getViewTreeObserver().addOnPreDrawListener(() -> {
            if (active && root.isShown() && root.getWindowVisibility() == View.VISIBLE) updateVisible();
            return true;
        });
    }

    void setActive(boolean next) {
        if (next == active) return;
        active = next;
        if (next) root.invalidate();
        else pending.values().forEach(Lookup::cancel);
    }

    void clearCache() {
        cache.evictAll();
        retryAt.clear();
        pending.values().forEach(Lookup::cancel);
    }

    void bind(View anchor, YouTubeAuth.Video video, Consumer<LocalDate> apply) {
        unbind(anchor);
        if (VideoPublication.age(anchor.getContext(), video, null) != null
                || !HistoryResults.isVideoId(video.videoId())) return;
        LocalDate date = cache.get(video.videoId());
        if (date != null) {
            apply.accept(date);
            return;
        }
        var binding = new Binding(video.videoId(), apply);
        bindings.put(anchor, binding);
        anchor.addOnAttachStateChangeListener(binding);
        root.invalidate();
    }

    void unbind(View anchor) {
        Binding binding = bindings.remove(anchor);
        if (binding != null) {
            anchor.removeOnAttachStateChangeListener(binding);
            if (retryAt.containsKey(binding.id) && bindings.values().stream().noneMatch(other -> other.id.equals(binding.id))) {
                retryAt.remove(binding.id);
            }
        }
    }

    private boolean shown(View view) {
        return view.isShown() && view.getWindowVisibility() == View.VISIBLE && view.getLocalVisibleRect(visible);
    }

    private void updateVisible() {
        for (var item : pending.entrySet()) {
            if (!item.getValue().retired && bindings.entrySet().stream().noneMatch(binding ->
                    binding.getValue().id.equals(item.getKey()) && shown(binding.getKey()))) item.getValue().cancel();
        }
        for (View anchor : new ArrayList<>(bindings.keySet())) {
            Binding binding = bindings.get(anchor);
            if (binding == null || !shown(anchor)) continue;
            LocalDate date = cache.get(binding.id);
            if (date != null) {
                unbind(anchor);
                binding.apply.accept(date);
            } else if (pending.size() < MAX_PENDING && !pending.containsKey(binding.id)
                    && SystemClock.uptimeMillis() >= retryAt.getOrDefault(binding.id, 0L)) {
                fetch(binding.id);
            }
        }
    }

    private void fetch(String id) {
        Call call = http.newCall(new Request.Builder().url(WATCH + id + "&hl=en")
                .header("User-Agent", "Mozilla/5.0").build());
        var lookup = new Lookup(call);
        boolean retry = retryAt.containsKey(id);
        pending.put(id, lookup);
        call.enqueue(new Callback() {
            @Override public void onFailure(Call request, IOException error) { complete(null, transientFailure(error)); }
            @Override public void onResponse(Call request, Response response) {
                LocalDate date = null;
                boolean transientError = false;
                try (response) {
                    transientError = switch (response.code()) {
                        case 408, 500, 502, 503, 504 -> true;
                        default -> false;
                    };
                    var body = response.body();
                    var type = body == null ? null : body.contentType();
                    if (!call.isCanceled() && response.code() == 200 && type != null
                            && type.type().equals("text") && type.subtype().equals("html")
                            && body.contentLength() <= MAX_BYTES && !body.source().request(MAX_BYTES + 1L)) {
                        date = readDate(body.source().readUtf8(), id);
                    }
                } catch (IOException failure) { transientError = transientFailure(failure); }
                complete(date, transientError);
            }

            private void complete(LocalDate date, boolean transientError) {
                main.post(() -> {
                    pending.remove(id);
                    if (!lookup.retired) {
                        if (!call.isCanceled() && date != null && !date.isAfter(LocalDate.now())) {
                            retryAt.remove(id);
                            cache.put(id, date);
                        } else if (transientError && !retry && bindings.values().stream().anyMatch(binding -> id.equals(binding.id))) {
                            // Do not occupy either lookup slot during backoff. Pre-draw will
                            // only dispatch the retry if a matching card is still visible.
                            retryAt.put(id, SystemClock.uptimeMillis() + RETRY_DELAY_MS);
                            main.postDelayed(() -> { if (active) root.invalidate(); }, RETRY_DELAY_MS);
                        } else dateFailed(id);
                    }
                    if (active) root.invalidate();
                });
            }
        });
    }

    private static boolean transientFailure(IOException failure) {
        // Never retry a certificate or protocol rejection. OkHttp also marks a timed-out
        // call canceled; only Lookup.retired denotes cancellation requested by this view.
        return !(failure instanceof javax.net.ssl.SSLException || failure instanceof java.net.ProtocolException);
    }

    private void dateFailed(String id) {
        retryAt.remove(id);
        for (View anchor : new ArrayList<>(bindings.keySet())) {
            if (id.equals(bindings.get(anchor).id)) unbind(anchor);
        }
    }

    private static final class Lookup {
        final Call call;
        boolean retired;

        Lookup(Call call) { this.call = call; }

        void cancel() {
            if (retired) return;
            retired = true;
            call.cancel();
        }
    }

    static LocalDate readDate(String html, String id) {
        boolean head = false;
        boolean canonical = false;
        LocalDate date = null;
        int templates = 0;
        String raw = null;
        // Consume every tag once. A malformed or unterminated tag fails closed rather than rescanning its suffix.
        for (int pos = 0, start; (start = html.indexOf('<', pos)) >= 0;) {
            pos = start + 1;
            if (raw != null && !html.regionMatches(true, pos, "/" + raw, 0, raw.length() + 1)) continue;
            if (raw == null && html.startsWith("<!--", start)) {
                int end = html.indexOf("-->", start + 4);
                if (end < 0) return null;
                pos = end + 3;
                continue;
            }
            boolean closing = html.startsWith("/", pos);
            if (closing) pos++;
            int nameStart = pos;
            while (pos < html.length() && isTagNameChar(html.charAt(pos))) pos++;
            if (nameStart == pos && !html.startsWith("!", pos)) continue;
            String name = pos - nameStart <= 8 ? html.substring(nameStart, pos).toLowerCase(java.util.Locale.ROOT) : "";
            if (pos < html.length() && !isTagDelimiter(html.charAt(pos))) name = "";
            if (raw != null && (!closing || !raw.equals(name))) continue;
            if (pos == html.length()) return null;
            int attributes = pos;
            char quote = 0;
            while (pos < html.length()) {
                char c = html.charAt(pos++);
                if (quote != 0) {
                    if (c == quote) quote = 0;
                } else if (c == '"' || c == '\'') quote = c;
                else if (c == '>') break;
                else if (c == '<') return null;
            }
            if (quote != 0 || html.charAt(pos - 1) != '>') return null;
            if (raw != null) { raw = null; continue; }
            if (!closing && (name.equals("script") || name.equals("style") || name.equals("title"))) {
                raw = name;
                continue;
            }
            if (name.equals("template")) { templates = Math.max(0, templates + (closing ? -1 : 1)); continue; }
            if (templates != 0) continue;
            if (name.equals("body")) return null;
            if (name.equals("head")) {
                if (closing) return head && canonical ? date : null;
                if (head) return null;
                head = true;
            }
            if (!head || closing || !(name.equals("meta") || name.equals("link"))) continue;
            var attrs = new HashMap<String, String>();
            var matcher = ATTRIBUTE.matcher(html);
            int end = pos - 1;
            for (int at = attributes; at < end;) {
                if (!matcher.region(at, end).lookingAt()) {
                    String tail = html.substring(at, end).trim();
                    if (!tail.isEmpty() && !tail.equals("/")) return null;
                    break;
                }
                String key = matcher.group(1).toLowerCase(java.util.Locale.ROOT);
                String value = matcher.group(2) != null ? matcher.group(2)
                        : matcher.group(3) != null ? matcher.group(3) : matcher.group(4);
                if (attrs.putIfAbsent(key, value == null ? "" : value) != null) return null;
                at = matcher.end();
            }
            if (name.equals("link") && "canonical".equalsIgnoreCase(attrs.get("rel"))) {
                if (canonical || !(WATCH + id).equals(attrs.get("href"))) return null;
                canonical = true;
            } else if (name.equals("meta") && "datePublished".equalsIgnoreCase(attrs.get("itemprop"))) {
                String field = attrs.get("content");
                if (date != null || field == null || field.length() > 40) return null;
                try {
                    date = DATE.matcher(field).matches() ? LocalDate.parse(field) : OffsetDateTime.parse(field).toLocalDate();
                } catch (DateTimeParseException malformed) { return null; }
            }
        }
        return null;
    }

    private static boolean isTagNameChar(char c) {
        return c >= 'a' && c <= 'z' || c >= 'A' && c <= 'Z' || c >= '0' && c <= '9' || c == '-' || c == ':';
    }

    private static boolean isTagDelimiter(char c) {
        return c == '>' || c == '/' || c == ' ' || c == '\t' || c == '\n' || c == '\r' || c == '\f';
    }

    private final class Binding implements View.OnAttachStateChangeListener {
        final String id;
        final Consumer<LocalDate> apply;

        Binding(String id, Consumer<LocalDate> apply) { this.id = id; this.apply = apply; }
        @Override public void onViewAttachedToWindow(View view) { root.invalidate(); }
        @Override public void onViewDetachedFromWindow(View view) { unbind(view); }
    }
}
