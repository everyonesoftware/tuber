package com.everyonesoftware.tuber.tv;

import android.content.Context;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import java.util.function.Consumer;

/** The browsing shell's palette; selecting it leaves the view tree and focus intact. */
final class TvAppearance {
    // Match the phone's in-app colors without adopting its launcher-alias management.
    enum Palette {
        ROOT_CELLAR("root-cellar", R.string.root_cellar, R.drawable.tuber_root_cellar,
                0xff22291f, 0xff34412c, 0xff2b3528, 0xfff2f1e4, 0xffc5cbba, 0xffc8df9f, 0xff465342, 0xff3b4c33),
        EMBER_YAM("ember-yam", R.string.tv_ember_yam, R.drawable.tuber_ember_yam,
                0xff251e25, 0xff423041, 0xff332632, 0xfffff1ec, 0xffd7becd, 0xffffc19c, 0xff574354, 0xff503747);

        final String key;
        final int label, artwork, background, highlight, surface, text, muted, accent, border, selected;

        Palette(String key, int label, int artwork, int background, int highlight, int surface, int text,
                int muted, int accent, int border, int selected) {
            this.key = key;
            this.label = label;
            this.artwork = artwork;
            this.background = background;
            this.highlight = highlight;
            this.surface = surface;
            this.text = text;
            this.muted = muted;
            this.accent = accent;
            this.border = border;
            this.selected = selected;
        }
    }

    private final SharedPreferences preferences;
    private Palette current = Palette.ROOT_CELLAR;

    TvAppearance(Context context) {
        preferences = context.getSharedPreferences("appearance", Context.MODE_PRIVATE);
        String key = preferences.getString("theme", null);
        for (Palette palette : Palette.values()) if (palette.key.equals(key)) current = palette;
    }

    Palette current() { return current; }

    void select(Palette palette, View root) {
        if (current == palette) return;
        current = palette;
        preferences.edit().putString("theme", palette.key).apply();
        recolor(root);
    }

    private record Binding(Consumer<Palette> apply) { }

    void bind(View view, Consumer<Palette> apply) {
        view.setTag(R.id.tv_palette_binding, new Binding(apply));
        apply.accept(current);
    }

    void bindSearchUnderline(EditText editor) {
        bind(editor, palette -> editor.setBackgroundTintList(new ColorStateList(new int[][]{
                {android.R.attr.state_focused}, new int[0]
        }, new int[]{palette.accent, palette.muted})));
    }

    private void recolor(View view) {
        if (view.getTag(R.id.tv_palette_binding) instanceof Binding binding) binding.apply.accept(current);
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) recolor(group.getChildAt(i));
        }
    }

    static StateListDrawable actionBackground(View view, Palette p, boolean checkable) {
        return actionBackground(view, p, checkable, shape(view, p.surface, p.border, 1));
    }

    static StateListDrawable videoCardBackground(View view, Palette p) {
        return actionBackground(view, p, false, new ColorDrawable(Color.TRANSPARENT));
    }

    private static StateListDrawable actionBackground(View view, Palette p, boolean checkable, Drawable idle) {
        var background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_focused}, shape(view, p.selected, p.accent, 3));
        background.addState(new int[]{checkable ? android.R.attr.state_checked : android.R.attr.state_selected},
                shape(view, p.selected, p.border, 1));
        background.addState(new int[0], idle);
        return background;
    }

    static StateListDrawable railBackground(View view, Palette p) {
        int focused = android.R.attr.state_focused, selected = android.R.attr.state_selected;
        var background = new StateListDrawable();
        background.addState(new int[]{focused, selected}, shape(view, p.selected, p.accent, 3));
        background.addState(new int[]{focused}, shape(view, Color.TRANSPARENT, p.accent, 3));
        // A quieter frame stays with the destination, not with keyboard focus.
        int frame = (p.text & 0x00ffffff) | 0x60000000;
        background.addState(new int[]{selected}, shape(view, p.selected, frame, 1));
        background.addState(new int[0], shape(view, Color.TRANSPARENT, Color.TRANSPARENT, 0));
        return background;
    }

    static ColorStateList railTint(Palette p) {
        return new ColorStateList(new int[][]{
                {android.R.attr.state_focused}, {android.R.attr.state_selected}, new int[0]
        }, new int[]{p.text, p.text, p.muted});
    }

    static GradientDrawable shape(View view, int fill, int stroke, int width) {
        var drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(view, 10));
        drawable.setStroke(dp(view, width), ColorStateList.valueOf(stroke));
        return drawable;
    }

    static int dp(View view, int size) {
        return Math.round(size * view.getResources().getDisplayMetrics().density);
    }
}
