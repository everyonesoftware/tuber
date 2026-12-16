package com.everyonesoftware.tuber.tv;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertSame;
import static org.junit.Assert.assertTrue;

import android.content.Context;
import android.graphics.Rect;
import android.graphics.drawable.GradientDrawable;
import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.EditText;
import android.widget.RadioButton;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Predicate;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class TvSettingsTest {
    private static final int ROOT = 0xff22291f;
    private static final int EMBER = 0xff251e25;

    @Before @After public void resetAppearance() {
        assertTrue(context().getSharedPreferences("appearance", Context.MODE_PRIVATE).edit().clear().commit());
    }

    @Test public void remoteChangesPaletteInPlaceAndRelaunchRetainsIt() throws Exception {
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            openSettings(scenario);
            await(scenario, "Default Root Cellar radio is checked", a -> checked(a, "Root Cellar"));
            scenario.onActivity(a -> assertEquals(ROOT, background(a)));
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "Account action", a -> focused(a, "Connect YouTube"));
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "History reporting Settings entry", a -> focused(a, "Update YouTube History"));
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "SponsorBlock settings entry", a -> focused(a, "SponsorBlock"));
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "Ember Yam receives remote focus", a -> focused(a, "Ember Yam"));
            var originalActivity = new AtomicReference<LivingRoomActivity>();
            var originalRow = new AtomicReference<View>();
            scenario.onActivity(a -> {
                originalActivity.set(a);
                originalRow.set(a.getCurrentFocus());
            });
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Ember Yam is checked and still focused", a -> checked(a, "Ember Yam")
                    && !checked(a, "Root Cellar") && focused(a, "Ember Yam"));
            scenario.onActivity(a -> {
                assertSame(originalActivity.get(), a);
                assertSame(originalRow.get(), a.getCurrentFocus());
                assertEquals(EMBER, background(a));
            });
            scenario.recreate();
            await(scenario, "Recreation restores Ember Yam selection and focus", a -> checked(a, "Ember Yam")
                    && focused(a, "Ember Yam"));
            key(KeyEvent.KEYCODE_BACK);
            await(scenario, "Back restores the Settings launcher", a -> focused(a, "Settings"));
        }
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            scenario.onActivity(a -> assertEquals(EMBER, background(a)));
            openSettings(scenario);
            await(scenario, "New launch restores Ember Yam", a -> checked(a, "Ember Yam"));
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "Account action", a -> focused(a, "Connect YouTube"));
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "History reporting Settings entry", a -> focused(a, "Update YouTube History"));
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "SponsorBlock settings entry", a -> focused(a, "SponsorBlock"));
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "Ember Yam", a -> focused(a, "Ember Yam"));
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "Root Cellar", a -> focused(a, "Root Cellar"));
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Root Cellar is checked and still focused", a -> checked(a, "Root Cellar")
                    && !checked(a, "Ember Yam") && focused(a, "Root Cellar"));
            scenario.onActivity(a -> assertEquals(ROOT, background(a)));
        }
    }

    @Test public void searchUnderlineFollowsPaletteWithoutReplacingEditor() throws Exception {
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            openSearch(scenario);
            var original = new AtomicReference<EditText>();
            scenario.onActivity(a -> {
                var editor = (EditText) a.getCurrentFocus();
                original.set(editor);
                assertUnderline(editor, TvAppearance.Palette.ROOT_CELLAR);
            });
            key(KeyEvent.KEYCODE_BACK);
            await(scenario, "Back to Search rail", a -> focused(a, "Search"));
            key(KeyEvent.KEYCODE_DPAD_UP);
            openSettings(scenario);
            scenario.onActivity(a -> assertTrue(find(a.findViewById(android.R.id.content), "Ember Yam").performClick()));
            await(scenario, "Ember Yam applied", a -> checked(a, "Ember Yam"));
            key(KeyEvent.KEYCODE_BACK);
            await(scenario, "Settings rail", a -> focused(a, "Settings"));
            for (int i = 0; i < 6; i++) key(KeyEvent.KEYCODE_DPAD_UP);
            openSearch(scenario);
            scenario.onActivity(a -> {
                var editor = (EditText) a.getCurrentFocus();
                assertSame(original.get(), editor);
                assertUnderline(editor, TvAppearance.Palette.EMBER_YAM);
            });
        }
    }

    private static void openSearch(ActivityScenario<LivingRoomActivity> scenario) throws Exception {
        await(scenario, "Home rail", a -> focused(a, "Home"));
        key(KeyEvent.KEYCODE_DPAD_DOWN);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        await(scenario, "Search editor focused", a -> focused(a, "Search videos"));
    }

    private static void assertUnderline(EditText editor, TvAppearance.Palette palette) {
        var tint = editor.getBackgroundTintList();
        assertTrue("Search underline must be tinted by the current palette", tint != null);
        assertEquals(palette.accent, tint.getColorForState(editor.getDrawableState(), 0));
        assertEquals(palette.muted, tint.getDefaultColor());
    }

    @SuppressWarnings("deprecation")
    @Test public void settingsShowsInstalledTvPackageVersion() throws Exception {
        Context context = context();
        String version = context.getPackageManager().getPackageInfo(context.getPackageName(), 0).versionName;
        assertTrue(version != null && !version.trim().isEmpty());
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            openSettings(scenario);
            await(scenario, "Current Version displays installed TV version: " + version, a -> {
                View row = find(a.findViewById(android.R.id.content), "Current Version: " + version);
                return row != null && row.getGlobalVisibleRect(new Rect());
            });
        }
    }

    private static void openSettings(ActivityScenario<LivingRoomActivity> scenario) throws Exception {
        await(scenario, "Home rail", a -> focused(a, "Home"));
        for (int i = 0; i < 6; i++) key(KeyEvent.KEYCODE_DPAD_DOWN);
        await(scenario, "Settings launcher", a -> focused(a, "Settings"));
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        await(scenario, "Selection keeps focus on Settings", a -> focused(a, "Settings"));
        key(KeyEvent.KEYCODE_DPAD_RIGHT);
        await(scenario, "Settings Back to Home", a -> focused(a, "Back to Home"));
    }

    private static int background(LivingRoomActivity activity) {
        ViewGroup content = activity.findViewById(android.R.id.content);
        return ((GradientDrawable) content.getChildAt(0).getBackground()).getColors()[1];
    }

    private static boolean checked(LivingRoomActivity activity, String label) {
        return find(activity.findViewById(android.R.id.content), label) instanceof RadioButton option && option.isChecked();
    }

    private static boolean focused(LivingRoomActivity activity, String label) {
        View focus = activity.getCurrentFocus();
        return focus != null && (label.contentEquals(focus.getContentDescription() == null ? "" : focus.getContentDescription())
                || focus instanceof TextView text && label.contentEquals(text.getText()));
    }

    private static View find(View node, String label) {
        if (node.getVisibility() != View.VISIBLE) return null;
        if (node instanceof TextView text && label.contentEquals(text.getText())) return node;
        if (node instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View result = find(group.getChildAt(i), label);
                if (result != null) return result;
            }
        }
        return null;
    }

    private static void await(ActivityScenario<LivingRoomActivity> scenario, String label,
                              Predicate<LivingRoomActivity> condition) throws Exception {
        var ready = new AtomicBoolean();
        long deadline = SystemClock.uptimeMillis() + 5000;
        do {
            scenario.onActivity(a -> ready.set(a.hasWindowFocus() && condition.test(a)));
            if (ready.get()) return;
            Thread.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        assertTrue(label, ready.get());
    }

    private static Context context() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext();
    }

    private static void key(int code) {
        var input = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        long now = SystemClock.uptimeMillis();
        assertTrue(input.injectInputEvent(new KeyEvent(now, now, KeyEvent.ACTION_DOWN, code, 0, 0,
                -1, 0, 0, InputDevice.SOURCE_DPAD), true));
        assertTrue(input.injectInputEvent(new KeyEvent(now, SystemClock.uptimeMillis(), KeyEvent.ACTION_UP, code, 0, 0,
                -1, 0, 0, InputDevice.SOURCE_DPAD), true));
    }
}
