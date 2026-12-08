package com.everyonesoftware.yourtube;

import static com.everyonesoftware.yourtube.PlayerReadyTiming.FailureKind.*;

import android.net.Uri;
import androidx.media3.common.C;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.BaseDataSource;
import androidx.media3.datasource.DataSpec;
import java.io.EOFException;
import java.io.IOException;
import java.io.InterruptedIOException;
import java.net.ConnectException;
import java.net.NoRouteToHostException;
import java.net.UnknownHostException;
import javax.net.ssl.SSLException;
import okhttp3.Call;
import okhttp3.OkHttpClient;
import okhttp3.Request;
import okhttp3.Response;

/** Serves only exact byte intervals of the two tracks owned by this in-memory source. */
@UnstableApi
final class PublicMediaDataSource extends BaseDataSource {
    static final Uri VIDEO = Uri.parse("https://tuber.invalid/public/video.mp4");
    static final Uri AUDIO = Uri.parse("https://tuber.invalid/public/audio.mp4");
    private static final int CHUNK = 512 * 1024;
    private final OkHttpClient http;
    private final PublicVideoSource.Attempt attempt;
    private final PublicVideoSource.Track video;
    private final PublicVideoSource.Track audio;
    private PublicVideoSource.Track track;
    private Uri uri;
    private long position;
    private long remaining;
    private byte[] buffer;
    private int offset;
    // Only a new dispatch of the same failed range on this loader instance is observable.
    private PlayerReadyTiming.Track failedTrack;
    private long failedPosition, failedAt = -1;
    private int failedCount;

    /** No URL, provider message, or underlying exception crosses the reader boundary. */
    static final class RangeException extends IOException {
        final PlayerReadyTiming.Track track;
        final PlayerReadyTiming.FailureKind kind;
        final int status;

        RangeException(PlayerReadyTiming.Track track, PlayerReadyTiming.FailureKind kind, int status) {
            super("Public video media unavailable");
            this.track = track;
            this.kind = kind;
            this.status = status;
        }
    }

    PublicMediaDataSource(OkHttpClient http, PublicVideoSource.Attempt attempt,
            PublicVideoSource.Track video, PublicVideoSource.Track audio) {
        super(true);
        this.http = http;
        this.attempt = attempt;
        this.video = video;
        this.audio = audio;
    }

    @Override public long open(DataSpec spec) throws IOException {
        if (attempt.cancelled() || spec.httpMethod != DataSpec.HTTP_METHOD_GET || spec.httpBody != null
                || !spec.httpRequestHeaders.isEmpty()) throw PublicVideoSource.unavailable();
        var owned = AUDIO.equals(spec.uri) ? audio : VIDEO.equals(spec.uri) ? video : null;
        if (owned == null || spec.position < 0 || spec.position > owned.size()) throw PublicVideoSource.unavailable();
        long available = owned.size() - spec.position;
        if (spec.length != C.LENGTH_UNSET && (spec.length <= 0 || spec.length > available))
            throw PublicVideoSource.unavailable();
        transferInitializing(spec);
        track = owned;
        position = spec.position;
        remaining = spec.length == C.LENGTH_UNSET ? available : spec.length;
        uri = spec.uri;
        transferStarted(spec);
        return remaining;
    }

    @Override public int read(byte[] target, int start, int length) throws IOException {
        if (length == 0) return 0;
        if (attempt.cancelled() || track == null) throw PublicVideoSource.unavailable();
        if (remaining == 0) return C.RESULT_END_OF_INPUT;
        if (buffer == null || offset == buffer.length) {
            buffer = fetch((int) Math.min(remaining, CHUNK));
            offset = 0;
        }
        int count = Math.min(length, buffer.length - offset);
        System.arraycopy(buffer, offset, target, start, count);
        offset += count;
        position += count;
        remaining -= count;
        bytesTransferred(count);
        return count;
    }

    private byte[] fetch(int count) throws IOException {
        var timing = attempt.readyTiming;
        var type = AUDIO.equals(uri) ? PlayerReadyTiming.Track.AUDIO : PlayerReadyTiming.Track.VIDEO;
        if (track.expires() <= System.currentTimeMillis() / 1000) {
            throw new RangeException(type, EXPIRED, 0);
        }
        String range = position + "-" + (position + count - 1);
        var url = track.url().newBuilder().addQueryParameter("range", range).build();
        Call call = http.newCall(new Request.Builder().url(url).header("Accept-Encoding", "identity").build());
        attempt.enter(call);
        long previousFailure = failedTrack == type && failedPosition == position && failedCount == count ? failedAt : -1;
        failedAt = -1;
        boolean observeFirstByte = timing != null && timing.dispatched(type, previousFailure);
        int status = 0;
        PlayerReadyTiming.FailureKind rejection = null;
        // Refuse redirects, including redirects to another CDN node: no alternate target is owned.
        try (Response response = call.execute()) {
            status = response.code();
            var body = response.body();
            String contentRange = response.header("Content-Range");
            String encoding = response.header("Content-Encoding");
            if (status != 200 && status != 206) {
                rejection = switch (status) {
                    case 300, 301, 302, 303, 307, 308 -> REDIRECT;
                    default -> HTTP;
                };
            } else if (body == null || response.headers("Content-Encoding").size() > 1
                    || response.headers("Content-Length").size() > 1
                    || (encoding != null && !"identity".equalsIgnoreCase(encoding))) {
                rejection = RESPONSE_HEADERS;
            } else if (response.headers("Content-Range").size() > 1
                    || !(status == 200 && contentRange == null
                    || status == 206 && ("bytes " + range + "/" + track.size()).equals(contentRange))) {
                rejection = BYTE_RANGE;
            } else if (body.contentLength() != -1 && body.contentLength() != count) {
                rejection = BODY_LENGTH;
            }
            if (rejection != null) throw PublicVideoSource.unavailable();
            var stream = body.source();
            if (observeFirstByte && stream.request(1)) timing.firstByte(type);
            byte[] bytes = stream.readByteArray(count);
            if (!stream.exhausted()) {
                rejection = BODY_LENGTH;
                throw PublicVideoSource.unavailable();
            }
            if (attempt.cancelled()) throw PublicVideoSource.unavailable();
            if (timing != null) timing.complete(type);
            return bytes;
        } catch (IOException error) {
            if (attempt.cancelled()) throw PublicVideoSource.unavailable();
            if (timing != null) {
                failedAt = timing.failureTime();
                failedTrack = type;
                failedPosition = position;
                failedCount = count;
            }
            throw new RangeException(type, rejection == null ? classify(error, status != 0) : rejection, status);
        } finally {
            attempt.leave(call);
        }
    }

    private static PlayerReadyTiming.FailureKind classify(IOException error, boolean readingBody) {
        if (error instanceof UnknownHostException) return DNS;
        if (error instanceof InterruptedIOException) return TIMEOUT;
        if (error instanceof SSLException) return TLS;
        if (error instanceof ConnectException || error instanceof NoRouteToHostException) return CONNECT;
        if (readingBody && error instanceof EOFException) return BODY_LENGTH;
        return readingBody ? BODY_IO : REQUEST_IO;
    }

    @Override public Uri getUri() { return uri; }

    @Override public void close() {
        buffer = null;
        track = null;
        if (uri != null) {
            uri = null;
            transferEnded();
        }
    }
}
