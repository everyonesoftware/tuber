package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.FutureTask;
import java.util.concurrent.LinkedBlockingQueue;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiConsumer;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import org.json.JSONObject;
import org.junit.Test;

public final class TvChannelActionsTest {
    private static final String VIDEO = "fixture0101", CHANNEL = "UC0123456789abcdefghijkl";
    private static final String BRAND = "fixture-brand-route";
    private static final String CARD = "Synthetic upload", MORE = "Channel options for Synthetic upload";
    private static final String FILTER_ROUTE = "fixture-filter-route", FILTER = "Filter subscriptions: Fixture filter";

    @Test public void remoteChannelEditRequiresConfirmationAndReadbackWithoutReplacingCard() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        var fixture = new TvAccountsTest.Fixture();
        var seed = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", fixture);
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                .get(10, TimeUnit.SECONDS).active();
        var paths = new CopyOnWriteArrayList<String>();
        var browses = new CopyOnWriteArrayList<String>();
        var playback = new CopyOnWriteArrayList<String>();
        TvPlaybackActivity.resolverForTest = (video, attempt) -> {
            playback.add(video);
            throw new IOException("Synthetic unavailable playback");
        };
        TvAccounts.transportForTest = (uri, headers, body, limit) -> {
            if (!"/youtubei/v1/browse".equals(uri.getPath())) return authReply(uri.getPath());
            try {
                var request = new JSONObject(body);
                String route = request.has("continuation") ? request.getString("continuation") : request.getString("browseId");
                if ("default".equals(route)) return new TvYouTubeAuth.Reply(200, "{\"contents\":{\"sectionListRenderer\":{\"contents\":[]}}}");
                assertEquals(BRAND, headers.get("X-Goog-PageId"));
                browses.add(route);
                if (FILTER_ROUTE.equals(route)) return new TvYouTubeAuth.Reply(200, """
                        {"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[
                          {"videoRenderer":{"videoId":"fixture0101","title":"Synthetic upload"}}
                        ]}}]}
                        """);
                assertEquals("FEsubscriptions", route);
                return new TvYouTubeAuth.Reply(200, """
                        {"contents":{"tvBrowseRenderer":{"content":{"tvSecondaryNavRenderer":{"sections":[
                          {"tvSecondaryNavSectionRenderer":{"tabs":[
                            {"tabRenderer":{"title":"All","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions"}},
                              "content":{"tvSurfaceContentRenderer":{"content":{"gridRenderer":{"items":[
                                {"videoRenderer":{"videoId":"fixture0101","title":"Synthetic upload"}}
                              ]}}}}}},
                            {"tabRenderer":{"title":"Fixture filter","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions"}},
                              "content":{"tvSurfaceContentRenderer":{"continuation":{"reloadContinuationData":{"continuation":"fixture-filter-route"}}}}}}
                          ]}}
                        ]}}}}}
                        """);
            } catch (org.json.JSONException error) { throw new AssertionError("Invalid browse fixture request", error); }
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> response(chain.request(), "", 404)).build();
        okhttp3.Interceptor provider = chain -> {
            var request = chain.request();
            assertEquals(BRAND, request.header("X-Goog-PageId"));
            assertNull(request.header("Cookie"));
            var buffer = new Buffer();
            request.body().writeTo(buffer);
            try {
                var payload = new JSONObject(buffer.readUtf8());
                assertEquals(BRAND, payload.getJSONObject("context").getJSONObject("user").getString("onBehalfOfUser"));
                String path = request.url().encodedPath();
                paths.add(path.substring("/youtubei/v1/".length()));
                return switch (path) {
                    case "/youtubei/v1/next" -> {
                        assertEquals(VIDEO, payload.getString("videoId"));
                        // First unsubscribe readback is stale; a subsequent explicit read discovers it did apply.
                        yield response(request, next(paths.size() < 6 || paths.size() >= 8), 200);
                    }
                    case "/youtubei/v1/subscription/unsubscribe", "/youtubei/v1/subscription/subscribe" -> {
                        assertEquals(CHANNEL, payload.getJSONArray("channelIds").getString(0));
                        assertEquals(1, payload.getJSONArray("channelIds").length());
                        if (path.endsWith("/unsubscribe")) throw new IOException("Synthetic lost write reply");
                        yield response(request, "{}", 200);
                    }
                    default -> throw new AssertionError("Unexpected channel operation");
                };
            } catch (org.json.JSONException error) { throw new AssertionError("Invalid channel fixture request", error); }
        };
        // Exercise the production request admission interceptor, with a synthetic terminal instead of a socket.
        var gate = VideoAccountClient.transport().networkInterceptors().get(0);
        TvAccounts.channelHttpForTest = new OkHttpClient.Builder()
                .addInterceptor(chain -> gate.intercept(new FixtureChain(chain, chain.request(), provider))).build();
        try {
            try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
                await("No recommendations to show yet.", false);
                scenario.onActivity(activity -> assertTrue(find(activity.getWindow().getDecorView(), "Subscriptions", false).requestFocus()));
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await("Refresh Subscriptions", true);
                await(CARD, false);
                key(KeyEvent.KEYCODE_DPAD_RIGHT);
                await("Filter subscriptions: All Subscriptions", true);
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await("Subscription channels", false);
                key(KeyEvent.KEYCODE_DPAD_DOWN);
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await(FILTER, true);
                await(CARD, false);
                key(KeyEvent.KEYCODE_DPAD_DOWN);
                View row = await(CARD, true);
                assertTrue(paths.isEmpty());
                key(KeyEvent.KEYCODE_DPAD_RIGHT);
                View options = await(MORE, true);
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await("Unsubscribe from Verified Studio", true);
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await("Cancel", true);
                assertEquals(List.of("next"), paths);
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                assertSame(options, await(MORE, true));
                assertEquals(List.of("next"), paths);

                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await("Unsubscribe from Verified Studio", true);
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await("Cancel", true);
                key(KeyEvent.KEYCODE_DPAD_RIGHT);
                await("Unsubscribe", true);
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await("Check again", true);
                await("Subscription change not confirmed.", false);
                assertEquals(List.of("next", "next", "next", "subscription/unsubscribe", "next"), paths);
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await("Subscribe to Verified Studio", true);
                assertEquals("next", paths.get(5));
                key(KeyEvent.KEYCODE_DPAD_CENTER);
                await("Unsubscribe from Verified Studio", true);
                await("Subscribed to Verified Studio.", false);
                assertEquals(List.of("next", "next", "next", "subscription/unsubscribe", "next", "next", "next",
                        "subscription/subscribe", "next"), paths);
                key(KeyEvent.KEYCODE_BACK);
                assertSame(options, await(MORE, true));
                key(KeyEvent.KEYCODE_DPAD_LEFT);
                assertSame(row, await(CARD, true));
                await(FILTER, false);
                assertEquals(List.of("FEsubscriptions", FILTER_ROUTE, "FEsubscriptions", "FEsubscriptions"), browses);
                assertTrue(playback.isEmpty());
            }
        } finally {
            TvAccounts.channelHttpForTest = null;
            TvAccounts.transportForTest = null;
            TvPlaybackActivity.resolverForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get(10, TimeUnit.SECONDS);
        }
    }

    @Test public void secondEditRefreshesCatalogReplacedWhileItsDialogWasOpen() throws Exception {
        overlappingCatalogs(false);
    }

    @Test public void lateOlderCatalogDoesNotRollBackTheNewerEdit() throws Exception {
        overlappingCatalogs(true);
    }

    private static void overlappingCatalogs(boolean newerFirst) throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var seed = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                .get(10, TimeUnit.SECONDS).active();
        String secondVideo = "fixture0102", secondChannel = "UC1123456789abcdefghijkl";
        String secondCard = "Second synthetic upload", secondMore = "Channel options for " + secondCard;
        String firstFilter = "Filter subscriptions: After first edit", latestFilter = "Filter subscriptions: After both edits";
        var reads = new AtomicInteger();
        var firstRead = new CountDownLatch(1);
        var secondRead = new CountDownLatch(1);
        var releaseFirst = new CountDownLatch(1);
        var releaseSecond = new CountDownLatch(1);
        var operations = new CopyOnWriteArrayList<String>();
        var writes = new CopyOnWriteArrayList<String>();
        TvAccounts.transportForTest = (uri, headers, body, limit) -> {
            if (!"/youtubei/v1/browse".equals(uri.getPath())) return authReply(uri.getPath());
            try {
                var request = new JSONObject(body);
                String route = request.optString("continuation", request.optString("browseId"));
                if ("default".equals(route)) return new TvYouTubeAuth.Reply(200, "{\"contents\":{\"sectionListRenderer\":{\"contents\":[]}}}");
                assertEquals(BRAND, headers.get("X-Goog-PageId"));
                if (FILTER_ROUTE.equals(route)) return new TvYouTubeAuth.Reply(200, """
                        {"onResponseReceivedActions":[{"appendContinuationItemsAction":{"continuationItems":[
                          {"videoRenderer":{"videoId":"fixture0101","title":"Synthetic upload"}},
                          {"videoRenderer":{"videoId":"fixture0102","title":"Second synthetic upload"}}
                        ]}}]}
                        """);
                assertEquals("FEsubscriptions", route);
                int read = reads.incrementAndGet();
                String name = switch (read) {
                    case 1 -> "Fixture filter";
                    case 2 -> {
                        assertEquals(List.of(CHANNEL), writes);
                        hold(firstRead, releaseFirst);
                        yield "After first edit";
                    }
                    case 3 -> {
                        assertEquals(List.of(CHANNEL, secondChannel), writes);
                        hold(secondRead, releaseSecond);
                        yield "After both edits";
                    }
                    default -> throw new AssertionError("Unexpected catalog request");
                };
                return new TvYouTubeAuth.Reply(200, """
                        {"contents":{"tvBrowseRenderer":{"content":{"tvSecondaryNavRenderer":{"sections":[
                          {"tvSecondaryNavSectionRenderer":{"tabs":[
                            {"tabRenderer":{"title":"All","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions"}},
                              "content":{"tvSurfaceContentRenderer":{"content":{"gridRenderer":{"items":[
                                {"videoRenderer":{"videoId":"fixture0101","title":"Synthetic upload"}}
                              ]}}}}}},
                            {"tabRenderer":{"title":"%s","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions"}},
                              "content":{"tvSurfaceContentRenderer":{"continuation":{"reloadContinuationData":{"continuation":"fixture-filter-route"}}}}}}
                          ]}}
                        ]}}}}}
                        """.formatted(name));
            } catch (org.json.JSONException error) { throw new AssertionError("Invalid catalog fixture request", error); }
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> response(chain.request(), "", 404)).build();
        var gate = VideoAccountClient.transport().networkInterceptors().get(0);
        TvAccounts.channelHttpForTest = new OkHttpClient.Builder()
                .addInterceptor(chain -> gate.intercept(new FixtureChain(chain, chain.request(), terminal -> {
                    var request = terminal.request();
                    assertEquals(BRAND, request.header("X-Goog-PageId"));
                    var buffer = new Buffer();
                    request.body().writeTo(buffer);
                    try {
                        var payload = new JSONObject(buffer.readUtf8());
                        String path = request.url().encodedPath();
                        if (path.endsWith("/next")) {
                            String video = payload.getString("videoId");
                            assertTrue(VIDEO.equals(video) || secondVideo.equals(video));
                            operations.add("next:" + video);
                            if (VIDEO.equals(video)) return response(request, next(writes.contains(CHANNEL)), 200);
                            return response(request, next(writes.contains(secondChannel)).replace(VIDEO, secondVideo)
                                    .replace(CHANNEL, secondChannel).replace("Verified Studio", "Second Studio"), 200);
                        }
                        assertEquals("/youtubei/v1/subscription/subscribe", path);
                        var targets = payload.getJSONArray("channelIds");
                        assertEquals(1, targets.length());
                        String channel = targets.getString(0);
                        assertFalse(writes.contains(channel));
                        writes.add(channel);
                        operations.add("subscribe:" + channel);
                        return response(request, "{}", 200);
                    } catch (org.json.JSONException error) { throw new AssertionError("Invalid edit fixture request", error); }
                }))).build();
        try {
            try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
                await("No recommendations to show yet.", false);
                focus(scenario, "Subscriptions");
                remote(KeyEvent.KEYCODE_DPAD_CENTER);
                focus(scenario, "Filter subscriptions: All Subscriptions");
                remote(KeyEvent.KEYCODE_DPAD_CENTER);
                await("Subscription channels", false);
                remote(KeyEvent.KEYCODE_DPAD_DOWN);
                remote(KeyEvent.KEYCODE_DPAD_CENTER);
                View filter = await(FILTER, true);
                focus(scenario, MORE);
                remote(KeyEvent.KEYCODE_DPAD_CENTER);
                await("Subscribe to Verified Studio", true);
                remote(KeyEvent.KEYCODE_DPAD_CENTER);
                assertTrue("First edit did not reach catalog read", firstRead.await(5, TimeUnit.SECONDS));
                remote(KeyEvent.KEYCODE_BACK);
                await(MORE, true);
                View secondOptions = focus(scenario, secondMore);
                remote(KeyEvent.KEYCODE_DPAD_CENTER);
                await("Subscribe to Second Studio", true);
                remote(KeyEvent.KEYCODE_DPAD_CENTER);
                assertTrue("Second edit did not reach catalog read", secondRead.await(5, TimeUnit.SECONDS));
                if (!newerFirst) {
                    releaseFirst.countDown();
                    assertSame(filter, await(firstFilter, false));
                    await("Checking change…", true);
                }
                releaseSecond.countDown();
                await("Subscribed to Second Studio.", false);
                assertSame(filter, await(latestFilter, false));
                assertEquals(List.of("next:" + VIDEO, "next:" + VIDEO, "subscribe:" + CHANNEL, "next:" + VIDEO,
                        "next:" + secondVideo, "next:" + secondVideo, "subscribe:" + secondChannel, "next:" + secondVideo), operations);
                remote(KeyEvent.KEYCODE_BACK);
                assertSame(secondOptions, await(secondMore, true));
                if (newerFirst) {
                    // Reopen the first channel while its catalog is still held. A definite action
                    // only becomes available once that edit and its catalog have been reconciled.
                    View firstOptions = focus(scenario, MORE);
                    remote(KeyEvent.KEYCODE_DPAD_CENTER);
                    await("Check again", true);
                    releaseFirst.countDown();
                    String finished = "Unsubscribe from Verified Studio";
                    long end = SystemClock.uptimeMillis() + 8_000;
                    while (!finished.contentEquals(((TextView) await(true, finished, "Check again")).getText())) {
                        assertTrue("First edit did not finish", SystemClock.uptimeMillis() < end);
                        remote(KeyEvent.KEYCODE_DPAD_CENTER);
                    }
                    remote(KeyEvent.KEYCODE_BACK);
                    assertSame(firstOptions, await(MORE, true));
                    assertSame(filter, await(latestFilter, false));
                }
                assertSame(filter, focus(scenario, latestFilter));
                remote(KeyEvent.KEYCODE_DPAD_CENTER);
                await("After both edits", false);
                assertEquals(List.of(CHANNEL, secondChannel), writes);
                assertEquals(3, reads.get());
            }
        } finally {
            releaseFirst.countDown();
            releaseSecond.countDown();
            TvAccounts.channelHttpForTest = null;
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get(10, TimeUnit.SECONDS);
        }
    }

    @Test public void dismissedAdmittedWriteBlocksSameChannelUntilMatchingReadback() throws Exception {
        reconcileAcrossReopen(true, false);
    }

    @Test public void reopenedDialogIsReadOnlyWhileHeldButNewSelectionDoesNotInheritPendingWrite() throws Exception {
        reconcileAcrossReopen(true, true);
    }

    @Test public void knownNonAdmissionDoesNotLeaveChannelLocked() throws Exception {
        reconcileAcrossReopen(false, false);
    }

    private static void reconcileAcrossReopen(boolean admitWrite, boolean reopenWhileHeld) throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        String suffix = ".channel-reopen-" + java.util.UUID.randomUUID();
        var directory = new File(context.getNoBackupFilesDir(), suffix);
        var seed = new TvAccounts(directory, context.getPackageName() + suffix, new TvAccountsTest.Fixture());
        var reader = new TvAccounts(directory, context.getPackageName() + suffix, (uri, headers, body, limit) ->
                "/youtubei/v1/browse".equals(uri.getPath()) ? new TvYouTubeAuth.Reply(500, "{}") : authReply(uri.getPath()));
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                .get(10, TimeUnit.SECONDS);
        var held = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var worker = Executors.newFixedThreadPool(2);
        var completed = new LinkedBlockingQueue<Boolean>();
        var paths = new CopyOnWriteArrayList<String>();
        var gate = VideoAccountClient.transport().networkInterceptors().get(0);
        String alternateVideo = "fixture0102", otherVideo = "fixture0103", otherChannel = "UC1123456789abcdefghijkl";
        TvAccounts.channelHttpForTest = new OkHttpClient.Builder()
                .addInterceptor(chain -> gate.intercept(new FixtureChain(chain, chain.request(), terminal -> {
                    var request = terminal.request();
                    assertEquals(BRAND, request.header("X-Goog-PageId"));
                    String path = request.url().encodedPath();
                    paths.add(path.substring("/youtubei/v1/".length()));
                    int requestNumber = paths.size();
                    int operation = requestNumber - (reopenWhileHeld && requestNumber > 5 ? 1 : 0);
                    if (path.endsWith("/subscribe")) {
                        assertTrue(admitWrite);
                        throw new IOException("Synthetic lost write reply");
                    }
                    assertTrue(path.endsWith("/next"));
                    if (operation == 2 && !admitWrite) return response(request, "{}", 200);
                    if (operation == 4 && admitWrite) hold(held, release);
                    if (operation == 6 && admitWrite) return response(request, "{}", 500);
                    if (operation == 7 && admitWrite) return response(request,
                            next(false).replace(VIDEO, otherVideo).replace(CHANNEL, otherChannel), 200);
                    boolean otherCard = operation >= 5 && !(reopenWhileHeld && requestNumber == 5);
                    return response(request, next(admitWrite && !reopenWhileHeld && operation == 8)
                            .replace(VIDEO, otherCard ? alternateVideo : VIDEO), 200);
                }))).build();
        try {
            try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
                var controller = new TvChannelActions[1];
                Runnable newController = () -> scenario.onActivity(activity -> controller[0] =
                        new TvChannelActions(activity, reader, task -> worker.execute(() -> { task.run(); completed.add(true); })));
                newController.run();
                BiConsumer<TvAccounts.Selection, String> open = (selection, video) -> scenario.onActivity(activity ->
                        controller[0].open(selection, video, activity.getWindow().getDecorView(),
                                () -> false, () -> true, () -> 0, (owner, catalog) -> { }));
                try {
                    open.accept(selected.selection(), VIDEO);
                    await("Subscribe to Verified Studio", true);
                    assertNotNull(completed.poll(5, TimeUnit.SECONDS));
                    key(KeyEvent.KEYCODE_DPAD_CENTER);
                    if (!admitWrite) {
                        await("Check again", true);
                        assertNotNull(completed.poll(5, TimeUnit.SECONDS));
                        key(KeyEvent.KEYCODE_DPAD_CENTER);
                        await("Subscribe to Verified Studio", true);
                        assertEquals(List.of("next", "next", "next"), paths);
                        return;
                    }
                    assertTrue("Write readback did not reach its hold", held.await(5, TimeUnit.SECONDS));
                    await("Checking change…", true);
                    key(KeyEvent.KEYCODE_BACK);
                    if (reopenWhileHeld) {
                        newController.run();
                        open.accept(selected.selection(), VIDEO);
                        await("Check again", true);
                        await("Subscription change not confirmed.", false);
                        assertNotNull(completed.poll(5, TimeUnit.SECONDS));
                        assertEquals(1, release.getCount());
                        key(KeyEvent.KEYCODE_BACK);
                    }
                    release.countDown();
                    assertNotNull(completed.poll(5, TimeUnit.SECONDS));
                    open.accept(selected.selection(), alternateVideo); // Same verified channel, different card/video.
                    assertNotNull(completed.poll(5, TimeUnit.SECONDS));
                    await("Check again", true);
                    await("Subscription change not confirmed.", false);
                    key(KeyEvent.KEYCODE_DPAD_CENTER);
                    assertNotNull(completed.poll(5, TimeUnit.SECONDS));
                    await("Subscription change not confirmed.", false);
                    key(KeyEvent.KEYCODE_BACK);
                    open.accept(selected.selection(), otherVideo); // Same display name, a different exact channel.
                    await("Subscribe to Verified Studio", true);
                    key(KeyEvent.KEYCODE_BACK);
                    if (reopenWhileHeld) {
                        var returned = TvAccounts.WORKER.submit(() -> {
                            var profiles = seed.profiles(selected.active().id());
                            seed.choose(profiles, 1);
                            return seed.choose(profiles, 0);
                        }).get(10, TimeUnit.SECONDS).selection();
                        assertNotSame(selected.selection(), returned);
                        assertFalse(selected.selection().isCurrent());
                        open.accept(returned, alternateVideo);
                        await("Subscribe to Verified Studio", true); // Stale in the old generation only.
                    } else {
                        open.accept(selected.selection(), alternateVideo);
                        await("Unsubscribe from Verified Studio", true);
                        await("Subscribed to Verified Studio.", false);
                    }
                    var expected = new ArrayList<>(List.of("next", "next", "subscription/subscribe", "next", "next", "next", "next", "next"));
                    if (reopenWhileHeld) expected.add("next");
                    assertEquals(expected, paths);
                } finally {
                    release.countDown();
                    scenario.onActivity(activity -> controller[0].close());
                }
            }
        } finally {
            worker.shutdown();
            assertTrue(worker.awaitTermination(10, TimeUnit.SECONDS));
            TvAccounts.channelHttpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.active().id())).get(10, TimeUnit.SECONDS);
        }
    }

    @Test public void revokedSelectionCannotAdmitQueuedWriteEvenAfterSwitchingBack() throws Exception {
        retiredOperation(false);
    }

    @Test public void revokedSelectionCannotDeliverHeldReadbackEvenAfterSwitchingBack() throws Exception {
        retiredOperation(true);
    }

    private static void retiredOperation(boolean holdReadback) throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        String suffix = ".channel-fixture-" + java.util.UUID.randomUUID();
        var directory = new File(context.getNoBackupFilesDir(), suffix);
        var seed = new TvAccounts(directory, context.getPackageName() + suffix, new TvAccountsTest.Fixture());
        var reader = new TvAccounts(directory, context.getPackageName() + suffix,
                (uri, headers, body, limit) -> authReply(uri.getPath()));
        var directoryState = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                .get(10, TimeUnit.SECONDS);
        var profileChoice = TvAccounts.WORKER.submit(() -> seed.profiles(directoryState.active().id())).get(10, TimeUnit.SECONDS);
        var account = TvAccounts.WORKER.submit(() -> reader.prepareRead(directoryState.selection(), () -> false))
                .get(10, TimeUnit.SECONDS);
        assertNotNull(account);
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var gateFinished = new CountDownLatch(1);
        var dispatched = new CopyOnWriteArrayList<String>();
        var gate = VideoAccountClient.transport().networkInterceptors().get(0);
        TvAccounts.channelHttpForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
            String path = chain.request().url().encodedPath();
            boolean write = path.endsWith("/subscribe");
            boolean holdBeforeWrite = !holdReadback && write;
            if (holdBeforeWrite) hold(entered, release);
            try {
                return gate.intercept(new FixtureChain(chain, chain.request(), terminal -> {
                    assertEquals(BRAND, terminal.request().header("X-Goog-PageId"));
                    dispatched.add(path);
                    if (holdReadback && dispatched.size() == 3) hold(entered, release);
                    return response(terminal.request(), write ? "{}" : next(dispatched.size() == 3), 200);
                }));
            } finally {
                if (holdBeforeWrite || holdReadback && dispatched.size() == 3) gateFinished.countDown();
            }
        }).build();
        var write = new VideoAccountClient.SubscriptionWrite();
        var expected = new VideoAccountClient.ChannelSubscription(CHANNEL, "Verified Studio", false);
        var result = new FutureTask<>(() -> account.changeChannel(VIDEO, expected, true, write, () -> false));
        new Thread(result, "fixture-channel-operation").start();
        try {
            assertTrue("Synthetic operation did not reach its hold", entered.await(5, TimeUnit.SECONDS));
            var returned = TvAccounts.WORKER.submit(() -> {
                seed.choose(profileChoice, 1);
                return seed.choose(profileChoice, 0);
            }).get(10, TimeUnit.SECONDS);
            assertNotSame(directoryState.selection(), returned.selection());
            assertFalse(account.isCurrent());
            release.countDown();
            assertTrue(gateFinished.await(5, TimeUnit.SECONDS));
            assertNull("A retired profile cannot receive a channel result", result.get(5, TimeUnit.SECONDS));
            assertEquals(holdReadback, write.wasAdmitted());
            assertEquals(holdReadback ? List.of("/youtubei/v1/next", "/youtubei/v1/subscription/subscribe", "/youtubei/v1/next")
                    : List.of("/youtubei/v1/next"), dispatched);
        } finally {
            release.countDown();
            TvAccounts.channelHttpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(directoryState.active().id())).get(10, TimeUnit.SECONDS);
        }
    }

    private static void hold(CountDownLatch entered, CountDownLatch release) throws IOException {
        entered.countDown();
        try {
            if (!release.await(10, TimeUnit.SECONDS)) throw new IOException("Synthetic hold expired");
        } catch (InterruptedException interrupted) { throw new IOException("Synthetic hold interrupted"); }
    }

    private static TvYouTubeAuth.Reply authReply(String path) {
        return switch (path) {
            case "/tv" -> new TvYouTubeAuth.Reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> new TvYouTubeAuth.Reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> new TvYouTubeAuth.Reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
            default -> throw new AssertionError("Unexpected account endpoint");
        };
    }

    private record FixtureChain(okhttp3.Interceptor.Chain base, okhttp3.Request request,
                                okhttp3.Interceptor terminal) implements okhttp3.Interceptor.Chain {
        @Override public Response proceed(okhttp3.Request admitted) throws IOException {
            if (terminal == null) throw new AssertionError("Synthetic terminal cannot send live requests");
            return terminal.intercept(new FixtureChain(base, admitted, null));
        }
        @Override public okhttp3.Connection connection() { return null; }
        @Override public okhttp3.Call call() { return base.call(); }
        @Override public int connectTimeoutMillis() { return base.connectTimeoutMillis(); }
        @Override public int readTimeoutMillis() { return base.readTimeoutMillis(); }
        @Override public int writeTimeoutMillis() { return base.writeTimeoutMillis(); }
        @Override public okhttp3.Interceptor.Chain withConnectTimeout(int timeout, TimeUnit unit) {
            return new FixtureChain(base.withConnectTimeout(timeout, unit), request, terminal);
        }
        @Override public okhttp3.Interceptor.Chain withReadTimeout(int timeout, TimeUnit unit) {
            return new FixtureChain(base.withReadTimeout(timeout, unit), request, terminal);
        }
        @Override public okhttp3.Interceptor.Chain withWriteTimeout(int timeout, TimeUnit unit) {
            return new FixtureChain(base.withWriteTimeout(timeout, unit), request, terminal);
        }
    }

    private static String next(boolean member) {
        return """
                {"contents":{"singleColumnWatchNextResults":{"results":{"results":{"contents":[
                  {"itemSectionRenderer":{"contents":[{"videoMetadataRenderer":{"videoId":"%s","owner":{"videoOwnerRenderer":{
                    "title":{"simpleText":"Verified Studio"},"navigationEndpoint":{"browseEndpoint":{"browseId":"%s"}},"subscribed":%s
                  }}}}]}}
                ]}}}}}
                """.formatted(VIDEO, CHANNEL, member);
    }

    private static Response response(okhttp3.Request request, String body, int code) {
        return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(code).message("fixture")
                .body(ResponseBody.create(body, null)).build();
    }

    private static void key(int code) { InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(code); }

    private static void remote(int code) {
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        long down = SystemClock.uptimeMillis();
        for (int action : new int[]{KeyEvent.ACTION_DOWN, KeyEvent.ACTION_UP}) {
            assertTrue(automation.injectInputEvent(new KeyEvent(down, SystemClock.uptimeMillis(), action,
                    code, 0, 0, KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_DPAD), true));
        }
    }

    private static View focus(ActivityScenario<LivingRoomActivity> scenario, String label) {
        View view = await(label, false);
        scenario.onActivity(activity -> assertTrue(view.requestFocus()));
        return await(label, true);
    }

    private static View await(String label, boolean focused) {
        return await(focused, label);
    }

    private static View await(boolean focused, String... labels) {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var result = new View[1];
        long end = SystemClock.uptimeMillis() + 8_000;
        while (SystemClock.uptimeMillis() < end) {
            instrumentation.runOnMainSync(() -> {
                for (View root : WindowInspector.getGlobalWindowViews()) for (String label : labels) {
                    var found = find(root, label, focused);
                    if (found != null) { result[0] = found; break; }
                }
            });
            if (result[0] != null) return result[0];
            SystemClock.sleep(40);
        }
        throw new AssertionError("Missing " + (focused ? "focused " : "") + String.join(" or ", labels));
    }

    private static View find(View view, String label, boolean focused) {
        if (!view.isShown()) return null;
        if ((!focused || view.hasFocus() && view.hasWindowFocus()) && (label.contentEquals(view.getContentDescription() == null
                ? "" : view.getContentDescription()) || view instanceof TextView text && label.contentEquals(text.getText()))) return view;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            var found = find(group.getChildAt(i), label, focused);
            if (found != null) return found;
        }
        return null;
    }
}
