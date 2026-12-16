package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import java.io.IOException;
import java.net.URI;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collections;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import okhttp3.MediaType;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;
import okio.Buffer;
import okio.BufferedSource;
import okio.Okio;
import okio.Source;
import okio.Timeout;
import org.json.JSONObject;
import org.junit.Test;

public final class TvYouTubeAuthTest {
    private static final String LIBRARY_LIST = "PL0123456789abcdefghijklmnopqrstuv";
    private static final YouTubeAuth.Session LIBRARY_SESSION = new YouTubeAuth.Session("fixture-access", "fixture-refresh", 99_000);
    private static final YouTubeAuth.Identity LIBRARY_BRAND = new YouTubeAuth.Identity("Brand", "", "fixture-brand");

    @Test public void savedPlaylistsReadsOnlyTheFirstShelfAndUsesTheTvBrowseEnvelope() throws Exception {
        Fixture f = new Fixture();
        f.add(200, librarySurface(String.format("""
                {"sectionListRenderer":{"contents":[
                  {"promoRenderer":{"gridPlaylistRenderer":{"playlistId":"WL","title":"Promo"}}},
                  {"shelfRenderer":{"content":{"horizontalListRenderer":{"items":[
                    {"tileRenderer":{"contentType":"TILE_CONTENT_TYPE_PLAYLIST","onSelectCommand":{"browseEndpoint":{"browseId":"VLWL"}},"metadata":{"tileMetadataRenderer":{"title":"Watch later"}}}},
                    {"gridPlaylistRenderer":{"playlistId":"%s","title":"Shared title"}},
                    {"gridPlaylistRenderer":{"playlistId":"LL","title":"Liked"}},
                    {"richItemRenderer":{"content":{"lockupViewModel":{"contentType":"LOCKUP_CONTENT_TYPE_PLAYLIST","contentId":"PLabcdefghijklmnop","metadata":{"lockupMetadataViewModel":{"title":{"content":"Shared title"}}}}}}},
                    {"playlistRenderer":{"playlistId":"WL","title":"Duplicate"}}
                  ]}}}},
                  {"shelfRenderer":{"content":{"gridRenderer":{"items":[],"continuations":[{"nextContinuationData":{"continuation":"decoy"}}]}}}}
                ]}}
                """, LIBRARY_LIST)));
        var page = f.client.savedPlaylistsPage(LIBRARY_SESSION, LIBRARY_BRAND, null, null);
        assertEquals(List.of(new YouTubeAuth.SavedPlaylist("WL", "Watch later"),
                new YouTubeAuth.SavedPlaylist(LIBRARY_LIST, "Shared title"),
                new YouTubeAuth.SavedPlaylist("PLabcdefghijklmnop", "Shared title")), page.playlists());
        assertNull(page.continuation());
        assertFalse(page.playlists().get(1).toString().contains(LIBRARY_LIST));
        assertLibraryRequest(f, 2, "browseId", "FEplaylist_aggregation", "fixture-brand");
    }

    @Test public void libraryReadsLikesAndExactPlaylistVideosFromTheRightColumn() throws Exception {
        Fixture f = new Fixture();
        var owner = new YouTubeAuth.Identity("Owner", "", null);
        f.add(200, libraryPlaylist("LL", """
                {"tileRenderer":{"contentType":"TILE_CONTENT_TYPE_VIDEO","onSelectCommand":{"watchEndpoint":{"videoId":"abcdefghijk","playlistId":"LL"}},"metadata":{"tileMetadataRenderer":{"title":"Liked"}}}},
                {"playlistVideoRenderer":{"videoId":"lmnopqrstuv","title":"Another like","shortBylineText":"Channel","lengthText":"3:45"}}
                """, ""));
        f.add(200, libraryPlaylist("WL", "", ""));
        f.add(200, libraryPlaylist(LIBRARY_LIST, "", ""));
        var likes = f.client.libraryVideosPage(LIBRARY_SESSION, owner, "LL", null, null);
        assertEquals(List.of(new YouTubeAuth.Video("abcdefghijk", "Liked", "", null),
                new YouTubeAuth.Video("lmnopqrstuv", "Another like", "Channel", null, null, null, "3:45")), likes.videos());
        assertTrue(f.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, "WL", null, null).videos().isEmpty());
        assertTrue(f.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, LIBRARY_LIST, null, null).videos().isEmpty());
        assertLibraryRequest(f, 2, "browseId", "VLLL", null);
        assertLibraryRequest(f, 3, "browseId", "VLWL", "fixture-brand");
        assertLibraryRequest(f, 4, "browseId", "VL" + LIBRARY_LIST, "fixture-brand");
    }

    @Test public void libraryCursorIsStableAndBoundToClientIdentityRouteAndTarget() throws Exception {
        Fixture f = new Fixture();
        f.add(200, libraryPlaylist(LIBRARY_LIST, "", ",\"continuations\":[{\"nextContinuationData\":{\"continuation\":\"fixture-next\"}}]"));
        f.add(200, String.format("""
                {"onResponseReceivedEndpoints":[
                   {"reloadContinuationItemsCommand":{"slot":"RELOAD_CONTINUATION_SLOT_HEADER","targetId":"header","continuationItems":[{"videoRenderer":{"videoId":"abcdefghijk","title":"Decoy"}}]}},
                   {"reloadContinuationItemsCommand":{"slot":"RELOAD_CONTINUATION_SLOT_BODY","targetId":"VL%s","continuationItems":[
                      {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"fixture-next"}}}}]}}
                ]}
                """, LIBRARY_LIST));
        f.add(200, """
                {"contents":{"gridRenderer":{"items":[{"videoRenderer":{"videoId":"abcdefghijk","title":"Browse decoy"}}]}},
                 "continuationContents":{"playlistVideoListContinuation":{"contents":[{"playlistVideoRenderer":{"videoId":"lmnopqrstuv","title":"Next"}}]}}}
                """);
        var page = f.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, LIBRARY_LIST, null, null);
        assertNotNull(page.next());
        assertNotEquals("fixture-next", page.next());
        assertLibraryInvalid(() -> f.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, "LL", page.next(), page.target()));
        assertLibraryInvalid(() -> f.client.savedPlaylistsPage(LIBRARY_SESSION, LIBRARY_BRAND, page.next(), page.target()));
        assertLibraryInvalid(() -> f.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, LIBRARY_LIST, "fixture-next", page.target()));
        assertLibraryInvalid(() -> f.client.libraryVideosPage(LIBRARY_SESSION,
                new YouTubeAuth.Identity("Brand", "", "fixture-brand"), LIBRARY_LIST, page.next(), page.target()));
        Fixture foreign = new Fixture();
        assertLibraryInvalid(() -> foreign.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, LIBRARY_LIST, page.next(), page.target()));
        assertTrue(foreign.requests.isEmpty());
        assertEquals(3, f.requests.size());
        var renewed = new YouTubeAuth.Session("renewed-access", "renewed-refresh", 99_000);
        var middle = f.client.libraryVideosPage(renewed, LIBRARY_BRAND, LIBRARY_LIST, page.next(), page.target());
        assertTrue(middle.videos().isEmpty());
        assertEquals(page.next(), middle.next());
        assertEquals("VL" + LIBRARY_LIST, middle.target());
        assertLibraryInvalid(() -> f.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, LIBRARY_LIST, middle.next(), "header"));
        var last = f.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, LIBRARY_LIST, middle.next(), middle.target());
        assertEquals(List.of("lmnopqrstuv"), last.videos().stream().map(YouTubeAuth.Video::videoId).collect(java.util.stream.Collectors.toList()));
        assertNull(last.next());
        assertLibraryRequest(f, 3, "continuation", "fixture-next", "fixture-brand", "renewed-access");
        assertLibraryRequest(f, 4, "continuation", "fixture-next", "fixture-brand");
    }

    @Test public void libraryRejectsUnknownWrongAndHeaderBodiesButAcceptsRecognizedEmpties() throws Exception {
        Fixture f = new Fixture();
        for (String id : new String[] {null, "FEhistory", "VLLL", "PLabcdefghijklmnop\n", "https://example.test/list"}) {
            assertLibraryInvalid(() -> f.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, id, null, null));
        }
        assertTrue(f.requests.isEmpty());
        f.add(200, libraryPlaylist("WL", "", ""));
        f.add(200, librarySurface("{\"twoColumnRenderer\":{\"rightColumn\":{\"unknownRenderer\":{}}}}"));
        f.add(200, librarySurface("{\"twoColumnRenderer\":{\"rightColumn\":{}}}"));
        f.add(200, librarySurface("{\"gridRenderer\":{\"items\":[{\"unknownRenderer\":{}}," + libraryCursorRow + "]}}"));
        f.add(200, librarySurface("{\"gridRenderer\":{\"items\":[" + libraryCursorRow + "]}}"));
        f.add(200, """
                {"onResponseReceivedActions":[{"reloadContinuationItemsCommand":{"slot":"RELOAD_CONTINUATION_SLOT_HEADER","targetId":"VLLL","continuationItems":[]}}]}
                """);
        f.add(200, """
                {"onResponseReceivedCommands":[{"appendContinuationItemsAction":{"targetId":"VLWL","continuationItems":[]}}]}
                """);
        f.add(200, """
                {"onResponseReceivedCommands":[{"appendContinuationItemsAction":{"targetId":"VLLL","continuationItems":[]}}]}
                """);
        assertLibraryInvalid(() -> f.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, "LL", null, null));
        assertLibraryInvalid(() -> f.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, "LL", null, null));
        var blank = f.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, "LL", null, null);
        assertTrue(blank.videos().isEmpty());
        assertNull(blank.next());
        assertLibraryInvalid(() -> f.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, "LL", null, null));
        var first = f.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, "LL", null, null);
        assertNotNull(first.next());
        for (int i = 0; i < 2; i++) assertLibraryInvalid(() -> f.client.libraryVideosPage(
                LIBRARY_SESSION, LIBRARY_BRAND, "LL", first.next(), first.target()));
        assertTrue(f.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, "LL", first.next(), first.target()).videos().isEmpty());
    }

    @Test public void libraryRejectsConflictingPlaylistScopesAndHeaderTaggedLegacyBodies() throws Exception {
        Fixture f = new Fixture();
        f.add(200, librarySurface("{\"playlistId\":\"WL\",\"twoColumnRenderer\":{\"rightColumn\":{}}}"));
        f.add(200, libraryPlaylist("LL", "{\"playlistVideoRenderer\":{\"playlistId\":\"WL\",\"videoId\":\"abcdefghijk\",\"title\":\"Foreign\"}}", ""));
        f.add(200, librarySurface("{\"gridRenderer\":{\"items\":[" + libraryCursorRow + "]}}"));
        f.add(200, "{\"continuationContents\":{\"gridContinuation\":{\"slot\":\"RELOAD_CONTINUATION_SLOT_HEADER\",\"items\":[]}}}");
        for (int i = 0; i < 2; i++) assertLibraryInvalid(() -> f.client.libraryVideosPage(
                LIBRARY_SESSION, LIBRARY_BRAND, "LL", null, null));
        var first = f.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, "LL", null, null);
        assertLibraryInvalid(() -> f.client.libraryVideosPage(LIBRARY_SESSION, LIBRARY_BRAND, "LL", first.next(), first.target()));
    }

    @Test public void savedPlaylistsRejectsConflictingFieldsMalformedCursorsAndOversizedRows() throws Exception {
        Fixture f = new Fixture();
        String item = "{\"gridPlaylistRenderer\":{\"playlistId\":\"WL\",\"title\":\"List\"}}";
        for (String items : List.of("{\"gridPlaylistRenderer\":{\"playlistId\":\"WL\",\"playlist\\u0049d\":\"WL\",\"title\":\"List\"}}",
                "{\"gridPlaylistRenderer\":{\"playlistId\":\"WL\",\"navigationEndpoint\":{\"browseEndpoint\":{\"browseId\":\"VL" + LIBRARY_LIST + "\"}},\"title\":\"List\"}}",
                libraryCursorRow.replace("fixture-next", "bad token"), String.join(",", Collections.nCopies(513, item)))) {
            f.add(200, librarySurface("{\"gridRenderer\":{\"items\":[" + items + "]}}"));
            assertLibraryInvalid(() -> f.client.savedPlaylistsPage(LIBRARY_SESSION, LIBRARY_BRAND, null, null));
        }
        f.add(200, librarySurface("{\"gridRenderer\":{\"items\":[]}}"));
        assertTrue(f.client.savedPlaylistsPage(LIBRARY_SESSION, LIBRARY_BRAND, null, null).playlists().isEmpty());
        f.add(200, "{\"error\":{\"status\":\"PERMISSION_DENIED\",\"message\":\"private-marker\"}}");
        var error = assertThrows(YouTubeAuth.Failure.class,
                () -> f.client.savedPlaylistsPage(LIBRARY_SESSION, LIBRARY_BRAND, null, null));
        assertEquals(YouTubeAuth.Problem.AUTH_REQUIRED, error.problem);
        assertFalse(error.getMessage().contains("private-marker"));
        assertNull(error.getCause());
    }

    private static final String libraryCursorRow = """
            {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"fixture-next","request":"CONTINUATION_REQUEST_TYPE_BROWSE"}}}}
            """;

    private static String librarySurface(String body) {
        return "{\"contents\":{\"tvBrowseRenderer\":{\"content\":{\"tvSurfaceContentRenderer\":{\"content\":" + body + "}}}}}";
    }

    private static String libraryPlaylist(String id, String rows, String continuation) {
        return librarySurface(String.format("""
                {"twoColumnRenderer":{"leftColumn":{"playlistVideoListRenderer":{"contents":[{"videoRenderer":{"videoId":"01234567890","title":"Decoy"}}]}},
                "rightColumn":{"playlistVideoListRenderer":{"playlistId":"%s","contents":[%s]%s}}}}
                """, id, rows, continuation));
    }

    private static void assertLibraryRequest(Fixture f, int index, String field, String value, String pageId) throws Exception {
        assertLibraryRequest(f, index, field, value, pageId, "fixture-access");
    }

    private static void assertLibraryRequest(Fixture f, int index, String field, String value, String pageId, String access)
            throws Exception {
        var request = f.requests.get(index);
        assertEquals(URI.create("https://www.youtube.com/youtubei/v1/browse"), request.uri);
        assertEquals("Bearer " + access, request.headers.get("Authorization"));
        assertEquals("https://www.youtube.com/tv", request.headers.get("Referer"));
        assertEquals(pageId, request.headers.get("X-Goog-PageId"));
        var payload = request.json();
        assertEquals(value, payload.getString(field));
        assertFalse(payload.has("browseId".equals(field) ? "continuation" : "browseId"));
        assertFalse(payload.has("videoIds"));
        assertFalse(payload.has("params"));
        assertTrue(payload.getBoolean("contentCheckOk"));
        assertTrue(payload.getBoolean("racyCheckOk"));
        assertEquals(pageId, payload.getJSONObject("context").getJSONObject("user").optString("onBehalfOfUser", null));
    }

    private static void assertLibraryInvalid(org.junit.function.ThrowingRunnable request) {
        var error = assertThrows(YouTubeAuth.Failure.class, request);
        assertEquals(YouTubeAuth.Problem.INVALID_RESPONSE, error.problem);
        assertNull(error.getCause());
    }

    @Test public void subscriptionsUsesSelectedIdentityAndExactOpaqueRoutes() throws Exception {
        Fixture f = new Fixture();
        f.add(200, subscriptions("""
                {"tabRenderer":{"title":"All","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions"}},
                  "content":{"tvSurfaceContentRenderer":{"content":{"gridRenderer":{"items":[
                    {"videoRenderer":{"videoId":"abcdefghijk","title":"Aggregate"}}
                  ]}}}}}},
                {"tabRenderer":{"title":"Duplicate","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions","params":"route-one"}},
                  "thumbnail":{"thumbnails":[{"url":"//yt3.googleusercontent.com/avatar-fixture"}]},
                  "content":{"tvSurfaceContentRenderer":{"continuation":{"reloadContinuationData":{"continuation":"reload-one"}}}}}},
                {"expandableTabRenderer":{"title":"Alternate label","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions","params":"route-one"}},
                  "content":{"tvSurfaceContentRenderer":{"continuation":{"reloadContinuationData":{"continuation":"different-reload"}}}}}},
                {"expandableTabRenderer":{"title":"Duplicate","endpoint":{"browseEndpoint":{"browseId":"FEsubscriptions"}},
                  "thumbnail":{"thumbnails":[{"url":"https://yt3.googleusercontent.com.evil.example/avatar-fixture"}]},
                  "content":{"tvSurfaceContentRenderer":{"continuation":{"reloadContinuationData":{"continuation":"reload-two"}}}}}},
                {"tabRenderer":{"title":"Repeated route",
                  "content":{"tvSurfaceContentRenderer":{"continuation":{"reloadContinuationData":{"continuation":"reload-two"}}}}}},
                {"tabRenderer":{"title":"Identified channel","endpoint":{"browseEndpoint":{"browseId":"UCabcdefghijklmnopqrstuv"}},
                  "content":{"tvSurfaceContentRenderer":{"continuation":{"reloadContinuationData":{"continuation":"reload-three"}}}}}},
                {"tabRenderer":{"title":"Renamed channel","endpoint":{"browseEndpoint":{"browseId":"UCabcdefghijklmnopqrstuv"}},
                  "content":{"tvSurfaceContentRenderer":{"continuation":{"reloadContinuationData":{"continuation":"reload-four"}}}}}}
                """));
        f.add(200, """
                {"contents":{"gridRenderer":{"items":[{"videoRenderer":{"title":"Decoy","videoId":"01234567890"}}]}},
                 "onResponseReceivedActions":[
                   {"reloadContinuationItemsCommand":{"targetId":"header","slot":"RELOAD_CONTINUATION_SLOT_HEADER","continuationItems":[]}},
                   {"reloadContinuationItemsCommand":{"targetId":"body","slot":"RELOAD_CONTINUATION_SLOT_BODY","continuationItems":[
                     {"videoRenderer":{"videoId":"lmnopqrstuv","title":"Channel"}},
                     {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"next-one"}}}}
                   ]}}]}
                """);
        f.add(200, """
                {"onResponseReceivedEndpoints":[
                  {"appendContinuationItemsAction":{"targetId":"foreign","continuationItems":[{"videoRenderer":{"title":"Decoy","videoId":"01234567890"}}]}},
                  {"appendContinuationItemsAction":{"targetId":"body","continuationItems":[]}}]}
                """);
        var session = new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000);
        var brand = new YouTubeAuth.Identity("Brand", "", "page-fixture");
        var all = f.client.subscriptionsPage(session, brand, null, null);
        assertEquals(List.of(new YouTubeAuth.SubscriptionChannel("Duplicate", "reload-one", "https://yt3.googleusercontent.com/avatar-fixture"),
                new YouTubeAuth.SubscriptionChannel("Duplicate", "reload-two"),
                new YouTubeAuth.SubscriptionChannel("Identified channel", "reload-three")), all.channels());
        assertEquals(List.of(new YouTubeAuth.Video("abcdefghijk", "Aggregate", "", null)), all.videos());
        var channel = f.client.subscriptionsPage(session, brand, all.channels().get(1).reload(), null);
        assertTrue(channel.channels().isEmpty());
        assertEquals(List.of(new YouTubeAuth.Video("lmnopqrstuv", "Channel", "", null)), channel.videos());
        assertEquals("next-one", channel.next());
        assertEquals("body", channel.target());
        assertFalse(channel.toString().contains("next-one"));
        assertFalse(all.channels().get(1).toString().contains("reload-two"));
        var last = f.client.subscriptionsPage(session, brand, channel.next(), channel.target());
        assertTrue(last.videos().isEmpty());
        assertNull(last.next());

        assertEquals(List.of("/tv", "/s/tv/fixture/base.js", "/youtubei/v1/browse", "/youtubei/v1/browse",
                "/youtubei/v1/browse"), f.paths());
        assertEquals("FEsubscriptions", f.requests.get(2).json().getString("browseId"));
        assertEquals("reload-two", f.requests.get(3).json().getString("continuation"));
        assertEquals("next-one", f.requests.get(4).json().getString("continuation"));
        for (int index = 2; index <= 4; index++) {
            var request = f.requests.get(index);
            assertEquals("Bearer access-fixture", request.headers.get("Authorization"));
            assertEquals("page-fixture", request.headers.get("X-Goog-PageId"));
            assertEquals("https://www.youtube.com/tv", request.headers.get("Referer"));
            assertEquals("page-fixture", request.json().getJSONObject("context").getJSONObject("user").getString("onBehalfOfUser"));
            assertTrue(request.json().getBoolean("racyCheckOk"));
            assertTrue(request.json().getBoolean("contentCheckOk"));
            assertFalse(request.json().has("targetId"));
        }
    }

    private static String subscriptions(String tabs) {
        return String.format("""
                {"contents":{"tvBrowseRenderer":{"content":{"tvSecondaryNavRenderer":{"sections":[
                  {"tvSecondaryNavSectionRenderer":{"tabs":[%s]}}
                ]}}}}}
                """, tabs);
    }

    @Test public void subscriptionsKeepsBodyCursorWhenFilteringRowsAcrossEnvelopes() throws Exception {
        String rows = """
                [{"gridRenderer":{"items":[
                    {"videoRenderer":{"videoId":"01234567890","title":"Decoy"}},
                    {"videoRenderer":{"videoId":"01234567891","title":"Decoy"}},
                    {"videoRenderer":{"videoId":"01234567892","title":"Decoy"}},
                    {"videoRenderer":{"videoId":"01234567893","title":"Decoy"}}
                  ],"continuations":[{"nextContinuationData":{"continuation":"discarded"}}]}},
                 {"shelfRenderer":{"content":{"horizontalListRenderer":{"items":[
                    {"videoRenderer":{"videoId":"abcdefghij1","title":"First"}},
                    {"videoRenderer":{"videoId":"abcdefghij2","title":"Second"}},
                    {"videoRenderer":{"videoId":"abcdefghij3","title":"Third"}}
                  ]}}}},
                 {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"kept"}}}}]
                """;
        Fixture f = new Fixture();
        f.add(200, subscriptions(String.format("""
                {"tabRenderer":{"title":"All","content":{"tvSurfaceContentRenderer":{"content":{
                  "sectionListRenderer":{"targetId":"grid-body","contents":%s}}}}}}
                """, rows)));
        f.add(200, String.format("""
                {"continuationContents":{"sectionListContinuation":{"targetId":"grid-body","contents":%s}}}
                """, rows));
        f.add(200, String.format("""
                {"onResponseReceivedEndpoints":[{"appendContinuationItemsAction":{"targetId":"grid-body","continuationItems":%s}}]}
                """, rows));
        var session = new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000);
        var owner = new YouTubeAuth.Identity("Owner", "", null);
        String next = null, target = null;
        for (int i = 0; i < 3; i++) {
            var page = f.client.subscriptionsPage(session, owner, next, target);
            assertTrue(page.channels().isEmpty());
            assertEquals(List.of(new YouTubeAuth.Video("abcdefghij1", "First", "", null),
                    new YouTubeAuth.Video("abcdefghij2", "Second", "", null),
                    new YouTubeAuth.Video("abcdefghij3", "Third", "", null)), page.videos());
            next = page.next();
            target = page.target();
            assertEquals("kept", next);
            assertEquals("grid-body", target);
            assertFalse(f.requests.get(i + 2).headers.containsKey("X-Goog-PageId"));
        }
    }

    @Test public void subscriptionsDistinguishesEmptyPageFromUnsupportedAndAuthenticationFailures() throws Exception {
        Fixture f = new Fixture();
        var session = new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000);
        var owner = new YouTubeAuth.Identity("Owner", "", null);
        assertEquals(YouTubeAuth.Problem.INVALID_RESPONSE, assertThrows(YouTubeAuth.Failure.class,
                () -> f.client.subscriptionsPage(session, owner, " ", null)).problem);
        assertTrue(f.requests.isEmpty());
        f.add(200, subscriptions(""));
        f.add(200, subscriptions("{\"unknownRenderer\":{}}"));
        f.add(200, "{\"onResponseReceivedActions\":[{\"reloadContinuationItemsCommand\":{"
                + "\"slot\":\"RELOAD_CONTINUATION_SLOT_HEADER\",\"continuationItems\":[]}}]}");
        f.add(401, "private-marker");
        var empty = f.client.subscriptionsPage(session, owner, null, null);
        assertTrue(empty.channels().isEmpty());
        assertTrue(empty.videos().isEmpty());
        assertNull(empty.next());
        assertEquals(YouTubeAuth.Problem.INVALID_RESPONSE, assertThrows(YouTubeAuth.Failure.class,
                () -> f.client.subscriptionsPage(session, owner, null, null)).problem);
        assertEquals(YouTubeAuth.Problem.INVALID_RESPONSE, assertThrows(YouTubeAuth.Failure.class,
                () -> f.client.subscriptionsPage(session, owner, "reload", null)).problem);
        var denied = assertThrows(YouTubeAuth.Failure.class, () -> f.client.subscriptionsPage(session, owner, null, null));
        assertEquals(YouTubeAuth.Problem.AUTH_REQUIRED, denied.problem);
        assertFalse(denied.getMessage().contains("private-marker"));
    }

    @Test public void subscriptionAvatarChecksExactHttpsAuthority() {
        assertEquals("https://yt3.ggpht.com/avatar", TvYouTubeAuth.subscriptionAvatarUrl("//yt3.ggpht.com/avatar"));
        assertEquals("https://lh3.googleusercontent.com:443/avatar", TvYouTubeAuth.subscriptionAvatarUrl("https://lh3.googleusercontent.com:443/avatar"));
        for (String bad : List.of("http://yt3.googleusercontent.com/avatar", "https://yt3.ggpht.com:444/avatar",
                "https://yt3.ggpht.com/avatar#fragment", "https://user@yt3.ggpht.com/avatar", "https://yt3.ggpht.com.evil.test/avatar",
                "https://i.ytimg.com/avatar", "/avatar", "https://yt3.ggpht.com/" + String.join("", Collections.nCopies(2048, "x")))) {
            assertNull(TvYouTubeAuth.subscriptionAvatarUrl(bad));
        }
    }

    @Test public void subscriptionReloadRejectsNestedTargetDifferentFromSelectedBody() throws Exception {
        Fixture f = new Fixture();
        f.add(200, """
                {"onResponseReceivedActions":[{"reloadContinuationItemsCommand":{
                  "targetId":"body","slot":"RELOAD_CONTINUATION_SLOT_BODY","continuationItems":[
                    {"gridRenderer":{"targetId":"other","items":[{"videoRenderer":{"videoId":"abcdefghijk","title":"Decoy"}}],
                      "continuations":[{"nextContinuationData":{"continuation":"foreign-cursor"}}]}}
                  ]}}]}
                """);
        var session = new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000);
        var owner = new YouTubeAuth.Identity("Owner", "", null);
        assertEquals(YouTubeAuth.Problem.INVALID_RESPONSE, assertThrows(YouTubeAuth.Failure.class,
                () -> f.client.subscriptionsPage(session, owner, "reload", null)).problem);
    }

    @Test public void homeReadsPublicationMetadataButNotAgeLikeChannelNames() throws Exception {
        Fixture f = new Fixture();
        f.add(200, """
                {"contents":{"gridRenderer":{"items":[
                  {"videoRenderer":{"videoId":"abcdefghijk","title":"Video","publishedTimeText":{"runs":[{"text":"1 day"},{"text":" ago"}]}}},
                  {"gridVideoRenderer":{"videoId":"01234567890","title":"Grid","shortBylineText":"4 days ago","publishDate":"2026-11-28"}},
                  {"tileRenderer":{"contentType":"TILE_CONTENT_TYPE_VIDEO","onSelectCommand":{"watchEndpoint":{"videoId":"lmnopqrstuv"}},
                    "metadata":{"tileMetadataRenderer":{"title":"Tile","lines":[
                      {"lineRenderer":{"items":[{"lineItemRenderer":{"text":"8 days ago"}}]}},
                      {"lineRenderer":{"items":[{"lineItemRenderer":{"text":"500 views"}},{"lineItemRenderer":{"text":"1 week ago"}}]}}
                    ]}}}},
                  {"lockupViewModel":{"contentType":"LOCKUP_CONTENT_TYPE_VIDEO","contentId":"ABCDEFGHIJK",
                    "metadata":{"lockupMetadataViewModel":{"title":"Lockup","metadata":{"contentMetadataViewModel":{"metadataRows":[
                      {"metadataParts":[{"text":{"content":"Studio"}}]}, {"metadataParts":[{"text":{"content":"2 weeks ago"}}]}
                    ]}}}}}},
                  {"shortsLockupViewModel":{"onTap":{"innertubeCommand":{"reelWatchEndpoint":{"videoId":"QWERTYUIOPA"}}},
                    "overlayMetadata":{"primaryText":"Short"},"publishedTimeText":{"content":"3 hours ago"}}},
                  {"videoRenderer":{"videoId":"ZYXWVUTSRQP","title":"Unknown","publishDate":"2026-02-30",
                    "publishedTimeText":{"runs":false},"navigationEndpoint":{"publishedTimeText":"6 days ago"}}}
                ]}}}
                """);
        var session = new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000);
        var owner = new YouTubeAuth.Identity("Owner", null, null);
        var videos = f.client.homePage(session, owner, null).shelves().get(0).videos();
        assertEquals("1 day ago", videos.get(0).publishedAge());
        assertEquals(java.time.LocalDate.of(2026, 11, 28), videos.get(1).publishedDate());
        assertNull(videos.get(1).publishedAge());
        assertEquals("1 week ago", videos.get(2).publishedAge());
        assertEquals("2 weeks ago", videos.get(3).publishedAge());
        assertEquals("3 hours ago", videos.get(4).publishedAge());
        assertNull(videos.get(5).publishedAge());
        assertNull(videos.get(5).publishedDate());
    }

    @Test public void homeCardsShowOnlyKnownDurationsInTheirThumbnailCorner() throws Exception {
        Fixture f = new Fixture();
        f.add(200, """
                {"contents":{"gridRenderer":{"items":[
                  {"tileRenderer":{"contentType":"TILE_CONTENT_TYPE_VIDEO","onSelectCommand":{"watchEndpoint":{"videoId":"abcdefghijk"}},
                    "metadata":{"tileMetadataRenderer":{"title":"Regular"}},"header":{"tileHeaderRenderer":{"thumbnailOverlays":[
                      {"thumbnailOverlayTimeStatusRenderer":{"text":"LIVE"}},{"thumbnailOverlayTimeStatusRenderer":{"text":"19:55"}}]}}}},
                  {"shortsLockupViewModel":{"onTap":{"innertubeCommand":{"reelWatchEndpoint":{"videoId":"ABCDEFGHIJK"}}},"overlayMetadata":{"primaryText":"Short"},
                    "thumbnail":{"thumbnailViewModel":{"overlays":[{"thumbnailOverlayBadgeViewModel":{"thumbnailBadges":[{"thumbnailBadgeViewModel":{"text":"0:37"}}]}}]}}}},
                  {"gridVideoRenderer":{"videoId":"01234567890","title":"Long video","lengthText":"1:02:03"}},
                  {"videoRenderer":{"videoId":"ZYXWVUTSRQP","title":"Unknown","lengthText":"9:77","navigationEndpoint":{"thumbnailBadgeViewModel":{"text":"1:23"}}}},
                  {"videoRenderer":{"videoId":"MALFORMED01","title":"Malformed","lengthText":{"runs":[{"text":"0:"},{"text":3},{"text":"37"}]}}}
                ]}}}
                """);
        var session = new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000);
        var owner = new YouTubeAuth.Identity("Owner", null, null);
        var videos = f.client.homePage(session, owner, null).shelves().get(0).videos();
        assertEquals(5, videos.size());
        var instrumentation = androidx.test.platform.app.InstrumentationRegistry.getInstrumentation();
        var check = new java.util.concurrent.FutureTask<Void>(() -> {
            var context = instrumentation.getTargetContext();
            var viewport = new android.widget.FrameLayout(context);
            var images = new VideoThumbnails(viewport, R.id.image_binding);
            var dates = new VideoPublicationDates(viewport);
            var theme = new PhoneTheme(context);
            var durations = Arrays.asList("19:55", "0:37", "1:02:03", null, null);
            for (int i = 0; i < videos.size(); i++) {
                var card = new BrowseVideoCard(context, theme, images, dates, videos.get(i), i >= 2);
                var artwork = (android.widget.FrameLayout) card.getChildAt(0);
                var expected = durations.get(i);
                if (expected == null) {
                    assertEquals(2, artwork.getChildCount());
                    assertFalse(card.getContentDescription().toString().contains("9:77"));
                } else {
                    assertEquals("A known duration adds one badge", 3, artwork.getChildCount());
                    var badge = (android.widget.TextView) artwork.getChildAt(2);
                    assertEquals(expected, badge.getText().toString());
                    assertTrue(card.getContentDescription().toString().contains(expected));
                    var layout = (android.widget.FrameLayout.LayoutParams) badge.getLayoutParams();
                    assertEquals(android.view.Gravity.BOTTOM | android.view.Gravity.RIGHT, layout.gravity);
                    assertEquals(0xff151216, ((android.graphics.drawable.GradientDrawable) badge.getBackground()).getColor().getDefaultColor());
                }
            }
            return null;
        });
        instrumentation.runOnMainSync(check);
        check.get();
    }

    @Test public void homeAcceptsGridBodiesAndAnEmptyContinuationEnvelope() throws Exception {
        Fixture f = new Fixture();
        f.add(200, """
                {"contents":{"gridRenderer":{"items":[{"videoRenderer":{"videoId":"abcdefghijk","title":"Grid recommendation"}}],
                    "continuations":[{"nextContinuationData":{"continuation":"grid-next"}}]}}}
                """);
        f.add(200, "{\"continuationContents\":{}}");
        var session = new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000);
        var owner = new YouTubeAuth.Identity("Owner", null, null);
        var first = f.client.homePage(session, owner, null);
        assertEquals("Grid recommendation", first.shelves().get(0).videos().get(0).title());
        assertEquals("grid-next", first.next());
        var end = f.client.homePage(session, owner, first.next());
        assertTrue(end.shelves().isEmpty());
        assertNull(end.next());
    }

    @Test public void homeAcceptsDirectSectionsAndBodyCommandsButRejectsUnknownRows() throws Exception {
        Fixture f = new Fixture();
        f.add(200, """
                {"contents":{"sectionListRenderer":{"contents":[{"shelfRenderer":{"content":{"horizontalListRenderer":{"items":[
                  {"videoRenderer":{"videoId":"abcdefghijk","title":"Direct recommendation"}}]}}}}],
                  "continuations":[{"nextContinuationData":{"continuation":"page-two"}}]}}}
                """);
        f.add(200, """
                {"continuationContents":{"sectionListContinuation":{"contents":[]}},"onResponseReceivedEndpoints":[
                  {"reloadContinuationItemsCommand":{"slot":"RELOAD_CONTINUATION_SLOT_HEADER","continuationItems":[{"unknownRenderer":{}}]}},
                  {"reloadContinuationItemsCommand":{"slot":"RELOAD_CONTINUATION_SLOT_BODY","continuationItems":[
                    {"shelfRenderer":{"title":"More","content":{"horizontalListRenderer":{"items":[{"videoRenderer":{"videoId":"lmnopqrstuv","title":"Body recommendation"}}]}}}}]}}]}
                """);
        f.add(200, "{\"contents\":{\"sectionListRenderer\":{\"contents\":[{\"unknownRenderer\":{}}]}}}");
        f.add(200, "{\"contents\":{\"sectionListRenderer\":{\"contents\":[]}}}");
        var session = new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000);
        var owner = new YouTubeAuth.Identity("Owner", null, null);
        var direct = f.client.homePage(session, owner, null);
        assertEquals("Direct recommendation", direct.shelves().get(0).videos().get(0).title());
        var body = f.client.homePage(session, owner, direct.next());
        assertEquals("Body recommendation", body.shelves().get(0).videos().get(0).title());
        assertNull(body.next());
        assertEquals(YouTubeAuth.Problem.INVALID_RESPONSE, assertThrows(YouTubeAuth.Failure.class,
                () -> f.client.homePage(session, owner, null)).problem);
        assertTrue(f.client.homePage(session, owner, null).shelves().isEmpty());
    }

    @Test public void homeUsesSelectedIdentityAndOnlyTheSectionCursor() throws Exception {
        Fixture f = new Fixture();
        f.add(200, """
                {"contents":{"tvBrowseRenderer":{"content":{"tvSurfaceContentRenderer":{"content":{
                  "sectionListRenderer":{"contents":[
                    {"shelfRenderer":{"title":"Featured","content":{"horizontalListRenderer":{"items":[{"videoRenderer":{"videoId":"abcdefghijk","title":"A video"}}]}}}},
                    {"shelfRenderer":{"tvhtml5ShelfRendererType":"TVHTML5_SHELF_RENDERER_TYPE_SHORTS","content":{"horizontalListRenderer":{"items":[
                      {"tileRenderer":{"contentType":"TILE_CONTENT_TYPE_SHORTS","onSelectCommand":{"reelWatchEndpoint":{"videoId":"ZYXWVUTSRQP"}},"header":{"tileHeaderRenderer":{"thumbnailOverlays":[{"tileMetadataRenderer":{"title":"A short"}}]}}}}
                    ]}}}},
                    {"shelfRenderer":{"headerRenderer":{"shelfHeaderRenderer":{"avatarLockup":{"avatarLockupRenderer":{"title":"Recommended"}}}},"content":{"horizontalListRenderer":{"items":[
                      {"videoRenderer":{"videoId":"lmnopqrstuv","title":"A recommendation"}},
                      {"videoRenderer":{"videoId":"lmnopqrstuv","title":"Duplicate"}},
                      {"tileRenderer":{"contentType":"TILE_CONTENT_TYPE_PLAYLIST","onSelectCommand":{"watchEndpoint":{"videoId":"01234567890"}}}},
                      {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"row-decoy"}}}}
                    ]}}}}
                  ],"continuations":[{"nextContinuationData":{"continuation":"home-next"}}]}
                }}}}}}
                """);
        f.add(200, """
                {"contents":{"gridRenderer":{"items":[{"videoRenderer":{"videoId":"lmnopqrstuv","title":"Wrong body"}}]}},
                 "continuationContents":{"sectionListContinuation":{"contents":[
                   {"shelfRenderer":{"content":{"horizontalListRenderer":{"items":[{"videoRenderer":{"videoId":"01234567890","title":"Next recommendation"}}]}}}}
                 ]}}}
                """);
        var session = new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000);
        var brand = new YouTubeAuth.Identity("Brand", null, "page-one");
        var first = f.client.homePage(session, brand, null);
        assertEquals(Arrays.asList("Recommended", "Shorts", "Featured"),
                Arrays.asList(first.shelves().get(0).title(), first.shelves().get(1).title(), first.shelves().get(2).title()));
        assertEquals(Collections.singletonList(new YouTubeAuth.Video("lmnopqrstuv", "A recommendation", "", null)), first.shelves().get(0).videos());
        assertEquals("A short", first.shelves().get(1).videos().get(0).title());
        assertEquals("home-next", first.next());
        var second = f.client.homePage(session, brand, first.next());
        assertEquals("Next recommendation", second.shelves().get(0).videos().get(0).title());
        assertNull(second.next());
        assertEquals(Arrays.asList("/tv", "/s/tv/fixture/base.js", "/youtubei/v1/browse", "/youtubei/v1/browse"), f.paths());
        assertEquals("default", f.requests.get(2).json().getString("browseId"));
        assertFalse(f.requests.get(3).json().has("browseId"));
        assertEquals("home-next", f.requests.get(3).json().getString("continuation"));
        for (int i = 2; i <= 3; i++) {
            var request = f.requests.get(i);
            assertEquals("Bearer access-fixture", request.headers.get("Authorization"));
            assertEquals("page-one", request.headers.get("X-Goog-PageId"));
            assertEquals("page-one", request.json().getJSONObject("context").getJSONObject("user").getString("onBehalfOfUser"));
        }
    }

    @Test public void pagesTheSelectedHistoryBodyAndUsesOnlyItsCursor() throws Exception {
        Fixture f = new Fixture();
        f.add(200, """
                {"header":{"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"header-decoy"}}}},
                "contents":{"gridRenderer":{"items":[{"videoRenderer":{"videoId":"abcdefghijk","title":"Recent"}},
                {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"next-history"}}}}]}}}
                """);
        f.add(200, """
                {"contents":{"gridRenderer":{"items":[{"videoRenderer":{"videoId":"abcdefghijk","title":"Wrong body"}}]}},
                 "continuationContents":{"gridContinuation":{"items":[{"gridVideoRenderer":{"videoId":"lmnopqrstuv","title":"Older",
                   "thumbnailOverlays":[{"thumbnailOverlayResumePlaybackRenderer":{"percentDurationWatched":35}}]}}],
                   "continuations":[{"nextContinuationData":{"continuation":"last-history"}}]}}}
                """);
        f.add(200, """
                {"continuationContents":{},"onResponseReceivedEndpoints":[
                  {"reloadContinuationItemsCommand":{"slot":"RELOAD_CONTINUATION_SLOT_HEADER","continuationItems":[{"videoRenderer":{"videoId":"abcdefghijk","title":"Header"}}]}},
                  {"reloadContinuationItemsCommand":{"slot":"RELOAD_CONTINUATION_SLOT_BODY","continuationItems":[]}},
                  {"updateToggleButtonStateCommand":{}}]}
                """);
        var session = new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000);
        var brand = new YouTubeAuth.Identity("Brand", null, "page-one");
        var first = f.client.historyPage(session, brand, null);
        assertEquals("Recent", first.videos().get(0).title());
        assertEquals("next-history", first.next());
        assertFalse(first.toString().contains(first.next()));
        var second = f.client.historyPage(session, brand, first.next());
        assertEquals(Collections.singletonList(new YouTubeAuth.Video("lmnopqrstuv", "Older", "", 35)), second.videos());
        assertEquals("last-history", second.next());
        var end = f.client.historyPage(session, brand, second.next());
        assertTrue(end.videos().isEmpty());
        assertNull(end.next());
        assertEquals(Arrays.asList("/tv", "/s/tv/fixture/base.js", "/youtubei/v1/browse", "/youtubei/v1/browse", "/youtubei/v1/browse"), f.paths());
        for (int i = 3; i <= 4; i++) {
            Request request = f.requests.get(i);
            JSONObject body = request.json();
            assertEquals(i == 3 ? first.next() : second.next(), body.getString("continuation"));
            assertFalse(body.has("browseId"));
            assertEquals("page-one", request.headers.get("X-Goog-PageId"));
            assertEquals("page-one", body.getJSONObject("context").getJSONObject("user").getString("onBehalfOfUser"));
            assertEquals("https://www.youtube.com/tv", request.headers.get("Referer"));
        }
    }

    @Test public void doesNotTreatHeaderOnlyOrMalformedContinuationAsEndOfHistory() throws Exception {
        for (String response : new String[] {
                "{\"continuationContents\":{\"gridContinuation\":{\"targetId\":{},\"items\":[],\"continuations\":[{\"reloadContinuationData\":{\"continuation\":\"decoy\"}}]}}}",
                "{\"continuationContents\":{},\"onResponseReceivedActions\":[{\"appendContinuationItemsAction\":{\"targetId\":{},\"continuationItems\":[]}}]}",
                "{\"continuationContents\":{\"gridContinuation\":{\"items\":[],\"continuations\":[]}},\"onResponseReceivedActions\":[{\"reloadContinuationItemsCommand\":{\"slot\":\"RELOAD_CONTINUATION_SLOT_HEADER\",\"continuationItems\":[]}}]}",
                "{\"continuationContents\":{},\"onResponseReceivedActions\":[{\"reloadContinuationItemsCommand\":{\"continuationItems\":[]}}]}",
                "{\"onResponseReceivedActions\":[{\"appendContinuationItemsAction\":{\"targetId\":\"foreign-pane\",\"continuationItems\":[]}}]}",
                "{\"onResponseReceivedActions\":[{\"reloadContinuationItemsCommand\":{\"slot\":\"RELOAD_CONTINUATION_SLOT_HEADER\",\"continuationItems\":[]}}]}",
                "{\"onResponseReceivedCommands\":[{\"appendContinuationItemsAction\":{\"continuationItems\":{}}}]}",
                "{\"onResponseReceivedActions\":[{\"appendContinuationItemsAction\":{\"continuationItems\":[{\"unknownRenderer\":{}}]}}]}",
                "{\"continuationContents\":{\"gridContinuation\":{\"items\":[{\"continuationItemRenderer\":{}}]}}}",
                "{\"continuationContents\":{\"gridContinuation\":{\"items\":[]}},\"onResponseReceivedActions\":[{\"appendContinuationItemsAction\":{\"continuationItems\":[{\"continuationItemRenderer\":{}}]}}]}"
        }) {
            Fixture f = new Fixture();
            f.add(200, response);
            var session = new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000);
            var owner = new YouTubeAuth.Identity("Owner", null, null);
            var failure = assertThrows(YouTubeAuth.Failure.class, () -> f.client.historyPage(session, owner, "fixture-next"));
            assertEquals(YouTubeAuth.Problem.INVALID_RESPONSE, failure.problem);
            assertEquals(Arrays.asList("/tv", "/s/tv/fixture/base.js", "/youtubei/v1/browse"), f.paths());
        }
    }

    @Test public void acceptsAnExplicitEmptyContinuationEnvelopeWithUnrelatedCommands() throws Exception {
        Fixture f = new Fixture();
        f.add(200, "{\"continuationContents\":{},\"onResponseReceivedActions\":[{\"updateToggleButtonStateCommand\":{}}]}");
        var page = f.client.historyPage(new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000),
                new YouTubeAuth.Identity("Owner", null, null), "fixture-next");
        assertTrue(page.videos().isEmpty());
        assertNull(page.next());
    }

    @Test public void ignoresForeignPagingTargetsAndUnrelatedSignInRenderer() throws Exception {
        Fixture f = new Fixture();
        f.add(200, """
                {"contents":{"tvSignInRenderer":{},"gridRenderer":{"targetId":"history-pane","items":[
                  {"continuationItemRenderer":{"continuationEndpoint":{"continuationCommand":{"token":"fixture-next"}}}}]}}}
                """);
        f.add(200, """
                {"contents":{"tvSignInRenderer":{}},
                 "continuationContents":{"gridContinuation":{"items":[],"continuations":[{"reloadContinuationData":{"continuation":"unrelated-reload"}}]}},
                 "onResponseReceivedActions":[
                  {"appendContinuationItemsAction":{"targetId":"foreign-pane","continuationItems":[{"videoRenderer":{"videoId":"abcdefghijk","title":"Foreign"}}]}},
                  {"reloadContinuationItemsCommand":{"targetId":"history-pane","slot":"RELOAD_CONTINUATION_SLOT_BODY","continuationItems":[{"videoRenderer":{"videoId":"lmnopqrstuv","title":"Older"}}]}}]}
                """);
        var session = new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000);
        var owner = new YouTubeAuth.Identity("Owner", null, null);
        var first = f.client.historyPage(session, owner, null);
        assertEquals("history-pane", first.target());
        var page = f.client.historyPage(session, owner, first.next(), first.target());
        assertEquals(Collections.singletonList(new YouTubeAuth.Video("lmnopqrstuv", "Older", "", null)), page.videos());
    }

    @Test public void aForeignCommandCannotInvalidateARecognizedEmptyHistoryBody() throws Exception {
        Fixture f = new Fixture();
        f.add(200, """
                {"continuationContents":{"gridContinuation":{"targetId":"history-pane","items":[]}},
                 "onResponseReceivedActions":[{"appendContinuationItemsAction":{"targetId":"foreign-pane","continuationItems":[
                    {"videoRenderer":{"videoId":"abcdefghijk","title":"Foreign"}}]}}]}
                """);
        var page = f.client.historyPage(new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000),
                new YouTubeAuth.Identity("Owner", null, null), "fixture-next", "history-pane");
        assertTrue(page.videos().isEmpty());
        assertNull(page.next());
    }

    @Test public void aSignInRowDoesNotHideAValidGridButASignInOnlyListStillRequiresAuth() throws Exception {
        Fixture f = new Fixture();
        f.add(200, """
                {"contents":{"sectionListRenderer":{"contents":[{"tvSignInRenderer":{}},
                  {"gridRenderer":{"items":[{"videoRenderer":{"title":"Recent","videoId":"abcdefghijk"}}]}}]}}}
                """);
        f.add(200, "{\"contents\":{\"sectionListRenderer\":{\"contents\":[{\"tvSignInRenderer\":{}}]}}}");
        f.add(200, """
                {"contents":{"sectionListRenderer":{"contents":[{"tvSignInRenderer":{}}],
                  "continuations":[{"nextContinuationData":{"continuation":"sign-in-decoy"}}]}}}
                """);
        var session = new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000);
        var owner = new YouTubeAuth.Identity("Owner", null, null);
        assertEquals(Collections.singletonList(new YouTubeAuth.Video("abcdefghijk", "Recent", "", null)),
                f.client.historyPage(session, owner, null).videos());
        for (int i = 0; i < 2; i++) {
            assertEquals(YouTubeAuth.Problem.AUTH_REQUIRED,
                    assertThrows(YouTubeAuth.Failure.class, () -> f.client.historyPage(session, owner, null)).problem);
        }
    }

    @Test public void rejectsAnUnsupportedFirstPageInsteadOfClearingHistory() throws Exception {
        Fixture f = new Fixture();
        f.add(200, "{\"contents\":{\"gridRenderer\":{\"items\":[{\"unknownRenderer\":{}}]}}}");
        var session = new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000);
        var owner = new YouTubeAuth.Identity("Owner", null, null);
        assertEquals(YouTubeAuth.Problem.INVALID_RESPONSE,
                assertThrows(YouTubeAuth.Failure.class, () -> f.client.historyPage(session, owner, null)).problem);
    }

    private static final String TOKEN = "{\"access_token\":\"access-fixture\",\"refresh_token\":\"refresh-fixture\",\"expires_in\":3600,\"token_type\":\"Bearer\"}";
    private static final String DEVICE = "{\"user_code\":\"TEST-CODE\",\"device_code\":\"device-fixture\",\"verification_url\":\"https://www.youtube.com/activate\",\"expires_in\":1800,\"interval\":5}";

    @Test public void discoversTvClientAndPollsWithProviderSpacing() throws Exception {
        Fixture f = new Fixture();
        f.add(200, DEVICE);
        f.add(400, "{\"error\":\"authorization_pending\"}");
        f.add(400, "{\"error\":\"slow_down\"}");
        f.add(200, TOKEN);
        YouTubeAuth.Authorization auth = f.client.begin("device-id-fixture");
        assertEquals("TEST-CODE", auth.userCode());
        assertEquals(1_801_000, auth.expiresAtMs());
        assertEquals(URI.create("https://www.youtube.com/activate"), auth.verificationUri());
        assertFalse(auth.toString().contains("TEST-CODE"));
        YouTubeAuth.Session session = f.client.complete(auth);
        assertEquals("refresh-fixture", session.refreshToken());
        assertFalse(session.toString().contains("refresh-fixture"));
        assertEquals(Arrays.asList(5_000L, 5_000L, 10_000L), f.waits);
        assertEquals(Arrays.asList("/tv", "/s/tv/fixture/base.js", "/o/oauth2/device/code",
                "/o/oauth2/token", "/o/oauth2/token", "/o/oauth2/token"), f.paths());
        assertNull(f.requests.get(0).body);
        assertNull(f.requests.get(1).body);
        JSONObject issue = f.requests.get(2).json();
        assertEquals("fixture.apps.googleusercontent.com", issue.getString("client_id"));
        assertEquals("device-id-fixture", issue.getString("device_id"));
        assertEquals("ytlr::", issue.getString("model_name"));
        assertEquals("http://gdata.youtube.com https://www.googleapis.com/auth/youtube-paid-content", issue.getString("scope"));
        for (int i = 3; i < 6; i++) {
            JSONObject poll = f.requests.get(i).json();
            assertEquals("fixture.apps.googleusercontent.com", poll.getString("client_id"));
            assertEquals("syntheticSecret", poll.getString("client_secret"));
            assertEquals("device-fixture", poll.getString("code"));
            assertEquals("http://oauth.net/grant_type/device/1.0", poll.getString("grant_type"));
            assertFalse(poll.has("device_code"));
        }
        assertTrue(f.requests.stream().noneMatch(r -> r.headers.containsKey("Authorization")));
    }

    @Test public void transientPollFailureBacksOffAndKeepsTheSameRegistration() throws Exception {
        Fixture f = new Fixture();
        f.add(200, DEVICE);
        f.add(400, "{\"error\":\"slow_down\"}");
        f.add(502, "private-body-marker");
        f.add(200, TOKEN);
        var authorization = f.client.begin("device-id");
        assertNotNull(f.client.complete(authorization));
        assertEquals(Arrays.asList(5_000L, 10_000L, 20_000L), f.waits);
        for (int i = 3; i < 6; i++) {
            assertEquals("/o/oauth2/token", f.requests.get(i).uri().getPath());
            assertEquals("device-fixture", f.requests.get(i).json().getString("code"));
        }
    }

    @Test public void stopsAfterThreeConsecutiveTransientPollFailures() throws Exception {
        Fixture f = new Fixture();
        f.add(200, DEVICE);
        for (int i = 0; i < 3; i++) f.add(502, "private-body-marker");
        var authorization = f.client.begin("device-id");
        assertEquals(YouTubeAuth.Problem.NETWORK,
                assertThrows(YouTubeAuth.Failure.class, () -> f.client.complete(authorization)).problem);
        assertEquals(Arrays.asList(5_000L, 10_000L, 20_000L), f.waits);
        assertEquals(6, f.requests.size());
    }

    @Test public void finalTimeoutCrossingTheDeadlineReportsExpiryInsteadOfConnectionFailure() throws Exception {
        Fixture f = new Fixture();
        f.add(504, "");
        f.add(504, "");
        f.timeOutOnRequest = 5;
        var authorization = new YouTubeAuth.Authorization("TEST", URI.create("https://www.youtube.com/activate"),
                "device-fixture", 37_000, 5);
        assertEquals(YouTubeAuth.Problem.EXPIRED,
                assertThrows(YouTubeAuth.Failure.class, () -> f.client.complete(authorization)).problem);
        assertEquals(Arrays.asList(5_000L, 10_000L, 20_000L), f.waits);
        assertEquals(5, f.requests.size());
    }

    @Test public void doesNotReplayRateLimitedApprovalPolls() throws Exception {
        for (var throttle : Arrays.asList(new TvYouTubeAuth.Reply(429, "private-body-marker"),
                new TvYouTubeAuth.Reply(502, "private-body-marker", true))) {
            Fixture f = new Fixture();
            f.add(200, DEVICE);
            f.replies.add(throttle);
            var authorization = f.client.begin("device-id");
            var failure = assertThrows(YouTubeAuth.Failure.class, () -> f.client.complete(authorization));
            assertEquals(YouTubeAuth.Problem.NETWORK, failure.problem);
            assertTrue(failure.getMessage().contains(throttle.status() == 429 ? "YT-APPROVAL-429" : "YT-APPROVAL-5XX"));
            assertFalse(failure.getMessage().contains("private-body-marker"));
            assertEquals(Collections.singletonList(5_000L), f.waits);
            assertEquals(4, f.requests.size());
        }
    }

    @Test public void approvalTransportFailureAndTimeoutHaveDifferentSafeCodes() throws Exception {
        var failures = new LinkedHashMap<IOException, String>();
        failures.put(new IOException("private-marker"), "REQUEST");
        failures.put(new java.net.UnknownHostException("private-marker"), "DNS");
        failures.put(new javax.net.ssl.SSLException("private-marker"), "TLS");
        failures.put(new java.net.ConnectException("private-marker"), "CONNECT");
        failures.put(new java.net.SocketException("private-marker"), "SOCKET");
        failures.put(new java.net.SocketTimeoutException("private-marker"), "TIMEOUT");
        for (var entry : failures.entrySet()) {
            var problem = entry.getKey();
            Fixture f = new Fixture();
            f.add(200, DEVICE);
            f.missingReply = problem;
            var authorization = f.client.begin("device-id");
            var failure = assertThrows(YouTubeAuth.Failure.class, () -> f.client.complete(authorization));
            assertEquals(YouTubeAuth.Problem.NETWORK, failure.problem);
            boolean timeout = problem instanceof java.net.SocketTimeoutException;
            assertTrue(failure.getMessage(), failure.getMessage().contains("(YT-APPROVAL-" + entry.getValue() + ")"));
            assertFalse(failure.getMessage().contains("private-marker"));
            assertNull(failure.getCause());
            assertEquals(timeout ? 6 : 4, f.requests.size());
        }
    }

    @Test public void okhttpApprovalCallbacksDistinguishConnectionFromReadingResponse() throws Exception {
        for (boolean reading : new boolean[] {false, true}) {
            Fixture fixture = new Fixture();
            fixture.add(200, DEVICE);
            AtomicInteger polls = new AtomicInteger();
            var client = new OkHttpClient.Builder().addInterceptor(chain -> {
                var request = chain.request();
                ResponseBody body;
                if ("/o/oauth2/token".equals(request.url().encodedPath())) {
                    polls.incrementAndGet();
                    if (!reading) throw new java.net.UnknownHostException("private-host-marker");
                    body = new ResponseBody() {
                        private final BufferedSource source = Okio.buffer(new Source() {
                            @Override public long read(Buffer target, long count) throws IOException {
                                throw new java.net.SocketException("private-body-marker");
                            }
                            @Override public Timeout timeout() { return Timeout.NONE; }
                            @Override public void close() {}
                        });
                        @Override public MediaType contentType() { return null; }
                        @Override public long contentLength() { return -1; }
                        @Override public BufferedSource source() { return source; }
                    };
                } else {
                    body = ResponseBody.create(fixture.replies.removeFirst().body(), null);
                }
                return new Response.Builder().request(request).protocol(Protocol.HTTP_2)
                        .code(200).message("OK").body(body).build();
            }).build();
            try {
                var auth = new TvYouTubeAuth(new TvYouTubeAuth.HttpTransport(client), () -> 1_000L, millis -> {});
                var authorization = auth.begin("device-id");
                var failure = assertThrows(YouTubeAuth.Failure.class, () -> auth.complete(authorization));
                assertEquals(YouTubeAuth.Problem.NETWORK, failure.problem);
                assertEquals(reading ? YouTubeAuth.ApprovalDiagnostic.READ : YouTubeAuth.ApprovalDiagnostic.DNS, failure.approvalDiagnostic);
                assertFalse(failure.getMessage().contains("private-"));
                assertNull(failure.getCause());
                assertEquals(1, polls.get());
            } finally {
                client.dispatcher().executorService().shutdownNow();
            }
        }
    }

    @Test public void expiryAndInterruptionStopBeforeAnotherPoll() throws Exception {
        Fixture f = new Fixture();
        f.add(200, DEVICE);
        f.add(400, "{\"error\":\"slow_down\"}");
        f.client.begin("device-id");
        var auth = new YouTubeAuth.Authorization("TEST", URI.create("https://www.youtube.com/activate"), "device-fixture", 10_000, 5);
        assertEquals(YouTubeAuth.Problem.EXPIRED, assertThrows(YouTubeAuth.Failure.class, () -> f.client.complete(auth)).problem);
        assertEquals(4, f.requests.size());
        f.interruptDelay = true;
        f.now = 1_000;
        assertThrows(InterruptedException.class, () -> f.client.complete(auth));
        assertEquals(4, f.requests.size());
    }

    @Test public void preservesOmittedRefreshTokenAndAcceptsRotation() throws Exception {
        Fixture f = new Fixture();
        f.add(200, "{\"access_token\":\"new-fixture\",\"expires_in\":60}");
        f.add(200, TOKEN);
        assertEquals("old-fixture", f.client.refresh("old-fixture").refreshToken());
        assertEquals("refresh-fixture", f.client.refresh("old-fixture").refreshToken());
        JSONObject refresh = f.requests.get(2).json();
        assertEquals("old-fixture", refresh.getString("refresh_token"));
        assertEquals("refresh_token", refresh.getString("grant_type"));
        assertFalse(refresh.has("code"));
        assertEquals(Arrays.asList("/tv", "/s/tv/fixture/base.js", "/o/oauth2/token", "/o/oauth2/token"), f.paths());
    }

    @Test public void activationPathAndBootstrapOriginAreRestricted() throws Exception {
        assertTrue(YouTubeAuth.allowedActivation(URI.create("https://www.youtube.com/activate")));
        assertTrue(YouTubeAuth.allowedActivation(URI.create("https://www.google.com/device")));
        for (String url : Arrays.asList("http://www.youtube.com/activate", "https://www.youtube.com.evil.invalid/activate",
                "https://www.youtube.com:444/activate", "https://x@www.youtube.com/activate", "https://www.youtube.com/watch",
                "https://www.youtube.com/%61ctivate", "https://www.youtube.com/activate?next=x", "https://www.google.com/device#x")) {
            assertFalse(url, YouTubeAuth.allowedActivation(URI.create(url)));
        }
        Fixture f = new Fixture();
        f.replies.clear();
        f.add(200, "<script id=\"base-js\" src=\"//other.invalid/base.js\"></script>");
        assertEquals(YouTubeAuth.Problem.INVALID_RESPONSE, assertThrows(YouTubeAuth.Failure.class,
                () -> f.client.begin("device-id")).problem);
        assertEquals(Arrays.asList("/tv"), f.paths());
    }

    @Test public void selectedIdentityAndActiveHistoryBodyStayScoped() throws Exception {
        Fixture f = new Fixture();
        f.add(200, """
                {"contents":[{"accountSectionListRenderer":{"contents":[{"accountItemSectionRenderer":{"contents":[
                  {"accountItem":{"accountName":{"runs":[{"text":"Owner"}]},"serviceEndpoint":{"selectActiveIdentityEndpoint":{"supportedTokens":[{"accountStateToken":{"obfuscatedGaiaId":"gaia-owner"}}]}}}},
                  {"accountItem":{"accountName":{"simpleText":"Brand"},"accountByline":{"simpleText":"@brand"},"serviceEndpoint":{"selectActiveIdentityEndpoint":{"supportedTokens":[{"accountStateToken":{"obfuscatedGaiaId":"gaia-brand"}},{"pageIdToken":{"pageId":"page-one"}},{"pageIdToken":{"pageId":"page-two"}}]}}}},
                  {"accountItem":{"isDisabled":true,"accountName":{"simpleText":"Disabled"}}}
                ]}}]}}],"header":{"accountItem":{"accountName":"Decoy"}}}
                """);
        String grid = """
                {"gridRenderer":{"items":[
                  {"gridVideoRenderer":{"videoId":"abcdefghijk","title":{"runs":[{"text":"First"}]},"shortBylineText":{"simpleText":"Channel A"},"thumbnailOverlays":[{"thumbnailOverlayResumePlaybackRenderer":{"percentDurationWatched":122}}]}},
                  {"tileRenderer":{"contentType":"TILE_CONTENT_TYPE_VIDEO","onSelectCommand":{"watchEndpoint":{"videoId":"lmnopqrstuv"}},"metadata":{"tileMetadataRenderer":{"title":{"simpleText":"Second"},"lines":[{"lineRenderer":{"items":[{"lineItemRenderer":{"text":{"simpleText":"Channel B"}}}]}}]}},"header":{"tileHeaderRenderer":{"thumbnailOverlays":[{"thumbnailOverlayResumePlaybackRenderer":{"percentDurationWatched":0}}]}}}},
                  {"lockupViewModel":{"contentType":"LOCKUP_CONTENT_TYPE_VIDEO","contentId":"12345678901","metadata":{"lockupMetadataViewModel":{"title":{"content":"Third"},"metadata":{"contentMetadataViewModel":{"metadataRows":[{"metadataParts":[{"text":{"content":"Channel C"}}]}]}}}},"contentImage":{"thumbnailViewModel":{}}}},
                  {"tileRenderer":{"contentType":"TILE_CONTENT_TYPE_PLAYLIST","onSelectCommand":{"watchEndpoint":{"videoId":"01234567890"}}}},
                  {"videoRenderer":{"videoId":"invalid/id!","title":"Invalid"}}
                ]}}
                """;
        f.add(200, String.format(java.util.Locale.ROOT, """
                {"header":{"videoRenderer":{"videoId":"01234567890","title":"Header"}},"contents":{"tvBrowseRenderer":{"content":{"tvSecondaryNavRenderer":{"sections":[{"tvSecondaryNavSectionRenderer":{"tabs":[
                  {"tabRenderer":{"selected":false,"content":{"gridRenderer":{"items":[{"videoRenderer":{"videoId":"01234567890","title":"Unselected"}}]}}}},
                  {"tabRenderer":{"selected":true,"content":{"tvSurfaceContentRenderer":{"header":{"videoRenderer":{"videoId":"01234567890","title":"Decoy"}},"content":%s}}}}
                ]}}]}}}}}
                """, grid));
        f.add(200, "{\"contents\":{\"gridRenderer\":{\"items\":[]}}}");
        var session = new YouTubeAuth.Session("access-fixture", "refresh-fixture", 99_000);
        var accounts = f.client.identities(session);
        assertEquals(Arrays.asList(new YouTubeAuth.Identity("Owner", null, null), new YouTubeAuth.Identity("Brand", "@brand", "page-one")), accounts);
        assertFalse(accounts.get(1).toString().contains("page-one"));
        assertEquals(Arrays.asList(new YouTubeAuth.Video("abcdefghijk", "First", "Channel A", 100),
                new YouTubeAuth.Video("lmnopqrstuv", "Second", "Channel B", 0),
                new YouTubeAuth.Video("12345678901", "Third", "Channel C", null)), f.client.historyPage(session, accounts.get(1), null).videos());
        assertTrue(f.client.historyPage(session, accounts.get(0), null).videos().isEmpty());
        assertEquals(Arrays.asList("/tv", "/s/tv/fixture/base.js", "/youtubei/v1/account/accounts_list", "/youtubei/v1/browse", "/youtubei/v1/browse"), f.paths());
        Request accountsRequest = f.requests.get(2);
        assertEquals("Bearer access-fixture", accountsRequest.headers.get("Authorization"));
        JSONObject mask = accountsRequest.json().getJSONObject("accountReadMask");
        assertTrue(mask.getBoolean("returnOwner"));
        assertTrue(mask.getBoolean("returnBrandAccounts"));
        assertFalse(mask.getBoolean("returnPersonaAccounts"));
        Request brand = f.requests.get(3);
        assertEquals("https://www.youtube.com/tv", brand.headers.get("Referer"));
        assertEquals("Bearer access-fixture", brand.headers.get("Authorization"));
        assertEquals("page-one", brand.headers.get("X-Goog-PageId"));
        JSONObject body = brand.json();
        assertEquals("FEhistory", body.getString("browseId"));
        assertFalse(body.has("continuation"));
        assertTrue(body.getBoolean("racyCheckOk"));
        assertTrue(body.getBoolean("contentCheckOk"));
        JSONObject user = body.getJSONObject("context").getJSONObject("user");
        assertEquals("page-one", user.getString("onBehalfOfUser"));
        assertFalse(user.getBoolean("enableSafetyMode"));
        assertFalse(user.getBoolean("lockedSafetyMode"));
        JSONObject client = body.getJSONObject("context").getJSONObject("client");
        assertEquals("7.123.0", client.getString("clientVersion"));
        assertEquals("visitor-fixture", client.getString("visitorData"));
        assertEquals("TVHTML5", client.getString("clientName"));
        assertEquals("Cobalt", client.getString("browserName"));
        Request owner = f.requests.get(4);
        assertFalse(owner.headers.containsKey("X-Goog-PageId"));
        assertFalse(owner.json().getJSONObject("context").getJSONObject("user").has("onBehalfOfUser"));
    }

    @Test public void malformedIdentityRouteNeverBecomesOwner() throws Exception {
        var session = new YouTubeAuth.Session("access", "refresh", 99_000);
        for (String route : Arrays.asList(
                "\"serviceEndpoint\":null",
                "\"serviceEndpoint\":[]",
                "\"serviceEndpoint\":{\"selectActiveIdentityEndpoint\":\"private-marker\"}",
                "\"serviceEndpoint\":{\"selectActiveIdentityEndpoint\":null}",
                "\"serviceEndpoint\":{\"selectActiveIdentityEndpoint\":{\"supportedTokens\":null}}",
                "\"serviceEndpoint\":{\"selectActiveIdentityEndpoint\":{\"supportedTokens\":{}}}",
                "\"serviceEndpoint\":{\"selectActiveIdentityEndpoint\":{\"supportedTokens\":[null]}}",
                "\"serviceEndpoint\":{\"selectActiveIdentityEndpoint\":{\"supportedTokens\":[true]}}",
                "\"serviceEndpoint\":{\"selectActiveIdentityEndpoint\":{\"supportedTokens\":[{\"pageIdToken\":null}]}}",
                "\"serviceEndpoint\":{\"selectActiveIdentityEndpoint\":{\"supportedTokens\":[{\"pageIdToken\":\"private-marker\"}]}}")) {
            Fixture f = new Fixture();
            f.add(200, "{\"contents\":[{\"accountItemSectionRenderer\":{\"contents\":["
                    + "{\"accountItem\":{\"accountName\":\"Brand\"," + route + "}}]}}]}");
            var failure = assertThrows("Malformed route must be rejected: " + route, YouTubeAuth.Failure.class,
                    () -> f.client.identities(session));
            assertEquals(YouTubeAuth.Problem.INVALID_RESPONSE, failure.problem);
            assertFalse(failure.toString().contains("private-marker"));
            assertNull(failure.getCause());
            assertEquals(Arrays.asList("/tv", "/s/tv/fixture/base.js", "/youtubei/v1/account/accounts_list"), f.paths());
        }
    }

    @Test public void missingIdentityRouteStillAllowsOwner() throws Exception {
        Fixture f = new Fixture();
        f.add(200, "{\"contents\":[{\"accountItemSectionRenderer\":{\"contents\":[{\"accountItem\":{\"accountName\":\"Owner\"}}]}}]}");
        assertEquals(Collections.singletonList(new YouTubeAuth.Identity("Owner", null, null)),
                f.client.identities(new YouTubeAuth.Session("access", "refresh", 99_000)));
    }

    @Test public void malformedHistoryAndRejectedSessionAreNotEmptyHistory() throws Exception {
        Fixture f = new Fixture();
        f.add(200, "{\"contents\":{\"gridRenderer\":{\"items\":\"private-marker\"}}}");
        f.add(200, "{\"contents\":{\"gridRenderer\":{}}}");
        f.add(200, "{\"contents\":{\"unrecognized\":[]}}");
        f.add(200, "{\"contents\":{\"tvSignInRenderer\":{\"text\":\"private-marker\"}}}");
        f.add(302, "{\"access_token\":\"private-marker\"}");
        f.add(200, "{\"contents\":{\"gridRenderer\":{\"items\":[]}}} trailing-private-marker");
        var session = new YouTubeAuth.Session("access", "refresh", 99_000);
        var owner = new YouTubeAuth.Identity("Owner", null, null);
        for (var expected : Arrays.asList(YouTubeAuth.Problem.INVALID_RESPONSE, YouTubeAuth.Problem.INVALID_RESPONSE,
                YouTubeAuth.Problem.INVALID_RESPONSE, YouTubeAuth.Problem.AUTH_REQUIRED, YouTubeAuth.Problem.INVALID_RESPONSE,
                YouTubeAuth.Problem.INVALID_RESPONSE)) {
            var failure = assertThrows(YouTubeAuth.Failure.class, () -> f.client.historyPage(session, owner, null));
            assertEquals(expected, failure.problem);
            assertFalse(failure.toString().contains("private-marker"));
            assertNull(failure.getCause());
        }
        assertEquals(8, f.requests.size());
    }

    @Test public void historyPermissionDenialDoesNotInvalidateAuthorization() throws Exception {
        Fixture f = new Fixture();
        f.add(403, "");
        f.add(403, "{\"error\":{\"status\":\"PERMISSION_DENIED\",\"message\":\"private-marker\"}}");
        f.add(200, "{\"error\":{\"status\":\"PERMISSION_DENIED\",\"message\":\"private-marker\"}}");
        f.add(401, "");
        f.add(403, "{\"error\":{\"status\":\"UNAUTHENTICATED\",\"message\":\"private-marker\"}}");
        f.add(200, "{\"error\":{\"status\":\"UNAUTHENTICATED\",\"message\":\"private-marker\"}}");
        var session = new YouTubeAuth.Session("access", "refresh", 99_000);
        var brand = new YouTubeAuth.Identity("Brand", null, "page-one");
        for (var expected : Arrays.asList(YouTubeAuth.Problem.HISTORY_DENIED, YouTubeAuth.Problem.HISTORY_DENIED,
                YouTubeAuth.Problem.HISTORY_DENIED, YouTubeAuth.Problem.AUTH_REQUIRED,
                YouTubeAuth.Problem.AUTH_REQUIRED, YouTubeAuth.Problem.AUTH_REQUIRED)) {
            var failure = assertThrows(YouTubeAuth.Failure.class, () -> f.client.historyPage(session, brand, null));
            assertEquals(expected, failure.problem);
            assertFalse(failure.toString().contains("private-marker"));
            assertNull(failure.getCause());
        }
        assertEquals(Arrays.asList("/tv", "/s/tv/fixture/base.js", "/youtubei/v1/browse", "/youtubei/v1/browse",
                "/youtubei/v1/browse", "/youtubei/v1/browse", "/youtubei/v1/browse", "/youtubei/v1/browse"), f.paths());
        for (Request request : f.requests.subList(2, f.requests.size())) {
            assertEquals("page-one", request.headers.get("X-Goog-PageId"));
        }
    }

    @Test public void accountAndRefreshDenialsRemainAuthenticationFailures() throws Exception {
        Fixture f = new Fixture();
        f.add(200, "{\"error\":{\"status\":\"PERMISSION_DENIED\",\"message\":\"private-marker\"}}");
        f.add(403, "");
        var session = new YouTubeAuth.Session("access", "refresh", 99_000);
        assertEquals(YouTubeAuth.Problem.AUTH_REQUIRED,
                assertThrows(YouTubeAuth.Failure.class, () -> f.client.identities(session)).problem);
        assertEquals(YouTubeAuth.Problem.AUTH_REQUIRED,
                assertThrows(YouTubeAuth.Failure.class, () -> f.client.refresh("refresh")).problem);
        assertEquals(Arrays.asList("/tv", "/s/tv/fixture/base.js", "/youtubei/v1/account/accounts_list", "/o/oauth2/token"), f.paths());
    }

    @Test public void onlyRefreshHttp400WithInvalidGrantConfirmsRejection() throws Exception {
        Fixture f = new Fixture();
        for (int status : new int[] {401, 403, 200, 400}) f.add(status, "{\"error\":\"invalid_grant\"}");
        for (int i = 0; i < 4; i++) {
            var failure = assertThrows(YouTubeAuth.Failure.class, () -> f.client.refresh("refresh-fixture"));
            assertEquals(i == 3 ? YouTubeAuth.Problem.REFRESH_GRANT_REJECTED : YouTubeAuth.Problem.AUTH_REQUIRED,
                    failure.problem);
        }
    }

    @Test public void providerDenialAndIoAreSanitized() throws Exception {
        Fixture f = new Fixture();
        f.add(200, DEVICE);
        f.add(400, "{\"error\":\"access_denied\",\"error_description\":\"private-marker\"}");
        var auth = f.client.begin("device-id");
        var denied = assertThrows(YouTubeAuth.Failure.class, () -> f.client.complete(auth));
        assertEquals(YouTubeAuth.Problem.DECLINED, denied.problem);
        assertFalse(denied.toString().contains("private-marker"));
        var io = assertThrows(YouTubeAuth.Failure.class, () -> f.client.refresh("refresh-fixture"));
        assertEquals(YouTubeAuth.Problem.NETWORK, io.problem);
        assertNull(io.getCause());
    }

    private record Request(URI uri, Map<String, String> headers, String body) {
        JSONObject json() throws Exception { return new JSONObject(body); }
        @Override public String toString() { return "Request[redacted]"; }
    }

    private static final class Fixture {
        final ArrayDeque<TvYouTubeAuth.Reply> replies = new ArrayDeque<>();
        final List<Request> requests = new ArrayList<>();
        final List<Long> waits = new ArrayList<>();
        final TvYouTubeAuth client;
        long now = 1_000;
        boolean interruptDelay;
        IOException missingReply = new IOException("private-marker");

        int timeOutOnRequest = -1;

        Fixture() {
            add(200, "<script id=\"base-js\" src=\"/s/tv/fixture/base.js\"></script>\"INNERTUBE_CLIENT_VERSION\":\"7.123.0\",\"visitorData\":\"visitor-fixture\"");
            add(200, "clientId:\"fixture.apps.googleusercontent.com\",key:\"syntheticSecret\"");
            client = new TvYouTubeAuth((uri, headers, body, limit) -> {
                assertEquals("https", uri.getScheme());
                assertEquals("www.youtube.com", uri.getHost());
                assertTrue(headers.get("User-Agent").contains("Cobalt/"));
                assertTrue(limit > 0);
                requests.add(new Request(uri, headers, body));
                if (requests.size() == timeOutOnRequest) {
                    now += 2_000;
                    throw new java.net.SocketTimeoutException("private-marker");
                }
                if (replies.isEmpty()) throw missingReply;
                return replies.removeFirst();
            }, () -> now, millis -> {
                if (interruptDelay) throw new InterruptedException();
                waits.add(millis);
                now += millis;
            });
        }

        void add(int status, String body) { replies.add(new TvYouTubeAuth.Reply(status, body)); }
        List<String> paths() {
            List<String> paths = new ArrayList<>();
            for (Request request : requests) paths.add(request.uri.getPath());
            return paths;
        }
    }
}
