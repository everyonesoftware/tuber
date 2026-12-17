package com.everyonesoftware.yourtube;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.BitmapDrawable;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.widget.Button;

/** Icon-only TV action with a native Button's text and accessibility behavior. */
final class TvPlayerButton extends Button {
    private BitmapDrawable icon;

    TvPlayerButton(Context context, int resource) {
        super(context);
        setTextColor(Color.TRANSPARENT);
        setPadding(0, 0, 0, 0);
        setStateListAnimator(null);
        setSingleLine(true);
        setIcon(resource);
    }

    void setIcon(int resource) {
        var vector = getContext().getDrawable(resource).mutate();
        int width = vector.getIntrinsicWidth(), height = vector.getIntrinsicHeight();
        // Paint the icon with the focus background so it stays visible in the hardware overlay.
        // Rasterize once per icon change at the device's native icon size.
        var pixels = Bitmap.createBitmap(width, height, Bitmap.Config.ARGB_8888);
        pixels.setDensity(getResources().getDisplayMetrics().densityDpi);
        vector.setBounds(0, 0, width, height);
        vector.draw(new Canvas(pixels));
        icon = new BitmapDrawable(getResources(), pixels);
        var artwork = new LayerDrawable(new Drawable[]{background(getContext(), false), icon});
        artwork.setLayerSize(1, width, height);
        artwork.setLayerGravity(1, Gravity.CENTER);
        setBackground(artwork);
        updateIconAlpha();
    }

    @Override protected void drawableStateChanged() {
        super.drawableStateChanged();
        updateIconAlpha();
    }

    private void updateIconAlpha() {
        if (icon != null) icon.setAlpha(isEnabled() ? 255 : 110);
    }

    static StateListDrawable background(Context context, boolean round) {
        float density = context.getResources().getDisplayMetrics().density;
        var states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, shape(density, round, 0xf0392536, 0xffffc19c));
        states.addState(new int[]{android.R.attr.state_selected}, shape(density, round, 0xe04a3644, 0xffab806e));
        states.addState(new int[]{}, shape(density, round, round ? 0xce150e17 : Color.TRANSPARENT, Color.TRANSPARENT));
        return states;
    }

    private static GradientDrawable shape(float density, boolean round, int color, int outline) {
        var shape = new GradientDrawable();
        if (round) shape.setShape(GradientDrawable.OVAL);
        else shape.setCornerRadius(8 * density);
        shape.setColor(color);
        shape.setStroke(Math.max(1, Math.round(2 * density)), outline);
        return shape;
    }
}
