package com.everyonesoftware.tuber.tv;

import static org.junit.Assert.assertTrue;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyEvent;
import android.view.View;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.atomic.AtomicBoolean;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class TvUpdatesTest {
    @Test public void settingsOffersManualCheckOnRemoteFocusPath() throws Exception {
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            focused(scenario, "Home");
            for (int i = 0; i < 6; i++) key(KeyEvent.KEYCODE_DPAD_DOWN);
            focused(scenario, "Settings");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            focused(scenario, "Settings");
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            focused(scenario, "Back to Home");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            focused(scenario, "Check for updates");
            key(KeyEvent.KEYCODE_DPAD_UP);
            focused(scenario, "Back to Home");
            key(KeyEvent.KEYCODE_BACK);
            focused(scenario, "Settings");
        }
    }

    private static void focused(ActivityScenario<LivingRoomActivity> scenario, String label) throws Exception {
        var ready = new AtomicBoolean();
        long deadline = SystemClock.uptimeMillis() + 5000;
        do {
            scenario.onActivity(a -> {
                View v = a.getCurrentFocus();
                ready.set(a.hasWindowFocus() && v != null && (label.equals(v.getContentDescription())
                        || v instanceof TextView text && label.contentEquals(text.getText())));
            });
            if (ready.get()) return;
            Thread.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        assertTrue("Remote focus should reach " + label, ready.get());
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
