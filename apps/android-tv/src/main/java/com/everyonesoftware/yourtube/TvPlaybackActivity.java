package com.everyonesoftware.yourtube;

import com.everyonesoftware.tuber.tv.TvDiagnostics;
import com.everyonesoftware.tuber.tv.TvDiagnostics.Event;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ClipData;
import android.content.ClipDescription;
import android.content.ClipboardManager;
import android.content.Intent;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.PersistableBundle;
import android.os.SystemClock;
import android.text.TextUtils;
import android.view.KeyEvent;
import android.view.Gravity;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.FrameLayout;

import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.annotation.OptIn;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.C;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.PlaybackParameters;
import androidx.media3.common.Player;
import androidx.media3.common.TrackGroup;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.ui.DefaultTimeBar;
import androidx.media3.ui.PlayerView;
import androidx.media3.ui.TimeBar;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import com.everyonesoftware.tuber.tv.R;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.TreeMap;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.function.IntConsumer;

/** TV presentation of the same credential-free playback source used by the phone. */
@OptIn(markerClass = UnstableApi.class)
public final class TvPlaybackActivity extends Activity {
    private static final String VIDEO_ID = "video-id", TITLE = "video-title", CHANNEL = "video-channel";
    private static final String PUBLISHED_AGE = "video-published-age", PUBLISHED_DATE = "video-published-date";
    private static final String VISIT = "playback-visit";
    private static final int MAX_SAVED_POSITIONS = 256;
    // Main thread only. The selection is an epoch: switching away and back never revives old clocks.
    private static final LinkedHashMap<String, Long> savedPositions = new LinkedHashMap<>(16, .75f, true);
    private static TvAccounts.Selection savedSelection;
    private static ResumeVisit pendingVisit;
    private record ResumeVisit(String nonce, String videoId, TvAccounts.Selection selection, TvAccounts accounts,
                               long position, int percent) { }
    private static final float[] SPEEDS = {.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
    static PublicVideoSource.Resolver resolverForTest;
    private final ExecutorService resolverWorker = Executors.newSingleThreadExecutor();
    private String videoId;
    private PlayerView video;
    private FrameLayout stage;
    private LinearLayout playerActions, playerCorner, startupActions;
    private View progress, playPause;
    private TvPlayerButton dockPlay;
    private TvSeekPreview seekPreview;
    private TvStoryboardProvider storyboards;
    private static final int CONTROLLER_TIMEOUT_MS = 3300;
    private Button close, retry, external, speed, quality, captions, chapters, information, diagnostics;
    private AlertDialog startupDialog;
    private TvStartupDiagnostics startup;
    private TvPlaybackLike likePlayback;
    private Button like;
    private TvPlaybackPlaylists playlists;
    private Button save;
    private Button subscribe, share;
    private TvPlaybackSubscribe subscription;
    private TvPlaybackCaptions captionPlayback;
    private TvSponsorBlockPlayback sponsorPlayback;
    private Button sponsorAction;
    private int sponsorLabel;
    private AlertDialog options;
    private TextView status;
    private TextView actionLabel;
    private ExoPlayer player;
    private PublicVideoSource.Attempt attempt;
    private Future<?> resolving;
    private boolean failed, startedBefore, initialFocusAssigned;
    private int controllerWakeKey = KeyEvent.KEYCODE_UNKNOWN;
    private ResumeVisit resumeVisit;
    private boolean resumeOnReady;
    private TvNativeHistory historyReporting;
    private boolean closingHistory;
    private long position;
    private float playbackSpeed = 1f;
    private int manualVideoHeight;

    /** Called by the launcher on delivery of a committed directory, not during foreground checks. */
    public static void updateResumeSelection(TvAccounts.Selection selection) {
        if (selection != savedSelection) {
            savedPositions.clear();
            pendingVisit = null;
            savedSelection = selection;
        }
    }

    static void open(Activity host, YouTubeAuth.Video video) {
        TvDiagnostics.record(Event.PLAY_OPEN);
        if (!HistoryResults.isVideoId(video.videoId())) return;
        var launcher = host instanceof LivingRoomActivity room ? room : null;
        var selection = launcher == null ? null : launcher.playbackSelection();
        pendingVisit = null;
        if (selection != null && selection == savedSelection) {
            var checkpoint = savedPositions.get(video.videoId());
            Integer percent = video.percentWatched();
            int fallback = checkpoint == null && percent != null && percent > 0 && percent < 100 ? percent : 0;
            pendingVisit = new ResumeVisit(UUID.randomUUID().toString(), video.videoId(), selection, launcher.playbackAccounts(),
                    checkpoint == null ? 0 : checkpoint, fallback);
        }
        // Only an opaque one-shot handoff crosses the Activity boundary, not identity or progress.
        host.startActivity(new Intent(host, TvPlaybackActivity.class)
                .putExtra(VIDEO_ID, video.videoId()).putExtra(TITLE, video.title()).putExtra(CHANNEL, video.channel())
                .putExtra(PUBLISHED_AGE, video.publishedAge())
                .putExtra(VISIT, pendingVisit == null ? null : pendingVisit.nonce())
                .putExtra(PUBLISHED_DATE, video.publishedDate() == null ? null : video.publishedDate().toString()));
    }

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        videoId = getIntent().getStringExtra(VIDEO_ID);
        if (!HistoryResults.isVideoId(videoId)) { finish(); return; }
        var visit = pendingVisit;
        if (visit != null && visit.nonce().equals(getIntent().getStringExtra(VISIT))) {
            pendingVisit = null;
            if (visit.videoId().equals(videoId) && visit.selection().isCurrent()) {
                resumeVisit = visit;
                var policy = TvHistoryPolicy.from(this);
                if (policy.enabled(true)) historyReporting = new TvNativeHistory(policy, visit.accounts(), visit.selection(), videoId);
                resumeOnReady = visit.position() > 0 || visit.percent() > 0;
            }
        }
        stage = new FrameLayout(this);
        stage.setBackgroundColor(Color.BLACK);
        video = (PlayerView) getLayoutInflater().inflate(R.layout.tv_fullscreen_player, stage, false);
        video.setContentDescription(getIntent().getStringExtra(TITLE));
        stage.addView(video, new FrameLayout.LayoutParams(-1, -1));
        progress = video.findViewById(androidx.media3.ui.R.id.exo_progress);
        seekPreview = new TvSeekPreview(stage, progress, 0xffffc19c, dp(8));
        progress.setOnFocusChangeListener((view, focused) -> { if (!focused) seekPreview.hide(); });
        playPause = video.findViewById(androidx.media3.ui.R.id.exo_play_pause);
        playPause.setFocusableInTouchMode(true);
        var dock = video.findViewById(R.id.tv_player_dock);
        dock.setBackground(new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{0, 0xf50c080d}));
        playerActions = video.findViewById(R.id.tv_player_actions);
        playerCorner = video.findViewById(R.id.tv_player_corner);
        for (int id : new int[]{androidx.media3.ui.R.id.exo_rew_with_amount, androidx.media3.ui.R.id.exo_ffwd_with_amount,
                androidx.media3.ui.R.id.exo_play_pause}) {
            var control = video.findViewById(id);
            if (control != null) {
                control.setBackground(TvPlayerButton.background(this, true));
                control.setNextFocusDownId(progress.getId());
            }
        }
        var markers = progress instanceof DefaultTimeBar timeBar ? new TvSponsorBlockMarkers(timeBar) : null;
        sponsorPlayback = new TvSponsorBlockPlayback(new TvSponsorBlockSettings(this), this::showSponsorAction, markers);
        sponsorAction = new Button(this);
        sponsorAction.setId(R.id.tv_sponsor_block_action);
        sponsorAction.setFocusable(true);
        sponsorAction.setAllCaps(false);
        sponsorAction.setTextColor(Color.WHITE);
        sponsorAction.setElevation(dp(2));
        sponsorAction.setMinHeight(dp(48));
        sponsorAction.setPadding(dp(18), 0, dp(18), 0);
        sponsorAction.setVisibility(View.GONE);
        var actionBackground = new StateListDrawable();
        actionBackground.addState(new int[]{android.R.attr.state_focused}, sponsorShape(0xff3b4b35, 0xffc8df9f));
        actionBackground.addState(new int[]{}, sponsorShape(0xe6222920, 0xff798174));
        sponsorAction.setBackground(actionBackground);
        sponsorAction.setOnClickListener(v -> sponsorPlayback.activate());
        var sponsorLayout = new FrameLayout.LayoutParams(-2, -2, Gravity.TOP | Gravity.START);
        sponsorLayout.topMargin = dp(12);
        sponsorLayout.setMarginEnd(dp(12));
        stage.addView(sponsorAction, sponsorLayout);
        if (progress instanceof TimeBar timeBar) {
            timeBar.addListener(new TimeBar.OnScrubListener() {
                @Override public void onScrubStart(TimeBar bar, long position) {
                    sponsorPlayback.scrubbing(true);
                    showSeekPreview(position);
                }
                @Override public void onScrubMove(TimeBar bar, long position) { showSeekPreview(position); }
                @Override public void onScrubStop(TimeBar bar, long position, boolean canceled) {
                    sponsorPlayback.scrubbing(false);
                    if (canceled) seekPreview.hide();
                }
            });
        }
        stage.<TextView>findViewById(R.id.tv_player_title).setText(getIntent().getStringExtra(TITLE));
        stage.<TextView>findViewById(R.id.tv_player_channel).setText(getIntent().getStringExtra(CHANNEL));
        status = new TextView(this);
        status.setTextColor(Color.WHITE);
        status.setGravity(Gravity.CENTER);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        stage.addView(status, new FrameLayout.LayoutParams(-1, -2, Gravity.CENTER));
        startupActions = new LinearLayout(this);
        startupActions.setGravity(Gravity.CENTER);
        startupActions.setBackgroundColor(0xe0221722);
        var startupLayout = new FrameLayout.LayoutParams(-1, -2, Gravity.BOTTOM);
        stage.addView(startupActions, startupLayout);
        close = button(startupActions, R.string.playback_close, this::finish);
        close.setFocusableInTouchMode(true);
        sponsorAction.setNextFocusDownId(close.getId());
        speed = iconButton(playerActions, R.string.tv_playback_speed, R.drawable.tv_transport_speed, this::chooseSpeed);
        speed.setVisibility(View.GONE);
        quality = iconButton(playerActions, R.string.tv_playback_quality, R.drawable.tv_transport_quality, this::chooseQuality);
        quality.setVisibility(View.GONE);
        captions = iconButton(playerActions, R.string.tv_captions, R.drawable.tv_transport_captions, this::chooseCaptions);
        captions.setVisibility(View.GONE);
        chapters = iconButton(playerCorner, R.string.tv_playback_chapters, R.drawable.tv_transport_chapters, this::chooseChapters);
        chapters.setVisibility(View.GONE);
        information = iconButton(startupActions, R.string.tv_playback_information, R.drawable.tv_transport_info, this::showInformation);
        information.setVisibility(View.GONE);
        captionPlayback = new TvPlaybackCaptions(stage, captions);
        retry = button(startupActions, R.string.playback_retry, () -> {
            TvDiagnostics.record(Event.PLAY_RETRY);
            position = 0;
            resumeOnReady = false;
            start(true);
        });
        external = button(startupActions, R.string.open_youtube, this::openExternal);
        diagnostics = iconButton(startupActions, R.string.tv_startup_diagnostics, R.drawable.tv_transport_diagnostics, this::showStartup);
        like = iconButton(playerActions, R.string.tv_playback_like, R.drawable.tv_transport_like, () -> {
            if (likePlayback != null && startupDialog == null && options == null) likePlayback.show();
        });
        if (resumeVisit == null) like.setVisibility(View.GONE);
        else likePlayback = new TvPlaybackLike(this, like, videoId, resumeVisit.selection(), this::wirePlayerActionFocus);
        save = iconButton(playerActions, R.string.tv_save_to_playlist, R.drawable.tv_transport_save, () -> {
            if (playlists != null && startupDialog == null && options == null) playlists.show();
        });
        if (resumeVisit == null) save.setVisibility(View.GONE);
        else playlists = new TvPlaybackPlaylists(this, save, videoId, resumeVisit.selection(), this::wirePlayerActionFocus);
        subscribe = iconButton(playerActions, R.string.tv_playback_subscribe, R.drawable.tv_transport_subscribe, () -> {
            if (subscription != null && startupDialog == null && options == null) subscription.activate();
        });
        subscribe.setVisibility(View.GONE);
        if (resumeVisit != null) subscription = new TvPlaybackSubscribe(this, subscribe, videoId,
                resumeVisit.accounts(), resumeVisit.selection(), this::wirePlayerActionFocus);
        share = iconButton(playerActions, R.string.tv_playback_share, R.drawable.tv_transport_share, this::showShare);
        playerActions.removeView(like);
        playerActions.removeView(save);
        playerActions.addView(like, 0);
        playerActions.addView(save, 1);
        dockPlay = iconButton((LinearLayout) video.findViewById(R.id.tv_player_row), R.string.tv_player_play, R.drawable.tv_transport_play, this::togglePlayback);
        var row = (LinearLayout) dockPlay.getParent();
        row.removeView(dockPlay);
        row.addView(dockPlay, 0);
        dockPlay.setId(R.id.tv_player_dock_play);
        dockPlay.setNextFocusUpId(progress.getId());
        actionLabel = new TextView(this);
        actionLabel.setTextColor(Color.WHITE);
        actionLabel.setTextSize(13);
        actionLabel.setSingleLine(true);
        actionLabel.setEllipsize(TextUtils.TruncateAt.END);
        actionLabel.setMaxWidth(dp(270));
        actionLabel.setPadding(dp(10), dp(4), dp(10), dp(4));
        actionLabel.setBackgroundColor(0xe5221722);
        actionLabel.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        actionLabel.setVisibility(View.GONE);
        var labelPosition = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.END);
        labelPosition.bottomMargin = dp(98);
        labelPosition.setMarginEnd(dp(34));
        stage.addView(actionLabel, labelPosition);
        stage.getViewTreeObserver().addOnGlobalFocusChangeListener((oldFocus, newFocus) -> refreshActionLabel());
        video.setControllerVisibilityListener((PlayerView.ControllerVisibilityListener) visibility -> {
            if (captionPlayback != null) captionPlayback.setControlsVisible(visibility == View.VISIBLE);
            if (visibility != View.VISIBLE) {
                seekPreview.hide();
                if (stage.getFocusedChild() == video) video.requestFocus();
            }
        });
        setContentView(stage);
        hideBars();
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (video != null && video.isControllerFullyVisible()) video.setControllerShowTimeoutMs(hasFocus ? CONTROLLER_TIMEOUT_MS : 0);
        if (hasFocus && likePlayback != null) likePlayback.refreshAvailability();
        if (hasFocus && playlists != null) playlists.refreshAvailability();
        if (hasFocus && subscription != null) subscription.refreshAvailability();
        if (hasFocus && !initialFocusAssigned && close != null) {
            initialFocusAssigned = true;
            if (startupActions.getVisibility() == View.VISIBLE) (failed ? retry : close).requestFocus();
            else revealPlayback();
        }
    }

    @Override protected void onStart() {
        super.onStart();
        if (video != null && !failed) {
            start(!startedBefore);
            startedBefore = true;
        } else if (failed) {
            information.setVisibility(View.VISIBLE);
            if (likePlayback != null) likePlayback.setAvailable(true);
            if (playlists != null) playlists.setAvailable(true);
            wirePlayerActionFocus();
        }
    }

    @Override protected void onResume() {
        super.onResume();
        if (historyReporting != null && !closingHistory) historyReporting.foreground(true);
    }

    @Override protected void onPause() {
        if (historyReporting != null) historyReporting.foreground(false);
        if (likePlayback != null) likePlayback.close();
        if (playlists != null) playlists.close();
        // Finishing pauses this Activity before the launcher can open another visit.
        if (subscription != null) subscription.close();
        if (isFinishing()) rememberPosition();
        super.onPause();
    }

    @Override public void onBackPressed() { finish(); }

    @Override public void finish() {
        if (closingHistory) return;
        if (likePlayback != null) likePlayback.close();
        if (playlists != null) playlists.close();
        if (subscription != null) subscription.close();
        if (historyReporting == null) { super.finish(); return; }
        closingHistory = true;
        rememberPosition();
        dismissStartup();
        // Set History's admission boundary before detaching; only acknowledged progress may drain.
        historyReporting.close(this::retire, () -> super.finish());
    }

    @Override protected void onStop() {
        if (!isFinishing() && player != null) {
            rememberPosition();
            position = player.getPlaybackState() == Player.STATE_ENDED ? 0 : player.getCurrentPosition();
        }
        dismissStartup();
        retire();
        if (!failed) startup = null;
        super.onStop();
    }

    @Override protected void onDestroy() {
        TvDiagnostics.record(Event.PLAY_CLOSE);
        if (historyReporting != null) historyReporting.retire();
        dismissStartup();
        retire();
        if (likePlayback != null) likePlayback.destroy();
        if (playlists != null) playlists.destroy();
        if (subscription != null) subscription.destroy();
        startup = null;
        resolverWorker.shutdownNow();
        super.onDestroy();
    }

    private void rememberPosition() {
        if (!ownsResume() || player == null || resumeOnReady || player.getPlayerError() != null) return;
        long duration = player.getDuration(), clock = player.getCurrentPosition();
        if (duration <= 0) return;
        int state = player.getPlaybackState();
        if (state == Player.STATE_ENDED) clock = 0;
        else if (state != Player.STATE_READY || clock < 0 || clock >= duration) return;
        savedPositions.put(videoId, clock);
        if (savedPositions.size() > MAX_SAVED_POSITIONS) savedPositions.remove(savedPositions.keySet().iterator().next());
    }

    private boolean ownsResume() {
        return resumeVisit != null && savedSelection == resumeVisit.selection() && resumeVisit.selection().isCurrent();
    }

    private void start(boolean autoplay) {
        dismissStartup();
        retire();
        failed = false;
        if (retry.hasFocus() || external.hasFocus()) close.requestFocus();
        retry.setVisibility(View.GONE);
        external.setVisibility(View.GONE);
        wirePlayerActionFocus();
        status.setText(R.string.playback_loading);
        status.setVisibility(View.VISIBLE);
        storyboards = new TvStoryboardProvider(videoId);
        var provider = storyboards;
        var owner = new PublicVideoSource.Attempt(new PlayerReadyTiming(SystemClock::elapsedRealtime), provider::acceptPlayerResponse);
        startup = new TvStartupDiagnostics(owner.discovery, owner.readyTiming, autoplay);
        attempt = owner;
        PublicVideoSource.Resolver resolver = resolverForTest == null ? PublicVideoSource::resolve : resolverForTest;
        resolving = resolverWorker.submit(() -> {
            try {
                MediaSource source = resolver.resolve(videoId, owner);
                runOnUiThread(() -> attach(owner, source, autoplay));
            } catch (Exception unavailable) {
                runOnUiThread(() -> {
                    if (attempt == owner && !isFinishing()) TvDiagnostics.record(Event.PLAY_RESOLVE_ERROR);
                    showFailure(owner);
                });
            }
        });
    }

    private void attach(PublicVideoSource.Attempt owner, MediaSource source, boolean autoplay) {
        if (attempt != owner || isFinishing()) return;
        TvDiagnostics.record(Event.PLAY_RESOLVED);
        var observations = startup;
        observations.resolved();
        if (resumeVisit != null && !ownsResume()) {
            position = 0;
            resumeOnReady = false;
        }
        var next = new ExoPlayer.Builder(this).setSeekBackIncrementMs(5000).setSeekForwardIncrementMs(15000).build();
        player = next;
        var provider = storyboards;
        seekPreview.bind((position, done) -> {
            var frame = provider.frameAt(position);
            return provider.load(frame, jpeg -> done.accept(decodeStoryboard(frame, jpeg)));
        });
        if (historyReporting != null) historyReporting.bind(next);
        information.setVisibility(View.VISIBLE);
        wirePlayerActionFocus();
        captionPlayback.attach(next, owner.captions());
        next.setPlaybackSpeed(playbackSpeed);
        next.addAnalyticsListener(observations.analytics());
        if (historyReporting != null) next.addAnalyticsListener(new androidx.media3.exoplayer.analytics.AnalyticsListener() {
            // Media3 1.8 calls this before masking a seek, including controller and SponsorBlock commands.
            @SuppressWarnings("deprecation")
            @Override public void onSeekStarted(EventTime eventTime) {
                if (attempt == owner) historyReporting.seekStarted(next);
            }
        });
        next.addListener(new Player.Listener() {
            private boolean restoreManualQuality = manualVideoHeight > 0;
            private boolean restoreControllerAutoShow = !autoplay;

            @Override public void onPlaybackStateChanged(int state) {
                if (attempt != owner) return;
                switch (state) {
                    case Player.STATE_BUFFERING -> TvDiagnostics.record(Event.PLAY_BUFFERING);
                    case Player.STATE_READY -> TvDiagnostics.record(Event.PLAY_READY);
                    case Player.STATE_ENDED -> TvDiagnostics.record(Event.PLAY_ENDED);
                }
                observations.state(state);
                if (resumeOnReady && (state == Player.STATE_READY || state == Player.STATE_ENDED)) {
                    resumeOnReady = false;
                    if (state == Player.STATE_READY && ownsResume() && next.isCurrentMediaItemSeekable()) {
                        long duration = next.getDuration();
                        long target = resumeVisit.percent() > 0 ? (long) (duration * (resumeVisit.percent() / 100.0))
                                : resumeVisit.position();
                        if (target > 0 && target < duration) {
                            next.seekTo(target);
                        }
                    }
                    if (attempt != owner || isFinishing()) return;
                    video.setUseController(true);
                    if (state == Player.STATE_READY) next.setPlayWhenReady(autoplay);
                }
                if (state == Player.STATE_ENDED && !isFinishing()) rememberPosition();
                if (state == Player.STATE_READY || state == Player.STATE_ENDED) {
                    status.setVisibility(View.GONE);
                    var enteringPlayer = startupActions.getVisibility() == View.VISIBLE;
                    if (enteringPlayer) showPlaybackActions();
                    if (likePlayback != null) likePlayback.setAvailable(true);
                    if (playlists != null) playlists.setAvailable(true);
                    if (subscription != null) subscription.setAvailable(true);
                    updateSpeed(next.getPlaybackParameters().speed);
                    speed.setVisibility(View.VISIBLE);
                    if (captionPlayback.hasTracks()) captions.setVisibility(View.VISIBLE);
                    updateQuality(next);
                    if (enteringPlayer) {
                        if (autoplay) revealPlayback();
                        else video.requestFocus(); // Foreground replacement stays paused until remote input.
                    }
                }
            }
            @Override public void onPlaybackParametersChanged(PlaybackParameters parameters) {
                if (attempt != owner) return;
                if (playbackSpeed != parameters.speed) TvDiagnostics.record(Event.PLAY_SPEED);
                if (historyReporting != null) historyReporting.discontinuity();
                playbackSpeed = parameters.speed;
                updateSpeed(playbackSpeed);
            }
            @Override public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
                if (attempt == owner) {
                    TvDiagnostics.record(playWhenReady ? Event.PLAY_RESUME : Event.PLAY_PAUSE);
                    dockPlay.setText(playWhenReady ? R.string.tv_player_pause : R.string.tv_player_play);
                    dockPlay.setIcon(playWhenReady ? R.drawable.tv_transport_pause : R.drawable.tv_transport_play);
                }
                if (attempt == owner && !playWhenReady && historyReporting != null) historyReporting.checkpoint();
                if (attempt != owner || !restoreControllerAutoShow || !playWhenReady) return;
                restoreControllerAutoShow = false;
                video.setControllerAutoShow(true);
            }
            @Override public void onTracksChanged(Tracks tracks) {
                if (attempt != owner) return;
                if (restoreManualQuality && !tracks.isEmpty()) {
                    restoreManualQuality = false;
                    // Track groups belong to this player. Only the height survives replacement.
                    var choice = supportedVideoHeights(next).stream()
                            .filter(candidate -> candidate.height() == manualVideoHeight).findFirst().orElse(null);
                    applyVideoChoice(next, choice);
                }
                updateQuality(next);
            }
            @Override public void onTrackSelectionParametersChanged(TrackSelectionParameters parameters) {
                if (attempt == owner) updateQuality(next);
            }
            @Override public void onIsPlayingChanged(boolean playing) {
                if (attempt == owner) {
                    if (historyReporting != null) historyReporting.discontinuity();
                    video.setKeepScreenOn(playing);
                    observations.resetClock(playing ? next : null);
                }
            }
            @Override public void onPositionDiscontinuity(Player.PositionInfo oldPosition, Player.PositionInfo newPosition,
                    int reason) {
                if (attempt == owner) {
                    if (reason == Player.DISCONTINUITY_REASON_SEEK) TvDiagnostics.record(Event.PLAY_SEEK);
                    observations.resetClock(next);
                    if (historyReporting != null) historyReporting.positionDiscontinuity(next, reason);
                    sponsorPlayback.onSeek(next, reason);
                }
            }
            @Override public void onRenderedFirstFrame() {
                if (attempt == owner) {
                    TvDiagnostics.record(Event.PLAY_FIRST_FRAME);
                    observations.rendered();
                }
            }
            @Override public void onEvents(Player current, Player.Events events) {
                if (attempt != owner) return;
                captionPlayback.update();
                if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_IS_PLAYING_CHANGED,
                        Player.EVENT_POSITION_DISCONTINUITY, Player.EVENT_AVAILABLE_COMMANDS_CHANGED,
                        Player.EVENT_TIMELINE_CHANGED)) sponsorPlayback.refresh();
                if (events.containsAny(Player.EVENT_PLAYBACK_STATE_CHANGED, Player.EVENT_TIMELINE_CHANGED,
                        Player.EVENT_AVAILABLE_COMMANDS_CHANGED)) updateChapters(next, owner);
            }
            @Override public void onPlayerError(PlaybackException error) {
                if (attempt == owner && !isFinishing()) TvDiagnostics.playerError(error.errorCode);
                showFailure(owner);
            }
        });
        // An automatic reveal on paused foreground return can take D-pad focus from Close.
        // Still allow explicit controller use; a new autoplay/Retry starts with normal behavior.
        video.setControllerAutoShow(autoplay);
        video.setUseController(!resumeOnReady);
        video.setPlayer(next);
        observations.attached();
        next.setAudioAttributes(AudioAttributes.DEFAULT, true);
        next.setMediaSource(source, position);
        sponsorPlayback.start(next, videoId, () -> attempt == owner && player == next && !isFinishing(),
                () -> !resumeOnReady);
        next.setPlayWhenReady(autoplay && !resumeOnReady);
        next.prepare();
    }

    private void chooseSpeed() {
        var owner = player;
        if (owner == null) return;
        var labels = new String[SPEEDS.length];
        int selected = -1;
        for (int i = 0; i < labels.length; i++) {
            labels[i] = speedLabel(SPEEDS[i]);
            if (owner.getPlaybackParameters().speed == SPEEDS[i]) selected = i;
        }
        showChoices(speed, owner, R.string.tv_playback_speed, labels, selected,
                index -> owner.setPlaybackSpeed(SPEEDS[index]));
    }

    private String speedLabel(float rate) {
        var format = NumberFormat.getNumberInstance();
        format.setMaximumFractionDigits(2);
        return getString(R.string.tv_playback_speed_choice, format.format(rate));
    }

    private void updateSpeed(float rate) {
        speed.setText(getString(R.string.tv_playback_speed_value, speedLabel(rate)));
    }

    private record VideoChoice(TrackGroup group, int index) {
        int height() { return group.getFormat(index).height; }
        boolean isOverriddenBy(TrackSelectionParameters parameters) {
            var override = parameters.overrides.get(group);
            return override != null && override.trackIndices.contains(index);
        }
    }

    private static ArrayList<VideoChoice> supportedVideoHeights(Player owner) {
        var heights = new TreeMap<Integer, VideoChoice>(Comparator.reverseOrder());
        var parameters = owner.getTrackSelectionParameters();
        for (var group : owner.getCurrentTracks().getGroups()) {
            if (group.getType() != C.TRACK_TYPE_VIDEO) continue;
            for (int i = 0; i < group.length; i++) {
                if (!group.isTrackSupported(i)) continue;
                var choice = new VideoChoice(group.getMediaTrackGroup(), i);
                int height = choice.height();
                if (height > 0 && (!heights.containsKey(height) || choice.isOverriddenBy(parameters))) {
                    heights.put(height, choice);
                }
            }
        }
        return new ArrayList<>(heights.values());
    }

    private void updateQuality(Player owner) {
        if (speed.getVisibility() != View.VISIBLE) return;
        var heights = supportedVideoHeights(owner);
        if (heights.isEmpty()) {
            if (quality.hasFocus()) speed.requestFocus();
            quality.setVisibility(View.GONE);
            wirePlayerActionFocus();
            return;
        }
        String selected = getString(R.string.tv_playback_quality_auto);
        for (var height : heights) {
            if (height.isOverriddenBy(owner.getTrackSelectionParameters())) {
                selected = getString(R.string.tv_playback_quality_height, height.height());
                break;
            }
        }
        quality.setText(getString(R.string.tv_playback_quality_value, selected));
        quality.setVisibility(View.VISIBLE);
        wirePlayerActionFocus();
    }

    private void wirePlayerActionFocus() {
        if (dockPlay == null) return;
        wireRow(startupActions, null);
        wireRow(playerActions, dockPlay);
        wireRow(playerCorner, null);
        progress.setNextFocusDownId(dockPlay.getId());
        dockPlay.setNextFocusLeftId(dockPlay.getId());
        View corner = firstVisible(playerCorner);
        playPause.setNextFocusUpId(sponsorAction.isShown() ? sponsorAction.getId() : corner == null ? playPause.getId() : corner.getId());
        for (int i = 0; i < playerCorner.getChildCount(); i++) playerCorner.getChildAt(i).setNextFocusDownId(playPause.getId());
        refreshActionLabel();
    }

    private void refreshActionLabel() {
        if (actionLabel == null) return;
        if (getCurrentFocus() instanceof TvPlayerButton action && action.isShown()) {
            actionLabel.setText(action.getText());
            actionLabel.setVisibility(View.VISIBLE);
        } else actionLabel.setVisibility(View.GONE);
    }

    private static View firstVisible(LinearLayout row) {
        for (int i = 0; i < row.getChildCount(); i++) {
            var child = row.getChildAt(i);
            if (child.getVisibility() == View.VISIBLE) return child;
        }
        return null;
    }

    private void wireRow(LinearLayout row, View previous) {
        for (int i = 0; i < row.getChildCount(); i++) {
            var action = row.getChildAt(i);
            if (action.getVisibility() != View.VISIBLE || !action.isFocusable()) continue;
            action.setNextFocusLeftId(previous == null ? action.getId() : previous.getId());
            if (previous != null) previous.setNextFocusRightId(action.getId());
            if (row == playerActions) action.setNextFocusUpId(progress.getId());
            previous = action;
        }
        if (previous != null) previous.setNextFocusRightId(previous.getId());
    }

    private static void moveAction(View action, LinearLayout destination) {
        if (action.getParent() == destination) return;
        var layout = action.getLayoutParams();
        ((LinearLayout) action.getParent()).removeView(action);
        destination.addView(action, layout);
    }

    private void showPlaybackActions() {
        moveAction(diagnostics, playerCorner);
        moveAction(information, playerCorner);
        moveAction(like, playerActions);
        moveAction(save, playerActions);
        // Preserve the phone's account-action order before speed and quality.
        var likeSize = like.getLayoutParams();
        var saveSize = save.getLayoutParams();
        var subscribeSize = subscribe.getLayoutParams();
        playerActions.removeView(like);
        playerActions.removeView(save);
        playerActions.removeView(subscribe);
        playerActions.addView(like, 0, likeSize);
        playerActions.addView(save, 1, saveSize);
        playerActions.addView(subscribe, 2, subscribeSize);
        startupActions.setVisibility(View.GONE);
    }

    private void showStartupActions() {
        startupActions.setVisibility(View.VISIBLE);
        moveAction(information, startupActions);
        moveAction(diagnostics, startupActions);
        moveAction(like, startupActions);
        moveAction(save, startupActions);
        wirePlayerActionFocus();
    }

    private void revealPlayback() {
        video.showController();
        if (!playPause.requestFocus()) playPause.post(() -> {
            if (video.isControllerFullyVisible() && !isFinishing() && (getCurrentFocus() == null || getCurrentFocus() == video))
                playPause.requestFocus();
        });
    }

    private void togglePlayback() {
        if (player == null || resumeOnReady) return;
        if (player.getPlaybackState() == Player.STATE_ENDED) player.seekToDefaultPosition();
        player.setPlayWhenReady(!player.getPlayWhenReady());
    }

    private void showSeekPreview(long target) {
        if (player != null && !resumeOnReady && video.isControllerFullyVisible()) seekPreview.show(target, player.getDuration());
    }

    private static Bitmap decodeStoryboard(TvStoryboardProvider.Frame frame, byte[] jpeg) {
        if (jpeg == null) return null;
        var sheet = BitmapFactory.decodeByteArray(jpeg, 0, jpeg.length);
        if (sheet == null) return null;
        try {
            if (frame.x() + frame.width() > sheet.getWidth() || frame.y() + frame.height() > sheet.getHeight()) return null;
            var tile = Bitmap.createBitmap(sheet, frame.x(), frame.y(), frame.width(), frame.height());
            if (tile == sheet) return tile.copy(Bitmap.Config.ARGB_8888, false);
            return tile;
        } finally { sheet.recycle(); }
    }

    private void showSponsorAction(int label) {
        if (sponsorLabel == label) return;
        sponsorLabel = label;
        if (label == 0) {
            if (sponsorAction.hasFocus()) revealPlayback();
            sponsorAction.setVisibility(View.GONE);
        } else {
            sponsorAction.setText(label);
            sponsorAction.setVisibility(View.VISIBLE);
            sponsorAction.setNextFocusDownId(playPause.getId());
        }
        wirePlayerActionFocus();
    }

    private GradientDrawable sponsorShape(int fill, int stroke) {
        var shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setStroke(dp(2), stroke);
        shape.setCornerRadius(dp(24));
        return shape;
    }

    private void updateChapters(Player current, PublicVideoSource.Attempt owner) {
        int visibility = speed.getVisibility() == View.VISIBLE && TvPlaybackChapters.canChoose(current, owner.chapters())
                ? View.VISIBLE : View.GONE;
        if (chapters.getVisibility() == visibility) return;
        if (visibility == View.GONE && chapters.hasFocus()) {
            var previous = findViewById(chapters.getNextFocusLeftId());
            if (previous == null || !previous.isShown() || !previous.requestFocus()) close.requestFocus();
        }
        chapters.setVisibility(visibility);
        wirePlayerActionFocus();
    }

    private void chooseChapters() {
        var owner = player;
        var source = attempt;
        if (owner == null || source == null || !chapters.isShown()) return;
        var choices = source.chapters();
        if (!TvPlaybackChapters.canChoose(owner, choices)) return;
        showChoices(chapters, owner, R.string.tv_playback_chapters, TvPlaybackChapters.labels(this, choices),
                TvPlaybackChapters.currentIndex(owner, choices), index -> {
                    if (attempt == source && TvPlaybackChapters.canChoose(owner, choices)) {
                        owner.seekTo(choices.get(index).startMs());
                    }
                });
    }

    private void chooseCaptions() {
        var owner = player;
        if (owner == null || !captionPlayback.hasTracks()) return;
        showChoices(captions, owner, captionPlayback.menuTitle(), captionPlayback.labels(),
                captionPlayback.selectedIndex(), captionPlayback::select);
    }

    private void showInformation() {
        if (options != null || isFinishing() || !information.isShown()) return;
        var card = getIntent();
        var owner = attempt;
        var details = new TvPlaybackInformation(this, card.getStringExtra(TITLE), card.getStringExtra(CHANNEL),
                card.getStringExtra(PUBLISHED_AGE), card.getStringExtra(PUBLISHED_DATE),
                owner == null ? null : owner.description());
        var dialog = details.dialog();
        var watchLink = HistoryResults.watchUri(videoId);
        if (watchLink != null) {
            dialog.setButton(AlertDialog.BUTTON_NEUTRAL, getText(R.string.tv_playback_copy_link), (window, which) -> {
                if (options == dialog && dialog.isShowing() && !isFinishing()) copyWatchLink(watchLink.toASCIIString());
            });
        }
        showOptions(information, player, dialog);
        details.focus();
        if (watchLink != null && dialog.getCurrentFocus() instanceof ScrollView description) {
            // Reach the action without using Up/Down, which still scroll the description.
            var copy = dialog.getButton(AlertDialog.BUTTON_NEUTRAL);
            if (description.getId() == View.NO_ID) description.setId(View.generateViewId());
            description.setNextFocusRightId(copy.getId());
            copy.setNextFocusLeftId(description.getId());
            copy.setNextFocusUpId(description.getId());
        }
    }

    private void copyWatchLink(String watchLink) {
        var clipboard = getSystemService(ClipboardManager.class);
        if (clipboard == null) return;
        var clip = ClipData.newPlainText(getText(R.string.tv_playback_copy_link), watchLink);
        if (Build.VERSION.SDK_INT >= 33) {
            // The watch link may identify an unlisted video; don't show it in a system preview.
            var extras = new PersistableBundle();
            extras.putBoolean(ClipDescription.EXTRA_IS_SENSITIVE, true);
            clip.getDescription().setExtras(extras);
        }
        clipboard.setPrimaryClip(clip);
    }

    private void showShare() {
        var owner = attempt;
        if (options != null || startupDialog != null || owner == null || !share.isShown()) return;
        var dialog = TvPlaybackShare.dialog(this, videoId, () -> attempt == owner, this::copyWatchLink);
        if (dialog != null) {
            showOptions(share, player, dialog);
            dialog.getButton(AlertDialog.BUTTON_NEGATIVE).requestFocus();
        }
    }

    private void chooseQuality() {
        var owner = player;
        if (owner == null) return;
        var heights = supportedVideoHeights(owner);
        if (heights.isEmpty()) return;
        var choices = new String[heights.size() + 1];
        choices[0] = getString(R.string.tv_playback_quality_auto);
        int selected = 0;
        for (int i = 0; i < heights.size(); i++) {
            var height = heights.get(i);
            choices[i + 1] = getString(R.string.tv_playback_quality_height, height.height());
            if (height.isOverriddenBy(owner.getTrackSelectionParameters())) selected = i + 1;
        }
        showChoices(quality, owner, R.string.tv_playback_quality, choices, selected, index -> {
            TvDiagnostics.record(Event.PLAY_QUALITY);
            if (index == 0) {
                applyVideoChoice(owner, null);
                return;
            }
            var chosen = heights.get(index - 1);
            for (var group : owner.getCurrentTracks().getGroups()) {
                if (!group.getMediaTrackGroup().equals(chosen.group()) || !group.isTrackSupported(chosen.index())) continue;
                applyVideoChoice(owner, new VideoChoice(group.getMediaTrackGroup(), chosen.index()));
                return;
            }
        });
    }

    private void applyVideoChoice(Player owner, VideoChoice choice) {
        var parameters = owner.getTrackSelectionParameters().buildUpon();
        manualVideoHeight = choice == null ? 0 : choice.height();
        if (choice == null) parameters.clearOverridesOfType(C.TRACK_TYPE_VIDEO);
        else parameters.setOverrideForType(new TrackSelectionOverride(choice.group(), choice.index()));
        owner.setTrackSelectionParameters(parameters.build());
    }

    private void showChoices(Button anchor, Player owner, int title, String[] choices, int selected,
                             IntConsumer choose) {
        if (options != null) return;
        var dialog = new AlertDialog.Builder(this).setTitle(title)
                .setSingleChoiceItems(choices, selected, (window, index) -> {
                    if (player == owner && !isFinishing()) choose.accept(index);
                    window.dismiss();
                }).create();
        showOptions(anchor, owner, dialog);
        var list = dialog.getListView();
        list.requestFocus();
        list.setSelection(Math.max(0, selected));
    }

    private void showOptions(Button anchor, Player owner, AlertDialog dialog) {
        options = dialog;
        dialog.setOnDismissListener(window -> {
            if (options != dialog) return;
            options = null;
            if (player == owner && !isFinishing() && anchor.isShown()) anchor.requestFocus();
        });
        dialog.show();
    }

    private void showFailure(PublicVideoSource.Attempt owner) {
        if (attempt != owner || isFinishing()) return;
        startup.stop(true);
        retire();
        failed = true;
        status.setText(R.string.playback_failed);
        status.setVisibility(View.VISIBLE);
        retry.setVisibility(View.VISIBLE);
        external.setVisibility(View.VISIBLE);
        information.setVisibility(View.VISIBLE);
        if (likePlayback != null) likePlayback.setAvailable(true);
        if (playlists != null) playlists.setAvailable(true);
        wirePlayerActionFocus();
        if (startupDialog == null) retry.requestFocus();
    }

    private void showStartup() {
        if (startup == null || startupDialog != null || options != null || isFinishing()) return;
        var observations = startup;
        var dialog = observations.dialog(this);
        startupDialog = dialog;
        dialog.setOnDismissListener(window -> {
            if (startupDialog != dialog) return;
            startupDialog = null;
            if (startup == observations && !isFinishing()) diagnostics.requestFocus();
        });
        dialog.show();
    }

    private void dismissStartup() {
        var dialog = startupDialog;
        startupDialog = null;
        if (dialog != null) dialog.dismiss();
    }

    private void retire() {
        if (seekPreview != null) seekPreview.bind(null);
        if (storyboards != null) { storyboards.retire(); storyboards = null; }
        if (subscription != null) subscription.setAvailable(false);
        if (historyReporting != null) historyReporting.bind(null);
        if (playlists != null) {
            if (save.hasFocus()) close.requestFocus();
            playlists.setAvailable(false);
        }
        if (likePlayback != null) {
            if (like.hasFocus()) close.requestFocus();
            likePlayback.setAvailable(false);
        }
        var retired = attempt;
        attempt = null;
        if (startup != null) startup.stop(false);
        if (sponsorPlayback != null) sponsorPlayback.retire();
        if (captionPlayback != null) captionPlayback.retire();
        if (retired != null) retired.cancel();
        if (resolving != null) { resolving.cancel(true); resolving = null; }
        var detached = player;
        player = null;
        if (options != null) {
            options.dismiss();
            options = null;
        }
        if (speed != null) {
            if (speed.hasFocus() || quality.hasFocus() || captions.hasFocus() || chapters.hasFocus()
                    || information.hasFocus()) close.requestFocus();
            speed.setVisibility(View.GONE);
            quality.setVisibility(View.GONE);
            captions.setVisibility(View.GONE);
            chapters.setVisibility(View.GONE);
            information.setVisibility(View.GONE);
            showStartupActions();
        }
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
            int code = event.getKeyCode();
            boolean ok = code == KeyEvent.KEYCODE_ENTER || code == KeyEvent.KEYCODE_NUMPAD_ENTER || code == KeyEvent.KEYCODE_DPAD_CENTER;
            boolean direction = code == KeyEvent.KEYCODE_DPAD_UP || code == KeyEvent.KEYCODE_DPAD_DOWN
                    || code == KeyEvent.KEYCODE_DPAD_LEFT || code == KeyEvent.KEYCODE_DPAD_RIGHT;
            if (controllerWakeKey == code && event.getAction() == KeyEvent.ACTION_UP) {
                controllerWakeKey = KeyEvent.KEYCODE_UNKNOWN;
                return true;
            }
            if (controllerWakeKey == code && event.getRepeatCount() > 0) return true;
            if (!resumeOnReady && startupActions.getVisibility() != View.VISIBLE && !video.isControllerFullyVisible() && (ok || direction)
                    && event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                controllerWakeKey = code;
                revealPlayback();
                return true;
            }
            if (seekPreview.dispatchToggle(event, !resumeOnReady && progress.hasFocus() && video.isControllerFullyVisible(), () -> {
                // DefaultTimeBar commits an in-flight key scrub on OK before we change playback state.
                var commit = new KeyEvent(event.getDownTime(), event.getEventTime(), KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_CENTER, 0);
                progress.dispatchKeyEvent(commit);
                togglePlayback();
                video.showController();
                progress.requestFocus();
            })) return true;
            if ((ok || direction) && video.isControllerFullyVisible()) video.showController();
            switch (event.getKeyCode()) {
                case KeyEvent.KEYCODE_MEDIA_PLAY, KeyEvent.KEYCODE_MEDIA_PAUSE, KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE,
                        KeyEvent.KEYCODE_MEDIA_REWIND, KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> {
                    if (resumeOnReady) return true;
                    if (event.getAction() == KeyEvent.ACTION_DOWN && event.getRepeatCount() == 0) {
                        var focused = getCurrentFocus();
                        switch (event.getKeyCode()) {
                            case KeyEvent.KEYCODE_MEDIA_PLAY -> player.play();
                            case KeyEvent.KEYCODE_MEDIA_PAUSE -> player.pause();
                            case KeyEvent.KEYCODE_MEDIA_PLAY_PAUSE -> player.setPlayWhenReady(!player.getPlayWhenReady());
                            case KeyEvent.KEYCODE_MEDIA_REWIND -> player.seekBack();
                            case KeyEvent.KEYCODE_MEDIA_FAST_FORWARD -> player.seekForward();
                        }
                        // Showing Media3's controller on pause can focus its transport button.
                        if (focused == progress || focused instanceof TvPlayerButton || focused == sponsorAction) {
                            focused.requestFocus();
                        } else if (event.getKeyCode() == KeyEvent.KEYCODE_MEDIA_PAUSE && startupActions.getVisibility() != View.VISIBLE) {
                            revealPlayback();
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
        button.setId(View.generateViewId());
        button.setFocusable(true);
        button.setText(label);
        button.setOnClickListener(v -> click.run());
        parent.addView(button);
        return button;
    }

    private TvPlayerButton iconButton(LinearLayout parent, int label, int icon, Runnable click) {
        var button = new TvPlayerButton(this, icon);
        button.setId(View.generateViewId());
        button.setText(label);
        button.setFocusable(true);
        button.setOnClickListener(v -> click.run());
        parent.addView(button, new LinearLayout.LayoutParams(dp(42), dp(44)));
        return button;
    }

    private int dp(int value) { return Math.round(getResources().getDisplayMetrics().density * value); }
}
