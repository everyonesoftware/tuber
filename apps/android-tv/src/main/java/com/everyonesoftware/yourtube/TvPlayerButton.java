package com.everyonesoftware.yourtube;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.widget.Button;

/** Icon-only TV action with a native Button's text and accessibility behavior. */
final class TvPlayerButton extends Button {
    private Drawable icon;

    TvPlayerButton(Context context, int resource) {
        super(context);
        setTextColor(Color.TRANSPARENT);
        setBackground(background(context, false));
        setPadding(0, 0, 0, 0);
        setStateListAnimator(null);
        setSingleLine(true);
        setIcon(resource);
    }

    void setIcon(int resource) {
        icon = getContext().getDrawable(resource);
        invalidate();
    }

    @Override protected void onDraw(Canvas canvas) {
        super.onDraw(canvas);
        int size = Math.min(icon.getIntrinsicWidth(), Math.min(getWidth(), getHeight()));
        int x = (getWidth() - size) / 2, y = (getHeight() - size) / 2;
        icon.setBounds(x, y, x + size, y + size);
        icon.setAlpha(isEnabled() ? 255 : 110);
        icon.draw(canvas);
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
