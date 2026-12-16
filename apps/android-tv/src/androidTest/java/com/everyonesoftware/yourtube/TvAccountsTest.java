package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.os.SystemClock;
import android.view.KeyEvent;
import android.view.accessibility.AccessibilityNodeInfo;
import androidx.test.core.app.ActivityScenario;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import java.io.File;
import java.net.URI;
import java.nio.file.Files;
import java.util.Arrays;
import java.util.Collections;
import java.util.List;
import java.util.UUID;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class TvAccountsTest {
    @Test public void approvedAccountsSwitchAndSurviveReopenWithIndependentCredentials() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var root = Files.createTempDirectory(context.getNoBackupFilesDir().toPath(), "tv-account-test").toFile();
        String alias = "tv-account-test." + UUID.randomUUID();
        Fixture provider = new Fixture();
        var accounts = new TvAccounts(root, alias, provider);
        try {
            var firstChoice = accounts.profiles(accounts.approve(accounts.begin()));
            assertNull(accounts.load().active());
            assertTrue(firstChoice.profiles().get(0).brand());
            var first = accounts.choose(firstChoice, 0).active();
            assertEquals("Fixture Owner", first.accountLabel());
            assertEquals("Fixture Brand", first.profileLabel());
            provider.second = true;
            var secondChoice = accounts.profiles(accounts.approve(accounts.begin()));
            assertEquals(first, accounts.load().active());
            var second = accounts.choose(secondChoice, 0).active();
            assertNotEquals(first.id(), second.id());
            assertEquals("Fixture Second", second.profileLabel());
            var reopened = new TvAccounts(root, alias, provider);
            assertEquals(Arrays.asList(second, first), reopened.load().accounts());
            assertEquals(first, reopened.switchTo(first.id()).active());
            assertEquals(first, accounts.load().active());
            assertTrue(reopened.profiles(first.id()).profiles().get(0).selected());
            assertTrue(provider.usedFirstGrant);
            assertTrue(reopened.profiles(first.id()).profiles().get(0).selected());
            assertTrue(provider.usedReplacement);
            assertTrue(reopened.profiles(second.id()).profiles().get(0).selected());
            assertTrue(provider.usedSecondGrant);
            var persisted = new String(Files.readAllBytes(new File(root, "accounts.enc").toPath()),
                    java.nio.charset.StandardCharsets.UTF_8);
            assertFalse(persisted.contains("fixture-grant"));
            assertFalse(persisted.contains("Fixture Brand"));
            assertFalse(persisted.contains("fixture-brand-route"));
            assertEquals(second, reopened.signOut(first.id()).active());
            assertEquals(Collections.singletonList(second), accounts.load().accounts());
            assertNull(reopened.signOut(second.id()).active());
            assertNull(accounts.load().active());
        } finally {
            for (var account : accounts.load().accounts()) accounts.signOut(account.id());
            TvAccountStore.keyStore().deleteEntry(alias + TvAccountStore.KEY_SUFFIX);
        }
    }

    @Test public void rejectsActivationFromAnUntrustedOriginBeforeApproval() throws Exception {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        var root = Files.createTempDirectory(context.getNoBackupFilesDir().toPath(), "tv-account-invalid").toFile();
        Fixture fixture = new Fixture();
        fixture.activation = URI.create("https://example.invalid/activate");
        var accounts = new TvAccounts(root, "tv-account-test." + UUID.randomUUID(), fixture);
        try { accounts.begin(); fail("Untrusted activation address was accepted"); }
        catch (TvAccounts.Failure expected) { assertEquals(TvAccounts.Failure.Reason.PROVIDER, expected.reason()); }
        assertNull(accounts.load().active());
    }

    @Test public void failedProfileCommitKeepsLabelAndRouteTogetherAfterReopen() throws Exception {
        try (var test = new PersistenceFixture()) {
            var account = test.add();
            var choice = test.accounts.profiles(account.id());
            test.blockPublish();
            expectFailure(TvAccounts.Failure.Reason.STORAGE, () -> test.accounts.choose(choice, 1));
            var reopened = test.reopen();
            assertEquals(account, reopened.load().active());
            test.unblockPublish();
            assertTrue(reopened.profiles(account.id()).profiles().get(0).selected());
            assertEquals("Fixture Owner", reopened.choose(choice, 1).active().profileLabel());
            assertTrue(test.reopen().profiles(account.id()).profiles().get(1).selected());
        }
    }

    @Test public void failedSignOutCanBeRetriedAfterReopen() throws Exception {
        try (var test = new PersistenceFixture()) {
            var account = test.add();
            test.blockPublish();
            expectFailure(TvAccounts.Failure.Reason.STORAGE, () -> test.accounts.signOut(account.id()));
            var reopened = test.reopen();
            assertNull(reopened.load().active());
            assertTrue(Files.exists(new File(test.vault.getParentFile(), "sign-out-" + account.id()).toPath()));
            test.unblockPublish();
            assertNull(reopened.load().active());
            assertFalse(Files.exists(new File(test.vault.getParentFile(), "sign-out-" + account.id()).toPath()));
            assertNull(test.reopen().load().active());
            expectFailure(TvAccounts.Failure.Reason.STORAGE, () -> test.reopen().profiles(account.id()));
            assertEquals(0, test.provider.refreshes);
        }
    }

    @Test public void missingRefreshResponseDoesNotSendTheOldGrantAgain() throws Exception {
        try (var test = new PersistenceFixture()) {
            var account = test.add();
            test.provider.loseRefreshReply = true;
            expectFailure(TvAccounts.Failure.Reason.RECONNECT, () -> test.accounts.profiles(account.id()));
            test.provider.loseRefreshReply = false;
            expectFailure(TvAccounts.Failure.Reason.RECONNECT, () -> test.reopen().profiles(account.id()));
            assertEquals(1, test.provider.refreshes);
            assertEquals(1, test.provider.lookups);
        }
    }

    @Test public void unrecordableSignOutReportsThatTheAccountCanReappear() throws Exception {
        try (var test = new PersistenceFixture()) {
            var account = test.add();
            var marker = new File(test.vault.getParentFile(), "sign-out-" + account.id()).toPath();
            Files.createDirectory(marker);
            try {
                expectFailure(TvAccounts.Failure.Reason.SIGN_OUT_UNRECORDED, () -> test.accounts.signOut(account.id()));
                var snapshot = test.reopen().load();
                assertNull(snapshot.active());
                assertEquals(account.id(), snapshot.retrySignOut());
                expectFailure(TvAccounts.Failure.Reason.SIGN_OUT_UNRECORDED, () -> test.reopen().switchTo(account.id()));
            } finally { Files.delete(marker); }
            assertNull(test.reopen().signOut(account.id()).active());
        }
    }

    @Test public void unrecordedSignOutCanBeRetriedEvenWhileTheVaultIsUnreadable() throws Exception {
        try (var test = new PersistenceFixture()) {
            var account = test.add();
            var vault = test.vault.toPath();
            var original = vault.resolveSibling("fixture-original-vault");
            var marker = vault.resolveSibling("sign-out-" + account.id());
            Files.createDirectory(marker);
            Files.move(vault, original);
            Files.createDirectory(vault);
            try {
                expectFailure(TvAccounts.Failure.Reason.SIGN_OUT_UNRECORDED, () -> test.accounts.signOut(account.id()));
                var reopened = test.reopen().load();
                assertNull(reopened.active());
                assertEquals(account.id(), reopened.retrySignOut());
            } finally {
                Files.delete(vault);
                Files.move(original, vault);
                Files.delete(marker);
                assertNull(test.reopen().signOut(account.id()).active());
            }
            assertNull(test.reopen().load().retrySignOut());
        }
    }

    @Test public void rotationSaveRetryAcrossInstancesDoesNotSendRetiredGrant() throws Exception {
        try (var test = new PersistenceFixture()) {
            var account = test.add();
            test.provider.afterRefresh = test::blockPublish;
            expectFailure(TvAccounts.Failure.Reason.STORAGE, () -> test.accounts.profiles(account.id()));
            assertEquals(1, test.provider.refreshes);
            assertEquals(1, test.provider.lookups);
            test.unblockPublish();
            test.provider.afterRefresh = null;
            assertTrue(test.reopen().profiles(account.id()).profiles().get(0).selected());
            assertEquals(1, test.provider.refreshes);
            assertEquals(2, test.provider.lookups);
            test.reopen().profiles(account.id());
            assertTrue("The next refresh did not use the persisted replacement", test.provider.usedReplacement);
        }
    }

    @Test public void interruptedRefreshDoesNotRestoreAPossiblyRetiredGrant() throws Exception {
        try (var test = new PersistenceFixture()) {
            var account = test.add();
            test.provider.interruptRefresh = true;
            try { test.accounts.profiles(account.id()); fail("Refresh did not interrupt"); }
            catch (InterruptedException expected) { }
            test.provider.interruptRefresh = false;
            expectFailure(TvAccounts.Failure.Reason.RECONNECT, () -> test.reopen().profiles(account.id()));
            assertEquals(1, test.provider.refreshes);
            assertNull(test.reopen().signOut(account.id()).active());
        }
    }

    @Test public void unreadableDirectoryNeverRestoresDisplayLabels() throws Exception {
        try (var test = new PersistenceFixture()) {
            var account = test.add();
            byte[] valid = Files.readAllBytes(test.vault.toPath());
            byte[] corrupt = valid.clone();
            corrupt[corrupt.length - 1] ^= 1;
            try {
                Files.write(test.vault.toPath(), corrupt);
                expectFailure(TvAccounts.Failure.Reason.STORAGE, () -> test.reopen().load());
                expectFailure(TvAccounts.Failure.Reason.STORAGE, () -> test.reopen().switchTo(account.id()));
                assertEquals(0, test.provider.refreshes);
            } finally { Files.write(test.vault.toPath(), valid); }
        }
    }

    @Test public void missingPublishedDirectoryDoesNotRestoreUnpublishedAccounts() throws Exception {
        try (var test = new PersistenceFixture()) {
            var account = test.add();
            var staged = test.obstruction.getParentFile().toPath();
            Files.move(test.vault.toPath(), staged);
            try {
                assertNull(test.reopen().load().active());
                expectFailure(TvAccounts.Failure.Reason.STORAGE, () -> test.reopen().switchTo(account.id()));
                assertEquals(0, test.provider.refreshes);
            } finally { Files.move(staged, test.vault.toPath()); }
        }
    }

    @Test public void legacyCleanupFailureIsRetriedAcrossInstancesWithoutRestoringLegacyLabels() throws Exception {
        try (var test = new PersistenceFixture()) {
            String slot = UUID.randomUUID().toString();
            String legacyAlias = test.alias + "." + slot;
            File slotDir = new File(test.root, slot);
            File login = new File(slotDir, "login");
            File obstruction = new File(slotDir, "login.new/blocked");
            var legacy = new YouTubeLoginStore(slotDir, legacyAlias);
            legacy.save(new YouTubeLoginStore.Saved("fixture-legacy", true, null));
            File legacyIndex = new File(test.root, "accounts.json");
            Files.write(legacyIndex.toPath(), ("[{\"slot\":\"" + slot
                    + "\",\"account\":\"Fixture Old\",\"profile\":\"Fixture Old\"}]")
                    .getBytes(java.nio.charset.StandardCharsets.UTF_8));
            try {
                Files.createDirectory(obstruction.getParentFile().toPath());
                Files.createFile(obstruction.toPath());
                expectFailure(TvAccounts.Failure.Reason.STORAGE, () -> test.accounts.load());
                assertTrue(legacyIndex.exists());
            } finally {
                Files.deleteIfExists(obstruction.toPath());
                Files.deleteIfExists(obstruction.getParentFile().toPath());
            }
            assertNull(test.reopen().load().active());
            assertFalse(login.exists());
            assertFalse(legacyIndex.exists());
            assertFalse(TvAccountStore.keyStore().containsAlias(legacyAlias));
        }
    }

    @FunctionalInterface private interface Action { void run() throws Exception; }

    private static void expectFailure(TvAccounts.Failure.Reason reason, Action action) throws Exception {
        try { action.run(); fail("Expected account operation failure"); }
        catch (TvAccounts.Failure expected) { assertEquals(reason, expected.reason()); }
    }

    private static final class PersistenceFixture implements AutoCloseable {
        final File root = Files.createTempDirectory(InstrumentationRegistry.getInstrumentation()
                .getTargetContext().getNoBackupFilesDir().toPath(), "tv-account-fault").toFile();
        final File vault = new File(root, "accounts.enc");
        final File obstruction = new File(root, "accounts.enc.new/blocked");
        final String alias = "tv-account-test." + UUID.randomUUID();
        final Fixture provider = new Fixture();
        final TvAccounts accounts = reopen();

        PersistenceFixture() throws Exception { }
        TvAccounts reopen() { return new TvAccounts(root, alias, provider); }
        TvAccounts.Account add() throws Exception {
            return accounts.choose(accounts.profiles(accounts.approve(accounts.begin())), 0).active();
        }
        void blockPublish() {
            try {
                Files.createDirectory(obstruction.getParentFile().toPath());
                Files.createFile(obstruction.toPath());
            } catch (java.io.IOException failure) { throw new AssertionError("Could not inject a storage fault"); }
        }
        void unblockPublish() throws Exception {
            Files.deleteIfExists(obstruction.toPath());
            Files.deleteIfExists(obstruction.getParentFile().toPath());
        }
        @Override public void close() throws Exception {
            unblockPublish();
            try {
                for (var account : accounts.load().accounts()) accounts.signOut(account.id());
            } finally { TvAccountStore.keyStore().deleteEntry(alias + TvAccountStore.KEY_SUFFIX); }
        }
    }

    @Test public void remoteMovesFromHomeThroughAccountSearchAndSettingsToContent() throws Exception {
        var test = InstrumentationRegistry.getInstrumentation();
        var context = test.getTargetContext();
        var accounts = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", new Fixture());
        assertTrue("Use a clean TV test installation", accounts.load().accounts().isEmpty());
        var account = accounts.choose(accounts.profiles(accounts.approve(accounts.begin())), 0).active();
        stubHomeBootstrap();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            String avatar = "Switch accounts. Current YouTube profile: Fixture Brand";
            awaitNode(avatar, false);
            awaitNode("Home", true);
            moveToAccount(test, avatar);
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            awaitNode(avatar, true);
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_UP);
            awaitNode("Settings", true);
        } finally {
            TvAccounts.transportForTest = null;
            accounts.signOut(account.id());
        }
    }

    private static void moveToAccount(android.app.Instrumentation test, String avatar) throws Exception {
        awaitNode("Home", true);
        for (String label : new String[]{"Search", "Subscriptions", "History", "Likes", "Playlists", "Settings", avatar}) {
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            awaitNode(label, true);
        }
    }

    @Test public void sidebarAvatarSwitchesWithTheRemoteAndReceivesFocusBack() throws Exception {
        var test = InstrumentationRegistry.getInstrumentation();
        var context = test.getTargetContext();
        Fixture fixture = new Fixture();
        var accounts = new TvAccounts(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1", fixture);
        assertTrue("Use a clean TV test installation", accounts.load().accounts().isEmpty());
        stubHomeBootstrap();
        try {
            var first = accounts.choose(accounts.profiles(accounts.approve(accounts.begin())), 0).active();
            fixture.second = true;
            accounts.choose(accounts.profiles(accounts.approve(accounts.begin())), 0);
            accounts.switchTo(first.id());
            try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
                awaitNode("Switch accounts. Current YouTube profile: Fixture Brand", false);
                moveToAccount(test, "Switch accounts. Current YouTube profile: Fixture Brand");
                test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
                awaitNode("Fixture Owner\nYouTube profile: Fixture Brand · Active", true);
                test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
                awaitNode("Fixture Second\nYouTube profile: Fixture Second", true);
                test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
                awaitNode("Switch accounts. Current YouTube profile: Fixture Second", true);
            }
            assertEquals("Fixture Second", accounts.load().active().profileLabel());
        } finally {
            TvAccounts.transportForTest = null;
            for (var account : accounts.load().accounts()) accounts.signOut(account.id());
        }
    }

    @Test public void failedSignOutWarnsAfterActivityRecreationAndCanBeRetried() throws Exception {
        var test = InstrumentationRegistry.getInstrumentation();
        var context = test.getTargetContext();
        var root = new File(context.getNoBackupFilesDir(), "tv-accounts");
        var accounts = new TvAccounts(root, context.getPackageName() + ".youtube-sign-in.v1", new Fixture());
        assertTrue("Use a clean TV test installation", accounts.load().accounts().isEmpty());
        var signedIn = accounts.choose(accounts.profiles(accounts.approve(accounts.begin())), 0).active();
        var obstruction = root.toPath().resolve("sign-out-" + signedIn.id());
        var held = new java.util.concurrent.CountDownLatch(1);
        var release = new java.util.concurrent.CountDownLatch(1);
        stubHomeBootstrap();
        try (var scenario = ActivityScenario.launch(LivingRoomActivity.class)) {
            awaitNode("Switch accounts. Current YouTube profile: Fixture Brand", false);
            moveToAccount(test, "Switch accounts. Current YouTube profile: Fixture Brand");
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            awaitNode("Fixture Owner\nYouTube profile: Fixture Brand · Active", true);
            for (int i = 0; i < 3; i++) test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            awaitNode("Sign out", true);
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            awaitNode("Cancel", true);
            Files.createDirectory(obstruction);
            TvAccounts.WORKER.execute(() -> {
                held.countDown();
                try { release.await(15, java.util.concurrent.TimeUnit.SECONDS); }
                catch (InterruptedException ex) { Thread.currentThread().interrupt(); }
            });
            assertTrue(held.await(5, java.util.concurrent.TimeUnit.SECONDS));
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_DOWN);
            awaitNode("Sign out on this TV", true);
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            awaitNode("Removing the account from this TV…", false);
            scenario.recreate();
            release.countDown();
            awaitNode("Could not record sign-out on this TV. This account may return if you reopen Tuber. Try signing out again.", false);
            assertNull(TvAccounts.WORKER.submit(() -> accounts.load().active()).get());
            awaitNode("Try again", true);
            Files.delete(obstruction);
            test.sendKeyDownUpSync(KeyEvent.KEYCODE_DPAD_CENTER);
            // The retry must dismiss the dialog and return to the Home window.
            awaitNode("Home", false);
            assertNull(TvAccounts.WORKER.submit(() -> accounts.load().active()).get());
        } finally {
            release.countDown();
            TvAccounts.transportForTest = null;
            Files.deleteIfExists(obstruction);
            TvAccounts.WORKER.submit(() -> accounts.signOut(signedIn.id())).get();
        }
    }

    private static void stubHomeBootstrap() {
        TvAccounts.transportForTest = (uri, headers, body, limit) -> {
            assertEquals("These navigation fixtures need only the credential-free Home bootstrap", "/tv", uri.getPath());
            assertNull(headers.get("Authorization"));
            assertNull(body);
            return new TvYouTubeAuth.Reply(503, "");
        };
    }

    private static void awaitNode(String label, boolean focused) {
        var automation = InstrumentationRegistry.getInstrumentation().getUiAutomation();
        long deadline = SystemClock.uptimeMillis() + 10_000;
        do {
            if (hasNode(automation.getRootInActiveWindow(), label, focused)) return;
            SystemClock.sleep(100);
        } while (SystemClock.uptimeMillis() < deadline);
        fail("Missing TV control: " + label + (focused ? " (focused)" : ""));
    }

    private static boolean hasNode(AccessibilityNodeInfo node, String label, boolean focused) {
        if (node == null) return false;
        if ((!focused || node.isFocused()) && (label.contentEquals(
                node.getText() == null ? "" : node.getText()) || label.contentEquals(
                node.getContentDescription() == null ? "" : node.getContentDescription()))) return true;
        for (int i = 0; i < node.getChildCount(); i++) if (hasNode(node.getChild(i), label, focused)) return true;
        return false;
    }

    static final class Fixture implements YouTubeAuth {
        boolean second;
        boolean sameNamedBrands;
        int refreshes;
        int lookups;
        boolean usedFirstGrant;
        boolean usedSecondGrant;
        boolean usedReplacement;
        boolean interruptRefresh;
        boolean loseRefreshReply;
        Runnable afterRefresh;
        URI activation = URI.create("https://www.youtube.com/activate");
        @Override public Authorization begin(String deviceId) {
            return new Authorization("FIXTURE", activation, "fixture-device-code", System.currentTimeMillis() + 60_000, 1);
        }
        @Override public Session complete(Authorization code) {
            return new Session(second ? "fixture-access-2" : "fixture-access-1",
                    second ? "fixture-grant-2" : "fixture-grant-1", Long.MAX_VALUE);
        }
        @Override public Session refresh(String token) throws InterruptedException, Failure {
            refreshes++;
            usedReplacement = "fixture-rotated".equals(token);
            usedFirstGrant = "fixture-grant-1".equals(token);
            usedSecondGrant = "fixture-grant-2".equals(token);
            if (interruptRefresh) throw new InterruptedException();
            if (loseRefreshReply) throw new Failure(Problem.NETWORK);
            if (afterRefresh != null) afterRefresh.run();
            if (usedSecondGrant) return new Session("fixture-access-2", token, Long.MAX_VALUE);
            return new Session("fixture-access-1", "fixture-rotated", Long.MAX_VALUE);
        }
        @Override public List<Identity> identities(Session session) {
            lookups++;
            if (session.accessToken().equals("fixture-access-2"))
                return Collections.singletonList(new Identity("Fixture Second", null, null));
            if (sameNamedBrands) return Arrays.asList(new Identity("Fixture Brand", null, "fixture-brand-one"),
                    new Identity("Fixture Brand", null, "fixture-brand-two"), new Identity("Fixture Owner", null, null));
            return Arrays.asList(new Identity("Fixture Brand", null, "fixture-brand-route"),
                    new Identity("Fixture Owner", null, null));
        }
        @Override public HomePage homePage(Session session, Identity identity, String cursor) { throw new AssertionError(); }
        @Override public HistoryPage historyPage(Session session, Identity identity, String cursor, String target) { throw new AssertionError(); }
    }
}
