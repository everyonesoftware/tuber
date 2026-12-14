package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.net.Uri;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import com.everyonesoftware.tuber.tv.R;
import java.util.EnumSet;
import java.util.Set;

/** Device-local TV SponsorBlock preferences and remote settings dialog. */
public final class TvSponsorBlockSettings {
    enum Mode {
        OFF(R.string.sponsor_block_off), ASK(R.string.sponsor_block_ask), AUTO(R.string.sponsor_block_auto);
        final int label;
        Mode(int label) { this.label = label; }
    }

    private final SharedPreferences preferences;

    TvSponsorBlockSettings(Context context) {
        preferences = context.getSharedPreferences("sponsor_block", Context.MODE_PRIVATE);
    }

    boolean enabled() { return preferences.getBoolean("enabled", false); }

    Mode mode(TvSponsorBlock.Category category) {
        String name = preferences.getString("mode:" + category.key, null);
        if (name == null) return category == TvSponsorBlock.Category.SPONSOR ? Mode.ASK : Mode.OFF;
        try { return Mode.valueOf(name); }
        catch (IllegalArgumentException unknown) { return Mode.OFF; }
    }

    Set<TvSponsorBlock.Category> enabledCategories() {
        var result = EnumSet.noneOf(TvSponsorBlock.Category.class);
        if (enabled()) for (var category : TvSponsorBlock.Category.values()) {
            if (mode(category) != Mode.OFF) result.add(category);
        }
        return result;
    }

    /** The Settings shell owns the entry and passes it back for native focus restoration. */
    public static void show(Activity host, View launcher) {
        if (host.isFinishing() || !launcher.isShown()) return;
        new TvSponsorBlockSettings(host).open(host, launcher);
    }

    private void open(Activity host, View launcher) {
        var scroll = new ScrollView(host);
        scroll.setFocusable(false);
        var content = column(host);
        content.setPadding(dp(host, 24), dp(host, 8), dp(host, 24), dp(host, 12));
        scroll.addView(content);

        var toggle = new Switch(host);
        toggle.setId(View.generateViewId());
        toggle.setFocusable(true);
        toggle.setMinHeight(dp(host, 48));
        toggle.setText(R.string.sponsor_block_enabled);
        toggle.setChecked(enabled());
        content.addView(toggle);

        var privacy = new TextView(host);
        privacy.setText(R.string.sponsor_block_privacy);
        content.addView(privacy);

        var attribution = row(host, content);
        attribution.setText(R.string.sponsor_block_attribution);
        attribution.setOnClickListener(v -> {
            try { host.startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(TvSponsorBlock.HOME.toASCIIString()))); }
            catch (ActivityNotFoundException | SecurityException unavailable) {
                Toast.makeText(host, R.string.sponsor_block_site_unavailable, Toast.LENGTH_SHORT).show();
            }
        });
        link(toggle, attribution);

        var choices = column(host);
        content.addView(choices);
        choices.setVisibility(enabled() ? View.VISIBLE : View.GONE);

        Button last = attribution;
        for (var category : TvSponsorBlock.Category.values()) {
            var choice = row(host, choices);
            link(last, choice);
            last = choice;
            Runnable paint = () -> choice.setText(host.getString(R.string.sponsor_block_choice_description,
                    host.getText(label(category)), host.getText(mode(category).label)));
            paint.run();
            choice.setOnClickListener(v -> {
                if (!enabled()) return;
                var modes = Mode.values();
                var labels = new CharSequence[modes.length];
                for (var mode : modes) labels[mode.ordinal()] = host.getText(mode.label);
                int selected = mode(category).ordinal();
                var picker = new AlertDialog.Builder(host).setTitle(label(category))
                        .setSingleChoiceItems(labels, selected, (window, which) -> {
                            preferences.edit().putString("mode:" + category.key, modes[which].name()).apply();
                            paint.run();
                            window.dismiss();
                        }).setNegativeButton(android.R.string.cancel, null).create();
                picker.setOnDismissListener(window -> { if (choice.isShown()) choice.requestFocus(); });
                picker.show();
                picker.getListView().requestFocus();
                picker.getListView().setSelection(selected);
            });
        }

        var panel = new AlertDialog.Builder(host).setTitle(R.string.sponsor_block_title).setView(scroll)
                .setPositiveButton(android.R.string.ok, null).create();
        panel.setOnDismissListener(window -> {
            if (!host.isFinishing() && launcher.isShown()) launcher.requestFocus();
        });
        panel.show();
        var done = panel.getButton(AlertDialog.BUTTON_POSITIVE);
        done.setId(View.generateViewId());
        var finalChoice = last;
        Runnable wireDone = () -> {
            var firstChoice = choices.getChildAt(0);
            attribution.setNextFocusDownId(enabled() ? firstChoice.getId() : done.getId());
            finalChoice.setNextFocusDownId(done.getId());
            done.setNextFocusUpId(enabled() ? finalChoice.getId() : attribution.getId());
        };
        wireDone.run();
        toggle.setOnCheckedChangeListener((button, enabled) -> {
            preferences.edit().putBoolean("enabled", enabled).apply();
            choices.setVisibility(enabled ? View.VISIBLE : View.GONE);
            wireDone.run();
        });
        toggle.requestFocus();
    }

    private static void link(View upper, View lower) {
        upper.setNextFocusDownId(lower.getId());
        lower.setNextFocusUpId(upper.getId());
    }

    private static LinearLayout column(Context context) {
        var layout = new LinearLayout(context);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private static Button row(Context context, LinearLayout parent) {
        var button = new Button(context);
        button.setId(View.generateViewId());
        button.setFocusable(true);
        button.setAllCaps(false);
        button.setGravity(android.view.Gravity.START | android.view.Gravity.CENTER_VERTICAL);
        button.setMinHeight(dp(context, 48));
        parent.addView(button, new LinearLayout.LayoutParams(-1, -2));
        return button;
    }

    private static int dp(Context context, int value) {
        return Math.round(context.getResources().getDisplayMetrics().density * value);
    }

    private static int label(TvSponsorBlock.Category category) {
        return switch (category) {
            case SPONSOR -> R.string.sponsor_block_sponsor;
            case INTRO -> R.string.sponsor_block_intro;
            case OUTRO -> R.string.sponsor_block_outro;
            case SELFPROMO -> R.string.sponsor_block_selfpromo;
            case INTERACTION -> R.string.sponsor_block_interaction;
            case PREVIEW -> R.string.sponsor_block_preview;
            case FILLER -> R.string.sponsor_block_filler;
            case MUSIC_OFFTOPIC -> R.string.sponsor_block_music_offtopic;
        };
    }
}
