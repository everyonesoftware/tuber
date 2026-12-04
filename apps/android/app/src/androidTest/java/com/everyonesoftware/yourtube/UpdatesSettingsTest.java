package com.everyonesoftware.yourtube;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import android.os.SystemClock;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import java.net.URI;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class UpdatesSettingsTest {
    @Test public void settingsShowsInstalledVersionAndCheckAction() {
        MainActivity.updateClientForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
            throw new java.io.IOException("Fixture offline");
        }).build();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            scenario.onActivity(activity -> activity.findViewById(R.id.settings_button).performClick());
            awaitText(scenario, "Couldn’t check for Android updates. Try again.");
            scenario.onActivity(activity -> {
                View settings = activity.findViewById(R.id.theme_settings);
                String version;
                try {
                    version = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName;
                } catch (android.content.pm.PackageManager.NameNotFoundException e) {
                    throw new AssertionError(e);
                }
                View heading = findText(settings, "Current Version: " + version);
                assertNotNull("Settings must show the installed APK version", heading);
                assertTrue(heading.isShown());
                var check = (Button) findText(settings, "Check for updates");
                assertNotNull("Settings must offer an explicit check", check);
                assertTrue(check.isShown() && check.isEnabled());
                assertNotNull(findText(settings, "Appearance theme"));
            });
        } finally {
            MainActivity.updateClientForTest = null;
        }
    }

    @Test public void startupCheckCoalescesWithManualAndSelectsOnlyAndroid() throws Exception {
        String releases = "https://github.com/everyonesoftware/tuber/releases/";
        String latest = releases + "latest/download/release-index.json";
        String index = releases + "download/v0.1.999999998/release-index.json";
        String asset = "https://release-assets.githubusercontent.com/github-production-release-asset/1/index";
        String body = """
                {"schema":1,"tag":"v0.1.999999998","sourceSha":"%1$s","platforms":{
                  "windows":{"version":"0.1.999999998"},
                  "android":{"version":"0.1.999999997","tag":"v0.1.999999997-android","sourceSha":"%1$s",
                    "download":"Tuber-0.1.999999997.apk","checksum":"Tuber-0.1.999999997.apk.sha256"}}}
                """.replace("%1$s", "aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa");
        var requests = new CopyOnWriteArrayList<String>();
        var opened = new AtomicReference<URI>();
        var indexBody = new AtomicReference<>(body);
        var checking = new CountDownLatch(1);
        var resumeCheck = new CountDownLatch(1);
        MainActivity.updateClientForTest = new OkHttpClient.Builder().followRedirects(false).addInterceptor(chain -> {
            var request = chain.request();
            String url = request.url().toString();
            requests.add(url);
            var response = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("Fixture");
            if (url.equals(latest) || url.equals(index)) {
                if (url.equals(latest)) {
                    checking.countDown();
                    try {
                        if (!resumeCheck.await(30, TimeUnit.SECONDS)) throw new java.io.IOException("Fixture timed out");
                    } catch (InterruptedException e) { throw new java.io.IOException(e); }
                }
                return response.code(302).header("Location", url.equals(latest) ? index : asset)
                        .body(ResponseBody.create("", null)).build();
            }
            if (url.equals(asset)) return response.code(200).body(ResponseBody.create(indexBody.get(), null)).build();
            throw new AssertionError("Unexpected update request");
        }).build();
        MainActivity.browserForTest = opened::set;
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            assertTrue("Launch must begin discovery before Settings opens", checking.await(5, TimeUnit.SECONDS));
            scenario.onActivity(activity -> {
                activity.findViewById(R.id.settings_button).performClick();
                var check = findText(activity.findViewById(R.id.theme_settings), "Check for updates");
                assertFalse(check.isEnabled());
                check.performClick();
            });
            scenario.recreate();
            awaitText(scenario, "Checking for Android updates…");
            resumeCheck.countDown();
            awaitText(scenario, "Android update available: 0.1.999999997");
            scenario.recreate();
            awaitText(scenario, "Android update available: 0.1.999999997");
            assertEquals(List.of(latest, index, asset), requests);
            assertNull(opened.get());
            scenario.onActivity(activity -> findText(activity.findViewById(R.id.theme_settings),
                    "Open Android release").performClick());
            assertEquals(URI.create(releases + "tag/v0.1.999999997-android"), opened.get());
            indexBody.set(body.replace("Tuber-0.1.999999997.apk", "unexpected.apk"));
            scenario.onActivity(activity -> findText(activity.findViewById(R.id.theme_settings),
                    "Check for updates").performClick());
            awaitText(scenario, "Couldn’t check for Android updates. Try again.");
            scenario.onActivity(activity -> {
                var settings = activity.findViewById(R.id.theme_settings);
                assertFalse(findText(settings, "Open Android release").isShown());
                assertTrue(findText(settings, "Check for updates").isEnabled());
            });
        } finally {
            resumeCheck.countDown();
            MainActivity.updateClientForTest = null;
            MainActivity.browserForTest = null;
        }
    }

    private static void awaitText(ActivityScenario<MainActivity> scenario, String label) {
        var shown = new AtomicReference<>(false);
        for (int i = 0; i < 100; i++) {
            scenario.onActivity(activity -> {
                var match = findText(activity.findViewById(R.id.theme_settings), label);
                shown.set(match != null && match.isShown());
            });
            if (shown.get()) return;
            SystemClock.sleep(50);
        }
        throw new AssertionError("Settings did not show: " + label);
    }

    private static View findText(View view, String label) {
        if (view instanceof TextView text && label.contentEquals(text.getText())) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                View match = findText(group.getChildAt(i), label);
                if (match != null) return match;
            }
        }
        return null;
    }
}
