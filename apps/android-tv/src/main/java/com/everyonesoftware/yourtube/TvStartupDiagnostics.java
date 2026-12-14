package com.everyonesoftware.yourtube;

import android.app.AlertDialog;
import android.content.Context;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.OptIn;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.source.LoadEventInfo;
import androidx.media3.exoplayer.source.MediaLoadData;
import com.everyonesoftware.tuber.tv.R;
import java.io.IOException;

/** One attempt's read-only startup observations. No provider text or playback identifiers enter the checklist. */
@OptIn(markerClass = UnstableApi.class)
final class TvStartupDiagnostics {
    private static final int CLOCK_SAMPLE_MS = 100;
    private final long start = SystemClock.elapsedRealtime();
    private final StreamDiscovery discovery;
    private final PlayerReadyTiming timing;
    private final boolean autoplay;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private final Runnable clockTick = this::sampleClock;
    private long resolved = -1, attached = -1, ready = -1, frame = -1, clock = -1, stopped = -1;
    private long lastPosition, sampledAt, firstAdvance = -1;
    private Player clockPlayer;
    private boolean failed;

    TvStartupDiagnostics(StreamDiscovery discovery, PlayerReadyTiming timing, boolean autoplay) {
        this.discovery = discovery;
        this.timing = timing;
        this.autoplay = autoplay;
    }

    void resolved() { resolved = elapsed(); }

    void attached() {
        long now = SystemClock.elapsedRealtime();
        attached = now - start;
        timing.attached(now);
    }

    void state(int state) {
        if (stopped >= 0) return;
        if (state == Player.STATE_BUFFERING) timing.buffering();
        if (state == Player.STATE_READY && ready < 0) ready = timing.ready() - start;
        if (state == Player.STATE_ENDED) stop(false);
    }

    void rendered() { if (stopped < 0 && frame < 0) frame = elapsed(); }

    void stop(boolean failure) {
        if (stopped < 0) {
            stopped = elapsed();
            failed = failure;
            if (failure) discovery.fail();
            timing.freeze();
        }
        resetClock(null);
    }

    /** Pause, rebuffer and discontinuities discard the old sample; a seek isn't clock advancement. */
    void resetClock(Player player) {
        handler.removeCallbacks(clockTick);
        clockPlayer = null;
        firstAdvance = -1;
        if (!autoplay || clock >= 0 || stopped >= 0 || player == null || !player.isPlaying()) return;
        clockPlayer = player;
        lastPosition = player.getCurrentPosition();
        sampledAt = SystemClock.elapsedRealtime();
        handler.postDelayed(clockTick, CLOCK_SAMPLE_MS);
    }

    private void sampleClock() {
        Player player = clockPlayer;
        if (player == null || !player.isPlaying()) { resetClock(null); return; }
        long now = SystemClock.elapsedRealtime(), position = player.getCurrentPosition();
        long delta = position - lastPosition;
        if (delta > 0 && delta <= (now - sampledAt) * player.getPlaybackParameters().speed + CLOCK_SAMPLE_MS) {
            if (firstAdvance >= 0) {
                clock = firstAdvance;
                resetClock(null);
                return;
            }
            firstAdvance = now - start;
        } else firstAdvance = -1;
        lastPosition = position;
        sampledAt = now;
        handler.postDelayed(clockTick, CLOCK_SAMPLE_MS);
    }

    AnalyticsListener analytics() {
        return new AnalyticsListener() {
            @Override public void onLoadError(EventTime event, LoadEventInfo info, MediaLoadData data,
                    IOException error, boolean notRetried) {
                // Native cancellation has its own callback. Terminal range failures still count.
                if (error instanceof PublicMediaDataSource.RangeException range)
                    timing.failed(range.track, range.kind, range.status);
            }

            @Override public void onAudioDecoderInitialized(EventTime event, String name, long at, long duration) {
                timing.decoder(PlayerReadyTiming.Track.AUDIO, at, duration);
            }

            @Override public void onVideoDecoderInitialized(EventTime event, String name, long at, long duration) {
                timing.decoder(PlayerReadyTiming.Track.VIDEO, at, duration);
            }
        };
    }

    AlertDialog dialog(Context context) {
        var content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        int padding = Math.round(24 * context.getResources().getDisplayMetrics().density);
        content.setPadding(padding, 0, padding, padding / 2);
        var scroll = new ScrollView(context);
        scroll.addView(content);
        var summary = text(content, 18);
        var discoveryButton = new Button(context);
        var discoveryBody = disclosure(content, discoveryButton, R.string.tv_startup_discovery_details);
        var readyButton = new Button(context);
        var readyBody = disclosure(content, readyButton, R.string.tv_startup_ready_details);
        var dialog = new AlertDialog.Builder(context).setTitle(R.string.tv_startup_diagnostics)
                .setView(scroll).setPositiveButton(android.R.string.ok, (window, action) -> window.dismiss()).create();
        var refresh = new Runnable() {
            @Override public void run() {
                scroll.removeCallbacks(this);
                if (!dialog.isShowing()) return;
                var snapshot = discovery.snapshot(start + elapsed());
                update(summary, summary(context, snapshot));
                if (discoveryBody.isShown()) update(discoveryBody, discovery(context, snapshot));
                if (readyBody.isShown()) update(readyBody, ready(context, timing.snapshot()));
                scroll.postDelayed(this, 200);
            }
        };
        discoveryButton.setOnClickListener(view -> toggle(discoveryButton, discoveryBody, refresh));
        readyButton.setOnClickListener(view -> toggle(readyButton, readyBody, refresh));
        scroll.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
            @Override public void onViewAttachedToWindow(View view) { }
            @Override public void onViewDetachedFromWindow(View view) { scroll.removeCallbacks(refresh); }
        });
        dialog.setOnShowListener(window -> {
            discoveryButton.requestFocus();
            refresh.run();
        });
        return dialog;
    }

    private static TextView text(LinearLayout content, int size) {
        var view = new TextView(content.getContext());
        view.setTextSize(size);
        content.addView(view);
        return view;
    }

    private static TextView disclosure(LinearLayout parent, Button button, int label) {
        button.setText(label);
        button.setAllCaps(false);
        parent.addView(button);
        var body = text(parent, 16);
        setExpanded(button, body, false);
        return body;
    }

    private static void toggle(Button button, TextView body, Runnable refresh) {
        setExpanded(button, body, body.getVisibility() != View.VISIBLE);
        refresh.run();
    }

    private static void setExpanded(Button button, TextView body, boolean expanded) {
        body.setVisibility(expanded ? View.VISIBLE : View.GONE);
        if (Build.VERSION.SDK_INT >= 30) {
            button.setStateDescription(button.getContext().getString(expanded ? R.string.tv_startup_expanded : R.string.tv_startup_collapsed));
        }
    }

    private static void update(TextView view, CharSequence text) {
        if (!text.toString().contentEquals(view.getText())) view.setText(text);
    }

    private long elapsed() { return stopped >= 0 ? stopped : SystemClock.elapsedRealtime() - start; }

    private CharSequence summary(Context c, StreamDiscovery.Snapshot discovery) {
        long goal = autoplay ? clock : ready;
        boolean noPair = discovery.active == StreamDiscovery.Step.COMPATIBLE_TRACKS && discovery.counts != null
                && (discovery.counts.audio() == 0 || discovery.counts.video() == 0);
        int outcome = goal >= 0 ? (autoplay ? R.string.tv_startup_started : R.string.tv_startup_prepared)
                : failed ? (noPair ? R.string.tv_startup_no_pair : R.string.tv_startup_failed)
                : stopped >= 0 ? R.string.tv_startup_unconfirmed : R.string.tv_startup_starting;
        int pending = stopped < 0 && goal < 0 ? R.string.tv_startup_pending : R.string.tv_startup_unobserved;
        var out = new StringBuilder(c.getString(outcome));
        metric(out, c, R.string.tv_startup_elapsed, goal >= 0 ? goal : elapsed(), pending, 0);
        metric(out, c, R.string.tv_startup_resolved, resolved, pending, 0);
        metric(out, c, R.string.tv_startup_attached, attached, pending, 0);
        metric(out, c, R.string.tv_startup_ready, ready, pending, 0);
        metric(out, c, R.string.tv_startup_first_frame, frame, pending, 0);
        metric(out, c, R.string.tv_startup_clock, clock, autoplay ? pending : R.string.tv_startup_paused_clock, 0);
        return out;
    }

    private CharSequence discovery(Context c, StreamDiscovery.Snapshot snapshot) {
        var out = new StringBuilder();
        for (var stage : StreamDiscovery.Step.values()) {
            int label = switch (stage) {
                case STREAM_LIST -> R.string.tv_startup_stream_list;
                case COMPATIBLE_TRACKS -> R.string.tv_startup_tracks;
                case MEDIA_SOURCE -> R.string.tv_startup_source;
            };
            int status = stage != snapshot.active ? 0 : failed ? R.string.tv_startup_step_failed
                    : stopped < 0 ? R.string.tv_startup_active : R.string.tv_startup_interrupted;
            metric(out, c, label, snapshot.duration(stage), R.string.tv_startup_unobserved, status);
        }
        if (snapshot.counts != null) {
            out.append('\n').append(c.getString(R.string.tv_startup_inspected, snapshot.counts.inspected()));
            out.append('\n').append(c.getString(R.string.tv_startup_track_counts, snapshot.counts.video(), snapshot.counts.audio()));
        }
        return out;
    }

    private static CharSequence ready(Context c, PlayerReadyTiming.Snapshot snapshot) {
        var video = snapshot.video();
        var audio = snapshot.audio();
        var out = new StringBuilder(c.getString(R.string.tv_startup_from_attachment));
        int unobserved = R.string.tv_startup_unobserved;
        metric(out, c, R.string.tv_startup_video_byte, video.firstByte(), unobserved, 0);
        metric(out, c, R.string.tv_startup_video_range, video.complete(), unobserved, 0);
        metric(out, c, R.string.tv_startup_audio_byte, audio.firstByte(), unobserved, 0);
        metric(out, c, R.string.tv_startup_audio_range, audio.complete(), unobserved, 0);
        metric(out, c, R.string.tv_startup_video_decoder, snapshot.videoDecoder(), unobserved, 0);
        metric(out, c, R.string.tv_startup_audio_decoder, snapshot.audioDecoder(), unobserved, 0);
        metric(out, c, R.string.tv_startup_buffering, snapshot.buffering(), unobserved, snapshot.ready() ? 0
                : snapshot.bufferingActive() ? R.string.tv_startup_active : R.string.tv_startup_interrupted);
        if (video.retries() >= 0) row(out, c, R.string.tv_startup_video_retries, c.getString(R.string.tv_startup_count, video.retries()));
        if (audio.retries() >= 0) row(out, c, R.string.tv_startup_audio_retries, c.getString(R.string.tv_startup_count, audio.retries()));
        if (video.retryWait() >= 0) metric(out, c, R.string.tv_startup_video_retry_wait, video.retryWait(), unobserved, 0);
        if (audio.retryWait() >= 0) metric(out, c, R.string.tv_startup_audio_retry_wait, audio.retryWait(), unobserved, 0);
        rangeFailure(out, c, R.string.tv_startup_video_failure, video.firstFailure());
        rangeFailure(out, c, R.string.tv_startup_audio_failure, audio.firstFailure());
        if (!java.util.Objects.equals(video.firstFailure(), video.latestFailure()))
            rangeFailure(out, c, R.string.tv_startup_video_latest_failure, video.latestFailure());
        if (!java.util.Objects.equals(audio.firstFailure(), audio.latestFailure()))
            rangeFailure(out, c, R.string.tv_startup_audio_latest_failure, audio.latestFailure());
        return out;
    }

    private static void rangeFailure(StringBuilder out, Context c, int label, PlayerReadyTiming.Failure failure) {
        if (failure == null) return;
        int kind = switch (failure.kind()) {
            case EXPIRED -> R.string.tv_startup_range_expired;
            case HTTP -> R.string.tv_startup_range_http;
            case REDIRECT -> R.string.tv_startup_range_redirect;
            case RESPONSE_HEADERS -> R.string.tv_startup_range_headers;
            case BYTE_RANGE -> R.string.tv_startup_range_interval;
            case BODY_LENGTH -> R.string.tv_startup_range_length;
            case DNS -> R.string.tv_startup_range_dns;
            case TIMEOUT -> R.string.tv_startup_range_timeout;
            case TLS -> R.string.tv_startup_range_tls;
            case CONNECT -> R.string.tv_startup_range_connect;
            case REQUEST_IO -> R.string.tv_startup_range_request;
            case BODY_IO -> R.string.tv_startup_range_body;
        };
        String category = c.getString(kind);
        row(out, c, label, failure.status() == 0 ? category : c.getString(R.string.tv_startup_qualified,
                category, c.getString(R.string.tv_startup_count, failure.status())));
    }

    private static void metric(StringBuilder out, Context c, int label, long millis, int absent, int status) {
        String value = millis < 0 ? c.getString(absent) : c.getString(R.string.tv_startup_millis, millis);
        if (millis >= 0 && status != 0) value = c.getString(R.string.tv_startup_qualified, value, c.getString(status));
        row(out, c, label, value);
    }

    private static void row(StringBuilder out, Context c, int label, String value) {
        if (out.length() != 0) out.append('\n');
        out.append(c.getString(R.string.tv_startup_row, c.getString(label), value));
    }
}
