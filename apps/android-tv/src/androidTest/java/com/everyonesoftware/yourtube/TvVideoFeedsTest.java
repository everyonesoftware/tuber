package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import java.io.File;
import java.io.IOException;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.Test;

public final class TvVideoFeedsTest {
    private static final String BRAND = "fixture-brand-route";
    private static final String HISTORY = "A recently watched fixture";
    private static final String SECOND = "A second watched fixture with a deliberately long title that wraps onto a second line "
            + "so the text block can be centered beside the thumbnail even when the title does not fit on one line";
    private static final String SUBSCRIPTION = "An aggregate subscription fixture";
    private static final String GRID = """
            {"tvSurfaceContentRenderer":{"content":{"gridRenderer":{"items":[
              {"videoRenderer":{"videoId":"fixture0004","title":"%s","shortBylineText":"Fixture Channel",
                "publishedTimeText":"3 days ago",
                 "thumbnailOverlays":[{"thumbnailOverlayResumePlaybackRenderer":{"percentDurationWatched":42}}]}},
              {"videoRenderer":{"videoId":"fixture0005","title":"%s","shortBylineText":"Second Channel"}},
              {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"fixture-cursor"}}}}
            ]}}}}
            """;
    private static final String SUBSCRIPTION_NAV = """
            {"tvSecondaryNavRenderer":{"sections":[{"tvSecondaryNavSectionRenderer":{"tabs":[
              {"tabRenderer":{"title":"All","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions"}},"content":%s}},
              {"tabRenderer":{"title":"Decoy channel","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions"}},"content":%s}}
            ]}}]}}
            """;

    @Test public void libraryOpensSelectedPlaylistAndBackRestoresItsIndexEntry() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var root = new File(context.getNoBackupFilesDir(), "tv-accounts");
        var seed = new TvAccounts(root, context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                .get(10, TimeUnit.SECONDS).active();
        String playlistId = "PLabcdefghijk";
        String playlistTitle = "Fixture saved playlist";
        String nextPlaylist = "Fixture next playlist";
        String likedTitle = "Fixture liked video";
        String savedTitle = "Fixture saved video";
        String olderLike = "Fixture older liked video";
        var indexReads = new AtomicInteger();
        var retryEntered = new CountDownLatch(1);
        var releaseRetry = new CountDownLatch(1);
        var detailReads = new AtomicInteger();
        var emptyDetailReads = new AtomicInteger();
        var emptyDetailInitialReads = new AtomicInteger();
        var likesContinued = new AtomicInteger();
        var likedReads = new AtomicInteger();
        TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
            case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> reply(200, "{\"access_token\":\"fixture-access\",\"expires_in\":3600}");
            case "/youtubei/v1/browse" -> {
                assertEquals(BRAND, headers.get("X-Goog-PageId"));
                try {
                    var request = new JSONObject(body);
                    if (request.has("continuation")) {
                        assertFalse(request.has("browseId"));
                        if ("fixture-empty-detail".equals(request.getString("continuation"))) {
                            if (emptyDetailReads.incrementAndGet() <= 3) yield reply(503, "{}");
                            yield reply(200, """
                                    {"continuationContents":{"gridContinuation":{"items":[
                                      {"videoRenderer":{"videoId":"fixture0004","title":"Recovered playlist video"}}
                                    ]}}}
                                    """);
                        }
                        if ("fixture-lists-next".equals(request.getString("continuation"))) {
                            yield reply(200, """
                                    {"continuationContents":{"gridContinuation":{"items":[
                                      {"gridPlaylistRenderer":{"playlistId":"WL","title":{"simpleText":"Fixture next playlist"},
                                        "thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com.invalid/vi/ArtCover001/hqdefault.jpg"}]}}}
                                    ]}}}
                                    """);
                        }
                        assertEquals("fixture-cursor", request.getString("continuation"));
                        likesContinued.incrementAndGet();
                        yield reply(200, """
                                {"continuationContents":{"gridContinuation":{"items":[
                                  {"videoRenderer":{"videoId":"fixture0006","title":"%s"}}
                                ]}}}
                                """.formatted(olderLike));
                    }
                    yield switch (request.getString("browseId")) {
                        case "default" -> page("{\"tvSurfaceContentRenderer\":{\"content\":{\"sectionListRenderer\":{\"contents\":[]}}}}");
                        case "VLLL" -> likedReads.incrementAndGet() == 1 ? page(GRID.formatted(likedTitle, SECOND)) : page("""
                                {"tvSurfaceContentRenderer":{"content":{"twoColumnRenderer":{"rightColumn":{
                                  "genericPromoRenderer":{"bodyText":{"simpleText":"No videos in this playlist yet"}}
                                }}}}}
                                """);
                        case "FEplaylist_aggregation" -> {
                            int attempt = indexReads.incrementAndGet();
                            if (attempt == 6) yield new TvYouTubeAuth.Reply(503, "{}", true);
                            if (attempt >= 7) yield reply(429, "{}");
                            if (attempt != 2) yield reply(503, "{}");
                            retryEntered.countDown();
                            assertTrue("Release the recovered playlist fetch", releaseRetry.await(10, TimeUnit.SECONDS));
                            yield page("""
                                    {"tvSurfaceContentRenderer":{"content":{"gridRenderer":{"items":[
                                      {"gridPlaylistRenderer":{"playlistId":"LL","title":{"simpleText":"Liked videos"}}},
                                      {"gridPlaylistRenderer":{"playlistId":"%s","title":{"simpleText":"%s"},
                                        "thumbnail":{"thumbnails":[{"url":"https://i.ytimg.com/vi/ArtCover001/hqdefault.jpg?sqp=fixture"}]}}},
                                      {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"fixture-lists-next"}}}}
                                    ]}}}}
                                    """.formatted(playlistId, playlistTitle));
                        }
                        case "VLPLabcdefghijk" -> {
                            if (detailReads.incrementAndGet() == 1) throw new IOException("Fixture lost connection");
                            yield page(GRID.formatted(savedTitle, SECOND));
                        }
                        case "VLWL" -> {
                            assertEquals("Retry must use the retained continuation", 1, emptyDetailInitialReads.incrementAndGet());
                            yield page("""
                                {"tvSurfaceContentRenderer":{"content":{"gridRenderer":{"items":[
                                  {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"fixture-empty-detail"}}}}
                                ]}}}}
                                """);
                        }
                        default -> throw new AssertionError("Unexpected library browse route");
                    };
                } catch (org.json.JSONException malformed) { throw new AssertionError("Unexpected library request shape"); }
            }
            default -> throw new AssertionError("Library must only read YouTube data");
        };
        var image = android.graphics.Bitmap.createBitmap(32, 18, android.graphics.Bitmap.Config.ARGB_8888);
        image.eraseColor(0xff349a69);
        var jpeg = new java.io.ByteArrayOutputStream();
        image.compress(android.graphics.Bitmap.CompressFormat.JPEG, 90, jpeg);
        image.recycle();
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
            boolean cover = chain.request().url().toString().equals("https://i.ytimg.com/vi/ArtCover001/mqdefault.jpg");
            return new Response.Builder().request(chain.request()).protocol(Protocol.HTTP_1_1)
                    .code(cover ? 200 : 404).message("fixture")
                    .body(ResponseBody.create(cover ? jpeg.toByteArray() : new byte[0], okhttp3.MediaType.get("image/jpeg"))).build();
        }).build();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await(scenario, "No recommendations to show yet.", false);
            open(scenario, "Likes");
            await(scenario, likedTitle, false);
            assertAbsent(scenario, "Refresh");
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, likedTitle, true);
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, "Load more", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, olderLike, true);
            assertEquals(1, likesContinued.get());
            open(scenario, "Playlists");
            assertTrue("Playlists must retry a transient server failure without another click",
                    retryEntered.await(4, TimeUnit.SECONDS));
            await(scenario, "Loading…", false);
            assertAbsent(scenario, "Couldn’t load playlists.");
            releaseRetry.countDown();
            await(scenario, playlistTitle, false);
            assertAbsent(scenario, "Refresh");
            assertAbsent(scenario, "Load more");
            assertAbsent(scenario, "Liked videos");
            assertAbsent(scenario, likedTitle);
            assertEquals(0, detailReads.get());
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, playlistTitle, true);
            assertPlaylistArtwork(scenario, playlistTitle, true);
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, nextPlaylist, true);
            assertPlaylistArtwork(scenario, nextPlaylist, false);
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, playlistTitle, true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, savedTitle, false);
            await(scenario, playlistTitle, true);
            var width = new AtomicInteger();
            var selector = new java.util.concurrent.atomic.AtomicReference<TextView>();
            scenario.onActivity(host -> {
                var choice = (TextView) host.getCurrentFocus();
                selector.set(choice);
                width.set(choice.getWidth());
                assertTrue(choice.isSelected());
                assertEquals(playlistTitle, choice.getText().toString());
                assertVideoToRightOf(choice, find(host.getWindow().getDecorView(), savedTitle, false));
            });
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, savedTitle, true);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(host -> {
                var choice = selector.get();
                assertTrue(choice.isShown());
                assertTrue("The selector must shrink beside the video grid", choice.getWidth() < width.get());
                assertEquals("", choice.getText().toString());
                assertEquals(playlistTitle, choice.getContentDescription());
                assertVideoToRightOf(choice, host.getCurrentFocus());
            });
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, playlistTitle, true);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(host -> {
                assertSame(selector.get(), host.getCurrentFocus());
                assertEquals(width.get(), selector.get().getWidth());
                assertEquals(playlistTitle, selector.get().getText().toString());
            });
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, savedTitle, true);
            assertAbsent(scenario, "Refresh");
            assertAbsent(scenario, "Load more");
            key(KeyEvent.KEYCODE_BACK);
            await(scenario, playlistTitle, true);
            assertAbsent(scenario, savedTitle);
            assertEquals(2, indexReads.get());
            assertEquals(2, detailReads.get());
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, nextPlaylist, true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Couldn’t load playlist videos. Select the playlist again to retry.", false);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Recovered playlist video", false);
            assertEquals(1, emptyDetailInitialReads.get());
            assertEquals(4, emptyDetailReads.get());
            key(KeyEvent.KEYCODE_BACK);
            await(scenario, nextPlaylist, true);
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, "Playlists", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Couldn’t refresh playlists. Showing the last loaded list.", false);
            await(scenario, playlistTitle, false);
            assertEquals("Stop after the bounded retry budget", 5, indexReads.get());
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Couldn’t refresh playlists. Showing the last loaded list.", false);
            assertEquals("Do not retry when the provider sends Retry-After", 6, indexReads.get());
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Couldn’t refresh playlists. Showing the last loaded list.", false);
            assertEquals("Do not automatically retry a rate-limited request", 7, indexReads.get());
            open(scenario, "Likes");
            await(scenario, "No liked videos yet.", false);
            assertAbsent(scenario, likedTitle);
        } finally {
            releaseRetry.countDown();
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get(10, TimeUnit.SECONDS);
        }
    }

    @Test public void privateFeedsReadOnePagePreserveRowsAndReturnFocus() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        var root = new File(context.getNoBackupFilesDir(), "tv-accounts");
        String alias = context.getPackageName() + ".youtube-sign-in.v1";
        var seed = new TvAccounts(root, alias, new TvAccountsTest.Fixture());
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                .get(10, TimeUnit.SECONDS).active();
        var refresh = new AtomicInteger();
        var home = new AtomicInteger();
        var history = new AtomicInteger();
        var subscriptions = new AtomicInteger();
        var plays = new AtomicInteger();
        var oldVisit = new HeldReply();
        var signingOut = new HeldReply();
        TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
            case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> {
                assertTrue(stored(root, alias).optBoolean("refreshing"));
                assertEquals(1, refresh.incrementAndGet());
                yield reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
            }
            case "/youtubei/v1/browse" -> {
                assertFalse(stored(root, alias).optBoolean("refreshing"));
                assertEquals("fixture-rotated", stored(root, alias).optString("grant"));
                assertEquals("Bearer fixture-access", headers.get("Authorization"));
                assertEquals(BRAND, headers.get("X-Goog-PageId"));
                try {
                    var request = new JSONObject(body);
                    assertFalse("A feed visit must never crawl continuations", request.has("continuation"));
                    assertEquals(BRAND, request.getJSONObject("context").getJSONObject("user").getString("onBehalfOfUser"));
                    yield switch (request.getString("browseId")) {
                        case "default" -> {
                            assertEquals("Only the initial Home visit may browse Home", 1, home.incrementAndGet());
                            yield page("{\"tvSurfaceContentRenderer\":{\"content\":{\"sectionListRenderer\":{\"contents\":[]}}}}");
                        }
                        case "FEhistory" -> switch (history.incrementAndGet()) {
                            case 1 -> page(GRID.formatted(HISTORY, SECOND));
                            case 2 -> reply(503, "{}");
                            case 3 -> oldVisit.answer(page(GRID.formatted("Retired History row", SECOND)));
                            case 4 -> page("{\"tvSurfaceContentRenderer\":{\"content\":{\"gridRenderer\":{\"items\":[]}}}}");
                            default -> throw new AssertionError("Unexpected History request");
                        };
                        case "FEsubscriptions" -> {
                            var all = page(SUBSCRIPTION_NAV.formatted(GRID.formatted(SUBSCRIPTION, "Another upload"),
                                    GRID.formatted("Foreign tab card", "Another foreign card")));
                            yield switch (subscriptions.incrementAndGet()) {
                                case 1, 2 -> all;
                                case 3 -> signingOut.answer(all);
                                default -> throw new AssertionError("Unexpected subscription request");
                            };
                        }
                        default -> throw new AssertionError("Unexpected browse destination");
                    };
                } catch (org.json.JSONException malformed) { throw new AssertionError("Unexpected feed request shape"); }
            }
            default -> throw new AssertionError("Unexpected provider request outside read-only feeds");
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        TvPlaybackActivity.resolverForTest = (id, attempt) -> {
            assertEquals("fixture0005", id);
            plays.incrementAndGet();
            throw new IOException("Synthetic unavailable media");
        };
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await(scenario, "Switch accounts. Current YouTube profile: Fixture Brand", false);
            await(scenario, "No recommendations to show yet.", false);
            assertEquals(1, refresh.get());
            assertEquals(1, home.get());
            assertEquals(0, history.get());
            assertEquals(0, subscriptions.get());
            open(scenario, "History");
            await(scenario, HISTORY, false);
            await(scenario, HISTORY + ", Fixture Channel, 3 days ago, 42% watched", false);
            assertEquals(1, history.get());
            for (String removed : new String[]{"Browse", "Recently watched", "Refresh History"}) assertAbsent(scenario, removed);
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "Search loaded History", true);
            var historyEntry = new View[1];
            scenario.onActivity(activity -> historyEntry[0] = activity.getCurrentFocus());
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "Search loaded History", true);
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, "History", true);
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "Search loaded History", true);
            scenario.onActivity(activity -> assertSame(historyEntry[0], activity.getCurrentFocus()));
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, HISTORY, true);
            scenario.onActivity(activity -> {
                var card = (android.view.ViewGroup) activity.getCurrentFocus().getParent();
                var artwork = card.getChildAt(1);
                var byline = (android.widget.TextView) card.getChildAt(2);
                var title = (android.widget.TextView) activity.getCurrentFocus();
                assertEquals("Fixture Channel · 3 days ago", byline.getText().toString());
                assertTrue("History byline must start to the right of the thumbnail", byline.getLeft() >= artwork.getRight());
                assertEquals(title.getLeft() + title.getPaddingLeft(), byline.getLeft() + byline.getPaddingLeft());
                assertTrue("The byline must sit below the title", byline.getTop() >= title.getBottom() - title.getTotalPaddingBottom());
                assertTrue("The byline must sit beside, not below, the thumbnail", byline.getBottom() <= artwork.getBottom());
                assertCenteredHistoryText(card, 1);
                assertThumbnailProgress(artwork, 42);
            });
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, SECOND, true);
            scenario.onActivity(activity -> {
                var second = (android.view.ViewGroup) activity.getCurrentFocus().getParent();
                var rows = (android.view.ViewGroup) second.getParent();
                var first = (android.view.ViewGroup) rows.getChildAt(rows.indexOfChild(second) - 1);
                int gap = second.getTop() + second.getChildAt(1).getTop()
                        - first.getTop() - first.getChildAt(1).getBottom();
                int maxGap = Math.round(20 * activity.getResources().getDisplayMetrics().density);
                assertTrue("History thumbnail gap must be positive and at most 20 dp: " + gap,
                        gap > 0 && gap <= maxGap);
                assertCenteredHistoryText(second, 2);
                assertThumbnailProgress(second.getChildAt(1), 0);
            });
            View[] origin = new View[1];
            scenario.onActivity(activity -> origin[0] = activity.getCurrentFocus());
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            long deadline = SystemClock.elapsedRealtime() + 5_000;
            while (plays.get() == 0 && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50);
            assertEquals(1, plays.get());
            awaitPlayerRetry();
            key(KeyEvent.KEYCODE_BACK);
            await(scenario, SECOND, true);
            scenario.onActivity(activity -> assertSame(origin[0], activity.getCurrentFocus()));
            assertEquals(1, history.get());
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, HISTORY, true);
            key(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "Search loaded History", true);
            key(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, "History", true);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Couldn’t refresh History.", false);
            await(scenario, HISTORY, false);
            assertEquals(2, history.get());
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue(oldVisit.entered.await(5, TimeUnit.SECONDS));
            await(scenario, HISTORY, false);
            assertRailLoading(scenario, "History", true);
            assertAbsent(scenario, "Loading History…");
            open(scenario, "Subscriptions");
            await(scenario, SUBSCRIPTION, false);
            assertRailLoading(scenario, "History", false);
            assertAbsent(scenario, "Foreign tab card");
            assertAbsent(scenario, HISTORY);
            assertEquals(1, subscriptions.get());
            assertTrue(oldVisit.cancelled.await(5, TimeUnit.SECONDS));
            open(scenario, "History");
            await(scenario, "No watch history to show yet.", false);
            oldVisit.finish();
            assertAbsent(scenario, "Retired History row");
            assertEquals(4, history.get());

            open(scenario, "Subscriptions");
            await(scenario, SUBSCRIPTION, false);
            open(scenario, "Subscriptions");
            assertTrue(signingOut.entered.await(5, TimeUnit.SECONDS));
            assertRailLoading(scenario, "Subscriptions", true);
            open(scenario, "Switch accounts. Current YouTube profile: Fixture Brand");
            awaitDialog("Fixture Owner\nYouTube profile: Fixture Brand · Active");
            for (int i = 0; i < 3; i++) key(KeyEvent.KEYCODE_DPAD_DOWN);
            awaitDialog("Sign out");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            awaitDialog("Cancel");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            awaitDialog("Sign out on this TV");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Connect YouTube in Settings to see your subscriptions.", false);
            assertTrue(signingOut.cancelled.await(5, TimeUnit.SECONDS));
            assertRailLoading(scenario, "Subscriptions", false);
            assertNull(TvAccounts.WORKER.submit(() -> seed.load().active()).get(5, TimeUnit.SECONDS));
            signingOut.finish();
            assertAbsent(scenario, SUBSCRIPTION);
            assertEquals(3, subscriptions.get());
            assertEquals(1, refresh.get());
            assertEquals(1, home.get());
        } finally {
            oldVisit.release.countDown();
            signingOut.release.countDown();
            TvPlaybackActivity.resolverForTest = null;
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get(10, TimeUnit.SECONDS);
        }
    }

    private static void assertThumbnailProgress(View artwork, int percent) {
        var frame = android.graphics.Bitmap.createBitmap(artwork.getWidth(), artwork.getHeight(),
                android.graphics.Bitmap.Config.ARGB_8888);
        try {
            artwork.draw(new android.graphics.Canvas(frame));
            int bottom = frame.getHeight() - 1;
            int filled = Math.round(frame.getWidth() * percent / 100f);
            if (percent > 0) {
                assertEquals("The watched portion ends at the supplied percentage", 0xffff0033, frame.getPixel(filled - 1, bottom));
                assertEquals("Show a track for the unwatched portion", 0xff373737, frame.getPixel(filled, bottom));
                assertNotEquals("The bar is at the bottom of the artwork", 0xffff0033, frame.getPixel(0, bottom / 2));
            } else {
                assertNotEquals("Unknown progress does not paint a fill", 0xffff0033, frame.getPixel(0, bottom));
                assertNotEquals("Unknown progress does not paint a track", 0xff373737, frame.getPixel(0, bottom));
            }
        } finally {
            frame.recycle();
        }
    }

    private static final class HeldReply {
        final CountDownLatch entered = new CountDownLatch(1), cancelled = new CountDownLatch(1),
                release = new CountDownLatch(1), answered = new CountDownLatch(1);

        TvYouTubeAuth.Reply answer(TvYouTubeAuth.Reply page) throws InterruptedException {
            entered.countDown();
            try { assertTrue(release.await(20, TimeUnit.SECONDS)); }
            catch (InterruptedException retired) {
                cancelled.countDown();
                assertTrue("Simulate an already in-flight reply", release.await(10, TimeUnit.SECONDS));
            }
            answered.countDown();
            return page;
        }

        void finish() throws InterruptedException {
            release.countDown();
            assertTrue(answered.await(5, TimeUnit.SECONDS));
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
        }
    }

    private static TvYouTubeAuth.Reply page(String content) {
        return reply(200, "{\"contents\":{\"tvBrowseRenderer\":{\"content\":" + content + "}}}");
    }

    private static TvYouTubeAuth.Reply reply(int status, String body) { return new TvYouTubeAuth.Reply(status, body); }

    private static JSONObject stored(File root, String alias) {
        byte[] bytes = null;
        try {
            bytes = new TvAccountStore(root, alias).load();
            return new JSONArray(new String(bytes, java.nio.charset.StandardCharsets.UTF_8)).getJSONObject(0);
        } catch (Exception failure) { throw new AssertionError("Could not inspect fixture storage"); }
        finally { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
    }

    private static void key(int code) { InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(code); }

    private static void open(ActivityScenario<LivingRoomActivity> scenario, String label) {
        scenario.onActivity(activity -> assertTrue(find(activity.getWindow().getDecorView(), label, false).requestFocus()));
        key(KeyEvent.KEYCODE_DPAD_CENTER);
    }

    private static void assertRailLoading(ActivityScenario<LivingRoomActivity> scenario, String label, boolean loading) {
        scenario.onActivity(activity -> {
            var railItem = find(activity.getWindow().getDecorView(), label, false);
            assertNotNull(railItem);
            assertEquals(label + " rail loading border", loading, railItem.getForeground() != null);
        });
    }

    private static void await(ActivityScenario<LivingRoomActivity> scenario, String label, boolean focus) {
        boolean[] found = {false};
        for (int i = 0; i < 80; i++) {
            scenario.onActivity(activity -> found[0] = (!focus || activity.hasWindowFocus())
                    && find(activity.getWindow().getDecorView(), label, focus) != null);
            if (found[0]) return;
            SystemClock.sleep(75);
        }
        fail("Missing " + (focus ? "focused " : "visible ") + label);
    }

    private static void awaitPlayerRetry() {
        boolean[] focused = {false};
        var test = InstrumentationRegistry.getInstrumentation();
        for (int i = 0; i < 80; i++) {
            test.runOnMainSync(() -> {
                for (View window : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
                    if (window.hasWindowFocus() && find(window, "Retry playback", true) != null) focused[0] = true;
                }
            });
            if (focused[0]) return;
            SystemClock.sleep(75);
        }
        fail("Missing focused Retry playback action");
    }

    private static void awaitDialog(String label) {
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        for (int i = 0; i < 80; i++) {
            var root = automation.getRootInActiveWindow();
            if (root != null && root.findAccessibilityNodeInfosByText(label).stream().anyMatch(node -> node.isFocused()
                    && label.contentEquals(node.getText() == null ? "" : node.getText()))) return;
            SystemClock.sleep(75);
        }
        fail("Missing focused dialog action " + label);
    }

    private static void assertCenteredHistoryText(android.view.ViewGroup card, int lines) {
        var title = (android.widget.TextView) card.getChildAt(0);
        var artwork = card.getChildAt(1);
        var byline = (android.widget.TextView) card.getChildAt(2);
        assertEquals(lines, title.getLineCount());
        int titleTop = title.getTop() + title.getTotalPaddingTop();
        int bylineBottom = byline.getBottom() - byline.getTotalPaddingBottom();
        assertEquals("Center of the title and byline must align with the thumbnail",
                artwork.getTop() + artwork.getBottom(), titleTop + bylineBottom, 3.0);
    }

    private static void assertAbsent(ActivityScenario<LivingRoomActivity> scenario, String label) {
        scenario.onActivity(activity -> assertNull(find(activity.getWindow().getDecorView(), label, false)));
    }

    private static void assertVideoToRightOf(View selector, View video) {
        assertNotNull(video);
        int[] start = new int[2], end = new int[2];
        selector.getLocationOnScreen(start);
        video.getLocationOnScreen(end);
        assertTrue("Playlist videos belong beside the selector", end[0] >= start[0] + selector.getWidth());
    }

    private static void assertPlaylistArtwork(ActivityScenario<LivingRoomActivity> scenario, String title,
                                              boolean hasCover) {
        var ready = new java.util.concurrent.atomic.AtomicBoolean();
        for (int i = 0; i < 50 && !ready.get(); i++) {
            scenario.onActivity(host -> {
                var button = (TextView) find(host.getWindow().getDecorView(), title, true);
                assertNotNull(button);
                var row = (ViewGroup) button.getParent();
                View sibling = row.getChildCount() == 2 ? row.getChildAt(1) : null;
                assertTrue("The focused row must have a decorative artwork stack", sibling instanceof android.widget.FrameLayout);
                var stack = (ViewGroup) sibling;
                assertEquals(3, stack.getChildCount());
                var foreground = (ViewGroup) stack.getChildAt(2);
                var cover = (android.widget.ImageView) foreground.getChildAt(1);
                assertFalse(stack.isFocusable());
                assertFalse(cover.isFocusable());
                assertTrue("The title must clear the artwork", button.getPaddingLeft() >= stack.getRight());
                ready.set((cover.getDrawable() instanceof android.graphics.drawable.BitmapDrawable) == hasCover);
            });
            if (!ready.get()) SystemClock.sleep(50);
        }
        assertTrue(hasCover ? "Show the representative thumbnail" : "Keep the fallback without an image", ready.get());
    }

    private static View find(View root, String label, boolean focus) {
        if (!root.isShown()) return null;
        if ((!focus || root.isFocused()) && (label.contentEquals(root.getContentDescription() == null ? "" : root.getContentDescription())
                || root instanceof TextView text && (label.contentEquals(text.getText())
                        || text.getText().toString().startsWith(label + "\n")))) return root;
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            var match = find(group.getChildAt(i), label, focus);
            if (match != null) return match;
        }
        return null;
    }
}
