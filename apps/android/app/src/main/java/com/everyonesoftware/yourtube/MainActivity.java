package com.everyonesoftware.yourtube;

import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.pm.ActivityInfo;
import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.graphics.drawable.RippleDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.ImageButton;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Switch;
import android.widget.TextView;
import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.core.view.WindowInsetsControllerCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.ContentDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.analytics.AnalyticsListener;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;

import androidx.media3.ui.PlayerView;
import java.net.URI;
import java.util.Collections;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import net.everyonesoftware.android.updates.GitHubApkClient;

@UnstableApi
public final class MainActivity extends ComponentActivity {
    static YouTubeAuth authForTest;
    static PlaybackAccountActions.Backend videoActionsForTest;
    static VideoAccountClient channelActionsForTest;
    static Consumer<URI> browserForTest;
    static PublicVideoSource.Resolver resolverForTest;
    static GitHubApkClient updateClientForTest;
    static AndroidUpdateModel.InstallSupport updateInstallerForTest;
    private final ActivityResultLauncher<String> videoPicker = registerForActivityResult(
            new ActivityResultContracts.GetContent(), this::openDocument);
    private PlayerView stage;
    private PlayerOverlay overlay;
    private PlayerCaptions captions;
    private PlaybackAccountActions accountActions;
    private ChannelSubscriptionActions channelActions;
    private boolean accountPlaybackReady;
    private PlayerChapterPanel chapterPanel;
    private List<VideoChapters.Chapter> chapters = Collections.emptyList();
    private boolean chaptersOpen;
    private PlaybackStartup startup;
    private AlertDialog playerOptions;
    private PlayerFlyout playerMenu;
    private boolean fullscreen;
    private int windowedOrientation;
    private WindowInsetsCompat latestInsets;
    private int normalPadding;
    private TextView status;
    private ExoPlayer player;
    private MediaSource source;
    private final ExecutorService onlineWorker = Executors.newFixedThreadPool(2);
    private YouTubeAuth.Video onlineVideo;
    private YouTubeAuth.Identity onlineOwner;
    private PlaybackHistory watchHistory;
    private PlaybackHistory closingWatchHistory;
    private SponsorBlockSettings sponsorSettings;
    private SponsorBlockPlayback sponsorPlayback;
    private boolean finishingAfterWatch;
    private boolean updateHistory = true;
    private final Handler watchClock = new Handler(Looper.getMainLooper());
    private final Runnable watchTick = this::sampleWatchHistory;
    private PublicVideoSource.Attempt onlineAttempt;
    private int onlineError;
    private long resumePosition;
    private int resumePercent;
    private boolean started;
    private boolean playWhenAttached;
    private boolean local;
    private boolean resumed;
    // Arm only the activity that launched the browser. Recreation keeps the manual fallback.
    private boolean browserReturnArmed;
    private boolean browserFocusLost;
    private SignInModel signIn;
    private SignInScreen accountScreen;
    private PhoneTheme theme;
    private ScrollView settings;
    private AndroidUpdatesSettings updatesSettings;
    private ImageButton settingsButton;
    private LinearLayout settingsAccount;

    private VideoPublicationDates publicationDates;
    private java.time.LocalDate onlinePublicationDate;
    private ViewGroup destinations;
    private PhoneTabs tabs;
    private PhoneTabs.Page page = PhoneTabs.Page.Home;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        stage = findViewById(R.id.player);
        overlay = findViewById(R.id.player_overlay);
        captions = new PlayerCaptions(overlay);
        chapterPanel = findViewById(R.id.player_chapters);
        status = findViewById(R.id.status);
        local = savedInstanceState != null && savedInstanceState.getBoolean("local");
        if (savedInstanceState != null) {
            updateHistory = savedInstanceState.getBoolean("updateHistory", true);
            try { page = PhoneTabs.Page.valueOf(savedInstanceState.getString("tab", PhoneTabs.Page.Home.name())); }
            catch (IllegalArgumentException ignored) { page = PhoneTabs.Page.Home; }
        }
        View root = findViewById(R.id.root);
        theme = new PhoneTheme(this);
        theme.bind(root, p -> {
            root.setBackgroundColor(p.background);
            getWindow().setBackgroundDrawable(new ColorDrawable(p.background));
        });
        ImageView mark = findViewById(R.id.brand_mark);
        TextView brand = findViewById(R.id.brand_title);
        theme.bind(mark, p -> mark.setImageResource(p.artwork));
        theme.bind(brand, p -> brand.setTextColor(p.text));
        theme.bind(status, p -> status.setTextColor(p.muted));
        TextView localHint = findViewById(R.id.local_hint);
        theme.bind(localHint, p -> localHint.setTextColor(p.muted));
        TextView channel = findViewById(R.id.online_channel);
        theme.bind(channel, p -> channel.setTextColor(p.accent));
        settingsButton = findViewById(R.id.settings_button);
        theme.bind(settingsButton, p -> {
            settingsButton.setImageTintList(ColorStateList.valueOf(p.text));
            settingsButton.setBackground(new RippleDrawable(ColorStateList.valueOf(p.selected), null,
                    PhoneTheme.shape(settingsButton, p.surface, p.surface, 0)));
        });
        Button openVideo = findViewById(R.id.open_video);
        bindAction(openVideo, true);
        TextView onlineTitle = findViewById(R.id.online_title);
        theme.bind(onlineTitle, p -> onlineTitle.setTextColor(p.text));
        Button retryOnline = findViewById(R.id.retry_online);
        bindAction(retryOnline, true);
        retryOnline.setOnClickListener(v -> retryOnlinePlayback());
        Button openYouTube = findViewById(R.id.open_youtube);
        bindAction(openYouTube, false);
        openYouTube.setOnClickListener(v -> {
            if (onlineVideo == null || onlineError == 0) return;
            try { openBrowser(HistoryResults.watchUri(onlineVideo.videoId())); }
            catch (ActivityNotFoundException | SecurityException ignored) {
                status.setText(R.string.auth_history_open_error);
            }
        });
        tabs = new PhoneTabs(findViewById(R.id.phone_tabs), theme, this::selectPage);
        playerAction(R.id.back_from_local, this::closePlayer);
        chapterPanel.bind(theme, this::seekChapter, () -> setChaptersOpen(false));
        overlay.bind(stage, theme, this::openPlaybackProgress,
                this::closePlayer, this::togglePlayback, this::openPlayerAction, this::openPlayerVolume,
                () -> setChaptersOpen(!chaptersOpen), chapterPanel::setCurrent);
        LinearLayout portraitActions = findViewById(R.id.portrait_account_actions);
        overlay.bindPortraitAccountActions(portraitActions, findViewById(R.id.account_actions_fallback));
        accountActions = new PlaybackAccountActions(this, theme, portraitActions,
                findViewById(R.id.video_account_notice), findViewById(R.id.dismiss_video_account_notice), overlay,
                authForTest == null ? PlaybackAccountActions.provider() : videoActionsForTest, overlay::armHide);
        findViewById(R.id.local_player).addOnLayoutChangeListener((view, l, t, r, b, oldL, oldT, oldR, oldB) ->
                overlay.setViewportHeight(b - t));
        sponsorSettings = new SponsorBlockSettings(this);
        sponsorPlayback = new SponsorBlockPlayback(sponsorSettings, overlay, () -> {
            if (watchHistory != null) watchHistory.breakSegment();
        });
        View buffering = stage.findViewById(androidx.media3.ui.R.id.exo_buffering);
        if (buffering instanceof ProgressBar indicator) {
            theme.bind(indicator, p -> indicator.setIndeterminateTintList(ColorStateList.valueOf(p.accent)));
        }
        destinations = findViewById(R.id.destinations);
        settings = findViewById(R.id.theme_settings);
        var settingsContent = ThemeSettings.bind(settings, theme, palette -> {
            if (theme.select(palette)) theme.applyTo(root);
        });
        settingsAccount = new LinearLayout(this);
        settingsAccount.setOrientation(LinearLayout.VERTICAL);
        var accountLayout = new LinearLayout.LayoutParams(-1, -2);
        accountLayout.topMargin = PhoneTheme.dp(settings, 20);
        settingsAccount.setVisibility(View.GONE);
        settingsContent.addView(settingsAccount, accountLayout);
        var updatesCard = new LinearLayout(this);
        var cardLayout = new LinearLayout.LayoutParams(-1, -2);
        cardLayout.topMargin = PhoneTheme.dp(settings, 24);
        settingsContent.addView(updatesCard, cardLayout);
        var historyToggle = new Switch(this);
        historyToggle.setSaveEnabled(false);
        historyToggle.setTag("watchHistoryToggle");
        historyToggle.setText(R.string.settings_update_history);
        historyToggle.setMinHeight(PhoneTheme.dp(settings, 48));
        historyToggle.setChecked(updateHistory);
        theme.bind(historyToggle, p -> historyToggle.setTextColor(p.text));
        historyToggle.setOnCheckedChangeListener((button, enabled) -> {
            updateHistory = enabled;
            if (!enabled) {
                watchClock.removeCallbacks(watchTick);
                if (watchHistory != null) watchHistory.disable();
                if (closingWatchHistory != null) closingWatchHistory.retire();
                closingWatchHistory = null;
            } else startWatchSampling();
        });
        settingsContent.addView(historyToggle, new LinearLayout.LayoutParams(-1, -2));
        var historyDescription = new TextView(this);
        historyDescription.setText(R.string.settings_update_history_description);
        theme.bind(historyDescription, p -> historyDescription.setTextColor(p.muted));
        settingsContent.addView(historyDescription);
        sponsorSettings.bind(settingsContent, theme, this::openBrowser, this::startSponsorPlayback);
        var updates = new ViewModelProvider(this).get(AndroidUpdateModel.class);
        updatesSettings = new AndroidUpdatesSettings(this, updatesCard, theme, this::openBrowser, updates);
        settingsButton.setOnClickListener(v -> setSettingsOpen(!settings.isShown()));

        normalPadding = root.getPaddingLeft();
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, windowInsets) -> {
            latestInsets = windowInsets;
            applyPlayerInsets(view);
            return windowInsets;
        });
        openVideo.setOnClickListener(v -> {
            if (player != null) player.pause();
            try {
                videoPicker.launch("video/*");
            } catch (ActivityNotFoundException ignored) {
                localHint.setText(R.string.picker_error);
            }
        });
        signIn = new ViewModelProvider(this).get(SignInModel.class);
        publicationDates = new VideoPublicationDates(root);
        channelActions = new ChannelSubscriptionActions(this, signIn, theme,
                authForTest == null ? new VideoAccountClient() : channelActionsForTest,
                accountActions.subscriptionButton(), overlay.subscriptionButton(), this::renderOnlineByline, overlay::armHide);
        accountScreen = new SignInScreen(this, signIn, this::openBrowser, this::openOnline, () -> setLocal(true), theme,
                publicationDates, this::openCardChannelActions);
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (fullscreen) { setFullscreen(false); return; }
                if (settings.isShown()) { setSettingsOpen(false); return; }
                if (chaptersOpen) { setChaptersOpen(false); return; }
                if (local) { closePlayer(); return; }
                if (accountScreen.closeSearch()) return;
                switch (signIn.screen) {
                    case REQUEST, CODE, BROWSER, APPROVAL, WAITING, ACCOUNTS, CHOOSE -> signIn.cancel();
                    case ERROR -> {
                        if (signIn.retry == SignInModel.Retry.BEGIN) signIn.cancel();
                        else if (signIn.retry == SignInModel.Retry.HISTORY && page != PhoneTabs.Page.Home) selectPage(PhoneTabs.Page.Home);
                        else if (signIn.retry == SignInModel.Retry.HISTORY) finish();
                        else setLocal(true);
                    }
                    default -> {
                        if (page != PhoneTabs.Page.Home) selectPage(PhoneTabs.Page.Home);
                        else finish();
                    }
                }
            }
        });
        signIn.connect(authForTest != null ? authForTest : new TvYouTubeAuth(),
                new YouTubeLoginStore(getApplicationContext()), this::renderDestination, this::renderHomeChange);
        if (savedInstanceState != null && savedInstanceState.getBoolean("settingsOpen")) setSettingsOpen(true);
        // Restored view state can also follow process death; only the retained model guards startup.
        updates.checkOnLaunch(updateClientForTest, updateInstallerForTest);
    }

    private void playerAction(int id, Runnable action) {
        Button button = findViewById(id);
        bindAction(button, false);
        button.setTextSize(21);
        button.setPadding(0, 0, 0, 0);
        button.setOnClickListener(v -> action.run());
    }

    private void bindAction(Button button, boolean primary) {
        button.setAllCaps(false);
        button.setMinHeight(PhoneTheme.dp(button, 48));
        theme.bind(button, palette -> {
            PhoneTheme.styleAction(button, palette, primary);
        });
        button.setPaddingRelative(PhoneTheme.dp(button, 14), PhoneTheme.dp(button, 6),
                PhoneTheme.dp(button, 14), PhoneTheme.dp(button, 6));
    }

    private void setSettingsOpen(boolean open) {
        if (!open) updatesSettings.abandonInstall();
        if (open) {
            dismissPlayerPanels();
            accountActions.clear();
            channelActions.clearCard();
            channelActions.clearWatch();
            chaptersOpen = false;
            renderAccountSettings();
        }
        // Keep the destination and video surface mounted, but out of the focus/a11y order.
        destinations.setDescendantFocusability(open ? ViewGroup.FOCUS_BLOCK_DESCENDANTS : ViewGroup.FOCUS_BEFORE_DESCENDANTS);
        if (open) {
            View focus = destinations.findFocus();
            if (focus != null) {
                getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focus.getWindowToken(), 0);
                focus.clearFocus();
            }
        }
        destinations.setImportantForAccessibility(open ? View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
                : View.IMPORTANT_FOR_ACCESSIBILITY_AUTO);
        settings.setVisibility(open ? View.VISIBLE : View.GONE);
        signIn.showSubscriptions(page == PhoneTabs.Page.Subscriptions && !open, false);
        settingsButton.setImageResource(open ? R.drawable.player_close : R.drawable.ic_settings_gear);
        settingsButton.setContentDescription(getText(open ? R.string.close_settings : R.string.settings));
        settingsButton.setTooltipText(settingsButton.getContentDescription());
        renderChrome();
        if (!open && page == PhoneTabs.Page.Subscriptions) renderDestination();
        if (!settingsButton.isInTouchMode() && settingsButton.isShown()) settingsButton.requestFocus();
    }

    private void renderAccountSettings() {
        accountScreen.renderAccountSettings(settingsAccount, () -> setSettingsOpen(false), () -> {
            if (local) closePlayer();
            selectPage(PhoneTabs.Page.History);
        });
    }

    private void openBrowser(URI uri) {
        boolean activation = awaitingApproval() && YouTubeAuth.allowedActivation(uri);
        if (activation) {
            browserReturnArmed = true;
            browserFocusLost = false;
        }
        try {
            if (browserForTest != null) browserForTest.accept(uri);
            else startActivity(new Intent(Intent.ACTION_VIEW, Uri.parse(uri.toASCIIString()))
                    .addCategory(Intent.CATEGORY_BROWSABLE));
        } catch (ActivityNotFoundException | SecurityException failure) {
            if (activation) browserReturnArmed = false;
            throw failure;
        }
    }

    @Override public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (!awaitingApproval()) return;
        if (!hasFocus) browserFocusLost = browserReturnArmed;
        else maybeCheckApproval();
    }

    @Override protected void onPostResume() {
        super.onPostResume();
        resumed = true;
        // Focus can return before onPostResume, or afterwards (including split-screen).
        if (hasWindowFocus()) maybeCheckApproval();
    }

    @Override protected void onPause() {
        resumed = false;
        if (browserReturnArmed && awaitingApproval()) browserFocusLost = true;
        super.onPause();
    }

    private boolean awaitingApproval() {
        return !local && signIn != null && signIn.screen == SignInModel.Screen.BROWSER;
    }

    private void maybeCheckApproval() {
        if (!resumed || !awaitingApproval()) return;
        if (!browserReturnArmed) {
            // A recreated foreground activity cannot know whether approval was completed.
            signIn.offerManualApproval();
            return;
        }
        if (!browserFocusLost) return;
        browserReturnArmed = false;
        browserFocusLost = false;
        signIn.checkApproval(true);
    }

    private void setLocal(boolean next) {
        if (!next) {
            chaptersOpen = false;
            setFullscreen(false);
            dismissPlayerPanels();
        }
        local = next;
        renderChrome();
    }

    private void applyPlayerInsets(View root) {
        int types = WindowInsetsCompat.Type.displayCutout();
        if (!fullscreen) types |= WindowInsetsCompat.Type.systemBars();
        if (!local && accountScreen != null && accountScreen.isEditingSearch()) types |= WindowInsetsCompat.Type.ime();
        Insets insets = latestInsets == null ? Insets.NONE : latestInsets.getInsets(types);
        int padding = fullscreen || local && !settings.isShown() && (source != null || onlineVideo != null) ? 0 : normalPadding;
        root.setPadding(padding + insets.left, padding + insets.top, padding + insets.right, padding + insets.bottom);
    }

    private void setFullscreen(boolean next) {
        if (fullscreen == next) return;
        dismissPlayerPanels();
        channelActions.presenterChanged();
        chaptersOpen = false;
        fullscreen = next;
        View root = findViewById(R.id.root);
        resetPlayerViewport();
        var controller = WindowCompat.getInsetsController(getWindow(), root);
        // Keep the Activity, PlayerView and attached source; rotate only the window.
        if (next) {
            windowedOrientation = getRequestedOrientation();
            controller.setSystemBarsBehavior(WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE);
            controller.hide(WindowInsetsCompat.Type.systemBars());
            setRequestedOrientation(ActivityInfo.SCREEN_ORIENTATION_USER_LANDSCAPE);
        } else {
            controller.show(WindowInsetsCompat.Type.systemBars());
            setRequestedOrientation(windowedOrientation);
        }
        applyPlayerInsets(root);
        ViewCompat.requestApplyInsets(root);
        renderChrome();
    }

    private void dismissPlayerPanels() {
        if (accountActions != null) accountActions.dismiss();
        if (playerMenu != null) playerMenu.dismiss();
        if (startup != null) startup.dismiss();
        if (playerOptions != null) {
            var closing = playerOptions;
            playerOptions = null;
            closing.dismiss();
        }
    }

    private void showPlayerOptions(AlertDialog options) {
        dismissPlayerPanels();
        playerOptions = options;
        options.setOnDismissListener(dialog -> {
            if (playerOptions == options) {
                playerOptions = null;
                overlay.armHide();
            }
        });
        options.show();
    }

    private boolean ownsPlayer(Player owner) {
        return owner != null && owner == player && local && !settings.isShown() && started;
    }

    private void openPlayerVolume() {
        Player owner = player;
        if (ownsPlayer(owner)) showPlayerOptions(PlayerOptions.volume(this, owner, value -> {
            if (ownsPlayer(owner)) owner.setVolume(value);
        }));
    }

    private void openPlaybackProgress(View anchor) {
        if (startup == null || !started || !local || !anchor.isShown()) return;
        dismissPlayerPanels();
        var owner = startup;
        owner.show(anchor, theme.current(), overlay::armHide, () -> startup == owner && onlineError != 0, () -> {
            if (startup != owner) return;
            owner.dismiss();
            retryOnlinePlayback();
            var retried = startup;
            anchor.post(() -> {
                if (retried != owner && startup == retried && !settings.isShown()) openPlaybackProgress(anchor);
            });
        });
    }

    private void openPlayerMenu(PlayerOverlay.Action action, View anchor) {
        Player owner = player;
        if (!ownsPlayer(owner) || owner.getPlayerError() != null || !anchor.isShown()) return;
        if (chaptersOpen) setChaptersOpen(false);
        dismissPlayerPanels();
        var attempt = onlineAttempt;
        var menu = action == PlayerOverlay.Action.CAPTIONS && attempt != null
                ? captions.menu(anchor, theme.current(), attempt.captions(), () -> onlineAttempt == attempt
                        && player == owner && started && !finishingAfterWatch && !isFinishing() && owner.getPlayerError() == null)
                : PlayerOptions.menu(action, anchor, theme.current(), owner, rate -> {
            if (ownsPlayer(owner) && owner.getPlayerError() == null) owner.setPlaybackSpeed(rate);
        }, parameters -> {
            if (ownsPlayer(owner) && owner.getPlayerError() == null) owner.setTrackSelectionParameters(parameters);
        });
        playerMenu = menu;
        if (!menu.open(overlay.usesDock(), () -> {
            if (playerMenu == menu) playerMenu = null;
            overlay.armHide();
        })) playerMenu = null;
    }

    private void setChaptersOpen(boolean open) {
        if (open && !overlay.canChooseChapter()) return;
        chaptersOpen = open;
        renderChapterVisibility();
        if (open) chapterPanel.revealCurrent();
        else overlay.focusChapter();
    }

    private void renderChapterVisibility() {
        boolean returningToPicture = !chaptersOpen && chapterPanel.getVisibility() == View.VISIBLE;
        chapterPanel.setVisibility(chaptersOpen ? View.VISIBLE : View.GONE);
        findViewById(R.id.player_details).setVisibility(fullscreen || chaptersOpen ? View.GONE : View.VISIBLE);
        overlay.setChaptersExpanded(chaptersOpen);
        if (returningToPicture) resetPlayerViewport();
    }

    private void resetPlayerViewport() { findViewById(R.id.local_player).scrollTo(0, 0); }

    private void setChapters(List<VideoChapters.Chapter> next) {
        chapters = next;
        chapterPanel.setChapters(next);
        overlay.setChapters(next);
    }

    private void seekChapter(long startMs) {
        Player owner = player;
        if (chaptersOpen && ownsPlayer(owner) && overlay.canChooseChapter() && startMs < owner.getDuration()
                && chapters.stream().anyMatch(chapter -> chapter.startMs() == startMs)) {
            owner.seekTo(startMs);
            setChaptersOpen(false);
        }
    }

    private void openPlayerAction(PlayerOverlay.Action action, View anchor) {
        Player owner = player;
        if (!ownsPlayer(owner)) return;

        switch (action) {
            case LIKE, SAVE -> openAccountAction(action == PlayerOverlay.Action.SAVE, anchor);
            case SUBSCRIBE -> channelActions.activateWatch(anchor);
            case DOWNLOAD -> showPlayerOptions(PlayerOptions.message(this, action.label, R.string.player_export_unavailable));
            case SPEED, QUALITY, CAPTIONS -> openPlayerMenu(action, anchor);
            case SHARE -> shareVideo();
            case FULLSCREEN -> {
                setFullscreen(!fullscreen);
                if (!anchor.isInTouchMode()) anchor.requestFocus();
            }
        }
    }

    void openAccountAction(boolean save, View anchor) {
        if (!canUseVideoAccountActions() || !anchor.isShown()) return;
        if (save && !accountActions.showing()) dismissPlayerPanels();
        accountActions.invoke(save, anchor, signIn, overlay.usesDock() && player != null);
        if (!save) overlay.armHide();
    }

    void openPortraitAccountMenu(View anchor) {
        if (!canUseVideoAccountActions() || player == null || overlay.usesDock() || !anchor.isShown()) return;
        dismissPlayerPanels();
        accountActions.openMenu(anchor);
    }

    private boolean canUseVideoAccountActions() {
        return ownsVideoAccountActions() && (onlineError != 0 || accountPlaybackReady);
    }

    private boolean ownsVideoAccountActions() {
        return started && local && !finishingAfterWatch && !isFinishing() && !settings.isShown()
                && onlineVideo != null && onlineOwner != null && signIn.selected == onlineOwner
                && signIn.screen == SignInModel.Screen.HISTORY;
    }

    private void shareVideo() {
        if (onlineVideo == null) {
            showPlayerOptions(PlayerOptions.message(this, R.string.player_share, R.string.player_share_unavailable));
            return;
        }
        Intent payload = new Intent(Intent.ACTION_SEND).setType("text/plain")
                .putExtra(Intent.EXTRA_TEXT, HistoryResults.watchUri(onlineVideo.videoId()).toASCIIString());
        try { startActivity(Intent.createChooser(payload, null)); }
        catch (ActivityNotFoundException | SecurityException ignored) {
            showPlayerOptions(PlayerOptions.message(this, R.string.player_share, R.string.player_share_no_app));
        }
    }

    private void selectPage(PhoneTabs.Page next) {
        if (page == next) return;
        channelActions.clearCard();
        page = next;
        View focus = destinations.findFocus();
        if (focus != null) {
            getSystemService(InputMethodManager.class).hideSoftInputFromWindow(focus.getWindowToken(), 0);
            focus.clearFocus();
        }
        renderDestination();
    }

    @Override public boolean onKeyUp(int keyCode, android.view.KeyEvent event) {
        if (keyCode == android.view.KeyEvent.KEYCODE_ESCAPE && !local && !settings.isShown()
                && accountScreen != null && accountScreen.closeSearch()) return true;
        return super.onKeyUp(keyCode, event);
    }

    private void renderDestination() {
        channelActions.retireOldCard();
        if (onlineVideo != null && (onlineOwner != signIn.selected || !isBrowsing())) {
            cancelWatchHistory();
            closePlayer();
        }
        if (!awaitingApproval()) {
            browserReturnArmed = false;
            browserFocusLost = false;
        }
        if (signIn.screen == SignInModel.Screen.REQUEST) page = PhoneTabs.Page.Home;
        signIn.showSubscriptions(page == PhoneTabs.Page.Subscriptions && !settings.isShown(), page != PhoneTabs.Page.Subscriptions);
        accountScreen.render(page);
        if (settings.isShown()) renderAccountSettings();
        renderChrome();
        if (page == PhoneTabs.Page.Home) signIn.ensureHome();
        if (page == PhoneTabs.Page.History) signIn.ensureHistory();
        if (page == PhoneTabs.Page.Subscriptions) signIn.ensureSubscriptions();
    }

    private void renderHomeChange() {
        if (page == PhoneTabs.Page.Home || page == PhoneTabs.Page.Subscriptions) {
            renderDestination();
            return;
        }
        if (settings.isShown()) renderAccountSettings();
        if (page == PhoneTabs.Page.History) {
            accountScreen.updateHistoryControls();
            signIn.ensureHistory();
        }
    }

    private boolean isBrowsing() {
        return signIn != null && switch (signIn.screen) {
            case WELCOME, HISTORY -> true;
            case RESTORE -> !signIn.isSigningOut();
            case ERROR -> signIn.retry == SignInModel.Retry.HISTORY;
            default -> false;
        };
    }

    private void renderChrome() {
        boolean settingsOpen = settings.isShown();
        boolean browse = isBrowsing();
        boolean watch = local && !settingsOpen;
        boolean hasMedia = source != null || onlineVideo != null;
        findViewById(R.id.app_header).setVisibility(fullscreen || watch && hasMedia ? View.GONE : View.VISIBLE);
        applyPlayerInsets(findViewById(R.id.root));
        if (publicationDates != null) publicationDates.setActive(started && !settingsOpen);
        settingsButton.setVisibility(settingsOpen || local || browse || signIn == null ? View.VISIBLE : View.GONE);

        findViewById(R.id.local_player).setVisibility(local ? View.VISIBLE : View.GONE);
        findViewById(R.id.browse_host).setVisibility(local ? View.GONE : View.VISIBLE);
        if (accountScreen != null) accountScreen.setFeedVisible(!settingsOpen && !local);
        TextView title = findViewById(R.id.brand_title);
        title.setTag(watch ? "nowPlayingTitle" : null);
        boolean brandedBrowse = page == PhoneTabs.Page.Home || page == PhoneTabs.Page.Subscriptions;
        title.setText(watch ? R.string.nav_now_playing : !settingsOpen && browse && !brandedBrowse ? page.label : R.string.app_name);
        findViewById(R.id.brand_mark).setVisibility(!local && (!browse || brandedBrowse) ? View.VISIBLE : View.GONE);
        findViewById(R.id.back_from_local).setVisibility(watch && !hasMedia ? View.VISIBLE : View.GONE);
        findViewById(R.id.open_video).setVisibility(onlineVideo == null ? View.VISIBLE : View.GONE);
        findViewById(R.id.local_hint).setVisibility(hasMedia ? View.GONE : View.VISIBLE);
        overlay.setVisibility(hasMedia ? View.VISIBLE : View.GONE);
        overlay.setSession(player, watch && hasMedia, fullscreen, onlineError != 0 || player != null && player.getPlayerError() != null);
        sponsorPlayback.refresh();
        findViewById(R.id.loading_video).setVisibility(onlineVideo != null && onlineError == 0 && player == null
                ? View.VISIBLE : View.GONE);
        if (!watch || !overlay.canChooseChapter()) chaptersOpen = false;
        renderChapterVisibility();

        TextView onlineTitle = findViewById(R.id.online_title);
        findViewById(R.id.online_metadata).setVisibility(onlineVideo == null ? View.GONE : View.VISIBLE);
        onlineTitle.setText(onlineVideo == null ? null : onlineVideo.title());
        renderOnlineByline();
        renderAccountActions();
        TextView description = findViewById(R.id.online_description);
        String text = onlineAttempt == null ? null : onlineAttempt.description();
        description.setText(text);
        description.setVisibility(text == null ? View.GONE : View.VISIBLE);
        int detailPadding = hasMedia ? normalPadding : 0;
        View details = findViewById(R.id.player_details);
        details.setPadding(detailPadding, 0, detailPadding, 0);
        boolean scrollWithPicture = hasMedia && !fullscreen && overlay.usesDock();
        var detailSize = (LinearLayout.LayoutParams) details.getLayoutParams();
        float weight = scrollWithPicture ? 0 : 1;
        if (detailSize.weight != weight) {
            detailSize.height = scrollWithPicture ? ViewGroup.LayoutParams.WRAP_CONTENT : PhoneTheme.dp(details, 112);
            detailSize.weight = weight;
            details.setLayoutParams(detailSize);
        }
        int recoveryVisibility = onlineVideo != null && onlineError != 0 ? View.VISIBLE : View.GONE;
        findViewById(R.id.playback_recovery).setVisibility(recoveryVisibility);
        tabs.render(page, !settingsOpen && !local && browse);
        updateKeepAwake();
    }

    @Override public void onConfigurationChanged(android.content.res.Configuration configuration) {
        super.onConfigurationChanged(configuration);
        dismissPlayerPanels();
        if (channelActions != null) channelActions.presenterChanged();
        renderChrome();
    }

    private void renderOnlineByline() {
        TextView label = findViewById(R.id.online_channel);
        String age = onlineVideo == null ? null : VideoPublication.age(this, onlineVideo, onlinePublicationDate);
        String verified = channelActions == null ? null : channelActions.watchChannelName();
        String byline = onlineVideo == null ? null : verified == null ? VideoPublication.byline(this, onlineVideo, age)
                : age == null ? verified : getString(R.string.video_byline, verified, age);
        label.setVisibility(byline == null ? View.GONE : View.VISIBLE);
        label.setText(byline);
        label.setTooltipText(onlineVideo == null ? null : VideoPublication.tooltip(this, onlineVideo, age, onlinePublicationDate));
    }

    private void renderAccountActions() {
        if (accountActions == null || signIn == null) return;
        boolean docked = overlay.usesDock() && player != null;
        boolean inline = player != null && !docked;
        boolean ready = canUseVideoAccountActions();
        accountActions.render(onlineVideo,
                onlineOwner == signIn.selected ? onlineOwner : null, ready, !docked, inline, signIn);
        overlay.placePortraitAccountActions(inline);
        if (channelActions != null) channelActions.renderWatch(onlineVideo,
                ownsVideoAccountActions() ? onlineOwner : null, ready, docked);
    }

    private void openCardChannelActions(View anchor, YouTubeAuth.Video video) {
        if (started && !local && !settings.isShown() && !isFinishing() && signIn.screen == SignInModel.Screen.HISTORY)
            channelActions.openCard(anchor, video);
    }

    private void togglePlayback() {
        if (player == null) return;
        if (player.getPlaybackState() == Player.STATE_ENDED) {
            player.seekTo(0);
            player.play();
        } else if (player.getPlayWhenReady()) player.pause();
        else player.play();
    }

    private void rememberOnlinePosition() {
        if (player == null || onlineVideo == null || !isBrowsing() || player.getPlayerError() != null) return;
        int state = player.getPlaybackState();
        long position = player.getCurrentPosition();
        long duration = player.getDuration();
        if (state == Player.STATE_ENDED && duration > 0)
            signIn.rememberPlaybackPosition(onlineOwner, onlineVideo.videoId(), 0);
        else if (state == Player.STATE_READY && position >= 0 && position < duration)
            signIn.rememberPlaybackPosition(onlineOwner, onlineVideo.videoId(), position);
    }

    private void closePlayer() {
        accountActions.clear();
        rememberOnlinePosition();
        watchClock.removeCallbacks(watchTick);
        if (watchHistory != null) {
            watchHistory.close();
            closingWatchHistory = watchHistory;
            watchHistory = null;
        }
        clearOnline();
        setFullscreen(false);
        source = null;
        playWhenAttached = false;
        resumePosition = 0;
        releasePlayer();
        startup = null;
        status.setText(null);
        ((TextView) findViewById(R.id.local_hint)).setText(R.string.local_status);
        setLocal(false);
    }

    private void openOnline(YouTubeAuth.Video video) {
        if (!started || local || settings.isShown() || signIn.selected == null
                || !HistoryResults.isVideoId(video.videoId())) return;
        channelActions.clearCard();
        cancelWatchHistory();
        clearOnline();
        onlineVideo = video;
        onlineOwner = signIn.selected;
        publicationDates.bind(findViewById(R.id.online_title), video, date -> {
            if (onlineVideo != video) return;
            onlinePublicationDate = date;
            renderOnlineByline();
        });
        Long checkpoint = signIn.playbackPosition(video.videoId());
        resumePosition = checkpoint == null ? 0 : checkpoint;
        Integer percent = video.percentWatched();
        resumePercent = checkpoint == null && percent != null && percent > 0 && percent < 100 ? percent : 0;
        local = true;
        resolveOnline(true, null);
    }

    private void retryOnlinePlayback() {
        if (onlineVideo == null || !started || onlineError == 0) return;
        resumePosition = 0;
        resumePercent = 0;
        resolveOnline(true, startup);
    }

    private void resolveOnline(boolean autoplay, PlaybackStartup retried) {
        accountPlaybackReady = false;
        resetPlayerViewport();
        retireOnlineAttempt();
        source = null;
        releasePlayer();
        String id = onlineVideo.videoId();
        var timing = new PlaybackStartup(autoplay, id, retried);
        startup = timing;
        onlineError = 0;
        var attempt = new PublicVideoSource.Attempt(timing.readyTiming);
        timing.setDiscovery(attempt.discovery);
        onlineAttempt = attempt;
        PublicVideoSource.Resolver resolver = resolverForTest == null ? PublicVideoSource::resolve : resolverForTest;
        status.setText(null);
        renderChrome();
        onlineWorker.execute(() -> {
            MediaSource resolved = null;
            try { if (!attempt.cancelled()) resolved = resolver.resolve(id, attempt); }
            catch (Exception ignored) { /* Do not expose provider URLs or response details. */ }
            if (resolved == null) attempt.discovery.fail();
            MediaSource result = resolved;
            runOnUiThread(() -> {
                if (!started || onlineAttempt != attempt || attempt.cancelled()) return;
                if (result == null) failOnline(R.string.playback_online_unavailable);
                else {
                    timing.mark(PlaybackStartup.Stage.RESOLVED);
                    source = result;
                    setChapters(attempt.chapters());
                    playWhenAttached = autoplay;
                    status.setText(null);
                    attachPlayer();
                    renderChrome();
                }
            });
        });
    }

    private void failOnline(int message) {
        setFullscreen(false);
        retireOnlineAttempt();
        onlineError = message;
        if (startup != null) startup.failed();
        source = null;
        releasePlayer(startup != null && startup.showing());
        status.setText(message);
        renderChrome();
    }

    private void retireOnlineAttempt() {
        if (captions != null) captions.reset();
        sponsorPlayback.clear();
        var retiring = onlineAttempt;
        onlineAttempt = null;
        if (retiring != null) retiring.cancel();
    }

    private void clearOnline() {
        if (channelActions != null) channelActions.clearWatch();
        accountPlaybackReady = false;
        if (accountActions != null) accountActions.clear();
        retireOnlineAttempt();
        if (publicationDates != null) publicationDates.unbind(findViewById(R.id.online_title));
        onlinePublicationDate = null;
        onlineVideo = null;
        onlineOwner = null;
        onlineError = 0;
        resumePercent = 0;
    }

    private void startSponsorPlayback() {
        var attached = player;
        var video = onlineVideo;
        var attempt = onlineAttempt;
        var account = onlineOwner;
        if (attached == null || video == null || attempt == null || account == null) return;
        sponsorPlayback.start(attached, video.videoId(), () -> started && !finishingAfterWatch && player == attached
                        && onlineAttempt == attempt && !attempt.cancelled() && onlineVideo == video && signIn.selected == account,
                () -> local && !settings.isShown());
    }

    private void startWatchSampling() {
        if (!started || player == null || !player.isPlaying() || !updateHistory || onlineOwner == null
                || onlineOwner != signIn.selected || onlineVideo == null) return;
        if (watchHistory == null) watchHistory = new PlaybackHistory(signIn, onlineOwner, onlineVideo.videoId());
        watchClock.removeCallbacks(watchTick);
        sampleWatchHistory();
    }

    private void sampleWatchHistory() {
        if (!started || player == null || !player.isPlaying() || watchHistory == null) return;
        watchHistory.observe(player.getCurrentPosition(), player.getDuration(), player.getPlaybackParameters().speed);
        watchClock.postDelayed(watchTick, 200);
    }

    private void stopWatchSampling() {
        watchClock.removeCallbacks(watchTick);
        if (watchHistory != null) watchHistory.flush();
    }

    private void cancelWatchHistory() {
        watchClock.removeCallbacks(watchTick);
        if (watchHistory != null) watchHistory.retire();
        if (closingWatchHistory != null) closingWatchHistory.retire();
        watchHistory = closingWatchHistory = null;
    }

    @Override public void finish() {
        if (finishingAfterWatch) return;
        if (accountActions != null) accountActions.clear();
        if (channelActions != null) {
            channelActions.clearCard();
            channelActions.clearWatch();
        }
        if (captions != null) captions.reset();
        if (sponsorPlayback != null) sponsorPlayback.clear();
        var reporting = watchHistory == null ? closingWatchHistory : watchHistory;
        if (reporting == null) { super.finish(); return; }
        finishingAfterWatch = true;
        watchClock.removeCallbacks(watchTick);
        if (player != null) player.pause();
        reporting.close(() -> super.finish());
    }

    private void updateKeepAwake() {
        if (local && !settings.isShown() && player != null && player.isPlaying()) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("local", local && onlineVideo == null);
        outState.putBoolean("settingsOpen", settings.isShown());
        outState.putBoolean("updateHistory", updateHistory);
        outState.putString("tab", page.name());
    }

    @Override protected void onDestroy() {
        cancelWatchHistory();
        dismissPlayerPanels();
        if (channelActions != null) channelActions.clearCard();
        if (accountScreen != null) accountScreen.dispose();
        clearOnline();
        onlineWorker.shutdownNow();
        if (signIn != null) signIn.detach();
        super.onDestroy();
    }

    private void openDocument(Uri uri) {
        if (uri == null) return;
        if (!"content".equals(uri.getScheme())) {
            ((TextView) findViewById(R.id.local_hint)).setText(R.string.playback_error);
            return;
        }
        openSource(new ProgressiveMediaSource.Factory(() -> new ContentDataSource(this))
                .createMediaSource(MediaItem.fromUri(uri)), true);
    }

    void openSource(MediaSource source, boolean autoplay) {
        openSource(source, autoplay, Collections.emptyList());
    }

    void openSource(MediaSource source, boolean autoplay, List<VideoChapters.Chapter> chapters) {
        resetPlayerViewport();
        cancelWatchHistory();
        clearOnline();
        releasePlayer();
        this.source = source;
        setChapters(chapters);
        setLocal(true);
        resumePosition = 0;
        playWhenAttached = autoplay;
        status.setText(null);
        attachPlayer();
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        if (onlineVideo != null && onlineError == 0) resolveOnline(false, null);
        else {
            attachPlayer();
            renderChrome();
        }
    }

    @Override protected void onStop() {
        rememberOnlinePosition();
        started = false;
        if (channelActions != null) {
            channelActions.clearCard();
            channelActions.clearWatch();
        }
        accountPlaybackReady = false;
        if (accountActions != null) accountActions.clear();
        if (publicationDates != null) publicationDates.setActive(false);
        if (onlineVideo != null) {
            Long checkpoint = signIn.playbackPosition(onlineVideo.videoId());
            if (checkpoint != null) resumePosition = checkpoint;
        } else if (player != null) resumePosition = player.getCurrentPosition();
        playWhenAttached = false;
        if (onlineVideo != null) {
            retireOnlineAttempt();
            source = null;
        }
        releasePlayer();
        super.onStop();
    }

    private void attachPlayer() {
        if (!started || source == null || player != null) return;
        if (onlineVideo == null) startup = new PlaybackStartup(false, playWhenAttached);
        PlaybackStartup timing = startup;
        ExoPlayer attached = new ExoPlayer.Builder(this).setSeekBackIncrementMs(5000)
                .setSeekForwardIncrementMs(15000).build();
        player = attached;
        stage.setPlayer(attached);
        overlay.setSession(attached, local && !settings.isShown(), fullscreen, false);
        timing.mark(PlaybackStartup.Stage.ATTACHED);
        attached.setAudioAttributes(AudioAttributes.DEFAULT, true);
        attached.setHandleAudioBecomingNoisy(true);
        attached.addAnalyticsListener(new AnalyticsListener() {
            @Override public void onLoadError(EventTime eventTime, androidx.media3.exoplayer.source.LoadEventInfo info,
                    androidx.media3.exoplayer.source.MediaLoadData data, java.io.IOException error, boolean wasCanceled) {
                // Media3 reports ordinary cancellations separately; this also includes errors it won't retry.
                if (player == attached && startup == timing && error instanceof PublicMediaDataSource.RangeException range)
                    timing.readyTiming.failed(range.track, range.kind, range.status);
            }

            @Override public void onAudioDecoderInitialized(EventTime eventTime, String decoderName,
                    long initializedTimestampMs, long initializationDurationMs) {
                if (player == attached && startup == timing)
                    timing.readyTiming.decoder(PlayerReadyTiming.Track.AUDIO, initializedTimestampMs, initializationDurationMs);
            }

            @Override public void onVideoDecoderInitialized(EventTime eventTime, String decoderName,
                    long initializedTimestampMs, long initializationDurationMs) {
                if (player == attached && startup == timing)
                    timing.readyTiming.decoder(PlayerReadyTiming.Track.VIDEO, initializedTimestampMs, initializationDurationMs);
            }
        });
        attached.addListener(new Player.Listener() {
            @Override public void onIsPlayingChanged(boolean playing) {
                if (player != attached) return;
                sponsorPlayback.refresh();
                if (playing) {
                    timing.mark(PlaybackStartup.Stage.PLAYING);
                    startWatchSampling();
                } else stopWatchSampling();
                overlay.refresh();
                overlay.armHide();
                updateKeepAwake();
            }

            @Override public void onPlayWhenReadyChanged(boolean playWhenReady, int reason) {
                if (player == attached) overlay.refresh();
            }

            @Override public void onPositionDiscontinuity(Player.PositionInfo oldPosition, Player.PositionInfo newPosition, int reason) {
                if (player == attached) {
                    if (watchHistory != null) watchHistory.breakSegment();
                    sponsorPlayback.positionDiscontinuity(attached, reason);
                    overlay.refresh();
                }
            }

            @Override public void onPlaybackParametersChanged(androidx.media3.common.PlaybackParameters parameters) {
                if (player == attached && watchHistory != null) watchHistory.breakSegment();
            }

            @Override public void onPlaybackStateChanged(int state) {
                if (player != attached) return;
                sponsorPlayback.refresh();
                if (state == Player.STATE_BUFFERING) timing.readyTiming.buffering();
                if (state == Player.STATE_READY) {
                    accountPlaybackReady = true;
                    renderAccountActions();
                    if (resumePercent != 0) {
                        int percent = resumePercent;
                        resumePercent = 0;
                        long duration = attached.getDuration();
                        // Compute from native duration, not the possibly rounded display label.
                        if (duration > 0 && attached.isCurrentMediaItemSeekable()) {
                            resumePosition = (long) (duration * (percent / 100.0));
                            attached.seekTo(resumePosition);
                        }
                        attached.setPlayWhenReady(playWhenAttached);
                    }
                    timing.mark(PlaybackStartup.Stage.READY);
                }
                if (state == Player.STATE_ENDED) {
                    timing.ended();
                    rememberOnlinePosition();
                }
                overlay.refresh();
            }

            @Override public void onRenderedFirstFrame() {
                if (player == attached) timing.mark(PlaybackStartup.Stage.FIRST_FRAME);
            }

            @Override public void onPlayerError(PlaybackException error) {
                if (player != attached) return;
                timing.readyTiming.freeze();
                if (playerMenu != null) playerMenu.dismiss();
                if (onlineVideo == null) {
                    timing.failed();
                    setFullscreen(false);
                    status.setText(R.string.playback_error);
                    renderChrome();
                }
                else stage.post(() -> {
                    if (player == attached) failOnline(R.string.playback_online_error);
                });
            }
        });
        attached.setMediaSource(source, resumePosition);
        attached.setPlayWhenReady(playWhenAttached && resumePercent == 0);
        attached.prepare();
        startSponsorPlayback();
    }

    private void releasePlayer() {
        releasePlayer(false);
    }

    private void releasePlayer(boolean keepStartupFlyout) {
        sponsorPlayback.clear();
        stopWatchSampling();
        if (startup != null) startup.readyTiming.freeze();
        if (!keepStartupFlyout) dismissPlayerPanels();
        chaptersOpen = false;
        setChapters(Collections.emptyList());
        renderChapterVisibility();
        ExoPlayer retiring = player;
        player = null;
        stage.setPlayer(null);
        overlay.setSession(null, false, fullscreen, false);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (retiring != null) retiring.release();
    }
}
