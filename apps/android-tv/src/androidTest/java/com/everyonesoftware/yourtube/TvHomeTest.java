package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import androidx.lifecycle.Lifecycle;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import java.io.File;
import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.Arrays;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONArray;
import org.json.JSONObject;
import org.junit.After;
import org.junit.Before;
import org.junit.Test;

public final class TvHomeTest {
    @Before public void isolateWatchLookups() { VideoPublicationDates.httpForTest = noDateReplies(); }
    @After public void resetWatchLookups() { VideoPublicationDates.httpForTest = null; }

    static OkHttpClient noDateReplies() {
        return new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
    }

    @Test public void homeShowsSuppliedPublicationMetadataWithoutWatchRequests() throws Exception {
        publicationCards(false, false);
    }

    @Test public void visibleHomeCardAppliesPublicFallbackWithoutMovingDpadFocus() throws Exception {
        publicationCards(true, false);
    }

    @Test public void visibleHomeCardRetriesPublicationAfterTimeout() throws Exception {
        publicationCards(true, true);
    }

    private static void publicationCards(boolean fallback, boolean timeoutFirst) throws Exception {
        var device = InstrumentationRegistry.getInstrumentation();
        var context = device.getTargetContext();
        var seed = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                .get(5, TimeUnit.SECONDS).active();
        var browse = new AtomicInteger();
        var watches = new AtomicInteger();
        var firstWatch = new AtomicReference<okhttp3.Call>();
        var watchEntered = new CountDownLatch(1);
        var releaseWatch = new CountDownLatch(1);
        String exact = java.time.LocalDate.now().minusWeeks(1).toString();
        String page = """
                {"contents":{"tvBrowseRenderer":{"content":{"tvSurfaceContentRenderer":{"content":{
                  "sectionListRenderer":{"contents":[{"shelfRenderer":{"title":"Recommended",
                    "content":{"horizontalListRenderer":{"items":[
                      {"videoRenderer":{"videoId":"fixture0001","title":"Supplied recommendation",
                        "shortBylineText":"Channel","publishedTimeText":"2 days ago","publishDate":"%s"}},
                      {"videoRenderer":{"videoId":"fixture0002","title":"Date recommendation",
                        "shortBylineText":"Channel",%s}}
                    ]}}}}]}
                }}}}}}
                """.formatted(exact, fallback ? "\"publishDate\":\"not-a-date\"" : "\"publishDate\":\"" + exact + "\"");
        TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
            case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
            case "/youtubei/v1/browse" -> {
                assertEquals("fixture-brand-route", headers.get("X-Goog-PageId"));
                assertTrue(body.contains("\"browseId\":\"default\""));
                browse.incrementAndGet();
                yield reply(200, page);
            }
            default -> throw new AssertionError("Unexpected Home provider endpoint");
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        var validWatch = new AtomicBoolean();
        VideoPublicationDates.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            if (watches.incrementAndGet() == 1) {
                firstWatch.set(chain.call());
                validWatch.set(request.method().equals("GET")
                        && request.url().toString().equals("https://www.youtube.com/watch?v=fixture0002&hl=en")
                        && request.header("Authorization") == null && request.header("Cookie") == null
                        && request.header("Referer") == null && request.header("X-Goog-PageId") == null);
                if (timeoutFirst) throw new java.net.SocketTimeoutException("Fixture watch timed out");
            }
            watchEntered.countDown();
            try {
                if (!releaseWatch.await(12, TimeUnit.SECONDS)) throw new IOException("Watch fixture timed out");
            } catch (InterruptedException interrupted) {
                Thread.currentThread().interrupt();
                throw new IOException(interrupted);
            }
            String html = "<head><link href='https://www.youtube.com/watch?v=fixture0002' rel='canonical'>"
                    + "<meta content='" + exact + "' itemprop='datePublished'></head>";
            return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("fixture")
                    .body(ResponseBody.create(html, MediaType.get("text/html"))).build();
        }).build();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await(scenario, "Supplied recommendation, Channel, 2 days ago", false);
            await(scenario, "Home", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "Supplied recommendation, Channel, 2 days ago", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            var original = new AtomicReference<View>();
            if (fallback) {
                await(scenario, "Date recommendation, Channel", true);
                scenario.onActivity(activity -> original.set(activity.getCurrentFocus()));
                assertTrue("Visible missing-date card did not dispatch its watch lookup", watchEntered.await(4, TimeUnit.SECONDS));
                assertTrue("Watch lookup must use the exact credential-free GET", validWatch.get());
                releaseWatch.countDown();
            }
            await(scenario, "Date recommendation, Channel, 1 week ago", true);
            int beforeFocus = watches.get();
            scenario.onActivity(activity -> {
                var card = (TextView) activity.getCurrentFocus();
                if (fallback) assertSame(original.get(), card);
                var panel = (android.view.ViewGroup) card.getParent();
                var thumbnail = panel.getChildAt(1);
                var byline = (TextView) panel.getChildAt(2);
                assertEquals("Channel · 1 week ago", byline.getText().toString());
                assertTrue(byline.getTop() >= thumbnail.getBottom());
                assertEquals(panel.getHeight(), card.getHeight());
                assertEquals(panel.getWidth(), card.getWidth());
                assertFalse(byline.isFocusable());
                assertNotNull(card.getTooltipText());
            });
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, "Supplied recommendation, Channel, 2 days ago", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "Date recommendation, Channel, 1 week ago", true);
            assertEquals("Moving focus must not dispatch an extra watch lookup", beforeFocus, watches.get());
            assertEquals("Publication request count; first call cancelled: "
                    + (firstWatch.get() != null && firstWatch.get().isCanceled()), timeoutFirst ? 2 : fallback ? 1 : 0, beforeFocus);
            assertEquals("Moving focus must not refresh Home", 1, browse.get());
        } finally {
            releaseWatch.countDown();
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get(5, TimeUnit.SECONDS);
        }
    }

    private static final String PAGE = """
            {"contents":{"tvBrowseRenderer":{"content":{"tvSurfaceContentRenderer":{"content":{
              "sectionListRenderer":{"contents":[
                {"shelfRenderer":{"title":"Recommended","content":{"horizontalListRenderer":{"items":[
                  {"videoRenderer":{"videoId":"fixture0001","title":"A recommendation"}},
                  {"videoRenderer":{"videoId":"fixture0002","title":"A second recommendation"}}
                ]}}}},
                {"shelfRenderer":{"title":"Shorts","content":{"horizontalListRenderer":{"items":[
                  {"videoRenderer":{"videoId":"fixture0003","title":"A short"}}
                ]}}}}
              ]}
            }}}}}}
            """;

    @Test public void refreshReadsSelectedProfileAndRendersBrowsableShelves() throws Exception {
        var device = InstrumentationRegistry.getInstrumentation();
        var context = device.getTargetContext();
        var root = new File(context.getNoBackupFilesDir(), "tv-accounts");
        String alias = context.getPackageName() + ".youtube-sign-in.v1";
        var seed = new TvAccounts(root, alias, new TvAccountsTest.Fixture());
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0)).get().active();
        AtomicInteger refresh = new AtomicInteger(), browse = new AtomicInteger();
        var refreshEntered = new CountDownLatch(1);
        var finishRefresh = new CountDownLatch(1);
        var refreshEnteredAgain = new CountDownLatch(1);
        var finishRefreshAgain = new CountDownLatch(1);
        TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
            case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> {
                assertTrue("Refresh must be marked before dispatch", stored(root, alias).optBoolean("refreshing"));
                assertEquals(1, refresh.incrementAndGet());
                yield reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
            }
            case "/youtubei/v1/browse" -> {
                assertFalse("Replacement must be committed before browsing", stored(root, alias).optBoolean("refreshing"));
                assertEquals("fixture-rotated", stored(root, alias).optString("grant"));
                assertEquals("Bearer fixture-access", headers.get("Authorization"));
                assertEquals("fixture-brand-route", headers.get("X-Goog-PageId"));
                try {
                    var request = new JSONObject(body);
                    assertEquals("default", request.getString("browseId"));
                    assertEquals("fixture-brand-route", request.getJSONObject("context").getJSONObject("user").getString("onBehalfOfUser"));
                } catch (org.json.JSONException malformed) { throw new AssertionError("Unexpected Home request shape"); }
                yield switch (browse.incrementAndGet()) {
                    case 1 -> reply(200, PAGE);
                    case 2 -> reply(503, "{}");
                    case 3 -> {
                        refreshEntered.countDown();
                        assertTrue("Held refresh must be released", finishRefresh.await(10, TimeUnit.SECONDS));
                        yield reply(200, PAGE.replace("A recommendation", "Refreshed recommendation"));
                    }
                    case 4 -> {
                        refreshEnteredAgain.countDown();
                        assertTrue("Second held refresh must be released", finishRefreshAgain.await(10, TimeUnit.SECONDS));
                        yield reply(200, PAGE.replace("A recommendation", "Newest recommendation")
                                .replace("A second recommendation", "Newest second recommendation"));
                    }
                    default -> throw new AssertionError("Unexpected Home request");
                };
            }
            default -> throw new AssertionError("Home must not enumerate profiles or access other endpoints");
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        var player = new CountDownLatch(1);
        TvPlaybackActivity.resolverForTest = (id, attempt) -> {
            assertEquals("fixture0001", id);
            player.countDown();
            throw new IOException("Synthetic unavailable media");
        };
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await(scenario, "A recommendation", false);
            scenario.onActivity(activity -> {
                var decor = activity.getWindow().getDecorView();
                for (String removed : new String[]{"Browse", "From your subscriptions", "Open Search", "View subscriptions"}) {
                    assertFalse("Unexpected Home control: " + removed, has(decor, removed, false));
                }
                var heading = new android.graphics.Rect();
                assertTrue("Recommended heading is in the initial viewport", bounds(decor, "Recommended", heading));
            });
            assertEquals(1, refresh.get());
            assertEquals(1, browse.get());
            await(scenario, "Home", true);
            String avatarLabel = "Switch accounts. Current YouTube profile: Fixture Brand";
            await(scenario, avatarLabel, false);
            scenario.onActivity(activity -> {
                var decor = activity.getWindow().getDecorView();
                View home = find(decor, "Home", false);
                var rail = (android.view.ViewGroup) home.getParent();
                View logo = rail.getChildAt(0);
                assertTrue(logo instanceof ViewGroup && !logo.isFocusable());
                assertFalse(((ViewGroup) logo).getChildAt(0).isFocusable());
                assertFalse(find(logo, "Tuber", false).isFocusable());
                var viewport = new android.graphics.Rect();
                var railBounds = new android.graphics.Rect();
                var contentRoot = (android.view.ViewGroup) activity.findViewById(android.R.id.content);
                var shell = (android.view.ViewGroup) contentRoot.getChildAt(0);
                var body = (android.view.ViewGroup) rail.getParent();
                assertTrue(rail.getGlobalVisibleRect(railBounds));
                assertTrue(body.getChildAt(body.getChildCount() - 1).getGlobalVisibleRect(viewport));
                assertEquals(railBounds.top, viewport.top);
                assertEquals(railBounds.bottom, viewport.bottom);
                assertEquals(shell.getHeight() - shell.getPaddingTop() - shell.getPaddingBottom(), viewport.height());
                var settings = new android.graphics.Rect();
                var avatar = new android.graphics.Rect();
                assertTrue(bounds(decor, "Settings", settings));
                var account = (TextView) find(decor, avatarLabel, false);
                assertTrue(account.getGlobalVisibleRect(avatar));
                assertEquals("Fixture Owner", account.getText().toString());
                assertTrue("Settings sits immediately above the account button",
                        settings.bottom <= avatar.top && avatar.top - settings.bottom < avatar.height());
                assertEquals(railBounds.bottom, avatar.bottom);
            });
            assertRail(scenario, true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, "Search", true);
            assertRail(scenario, true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "Home", true);
            assertRail(scenario, true);
            assertVideoTile(scenario, "A recommendation", false);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "A recommendation", true);
            assertVideoTile(scenario, "A recommendation", true);
            assertVideoTile(scenario, "A second recommendation", false);
            assertRail(scenario, false);
            scenario.onActivity(activity -> {
                var decor = activity.getWindow().getDecorView();
                assertFalse(has(decor, "Tuber", false));
                assertEquals("", ((TextView) find(decor, avatarLabel, false)).getText().toString());
            });
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP);
            await(scenario, "A recommendation", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, "Home", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER);
            await(scenario, "Couldn’t refresh recommendations.", false);
            await(scenario, "Home", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "A recommendation", true);
            assertEquals(2, browse.get());
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, "Home", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "A recommendation", true);
            View[] origin = new View[1];
            scenario.onActivity(activity -> origin[0] = activity.getCurrentFocus());
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue("Home card did not open the native player", player.await(5, TimeUnit.SECONDS));
            assertEquals("Playing must not refresh recommendations", 2, browse.get());
            awaitPlaybackWindow();
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK);
            await(scenario, "A recommendation", true);
            scenario.onActivity(activity -> assertSame(origin[0], activity.getCurrentFocus()));
            TvAccounts.WORKER.submit(() -> {}).get(5, TimeUnit.SECONDS);
            device.waitForIdleSync();
            assertEquals("Returning from playback must not refresh Home", 2, browse.get());
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "A second recommendation", true);
            assertVideoTile(scenario, "A recommendation", false);
            assertVideoTile(scenario, "A second recommendation", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            await(scenario, "A short", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, "Home", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue("Home did not request a fresh first page", refreshEntered.await(5, TimeUnit.SECONDS));
            await(scenario, "Home", true);
            assertSame(origin[0], visibleCard(scenario, "A recommendation"));
            View[] loadingHome = new View[1];
            scenario.onActivity(activity -> {
                loadingHome[0] = activity.getCurrentFocus();
                assertFalse("Pending Home refresh must not add loading text",
                        has(activity.getWindow().getDecorView(), "Loading recommendations…", false));
                assertNotNull("The Home rail item must show the loading border", loadingHome[0].getForeground());
            });
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER);
            finishRefresh.countDown();
            await(scenario, "Refreshed recommendation", false);
            scenario.onActivity(activity -> assertSame("Refresh must keep focus on Home", loadingHome[0], activity.getCurrentFocus()));
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "Refreshed recommendation", true);
            scenario.onActivity(activity -> {
                var decor = activity.getWindow().getDecorView();
                assertNull("The Home border must clear when the new cards arrive", loadingHome[0].getForeground());
                assertFalse("The standalone refresh button must be gone", has(decor, "Refresh recommendations", false));
                assertFalse("The successful refresh must replace the old cards", has(decor, "A recommendation", false));
            });
            assertEquals(1, refresh.get());
            assertEquals(3, browse.get());
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_LEFT);
            await(scenario, "Home", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_ENTER);
            assertTrue("Second refresh did not dispatch", refreshEnteredAgain.await(5, TimeUnit.SECONDS));
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "Refreshed recommendation", true);
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "A second recommendation", true);
            finishRefreshAgain.countDown();
            await(scenario, "Newest second recommendation", true);
            assertEquals(4, browse.get());
            scenario.moveToState(Lifecycle.State.CREATED);
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get();
            scenario.moveToState(Lifecycle.State.RESUMED);
            await(scenario, "Home", true);
            scenario.onActivity(activity -> assertFalse(has(activity.getWindow().getDecorView(), "Newest recommendation", false)));
        } finally {
            finishRefresh.countDown();
            finishRefreshAgain.countDown();
            TvPlaybackActivity.resolverForTest = null;
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get();
        }
    }

    @Test public void heldHomeDoesNotBlockAccountSwitchOrRenderOnTheNewProfile() throws Exception {
        var device = InstrumentationRegistry.getInstrumentation();
        var context = device.getTargetContext();
        var root = new File(context.getNoBackupFilesDir(), "tv-accounts");
        String alias = context.getPackageName() + ".youtube-sign-in.v1";
        var fake = new TvAccountsTest.Fixture();
        var seed = new TvAccounts(root, alias, fake);
        TvAccounts.WORKER.submit(() -> {
            var first = seed.choose(seed.profiles(seed.approve(seed.begin())), 0).active();
            fake.second = true;
            seed.choose(seed.profiles(seed.approve(seed.begin())), 0);
            return seed.switchTo(first.id());
        }).get();
        var entered = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        var answered = new java.util.concurrent.CountDownLatch(1);
        var cancelled = new java.util.concurrent.CountDownLatch(1);
        TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
            case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
            case "/youtubei/v1/browse" -> {
                if (headers.get("X-Goog-PageId") == null) {
                    yield reply(200, PAGE.replace("A recommendation", "New-profile recommendation")
                            .replace("A second recommendation", "New-profile second recommendation")
                            .replace("A short", "New-profile short"));
                }
                assertEquals("fixture-brand-route", headers.get("X-Goog-PageId"));
                entered.countDown();
                try {
                    assertTrue(release.await(60, java.util.concurrent.TimeUnit.SECONDS));
                } catch (InterruptedException retired) {
                    cancelled.countDown();
                    // Simulate a reply already in flight when cancellation reaches the transport.
                    assertTrue(release.await(30, java.util.concurrent.TimeUnit.SECONDS));
                }
                answered.countDown();
                yield reply(200, PAGE);
            }
            default -> throw new AssertionError("Unexpected provider request");
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        try (var still = withoutAnimations();
             var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await(scenario, "Home", true);
            assertTrue(entered.await(8, java.util.concurrent.TimeUnit.SECONDS));
            for (String stop : new String[]{"Search", "Subscriptions", "History", "Likes", "Playlists", "Settings",
                    "Switch accounts. Current YouTube profile: Fixture Brand"}) {
                device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
                await(scenario, stop, true);
            }
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            awaitDialog("Fixture Owner\nYouTube profile: Fixture Brand · Active");
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            awaitDialog("Fixture Second\nYouTube profile: Fixture Second");
            device.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            await(scenario, "Switch accounts. Current YouTube profile: Fixture Second", true);
            assertTrue("Profile switch must cancel the retired Home read", cancelled.await(5, java.util.concurrent.TimeUnit.SECONDS));
            release.countDown();
            assertTrue(answered.await(5, java.util.concurrent.TimeUnit.SECONDS));
            await(scenario, "New-profile recommendation", false);
            scenario.onActivity(activity -> assertFalse(has(activity.getWindow().getDecorView(), "A recommendation", false)));
        } finally {
            release.countDown();
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> {
                for (var account : seed.load().accounts()) seed.signOut(account.id());
                return null;
            }).get();
        }
    }

    /**
     * For tests that hold a read open. The loading border animates for as long as it is held, and on
     * a slow emulator that starves the idle wait inside onActivity until the fixture gives up.
     */
    static AutoCloseable withoutAnimations() throws IOException {
        String scale = shell("settings get global animator_duration_scale").trim();
        shell("settings put global animator_duration_scale 0");
        // Deleting an unset value would leave the zero in effect, so write the default back.
        return () -> shell("settings put global animator_duration_scale "
                + (scale.equals("null") ? "1" : scale));
    }

    private static String shell(String command) throws IOException {
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        try (var output = new android.os.ParcelFileDescriptor.AutoCloseInputStream(
                automation.executeShellCommand(command))) {
            return new String(output.readAllBytes(), StandardCharsets.UTF_8);
        }
    }

    @Test public void homeOnlyLoadsOnCommittedHomeVisits() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var root = new File(context.getNoBackupFilesDir(), "tv-accounts");
        var seed = new TvAccounts(root, context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
        var requests = new AtomicInteger();
        var browse = new AtomicInteger();
        var entered = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        TvAccounts.transportForTest = (uri, headers, body, limit) -> {
            requests.incrementAndGet();
            return switch (uri.getPath()) {
                case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
                case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
                case "/o/oauth2/token" -> reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
                case "/youtubei/v1/browse" -> {
                    switch (browse.incrementAndGet()) {
                        case 1 -> {
                            entered.countDown();
                            try { assertTrue(release.await(60, TimeUnit.SECONDS)); }
                            catch (InterruptedException retired) {
                                cancelled.countDown();
                                assertTrue(release.await(30, TimeUnit.SECONDS));
                            }
                            yield reply(200, PAGE.replace("A recommendation", "Retired Home recommendation"));
                        }
                        case 2 -> { yield reply(200, PAGE); }
                        default -> throw new AssertionError("More than one automatic Home read per visit");
                    }
                }
                default -> throw new AssertionError("Unexpected provider request");
            };
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        try (var still = withoutAnimations();
             var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await(scenario, "Home", true);
            settleAccounts();
            assertEquals("Signed-out Home must not contact the provider", 0, requests.get());
            openWithRemote(scenario, "Settings");
            await(scenario, "Connect YouTube", false);
            scenario.moveToState(Lifecycle.State.CREATED);
            TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0)).get(5, TimeUnit.SECONDS);
            scenario.moveToState(Lifecycle.State.RESUMED);
            await(scenario, "Manage YouTube accounts", false);
            settleAccounts();
            assertEquals("A saved selection restored on Settings must not load Home", 0, requests.get());

            openWithRemote(scenario, "Home");
            assertTrue("Entering Home must start its first read", entered.await(5, TimeUnit.SECONDS));
            openWithRemote(scenario, "Settings");
            assertTrue("Leaving Home must retire the in-flight read", cancelled.await(5, TimeUnit.SECONDS));
            release.countDown();
            await(scenario, "Manage YouTube accounts", false);
            settleAccounts();
            assertEquals(1, browse.get());
            openWithRemote(scenario, "Home");
            await(scenario, "A recommendation", false);
            scenario.onActivity(activity -> assertFalse(has(activity.getWindow().getDecorView(), "Retired Home recommendation", false)));
            await(scenario, "Home", true);
            InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_RIGHT);
            await(scenario, "A recommendation", true);
            settleAccounts();
            assertEquals("Entering Home with the rail must not add a duplicate automatic read", 2, browse.get());
        } finally {
            release.countDown();
            TvAccounts.WORKER.submit(() -> {
                for (var account : seed.load().accounts()) seed.signOut(account.id());
                return null;
            }).get(5, TimeUnit.SECONDS);
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
        }
    }

    private static void settleAccounts() throws Exception {
        var device = InstrumentationRegistry.getInstrumentation();
        for (int i = 0; i < 2; i++) {
            device.waitForIdleSync();
            TvAccounts.WORKER.submit(() -> {}).get(5, TimeUnit.SECONDS);
        }
        device.waitForIdleSync();
    }

    private static void openWithRemote(ActivityScenario<LivingRoomActivity> scenario, String label) {
        scenario.onActivity(activity -> assertTrue("Could not focus " + label, focusAction(activity.getWindow().getDecorView(), label)));
        InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
    }

    private static boolean focusAction(View root, String label) {
        if (!root.isShown()) return false;
        if (root.isClickable() && label.equals(root.getContentDescription()) && root.requestFocus()) return true;
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            if (focusAction(group.getChildAt(i), label)) return true;
        }
        return false;
    }

    private static void awaitDialog(String label) {
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        long end = SystemClock.elapsedRealtime() + 5_000;
        do {
            var root = automation.getRootInActiveWindow();
            if (root != null && root.findAccessibilityNodeInfosByText(label).stream().anyMatch(node -> node.isFocused())) return;
            SystemClock.sleep(75);
        } while (SystemClock.elapsedRealtime() < end);
        fail("Account picker did not focus the requested saved login while Home was still held");
    }

    private static JSONObject stored(File root, String alias) {
        byte[] raw = null;
        try {
            raw = new TvAccountStore(root, alias).load();
            return new JSONArray(new String(raw, StandardCharsets.UTF_8)).getJSONObject(0);
        } catch (Exception failure) { throw new AssertionError("Could not read encrypted fixture state"); }
        finally { if (raw != null) Arrays.fill(raw, (byte) 0); }
    }

    private static TvYouTubeAuth.Reply reply(int status, String body) { return new TvYouTubeAuth.Reply(status, body); }

    private static void awaitPlaybackWindow() {
        var device = InstrumentationRegistry.getInstrumentation();
        var ready = new AtomicBoolean();
        long deadline = SystemClock.elapsedRealtime() + 6_000;
        do {
            device.runOnMainSync(() -> ready.set(android.view.inspector.WindowInspector.getGlobalWindowViews().stream()
                    .anyMatch(root -> root.hasWindowFocus() && has(root, "Retry playback", false))));
            if (ready.get()) return;
            SystemClock.sleep(75);
        } while (SystemClock.elapsedRealtime() < deadline);
        fail("Playback window never gained focus with the fixture recovery controls");
    }

    private static void await(ActivityScenario<LivingRoomActivity> scenario, String label, boolean focus) {
        boolean[] found = {false};
        for (int i = 0; i < 80; i++) {
            scenario.onActivity(activity -> {
                var decor = activity.getWindow().getDecorView();
                found[0] = (!focus || decor.hasWindowFocus()) && has(decor, label, focus);
            });
            if (found[0]) return;
            SystemClock.sleep(75);
        }
        fail("Missing " + (focus ? "focused " : "visible ") + label);
    }

    private static boolean has(View root, String label, boolean focus) {
        return find(root, label, focus) != null;
    }

    private static void assertVideoTile(ActivityScenario<LivingRoomActivity> scenario, String title, boolean focused) {
        scenario.onActivity(activity -> {
            View card = find(activity.getWindow().getDecorView(), title, false);
            assertNotNull(card);
            assertEquals(focused, card.isFocused());
            var pixels = android.graphics.Bitmap.createBitmap(card.getWidth(), card.getHeight(),
                    android.graphics.Bitmap.Config.ARGB_8888);
            try {
                card.getBackground().draw(new android.graphics.Canvas(pixels));
                int center = pixels.getPixel(card.getWidth() / 2, card.getHeight() / 2);
                int edge = pixels.getPixel(card.getWidth() / 2, 0);
                assertEquals("Only the focused video has a tile fill", focused, android.graphics.Color.alpha(center) != 0);
                assertEquals("Only the focused video has a frame", focused, android.graphics.Color.alpha(edge) != 0);
                if (focused) assertTrue("Focus outline must stand apart from the fill", center != edge);
            } finally {
                pixels.recycle();
            }
        });
    }

    private static void assertRail(ActivityScenario<LivingRoomActivity> scenario, boolean expanded) {
        scenario.onActivity(activity -> {
            var decor = activity.getWindow().getDecorView();
            for (String label : new String[]{"Home", "Subscriptions", "History"}) {
                var button = (TextView) find(decor, label, false);
                assertNotNull("Rail actions keep their accessible labels", button);
                var icon = button.getCompoundDrawablesRelative()[0];
                assertNotNull("Every rail action has an icon", icon);
                assertEquals(expanded ? label : "", button.getText().toString());
                int iconButtonWidth = icon.getBounds().width() + button.getPaddingStart() + button.getPaddingEnd();
                if (expanded) assertTrue(button.getWidth() > iconButtonWidth);
                else assertTrue(Math.abs(iconButtonWidth - button.getWidth()) <= 1);
                assertEquals("Focus must not change the active destination", label.equals("Home"), button.isSelected());
                var frame = android.graphics.Bitmap.createBitmap(button.getWidth(), button.getHeight(),
                        android.graphics.Bitmap.Config.ARGB_8888);
                try {
                    button.getBackground().draw(new android.graphics.Canvas(frame));
                    int center = frame.getPixel(frame.getWidth() / 2, frame.getHeight() / 2);
                    int edge = frame.getPixel(frame.getWidth() / 2, 0);
                    assertEquals(label + ": only the active page has a tile", button.isSelected(),
                            android.graphics.Color.alpha(center) != 0);
                    assertEquals(label + ": only the active or focused page has a frame",
                            button.isSelected() || button.isFocused(), android.graphics.Color.alpha(edge) != 0);
                    if (button.isFocused()) assertTrue("Focus outline must stand apart from the fill", edge != center);
                } finally {
                    frame.recycle();
                }
            }
        });
    }

    private static View visibleCard(ActivityScenario<LivingRoomActivity> scenario, String label) {
        var found = new AtomicReference<View>();
        scenario.onActivity(activity -> found.set(find(activity.getWindow().getDecorView(), label, false)));
        return found.get();
    }

    private static View find(View root, String label, boolean focus) {
        if (!root.isShown()) return null;
        if ((!focus || root.isFocused()) && (label.equals(root.getContentDescription())
                || root instanceof TextView text && label.contentEquals(text.getText()))) return root;
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            var child = find(group.getChildAt(i), label, focus);
            if (child != null) return child;
        }
        return null;
    }

    private static boolean bounds(View root, String label, android.graphics.Rect area) {
        if (!root.isShown()) return false;
        if (root instanceof TextView text && label.contentEquals(text.getText())) return root.getGlobalVisibleRect(area);
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            if (bounds(group.getChildAt(i), label, area)) return true;
        }
        return false;
    }
}
