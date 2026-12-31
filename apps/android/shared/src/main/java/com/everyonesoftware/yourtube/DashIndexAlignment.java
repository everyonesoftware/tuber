package com.everyonesoftware.yourtube;

import android.net.Uri;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.DataSpec;
import java.io.IOException;
import java.util.AbstractMap;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Map;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import okhttp3.Call;
import okhttp3.OkHttpClient;

/** Bounded, optional reads of the exact index ranges. Unverified tracks stay manual choices. */
@UnstableApi
final class DashIndexAlignment {
    private static final int MAX_PROBES = 12;
    private static final long CALL_MILLIS = 900;
    private static final long BATCH_MILLIS = 1_200;

    /** The parsed timeline and the exact, attempt-owned bytes that established it. */
    static final class VerifiedIndex {
        final long start;
        final long end;
        final DashSegmentIndex.Timeline timeline;
        private final byte[] bytes;

        private VerifiedIndex(PublicVideoSource.Track track, byte[] bytes, DashSegmentIndex.Timeline timeline) {
            this.start = track.indexStart();
            this.end = track.indexEnd();
            this.timeline = timeline;
            // The caller transfers its freshly allocated buffer; it is never exposed or written again.
            this.bytes = bytes;
        }

        int read(long position, byte[] target, int offset, int maxLength) {
            int count = (int) Math.min(maxLength, end - position + 1);
            System.arraycopy(bytes, (int) (position - start), target, offset, count);
            return count;
        }
    }

    static Map<Uri, VerifiedIndex> inspect(PublicVideoSource.Catalog catalog,
            PublicVideoSource.Attempt attempt, OkHttpClient http) throws InterruptedException {
        var probes = new ArrayList<Callable<Map.Entry<Uri, VerifiedIndex>>>();
        var calls = new ProbeCalls();
        var reader = http.newBuilder().callTimeout(CALL_MILLIS, TimeUnit.MILLISECONDS).build();
        for (var entry : catalog.tracks().entrySet()) {
            if (probes.size() == MAX_PROBES) break;
            var uri = entry.getKey();
            var track = entry.getValue();
            long length = track.indexEnd() - track.indexStart() + 1;
            if (track.height() == 0 || length > DashSegmentIndex.MAX_BYTES) continue;
            probes.add(() -> {
                var source = new PublicMediaDataSource(reader, attempt, catalog, Collections.emptyMap(), calls);
                try {
                    source.open(new DataSpec.Builder().setUri(uri).setPosition(track.indexStart()).setLength(length).build());
                    byte[] bytes = new byte[(int) length];
                    if (source.read(bytes, 0, bytes.length) != bytes.length) return null;
                    var timeline = DashSegmentIndex.parse(bytes, track.indexEnd(), track.size());
                    return timeline == null ? null
                            : new AbstractMap.SimpleImmutableEntry<>(uri, new VerifiedIndex(track, bytes, timeline));
                } finally {
                    source.close();
                }
            });
        }
        if (probes.size() < 2 || attempt.cancelled()) return Collections.emptyMap();
        var workers = Executors.newFixedThreadPool(Math.min(4, probes.size()));
        try {
            var verified = new HashMap<Uri, VerifiedIndex>();
            for (var result : workers.invokeAll(probes, BATCH_MILLIS, TimeUnit.MILLISECONDS)) {
                if (result.isCancelled()) continue;
                try {
                    var entry = result.get();
                    if (entry != null) verified.put(entry.getKey(), entry.getValue());
                } catch (ExecutionException ignored) {
                    // Optional probe failure: the rendition still works as a standalone choice if playable.
                }
            }
            return Collections.unmodifiableMap(verified);
        } finally {
            calls.cancel();
            workers.shutdownNow();
        }
    }

    /** Batch expiry retires only probe calls; navigation also cancels the parent attempt. */
    static final class ProbeCalls {
        private final HashSet<Call> active = new HashSet<>();
        private boolean cancelled;

        synchronized void enter(Call call) throws IOException {
            if (cancelled) throw PublicVideoSource.unavailable();
            active.add(call);
        }

        synchronized void leave(Call call) { active.remove(call); }

        synchronized void cancel() {
            cancelled = true;
            for (var call : active) call.cancel();
            active.clear();
        }
    }

    private DashIndexAlignment() {}
}
