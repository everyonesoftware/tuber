package com.everyonesoftware.yourtube;

import java.net.URI;
import java.util.List;
import java.util.function.BooleanSupplier;

/** Blocking provider operations for a worker thread. The caller owns session storage and UI. */
interface YouTubeAuth {
    record Authorization(String userCode, URI verificationUri, String deviceCode,
                         long expiresAtMs, int intervalSeconds) {
        @Override public String toString() { return "Authorization[redacted]"; }
    }

    record Session(String accessToken, String refreshToken, long expiresAtMs) {
        @Override public String toString() { return "Session[redacted]"; }
    }

    record Identity(String name, String byline, String pageId, String photoUrl) {
        Identity(String name, String byline, String pageId) { this(name, byline, pageId, null); }
        @Override public String toString() { return "Identity[redacted]"; }
    }

    record Video(String videoId, String title, String channel, Integer percentWatched,
                 String publishedAge, java.time.LocalDate publishedDate) {
        Video(String videoId, String title, String channel, Integer percentWatched) {
            this(videoId, title, channel, percentWatched, null, null);
        }
    }

    record HomeShelf(String title, List<Video> videos) {
        @Override public String toString() { return "HomeShelf[redacted]"; }
    }

    record HomePage(List<HomeShelf> shelves, String next) {
        @Override public String toString() { return "HomePage[redacted]"; }
    }

    record HistoryPage(List<Video> videos, String next, String target) {
        HistoryPage(List<Video> videos, String next) { this(videos, next, null); }
        @Override public String toString() { return "HistoryPage[redacted]"; }
    }

    record SubscriptionChannel(String name, String reload, String avatarUrl) {
        SubscriptionChannel(String name, String reload) { this(name, reload, null); }
        @Override public String toString() { return "SubscriptionChannel[redacted]"; }
    }

    record SubscriptionsPage(List<SubscriptionChannel> channels, List<Video> videos, String next, String target) {
        @Override public String toString() { return "SubscriptionsPage[redacted]"; }
    }

    enum Problem { EXPIRED, DECLINED, AUTH_REQUIRED, REFRESH_GRANT_REJECTED, HISTORY_DENIED, NETWORK, POLL_TRANSIENT, INVALID_RESPONSE }

    enum ApprovalDiagnostic {
        DNS("YT-APPROVAL-DNS"), TLS("YT-APPROVAL-TLS"), CONNECT("YT-APPROVAL-CONNECT"),
        SOCKET("YT-APPROVAL-SOCKET"), REQUEST("YT-APPROVAL-REQUEST"), READ("YT-APPROVAL-READ"),
        TIMEOUT("YT-APPROVAL-TIMEOUT"),
        THROTTLED("YT-APPROVAL-429"), SERVER("YT-APPROVAL-5XX");

        final String label;
        ApprovalDiagnostic(String label) { this.label = label; }
    }

    final class Failure extends Exception {
        final Problem problem;
        final ApprovalDiagnostic approvalDiagnostic;

        Failure(Problem problem) { this(problem, null); }

        Failure(Problem problem, ApprovalDiagnostic approvalDiagnostic) {
            super((switch (problem) {
                case EXPIRED -> "The activation code expired. Start sign-in again.";
                case DECLINED -> "YouTube sign-in was declined.";
                case AUTH_REQUIRED, REFRESH_GRANT_REJECTED -> "Sign in to YouTube again.";
                case HISTORY_DENIED -> "YouTube did not allow access to this identity’s History.";
                case NETWORK, POLL_TRANSIENT -> "YouTube could not be reached. Try again later.";
                case INVALID_RESPONSE -> "YouTube returned an unsupported response.";
            }) + (approvalDiagnostic == null ? "" : " (" + approvalDiagnostic.label + ")"));
            this.problem = problem;
            this.approvalDiagnostic = approvalDiagnostic;
        }
    }

    Authorization begin(String deviceId) throws Failure, InterruptedException;
    Session complete(Authorization authorization) throws Failure, InterruptedException;
    Session refresh(String token) throws Failure, InterruptedException;
    List<Identity> identities(Session session) throws Failure, InterruptedException;
    HomePage homePage(Session session, Identity identity, String cursor) throws Failure, InterruptedException;
    default SubscriptionsPage subscriptionsPage(Session session, Identity identity, String cursor, String target)
            throws Failure, InterruptedException {
        throw new Failure(Problem.INVALID_RESPONSE);
    }
    HistoryPage historyPage(Session session, Identity identity, String cursor, String target) throws Failure, InterruptedException;
    default HistoryPage historyPage(Session session, Identity identity, String cursor) throws Failure, InterruptedException {
        return historyPage(session, identity, cursor, null);
    }

    /** Opaque acknowledgement owned by the account client that returned it. */
    interface WatchRecord { }

    default WatchRecord recordWatchStart(Session session, Identity identity, String videoId, long durationMs, long positionMs,
                                        BooleanSupplier cancelled) throws Failure, InterruptedException {
        throw new Failure(Problem.INVALID_RESPONSE);
    }

    default void recordWatchProgress(Session session, Identity identity, WatchRecord record, long startMs, long endMs,
                                     BooleanSupplier cancelled) throws Failure, InterruptedException {
        throw new Failure(Problem.INVALID_RESPONSE);
    }

    static boolean allowedActivation(URI uri) {
        if (uri == null || !"https".equalsIgnoreCase(uri.getScheme()) || uri.getHost() == null
                || (uri.getPort() != -1 && uri.getPort() != 443) || uri.getRawUserInfo() != null
                || uri.getRawQuery() != null || uri.getRawFragment() != null) return false;
        String host = uri.getHost();
        return "/activate".equals(uri.getRawPath())
                    && ("youtube.com".equalsIgnoreCase(host) || "www.youtube.com".equalsIgnoreCase(host))
                || "/device".equals(uri.getRawPath())
                    && ("google.com".equalsIgnoreCase(host) || "www.google.com".equalsIgnoreCase(host)
                        || "accounts.google.com".equalsIgnoreCase(host));
    }
}
