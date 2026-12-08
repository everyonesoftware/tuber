package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import java.util.Collections;
import java.util.EnumSet;
import java.util.Set;
import org.junit.Test;

public final class SponsorBlockTest {
    private static final String ID = "dQw4w9WgXcQ";
    private static final Set<SponsorBlock.Category> SPONSOR = Collections.singleton(SponsorBlock.Category.SPONSOR);

    @Test public void lookupUsesOnlyFourHashCharactersAndSkipActions() {
        var request = SponsorBlock.request(ID, EnumSet.of(SponsorBlock.Category.SPONSOR, SponsorBlock.Category.INTRO));
        var url = request.url();
        assertEquals("https", url.scheme());
        assertEquals("sponsor.ajay.app", url.host());
        assertEquals("/api/skipSegments/5f6b", url.encodedPath());
        assertEquals("[\"skip\"]", url.queryParameter("actionTypes"));
        assertEquals("[\"sponsor\",\"intro\"]", url.queryParameter("categories"));
        assertFalse(url.toString().contains(ID));
        assertEquals("GET", request.method());
        assertEquals(0, request.headers().size());
        assertNull(SponsorBlock.request(ID + "/", SPONSOR));
        assertNull(SponsorBlock.request(ID, Collections.emptySet()));
        var http = SponsorBlock.http();
        assertFalse(http.followRedirects());
        assertFalse(http.followSslRedirects());
        assertFalse(http.retryOnConnectionFailure());
        assertSame(okhttp3.CookieJar.NO_COOKIES, http.cookieJar());
        assertSame(okhttp3.Authenticator.NONE, http.authenticator());
    }

    @Test public void acceptsOnlyExactVideoSkipWithFiniteTypedBounds() throws Exception {
        String body = "[{\"videoID\":\"D" + ID.substring(1) + "\",\"segments\":[" + row("skip", "sponsor", "0, 9", "20") + "]},"
                + "{\"videoID\":\"" + ID + "\",\"segments\":["
                + row("skip", "sponsor", "1, 2", "20") + ","
                + row("mute", "sponsor", "3, 4", "20") + ","
                + row("skip", "unknown", "3, 4", "20") + ","
                + row("skip", "sponsor", "\"3\", 4", "20") + ","
                + row("skip", "sponsor", "3, 1e999", "20") + ","
                + row("skip", "sponsor", "-1, 4", "20") + ","
                + row("skip", "sponsor", "3, 3", "20") + ","
                + row("skip", "sponsor", "3, 21", "20") + ","
                + row("skip", "sponsor", "3, 4", "60") + "]}]";
        var segments = SponsorBlock.parse(body, ID, SPONSOR);
        var usable = segments.stream().filter(segment -> segment.matchesDuration(20_000)).collect(java.util.stream.Collectors.toList());
        assertEquals(1, usable.size());
        assertEquals(1000, usable.get(0).startMs());
        assertEquals(2000, usable.get(0).endMs());
    }

    @Test public void rejectsConflictingVideoIdsEvenWhenLastOneMatches() {
        String body = "[{\"videoID\":\"AAAAAAAAAAA\",\"video\\u0049D\":\"" + ID + "\",\"segments\":["
                + row("skip", "sponsor", "1, 2", "20") + "]}]";
        assertThrows(org.json.JSONException.class, () -> SponsorBlock.parse(body, ID, SPONSOR));
    }

    @Test public void rejectsDuplicateFieldsInNestedObjects() {
        String body = "[{\"videoID\":\"" + ID + "\",\"segments\":["
                + row("skip", "sponsor", "1, 2", "20").replace("\"category\"", "\"category\":null,\"category\"") + "]}]";
        assertThrows(org.json.JSONException.class, () -> SponsorBlock.parse(body, ID, SPONSOR));
    }

    @Test public void stillRejectsOverBudgetEnabledRows() throws Exception {
        String rows = String.join(",", Collections.nCopies(128, row("skip", "sponsor", "1, 2", "20")));
        String start = "[{\"videoID\":\"" + ID + "\",\"segments\":[";
        assertEquals(1, SponsorBlock.parse(start + rows + "]}]", ID, SPONSOR).size());
        assertTrue(SponsorBlock.parse(start + rows + "," + row("skip", "sponsor", "3, 4", "20") + "]}]", ID, SPONSOR).isEmpty());
    }

    private static String row(String action, String category, String times, String duration) {
        return "{\"actionType\":\"" + action + "\",\"category\":\"" + category + "\",\"segment\":[" + times
                + "],\"videoDuration\":" + duration + "}";
    }
}
