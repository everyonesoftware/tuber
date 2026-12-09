package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.graphics.drawable.AdaptiveIconDrawable;
import android.view.View;
import android.widget.TextView;
import androidx.media3.common.util.UnstableApi;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
@UnstableApi
public final class SignInEntryTest {
    @Test public void browsingOffersThreeTabsAndSettingsFromHistory() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> {
                View root = activity.findViewById(android.R.id.content);
                assertEquals(3, ((android.view.ViewGroup) root.findViewById(R.id.phone_tabs)).getChildCount());
                assertNull(root.findViewWithTag("tab:You"));
                for (String name : new String[]{"Home", "Subscriptions", "History"}) {
                    View tab = root.findViewWithTag("tab:" + name);
                    assertNotNull("Missing bottom tab: " + name, tab);
                    assertTrue(tab.isShown());
                }
                View history = root.findViewWithTag("tab:History");
                assertTrue(history.performClick());
                assertTrue(history.isSelected());
                assertFalse(root.findViewWithTag("tab:Home").isSelected());
                View settings = root.findViewWithTag("settings");
                assertTrue(settings.isShown());
                assertEquals(activity.getString(R.string.settings), settings.getContentDescription());
                assertTrue(settings.performClick());
                assertFalse(history.isShown());
                assertTrue(visible(root, "Appearance theme"));
            });
        }
    }

    @Test public void tuberLauncherLabelPreservesPackageIdentity() {
        var context = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation().getTargetContext();
        assertEquals("com.everyonesoftware.yourtube", context.getPackageName());
        var app = context.getApplicationInfo();
        assertEquals("Tuber", app.loadLabel(context.getPackageManager()).toString());
        assertTrue(app.loadIcon(context.getPackageManager()) instanceof AdaptiveIconDrawable);
    }

    @Test public void themeCanBeSelectedFromWelcomeAndSurvivesRelaunch() {
        try {
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                scenario.onActivity(activity -> {
                    assertEquals(0xff22291f, PlaybackTest.background(activity));
                    PlaybackTest.chooseTheme(activity, "ember-yam");
                    assertEquals(0xff251e25, PlaybackTest.background(activity));
                });
            }
            try (ActivityScenario<MainActivity> reopened = ActivityScenario.launch(MainActivity.class)) {
                reopened.onActivity(activity -> assertEquals(0xff251e25, PlaybackTest.background(activity)));
            }
        } finally {
            try (ActivityScenario<MainActivity> cleanup = ActivityScenario.launch(MainActivity.class)) {
                cleanup.onActivity(activity -> PlaybackTest.chooseTheme(activity, "root-cellar"));
            }
        }
    }

    @Test public void welcomeOffersSignInAndOfflinePlayerCanReturnToBrowsing() {
        try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
            boolean[] ready = {false};
            long deadline = android.os.SystemClock.elapsedRealtime() + 8_000;
            do {
                scenario.onActivity(activity -> ready[0] = visible(activity.findViewById(android.R.id.content), "Sign in to YouTube"));
                if (!ready[0]) android.os.SystemClock.sleep(50);
            } while (!ready[0] && android.os.SystemClock.elapsedRealtime() < deadline);
            scenario.onActivity(activity -> {
                View root = activity.findViewById(android.R.id.content);
                assertTrue("Welcome must offer YouTube sign-in", visible(root, "Sign in to YouTube"));
                View local = root.findViewWithTag("local");
                assertNotNull("Local playback must not require authorization", local);
                local.performClick();
                assertTrue(activity.findViewById(R.id.open_video).isShown());
                assertTrue(visible(root, "Now playing"));
                activity.findViewById(R.id.back_from_local).performClick();
                assertTrue(visible(root, "Sign in to YouTube"));
            });
        }
    }

    private static boolean visible(View root, String text) {
        if (!root.isShown()) return false;
        if (root instanceof TextView v && text.contentEquals(v.getText())) return true;
        if (root instanceof android.view.ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++)
                if (visible(group.getChildAt(i), text)) return true;
        return false;
    }
}
