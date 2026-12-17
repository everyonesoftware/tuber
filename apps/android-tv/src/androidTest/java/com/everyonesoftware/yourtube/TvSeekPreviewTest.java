package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.app.Instrumentation;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.KeyEvent;
import android.view.View;
import android.widget.FrameLayout;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import java.util.function.Consumer;
import org.junit.Test;

public class TvSeekPreviewTest {
    private final Instrumentation test = InstrumentationRegistry.getInstrumentation();
    private static final int ACCENT = 0xffc8df9f;
    private static final int FRAME = 0xfffe00fe;

    @Test public void paintsTimestampFallbackAndOnlyTheLatestFrame() throws Exception {
        var first = new AtomicReference<Consumer<Bitmap>>();
        var second = new AtomicReference<Consumer<Bitmap>>();
        var firstRequested = new CountDownLatch(1);
        var secondRequested = new CountDownLatch(1);
        var requests = new AtomicInteger();
        var canceled = new AtomicBoolean();
        var fixture = new AtomicReference<Fixture>();
        test.runOnMainSync(() -> {
            var ui = fixture();
            fixture.set(ui);
            ui.preview.bind((position, reply) -> {
                requests.incrementAndGet();
                if (position == 10_000) {
                    first.set(reply);
                    firstRequested.countDown();
                    return () -> canceled.set(true);
                }
                assertEquals(90_000, position);
                second.set(reply);
                secondRequested.countDown();
                return () -> { };
            });
            assertEquals(0, requests.get());
            ui.preview.show(10_000, 100_000);
            assertTrue("timestamp card appears before provider delivery", painted(ui, ACCENT, true));
            assertFalse("no fabricated image", painted(ui, FRAME, true));
        });
        var frame = Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888);
        frame.eraseColor(FRAME);
        try {
            assertTrue(firstRequested.await(3, TimeUnit.SECONDS));
            test.runOnMainSync(() -> {
                var ui = fixture.get();
                ui.preview.show(90_000, 100_000);
                assertTrue(canceled.get());
                assertTrue("card tracks the new target", painted(ui, ACCENT, false));
            });
            assertTrue(secondRequested.await(3, TimeUnit.SECONDS));
            first.get().accept(frame); // Simulate a result delivered after best-effort cancellation.
            test.runOnMainSync(() -> assertFalse(painted(fixture.get(), FRAME, false)));
            second.get().accept(frame);
            test.runOnMainSync(() -> {
                var ui = fixture.get();
                assertTrue("latest frame is painted", painted(ui, FRAME, false));
                ui.preview.hide();
                assertFalse(painted(ui, FRAME, false));
                assertFalse(painted(ui, ACCENT, false));
            });
        } finally {
            test.runOnMainSync(() -> fixture.get().preview.bind(null));
            frame.recycle();
        }
    }

    @Test public void enterAndCenterToggleOnlyOncePerPressAndHidePreview() {
        test.runOnMainSync(() -> {
            var ui = fixture();
            try {
                ui.preview.show(10_000, 100_000);
                var toggles = new AtomicInteger();
                for (int key : new int[]{KeyEvent.KEYCODE_ENTER, KeyEvent.KEYCODE_DPAD_CENTER}) {
                    int before = toggles.get();
                    assertTrue(ui.preview.dispatchToggle(key(10, KeyEvent.ACTION_DOWN, key, 0), true, toggles::incrementAndGet));
                    assertTrue(ui.preview.dispatchToggle(key(10, KeyEvent.ACTION_DOWN, key, 1), true, toggles::incrementAndGet));
                    assertTrue(ui.preview.dispatchToggle(key(10, KeyEvent.ACTION_UP, key, 0), false, toggles::incrementAndGet));
                    assertEquals(before + 1, toggles.get());
                }
                assertFalse(painted(ui, ACCENT, true));
                assertFalse(ui.preview.dispatchToggle(key(20, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 0), false,
                        toggles::incrementAndGet));
                assertFalse(ui.preview.dispatchToggle(key(20, KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_DPAD_RIGHT, 0), true,
                        toggles::incrementAndGet));
            } finally { ui.preview.hide(); }
        });
    }

    private static KeyEvent key(long when, int action, int key, int repeat) {
        return new KeyEvent(when, when, action, key, repeat);
    }

    private Fixture fixture() {
        var context = test.getTargetContext();
        var stage = new FrameLayout(context);
        var seek = new View(context);
        stage.addView(seek, new FrameLayout.LayoutParams(-1, 36, android.view.Gravity.BOTTOM));
        var preview = new TvSeekPreview(stage, seek, ACCENT, 0);
        float density = context.getResources().getDisplayMetrics().density;
        int width = Math.round(720 * density), height = Math.round(360 * density);
        stage.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        stage.layout(0, 0, width, height);
        return new Fixture(stage.getChildAt(1), preview);
    }

    private static boolean painted(Fixture fixture, int color, boolean leftHalf) {
        var card = fixture.view;
        var pixels = Bitmap.createBitmap(card.getWidth(), card.getHeight(), Bitmap.Config.ARGB_8888);
        try {
            card.draw(new Canvas(pixels));
            int half = pixels.getWidth() / 2;
            for (int y = 0; y < pixels.getHeight(); y++) {
                for (int x = leftHalf ? 0 : half; x < (leftHalf ? half : pixels.getWidth()); x++) {
                    if (pixels.getPixel(x, y) == color) return true;
                }
            }
            return false;
        } finally { pixels.recycle(); }
    }

    private record Fixture(View view, TvSeekPreview preview) { }
}
