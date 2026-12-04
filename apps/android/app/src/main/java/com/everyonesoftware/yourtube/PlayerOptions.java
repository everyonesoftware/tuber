package com.everyonesoftware.yourtube;

import android.app.AlertDialog;
import android.content.Context;
import android.widget.SeekBar;
import android.widget.FrameLayout;
import androidx.media3.common.C;
import androidx.media3.common.Player;
import androidx.media3.common.TrackSelectionOverride;
import androidx.media3.common.TrackSelectionParameters;
import androidx.media3.common.Tracks;
import androidx.media3.common.util.UnstableApi;
import java.text.NumberFormat;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.Locale;
import java.util.function.Consumer;

@UnstableApi
final class PlayerOptions {
    private PlayerOptions() {}

    static AlertDialog message(Context context, int title, int message) {
        return new AlertDialog.Builder(context).setTitle(title).setMessage(message)
                .setPositiveButton(android.R.string.ok, null).create();
    }

    static AlertDialog volume(Context context, Player player, Consumer<Float> update) {
        SeekBar slider = new SeekBar(context);
        slider.setMax(100);
        slider.setProgress(Math.round(player.getVolume() * 100));
        slider.setContentDescription(context.getText(R.string.player_volume));
        slider.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar bar, int progress, boolean fromUser) {
                if (fromUser) update.accept(progress / 100f);
            }
            @Override public void onStartTrackingTouch(SeekBar bar) { }
            @Override public void onStopTrackingTouch(SeekBar bar) { }
        });
        var frame = new FrameLayout(context);
        int inset = PhoneTheme.dp(frame, 24);
        frame.setPadding(inset, inset, inset, 0);
        frame.addView(slider);
        return new AlertDialog.Builder(context).setTitle(R.string.player_volume).setView(frame)
                .setPositiveButton(android.R.string.ok, null).create();
    }

    static AlertDialog speed(Context context, Player player, Consumer<Float> update) {
        float[] rates = {.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
        var options = new ArrayList<Choice>();
        var format = NumberFormat.getNumberInstance();
        format.setMaximumFractionDigits(2);
        for (float rate : rates) {
            options.add(new Choice(context.getString(R.string.player_speed_choice, format.format(rate)),
                    rate == player.getPlaybackParameters().speed, () -> update.accept(rate)));
        }
        return choose(context, R.string.player_speed, options);
    }

    static AlertDialog quality(Context context, Player player, Consumer<TrackSelectionParameters> update) {
        return tracks(context, player, C.TRACK_TYPE_VIDEO, R.string.player_quality,
                R.string.player_no_quality, R.string.player_quality_auto, update);
    }

    static AlertDialog captions(Context context, Player player, Consumer<TrackSelectionParameters> update) {
        return tracks(context, player, C.TRACK_TYPE_TEXT, R.string.player_captions,
                R.string.player_no_captions, R.string.player_captions_off, update);
    }

    private record Choice(String label, boolean selected, Runnable select) {}
    private record Track(Tracks.Group group, int index, int height, String caption) {}

    private static AlertDialog tracks(Context context, Player player, int type, int title,
                                      int unavailable, int defaultLabel, Consumer<TrackSelectionParameters> update) {
        boolean captions = type == C.TRACK_TYPE_TEXT;
        var tracks = new ArrayList<Track>();
        for (Tracks.Group group : player.getCurrentTracks().getGroups()) {
            if (group.getType() != type) continue;
            for (int i = 0; i < group.length; i++) {
                if (!group.isTrackSupported(i)) continue;
                var format = group.getTrackFormat(i);
                if (!captions && (format.height <= 0 || tracks.stream().anyMatch(t -> t.height == format.height))) continue;
                String caption = format.label;
                if (captions && (caption == null || caption.isBlank()) && format.language != null && !format.language.isBlank()) {
                    caption = Locale.forLanguageTag(format.language).getDisplayLanguage();
                }
                if (captions && (caption == null || caption.isBlank()))
                    caption = context.getString(R.string.player_caption_track, tracks.size() + 1);
                tracks.add(new Track(group, i, format.height, caption));
            }
        }
        if (tracks.isEmpty()) return message(context, title, unavailable);
        if (!captions) tracks.sort(Comparator.comparingInt(Track::height).reversed());
        var parameters = player.getTrackSelectionParameters();
        var options = new ArrayList<Choice>();
        boolean hasOverride = parameters.overrides.values().stream().anyMatch(override -> override.getType() == type);
        options.add(new Choice(context.getString(defaultLabel), captions
                ? !player.getCurrentTracks().isTypeSelected(type) : !hasOverride, () -> {
            var builder = player.getTrackSelectionParameters().buildUpon().clearOverridesOfType(type);
            if (captions) builder.setTrackTypeDisabled(type, true);
            update.accept(builder.build());
        }));
        for (Track track : tracks) {
            var override = parameters.overrides.get(track.group.getMediaTrackGroup());
            boolean selected = captions ? track.group.isTrackSelected(track.index)
                    : override != null && override.trackIndices.contains(track.index);
            options.add(new Choice(captions ? track.caption : context.getString(R.string.player_quality_choice, track.height), selected, () -> {
                if (!player.getCurrentTracks().getGroups().contains(track.group)) return;
                update.accept(player.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(type, false)
                        .setOverrideForType(new TrackSelectionOverride(track.group.getMediaTrackGroup(), track.index)).build());
            }));
        }
        return choose(context, title, options);
    }

    private static AlertDialog choose(Context context, int title, ArrayList<Choice> options) {
        String[] labels = new String[options.size()];
        int selected = -1;
        for (int i = 0; i < options.size(); i++) {
            labels[i] = options.get(i).label;
            if (options.get(i).selected) selected = i;
        }
        return new AlertDialog.Builder(context).setTitle(title)
                .setSingleChoiceItems(labels, selected, (dialog, which) -> {
                    dialog.dismiss();
                    options.get(which).select.run();
                }).setNegativeButton(android.R.string.cancel, null).create();
    }
}
