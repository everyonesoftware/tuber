package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import java.util.Arrays;
import java.util.Collections;
import java.util.Locale;
import org.junit.Test;

public final class VideoChaptersTest {
    private static final String VALID = "0:00 Intro\n0:10 Middle\n0:20 End";

    @Test public void parsesOneCreatorBlockInDescriptionOrder() {
        var chapters = VideoChapters.parse("Preview at 2:15.\r\n\r\nChapters:\r\n"
                + "  0:00 - Intro  \r\n0:10|The build\r\n01:00:00\tフィナーレ\rThanks!", 3610);
        assertEquals(Arrays.asList(new VideoChapters.Chapter(0, "Intro"),
                new VideoChapters.Chapter(10, "The build"), new VideoChapters.Chapter(3600, "フィナーレ")), chapters);
        assertThrows(UnsupportedOperationException.class, chapters::clear);
    }

    @Test public void rejectsMissingInvalidAndAmbiguousLists() {
        for (String description : new String[] {null, "", "0:00 Intro\n0:10 Middle",
                "0:01 Intro\n0:11 Middle\n0:21 End", "0:00 Intro\n0:09 Middle\n0:20 End",
                "0:00 Intro\n0:20 Middle\n0:10 Earlier\n0:30 End",
                "0:00 Intro\n0:10 Middle\n0:10 Duplicate\n0:20 End",
                "0:00 Intro\n0:10 Middle\n0:31 Short final", "0:00 Intro\n0:10 Middle\n0:40 At end",
                "0:00 Intro\n0:10 Middle\n0:50 Beyond end", "0:00 Intro\nSome prose\n0:10 Middle\n0:20 End",
                "Time 0:00 Intro\nTime 0:10 Middle\nTime 0:20 End", VALID + "\n\n" + VALID}) {
            assertTrue(VideoChapters.parse(description, 40).isEmpty());
        }
        for (String row : new String[] {"0:10", "0:10  ", "0:10 – ", "0:1 Bad width", "0:60 Bad second",
                "0:60:00 Bad minute", "999999999999999999999:10 Overflow", "0:10.5 Fraction", "0:10No separator"}) {
            assertTrue(VideoChapters.parse("0:00 Intro\n" + row + "\n0:20 Middle\n0:30 End", 40).isEmpty());
        }
    }

    @Test public void correctionHeadingsAreNotChapterBlocks() {
        assertTrue(VideoChapters.parse("cOrReCtIoNs:\n\n" + VALID, 30).isEmpty());
        var expected = VideoChapters.parse(VALID, 30);
        assertEquals(3, expected.size());
        assertEquals(expected, VideoChapters.parse("Correction:\r" + VALID + "\r\rChapters:\r" + VALID, 30));
        assertEquals(expected, VideoChapters.parse("Correctıon:\n" + VALID, 30));
    }

    @Test public void recognizesTheSameUnicodeLineBreaksAndWhitespaceAsWindows() {
        var expected = VideoChapters.parse(VALID, 30);
        assertEquals(3, expected.size());
        for (char lineBreak : new char[] {'\f', '\u0085', '\u2028', '\u2029'}) {
            assertEquals(expected, VideoChapters.parse(VALID.replace('\n', lineBreak), 30));
        }
        assertEquals(expected, VideoChapters.parse("\u00a00:00\u00a0Intro\n0:10 Middle\n0:20 End\u00a0", 30));
    }

    @Test public void requiresTenSecondsOfFinalSpan() {
        assertEquals(3, VideoChapters.parse(VALID, 30).size());
        assertTrue(VideoChapters.parse(VALID, 29).isEmpty());
        assertTrue(VideoChapters.parse(VALID, 0).isEmpty());
        assertTrue(VideoChapters.parse(VALID, -1).isEmpty());
    }

    @Test public void rejectsOversizedDataWithoutClipping() {
        var rows = new StringBuilder();
        for (int i = 0; i < 256; i++) {
            if (i > 0) rows.append('\n');
            rows.append(String.format(Locale.ROOT, "%d:%02d Title", i / 6, (i % 6) * 10));
        }
        assertEquals(256, VideoChapters.parse(rows.toString(), 3600).size());
        assertTrue(VideoChapters.parse(rows + "\n42:40 Overflow", 3600).isEmpty());
        assertEquals(3, VideoChapters.parse(VALID + "\n\n" + padding(65536 - VALID.length() - 2), 30).size());
        assertTrue(VideoChapters.parse(VALID + "\n\n" + padding(65536 - VALID.length() - 1), 30).isEmpty());
        assertEquals(3, VideoChapters.parse(VALID + padding(253), 30).size());
        assertTrue(VideoChapters.parse(VALID + padding(254), 30).isEmpty());
    }

    @Test public void usesTheLatestStartAtOrBeforePlaybackPosition() {
        var chapters = Arrays.asList(new VideoChapters.Chapter(0, "Intro"),
                new VideoChapters.Chapter(10, "Middle"), new VideoChapters.Chapter(20, "End"));
        assertSame(chapters.get(0), VideoChapters.at(chapters, 0));
        assertSame(chapters.get(0), VideoChapters.at(chapters, 9.999));
        assertSame(chapters.get(1), VideoChapters.at(chapters, 10));
        assertSame(chapters.get(1), VideoChapters.at(chapters, 19.999));
        assertSame(chapters.get(2), VideoChapters.at(chapters, 20));
        assertSame(chapters.get(2), VideoChapters.at(chapters, 100));
        for (double invalid : new double[] {-1, Double.NaN, Double.NEGATIVE_INFINITY, Double.POSITIVE_INFINITY}) {
            assertNull(VideoChapters.at(chapters, invalid));
        }
        assertNull(VideoChapters.at(Collections.emptyList(), 0));
        assertNull(VideoChapters.at(Collections.singletonList(new VideoChapters.Chapter(10, "Later")), 9));
    }

    private static String padding(int length) { return new String(new char[length]).replace('\0', 'x'); }
}