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
import com.everyonesoftware.yourtube.TvHomePanel;
import com.everyonesoftware.yourtube.TvPlaybackActivity;
import com.everyonesoftware.yourtube.TvSearchPanel;
import com.everyonesoftware.yourtube.TvSponsorBlockSettings;
import com.everyonesoftware.yourtube.TvHistoryPolicy;
import com.everyonesoftware.yourtube.TvVideoFeedPanel;
import com.everyonesoftware.yourtube.VideoThumbnails;
import java.util.Objects;
import java.util.function.ToIntFunction;

public final class LivingRoomActivity extends Activity {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;

    private enum Destination {
        HOME(R.string.home), SEARCH(R.string.search), SUBSCRIPTIONS(R.string.subscriptions),
        HISTORY(R.string.history), SETTINGS(R.string.settings);

        final int label;
        Destination(int label) { this.label = label; }
    }

    private static final Destination[] RAIL = {Destination.HOME, Destination.SUBSCRIPTIONS, Destination.HISTORY};
    private final View[] destinationActions = new View[Destination.values().length];
    private TvAppearance appearance;
    private TvSettings settingsPanel;
    private View sponsorSettings;
    private android.widget.Switch historyReportingSetting;
    private LinearLayout content;
    private ScrollView scroll;
    private TvSearchPanel searchPanel;
    private TvHomePanel homePanel;
    private TvVideoFeedPanel videoFeeds;
    private enum AccountCheck { CHECKING, FAILED, READY }
    private AccountCheck accountCheck = AccountCheck.CHECKING;
    private View accountCheckCard, accountSettingsCard, privateFeed;
    private TextView accountCheckStatus, accountCheckRetry;

    private View first, second;
    private TextView recommendationPlaceholder;
    private TextView accountAvatar, accountSettings, accountStatus;
    private FrameLayout avatarFrame;
    private ImageView avatarPhoto;
    private VideoThumbnails avatars;
    private TvAccountPanel accountPanel;
    private TvAccounts.Account currentAccount;
    private TvAccounts.Selection currentSelection;
    private boolean accountInitialized;
    private String currentPhoto;
    private Destination destination = Destination.HOME;
    private Destination searchReturn = Destination.HOME;
    private int searchOrigin = R.string.open_search;
    private int homeFocus = R.string.open_search;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        if (state != null) {
            destination = Destination.values()[state.getInt("destination")];
            homeFocus = state.getInt("homeFocus", R.string.open_search);
            searchReturn = Destination.values()[state.getInt("searchReturn")];
            searchOrigin = state.getInt("searchOrigin", R.string.open_search);
        }

        appearance = new TvAppearance(this);
        LinearLayout root = column();
        root.setPadding(dp(36), dp(26), dp(36), dp(22));
        appearance.bind(root, p -> root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TR_BL,
                new int[]{p.highlight, p.background, p.background})));

        LinearLayout header = row();
        header.setGravity(Gravity.CENTER_VERTICAL);
        ImageView logo = new ImageView(this);
        appearance.bind(logo, p -> logo.setImageResource(p.artwork));
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(logo, new LinearLayout.LayoutParams(dp(38), dp(38)));
        TextView wordmark = label(R.string.app_name, 25, p -> p.text, true);
        wordmark.setPadding(dp(10), 0, 0, 0);
        header.addView(wordmark, new LinearLayout.LayoutParams(WRAP, WRAP));
        accountAvatar = action(R.string.switch_accounts, () -> accountPanel.open(accountAvatar));
        accountAvatar.setGravity(Gravity.CENTER);
        accountAvatar.setPadding(0, 0, 0, 0);
        accountAvatar.setTextSize(20);
        appearance.bind(accountAvatar, p -> {
            accountAvatar.setTextColor(p.text);
            var background = new StateListDrawable();
            background.addState(new int[]{android.R.attr.state_focused}, avatarShape(p.selected, p.accent, 3));
            background.addState(new int[0], avatarShape(p.surface, p.accent, 1));
            accountAvatar.setBackground(background);
        });
        var avatarSize = new LinearLayout.LayoutParams(dp(44), dp(44));
        avatarSize.leftMargin = dp(12);
        avatarFrame = new FrameLayout(this);
        avatarFrame.addView(accountAvatar, new FrameLayout.LayoutParams(MATCH, MATCH));
        avatarPhoto = new ImageView(this) {
            @Override protected void onDraw(android.graphics.Canvas canvas) {
                if (getDrawable() != null) canvas.drawColor(appearance.current().surface);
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
        appearance.bind(avatarPhoto, p -> avatarPhoto.invalidate());
        avatarFrame.addView(avatarPhoto, new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.CENTER));
        header.addView(avatarFrame, avatarSize);
        avatarFrame.setVisibility(View.GONE);
        avatars = new VideoThumbnails(header, R.id.image_binding);
        header.addView(new View(this), new LinearLayout.LayoutParams(0, 1, 1));
        TextView search = action(R.string.search, () -> select(Destination.SEARCH, R.string.search));
        search.setText("");
        search.setPadding(dp(12), 0, dp(12), 0);
        search.setCompoundDrawablesRelativeWithIntrinsicBounds(R.drawable.ic_search, 0, 0, 0);
        destinationActions[Destination.SEARCH.ordinal()] = search;
        var searchSize = new LinearLayout.LayoutParams(dp(48), dp(44));
        searchSize.rightMargin = dp(8);
        header.addView(search, searchSize);
        TextView settings = action(R.string.settings, () -> select(Destination.SETTINGS, R.string.settings));
        settings.setText("\u2699\uFE0E");
        settings.setTextSize(24);
        settings.setGravity(Gravity.CENTER);
        settings.setPadding(0, 0, 0, 0);
        destinationActions[Destination.SETTINGS.ordinal()] = settings;
        header.addView(settings, new LinearLayout.LayoutParams(dp(48), dp(44)));
        root.addView(header, new LinearLayout.LayoutParams(MATCH, dp(46)));

        LinearLayout body = row();
        LinearLayout.LayoutParams bodySize = new LinearLayout.LayoutParams(MATCH, 0, 1);
        bodySize.topMargin = dp(17);
        root.addView(body, bodySize);
        LinearLayout nav = column();
        body.addView(nav, new LinearLayout.LayoutParams(dp(166), MATCH));
        for (Destination entry : RAIL) {
            View item = action(entry.label, () -> select(entry, entry.label));
            destinationActions[entry.ordinal()] = item;
            add(nav, item, dp(47), 6);
        }

        View divider = new View(this);
        appearance.bind(divider, p -> divider.setBackgroundColor(p.border));
        LinearLayout.LayoutParams ruleSize = new LinearLayout.LayoutParams(dp(1), MATCH);
        ruleSize.leftMargin = dp(16);
        body.addView(divider, ruleSize);
        scroll = new ScrollView(this);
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
        homePanel = new TvHomePanel(this, accountPanel.accounts(), this::action, accountPanel::restore);
        videoFeeds = new TvVideoFeedPanel(this, accountPanel.accounts(), content, this::action, accountPanel::restore,
                () -> accountPanel.open(getCurrentFocus()));
        render(state == null ? R.string.open_search : state.getInt("focused", homeFocus));
    }

    @Override protected void onStart() {
        super.onStart();
        accountPanel.start();
    }

    @Override protected void onStop() {
        accountPanel.stop();
        checkingAccount();
        super.onStop();
    }

    @Override protected void onPause() {
        if (settingsPanel != null) settingsPanel.pauseUpdater();
        super.onPause();
    }

    @Override protected void onDestroy() {
        if (searchPanel != null) searchPanel.close();
        homePanel.destroy();
        videoFeeds.destroy();
        avatars.bindAvatar(avatarPhoto, null);
        avatars.setActive(false);
        avatars.clearCache();
        super.onDestroy();
    }

    void focusSettings() { destinationActions[Destination.SETTINGS.ordinal()].requestFocus(); }

    /** Playback uses only the committed, foreground-verified account selection. */
    public TvAccounts.Selection playbackSelection() {
        return accountCheck == AccountCheck.READY && currentSelection != null && currentSelection.isCurrent()
                ? currentSelection : null;
    }

    public TvAccounts playbackAccounts() { return accountPanel.accounts(); }

    void checkingAccount() {
        accountCheck = AccountCheck.CHECKING;
        homePanel.suspend();
        videoFeeds.suspend();
        renderAccountCheck();
        wireFocus();
    }

    void accountCheckFailed() {
        accountCheck = AccountCheck.FAILED;
        renderAccountCheck();
        wireFocus();
    }

    private void renderAccountCheck() {
        boolean ready = accountCheck == AccountCheck.READY;
        avatarFrame.setVisibility(ready && currentAccount != null ? View.VISIBLE : View.GONE);
        avatars.setActive(ready);
        if (privateFeed != null) privateFeed.setVisibility(ready ? View.VISIBLE : View.GONE);
        if (accountSettingsCard != null) accountSettingsCard.setVisibility(ready ? View.VISIBLE : View.GONE);
        if (recommendationPlaceholder != null) {
            recommendationPlaceholder.setVisibility(ready && currentSelection == null ? View.VISIBLE : View.GONE);
        }
        if (accountCheckCard != null) {
            boolean failed = accountCheck == AccountCheck.FAILED;
            accountCheckStatus.setText(failed ? R.string.account_check_failed : R.string.feed_checking_account);
            accountCheckRetry.setVisibility(failed ? View.VISIBLE : View.GONE);
            accountCheckCard.setVisibility(ready ? View.GONE : View.VISIBLE);
        }
    }

    private void updateAccount(TvAccounts.Directory snapshot) {
        var active = snapshot.active();
        String photo = snapshot.activePhoto();
        if (accountInitialized && !Objects.equals(currentSelection, snapshot.selection()) && searchPanel != null) {
            searchPanel.clear();
        }
        currentSelection = snapshot.selection();
        TvPlaybackActivity.updateResumeSelection(currentSelection);
        accountInitialized = true;
        boolean changed = !Objects.equals(currentAccount, active) || !Objects.equals(currentPhoto, photo);
        currentAccount = active;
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
            accountStatus.setText(active == null ? R.string.signed_out : R.string.account_connected);
        }
        accountCheck = AccountCheck.READY;
        renderAccountCheck();
        homePanel.setSelection(currentSelection);
        videoFeeds.setSelection(currentSelection);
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
        state.putInt("searchReturn", searchReturn.ordinal());
        state.putInt("searchOrigin", searchOrigin);
        View focused = getCurrentFocus();
        if (focused != null && focused.getTag() instanceof Integer label) state.putInt("focused", label);
    }

    @SuppressWarnings("deprecation")
    @Override public void onBackPressed() {
        if (destination == Destination.HOME) super.onBackPressed();
        else if (destination == Destination.SEARCH) closeSearch();
        else select(Destination.HOME, homeFocus);
    }

    private void closeSearch() {
        destination = searchReturn;
        render(searchOrigin);
    }

    private void select(Destination next, int origin) {
        if (next == destination && (next == Destination.HISTORY || next == Destination.SUBSCRIPTIONS)) {
            contentEntry().requestFocus();
            return;
        }
        if (next == Destination.SEARCH) {
            if (destination != Destination.SEARCH) {
                searchReturn = destination;
                searchOrigin = origin;
            }
        } else if (destination == Destination.HOME && next != Destination.HOME) homeFocus = origin;
        destination = next;
        render(next == Destination.HOME ? origin : R.string.back_home);
    }

    private void render(int focusLabel) {
        homePanel.unmount();
        videoFeeds.unmount();
        if (searchPanel != null) {
            searchPanel.close();
            searchPanel = null;
        }
        content.removeAllViews();
        scroll.scrollTo(0, 0);
        add(content, label(R.string.browse, 13, p -> p.accent, true), WRAP, 4);
        add(content, heading(destination == Destination.SEARCH ? R.string.search_youtube : destination.label, 35), WRAP, 13);
        second = null;
        recommendationPlaceholder = null;
        accountSettings = null;
        settingsPanel = null;
        sponsorSettings = null;
        historyReportingSetting = null;
        accountStatus = null;
        accountCheckCard = null;
        accountSettingsCard = null;
        privateFeed = null;
        if (destination != Destination.SEARCH) {
            accountCheckRetry = action(R.string.account_check_retry, accountPanel::restore);
            accountCheckStatus = panel(R.string.account_error_title, R.string.feed_checking_account, accountCheckRetry, 13);
            accountCheckStatus.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
            accountCheckCard = (View) accountCheckStatus.getParent();
        }
        switch (destination) {
            case HOME -> {
                first = action(R.string.open_search, () -> select(Destination.SEARCH, R.string.open_search));
                second = action(R.string.view_subscriptions, () -> select(Destination.SUBSCRIPTIONS, R.string.view_subscriptions));
                recommendationPlaceholder = panel(R.string.recommended, R.string.no_recommendations, first, 13);
                panel(R.string.from_subscriptions, R.string.no_subscriptions, second, 13);
                homePanel.mount(content);
            }
            case SEARCH -> searchPanel = new TvSearchPanel(this, content, this::action);
            case SUBSCRIPTIONS -> {
                add(content, label(R.string.feed_all_subscriptions, 13, p -> p.accent, true), WRAP, 4);
                add(content, heading(R.string.latest_uploads, 21), WRAP, 8);
                mountFeed(TvVideoFeedPanel.Feed.SUBSCRIPTIONS);
            }
            case HISTORY -> {
                add(content, heading(R.string.recently_watched, 21), WRAP, 8);
                mountFeed(TvVideoFeedPanel.Feed.HISTORY);
            }
            case SETTINGS -> {
                settingsPanel = new TvSettings(this, appearance, palette -> appearance.select(palette, content.getRootView()));
                LinearLayout appearanceCard = card(R.string.appearance);
                add(appearanceCard, settingsPanel.themes, WRAP, 0);
                add(content, appearanceCard, WRAP, 12);
                sponsorSettings = action(R.string.sponsor_block_title,
                        () -> TvSponsorBlockSettings.show(this, sponsorSettings));
                add(content, sponsorSettings, dp(44), 12);
                var historyPolicy = TvHistoryPolicy.from(this);
                var historyToggle = new android.widget.Switch(this);
                historyReportingSetting = historyToggle;
                historyToggle.setId(View.generateViewId());
                historyToggle.setText(R.string.tv_history_reporting);
                historyToggle.setTextSize(17);
                historyToggle.setFocusable(true);
                historyToggle.setChecked(historyPolicy.requested());
                appearance.bind(historyToggle, palette -> {
                    historyToggle.setTextColor(palette.text);
                    historyToggle.setBackground(TvAppearance.actionBackground(historyToggle, palette, true));
                    historyToggle.setPaddingRelative(dp(12), 0, dp(12), 0);
                });
                historyToggle.setOnCheckedChangeListener((button, checked) -> {
                    if (!historyPolicy.setRequested(checked)) android.widget.Toast.makeText(this,
                            R.string.tv_history_reporting_save_failed, android.widget.Toast.LENGTH_SHORT).show();
                });
                var reportingCard = card(0);
                add(reportingCard, historyToggle, dp(48), 0);
                add(reportingCard, label(R.string.tv_history_reporting_description, 15, p -> p.muted, false), WRAP, 4);
                add(content, reportingCard, WRAP, 12);
                accountSettings = action(currentAccount == null ? R.string.connect_youtube : R.string.manage_accounts,
                        () -> accountPanel.open(accountSettings));
                accountStatus = panel(R.string.account, currentAccount == null ? R.string.signed_out : R.string.account_connected,
                        accountSettings, 13);
                accountSettingsCard = (View) accountStatus.getParent();
                LinearLayout versionCard = card(0);
                TextView version = label(0, 16, p -> p.text, true);
                version.setText(TvSettings.installedVersion(this));
                add(versionCard, version, WRAP, 0);
                add(content, versionCard, WRAP, 10);
            }
        }
        if (destination == Destination.SEARCH) {
            first = action(searchReturn == Destination.HOME ? R.string.back_home : R.string.back_from_search, this::closeSearch);
            content.addView(first, new LinearLayout.LayoutParams(WRAP, dp(43)));
        } else if (destination != Destination.HOME) {
            first = action(R.string.back_home, () -> select(Destination.HOME, homeFocus));
            var backSize = new LinearLayout.LayoutParams(WRAP, dp(43));
            if (destination == Destination.HISTORY || destination == Destination.SUBSCRIPTIONS) backSize.topMargin = dp(10);
            content.addView(first, backSize);
        }
        if (settingsPanel != null) {
            LinearLayout updateCard = card(0);
            TextView status = label(0, 16, p -> p.muted, false);
            TextView progress = label(0, 16, p -> p.muted, false);
            TextView check = action(R.string.tv_update_check, () -> { });
            add(updateCard, status, WRAP, 4);
            add(updateCard, progress, WRAP, 4);
            add(updateCard, check, dp(44), 0);
            settingsPanel.mountUpdater(this, check, status, progress);
            add(content, updateCard, WRAP, 10);
        }
        renderAccountCheck();
        if (accountCheck == AccountCheck.READY) videoFeeds.setSelection(currentSelection);
        wireFocus();
        View requested = null;
        for (View item : destinationActions) if (item.getTag().equals(focusLabel)) requested = item;
        if (second != null && second.getTag().equals(focusLabel)) requested = second;
        if (requested == null && settingsPanel != null) requested = settingsPanel.restoreFocus(focusLabel);
        if (requested == null && sponsorSettings != null && sponsorSettings.getTag().equals(focusLabel)) {
            requested = sponsorSettings;
        }
        (requested != null ? requested : contentEntry()).requestFocus();
    }

    private void mountFeed(TvVideoFeedPanel.Feed feed) {
        LinearLayout container = column();
        privateFeed = container;
        add(content, container, WRAP, 0);
        videoFeeds.mount(container, feed);
    }

    private View contentEntry() {
        if (searchPanel != null) return searchPanel.entry();
        if (accountCheck == AccountCheck.FAILED) return accountCheckRetry;
        return videoFeeds.entry(first);
    }

    private void wireFocus() {
        for (Destination entry : Destination.values()) {
            destinationActions[entry.ordinal()].setSelected(entry == destination);
        }
        View search = destinationActions[Destination.SEARCH.ordinal()];
        View settings = destinationActions[Destination.SETTINGS.ordinal()];
        boolean hasAvatar = avatarFrame.getVisibility() == View.VISIBLE;
        View headerEntry = hasAvatar ? accountAvatar : settings;
        View entry = contentEntry();
        for (int i = 0; i < RAIL.length; i++) {
            View item = destinationActions[RAIL[i].ordinal()];
            View up = i == 0 ? headerEntry : destinationActions[RAIL[i - 1].ordinal()];
            View down = i == RAIL.length - 1 ? settings : destinationActions[RAIL[i + 1].ordinal()];
            item.setNextFocusUpId(up.getId());
            item.setNextFocusDownId(down.getId());
            item.setNextFocusLeftId(item.getId());
            item.setNextFocusRightId(entry.getId());
        }
        View contentLeft = destinationActions[(destination == Destination.SEARCH ? Destination.HOME : destination).ordinal()];
        for (View item : second == null ? new View[]{first} : new View[]{first, second}) {
            item.setNextFocusLeftId(contentLeft.getId());
            item.setNextFocusRightId(item.getId());
        }
        first.setNextFocusUpId(headerEntry.getId());
        first.setNextFocusDownId(second == null ? first.getId() : second.getId());
        if (second != null) {
            second.setNextFocusUpId(first.getId());
            second.setNextFocusDownId(second.getId());
        }
        View contentEntry = settingsPanel != null && accountCheck != AccountCheck.FAILED ? settingsPanel.entry() : entry;
        search.setNextFocusLeftId(hasAvatar ? accountAvatar.getId() : search.getId());
        search.setNextFocusRightId(settings.getId());
        search.setNextFocusDownId(contentEntry.getId());
        settings.setNextFocusLeftId(search.getId());
        settings.setNextFocusRightId(entry.getId());
        settings.setNextFocusUpId(destinationActions[Destination.HISTORY.ordinal()].getId());
        settings.setNextFocusDownId(contentEntry.getId());
        if (hasAvatar) {
            accountAvatar.setNextFocusDownId(entry.getId());
            accountAvatar.setNextFocusRightId(search.getId());
        }
        if (accountSettings != null && accountCheck == AccountCheck.READY) {
            first.setNextFocusUpId(accountSettings.getId());
            accountSettings.setNextFocusDownId(first.getId());
            accountSettings.setNextFocusUpId(headerEntry.getId());
            accountSettings.setNextFocusLeftId(settings.getId());
        }
        if (searchPanel != null) searchPanel.wireFocus(contentLeft.getId(), search.getId(), first);
        if (destination == Destination.HOME && accountCheck == AccountCheck.READY) homePanel.wireFocus(second, contentLeft.getId());
        videoFeeds.wireFocus(first, contentLeft.getId(), headerEntry.getId());
        if (searchPanel == null && accountCheck == AccountCheck.FAILED) {
            accountCheckRetry.setNextFocusLeftId(contentLeft.getId());
            accountCheckRetry.setNextFocusUpId(headerEntry.getId());
            accountCheckRetry.setNextFocusDownId(first.getId());
            first.setNextFocusUpId(accountCheckRetry.getId());
        }
        if (settingsPanel != null) {
            View before = accountCheck == AccountCheck.FAILED ? accountCheckRetry : headerEntry;
            View after = accountCheck == AccountCheck.READY ? accountSettings : first;
            settingsPanel.wireFocus(before, sponsorSettings, settings);
            settingsPanel.wireUpdater(first, settings);
            sponsorSettings.setNextFocusLeftId(settings.getId());
            sponsorSettings.setNextFocusRightId(sponsorSettings.getId());
            sponsorSettings.setNextFocusDownId(historyReportingSetting.getId());
            historyReportingSetting.setNextFocusUpId(sponsorSettings.getId());
            historyReportingSetting.setNextFocusDownId(after.getId());
            historyReportingSetting.setNextFocusLeftId(settings.getId());
            historyReportingSetting.setNextFocusRightId(historyReportingSetting.getId());
            after.setNextFocusUpId(historyReportingSetting.getId());
            if (accountCheck == AccountCheck.FAILED) accountCheckRetry.setNextFocusDownId(settingsPanel.entry().getId());
        }
    }

    private LinearLayout card(int title) {
        LinearLayout card = column();
        appearance.bind(card, p -> card.setBackground(TvAppearance.shape(card, p.surface, p.border, 1)));
        card.setPadding(dp(14), dp(9), dp(14), dp(9));
        if (title != 0) add(card, heading(title, 21), WRAP, 3);
        return card;
    }

    private TextView panel(int title, int message, View button, int gap) {
        LinearLayout card = card(title);
        TextView status = label(message, 16, p -> p.muted, false);
        add(card, status, WRAP, button == null ? 0 : 7);
        if (button != null) card.addView(button, new LinearLayout.LayoutParams(WRAP, dp(42)));
        add(content, card, WRAP, gap);
        return status;
    }

    private TextView action(int name, Runnable click) {
        TextView view = label(name, 17, p -> p.text, true);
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
        appearance.bind(view, p -> {
            view.setTextColor(p.text);
            view.setCompoundDrawableTintList(ColorStateList.valueOf(p.text));
            view.setBackground(TvAppearance.actionBackground(view, p, false));
        });
        view.setOnClickListener(v -> click.run());
        return view;
    }

    private GradientDrawable avatarShape(int fill, int stroke, int width) {
        GradientDrawable result = TvAppearance.shape(accountAvatar, fill, stroke, width);
        result.setShape(GradientDrawable.OVAL);
        return result;
    }

    private TextView heading(int string, int size) {
        TextView view = label(string, size, p -> p.text, true);
        if (android.os.Build.VERSION.SDK_INT >= 28) view.setAccessibilityHeading(true);
        return view;
    }

    private TextView label(int string, int size, ToIntFunction<TvAppearance.Palette> color, boolean bold) {
        TextView view = new TextView(this);
        if (string != 0) view.setText(string);
        view.setTextSize(size);
        appearance.bind(view, p -> view.setTextColor(color.applyAsInt(p)));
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
