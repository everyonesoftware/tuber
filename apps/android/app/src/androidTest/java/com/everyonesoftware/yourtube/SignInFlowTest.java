package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.content.ClipData;
import android.content.ClipboardManager;
import android.graphics.Bitmap;
import android.os.SystemClock;
import android.text.Selection;
import android.text.Spannable;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.TextView;
import androidx.media3.common.util.UnstableApi;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.ByteArrayOutputStream;
import java.net.URI;
import java.util.List;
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

import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
@UnstableApi
public final class SignInFlowTest {
    @Test public void activationAndHistoryAllowScreenshots() throws Exception {
        Fake provider = new Fake(false);
        provider.singleIdentity = true;
        withFixture(provider, store -> {
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "signin");
                await(scenario, "SAMPLE");
                assertCaptureAllowed(scenario, "Activation code");
                tap(scenario, "browser");
                returnFromBrowser(scenario);
                await(scenario, "Recommended");
                tap(scenario, "tab:History");
                await(scenario, "Brand history");
                assertCaptureAllowed(scenario, "History");
            }
        });
    }

    private static void assertCaptureAllowed(ActivityScenario<MainActivity> scenario, String screen) {
        scenario.onActivity(activity -> assertEquals(screen + " must allow screenshots", 0,
                activity.getWindow().getAttributes().flags & WindowManager.LayoutParams.FLAG_SECURE));
    }

    @Test public void manualApprovalRemainsAvailableWithoutBrowserReturnSignal() throws Exception {
        Fake provider = new Fake(false);
        withFixture(provider, store -> {
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "signin");
                waitFor(scenario, activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    View browser = root.findViewWithTag("browser");
                    if (browser == null) return false;
                    View code = root.findViewWithTag("connectCode");
                    assertTrue(browser.performClick());
                    assertFalse("No manual action during browser launch", visible(root, "Check approval"));
                    assertSame("Browser launch keeps the same code view", code, root.findViewWithTag("connectCode"));
                    return true;
                }, "unchanged browser handoff");
                assertFalse("Opening the browser must not poll", provider.started.await(500, TimeUnit.MILLISECONDS));
                scenario.onActivity(SignInFlowTest::assertNoManualApproval);
                assertEquals(0, provider.polls.get());
                assertNull(store.load());
                scenario.recreate();
                tap(scenario, "checkApproval");
                await(scenario, "Choose an identity");
                assertEquals(1, provider.registrations.get());
                assertEquals(1, provider.polls.get());
            }
        });
    }

    @Test public void browserFocusReturnChecksSameRegistrationOnce() throws Exception {
        Fake provider = new Fake(true);
        withFixture(provider, store -> {
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "signin");
                tap(scenario, "browser");
                scenario.onActivity(activity -> {
                    activity.onWindowFocusChanged(true);
                    activity.onWindowFocusChanged(false);
                    assertNoManualApproval(activity);
                });
                assertFalse("Do not poll before browser return", provider.started.await(250, TimeUnit.MILLISECONDS));
                scenario.onActivity(activity -> activity.onWindowFocusChanged(true));
                assertTrue("Check after browser return", provider.started.await(5, TimeUnit.SECONDS));
                scenario.onActivity(activity -> {
                    assertNoManualApproval(activity);
                    activity.onWindowFocusChanged(false);
                    activity.onWindowFocusChanged(true);
                });
                provider.release.countDown();
                await(scenario, "Choose an identity");
                assertEquals(1, provider.registrations.get());
                assertEquals(1, provider.polls.get());
            }
        });
    }

    @Test public void automaticApprovalFailureOffersManualCheckOfTheSameCode() throws Exception {
        Fake provider = new Fake(false);
        provider.failFirstPoll = true;
        withFixture(provider, store -> {
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "signin");
                tap(scenario, "browser");
                scenario.onActivity(SignInFlowTest::assertNoManualApproval);
                returnFromBrowser(scenario);
                await(scenario, "Check approval");
                await(scenario, "Couldn’t confirm approval with YouTube (YT-APPROVAL-READ). No account was connected in Tuber.");
                assertNull(store.load());
                tap(scenario, "checkApproval");
                await(scenario, "Choose an identity");
                assertEquals(1, provider.registrations.get());
                assertEquals(2, provider.polls.get());
            }
        });
    }

    private static void assertNoManualApproval(MainActivity activity) {
        assertFalse(visible(activity.findViewById(android.R.id.content), "Check approval"));
    }

    private static void returnFromBrowser(ActivityScenario<MainActivity> scenario) {
        scenario.onActivity(activity -> {
            activity.onWindowFocusChanged(false);
            activity.onWindowFocusChanged(true);
        });
    }

    @Test public void oneReturnedIdentityOpensHomeAndPersistsSelection() throws Exception {
        Fake provider = new Fake(false);
        provider.singleIdentity = true;
        withFixture(provider, store -> {
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "tab:History");
                scenario.onActivity(activity -> {
                    activity.openSource(PlaybackTest.fixture(), true);
                    activity.getOnBackPressedDispatcher().onBackPressed();
                });
                tap(scenario, "signin");
                scenario.onActivity(activity -> {
                    androidx.media3.ui.PlayerView stage = activity.findViewById(R.id.player);
                    assertNull(stage.getPlayer());
                });
                tap(scenario, "browser");
                returnFromBrowser(scenario);
                await(scenario, "Recommended");
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(R.id.root);
                    assertTrue(root.findViewWithTag("tab:Home").isSelected());
                    assertFalse(root.findViewWithTag("historySearch").isShown());
                });
                assertEquals(0, provider.historyReads.get());
                var saved = store.load();
                assertTrue(saved.hasSelection());
                assertEquals("brand-page", saved.pageId());
            }
            try (ActivityScenario<MainActivity> reopened = ActivityScenario.launch(MainActivity.class)) {
                await(reopened, "Recommended");
                assertEquals(1, provider.registrations.get());
                assertEquals(1, provider.polls.get());
                assertEquals(1, provider.refreshes.get());
            }
        });
    }

    @Test public void approvalConnectionFailureIsDistinguishedFromOtherSignInStages() throws Exception {
        Fake provider = new Fake(false);
        provider.failFirstPoll = true;
        withFixture(provider, store -> {
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "signin");
                tap(scenario, "browser");
                scenario.recreate();
                tap(scenario, "checkApproval");
                await(scenario, "Couldn’t confirm approval with YouTube (YT-APPROVAL-READ). No account was connected in Tuber.");
                assertNull(store.load());
                tap(scenario, "retry");
                await(scenario, "SAMPLE");
                assertEquals(2, provider.registrations.get());
                assertEquals(1, provider.polls.get());
                assertEquals(0, provider.accountReads.get());
            }
        });
    }

    @Test public void identityConnectionFailureRetriesWithoutAnotherCode() throws Exception {
        Fake provider = new Fake(false);
        provider.failFirstIdentityRead = true;
        withFixture(provider, store -> {
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "signin");
                tap(scenario, "browser");
                returnFromBrowser(scenario);
                await(scenario, "Tuber couldn’t load your YouTube identities (YT-IDENTITIES). Try again to reload them.");
                assertNull(store.load());
                tap(scenario, "retry");
                await(scenario, "Choose an identity");
                assertEquals(1, provider.registrations.get());
                assertEquals(1, provider.polls.get());
                assertEquals(2, provider.accountReads.get());
            }
        });
    }

    @Test public void copiesOnlyTheVisibleUserCodeOnExplicitRequest() throws Exception {
        withFixture(new Fake(false), store -> {
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                waitFor(scenario, MainActivity::hasWindowFocus, "foreground clipboard access");
                scenario.onActivity(activity -> activity.getSystemService(ClipboardManager.class)
                        .setPrimaryClip(ClipData.newPlainText("Test", "unchanged")));
                tap(scenario, "signin");
                await(scenario, "SAMPLE");
                var stale = new AtomicReference<View>();
                scenario.onActivity(activity -> {
                    var clipboard = activity.getSystemService(ClipboardManager.class);
                    assertEquals("unchanged", clipboard.getPrimaryClip().getItemAt(0).getText().toString());
                    View root = activity.findViewById(android.R.id.content);
                    TextView code = root.findViewWithTag("connectCode");
                    assertNotNull("Selectable code view", code);
                    assertTrue(code.isTextSelectable());
                    assertSame("Code selection must not invoke a classifier",
                            android.view.textclassifier.TextClassifier.NO_OP, code.getTextClassifier());
                    Selection.setSelection((Spannable) code.getText(), 1, 4);
                    long now = SystemClock.uptimeMillis();
                    float x = code.getWidth() / 2f, y = code.getHeight() / 2f;
                    var down = MotionEvent.obtain(now, now, MotionEvent.ACTION_DOWN, x, y, 0);
                    var up = MotionEvent.obtain(now, now, MotionEvent.ACTION_UP, x, y, 0);
                    try {
                        code.onTouchEvent(down);
                        assertTrue("Consume a long press on an existing selection without dragging it", code.performLongClick());
                        code.onTouchEvent(up);
                    } finally {
                        down.recycle();
                        up.recycle();
                    }
                    assertEquals(1, code.getSelectionStart());
                    assertEquals(4, code.getSelectionEnd());
                    assertTrue(code.onTextContextMenuItem(android.R.id.copy));
                    assertSensitiveClip(clipboard, "AMP");
                    stale.set(root.findViewWithTag("copyConnectCode"));
                    assertTrue("Copy is an inline icon button", stale.get() instanceof android.widget.ImageButton);
                    assertSame("The copy target belongs inside the code box", code.getParent(), stale.get().getParent());
                });
                scenario.onActivity(activity -> {
                    var button = (android.widget.ImageButton) stale.get();
                    assertEquals("Copy code", button.getContentDescription());
                    assertEquals("Copy code", button.getTooltipText());
                    assertTrue(button.getWidth() >= Math.round(48 * activity.getResources().getDisplayMetrics().density));
                    var glyphs = (android.graphics.drawable.LayerDrawable) button.getDrawable();
                    assertEquals(0, glyphs.getDrawable(0).getAlpha());
                    assertEquals(255, glyphs.getDrawable(1).getAlpha());
                    assertEquals(0, glyphs.getDrawable(2).getAlpha());
                    var before = new int[2];
                    button.getLocationOnScreen(before);
                    assertTrue(button.performClick());
                    assertSensitiveClip(activity.getSystemService(ClipboardManager.class), "SAMPLE");
                    assertEquals(255, glyphs.getDrawable(0).getAlpha());
                    assertEquals(0, glyphs.getDrawable(1).getAlpha());
                    assertEquals(255, glyphs.getDrawable(2).getAlpha());
                    var after = new int[2];
                    button.getLocationOnScreen(after);
                    assertArrayEquals(before, after);
                });
                if (android.animation.ValueAnimator.areAnimatorsEnabled()) {
                    waitFor(scenario, activity -> {
                        var glyphs = (android.graphics.drawable.LayerDrawable) ((android.widget.ImageButton) stale.get()).getDrawable();
                        int copyAlpha = glyphs.getDrawable(1).getAlpha();
                        return copyAlpha > 0 && copyAlpha < 255 && glyphs.getDrawable(2).getAlpha() == 255 - copyAlpha
                                && glyphs.getDrawable(0).getAlpha() == 255 - copyAlpha;
                    }, "both glyphs and the plate during the crossfade");
                }
                waitFor(scenario, activity -> {
                    var button = (android.widget.ImageButton) stale.get();
                    var glyphs = (android.graphics.drawable.LayerDrawable) button.getDrawable();
                    return glyphs.getDrawable(1).getAlpha() == 255 && glyphs.getDrawable(2).getAlpha() == 0;
                }, "copy glyph restored after its checkmark");
                tap(scenario, "cancel");
                scenario.onActivity(activity -> {
                    var clipboard = activity.getSystemService(ClipboardManager.class);
                    clipboard.setPrimaryClip(ClipData.newPlainText("Test", "replacement"));
                    stale.get().performClick();
                    assertEquals("replacement", clipboard.getPrimaryClip().getItemAt(0).getText().toString());
                    var glyphs = (android.graphics.drawable.LayerDrawable) ((android.widget.ImageButton) stale.get()).getDrawable();
                    assertEquals(0, glyphs.getDrawable(2).getAlpha());
                });
            }
        });
    }

    private static void assertSensitiveClip(ClipboardManager clipboard, String expected) {
        var clip = clipboard.getPrimaryClip();
        assertNotNull(clip);
        assertEquals(1, clip.getItemCount());
        assertEquals(expected, clip.getItemAt(0).getText().toString());
        assertTrue(clip.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));
    }

    @Test public void launcherDoesNotCreateAnIndependentSignedInTask() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var activity = context.getPackageManager().getActivityInfo(new android.content.ComponentName(context, MainActivity.class), 0);
        assertEquals(android.content.pm.ActivityInfo.LAUNCH_SINGLE_TASK, activity.launchMode);
        assertEquals(android.content.pm.ActivityInfo.DOCUMENT_LAUNCH_NEVER, activity.documentLaunchMode);
    }

    @Test public void storageRetrySavesRotatedCredentialWithoutRefreshingOldOneAgain() throws Exception {
        Fake provider = new Fake(false);
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        java.io.File blocked = new java.io.File(context.getNoBackupFilesDir(), "youtube-sign-in/login.new");
        java.io.File obstruction = new java.io.File(blocked, "obstruction");
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("old-fixture", true, "brand-page"));
            assertTrue(blocked.mkdir());
            assertTrue(obstruction.createNewFile());
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "Couldn’t access saved sign-in on this phone.");
                assertTrue(obstruction.delete());
                assertTrue(blocked.delete());
                tap(scenario, "retry");
                await(scenario, "Recommended");
                assertEquals(1, provider.refreshes.get());
                assertEquals("refresh-fixture", store.load().refreshToken());
                assertEquals("brand-page", store.load().pageId());
            } finally {
                obstruction.delete();
                blocked.delete();
            }
        });
    }

    @Test public void closingDuringRotationDoesNotLoseReplacementToken() throws Exception {
        Fake provider = new Fake(false);
        provider.holdRotation = true;
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("old-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> ignored = ActivityScenario.launch(MainActivity.class)) {
                assertTrue(provider.started.await(8, TimeUnit.SECONDS));
            } finally {
                provider.release.countDown();
            }
            try (ActivityScenario<MainActivity> reopened = ActivityScenario.launch(MainActivity.class)) {
                await(reopened, "Recommended");
                assertEquals(1, provider.oldTokenRequests.get());
                assertEquals("refresh-fixture", store.load().refreshToken());
            }
        });
    }

    @Test public void backKeepsFailedSignOutVisibleUntilItCanBeRetried() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var pending = new java.io.File(context.getNoBackupFilesDir(), "youtube-sign-in/login.new");
        var obstruction = new java.io.File(pending, "obstruction");
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "Recommended");
                assertTrue(pending.mkdir());
                try {
                    assertTrue(obstruction.createNewFile());
                    tap(scenario, "settings");
                    tap(scenario, "signout");
                    waitFor(scenario, activity -> signInModel(activity).retry == SignInModel.Retry.SIGN_OUT,
                            "sign-out recovery is shown");
                    scenario.onActivity(activity -> {
                        activity.getOnBackPressedDispatcher().onBackPressed();
                        assertFalse("Back must not discard incomplete sign-out", activity.isFinishing());
                        assertEquals(SignInModel.Retry.SIGN_OUT, signInModel(activity).retry);
                    });
                } finally {
                    obstruction.delete();
                    pending.delete();
                }
                tap(scenario, "retry");
                await(scenario, "Connect your YouTube account");
                assertNull(store.load());
            }
        });
    }

    @Test public void handoffSelectsBrandReadsHistoryRestoresAndSignsOut() throws Exception {
        Fake provider = new Fake(false);
        withFixture(provider, store -> {
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "signin");
                assertEquals(0, provider.polls.get());
                tap(scenario, "browser");
                returnFromBrowser(scenario);
                tap(scenario, "identity1");
                await(scenario, "Recommended");
                tap(scenario, "tab:History");
                await(scenario, "Brand history");
                assertEquals("brand-page", provider.historyIdentity);
                assertEquals(1, provider.polls.get());
                scenario.recreate();
                await(scenario, "Brand history");
            }
            try (ActivityScenario<MainActivity> reopened = ActivityScenario.launch(MainActivity.class)) {
                await(reopened, "Recommended");
                assertEquals(1, provider.refreshes.get());
                tap(reopened, "settings");
                tap(reopened, "signout");
                await(reopened, "Connect your YouTube account");
                assertNull(store.load());
            }
        });
    }

    @Test public void cancelRejectsAnOldApprovalThatIgnoresInterrupt() throws Exception {
        Fake provider = new Fake(true);
        withFixture(provider, store -> {
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "signin");
                tap(scenario, "browser");
                returnFromBrowser(scenario);
                assertTrue(provider.started.await(5, TimeUnit.SECONDS));
                tap(scenario, "cancel");
                provider.release.countDown();
                assertTrue(provider.returning.await(5, TimeUnit.SECONDS));
                await(scenario, "Connect your YouTube account");
                assertEquals(0, provider.accountReads.get());
                assertNull(store.load());
            }
        });
    }

    @Test public void deniedBrandHistoryKeepsSignInAndAllowsSwitchToOwner() throws Exception {
        Fake provider = new Fake(false);
        provider.denyBrand = true;
        withFixture(provider, store -> {
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "signin");
                tap(scenario, "browser");
                returnFromBrowser(scenario);
                tap(scenario, "identity1");
                await(scenario, "Recommended");
                tap(scenario, "tab:History");
                await(scenario, "YouTube did not allow access to this identity’s History.");
                assertEquals("brand-page", store.load().pageId());
                tap(scenario, "settings");
                tap(scenario, "switch");
                tap(scenario, "identity0");
                tap(scenario, "tab:History");
                await(scenario, "Owner history");
                assertTrue(store.load().hasSelection());
                assertNull(store.load().pageId());
                assertEquals(1, provider.polls.get());
            }
        });
    }

    @Test public void homeShowsRecommendationsInsteadOfHistory() throws Exception {
        Fake provider = new Fake(false);
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            var opened = new AtomicReference<URI>();
            MainActivity.browserForTest = opened::set;
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "Recommended");
                int[] homeWidth = {0};
                await(scenario, "Shorts");
                assertEquals(0, provider.historyReads.get());
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    assertFalse(visible(root, "Brand history"));
                    View card = root.findViewWithTag("homeVideo:ZYXWVUTSRQP");
                    assertNotNull(card);
                    View thumbnail = card.findViewWithTag("videoThumbnail");
                    assertNotNull("Home card should lead with a thumbnail", thumbnail);
                    homeWidth[0] = thumbnail.getWidth();
                    assertTrue(homeWidth[0] > 0);
                    assertTrue(visible(card, "Channel"));
                    assertNull(card.findViewWithTag("videoProgress"));
                });
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                assertNull("Home playback must not launch a browser", opened.get());
                awaitOnlinePlayback(scenario);
                tap(scenario, "closePlayer");
                tap(scenario, "tab:History");
                await(scenario, "Brand history");
                scenario.onActivity(activity -> {
                    View card = activity.findViewById(android.R.id.content).findViewWithTag("historyVideo:01234567890");
                    View thumbnail = card.findViewWithTag("videoThumbnail");
                    assertNotNull(thumbnail);
                    assertTrue(thumbnail.getWidth() > 0 && thumbnail.getWidth() < homeWidth[0]);
                    android.widget.ProgressBar progress = card.findViewWithTag("videoProgress");
                    assertEquals(62, progress.getProgress());
                });
            }
        });
    }

    @Test public void browseSearchIconRevealsAndFocusesTheScopedField() throws Exception {
        Fake provider = new Fake(false);
        provider.tallHistory = true;
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "Recommended");
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    View field = root.findViewWithTag("homeSearch");
                    assertFalse("Home search must start collapsed", field != null && field.isShown());
                });
                touchBrowseSearch(scenario);
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    View field = root.findViewWithTag("homeSearch");
                    View toggle = root.findViewWithTag("browseSearchToggle");
                    assertTrue(field.isShown());
                    assertTrue(field.hasFocus());
                    assertSame(activity.findViewById(R.id.app_header), toggle.getParent());
                    assertTrue(visible(root, "Recommended"));
                    int[] searchPosition = new int[2], feedPosition = new int[2];
                    field.getLocationOnScreen(searchPosition);
                    activity.findViewById(R.id.account_scroll).getLocationOnScreen(feedPosition);
                    assertTrue(searchPosition[1] + field.getHeight() <= feedPosition[1]);
                });
                tap(scenario, "tab:History");
                await(scenario, "Brand history");
                int[] historyOffset = {0};
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    assertFalse(root.findViewWithTag("homeSearch").isShown());
                    View field = root.findViewWithTag("historySearch");
                    assertFalse(field != null && field.isShown());
                    View scroll = activity.findViewById(R.id.account_scroll);
                    scroll.scrollTo(0, 180);
                    historyOffset[0] = scroll.getScrollY();
                    assertTrue(historyOffset[0] > 0);
                });
                touchBrowseSearch(scenario);
                scenario.onActivity(activity -> {
                    EditText field = activity.findViewById(R.id.root).findViewWithTag("historySearch");
                    assertTrue(field.hasFocus());
                    field.setText("Another video");
                });
                await(scenario, "Another video");
                var instrumentation = InstrumentationRegistry.getInstrumentation();
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_TAB);
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ESCAPE);
                await(scenario, "Brand history");
                waitFor(scenario, activity -> activity.findViewById(R.id.account_scroll).getScrollY() == historyOffset[0],
                        "History scroll restored on Escape");
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(R.id.root);
                    EditText field = root.findViewWithTag("historySearch");
                    assertFalse(field.isShown());
                    assertEquals(0, field.length());
                    assertTrue(root.findViewWithTag("browseSearchToggle").hasFocus());
                });
                tap(scenario, "browseSearchToggle");
                scenario.onActivity(activity -> activity.getOnBackPressedDispatcher().onBackPressed());
                scenario.onActivity(activity -> {
                    assertTrue(activity.findViewById(R.id.root).findViewWithTag("tab:History").isSelected());
                    assertFalse(activity.findViewById(R.id.root).findViewWithTag("historySearch").isShown());
                });
                tap(scenario, "tab:Subscriptions");
                scenario.onActivity(activity -> assertFalse(activity.findViewById(R.id.root)
                        .findViewWithTag("browseSearchToggle").isShown()));
            }
        });
    }

    @Test public void emptyLoadedHistoryKeepsItsSearchIconAfterClosing() throws Exception {
        Fake provider = new Fake(false) {
            @Override public HistoryPage historyPage(Session session, Identity identity, String cursor, String target) {
                historyReads.incrementAndGet();
                return new HistoryPage(List.of(), null, null);
            }
        };
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "tab:History");
                await(scenario, "YouTube hasn’t returned any History videos yet.");
                scenario.onActivity(activity -> assertTrue("Loaded History provides search even without cards",
                        activity.findViewById(R.id.root).findViewWithTag("browseSearchToggle").isShown()));
                touchBrowseSearch(scenario);
                search(scenario, "studio");
                await(scenario, "No matches in loaded History.");
                touchBrowseSearch(scenario);
                await(scenario, "YouTube hasn’t returned any History videos yet.");
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(R.id.root);
                    assertTrue(root.findViewWithTag("browseSearchToggle").isShown());
                    assertFalse(root.findViewWithTag("historySearch").isShown());
                    assertEquals(0, ((EditText) root.findViewWithTag("historySearch")).length());
                });
                assertEquals(1, provider.historyReads.get());
            }
        });
    }

    private static void touchBrowseSearch(ActivityScenario<MainActivity> scenario) {
        int[] position = new int[2];
        waitFor(scenario, activity -> {
            View toggle = activity.findViewById(R.id.root).findViewWithTag("browseSearchToggle");
            if (!toggle.isShown() || toggle.getWidth() == 0) return false;
            toggle.getLocationOnScreen(position);
            position[0] += toggle.getWidth() / 2;
            position[1] += toggle.getHeight() / 2;
            return true;
        }, "laid-out search icon");
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        long time = SystemClock.uptimeMillis();
        for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            var event = MotionEvent.obtain(time, SystemClock.uptimeMillis(), action, position[0], position[1], 0);
            event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            try { instrumentation.sendPointerSync(event); } finally { event.recycle(); }
        }
        instrumentation.waitForIdleSync();
    }

    @Test public void publicHomeSearchKeepsResultsThroughPlaybackAndRestoresTheShelves() throws Exception {
        var requests = new AtomicInteger();
        var requested = new AtomicReference<okhttp3.Request>();
        var query = new AtomicReference<String>();
        PublicVideoSearch.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
            var request = chain.request();
            requests.incrementAndGet();
            requested.set(request);
            var buffer = new okio.Buffer();
            request.body().writeTo(buffer);
            try { query.set(new org.json.JSONObject(buffer.readUtf8()).getString("query")); }
            catch (org.json.JSONException failure) { throw new java.io.IOException(failure); }
            return searchResponse(request, 200, """
                    {"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{"contents":[
                    {"itemSectionRenderer":{"contents":[{"videoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Apollo mission"},
                    "longBylineText":{"runs":[{"text":"Space Archive"}]},"lengthText":{"simpleText":"12:34"},
                    "publishedTimeText":{"simpleText":"2 years ago"}}}]}},
                    {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"unused"}}}}]}}}}}
                    """);
        }).build();
        try {
            Fake provider = new Fake(false);
            provider.pageHome = true;
            withFixture(provider, store -> {
                store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
                try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                    await(scenario, "Recommended");
                    assertEquals(0, requests.get());
                    var shelf = new AtomicReference<View>();
                    var rail = new AtomicReference<android.widget.HorizontalScrollView>();
                    int[] browsePosition = new int[2];
                    scenario.onActivity(activity -> {
                        shelf.set(activity.findViewById(android.R.id.content).findViewWithTag("homeVideo:ZYXWVUTSRQP"));
                        assertNotNull(shelf.get());
                        rail.set((android.widget.HorizontalScrollView) ((View) shelf.get().getParent()).getParent());
                        rail.get().scrollTo(72, 0);
                        browsePosition[0] = rail.get().getScrollX();
                        View feed = activity.findViewById(R.id.account_scroll);
                        feed.scrollTo(0, 120);
                        browsePosition[1] = feed.getScrollY();
                        assertTrue(browsePosition[0] > 0 && browsePosition[1] > 0);
                    });
                    setHomeSearch(scenario, "  Apollo 11  ");
                    scenario.onActivity(activity -> assertTrue(shelf.get().isShown()));
                    assertEquals(0, requests.get());
                    tap(scenario, "homeSearchSubmit");
                    await(scenario, "Apollo mission");
                    await(scenario, "12:34");
                    assertEquals(1, requests.get());
                    assertEquals("Apollo 11", query.get());
                    assertEquals("https://www.youtube.com/youtubei/v1/search", requested.get().url().toString());
                    assertEquals("POST", requested.get().method());
                    assertNull(requested.get().header("Authorization"));
                    assertNull(requested.get().header("Cookie"));
                    assertNull(requested.get().header("X-Goog-PageId"));
                    assertEquals(0, provider.historyReads.get());
                    scenario.onActivity(activity -> assertFalse(shelf.get().isShown()));
                    tap(scenario, "homeSearchVideo:abcdefghijk");
                    awaitOnlinePlayback(scenario);
                    tap(scenario, "closePlayer");
                    await(scenario, "Apollo mission");
                    tap(scenario, "browseSearchToggle");
                    await(scenario, "Recommended");
                    waitFor(scenario, activity -> activity.findViewById(R.id.account_scroll).getScrollY() == browsePosition[1],
                            "Home scroll restored on search close");
                    scenario.onActivity(activity -> {
                        assertSame(shelf.get(), activity.findViewById(android.R.id.content).findViewWithTag("homeVideo:ZYXWVUTSRQP"));
                        assertEquals(browsePosition[0], rail.get().getScrollX());
                    });
                    assertEquals(1, requests.get());
                }
            });
        } finally { PublicVideoSearch.httpForTest = null; }
    }

    private static okhttp3.Response searchResponse(okhttp3.Request request, int code, String body) {
        return new okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                .code(code).message("Fixture").body(okhttp3.ResponseBody.create(body, okhttp3.MediaType.get("application/json"))).build();
    }

    @Test public void publicHomeSearchDistinguishesRetryFromEmptyAndCancelsWhenLeavingHome() throws Exception {
        var requests = new AtomicInteger();
        var dispatched = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var delayed = new AtomicReference<okhttp3.Call>();
        PublicVideoSearch.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
            int request = requests.incrementAndGet();
            if (request == 1) {
                chain.call().cancel(); // Same cancellation flag set by an OkHttp call timeout.
                throw new java.io.InterruptedIOException("Fixture timeout");
            }
            if (request == 2) return searchResponse(chain.request(), 200, """
                    {"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{"contents":[
                    {"itemSectionRenderer":{"contents":[{"videoRenderer":{"videoId":"invalid"}}]}}]}}}}}
                    """);
            String emptyPage = "{\"contents\":{\"twoColumnSearchResultsRenderer\":{\"primaryContents\":{\"sectionListRenderer\":{\"contents\":[]}}}}}";
            if (request >= 3 && request <= 6) {
                String extra = switch (request) {
                    case 3 -> String.join("", java.util.Collections.nCopies(100, "["))
                            + "0" + String.join("", java.util.Collections.nCopies(100, "]"));
                    case 4 -> "\"\\uXXXX\"";
                    case 5 -> "\"\\z\"";
                    default -> "\"literal\ttab\"";
                };
                return searchResponse(chain.request(), 200, "{\"extra\":" + extra + "," + emptyPage.substring(1));
            }
            if (request == 8) {
                delayed.set(chain.call());
                dispatched.countDown();
                try { if (!release.await(8, TimeUnit.SECONDS)) throw new java.io.IOException("Fixture deadline"); }
                catch (InterruptedException interrupted) { throw new java.io.IOException(interrupted); }
            }
            return searchResponse(chain.request(), 200, emptyPage);
        }).build();
        try {
            withFixture(new Fake(false), store -> {
                store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
                try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                    await(scenario, "Recommended");
                    setHomeSearch(scenario, "\u00a0https://example.invalid/private");
                    tap(scenario, "homeSearchSubmit");
                    await(scenario, "Enter keywords instead of a link.");
                    assertEquals(0, requests.get());
                    setHomeSearch(scenario, "different query");
                    tap(scenario, "homeSearchSubmit");
                    for (int failure = 1; failure <= 6; failure++) {
                        await(scenario, "Couldn’t search YouTube.");
                        assertEquals(failure, requests.get());
                        tap(scenario, "homeSearchRetry");
                    }
                    await(scenario, "No videos found. Try a different search.");
                    setHomeSearch(scenario, "another query");
                    tap(scenario, "homeSearchSubmit");
                    assertTrue(dispatched.await(5, TimeUnit.SECONDS));
                    await(scenario, "Searching YouTube…");
                    tap(scenario, "tab:History");
                    assertTrue(delayed.get().isCanceled());
                    release.countDown();
                    await(scenario, "Brand history");
                    tap(scenario, "tab:Home");
                    await(scenario, "Recommended");
                    scenario.onActivity(activity -> assertEquals(0, ((EditText) activity.findViewById(android.R.id.content)
                            .findViewWithTag("homeSearch")).length()));
                    assertEquals(8, requests.get());
                }
            });
        } finally {
            release.countDown();
            PublicVideoSearch.httpForTest = null;
        }
    }

    @Test public void publicSearchDoesNotTurnTruncatedOrMalformedLengthIntoADuration() throws Exception {
        PublicVideoSearch.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> searchResponse(chain.request(), 200, """
                {"contents":{"twoColumnSearchResultsRenderer":{"primaryContents":{"sectionListRenderer":{"contents":[
                {"itemSectionRenderer":{"contents":[
                  {"videoRenderer":{"videoId":"abcdefghijk","title":{"simpleText":"Too long"},"lengthText":{"simpleText":"12:34                 extra"}}},
                  {"videoRenderer":{"videoId":"ABCDEFGHIJK","title":{"simpleText":"Broken runs"},"lengthText":{"runs":[{"text":"0:"},{"text":3},{"text":"37"}]}}},
                  {"videoRenderer":{"videoId":"01234567890","title":{"simpleText":"Valid runs"},"lengthText":{"runs":[{"text":"1:"},{"text":"02:03"}]}}},
                  {"videoRenderer":{"videoId":"ZYXWVUTSRQP","title":{"simpleText":"Control character"},"lengthText":{"simpleText":"12:34\\u0000"}}}
                ]}}]}}}}}
                """)).build();
        var complete = new CountDownLatch(1);
        var result = new AtomicReference<List<PublicVideoSearch.Result>>();
        var call = new PublicVideoSearch().search("fixture", (request, videos) -> {
            result.set(videos);
            complete.countDown();
        });
        try {
            assertTrue(complete.await(5, TimeUnit.SECONDS));
            assertNotNull(result.get());
            assertEquals(List.of("", "", "1:02:03", ""), result.get().stream().map(item -> item.video().duration())
                    .collect(java.util.stream.Collectors.toList()));
        } finally {
            call.cancel();
            PublicVideoSearch.httpForTest = null;
        }
    }

    @Test public void publicHomeSearchLive() throws Exception {
        if (!"true".equals(InstrumentationRegistry.getArguments().getString("publicSearch"))) return;
        var complete = new CountDownLatch(1);
        var result = new AtomicReference<List<PublicVideoSearch.Result>>();
        var call = new PublicVideoSearch().search("Apollo 11 NASA", (request, videos) -> {
            result.set(videos);
            complete.countDown();
        });
        try {
            assertTrue("Live public search did not finish", complete.await(15, TimeUnit.SECONDS));
            assertNotNull("Live public search is unavailable", result.get());
            assertTrue("Live public video results are empty", !result.get().isEmpty());
            assertTrue(result.get().stream().allMatch(item -> HistoryResults.isVideoId(item.video().videoId())));
        } finally { call.cancel(); }
    }

    private static void setHomeSearch(ActivityScenario<MainActivity> scenario, String query) {
        enterBrowseQuery(scenario, "homeSearch", query);
    }

    @Test public void signedInHomeCardHasIndependentSubscriptionOverflow() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                waitFor(scenario, a -> a.findViewById(android.R.id.content).findViewWithTag("homeVideo:ZYXWVUTSRQP") != null,
                        "Home fixture card loaded");
                scenario.onActivity(a -> {
                    View root = a.findViewById(android.R.id.content);
                    View more = root.findViewWithTag("subscriptionMore:ZYXWVUTSRQP");
                    assertNotNull("Home video must have an independent channel subscription overflow", more);
                    assertTrue(more.isShown() && more.performClick());
                    assertFalse(a.findViewById(R.id.player).isShown());
                });
            }
        });
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void channelActionsReadOnOpenAndRefreshSubscriptionsAfterConfirmedRemoval() throws Exception {
        String home = "ZYXWVUTSRQP", history = "01234567890", upload = "CHANNEL0001";
        var member = new java.util.concurrent.atomic.AtomicBoolean();
        var reads = new AtomicInteger();
        var writes = new AtomicInteger();
        var aggregateReads = new AtomicInteger();
        var selectedReads = new AtomicInteger();
        var provider = new Fake(false) {
            @Override public SubscriptionsPage subscriptionsPage(Session session, Identity identity, String cursor, String target) {
                if (cursor == null) {
                    aggregateReads.incrementAndGet();
                    return new SubscriptionsPage(member.get() ? List.of(new SubscriptionChannel("Verified Studio", "studio-route")) : List.of(),
                            List.of(new Video("AGGREGATE01", "Aggregate upload", "Other studio", null)), null, null);
                }
                assertEquals("studio-route", cursor);
                selectedReads.incrementAndGet();
                return new SubscriptionsPage(List.of(), List.of(new Video(upload, "Selected upload", "Unverified byline", null)), null, null);
            }
        };
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.channelActionsForTest = new VideoAccountClient(new OkHttpClient.Builder().addInterceptor(chain -> {
                var request = chain.request();
                assertEquals("brand-page", request.header("X-Goog-PageId"));
                var buffer = new okio.Buffer();
                request.body().writeTo(buffer);
                String body;
                try {
                    var json = new org.json.JSONObject(buffer.readUtf8());
                    switch (request.url().encodedPath()) {
                        case "/youtubei/v1/next" -> {
                            String video = json.getString("videoId");
                            assertTrue(List.of(home, history, upload).contains(video));
                            reads.incrementAndGet();
                            body = VideoAccountClientTest.subscriptionNext(video, member.get());
                        }
                        case "/youtubei/v1/subscription/subscribe", "/youtubei/v1/subscription/unsubscribe" -> {
                            assertEquals(VideoAccountClientTest.CHANNEL, json.getJSONArray("channelIds").getString(0));
                            member.set(request.url().encodedPath().endsWith("/subscribe"));
                            writes.incrementAndGet();
                            body = "{}";
                        }
                        default -> throw new AssertionError("Unexpected account-action endpoint");
                    }
                } catch (org.json.JSONException invalid) { throw new AssertionError("Invalid fixture payload"); }
                return new okhttp3.Response.Builder().protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("Fixture")
                        .request(request).body(okhttp3.ResponseBody.create(body, null)).build();
            }).build());
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "A recommendation");
                assertEquals(0, reads.get());
                openChannelMenu(scenario, home, "Subscribe");
                assertEquals(1, reads.get());
                assertEquals(0, writes.get());
                scenario.onActivity(a -> assertTrue(dialogTag("cardSubscriptionAction").performClick()));
                waitFor(scenario, a -> reads.get() == 3 && member.get(), "explicit Home subscribe readback");
                scenario.onActivity(a -> assertFalse(a.findViewById(R.id.player).isShown()));

                tap(scenario, "homeVideo:" + home);
                awaitOnlinePlayback(scenario);
                var instrumentation = InstrumentationRegistry.getInstrumentation();
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_TAB);
                scenario.onActivity(a -> {
                    assertTrue(((TextView) a.findViewById(R.id.online_channel)).getText().toString().contains("Verified Studio"));
                    View subscribe = a.findViewById(R.id.root).findViewWithTag("portraitSubscribe");
                    assertTrue("Subscribe must be an icon in the portrait action row",
                            subscribe instanceof android.widget.ImageButton && subscribe.isShown());
                    int oldId = a.getResources().getIdentifier("watch_subscription", "id", a.getPackageName());
                    assertTrue("Byline must not have the old text action", oldId == 0 || a.findViewById(oldId) == null);
                    assertTrue(subscribe.performClick());
                });
                waitFor(scenario, a -> {
                    View cancel = dialogTag("cancelChannelUnsubscribe");
                    return cancel != null && cancel.hasFocus() && visible(cancel.getRootView(), "Unsubscribe from Verified Studio?");
                }, "native watch confirmation with Cancel focused");
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ESCAPE);
                waitFor(scenario, a -> dialogTag("cancelChannelUnsubscribe") == null, "dismissed watch confirmation");
                assertEquals(1, writes.get());
                tap(scenario, "closePlayer");

                tap(scenario, "tab:History");
                openChannelMenu(scenario, history, "Unsubscribe");
                scenario.onActivity(a -> assertTrue(dialogTag("cardSubscriptionAction").performClick()));
                waitFor(scenario, a -> dialogTag("cancelChannelUnsubscribe") != null, "History unsubscribe confirmation");
                scenario.onActivity(a -> assertTrue(dialogTag("cancelChannelUnsubscribe").performClick()));
                waitFor(scenario, a -> dialogTag("cancelChannelUnsubscribe") == null, "canceled History confirmation");
                assertEquals(1, writes.get());
                int historyReads = provider.historyReads.get();

                tap(scenario, "tab:Subscriptions");
                await(scenario, "Aggregate upload");
                tap(scenario, "subscriptionChannel:0");
                await(scenario, "Selected upload");
                openChannelMenu(scenario, upload, "Unsubscribe");
                scenario.onActivity(a -> assertTrue(dialogTag("cardSubscriptionAction").performClick()));
                waitFor(scenario, a -> dialogTag("confirmChannelUnsubscribe") != null, "Subscriptions unsubscribe confirmation");
                scenario.onActivity(a -> assertTrue(dialogTag("confirmChannelUnsubscribe").performClick()));
                await(scenario, "Aggregate upload");
                scenario.onActivity(a -> {
                    var root = a.findViewById(R.id.root);
                    assertTrue(root.findViewWithTag("subscriptionChannel:all").isSelected());
                    assertNull(root.findViewWithTag("subscriptionVideo:" + upload));
                    assertFalse(a.findViewById(R.id.player).isShown());
                });
                assertFalse(member.get());
                assertEquals(2, writes.get());
                assertEquals(2, aggregateReads.get());
                assertEquals(1, selectedReads.get());
                assertEquals(historyReads, provider.historyReads.get());
            }
        });
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void playbackSubscribeKeepsOneAccountScopeAcrossFailureRetryRotationAndFullscreen() throws Exception {
        String video = "ZYXWVUTSRQP", portrait = "portraitSubscribe", dock = "playerAction:subscribe";
        var member = new java.util.concurrent.atomic.AtomicBoolean();
        var hideReadback = new java.util.concurrent.atomic.AtomicBoolean();
        var reads = new AtomicInteger();
        var writes = new AtomicInteger();
        var resolutions = new AtomicInteger();
        var enteredWrite = new CountDownLatch(1);
        var releaseWrite = new CountDownLatch(1);
        var enteredReadback = new CountDownLatch(1);
        var releaseReadback = new CountDownLatch(1);
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.resolverForTest = (id, attempt) -> resolutions.incrementAndGet() == 1 ? null : OnlineMediaTest.fixture(id, attempt);
            MainActivity.channelActionsForTest = new VideoAccountClient(new OkHttpClient.Builder().addInterceptor(chain -> {
                var request = chain.request();
                assertEquals("brand-page", request.header("X-Goog-PageId"));
                var buffer = new okio.Buffer();
                request.body().writeTo(buffer);
                String body;
                try {
                    var json = new org.json.JSONObject(buffer.readUtf8());
                    switch (request.url().encodedPath()) {
                        case "/youtubei/v1/next" -> {
                            assertEquals(video, json.getString("videoId"));
                            reads.incrementAndGet();
                            if (hideReadback.get() && enteredReadback.getCount() > 0) {
                                enteredReadback.countDown();
                                awaitFixtureRelease(releaseReadback);
                            }
                            body = hideReadback.get() ? "{}" : VideoAccountClientTest.subscriptionNext(video, member.get());
                        }
                        case "/youtubei/v1/subscription/subscribe", "/youtubei/v1/subscription/unsubscribe" -> {
                            assertEquals(VideoAccountClientTest.CHANNEL, json.getJSONArray("channelIds").getString(0));
                            member.set(request.url().encodedPath().endsWith("/subscribe"));
                            if (writes.incrementAndGet() == 1) {
                                hideReadback.set(true);
                                enteredWrite.countDown();
                                awaitFixtureRelease(releaseWrite);
                            }
                            body = "{}";
                        }
                        default -> throw new AssertionError("Unexpected subscription fixture request");
                    }
                } catch (org.json.JSONException invalid) { throw new AssertionError("Invalid fixture payload"); }
                return new okhttp3.Response.Builder().protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("Fixture")
                        .request(request).body(okhttp3.ResponseBody.create(body, null)).build();
            }).build());
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:" + video);
                waitFor(scenario, a -> hasState(watchControl(a, portrait), "Not subscribed"), "outlined subscription on media failure");
                scenario.onActivity(a -> {
                    assertEquals(a.findViewById(R.id.portrait_account_actions), watchControl(a, portrait).getParent());
                    assertFullyVisible(a.findViewById(R.id.retry_online));
                });
                assertEquals(1, reads.get());
                tap(scenario, "retryOnline");
                awaitOnlinePlayback(scenario);
                scenario.onActivity(a -> ((androidx.media3.ui.PlayerView) a.findViewById(R.id.player)).getPlayer().pause());
                waitFor(scenario, a -> hasState(watchControl(a, portrait), "Not subscribed"), "same subscription in the portrait toolbar");
                assertEquals("A media retry must not repeat an account read", 1, reads.get());
                scenario.onActivity(a -> {
                    assertFalse(watchControl(a, "portraitLike").isShown());
                    assertFalse(watchControl(a, "portraitSave").isShown());
                    View more = watchControl(a, "portraitAccountMore");
                    View action = watchControl(a, portrait);
                    assertEquals(more.getParent(), action.getParent());
                    assertFullyVisible(more);
                    assertSubscriptionPixels(a, action, false, false);
                });
                var active = new AtomicReference<MainActivity>();
                scenario.onActivity(active::set);
                MainActivity activity = active.get();
                var instrumentation = InstrumentationRegistry.getInstrumentation();
                try {
                    // The synthetic replies, not main-loop idleness, delimit the running animation.
                    PlaybackTest.injectTap(scenario, a -> watchControl(a, portrait), .5f, .5f);
                    assertTrue("Portrait touch must dispatch Subscribe", enteredWrite.await(5, TimeUnit.SECONDS));
                    assertPendingSubscriptionBand(activity, portrait, android.content.res.Configuration.ORIENTATION_PORTRAIT, 1600);
                    inspectRunningSubscription(() -> {
                        View action = watchControl(activity, portrait);
                        assertTrue(hasState(action, "Working"));
                        assertSubscriptionLoop(activity, (SubscriptionGlyph) ((ImageView) action).getDrawable());
                        action.performClick(); // A second activation must not dispatch while the first is pending.
                    });
                    releaseWrite.countDown();
                    assertTrue("Subscribe must read back provider state", enteredReadback.await(5, TimeUnit.SECONDS));
                    assertPendingSubscriptionBand(activity, portrait, android.content.res.Configuration.ORIENTATION_PORTRAIT, 1600);
                    instrumentation.runOnMainSync(() -> activity.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE));
                    assertPendingSubscriptionBand(activity, dock, android.content.res.Configuration.ORIENTATION_LANDSCAPE, 10_000);
                    instrumentation.runOnMainSync(() -> activity.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_PORTRAIT));
                    assertEquals(1, writes.get());
                } finally {
                    releaseWrite.countDown();
                    releaseReadback.countDown();
                }
                PlaybackTest.awaitOrientation(scenario, android.content.res.Configuration.ORIENTATION_PORTRAIT);
                waitFor(scenario, a -> hasState(watchControl(a, portrait), "Not yet confirmed"), "unknown after missing readback");
                assertEquals(1, writes.get());
                scenario.onActivity(a -> assertSubscriptionPixels(a, watchControl(a, portrait), false, false));
                int beforeRecheck = reads.get();
                hideReadback.set(false);
                tap(scenario, portrait);
                waitFor(scenario, a -> hasState(watchControl(a, portrait), "Subscribed"), "read-only recheck confirms subscription");
                assertEquals(beforeRecheck + 1, reads.get());
                assertEquals(1, writes.get());
                scenario.onActivity(a -> {
                    assertSubscriptionPixels(a, watchControl(a, portrait), false, true);
                    a.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
                });
                PlaybackTest.awaitOrientation(scenario, android.content.res.Configuration.ORIENTATION_LANDSCAPE);
                waitFor(scenario, a -> hasState(watchControl(a, dock), "Subscribed"), "filled subscription in windowed landscape");
                scenario.onActivity(a -> {
                    assertFalse(watchControl(a, portrait).isShown());
                    assertSubscriptionPixels(a, watchControl(a, dock), true, true);
                    assertFullyVisible(watchControl(a, "playerAction:like"));
                    assertFullyVisible(watchControl(a, "playerAction:save"));
                });
                // Rotate the real window, but invoke the native actions directly around immersive-mode transitions.
                // The portrait Subscribe above uses real touch; here we verify the fullscreen target and dialog.
                tap(scenario, "playerAction:fullscreen");
                waitFor(scenario, a -> !watchControl(a, "closePlayer").isShown() && hasState(watchControl(a, dock), "Subscribed"),
                        "filled subscription in fullscreen");
                scenario.onActivity(a -> assertSubscriptionPixels(a, watchControl(a, dock), true, true));
                assertEquals(beforeRecheck + 1, reads.get());
                tap(scenario, dock);
                waitFor(scenario, a -> {
                    View cancel = dialogTag("cancelChannelUnsubscribe");
                    return cancel != null && cancel.hasFocus() && visible(cancel.getRootView(), "Unsubscribe from Verified Studio?");
                }, "named Cancel-first fullscreen confirmation");
                assertEquals(1, writes.get());
                scenario.onActivity(a -> assertTrue(dialogTag("cancelChannelUnsubscribe").performClick()));
                waitFor(scenario, a -> dialogTag("cancelChannelUnsubscribe") == null, "fullscreen confirmation canceled");
                scenario.onActivity(a -> assertSubscriptionPixels(a, watchControl(a, dock), true, true));
                assertEquals(1, writes.get());
                assertEquals(beforeRecheck + 1, reads.get());
                tap(scenario, dock);
                waitFor(scenario, a -> dialogTag("confirmChannelUnsubscribe") != null, "fullscreen confirmation reopened");
                scenario.onActivity(a -> assertTrue(dialogTag("confirmChannelUnsubscribe").performClick()));
                waitFor(scenario, a -> hasState(watchControl(a, dock), "Not subscribed"), "fullscreen unsubscribe readback");
                scenario.onActivity(a -> assertSubscriptionPixels(a, watchControl(a, dock), true, false));
                assertEquals(2, writes.get());
                assertEquals(beforeRecheck + 3, reads.get());
            }
        });
    }

    private static void awaitFixtureRelease(CountDownLatch release) throws java.io.IOException {
        try {
            if (!release.await(20, TimeUnit.SECONDS)) throw new AssertionError("Subscription fixture was not released");
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new java.io.IOException("Fixture canceled", interrupted);
        }
    }

    private static View watchControl(MainActivity a, String tag) {
        return a.findViewById(R.id.root).findViewWithTag(tag);
    }

    private static void assertFullyVisible(View view) {
        var rect = new android.graphics.Rect();
        assertTrue(view.getGlobalVisibleRect(rect));
        assertEquals(view.getWidth(), rect.width());
        assertEquals(view.getHeight(), rect.height());
        assertTrue(rect.width() >= PhoneTheme.dp(view, 48) && rect.height() >= PhoneTheme.dp(view, 48));
    }

    private static void assertSubscriptionPixels(MainActivity a, View view, boolean docked, boolean subscribed) {
        assertFullyVisible(view);
        var glyph = ((ImageView) view).getDrawable();
        var bounds = new android.graphics.Rect(glyph.getBounds());
        var bitmap = Bitmap.createBitmap(180, 180, Bitmap.Config.ARGB_8888);
        try {
            glyph.setBounds(0, 0, 180, 180);
            glyph.draw(new android.graphics.Canvas(bitmap));
            var palette = subscriptionTestPalette(a);
            int outline = docked ? android.graphics.Color.WHITE : palette.text;
            assertEquals("Stack outline", subscribed ? palette.accent : outline, bitmap.getPixel(90, 15));
            assertEquals("Front tile interior", subscribed ? palette.accent : 0, bitmap.getPixel(40, 110));
            assertEquals("Triangle outline", subscribed ? palette.background : outline, bitmap.getPixel(75, 115));
            assertEquals("Triangle has no fill", subscribed ? palette.accent : 0, bitmap.getPixel(90, 115));
        } finally {
            glyph.setBounds(bounds);
            bitmap.recycle();
        }
    }

    private static void assertPendingSubscriptionBand(MainActivity activity, String tag, int orientation, long timeoutMs) {
        long deadline = SystemClock.uptimeMillis() + timeoutMs;
        do {
            boolean[] found = {false};
            inspectRunningSubscription(() -> {
                View view = watchControl(activity, tag);
                if (view == null || !view.isShown() || !view.getGlobalVisibleRect(new android.graphics.Rect())
                        || activity.getResources().getConfiguration().orientation != orientation) return;
                assertTrue(hasState(view, "Working"));
                found[0] = hasPendingSubscriptionBand(activity, view);
            });
            if (found[0]) return;
            SystemClock.sleep(50);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("Explicit pending subscription must draw the accent band inside the tile: " + tag);
    }

    private static void inspectRunningSubscription(Runnable assertion) {
        var failure = new AtomicReference<Throwable>();
        InstrumentationRegistry.getInstrumentation().runOnMainSync(() -> {
            try { assertion.run(); }
            catch (AssertionError | RuntimeException problem) { failure.set(problem); }
        });
        if (failure.get() instanceof AssertionError problem) throw problem;
        if (failure.get() instanceof RuntimeException problem) throw problem;
    }

    private static PhoneTheme.Palette subscriptionTestPalette(MainActivity a) {
        String theme = a.getSharedPreferences("appearance", android.content.Context.MODE_PRIVATE).getString("theme", null);
        return PhoneTheme.Palette.EMBER_YAM.key.equals(theme) ? PhoneTheme.Palette.EMBER_YAM : PhoneTheme.Palette.ROOT_CELLAR;
    }

    private static void assertSubscriptionLoop(MainActivity a, SubscriptionGlyph glyph) {
        var bounds = new android.graphics.Rect(glyph.getBounds());
        var initial = Bitmap.createBitmap(180, 180, Bitmap.Config.ARGB_8888);
        var next = Bitmap.createBitmap(180, 180, Bitmap.Config.ARGB_8888);
        try {
            glyph.setBounds(0, 0, 180, 180);
            glyph.drawFrame(new android.graphics.Canvas(initial), 0, true);
            glyph.drawFrame(new android.graphics.Canvas(next), 100, true);
            int accent = subscriptionTestPalette(a).accent;
            int start = 0, shifted = 0;
            for (int y = 70; y < 160; y++) {
                if (initial.getPixel(40, y) == accent) start = y;
                if (next.getPixel(40, y) == accent) shifted = y;
            }
            assertTrue("A fixed-width band moves up", shifted > 0 && shifted < start);
            next.eraseColor(0);
            glyph.drawFrame(new android.graphics.Canvas(next), 800, true);
            assertTrue("The pending frame repeats at 800 ms", initial.sameAs(next));
            next.eraseColor(0);
            glyph.drawFrame(new android.graphics.Canvas(next), 400, false);
            assertTrue("Reduced motion keeps a visible static band", initial.sameAs(next));
        } finally {
            glyph.setBounds(bounds);
            initial.recycle();
            next.recycle();
        }
    }

    private static boolean hasPendingSubscriptionBand(MainActivity a, View view) {
        var glyph = ((ImageView) view).getDrawable();
        var bounds = new android.graphics.Rect(glyph.getBounds());
        var bitmap = Bitmap.createBitmap(180, 180, Bitmap.Config.ARGB_8888);
        try {
            glyph.setBounds(0, 0, 180, 180);
            glyph.draw(new android.graphics.Canvas(bitmap));
            int accent = subscriptionTestPalette(a).accent;
            boolean band = false;
            for (int y = 72; y < 160; y++) band |= bitmap.getPixel(40, y) == accent;
            for (int y = 0; y < 180; y++) assertEquals("Band cannot leak outside the tile", 0, bitmap.getPixel(1, y));
            assertNotEquals("Play triangle stays outlined on top of the pending band", accent, bitmap.getPixel(75, 115));
            return band;
        } finally {
            glyph.setBounds(bounds);
            bitmap.recycle();
        }
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void admittedChannelWriteReconcilesAfterItsCardDetaches() throws Exception {
        heldChannelRemovalAfterFilterChange(false, false);
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void possiblyCommittedChannelWriteRefreshesAfterDetachWithoutReplay() throws Exception {
        heldChannelRemovalAfterFilterChange(true, false);
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void queuedChannelWriteIsRejectedWhenItsCardDetachesBeforeAdmission() throws Exception {
        heldChannelRemovalAfterFilterChange(false, true);
    }

    private static void heldChannelRemovalAfterFilterChange(boolean ambiguous, boolean holdBeforeAdmission) throws Exception {
        String upload = "CHANNEL0001";
        var entered = new CountDownLatch(1);
        var release = new CountDownLatch(1);
        var admissionRejected = new CountDownLatch(1);
        var writes = new AtomicInteger();
        var statusReads = new AtomicInteger();
        var aggregateReads = new AtomicInteger();
        var committed = new java.util.concurrent.atomic.AtomicBoolean();
        var provider = new Fake(false) {
            @Override public SubscriptionsPage subscriptionsPage(Session session, Identity identity, String cursor, String target) {
                assertEquals("brand-page", identity.pageId());
                if (cursor != null) return new SubscriptionsPage(List.of(),
                        List.of(new Video(upload, "Selected upload", "Studio", null)), null, null);
                aggregateReads.incrementAndGet();
                return new SubscriptionsPage(committed.get() ? List.of() : List.of(new SubscriptionChannel("Studio", "studio-route")),
                        List.of(new Video("AGGREGATE01", committed.get() ? "Fresh aggregate" : "Old aggregate", "Other studio", null)), null, null);
            }
        };
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            var admission = VideoAccountClient.transport().networkInterceptors().get(0);
            MainActivity.channelActionsForTest = new VideoAccountClient(new OkHttpClient.Builder().addInterceptor(chain -> {
                        if (!holdBeforeAdmission || !chain.request().url().encodedPath().endsWith("/unsubscribe"))
                            return admission.intercept(chain);
                        entered.countDown();
                        awaitChannelFixtureRelease(release);
                        try { return admission.intercept(chain); }
                        catch (java.io.IOException rejected) { admissionRejected.countDown(); throw rejected; }
                    })
                    .addInterceptor(chain -> {
                        var request = chain.request();
                        assertEquals("brand-page", request.header("X-Goog-PageId"));
                        String body;
                        switch (request.url().encodedPath()) {
                            case "/youtubei/v1/next" -> {
                                statusReads.incrementAndGet();
                                body = VideoAccountClientTest.subscriptionNext(upload, ambiguous || !committed.get());
                            }
                            case "/youtubei/v1/subscription/unsubscribe" -> {
                                writes.incrementAndGet();
                                entered.countDown();
                                awaitChannelFixtureRelease(release);
                                committed.set(true);
                                if (ambiguous) throw new java.io.IOException("fixture lost write response");
                                body = "{}";
                            }
                            default -> throw new AssertionError("Unexpected subscription endpoint");
                        }
                        return new okhttp3.Response.Builder().protocol(okhttp3.Protocol.HTTP_1_1).code(200).message("Fixture")
                                .request(request).body(okhttp3.ResponseBody.create(body, null)).build();
                    }).build());
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "tab:Subscriptions");
                await(scenario, "Old aggregate");
                tap(scenario, "subscriptionChannel:0");
                await(scenario, "Selected upload");
                openChannelMenu(scenario, upload, "Unsubscribe");
                scenario.onActivity(a -> assertTrue(dialogTag("cardSubscriptionAction").performClick()));
                waitFor(scenario, a -> dialogTag("confirmChannelUnsubscribe") != null, "unsubscribe confirmation");
                scenario.onActivity(a -> assertTrue(dialogTag("confirmChannelUnsubscribe").performClick()));
                assertTrue("Write reached its held transport stage", entered.await(5, TimeUnit.SECONDS));
                tap(scenario, "subscriptionChannel:all");
                await(scenario, "Old aggregate");
                scenario.onActivity(a -> assertNull(a.findViewById(R.id.root).findViewWithTag("subscriptionVideo:" + upload)));
                assertEquals(2, aggregateReads.get());
                release.countDown();
                if (holdBeforeAdmission) {
                    assertTrue("Retired launcher was rejected by network admission", admissionRejected.await(5, TimeUnit.SECONDS));
                    assertEquals(0, writes.get());
                    assertEquals(2, statusReads.get());
                    assertEquals(2, aggregateReads.get());
                    return;
                }
                await(scenario, "Fresh aggregate");
                assertEquals(1, writes.get());
                assertEquals(3, statusReads.get());
                assertEquals(3, aggregateReads.get());
            } finally { release.countDown(); }
        });
    }

    private static void awaitChannelFixtureRelease(CountDownLatch release) throws java.io.IOException {
        try {
            if (!release.await(10, TimeUnit.SECONDS)) throw new java.io.IOException("fixture hold expired");
        } catch (InterruptedException e) { throw new java.io.IOException("fixture interrupted"); }
    }

    private static void openChannelMenu(ActivityScenario<MainActivity> scenario, String id, String action) {
        var target = new android.graphics.Rect();
        waitFor(scenario, a -> {
            View overflow = a.findViewById(R.id.root).findViewWithTag("subscriptionMore:" + id);
            if (overflow == null || !overflow.isShown() || overflow.getWidth() == 0) return false;
            overflow.requestRectangleOnScreen(new android.graphics.Rect(0, 0, overflow.getWidth(), overflow.getHeight()), true);
            if (!overflow.getGlobalVisibleRect(target) || target.width() < PhoneTheme.dp(overflow, 48)
                    || target.height() < PhoneTheme.dp(overflow, 48)) return false;
            int[] position = new int[2];
            overflow.getLocationOnScreen(position);
            target.offsetTo(position[0], position[1]);
            return true;
        }, "visible 48dp overflow target");
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        long down = SystemClock.uptimeMillis();
        for (int kind : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
            var event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), kind, target.centerX(), target.centerY(), 0);
            event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            try { instrumentation.sendPointerSync(event); } finally { event.recycle(); }
        }
        waitFor(scenario, a -> buttonText(dialogTag("cardSubscriptionAction"), action), "channel menu: " + action);
    }

    private static boolean buttonText(View view, String text) {
        return view instanceof TextView label && view.isShown() && text.contentEquals(label.getText());
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void signedInPortraitKeepsAccountActionsInTheTrailingMenu() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.resolverForTest = (id, attempt) -> OnlineMediaTest.fixture(id, attempt);
            var actions = new PlaybackActionsFixture();
            MainActivity.videoActionsForTest = actions;
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                awaitOnlinePlayback(scenario);
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    View like = root.findViewWithTag("portraitLike"), save = root.findViewWithTag("portraitSave");
                    View more = root.findViewWithTag("portraitAccountMore");
                    assertNotNull("Missing portrait account overflow", more);
                    assertTrue(more instanceof ImageView && more.isShown());
                    assertFalse(like != null && like.isShown());
                    assertFalse(save != null && save.isShown());
                    View title = activity.findViewById(R.id.online_title), byline = activity.findViewById(R.id.online_channel);
                    View speed = root.findViewWithTag("playerAction:speed");
                    View quality = root.findViewWithTag("playerAction:quality");
                    View captions = root.findViewWithTag("playerAction:captions");
                    View share = root.findViewWithTag("playerAction:share");
                    View picture = activity.findViewById(R.id.player);
                    View details = activity.findViewById(R.id.player_details);
                    int[] row = new int[2], position = new int[2];
                    speed.getLocationInWindow(row);
                    picture.getLocationInWindow(position);
                    assertTrue("The action row must sit below the picture", row[1] >= position[1] + picture.getHeight());
                    int end = Integer.MIN_VALUE;
                    int target = PhoneTheme.dp(more, 48);
                    var actionsInRow = List.of(speed, quality, captions, share, more);
                    for (View button : actionsInRow) {
                        button.getLocationInWindow(position);
                        assertEquals("All actions must share the same row", row[1], position[1]);
                        assertTrue("Actions must not overlap", position[0] >= end);
                        end = position[0] + button.getWidth();
                        assertTrue(button.getWidth() >= target && button.getHeight() >= target);
                    }
                    details.getLocationInWindow(position);
                    int contentLeft = position[0] + details.getPaddingLeft();
                    int contentWidth = details.getWidth() - details.getPaddingLeft() - details.getPaddingRight();
                    for (View detail : List.of(title, byline)) {
                        detail.getLocationInWindow(position);
                        assertEquals(contentLeft, position[0]);
                        assertEquals("Details must span the available width", contentWidth, detail.getWidth());
                        assertTrue(position[1] >= row[1] + speed.getHeight());
                    }
                    boolean needsScroll = picture.getWidth() < actionsInRow.size() * target;
                    for (View button : actionsInRow) {
                        if (needsScroll) button.requestRectangleOnScreen(
                                new android.graphics.Rect(0, 0, button.getWidth(), button.getHeight()), true);
                        var visible = new android.graphics.Rect();
                        assertTrue(button.getGlobalVisibleRect(visible));
                        assertTrue(visible.width() >= target && visible.height() >= target);
                    }
                });
                tap(scenario, "portraitAccountMore");
                waitFor(scenario, activity -> hasState(dialogTag("menuLike"), "Not liked")
                        && dialogTag("menuSave") != null, "Like and Save are shown in the menu");
                assertEquals(0, actions.pickerReads.get());
                try {
                    scenario.onActivity(activity -> assertTrue(dialogTag("menuLike").performClick()));
                    assertTrue(actions.likeEntered.await(5, TimeUnit.SECONDS));
                    scenario.onActivity(activity -> {
                        View like = dialogTag("menuLike");
                        assertTrue(hasState(like, "Working"));
                        like.performClick();
                    });
                    assertEquals(1, actions.likeWrites.get());
                } finally { actions.releaseLike.countDown(); }
                waitFor(scenario, activity -> hasState(dialogTag("menuLike"), "Liked"), "confirmed Like");
                assertEquals("brand-page", actions.identity.get());
                var instrumentation = InstrumentationRegistry.getInstrumentation();
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_TAB);
                scenario.onActivity(activity -> assertTrue(dialogTag("menuSave").requestFocus()));
                waitFor(scenario, activity -> dialogTag("menuSave").hasFocus(), "keyboard focus inside overflow");
                instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ESCAPE);
                waitFor(scenario, activity -> dialogTag("menuLike") == null, "overflow dismissed");
                tap(scenario, "portraitAccountMore");
                waitFor(scenario, activity -> dialogTag("menuSave") != null, "Save entry in reopened overflow");
                scenario.onActivity(activity -> assertTrue(dialogTag("menuSave").performClick()));
                waitFor(scenario, activity -> dialogTag("savedListRow") != null && dialogTag("menuSave") == null,
                        "Save opens the picker and closes overflow");
                assertEquals(0, actions.saveWrites.get());
                scenario.onActivity(activity -> assertTrue(dialogTag("closeSavePicker").performClick()));
                scenario.onActivity(activity -> {
                    var stage = (androidx.media3.ui.PlayerView) activity.findViewById(R.id.player);
                    stage.performClick();
                });
                tap(scenario, "playerAction:fullscreen");
                waitFor(scenario, activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    View dockLike = root.findViewWithTag("playerAction:like");
                    View dockSave = root.findViewWithTag("playerAction:save");
                    return dockLike != null && dockLike.isShown() && hasState(dockLike, "Liked") && dockSave != null && dockSave.isShown()
                            && !root.findViewWithTag("portraitAccountMore").isShown();
                }, "fullscreen dock retains the confirmed Like");
            }
        });
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void savePickerOpensReadOnlyAndChangesMembershipAndPrivateCreation() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.resolverForTest = (id, attempt) -> { throw new java.io.IOException("fixture"); };
            var actions = new PlaybackActionsFixture();
            MainActivity.videoActionsForTest = actions;
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                tap(scenario, "portraitSave");
                waitFor(scenario, activity -> hasState(dialogTag("savedListRow"), "Not saved"), "Watch Later unchecked");
                assertEquals(1, actions.pickerReads.get());
                assertEquals(0, actions.saveWrites.get());
                scenario.onActivity(activity -> assertTrue(dialogTag("savedListRow").performClick()));
                waitFor(scenario, activity -> hasState(dialogTag("savedListRow"), "Saved"), "Watch Later saved");
                scenario.onActivity(activity -> assertTrue("Saved must be visible on the edited playlist",
                        visible(dialogTag("savedListRow"), "Saved")));
                assertEquals(1, actions.saveWrites.get());
                scenario.onActivity(activity -> assertTrue(dialogTag("savedListRow").performClick()));
                waitFor(scenario, activity -> {
                    View row = dialogTag("savedListRow");
                    return hasState(row, "Not saved") && visible(row, "Removed");
                }, "Watch Later removal is shown on the edited playlist");
                assertEquals(2, actions.saveWrites.get());
                scenario.onActivity(activity -> {
                    assertTrue(dialogTag("newPlaylist").performClick());
                    assertTrue(((android.widget.RadioButton) dialogTag("PRIVATE")).isChecked());
                    assertFalse(dialogTag("createPlaylist").isEnabled());
                    ((EditText) dialogTag("playlistTitle")).setText("Walking videos");
                    assertTrue(dialogTag("createPlaylist").performClick());
                });
                waitFor(scenario, activity -> dialogTag("newPlaylist") != null, "returns to picker after create");
                assertEquals(1, actions.creates.get());
                assertEquals(VideoAccountClient.Visibility.PRIVATE, actions.createdVisibility.get());
                scenario.onActivity(activity -> assertTrue(dialogTag("closeSavePicker").performClick()));
                waitFor(scenario, activity -> hasState(activity.findViewById(android.R.id.content)
                        .findViewWithTag("portraitSave"), "Saved"), "confirmed fallback bookmark after creation");
            }
        });
    }

    @android.annotation.TargetApi(29)
    private static View dialogTag(String tag) {
        for (var root : android.view.inspector.WindowInspector.getGlobalWindowViews()) {
            View view = root.findViewWithTag(tag);
            if (view != null && view.isShown()) return view;
        }
        return null;
    }

    private static boolean hasState(View view, String expected) {
        return view != null && expected.contentEquals(String.valueOf(androidx.core.view.ViewCompat.getStateDescription(view)));
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void outsideDismissalRetiresSavePreflightBeforeTheDialogDetaches() throws Exception {
        verifyNativePickerDismissal(false);
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void backDismissalRetiresSavePreflightBeforeTheDialogDetaches() throws Exception {
        verifyNativePickerDismissal(true);
    }

    private void verifyNativePickerDismissal(boolean back) throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.resolverForTest = (id, attempt) -> { throw new java.io.IOException("fixture"); };
            var entered = new CountDownLatch(1);
            var detached = new CountDownLatch(1);
            var workerObserved = new CountDownLatch(1);
            var retired = new AtomicBoolean();
            MainActivity.videoActionsForTest = new PlaybackActionsFixture() {
                @Override public VideoAccountClient.PlaylistChange changeMembership(YouTubeAuth.Session s,
                        YouTubeAuth.Identity i, String video, String id, boolean wanted,
                        java.util.function.BooleanSupplier guard) {
                    entered.countDown();
                    try {
                        if (detached.await(5, TimeUnit.SECONDS)) retired.set(guard.getAsBoolean());
                    } catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                    finally { workerObserved.countDown(); }
                    return null;
                }
            };
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                tap(scenario, "portraitSave");
                waitFor(scenario, activity -> dialogTag("savedListRow") != null, "editable playlist");
                scenario.onActivity(activity -> {
                    View root = dialogTag("savedListRow").getRootView();
                    root.addOnAttachStateChangeListener(new View.OnAttachStateChangeListener() {
                        @Override public void onViewAttachedToWindow(View view) { }
                        @Override public void onViewDetachedFromWindow(View view) {
                            detached.countDown();
                            try { workerObserved.await(3, TimeUnit.SECONDS); }
                            catch (InterruptedException ignored) { Thread.currentThread().interrupt(); }
                        }
                    });
                    assertTrue(dialogTag("savedListRow").performClick());
                });
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                var instrumentation = InstrumentationRegistry.getInstrumentation();
                if (back) instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK);
                else {
                    long downAt = SystemClock.uptimeMillis();
                    for (int action : new int[]{MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP}) {
                        MotionEvent event = MotionEvent.obtain(downAt, SystemClock.uptimeMillis(), action, 50, 120, 0);
                        event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
                        try { instrumentation.sendPointerSync(event); } finally { event.recycle(); }
                    }
                }
                assertTrue("Native dismissal should detach the dialog", detached.await(5, TimeUnit.SECONDS));
                assertTrue(workerObserved.await(5, TimeUnit.SECONDS));
                assertTrue("Edit preflight must be retired before the window detaches", retired.get());
            } finally { detached.countDown(); }
        });
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void explicitSaveRenewsATokenThatBecameStaleDuringPlayback() throws Exception {
        var provider = new Fake(false) {
            private int issued;
            @Override public Session refresh(String token) throws Failure {
                Session active = super.refresh(token);
                return ++issued == 1 ? new Session(active.accessToken(), active.refreshToken(), System.currentTimeMillis() + 64_000)
                        : new Session(active.accessToken(), "fixture-rotated", System.currentTimeMillis() + 600_000);
            }
            @Override public HomePage homePage(Session session, Identity identity, String cursor) throws Failure {
                long untilStale = session.expiresAtMs() - System.currentTimeMillis() - 60_000;
                if (untilStale > 0 && untilStale <= 4_000) SystemClock.sleep(untilStale + 10);
                return super.homePage(session, identity, cursor);
            }
        };
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.resolverForTest = (id, attempt) -> { throw new java.io.IOException("fixture"); };
            var actions = new PlaybackActionsFixture();
            MainActivity.videoActionsForTest = actions;
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                assertEquals(1, provider.refreshes.get());
                tap(scenario, "portraitSave");
                waitFor(scenario, activity -> dialogTag("savedListRow") != null, "Save loads after renewal");
                assertEquals(2, provider.refreshes.get());
                assertEquals("fixture-rotated", store.load().refreshToken());
                assertEquals("brand-page", store.load().pageId());
                assertEquals(1, actions.pickerReads.get());
                assertEquals(0, actions.saveWrites.get());
            }
        });
    }

    @Test public void reopeningAfterVideoRenewalSaveFailureRecoversWithoutTheRetiredGrant() throws Exception {
        var provider = rotationAfterHomeDenial();
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var blocked = new java.io.File(context.getNoBackupFilesDir(), "youtube-sign-in/login.new");
        var obstruction = new java.io.File(blocked, "obstruction");
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            var dispatched = new AtomicInteger();
            var completed = new CountDownLatch(1);
            try {
                try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                    await(scenario, "Recommended");
                    scenario.onActivity(activity -> signInModel(activity).refreshHome());
                    waitFor(scenario, activity -> signInModel(activity).homeFailed, "Home refresh denies access");
                    assertTrue(blocked.mkdir());
                    assertTrue(obstruction.createNewFile());
                    scenario.onActivity(activity -> {
                        var model = signInModel(activity);
                        model.runVideoAction(model.selected, () -> false, true,
                                (active, cancelled) -> dispatched.incrementAndGet(), result -> completed.countDown());
                    });
                    assertTrue(completed.await(5, TimeUnit.SECONDS));
                    assertEquals(2, provider.refreshes.get());
                    assertEquals(0, dispatched.get());
                    assertTrue("The prior encrypted login is still on disk", "refresh-fixture".equals(store.load().refreshToken()));
                }
                assertTrue(obstruction.delete());
                assertTrue(blocked.delete());
                try (var reopened = ActivityScenario.launch(MainActivity.class)) {
                    await(reopened, "Recommended");
                    assertEquals("Only restoration and the explicit renewal may use the old grant", 2, provider.oldTokenRequests.get());
                    assertTrue("The replacement grant is durable", "replacement-fixture".equals(store.load().refreshToken()));
                    assertEquals("brand-page", store.load().pageId());
                }
            } finally {
                obstruction.delete();
                blocked.delete();
            }
        });
    }

    @Test public void queuedVideoAndWatchWorkCannotAdoptAnUnstoredSession() throws Exception {
        var provider = rotationAfterHomeDenial();
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var blocked = new java.io.File(context.getNoBackupFilesDir(), "youtube-sign-in/login.new");
        var obstruction = new java.io.File(blocked, "obstruction");
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            var entered = new CountDownLatch(3);
            var releaseWorkers = new CountDownLatch(1);
            var completed = new CountDownLatch(2);
            var videoDispatches = new AtomicInteger();
            var watchDispatches = new AtomicInteger();
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "Recommended");
                try {
                    scenario.onActivity(activity -> {
                        var model = signInModel(activity);
                        for (int i = 0; i < 2; ++i) model.runVideoAction(model.selected, () -> false, false,
                                (active, cancelled) -> { entered.countDown(); releaseWorkers.await(); return null; },
                                ignored -> {});
                        model.reportWatch(model.selected, () -> false,
                                (api, active, cancelled) -> { entered.countDown(); releaseWorkers.await(); return null; },
                                ignored -> {});
                    });
                    assertTrue("All video and watch workers are occupied", entered.await(5, TimeUnit.SECONDS));
                    scenario.onActivity(activity -> {
                        var model = signInModel(activity);
                        model.runVideoAction(model.selected, () -> false, true,
                                (active, cancelled) -> videoDispatches.incrementAndGet(), ignored -> completed.countDown());
                        model.reportWatch(model.selected, () -> false,
                                (api, active, cancelled) -> watchDispatches.incrementAndGet(), ignored -> completed.countDown());
                        model.refreshHome();
                    });
                    waitFor(scenario, activity -> signInModel(activity).homeFailed, "first Home refresh denies access");
                    assertTrue(blocked.mkdir());
                    assertTrue(obstruction.createNewFile());
                    scenario.onActivity(activity -> signInModel(activity).refreshHome());
                    waitFor(scenario, activity -> signInModel(activity).homeFailed, "second Home refresh cannot persist the rotated grant");
                    assertEquals(2, provider.refreshes.get());
                    assertTrue("The replacement grant is not yet durable", "refresh-fixture".equals(store.load().refreshToken()));
                    releaseWorkers.countDown();
                    assertTrue("Both queued requests complete", completed.await(5, TimeUnit.SECONDS));
                    assertEquals("Queued video and watch dispatch counts", List.of(0, 0),
                            List.of(videoDispatches.get(), watchDispatches.get()));
                } finally {
                    releaseWorkers.countDown();
                    obstruction.delete();
                    blocked.delete();
                    scenario.onActivity(activity -> signInModel(activity).signOut());
                    await(scenario, "Connect your YouTube account");
                    assertNull(store.load());
                }
            }
        });
    }

    private static Fake rotationAfterHomeDenial() {
        return new Fake(false) {
            @Override public Session refresh(String token) throws Failure {
                refreshes.incrementAndGet();
                if ("refresh-fixture".equals(token)) {
                    int oldRequests = oldTokenRequests.incrementAndGet();
                    if (oldRequests == 1) return Fake.session();
                    if (oldRequests != 2) throw new Failure(Problem.REFRESH_GRANT_REJECTED);
                } else if (!"replacement-fixture".equals(token)) {
                    throw new Failure(Problem.REFRESH_GRANT_REJECTED);
                }
                return new Session("replacement-access", "replacement-fixture", Fake.expiry());
            }
            @Override public HomePage homePage(Session session, Identity identity, String cursor) throws Failure {
                if (homeReads.get() == 1) {
                    homeReads.incrementAndGet();
                    throw new Failure(Problem.AUTH_REQUIRED);
                }
                return super.homePage(session, identity, cursor);
            }
        };
    }

    private static SignInModel signInModel(MainActivity activity) {
        return new androidx.lifecycle.ViewModelProvider(activity).get(SignInModel.class);
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void unconfirmedCreateShowsReconciledRowsWithoutASecondWriteOrReload() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.resolverForTest = (id, attempt) -> { throw new java.io.IOException("fixture"); };
            var actions = new PlaybackActionsFixture() {
                @Override public VideoAccountClient.PlaylistChange createPlaylist(YouTubeAuth.Session s, YouTubeAuth.Identity i,
                        String video, String title, VideoAccountClient.Visibility visibility, java.util.function.BooleanSupplier guard) {
                    var created = super.createPlaylist(s, i, video, title, visibility, guard);
                    return created == null ? null : new VideoAccountClient.PlaylistChange(created.rows(), false);
                }
            };
            MainActivity.videoActionsForTest = actions;
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                tap(scenario, "portraitSave");
                waitFor(scenario, activity -> dialogTag("newPlaylist") != null, "editable playlists");
                scenario.onActivity(activity -> {
                    assertTrue(dialogTag("newPlaylist").performClick());
                    ((EditText) dialogTag("playlistTitle")).setText("Reconciled list");
                    assertTrue(dialogTag("createPlaylist").performClick());
                });
                waitFor(scenario, activity -> {
                    View close = dialogTag("closeSavePicker");
                    if (close == null) return false;
                    View root = close.getRootView();
                    return visible(root, "Reconciled list") && visible(root, activity.getString(R.string.playback_create_unconfirmed));
                }, "warning and freshly reconciled playlist shown together");
                assertEquals(1, actions.creates.get());
                assertEquals(1, actions.pickerReads.get());
                scenario.onActivity(activity -> assertNull(dialogTag("reloadPlaylists")));
            }
        });
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void unconfirmedMembershipKeepsRowsAndRechecksWithoutAnotherWrite() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.resolverForTest = (id, attempt) -> { throw new java.io.IOException("fixture"); };
            var actions = new PlaybackActionsFixture() {
                @Override public VideoAccountClient.PlaylistChange changeMembership(YouTubeAuth.Session s,
                        YouTubeAuth.Identity i, String video, String id, boolean wanted,
                        java.util.function.BooleanSupplier guard) {
                    super.changeMembership(s, i, video, id, wanted, guard);
                    return new VideoAccountClient.PlaylistChange(null, false);
                }
            };
            MainActivity.videoActionsForTest = actions;
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                tap(scenario, "portraitSave");
                waitFor(scenario, activity -> dialogTag("savedListRow") != null, "editable playlist");
                scenario.onActivity(activity -> assertTrue(dialogTag("savedListRow").performClick()));
                waitFor(scenario, activity -> {
                    View close = dialogTag("closeSavePicker");
                    return close != null && visible(close.getRootView(), activity.getString(R.string.playback_save_unconfirmed));
                }, "unconfirmed edit");
                scenario.onActivity(activity -> {
                    View row = dialogTag("savedListRow");
                    assertNotNull("An inconclusive edit must keep the affected playlist visible", row);
                    assertTrue(hasState(row, activity.getString(R.string.playback_action_unknown)));
                    assertTrue(dialogTag("recheckSavedList").performClick());
                });
                waitFor(scenario, activity -> hasState(dialogTag("savedListRow"), activity.getString(R.string.playback_saved)),
                        "confirmed membership after a read-only recheck");
                assertEquals(1, actions.saveWrites.get());
                assertEquals(2, actions.pickerReads.get());
            }
        });
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void inconclusiveEditsOnDifferentPlaylistsKeepBothRechecksReadOnly() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.resolverForTest = (id, attempt) -> { throw new java.io.IOException("fixture"); };
            String custom = "PL0123456789abcdefghijklmnopqrstuv";
            var actions = new PlaybackActionsFixture() {
                @Override List<VideoAccountClient.Playlist> rows() {
                    return List.of(super.rows().get(0), new VideoAccountClient.Playlist(custom, "Other list", null, false));
                }
                @Override public List<VideoAccountClient.Playlist> readPlaylists(YouTubeAuth.Session s,
                        YouTubeAuth.Identity i, String video, java.util.function.BooleanSupplier guard) {
                    return pickerReads.incrementAndGet() == 1 ? rows() : null;
                }
                @Override public VideoAccountClient.PlaylistChange changeMembership(YouTubeAuth.Session s,
                        YouTubeAuth.Identity i, String video, String id, boolean wanted,
                        java.util.function.BooleanSupplier guard) {
                    saveWrites.incrementAndGet();
                    return new VideoAccountClient.PlaylistChange("WL".equals(id) ? rows() : null, false);
                }
            };
            MainActivity.videoActionsForTest = actions;
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                tap(scenario, "portraitSave");
                waitFor(scenario, activity -> playlistRow("Other list") != null, "both playlists are loaded");
                scenario.onActivity(activity -> assertTrue(playlistRow("Watch Later").performClick()));
                waitFor(scenario, activity -> hasState(playlistRow("Watch Later"), "Not yet confirmed"), "first edit is uncertain");
                scenario.onActivity(activity -> assertTrue(playlistRow("Other list").performClick()));
                waitFor(scenario, activity -> hasState(playlistRow("Other list"), "Not yet confirmed"), "second edit is uncertain");
                scenario.onActivity(activity -> assertTrue(playlistRow("Watch Later").performClick()));
                waitFor(scenario, activity -> actions.pickerReads.get() == 2 && dialogTag("recheckSavedList") != null,
                        "failed read-only recheck preserves the picker");
                scenario.onActivity(activity -> {
                    assertTrue(hasState(playlistRow("Watch Later"), "Not yet confirmed"));
                    assertTrue(hasState(playlistRow("Other list"), "Not yet confirmed"));
                });
                assertEquals(2, actions.saveWrites.get());
            }
        });
    }

    @androidx.test.filters.SdkSuppress(minSdkVersion = 29)
    @Test public void recheckConfirmsRemovalWithoutShowingStaleSavedStatus() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.resolverForTest = (id, attempt) -> { throw new java.io.IOException("fixture"); };
            var actions = new PlaybackActionsFixture() {
                @Override public List<VideoAccountClient.Playlist> readPlaylists(YouTubeAuth.Session s,
                        YouTubeAuth.Identity i, String video, java.util.function.BooleanSupplier guard) {
                    var current = super.readPlaylists(s, i, video, guard);
                    return pickerReads.get() == 2 ? List.of(new VideoAccountClient.Playlist(
                            "WL", "Watch Later", VideoAccountClient.Visibility.PRIVATE, true)) : current;
                }
                @Override public VideoAccountClient.PlaylistChange changeMembership(YouTubeAuth.Session s,
                        YouTubeAuth.Identity i, String video, String id, boolean wanted,
                        java.util.function.BooleanSupplier guard) {
                    var stale = rows();
                    super.changeMembership(s, i, video, id, wanted, guard);
                    return new VideoAccountClient.PlaylistChange(stale, false);
                }
            };
            actions.saved = true;
            MainActivity.videoActionsForTest = actions;
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                tap(scenario, "portraitSave");
                waitFor(scenario, activity -> hasState(playlistRow("Watch Later"), "Saved"), "initially saved");
                scenario.onActivity(activity -> assertTrue(playlistRow("Watch Later").performClick()));
                waitFor(scenario, activity -> hasState(playlistRow("Watch Later"), "Not yet confirmed"), "stale removal");
                scenario.onActivity(activity -> {
                    assertFalse(visible(playlistRow("Watch Later"), "Saved"));
                    assertTrue(hasState(activity.findViewById(android.R.id.content).findViewWithTag("portraitSave"), "Not yet confirmed"));
                    assertTrue(dialogTag("recheckSavedList").performClick());
                });
                waitFor(scenario, activity -> actions.pickerReads.get() == 2 && dialogTag("recheckSavedList") != null,
                        "first recheck still shows the old membership");
                scenario.onActivity(activity -> {
                    assertTrue(hasState(playlistRow("Watch Later"), "Not yet confirmed"));
                    assertTrue(hasState(activity.findViewById(android.R.id.content).findViewWithTag("portraitSave"), "Not yet confirmed"));
                    assertTrue(dialogTag("recheckSavedList").performClick());
                });
                waitFor(scenario, activity -> {
                    View row = playlistRow("Watch Later");
                    return hasState(row, "Not saved") && visible(row, "Removed");
                }, "read-only recheck confirms removal");
                assertEquals(1, actions.saveWrites.get());
                assertEquals(3, actions.pickerReads.get());
            }
        });
    }

    private static View playlistRow(String title) {
        var close = dialogTag("closeSavePicker");
        if (close == null) return null;
        var matches = new java.util.ArrayList<View>();
        close.getRootView().findViewsWithText(matches, title, View.FIND_VIEWS_WITH_CONTENT_DESCRIPTION);
        for (var match : matches) if ("savedListRow".equals(match.getTag()) && title.contentEquals(match.getContentDescription())) return match;
        return null;
    }

    private static class PlaybackActionsFixture implements PlaybackAccountActions.Backend {
        final AtomicInteger likeWrites = new AtomicInteger(), saveWrites = new AtomicInteger(),
                creates = new AtomicInteger(), pickerReads = new AtomicInteger();
        final CountDownLatch likeEntered = new CountDownLatch(1), releaseLike = new CountDownLatch(1);
        final AtomicReference<String> identity = new AtomicReference<>();
        final AtomicReference<VideoAccountClient.Visibility> createdVisibility = new AtomicReference<>();
        volatile boolean saved;

        public Boolean readLike(YouTubeAuth.Session s, YouTubeAuth.Identity i, String video, java.util.function.BooleanSupplier guard) {
            return false;
        }
        public Boolean changeLike(YouTubeAuth.Session s, YouTubeAuth.Identity i, String video, boolean wanted,
                                  java.util.function.BooleanSupplier guard) throws InterruptedException {
            identity.set(i.pageId());
            likeWrites.incrementAndGet();
            likeEntered.countDown();
            return releaseLike.await(10, TimeUnit.SECONDS) && !guard.getAsBoolean() ? wanted : null;
        }
        public List<VideoAccountClient.Playlist> readPlaylists(YouTubeAuth.Session s, YouTubeAuth.Identity i, String video,
                                                              java.util.function.BooleanSupplier guard) {
            pickerReads.incrementAndGet();
            return rows();
        }
        public VideoAccountClient.PlaylistChange changeMembership(YouTubeAuth.Session s, YouTubeAuth.Identity i, String video,
                                                                 String id, boolean wanted, java.util.function.BooleanSupplier guard) {
            if (!id.equals("WL") || guard.getAsBoolean()) return null;
            saveWrites.incrementAndGet();
            saved = wanted;
            return new VideoAccountClient.PlaylistChange(rows(), true);
        }
        public VideoAccountClient.PlaylistChange createPlaylist(YouTubeAuth.Session s, YouTubeAuth.Identity i, String video,
                                                                String title, VideoAccountClient.Visibility visibility,
                                                                java.util.function.BooleanSupplier guard) {
            if (guard.getAsBoolean()) return null;
            creates.incrementAndGet();
            createdVisibility.set(visibility);
            return new VideoAccountClient.PlaylistChange(List.of(rows().get(0),
                    new VideoAccountClient.Playlist("PL0123456789abcdefghijklmnopqrstuv", title, visibility, true)), true);
        }
        List<VideoAccountClient.Playlist> rows() {
            return List.of(new VideoAccountClient.Playlist("WL", "Watch Later", VideoAccountClient.Visibility.PRIVATE, saved));
        }
    }

    @Test public void reopeningHomeVideoStartsAtTheLastNativePositionWithoutHistoryReporting() throws Exception {
        var provider = new ReportingFake();
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.resolverForTest = (id, attempt) -> OnlineMediaTest.fixture(id, attempt);
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "Recommended");
                scenario.onActivity(activity -> activity.findViewById(R.id.settings_button).performClick());
                await(scenario, "Update YouTube History");
                scenario.onActivity(activity -> {
                    android.widget.Switch toggle = activity.findViewById(android.R.id.content).findViewWithTag("watchHistoryToggle");
                    assertTrue(toggle.isChecked());
                    toggle.performClick();
                    assertFalse(toggle.isChecked());
                    activity.findViewById(R.id.settings_button).performClick();
                });
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                awaitOnlinePlayback(scenario);
                var original = new AtomicReference<androidx.media3.common.Player>();
                scenario.onActivity(activity -> {
                    var stage = (androidx.media3.ui.PlayerView) activity.findViewById(R.id.player);
                    original.set(stage.getPlayer());
                    original.get().pause();
                    original.get().seekTo(5000);
                });
                waitFor(scenario, activity -> original.get().getPlaybackState() == androidx.media3.common.Player.STATE_READY
                        && Math.abs(original.get().getCurrentPosition() - 5000) < 200, "settled native seek");
                tap(scenario, "closePlayer");
                scenario.onActivity(activity -> assertNull(((androidx.media3.ui.PlayerView)
                        activity.findViewById(R.id.player)).getPlayer()));
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                awaitOnlinePlayback(scenario);
                scenario.onActivity(activity -> {
                    var reopened = ((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player)).getPlayer();
                    assertNotSame(original.get(), reopened);
                    assertTrue("Reopened from Home below saved offset: " + reopened.getCurrentPosition(),
                            reopened.getCurrentPosition() >= 4800);
                });
                assertEquals(0, provider.watchStarts.get());
            }
        });
    }

    @Test public void historyCardUsesItsPartialProgressUntilTheVideoFinishes() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.resolverForTest = (id, attempt) -> OnlineMediaTest.fixture(id, attempt);
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "Recommended");
                tap(scenario, "tab:History");
                tap(scenario, "historyVideo:01234567890");
                awaitOnlinePlayback(scenario);
                scenario.onActivity(activity -> {
                    var player = ((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player)).getPlayer();
                    long expected = Math.round(player.getDuration() * .62);
                    assertTrue("History card did not use partial progress: " + player.getCurrentPosition(),
                            player.getCurrentPosition() >= expected - 200 && player.getCurrentPosition() < expected + 2000);
                    player.seekTo(player.getDuration() - 50);
                });
                waitFor(scenario, activity -> ((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player))
                        .getPlayer().getPlaybackState() == androidx.media3.common.Player.STATE_ENDED, "video completion");
                scenario.onActivity(activity -> activity.getOnBackPressedDispatcher().onBackPressed());
                tap(scenario, "historyVideo:01234567890");
                awaitOnlinePlayback(scenario);
                scenario.onActivity(activity -> assertTrue("Completed video must ignore the stale 62% card",
                        ((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player)).getPlayer().getCurrentPosition() < 4000));
            }
        });
    }

    @Test public void aSessionPositionFollowsTheVideoAcrossFeedsButNotAcrossIdentities() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.resolverForTest = (id, attempt) -> OnlineMediaTest.fixture(id, attempt);
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "tab:History");
                tap(scenario, "historyVideo:01234567890");
                awaitOnlinePlayback(scenario);
                scenario.onActivity(activity -> {
                    var player = ((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player)).getPlayer();
                    player.pause();
                    player.seekTo(5000);
                });
                waitFor(scenario, activity -> {
                    var player = ((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player)).getPlayer();
                    return player.getPlaybackState() == androidx.media3.common.Player.STATE_READY
                            && Math.abs(player.getCurrentPosition() - 5000) < 200;
                }, "settled History position");
                scenario.onActivity(activity -> activity.getOnBackPressedDispatcher().onBackPressed());
                tap(scenario, "tab:Home");
                tap(scenario, "homeVideo:01234567890");
                awaitOnlinePlayback(scenario);
                scenario.onActivity(activity -> {
                    assertTrue(((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player))
                            .getPlayer().getCurrentPosition() >= 4800);
                    activity.getOnBackPressedDispatcher().onBackPressed();
                });
                tap(scenario, "settings");
                tap(scenario, "switch");
                tap(scenario, "identity0");
                await(scenario, "Owner recommendation");
                tap(scenario, "homeVideo:01234567890");
                awaitOnlinePlayback(scenario);
                scenario.onActivity(activity -> assertTrue("Another identity must not inherit the offset",
                        ((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player)).getPlayer().getCurrentPosition() < 3500));
            }
        });
    }

    @Test public void failedPlaybackOffersRetryAndOnlyExplicitlyOpensYouTube() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            var calls = new AtomicInteger();
            var opened = new AtomicReference<URI>();
            MainActivity.browserForTest = opened::set;
            MainActivity.resolverForTest = (id, attempt) -> {
                if (calls.incrementAndGet() == 1) return null;
                return OnlineMediaTest.fixture(id, attempt);
            };
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                await(scenario, "Tuber couldn’t find playable streams for this video.");
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.CREATED);
                scenario.moveToState(androidx.lifecycle.Lifecycle.State.RESUMED);
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(R.id.root);
                    assertTrue("Failed video must remain dismissible", root.findViewWithTag("closePlayer").isShown());
                    assertTrue("Failed attempt timings must remain reachable", root.findViewWithTag("playbackProgress").isShown());
                    activity.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
                });
                waitFor(scenario, activity -> {
                    View root = activity.findViewById(R.id.root);
                    return root.getWidth() > root.getHeight();
                }, "short landscape window");
                scenario.onActivity(activity -> {
                    for (int id : new int[]{R.id.retry_online, R.id.open_youtube}) {
                        View button = activity.findViewById(id);
                        var bounds = new android.graphics.Rect();
                        assertTrue("Failure action must be visible", button.getGlobalVisibleRect(bounds));
                        assertEquals("Failure action must not be clipped", button.getHeight(), bounds.height());
                    }
                });
                assertNull(opened.get());
                tap(scenario, "openYouTube");
                assertEquals(URI.create("https://www.youtube.com/watch?v=ZYXWVUTSRQP"), opened.get());
                tap(scenario, "retryOnline");
                awaitOnlinePlayback(scenario);
                assertEquals(2, calls.get());
            }
        });
    }

    @Test public void onlineCaptionsLoadOnChoiceAndFollowTheNativeClock() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            var requests = new AtomicInteger();
            var autoDispatched = new CountDownLatch(1);
            var releaseAuto = new CountDownLatch(1);
            var autoReturned = new CountDownLatch(1);
            var autoCall = new AtomicReference<okhttp3.Call>();
            MainActivity.resolverForTest = (id, attempt) -> OnlineMediaTest.captionFixture(id, attempt, chain -> {
                requests.incrementAndGet();
                var request = chain.request();
                assertEquals("www.youtube.com", request.url().host());
                assertEquals(id, request.url().queryParameter("v"));
                assertEquals("3", request.url().queryParameter("fmt"));
                assertEquals("3", request.url().queryParameter("format"));
                assertNull(request.header("Authorization"));
                assertNull(request.header("Cookie"));
                if ("fr".equals(request.url().queryParameter("lang"))) {
                    autoCall.set(chain.call());
                    autoDispatched.countDown();
                    try {
                        if (!releaseAuto.await(5, TimeUnit.SECONDS)) throw new java.io.IOException("Fixture timed out");
                    } catch (InterruptedException ignored) {
                        throw new java.io.InterruptedIOException();
                    } finally { autoReturned.countDown(); }
                }
                var body = okhttp3.ResponseBody.create("<timedtext><body><p t='0' d='4000'>First &amp; line</p>"
                        + "<p t='1000' d='1000'><s>Overlap</s><br/>second line</p>"
                        + "<p t='4000' d='2000'>One<br/>Two<br/>Three</p></body></timedtext>", null);
                return new okhttp3.Response.Builder().request(request).protocol(okhttp3.Protocol.HTTP_1_1)
                        .code(200).message("OK").body(body).build();
            });
            var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                awaitOnlinePlayback(scenario);
                scenario.onActivity(activity -> {
                    var p = ((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player)).getPlayer();
                    p.pause();
                    p.seekTo(1500);
                });
                tap(scenario, "playerAction:captions");
                var menu = PlaybackTest.awaitWindow(ui, "French (auto-generated)");
                assertEquals(0, requests.get());
                assertTrue(menu.findAccessibilityNodeInfosByText("Off").get(0).isChecked());
                assertTrue(menu.findAccessibilityNodeInfosByText("English").get(0)
                        .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK));
                await(scenario, "Overlap\nsecond line");
                awaitReadyForCaptionLayout(scenario);
                assertCompactPortraitCaptions(scenario);
                scenario.onActivity(activity -> ((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player))
                        .getPlayer().seekTo(4500));
                await(scenario, "One\nTwo\nThree");
                awaitReadyForCaptionLayout(scenario);
                assertCompactDockCaptions(scenario);
                scenario.onActivity(activity -> ((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player))
                        .getPlayer().seekTo(2500));
                await(scenario, "First & line");
                tap(scenario, "playerAction:quality");
                var quality = PlaybackTest.awaitWindow(ui, "90p");
                assertTrue(quality.findAccessibilityNodeInfosByText("90p").get(0)
                        .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK));
                waitFor(scenario, activity -> ((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player))
                        .getPlayer().getVideoSize().height == 90, "manual quality reaches renderer");
                await(scenario, "First & line");
                tap(scenario, "playerAction:captions");
                menu = PlaybackTest.awaitWindow(ui, "English");
                assertTrue(menu.findAccessibilityNodeInfosByText("English").get(0).isChecked());
                assertEquals(1, requests.get());
                assertTrue(menu.findAccessibilityNodeInfosByText("French (auto-generated)").get(0)
                        .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK));
                assertTrue(autoDispatched.await(5, TimeUnit.SECONDS));
                await(scenario, "Loading captions…");
                tap(scenario, "playerAction:captions");
                menu = PlaybackTest.awaitWindow(ui, "French (auto-generated)");
                assertTrue(menu.findAccessibilityNodeInfosByText("Off").get(0)
                        .performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK));
                waitFor(scenario, activity -> autoCall.get().isCanceled(), "Off cancels the selected track download");
                releaseAuto.countDown();
                assertTrue(autoReturned.await(5, TimeUnit.SECONDS));
                waitFor(scenario, activity -> {
                    View caption = activity.findViewById(R.id.player_overlay).findViewWithTag("playerCaptionText");
                    return caption != null && !caption.isShown();
                }, "caption hidden after Off");
                assertEquals(2, requests.get());
            } finally { releaseAuto.countDown(); }
        });
    }

    @Test public void windowedLandscapeScrollsToOnlineTitlePublisherAndDescription() throws Exception {
        String description = "Description from the fixture player response.\n".repeat(30) + "End of description.";
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.resolverForTest = (id, attempt) -> OnlineMediaTest.fixture(id, attempt, description);
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                awaitOnlinePlayback(scenario);
                scenario.onActivity(activity -> {
                    ((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player)).getPlayer().pause();
                    activity.setRequestedOrientation(android.content.pm.ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE);
                });
                PlaybackTest.awaitWindowedLandscape(scenario);
                scenario.onActivity(activity -> {
                    assertTrue("The description remains in the landscape layout", activity.findViewById(R.id.online_description).isShown());
                    assertFalse(activity.findViewById(R.id.online_title).getGlobalVisibleRect(new android.graphics.Rect()));
                });
                PlaybackTest.swipeUpInPlayer(scenario);
                scenario.onActivity(activity -> {
                    androidx.core.widget.NestedScrollView scroll = activity.findViewById(R.id.local_player);
                    assertTrue("A swipe starting on the video scrolls the page", scroll.getScrollY() > 0);
                    scroll.scrollTo(0, activity.findViewById(R.id.player_overlay).getHeight());
                    int[] fields = {R.id.online_title, R.id.online_channel, R.id.online_description};
                    for (int id : fields) {
                        TextView field = activity.findViewById(id);
                        assertTrue(field.length() > 0);
                        assertTrue("Scrolling reveals " + field.getResources().getResourceEntryName(id) + " at offset " + scroll.getScrollY(),
                                field.getGlobalVisibleRect(new android.graphics.Rect()));
                    }
                    TextView text = activity.findViewById(R.id.online_description);
                    assertEquals(description, text.getText().toString());
                    scroll.scrollTo(0, scroll.getChildAt(0).getHeight());
                    var visible = new android.graphics.Rect();
                    assertTrue(text.getLocalVisibleRect(visible));
                    assertTrue("The last rendered description line can be read", visible.bottom >= text.getHeight());
                });
            }
        });
    }

    @Test public void progressCopiesCollapsedDiscoveryAndRetryStartsFresh() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            var calls = new AtomicInteger();
            var release = new CountDownLatch(1);
            MainActivity.resolverForTest = (id, attempt) -> {
                int call = calls.incrementAndGet();
                if (call == 2) return null;
                if (call != 1) return OnlineMediaTest.fixture(id, attempt);
                try {
                    if (!release.await(10, TimeUnit.SECONDS)) throw new AssertionError("Progress never opened");
                    return OnlineMediaTest.incompatibleFixture(id, attempt);
                } catch (InterruptedException ignored) { return null; }
            };
            var instrumentation = InstrumentationRegistry.getInstrumentation();
            var ui = instrumentation.getUiAutomation();
            String phase = "progress-open";
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                tap(scenario, "playbackProgress");
                var starting = PlaybackTest.awaitWindow(ui, "Starting playback");
                phase = "progress-expand-discovery";
                PlaybackTest.clickFlyoutChoice(starting, "Find video streams");
                release.countDown();
                phase = "progress-incompatible-outcome";
                PlaybackTest.awaitWindow(ui, "No compatible audio and video found");
                PlaybackTest.awaitWindow(ui, "Compatible tracks: 0 video · 1 audio");
                PlaybackTest.awaitWindow(ui, "Includes the YouTube video ID. Review before sharing an unlisted video.");
                phase = "progress-initial-copy";
                String initial = copyPlaybackSummary(scenario, ui);
                assertOnlineReproductionContext(initial, "Initial");
                assertTrue(initial.contains("\nStartup: No compatible audio and video found\n"));
                assertFalse(initial.contains("Previous attempt startup:"));
                phase = "progress-initial-escape";
                assertProgressEscape(scenario, "Retry playback");
                phase = "progress-first-retry";
                tap(scenario, "playbackProgress");
                retryFromProgress(ui, "Couldn’t start playback");
                phase = "progress-first-retry-copy";
                String firstRetry = copyPlaybackSummary(scenario, ui);
                assertOnlineReproductionContext(firstRetry, "Retry 1");
                assertTrue(firstRetry.contains("\nPrevious attempt startup: No compatible audio and video found\n"));
                assertTrue(firstRetry.contains("\nStartup: Couldn’t start playback\n"));
                phase = "progress-retry-ready";
                retryFromProgress(ui, "Playback started");
                awaitOnlinePlayback(scenario);
                assertEquals(3, calls.get());
                phase = "progress-retry-collapsed";
                // Retry opens the new attempt, not the old expanded panel.
                var progress = PlaybackTest.awaitWindow(ui, "Copy startup summary");
                assertTrue(progress.findAccessibilityNodeInfosByText("Prepare media source").isEmpty());
                phase = "progress-retry-copy";
                String next = copyPlaybackSummary(scenario, ui);
                assertOnlineReproductionContext(next, "Retry 2");
                assertTrue(next.contains("\nStartup: Playback started\n"));
                assertTrue(next.contains("\nPrevious attempt startup: Couldn’t start playback\n"));
                assertTrue(next.contains("Prepare media source:"));
                assertTrue(next.contains("Formats inspected: 2"));
                assertTrue(next.contains("Compatible tracks: 1 video · 1 audio"));
                assertFalse(next.contains("No compatible audio and video found"));
                assertFalse(next.contains("Failed"));
                phase = "progress-retry-expand";
                PlaybackTest.clickFlyoutChoice(PlaybackTest.awaitWindow(ui, "Find video streams"), "Find video streams");
                PlaybackTest.awaitWindow(ui, "Prepare media source");
                assertFalse(PlaybackTest.awaitWindow(ui, "Copy startup summary")
                        .findAccessibilityNodeInfosByText("Copy startup summary").isEmpty());
                phase = "progress-retry-escape";
                assertProgressEscape(scenario, "Copy startup summary");
                scenario.onActivity(activity -> assertNotNull(
                        ((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player)).getPlayer()));
                phase = "progress-reopen";
                tap(scenario, "closePlayer");
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                awaitOnlinePlayback(scenario);
                tap(scenario, "playbackProgress");
                String reopened = copyPlaybackSummary(scenario, ui);
                assertOnlineReproductionContext(reopened, "Initial");
                assertFalse(reopened.contains("Previous attempt startup:"));
            } catch (AssertionError | RuntimeException failure) {
                throw new PhoneUiStageFailure(phase, failure);
            } finally {
                release.countDown();
            }
        });
    }

    @Test public void progressCopiesSanitizedReadFailuresByTrackAndClearsThemOnRetry() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            var calls = new AtomicInteger();
            MainActivity.resolverForTest = (id, attempt) -> calls.incrementAndGet() == 1
                    ? OnlineMediaTest.rejectedRangeFixture(id, attempt) : OnlineMediaTest.fixture(id, attempt);
            var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                tap(scenario, "playbackProgress");
                PlaybackTest.awaitWindow(ui, "Retry playback");
                String failed = copyPlaybackSummary(scenario, ui);
                assertTrue(failed.matches("(?s).*App version: 0\\.1\\.[0-9]+(-dev)?\\n.*"));
                assertTrue("Missing video HTTP failure", failed.contains("Video first range failure: HTTP 403"));
                assertTrue("Missing changed retry failure", failed.contains("Video latest range failure: HTTP 429"));
                assertTrue("Missing audio range rejection", failed.contains("Audio first range failure: Unexpected byte range (HTTP 206)"));
                assertFalse(failed.contains("googlevideo.com"));
                assertOnlineReproductionContext(failed, "Initial");
                assertFalse(failed.contains("private-response-phrase"));
                assertFalse(failed.contains("/8192"));

                PlaybackTest.clickFlyoutChoice(PlaybackTest.awaitWindow(ui, "Retry playback"), "Retry playback");
                awaitOnlinePlayback(scenario);
                String next = copyPlaybackSummary(scenario, ui);
                assertFalse(next.contains("range failure"));
                assertEquals(2, calls.get());
            }
        });
    }

    @Test public void progressDoesNotReportTheAudioLoadCanceledByAVideoFailure() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            var interrupted = new CountDownLatch(1);
            MainActivity.resolverForTest = (id, attempt) -> OnlineMediaTest.interruptedSiblingFixture(id, attempt, interrupted);
            var ui = InstrumentationRegistry.getInstrumentation().getUiAutomation();
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                tap(scenario, "playbackProgress");
                PlaybackTest.awaitWindow(ui, "Retry playback");
                assertTrue("The failing video must interrupt a pending audio read", interrupted.await(5, TimeUnit.SECONDS));
                String result = copyPlaybackSummary(scenario, ui);
                assertTrue(result.contains("Video first range failure: HTTP 403"));
                assertFalse(result.contains("Audio first range failure"));
            }
        });
    }

    private static void assertOnlineReproductionContext(String summary, String attempt) {
        assertTrue(summary.contains("\nYouTube video ID: ZYXWVUTSRQP\n"));
        assertTrue(summary.contains("\nPlayback attempt: " + attempt + "\n"));
        assertTrue(summary.contains("\nCPU load before/after retry (if known): [add here]\n"));
        assertFalse(summary.contains("https://"));
        assertFalse(summary.contains("googlevideo.com"));
        assertFalse(summary.contains("brand-page"));
        assertFalse(summary.contains("refresh-fixture"));
    }

    private static String copyPlaybackSummary(ActivityScenario<MainActivity> scenario, android.app.UiAutomation ui) {
        var window = PlaybackTest.awaitWindow(ui, "Copy startup summary");
        var copied = new java.util.concurrent.CompletableFuture<android.content.ClipData>();
        var remove = new AtomicReference<Runnable>();
        scenario.onActivity(activity -> {
            var clipboard = activity.getSystemService(android.content.ClipboardManager.class);
            clipboard.setPrimaryClip(android.content.ClipData.newPlainText("Pending fixture copy", ""));
            String title = activity.getString(R.string.playback_progress_summary_title);
            android.content.ClipboardManager.OnPrimaryClipChangedListener listener = () -> {
                var value = clipboard.getPrimaryClip();
                if (value != null && title.contentEquals(value.getDescription().getLabel())) copied.complete(value);
            };
            clipboard.addPrimaryClipChangedListener(listener);
            remove.set(() -> clipboard.removePrimaryClipChangedListener(listener));
        });
        try {
            PlaybackTest.clickFlyoutChoice(window, "Copy startup summary");
            var clip = copied.get(5, TimeUnit.SECONDS);
            assertTrue(clip.getDescription().getExtras().getBoolean("android.content.extra.IS_SENSITIVE"));
            return clip.getItemAt(0).getText().toString();
        } catch (InterruptedException interrupted) {
            Thread.currentThread().interrupt();
            throw new AssertionError("Interrupted awaiting the startup-summary clipboard event", interrupted);
        } catch (java.util.concurrent.TimeoutException | java.util.concurrent.ExecutionException failure) {
            throw new AssertionError("The startup-summary clipboard event did not arrive", failure);
        } finally {
            InstrumentationRegistry.getInstrumentation().runOnMainSync(remove.get());
        }
    }

    private static void retryFromProgress(android.app.UiAutomation ui, String outcome) {
        var previous = PlaybackTest.awaitWindow(ui, "Retry playback");
        awaitProgressWindowChange(ui, () -> PlaybackTest.clickFlyoutChoice(previous, "Retry playback"), root ->
                root.getWindowId() != previous.getWindowId()
                        && !root.findAccessibilityNodeInfosByText("Copy startup summary").isEmpty()
                        && !root.findAccessibilityNodeInfosByText(outcome).isEmpty(), outcome);
    }

    private static void awaitProgressWindowChange(android.app.UiAutomation ui, Runnable action,
            java.util.function.Predicate<android.view.accessibility.AccessibilityNodeInfo> ready, String phase) {
        try {
            var event = ui.executeAndWaitForEvent(action, update -> {
                var root = ui.getRootInActiveWindow();
                return root != null && "com.everyonesoftware.yourtube".equals(root.getPackageName()) && ready.test(root);
            }, 5_000);
            event.recycle();
        } catch (java.util.concurrent.TimeoutException timeout) {
            throw new AssertionError("No playback progress window event for " + phase, timeout);
        }
    }

    private static void assertProgressEscape(ActivityScenario<MainActivity> scenario, String footerAction) {
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        var ui = instrumentation.getUiAutomation();
        instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_TAB);
        var node = PlaybackTest.awaitWindow(ui, footerAction).findAccessibilityNodeInfosByText(footerAction).get(0);
        if (!node.isFocused()) assertTrue(node.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_FOCUS));
        instrumentation.waitForIdleSync();
        assertTrue(PlaybackTest.awaitWindow(ui, footerAction).findAccessibilityNodeInfosByText(footerAction).get(0).isFocused());
        int popupId = node.getWindowId();
        awaitProgressWindowChange(ui, () -> instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_ESCAPE),
                root -> root.getWindowId() != popupId && root.findAccessibilityNodeInfosByText(footerAction).isEmpty(),
                "Escape returns to the player window");
        PlaybackTest.awaitPlayerWindowFocus(scenario);
        scenario.onActivity(activity -> assertTrue(activity.findViewById(R.id.root)
                .findViewWithTag("playbackProgress").isFocused()));
    }

    @Test public void closingLoadingVideoCancelsItsAttemptBeforeAnotherCardPlays() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            var old = new AtomicReference<PublicVideoSource.Attempt>();
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var returned = new CountDownLatch(1);
            MainActivity.resolverForTest = (id, attempt) -> {
                var fixture = OnlineMediaTest.fixture(id, attempt);
                if (id.equals("ZYXWVUTSRQP")) {
                    old.set(attempt);
                    entered.countDown();
                    release.await(10, TimeUnit.SECONDS);
                    returned.countDown();
                }
                return fixture;
            };
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                tap(scenario, "closePlayer");
                assertTrue(old.get().cancelled());
                tap(scenario, "homeVideo:01234567890");
                awaitOnlinePlayback(scenario);
                var active = new AtomicReference<androidx.media3.common.Player>();
                scenario.onActivity(a -> active.set(((androidx.media3.ui.PlayerView) a.findViewById(R.id.player)).getPlayer()));
                release.countDown();
                assertTrue(returned.await(5, TimeUnit.SECONDS));
                waitFor(scenario, a -> {
                    var p = ((androidx.media3.ui.PlayerView) a.findViewById(R.id.player)).getPlayer();
                    return p == active.get() && p.getCurrentPosition() > 1500;
                }, "replacement is still advancing after the obsolete resolver returns");
            } finally { release.countDown(); }
        });
    }

    @Test public void closingBeforeOpeningIdentityChooserCancelsPendingPlayback() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            var active = new AtomicReference<PublicVideoSource.Attempt>();
            var entered = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            MainActivity.resolverForTest = (id, attempt) -> {
                active.set(attempt);
                entered.countDown();
                release.await(10, TimeUnit.SECONDS);
                return OnlineMediaTest.fixture(id, attempt);
            };
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                assertTrue(entered.await(5, TimeUnit.SECONDS));
                tap(scenario, "closePlayer");
                assertTrue("Closing must cancel the pending resolver", active.get().cancelled());
                tap(scenario, "settings");
                tap(scenario, "switch");
                await(scenario, "Choose an identity");
                assertTrue(active.get().cancelled());
            } finally { release.countDown(); }
        });
    }

    @Test public void publicVideoLivePlayback() throws Exception {
        boolean live = "true".equals(InstrumentationRegistry.getArguments().getString("publicPlayback"));
        var provider = new Fake(false);
        if (live) provider.homeVideoId = "jNQXAC9IVRw";
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            if (live) MainActivity.resolverForTest = null;
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "homeVideo:" + provider.homeVideoId);
                awaitOnlinePlayback(scenario);
                scenario.onActivity(a -> {
                    var p = ((androidx.media3.ui.PlayerView) a.findViewById(R.id.player)).getPlayer();
                    p.pause();
                    p.seekTo(8000);
                });
                waitFor(scenario, a -> {
                    var p = ((androidx.media3.ui.PlayerView) a.findViewById(R.id.player)).getPlayer();
                    return p != null && p.getPlaybackState() == androidx.media3.common.Player.STATE_READY
                            && !p.getPlayWhenReady() && Math.abs(p.getCurrentPosition() - 8000) < 250;
                }, "paused online seek landing");
            }
        });
    }

    @Test public void identitySaveNetworkFailureCanBeRetriedFromHome() throws Exception {
        Fake provider = new Fake(false);
        provider.failSelectionRefresh = true;
        withFixture(provider, store -> {
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "signin");
                tap(scenario, "browser");
                returnFromBrowser(scenario);
                tap(scenario, "identity1");
                tap(scenario, "retry");
                await(scenario, "A recommendation");
                assertEquals("brand-page", store.load().pageId());
                assertEquals(2, provider.refreshes.get());
                assertEquals(0, provider.historyReads.get());
            }
        });
    }

    @Test public void switchingIdentityDoesNotReadHistoryBeforeHome() throws Exception {
        Fake provider = new Fake(false);
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "A recommendation");
                tap(scenario, "settings");
                tap(scenario, "switch");
                tap(scenario, "identity0");
                tap(scenario, "tab:Home");
                await(scenario, "Owner recommendation");
                assertEquals(0, provider.historyReads.get());
                assertNull(store.load().pageId());
            }
        });
    }

    @Test public void homeCardsShowPublicationAgesWhenKnown() throws Exception {
        Fake provider = new Fake(false);
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "1 day ago");
                await(scenario, "1 week ago");
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    View recommended = root.findViewWithTag("homeVideo:" + provider.homeVideoId);
                    View shortVideo = root.findViewWithTag("homeVideo:QWERTYUIOPA");
                    assertTrue(recommended.getContentDescription().toString().contains("1 day ago"));
                    assertTrue(shortVideo.getContentDescription().toString().contains("1 week ago"));
                    TextView channel = textWithin(recommended, "Channel");
                    TextView age = textWithin(recommended, "1 day ago");
                    assertEquals(channel.getTop(), age.getTop());
                    assertTrue("Age should sit next to the channel, not at the far edge",
                            age.getLeft() - channel.getLeft() <= channel.getPaint().measureText("Channel") + PhoneTheme.dp(channel, 20));
                    assertNull(recommended.getTooltipText());
                    assertNotNull(shortVideo.getTooltipText());
                });
            }
        });
    }

    private static TextView textWithin(View root, String text) {
        if (root instanceof TextView label && text.contentEquals(label.getText())) return label;
        if (root instanceof android.view.ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                TextView found = textWithin(group.getChildAt(i), text);
                if (found != null) return found;
            }
        }
        return null;
    }

    @Test public void publicationAgeFollowsTheVideoIntoThePlayerAndBackToHome() throws Exception {
        Fake provider = new Fake(false);
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.resolverForTest = (id, attempt) -> null;
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "1 day ago");
                tap(scenario, "homeVideo:" + provider.homeVideoId);
                scenario.onActivity(activity -> {
                    TextView byline = activity.findViewById(R.id.online_channel);
                    assertTrue("Now playing should show the publication age",
                            byline.getText().toString().contains("1 day ago"));
                });
                tap(scenario, "closePlayer");
                scenario.onActivity(activity -> {
                    assertTrue(visible(activity.findViewById(R.id.account_content), "1 day ago"));
                    assertNull(((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player)).getPlayer());
                });
            }
        });
    }

    @Test public void historyMissingDatesUsePublicMetadataAcrossSearchAndPlayback() throws Exception {
        Fake provider = new Fake(false);
        provider.sharedHomeVideoAge = "1 day ago";
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.resolverForTest = (id, attempt) -> null;
            var requests = new AtomicInteger();
            var unexpected = new AtomicBoolean();
            var releaseDate = new CountDownLatch(1);
            String date = java.time.LocalDate.now().minusWeeks(1).toString();
            VideoPublicationDates.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
                var request = chain.request();
                String id = request.url().queryParameter("v");
                if ("01234567890".equals(id)) {
                    requests.incrementAndGet();
                    if (!request.url().toString().equals("https://www.youtube.com/watch?v=01234567890&hl=en")
                            || request.header("Authorization") != null || request.header("Cookie") != null
                            || request.header("Referer") != null || !request.method().equals("GET")) unexpected.set(true);
                    try {
                        if (!releaseDate.await(5, TimeUnit.SECONDS)) throw new java.io.IOException("Date fixture timed out");
                    } catch (InterruptedException e) {
                        Thread.currentThread().interrupt();
                        throw new java.io.IOException(e);
                    }
                }
                String canonical = "01234567890".equals(id) ? id : "ABCDEFGHIJK";
                String html = "<head><link rel=\"canonical\" href=\"https://www.youtube.com/watch?v=" + canonical
                        + "\"><meta itemprop=\"datePublished\" content=\"" + date + "\"></head>";
                return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(ResponseBody.create(html, MediaType.get("text/html"))).build();
            }).build();
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "tab:History");
                await(scenario, "Brand history");
                var originalCard = new AtomicReference<View>();
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    originalCard.set(root.findViewWithTag("historyVideo:01234567890"));
                    assertFalse(visible(originalCard.get(), "1 week ago"));
                });
                waitFor(scenario, activity -> requests.get() == 1, "History publication request");
                releaseDate.countDown();
                await(scenario, "1 week ago");
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    var card = root.findViewWithTag("historyVideo:01234567890");
                    assertSame(originalCard.get(), card);
                    assertTrue(visible(card, "1 week ago"));
                    assertTrue(card.getContentDescription().toString().contains("1 week ago, 62% watched"));
                    assertFalse(visible(root.findViewWithTag("historyVideo:abcdefghijk"), "1 week ago"));
                });
                search(scenario, "Brand");
                await(scenario, "1 week ago");
                tap(scenario, "historyVideo:01234567890");
                scenario.onActivity(activity -> {
                    TextView byline = activity.findViewById(R.id.online_channel);
                    assertEquals("Channel · 1 week ago", byline.getText().toString());
                });
                tap(scenario, "closePlayer");
                scenario.onActivity(activity -> assertTrue(visible(activity.findViewById(R.id.account_content), "1 week ago")));
                assertEquals(1, requests.get());
                assertFalse(unexpected.get());
            } finally {
                releaseDate.countDown();
            }
        });
    }

    private static void pullToRefresh(ActivityScenario<MainActivity> scenario) {
        var origin = new int[2];
        var distance = new AtomicInteger();
        scenario.onActivity(activity -> {
            View scroll = activity.findViewById(R.id.account_scroll);
            scroll.scrollTo(0, 0);
            scroll.getLocationOnScreen(origin);
            origin[0] += scroll.getWidth() / 2;
            origin[1] += PhoneTheme.dp(scroll, 24);
            distance.set(Math.min(PhoneTheme.dp(scroll, 250), scroll.getHeight() / 2));
        });
        var instrumentation = InstrumentationRegistry.getInstrumentation();
        long down = SystemClock.uptimeMillis();
        for (int step = 0; step <= 12; step++) {
            int action = step == 0 ? MotionEvent.ACTION_DOWN : step == 12 ? MotionEvent.ACTION_UP : MotionEvent.ACTION_MOVE;
            var event = MotionEvent.obtain(down, SystemClock.uptimeMillis(), action,
                    origin[0], origin[1] + distance.get() * step / 12f, 0);
            event.setSource(android.view.InputDevice.SOURCE_TOUCHSCREEN);
            try { instrumentation.sendPointerSync(event); }
            finally { event.recycle(); }
            SystemClock.sleep(16);
        }
    }

    @Test public void homeRefreshResultDoesNotDetachHistorySearch() throws Exception {
        Fake provider = new Fake(false);
        provider.holdHomeRefresh = true;
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "Recommended");
                tap(scenario, "tab:History");
                await(scenario, "Brand history");
                tap(scenario, "tab:Home");
                pullToRefresh(scenario);
                assertTrue(provider.started.await(5, TimeUnit.SECONDS));
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    assertNull(root.findViewWithTag("homeRefresh"));
                    assertTrue(visible(root, "A recommendation"));
                });
                tap(scenario, "tab:History");
                var search = new AtomicReference<EditText>();
                tap(scenario, "browseSearchToggle");
                scenario.onActivity(activity -> {
                    EditText field = activity.findViewById(android.R.id.content).findViewWithTag("historySearch");
                    field.requestFocus();
                    field.setText("Brand");
                    field.setSelection(2);
                    search.set(field);
                });
                provider.release.countDown();
                waitFor(scenario, activity -> activity.findViewById(R.id.account_refresh).isEnabled(),
                        "History refresh reenabled");
                scenario.onActivity(activity -> {
                    assertSame(search.get(), activity.findViewById(android.R.id.content).findViewWithTag("historySearch"));
                    assertTrue(search.get().isFocused());
                    assertEquals(2, search.get().getSelectionStart());
                });
            } finally {
                provider.release.countDown();
            }
        });
    }

    @Test public void historyCommitsTheReplacementTokenIfHomeCouldNotSaveIt() throws Exception {
        Fake provider = new Fake(false);
        provider.expireHome = true;
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        java.io.File blocked = new java.io.File(context.getNoBackupFilesDir(), "youtube-sign-in/login.new");
        java.io.File obstruction = new java.io.File(blocked, "obstruction");
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "Couldn’t load Home. Try again.");
                assertTrue(blocked.mkdir());
                assertTrue(obstruction.createNewFile());
                pullToRefresh(scenario);
                await(scenario, "Couldn’t load Home. Try again.");
                assertEquals(2, provider.refreshes.get());
                assertEquals("refresh-fixture", store.load().refreshToken());
                assertTrue(obstruction.delete());
                assertTrue(blocked.delete());
                tap(scenario, "tab:History");
                await(scenario, "Brand history");
                assertEquals("replacement-fixture", store.load().refreshToken());
                assertEquals(2, provider.refreshes.get());
            } finally {
                obstruction.delete();
                blocked.delete();
            }
        });
    }

    @Test public void scrollingHomeLoadsMoreRowsAndFailedPagesRequireExplicitRetry() throws Exception {
        Fake provider = new Fake(false);
        provider.pageHome = true;
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "Recommended");
                awaitPagingLayout(scenario, "initial scrollable Home layout");
                scenario.onActivity(activity -> {
                    View scroll = activity.findViewById(R.id.account_scroll);
                    assertFalse("Home starts at the top", scroll.canScrollVertically(-1));
                    assertTrue("The fixture must need a vertical scroll", scroll.canScrollVertically(1));
                    assertNull("Home must not offer a manual paging button before failure",
                            activity.findViewById(R.id.account_content).findViewWithTag("homeMore"));
                    assertEquals(0, provider.homeMoreReads.get());
                    scrollPagingToBottom(activity);
                });
                await(scenario, "Couldn’t load Home. Try again.");
                await(scenario, "Retry loading more rows");
                await(scenario, "A recommendation");
                awaitPagingLayout(scenario, "failed Home layout before moving the shelf");
                scenario.onActivity(activity -> {
                    View scroll = activity.findViewById(R.id.account_scroll);
                    scroll.scrollTo(0, 0);
                    homeRecommendationRow(activity).scrollTo(40, 0);
                    scrollPagingToBottom(activity);
                });
                waitFor(scenario, activity -> homeRecommendationRow(activity).getScrollX() == 40, "swiped Home shelf");
                scenario.onActivity(activity -> {
                    View scroll = activity.findViewById(R.id.account_scroll);
                    View retry = activity.findViewById(R.id.account_content).findViewWithTag("homeMore");
                    assertEquals("Revisiting the bottom must not resend a failed page", 1, provider.homeMoreReads.get());
                    assertFalse(scroll.canScrollVertically(1));
                    assertNotNull(retry);
                    assertTrue("The retry action is reachable at the bottom",
                            retry.getGlobalVisibleRect(new android.graphics.Rect()));
                    assertTrue("Activate Home retry once", retry.performClick());
                });
                await(scenario, "A later recommendation");
                await(scenario, "A recommendation");
                waitFor(scenario, activity -> homeRecommendationRow(activity).getScrollX() == 40, "retained Home swipe position");
                scenario.onActivity(activity -> assertNull(activity.findViewById(android.R.id.content).findViewWithTag("homeMore")));
                assertEquals(2, provider.homeMoreReads.get());
                assertEquals(0, provider.historyReads.get());
                awaitPagingLayout(scenario, "appended Home layout before refresh");
                scenario.onActivity(activity -> activity.findViewById(R.id.account_scroll).scrollTo(0, 0));
                waitFor(scenario, activity -> pagingLayoutReady(activity)
                                && !activity.findViewById(R.id.account_scroll).canScrollVertically(-1),
                        "focused Home viewport settled at the top before the pull");
                pullToRefresh(scenario);
                await(scenario, "Refreshed recommendation");
                scenario.onActivity(activity -> assertFalse(visible(activity.findViewById(android.R.id.content), "A later recommendation")));
                assertEquals(2, provider.homeReads.get());
                assertEquals(2, provider.homeMoreReads.get());
                assertEquals(0, provider.historyReads.get());
                tap(scenario, "tab:History");
                await(scenario, "Brand history");
                assertEquals(1, provider.historyReads.get());
            }
        });
    }

    private static void awaitPagingLayout(ActivityScenario<MainActivity> scenario, String label) {
        waitFor(scenario, SignInFlowTest::pagingLayoutReady, label);
    }

    private static void scrollPagingToBottom(MainActivity activity) {
        View scroll = activity.findViewById(R.id.account_scroll);
        View content = activity.findViewById(R.id.account_content);
        var margins = (android.view.ViewGroup.MarginLayoutParams) content.getLayoutParams();
        int viewport = scroll.getHeight() - scroll.getPaddingTop() - scroll.getPaddingBottom();
        int bottom = content.getHeight() + margins.topMargin + margins.bottomMargin - viewport;
        assertTrue("The fixture must have a real bottom scroll offset", bottom > 0);
        // NestedScrollView adds the viewport size to the requested offset when clamping.
        // Integer.MAX_VALUE overflows that addition and can leave the Retry footer offscreen.
        scroll.scrollTo(0, bottom);
        assertEquals("Reached the measured bottom of the feed", bottom, scroll.getScrollY());
        assertFalse("Cannot scroll below the last feed row", scroll.canScrollVertically(1));
    }

    private static boolean pagingLayoutReady(MainActivity activity) {
        View scroll = activity.findViewById(R.id.account_scroll);
        android.view.ViewGroup content = activity.findViewById(R.id.account_content);
        View last = content.getChildAt(content.getChildCount() - 1);
        // Text can be attached before the new scroll range exists. Wait on the same
        // layout prerequisites as bottom paging, and require focus before native input.
        return scroll.hasWindowFocus() && scroll.isShown() && scroll.isLaidOut() && !scroll.isLayoutRequested()
                && content.isLaidOut() && !content.isLayoutRequested()
                && last != null && last.isLaidOut() && !last.isLayoutRequested();
    }

    @Test public void shortHomeFeedContinuesThroughAnEmptyPage() throws Exception {
        Fake provider = new Fake(false);
        provider.pageHome = true;
        provider.shortHome = true;
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "A later recommendation");
                await(scenario, "A recommendation");
                scenario.onActivity(activity -> assertNull(activity.findViewById(android.R.id.content).findViewWithTag("homeMore")));
                assertEquals(2, provider.homeMoreReads.get());
            }
        });
    }

    @Test public void shortHomeResumesPagingAfterClosingSettings() throws Exception {
        Fake provider = new Fake(false);
        provider.pageHome = true;
        provider.shortHome = true;
        provider.holdInitialHome = true;
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                assertTrue(provider.started.await(5, TimeUnit.SECONDS));
                tap(scenario, "settings");
                await(scenario, "Appearance theme");
                provider.release.countDown();
                waitFor(scenario, activity -> {
                    View card = activity.findViewById(R.id.account_content).findViewWithTag("homeVideo:ZYXWVUTSRQP");
                    return card != null && card.isLaidOut();
                }, "Home page laid out behind Settings");
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertEquals(0, provider.homeMoreReads.get());
                tap(scenario, "settings");
                await(scenario, "A later recommendation");
                assertEquals(2, provider.homeMoreReads.get());
            } finally {
                provider.release.countDown();
            }
        });
    }

    @Test public void artworkUsesTheCanonicalPublicUrlAndReusesTheDecodedImage() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            var jpeg = new ByteArrayOutputStream();
            Bitmap bitmap = Bitmap.createBitmap(32, 18, Bitmap.Config.ARGB_8888);
            assertTrue(bitmap.compress(Bitmap.CompressFormat.JPEG, 90, jpeg));
            bitmap.recycle();
            var requests = new AtomicInteger();
            var unexpected = new AtomicReference<String>();
            VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
                var request = chain.request();
                boolean first = request.url().encodedPath().contains("01234567890");
                if (first) {
                    requests.incrementAndGet();
                    if (!request.url().toString().equals("https://i.ytimg.com/vi/01234567890/mqdefault.jpg")
                            || request.header("Authorization") != null || request.header("Cookie") != null) {
                        unexpected.set("Unexpected target or credentials");
                    }
                }
                return new Response.Builder().request(request).protocol(Protocol.HTTP_1_1).code(200).message("OK")
                        .body(ResponseBody.create(first ? jpeg.toByteArray() : new byte[256 * 1024 + 1],
                                MediaType.get("image/jpeg"))).build();
            }).build();
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                awaitArtwork(scenario, "homeVideo:01234567890");
                tap(scenario, "tab:History");
                awaitArtwork(scenario, "historyVideo:01234567890");
                await(scenario, "Another video");
                scenario.onActivity(activity -> {
                    View card = activity.findViewById(android.R.id.content).findViewWithTag("historyVideo:abcdefghijk");
                    ImageView artwork = card.findViewWithTag("videoThumbnail");
                    assertNull(artwork.getDrawable());
                });
                assertEquals(1, requests.get());
                assertNull(unexpected.get());
            }
        });
    }

    @Test public void scrollingAwayCancelsAnObsoleteThumbnailRequest() throws Exception {
        Fake fake = new Fake(false);
        fake.extraVideos = true;
        withFixture(fake, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            var started = new CountDownLatch(1);
            var canceled = new CountDownLatch(1);
            var release = new CountDownLatch(1);
            var attempts = new AtomicInteger();
            VideoThumbnails.httpForTest = new OkHttpClient.Builder().eventListener(new okhttp3.EventListener() {
                @Override public void canceled(okhttp3.Call call) {
                    if (call.request().url().encodedPath().contains("01234567890")) canceled.countDown();
                }
            }).addInterceptor(chain -> {
                if (chain.request().url().encodedPath().contains("01234567890") && attempts.incrementAndGet() == 1) {
                    started.countDown();
                    try { release.await(10, TimeUnit.SECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
                throw new java.io.IOException("Fixture unavailable");
            }).build();
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "tab:History");
                assertTrue(started.await(5, TimeUnit.SECONDS));
                scenario.onActivity(activity -> activity.findViewById(R.id.account_scroll).scrollTo(0, 10000));
                assertTrue("Offscreen thumbnail request should be canceled", canceled.await(3, TimeUnit.SECONDS));
                release.countDown();
                scenario.onActivity(activity -> activity.findViewById(R.id.account_scroll).scrollTo(0, 0));
                waitFor(scenario, activity -> attempts.get() == 2, "thumbnail retry after scrolling back");
            } finally {
                release.countDown();
            }
        });
    }

    private static android.widget.HorizontalScrollView homeRecommendationRow(MainActivity activity) {
        View card = activity.findViewById(android.R.id.content).findViewWithTag("homeVideo:ZYXWVUTSRQP");
        return (android.widget.HorizontalScrollView) card.getParent().getParent();
    }

    private static void awaitArtwork(ActivityScenario<MainActivity> scenario, String tag) {
        waitFor(scenario, activity -> {
            View card = activity.findViewById(android.R.id.content).findViewWithTag(tag);
            if (card == null) return false;
            ImageView artwork = card.findViewWithTag("videoThumbnail");
            return artwork.getDrawable() != null;
        }, tag + " artwork");
    }

    @Test public void signedInFeedHeadersOpenSettingsAndAccountActions() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "Recommended");
                tap(scenario, "settings");
                await(scenario, "Appearance theme");
                await(scenario, "Account");
                await(scenario, "Brand");
                await(scenario, "Sign out");
                tap(scenario, "viewHistory");
                await(scenario, "Brand history");
                tap(scenario, "settings");
                await(scenario, "Sign out");
                tap(scenario, "settings");
                await(scenario, "Brand history");
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    assertTrue(root.findViewWithTag("tab:History").isSelected());
                    assertNull(root.findViewWithTag("local"));
                });
            }
        });
    }

    @Test public void closingPlaybackRestoresHistoryAndItsSettingsShortcut() throws Exception {
        withFixture(new Fake(false), store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            MainActivity.resolverForTest = (id, attempt) -> PlaybackTest.fixture();
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "Recommended");
                tap(scenario, "tab:History");
                await(scenario, "Brand history");
                tap(scenario, "historyVideo:01234567890");
                awaitOnlinePlayback(scenario);
                scenario.onActivity(activity -> assertFalse(activity.findViewById(R.id.settings_button).isShown()));
                tap(scenario, "closePlayer");
                await(scenario, "Brand history");
                tap(scenario, "settings");
                tap(scenario, "viewHistory");
                await(scenario, "Brand history");
                scenario.onActivity(activity -> {
                    assertNull(((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player)).getPlayer());
                });
            }
        });
    }

    @Test public void signedOutSubscriptionsOffersYouTubeSignIn() throws Exception {
        withFixture(new Fake(false), store -> {
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "Sign in to YouTube");
                tap(scenario, "tab:Subscriptions");
                await(scenario, "Sign in to see videos from your subscriptions.");
                tap(scenario, "signin");
                await(scenario, "SAMPLE");
            }
        });
    }

    @Test public void subscriptionsStripUsesExactChannelAndReturnsFromNativePlayer() throws Exception {
        final String aggregate = "aBCDEFGHIJK", first = "bBCDEFGHIJK", second = "cBCDEFGHIJK";
        AtomicInteger reads = new AtomicInteger();
        Fake provider = new Fake(false) {
            @Override public SubscriptionsPage subscriptionsPage(Session session, Identity identity, String cursor, String target) {
                assertEquals("brand-page", identity.pageId());
                reads.incrementAndGet();
                if (cursor == null) return new SubscriptionsPage(List.of(new SubscriptionChannel("Studio", "studio-a"),
                        new SubscriptionChannel("Studio", "studio-b")), List.of(new Video(aggregate, "Latest upload", "Workshop", null)), null, null);
                assertNull(target);
                assertTrue(cursor.equals("studio-a") || cursor.equals("studio-b"));
                return new SubscriptionsPage(List.of(), List.of(new Video(cursor.equals("studio-a") ? first : second,
                        "Studio upload", "Workshop", null)), null, null);
            }
        };
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "Recommended");
                assertEquals(0, reads.get());
                tap(scenario, "tab:Subscriptions");
                await(scenario, "Latest upload");
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(R.id.root);
                    assertTrue(root.findViewWithTag("subscriptionChannel:all").isSelected());
                    assertEquals(root.findViewById(R.id.account_content).getWidth(),
                            root.findViewWithTag("subscriptionVideo:" + aggregate).getWidth());
                });
                tap(scenario, "subscriptionChannel:1");
                waitFor(scenario, activity -> activity.findViewById(R.id.root).findViewWithTag("subscriptionVideo:" + second) != null,
                        "video from the second identically named channel");
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(R.id.root);
                    assertNull(root.findViewWithTag("subscriptionVideo:" + first));
                    assertNull(root.findViewWithTag("subscriptionVideo:" + aggregate));
                    assertTrue(root.findViewWithTag("subscriptionChannel:1").isSelected());
                });
                tap(scenario, "subscriptionVideo:" + second);
                awaitOnlinePlayback(scenario);
                tap(scenario, "closePlayer");
                await(scenario, "Studio upload");
                scenario.onActivity(activity -> assertTrue(activity.findViewById(R.id.root).findViewWithTag("subscriptionChannel:1").isSelected()));
                tap(scenario, "subscriptionChannel:all");
                await(scenario, "Latest upload");
                assertEquals(3, reads.get());
            }
        });
    }

    @Test public void subscriptionsIgnoresLateChannelResponseAfterSwitchingFilters() throws Exception {
        var channelEntered = new CountDownLatch(1);
        var releaseChannel = new CountDownLatch(1);
        var aggregateReads = new AtomicInteger();
        Fake provider = new Fake(false) {
            @Override public SubscriptionsPage subscriptionsPage(Session session, Identity identity, String cursor, String target) {
                if (cursor == null) {
                    int visit = aggregateReads.incrementAndGet();
                    return new SubscriptionsPage(List.of(new SubscriptionChannel("Workshop", "channel-route")),
                            List.of(new Video("AGGREGATE01", "Aggregate " + visit, "Workshop", null)), null, null);
                }
                assertEquals("channel-route", cursor);
                channelEntered.countDown();
                while (releaseChannel.getCount() != 0) {
                    try { releaseChannel.await(); }
                    catch (InterruptedException ignored) { /* Exercise late delivery even after cancellation. */ }
                }
                return new SubscriptionsPage(List.of(), List.of(new Video("OBSOLETE001", "Obsolete upload", "Workshop", null)), null, null);
            }
        };
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                try {
                    tap(scenario, "tab:Subscriptions");
                    await(scenario, "Aggregate 1");
                    tap(scenario, "subscriptionChannel:0");
                    assertTrue(channelEntered.await(5, TimeUnit.SECONDS));
                    tap(scenario, "subscriptionChannel:all");
                } finally {
                    releaseChannel.countDown();
                }
                await(scenario, "Aggregate 2");
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(R.id.root);
                    assertTrue(root.findViewWithTag("subscriptionChannel:all").isSelected());
                    assertFalse(visible(root, "Obsolete upload"));
                });
                assertEquals(2, aggregateReads.get());
            }
        });
    }

    @Test public void accountActionsRecoverAfterHomeRenewalWhileOnSubscriptions() throws Exception {
        Fake provider = new Fake(false);
        provider.expireHome = true;
        provider.holdHomeRenewal = true;
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "Couldn’t load Home. Try again.");
                pullToRefresh(scenario);
                assertTrue(provider.started.await(5, TimeUnit.SECONDS));
                tap(scenario, "tab:Subscriptions");
                tap(scenario, "settings");
                await(scenario, "Account");
                scenario.onActivity(activity -> assertNull(activity.findViewById(R.id.root).findViewWithTag("switch")));
                provider.release.countDown();
                waitFor(scenario, activity -> {
                    View action = activity.findViewById(R.id.root).findViewWithTag("switch");
                    return action != null && action.isShown() && action.isEnabled();
                }, "switch identity restored in open Settings");
            } finally {
                provider.release.countDown();
            }
        });
    }

    @Test public void liveThemeSwitchKeepsSignedInHistorySnapshotAndSearch() throws Exception {
        Fake provider = new Fake(false);
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "Recommended");
                tap(scenario, "tab:History");
                await(scenario, "Another video");
                search(scenario, "studio");
                var originalColor = new AtomicInteger();
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    EditText search = root.findViewWithTag("historySearch");
                    originalColor.set(search.getCurrentTextColor());
                });
                tap(scenario, "settings");
                tap(scenario, "ember-yam");
                tap(scenario, "settings");
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    EditText search = root.findViewWithTag("historySearch");
                    assertEquals("studio", search.getText().toString());
                    assertNotEquals(originalColor.get(), search.getCurrentTextColor());
                    assertTrue(visible(root, "Another video"));
                    assertFalse(visible(root, "Brand history"));
                });
                tap(scenario, "settings");
                tap(scenario, "root-cellar");
                assertEquals(1, provider.historyReads.get());
                assertEquals(1, provider.refreshes.get());
                assertEquals("brand-page", store.load().pageId());
            }
        });
    }

    @Test public void historySearchStaysLocalAndOpensOnlyTheSelectedResult() throws Exception {
        Fake provider = new Fake(false);
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            var opened = new AtomicReference<URI>();
            MainActivity.browserForTest = opened::set;
            var resolved = new AtomicReference<String>();
            MainActivity.resolverForTest = (id, attempt) -> {
                resolved.set(id);
                return OnlineMediaTest.fixture(id, attempt);
            };
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "tab:History");
                await(scenario, "Brand history");
                await(scenario, "Another video");
                assertNull(opened.get());
                var previousRow = new AtomicReference<View>();
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    View row = root.findViewWithTag("historyVideo:01234567890");
                    assertNull(root.findViewWithTag("historyRefresh"));
                    assertEquals(android.widget.LinearLayout.HORIZONTAL, ((android.widget.LinearLayout) row).getOrientation());
                    previousRow.set(row);
                });
                search(scenario, "  STUDIO  ");
                tap(scenario, "tab:Home");
                await(scenario, "Recommended");
                tap(scenario, "tab:History");
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    assertTrue(visible(root, "Brand history"));
                    assertTrue(visible(root, "Another video"));
                    assertFalse(root.findViewWithTag("historySearch").isShown());
                    assertNotNull(previousRow.get());
                    previousRow.get().performClick();
                });
                assertNull(opened.get());
                search(scenario, "  STUDIO  ");
                scenario.onActivity(activity -> assertFalse(visible(activity.findViewById(R.id.root), "Brand history")));
                tap(scenario, "historyVideo:abcdefghijk");
                awaitOnlinePlayback(scenario);
                assertNull(opened.get());
                assertEquals("abcdefghijk", resolved.get());
                tap(scenario, "closePlayer");
                search(scenario, "no such video");
                await(scenario, "No matches in loaded History.");
                scenario.recreate();
                await(scenario, "No matches in loaded History.");
                search(scenario, "brand");
                await(scenario, "Brand history");
                search(scenario, "");
                await(scenario, "Another video");
                search(scenario, "studio");
                assertEquals(1, provider.historyReads.get());
                tap(scenario, "settings");
                tap(scenario, "switch");
                tap(scenario, "identity0");
                tap(scenario, "tab:History");
                await(scenario, "Owner history");
                scenario.onActivity(activity -> assertEquals("", ((EditText) activity.findViewById(android.R.id.content)
                        .findViewWithTag("historySearch")).getText().toString()));
                assertEquals(2, provider.historyReads.get());
            }
        });
    }

    @Test public void scrollingHistoryLoadsOlderVideosAndFailedPagesRequireExplicitRetry() throws Exception {
        Fake provider = new Fake(false);
        provider.pageHistory = true;
        provider.tallHistory = true;
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "tab:History");
                await(scenario, "Brand history");
                waitFor(scenario, activity -> activity.findViewById(R.id.account_scroll).canScrollVertically(1),
                        "scrollable History feed");
                scenario.onActivity(activity -> assertNull("History must not offer a manual paging button before failure",
                        activity.findViewById(R.id.account_content).findViewWithTag("historyMore")));
                search(scenario, "no such video");
                await(scenario, "No matches in loaded History.");
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                assertEquals(0, provider.olderReads.get());
                search(scenario, "");
                pullToRefresh(scenario);
                await(scenario, "Couldn’t refresh History.");
                await(scenario, "Another video");
                scenario.onActivity(activity -> assertFalse(visible(activity.findViewById(R.id.account_content), "Refresh")));
                assertEquals(0, provider.olderReads.get());
                awaitPagingLayout(scenario, "History layout after failed refresh");
                scenario.onActivity(SignInFlowTest::scrollPagingToBottom);
                await(scenario, "Couldn’t load older videos.");
                await(scenario, "Another video");
                assertNotNull(store.load());
                awaitPagingLayout(scenario, "History layout after a failed continuation");
                scenario.onActivity(activity -> {
                    View scroll = activity.findViewById(R.id.account_scroll);
                    scroll.scrollTo(0, 0);
                    scrollPagingToBottom(activity);
                });
                InstrumentationRegistry.getInstrumentation().waitForIdleSync();
                scenario.onActivity(activity -> {
                    assertEquals("Revisiting the bottom must not resend a failed History page", 1, provider.olderReads.get());
                    View retry = activity.findViewById(R.id.account_content).findViewWithTag("historyMore");
                    assertNotNull(retry);
                    assertTrue("History retry is reachable at the bottom",
                            retry.getGlobalVisibleRect(new android.graphics.Rect()));
                    assertTrue("Activate History retry once", retry.performClick());
                });
                await(scenario, "Older studio video");
                await(scenario, "Another video");
                assertEquals(2, provider.olderReads.get());
                scenario.onActivity(activity -> assertNull(activity.findViewById(android.R.id.content).findViewWithTag("historyMore")));
                search(scenario, "studio");
                pullToRefresh(scenario);
                await(scenario, "Couldn’t refresh History.");
                await(scenario, "Older studio video");
                assertNotNull(store.load());
                refreshHistoryWithAccessibilityAction(scenario);
                await(scenario, "Couldn’t refresh History.");
                await(scenario, "Older studio video");
                assertNotNull(store.load());
                assertEquals(2, provider.refreshes.get());
                pullToRefresh(scenario);
                await(scenario, "New studio video");
                assertEquals(3, provider.refreshes.get());
                assertEquals(4, provider.historyReads.get());
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    assertFalse(visible(root, "Older studio video"));
                    assertEquals("studio", ((EditText) root.findViewWithTag("historySearch")).getText().toString());
                });
            }
        });
    }

    @Test public void shortHistoryContinuesThroughAnEmptyPage() throws Exception {
        Fake provider = new Fake(false);
        provider.pageHistory = true;
        provider.shortHistory = true;
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "tab:History");
                await(scenario, "Older studio video");
                await(scenario, "Brand history");
                assertEquals(2, provider.olderReads.get());
            }
        });
    }

    @Test public void failedHistoryRefreshDoesNotRetryAFailedOlderPage() throws Exception {
        Fake provider = new Fake(false);
        provider.pageHistory = true;
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "tab:History");
                await(scenario, "Couldn’t load older videos.");
                refreshHistoryWithAccessibilityAction(scenario);
                waitFor(scenario, activity -> provider.olderReads.get() > 1
                        || visible(activity.findViewById(R.id.account_content), "Retry loading older videos"),
                        "History refresh to finish");
                assertEquals("A failed refresh must not retry the continuation", 1, provider.olderReads.get());
                await(scenario, "Couldn’t refresh History.");
                await(scenario, "Brand history");
                tap(scenario, "historyMore");
                await(scenario, "Older studio video");
                assertEquals(2, provider.olderReads.get());
            }
        });
    }

    private static void refreshHistoryWithAccessibilityAction(ActivityScenario<MainActivity> scenario) {
        scenario.onActivity(activity -> {
            View scroll = activity.findViewById(R.id.account_scroll);
            var node = scroll.createAccessibilityNodeInfo();
            try {
                var action = node.getActionList().stream()
                        .filter(entry -> "Refresh History".equals(String.valueOf(entry.getLabel())))
                        .findFirst().orElseThrow(() -> new AssertionError("Missing Refresh History accessibility action"));
                assertTrue(scroll.performAccessibilityAction(action.getId(), null));
            } finally { node.recycle(); }
        });
    }

    @Test public void changingIdentityIgnoresACompletedOlderPageFromThePreviousIdentity() throws Exception {
        Fake provider = new Fake(false);
        provider.pageHistory = true;
        provider.holdOlder = true;
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (ActivityScenario<MainActivity> scenario = ActivityScenario.launch(MainActivity.class)) {
                tap(scenario, "tab:History");
                await(scenario, "Brand history");
                assertTrue(provider.started.await(5, TimeUnit.SECONDS));
                tap(scenario, "settings");
                tap(scenario, "switch");
                tap(scenario, "identity0");
                tap(scenario, "tab:History");
                provider.release.countDown();
                await(scenario, "Owner history");
                scenario.onActivity(activity -> {
                    View root = activity.findViewById(android.R.id.content);
                    assertFalse(visible(root, "Older studio video"));
                    assertNull(root.findViewWithTag("historyMore"));
                });
            } finally { provider.release.countDown(); }
        });
    }

    private static void search(ActivityScenario<MainActivity> scenario, String query) {
        enterBrowseQuery(scenario, "historySearch", query);
    }

    private static void enterBrowseQuery(ActivityScenario<MainActivity> scenario, String tag, String query) {
        waitFor(scenario, activity -> {
            View root = activity.findViewById(R.id.root);
            EditText field = root.findViewWithTag(tag);
            if (!field.isShown()) {
                View toggle = root.findViewWithTag("browseSearchToggle");
                if (!toggle.isShown()) return false;
                toggle.performClick();
                if (!field.isShown()) return false;
            }
            field.setText(query);
            return true;
        }, tag);
    }

    @Test public void nativePlaybackReportsStartAndFlushesWatchedRangeOnCloseForSelectedBrand() throws Exception {
        var provider = new ReportingFake() {
            @Override public HomePage homePage(Session session, Identity identity, String cursor) {
                // A resumed clock can pass the old position check before 500 ms has been observed.
                return new HomePage(List.of(new HomeShelf("Recommended", List.of(
                        new Video("ZYXWVUTSRQP", "A recommendation", "Channel", 25, "1 day ago", null)))), null);
            }
        };
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "A recommendation");
                scenario.onActivity(activity -> activity.findViewById(R.id.settings_button).performClick());
                await(scenario, "Update YouTube History");
                scenario.onActivity(activity -> activity.findViewById(R.id.settings_button).performClick());
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                awaitOnlinePlayback(scenario);
                assertTrue("The first watch sample starts after the resume seek", provider.awaitStart().position() > 900);
                closeAfterWatchCheckpoint(scenario, provider,
                        activity -> activity.getOnBackPressedDispatcher().onBackPressed());
                provider.assertFlushed("Player Back");
                await(scenario, "A recommendation");
            }
        });
    }

    @Test public void historyReportingDoesNotRefreshAnExpiringSession() throws Exception {
        var provider = new ReportingFake() {
            @Override public Session refresh(String token) throws Failure {
                Session active = super.refresh(token);
                // Valid when restored, but stale by the time the initial Home response is delivered.
                return new Session(active.accessToken(), active.refreshToken(), System.currentTimeMillis() + 61_000);
            }

            @Override public HomePage homePage(Session session, Identity identity, String cursor) throws Failure {
                long untilStale = session.expiresAtMs() - System.currentTimeMillis() - 60_000;
                if (untilStale > 0) SystemClock.sleep(untilStale + 20);
                return super.homePage(session, identity, cursor);
            }
        };
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "A recommendation");
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                awaitOnlinePlayback(scenario);
                assertFalse(provider.watchStarted.await(1_200, TimeUnit.MILLISECONDS));
                assertEquals(1, provider.refreshes.get());
                assertEquals("refresh-fixture", store.load().refreshToken());
            }
        });
    }

    @Test public void normalActivityFinishFlushesWatchedRange() throws Exception {
        var provider = new ReportingFake();
        provider.holdProgress = true;
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "A recommendation");
                final long seekTo = 6000;
                var firstRange = new AtomicReference<WatchProgress.Range>();
                var seekIssued = new CountDownLatch(1);
                scenario.onActivity(activity -> activity.observeFirstWatchRangeForTest((player, range) -> {
                    if (range == null) {
                        // Bound the first accepted interval even if the main looper misses a tick.
                        if (player.getPlaybackParameters().speed != .25f) player.setPlaybackSpeed(.25f);
                        return;
                    }
                    firstRange.set(range);
                    player.pause();
                    player.seekTo(seekTo);
                    player.setPlaybackSpeed(1f);
                    seekIssued.countDown();
                }));
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                var start = provider.awaitStart();
                assertTrue("Player looper seeks on the first accepted sample", seekIssued.await(5, TimeUnit.SECONDS));
                waitFor(scenario, activity -> {
                    androidx.media3.ui.PlayerView view = activity.findViewById(R.id.player);
                    var player = view.getPlayer();
                    if (player.getPlaybackState() != androidx.media3.common.Player.STATE_READY || player.getPlayWhenReady()
                            || player.getCurrentPosition() != seekTo) return false;
                    player.play();
                    return true;
                }, "paused native seek lands exactly beyond the first segment");
                awaitOnlinePlayback(scenario);
                closeAfterWatchCheckpoint(scenario, provider, activity -> {
                    activity.finish();
                    // A second close during the same drain must preserve the finish callback.
                    activity.getOnBackPressedDispatcher().onBackPressed();
                });
                long deadline = SystemClock.elapsedRealtime() + 3_000;
                while (scenario.getState() != androidx.lifecycle.Lifecycle.State.DESTROYED
                        && SystemClock.elapsedRealtime() < deadline) SystemClock.sleep(50);
                assertEquals(androidx.lifecycle.Lifecycle.State.DESTROYED, scenario.getState());
                provider.assertFlushed("Activity finish");
                var ranges = provider.expectedRanges;
                assertEquals("Close sends exactly one interval on each side of the seek", 2, ranges.size());
                var first = ranges.get(0);
                assertEquals("The first sampled interval is not extended before the seek", firstRange.get(), first);
                assertEquals(start.position(), first.start());
                assertTrue("The first admitted range is shorter than 500 ms", first.end() - first.start() < 500);
                var tail = ranges.get(1);
                assertTrue("The flushed tail starts after the seek, not inside the gap",
                        first.end() < tail.start() && tail.start() >= seekTo);
            }
        });
    }

    private static void closeAfterWatchCheckpoint(ActivityScenario<MainActivity> scenario, ReportingFake provider,
            java.util.function.Consumer<MainActivity> close) {
        // Position includes the resume offset and can run ahead of the last accepted watch sample.
        // Check readiness and invoke the real close on the same main-thread turn.
        waitFor(scenario, activity -> {
            var ranges = activity.finalWatchCheckpointForTest();
            if (ranges.isEmpty()) return false;
            assertEquals("Nothing flushed before close", 0, provider.watchProgresses.get());
            provider.expectedRanges = ranges;
            provider.watchFlushed = new CountDownLatch(ranges.size());
            close.accept(activity);
            return true;
        }, "500 ms of sampled native watch progress pending before close");
    }

    @Test public void historyOptOutSurvivesActivityRecreationAndPlaybackStillWorks() throws Exception {
        var provider = new ReportingFake();
        withFixture(provider, store -> {
            store.save(new YouTubeLoginStore.Saved("refresh-fixture", true, "brand-page"));
            try (var scenario = ActivityScenario.launch(MainActivity.class)) {
                await(scenario, "A recommendation");
                scenario.onActivity(activity -> activity.findViewById(R.id.settings_button).performClick());
                await(scenario, "Update YouTube History");
                scenario.onActivity(activity -> {
                    android.widget.Switch toggle = activity.findViewById(android.R.id.content).findViewWithTag("watchHistoryToggle");
                    assertTrue(toggle.isChecked());
                    toggle.performClick();
                    assertFalse(toggle.isChecked());
                });
                scenario.recreate();
                scenario.onActivity(activity -> {
                    android.widget.Switch toggle = activity.findViewById(android.R.id.content).findViewWithTag("watchHistoryToggle");
                    assertFalse(toggle.isChecked());
                    activity.findViewById(R.id.settings_button).performClick();
                });
                tap(scenario, "homeVideo:ZYXWVUTSRQP");
                awaitOnlinePlayback(scenario);
                assertFalse(provider.watchStarted.await(800, TimeUnit.MILLISECONDS));
                scenario.onActivity(activity -> activity.getOnBackPressedDispatcher().onBackPressed());
                assertEquals(0, provider.watchStarts.get());
            }
        });
    }

    private static class ReportingFake extends Fake {
        private record Start(Identity identity, String id, long duration, long position, boolean cancelled) {}
        private record Progress(Identity identity, WatchRecord record, WatchProgress.Range range,
                                boolean cancelledOnEntry, boolean cancelledOnReturn) {}

        final CountDownLatch watchStarted = new CountDownLatch(1);
        final AtomicInteger watchStarts = new AtomicInteger(), watchProgresses = new AtomicInteger();
        final List<Progress> reported = new java.util.concurrent.CopyOnWriteArrayList<>();
        volatile CountDownLatch watchFlushed;
        List<WatchProgress.Range> expectedRanges;
        boolean holdProgress;
        Start firstStart;
        private final WatchRecord record = new WatchRecord() {};
        ReportingFake() { super(false); }

        @Override public WatchRecord recordWatchStart(Session session, Identity identity, String id, long duration, long position,
                java.util.function.BooleanSupplier cancelled) {
            if (watchStarts.incrementAndGet() == 1)
                firstStart = new Start(identity, id, duration, position, cancelled.getAsBoolean());
            watchStarted.countDown();
            return record;
        }

        @Override public void recordWatchProgress(Session session, Identity identity, WatchRecord actual, long start, long end,
                java.util.function.BooleanSupplier cancelled) {
            int call = watchProgresses.incrementAndGet();
            boolean cancelledOnEntry = cancelled.getAsBoolean();
            if (holdProgress && call == 1) SystemClock.sleep(400);
            reported.add(new Progress(identity, actual, new WatchProgress.Range(start, end), cancelledOnEntry,
                    cancelled.getAsBoolean()));
            var flushed = watchFlushed;
            if (flushed != null) flushed.countDown();
        }

        Start awaitStart() throws InterruptedException {
            assertTrue("Native playback reports start", watchStarted.await(5, TimeUnit.SECONDS));
            assertFalse(firstStart.cancelled());
            assertEquals("brand-page", firstStart.identity().pageId());
            assertEquals("ZYXWVUTSRQP", firstStart.id());
            assertTrue(firstStart.position() >= 0 && firstStart.position() < firstStart.duration());
            return firstStart;
        }

        void assertFlushed(String action) throws InterruptedException {
            assertTrue(action + " flushes every sampled range", watchFlushed.await(5, TimeUnit.SECONDS));
            assertEquals("One watch start per logical playback", 1, watchStarts.get());
            assertEquals("Each sampled range is dispatched exactly once", expectedRanges.size(), watchProgresses.get());
            var actual = new java.util.ArrayList<WatchProgress.Range>();
            long watched = 0;
            for (Progress call : reported) {
                assertFalse(action + " must not retire the admitted checkpoint", call.cancelledOnEntry());
                assertFalse(action + " must not retire the admitted checkpoint", call.cancelledOnReturn());
                assertSame(firstStart.identity(), call.identity());
                assertSame(record, call.record());
                var range = call.range();
                assertTrue("A report has a positive, in-bounds interval", range.start() >= 0
                        && range.end() > range.start() && range.end() <= firstStart.duration());
                actual.add(range);
                watched += range.end() - range.start();
            }
            assertEquals("Report only the original intervals, in order and without filling gaps", expectedRanges, actual);
            assertTrue("The combined watched intervals meet the final checkpoint threshold", watched >= 500);
        }
    }

    private interface Run { void run(YouTubeLoginStore store) throws Exception; }
    private static void withFixture(Fake fake, Run run) throws Exception {
        YouTubeLoginStore store = new YouTubeLoginStore(InstrumentationRegistry.getInstrumentation().getTargetContext());
        store.clear();
        MainActivity.authForTest = fake;
        MainActivity.resolverForTest = OnlineMediaTest::fixture;
        MainActivity.browserForTest = uri -> assertEquals("https://www.youtube.com/activate", uri.toString());
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
            throw new java.io.IOException("No artwork fixture for this test");
        }).build();
        VideoPublicationDates.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> {
            throw new java.io.IOException("No publication fixture for this test");
        }).build();
        try { run.run(store); }
        finally {
            fake.release.countDown();
            MainActivity.authForTest = null;
            MainActivity.videoActionsForTest = null;
            MainActivity.channelActionsForTest = null;
            MainActivity.browserForTest = null;
            VideoThumbnails.httpForTest = null;
            VideoPublicationDates.httpForTest = null;
            MainActivity.resolverForTest = null;
            store.clear();
        }
    }

    private static void tap(ActivityScenario<MainActivity> scenario, String tag) {
        waitFor(scenario, activity -> {
            View button = activity.findViewById(android.R.id.content).findViewWithTag(tag);
            return button != null && button.isShown() && button.performClick();
        }, tag);
    }

    private static void await(ActivityScenario<MainActivity> scenario, String text) {
        waitFor(scenario, activity -> visible(activity.findViewById(android.R.id.content), text), text);
    }

    private static void awaitReadyForCaptionLayout(ActivityScenario<MainActivity> scenario) {
        waitFor(scenario, activity -> ((androidx.media3.ui.PlayerView) activity.findViewById(R.id.player))
                .getPlayer().getPlaybackState() == androidx.media3.common.Player.STATE_READY, "player ready for re-layout");
    }

    private static void assertCompactDockCaptions(ActivityScenario<MainActivity> scenario) {
        scenario.onActivity(activity -> {
            PlayerOverlay overlay = activity.findViewById(R.id.player_overlay);
            var stage = (androidx.media3.ui.PlayerView) activity.findViewById(R.id.player);
            var player = stage.getPlayer();
            try {
                overlay.setSession(player, true, true, false);
                for (boolean sponsor : new boolean[]{false, true}) {
                    int width = PhoneTheme.dp(overlay, sponsor ? 550 : 320);
                    int height = PhoneTheme.dp(overlay, sponsor ? 232 : 216);
                    overlay.showSponsorAction(sponsor ? SponsorBlock.Category.SPONSOR : null, 0, sponsor ? () -> {} : null);
                    for (int repeat = 0; repeat < 2; repeat++) {
                        overlay.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
                        overlay.layout(overlay.getLeft(), overlay.getTop(), overlay.getLeft() + width, overlay.getTop() + height);
                        TextView captions = overlay.findViewWithTag("playerCaptionText");
                        assertEquals(3, captions.getLineCount());
                        assertTrue("Three lines fit above the compact dock, sponsor=" + sponsor + ", pass=" + repeat,
                                captions.getHeight() >= captions.getCompoundPaddingTop() + captions.getCompoundPaddingBottom()
                                        + captions.getLayout().getHeight());
                        View transport = (View) overlay.findViewWithTag("playerPlay").getParent();
                        if (transport.getVisibility() == View.VISIBLE) {
                            assertFalse("Visible center controls and captions do not overlap, sponsor=" + sponsor,
                                    android.graphics.Rect.intersects(
                                            new android.graphics.Rect(transport.getLeft(), transport.getTop(), transport.getRight(), transport.getBottom()),
                                            new android.graphics.Rect(captions.getLeft(), captions.getTop(), captions.getRight(), captions.getBottom())));
                        }
                        stage.performClick();
                    }
                }
            } finally {
                overlay.showSponsorAction(null, 0, null);
                overlay.setSession(player, true, false, false);
                overlay.requestLayout();
            }
        });
    }

    private static void assertCompactPortraitCaptions(ActivityScenario<MainActivity> scenario) {
        scenario.onActivity(activity -> {
            PlayerOverlay overlay = activity.findViewById(R.id.player_overlay);
            var stage = (androidx.media3.ui.PlayerView) activity.findViewById(R.id.player);
            var player = stage.getPlayer();
            var wide = new androidx.media3.common.ForwardingPlayer(player) {
                @Override public androidx.media3.common.VideoSize getVideoSize() {
                    return new androidx.media3.common.VideoSize(360, 120);
                }
            };
            int width = PhoneTheme.dp(overlay, 360);
            try {
                overlay.setSession(wide, true, false, false);
                for (boolean sponsor : new boolean[]{false, true}) {
                    overlay.showSponsorAction(sponsor ? SponsorBlock.Category.SPONSOR : null, 0, sponsor ? () -> {} : null);
                    overlay.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                            View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
                    overlay.layout(overlay.getLeft(), overlay.getTop(), overlay.getLeft() + width,
                            overlay.getTop() + overlay.getMeasuredHeight());
                    TextView captions = overlay.findViewWithTag("playerCaptionText");
                    assertEquals("Both lines are laid out", 2, captions.getLineCount());
                    assertTrue("Both lines fit on the compact picture, sponsor=" + sponsor,
                            captions.getHeight() >= captions.getCompoundPaddingTop() + captions.getCompoundPaddingBottom()
                                    + captions.getLayout().getHeight());
                    assertTrue(captions.getBottom() <= stage.getBottom());
                }
            } finally {
                overlay.showSponsorAction(null, 0, null);
                overlay.setSession(player, true, false, false);
                overlay.requestLayout();
            }
        });
    }

    private static void awaitOnlinePlayback(ActivityScenario<MainActivity> scenario) {
        waitFor(scenario, activity -> {
            androidx.media3.ui.PlayerView view = activity.findViewById(R.id.player);
            var player = view.getPlayer();
            return player != null && player.isPlaying() && player.getCurrentPosition() > 500
                    && player.getVideoSize().width > 0
                    && player.getCurrentTracks().isTypeSelected(androidx.media3.common.C.TRACK_TYPE_AUDIO);
        }, "advancing native audio/video playback");
    }

    private static void waitFor(ActivityScenario<MainActivity> scenario, java.util.function.Predicate<MainActivity> predicate, String label) {
        long deadline = SystemClock.elapsedRealtime() + 12_000;
        while (SystemClock.elapsedRealtime() < deadline) {
            boolean[] found = {false};
            scenario.onActivity(activity -> found[0] = predicate.test(activity));
            if (found[0]) return;
            SystemClock.sleep(50);
        }
        fail("Not shown: " + label);
    }

    private static boolean visible(View root, String text) {
        if (!root.isShown()) return false;
        if (root instanceof TextView v && text.contentEquals(v.getText())) return true;
        if (root instanceof android.view.ViewGroup group)
            for (int i = 0; i < group.getChildCount(); i++)
                if (visible(group.getChildAt(i), text)) return true;
        return false;
    }

    private static class Fake implements YouTubeAuth {
        final boolean held;
        final AtomicInteger polls = new AtomicInteger();
        final AtomicInteger registrations = new AtomicInteger();
        boolean failFirstPoll;
        boolean failFirstIdentityRead;
        boolean failSelectionRefresh;
        boolean singleIdentity;
        Authorization issued;
        final AtomicInteger refreshes = new AtomicInteger();
        final AtomicInteger accountReads = new AtomicInteger();
        final AtomicInteger historyReads = new AtomicInteger();
        final AtomicInteger olderReads = new AtomicInteger();
        final AtomicInteger homeReads = new AtomicInteger();
        final AtomicInteger homeMoreReads = new AtomicInteger();
        boolean pageHome;
        boolean shortHome;
        boolean holdInitialHome;
        String homeVideoId = "ZYXWVUTSRQP";
        String sharedHomeVideoAge;
        boolean holdHomeRefresh;
        boolean holdHomeRenewal;
        boolean expireHome;
        boolean pageHistory;
        boolean tallHistory;
        boolean shortHistory;
        boolean extraVideos;
        boolean holdOlder;
        final CountDownLatch started = new CountDownLatch(1), release = new CountDownLatch(1), returning = new CountDownLatch(1);
        volatile String historyIdentity;
        boolean denyBrand;
        boolean holdRotation;
        final AtomicInteger oldTokenRequests = new AtomicInteger();
        Fake(boolean held) { this.held = held; }
        @Override public Authorization begin(String id) {
            registrations.incrementAndGet();
            issued = new Authorization("SAMPLE", URI.create("https://www.youtube.com/activate"), "device-fixture", expiry(), 1);
            return issued;
        }
        @Override public Session complete(Authorization authorization) throws Failure {
            assertSame(issued, authorization);
            if (polls.incrementAndGet() == 1 && failFirstPoll) {
                throw new Failure(Problem.NETWORK, ApprovalDiagnostic.READ);
            }
            started.countDown();
            while (held && release.getCount() > 0) {
                try { if (release.await(5, TimeUnit.SECONDS)) break; }
                catch (InterruptedException ignored) { /* Stale-result fixture deliberately ignores cancel. */ }
            }
            returning.countDown();
            if (failSelectionRefresh) return new Session("access-fixture", "refresh-fixture", System.currentTimeMillis() + 30_000);
            return session();
        }
        @Override public Session refresh(String token) throws Failure {
            int reads = refreshes.incrementAndGet();
            if (failSelectionRefresh && reads == 1) throw new Failure(Problem.NETWORK);
            if (expireHome && reads > 1) {
                if (holdHomeRenewal) {
                    started.countDown();
                    try { release.await(10, TimeUnit.SECONDS); }
                    catch (InterruptedException e) { Thread.currentThread().interrupt(); }
                }
                return new Session("replacement-access", "replacement-fixture", expiry());
            }
            if (pageHistory && !holdOlder && reads == 2) throw new Failure(Problem.AUTH_REQUIRED);
            if (holdRotation && "old-fixture".equals(token)) {
                if (oldTokenRequests.incrementAndGet() != 1) throw new Failure(Problem.AUTH_REQUIRED);
                started.countDown();
                while (release.getCount() != 0) {
                    try { release.await(1, TimeUnit.SECONDS); }
                    catch (InterruptedException ignored) { /* The provider has already rotated the token. */ }
                }
            }
            return session();
        }
        @Override public List<Identity> identities(Session session) throws Failure {
            if (accountReads.incrementAndGet() == 1 && failFirstIdentityRead) throw new Failure(Problem.NETWORK);
            if (singleIdentity) return java.util.Collections.singletonList(new Identity("Brand", "Channel", "brand-page"));
            return java.util.Arrays.asList(new Identity("Personal", null, null), new Identity("Brand", "Channel", "brand-page"));
        }
        @Override public HomePage homePage(Session session, Identity identity, String cursor) throws Failure {
            if (cursor != null) {
                assertEquals("brand-page", identity.pageId());
                int reads = homeMoreReads.incrementAndGet();
                assertEquals(shortHome && reads > 1 ? "home-next" : "home-cursor", cursor);
                if (reads == 1) {
                    if (shortHome) return new HomePage(java.util.Collections.emptyList(), "home-next");
                    throw new Failure(Problem.NETWORK);
                }
                return new HomePage(java.util.Collections.singletonList(new HomeShelf("", java.util.Collections.singletonList(
                        new Video("lmnopqrstuv", "A later recommendation", "", null)))), cursor);
            }
            int reads = homeReads.incrementAndGet();
            if (expireHome && reads == 1) throw new Failure(Problem.AUTH_REQUIRED);
            if ((holdInitialHome && reads == 1) || (holdHomeRefresh && reads == 2)) {
                started.countDown();
                try { release.await(5, TimeUnit.SECONDS); }
                catch (InterruptedException e) { Thread.currentThread().interrupt(); }
            }
            var shelves = new java.util.ArrayList<>(java.util.Arrays.asList(
                    new HomeShelf("Recommended", java.util.Arrays.asList(new Video(homeVideoId,
                            identity.pageId() == null ? "Owner recommendation" : pageHome && reads > 1
                                    ? "Refreshed recommendation" : "A recommendation", "Channel", null, "1 day ago", null),
                            new Video("01234567890", "Shared artwork control", "Channel", null, sharedHomeVideoAge, null))),
                    new HomeShelf("Shorts", java.util.Collections.singletonList(new Video("QWERTYUIOPA", "A short", "", null,
                            null, java.time.LocalDate.now().minusWeeks(1))))));
            if (shortHome) shelves.remove(1);
            else if (pageHome) {
                for (int i = 0; i < 6; i++) shelves.add(new HomeShelf("Fixture row " + i,
                        java.util.Collections.singletonList(new Video("abcdefghij" + i, "Fixture video " + i, "", null))));
            }
            return new HomePage(shelves, pageHome ? "home-cursor" : null);
        }
        @Override public HistoryPage historyPage(Session session, Identity identity, String cursor, String target) throws Failure {
            if (cursor != null) {
                int reads = olderReads.incrementAndGet();
                assertEquals(shortHistory && reads > 1 ? "history-next" : "page-fixture", cursor);
                assertEquals("history-pane", target);
                assertEquals("brand-page", identity.pageId());
                if (shortHistory && reads == 1) return new HistoryPage(List.of(), "history-next", target);
                if (holdOlder) {
                    started.countDown();
                    while (release.getCount() > 0) {
                        try { if (release.await(5, TimeUnit.SECONDS)) break; }
                        catch (InterruptedException ignored) { /* Deliberately return even after cancellation. */ }
                    }
                } else if (!shortHistory && reads == 1) throw new Failure(Problem.NETWORK);
                return new HistoryPage(java.util.Arrays.asList(new Video("abcdefghijk", "Duplicate", "Studio", 90),
                        new Video("lmnopqrstuv", "Older studio video", "Studio", 37)), cursor);
            }
            int reads = historyReads.incrementAndGet();
            historyIdentity = identity.pageId();
            if (denyBrand && identity.pageId() != null) throw new Failure(Problem.HISTORY_DENIED);
            if (pageHistory && !holdOlder && reads == 2) throw new Failure(Problem.INVALID_RESPONSE);
            if (pageHistory && !holdOlder && reads == 3) throw new Failure(Problem.AUTH_REQUIRED);
            if (extraVideos) {
                var videos = new java.util.ArrayList<Video>();
                videos.add(new Video("01234567890", "First video", "Channel", 62));
                for (int i = 1; i < 6; i++) videos.add(new Video("abcdefghij" + i, "Video " + i, "Channel", null));
                return new HistoryPage(videos, null, null);
            }
            var videos = new java.util.ArrayList<>(java.util.Arrays.asList(
                    new Video("01234567890", identity.pageId() == null ? "Owner history" : "Brand history", "Channel", 62),
                    new Video("abcdefghijk", pageHistory && reads > 2 ? "New studio video" : "Another video", "Studio", 13)));
            if (tallHistory) {
                for (int i = 0; i < 20; i++) videos.add(new Video(String.format(java.util.Locale.ROOT, "history%04d", i),
                        "Fixture History video " + i, "Studio", null));
            }
            return new HistoryPage(videos,
                    pageHistory && identity.pageId() != null ? "page-fixture" : null,
                    pageHistory && identity.pageId() != null ? "history-pane" : null);
        }
        private static long expiry() { return System.currentTimeMillis() + 90_000; }
        private static Session session() { return new Session("access-fixture", "refresh-fixture", expiry()); }
    }
}
