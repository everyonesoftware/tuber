package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.FutureTask;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.CookieJar;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONObject;
import org.junit.Test;

public final class VideoAccountClientTest {
    private static final String VIDEO = "abcdefghijk", FOREIGN = "abcdefghijl";
    private static final String LIST = "PL0123456789abcdefghijklmnopqrstuv";
    private static final String OTHER = "PL0123456789ABCDEFGHIJKLMNOPQRSTUV";
    private static final String LEGACY = "FL0123456789abcdefghijkl";
    private static final String PICKER = "playlist/get_add_to_playlist", EDIT = "browse/edit_playlist";
    private static final String CREATE = "playlist/create", ACK = "{\"responseContext\":{}}";
    private static final String TYPE = "TRANSPORT_CONTROLS_BUTTON_TYPE_LIKE_BUTTON";
    private static final YouTubeAuth.Session SESSION = new YouTubeAuth.Session("fixture-access", "fixture-refresh", Long.MAX_VALUE);
    private static final YouTubeAuth.Identity OWNER = new YouTubeAuth.Identity("Owner", null, null);
    private static final YouTubeAuth.Identity BRAND = new YouTubeAuth.Identity("Brand", null, "fixture-brand");
    static final String CHANNEL = "UC0123456789abcdefghijkl";
    private static final String OTHER_CHANNEL = "UC0123456789ABCDEFGHIJKL";

    static String subscriptionNext(String video, boolean member) {
        return next(video, video, "\"owner\":{\"videoOwnerRenderer\":{\"title\":{\"simpleText\":\"Verified Studio\"},"
                + "\"navigationEndpoint\":{\"browseEndpoint\":{\"browseId\":\"" + CHANNEL + "\"}},\"subscribed\":" + member + "}}", "{}");
    }

    @Test public void subscriptionRequiresBoundUnambiguousOwnerAndMembership() throws Exception {
        String valid = subscriptionNext(VIDEO, true);
        var f = new Fixture(valid, subscriptionNext(FOREIGN, true), valid.replace("\"subscribed\":true", "\"subscribed\":true,\"subscribed\":true"),
                valid.replace("\"subscribed\":true", "\"subscribed\":\"true\""), valid.replace(CHANNEL, "bad-id"),
                valid.replace("\"subscribed\":true", "\"subscribed\":true,\"subscribeButton\":{\"subscribeButtonRenderer\":{\"channelId\":\"" + OTHER_CHANNEL + "\"}}"),
                valid.replace("\"subscribed\":true", "\"subscribed\":true,\"subscriptionButton\":{\"subscribed\":false}"),
                "{\"loggedOut\":true," + valid.substring(1), next(VIDEO, VIDEO, "\"shortBylineText\":{\"simpleText\":\"Verified Studio\"}", "{}"));
        var channel = f.client.readSubscription(SESSION, BRAND, VIDEO, () -> false);
        assertEquals(CHANNEL, channel.id());
        assertEquals("Verified Studio", channel.name());
        assertTrue(channel.subscribed());
        for (int n = 0; n < 8; n++) assertNull(f.client.readSubscription(SESSION, BRAND, VIDEO, () -> false));
        assertEquals(9, f.paths().size());
        assertTrue(f.paths().stream().allMatch("next"::equals));
    }

    @Test public void subscriptionMembershipRequiresALocalTypedTargetAndChecksAuthenticatedUnsubscribe() throws Exception {
        String owner = "\"owner\":{\"videoOwnerRenderer\":{\"title\":{\"simpleText\":\"Verified Studio\"},"
                + "\"navigationEndpoint\":{\"browseEndpoint\":{\"browseId\":\"" + CHANNEL + "\"}}}}";
        String service = "{\"authDeterminedCommand\":{\"authenticatedCommand\":{\"unsubscribeEndpoint\":{\"channelIds\":[\""
                + CHANNEL + "\"]}}}}";
        String modern = "{\"buttons\":[{\"type\":\"TRANSPORT_CONTROLS_BUTTON_TYPE_SUBSCRIBE\",\"button\":{\"subscribeButtonRenderer\":{"
                + "\"subscribed\":true,\"serviceEndpoints\":[SERVICE]}}}]}";
        String legacy = "{\"subscribeButton\":{\"toggleButtonRenderer\":{\"isToggled\":true,\"toggledServiceEndpoint\":SERVICE}}}";
        String foreign = service.replace(CHANNEL, OTHER_CHANNEL);
        String missing = "{\"authDeterminedCommand\":{\"authenticatedCommand\":{\"unsubscribeEndpoint\":{}}}}";
        var f = new Fixture(next(VIDEO, VIDEO, owner, modern.replace("SERVICE", "")),
                next(VIDEO, VIDEO, owner, legacy.replace(",\"toggledServiceEndpoint\":SERVICE", "")),
                next(VIDEO, VIDEO, owner, modern.replace("SERVICE", foreign)),
                next(VIDEO, VIDEO, owner, legacy.replace("SERVICE", foreign)),
                next(VIDEO, VIDEO, owner, modern.replace("SERVICE", missing)),
                next(VIDEO, VIDEO, owner, legacy.replace("SERVICE", missing)),
                next(VIDEO, VIDEO, owner, modern.replace("SERVICE", service)),
                next(VIDEO, VIDEO, owner, legacy.replace("SERVICE", service)));
        for (int n = 0; n < 6; n++) assertNull("Unbound, foreign or malformed membership " + n,
                f.client.readSubscription(SESSION, BRAND, VIDEO, () -> false));
        for (int n = 0; n < 2; n++) assertTrue(f.client.readSubscription(SESSION, BRAND, VIDEO, () -> false).subscribed());
        assertEquals(8, f.paths().size());
        assertTrue(f.paths().stream().allMatch("next"::equals));
    }

    @Test public void subscriptionPreflightsAndReconcilesAmbiguousWritesWithoutReplay() throws Exception {
        String on = subscriptionNext(VIDEO, true), off = subscriptionNext(VIDEO, false);
        var expected = new VideoAccountClient.ChannelSubscription(CHANNEL, "Verified Studio", true);
        var f = new Fixture(on, new IOException("fixture"), off, off, ACK, off, on.replace(CHANNEL, OTHER_CHANNEL));
        var result = f.client.changeSubscription(SESSION, BRAND, VIDEO, expected, false, () -> false);
        assertNotNull(result);
        assertFalse(result.subscribed());
        assertNull(f.client.changeSubscription(SESSION, OWNER, VIDEO, expected, true, () -> false));
        assertNull(f.client.changeSubscription(SESSION, OWNER, VIDEO, expected, false, () -> false));
        assertEquals(List.of("next", "subscription/unsubscribe", "next", "next", "subscription/subscribe", "next", "next"), f.paths());
        var payload = request(f, 1, BRAND, false);
        assertEquals(1, payload.getJSONArray("channelIds").length());
        assertEquals(CHANNEL, payload.getJSONArray("channelIds").getString(0));
        assertEquals("", payload.getString("params"));
        assertEquals(CHANNEL, request(f, 4, OWNER, false).getJSONArray("channelIds").getString(0));
    }

    @Test public void channelWriteCannotOutliveRetiredPreflight() throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var retired = new AtomicBoolean();
        var f = new Fixture(new Held(entered, release, subscriptionNext(VIDEO, true)));
        var expected = new VideoAccountClient.ChannelSubscription(CHANNEL, "Verified Studio", true);
        var work = new FutureTask<>(() -> {
            assertThrows(InterruptedException.class, () -> f.client.changeSubscription(SESSION, BRAND, VIDEO, expected, false, retired::get));
            return true;
        });
        new Thread(work).start();
        try {
            assertTrue(entered.await(5, TimeUnit.SECONDS));
            retired.set(true);
            release.countDown();
            assertTrue(work.get(5, TimeUnit.SECONDS));
            assertEquals(List.of("next"), f.paths());
        } finally { release.countDown(); }
    }

    @Test public void readsOnlyCurrentVideoAndExactBrandScope() throws Exception {
        var f = new Fixture(next(VIDEO, VIDEO, "\"likeStatus\":\"LIKE\"", "{}"));
        assertEquals(Boolean.TRUE, f.client.readLike(SESSION, BRAND, VIDEO, () -> false));
        assertEquals(List.of("next"), f.paths());
        assertEquals(VIDEO, request(f, 0, BRAND, false).getString("videoId"));
    }

    @Test public void likeReadsLegacyAndTypedReplayOnlyButRejectsConflictAndDuplicateEvidence() throws Exception {
        var legacy = "{\"likeButton\":{\"toggleButtonRenderer\":{\"isToggled\":false}}}";
        var typed = "{\"buttons\":[{\"type\":\"" + TYPE + "\",\"button\":{\"toggleButtonRenderer\":{\"isToggled\":true}}}]}";
        var wrongCommand = "{\"likeButton\":{\"toggleButtonRenderer\":{\"isToggled\":true,\"toggledServiceEndpoint\":{"
                + "\"authDeterminedCommand\":{\"authenticatedCommand\":{\"likeEndpoint\":{\"target\":{\"videoId\":\"" + FOREIGN + "\"}}}}}}}}";
        var duplicate = "\"likeStatus\":\"INDIFFERENT\",\"li" + "\\u006beStatus\":\"LIKE\"";
        String liked = "\"likeStatus\":\"LIKE\"";
        var f = new Fixture(next(VIDEO, null, "", legacy), next(null, VIDEO, "", typed),
                next(VIDEO, FOREIGN, liked, "{}"), next(FOREIGN, VIDEO, liked, "{}"),
                next(VIDEO, VIDEO, liked, legacy), next(VIDEO, VIDEO, duplicate, "{}"),
                next(VIDEO, VIDEO, liked, wrongCommand), next(null, null, liked, typed),
                next(VIDEO, null, "", "{\"addToPlaylistButton\":{\"likeStatus\":\"LIKE\"}}"));
        assertEquals(Boolean.FALSE, f.client.readLike(SESSION, OWNER, VIDEO, () -> false));
        assertEquals(Boolean.TRUE, f.client.readLike(SESSION, OWNER, VIDEO, () -> false));
        for (int attempt = 0; attempt < 7; attempt++) assertNull(f.client.readLike(SESSION, OWNER, VIDEO, () -> false));
        assertEquals(9, f.requests.size());
    }

    @Test public void ambiguousLikeWriteReadsBackOnceWithoutReplaying() throws Exception {
        var f = new Fixture(like(false), new IOException("private-fixture"), like(true));
        assertEquals(Boolean.TRUE, f.client.changeLike(SESSION, BRAND, VIDEO, true, () -> false));
        assertEquals(List.of("next", "like/like", "next"), f.paths());
        for (int step : new int[] {0, 2}) assertEquals(VIDEO, request(f, step, BRAND, false).getString("videoId"));
        var target = request(f, 1, BRAND, false).getJSONObject("target");
        assertEquals(1, target.length());
        assertEquals(VIDEO, target.getString("videoId"));
    }

    @Test public void productionNetworkAdmissionRejectsReplayRetirementAndRetargeting() throws Exception {
        var transport = VideoAccountClient.transport();
        assertFalse(transport.followRedirects());
        assertFalse(transport.followSslRedirects());
        assertFalse(transport.retryOnConnectionFailure());
        assertSame(CookieJar.NO_COOKIES, transport.cookieJar());
        var gate = transport.networkInterceptors().get(0);
        var retired = new AtomicBoolean();
        var f = new Fixture(like(false), ACK, like(true));
        assertEquals(Boolean.TRUE, f.client.changeLike(SESSION, BRAND, VIDEO, true, retired::get));
        Request write = f.requests.get(1);
        var admitted = new AtomicInteger();
        assertThrows(IOException.class, () -> gate.intercept(network(write.newBuilder().url("https://fixture.invalid/").build(), admitted)));
        assertThrows(IOException.class, () -> gate.intercept(network(write.newBuilder().header("Cookie", "fixture=1").build(), admitted)));
        assertEquals(0, admitted.get());
        try (var response = gate.intercept(network(write, admitted))) {
            assertEquals(503, response.code());
            assertNull(response.header("Retry-After"));
        }
        assertThrows(IOException.class, () -> gate.intercept(network(write, admitted)));
        retired.set(true);
        assertThrows(IOException.class, () -> gate.intercept(network(f.requests.get(2), admitted)));
        assertEquals(1, admitted.get());
    }

    private static Interceptor.Chain network(Request request, AtomicInteger admitted) {
        return (Interceptor.Chain) java.lang.reflect.Proxy.newProxyInstance(Interceptor.Chain.class.getClassLoader(),
                new Class<?>[] {Interceptor.Chain.class}, (proxy, method, arguments) -> switch (method.getName()) {
                    case "request" -> request;
                    case "proceed" -> {
                        assertSame(request, arguments[0]);
                        admitted.incrementAndGet();
                        yield new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("Fixture")
                                .code(503).header("Retry-After", "0").body(ResponseBody.create("", null)).build();
                    }
                    default -> throw new AssertionError("Unexpected interceptor method");
                });
    }

    @Test public void likeSkipsUnknownOrMatchingAndDoesNotTrustAcknowledgement() throws Exception {
        var f = new Fixture(next(FOREIGN, FOREIGN, "\"likeStatus\":\"LIKE\"", "{}"), like(false), like(true), ACK, like(true));
        assertNull(f.client.changeLike(SESSION, OWNER, VIDEO, false, () -> false));
        assertEquals(Boolean.FALSE, f.client.changeLike(SESSION, OWNER, VIDEO, false, () -> false));
        assertNull(f.client.changeLike(SESSION, OWNER, VIDEO, false, () -> false));
        assertEquals(List.of("next", "next", "next", "like/removelike", "next"), f.paths());
        assertEquals(VIDEO, request(f, 3, OWNER, false).getJSONObject("target").getString("videoId"));
    }

    @Test public void pickerPreservesExplicitStateAndDiscardsAmbiguousOrWrongTargets() throws Exception {
        String removeForeign = ",\"removeFromPlaylistServiceEndpoint\":{\"playlistEditEndpoint\":{\"playlistId\":\"" + LEGACY
                + "\",\"actions\":[{\"action\":\"ACTION_REMOVE_VIDEO_BY_VIDEO_ID\",\"removedVideoId\":\"" + FOREIGN + "\"}]}}";
        var f = new Fixture(picker(row("WL", "NONE", "PRIVATE", ""), row(LIST, "ALL", "UNLISTED", ""),
                row(OTHER, "NONE", null, ",\"containsSelectedV" + "\\u0069deos\":\"ALL\""), row(LEGACY, "ALL", "PUBLIC", removeForeign),
                row("LL", "ALL", "PRIVATE", "")),
                picker(row(LIST, "NONE", null, ""), row(OTHER, "NONE", null, ",\"playl" + "\\u0069stId\":\"" + LIST + "\""),
                        row(LEGACY, "SOME", "PUBLIC", "")), picker());
        var result = f.client.readPlaylists(SESSION, BRAND, VIDEO, () -> false);
        assertEquals(List.of(new VideoAccountClient.Playlist("WL", "Watch later", VideoAccountClient.Visibility.PRIVATE, false),
                new VideoAccountClient.Playlist(LIST, "Playlist", VideoAccountClient.Visibility.UNLISTED, true),
                new VideoAccountClient.Playlist(OTHER, "Playlist", null, null)), result);
        assertEquals(List.of(new VideoAccountClient.Playlist(LEGACY, "Playlist", VideoAccountClient.Visibility.PUBLIC, null)),
                f.client.readPlaylists(SESSION, BRAND, VIDEO, () -> false));
        assertEquals(List.of(), f.client.readPlaylists(SESSION, BRAND, VIDEO, () -> false));
        assertEquals(List.of(PICKER, PICKER, PICKER), f.paths());
        var videos = request(f, 0, BRAND, false).getJSONArray("videoIds");
        assertEquals(1, videos.length());
        assertEquals(VIDEO, videos.getString(0));
    }

    @Test public void membershipUsesExactListOnBothReadsAndNeverFollowsProviderCommand() throws Exception {
        String corroboration = ",\"removeFromPlaylistServiceEndpoint\":{\"commandMetadata\":{\"webCommandMetadata\":{"
                + "\"apiUrl\":\"https://fixture.invalid/cannot-send\"}},\"playlistEditEndpoint\":{\"playlistId\":\"" + LIST
                + "\",\"actions\":[{\"action\":\"ACTION_REMOVE_VIDEO_BY_VIDEO_ID\",\"removedVideoId\":\"" + VIDEO + "\"}]}}";
        String before = picker(row(LIST, "ALL", "PRIVATE", corroboration), row(OTHER, "NONE", "PRIVATE", ""));
        var f = new Fixture(before, new Http(503, "private-fixture"), picker(row(LIST, "NONE", "PRIVATE", "")),
                before, ACK, picker(row(OTHER, "NONE", "PRIVATE", "")));
        var confirmed = f.client.changeMembership(SESSION, BRAND, VIDEO, LIST, false, () -> false);
        assertTrue(confirmed.confirmed());
        assertEquals(Boolean.FALSE, confirmed.rows().get(0).member());
        var missingTarget = f.client.changeMembership(SESSION, OWNER, VIDEO, LIST, false, () -> false);
        assertFalse(missingTarget.confirmed());
        assertEquals(OTHER, missingTarget.rows().get(0).id());
        assertEquals(List.of(PICKER, EDIT, PICKER, PICKER, EDIT, PICKER), f.paths());
        var edit = request(f, 1, BRAND, false);
        assertEquals(LIST, edit.getString("playlistId"));
        assertEquals(1, edit.getJSONArray("actions").length());
        var action = edit.getJSONArray("actions").getJSONObject(0);
        assertEquals(2, action.length());
        assertEquals("ACTION_REMOVE_VIDEO_BY_VIDEO_ID", action.getString("action"));
        assertEquals(VIDEO, action.getString("removedVideoId"));
    }

    @Test public void editReadbackDistinguishesUnchangedMembershipFromAReadFailure() throws Exception {
        String before = picker(row("WL", "NONE", null, ""));
        var f = new Fixture(before, ACK, before, before, before, ACK, new Http(503, "fixture"));
        var unchanged = f.client.changeMembership(SESSION, OWNER, VIDEO, "WL", true, () -> false);
        assertFalse(unchanged.confirmed());
        assertEquals(Boolean.FALSE, unchanged.rows().get(0).member());
        var unavailable = f.client.changeMembership(SESSION, OWNER, VIDEO, "WL", true, () -> false);
        assertFalse(unavailable.confirmed());
        assertNull(unavailable.rows());
        assertEquals(List.of(PICKER, EDIT, PICKER, PICKER, PICKER, EDIT, PICKER), f.paths());
    }

    @Test public void aLaggingMembershipReadIsRecheckedWithoutReplayingTheEdit() throws Exception {
        String before = picker(row("WL", "NONE", null, ""));
        var f = new Fixture(before, ACK, before, picker(row("WL", "ALL", null, "")));
        var result = f.client.changeMembership(SESSION, OWNER, VIDEO, "WL", true, () -> false);
        assertTrue(result.confirmed());
        assertEquals(Boolean.TRUE, result.rows().get(0).member());
        assertEquals(List.of(PICKER, EDIT, PICKER, PICKER), f.paths());
    }

    @Test public void membershipDoesNotWriteForMissingDuplicateUnknownOrMatchingRows() throws Exception {
        var f = new Fixture(picker(), picker(row(LIST, "ALL", "PRIVATE", ""), row(LIST, "NONE", "PRIVATE", "")),
                picker(row(LIST, "SOME", "PRIVATE", "")), picker(row(LIST, "ALL", "PRIVATE", "")),
                picker(row("WL", "NONE", null, "")), ACK, picker(row("WL", "ALL", null, "")));
        for (int attempt = 0; attempt < 3; attempt++)
            assertFalse(f.client.changeMembership(SESSION, OWNER, VIDEO, LIST, true, () -> false).confirmed());
        assertTrue(f.client.changeMembership(SESSION, OWNER, VIDEO, LIST, true, () -> false).confirmed());
        assertTrue(f.client.changeMembership(SESSION, OWNER, VIDEO, "WL", true, () -> false).confirmed());
        assertEquals(List.of(PICKER, PICKER, PICKER, PICKER, PICKER, EDIT, PICKER), f.paths());
        var edit = request(f, 5, OWNER, false);
        assertEquals("WL", edit.getString("playlistId"));
        var action = edit.getJSONArray("actions").getJSONObject(0);
        assertEquals("ACTION_ADD_VIDEO", action.getString("action"));
        assertEquals(VIDEO, action.getString("addedVideoId"));
        assertEquals(2, action.length());
    }

    @Test public void createUsesWebAndConfirmsOnlyReturnedNewIdMemberAndVisibility() throws Exception {
        var f = new Fixture(picker(row(OTHER, "ALL", "UNLISTED", "")), created(LIST),
                picker(row(OTHER, "ALL", "UNLISTED", ""), row(LIST, "ALL", "UNLISTED", "")));
        var privacy = VideoAccountClient.Visibility.UNLISTED;
        String title = "Playlist \" café \\";
        var result = f.client.createPlaylist(SESSION, BRAND, VIDEO, title, privacy, () -> false);
        assertTrue(result.confirmed());
        assertEquals(LIST, result.rows().get(1).id());
        assertEquals(Boolean.TRUE, result.rows().get(1).member());
        assertEquals(privacy, result.rows().get(1).visibility());
        assertEquals(List.of(PICKER, CREATE, PICKER), f.paths());
        request(f, 0, BRAND, false);
        request(f, 2, BRAND, false);
        var body = request(f, 1, BRAND, true);
        assertEquals(title, body.getString("title"));
        assertEquals("UNLISTED", body.getString("privacyStatus"));
        assertEquals(1, body.getJSONArray("videoIds").length());
        assertEquals(VIDEO, body.getJSONArray("videoIds").getString(0));
        assertFalse(body.has("actions"));
    }

    @Test public void lostCreateAcknowledgementReturnsFreshPickerRowsWithoutReplay() throws Exception {
        var f = new Fixture(picker(row("WL", "NONE", "PRIVATE", "")), new IOException("private-fixture"),
                picker(row("WL", "ALL", "PRIVATE", ""), row(LIST, "ALL", "PRIVATE", "")));
        var privacy = VideoAccountClient.Visibility.PRIVATE;
        var result = f.client.createPlaylist(SESSION, BRAND, VIDEO, "Playlist", privacy, () -> false);
        assertEquals(List.of(PICKER, CREATE, PICKER), f.paths());
        assertFalse(result.confirmed());
        assertEquals(List.of(new VideoAccountClient.Playlist("WL", "Watch later", privacy, true),
                new VideoAccountClient.Playlist(LIST, "Playlist", privacy, true)), result.rows());
    }

    @Test public void uncertainCreateStillRefreshesOnceButNeverClaimsSameTitleOrExistingId() throws Exception {
        Object[] replies = {ACK, "{\"nested\":" + created(LIST) + "}",
                "{\"playlistId\":\"" + LIST + "\",\"playlist" + "\\u0049d\":\"" + OTHER + "\"}",
                created(LIST), created(LIST), created(LIST), created(LIST),
                "{\"playlistId\":\"" + LIST + "\",\"status\":\"STATUS_FAILED\"}"};
        var privacy = VideoAccountClient.Visibility.PRIVATE;
        for (int j = 0; j < replies.length; j++) {
            var before = j == 3 ? picker(row(LIST, "ALL", "PRIVATE", "")) : picker();
            var after = j == 4 ? picker(row(OTHER, "ALL", "PRIVATE", "")) : j == 5 ? picker(row(LIST, "NONE", "PRIVATE", ""))
                    : j == 6 ? picker(row(LIST, "ALL", "PUBLIC", "")) : picker(row(LIST, "ALL", "PRIVATE", ""));
            var f = new Fixture(before, replies[j], after);
            var result = f.client.createPlaylist(SESSION, OWNER, VIDEO, "Playlist", privacy, () -> false);
            assertFalse("case " + j, result.confirmed());
            assertEquals(List.of(new VideoAccountClient.Playlist(j == 4 ? OTHER : LIST, "Playlist",
                    j == 6 ? VideoAccountClient.Visibility.PUBLIC : privacy, j != 5)), result.rows());
            assertEquals(List.of(PICKER, CREATE, PICKER), f.paths());
        }
    }

    @Test public void createDistinguishesEmptyReadbackFromFailedReadback() throws Exception {
        var f = new Fixture(picker(row("WL", "NONE", "PRIVATE", "")), created(LIST), picker(),
                picker(row("WL", "NONE", "PRIVATE", "")), created(LIST), new IOException("private-fixture"));
        var privacy = VideoAccountClient.Visibility.PRIVATE;
        var empty = f.client.createPlaylist(SESSION, OWNER, VIDEO, "Playlist", privacy, () -> false);
        assertFalse(empty.confirmed());
        assertEquals(List.of(), empty.rows());
        var unavailable = f.client.createPlaylist(SESSION, OWNER, VIDEO, "Playlist", privacy, () -> false);
        assertFalse(unavailable.confirmed());
        assertNull(unavailable.rows());
        assertEquals(List.of(PICKER, CREATE, PICKER, PICKER, CREATE, PICKER), f.paths());
    }

    @Test public void preflightFailuresAreSanitizedAndWriteFree() {
        var f = new Fixture(new Http(403, "private-fixture"), "{\"error\":{\"status\":\"UNAUTHENTICATED\",\"message\":\"private-fixture\"}}",
                "{\"contents\":[{\"addToPlaylistRenderer\":{\"playlists\":[]}}, {\"addToPlaylistRenderer\":{\"playlists\":[]}}]}",
                "{\"contents\":[{},]}", new IOException("private-fixture"));
        var denied = assertThrows(YouTubeAuth.Failure.class, () -> f.client.changeLike(SESSION, OWNER, VIDEO, true, () -> false));
        assertEquals(YouTubeAuth.Problem.AUTH_REQUIRED, denied.problem);
        assertEquals(denied.getMessage(), assertThrows(YouTubeAuth.Failure.class,
                () -> f.client.readLike(SESSION, OWNER, VIDEO, () -> false)).getMessage());
        assertEquals(YouTubeAuth.Problem.INVALID_RESPONSE, assertThrows(YouTubeAuth.Failure.class,
                () -> f.client.createPlaylist(SESSION, OWNER, VIDEO, "Fixture", VideoAccountClient.Visibility.PUBLIC, () -> false)).problem);
        assertEquals(YouTubeAuth.Problem.INVALID_RESPONSE, assertThrows(YouTubeAuth.Failure.class,
                () -> f.client.readPlaylists(SESSION, OWNER, VIDEO, () -> false)).problem);
        var network = assertThrows(YouTubeAuth.Failure.class, () -> f.client.readLike(SESSION, OWNER, VIDEO, () -> false));
        assertEquals(YouTubeAuth.Problem.NETWORK, network.problem);
        for (var failure : List.of(denied, network)) {
            assertNull(failure.getCause());
            assertFalse(failure.toString().contains("private-fixture"));
        }
        assertEquals(List.of("next", "next", PICKER, PICKER, "next"), f.paths());
    }

    @Test public void invalidInputsAndRetiredOperationDoNotDispatch() {
        var f = new Fixture();
        assertThrows(YouTubeAuth.Failure.class, () -> f.client.readLike(SESSION, BRAND, VIDEO + "\n", () -> false));
        assertThrows(YouTubeAuth.Failure.class, () -> f.client.readLike(SESSION, new YouTubeAuth.Identity("Brand", null, ""), VIDEO, () -> false));
        assertThrows(YouTubeAuth.Failure.class, () -> f.client.changeMembership(SESSION, OWNER, VIDEO, "VL" + LIST, true, () -> false));
        assertThrows(YouTubeAuth.Failure.class, () -> f.client.createPlaylist(SESSION, OWNER, VIDEO, "A\nB", VideoAccountClient.Visibility.PUBLIC, () -> false));
        assertThrows(YouTubeAuth.Failure.class, () -> f.client.readPlaylists(new YouTubeAuth.Session("fixture\naccess", "fixture", Long.MAX_VALUE), OWNER, VIDEO, () -> false));
        assertThrows(InterruptedException.class, () -> f.client.readPlaylists(SESSION, OWNER, VIDEO, () -> true));
        assertTrue(f.requests.isEmpty());
    }

    @Test public void retiresHeldPreflightWithoutThreadInterruptAndSendsNoWrite() throws Exception {
        cancellationDuringChange(false);
    }

    @Test public void retiresHeldReadbackWithoutReturningConfirmedValue() throws Exception {
        cancellationDuringChange(true);
    }

    private static void cancellationDuringChange(boolean duringReadback) throws Exception {
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var cancelled = new AtomicBoolean();
        var hold = new Held(entered, release, like(duringReadback));
        var f = duringReadback ? new Fixture(like(false), ACK, hold) : new Fixture(hold);
        var work = new FutureTask<>(() -> {
            assertThrows(InterruptedException.class, () -> f.client.changeLike(SESSION, BRAND, VIDEO, true, cancelled::get));
            return true;
        });
        new Thread(work, "fixture-account-action").start();
        try {
            assertTrue(entered.await(3, TimeUnit.SECONDS));
            cancelled.set(true);
            assertTrue(work.get(3, TimeUnit.SECONDS));
            assertEquals(duringReadback ? List.of("next", "like/like", "next") : List.of("next"), f.paths());
        } finally { release.countDown(); }
    }

    private static JSONObject request(Fixture f, int index, YouTubeAuth.Identity identity, boolean web) throws Exception {
        var request = f.requests.get(index);
        assertEquals("https://www.youtube.com/youtubei/v1/" + f.paths().get(index), request.url().toString());
        assertEquals("POST", request.method());
        assertEquals("Bearer fixture-access", request.header("Authorization"));
        assertNull(request.header("Cookie"));
        assertEquals(identity.pageId(), request.header("X-Goog-PageId"));
        assertEquals(web ? "https://www.youtube.com/" : "https://www.youtube.com/tv", request.header("Referer"));
        assertEquals(web ? "1" : "7", request.header("X-Youtube-Client-Name"));
        var buffer = new Buffer();
        assertNotNull(request.body());
        request.body().writeTo(buffer);
        var data = new JSONObject(buffer.readUtf8());
        var client = data.getJSONObject("context").getJSONObject("client");
        assertEquals(web ? "WEB" : "TVHTML5", client.getString("clientName"));
        assertEquals(request.header("X-Youtube-Client-Version"), client.getString("clientVersion"));
        assertEquals(request.header("User-Agent"), client.getString("userAgent"));
        var user = data.getJSONObject("context").getJSONObject("user");
        if (identity.pageId() == null) assertFalse(user.has("onBehalfOfUser"));
        else assertEquals(identity.pageId(), user.getString("onBehalfOfUser"));
        assertFalse(user.getBoolean("enableSafetyMode"));
        assertFalse(user.getBoolean("lockedSafetyMode"));
        assertTrue(data.getBoolean("racyCheckOk"));
        assertTrue(data.getBoolean("contentCheckOk"));
        assertFalse(data.toString().contains("fixture-refresh"));
        return data;
    }

    private static String like(boolean liked) {
        return next(VIDEO, VIDEO, "\"likeStatus\":\"" + (liked ? "LIKE" : "INDIFFERENT") + "\"", "{}");
    }

    private static String next(String primary, String replay, String fields, String controls) {
        String metadata = primary == null ? fields : "\"videoId\":\"" + primary + "\"" + (fields.isEmpty() ? "" : "," + fields);
        return "{\"contents\":{\"singleColumnWatchNextResults\":{\"results\":{\"results\":{\"contents\":[{"
                + "\"itemSectionRenderer\":{\"contents\":[{\"videoMetadataRenderer\":{" + metadata + "}}]}}]}},"
                + "\"autoplay\":{\"autoplay\":{\"replayVideoRenderer\":{\"pivotVideoRenderer\":{" + (replay == null ? "" : "\"videoId\":\"" + replay + "\"") + "}}}},"
                + "\"pivot\":{\"videoMetadataRenderer\":{\"videoId\":\"" + VIDEO + "\",\"likeStatus\":\"LIKE\"}}}},"
                + "\"transportControls\":{\"transportControlsRenderer\":" + controls + "}}";
    }

    private static String picker(String... rows) {
        return "{\"contents\":[{\"addToPlaylistRenderer\":{\"playlists\":[" + String.join(",", rows) + "]}}],"
                + "\"decoy\":{\"playlistAddToOptionRenderer\":{\"playlistId\":\"WL\",\"containsSelectedVideos\":\"ALL\"}}}";
    }

    private static String row(String id, String member, String privacy, String extra) {
        return "{\"playlistAddToOptionRenderer\":{\"playlistId\":\"" + id + "\",\"title\":{\"simpleText\":\""
                + ("WL".equals(id) ? "Watch later" : "Playlist") + "\"},\"containsSelectedVideos\":\"" + member + "\""
                + (privacy == null ? "" : ",\"privacy\":\"" + privacy + "\"") + extra + "}}";
    }

    private static String created(String id) { return "{\"playlistId\":\"" + id + "\"}"; }

    private record Http(int code, String body) { }
    private record Held(CountDownLatch entered, CountDownLatch release, String body) { }

    private static final class Fixture {
        final List<Request> requests = new ArrayList<>();
        final VideoAccountClient client;

        Fixture(Object... responses) {
            client = new VideoAccountClient(new OkHttpClient.Builder().addInterceptor(chain -> {
                int index = requests.size();
                var req = chain.request();
                requests.add(req);
                if (index >= responses.length) throw new AssertionError("Unexpected account request");
                Object reply = responses[index];
                if (reply instanceof IOException lost) throw lost;
                if (reply instanceof Held held) {
                    held.entered().countDown();
                    try {
                        if (!held.release().await(5, TimeUnit.SECONDS)) throw new IOException("Fixture timed out");
                    } catch (InterruptedException ignored) { throw new IOException(); }
                    reply = held.body();
                }
                Http response = reply instanceof Http http ? http : new Http(200, (String) reply);
                return new Response.Builder().request(req).protocol(Protocol.HTTP_1_1).message("Fixture")
                        .code(response.code()).body(ResponseBody.create(response.body(), null)).build();
            }).build());
        }

        List<String> paths() {
            var found = new ArrayList<String>();
            for (Request request : requests) found.add(request.url().encodedPath().substring("/youtubei/v1/".length()));
            return found;
        }
    }
}
