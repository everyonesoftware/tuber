package com.everyonesoftware.yourtube;

import android.content.ActivityNotFoundException;
import android.content.Intent;
import android.content.res.ColorStateList;
import android.graphics.drawable.ColorDrawable;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.view.ViewGroup;
import android.view.WindowManager;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.ImageView;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.activity.ComponentActivity;
import androidx.activity.OnBackPressedCallback;
import androidx.activity.result.ActivityResultLauncher;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.graphics.Insets;
import androidx.core.view.ViewCompat;
import androidx.core.view.WindowInsetsCompat;
import androidx.lifecycle.ViewModelProvider;
import androidx.media3.common.AudioAttributes;
import androidx.media3.common.MediaItem;
import androidx.media3.common.PlaybackException;
import androidx.media3.common.Player;
import androidx.media3.common.util.UnstableApi;
import androidx.media3.datasource.ContentDataSource;
import androidx.media3.exoplayer.ExoPlayer;
import androidx.media3.exoplayer.source.MediaSource;
import androidx.media3.exoplayer.source.ProgressiveMediaSource;
import androidx.media3.ui.DefaultTimeBar;
import androidx.media3.ui.PlayerView;
import java.net.URI;
import java.util.function.Consumer;

@UnstableApi
public final class MainActivity extends ComponentActivity {
    static YouTubeAuth authForTest;
    static Consumer<URI> browserForTest;
    private final ActivityResultLauncher<String> videoPicker = registerForActivityResult(
            new ActivityResultContracts.GetContent(), this::openDocument);
    private PlayerView stage;
    private TextView status;
    private ExoPlayer player;
    private MediaSource source;
    private long resumePosition;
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
    private Button settingsButton;
    private ViewGroup destinations;

    @Override protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        setContentView(R.layout.activity_main);
        stage = findViewById(R.id.player);
        status = findViewById(R.id.status);
        local = savedInstanceState != null && savedInstanceState.getBoolean("local");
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
        settingsButton = findViewById(R.id.settings_button);
        bindAction(settingsButton, false);
        Button openVideo = findViewById(R.id.open_video);
        bindAction(openVideo, true);
        bindAction(findViewById(R.id.account), false);
        View timeBar = stage.findViewById(androidx.media3.ui.R.id.exo_progress);
        if (timeBar instanceof DefaultTimeBar bar) {
            theme.bind(bar, p -> {
                bar.setPlayedColor(p.accent);
                bar.setScrubberColor(p.accent);
            });
        }
        View buffering = stage.findViewById(androidx.media3.ui.R.id.exo_buffering);
        if (buffering instanceof ProgressBar indicator) {
            theme.bind(indicator, p -> indicator.setIndeterminateTintList(ColorStateList.valueOf(p.accent)));
        }
        destinations = findViewById(R.id.destinations);
        settings = findViewById(R.id.theme_settings);
        ThemeSettings.bind(settings, theme, palette -> {
            if (theme.select(palette)) theme.applyTo(root);
        });
        settingsButton.setOnClickListener(v -> setSettingsOpen(!settings.isShown()));
        if (savedInstanceState != null && savedInstanceState.getBoolean("settingsOpen")) setSettingsOpen(true);
        int left = root.getPaddingLeft(), top = root.getPaddingTop();
        int right = root.getPaddingRight(), bottom = root.getPaddingBottom();
        ViewCompat.setOnApplyWindowInsetsListener(root, (view, windowInsets) -> {
            Insets bars = windowInsets.getInsets(WindowInsetsCompat.Type.systemBars() | WindowInsetsCompat.Type.displayCutout());
            view.setPadding(left + bars.left, top + bars.top, right + bars.right, bottom + bars.bottom);
            return windowInsets;
        });
        openVideo.setOnClickListener(v -> {
            if (player != null) player.pause();
            try {
                videoPicker.launch("video/*");
            } catch (ActivityNotFoundException ignored) {
                status.setText(R.string.picker_error);
            }
        });
        signIn = new ViewModelProvider(this).get(SignInModel.class);
        accountScreen = new SignInScreen(this, signIn, this::openBrowser, () -> setLocal(true), theme);
        findViewById(R.id.account).setOnClickListener(v -> setLocal(false));
        getOnBackPressedDispatcher().addCallback(this, new OnBackPressedCallback(true) {
            @Override public void handleOnBackPressed() {
                if (settings.isShown()) { setSettingsOpen(false); return; }
                if (local) { setLocal(false); return; }
                switch (signIn.screen) {
                    case REQUEST, CODE, BROWSER, APPROVAL, WAITING, ACCOUNTS, CHOOSE -> signIn.cancel();
                    case ERROR -> {
                        if (signIn.retry == SignInModel.Retry.BEGIN) signIn.cancel();
                        else setLocal(true);
                    }
                    default -> finish();
                }
            }
        });
        signIn.connect(authForTest != null ? authForTest : new TvYouTubeAuth(),
                new YouTubeLoginStore(getApplicationContext()), this::renderDestination);
    }

    private void bindAction(Button button, boolean primary) {
        button.setAllCaps(false);
        button.setMinHeight(PhoneTheme.dp(button, 48));
        theme.bind(button, palette -> {
            PhoneTheme.styleAction(button, palette, primary);
            button.setPaddingRelative(PhoneTheme.dp(button, 14), PhoneTheme.dp(button, 6),
                    PhoneTheme.dp(button, 14), PhoneTheme.dp(button, 6));
        });
    }

    private void setSettingsOpen(boolean open) {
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
        settingsButton.setText(open ? R.string.close_settings : R.string.settings);
        if (!settingsButton.isInTouchMode()) settingsButton.requestFocus();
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
        local = next;
        if (!local && player != null) player.pause();
        renderDestination();
    }

    private void renderDestination() {
        if (!awaitingApproval()) {
            browserReturnArmed = false;
            browserFocusLost = false;
        }
        findViewById(R.id.local_player).setVisibility(local ? View.VISIBLE : View.GONE);
        findViewById(R.id.account_scroll).setVisibility(local ? View.GONE : View.VISIBLE);
        accountScreen.render();
    }

    @Override protected void onSaveInstanceState(Bundle outState) {
        super.onSaveInstanceState(outState);
        outState.putBoolean("local", local);
        outState.putBoolean("settingsOpen", settings.isShown());
    }

    @Override protected void onDestroy() {
        if (signIn != null) signIn.detach();
        super.onDestroy();
    }

    private void openDocument(Uri uri) {
        if (uri == null) return;
        if (!"content".equals(uri.getScheme())) {
            status.setText(R.string.playback_error);
            return;
        }
        openSource(new ProgressiveMediaSource.Factory(() -> new ContentDataSource(this))
                .createMediaSource(MediaItem.fromUri(uri)), true);
    }

    void openSource(MediaSource source, boolean autoplay) {
        setLocal(true);
        releasePlayer();
        this.source = source;
        resumePosition = 0;
        playWhenAttached = autoplay;
        status.setText(R.string.local_status);
        attachPlayer();
    }

    @Override protected void onStart() {
        super.onStart();
        started = true;
        attachPlayer();
    }

    @Override protected void onStop() {
        started = false;
        if (player != null) resumePosition = player.getCurrentPosition();
        playWhenAttached = false;
        releasePlayer();
        super.onStop();
    }

    private void attachPlayer() {
        if (!started || source == null || player != null) return;
        ExoPlayer attached = new ExoPlayer.Builder(this).build();
        player = attached;
        stage.setPlayer(attached);
        attached.setAudioAttributes(AudioAttributes.DEFAULT, true);
        attached.setHandleAudioBecomingNoisy(true);
        attached.addListener(new Player.Listener() {
            @Override public void onIsPlayingChanged(boolean playing) {
                if (player != attached) return;
                if (playing) getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
                else getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
            }

            @Override public void onPlayerError(PlaybackException error) {
                if (player == attached) status.setText(R.string.playback_error);
            }
        });
        attached.setMediaSource(source, resumePosition);
        attached.setPlayWhenReady(playWhenAttached);
        attached.prepare();
    }

    private void releasePlayer() {
        ExoPlayer retiring = player;
        player = null;
        stage.setPlayer(null);
        getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        if (retiring != null) retiring.release();
    }
}
