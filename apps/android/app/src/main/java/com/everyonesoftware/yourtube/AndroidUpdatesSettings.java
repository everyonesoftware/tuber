package com.everyonesoftware.yourtube;

import static com.everyonesoftware.yourtube.PhoneTheme.dp;

import android.content.ActivityNotFoundException;
import android.graphics.Typeface;
import android.text.format.Formatter;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.activity.ComponentActivity;
import androidx.activity.result.contract.ActivityResultContracts;
import androidx.core.view.ViewCompat;
import androidx.lifecycle.DefaultLifecycleObserver;
import androidx.lifecycle.Lifecycle;
import androidx.lifecycle.LifecycleOwner;
import java.net.URI;
import java.util.function.Consumer;
import net.everyonesoftware.android.updates.UpdateApkHandoff;

/** Native Settings card backed by the retained Android update state. */
final class AndroidUpdatesSettings {
    private final Button check;
    private final Button release;
    private final Button download;
    private final Button install;
    private final TextView size;
    private final TextView status;
    private final AndroidUpdateModel updates;
    private final Object owner = new Object();

    AndroidUpdatesSettings(ComponentActivity activity, LinearLayout card, PhoneTheme theme, Consumer<URI> openRelease,
                           AndroidUpdateModel updates) {
        this.updates = updates;
        card.setOrientation(LinearLayout.VERTICAL);
        theme.bind(card, p -> {
            card.setBackground(PhoneTheme.shape(card, p.surface, p.border, 1));
            card.setPadding(dp(card, 16), dp(card, 14), dp(card, 16), dp(card, 14));
        });
        String version = updates.installedVersion();
        var heading = new TextView(activity);
        heading.setText(activity.getString(R.string.updates_current_version,
                version == null ? activity.getString(R.string.updates_version_unknown) : version));
        heading.setTextSize(16);
        heading.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        ViewCompat.setAccessibilityHeading(heading, true);
        theme.bind(heading, p -> heading.setTextColor(p.text));
        card.addView(heading);

        check = button(card, theme, R.string.updates_check);
        check.setOnClickListener(v -> updates.beginCheck());
        status = new TextView(activity);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        theme.bind(status, p -> status.setTextColor(p.muted));
        card.addView(status, row(card, -1));
        status.setVisibility(View.GONE);
        size = new TextView(activity);
        theme.bind(size, p -> size.setTextColor(p.muted));
        card.addView(size, row(card, -1));
        download = button(card, theme, R.string.updates_download);
        download.setOnClickListener(v -> updates.download());
        install = button(card, theme, R.string.updates_install);
        install.setOnClickListener(v -> {
            if (canHandoff(activity, card)) updates.prepareInstall(owner);
        });
        release = button(card, theme, R.string.updates_open_release);
        release.setVisibility(View.GONE);
        release.setOnClickListener(v -> {
            var current = updates.state().getValue();
            if (current == null || current.busy() || current.offer() == null) return;
            try { openRelease.accept(URI.create("https://github.com/everyonesoftware/tuber/releases/tag/"
                    + current.offer().getTag())); }
            catch (ActivityNotFoundException | SecurityException ignored) { updates.releaseOpenFailed(); }
        });
        var launcher = activity.registerForActivityResult(new ActivityResultContracts.StartActivityForResult(),
                result -> updates.handoffReturned());
        activity.getLifecycle().addObserver(new DefaultLifecycleObserver() {
            @Override public void onPause(LifecycleOwner source) { abandonInstall(); }
        });
        updates.state().observe(activity, state -> {
            render(state);
            var request = state.prepared();
            if (request == null || request.owner() != owner) return;
            if (!canHandoff(activity, card)) {
                abandonInstall();
                return;
            }
            if (!updates.beginHandoff(request)) return;
            var intent = request.handoff() instanceof UpdateApkHandoff.Ready ready ? ready.getIntent()
                    : ((UpdateApkHandoff.NeedsPermission) request.handoff()).getIntent();
            try { launcher.launch(intent); }
            catch (ActivityNotFoundException | SecurityException ignored) { updates.handoffFailed(); }
        });
    }

    void abandonInstall() { updates.abandonInstall(owner); }

    private static boolean canHandoff(ComponentActivity activity, View card) {
        return !activity.isFinishing() && !activity.isDestroyed() && card.isAttachedToWindow() && card.isShown()
                && activity.getLifecycle().getCurrentState().isAtLeast(Lifecycle.State.RESUMED);
    }

    private void render(AndroidUpdateModel.State state) {
        boolean offered = state.offer() != null;
        check.setEnabled(!state.busy());
        release.setVisibility(offered ? View.VISIBLE : View.GONE);
        release.setEnabled(!state.busy());
        boolean canDownload = offered && !state.staged();
        download.setVisibility(canDownload ? View.VISIBLE : View.GONE);
        download.setEnabled(!state.busy());
        size.setVisibility(canDownload ? View.VISIBLE : View.GONE);
        if (canDownload) {
            var context = size.getContext();
            size.setText(context.getString(R.string.updates_download_size,
                    Formatter.formatFileSize(context, state.offer().getSize())));
        }
        install.setVisibility(state.staged() ? View.VISIBLE : View.GONE);
        install.setEnabled(!state.busy());
        int message = state.message();
        if (message == R.string.updates_available) {
            status.setText(status.getContext().getString(message, state.offer().getVersion()));
        } else if (message != 0) {
            status.setText(message);
        }
        status.setVisibility(message == 0 ? View.GONE : View.VISIBLE);
    }

    private static Button button(LinearLayout card, PhoneTheme theme, int label) {
        var button = new Button(card.getContext());
        button.setText(label);
        button.setAllCaps(false);
        button.setMinHeight(dp(card, 48));
        theme.bind(button, p -> {
            PhoneTheme.styleAction(button, p, false);
            button.setPadding(dp(card, 14), dp(card, 6), dp(card, 14), dp(card, 6));
        });
        card.addView(button, row(card, -2));
        return button;
    }

    private static LinearLayout.LayoutParams row(View view, int width) {
        var params = new LinearLayout.LayoutParams(width, -2);
        params.topMargin = dp(view, 8);
        return params;
    }
}
