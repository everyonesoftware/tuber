package com.everyonesoftware.yourtube;

import java.net.URI;
import java.util.List;
import java.util.function.BooleanSupplier;
import org.json.JSONArray;
import org.json.JSONObject;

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
                 String publishedAge, java.time.LocalDate publishedDate, String duration) {
        private static final int MAX_DURATION_TEXT = 64;
        private static final java.util.regex.Pattern DURATION = java.util.regex.Pattern.compile(
                "(?:[0-9]{1,2}|[0-9]{1,3}:[0-5][0-9]):[0-5][0-9]");

        public Video {
            duration = durationLabel(duration);
        }

        Video(String videoId, String title, String channel, Integer percentWatched) {
            this(videoId, title, channel, percentWatched, null, null);
        }

        Video(String videoId, String title, String channel, Integer percentWatched,
                String publishedAge, java.time.LocalDate publishedDate) {
            this(videoId, title, channel, percentWatched, publishedAge, publishedDate, "");
        }

        static String readDuration(Object value) {
            if (value instanceof String direct) return durationLabel(direct);
            if (!(value instanceof JSONObject object)) return "";
            if (object.opt("content") instanceof String content) return durationLabel(content);
            if (object.opt("simpleText") instanceof String simple) return durationLabel(simple);
            if (!(object.opt("runs") instanceof JSONArray runs) || runs.length() > MAX_DURATION_TEXT) return "";
            var joined = new StringBuilder();
            for (int i = 0; i < runs.length(); i++) {
                if (!(runs.opt(i) instanceof JSONObject run) || !(run.opt("text") instanceof String part)
                        || part.length() > MAX_DURATION_TEXT - joined.length()) return "";
                joined.append(part);
            }
            return durationLabel(joined.toString());
        }

        private static String durationLabel(String value) {
            if (value == null || value.length() > MAX_DURATION_TEXT) return "";
            int start = 0, end = value.length();
            while (start < end && value.charAt(start) == ' ') start++;
            while (end > start && value.charAt(end - 1) == ' ') end--;
            String label = value.substring(start, end);
            return label.length() <= 9 && DURATION.matcher(label).matches() ? label : "";
        }
    }

    record HomeShelf(String title, List<Video> videos, String next) {
        HomeShelf(String title, List<Video> videos) { this(title, videos, null); }
        @Override public String toString() { return "HomeShelf[redacted]"; }
    }

    record HomePage(List<HomeShelf> shelves, String next) {
        @Override public String toString() { return "HomePage[redacted]"; }
    }

    record HistoryPage(List<Video> videos, String next, String target) {
        HistoryPage(List<Video> videos, String next) { this(videos, next, null); }
        @Override public String toString() { return "HistoryPage[redacted]"; }
    }

    record SavedPlaylist(String id, String title, String coverVideoId) {
        SavedPlaylist(String id, String title) { this(id, title, null); }
        @Override public String toString() { return "SavedPlaylist[redacted]"; }
    }

    record SavedPlaylistsPage(List<SavedPlaylist> playlists, String continuation, String target) {
        @Override public String toString() { return "SavedPlaylistsPage[redacted]"; }
    }

    record SubscriptionChannel(String name, String reload, String avatarUrl) {
        SubscriptionChannel(String name, String reload) { this(name, reload, null); }
        @Override public String toString() { return "SubscriptionChannel[redacted]"; }
    }

    record SubscriptionsPage(List<SubscriptionChannel> channels, List<Video> videos, String next, String target) {
        @Override public String toString() { return "SubscriptionsPage[redacted]"; }
    }

    enum Problem { EXPIRED, DECLINED, AUTH_REQUIRED, REFRESH_GRANT_REJECTED, HISTORY_DENIED, NETWORK, POLL_TRANSIENT, BROWSE_BACKOFF, INVALID_RESPONSE }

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
                case BROWSE_BACKOFF -> "YouTube asked to slow down. Try again later.";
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
    default HomeShelf homeShelfPage(Session session, Identity identity, String cursor) throws Failure, InterruptedException {
        throw new Failure(Problem.INVALID_RESPONSE);
    }
    default SubscriptionsPage subscriptionsPage(Session session, Identity identity, String cursor, String target)
            throws Failure, InterruptedException {
        throw new Failure(Problem.INVALID_RESPONSE);
    }
    HistoryPage historyPage(Session session, Identity identity, String cursor, String target) throws Failure, InterruptedException;
    default HistoryPage historyPage(Session session, Identity identity, String cursor) throws Failure, InterruptedException {
        return historyPage(session, identity, cursor, null);
    }

    /** Library cursors are opaque; pass back the matching target and the same committed Identity instance. */
    default SavedPlaylistsPage savedPlaylistsPage(Session session, Identity identity, String cursor, String target)
            throws Failure, InterruptedException {
        throw new Failure(Problem.INVALID_RESPONSE);
    }

    default HistoryPage libraryVideosPage(Session session, Identity identity, String playlistId, String cursor, String target)
            throws Failure, InterruptedException {
        throw new Failure(Problem.INVALID_RESPONSE);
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
