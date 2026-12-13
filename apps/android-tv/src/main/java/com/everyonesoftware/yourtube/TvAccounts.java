package com.everyonesoftware.yourtube;

import android.content.Context;
import java.io.File;
import java.io.IOException;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.NoSuchFileException;
import java.nio.file.Path;
import java.security.GeneralSecurityException;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** All blocking work is serialized on WORKER; the UI never owns a provider token. */
public final class TvAccounts {
    public static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final int MAX_ACCOUNTS = 8;
    private static final int MAX_PROFILES = 100;
    private static final int MAX_GRANT_FIELD_BYTES = 16_384;
    // Worker-confined; survives Activity recreation but is never saved (Session has an access token).
    private record SlotKey(File directory, String slot) { }
    private static final HashMap<SlotKey, YouTubeAuth.Session> PENDING_REFRESH = new HashMap<>();
    // Populated only by approval or an explicit profile lookup, never by artwork restore.
    // Worker-confined and never written to the account store.
    private record OwnerPhoto(String label, String source) {
        @Override public String toString() { return "OwnerPhoto[redacted]"; }
    }
    private static final HashMap<SlotKey, OwnerPhoto> OWNER_PHOTOS = new HashMap<>();
    // When even the durable marker fails, keep the slot blocked and retryable in this process.
    private static final LinkedHashSet<SlotKey> UNRECORDED_SIGN_OUTS = new LinkedHashSet<>();
    private final File directory;
    private final TvAccountStore accountStore;
    private final String aliasPrefix;
    private final YouTubeAuth provider;
    private final RefreshTransport refreshTransport;
    private boolean checkedLegacy;

    static TvYouTubeAuth.Transport transportForTest;

    public TvAccounts(Context context) {
        this(new File(context.getNoBackupFilesDir(), "tv-accounts"),
                context.getPackageName() + ".youtube-sign-in.v1",
                transportForTest == null ? new TvYouTubeAuth.HttpTransport() : transportForTest);
    }

    TvAccounts(File directory, String aliasPrefix, TvYouTubeAuth.Transport transport) {
        this(directory, aliasPrefix, new RefreshTransport(transport));
    }

    private TvAccounts(File directory, String aliasPrefix, RefreshTransport transport) {
        this(directory, aliasPrefix, new TvYouTubeAuth(transport, System::currentTimeMillis, Thread::sleep), transport);
    }

    TvAccounts(File directory, String aliasPrefix, YouTubeAuth provider) {
        this(directory, aliasPrefix, provider, null);
    }

    private TvAccounts(File directory, String aliasPrefix, YouTubeAuth provider, RefreshTransport refreshTransport) {
        this.directory = directory.getAbsoluteFile();
        this.accountStore = new TvAccountStore(this.directory, aliasPrefix);
        this.aliasPrefix = aliasPrefix;
        this.provider = provider;
        this.refreshTransport = refreshTransport;
    }

    public record Account(String id, String accountLabel, String profileLabel) {
        @Override public String toString() { return "Account[redacted]"; }
    }

    private record Saved(Account account, String refreshGrant, String pageId, boolean refreshing) {
        @Override public String toString() { return "Saved[redacted]"; }
        Saved withRefresh(String grant, boolean pending) { return new Saved(account, grant, pageId, pending); }
    }

    /** In-memory selection identity, separate from labels and with no route accessor. */
    public static final class Selection {
        private final String slot;
        private final String route;

        private Selection(String slot, String route) {
            this.slot = slot;
            this.route = route;
        }

        @Override public boolean equals(Object other) {
            return other instanceof Selection selection && slot.equals(selection.slot) && Objects.equals(route, selection.route);
        }
        @Override public int hashCode() { return Objects.hash(slot, route); }
        @Override public String toString() { return "Selection[redacted]"; }
    }

    public record Directory(List<Account> accounts, String retrySignOut, String activePhoto, Selection selection) {
        public Directory { accounts = Collections.unmodifiableList(new ArrayList<>(accounts)); }
        public Directory(List<Account> accounts) { this(accounts, null, null, null); }
        public Account active() { return accounts.isEmpty() ? null : accounts.get(0); }
        public boolean canAdd() { return retrySignOut == null && accounts.size() < MAX_ACCOUNTS; }
        @Override public String toString() { return "Directory[redacted]"; }
    }

    public static final class Pairing {
        private final YouTubeAuth.Authorization authorization;
        private Pairing(YouTubeAuth.Authorization authorization) { this.authorization = authorization; }
        public String code() { return authorization.userCode(); }
        public URI activation() { return authorization.verificationUri(); }
        public long expiresAtMillis() { return authorization.expiresAtMs(); }
    }

    public record Profile(String name, boolean brand, boolean selected) {
        @Override public String toString() { return "Profile[redacted]"; }
    }

    public static final class Approval {
        private final YouTubeAuth.Session session;
        private Approval(YouTubeAuth.Session session) { this.session = session; }
    }

    public static final class Choice {
        private final String slot;
        private final String refreshToken;
        private final List<YouTubeAuth.Identity> identities;
        private final List<Profile> profiles;
        private final Directory directory;
        private Choice(String slot, String refreshToken, List<YouTubeAuth.Identity> identities,
                       Saved existing, Directory directory) {
            this.slot = slot;
            this.refreshToken = refreshToken;
            this.identities = identities;
            this.directory = directory;
            var available = new ArrayList<Profile>();
            for (var identity : identities) available.add(new Profile(display(identity.name()),
                    identity.pageId() != null, existing != null && Objects.equals(existing.pageId(), identity.pageId())));
            this.profiles = Collections.unmodifiableList(available);
        }
        public List<Profile> profiles() { return profiles; }
        public Directory directory() { return directory; }
    }

    public static final class Failure extends Exception {
        public enum Reason { EXPIRED, DECLINED, OFFLINE, RECONNECT, NO_PROFILES, STORAGE, SIGN_OUT_UNRECORDED, CAPACITY, PROVIDER }
        private final Reason reason;
        private Failure(Reason reason) { super(reason.name()); this.reason = reason; }
        public Reason reason() { return reason; }
    }

    public Directory load() throws Failure {
        try { return snapshot(read()); }
        catch (Failure failure) {
            // The failed removal can be retried without trusting or displaying any saved rows.
            String retry = firstUnrecordedSignOut();
            if (retry == null) throw failure;
            return new Directory(Collections.emptyList(), retry, null, null);
        }
    }

    public Pairing begin() throws Failure, InterruptedException {
        if (!load().canAdd()) throw new Failure(Failure.Reason.CAPACITY);
        try {
            var device = new YouTubeLoginStore(new File(directory, "device"), aliasPrefix + ".device");
            Pairing result = new Pairing(provider.begin(device.deviceId()));
            if (!YouTubeAuth.allowedActivation(result.activation()) || result.code().length() > 64
                    || !result.code().matches("[A-Za-z0-9 -]+")) throw new Failure(Failure.Reason.PROVIDER);
            return result;
        } catch (YouTubeAuth.Failure failure) { throw mapped(failure); }
        catch (YouTubeLoginStore.Failure failure) { throw storage(); }
    }

    public Approval approve(Pairing pairing) throws Failure, InterruptedException {
        try { return new Approval(provider.complete(pairing.authorization)); }
        catch (YouTubeAuth.Failure failure) { throw mapped(failure); }
    }

    public Choice profiles(Approval approval) throws Failure, InterruptedException {
        try { return new Choice(null, approval.session.refreshToken(), identities(approval.session), null, null); }
        catch (YouTubeAuth.Failure failure) { throw mapped(failure); }
    }

    public Choice profiles(String id) throws Failure, InterruptedException {
        var rows = read();
        var previous = require(rows, id);
        int position = rows.indexOf(previous);
        var key = new SlotKey(directory, id);
        var renewed = PENDING_REFRESH.get(key);
        boolean savingPending = renewed != null;
        try {
            if (renewed == null) {
                // A new process cannot know whether an outstanding request retired the old grant.
                if (previous.refreshing()) throw new Failure(Failure.Reason.RECONNECT);
                renewed = refresh(previous.refreshGrant(), () -> {
                    rows.set(position, previous.withRefresh(previous.refreshGrant(), true));
                    write(rows);
                });
                PENDING_REFRESH.put(key, renewed);
            }
            // Retry this write, not the refresh request. Do not look up profiles until committed.
            rows.set(position, previous.withRefresh(renewed.refreshToken(), false));
            write(rows);
            PENDING_REFRESH.remove(key);
            if (savingPending && renewed.expiresAtMs() <= System.currentTimeMillis()) return profiles(id);
            var identities = identities(renewed);
            rememberOwnerPhoto(id, ownerIdentity(identities));
            return new Choice(id, renewed.refreshToken(), identities, previous, snapshot(rows));
        } catch (YouTubeAuth.Failure failure) { throw mapped(failure); }
    }

    private static YouTubeAuth.Identity ownerIdentity(List<YouTubeAuth.Identity> identities) {
        return identities.stream().filter(row -> row.pageId() == null).findFirst().orElse(null);
    }

    private void rememberOwnerPhoto(String id, YouTubeAuth.Identity owner) {
        var key = new SlotKey(directory, id);
        if (owner == null || owner.photoUrl() == null) OWNER_PHOTOS.remove(key);
        else OWNER_PHOTOS.put(key, new OwnerPhoto(display(owner.name()), owner.photoUrl()));
    }

    @FunctionalInterface private interface RefreshMarker { void write() throws Failure; }

    private YouTubeAuth.Session refresh(String grant, RefreshMarker marker) throws Failure, InterruptedException {
        if (refreshTransport != null) return refreshTransport.refresh(provider, grant, marker);
        // A provider without a dispatch hook must be treated as potentially sending immediately.
        marker.write();
        try { return provider.refresh(grant); }
        catch (YouTubeAuth.Failure failure) { throw new Failure(Failure.Reason.RECONNECT); }
    }

    private static final class MarkerWriteFailure extends RuntimeException {
        private final Failure failure;
        MarkerWriteFailure(Failure failure) { this.failure = failure; }
    }

    /** Worker-confined adapter; only an active refresh can arm the durable marker. */
    private static final class RefreshTransport implements TvYouTubeAuth.Transport {
        private final TvYouTubeAuth.Transport delegate;
        private RefreshMarker marker;
        private boolean dispatched;

        RefreshTransport(TvYouTubeAuth.Transport delegate) { this.delegate = delegate; }

        YouTubeAuth.Session refresh(YouTubeAuth provider, String grant, RefreshMarker marker)
                throws Failure, InterruptedException {
            this.marker = marker;
            dispatched = false;
            try { return provider.refresh(grant); }
            catch (MarkerWriteFailure storageFailure) { throw storageFailure.failure; }
            catch (YouTubeAuth.Failure failure) {
                // After admission a missing or failed reply cannot prove the old grant is still valid.
                throw dispatched ? new Failure(Failure.Reason.RECONNECT) : mapped(failure);
            } finally { this.marker = null; }
        }

        @Override public TvYouTubeAuth.Reply fetch(URI uri, Map<String, String> headers, String body, int limit)
                throws IOException, InterruptedException, YouTubeAuth.Failure {
            return fetch(uri, headers, body, limit, () -> false);
        }

        @Override public TvYouTubeAuth.Reply fetch(URI uri, Map<String, String> headers, String body, int limit,
                BooleanSupplier cancelled) throws IOException, InterruptedException, YouTubeAuth.Failure {
            // Cold bootstrap uses only credential-free GETs. In a refresh the sole POST carries the grant.
            if (marker != null && body != null) {
                if (dispatched) throw new IOException();
                try { marker.write(); }
                catch (Failure failure) { throw new MarkerWriteFailure(failure); }
                dispatched = true;
            }
            return delegate.fetch(uri, headers, body, limit, cancelled);
        }
    }

    private List<YouTubeAuth.Identity> identities(YouTubeAuth.Session grant)
            throws Failure, YouTubeAuth.Failure, InterruptedException {
        List<YouTubeAuth.Identity> found = provider.identities(grant);
        if (found.isEmpty()) throw new Failure(Failure.Reason.NO_PROFILES);
        if (found.size() > MAX_PROFILES) throw new Failure(Failure.Reason.PROVIDER);
        var routes = new java.util.HashSet<String>();
        for (var identity : found) if (!routes.add(identity.pageId())) throw new Failure(Failure.Reason.PROVIDER);
        return Collections.unmodifiableList(new ArrayList<>(found));
    }

    public Directory choose(Choice choice, int position) throws Failure {
        var rows = read();
        var identity = choice.identities.get(position);
        // Only an exact credential match proves the same saved grant. Never merge by name.
        var previous = choice.slot == null ? rows.stream()
                .filter(row -> row.refreshGrant().equals(choice.refreshToken)).findFirst().orElse(null)
                : require(rows, choice.slot);
        if (previous == null && rows.size() >= MAX_ACCOUNTS) throw new Failure(Failure.Reason.CAPACITY);
        if (previous != null && isUnrecorded(previous.account().id())) throw storage();
        if (previous != null && (previous.refreshing() || !previous.refreshGrant().equals(choice.refreshToken)))
            throw storage();
        String slot = previous == null ? UUID.randomUUID().toString() : previous.account().id();
        var owner = ownerIdentity(choice.identities);
        String accountLabel = display(owner == null ? identity.name() : owner.name());
        rows.remove(previous);
        rows.add(0, new Saved(new Account(slot, accountLabel, display(identity.name())), choice.refreshToken,
                identity.pageId(), false));
        write(rows);
        rememberOwnerPhoto(slot, owner);
        return snapshot(rows);
    }

    public Directory signOut(String id) throws Failure {
        if (id == null || !isSlot(id)) throw storage();
        var root = directory.toPath();
        Path marker = root.resolve("sign-out-" + id);
        var key = new SlotKey(directory, id);
        OWNER_PHOTOS.remove(key);
        try {
            Files.createDirectories(root);
            if (!Files.isRegularFile(marker, java.nio.file.LinkOption.NOFOLLOW_LINKS)) Files.createFile(marker);
            TvAccountStore.syncDirectory(root);
        } catch (IOException | RuntimeException failure) {
            UNRECORDED_SIGN_OUTS.add(key);
            PENDING_REFRESH.remove(key);
            throw new Failure(Failure.Reason.SIGN_OUT_UNRECORDED);
        }
        UNRECORDED_SIGN_OUTS.remove(key);
        var rows = read();
        if (Files.exists(marker, java.nio.file.LinkOption.NOFOLLOW_LINKS)) throw storage();
        return snapshot(rows);
    }

    public Directory switchTo(String id) throws Failure {
        var rows = read();
        var selected = require(rows, id);
        rows.remove(selected);
        rows.add(0, selected);
        write(rows);
        return snapshot(rows);
    }

    private Saved require(List<Saved> rows, String id) throws Failure {
        if (isUnrecorded(id)) throw new Failure(Failure.Reason.SIGN_OUT_UNRECORDED);
        for (var row : rows) if (row.account().id().equals(id)) return row;
        throw storage();
    }

    private boolean isUnrecorded(String id) { return UNRECORDED_SIGN_OUTS.contains(new SlotKey(directory, id)); }

    private Directory snapshot(List<Saved> rows) {
        var accounts = new ArrayList<Account>();
        Selection selection = null;
        for (var row : rows) {
            if (isUnrecorded(row.account().id())) continue;
            if (selection == null) selection = new Selection(row.account().id(), row.pageId());
            accounts.add(row.account());
        }
        String source = null;
        if (!accounts.isEmpty()) {
            var active = accounts.get(0);
            var photo = OWNER_PHOTOS.get(new SlotKey(directory, active.id()));
            if (photo != null && photo.label().equals(active.accountLabel())) source = photo.source();
        }
        return new Directory(accounts, firstUnrecordedSignOut(), source, selection);
    }

    private String firstUnrecordedSignOut() {
        return UNRECORDED_SIGN_OUTS.stream().filter(key -> directory.equals(key.directory()))
                .map(SlotKey::slot).findFirst().orElse(null);
    }

    private ArrayList<Saved> read() throws Failure {
        var rows = new ArrayList<Saved>();
        byte[] bytes = null;
        try {
            discardLegacy();
            bytes = accountStore.load();
            if (bytes == null) return finishSignOuts(rows);
            var json = new JSONArray(new String(bytes, StandardCharsets.UTF_8));
            if (json.length() > MAX_ACCOUNTS) throw storage();
            for (int i = 0; i < json.length(); i++) {
                var row = json.getJSONObject(i);
                String id = row.getString("slot");
                if (!isSlot(id) || rows.stream().anyMatch(r -> r.account().id().equals(id))) throw storage();
                String grant = grantField(row.get("grant"));
                Object route = row.get("route");
                String pageId = route == JSONObject.NULL ? null : grantField(route);
                if (!(row.get("refreshing") instanceof Boolean refreshing)) throw storage();
                var account = new Account(id, display(row.getString("account")), display(row.getString("profile")));
                rows.add(new Saved(account, grant, pageId, refreshing));
            }
            return finishSignOuts(rows);
        } catch (IOException | GeneralSecurityException | JSONException | RuntimeException failure) { throw storage(); }
        finally { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
    }

    private ArrayList<Saved> finishSignOuts(ArrayList<Saved> rows) throws IOException {
        var root = directory.toPath();
        var markers = new ArrayList<Path>();
        try (var entries = Files.newDirectoryStream(root, "sign-out-*")) {
            for (var path : entries) {
                String id = path.getFileName().toString().substring("sign-out-".length());
                if (!isSlot(id) || !Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
                rows.removeIf(row -> row.account().id().equals(id));
                var key = new SlotKey(directory, id);
                PENDING_REFRESH.remove(key);
                OWNER_PHOTOS.remove(key);
                markers.add(path);
            }
        } catch (NoSuchFileException absent) { return rows; }
        if (!markers.isEmpty()) {
            // Marked grants cannot be selected while the durable replacement is blocked.
            try { write(rows); }
            catch (Failure postponed) { return rows; }
            for (Path marker : markers) Files.deleteIfExists(marker);
            TvAccountStore.syncDirectory(root);
        }
        return rows;
    }

    private void write(List<Saved> rows) throws Failure {
        byte[] bytes = null;
        try {
            var json = new JSONArray();
            for (var row : rows) json.put(new JSONObject().put("slot", row.account().id())
                    .put("account", row.account().accountLabel()).put("profile", row.account().profileLabel())
                    .put("grant", grantField(row.refreshGrant())).put("route", row.pageId() == null
                            ? JSONObject.NULL : grantField(row.pageId())).put("refreshing", row.refreshing()));
            bytes = json.toString().getBytes(StandardCharsets.UTF_8);
            accountStore.save(bytes);
        } catch (IOException | GeneralSecurityException | JSONException | RuntimeException failure) { throw storage(); }
        finally { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
    }

    private static String grantField(Object value) throws Failure {
        if (!(value instanceof String text) || text.isEmpty() || text.length() > MAX_GRANT_FIELD_BYTES
                || text.getBytes(StandardCharsets.UTF_8).length > MAX_GRANT_FIELD_BYTES) throw storage();
        return text;
    }

    private static boolean isSlot(String value) {
        try { return UUID.fromString(value).toString().equals(value); }
        catch (IllegalArgumentException invalid) { return false; }
    }

    private void discardLegacy() throws IOException, Failure {
        if (checkedLegacy) return;
        // The development format could have mismatched labels and routes. Never import its rows.
        var root = directory.toPath();
        var legacySlots = new ArrayList<Path>();
        var legacyIndex = new ArrayList<Path>();
        try (var entries = Files.newDirectoryStream(root)) {
            for (var entry : entries) {
                String name = entry.getFileName().toString();
                if (isSlot(name)) legacySlots.add(entry);
                else if (name.equals("accounts.json") || name.equals("accounts.json.bak")
                        || name.equals("accounts.json.new")) legacyIndex.add(entry);
            }
        } catch (NoSuchFileException absent) { checkedLegacy = true; return; }
        for (var slot : legacySlots) {
            try { new YouTubeLoginStore(slot.toFile(), aliasPrefix + "." + slot.getFileName()).clear(); }
            catch (YouTubeLoginStore.Failure failure) { throw storage(); }
            // Keep this retry marker until both the legacy key and credential files were removed.
            Files.delete(slot);
        }
        for (var index : legacyIndex) Files.delete(index);
        if (!legacySlots.isEmpty() || !legacyIndex.isEmpty()) TvAccountStore.syncDirectory(root);
        checkedLegacy = true;
    }

    private static String display(String name) {
        StringBuilder clean = new StringBuilder();
        name.codePoints().filter(c -> !Character.isISOControl(c) && Character.getType(c) != Character.FORMAT
                && c != 0x2028 && c != 0x2029).limit(100).forEach(clean::appendCodePoint);
        String value = clean.toString().trim();
        return value.isEmpty() ? "YouTube profile" : value;
    }

    private static Failure storage() { return new Failure(Failure.Reason.STORAGE); }
    private static Failure mapped(YouTubeAuth.Failure failure) {
        return new Failure(switch (failure.problem) {
            case EXPIRED -> Failure.Reason.EXPIRED;
            case DECLINED -> Failure.Reason.DECLINED;
            case NETWORK, POLL_TRANSIENT -> Failure.Reason.OFFLINE;
            case AUTH_REQUIRED, REFRESH_GRANT_REJECTED -> Failure.Reason.RECONNECT;
            default -> Failure.Reason.PROVIDER;
        });
    }
}
