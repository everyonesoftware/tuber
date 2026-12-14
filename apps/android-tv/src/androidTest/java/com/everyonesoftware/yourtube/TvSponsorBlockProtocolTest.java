package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import java.util.Collections;
import java.util.EnumSet;
import org.json.JSONException;
import org.junit.Test;

public class TvSponsorBlockProtocolTest {
    private static final String ID = "fixture0001";
    private static final String ROW = "{\"category\":\"sponsor\",\"actionType\":\"skip\","
            + "\"segment\":[1,2],\"videoDuration\":18}";
    private static final String START = "[{\"videoID\":\"" + ID + "\",\"segments\":[";
    private static final String END = "]}]";
    private static final EnumSet<TvSponsorBlock.Category> SPONSOR = EnumSet.of(TvSponsorBlock.Category.SPONSOR);

    @Test public void requestContainsOnlyHashBucketAndEnabledSkipCategories() {
        var request = TvSponsorBlock.request(ID, EnumSet.of(TvSponsorBlock.Category.SPONSOR, TvSponsorBlock.Category.INTRO));
        assertEquals("https", request.url().scheme());
        assertEquals("sponsor.ajay.app", request.url().host());
        assertEquals("/api/skipSegments/2685", request.url().encodedPath());
        assertEquals("[\"sponsor\",\"intro\"]", request.url().queryParameter("categories"));
        assertEquals("[\"skip\"]", request.url().queryParameter("actionTypes"));
        assertEquals(0, request.headers().size());
        assertFalse(request.url().toString().contains(ID));
        assertNull(TvSponsorBlock.request(ID + "/", SPONSOR));
        assertNull(TvSponsorBlock.request(ID, Collections.emptySet()));
        var client = TvSponsorBlock.http();
        assertFalse(client.followRedirects());
        assertFalse(client.followSslRedirects());
        assertFalse(client.retryOnConnectionFailure());
        assertSame(okhttp3.CookieJar.NO_COOKIES, client.cookieJar());
        assertSame(okhttp3.Authenticator.NONE, client.authenticator());
    }

    @Test public void matchesExactVideoAndBoundsOnlyEnabledRows() throws Exception {
        String decoy = START.replace(ID, "fixture0002") + ROW + END;
        assertTrue(TvSponsorBlock.parse(decoy, ID, SPONSOR).isEmpty());
        String disabled = String.join(",", Collections.nCopies(129, ROW.replace("sponsor", "intro")));
        var eligible = TvSponsorBlock.parse(START + disabled + ',' + ROW + END, ID, SPONSOR);
        assertEquals(1, eligible.size());
        var segment = eligible.get(0);
        assertTrue(segment.matchesDuration(18_000));
        assertFalse(segment.matchesDuration(21_000));
        assertFalse(segment.contains(999));
        assertTrue(segment.contains(1000));
        assertFalse(segment.contains(2000));
        String over = String.join(",", Collections.nCopies(129, ROW));
        assertTrue(TvSponsorBlock.parse(START + over + END, ID, SPONSOR).isEmpty());
        var nonfinite = ROW.replace("[1,2]", "[1,1e999]");
        assertTrue(TvSponsorBlock.parse(START + nonfinite + END, ID, SPONSOR).isEmpty());
    }

    @Test public void rejectsDuplicateDecodedKeysEvenWhenFirstValueIsNull() {
        String duplicateVideo = START.replace("\"videoID\"", "\"videoID\":null,\"video\\u0049D\"") + ROW + END;
        assertThrows(JSONException.class, () -> TvSponsorBlock.parse(duplicateVideo, ID, SPONSOR));
        var duplicateCategory = ROW.replace("\"category\"", "\"category\":null,\"category\"");
        assertThrows(JSONException.class, () -> TvSponsorBlock.parse(START + duplicateCategory + END, ID, SPONSOR));
    }
}
