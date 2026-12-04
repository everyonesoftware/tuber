package com.everyonesoftware.yourtube;

import static com.everyonesoftware.yourtube.PhoneTheme.dp;

import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.view.Gravity;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.core.view.ViewCompat;
import java.util.function.Consumer;

/** A native in-activity pane; the current destination stays mounted underneath it. */
final class ThemeSettings {
    private ThemeSettings() { }

    static LinearLayout bind(ScrollView pane, PhoneTheme theme, Consumer<PhoneTheme.Palette> select) {
        var context = pane.getContext();
        ViewCompat.setAccessibilityPaneTitle(pane, context.getString(R.string.settings));
        theme.bind(pane, p -> pane.setBackgroundColor(p.background));

        var content = new LinearLayout(context);
        content.setOrientation(LinearLayout.VERTICAL);
        content.setPadding(dp(pane, 4), dp(pane, 24), dp(pane, 4), dp(pane, 12));
        pane.addView(content);

        var title = new TextView(context);
        title.setText(R.string.settings);
        title.setTextSize(27);
        title.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        ViewCompat.setAccessibilityHeading(title, true);
        theme.bind(title, p -> title.setTextColor(p.text));
        content.addView(title);

        var appearance = new TextView(context);
        appearance.setText(R.string.settings_theme);
        appearance.setTextSize(16);
        appearance.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        ViewCompat.setAccessibilityHeading(appearance, true);
        theme.bind(appearance, p -> appearance.setTextColor(p.text));
        content.addView(appearance, row(pane, 24));

        var group = new RadioGroup(context);
        group.setId(View.generateViewId());
        group.setOrientation(RadioGroup.VERTICAL);
        content.addView(group, row(pane, 8));
        appearance.setLabelFor(group.getId());
        for (var palette : PhoneTheme.Palette.values()) {
            var option = new RadioButton(context);
            option.setId(View.generateViewId());
            option.setTag(palette.key);
            option.setText(palette.label);
            option.setTextSize(16);
            option.setGravity(Gravity.CENTER_VERTICAL);
            option.setMinHeight(dp(pane, 64));
            var art = context.getDrawable(palette.artwork);
            art.setBounds(0, 0, dp(pane, 40), dp(pane, 40));
            option.setCompoundDrawablesRelative(null, null, art, null);
            option.setCompoundDrawablePadding(dp(pane, 12));
            theme.bind(option, p -> {
                option.setTextColor(p.text);
                option.setButtonTintList(new ColorStateList(new int[][]{
                        {android.R.attr.state_checked}, {}}, new int[]{p.accent, p.muted}));
                option.setBackground(PhoneTheme.actionBackground(option, p, false, true));
                option.setPaddingRelative(dp(pane, 12), dp(pane, 8), dp(pane, 12), dp(pane, 8));
            });
            var params = new RadioGroup.LayoutParams(-1, -2);
            params.bottomMargin = dp(pane, 8);
            group.addView(option, params);
            if (theme.current() == palette) group.check(option.getId());
            option.setOnClickListener(v -> select.accept(palette));
        }
        return content;
    }

    private static LinearLayout.LayoutParams row(View pane, int top) {
        var params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(pane, top);
        return params;
    }

}
