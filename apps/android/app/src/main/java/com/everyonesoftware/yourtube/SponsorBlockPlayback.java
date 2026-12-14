package com.everyonesoftware.yourtube;

import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;
import java.util.Set;
import java.util.function.BooleanSupplier;
import okhttp3.Call;

/** One main-thread-owned SponsorBlock session per native online player. */
@UnstableApi
final class SponsorBlockPlayback {
    private static final long SAMPLE_MS = 100;
    static final long UNDO_MS = 5000;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final SponsorBlockSettings settings;
    private final PlayerOverlay overlay;
    private final Runnable breakHistory;
    private final Set<SponsorBlock.Segment> consumed = new HashSet<>();
    private final Runnable tick = this::sample;
    private Player player;
    private Call request;
    private BooleanSupplier current, visible;
    private List<SponsorBlock.Segment> segments = Collections.emptyList();
    private List<SponsorBlock.Segment> eligible = Collections.emptyList();
    private long evaluatedDuration = -1, undoUntil, undoPosition, pendingSkipEnd = -1;
    private SponsorBlock.Segment displaySegment, undo;
    private boolean displayUndo, sponsorSeeking;

    SponsorBlockPlayback(SponsorBlockSettings settings, PlayerOverlay overlay, Runnable breakHistory) {
        this.settings = settings;
        this.overlay = overlay;
        this.breakHistory = breakHistory;
    }

    void start(Player player, String id, BooleanSupplier current, BooleanSupplier visible) {
        clear();
        var enabled = settings.enabledCategories();
        if (enabled.isEmpty() || !current.getAsBoolean()) return;
        this.player = player;
        this.current = current;
        this.visible = visible;
        request = SponsorBlock.lookup(id, enabled, (call, result) -> main.post(() -> {
            if (request != call || !ownsPlayer()) return;
            request = null;
            segments = result;
            refresh();
        }));
    }

    void clear() {
        Call retiring = request;
        request = null;
        player = null;
        current = visible = null;
        undo = null;
        pendingSkipEnd = -1;
        segments = eligible = Collections.emptyList();
        evaluatedDuration = -1;
        consumed.clear();
        main.removeCallbacks(tick);
        overlay.setSponsorSegments(eligible);
        show(null, false);
        if (retiring != null) retiring.cancel();
    }

    private boolean ownsPlayer() { return player != null && current.getAsBoolean() && settings.wantsLookup(); }

    void positionDiscontinuity(Player owner, Player.PositionInfo before, Player.PositionInfo after, int reason) {
        // A later adjustment isn't the start of either a user seek or our own skip.
        if (player == owner && reason == Player.DISCONTINUITY_REASON_SEEK) {
            if (!sponsorSeeking) {
                pendingSkipEnd = -1;
                undo = null;
                if (displayUndo) show(null, false);
            } else if (undo != null && after.positionMs == pendingSkipEnd && before.positionMs >= 0) {
                // The playback clock can advance between segment eligibility and seek dispatch.
                // Use the origin of this native skip, not the earlier eligibility sample.
                undoPosition = before.positionMs;
            }
        }
        refresh();
    }

    void refresh() {
        main.removeCallbacks(tick);
        // Post instead of seeking reentrantly inside a Media3 event callback.
        if (ownsPlayer() && !segments.isEmpty()) main.post(tick);
        else show(null, false);
    }

    private void sample() {
        if (!ownsPlayer()) { show(null, false); return; }
        long duration = player.getDuration();
        if (duration != evaluatedDuration) {
            evaluatedDuration = duration;
            var list = new ArrayList<SponsorBlock.Segment>();
            for (var segment : segments) {
                if (segment.matchesDuration(duration) && settings.mode(segment.category()) != SponsorBlockSettings.Mode.OFF)
                    list.add(segment);
            }
            eligible = list;
            overlay.setSponsorSegments(eligible);
        }
        if (undo != null && (SystemClock.uptimeMillis() >= undoUntil || !undo.matchesDuration(duration))) undo = null;
        boolean showing = visible.getAsBoolean();
        SponsorBlock.Segment ask = null;
        if (showing && player.getPlaybackState() == Player.STATE_READY && canSeek()) {
            long position = player.getCurrentPosition();
            // A native seek adjusted backwards isn't a landing in the next overlapping segment.
            if (position >= pendingSkipEnd) pendingSkipEnd = -1;
            for (var segment : eligible) {
                if (!segment.contains(position) || consumed.contains(segment)) continue;
                var mode = settings.mode(segment.category());
                if (mode == SponsorBlockSettings.Mode.AUTO && pendingSkipEnd < 0 && player.isPlaying()) {
                    skip(segment, position);
                    break;
                }
                if (mode == SponsorBlockSettings.Mode.ASK && ask == null) ask = segment;
            }
        }
        if (showing && undo != null) show(undo, true);
        else show(showing ? ask : null, false);
        main.removeCallbacks(tick);
        if (ownsPlayer() && (!eligible.isEmpty() && player.isPlaying() || undo != null)) main.postDelayed(tick, SAMPLE_MS);
    }

    private boolean canSeek() {
        return player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                && player.isCurrentMediaItemSeekable()
                && player.getPlayerError() == null && !overlay.isScrubbing();
    }

    private void show(SponsorBlock.Segment segment, boolean undoAction) {
        if (displaySegment == segment && displayUndo == undoAction) return;
        displaySegment = segment;
        displayUndo = undoAction;
        overlay.showSponsorAction(segment == null ? null : segment.category(), undoAction ? undoUntil : 0,
                segment == null ? null : () -> activate(segment, undoAction));
    }

    private void activate(SponsorBlock.Segment segment, boolean undoAction) {
        if (!ownsPlayer() || !visible.getAsBoolean() || !canSeek()
                || displaySegment != segment || displayUndo != undoAction || !segment.matchesDuration(player.getDuration())) return;
        if (undoAction) {
            if (undo != segment || SystemClock.uptimeMillis() >= undoUntil) return;
            long restore = undoPosition;
            undo = null;
            pendingSkipEnd = -1;
            // Suppress overlapping segments as well, so Undo cannot immediately trigger a different auto-skip.
            for (var candidate : eligible) if (candidate.startMs() < segment.endMs() && candidate.endMs() > restore)
                consumed.add(candidate);
            jump(restore);
        } else {
            long position = player.getCurrentPosition();
            if (player.getPlaybackState() != Player.STATE_READY || consumed.contains(segment) || !segment.contains(position)
                    || settings.mode(segment.category()) != SponsorBlockSettings.Mode.ASK) return;
            skip(segment, position);
        }
        refresh();
    }

    private void skip(SponsorBlock.Segment segment, long position) {
        consumed.add(segment);
        undoPosition = position;
        undo = segment;
        undoUntil = SystemClock.uptimeMillis() + UNDO_MS;
        pendingSkipEnd = segment.endMs();
        jump(pendingSkipEnd);
    }

    private void jump(long position) {
        breakHistory.run();
        // Media3 dispatches the initiating seek discontinuity synchronously on this looper.
        sponsorSeeking = true;
        try { player.seekTo(position); }
        finally { sponsorSeeking = false; }
    }
}
