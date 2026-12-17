package com.everyonesoftware.tuber.tv;

import static com.everyonesoftware.tuber.tv.TvAppearance.dp;

import android.content.Context;
import android.content.pm.PackageManager;
import android.content.res.ColorStateList;
import android.os.Build;
import android.view.Gravity;
import android.view.View;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Consumer;

/** Native Settings controls; account and other sections remain owned by the shell. */
final class TvSettings {
    final RadioGroup themes;
    private final List<View> options = new ArrayList<>();
    private TextView updateAction;
    View diagnosticsAction;
    private TvUpdaterPanel updater;

    TvSettings(Context context, TvAppearance appearance, Consumer<TvAppearance.Palette> select) {
        themes = new RadioGroup(context);
        themes.setOrientation(RadioGroup.VERTICAL);
        for (var palette : TvAppearance.Palette.values()) {
            var option = new RadioButton(context);
            option.setTag(palette.label);
            option.setId(View.generateViewId());
            option.setText(palette.label);
            option.setTextSize(17);
            option.setGravity(Gravity.CENTER_VERTICAL);
            option.setFocusable(true);
            appearance.bind(option, current -> {
                option.setTextColor(current.text);
                option.setButtonTintList(new ColorStateList(new int[][]{{android.R.attr.state_checked}, {}},
                        new int[]{current.accent, current.muted}));
                option.setBackground(TvAppearance.actionBackground(option, current, true));
                option.setPaddingRelative(dp(option, 12), 0, dp(option, 12), 0);
            });
            var size = new RadioGroup.LayoutParams(-1, dp(option, 44));
            size.topMargin = dp(option, 4);
            themes.addView(option, size);
            options.add(option);
            if (appearance.current() == palette) themes.check(option.getId());
            option.setOnClickListener(view -> select.accept(palette));
        }
    }

    View entry() { return options.get(0); }

    View restoreFocus(int label) {
        if (updateAction != null && label == R.string.tv_update_check) return updateAction;
        if (diagnosticsAction != null && label == R.string.tv_diagnostics) return diagnosticsAction;
        for (View option : options) if (option.getTag().equals(label)) return option;
        return null;
    }

    void mountUpdater(android.app.Activity activity, TextView action, TextView status, TextView progress) {
        updateAction = action;
        updater = new TvUpdaterPanel(activity, action, status, progress);
    }

    void wireUpdater(View back, View launcher) {
        back.setNextFocusDownId(updateAction.getId());
        updateAction.setNextFocusUpId(back.getId());
        updateAction.setNextFocusDownId(diagnosticsAction.getId());
        updateAction.setNextFocusLeftId(launcher.getId());
        updateAction.setNextFocusRightId(updateAction.getId());
        diagnosticsAction.setNextFocusUpId(updateAction.getId());
        diagnosticsAction.setNextFocusDownId(diagnosticsAction.getId());
        diagnosticsAction.setNextFocusLeftId(launcher.getId());
        diagnosticsAction.setNextFocusRightId(diagnosticsAction.getId());
    }

    void pauseUpdater() { if (updater != null) updater.pause(); }

    @SuppressWarnings("deprecation")
    static long installedBuild(Context context) throws PackageManager.NameNotFoundException {
        var info = context.getPackageManager().getPackageInfo(context.getPackageName(), 0);
        return Build.VERSION.SDK_INT >= 28 ? info.getLongVersionCode() : info.versionCode;
    }

    void wireFocus(View before, View after, View launcher) {
        for (int i = 0; i < options.size(); i++) {
            View option = options.get(i);
            View up = i == 0 ? before : options.get(i - 1);
            View down = i + 1 == options.size() ? after : options.get(i + 1);
            option.setNextFocusUpId(up.getId());
            option.setNextFocusDownId(down.getId());
            option.setNextFocusLeftId(launcher.getId());
            option.setNextFocusRightId(option.getId());
        }
        after.setNextFocusUpId(options.get(options.size() - 1).getId());
    }

    @SuppressWarnings("deprecation")
    static String installedVersion(Context context) {
        try {
            String version = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
            if (version != null && !version.trim().isEmpty()) return context.getString(R.string.tv_current_version, version);
        } catch (PackageManager.NameNotFoundException ignored) {
            // Do not misrepresent a missing package version as a hardcoded build number.
        }
        return context.getString(R.string.tv_version_unavailable);
    }
}
