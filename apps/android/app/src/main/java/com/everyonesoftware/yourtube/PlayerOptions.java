package com.everyonesoftware.yourtube;

import android.app.AlertDialog;
import android.content.Context;
import android.content.res.ColorStateList;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.AdapterView;
import android.widget.ArrayAdapter;
import android.widget.SeekBar;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.Spinner;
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

    static AlertDialog speed(Context context, Player player, Consumer<Float> update) {
        return choose(context, R.string.player_speed, speeds(context, player, update));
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

    static AlertDialog quality(Context context, Player player, Consumer<TrackSelectionParameters> update) {
        var options = trackChoices(context, player, C.TRACK_TYPE_VIDEO, R.string.player_quality_auto, update);
        return options.isEmpty() ? message(context, R.string.player_quality, R.string.player_no_quality)
                : choose(context, R.string.player_quality, options);
    }

    static AlertDialog captions(Context context, Player player, Consumer<TrackSelectionParameters> update) {
        var options = trackChoices(context, player, C.TRACK_TYPE_TEXT, R.string.player_captions_off, update);
        return options.isEmpty() ? message(context, R.string.player_captions, R.string.player_no_captions)
                : choose(context, R.string.player_captions, options);
    }

    private record Choice(String label, boolean selected, Runnable select) {}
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

    static PopupWindow settings(View anchor, PhoneTheme theme, Player player, Consumer<Float> rate,
                                Consumer<TrackSelectionParameters> select) {
        Context context = anchor.getContext();
        var palette = theme.current();
        var content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        int inset = PhoneTheme.dp(anchor, 10);
        content.setPadding(inset, inset, inset, inset);
        var heading = new TextView(context);
        heading.setText(R.string.player_settings);
        heading.setTextColor(palette.muted);
        content.addView(heading);
        var choices = java.util.List.of(speeds(context, player, rate),
                trackChoices(context, player, C.TRACK_TYPE_VIDEO, R.string.player_quality_auto, select),
                trackChoices(context, player, C.TRACK_TYPE_TEXT, R.string.player_captions_off, select));
        int[] labels = {R.string.player_speed, R.string.player_quality, R.string.player_closed_captioning};
        int[] icons = {R.drawable.player_speed, R.drawable.player_quality, R.drawable.player_captions};
        var selectors = new ArrayList<Spinner>();
        int valueWidth = 0;
        for (int i = 0; i < labels.length; i++) {
            var row = new LinearLayout(context);
            row.setGravity(Gravity.CENTER_VERTICAL);
            var icon = new ImageView(context);
            icon.setImageResource(icons[i]);
            icon.setImageTintList(ColorStateList.valueOf(palette.accent));
            icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            int size = PhoneTheme.dp(anchor, 18);
            row.addView(icon, new LinearLayout.LayoutParams(size, size));
            var label = new TextView(context);
            label.setText(labels[i]);
            label.setTextColor(palette.text);
            label.setPaddingRelative(inset, 0, inset / 2, 0);
            row.addView(label, new LinearLayout.LayoutParams(0, -2, 1));
            Spinner spinner = dropdown(context, choices.get(i));
            spinner.setContentDescription(label.getText());
            row.addView(spinner, new LinearLayout.LayoutParams(-2, PhoneTheme.dp(anchor, 48)));
            content.addView(row, new LinearLayout.LayoutParams(-1, -2));
            selectors.add(spinner);
            spinner.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
            valueWidth = Math.max(valueWidth, spinner.getMeasuredWidth());
        }
        int width = Math.min(PhoneTheme.dp(anchor, 300), anchor.getRootView().getWidth() - inset * 2);
        for (Spinner spinner : selectors) {
            ViewGroup.LayoutParams params = spinner.getLayoutParams();
            params.width = Math.min(valueWidth, width / 2 - inset);
            spinner.setLayoutParams(params);
        }
        var popup = new PopupWindow(content, width, -2, true);
        popup.setBackgroundDrawable(PhoneTheme.shape(anchor, palette.surface, palette.border, 1));
        popup.setElevation(PhoneTheme.dp(anchor, 8));
        popup.setOutsideTouchable(true);
        return popup;
    }

    private static Spinner dropdown(Context context, ArrayList<Choice> options) {
        var labels = new ArrayList<String>();
        int selected = 0;
        for (int i = 0; i < options.size(); i++) {
            labels.add(options.get(i).label);
            if (options.get(i).selected) selected = i;
        }
        if (options.isEmpty()) labels.add(context.getString(R.string.player_option_unavailable));
        var spinner = new Spinner(context, Spinner.MODE_DROPDOWN);
        var adapter = new ArrayAdapter<>(context, android.R.layout.simple_spinner_item, labels);
        adapter.setDropDownViewResource(android.R.layout.simple_spinner_dropdown_item);
        spinner.setAdapter(adapter);
        spinner.setSelection(selected);
        spinner.setEnabled(!options.isEmpty());
        int initial = selected;
        spinner.setOnItemSelectedListener(new AdapterView.OnItemSelectedListener() {
            private int current = initial;
            @Override public void onItemSelected(AdapterView<?> parent, View view, int position, long id) {
                if (position == current || position < 0 || position >= options.size()) return;
                current = position;
                options.get(position).select.run();
            }
            @Override public void onNothingSelected(AdapterView<?> parent) { }
        });
        return spinner;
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
