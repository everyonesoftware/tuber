package com.everyonesoftware.yourtube;

import android.os.Handler;
import android.os.Looper;
import android.view.View;
import androidx.media3.common.util.UnstableApi;
import java.util.ArrayList;
import java.util.Locale;
import java.util.function.BooleanSupplier;
import okhttp3.Call;

/** Selection and pending work belong to the video, not to a quality setting or a flyout. */
@UnstableApi
final class PlayerCaptions {
    private final PlayerOverlay overlay;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable clearError;
    private PublicCaptions.Track selected;
    private Call pending;
    private boolean failed;

    PlayerCaptions(PlayerOverlay overlay) {
        this.overlay = overlay;
        clearError = () -> overlay.setCaptionContent(null, 0, R.string.player_captions_error);
    }

    PlayerFlyout menu(View anchor, PhoneTheme.Palette palette, PublicCaptions.Catalog catalog, BooleanSupplier ownsVideo) {
        var context = anchor.getContext();
        var choices = new ArrayList<PlayerOptions.Choice>();
        if (catalog != null) {
            choices.add(new PlayerOptions.Choice(context.getString(R.string.player_captions_off), selected == null, () -> {
                if (ownsVideo.getAsBoolean()) {
                    reset();
                    overlay.setCaptionContent(null, 0, R.string.player_captions_off);
                }
            }));
            for (var track : catalog.tracks) {
                String label = track.automatic && !track.name.toLowerCase(Locale.ROOT).endsWith(" (auto-generated)")
                        ? context.getString(R.string.player_captions_automatic, track.name) : track.name;
                choices.add(new PlayerOptions.Choice(label, selected == track, () -> {
                    if (ownsVideo.getAsBoolean() && (selected != track || failed)) select(catalog, track, ownsVideo);
                }));
            }
        }
        int notice = catalog == null ? R.string.player_captions_unavailable : failed ? R.string.player_captions_error : 0;
        return PlayerOptions.choices(anchor, palette, R.string.player_closed_captioning, choices, notice);
    }

    private void select(PublicCaptions.Catalog catalog, PublicCaptions.Track track, BooleanSupplier ownsVideo) {
        reset();
        selected = track;
        Call request = catalog.request(track);
        if (request == null) { showFailure(); return; }
        pending = request;
        overlay.setCaptionContent(null, R.string.player_captions_loading, R.string.player_captions_loading);
        PublicCaptions.load(request, timeline -> main.post(() -> {
            if (pending != request) return;
            pending = null;
            if (!ownsVideo.getAsBoolean()) { reset(); return; }
            if (timeline == null || !catalog.available(track)) showFailure();
            else overlay.setCaptionContent(timeline, 0, R.string.player_captions_on);
        }));
    }

    private void showFailure() {
        failed = true;
        overlay.setCaptionContent(null, R.string.player_captions_error, R.string.player_captions_error);
        main.postDelayed(clearError, 4000);
    }

    void reset() {
        var retiring = pending;
        pending = null;
        selected = null;
        failed = false;
        main.removeCallbacks(clearError);
        if (retiring != null) retiring.cancel();
        overlay.setCaptionContent(null, 0, 0);
    }
}
