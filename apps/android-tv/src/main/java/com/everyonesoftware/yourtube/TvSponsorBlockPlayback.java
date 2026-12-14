package com.everyonesoftware.yourtube;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.annotation.OptIn;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import com.everyonesoftware.tuber.tv.R;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import java.util.function.IntConsumer;
import okhttp3.Call;

/** Main-thread state for one TV playback source; rendition changes keep the same owner. */
@OptIn(markerClass = UnstableApi.class)
final class TvSponsorBlockPlayback {
    private static final long SAMPLE_MS = 100, UNDO_MS = 5000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::sample;
    private final TvSponsorBlockSettings settings;
    private final IntConsumer showAction;
    private final TvSponsorBlockMarkers markers;
    private final Set<TvSponsorBlock.Segment> consumed = new HashSet<>();
    private Player player;
    private BooleanSupplier ownsSource, canUseTransport;
    private Call request;
    private List<TvSponsorBlock.Segment> segments = Collections.emptyList();
    private TvSponsorBlock.Segment prompt, undo;
    private long undoPosition, undoUntil, pendingSkipEnd = -1;
    private boolean sponsorSeeking, scrubbing;

    TvSponsorBlockPlayback(TvSponsorBlockSettings settings, IntConsumer showAction, TvSponsorBlockMarkers markers) {
        this.settings = settings;
        this.showAction = showAction;
        this.markers = markers;
    }

    void start(Player owner, String id, BooleanSupplier ownsSource, BooleanSupplier canUseTransport) {
        var enabled = settings.enabledCategories();
        if (enabled.isEmpty() || !ownsSource.getAsBoolean()) return;
        this.player = owner;
        this.ownsSource = ownsSource;
        this.canUseTransport = canUseTransport;
        request = TvSponsorBlock.lookup(id, enabled, (call, result) -> main.post(() -> {
            if (request != call || !ownsPlayer()) return;
            request = null;
            segments = result;
            refresh();
        }));
    }

    void retire() {
        var retiring = request;
        request = null;
        player = null;
        ownsSource = canUseTransport = null;
        prompt = undo = null;
        pendingSkipEnd = -1;
        scrubbing = false;
        segments = Collections.emptyList();
        if (markers != null) markers.update(0, segments);
        consumed.clear();
        main.removeCallbacks(tick);
        showAction.accept(0);
        if (retiring != null) retiring.cancel();
    }

    private boolean ownsPlayer() {
        return player != null && ownsSource.getAsBoolean() && settings.enabled();
    }

    void onSeek(Player owner, int reason) {
        // Only the initiating seek counts. Media3 can send a later adjustment for either kind of seek.
        if (player != owner || reason != Player.DISCONTINUITY_REASON_SEEK || sponsorSeeking) return;
        undo = null;
        pendingSkipEnd = -1;
        refresh();
    }

    void scrubbing(boolean active) {
        scrubbing = active;
        refresh();
    }

    void refresh() {
        main.removeCallbacks(tick);
        refreshMarkers();
        // Never seek reentrantly inside a Media3 callback.
        if (ownsPlayer() && !segments.isEmpty()) main.post(tick);
    }

    private void refreshMarkers() {
        if (markers == null) return;
        if (!ownsPlayer() || segments.isEmpty() || !canUseTransport.getAsBoolean()
                || !player.isCurrentMediaItemSeekable()) {
            markers.update(0, Collections.emptyList());
            return;
        }
        long duration = player.getDuration();
        var eligible = new ArrayList<TvSponsorBlock.Segment>();
        for (var segment : segments) {
            if (segment.matchesDuration(duration) && settings.mode(segment.category()) != TvSponsorBlockSettings.Mode.OFF) {
                eligible.add(segment);
            }
        }
        markers.update(duration, eligible);
    }

    private void sample() {
        prompt = null;
        if (!ownsPlayer()) { showAction.accept(0); return; }
        long duration = player.getDuration();
        if (undo != null && (SystemClock.uptimeMillis() >= undoUntil || !undo.matchesDuration(duration)
                || settings.mode(undo.category()) == TvSponsorBlockSettings.Mode.OFF)) undo = null;
        if (canSeek() && player.getPlaybackState() == Player.STATE_READY) {
            long position = player.getCurrentPosition();
            if (position >= pendingSkipEnd) pendingSkipEnd = -1;
            for (var segment : segments) {
                if (!segment.matchesDuration(duration) || !segment.contains(position) || consumed.contains(segment)) continue;
                var mode = settings.mode(segment.category());
                if (mode == TvSponsorBlockSettings.Mode.AUTO && pendingSkipEnd < 0 && player.isPlaying()) {
                    skip(segment, position);
                    break;
                }
                if (mode == TvSponsorBlockSettings.Mode.ASK && prompt == null) prompt = segment;
            }
        }
        showAction.accept(undo != null ? R.string.sponsor_block_undo : prompt == null ? 0 : actionLabel(prompt.category()));
        main.removeCallbacks(tick);
        if (ownsPlayer() && (player.isPlaying() || undo != null)) main.postDelayed(tick, SAMPLE_MS);
    }

    private boolean canSeek() {
        return canUseTransport.getAsBoolean() && !scrubbing && player.getPlayerError() == null
                && player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM) && player.isCurrentMediaItemSeekable();
    }

    void activate() {
        if (!ownsPlayer() || !canSeek()) return;
        if (undo != null) {
            var skipped = undo;
            if (SystemClock.uptimeMillis() >= undoUntil || !skipped.matchesDuration(player.getDuration())
                    || settings.mode(skipped.category()) == TvSponsorBlockSettings.Mode.OFF) return;
            prompt = undo = null;
            pendingSkipEnd = -1;
            // Suppress all overlaps that would immediately reverse the user's Undo.
            for (var segment : segments) if (segment.startMs() < skipped.endMs() && segment.endMs() > undoPosition) {
                consumed.add(segment);
            }
            jump(undoPosition);
        } else if (prompt != null && player.getPlaybackState() == Player.STATE_READY) {
            long position = player.getCurrentPosition();
            if (consumed.contains(prompt) || !prompt.contains(position) || !prompt.matchesDuration(player.getDuration())
                    || settings.mode(prompt.category()) != TvSponsorBlockSettings.Mode.ASK) return;
            skip(prompt, position);
        }
        refresh();
    }

    private void skip(TvSponsorBlock.Segment segment, long position) {
        consumed.add(segment);
        prompt = null;
        undo = segment;
        undoPosition = position;
        undoUntil = SystemClock.uptimeMillis() + UNDO_MS;
        pendingSkipEnd = segment.endMs();
        jump(pendingSkipEnd);
    }

    private void jump(long position) {
        // Media3 delivers the initiating discontinuity synchronously on this looper.
        sponsorSeeking = true;
        try { player.seekTo(position); }
        finally { sponsorSeeking = false; }
    }

    private static int actionLabel(TvSponsorBlock.Category category) {
        return switch (category) {
            case SPONSOR -> R.string.sponsor_block_skip_sponsor;
            case INTRO -> R.string.sponsor_block_skip_intro;
            case OUTRO -> R.string.sponsor_block_skip_outro;
            case SELFPROMO -> R.string.sponsor_block_skip_selfpromo;
            case INTERACTION -> R.string.sponsor_block_skip_interaction;
            case PREVIEW -> R.string.sponsor_block_skip_preview;
            case FILLER -> R.string.sponsor_block_skip_filler;
            case MUSIC_OFFTOPIC -> R.string.sponsor_block_skip_music_offtopic;
        };
    }
}
