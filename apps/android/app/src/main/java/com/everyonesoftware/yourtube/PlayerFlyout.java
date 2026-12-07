package com.everyonesoftware.yourtube;

import android.graphics.Rect;
import android.graphics.Typeface;
import android.os.Build;
import android.view.Gravity;
import android.view.KeyEvent;
import android.view.View;
import android.widget.LinearLayout;
import android.widget.PopupWindow;
import android.widget.ScrollView;
import android.widget.TextView;

/** A themed, scrollable surface attached to a player control, without dimming the player. */
final class PlayerFlyout extends PopupWindow {
    final LinearLayout body;
    private final View anchor;
    private final int preferredWidth;

    PlayerFlyout(View anchor, PhoneTheme.Palette palette, int title, int widthDp) {
        this.anchor = anchor;
        preferredWidth = dp(widthDp);
        var context = anchor.getContext();
        var scroll = new ScrollView(context) {
            @Override public boolean dispatchKeyEvent(KeyEvent event) {
                if (event.getKeyCode() != KeyEvent.KEYCODE_ESCAPE) return super.dispatchKeyEvent(event);
                if (event.getAction() == KeyEvent.ACTION_UP && !event.isCanceled()) dismiss();
                return true;
            }
        };
        body = new LinearLayout(context);
        body.setOrientation(LinearLayout.VERTICAL);
        body.setPaddingRelative(dp(12), dp(8), dp(12), dp(8));
        var heading = new TextView(context);
        heading.setText(title);
        heading.setTextSize(16);
        heading.setTextColor(palette.text);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        heading.setPaddingRelative(dp(4), dp(4), dp(4), dp(8));
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) heading.setAccessibilityHeading(true);
        body.addView(heading, new LinearLayout.LayoutParams(-1, -2));
        scroll.addView(body);
        setContentView(scroll);
        setFocusable(true);
        setOutsideTouchable(true);
        setInputMethodMode(INPUT_METHOD_NOT_NEEDED);
        setBackgroundDrawable(PhoneTheme.shape(anchor, palette.surface, palette.border, 1));
        setElevation(dp(8));
    }

    boolean open(boolean preferAbove, Runnable dismissed) {
        if (!anchor.isShown() || !anchor.isAttachedToWindow()) return false;
        Rect frame = new Rect();
        anchor.getWindowVisibleDisplayFrame(frame);
        int[] position = new int[2];
        anchor.getLocationOnScreen(position);
        int gap = dp(4);
        int width = Math.min(preferredWidth, frame.width() - 2 * gap);
        int roomAbove = position[1] - frame.top - 2 * gap;
        int roomBelow = frame.bottom - position[1] - anchor.getHeight() - 2 * gap;
        int room = Math.max(roomAbove, roomBelow);
        if (width <= 0 || room <= 0) return false;
        getContentView().measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(room, View.MeasureSpec.AT_MOST));
        int height = getContentView().getMeasuredHeight();
        boolean above = preferAbove ? height <= roomAbove || roomAbove > roomBelow
                : height > roomBelow && roomAbove > roomBelow;
        int left = Math.max(frame.left + gap, Math.min(position[0] + anchor.getWidth() - width, frame.right - gap - width));
        setWidth(width);
        setHeight(height);
        setOnDismissListener(() -> {
            if (anchor.isShown() && !anchor.isInTouchMode()) anchor.requestFocus();
            dismissed.run();
        });
        showAsDropDown(anchor, left - position[0], above ? -anchor.getHeight() - height - gap : gap, Gravity.LEFT);
        return true;
    }

    private int dp(int value) { return PhoneTheme.dp(anchor, value); }
}
