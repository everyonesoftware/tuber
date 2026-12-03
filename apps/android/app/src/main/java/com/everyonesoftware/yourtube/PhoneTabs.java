package com.everyonesoftware.yourtube;

import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.Path;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.accessibility.AccessibilityNodeInfo;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.core.graphics.PathParser;
import java.util.EnumMap;
import java.util.function.Consumer;

/** Four native, equally sized phone destinations with a selected indicator and text label. */
final class PhoneTabs {
    enum Page {
        Home(R.string.nav_home, "M3 10 L12 3 L21 10 V21 H15 V15 H9 V21 H3 Z"),
        Subscriptions(R.string.nav_subscriptions, "M6 6 H18 M9 3 H15 M3 9 H21 V21 H3 Z M10 12 L15 15 L10 18 Z"),
        History(R.string.auth_history, "M3 12 A9 9 0 1 1 5 18 M3 5 V12 H10 M12 7 V12 L15 14"),
        You(R.string.nav_you, "M16 8 A4 4 0 1 1 8 8 A4 4 0 1 1 16 8 M4 21 V19 C4 13 20 13 20 19 V21");

        final int label;
        final String path;
        Page(int label, String path) { this.label = label; this.path = path; }
    }

    private final LinearLayout bar;
    private final PhoneTheme theme;
    private final EnumMap<Page, LinearLayout> tabs = new EnumMap<>(Page.class);

    PhoneTabs(LinearLayout bar, PhoneTheme theme, Consumer<Page> navigate) {
        this.bar = bar;
        this.theme = theme;
        theme.bind(bar, p -> bar.setBackgroundColor(p.surface));
        Context context = bar.getContext();
        for (Page page : Page.values()) {
            LinearLayout tab = new LinearLayout(context) {
                @Override public void onInitializeAccessibilityNodeInfo(AccessibilityNodeInfo info) {
                    super.onInitializeAccessibilityNodeInfo(info);
                    info.setClassName(Button.class.getName());
                }
            };
            tab.setTag("tab:" + page.name());
            tab.setOrientation(LinearLayout.VERTICAL);
            tab.setGravity(Gravity.CENTER);
            tab.setMinimumHeight(dp(64));
            tab.setPadding(dp(1), dp(5), dp(1), dp(5));
            tab.setContentDescription(context.getString(page.label));
            tab.setFocusable(true);
            tab.setOnClickListener(v -> navigate.accept(page));
            TypedValue selectable = new TypedValue();
            if (context.getTheme().resolveAttribute(android.R.attr.selectableItemBackground, selectable, true)) {
                tab.setBackgroundResource(selectable.resourceId);
            }
            Glyph glyph = new Glyph(context, PathParser.createPathFromPathData(page.path), tab);
            glyph.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            tab.addView(glyph, new LinearLayout.LayoutParams(dp(56), dp(29)));
            TextView label = new TextView(context);
            label.setText(page.label);
            label.setTextSize(11);
            label.setGravity(Gravity.CENTER);
            label.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            tab.addView(label, new LinearLayout.LayoutParams(-1, -2));
            theme.bind(tab, p -> {
                glyph.invalidate();
                label.setTextColor(tab.isSelected() ? p.text : p.muted);
            });
            bar.addView(tab, new LinearLayout.LayoutParams(0, -1, 1));
            tabs.put(page, tab);
        }
    }

    void render(Page selected, boolean visible) {
        bar.setVisibility(visible ? View.VISIBLE : View.GONE);
        for (var entry : tabs.entrySet()) {
            entry.getValue().setSelected(entry.getKey() == selected);
        }
        theme.applyTo(bar);
    }

    private int dp(int value) { return PhoneTheme.dp(bar, value); }

    private final class Glyph extends View {
        private final Paint paint = new Paint(Paint.ANTI_ALIAS_FLAG);
        private final Path path;
        private final View tab;

        Glyph(Context context, Path path, View tab) {
            super(context);
            this.path = path;
            this.tab = tab;
        }

        @Override protected void onDraw(Canvas canvas) {
            super.onDraw(canvas);
            var colors = theme.current();
            if (tab.isSelected()) {
                paint.setColor(colors.selected);
                paint.setStyle(Paint.Style.FILL);
                canvas.drawRoundRect(0, 0, getWidth(), getHeight(), getHeight() / 2f, getHeight() / 2f, paint);
            }
            float size = dp(22);
            canvas.save();
            canvas.translate((getWidth() - size) / 2, (getHeight() - size) / 2);
            canvas.scale(size / 24, size / 24);
            paint.setStyle(Paint.Style.STROKE);
            paint.setStrokeWidth(1.8f);
            paint.setStrokeCap(Paint.Cap.ROUND);
            paint.setStrokeJoin(Paint.Join.ROUND);
            paint.setColor(tab.isSelected() ? colors.accent : colors.muted);
            canvas.drawPath(path, paint);
            canvas.restore();
        }
    }
}
