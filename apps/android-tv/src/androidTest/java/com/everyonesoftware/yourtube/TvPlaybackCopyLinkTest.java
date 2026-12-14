package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.content.Intent;
import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.inspector.WindowInspector;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.Test;

public final class TvPlaybackCopyLinkTest {
    private static final String ID = "01234_-ABcd";
    private static final String WATCH_LINK = "https://www.youtube.com/watch?v=" + ID;
    private static final String SENTINEL = "Unchanged clipboard";
    private static final String INFO = "Video information", COPY = "Copy YouTube link";
    private final android.app.Instrumentation test = InstrumentationRegistry.getInstrumentation();
    private final ClipboardManager clipboard = test.getTargetContext().getSystemService(ClipboardManager.class);

    @Test public void remoteCopiesOnlyOnCenterAndReturnsToVideoInformation() {
        var resolves = new AtomicInteger();
        TvPlaybackActivity.resolverForTest = (id, owner) -> {
            resolves.incrementAndGet();
            throw new java.io.IOException();
        };
        var open = new Intent(test.getTargetContext(), TvPlaybackActivity.class).putExtra("video-id", ID)
                .putExtra("video-title", "Fixture title").putExtra("video-channel", "Fixture publisher");
        try (var scenario = ActivityScenario.<TvPlaybackActivity>launch(open)) {
            try {
                awaitFocus("Retry playback");
                test.runOnMainSync(() -> clipboard.setPrimaryClip(ClipData.newPlainText("Fixture", SENTINEL)));
                await("fixture clipboard survives setup", () -> hasClipboardText(SENTINEL));
                key(KeyEvent.KEYCODE_DPAD_LEFT);
                awaitFocus(INFO);
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await("description scroller has initial focus", () -> focused() instanceof ScrollView);
                key(KeyEvent.KEYCODE_DPAD_RIGHT);
                awaitFocus(COPY);
                await("opening and focusing do not copy", () -> hasClipboardText(SENTINEL));
                key(KeyEvent.KEYCODE_BACK);
                awaitFocus(INFO);
                await("Back does not copy", () -> hasClipboardText(SENTINEL));

                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await("description scroller has initial focus after reopening", () -> focused() instanceof ScrollView);
                key(KeyEvent.KEYCODE_DPAD_RIGHT);
                awaitFocus(COPY);
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                awaitFocus(INFO);
                await("one plain-text canonical watch link reached the system clipboard", () -> hasClipboardText(WATCH_LINK));
                assertEquals("copy must not retry playback", 1, resolves.get());
                key(KeyEvent.KEYCODE_DPAD_RIGHT);
                awaitFocus("Retry playback");
                key(KeyEvent.KEYCODE_DPAD_RIGHT);
                awaitFocus("Open in YouTube");
            } finally {
                test.runOnMainSync(clipboard::clearPrimaryClip);
            }
        } finally {
            TvPlaybackActivity.resolverForTest = null;
        }
    }

    @Test public void sharedWatchLinkRejectsNonIds() {
        assertEquals(WATCH_LINK, HistoryResults.watchUri(ID).toASCIIString());
        for (String bad : new String[]{null, "", "abcdefghij", "abcdefghijkl", "0123456789\n",
                "0123456789é", "0123456789&", "0123456789#", "0123456789/", "0123456789%",
                ID + "&list=private", WATCH_LINK, "https://fixture.googlevideo.com/videoplayback"}) {
            assertNull(HistoryResults.watchUri(bad));
        }
    }

    private boolean hasClipboardText(String expected) {
        var clip = clipboard.getPrimaryClip();
        return clip != null && clip.getItemCount() == 1 && clip.getDescription().hasMimeType("text/plain")
                && expected.contentEquals(clip.getItemAt(0).getText()) && clip.getItemAt(0).getUri() == null
                && clip.getItemAt(0).getIntent() == null;
    }

    private void key(int code) { test.sendKeyDownUpSync(code); }
    private void awaitFocus(String label) {
        await("focus on " + label, () -> focused() instanceof TextView text && label.contentEquals(text.getText()));
    }
    private static View focused() {
        return WindowInspector.getGlobalWindowViews().stream().filter(View::hasWindowFocus)
                .findFirst().map(View::findFocus).orElse(null);
    }
    private void await(String stage, BooleanSupplier check) {
        long deadline = SystemClock.uptimeMillis() + 8_000;
        boolean[] seen = {false};
        do {
            test.runOnMainSync(() -> seen[0] = check.getAsBoolean());
            if (seen[0]) return;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("Missing " + stage);
    }
}
