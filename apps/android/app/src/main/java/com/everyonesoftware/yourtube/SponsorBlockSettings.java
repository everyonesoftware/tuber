package com.everyonesoftware.yourtube;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.SharedPreferences;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;
import androidx.core.view.ViewCompat;
import java.net.URI;
import java.util.function.Consumer;

final class SponsorBlockSettings {
    enum Mode {
        OFF(R.string.sponsor_block_off), ASK(R.string.sponsor_block_ask), AUTO(R.string.sponsor_block_auto);
        final int label;
        Mode(int label) { this.label = label; }
    }

    private final SharedPreferences preferences;

    SponsorBlockSettings(Context context) {
        preferences = context.getSharedPreferences("sponsor_block", Context.MODE_PRIVATE);
    }

    boolean enabled() { return preferences.getBoolean("enabled", false); }

    Mode mode(SponsorBlock.Category category) {
        String name = preferences.getString("mode:" + category.key, null);
        if (name == null) return category == SponsorBlock.Category.SPONSOR ? Mode.ASK : Mode.OFF;
        try { return Mode.valueOf(name); }
        catch (IllegalArgumentException ignored) { return Mode.OFF; }
    }

    java.util.Set<SponsorBlock.Category> enabledCategories() {
        var categories = java.util.EnumSet.noneOf(SponsorBlock.Category.class);
        if (enabled()) for (var category : SponsorBlock.Category.values()) {
            if (mode(category) != Mode.OFF) categories.add(category);
        }
        return java.util.Collections.unmodifiableSet(categories);
    }

    boolean wantsLookup() {
        if (!enabled()) return false;
        for (var category : SponsorBlock.Category.values()) if (mode(category) != Mode.OFF) return true;
        return false;
    }

    void bind(LinearLayout parent, PhoneTheme theme, Consumer<URI> browser, Runnable changed) {
        var context = parent.getContext();
        var panel = new LinearLayout(context);
        panel.setOrientation(LinearLayout.VERTICAL);
        var panelLayout = new LinearLayout.LayoutParams(-1, -2);
        panelLayout.topMargin = PhoneTheme.dp(parent, 24);
        parent.addView(panel, panelLayout);

        var title = new TextView(context);
        title.setText(R.string.sponsor_block_title);
        title.setTextSize(20);
        ViewCompat.setAccessibilityHeading(title, true);
        theme.bind(title, p -> title.setTextColor(p.text));
        panel.addView(title);

        var toggle = new Switch(context);
        toggle.setTag("sponsorBlockEnabled");
        toggle.setText(R.string.sponsor_block_enabled);
        toggle.setMinHeight(PhoneTheme.dp(toggle, 48));
        toggle.setChecked(enabled());
        theme.bind(toggle, p -> toggle.setTextColor(p.text));
        panel.addView(toggle);

        var privacy = new TextView(context);
        privacy.setText(R.string.sponsor_block_privacy);
        theme.bind(privacy, p -> privacy.setTextColor(p.muted));
        panel.addView(privacy);

        var attribution = new Button(context);
        attribution.setTag("sponsorBlockAttribution");
        attribution.setMinHeight(PhoneTheme.dp(attribution, 48));
        attribution.setAllCaps(false);
        attribution.setText(R.string.sponsor_block_attribution);
        theme.bind(attribution, p -> PhoneTheme.styleAction(attribution, p, false));
        attribution.setOnClickListener(v -> {
            try { browser.accept(SponsorBlock.HOME); }
            catch (ActivityNotFoundException | SecurityException ignored) {
                Toast.makeText(context, R.string.sponsor_block_site_unavailable, Toast.LENGTH_SHORT).show();
            }
        });
        panel.addView(attribution, new LinearLayout.LayoutParams(-2, -2));

        var choices = new LinearLayout(context);
        choices.setOrientation(LinearLayout.VERTICAL);
        choices.setVisibility(enabled() ? View.VISIBLE : View.GONE);
        panel.addView(choices);
        var modes = Mode.values();
        CharSequence[] labels = new CharSequence[modes.length];
        for (Mode mode : modes) labels[mode.ordinal()] = context.getText(mode.label);
        for (var category : SponsorBlock.Category.values()) {
            var row = new LinearLayout(context);
            row.setGravity(android.view.Gravity.CENTER_VERTICAL);
            var name = new TextView(context);
            name.setText(label(category));
            theme.bind(name, p -> name.setTextColor(p.text));
            row.addView(name, new LinearLayout.LayoutParams(0, -2, 1));
            var button = new Button(context);
            button.setAllCaps(false);
            button.setMinHeight(PhoneTheme.dp(button, 48));
            button.setTag("sponsorBlock:" + category.key);
            theme.bind(button, p -> PhoneTheme.styleAction(button, p, false));
            Runnable paint = () -> {
                int value = mode(category).label;
                button.setText(value);
                button.setContentDescription(context.getString(R.string.sponsor_block_choice_description,
                        context.getText(label(category)), context.getText(value)));
            };
            paint.run();
            button.setOnClickListener(v -> {
                if (!enabled()) return;
                new AlertDialog.Builder(context).setTitle(label(category))
                        .setSingleChoiceItems(labels, mode(category).ordinal(), (dialog, which) -> {
                            preferences.edit().putString("mode:" + category.key, modes[which].name()).apply();
                            dialog.dismiss();
                            paint.run();
                            changed.run();
                        }).setNegativeButton(android.R.string.cancel, null).show();
            });
            row.addView(button, new LinearLayout.LayoutParams(-2, -2));
            choices.addView(row, new LinearLayout.LayoutParams(-1, -2));
        }
        toggle.setOnCheckedChangeListener((button, enabled) -> {
            preferences.edit().putBoolean("enabled", enabled).apply();
            choices.setVisibility(enabled ? View.VISIBLE : View.GONE);
            changed.run();
        });
    }

    static int label(SponsorBlock.Category category) {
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
