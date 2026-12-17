package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import okhttp3.Interceptor;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Request;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Test;

public final class TvPlaybackSubscribeShareTest {
    private static final String VIDEO = "Fixture0001", CHANNEL = "UC0123456789abcdefghijkl";
    private static final YouTubeAuth.Session SESSION = new YouTubeAuth.Session("fixture-access", "fixture-refresh", Long.MAX_VALUE);
    private static final YouTubeAuth.Identity BRAND = new YouTubeAuth.Identity("Fixture", null, "fixture-brand");
    private static final VideoAccountClient.ChannelSubscription ON = new VideoAccountClient.ChannelSubscription(CHANNEL, "Fixture Studio", true);

    @After public void resetTransport() { TvSubscriptionAccount.httpForTest = null; }

    @Test public void shareAcceptsOnlyTheExactCurrentVideoId() {
        assertEquals("https://www.youtube.com/watch?v=" + VIDEO, TvPlaybackShare.watchLink(VIDEO));
        for (String invalid : new String[]{null, "", " " + VIDEO, VIDEO + "&t=5", VIDEO + "#x", VIDEO + "\n", "https://youtu.be/" + VIDEO}) {
            assertNull(TvPlaybackShare.watchLink(invalid));
        }
    }

    @Test public void readAndExplicitUnsubscribeUseVerifiedIdentityAndReconcileLostWrite() throws Exception {
        var fixture = new Fixture(next(true), next(true), new IOException(), next(false));
        var found = TvSubscriptionAccount.request(false, SESSION, BRAND, VIDEO, null, false, () -> false, null);
        assertEquals(ON, found);
        assertEquals(List.of("next"), fixture.paths);
        var write = new VideoAccountClient.SubscriptionWrite();
        var changed = TvSubscriptionAccount.request(false, SESSION, BRAND, VIDEO, found, false, () -> false, write);
        assertNotNull(changed);
        assertEquals(CHANNEL, changed.id());
        assertFalse(changed.subscribed());
        assertTrue(write.wasAdmitted());
        assertEquals(List.of("next", "next", "subscription/unsubscribe", "next"), fixture.paths);
    }

    @Test public void acknowledgementWithoutNewMembershipDoesNotConfirmSubscribe() throws Exception {
        var fixture = new Fixture(next(false), "{}", next(false));
        var write = new VideoAccountClient.SubscriptionWrite();
        assertNull(TvSubscriptionAccount.request(false, SESSION, BRAND, VIDEO, ON, true, () -> false, write));
        assertTrue(write.wasAdmitted());
        assertEquals(List.of("next", "subscription/subscribe", "next"), fixture.paths);
    }

    @Test public void mismatchedOwnerAndAlreadyMatchingStateMakeNoWrite() throws Exception {
        var fixture = new Fixture(next(true).replace(CHANNEL, "UC0123456789ABCDEFGHIJKL"), next(true));
        var write = new VideoAccountClient.SubscriptionWrite();
        assertNull(TvSubscriptionAccount.request(false, SESSION, BRAND, VIDEO, ON, false, () -> false, write));
        assertEquals(ON, TvSubscriptionAccount.request(false, SESSION, BRAND, VIDEO, ON, true, () -> false, write));
        assertFalse(write.wasAdmitted());
        assertEquals(List.of("next", "next"), fixture.paths);
    }

    @Test public void retiringAtPreflightPreventsMutation() throws Exception {
        var retired = new AtomicBoolean();
        var fixture = new Fixture(new RetiringReply(() -> retired.set(true), next(true)));
        var write = new VideoAccountClient.SubscriptionWrite();
        assertThrows(InterruptedException.class, () -> TvSubscriptionAccount.request(
                false, SESSION, BRAND, VIDEO, ON, false, retired::get, write));
        assertFalse(write.wasAdmitted());
        assertEquals(List.of("next"), fixture.paths);
    }

    @Test public void nonLiveAccountCannotEscapeIntoLiveTransport() {
        assertThrows(YouTubeAuth.Failure.class, () -> TvSubscriptionAccount.request(
                false, SESSION, BRAND, VIDEO, null, false, () -> false, null));
    }

    private static String next(boolean subscribed) {
        return String.format(java.util.Locale.ROOT, """
                {"contents":{"singleColumnWatchNextResults":{"results":{"results":{"contents":[
                  {"itemSectionRenderer":{"contents":[{"videoMetadataRenderer":{
                    "videoId":"%s","owner":{"videoOwnerRenderer":{"title":{"simpleText":"Fixture Studio"},
                    "navigationEndpoint":{"browseEndpoint":{"browseId":"%s"}},"subscribed":%s}}
                  }}]}}
                ]}}}}}
                """, VIDEO, CHANNEL, subscribed);
    }

    private static final class Fixture {
        final List<String> paths = new ArrayList<>();

        Fixture(Object... responses) {
            var gate = VideoAccountClient.transport().networkInterceptors().get(0);
            TvSubscriptionAccount.httpForTest = new OkHttpClient.Builder().addInterceptor(chain ->
                    gate.intercept(new SyntheticChain(chain, chain.request(), request -> reply(request, responses)))).build();
        }

        private Response reply(Request request, Object[] responses) throws IOException {
                String path = request.url().encodedPath().substring("/youtubei/v1/".length());
                int index = paths.size();
                paths.add(path);
                assertEquals("https://www.youtube.com/youtubei/v1/" + path, request.url().toString());
                assertEquals("POST", request.method());
                assertEquals("Bearer fixture-access", request.header("Authorization"));
                assertEquals(BRAND.pageId(), request.header("X-Goog-PageId"));
                assertNull(request.header("Cookie"));
                if (index >= responses.length) throw new AssertionError("Unexpected account request");
                try {
                    var buffer = new Buffer();
                    request.body().writeTo(buffer);
                    var json = new JSONObject(buffer.readUtf8());
                    assertEquals(BRAND.pageId(), json.getJSONObject("context").getJSONObject("user").getString("onBehalfOfUser"));
                    if ("next".equals(path)) assertEquals(VIDEO, json.getString("videoId"));
                    else {
                        var channels = json.getJSONArray("channelIds");
                        assertEquals(1, channels.length());
                        assertEquals(CHANNEL, channels.getString(0));
                    }
                } catch (org.json.JSONException malformed) { throw new AssertionError("Invalid fixture request envelope"); }
                Object response = responses[index];
                if (response instanceof IOException lost) throw lost;
                if (response instanceof RetiringReply retiring) {
                    retiring.retire().run();
                    response = retiring.body();
                }
                return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).message("Fixture")
                        .code(200).body(ResponseBody.create((String) response, null)).build();
        }
    }

    private record RetiringReply(Runnable retire, String body) { }

    private interface Terminal { Response reply(Request request) throws IOException; }

    // Execute the production network admission gate without making a real network call.
    private record SyntheticChain(Interceptor.Chain base, Request request, Terminal terminal) implements Interceptor.Chain {
        @Override public Response proceed(Request admitted) throws IOException { return terminal.reply(admitted); }
        @Override public okhttp3.Connection connection() { return null; }
        @Override public okhttp3.Call call() { return base.call(); }
        @Override public int connectTimeoutMillis() { return base.connectTimeoutMillis(); }
        @Override public int readTimeoutMillis() { return base.readTimeoutMillis(); }
        @Override public int writeTimeoutMillis() { return base.writeTimeoutMillis(); }
        @Override public Interceptor.Chain withConnectTimeout(int timeout, TimeUnit unit) { throw new AssertionError(); }
        @Override public Interceptor.Chain withReadTimeout(int timeout, TimeUnit unit) { throw new AssertionError(); }
        @Override public Interceptor.Chain withWriteTimeout(int timeout, TimeUnit unit) { throw new AssertionError(); }
    }
}
