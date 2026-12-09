package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class TvRefreshDispatchTest {
    @Test public void coldBootstrapOutageLeavesGrantRetryableAfterReopen() throws Exception {
        try (var test = new Fixture()) {
            byte[] original = Files.readAllBytes(test.vault.toPath());
            test.failScript = true;
            expectFailure(TvAccounts.Failure.Reason.OFFLINE, test.reopen(), test.slot);
            assertEquals(Arrays.asList("/tv", "/s/tv/fixture/base.js"), test.requests);
            assertArrayEquals(original, Files.readAllBytes(test.vault.toPath()));

            test.requests.clear();
            test.failScript = false;
            assertTrue(test.reopen().profiles(test.slot).profiles().get(0).selected());
            assertEquals(Arrays.asList("/tv", "/s/tv/fixture/base.js", "/o/oauth2/token",
                    "/youtubei/v1/account/accounts_list"), test.requests);
        }
    }

    @Test public void missingTokenResponseBlocksReplayAfterReopen() throws Exception {
        try (var test = new Fixture()) {
            test.failToken = true;
            expectFailure(TvAccounts.Failure.Reason.RECONNECT, test.reopen(), test.slot);
            assertEquals(Arrays.asList("/tv", "/s/tv/fixture/base.js", "/o/oauth2/token"), test.requests);

            test.requests.clear();
            test.failToken = false;
            expectFailure(TvAccounts.Failure.Reason.RECONNECT, test.reopen(), test.slot);
            assertTrue(test.requests.isEmpty());
        }
    }

    @Test public void markerWriteFailureStopsTokenDispatch() throws Exception {
        try (var test = new Fixture()) {
            var stage = test.vault.toPath().resolveSibling("accounts.enc.new");
            Files.createDirectory(stage);
            var obstruction = Files.createFile(stage.resolve("blocked"));
            try {
                expectFailure(TvAccounts.Failure.Reason.STORAGE, test.reopen(), test.slot);
                assertEquals(Arrays.asList("/tv", "/s/tv/fixture/base.js"), test.requests);
            } finally {
                Files.delete(obstruction);
                Files.delete(stage);
            }
            assertTrue(test.reopen().profiles(test.slot).profiles().get(0).selected());
        }
    }

    private static void expectFailure(TvAccounts.Failure.Reason reason, TvAccounts accounts, String slot)
            throws Exception {
        try { accounts.profiles(slot); fail("Expected account operation failure"); }
        catch (TvAccounts.Failure expected) { assertEquals(reason, expected.reason()); }
    }

    private static final class Fixture implements TvYouTubeAuth.Transport, AutoCloseable {
        final File root = Files.createTempDirectory(InstrumentationRegistry.getInstrumentation()
                .getTargetContext().getNoBackupFilesDir().toPath(), "tv-refresh-dispatch").toFile();
        final File vault = new File(root, "accounts.enc");
        final String alias = "tv-refresh-test." + UUID.randomUUID();
        final String slot = UUID.randomUUID().toString();
        final List<String> requests = new ArrayList<>();
        boolean failScript;
        boolean failToken;

        Fixture() throws Exception {
            var rows = new JSONArray().put(new JSONObject().put("slot", slot).put("account", "Fixture Owner")
                    .put("profile", "Fixture Owner").put("grant", "fixture-grant").put("route", JSONObject.NULL)
                    .put("refreshing", false));
            new TvAccountStore(root, alias).save(rows.toString().getBytes(StandardCharsets.UTF_8));
        }

        TvAccounts reopen() {
            return new TvAccounts(root, alias, this);
        }

        @Override public TvYouTubeAuth.Reply fetch(URI uri, Map<String, String> headers, String body, int limit)
                throws IOException {
            requests.add(uri.getPath());
            return switch (uri.getPath()) {
                case "/tv" -> {
                    assertNull(body);
                    yield ok("<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
                }
                case "/s/tv/fixture/base.js" -> {
                    assertNull(body);
                    if (failScript) throw new IOException();
                    yield ok("clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
                }
                case "/o/oauth2/token" -> {
                    assertNotNull(body);
                    assertTrue(body.contains("\"refresh_token\":\"fixture-grant\""));
                    assertMarkerPublished();
                    if (failToken) throw new IOException();
                    yield ok("{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
                }
                case "/youtubei/v1/account/accounts_list" -> ok("""
                        {"contents":[{"accountItemSectionRenderer":{"contents":[
                            {"accountItem":{"accountName":{"simpleText":"Fixture Owner"}}}
                        ]}}]}
                        """);
                default -> throw new AssertionError("Unexpected provider request");
            };
        }

        private void assertMarkerPublished() throws IOException {
            try {
                byte[] saved = new TvAccountStore(root, alias).load();
                try {
                    assertTrue(new JSONArray(new String(saved, StandardCharsets.UTF_8))
                            .getJSONObject(0).getBoolean("refreshing"));
                } finally { Arrays.fill(saved, (byte) 0); }
            } catch (java.security.GeneralSecurityException | org.json.JSONException failure) {
                throw new AssertionError("Could not read the durable fixture marker");
            }
        }

        private static TvYouTubeAuth.Reply ok(String body) { return new TvYouTubeAuth.Reply(200, body); }

        @Override public void close() throws Exception {
            try { reopen().signOut(slot); }
            finally { TvAccountStore.keyStore().deleteEntry(alias + TvAccountStore.KEY_SUFFIX); }
        }
    }
}
