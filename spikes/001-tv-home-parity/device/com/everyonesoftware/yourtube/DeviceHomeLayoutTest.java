package com.everyonesoftware.yourtube;

import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class DeviceHomeLayoutTest {
    @Test public void homeLayout() {
        HomeLayoutProbe.withOfflineImages(() -> {
            try (var activity = ActivityScenario.launch(LivingRoomActivity.class)) {
                activity.onActivity(host -> HomeLayoutProbe.run(host, host.getCacheDir()));
            }
        });
    }
}
