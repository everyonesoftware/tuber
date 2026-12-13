package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.view.KeyEvent;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.annotation.OptIn;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.ui.PlayerView;
import com.everyonesoftware.tuber.tv.R;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

/** TV presentation of the same credential-free playback source used by the phone. */
@OptIn(markerClass = UnstableApi.class)
public final class TvPlaybackActivity extends Activity {
    private static final String VIDEO_ID = "video-id", TITLE = "video-title", CHANNEL = "video-channel";
    static PublicVideoSource.Resolver resolverForTest;
    private final ExecutorService resolverWorker = Executors.newSingleThreadExecutor();
    private String videoId;
    private PlayerView video;
    private Button close, retry, external;
    private TextView status;
    private ExoPlayer player;
    private PublicVideoSource.Attempt attempt;
    private Future<?> resolving;
    private boolean failed, startedBefore;
    private long position;

    static void open(Activity host, YouTubeAuth.Video video) {
        if (!HistoryResults.isVideoId(video.videoId())) return;
        host.startActivity(new Intent(host, TvPlaybackActivity.class)
                .putExtra(VIDEO_ID, video.videoId()).putExtra(TITLE, video.title()).putExtra(CHANNEL, video.channel()));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        videoId = getIntent().getStringExtra(VIDEO_ID);
        if (!HistoryResults.isVideoId(videoId)) { finish(); return; }
        var root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.BLACK);
        root.setPadding(dp(24), dp(12), dp(24), dp(12));
        video = new PlayerView(this);
        video.setId(R.id.tv_player);
        video.setFocusable(true);
        video.setContentDescription(getIntent().getStringExtra(TITLE));
        root.addView(video, new LinearLayout.LayoutParams(-1, 0, 1));
        var title = new TextView(this);
        title.setText(getIntent().getStringExtra(TITLE));
        title.setTextSize(22);
        title.setMaxLines(2);
        root.addView(title);
        var channel = new TextView(this);
        channel.setText(getIntent().getStringExtra(CHANNEL));
        channel.setMaxLines(1);
        root.addView(channel);
        status = new TextView(this);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        root.addView(status);
        var actions = new LinearLayout(this);
        close = button(actions, R.string.playback_close, this::finish);
        retry = button(actions, R.string.playback_retry, () -> start(true));
        external = button(actions, R.string.open_youtube, this::openExternal);
        root.addView(actions);
        setContentView(root);
        hideBars();
        close.requestFocus();
    }

    @Override protected void onStart() {
        super.onStart();
        if (video != null && !failed) {
            start(!startedBefore);
            startedBefore = true;
        }
    }

    @Override protected void onStop() {
        if (player != null) {
            position = player.getPlaybackState() == Player.STATE_ENDED ? 0 : player.getCurrentPosition();
        }
        retire();
        super.onStop();
    }

    @Override protected void onDestroy() {
        retire();
        resolverWorker.shutdownNow();
        super.onDestroy();
    }

    private void start(boolean autoplay) {
        retire();
        failed = false;
        if (retry.hasFocus() || external.hasFocus()) close.requestFocus();
        retry.setVisibility(View.GONE);
        external.setVisibility(View.GONE);
        status.setText(R.string.playback_loading);
        status.setVisibility(View.VISIBLE);
        var owner = new PublicVideoSource.Attempt();
        attempt = owner;
        PublicVideoSource.Resolver resolver = resolverForTest == null ? PublicVideoSource::resolve : resolverForTest;
        resolving = resolverWorker.submit(() -> {
            try {
                MediaSource source = resolver.resolve(videoId, owner);
                runOnUiThread(() -> attach(owner, source, autoplay));
            } catch (Exception unavailable) {
                runOnUiThread(() -> showFailure(owner));
            }
        });
    }

    private void attach(PublicVideoSource.Attempt owner, MediaSource source, boolean autoplay) {
        if (attempt != owner || isFinishing()) return;
        var next = new ExoPlayer.Builder(this).setSeekBackIncrementMs(5000).setSeekForwardIncrementMs(15000).build();
        player = next;
        next.addListener(new Player.Listener() {
            @Override public void onPlaybackStateChanged(int state) {
                if (attempt != owner) return;
                if (state == Player.STATE_READY || state == Player.STATE_ENDED) status.setVisibility(View.GONE);
            }
            @Override public void onIsPlayingChanged(boolean playing) {
                if (attempt == owner) video.setKeepScreenOn(playing);
            }
            @Override public void onPlayerError(PlaybackException error) { showFailure(owner); }
        });
        video.setPlayer(next);
        next.setAudioAttributes(AudioAttributes.DEFAULT, true);
        next.setMediaSource(source, position);
        next.setPlayWhenReady(autoplay);
        next.prepare();
    }

    private void showFailure(PublicVideoSource.Attempt owner) {
        if (attempt != owner || isFinishing()) return;
        retire();
        failed = true;
        status.setText(R.string.playback_failed);
        status.setVisibility(View.VISIBLE);
        retry.setVisibility(View.VISIBLE);
        external.setVisibility(View.VISIBLE);
        retry.requestFocus();
    }

    private void retire() {
        var retired = attempt;
        attempt = null;
        if (retired != null) retired.cancel();
        if (resolving != null) { resolving.cancel(true); resolving = null; }
        var detached = player;
        player = null;
        if (detached != null) {
            video.setKeepScreenOn(false);
            video.setPlayer(null);
            detached.release();
        }
    }

    private void openExternal() {
        try { startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse("https://www.youtube.com/watch?v=" + videoId))); }
        catch (ActivityNotFoundException missing) { status.setText(R.string.open_youtube_unavailable); }
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        if (player != null) {
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                        KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                        switch (event.getKeyCode()) {
                            case KeyEvent.KEYCODE_MEDIA_PLAY -> player.play();
                            case KeyEvent.KEYCODE_MEDIA_PAUSE -> player.pause();
                            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> player.setPlayWhenReady(!player.getPlayWhenReady());
                            case KeyEvent.KEYCODE_MEDIA_REWIND -> player.seekBack();
                            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> player.seekForward();
                        }
                    }
                    return true;
                }
            }
        }
        return super.dispatchKeyEvent(event);
    }

    @SuppressWarnings("deprecation")
    private void hideBars() {
        if (Build.VERSION.SDK_INT >= 30) {
            var controller = getWindow().getInsetsController();
            if (controller != null) controller.hide(WindowInsets.Type.systemBars());
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    private Button button(LinearLayout parent, int label, Runnable click) {
        var button = new Button(this);
        button.setText(label);
        button.setOnClickListener(v -> click.run());
        parent.addView(button);
        return button;
    }

    private int dp(int value) { return Math.round(getResources().getDisplayMetrics().density * value); }
}
