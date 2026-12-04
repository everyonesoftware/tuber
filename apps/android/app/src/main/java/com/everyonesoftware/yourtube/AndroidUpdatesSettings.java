package com.everyonesoftware.yourtube;

import static com.everyonesoftware.yourtube.PhoneTheme.dp;

import android.content.ActivityNotFoundException;
import android.graphics.Typeface;
import android.view.View;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.TextView;
import androidx.activity.ComponentActivity;
import androidx.core.view.ViewCompat;
import java.net.URI;
import java.util.function.Consumer;

/** Native Settings card backed by the retained Android update state. */
final class AndroidUpdatesSettings {
    private final Button check;
    private final Button release;
    private final TextView status;

    AndroidUpdatesSettings(ComponentActivity activity, LinearLayout card, PhoneTheme theme, Consumer<URI> openRelease,
                           AndroidUpdateModel updates) {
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
        release = button(card, theme, R.string.updates_open_release);
        release.setVisibility(View.GONE);
        release.setOnClickListener(v -> {
            var current = updates.state().getValue();
            if (current == null || current.offer() == null) return;
            try { openRelease.accept(current.offer().page()); }
            catch (ActivityNotFoundException | SecurityException ignored) { updates.releaseOpenFailed(); }
        });
        updates.state().observe(activity, this::render);
    }

    private void render(AndroidUpdateModel.State state) {
        check.setEnabled(state.canCheck());
        release.setVisibility(state.offer() == null ? View.GONE : View.VISIBLE);
        int message = state.message();
        if (message == R.string.updates_available) {
            status.setText(status.getContext().getString(message, state.offer().version()));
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
