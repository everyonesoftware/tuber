package com.everyonesoftware.yourtube;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.View;
import android.view.ViewGroup;
import java.util.function.Consumer;
import net.everyonesoftware.android.launcher.LauncherIcons;

/** Recolors existing views without rebuilding the Activity, its destinations, or the player. */
final class PhoneTheme {
    enum Palette {
        ROOT_CELLAR("root-cellar", ".RootCellarLauncher", R.string.theme_root_cellar, R.drawable.tuber_root_cellar,
                0xff22291f, 0xff2b3528, 0xfff2f1e4, 0xffc5cbba, 0xffc8df9f, 0xff465342, 0xff3b4c33),
        EMBER_YAM("ember-yam", ".EmberYamLauncher", R.string.theme_ember_yam, R.drawable.tuber_ember_yam,
                0xff251e25, 0xff332632, 0xfffff1ec, 0xffd7becd, 0xffffc19c, 0xff574354, 0xff503747);

        final String key, launcherAlias;
        final int label, artwork, background, surface, text, muted, accent, border, selected;

        Palette(String key, String launcherAlias, int label, int artwork, int background, int surface, int text,
                int muted, int accent, int border, int selected) {
            this.key = key;
            this.launcherAlias = launcherAlias;
            this.label = label;
            this.artwork = artwork;
            this.background = background;
            this.surface = surface;
            this.text = text;
            this.muted = muted;
            this.accent = accent;
            this.border = border;
            this.selected = selected;
        }
    }

    private final SharedPreferences preferences;
    private final LauncherIcons launcher;
    private Palette current = Palette.ROOT_CELLAR;

    PhoneTheme(Context context) {
        launcher = new LauncherIcons(context, Palette.ROOT_CELLAR.launcherAlias, Palette.EMBER_YAM.launcherAlias);
        preferences = context.getSharedPreferences("appearance", Context.MODE_PRIVATE);
        String key = preferences.getString("theme", null);
        for (Palette palette : Palette.values()) {
            if (palette.key.equals(key)) current = palette;
        }
        launcher.select(current.launcherAlias);
    }

    Palette current() { return current; }

    boolean select(Palette next) {
        if (next == current) return false;
        current = next;
        preferences.edit().putString("theme", next.key).apply();
        launcher.select(next.launcherAlias);
        return true;
    }

    void bind(View view, Consumer<Palette> apply) {
        view.setTag(R.id.theme_binding, new Binding(apply));
        apply.accept(current);
    }

    void applyTo(View view) {
        if (view.getTag(R.id.theme_binding) instanceof Binding binding) binding.apply.accept(current);
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) applyTo(group.getChildAt(i));
        }
    }

    private record Binding(Consumer<Palette> apply) { }

    static GradientDrawable shape(View view, int fill, int border, int strokeDp) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(fill);
        shape.setCornerRadius(dp(view, 12));
        shape.setStroke(dp(view, strokeDp), border);
        return shape;
    }

    static void styleAction(android.widget.Button button, Palette palette, boolean primary) {
        button.setTextColor(primary ? palette.background : palette.text);
        button.setBackground(actionBackground(button, palette, primary, false));
    }

    static RippleDrawable actionBackground(View view, Palette palette, boolean primary, boolean checkable) {
        int fill = primary ? palette.accent : palette.surface;
        int edge = primary ? palette.accent : palette.border;
        int focus = primary ? palette.background : palette.accent;
        StateListDrawable states = new StateListDrawable();
        if (checkable) {
            states.addState(new int[]{android.R.attr.state_checked, android.R.attr.state_focused},
                    shape(view, palette.selected, focus, 2));
            states.addState(new int[]{android.R.attr.state_checked}, shape(view, palette.selected, palette.accent, 1));
        }
        states.addState(new int[]{android.R.attr.state_focused}, shape(view, fill, focus, 2));
        states.addState(new int[0], shape(view, fill, edge, 1));
        int ripple = (focus & 0x00ffffff) | 0x44000000;
        return new RippleDrawable(ColorStateList.valueOf(ripple), states, null);
    }

    static int dp(View view, int value) {
        return Math.round(value * view.getResources().getDisplayMetrics().density);
    }
}
