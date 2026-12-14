package com.everyonesoftware.yourtube;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertNull;
import static org.junit.Assert.assertTrue;

import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.io.File;
import java.net.URI;
import java.nio.file.Files;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BooleanSupplier;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class TvAccountOwnershipTest {
    private static final String FIRST = "fixture-brand-one", SECOND = "fixture-brand-two";

    @Test public void sameNamedProfileCommitRetiresHeldTransportAdmission() throws Exception {
        exercise(false, false);
    }

    @Test public void switchingAwayAndBackCannotReviveHeldAdmission() throws Exception {
        exercise(true, false);
    }

    @Test public void profileCommitDropsAlreadyAdmittedLateReply() throws Exception {
        exercise(false, true);
    }

    private static void exercise(boolean switchBack, boolean holdReply) throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var root = Files.createTempDirectory(context.getCacheDir().toPath(), "tv-ownership-").toFile();
        var alias = "tv-ownership." + UUID.randomUUID();
        var profiles = new TvAccountsTest.Fixture();
        profiles.sameNamedBrands = true;
        var writer = new TvAccounts(root, alias, profiles);
        var transport = new HeldBrowse(holdReply);
        var reader = new TvAccounts(root, alias, transport);
        var feed = Executors.newSingleThreadExecutor();
        try {
            var initial = work(() -> writer.choose(writer.profiles(writer.approve(writer.begin())), 0));
            // Build the picker before preparing the read. The selection commits themselves need no provider work.
            var picker = work(() -> writer.profiles(initial.active().id()));
            assertEquals(picker.profiles().get(0).name(), picker.profiles().get(1).name());
            var old = work(() -> reader.prepareRead(initial.selection(), () -> false));
            assertNotNull(old);
            var pending = feed.submit(() -> old.history(() -> false));
            assertTrue("Old browse reached the transport fixture", transport.entered.await(10, TimeUnit.SECONDS));
            var changed = work(() -> writer.choose(picker, 1));
            assertEquals(initial.active(), changed.active());
            var latest = switchBack ? work(() -> writer.choose(picker, 0)) : changed;
            transport.release.countDown();
            var oldReply = pending.get(10, TimeUnit.SECONDS);
            assertEquals("Retired work must not pass transport admission", holdReply ? 1 : 0, transport.browses.get());
            assertNull("A retired private reply must not be delivered", oldReply);
            var current = work(() -> reader.prepareRead(latest.selection(), () -> false));
            assertNotNull(current);
            var videos = feed.submit(() -> current.history(() -> false)).get(10, TimeUnit.SECONDS);
            assertNotNull(videos);
            assertEquals(holdReply ? 2 : 1, transport.browses.get());
            assertEquals(switchBack ? FIRST : SECOND, transport.lastRoute);
        } finally {
            transport.release.countDown();
            feed.shutdownNow();
            TvAccountStore.keyStore().deleteEntry(alias + TvAccountStore.KEY_SUFFIX);
            deleteTree(root);
        }
    }

    private static void deleteTree(File file) {
        var children = file.listFiles();
        if (children != null) for (File child : children) deleteTree(child);
        assertTrue(file.delete());
    }

    private static <T> T work(Callable<T> action) throws Exception {
        return TvAccounts.WORKER.submit(action).get(10, TimeUnit.SECONDS);
    }

    private static final class HeldBrowse implements TvYouTubeAuth.Transport {
        final CountDownLatch entered = new CountDownLatch(1), release = new CountDownLatch(1);
        final AtomicInteger attempts = new AtomicInteger(), browses = new AtomicInteger();
        final boolean holdReply;
        volatile String lastRoute;

        HeldBrowse(boolean holdReply) { this.holdReply = holdReply; }

        @Override public TvYouTubeAuth.Reply fetch(URI uri, Map<String, String> headers, String body, int limit)
                throws InterruptedException {
            return fetch(uri, headers, body, limit, () -> false);
        }

        @Override public TvYouTubeAuth.Reply fetch(URI uri, Map<String, String> headers, String body, int limit,
                                                  BooleanSupplier cancelled) throws InterruptedException {
            return new TvYouTubeAuth.Reply(200, switch (uri.getPath()) {
                case "/tv" -> "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>";
                case "/s/tv/fixture/base.js" -> "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"";
                // Keep the same grant so credential comparison alone cannot hide the route race.
                case "/o/oauth2/token" -> "{\"access_token\":\"fixture-access\",\"refresh_token\":\"fixture-rotated\",\"expires_in\":3600}";
                case "/youtubei/v1/browse" -> {
                    boolean first = attempts.getAndIncrement() == 0;
                    if (first && !holdReply) hold();
                    // Same cancellation checkpoint as HttpTransport's network interceptor.
                    if (cancelled.getAsBoolean()) throw new InterruptedException();
                    lastRoute = headers.get("X-Goog-PageId");
                    browses.incrementAndGet();
                    if (first && holdReply) hold(); // Deliberately return the reply even after retirement.
                    yield "{\"contents\":{\"tvBrowseRenderer\":{\"content\":{\"tvSurfaceContentRenderer\":{\"content\":{\"gridRenderer\":{\"items\":[]}}}}}}}";
                }
                default -> throw new AssertionError("Unexpected provider route");
            });
        }

        private void hold() throws InterruptedException {
            entered.countDown();
            assertTrue("Fixture release timed out", release.await(15, TimeUnit.SECONDS));
        }
    }
}
