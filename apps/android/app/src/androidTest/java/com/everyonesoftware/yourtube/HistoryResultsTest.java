package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import java.net.URI;
import java.util.Arrays;
import java.util.Collections;
import org.junit.Test;

public final class HistoryResultsTest {
    @Test public void filtersLoadedTitlesAndChannelsWithoutReplacingCards() {
        var title = new YouTubeAuth.Video("01234567890", "STUDIO tour", null, 62);
        var channel = new YouTubeAuth.Video("abcdefghijk", "New video", "The Studio", 20);
        var other = new YouTubeAuth.Video("lmnopqrstuv", "Other video", "Another channel", null);
        var history = Arrays.asList(title, channel, other);

        var matches = HistoryResults.filter(history, "  studio  ");
        assertEquals(Arrays.asList(title, channel), matches);
        assertSame(title, matches.get(0));
        assertSame(channel, matches.get(1));
        assertEquals(Collections.emptyList(), HistoryResults.filter(history, "missing"));
        assertEquals(history, HistoryResults.filter(history, " "));
    }

    @Test public void matchesGreekSigmaRegardlessOfItsPositionOrCase() {
        var video = new YouTubeAuth.Video("01234567890", "ΟΣ", null, null);
        var history = Collections.singletonList(video);
        for (String query : new String[] {"Σ", "σ", "ς"}) {
            assertEquals(history, HistoryResults.filter(history, query));
        }
    }

    @Test public void buildsOnlyCanonicalWatchLinksForExactVideoIds() {
        assertEquals(URI.create("https://www.youtube.com/watch?v=01234_-ABcd"), HistoryResults.watchUri("01234_-ABcd"));
        for (String input : new String[] {null, "0123456789", " abcdefghijk", "abcdefghijk&x=1", "abcdefghij/", "https://youtu.be/abcdefghijk"}) {
            assertNull(HistoryResults.watchUri(input));
        }
    }

    @Test public void olderPagesKeepExistingCardInstancesAndStopAtRepeatedCursor() {
        var recent = new YouTubeAuth.Video("01234567890", "Recent", "Studio", 20);
        var older = new YouTubeAuth.Video("abcdefghijk", "Older", "Studio", 35);
        var duplicate = new YouTubeAuth.Video(recent.videoId(), "Replayed", "Studio", 90);
        var pages = new HistoryPages();
        pages.accept(null, new YouTubeAuth.HistoryPage(Collections.singletonList(recent), "first-cursor"));
        assertEquals("first-cursor", pages.next());
        pages.accept(pages.next(), new YouTubeAuth.HistoryPage(Arrays.asList(duplicate, older), "second-cursor"));
        assertEquals(Arrays.asList(recent, older), pages.videos());
        assertSame(recent, pages.videos().get(0));
        pages.accept(pages.next(), new YouTubeAuth.HistoryPage(Collections.emptyList(), "first-cursor"));
        assertEquals(Arrays.asList(recent, older), pages.videos());
        assertNull(pages.next());

        pages.accept(null, new YouTubeAuth.HistoryPage(Collections.singletonList(older), "first-cursor"));
        assertEquals(Collections.singletonList(older), pages.videos());
        assertEquals("first-cursor", pages.next());
        pages.clear();
        assertNull(pages.videos());
        assertNull(pages.next());
    }

    @Test public void emptyIntermediatePagesStillAdvanceUntilThePageLimit() {
        var pages = new HistoryPages();
        for (int i = 0; i < 12; i++) {
            if (i > 0) assertEquals("cursor-" + (i - 1), pages.next());
            pages.accept(pages.next(), new YouTubeAuth.HistoryPage(Collections.emptyList(), "cursor-" + i));
        }
        assertTrue(pages.videos().isEmpty());
        assertTrue(pages.limited());
        assertNull(pages.next());
    }
}
