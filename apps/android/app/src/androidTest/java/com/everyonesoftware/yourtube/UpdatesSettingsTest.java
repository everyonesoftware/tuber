package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.app.Activity;
import android.app.Instrumentation;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.SystemClock;
import android.provider.Settings;
import android.view.View;
import android.view.ViewGroup;
import android.widget.ScrollView;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URI;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.time.ZoneOffset;
import java.time.ZonedDateTime;
import java.time.format.DateTimeFormatter;
import java.util.List;
import java.util.Map;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import net.everyonesoftware.android.updates.GitHubApkClient;
import net.everyonesoftware.android.updates.UpdateApkExpectation;
import net.everyonesoftware.android.updates.UpdateApkHandoff;
import net.everyonesoftware.android.updates.UpdateApkInstaller;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public class UpdatesSettingsTest {
    private static final String VERSION = "0.1.999999997";
    private static final String TAG = "v" + VERSION + "-android";
    private static final String APK_NAME = "Tuber-android-" + VERSION + ".apk";
    private static final String APK_BYTES = "Not an Android package";
    private static final String SHA256 = "3d1b1a6faa85c76f7ff5ed17253d0d7ce0c2dae95e1e37f146aea2db17e3fd2a";
    private static final String CHECKSUM_BODY = SHA256 + "  " + APK_NAME + "\n";
    private static final String RELEASES = "https://github.com/everyonesoftware/tuber/releases/";
    private static final String LATEST = RELEASES + "latest/download/release-index.json";
    private static final String INDEX = RELEASES + "download/v0.1.999999998/release-index.json";
    private static final String CDN_INDEX = "https://release-assets.githubusercontent.com/github-production-release-asset/1/index";
    private static final String API = "https://api.github.com/repos/everyonesoftware/tuber/releases/tags/" + TAG;
    private static final String APK = RELEASES + "download/" + TAG + "/" + APK_NAME;
    private static final String CHECKSUM = APK + ".sha256";
    private static final String AVAILABLE = "Android update available: " + VERSION;
    private static final String CHECK_FAILED = "Couldn’t check for Android updates. Try again.";
    private static final String READY = "Android update verified. Ready to install.";
    private static final String DOWNLOAD = "Download Android update";
    private static final String INSTALL = "Install Android update";
    private static final String CHECK = "Check for updates";
    private static final String OPEN_RELEASE = "Open Android release";
    private static final String FIXTURE_INSTALLER = "com.everyonesoftware.yourtube.FIXTURE_INSTALLER";
    private static final String INDEX_BODY = """
            {"schema":1,"tag":"v0.1.999999998","sourceSha":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa","platforms":{
              "windows":{"version":"0.1.999999998"},
              "android":{"version":"0.1.999999997","tag":"v0.1.999999997-android","sourceSha":"aaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaaa",
                "download":"Tuber-android-0.1.999999997.apk","checksum":"Tuber-android-0.1.999999997.apk.sha256"}}}
            """;

    @Before @After public void resetFixtures() {
        MainActivity.updateClientForTest = null;
        MainActivity.updateInstallerForTest = null;
        MainActivity.browserForTest = null;
        assertTrue(retryPreferences().edit().remove("retry_at").commit());
    }

    @Test public void settingsShowsInstalledVersionAndCheckAction() {
        MainActivity.updateClientForTest = new GitHubApkClient("everyonesoftware", "tuber", "Tuber-android", true,
                url -> connection(url, 503, Map.of(), ""));
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openSettings(scenario);
            awaitText(scenario, CHECK_FAILED);
            scenario.onActivity(activity -> {
                var settings = activity.<ScrollView>findViewById(R.id.theme_settings);
                assertTrue(settings.isShown());
                String version;
                try {
                    version = activity.getPackageManager().getPackageInfo(activity.getPackageName(), 0).versionName;
                } catch (android.content.pm.PackageManager.NameNotFoundException e) { throw new AssertionError(e); }
                assertTrue(findText(settings, "Current Version: " + version).isShown());
                assertTrue(findText(settings, CHECK).isEnabled());
                assertNotNull(findText(settings, "Appearance theme"));
            });
        }
    }

    @Test public void startupCheckCoalescesWithManualAndSelectsOnlyAndroid() throws Exception {
        var feed = new Feed(true);
        var opened = new AtomicReference<URI>();
        MainActivity.updateClientForTest = feed.client();
        MainActivity.browserForTest = opened::set;
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            assertTrue("Launch must begin discovery before Settings opens", feed.checking.await(5, TimeUnit.SECONDS));
            openSettings(scenario);
            scenario.onActivity(activity -> {
                var check = findText(activity.findViewById(R.id.theme_settings), CHECK);
                assertFalse(check.isEnabled());
                check.performClick();
            });
            scenario.recreate();
            awaitText(scenario, "Checking for Android updates…");
            feed.resumeCheck.countDown();
            awaitText(scenario, AVAILABLE);
            scenario.recreate();
            awaitText(scenario, AVAILABLE);
            assertEquals(List.of(LATEST, INDEX, CDN_INDEX, API, CHECKSUM), feed.requests);
            assertNull(opened.get());
            scenario.onActivity(activity -> {
                var settings = activity.findViewById(R.id.theme_settings);
                var download = findText(settings, DOWNLOAD);
                assertNotNull("A discovered offer must have a separate download action", download);
                assertTrue(download.isShown() && download.isEnabled());
                assertFalse(findText(settings, INSTALL).isShown());
            });
            click(scenario, OPEN_RELEASE);
            assertEquals(URI.create(RELEASES + "tag/" + TAG), opened.get());
            feed.indexBody.set(INDEX_BODY.replace(APK_NAME, "unexpected.apk"));
            click(scenario, CHECK);
            awaitText(scenario, CHECK_FAILED);
            scenario.onActivity(activity -> {
                var settings = activity.findViewById(R.id.theme_settings);
                assertFalse(findText(settings, OPEN_RELEASE).isShown());
                assertTrue(findText(settings, CHECK).isEnabled());
            });
        } finally {
            feed.resumeCheck.countDown();
        }
    }

    @Test public void checksumMatchingNonApkNeverOffersInstall() {
        var feed = new Feed(false);
        MainActivity.updateClientForTest = feed.client();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openSettings(scenario);
            awaitText(scenario, AVAILABLE);
            click(scenario, DOWNLOAD);
            awaitText(scenario, "Couldn’t download or verify the Android update. Try again.");
            assertEquals(List.of(LATEST, INDEX, CDN_INDEX, API, CHECKSUM, APK), feed.requests);
            scenario.onActivity(activity -> {
                var settings = activity.findViewById(R.id.theme_settings);
                assertFalse(findText(settings, INSTALL).isShown());
                assertTrue(findText(settings, DOWNLOAD).isEnabled());
            });
        }
    }

    @Test public void installNeedsFreshTapsAfterRecreationAndPermissionReturn() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var app = instrumentation.getTargetContext();
        File directory = new UpdateApkInstaller(app).getStagingDirectory();
        var feed = new Feed(false);
        var preparing = new CountDownLatch(1);
        var finishPreparation = new CountDownLatch(1);
        var stages = new CopyOnWriteArrayList<File>();
        var preparations = new AtomicInteger();
        var permission = monitor(instrumentation, Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, "package");
        var installer = monitor(instrumentation, FIXTURE_INSTALLER, null);
        MainActivity.updateClientForTest = feed.client();
        // Replace archive identity and the final installer resolution, not network, staging, or lifecycle.
        MainActivity.updateInstallerForTest = new AndroidUpdateModel.InstallSupport() {
            @Override public File directory() { return directory; }
            @Override public void verify(File file, UpdateApkExpectation expected) throws IOException {
                assertEquals(APK_BYTES, new String(Files.readAllBytes(file.toPath()), StandardCharsets.UTF_8));
                assertEquals(VERSION, expected.getVersion());
                assertEquals(SHA256, expected.getSha256());
                stages.add(file);
            }
            @Override public UpdateApkHandoff prepare(File file, UpdateApkExpectation expected)
                    throws IOException, InterruptedException {
                assertEquals(stages.get(0), file);
                assertTrue(file.isFile());
                int attempt = preparations.incrementAndGet();
                if (attempt == 1) {
                    preparing.countDown();
                    assertTrue(finishPreparation.await(15, TimeUnit.SECONDS));
                }
                if (attempt <= 2) return new UpdateApkInstaller(app).prepare(file, expected);
                return new UpdateApkHandoff.Ready(new Intent(FIXTURE_INSTALLER));
            }
        };
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openSettings(scenario);
            awaitText(scenario, AVAILABLE);
            doubleTap(scenario, DOWNLOAD);
            awaitText(scenario, READY);
            assertEquals(0, preparations.get());
            assertEquals(List.of(LATEST, INDEX, CDN_INDEX, API, CHECKSUM, APK), feed.requests);
            doubleTap(scenario, INSTALL);
            assertTrue(preparing.await(5, TimeUnit.SECONDS));
            scenario.recreate();
            finishPreparation.countDown();
            awaitText(scenario, READY);
            assertEquals(1, preparations.get());
            assertEquals(0, permission.getHits());
            assertEquals(0, installer.getHits());

            click(scenario, INSTALL);
            awaitHits(permission, 1);
            awaitText(scenario, READY);
            assertEquals(2, preparations.get());
            assertEquals(0, installer.getHits());

            click(scenario, INSTALL);
            awaitHits(installer, 1);
            awaitText(scenario, READY);
            assertEquals(3, preparations.get());
            click(scenario, CHECK);
            awaitText(scenario, AVAILABLE);
            click(scenario, DOWNLOAD);
            awaitText(scenario, READY);
            assertEquals(2, stages.size());
            assertFalse(stages.get(0).equals(stages.get(1)));
            assertTrue("Android may still be reading the handed-off file", stages.get(0).isFile());
        } finally {
            finishPreparation.countDown();
            instrumentation.removeMonitor(permission);
            instrumentation.removeMonitor(installer);
        }
        assertTrue("Clearing the model must not delete a handed-off APK", stages.get(0).isFile());
        Files.deleteIfExists(stages.get(0).toPath()); // The monitor blocked the external handoff.
    }

    @Test public void forbiddenDeltaSecondsDefersNextLaunch() {
        long now = System.currentTimeMillis();
        long delay = TimeUnit.MINUTES.toMillis(20);
        assertRetryAcrossLaunches(403, "1200", now + delay, delay);
    }

    @Test public void rateLimitHttpDateDefersNextLaunch() {
        var date = ZonedDateTime.now(ZoneOffset.UTC).plusMinutes(25).withNano(0);
        assertRetryAcrossLaunches(429, DateTimeFormatter.RFC_1123_DATE_TIME.format(date),
                date.toInstant().toEpochMilli(), -1);
    }

    @Test public void unavailableDeltaSecondsCapsCooldownAtOneDay() {
        long now = System.currentTimeMillis();
        long delay = TimeUnit.DAYS.toMillis(1);
        assertRetryAcrossLaunches(503, Long.toString(Long.MAX_VALUE), now + delay, delay);
    }

    private void assertRetryAcrossLaunches(int code, String header, long earliest, long delay) {
        var failing = new CopyOnWriteArrayList<String>();
        MainActivity.updateClientForTest = retryClient(code, header, failing);
        long retryAt;
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openSettings(scenario);
            awaitText(scenario, CHECK_FAILED);
            assertEquals(List.of(LATEST), failing);
            retryAt = retryPreferences().getLong("retry_at", 0);
            long latest = delay < 0 ? earliest : System.currentTimeMillis() + delay;
            assertTrue("Expected persisted Retry-After in [" + earliest + ", " + latest + "], got " + retryAt,
                    retryAt >= earliest && retryAt <= latest);
        }

        var override = new CopyOnWriteArrayList<String>();
        MainActivity.updateClientForTest = retryClient(code, "5", override);
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openSettings(scenario);
            awaitCheckEnabled(scenario);
            assertTrue("Fresh Activity must not discover during cooldown", override.isEmpty());
            click(scenario, CHECK);
            awaitText(scenario, CHECK_FAILED);
            assertEquals(List.of(LATEST), override);
            assertEquals("A shorter manual Retry-After must not shorten the deadline",
                    retryAt, retryPreferences().getLong("retry_at", 0));
        }

        var feed = new Feed(false);
        MainActivity.updateClientForTest = feed.client();
        try (var scenario = ActivityScenario.launch(MainActivity.class)) {
            openSettings(scenario);
            awaitCheckEnabled(scenario);
            assertTrue(feed.requests.isEmpty());
            click(scenario, CHECK);
            awaitText(scenario, AVAILABLE);
            assertEquals(List.of(LATEST, INDEX, CDN_INDEX, API, CHECKSUM), feed.requests);
            assertEquals("Manual success must not reset a valid server deadline",
                    retryAt, retryPreferences().getLong("retry_at", 0));
        }
    }

    private static SharedPreferences retryPreferences() {
        return InstrumentationRegistry.getInstrumentation().getTargetContext()
                .getSharedPreferences("android_updates", Context.MODE_PRIVATE);
    }

    private static GitHubApkClient retryClient(int code, String header, List<String> requests) {
        return new GitHubApkClient("everyonesoftware", "tuber", "Tuber-android", true, url -> {
            requests.add(url.toString());
            return connection(url, code, Map.of("rEtRy-AfTeR", List.of(header)), "");
        });
    }

    private static final class Feed {
        final CountDownLatch checking = new CountDownLatch(1);
        final CountDownLatch resumeCheck;
        final CopyOnWriteArrayList<String> requests = new CopyOnWriteArrayList<>();
        final AtomicReference<String> indexBody = new AtomicReference<>(INDEX_BODY);

        Feed(boolean held) { resumeCheck = new CountDownLatch(held ? 1 : 0); }

        GitHubApkClient client() {
            // Kotlin-internal connection seam; production uses the public constructor and HTTPS.
            return new GitHubApkClient("everyonesoftware", "tuber", "Tuber-android", true, url -> {
                String target = url.toString();
                requests.add(target);
                if (target.equals(LATEST)) {
                    checking.countDown();
                    // Activity recreation can take longer on a cold or busy emulator.
                    try { assertTrue("The held index request was not released",
                            resumeCheck.await(60, TimeUnit.SECONDS)); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                    return connection(url, 302, Map.of("Location", List.of(INDEX)), "");
                }
                if (target.equals(INDEX)) return connection(url, 302, Map.of("Location", List.of(CDN_INDEX)), "");
                String body;
                if (target.equals(CDN_INDEX)) body = indexBody.get();
                else if (target.equals(API)) body = "{\"tag_name\":\"" + TAG
                        + "\",\"draft\":false,\"prerelease\":false,\"assets\":["
                        + asset(APK_NAME, APK, APK_BYTES.length()) + ","
                        + asset(APK_NAME + ".sha256", CHECKSUM, CHECKSUM_BODY.length()) + "]}";
                else if (target.equals(CHECKSUM)) body = CHECKSUM_BODY;
                else if (target.equals(APK)) body = APK_BYTES;
                else throw new AssertionError("Unexpected update request: " + target);
                return connection(url, 200, Map.of(), body);
            });
        }

        private static String asset(String name, String url, int size) {
            return "{\"name\":\"" + name + "\",\"browser_download_url\":\"" + url
                    + "\",\"state\":\"uploaded\",\"size\":" + size + "}";
        }
    }

    private static HttpURLConnection connection(URL url, int code, Map<String, List<String>> headers, String body) {
        return new HttpURLConnection(url) {
            @Override public void connect() { }
            @Override public void disconnect() { }
            @Override public boolean usingProxy() { return false; }
            @Override public int getResponseCode() { return code; }
            @Override public Map<String, List<String>> getHeaderFields() { return headers; }
            @Override public InputStream getInputStream() {
                return new ByteArrayInputStream(body.getBytes(StandardCharsets.UTF_8));
            }
        };
    }

    private static Instrumentation.ActivityMonitor monitor(Instrumentation instrumentation, String action, String scheme) {
        var filter = new IntentFilter(action);
        if (scheme != null) filter.addDataScheme(scheme);
        var monitor = new Instrumentation.ActivityMonitor(filter,
                new Instrumentation.ActivityResult(Activity.RESULT_CANCELED, null), true);
        instrumentation.addMonitor(monitor);
        return monitor;
    }

    private static void awaitHits(Instrumentation.ActivityMonitor monitor, int expected) {
        for (int i = 0; i < 100 && monitor.getHits() < expected; i++) SystemClock.sleep(50);
        assertEquals(expected, monitor.getHits());
    }

    private static void openSettings(ActivityScenario<MainActivity> scenario) {
        scenario.onActivity(activity -> activity.findViewById(R.id.settings_button).performClick());
    }

    private static void click(ActivityScenario<MainActivity> scenario, String label) {
        scenario.onActivity(activity -> assertTrue(action(activity, label).performClick()));
    }

    private static void doubleTap(ActivityScenario<MainActivity> scenario, String label) {
        scenario.onActivity(activity -> {
            var button = action(activity, label);
            button.performClick();
            button.performClick();
        });
    }

    private static View action(MainActivity activity, String label) {
        var button = findText(activity.findViewById(R.id.theme_settings), label);
        assertNotNull(button);
        assertTrue(button.isShown() && button.isEnabled());
        return button;
    }

    private static void awaitCheckEnabled(ActivityScenario<MainActivity> scenario) {
        var enabled = new AtomicReference<>(false);
        for (int i = 0; i < 100; i++) {
            scenario.onActivity(activity -> {
                var check = findText(activity.findViewById(R.id.theme_settings), CHECK);
                enabled.set(check != null && check.isShown() && check.isEnabled());
            });
            if (enabled.get()) return;
            SystemClock.sleep(50);
        }
        fail("Settings did not enable manual update discovery");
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
