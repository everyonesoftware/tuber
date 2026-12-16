package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.os.SystemClock;
import android.view.InputDevice;
import android.view.KeyCharacterMap;
import android.view.KeyEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inspector.WindowInspector;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.test.core.app.ActivityScenario;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import java.io.File;
import java.io.IOException;
import java.util.List;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicReference;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import org.json.JSONObject;
import org.junit.Test;

public final class TvSubscriptionFiltersTest {
    private static final String ALL = "All Subscriptions";
    private static final String CHANNEL = "Same channel name";
    private static final String LOAD = "Load more subscriptions";
    private static final String REFRESH = "Refresh Subscriptions";
    private static final String ALL_NEXT = "all-next";
    private static final String FIRST = "first-reload", SECOND = "second-reload";
    private static final String CHANNEL_NEXT = "channel-next";

    @Test public void remoteFiltersKeepIndependentPagesAndPlayerReturn() throws Exception {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var context = instrumentation.getTargetContext();
        var seed = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                .get(10, TimeUnit.SECONDS).active();
        var requests = new CopyOnWriteArrayList<String>();
        var played = new CopyOnWriteArrayList<String>();
        var player = new CountDownLatch(1);
        var openingChannel = new CountDownLatch(1);
        var releaseChannel = new CountDownLatch(1);
        var pending = new CountDownLatch(1);
        var cancelled = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        TvPlaybackActivity.resolverForTest = (id, attempt) -> {
            played.add(id);
            player.countDown();
            throw new IOException("Synthetic unavailable media");
        };
        TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
            case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
            case "/youtubei/v1/browse" -> {
                try {
                    var request = new JSONObject(body);
                    assertEquals("fixture-brand-route", headers.get("X-Goog-PageId"));
                    assertEquals("fixture-brand-route", request.getJSONObject("context").getJSONObject("user").getString("onBehalfOfUser"));
                    assertFalse(request.has("params"));
                    assertNotEquals(request.has("browseId"), request.has("continuation"));
                    String route = request.has("browseId") ? request.getString("browseId") : request.getString("continuation");
                    if ("default".equals(route)) yield reply(200, "{\"contents\":{\"sectionListRenderer\":{\"contents\":[]}}}");
                    requests.add(route);
                    yield switch (route) {
                        case "FEsubscriptions" -> catalog(requests.indexOf(route) != requests.lastIndexOf(route));
                        case FIRST -> {
                            if (java.util.Collections.frequency(requests, FIRST) == 3) {
                                yield page("first-body", video("fixture0108", "Fresh first channel upload"));
                            }
                            if (requests.indexOf(FIRST) != requests.lastIndexOf(FIRST)) yield reply(503, "{}");
                            openingChannel.countDown();
                            assertTrue(releaseChannel.await(15, TimeUnit.SECONDS));
                            yield page("first-body", video("fixture0102", "First channel upload") + "," + cursor(CHANNEL_NEXT));
                        }
                        case SECOND -> page("second-body", video("fixture0103", "Second channel upload"));
                        case ALL_NEXT -> page("all-body", video("fixture0104", "Another aggregate upload"));
                        case CHANNEL_NEXT -> {
                            if (requests.indexOf(CHANNEL_NEXT) == requests.lastIndexOf(CHANNEL_NEXT)) {
                                pending.countDown();
                                try { assertTrue(release.await(15, TimeUnit.SECONDS)); }
                                catch (InterruptedException ignored) {
                                    cancelled.countDown();
                                    assertTrue(release.await(10, TimeUnit.SECONDS));
                                }
                                yield page("first-body", video("fixture0199", "Retired channel upload"));
                            }
                            yield reply(200, """
                                    {"onResponseReceivedActions":[
                                      {"appendContinuationItemsAction":{"targetId":"second-body","continuationItems":[%s]}},
                                      {"appendContinuationItemsAction":{"targetId":"first-body","continuationItems":[%s,%s]}}
                                    ]}
                                    """.formatted(video("fixture0198", "Foreign channel upload"),
                                            video("fixture0105", "Another first channel upload"), cursor(FIRST)));
                        }
                        default -> throw new AssertionError("Unexpected route");
                    };
                } catch (org.json.JSONException error) { throw new AssertionError("Unexpected request shape"); }
            }
            default -> throw new AssertionError("Unexpected provider endpoint");
        };
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("fixture")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        var appearance = context.getSharedPreferences("appearance", android.content.Context.MODE_PRIVATE);
        String priorTheme = appearance.getString("theme", null);
        assertTrue(appearance.edit().putString("theme", "ember-yam").commit());
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await("No recommendations to show yet.", false);
            scenario.onActivity(activity -> assertTrue(find(activity.getWindow().getDecorView(), "Subscriptions", false).requestFocus()));
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            View first = await("Aggregate upload", false);
            move(KeyEvent.KEYCODE_DPAD_RIGHT, ALL);
            View second = await("Second aggregate tile", false);
            View third = await("Third aggregate tile", false);
            View allChoice = await(ALL, true);
            move(KeyEvent.KEYCODE_DPAD_UP, ALL);
            move(KeyEvent.KEYCODE_DPAD_LEFT, "Subscriptions");
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            assertSame(allChoice, await(ALL, true));
            scenario.onActivity(activity -> {
                var decor = activity.getWindow().getDecorView();
                for (String removed : new String[]{"Browse", "Subscriptions", "Latest uploads", REFRESH, "Subscribed Channels"}) {
                    assertFalse("Unexpected visible label: " + removed, hasVisibleText(decor, removed));
                }
                assertNull(find(decor, REFRESH, false));
                assertTrue(hasVisibleText(decor, ALL));
            });
            int[] channelWidths = new int[1];
            scenario.onActivity(activity -> channelWidths[0] = ((View) scrollParent(allChoice).getParent()).getLayoutParams().width);
            move(KeyEvent.KEYCODE_DPAD_RIGHT, "Aggregate upload");
            scenario.onActivity(activity -> {
                assertEquals("Hide the label but retain its accessible name", "", ((android.widget.TextView) allChoice).getText().toString());
                assertEquals(ALL, allChoice.getContentDescription().toString());
                assertTrue("The icon strip should give space back to the grid",
                        ((View) scrollParent(allChoice).getParent()).getLayoutParams().width < channelWidths[0]);
                assertFalse("Hide channel names while the grid has focus", hasVisibleText(activity.getWindow().getDecorView(), CHANNEL));
            });
            move(KeyEvent.KEYCODE_DPAD_RIGHT, "Second aggregate tile");
            key(KeyEvent.KEYCODE_DPAD_UP);
            assertSame(second, await("Second aggregate tile", true));
            move(KeyEvent.KEYCODE_DPAD_LEFT, "Aggregate upload");
            move(KeyEvent.KEYCODE_DPAD_LEFT, ALL);
            View railAll = await(ALL, true);
            scenario.onActivity(activity -> {
                assertEquals(ALL, ((android.widget.TextView) railAll).getText().toString());
                assertTrue("Restore channel names on returning to the list", hasVisibleText(activity.getWindow().getDecorView(), CHANNEL));
                assertTrue(railAll.isSelected());
                assertTrue("Channel choices must be beside the first tile", left(railAll) < left(first));
                assertTrue("Three videos must fit in the same row", left(first) < left(second) && left(second) < left(third));
                assertEquals(top(first), top(second));
                assertEquals(top(first), top(third));
                var tile = (ViewGroup) first.getParent();
                ViewGroup artwork = null;
                for (int i = 0; i < tile.getChildCount(); i++) {
                    var child = tile.getChildAt(i);
                    if (child instanceof ViewGroup thumbnail) artwork = thumbnail;
                    if (child != first) assertFalse("The video is the card’s only focus stop", child.isFocusable());
                }
                assertNotNull("Each tile must have artwork", artwork);
                assertTrue("Artwork occupies the upper part of the tile", artwork.getWidth() > artwork.getHeight()
                        && artwork.getBottom() < tile.getHeight());
                var badge = (android.widget.TextView) artwork.getChildAt(1);
                assertEquals("10:18", badge.getText().toString());
                assertTrue(badge.getLeft() > 0 && badge.getTop() > 0);
                assertEquals(artwork.getWidth() - badge.getRight(), artwork.getHeight() - badge.getBottom());
                assertEquals(View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS, artwork.getImportantForAccessibility());
                assertTrue(first.getContentDescription().toString().endsWith(", 10:18"));
                assertFalse(((android.widget.TextView) first).getText().toString().contains("10:18"));
                var secondThumbnail = (ViewGroup) ((ViewGroup) second.getParent()).getChildAt(1);
                assertEquals("No badge without a duration", 1, secondThumbnail.getChildCount());
                var byline = (android.widget.TextView) tile.getChildAt(2);
                assertEquals("Fixture publisher · 3 days ago", byline.getText().toString());
                assertTrue(byline.getTop() >= artwork.getBottom());
            });
            move(KeyEvent.KEYCODE_DPAD_DOWN, CHANNEL);
            View directChoice = await(CHANNEL, true);
            scenario.onActivity(activity -> {
                var rail = find(activity.getWindow().getDecorView(), "Subscriptions", false);
                assertRailBackground(rail, allChoice);
                assertRailBackground(rail, directChoice);
            });
            move(KeyEvent.KEYCODE_DPAD_LEFT, "Subscriptions");
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            assertSame("Returning from the side rail should restore the browsed channel", directChoice, await(CHANNEL, true));
            scenario.onActivity(activity -> assertFalse("Moving focus must not select the channel", directChoice.isSelected()));
            scenario.onActivity(activity -> {
                var image = (ImageView) ((ViewGroup) directChoice.getParent()).getChildAt(1);
                assertTrue(image.getWidth() > 0 && image.getRight() < directChoice.getPaddingStart());
                assertNotNull(image.getBackground());
            });
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue(openingChannel.await(5, TimeUnit.SECONDS));
            var borderFrame = new AtomicReference<android.graphics.Bitmap>();
            scenario.onActivity(activity -> {
                var decor = activity.getWindow().getDecorView();
                assertFalse(hasVisibleText(decor, "Loading subscriptions…"));
                assertNotNull("Previous videos remain visible while the channel loads", find(decor, "Aggregate upload", false));
                assertNotNull("Only the pending channel gets a loading border", directChoice.getForeground());
                assertNull(railAll.getForeground());
                assertTrue(directChoice.hasFocus());
                borderFrame.set(drawBorder(directChoice));
                assertTrue("Loading highlight must use the Ember Yam accent", containsColor(borderFrame.get(), 0xffffc19c));
                if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                    assertTrue("Loading track must use the Ember Yam border", containsColor(borderFrame.get(), 0xff574354));
                }
            });
            android.os.SystemClock.sleep(180);
            scenario.onActivity(activity -> {
                var nextFrame = drawBorder(directChoice);
                assertEquals(!android.animation.ValueAnimator.areAnimatorsEnabled(), borderFrame.get().sameAs(nextFrame));
                borderFrame.get().recycle();
                nextFrame.recycle();
            });
            releaseChannel.countDown();
            await("First channel upload", false);
            assertSame("Direct selection must keep focus on the channel", directChoice, await(CHANNEL, true));
            scenario.onActivity(activity -> {
                assertTrue(directChoice.isSelected());
                assertNull("The border stops when videos are ready", directChoice.getForeground());
            });
            absent("Aggregate upload", "Second channel upload");
            move(KeyEvent.KEYCODE_DPAD_RIGHT, "First channel upload");
            move(KeyEvent.KEYCODE_DPAD_LEFT, CHANNEL);
            assertEquals("Focus navigation must not reload the visible grid", List.of("FEsubscriptions", FIRST), requests);
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("Couldn’t refresh subscriptions.", false);
            scenario.onActivity(activity -> assertNull(directChoice.getForeground()));
            await("First channel upload", false);
            move(KeyEvent.KEYCODE_DPAD_RIGHT, "First channel upload");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            assertTrue(pending.await(5, TimeUnit.SECONDS));
            move(KeyEvent.KEYCODE_DPAD_LEFT, CHANNEL);
            choose(1, CHANNEL);
            await("Second channel upload", false);
            assertTrue("Changing filters must cancel the old read", cancelled.await(5, TimeUnit.SECONDS));
            release.countDown();
            absent("Retired channel upload", "First channel upload", LOAD);
            choose(-2, ALL);
            await("Aggregate upload", false);
            move(KeyEvent.KEYCODE_DPAD_RIGHT, "Aggregate upload");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            View appended = await("Another aggregate upload", true);
            activateCard(scenario, appended);
            assertTrue("Aggregate card did not reach the playback resolver", player.await(5, TimeUnit.SECONDS));
            await("Retry playback", true);
            key(KeyEvent.KEYCODE_BACK);
            assertSame(appended, await("Another aggregate upload", true));
            move(KeyEvent.KEYCODE_DPAD_LEFT, ALL);
            move(KeyEvent.KEYCODE_DPAD_LEFT, "Subscriptions");
            move(KeyEvent.KEYCODE_DPAD_RIGHT, ALL);
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            assertSame("Returning to the grid should restore the card on the second row", appended,
                    await("Another aggregate upload", true));
            move(KeyEvent.KEYCODE_DPAD_UP, "Aggregate upload");
            move(KeyEvent.KEYCODE_DPAD_LEFT, ALL);
            choose(1, CHANNEL);
            await("First channel upload", false);
            move(KeyEvent.KEYCODE_DPAD_RIGHT, "First channel upload");
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            View channelAppended = await("Another first channel upload", true);
            absent("Retired channel upload", "Another aggregate upload", "Second channel upload", "Foreign channel upload", LOAD);
            activateCard(scenario, channelAppended);
            await("Retry playback", true);
            key(KeyEvent.KEYCODE_BACK);
            assertSame(channelAppended, await("Another first channel upload", true));
            assertEquals(List.of("fixture0104", "fixture0105"), played);

            move(KeyEvent.KEYCODE_DPAD_LEFT, "First channel upload");
            move(KeyEvent.KEYCODE_DPAD_LEFT, CHANNEL);
            choose(-1, ALL);
            move(KeyEvent.KEYCODE_DPAD_LEFT, "Subscriptions");
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            await("Refreshed aggregate upload", false);
            await("Subscriptions", true);
            move(KeyEvent.KEYCODE_DPAD_RIGHT, ALL);
            choose(2, CHANNEL);
            await("Another first channel upload", false);
            absent("Second channel upload", "Refreshed aggregate upload", LOAD);
            assertEquals(List.of("FEsubscriptions", FIRST, FIRST, CHANNEL_NEXT, SECOND, ALL_NEXT, CHANNEL_NEXT, "FEsubscriptions"), requests);
            View activeChannel = await(CHANNEL, true);
            key(KeyEvent.KEYCODE_ENTER);
            await("Fresh first channel upload", false);
            assertSame("Refreshing must keep focus on the active channel", activeChannel, await(CHANNEL, true));
            absent("Another first channel upload", "First channel upload");
            assertEquals(3, java.util.Collections.frequency(requests, FIRST));
        } finally {
            appearance.edit().putString("theme", priorTheme).commit();
            releaseChannel.countDown();
            release.countDown();
            TvPlaybackActivity.resolverForTest = null;
            TvAccounts.transportForTest = null;
            VideoThumbnails.httpForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get(10, TimeUnit.SECONDS);
        }
    }

    @Test public void channelListAndVideoGridScrollIndependently() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var seed = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", new TvAccountsTest.Fixture());
        var selected = TvAccounts.WORKER.submit(() -> seed.choose(seed.profiles(seed.approve(seed.begin())), 0))
                .get(10, TimeUnit.SECONDS).active();
        var videos = new java.util.ArrayList<String>();
        var channels = new java.util.ArrayList<String>();
        for (int i = 10; i <= 33; i++) {
            videos.add(video("fixture02" + i, "Grid video " + i));
            channels.add(tab("Channel " + i, "channel-" + i));
        }
        videos.add(cursor(ALL_NEXT));
        var continued = new java.util.concurrent.atomic.AtomicInteger();
        var openingCatalog = new CountDownLatch(1);
        var releaseCatalog = new CountDownLatch(1);
        TvAccounts.transportForTest = (uri, headers, body, limit) -> switch (uri.getPath()) {
            case "/tv" -> reply(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>");
            case "/s/tv/fixture/base.js" -> reply(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            case "/o/oauth2/token" -> reply(200, "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}");
            case "/youtubei/v1/browse" -> {
                if (body.contains(ALL_NEXT)) {
                    continued.incrementAndGet();
                    yield page("all-body", video("fixture0234", "Grid video 34"));
                }
                if (body.contains("FEsubscriptions")) {
                    openingCatalog.countDown();
                    assertTrue(releaseCatalog.await(15, TimeUnit.SECONDS));
                    yield catalog(String.join(",", videos), String.join(",", channels));
                }
                yield reply(200, "{\"contents\":{\"sectionListRenderer\":{\"contents\":[]}}}");
            }
            default -> throw new AssertionError("Unexpected provider endpoint");
        };
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            await("No recommendations to show yet.", false);
            scenario.onActivity(activity -> assertTrue(find(activity.getWindow().getDecorView(), "Subscriptions", false).requestFocus()));
            key(KeyEvent.KEYCODE_DPAD_CENTER);
            assertTrue(openingCatalog.await(5, TimeUnit.SECONDS));
            scenario.onActivity(activity -> {
                var decor = activity.getWindow().getDecorView();
                assertNull("All Subscriptions must wait for the channel catalog", find(decor, ALL, false));
                assertNull(find(decor, "Channel 10", false));
                assertTrue(find(decor, "Subscriptions", false).hasFocus());
            });
            releaseCatalog.countDown();
            View firstVideo = await("Grid video 10", false);
            await("Subscriptions", true);
            move(KeyEvent.KEYCODE_DPAD_RIGHT, ALL);
            View all = await(ALL, true);
            int[] positions = new int[3];
            scenario.onActivity(activity -> {
                positions[0] = top(all);
                positions[1] = top(firstVideo);
            });
            move(KeyEvent.KEYCODE_DPAD_RIGHT, "Grid video 10");
            for (int i = 13; i <= 31; i += 3) move(KeyEvent.KEYCODE_DPAD_DOWN, "Grid video " + i);
            View lastVideo = await("Grid video 31", true);
            SystemClock.sleep(400); // Native smooth scroll continues after the focus change.
            scenario.onActivity(activity -> {
                assertTrue("The video grid must scroll", top(firstVideo) < positions[1]);
                assertEquals("Scrolling the video grid must not move the channels", positions[0], top(all));
            });
            move(KeyEvent.KEYCODE_DPAD_LEFT, ALL);
            InstrumentationRegistry.getInstrumentation().waitForIdleSync();
            scenario.onActivity(activity -> positions[2] = top(firstVideo));
            for (int i = 10; i <= 30; i++) move(KeyEvent.KEYCODE_DPAD_DOWN, "Channel " + i);
            SystemClock.sleep(400);
            scenario.onActivity(activity -> {
                var pane = scrollParent(all);
                var focused = activity.getCurrentFocus();
                assertTrue("The channel list must scroll: start=" + positions[0] + ", all=" + top(all)
                        + ", focused=" + top(focused) + ", pane=" + top(pane) + "+" + pane.getHeight()
                        + ", offset=" + pane.getScrollY() + ", content=" + pane.getChildAt(0).getHeight(), top(all) < positions[0]);
                assertEquals("Scrolling the channels must not move the grid", positions[2], top(firstVideo));
            });
            key(KeyEvent.KEYCODE_DPAD_RIGHT);
            assertSame(lastVideo, await("Grid video 31", true));
            assertEquals("Reaching the last row must not page", 0, continued.get());
            key(KeyEvent.KEYCODE_DPAD_DOWN);
            await("Grid video 34", true);
            assertEquals(1, continued.get());
        } finally {
            releaseCatalog.countDown();
            TvAccounts.transportForTest = null;
            TvAccounts.WORKER.submit(() -> seed.signOut(selected.id())).get(10, TimeUnit.SECONDS);
        }
    }

    private static android.widget.ScrollView scrollParent(View view) {
        for (var parent = view.getParent(); parent != null; parent = parent.getParent()) {
            if (parent instanceof android.widget.ScrollView pane) return pane;
        }
        throw new AssertionError("Missing scroll pane");
    }

    private static TvYouTubeAuth.Reply catalog(boolean refreshed) {
        return catalog(video("fixture0101", refreshed ? "Refreshed aggregate upload" : "Aggregate upload")
                + "," + video("fixture0106", "Second aggregate tile") + "," + video("fixture0107", "Third aggregate tile")
                + "," + cursor(ALL_NEXT), tab(refreshed ? SECOND : FIRST) + "," + tab(refreshed ? FIRST : SECOND));
    }

    private static TvYouTubeAuth.Reply catalog(String videos, String channels) {
        return reply(200, """
                {"contents":{"tvBrowseRenderer":{"content":{"tvSecondaryNavRenderer":{"sections":[
                  {"tvSecondaryNavSectionRenderer":{"tabs":[
                    {"tabRenderer":{"title":"All","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions"}},
                      "content":{"tvSurfaceContentRenderer":{"content":{"gridRenderer":{"targetId":"all-body","items":[%s]}}}}}},
                    %s
                  ]}}
                ]}}}}}
                """.formatted(videos, channels));
    }

    private static String tab(String reload) {
        return tab(CHANNEL, reload);
    }

    private static String tab(String label, String reload) {
        return """
                {"tabRenderer":{"title":"%s","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions","params":"params-for-%s"}},
                  "content":{"tvSurfaceContentRenderer":{"continuation":{"reloadContinuationData":{"continuation":"%s"}}}}}}
                """.formatted(label, reload, reload);
    }

    private static TvYouTubeAuth.Reply page(String target, String rows) {
        return reply(200, """
                {"onResponseReceivedActions":[{"appendContinuationItemsAction":{"targetId":"%s","continuationItems":[%s]}}]}
                """.formatted(target, rows));
    }

    private static String video(String id, String title) {
        String duration = "fixture0101".equals(id) ? ",\"lengthText\":{\"simpleText\":\"10:18\"},"
                + "\"shortBylineText\":\"Fixture publisher\",\"publishedTimeText\":\"3 days ago\"" : "";
        return "{\"videoRenderer\":{\"videoId\":\"" + id + "\",\"title\":\"" + title + "\"" + duration + "}}";
    }

    private static String cursor(String token) {
        return "{\"continuationItemRenderer\":{\"continuationEndpoint\":{\"continuationCommand\":{\"token\":\"" + token + "\"}}}}";
    }

    private static TvYouTubeAuth.Reply reply(int status, String body) { return new TvYouTubeAuth.Reply(status, body); }
    private static void key(int code) { InstrumentationRegistry.getInstrumentation().sendKeyDownUpSync(code); }

    private static boolean hasVisibleText(View root, String label) {
        if (!root.isShown()) return false;
        if (root instanceof android.widget.TextView text && label.contentEquals(text.getText())) return true;
        if (root instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            if (hasVisibleText(group.getChildAt(i), label)) return true;
        }
        return false;
    }

    private static int left(View view) { int[] xy = new int[2]; view.getLocationOnScreen(xy); return xy[0]; }
    private static int top(View view) { int[] xy = new int[2]; view.getLocationOnScreen(xy); return xy[1]; }

    private static void activateCard(ActivityScenario<LivingRoomActivity> scenario, View card) {
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        long down = SystemClock.uptimeMillis();
        assertTrue("D-pad Center down was not injected", automation.injectInputEvent(center(down, KeyEvent.ACTION_DOWN), true));
        try {
            scenario.onActivity(activity -> assertTrue("D-pad Center down did not press the exact card",
                    card.isPressed() && card.isFocused() && card.hasWindowFocus()));
        } finally {
            assertTrue("D-pad Center up was not injected", automation.injectInputEvent(center(down, KeyEvent.ACTION_UP), true));
        }
    }

    private static KeyEvent center(long down, int action) {
        return new KeyEvent(down, SystemClock.uptimeMillis(), action, KeyEvent.KEYCODE_DPAD_CENTER, 0, 0,
                KeyCharacterMap.VIRTUAL_KEYBOARD, 0, 0, InputDevice.SOURCE_DPAD);
    }

    private static void move(int code, String label) { key(code); await(label, true); }

    private static boolean containsColor(android.graphics.Bitmap bitmap, int color) {
        for (int y = 0; y < bitmap.getHeight(); y++) for (int x = 0; x < bitmap.getWidth(); x++) {
            if (bitmap.getPixel(x, y) == color) return true;
        }
        return false;
    }

    private static void assertRailBackground(View rail, View choice) {
        int selected = android.R.attr.state_selected;
        int focused = android.R.attr.state_focused;
        for (int[] state : new int[][]{ {}, {selected}, {focused}, {selected, focused} }) {
            var expected = drawBackground(rail, state);
            var actual = drawBackground(choice, state);
            try {
                assertTrue("Channel background must match the rail for " + java.util.Arrays.toString(state), expected.sameAs(actual));
            } finally {
                expected.recycle();
                actual.recycle();
            }
        }
    }

    private static android.graphics.Bitmap drawBackground(View view, int[] state) {
        var drawable = view.getBackground().getConstantState().newDrawable(view.getResources()).mutate();
        drawable.setState(state);
        var frame = android.graphics.Bitmap.createBitmap(120, 84, android.graphics.Bitmap.Config.ARGB_8888);
        drawable.setBounds(0, 0, frame.getWidth(), frame.getHeight());
        drawable.draw(new android.graphics.Canvas(frame));
        return frame;
    }

    private static android.graphics.Bitmap drawBorder(View choice) {
        var bitmap = android.graphics.Bitmap.createBitmap(choice.getWidth(), choice.getHeight(),
                android.graphics.Bitmap.Config.ARGB_8888);
        choice.getForeground().draw(new android.graphics.Canvas(bitmap));
        return bitmap;
    }

    private static void choose(int steps, String to) {
        for (int i = 0; i < Math.abs(steps); i++) key(steps < 0 ? KeyEvent.KEYCODE_DPAD_UP : KeyEvent.KEYCODE_DPAD_DOWN);
        key(KeyEvent.KEYCODE_DPAD_CENTER);
        await(to, true);
    }

    private static View await(String label, boolean focus) {
        long deadline = SystemClock.elapsedRealtime() + 6_000;
        do {
            View found = visible(label, focus);
            if (found != null) return found;
            SystemClock.sleep(60);
        } while (SystemClock.elapsedRealtime() < deadline);
        throw new AssertionError("Missing " + (focus ? "focused " : "visible ") + label);
    }

    private static void absent(String... labels) {
        for (String label : labels) assertNull(label, visible(label, false));
    }

    private static View visible(String label, boolean focus) {
        View[] result = {null};
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            for (View root : WindowInspector.getGlobalWindowViews()) {
                if (!root.hasWindowFocus()) continue;
                result[0] = find(root, label, focus);
                if (result[0] != null) break;
            }
        });
        return result[0];
    }

    private static View find(View view, String label, boolean focus) {
        if (!view.isShown()) return null;
        if ((!focus || view.isFocused()) && (label.equals(view.getContentDescription())
                || view instanceof TextView text && label.contentEquals(text.getText()))) return view;
        if (view instanceof ViewGroup group) for (int i = 0; i < group.getChildCount(); i++) {
            View result = find(group.getChildAt(i), label, focus);
            if (result != null) return result;
        }
        return null;
    }
}
