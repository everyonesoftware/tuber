package com.everyonesoftware.tuber.tv;

import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Bundle;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowInsets;
import android.view.WindowInsetsController;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import com.everyonesoftware.yourtube.TvAccounts;
import com.everyonesoftware.yourtube.VideoThumbnails;
import java.util.Objects;

public final class LivingRoomActivity extends Activity {
    // Root Cellar uses the same color roles and artwork as the phone app.
    private static final int BACKGROUND = 0xff22291f, SURFACE = 0xff2b3528;
    private static final int TEXT = 0xfff2f1e4, MUTED = 0xffc5cbba, ACCENT = 0xffc8df9f;
    private static final int BORDER = 0xff465342, SELECTED = 0xff3b4c33;
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private enum Destination {
        HOME(R.string.home), SEARCH(R.string.search), SUBSCRIPTIONS(R.string.subscriptions),
        HISTORY(R.string.history), SETTINGS(R.string.settings);

        final int label;
        Destination(int label) { this.label = label; }
    }

    private final View[] rail = new View[Destination.values().length];
    private LinearLayout content;

    private View first, second;
    private TextView accountAvatar, accountSettings, accountStatus;
    private FrameLayout avatarFrame;
    private ImageView avatarPhoto;
    private VideoThumbnails avatars;
    private TvAccountPanel accountPanel;
    private TvAccounts.Account currentAccount;
    private String currentPhoto;
    private Destination destination = Destination.HOME;
    private int homeFocus = R.string.open_search;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            destination = Destination.values()[state.getInt("destination")];
            homeFocus = state.getInt("homeFocus", R.string.open_search);
        }

        LinearLayout root = column();
        root.setPadding(dp(36), dp(26), dp(36), dp(22));
        root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TR_BL,
                new int[]{0xff34412c, BACKGROUND, BACKGROUND}));

        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        logo.setImageResource(R.drawable.tuber_root_cellar);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(logo, new LinearLayout.LayoutParams(dp(38), dp(38)));
        TextView wordmark = label(R.string.app_name, 25, TEXT, true);
        wordmark.setPadding(dp(10), 0, 0, 0);
        header.addView(wordmark, new LinearLayout.LayoutParams(WRAP, WRAP));
        accountAvatar = action(R.string.switch_accounts, () -> accountPanel.open(accountAvatar));
        accountAvatar.setGravity(Gravity.CENTER);
        accountAvatar.setPadding(0, 0, 0, 0);
        accountAvatar.setTextSize(20);
        var avatarBackground = new StateListDrawable();
        avatarBackground.addState(new int[]{android.R.attr.state_focused}, avatarShape(SELECTED, ACCENT, 3));
        avatarBackground.addState(new int[0], avatarShape(SURFACE, ACCENT, 1));
        accountAvatar.setBackground(avatarBackground);
        var avatarSize = new LinearLayout.LayoutParams(dp(44), dp(44));
        avatarSize.leftMargin = dp(12);
        avatarFrame = new FrameLayout(this);
        avatarFrame.addView(accountAvatar, new FrameLayout.LayoutParams(MATCH, MATCH));
        avatarPhoto = new ImageView(this) {
            @Override protected void onDraw(android.graphics.Canvas canvas) {
                if (getDrawable() != null) canvas.drawColor(SURFACE);
                super.onDraw(canvas);
            }
        };
        avatarPhoto.setScaleType(ImageView.ScaleType.CENTER_CROP);
        avatarPhoto.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        avatarPhoto.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View view, android.graphics.Outline outline) {
                outline.setOval(0, 0, view.getWidth(), view.getHeight());
            }
        });
        avatarPhoto.setClipToOutline(true);
        avatarFrame.addView(avatarPhoto, new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER));
        header.addView(avatarFrame, avatarSize);
        avatarFrame.setVisibility(View.GONE);
        avatars = new VideoThumbnails(header, R.id.image_binding);
        header.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        TextView settings = action(R.string.settings, () -> select(Destination.SETTINGS, R.string.settings));
        settings.setText("\u2699\uFE0E");
        settings.setTextSize(24);
        settings.setGravity(Gravity.CENTER);
        settings.setPadding(0, 0, 0, 0);
        rail[Destination.SETTINGS.ordinal()] = settings;
        header.addView(settings, new LinearLayout.LayoutParams(dp(48), dp(44)));
        root.addView(header, new LinearLayout.LayoutParams(MATCH, dp(46)));

        LinearLayout body = row();
        LinearLayout.LayoutParams bodySize = new LinearLayout.LayoutParams(MATCH, 0, 1);
        bodySize.topMargin = dp(17);
        root.addView(body, bodySize);
        LinearLayout nav = column();
        body.addView(nav, new LinearLayout.LayoutParams(dp(166), MATCH));
        for (Destination entry : Destination.values()) {
            if (entry == Destination.SETTINGS) continue;
            View item = action(entry.label, () -> select(entry, entry.label));
            rail[entry.ordinal()] = item;
            add(nav, item, dp(47), 6);
        }

        View divider = new View(this);
        divider.setBackgroundColor(BORDER);
        LinearLayout.LayoutParams ruleSize = new LinearLayout.LayoutParams(dp(1), MATCH);
        ruleSize.leftMargin = dp(16);
        body.addView(divider, ruleSize);
        ScrollView scroll = new ScrollView(this);
        scroll.setFocusable(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        body.addView(scroll, new LinearLayout.LayoutParams(0, MATCH, 1));
        content = column();
        content.setPadding(dp(23), dp(2), dp(5), dp(4));
        scroll.addView(content, new FrameLayout.LayoutParams(MATCH, WRAP));
        setContentView(root);
        hideSystemBars();
        accountPanel = new TvAccountPanel(this, this::updateAccount);
        render(state == null ? R.string.open_search : state.getInt("focused", homeFocus));
        accountPanel.restore();
    }

    @Override protected void onDestroy() {
        avatars.bindAvatar(avatarPhoto, null);
        avatars.setActive(false);
        avatars.clearCache();
        if (accountPanel != null) accountPanel.destroy();
        super.onDestroy();
    }

    void focusSettings() { rail[Destination.SETTINGS.ordinal()].requestFocus(); }

    private void updateAccount(TvAccounts.Directory snapshot) {
        var active = snapshot.active();
        String photo = snapshot.activePhoto();
        boolean changed = !Objects.equals(currentAccount, active) || !Objects.equals(currentPhoto, photo);
        currentAccount = active;
        avatarFrame.setVisibility(active == null ? View.GONE : View.VISIBLE);
        if (changed) {
            currentPhoto = photo;
            avatars.clearCache();
            // Rebinding retires the previous request, including a late fetch/decode completion.
            avatars.bindAvatar(avatarPhoto, photo);
        }
        if (active != null) {
            accountAvatar.setText(new String(Character.toChars(Character.toUpperCase(active.accountLabel().codePointAt(0)))));
            accountAvatar.setContentDescription(getString(R.string.current_profile, active.profileLabel()));
        } else {
            accountAvatar.setText("");
            accountAvatar.setContentDescription(null);
        }
        if (accountSettings != null) {
            int action = active == null ? R.string.connect_youtube : R.string.manage_accounts;
            accountSettings.setText(action);
            accountSettings.setContentDescription(getString(action));
            accountStatus.setText(active == null ? R.string.signed_out : R.string.accounts_only);
        }
        wireFocus();
    }

    @SuppressWarnings("deprecation")
    private void hideSystemBars() {
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            WindowInsetsController controller = getWindow().getInsetsController();
            if (controller != null) controller.hide(WindowInsets.Type.systemBars());
        } else {
            getWindow().getDecorView().setSystemUiVisibility(View.SYSTEM_UI_FLAG_FULLSCREEN
                    | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
        }
    }

    @Override protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putInt("destination", destination.ordinal());
        state.putInt("homeFocus", homeFocus);
        View focused = getCurrentFocus();
        if (focused != null && focused.getTag() instanceof Integer label) state.putInt("focused", label);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (destination == Destination.HOME) super.onBackPressed();
        else select(Destination.HOME, homeFocus);
    }

    private void select(Destination next, int origin) {
        if (destination == Destination.HOME && next != Destination.HOME) homeFocus = origin;
        destination = next;
        render(next == Destination.HOME ? origin : R.string.back_home);
    }

    private void render(int focusLabel) {
        content.removeAllViews();
        add(content, label(R.string.browse, 13, ACCENT, true), WRAP, 4);
        add(content, heading(destination == Destination.SEARCH ? R.string.search_youtube : destination.label, 35), WRAP, 13);
        second = null;
        accountSettings = null;
        accountStatus = null;
        switch (destination) {
            case HOME -> {
                first = action(R.string.open_search, () -> select(Destination.SEARCH, R.string.open_search));
                second = action(R.string.view_subscriptions, () -> select(Destination.SUBSCRIPTIONS, R.string.view_subscriptions));
                panel(R.string.recommended, R.string.no_recommendations, first, 13);
                panel(R.string.from_subscriptions, R.string.no_subscriptions, second, 0);
            }
            case SEARCH -> panel(0, R.string.search_unavailable, null, 13);
            case SUBSCRIPTIONS -> panel(R.string.latest_uploads, R.string.no_subscriptions, null, 13);
            case HISTORY -> panel(R.string.recently_watched, R.string.no_history, null, 13);
            case SETTINGS -> {
                panel(R.string.appearance, R.string.root_cellar, null, 12);
                accountSettings = action(currentAccount == null ? R.string.connect_youtube : R.string.manage_accounts,
                        () -> accountPanel.open(accountSettings));
                accountStatus = panel(R.string.account, currentAccount == null ? R.string.signed_out : R.string.accounts_only,
                        accountSettings, 13);
            }
        }
        if (destination != Destination.HOME) {
            first = action(R.string.back_home, () -> select(Destination.HOME, homeFocus));
            content.addView(first, new LinearLayout.LayoutParams(WRAP, dp(43)));
        }
        wireFocus();
        View requested = null;
        for (View item : rail) if (item.getTag().equals(focusLabel)) requested = item;
        if (second != null && second.getTag().equals(focusLabel)) requested = second;
        (requested != null ? requested : first).requestFocus();
    }

    private void wireFocus() {
        for (Destination entry : Destination.values()) {
            int i = entry.ordinal();
            View item = rail[i];
            item.setSelected(entry == destination);
            item.setNextFocusUpId(rail[(i + rail.length - 1) % rail.length].getId());
            item.setNextFocusDownId(rail[(i + 1) % rail.length].getId());
            item.setNextFocusLeftId(item.getId());
            item.setNextFocusRightId(first.getId());
        }
        for (View item : second == null ? new View[]{first} : new View[]{first, second}) {
            item.setNextFocusLeftId(rail[destination.ordinal()].getId());
            item.setNextFocusRightId(item.getId());
        }
        first.setNextFocusUpId(rail[Destination.SETTINGS.ordinal()].getId());
        first.setNextFocusDownId(second == null ? first.getId() : second.getId());
        if (second != null) {
            second.setNextFocusUpId(first.getId());
            second.setNextFocusDownId(second.getId());
        }
        View settings = rail[Destination.SETTINGS.ordinal()];
        View headerEntry = currentAccount == null ? settings : accountAvatar;
        rail[Destination.HOME.ordinal()].setNextFocusUpId(headerEntry.getId());
        View contentEntry = accountSettings == null ? first : accountSettings;
        settings.setNextFocusDownId(contentEntry.getId());
        if (currentAccount != null) {
            settings.setNextFocusLeftId(accountAvatar.getId());
            first.setNextFocusUpId(accountAvatar.getId());
            accountAvatar.setNextFocusDownId(first.getId());
            accountAvatar.setNextFocusRightId(settings.getId());
        }
        if (accountSettings != null) {
            first.setNextFocusUpId(accountSettings.getId());
            accountSettings.setNextFocusDownId(first.getId());
            accountSettings.setNextFocusUpId(currentAccount == null ? settings.getId() : accountAvatar.getId());
            accountSettings.setNextFocusLeftId(settings.getId());
        }
    }

    private TextView panel(int title, int message, View button, int gap) {
        LinearLayout card = column();
        card.setBackground(shape(SURFACE, BORDER, 1));
        card.setPadding(dp(14), dp(9), dp(14), dp(9));
        if (title != 0) add(card, heading(title, 21), WRAP, 3);
        TextView status = label(message, 16, MUTED, false);
        add(card, status, WRAP, button == null ? 0 : 7);
        if (button != null) card.addView(button, new LinearLayout.LayoutParams(WRAP, dp(42)));
        add(content, card, WRAP, gap);
        return status;
    }

    private TextView action(int name, Runnable click) {
        TextView view = label(name, 17, TEXT, true);
        view.setId(View.generateViewId());
        view.setTag(name);
        view.setFocusable(true);
        view.setGravity(Gravity.CENTER_VERTICAL);
        view.setPadding(dp(14), 0, dp(14), 0);
        view.setContentDescription(getText(name));
        view.setAccessibilityDelegate(new View.AccessibilityDelegate() {
            @Override public void onInitializeAccessibilityNodeInfo(View host,
                    android.view.accessibility.AccessibilityNodeInfo info) {
                super.onInitializeAccessibilityNodeInfo(host, info);
                info.setClassName("android.widget.Button");
            }
        });
        StateListDrawable background = new StateListDrawable();
        background.addState(new int[]{android.R.attr.state_focused}, shape(SELECTED, ACCENT, 3));
        background.addState(new int[]{android.R.attr.state_selected}, shape(SELECTED, BORDER, 1));
        background.addState(new int[0], shape(SURFACE, BORDER, 1));
        view.setBackground(background);
        view.setOnClickListener(v -> click.run());
        return view;
    }

    private GradientDrawable shape(int fill, int stroke, int width) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(fill);
        drawable.setCornerRadius(dp(10));
        drawable.setStroke(dp(width), ColorStateList.valueOf(stroke));
        return drawable;
    }

    private GradientDrawable avatarShape(int fill, int stroke, int width) {
        GradientDrawable result = shape(fill, stroke, width);
        result.setShape(GradientDrawable.OVAL);
        return result;
    }

    private TextView heading(int string, int size) {
        TextView view = label(string, size, TEXT, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
        return view;
    }

    private TextView label(int string, int size, int color, boolean bold) {
        TextView view = new TextView(this);
        view.setText(string);
        view.setTextSize(size);
        view.setTextColor(color);
        if (bold) view.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        return view;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout row() { return new LinearLayout(this); }

    private void add(LinearLayout parent, View view, int height, int marginBottom) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(MATCH, height);
        params.bottomMargin = dp(marginBottom);
        parent.addView(view, params);
    }

    private int dp(int size) { return Math.round(size * getResources().getDisplayMetrics().density); }
}
