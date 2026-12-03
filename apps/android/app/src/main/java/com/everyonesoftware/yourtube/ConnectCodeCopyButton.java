package com.everyonesoftware.yourtube;

import android.animation.ValueAnimator;
import android.content.Context;
import android.content.res.ColorStateList;
import android.graphics.Color;
import android.graphics.drawable.Drawable;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.LayerDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.view.Gravity;
import android.view.animation.PathInterpolator;
import android.widget.ImageButton;

/** Fixed-size feedback for an explicit copy of the visible activation code. */
final class ConnectCodeCopyButton extends ImageButton {
    private static final long HOLD_MS = 1_000;
    private static final long FADE_MS = 780;
    private final GradientDrawable plate;
    private final Drawable copy;
    private final Drawable check;
    private final Runnable reset = this::fadeToCopy;
    private ValueAnimator fade;

    ConnectCodeCopyButton(Context context) {
        super(context);
        setTag("copyConnectCode");
        setContentDescription(context.getString(R.string.auth_copy_code));
        setTooltipText(context.getString(R.string.auth_copy_code));
        setFocusable(true);
        setPadding(0, 0, 0, 0);
        setScaleType(ScaleType.CENTER);
        plate = rounded(Color.TRANSPARENT, 5);
        copy = context.getDrawable(R.drawable.ic_connect_copy).mutate();
        check = context.getDrawable(R.drawable.ic_connect_check).mutate();
        LayerDrawable layers = new LayerDrawable(new Drawable[]{plate, copy, check});
        layers.setPaddingMode(LayerDrawable.PADDING_MODE_STACK);
        for (int i = 0; i < 3; i++) {
            int size = dp(i == 0 ? 24 : 20);
            layers.setLayerSize(i, size, size);
            layers.setLayerGravity(i, Gravity.CENTER);
        }
        setImageDrawable(layers);
        setFeedbackAlpha(0);
    }

    void applyPalette(PhoneTheme.Palette palette) {
        plate.setColor(palette.selected);
        copy.setTint(palette.text);
        check.setTint(palette.accent);
        var focused = rounded(Color.TRANSPARENT, 8);
        focused.setStroke(dp(2), palette.accent);
        var states = new StateListDrawable();
        states.addState(new int[]{android.R.attr.state_focused}, focused);
        states.addState(new int[0], rounded(Color.TRANSPARENT, 8));
        setBackground(new RippleDrawable(ColorStateList.valueOf((palette.accent & 0x00ffffff) | 0x35000000),
                states, rounded(Color.WHITE, 8)));
    }

    void copied() {
        stopFeedback();
        setFeedbackAlpha(255);
        announceForAccessibility(getContext().getString(R.string.auth_code_copied));
        postDelayed(reset, HOLD_MS);
    }

    private void fadeToCopy() {
        if (!ValueAnimator.areAnimatorsEnabled()) {
            setFeedbackAlpha(0);
            return;
        }
        fade = ValueAnimator.ofInt(255, 0);
        fade.setDuration(FADE_MS);
        fade.setInterpolator(new PathInterpolator(.25f, .1f, .3f, 1f));
        fade.addUpdateListener(animation -> setFeedbackAlpha((int) animation.getAnimatedValue()));
        fade.start();
    }

    private void setFeedbackAlpha(int alpha) {
        plate.setAlpha(alpha);
        check.setAlpha(alpha);
        copy.setAlpha(255 - alpha);
    }

    private void stopFeedback() {
        removeCallbacks(reset);
        if (fade != null) {
            fade.cancel();
            fade = null;
        }
    }

    @Override protected void onDetachedFromWindow() {
        stopFeedback();
        setFeedbackAlpha(0);
        super.onDetachedFromWindow();
    }

    private GradientDrawable rounded(int color, int radius) {
        var shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(radius));
        return shape;
    }

    private int dp(int value) { return Math.round(value * getResources().getDisplayMetrics().density); }
}
