package com.everyonesoftware.yourtube;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.view.View;
import android.widget.SeekBar;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.TextView;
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


    private static ArrayList<Choice> speeds(Context context, Player player, Consumer<Float> update) {
        float[] rates = {.5f, .75f, 1f, 1.25f, 1.5f, 1.75f, 2f};
        var options = new ArrayList<Choice>();
        var format = NumberFormat.getNumberInstance();
        format.setMaximumFractionDigits(2);
        for (float rate : rates) {
            options.add(new Choice(context.getString(R.string.player_speed_choice, format.format(rate)),
                    rate == player.getPlaybackParameters().speed, () -> update.accept(rate)));
        }
        return options;
    }


    record Choice(String label, boolean selected, Runnable select) {}
    private record Track(Tracks.Group group, int index, int height, String caption) {}

    private static ArrayList<Choice> trackChoices(Context context, Player player, int type,
                                                 int defaultLabel, Consumer<TrackSelectionParameters> update) {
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
        var options = new ArrayList<Choice>();
        if (tracks.isEmpty()) return options;
        if (!captions) tracks.sort(Comparator.comparingInt(Track::height).reversed());
        var parameters = player.getTrackSelectionParameters();
        boolean hasOverride = parameters.overrides.values().stream().anyMatch(override -> override.getType() == type);
        options.add(new Choice(context.getString(defaultLabel), captions
                ? !player.getCurrentTracks().isTypeSelected(type) : !hasOverride, () -> {
            var builder = player.getTrackSelectionParameters().buildUpon().clearOverridesOfType(type);
            if (captions) builder.setTrackTypeDisabled(type, true);
            update.accept(builder.build());
        }));
        for (Track track : tracks) {
            var mediaTrackGroup = track.group.getMediaTrackGroup();
            var override = parameters.overrides.get(mediaTrackGroup);
            boolean selected = captions ? track.group.isTrackSelected(track.index)
                    : override != null && override.trackIndices.contains(track.index);
            options.add(new Choice(captions ? track.caption : context.getString(R.string.player_quality_choice, track.height), selected, () -> {
                // Selection can change while the popup is open without changing the media tracks.
                for (Tracks.Group current : player.getCurrentTracks().getGroups()) {
                    var currentMediaTrackGroup = current.getMediaTrackGroup();
                    if (!currentMediaTrackGroup.equals(mediaTrackGroup) || track.index < 0 || track.index >= current.length
                            || !current.isTrackSupported(track.index)) continue;
                    update.accept(player.getTrackSelectionParameters().buildUpon().setTrackTypeDisabled(type, false)
                            .setOverrideForType(new TrackSelectionOverride(currentMediaTrackGroup, track.index)).build());
                    return;
                }
            }));
        }
        return options;
    }

    static PlayerFlyout menu(PlayerOverlay.Action action, View anchor, PhoneTheme.Palette palette,
                             Player player, Consumer<Float> rate, Consumer<TrackSelectionParameters> select) {
        Context context = anchor.getContext();
        var choices = switch (action) {
            case SPEED -> speeds(context, player, rate);
            case QUALITY -> trackChoices(context, player, C.TRACK_TYPE_VIDEO, R.string.player_quality_auto, select);
            case CAPTIONS -> trackChoices(context, player, C.TRACK_TYPE_TEXT, R.string.player_captions_off, select);
            default -> throw new IllegalArgumentException("Not a playback choice");
        };
        int message = choices.isEmpty()
                ? action == PlayerOverlay.Action.CAPTIONS ? R.string.player_no_captions : R.string.player_no_quality : 0;
        return choices(anchor, palette, action.label, choices, message);
    }

    static PlayerFlyout choices(View anchor, PhoneTheme.Palette palette, int title, Iterable<Choice> choices, int notice) {
        Context context = anchor.getContext();
        var flyout = new PlayerFlyout(anchor, palette, title, 248);
        if (notice != 0) {
            var message = new TextView(context);
            message.setText(notice);
            message.setTextSize(14);
            message.setTextColor(palette.muted);
            int pad = PhoneTheme.dp(anchor, 4);
            message.setPaddingRelative(pad, pad, pad, pad);
            flyout.body.addView(message, new LinearLayout.LayoutParams(-1, -2));
        }
        var tint = new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}}, new int[]{palette.accent, palette.muted});
        for (Choice choice : choices) {
            var row = new RadioButton(context);
            row.setText(choice.label);
            row.setTextColor(palette.text);
            row.setButtonTintList(tint);
            row.setMinHeight(PhoneTheme.dp(row, 48));
            row.setChecked(choice.selected);
            row.setOnClickListener(v -> {
                if (!flyout.isShowing()) return;
                flyout.dismiss();
                choice.select.run();
            });
            flyout.body.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        return flyout;
    }
}
