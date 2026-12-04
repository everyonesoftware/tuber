package com.everyonesoftware.yourtube;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.content.ComponentName;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.widget.RadioButton;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class LauncherThemeTest {
    @Test public void settingsChangesTheSingleLaunchableIconAndSurvivesRelaunch() {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var preferences = context.getSharedPreferences("appearance", Context.MODE_PRIVATE);
        String previous = preferences.getString("theme", null);
        preferences.edit().remove("theme").commit();
        try {
            int rootIcon;
            int emberIcon;
            var original = new AtomicReference<MainActivity>();
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                rootIcon = launcherIcon(context);
                scenario.onActivity(activity -> {
                    original.set(activity);
                    select(activity, "ember-yam");
                });
                emberIcon = launcherIcon(context);
                assertNotEquals("Ember Yam must publish different launcher artwork", rootIcon, emberIcon);
                scenario.onActivity(activity -> assertSame(original.get(), activity));
            }
            // Simulate an update or interrupted switch that left the manifest defaults active.
            for (String alias : new String[]{".RootCellarLauncher", ".EmberYamLauncher"}) {
                String pkg = context.getPackageName();
                context.getPackageManager().setComponentEnabledSetting(new ComponentName(pkg, pkg + alias),
                        PackageManager.COMPONENT_ENABLED_STATE_DEFAULT, PackageManager.DONT_KILL_APP);
            }
            assertEquals(rootIcon, launcherIcon(context));
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                assertEquals(emberIcon, launcherIcon(context));
                scenario.onActivity(activity -> select(activity, "root-cellar"));
                assertEquals(rootIcon, launcherIcon(context));
            }
        } finally {
            preferences.edit().putString("theme", previous).commit();
            try (var ignored = ActivityScenario.launch(MainActivity.class)) { }
        }
    }

    private static void select(MainActivity activity, String theme) {
        activity.findViewById(R.id.settings_button).performClick();
        RadioButton option = activity.findViewById(R.id.theme_settings).findViewWithTag(theme);
        assertTrue(option.isShown());
        option.performClick();
        assertTrue(option.isChecked());
    }

    private static int launcherIcon(Context context) {
        var manager = context.getPackageManager();
        var entries = manager.queryIntentActivities(new Intent(Intent.ACTION_MAIN)
                .addCategory(Intent.CATEGORY_LAUNCHER).setPackage(context.getPackageName()), 0);
        assertEquals("Tuber must have exactly one enabled launcher entry", 1, entries.size());
        var entry = entries.get(0);
        assertEquals(context.getString(R.string.app_name), entry.loadLabel(manager).toString());
        assertTrue(entry.loadIcon(manager) instanceof AdaptiveIconDrawable);
        return entry.getIconResource();
    }
}
