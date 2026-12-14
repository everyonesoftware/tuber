package com.everyonesoftware.tuber.tv;

import static org.junit.Assert.assertArrayEquals;
import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertThrows;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayInputStream;
import java.io.File;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.security.MessageDigest;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import kotlin.Unit;
import net.everyonesoftware.android.updates.GitHubApkClient;
import net.everyonesoftware.android.updates.UpdateApkExpectation;
import net.everyonesoftware.android.updates.UpdateApkVerificationException;
import net.everyonesoftware.android.updates.UpdateApkVerifier;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class TvUpdateFeedTest {
    private static final String GITHUB = "https://github.com/everyonesoftware/tuber/releases/";
    private static final String LATEST = GITHUB + "latest/download/release-index.json";
    private static final String INDEX = GITHUB + "download/v0.1.1000-android/release-index.json";
    private static final String ROOT = GITHUB + "download/v0.1.901/";
    private static final String TAG = "v0.1.901";
    private static final String APK = "Tuber-android-tv-0.1.901.apk";
    private static final String API = "https://api.github.com/repos/everyonesoftware/tuber";
    private static final String RELEASE = API + "/releases/tags/" + TAG;
    private static final String REF = API + "/git/ref/tags/" + TAG;
    private static final String SHA = "a".repeat(40);
    private static final byte[] PAYLOAD = {9, 1, 8, 3, 7};

    @Test public void selectsExactTvReleaseFromNewerPhoneHostedIndex() throws Exception {
        var fixture = new Fixture();
        var offer = fixture.feed.check(900);
        assertNotNull(offer);
        assertEquals(TAG, offer.getTag());
        assertEquals(901L, offer.getBuild());
        assertEquals("0.1.901", offer.getVersion());
        assertEquals(digest(PAYLOAD), offer.getSha256());
        assertEquals(List.of(LATEST, INDEX, RELEASE, REF, ROOT + APK + ".sha256"), fixture.requests);
        fixture.requests.clear();
        assertNull(fixture.feed.check(901));
        assertNull(fixture.feed.check(902));
        assertEquals(List.of(LATEST, INDEX, LATEST, INDEX), fixture.requests);
    }

    @Test public void rejectsPhoneFilenameCaseChangesAndWrongTagSource() throws Exception {
        for (String name : List.of("Tuber-android-0.1.901.apk", "tuber-android-tv-0.1.901.apk", APK + "-unsigned")) {
            var fixture = new Fixture();
            fixture.put(INDEX, fixture.text(INDEX).replace(APK, name));
            assertThrows(IOException.class, () -> fixture.feed.check(901));
            assertEquals(List.of(LATEST, INDEX), fixture.requests);
        }
        var fixture = new Fixture();
        fixture.put(REF, fixture.text(REF).replace(SHA, "c".repeat(40)));
        assertThrows(IOException.class, () -> fixture.feed.check(900));
        assertEquals(List.of(LATEST, INDEX, RELEASE, REF), fixture.requests);
    }

    @Test public void rejectsBadChecksumSidecarAndApiDigest() throws Exception {
        var fixture = new Fixture();
        fixture.put(ROOT + APK + ".sha256", "0".repeat(64) + "  " + APK + "\n");
        assertThrows(IOException.class, () -> fixture.feed.check(900));
        var wrongDigest = new Fixture();
        wrongDigest.put(RELEASE, wrongDigest.text(RELEASE).replace(digest(PAYLOAD), "0".repeat(64)));
        assertThrows(IOException.class, () -> wrongDigest.feed.check(900));
    }

    @Test public void sharedTransferFetchesExactTvFilenameAndRejectsTampering() throws Exception {
        var offer = new Fixture().feed.check(900);
        var requests = new ArrayList<String>();
        byte[][] response = {PAYLOAD};
        var client = new GitHubApkClient("everyonesoftware", "tuber", "Tuber-android-tv", false, url -> {
            requests.add(url.toString());
            return new TestConnection(url, response[0]);
        });
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        File staged = File.createTempFile("tv-test-", ".apk", context.getCacheDir());
        try {
            client.download(offer, staged, progress -> Unit.INSTANCE);
            assertArrayEquals(PAYLOAD, Files.readAllBytes(staged.toPath()));
            response[0] = new byte[PAYLOAD.length];
            assertThrows(IOException.class, () -> client.download(offer, staged, progress -> Unit.INSTANCE));
            assertArrayEquals(PAYLOAD, Files.readAllBytes(staged.toPath()));
            response[0] = new byte[PAYLOAD.length - 1];
            assertThrows(IOException.class, () -> client.download(offer, staged, progress -> Unit.INSTANCE));
            assertEquals(List.of(ROOT + APK, ROOT + APK, ROOT + APK), requests);
        } finally {
            Files.deleteIfExists(staged.toPath());
        }
    }

    @Test public void realPackageManagerRejectsWrongPackageAndNonUpgrade() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var target = instrumentation.getTargetContext();
        var verifier = new UpdateApkVerifier(target);
        var foreign = new File(instrumentation.getContext().getApplicationInfo().sourceDir);
        assertEquals("APK package does not match", assertThrows(UpdateApkVerificationException.class,
                () -> verifier.verify(foreign, expected(foreign, 901, "0.1.901"))).getMessage());
        var installed = new File(target.getApplicationInfo().sourceDir);
        var info = target.getPackageManager().getPackageInfo(target.getPackageName(), 0);
        assertEquals("APK version does not match a newer offered build", assertThrows(UpdateApkVerificationException.class,
                () -> verifier.verify(installed, expected(installed, TvSettings.installedBuild(target),
                        info.versionName))).getMessage());
        var provider = target.getPackageManager().resolveContentProvider(target.getPackageName() + ".androidcommon.updates", 0);
        assertNotNull(provider);
        assertFalse(provider.exported);
        assertTrue(provider.grantUriPermissions);
    }

    private static UpdateApkExpectation expected(File apk, long build, String version) throws Exception {
        return new UpdateApkExpectation(apk.length(), digest(Files.readAllBytes(apk.toPath())), build, version);
    }

    private static String digest(byte[] bytes) throws Exception {
        StringBuilder hex = new StringBuilder(64);
        for (byte value : MessageDigest.getInstance("SHA-256").digest(bytes)) {
            hex.append(String.format(Locale.ROOT, "%02x", value & 0xff));
        }
        return hex.toString();
    }

    private static final class Fixture {
        final List<String> requests = new ArrayList<>();
        final Map<String, byte[]> bodies = new HashMap<>();
        final TvUpdateFeed feed = new TvUpdateFeed(new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            String url = request.url().toString();
            requests.add(url);
            var response = new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("fixture");
            if (url.equals(LATEST)) return response.code(302).header("Location", INDEX)
                    .body(ResponseBody.create(new byte[0], null)).build();
            byte[] body = bodies.get(url);
            if (body == null) throw new AssertionError("Unexpected release request: " + url);
            return response.code(200).body(ResponseBody.create(body, null)).build();
        }).build());

        Fixture() throws Exception {
            put(INDEX, """
                {"schema":1,"tag":"v0.1.1000-android","sourceSha":"%s","platforms":{
                  "android":{"version":"0.1.1000","download":"Tuber-android-0.1.1000.apk"},
                  "android-tv":{"version":"0.1.901","tag":"%s","sourceSha":"%s","download":"%s","checksum":"%s.sha256"}
                }}""".formatted("b".repeat(40), TAG, SHA, APK, APK));
            String sidecar = digest(PAYLOAD) + "  " + APK + "\n";
            put(ROOT + APK + ".sha256", sidecar);
            put(RELEASE, """
                {"tag_name":"%s","draft":false,"prerelease":false,"assets":[%s,%s]}""".formatted(TAG,
                    asset(APK, PAYLOAD), asset(APK + ".sha256", sidecar.getBytes(StandardCharsets.UTF_8))));
            put(REF, """
                {"ref":"refs/tags/%s","object":{"type":"commit","sha":"%s"}}""".formatted(TAG, SHA));
        }
        void put(String url, String body) { bodies.put(url, body.getBytes(StandardCharsets.UTF_8)); }
        String text(String url) { return new String(bodies.get(url), StandardCharsets.UTF_8); }
        static String asset(String name, byte[] payload) throws Exception {
            return """
                {"name":"%s","state":"uploaded","browser_download_url":"%s%s","size":%d,"digest":"sha256:%s"}
                """.formatted(name, ROOT, name, payload.length, digest(payload));
        }
    }

    private static final class TestConnection extends HttpURLConnection {
        private final byte[] bytes;
        TestConnection(URL url, byte[] bytes) { super(url); this.bytes = bytes; }
        @Override public void connect() { }
        @Override public void disconnect() { }
        @Override public boolean usingProxy() { return false; }
        @Override public int getResponseCode() { return 200; }
        @Override public InputStream getInputStream() { return new ByteArrayInputStream(bytes); }
        @Override public String getHeaderField(String field) {
            return "Content-Length".equalsIgnoreCase(field) ? Integer.toString(bytes.length) : null;
        }
        @Override public Map<String, List<String>> getHeaderFields() {
            return Map.of("Content-Length", List.of(Integer.toString(bytes.length)));
        }
    }
}
