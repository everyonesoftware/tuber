package com.everyonesoftware.yourtube;

import android.graphics.Color;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.text.TextUtils;
import android.view.Gravity;
import android.view.View;
import android.widget.Button;
import android.widget.FrameLayout;
import android.widget.TextView;
import androidx.media3.common.Player;
import com.everyonesoftware.tuber.tv.R;
import java.util.Locale;
import java.util.Objects;
import okhttp3.Call;

/** Main-thread caption selection and cue rendering for the committed TV playback attempt. */
final class TvPlaybackCaptions {
    private final Button button;
    private final TextView cue;
    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable tick = this::update;
    private Player player;
    private PublicCaptions.Catalog catalog;
    private PublicCaptions.Track selected;
    private PublicCaptions.Timeline timeline;
    private Call pending;
    private String renderedText;
    private boolean failed;

    TvPlaybackCaptions(FrameLayout stage, Button button) {
        this.button = button;
        cue = new TextView(stage.getContext());
        cue.setTextColor(Color.WHITE);
        cue.setBackgroundColor(0xdd000000);
        cue.setTextSize(22);
        cue.setGravity(Gravity.CENTER);
        cue.setMaxLines(4);
        cue.setEllipsize(TextUtils.TruncateAt.END);
        cue.setPadding(dp(12), dp(4), dp(12), dp(4));
        cue.setVisibility(View.GONE);
        var layout = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        layout.setMargins(dp(32), 0, dp(32), dp(96));
        stage.addView(cue, layout);
    }

    void attach(Player owner, PublicCaptions.Catalog source) {
        retire();
        player = owner;
        catalog = source;
    }

    boolean hasTracks() { return catalog != null; }

    String[] labels() {
        var context = button.getContext();
        var labels = new String[catalog.tracks.size() + 1];
        labels[0] = context.getString(R.string.tv_captions_off);
        for (int i = 1; i < labels.length; i++) {
            var track = catalog.tracks.get(i - 1);
            labels[i] = track.automatic && !track.name.toLowerCase(Locale.ROOT).endsWith(" (auto-generated)")
                    ? context.getString(R.string.tv_captions_automatic, track.name) : track.name;
        }
        return labels;
    }

    int selectedIndex() { return catalog.tracks.indexOf(selected) + 1; }

    int menuTitle() { return failed ? R.string.tv_captions_unavailable : R.string.tv_captions; }

    void select(int index) {
        if (catalog == null || index < 0 || index > catalog.tracks.size()) return;
        var track = index == 0 ? null : catalog.tracks.get(index - 1);
        if (track == selected && !failed) return;
        clearSelection();
        if (track == null) return;
        var source = catalog;
        selected = track;
        var request = source.request(track);
        if (request == null) { fail(); return; }
        pending = request;
        state(R.string.tv_captions_loading);
        PublicCaptions.load(request, result -> main.post(() -> {
            if (pending != request) return;
            pending = null;
            if (result == null || !source.available(track)) { fail(); return; }
            timeline = result;
            state(R.string.tv_captions_on);
            update();
        }));
    }

    void update() {
        main.removeCallbacks(tick);
        boolean ready = timeline != null && player != null && player.getPlaybackState() == Player.STATE_READY;
        display(ready ? timeline.textAt(player.getCurrentPosition()) : null);
        if (ready && player.isPlaying()) main.postDelayed(tick, 80);
    }

    void retire() {
        player = null;
        catalog = null;
        clearSelection();
    }

    void setControlsVisible(boolean visible) {
        var params = (FrameLayout.LayoutParams) cue.getLayoutParams();
        int bottom = dp(visible ? 156 : 36);
        if (params.bottomMargin == bottom) return;
        params.bottomMargin = bottom;
        cue.setLayoutParams(params);
    }

    private void clearSelection() {
        var retiring = pending;
        pending = null;
        selected = null;
        timeline = null;
        failed = false;
        update();
        state(R.string.tv_captions_off);
        if (retiring != null) retiring.cancel();
    }

    private void fail() {
        failed = true;
        state(R.string.tv_captions_unavailable);
    }

    private void display(String text) {
        if (Objects.equals(renderedText, text)) return;
        renderedText = text;
        cue.setText(text);
        cue.setVisibility(text == null ? View.GONE : View.VISIBLE);
    }

    private void state(int label) {
        var context = button.getContext();
        var description = context.getString(label);
        if (Build.VERSION.SDK_INT >= 30) button.setStateDescription(description);
        else button.setContentDescription(context.getString(R.string.tv_captions_state, description));
    }

    private int dp(int value) { return Math.round(value * cue.getResources().getDisplayMetrics().density); }
}
