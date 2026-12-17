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
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;
import org.json.JSONArray;
import org.json.JSONException;
import org.json.JSONObject;

/** Account admission and credential writes are serialized on WORKER; the UI never owns a provider token. */
public final class TvAccounts {
    public static final ExecutorService WORKER = Executors.newSingleThreadExecutor();
    private static final ExecutorService ARTWORK = Executors.newSingleThreadExecutor();
    private static final int MAX_ACCOUNTS = 8;
    private static final int MAX_PROFILES = 100;
    private static final int MAX_GRANT_FIELD_BYTES = 16_384;
    // Worker-confined; survives Activity recreation but is never saved (Session has an access token).
    private record SlotKey(File directory, String slot) { }
    private static final HashMap<SlotKey, YouTubeAuth.Session> PENDING_REFRESH = new HashMap<>();
    // The optional, encrypted artwork cache is separate from the credential snapshot.
    private record OwnerPhoto(String label, String source) {
        @Override public String toString() { return "OwnerPhoto[redacted]"; }
    }
    private static final HashMap<SlotKey, OwnerPhoto> OWNER_PHOTOS = new HashMap<>();
    // When even the durable marker fails, keep the slot blocked and retryable in this process.
    private static final LinkedHashSet<SlotKey> UNRECORDED_SIGN_OUTS = new LinkedHashSet<>();
    private static final Map<File, StoreOwnership> OWNERSHIP = new ConcurrentHashMap<>();
    private final File directory;
    private final TvAccountStore accountStore;
    private final StoreOwnership ownership;
    private final String aliasPrefix;
    private final YouTubeAuth provider;
    private final RefreshTransport refreshTransport;
    private boolean checkedLegacy;
    private String sessionSlot;
    private YouTubeAuth.Session session;
    private volatile Object sessionGeneration;

    static TvYouTubeAuth.Transport transportForTest;
    // Read-only account fixtures never opt into reporting by default.
    interface HistoryFixtureTransport extends TvYouTubeAuth.Transport { }
    interface OwnerPhotoFixtureTransport extends TvYouTubeAuth.Transport { }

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
        try { this.directory = directory.getCanonicalFile(); }
        catch (IOException failure) { throw new IllegalArgumentException("Invalid TV account directory"); }
        this.accountStore = new TvAccountStore(this.directory, aliasPrefix);
        this.ownership = OWNERSHIP.computeIfAbsent(this.directory, ignored -> new StoreOwnership());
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

    /** Opaque, process-local generation of this store's committed active slot and route. */
    public static final class Selection {
        private final StoreOwnership store;
        private final String slot;
        private final String route;
        private final YouTubeAuth.Identity libraryIdentity;
        private final AtomicBoolean artworkAttempted = new AtomicBoolean();

        private Selection(StoreOwnership store, String slot, String route) {
            this.store = store;
            this.slot = slot;
            this.route = route;
            libraryIdentity = new YouTubeAuth.Identity("", null, route);
        }

        /** Recheck on the delivery thread before showing or using private data. */
        public boolean isCurrent() { return store.isCurrent(this, null); }
        @Override public String toString() { return "Selection[redacted]"; }
    }

    /** Short ownership checks and durable publications share this lock, never the network call. */
    private static final class StoreOwnership {
        private volatile Selection selection;
        private final Map<String, Object> sessions = new ConcurrentHashMap<>();

        synchronized Selection selection() { return selection; }

        synchronized void publish(Saved active) {
            if (active == null) selection = null;
            else if (selection == null || !selection.slot.equals(active.account().id())
                    || !Objects.equals(selection.route, active.pageId())) {
                selection = new Selection(this, active.account().id(), active.pageId());
            }
        }

        synchronized Object sessionFor(String slot) { return sessions.computeIfAbsent(slot, ignored -> new Object()); }

        synchronized boolean isCurrent(Selection expected, Object generation) {
            return selection == expected && (generation == null || sessions.get(expected.slot) == generation);
        }

        // Reporting is optional: network admission must not wait on the vault publication lock.
        boolean isReportingCurrent(Selection expected, Object generation) {
            return selection == expected && sessions.get(expected.slot) == generation && selection == expected;
        }

        synchronized void retireSession(String slot) { sessions.remove(slot); }

        synchronized void retireSlot(String slot) {
            retireSession(slot);
            if (selection != null && selection.slot.equals(slot)) selection = null;
        }

        synchronized void invalidate() {
            selection = null;
            sessions.clear();
        }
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
        try {
            var renewed = renew(rows, previous);
            var identities = identities(renewed);
            rememberOwnerPhoto(id, ownerIdentity(identities));
            return new Choice(id, renewed.refreshToken(), identities, previous, snapshot(rows));
        } catch (YouTubeAuth.Failure failure) { throw mapped(failure); }
    }

    /** Admit only the committed active profile and finish any rotation before starting the read. */
    AccountRead prepareRead(Selection expected, BooleanSupplier retired) throws Failure, InterruptedException {
        if (expected == null || retired.getAsBoolean()) return null;
        var rows = read();
        if (ownership.selection() != expected) return null;
        // A provider without a transport admission hook cannot safely do a private feed read.
        if (refreshTransport == null) throw new Failure(Failure.Reason.PROVIDER);
        var row = require(rows, expected.slot);
        var active = session;
        if (active == null || !row.account().id().equals(sessionSlot) || row.refreshing()
                || sessionGeneration != ownership.sessionFor(expected.slot)
                || !active.refreshToken().equals(row.refreshGrant())
                || active.expiresAtMs() - System.currentTimeMillis() <= 60_000) {
            active = renew(rows, row);
        }
        // Do not interrupt a dispatched rotation; after its durable write, drop a retired read.
        return retired.getAsBoolean() || !expected.isCurrent() ? null : new AccountRead(expected, sessionGeneration, active,
                row.account().accountLabel(),
                new YouTubeAuth.Identity(row.account().profileLabel(), null, row.pageId()));
    }

    /** On WORKER only. Capture an already durable, committed session without reading or refreshing the vault. */
    TvHistoryAccountTransport captureHistoryReporting(Selection expected) {
        var active = session;
        var generation = sessionGeneration;
        if (expected == null || generation == null || active == null || !expected.slot.equals(sessionSlot)
                || !(provider instanceof TvYouTubeAuth phone)) return null;
        var terminal = refreshTransport == null ? null : refreshTransport.delegate;
        if (!(terminal instanceof TvYouTubeAuth.HttpTransport) && !(terminal instanceof HistoryFixtureTransport)) return null;
        var cache = new TvHistoryAccountTransport.CachedSelection(expected,
                () -> sessionGeneration == generation && ownership.isReportingCurrent(expected, generation),
                new YouTubeAuth.Identity("", null, expected.route), active.accessToken(), active.expiresAtMs());
        return TvHistoryAccountTransport.admit(expected, cache, phone, System::currentTimeMillis);
    }

    HomeRead prepareHome(Selection expected, BooleanSupplier retired) throws Failure, InterruptedException {
        var admitted = prepareRead(expected, retired);
        if (admitted == null) return null;
        var terminal = refreshTransport.delegate;
        boolean artworkMissing = (terminal instanceof TvYouTubeAuth.HttpTransport || terminal instanceof OwnerPhotoFixtureTransport)
                && ownerPhoto(expected.slot, admitted.accountLabel) == null;
        return new HomeRead(admitted, artworkMissing);
    }

    final class HomeRead {
        private final AccountRead admitted;
        private final boolean artworkMissing;
        private HomeRead(AccountRead admitted, boolean artworkMissing) {
            this.admitted = admitted;
            this.artworkMissing = artworkMissing;
        }
        boolean isCurrent() { return admitted.isCurrent(); }
        YouTubeAuth.HomePage read(BooleanSupplier retired) throws Failure, InterruptedException {
            return read(null, retired);
        }
        YouTubeAuth.HomePage read(String cursor, BooleanSupplier retired) throws Failure, InterruptedException {
            return admitted.read(retired, (auth, session, identity) -> auth.homePage(session, identity, cursor));
        }

        YouTubeAuth.HomeShelf readShelf(String cursor, BooleanSupplier retired) throws Failure, InterruptedException {
            return admitted.read(retired, (auth, session, identity) -> auth.homeShelfPage(session, identity, cursor));
        }

        void loadOwnerPhoto(BooleanSupplier retired, Consumer<String> ready) {
            var expected = admitted.selection;
            if (!artworkMissing || retired.getAsBoolean() || !isCurrent()
                    || !expected.artworkAttempted.compareAndSet(false, true)) return;
            BooleanSupplier cancelled = () -> retired.getAsBoolean() || !isCurrent();
            ARTWORK.execute(() -> {
                if (cancelled.getAsBoolean() || admitted.active.expiresAtMs() - System.currentTimeMillis() <= 60_000) return;
                try {
                    // This read uses the exact admitted Home session. Optional errors do not retire it.
                    var found = refreshTransport.read(cancelled, () -> provider.identities(admitted.active));
                    if (found.isEmpty() || found.size() > MAX_PROFILES
                            || found.stream().filter(row -> row.pageId() == null).count() != 1) return;
                    var owner = ownerIdentity(found);
                    if (owner == null || !display(owner.name()).equals(admitted.accountLabel)
                            || validOwnerSource(owner.photoUrl()) == null) return;
                    WORKER.execute(() -> {
                        if (cancelled.getAsBoolean() || ownerPhoto(expected.slot, admitted.accountLabel) != null) return;
                        rememberOwnerPhoto(expected.slot, owner);
                        ready.accept(owner.photoUrl());
                    });
                } catch (YouTubeAuth.Failure ignored) {
                    // The initial stays visible if an optional lookup fails.
                } catch (InterruptedException interrupted) {
                    Thread.currentThread().interrupt();
                }
            });
        }
    }

    @FunctionalInterface private interface Read<T> {
        T fetch(YouTubeAuth auth, YouTubeAuth.Session session, YouTubeAuth.Identity identity)
                throws YouTubeAuth.Failure, InterruptedException;
    }

    /** An opaque continuation and its expected response scope, owned by one feed visit. */
    record FeedCursor(String token, String target) {
        @Override public String toString() { return "FeedCursor[redacted]"; }
    }

    final class AccountRead {
        private final Selection selection;
        private final Object generation;
        private final YouTubeAuth.Session active;
        private final String accountLabel;
        private final YouTubeAuth.Identity identity;

        private AccountRead(Selection selection, Object generation, YouTubeAuth.Session active, String accountLabel,
                            YouTubeAuth.Identity identity) {
            this.selection = selection;
            this.generation = generation;
            this.active = active;
            this.accountLabel = accountLabel;
            this.identity = identity;
        }

        boolean isCurrent() { return ownership.isCurrent(selection, generation); }

        <T> T playbackPlaylist(BooleanSupplier retired, TvPlaylistAccount.Operation<T> operation)
                throws Failure, InterruptedException {
            return read(retired, (auth, session, selected) -> TvPlaylistAccount.request(
                    refreshTransport.delegate instanceof TvYouTubeAuth.HttpTransport, session, selected,
                    () -> retired.getAsBoolean() || !isCurrent(), operation));
        }

        Boolean playbackLike(String video, Boolean wanted, BooleanSupplier retired, VideoAccountClient.MutationWrite write)
                throws Failure, InterruptedException {
            return read(retired, (auth, session, selected) -> TvLikeAccount.request(
                    refreshTransport.delegate instanceof TvYouTubeAuth.HttpTransport, session, selected,
                    video, wanted, () -> retired.getAsBoolean() || !isCurrent(), write));
        }

        VideoAccountClient.ChannelSubscription playbackSubscription(String video,
                VideoAccountClient.ChannelSubscription expected, boolean wanted, BooleanSupplier retired,
                VideoAccountClient.SubscriptionWrite write) throws Failure, InterruptedException {
            return read(retired, (auth, session, selected) -> TvSubscriptionAccount.request(
                    refreshTransport.delegate instanceof TvYouTubeAuth.HttpTransport, session, selected,
                    video, expected, wanted, () -> retired.getAsBoolean() || !isCurrent(), write));
        }

        List<YouTubeAuth.Video> history(BooleanSupplier retired)
                throws Failure, InterruptedException {
            var page = history(null, retired);
            return page == null ? null : page.videos();
        }

        YouTubeAuth.HistoryPage history(FeedCursor cursor, BooleanSupplier retired)
                throws Failure, InterruptedException {
            return read(retired, (auth, session, selected) -> cursor == null
                    ? auth.historyPage(session, selected, null)
                    : auth.historyPage(session, selected, cursor.token(), cursor.target()));
        }

        YouTubeAuth.SubscriptionsPage subscriptions(YouTubeAuth.SubscriptionChannel channel, FeedCursor cursor,
                                                    BooleanSupplier retired)
                throws Failure, InterruptedException {
            // A channel's tab reload is a first-page request, not an append or an aggregate browse.
            return read(retired, (auth, session, selected) -> cursor == null
                    ? auth.subscriptionsPage(session, selected, channel == null ? null : channel.reload(), null)
                    : auth.subscriptionsPage(session, selected, cursor.token(), cursor.target()));
        }

        YouTubeAuth.SavedPlaylistsPage savedPlaylists(FeedCursor cursor, BooleanSupplier retired)
                throws Failure, InterruptedException {
            return read(retired, (auth, session, selected) -> auth.savedPlaylistsPage(session, selection.libraryIdentity,
                    cursor == null ? null : cursor.token(), cursor == null ? null : cursor.target()));
        }

        YouTubeAuth.HistoryPage libraryVideos(String playlistId, FeedCursor cursor, BooleanSupplier retired)
                throws Failure, InterruptedException {
            return read(retired, (auth, session, selected) -> auth.libraryVideosPage(session, selection.libraryIdentity, playlistId,
                    cursor == null ? null : cursor.token(), cursor == null ? null : cursor.target()));
        }

        /** Runs on the cancellable feed worker, never the worker that writes the vault. */
        private <T> T read(BooleanSupplier retired, Read<T> operation) throws Failure, InterruptedException {
            BooleanSupplier cancelled = () -> retired.getAsBoolean() || !isCurrent();
            if (cancelled.getAsBoolean()) return null;
            try {
                T result = refreshTransport.read(cancelled, () -> operation.fetch(provider, active, identity));
                return cancelled.getAsBoolean() ? null : result;
            } catch (YouTubeAuth.Failure failure) {
                if (cancelled.getAsBoolean()) return null;
                if (failure.problem == YouTubeAuth.Problem.AUTH_REQUIRED) WORKER.execute(() -> {
                    if (session == active && !cancelled.getAsBoolean()) discardSessionUnless(null);
                });
                throw mapped(failure);
            } catch (InterruptedException interrupted) {
                if (cancelled.getAsBoolean()) return null;
                throw interrupted;
            }
        }
    }

    private YouTubeAuth.Session renew(ArrayList<Saved> rows, Saved previous) throws Failure, InterruptedException {
        String id = previous.account().id();
        int position = rows.indexOf(previous);
        var key = new SlotKey(directory, id);
        var renewed = PENDING_REFRESH.get(key);
        boolean savingPending = renewed != null;
        if (renewed == null) {
            // A new process cannot know whether an outstanding request retired the old grant.
            if (previous.refreshing()) throw new Failure(Failure.Reason.RECONNECT);
            renewed = refresh(previous.refreshGrant(), () -> {
                rows.set(position, previous.withRefresh(previous.refreshGrant(), true));
                write(rows, id);
            });
            PENDING_REFRESH.put(key, renewed);
        }
        // Retry this write, not the refresh request. Use the replacement only once durable.
        var committed = previous.withRefresh(renewed.refreshToken(), false);
        rows.set(position, committed);
        write(rows, id);
        PENDING_REFRESH.remove(key);
        if (savingPending && renewed.expiresAtMs() <= System.currentTimeMillis()) return renew(rows, committed);
        sessionSlot = id;
        session = renewed;
        sessionGeneration = ownership.sessionFor(id);
        return renewed;
    }

    private static YouTubeAuth.Identity ownerIdentity(List<YouTubeAuth.Identity> identities) {
        return identities.stream().filter(row -> row.pageId() == null).findFirst().orElse(null);
    }

    private void rememberOwnerPhoto(String id, YouTubeAuth.Identity owner) {
        String source = owner == null ? null : validOwnerSource(owner.photoUrl());
        if (source == null) { forgetOwnerPhoto(id); return; }
        var photo = new OwnerPhoto(display(owner.name()), source);
        OWNER_PHOTOS.put(new SlotKey(directory, id), photo);
        try {
            var data = new JSONObject().put("label", photo.label()).put("source", source);
            ownerPhotoStore(id).save(data.toString().getBytes(StandardCharsets.UTF_8));
        } catch (IOException | GeneralSecurityException | JSONException | RuntimeException ignored) {
            // Losing optional artwork must not affect the committed account.
        }
    }

    private OwnerPhoto ownerPhoto(String id, String label) {
        var key = new SlotKey(directory, id);
        var memory = OWNER_PHOTOS.get(key);
        if (memory != null) return label.equals(memory.label()) ? memory : null;
        try {
            byte[] data = ownerPhotoStore(id).load();
            if (data == null || data.length > 4096) return null;
            var json = new JSONObject(new String(data, StandardCharsets.UTF_8));
            String source = validOwnerSource(json.optString("source"));
            if (source == null || !label.equals(json.optString("label"))) return null;
            var photo = new OwnerPhoto(label, source);
            OWNER_PHOTOS.put(key, photo);
            return photo;
        } catch (IOException | GeneralSecurityException | JSONException | RuntimeException ignored) { return null; }
    }

    private void forgetOwnerPhoto(String id) {
        OWNER_PHOTOS.remove(new SlotKey(directory, id));
        try { ownerPhotoStore(id).erase(); }
        catch (IOException | RuntimeException ignored) { /* A removed slot cannot bind cached artwork. */ }
    }

    private TvAccountStore ownerPhotoStore(String id) {
        return new TvAccountStore(new File(directory, "artwork"), aliasPrefix + ".artwork", id + ".enc");
    }

    private static String validOwnerSource(String url) {
        String source = TvYouTubeAuth.subscriptionAvatarUrl(url);
        return source != null && URI.create(source).getRawQuery() == null ? source : null;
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

    @FunctionalInterface private interface ProviderRead<T> {
        T fetch() throws YouTubeAuth.Failure, InterruptedException;
    }

    /** Binds the credential marker and the feed admission to their respective calling threads. */
    private static final class RefreshTransport implements TvYouTubeAuth.Transport {
        private final TvYouTubeAuth.Transport delegate;
        private final ThreadLocal<Dispatch> active = new ThreadLocal<>();
        private final ThreadLocal<BooleanSupplier> readOwner = new ThreadLocal<>();

        private static final class Dispatch {
            final RefreshMarker marker;
            boolean sent;
            Dispatch(RefreshMarker marker) { this.marker = marker; }
        }

        RefreshTransport(TvYouTubeAuth.Transport delegate) { this.delegate = delegate; }

        <T> T read(BooleanSupplier cancelled, ProviderRead<T> operation)
                throws YouTubeAuth.Failure, InterruptedException {
            readOwner.set(cancelled);
            try { return operation.fetch(); }
            finally { readOwner.remove(); }
        }

        YouTubeAuth.Session refresh(YouTubeAuth provider, String grant, RefreshMarker marker)
                throws Failure, InterruptedException {
            var dispatch = new Dispatch(marker);
            active.set(dispatch);
            try { return provider.refresh(grant); }
            catch (MarkerWriteFailure storageFailure) { throw storageFailure.failure; }
            catch (YouTubeAuth.Failure failure) {
                // After admission a missing or failed reply cannot prove the old grant is still valid.
                throw dispatch.sent ? new Failure(Failure.Reason.RECONNECT) : mapped(failure);
            } finally { active.remove(); }
        }

        @Override public TvYouTubeAuth.Reply fetch(URI uri, Map<String, String> headers, String body, int limit)
                throws IOException, InterruptedException, YouTubeAuth.Failure {
            return fetch(uri, headers, body, limit, () -> false);
        }

        @Override public TvYouTubeAuth.Reply fetch(URI uri, Map<String, String> headers, String body, int limit,
                BooleanSupplier cancelled) throws IOException, InterruptedException, YouTubeAuth.Failure {
            // Cold bootstrap uses only credential-free GETs. In a refresh the sole POST carries the grant.
            var dispatch = active.get();
            if (dispatch != null && body != null) {
                if (dispatch.sent) throw new IOException();
                try { dispatch.marker.write(); }
                catch (Failure failure) { throw new MarkerWriteFailure(failure); }
                dispatch.sent = true;
            }
            var owner = readOwner.get();
            // HttpTransport carries this supplier to its network interceptor and cancels while awaiting.
            return delegate.fetch(uri, headers, body, limit,
                    owner == null ? cancelled : () -> cancelled.getAsBoolean() || owner.getAsBoolean());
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
        discardSessionUnless(slot);
        rememberOwnerPhoto(slot, owner);
        return snapshot(rows);
    }

    public Directory signOut(String id) throws Failure {
        if (id == null || !isSlot(id)) throw storage();
        if (id.equals(sessionSlot)) discardSessionUnless(null);
        var root = directory.toPath();
        Path marker = root.resolve("sign-out-" + id);
        var key = new SlotKey(directory, id);
        forgetOwnerPhoto(id);
        synchronized (ownership) {
            try {
                Files.createDirectories(root);
                if (!Files.isRegularFile(marker, java.nio.file.LinkOption.NOFOLLOW_LINKS)) Files.createFile(marker);
                TvAccountStore.syncDirectory(root);
            } catch (IOException | RuntimeException failure) {
                UNRECORDED_SIGN_OUTS.add(key);
                PENDING_REFRESH.remove(key);
                ownership.invalidate();
                throw new Failure(Failure.Reason.SIGN_OUT_UNRECORDED);
            }
            ownership.retireSlot(id);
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
        discardSessionUnless(id);
        return snapshot(rows);
    }

    private void discardSessionUnless(String slot) {
        if (Objects.equals(slot, sessionSlot)) return;
        sessionSlot = null;
        session = null;
        sessionGeneration = null;
    }

    private Saved require(List<Saved> rows, String id) throws Failure {
        if (isUnrecorded(id)) throw new Failure(Failure.Reason.SIGN_OUT_UNRECORDED);
        for (var row : rows) if (row.account().id().equals(id)) return row;
        throw storage();
    }

    private boolean isUnrecorded(String id) { return UNRECORDED_SIGN_OUTS.contains(new SlotKey(directory, id)); }

    private Directory snapshot(List<Saved> rows) {
        var accounts = new ArrayList<Account>();
        for (var row : rows) {
            if (isUnrecorded(row.account().id())) continue;
            accounts.add(row.account());
        }
        String source = null;
        if (!accounts.isEmpty()) {
            var active = accounts.get(0);
            var photo = ownerPhoto(active.id(), active.accountLabel());
            if (photo != null) source = photo.source();
        }
        return new Directory(accounts, firstUnrecordedSignOut(), source, ownership.selection());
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
            if (bytes != null) {
                var json = new JSONArray(new String(bytes, StandardCharsets.UTF_8));
                decodeRows(json, rows);
            }
            finishSignOuts(rows);
            publishSelection(rows);
            return rows;
        } catch (IOException | GeneralSecurityException | JSONException | RuntimeException | Failure failure) {
            ownership.invalidate();
            throw storage();
        } finally { if (bytes != null) Arrays.fill(bytes, (byte) 0); }
    }

    private static void decodeRows(JSONArray json, ArrayList<Saved> rows) throws JSONException, Failure {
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
    }

    private void finishSignOuts(ArrayList<Saved> rows) throws IOException {
        var root = directory.toPath();
        var markers = new ArrayList<Path>();
        try (var entries = Files.newDirectoryStream(root, "sign-out-*")) {
            for (var path : entries) {
                String id = path.getFileName().toString().substring("sign-out-".length());
                if (!isSlot(id) || !Files.isRegularFile(path, java.nio.file.LinkOption.NOFOLLOW_LINKS)) continue;
                rows.removeIf(row -> row.account().id().equals(id));
                var key = new SlotKey(directory, id);
                PENDING_REFRESH.remove(key);
                forgetOwnerPhoto(id);
                ownership.retireSlot(id);
                markers.add(path);
            }
        } catch (NoSuchFileException absent) { return; }
        if (!markers.isEmpty()) {
            // Marked grants cannot be selected while the durable replacement is blocked.
            try { write(rows); }
            catch (Failure postponed) { return; }
            for (Path marker : markers) Files.deleteIfExists(marker);
            TvAccountStore.syncDirectory(root);
        }
    }

    private void publishSelection(List<Saved> rows) {
        ownership.publish(rows.isEmpty() || firstUnrecordedSignOut() != null ? null : rows.get(0));
    }

    private void write(List<Saved> rows) throws Failure {
        write(rows, null);
    }

    private void write(List<Saved> rows, String rotatingSlot) throws Failure {
        byte[] bytes = null;
        try {
            var json = new JSONArray();
            for (var row : rows) json.put(new JSONObject().put("slot", row.account().id())
                    .put("account", row.account().accountLabel()).put("profile", row.account().profileLabel())
                    .put("grant", grantField(row.refreshGrant())).put("route", row.pageId() == null
                            ? JSONObject.NULL : grantField(row.pageId())).put("refreshing", row.refreshing()));
            bytes = json.toString().getBytes(StandardCharsets.UTF_8);
            synchronized (ownership) {
                try { accountStore.save(bytes); }
                catch (IOException | GeneralSecurityException | RuntimeException uncertain) {
                    // A failed fsync can follow a rename, so never keep admitting against an uncertain write.
                    if (rotatingSlot == null) ownership.invalidate();
                    else ownership.retireSession(rotatingSlot);
                    throw uncertain;
                }
                if (rotatingSlot != null) ownership.retireSession(rotatingSlot);
                publishSelection(rows);
            }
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
