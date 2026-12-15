package com.everyonesoftware.yourtube;

import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import java.io.File;
import org.junit.Test;
import org.junit.runner.RunWith;
import org.robolectric.Robolectric;
import org.robolectric.RobolectricTestRunner;
import org.robolectric.annotation.Config;
import org.robolectric.annotation.GraphicsMode;

@RunWith(RobolectricTestRunner.class)
@Config(sdk = 36, qualifiers = "en-rUS-w960dp-h540dp-land-television-mdpi-notouch")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
public final class JvmHomeLayoutTest {
    @Test public void homeLayout() {
        HomeLayoutProbe.withOfflineImages(() -> {
            try (var activity = Robolectric.buildActivity(LivingRoomActivity.class).create()) {
                HomeLayoutProbe.run(activity.get(), new File(System.getProperty("headless.android.output")));
            }
        });
    }
}
