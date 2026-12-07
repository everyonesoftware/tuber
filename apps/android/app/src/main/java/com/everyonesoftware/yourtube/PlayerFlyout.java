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
    final LinearLayout header, titleRow, footer;
    private final View anchor;
    private final int preferredWidth;
    private final ScrollView checklist;
    private boolean preferAbove;

    PlayerFlyout(View anchor, PhoneTheme.Palette palette, int title, int widthDp) {
        this(anchor, palette, title, widthDp, false);
    }

    PlayerFlyout(View anchor, PhoneTheme.Palette palette, int title, int widthDp, boolean fixedChrome) {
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
        if (fixedChrome) {
            var frame = new LinearLayout(context);
            frame.setOrientation(LinearLayout.VERTICAL);
            header = new LinearLayout(context);
            header.setOrientation(LinearLayout.VERTICAL);
            header.setPaddingRelative(dp(12), dp(8), dp(12), 0);
            titleRow = new LinearLayout(context);
            titleRow.addView(heading, new LinearLayout.LayoutParams(0, -2, 1));
            header.addView(titleRow, new LinearLayout.LayoutParams(-1, -2));
            footer = new LinearLayout(context);
            footer.setOrientation(LinearLayout.VERTICAL);
            frame.addView(header, new LinearLayout.LayoutParams(-1, -2));
            checklist = new ScrollView(context);
            checklist.addView(body);
            frame.addView(checklist, new LinearLayout.LayoutParams(-1, -2));
            frame.addView(footer, new LinearLayout.LayoutParams(-1, -2));
            scroll.addView(frame);
        } else {
            checklist = null;
            header = titleRow = footer = null;
            body.addView(heading, new LinearLayout.LayoutParams(-1, -2));
            scroll.addView(body);
        }
        setContentView(scroll);
        setFocusable(true);
        setOutsideTouchable(true);
        setInputMethodMode(INPUT_METHOD_NOT_NEEDED);
        setBackgroundDrawable(PhoneTheme.shape(anchor, palette.surface, palette.border, 1));
        setElevation(dp(8));
    }

    boolean open(boolean preferAbove, Runnable dismissed) {
        this.preferAbove = preferAbove;
        Placement placement = placement();
        if (placement == null) return false;
        setWidth(placement.width);
        setHeight(placement.height);
        setOnDismissListener(() -> {
            if (anchor.isShown() && !anchor.isInTouchMode()) anchor.requestFocus();
            dismissed.run();
        });
        showAsDropDown(anchor, placement.x, placement.y, Gravity.LEFT);
        return true;
    }

    void resize() {
        if (!isShowing()) return;
        Placement placement = placement();
        if (placement != null) update(anchor, placement.x, placement.y, placement.width, placement.height);
    }

    private Placement placement() {
        if (!anchor.isShown() || !anchor.isAttachedToWindow()) return null;
        Rect frame = new Rect();
        anchor.getWindowVisibleDisplayFrame(frame);
        int[] position = new int[2];
        anchor.getLocationOnScreen(position);
        int gap = dp(4);
        int width = Math.min(preferredWidth, frame.width() - 2 * gap);
        int roomAbove = position[1] - frame.top - 2 * gap;
        int roomBelow = frame.bottom - position[1] - anchor.getHeight() - 2 * gap;
        int room = Math.max(roomAbove, roomBelow);
        if (width <= 0 || room <= 0) return null;
        int widthSpec = View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY);
        if (checklist != null) capChecklist(widthSpec, room);
        getContentView().measure(widthSpec, View.MeasureSpec.makeMeasureSpec(room, View.MeasureSpec.AT_MOST));
        int height = getContentView().getMeasuredHeight();
        boolean above = preferAbove ? height <= roomAbove || roomAbove > roomBelow
                : height > roomBelow && roomAbove > roomBelow;
        int left = Math.max(frame.left + gap, Math.min(position[0] + anchor.getWidth() - width, frame.right - gap - width));
        return new Placement(left - position[0], above ? -anchor.getHeight() - height - gap : gap, width, height);
    }

    private void capChecklist(int widthSpec, int room) {
        int natural = View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED);
        header.measure(widthSpec, natural);
        footer.measure(widthSpec, natural);
        int available = room - header.getMeasuredHeight() - footer.getMeasuredHeight();
        var size = checklist.getLayoutParams();
        // On short screens let the outer scroll view reach every action, including the footer.
        int height = -2;
        if (available >= dp(44)) {
            body.measure(widthSpec, natural);
            height = Math.min(available, body.getMeasuredHeight());
            getContentView().scrollTo(0, 0);
        }
        if (size.height != height) {
            size.height = height;
            checklist.setLayoutParams(size);
        }
    }

    private record Placement(int x, int y, int width, int height) {}

    private int dp(int value) { return PhoneTheme.dp(anchor, value); }
}
