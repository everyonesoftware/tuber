package com.everyonesoftware.tuber.tv;

import android.animation.ObjectAnimator;
import android.animation.ValueAnimator;
import android.app.Activity;
import android.content.res.ColorStateList;
import android.graphics.Rect;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;

import android.os.Bundle;
import android.view.Gravity;
import android.view.KeyEvent;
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
import com.everyonesoftware.yourtube.TvLibraryPanel;
import com.everyonesoftware.yourtube.TvVideoCard;
import com.everyonesoftware.yourtube.VideoThumbnails;
import java.util.Objects;
import java.util.function.ToIntFunction;

public final class LivingRoomActivity extends Activity {
    private static final int MATCH = ViewGroup.LayoutParams.MATCH_PARENT;
    private static final int WRAP = ViewGroup.LayoutParams.WRAP_CONTENT;
    private static final int RAIL_EXPANDED_DP = 192;
    private static final int RAIL_COLLAPSED_DP = 52;

    private enum Destination {
        HOME(R.string.home), SEARCH(R.string.search), SUBSCRIPTIONS(R.string.subscriptions),
        HISTORY(R.string.history), SETTINGS(R.string.settings), LIKES(R.string.likes), PLAYLISTS(R.string.playlists);

        final int label;
        Destination(int label) { this.label = label; }
    }

    private static final Destination[] RAIL = {Destination.HOME, Destination.SEARCH, Destination.SUBSCRIPTIONS,
            Destination.HISTORY, Destination.LIKES, Destination.PLAYLISTS, Destination.SETTINGS};
    private final View[] destinationActions = new View[Destination.values().length];
    private TvAppearance appearance;
    private TvSettings settingsPanel;
    private View sponsorSettings;
    private android.widget.Switch historyReportingSetting;
    private LinearLayout content;
    private FrameLayout pageViewport;
    private ScrollView scroll;
    private ObjectAnimator shelfScroll;
    private TvSearchPanel searchPanel;
    private TvHomePanel homePanel;
    private TvVideoFeedPanel videoFeeds;
    private TvLibraryPanel library;
    private TvVideoCard.Publications cardPublications;
    private enum AccountCheck { CHECKING, FAILED, READY }
    private AccountCheck accountCheck = AccountCheck.CHECKING;
    private View accountCheckCard, accountSettingsCard, privateFeed;
    private TextView accountCheckStatus, accountCheckRetry;

    private View first;
    private TextView railWordmark, accountAvatar, avatarInitial, accountSettings, accountStatus;
    private boolean railExpanded = true;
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
    private int searchOrigin = R.string.search;
    private int homeFocus = R.string.home;

    @Override protected void onCreate(Bundle state) {
        super.onCreate(state);
        TvDiagnostics.start(this);
        if (state != null) {
            destination = Destination.values()[state.getInt("destination")];
            homeFocus = state.getInt("homeFocus", R.string.home);
            searchReturn = Destination.values()[state.getInt("searchReturn")];
            searchOrigin = state.getInt("searchOrigin", R.string.search);
        }

        appearance = new TvAppearance(this);
        LinearLayout root = row();
        root.setPadding(dp(36), dp(26), dp(36), dp(22));
        appearance.bind(root, p -> root.setBackground(new GradientDrawable(GradientDrawable.Orientation.TR_BL,
                new int[]{p.highlight, p.background, p.background})));

        LinearLayout nav = column();
        root.addView(nav, new LinearLayout.LayoutParams(dp(RAIL_EXPANDED_DP), MATCH));
        ImageView logo = new ImageView(this);
        appearance.bind(logo, p -> logo.setImageResource(p.artwork));
        logo.setFocusable(false);
        logo.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        LinearLayout brand = row();
        brand.setGravity(Gravity.CENTER_VERTICAL);
        var logoSize = new LinearLayout.LayoutParams(dp(38), dp(38));
        logoSize.setMarginStart(dp(7));
        brand.addView(logo, logoSize);
        railWordmark = label(R.string.app_name, 21, p -> p.text, true);
        railWordmark.setFocusable(false);
        var wordmarkSize = new LinearLayout.LayoutParams(WRAP, WRAP);
        wordmarkSize.setMarginStart(dp(11));
        brand.addView(railWordmark, wordmarkSize);
        add(nav, brand, dp(38), 12);
        for (Destination entry : RAIL) {
            TextView item = action(entry.label, entry == Destination.HOME ? this::openHomeFromRail
                    : () -> select(entry, entry.label), true);
            int icon = switch (entry) {
                case HOME -> R.drawable.ic_rail_home;
                case SEARCH -> R.drawable.ic_search;
                case SUBSCRIPTIONS -> R.drawable.ic_rail_subscriptions;
                case HISTORY -> R.drawable.ic_rail_history;
                case LIKES -> R.drawable.ic_rail_likes;
                case PLAYLISTS -> R.drawable.ic_rail_playlists;
                case SETTINGS -> R.drawable.ic_rail_settings;
            };
            item.setCompoundDrawablesRelativeWithIntrinsicBounds(icon, 0, 0, 0);
            item.setCompoundDrawablePadding(dp(12));
            item.setMaxLines(1);
            item.setEllipsize(android.text.TextUtils.TruncateAt.END);
            destinationActions[entry.ordinal()] = item;
            if (entry == Destination.SETTINGS) nav.addView(new View(this), new LinearLayout.LayoutParams(1, 0, 1));
            add(nav, item, dp(47), entry == Destination.SETTINGS ? 0 : 6);
        }
        accountAvatar = action(R.string.switch_accounts, () -> accountPanel.open(accountAvatar), true);
        accountAvatar.setPaddingRelative(dp(56), 0, dp(10), 0);
        accountAvatar.setMaxLines(1);
        accountAvatar.setEllipsize(android.text.TextUtils.TruncateAt.END);
        var avatarSize = new LinearLayout.LayoutParams(MATCH, dp(47));
        avatarSize.topMargin = dp(6);
        avatarFrame = new FrameLayout(this);
        avatarFrame.addView(accountAvatar, new FrameLayout.LayoutParams(MATCH, MATCH));
        avatarInitial = label(0, 18, p -> p.text, true);
        avatarInitial.setGravity(Gravity.CENTER);
        avatarInitial.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        appearance.bind(avatarInitial, p -> {
            var background = TvAppearance.shape(avatarInitial, p.surface, p.accent, 1);
            background.setShape(GradientDrawable.OVAL);
            avatarInitial.setBackground(background);
        });
        avatarFrame.addView(avatarInitial, avatarArtworkSize());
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
        avatarFrame.addView(avatarPhoto, avatarArtworkSize());
        nav.addView(avatarFrame, avatarSize);
        avatarFrame.setVisibility(View.GONE);
        avatars = new VideoThumbnails(nav, R.id.image_binding);

        View divider = new View(this);
        appearance.bind(divider, p -> divider.setBackgroundColor(p.border));
        LinearLayout.LayoutParams ruleSize = new LinearLayout.LayoutParams(dp(1), MATCH);
        ruleSize.leftMargin = dp(16);
        root.addView(divider, ruleSize);
        scroll = new ScrollView(this) {
            private boolean revealAfterLayout;

            @Override public void requestChildFocus(View child, View focused) {
                int before = getScrollY();
                View heading = homeShelfHeading(focused);
                revealAfterLayout = heading != null && (heading.getHeight() == 0 || focused.getHeight() == 0);
                if (heading == null) cancelShelfScroll();
                super.requestChildFocus(child, focused);
                if (heading != null && !revealAfterLayout) {
                    // Replace the card-only reveal before the next frame is drawn.
                    scrollTo(getScrollX(), before);
                    revealHomeShelf(heading, focused);
                }
            }

            @Override protected void onLayout(boolean changed, int left, int top, int right, int bottom) {
                super.onLayout(changed, left, top, right, bottom);
                if (!revealAfterLayout) return;
                revealAfterLayout = false;
                View focused = findFocus();
                View heading = homeShelfHeading(focused);
                if (heading != null) revealHomeShelf(heading, focused);
            }
        };
        scroll.setFocusable(false);
        scroll.setVerticalScrollBarEnabled(false);
        scroll.setFillViewport(true);
        pageViewport = new FrameLayout(this);
        root.addView(pageViewport, new LinearLayout.LayoutParams(0, MATCH, 1));
        pageViewport.addView(scroll, new FrameLayout.LayoutParams(MATCH, MATCH));
        content = column();
        content.setPadding(dp(23), dp(2), dp(5), dp(4));
        scroll.addView(content, new FrameLayout.LayoutParams(MATCH, WRAP));
        setContentView(root);
        root.getViewTreeObserver().addOnGlobalFocusChangeListener((oldFocus, newFocus) ->
                setRailExpanded(nav, nav.hasFocus()));
        hideSystemBars();
        accountPanel = new TvAccountPanel(this, this::updateAccount);
        homePanel = new TvHomePanel(this, accountPanel.accounts(), this::action, accountPanel::restore, this::wireFocus,
                this::updateStartupPhoto, () -> appearance.current().accent, () -> appearance.current().border);
        cardPublications = new TvVideoCard.Publications(pageViewport);
        videoFeeds = new TvVideoFeedPanel(this, accountPanel.accounts(), scroll, this::action, accountPanel::restore,
                () -> accountPanel.open(getCurrentFocus()), () -> appearance.current().accent, () -> appearance.current().border,
                cardPublications, appearance::bindSearchUnderline);
        library = new TvLibraryPanel(this, accountPanel.accounts(), scroll, this::action, accountPanel::restore,
                this::wireFocus);
        // Untagged controls (such as the Search editor) restore to the current page's entry.
        render(state == null ? R.string.home : state.getInt("focused", 0));
        setRailExpanded(nav, nav.hasFocus());
    }

    private void setRailExpanded(LinearLayout nav, boolean expanded) {
        int width = dp(expanded ? RAIL_EXPANDED_DP : RAIL_COLLAPSED_DP);
        var layout = nav.getLayoutParams();
        if (layout.width == width) return;
        railExpanded = expanded;
        layout.width = width;
        nav.setLayoutParams(layout);
        for (Destination entry : RAIL) {
            var button = (TextView) destinationActions[entry.ordinal()];
            button.setText(expanded ? getText(entry.label) : "");
        }
        railWordmark.setVisibility(expanded ? View.VISIBLE : View.GONE);
        updateAccountLabel();
    }

    private FrameLayout.LayoutParams avatarArtworkSize() {
        var size = new FrameLayout.LayoutParams(dp(36), dp(36), Gravity.START | Gravity.CENTER_VERTICAL);
        size.setMarginStart(dp(8));
        return size;
    }

    private boolean belongsToContent(View view) {
        while (view != null) {
            if (view == content) return true;
            view = view.getParent() instanceof View parent ? parent : null;
        }
        return false;
    }

    private boolean isTopHomeCard(View view) {
        return destination == Destination.HOME && homePanel != null && homePanel.isTopShelfCard(view);
    }

    private View homeShelfHeading(View card) {
        return destination == Destination.HOME && homePanel != null ? homePanel.shelfHeadingFor(card) : null;
    }

    private void revealHomeShelf(View heading, View card) {
        if (heading.getHeight() == 0 || card.getHeight() == 0 || scroll.getHeight() == 0) return;
        var title = new Rect(0, 0, heading.getWidth(), heading.getHeight());
        var tile = new Rect(0, 0, card.getWidth(), card.getHeight());
        scroll.offsetDescendantRectToMyCoords(heading, title);
        scroll.offsetDescendantRectToMyCoords(card, tile);
        int bottom = tile.bottom - scroll.getHeight();
        // Fit both when possible. On a short viewport, prioritize the heading.
        int target = isTopHomeCard(card) ? 0 : Math.min(title.top, Math.max(scroll.getScrollY(), bottom));
        cancelShelfScroll();
        if (target == scroll.getScrollY()) return;
        if (!ValueAnimator.areAnimatorsEnabled()) {
            scroll.scrollTo(scroll.getScrollX(), target);
            return;
        }
        shelfScroll = ObjectAnimator.ofInt(scroll, "scrollY", scroll.getScrollY(), target);
        shelfScroll.setDuration(250);
        shelfScroll.start();
    }

    private void cancelShelfScroll() {
        if (shelfScroll != null) shelfScroll.cancel();
        shelfScroll = null;
    }

    @Override public boolean dispatchKeyEvent(KeyEvent event) {
        int key = event.getKeyCode();
        if (event.getAction() == KeyEvent.ACTION_DOWN && key == KeyEvent.KEYCODE_DPAD_RIGHT) {
            View focused = getCurrentFocus();
            if (focused != null && isRailAction(focused)) {
                // Resolve against the current content in case a feed changed while the rail had focus.
                focused.setNextFocusRightId(railReturn().getId());
            }
        }
        if (event.getAction() == KeyEvent.ACTION_DOWN && destination == Destination.HOME
                && (key == KeyEvent.KEYCODE_DPAD_UP || key == KeyEvent.KEYCODE_DPAD_DOWN)) {
            var current = getCurrentFocus();
            if (current != null && belongsToContent(current)) {
                View next = content.findViewById(key == KeyEvent.KEYCODE_DPAD_UP
                        ? current.getNextFocusUpId() : current.getNextFocusDownId());
                // Let requestChildFocus animate the shelf, without a competing native arrow scroll.
                if (next != current && (homeShelfHeading(next) != null || homePanel.isPagingAction(next))
                        && next.requestFocus()) return true;
            }
        }

        return super.dispatchKeyEvent(event);
    }

    private boolean isRailAction(View view) {
        if (view == accountAvatar) return true;
        for (View action : destinationActions) if (view == action) return true;
        return false;
    }

    @Override protected void onStart() {
        super.onStart();
        cardPublications.setActive(true);
        accountPanel.start();
    }

    @Override protected void onStop() {
        cancelShelfScroll();
        cardPublications.setActive(false);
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
        library.close();
        avatars.bindAvatar(avatarPhoto, null);
        avatars.setActive(false);
        avatars.clearCache();
        super.onDestroy();
    }

    void focusSettings() { destinationActions[Destination.SETTINGS.ordinal()].requestFocus(); }

    private void updateStartupPhoto(TvAccounts.Selection expected, String source) {
        if (isFinishing() || isDestroyed() || accountCheck != AccountCheck.READY || currentPhoto != null
                || currentSelection != expected || !expected.isCurrent()) return;
        currentPhoto = source;
        avatars.bindAvatar(avatarPhoto, source);
    }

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
        library.setSelection(null);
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
        if (accountInitialized && !Objects.equals(currentSelection, snapshot.selection())) {
            cardPublications.clearCache();
            if (searchPanel != null) searchPanel.clear();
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
            avatarInitial.setText(new String(Character.toChars(Character.toUpperCase(active.accountLabel().codePointAt(0)))));
            accountAvatar.setContentDescription(getString(R.string.current_profile, active.profileLabel()));
        } else {
            avatarInitial.setText("");
            accountAvatar.setContentDescription(null);
        }
        updateAccountLabel();
        if (accountSettings != null) {
            int action = active == null ? R.string.connect_youtube : R.string.manage_accounts;
            accountSettings.setText(action);
            accountSettings.setContentDescription(getString(action));
            accountStatus.setText(active == null ? R.string.signed_out : R.string.account_connected);
        }
        boolean restoreHomeFocus = destination == Destination.HOME && getCurrentFocus() == accountCheckRetry;
        accountCheck = AccountCheck.READY;
        renderAccountCheck();
        homePanel.setSelection(currentSelection);
        videoFeeds.setSelection(currentSelection);
        library.setSelection(currentSelection);
        wireFocus();
        if (restoreHomeFocus) contentEntry().requestFocus();
    }

    private void updateAccountLabel() {
        accountAvatar.setText(railExpanded && currentAccount != null ? currentAccount.accountLabel() : "");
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
        else if (destination == Destination.PLAYLISTS && library.back()) return;
        else select(Destination.HOME, homeFocus);
    }

    private void closeSearch() {
        destination = searchReturn;
        render(searchOrigin);
    }

    private void openHomeFromRail() {
        if (destination != Destination.HOME) select(Destination.HOME, R.string.home);
        if (accountCheck == AccountCheck.READY) {
            TvDiagnostics.record(TvDiagnostics.Event.HOME_REFRESH);
            homePanel.refreshFromRail();
        }
    }

    private void select(Destination next, int origin) {
        if (next == destination && isLibrary()) {
            TvDiagnostics.record(TvDiagnostics.Event.FEED_REFRESH);
            library.refresh();
            return;
        }
        if (next == destination && (next == Destination.HISTORY || next == Destination.SUBSCRIPTIONS)) {
            TvDiagnostics.record(TvDiagnostics.Event.FEED_REFRESH);
            videoFeeds.refreshActiveFeed();
            return;
        }
        if (next == Destination.SEARCH) {
            if (destination != Destination.SEARCH) {
                searchReturn = destination;
                searchOrigin = origin;
            }
        } else if (destination == Destination.HOME && next != Destination.HOME) homeFocus = origin;
        destination = next;
        // Selecting a destination changes what is displayed; Right moves focus into the page.
        render(origin);
    }

    private void render(int focusLabel) {
        TvDiagnostics.record(switch (destination) {
            case HOME -> TvDiagnostics.Event.HOME;
            case SEARCH -> TvDiagnostics.Event.SEARCH;
            case HISTORY -> TvDiagnostics.Event.HISTORY;
            case SUBSCRIPTIONS -> TvDiagnostics.Event.SUBSCRIPTIONS;
            case LIKES -> TvDiagnostics.Event.LIKES;
            case PLAYLISTS -> TvDiagnostics.Event.PLAYLISTS;
            case SETTINGS -> TvDiagnostics.Event.SETTINGS;
        });
        cancelShelfScroll();
        homePanel.unmount();
        videoFeeds.unmount();
        library.unmount();
        if (destination != Destination.SEARCH && searchPanel != null) searchPanel.hide();
        scroll.setVisibility(destination == Destination.SEARCH ? View.GONE : View.VISIBLE);
        content.removeAllViews();
        scroll.scrollTo(0, 0);
        if (destination == Destination.SETTINGS) {
            add(content, label(R.string.browse, 13, p -> p.accent, true), WRAP, 4);
            add(content, heading(destination.label, 35), WRAP, 13);
        }
        first = null;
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
            case HOME -> homePanel.mount(content);
            case SEARCH -> {
                if (searchPanel == null) searchPanel = new TvSearchPanel(this, pageViewport, this::action,
                        cardPublications, appearance::bindSearchUnderline);
                searchPanel.show();
            }
            case SUBSCRIPTIONS -> mountFeed(TvVideoFeedPanel.Feed.SUBSCRIPTIONS);
            case HISTORY -> mountFeed(TvVideoFeedPanel.Feed.HISTORY);
            case LIKES, PLAYLISTS -> {
                LinearLayout container = column();
                privateFeed = container;
                add(content, container, WRAP, 0);
                library.mount(container, destination == Destination.LIKES, destinationActions[destination.ordinal()]);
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
                first = action(R.string.back_home, () -> select(Destination.HOME, homeFocus));
                content.addView(first, new LinearLayout.LayoutParams(WRAP, dp(43)));
            }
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
            TextView diagnostics = action(R.string.tv_diagnostics, () -> TvDiagnostics.show(this));
            settingsPanel.diagnosticsAction = diagnostics;
            add(content, diagnostics, dp(44), 0);
        }
        renderAccountCheck();
        if (accountCheck == AccountCheck.READY) {
            videoFeeds.setSelection(currentSelection);
            library.setSelection(currentSelection);
        }
        wireFocus();
        View requested = null;
        for (View item : destinationActions) if (item.getTag().equals(focusLabel)) requested = item;
        if (destination == Destination.SEARCH && focusLabel == R.string.search && searchPanel.lastResult() != null) {
            requested = searchPanel.lastResult();
        }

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
        var rail = feed == TvVideoFeedPanel.Feed.SUBSCRIPTIONS ? Destination.SUBSCRIPTIONS : Destination.HISTORY;
        videoFeeds.mount(container, feed, destinationActions[rail.ordinal()]);
    }

    private boolean isLibrary() { return destination == Destination.LIKES || destination == Destination.PLAYLISTS; }

    private View contentEntry() {
        if (destination == Destination.SEARCH) return searchPanel.entry();
        if (accountCheck == AccountCheck.FAILED) return accountCheckRetry;
        if (isLibrary()) {
            View rail = destinationActions[destination.ordinal()];
            return accountCheck == AccountCheck.READY ? library.entry(rail) : rail;
        }
        if (destination == Destination.HOME) {
            return homePanel.entry(destinationActions[Destination.HOME.ordinal()]);
        }
        if (destination == Destination.SUBSCRIPTIONS || destination == Destination.HISTORY) {
            return videoFeeds.entry(destinationActions[destination.ordinal()]);
        }
        return first;
    }

    private View railReturn() {
        View entry = contentEntry();
        if (destination == Destination.SEARCH && searchPanel.lastResult() != null) return searchPanel.lastResult();
        if (accountCheck != AccountCheck.READY) return entry;
        return switch (destination) {
            case HOME -> homePanel.railReturn(entry);
            case SUBSCRIPTIONS -> videoFeeds.subscriptionRailReturn(entry);
            default -> entry;
        };
    }

    private void wireFocus() {
        for (Destination entry : Destination.values()) {
            destinationActions[entry.ordinal()].setSelected(entry == destination);
        }
        View settings = destinationActions[Destination.SETTINGS.ordinal()];
        boolean hasAvatar = avatarFrame.getVisibility() == View.VISIBLE;
        View entry = railReturn();
        for (int i = 0; i < RAIL.length; i++) {
            View item = destinationActions[RAIL[i].ordinal()];
            View up = i == 0 ? item : destinationActions[RAIL[i - 1].ordinal()];
            View down = i + 1 < RAIL.length ? destinationActions[RAIL[i + 1].ordinal()]
                    : hasAvatar ? accountAvatar : item;
            item.setNextFocusUpId(up.getId());
            item.setNextFocusDownId(down.getId());
            item.setNextFocusLeftId(item.getId());
            item.setNextFocusRightId(entry.getId());
        }
        View contentLeft = destinationActions[destination.ordinal()];
        if (first != null) {
            first.setNextFocusLeftId(contentLeft.getId());
            first.setNextFocusRightId(first.getId());
            first.setNextFocusUpId(first.getId());
            first.setNextFocusDownId(first.getId());
        }
        accountAvatar.setNextFocusUpId(settings.getId());
        accountAvatar.setNextFocusDownId(accountAvatar.getId());
        accountAvatar.setNextFocusLeftId(accountAvatar.getId());
        accountAvatar.setNextFocusRightId(entry.getId());
        if (accountSettings != null && accountCheck == AccountCheck.READY) {
            first.setNextFocusUpId(accountSettings.getId());
            accountSettings.setNextFocusDownId(first.getId());
            accountSettings.setNextFocusLeftId(settings.getId());
        }
        if (destination == Destination.SEARCH) searchPanel.wireFocus(contentLeft.getId());
        if (destination == Destination.HOME && accountCheck == AccountCheck.READY) homePanel.wireFocus(contentLeft);
        if (destination != Destination.SEARCH && accountCheck == AccountCheck.FAILED) {
            accountCheckRetry.setNextFocusLeftId(contentLeft.getId());
            accountCheckRetry.setNextFocusUpId(accountCheckRetry.getId());
            accountCheckRetry.setNextFocusDownId(first == null ? accountCheckRetry.getId() : first.getId());
            if (first != null) first.setNextFocusUpId(accountCheckRetry.getId());
        }
        if (settingsPanel != null) {
            View before = accountCheck == AccountCheck.FAILED ? accountCheckRetry : settingsPanel.entry();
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
        return action(name, click, false);
    }

    private TextView action(int name, Runnable click, boolean rail) {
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
            var tint = rail ? TvAppearance.railTint(p) : ColorStateList.valueOf(p.text);
            view.setTextColor(tint);
            view.setCompoundDrawableTintList(tint);
            if (rail || name == R.string.feed_subscriptions_all || name == R.string.library_open_playlist) {
                view.setBackground(TvAppearance.railBackground(view, p));
            } else if (name == R.string.playback_open) view.setBackground(TvAppearance.videoCardBackground(view, p));
            else view.setBackground(TvAppearance.actionBackground(view, p, false));
        });
        view.setOnClickListener(v -> click.run());
        return view;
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
