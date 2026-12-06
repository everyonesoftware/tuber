package com.everyonesoftware.yourtube;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertNull;

import androidx.test.platform.app.InstrumentationRegistry;
import java.time.LocalDate;
import org.junit.Test;

public final class VideoPublicationTest {
    private static final String ID = "01234567890";
    private static final String LINK = "<link rel=\"canonical\" href=\"https://www.youtube.com/watch?v=" + ID + "\">";
    private static final String DATE = "<meta itemprop=\"datePublished\" content=\"2026-12-05T23:40:00-08:00\">";

    @Test public void readsCalendarDateAtTheProviderOffset() {
        assertEquals(LocalDate.of(2026, 12, 5), VideoPublicationDates.readDate("<head>" + DATE + LINK + "</head>", ID));
    }

    @Test public void acceptsReorderedAttributesAndRejectsAConflictingReorderedDate() {
        String reordered = "<META CONTENT='2026-12-04' itemprop=datePublished>";
        assertEquals(LocalDate.of(2026, 12, 4), VideoPublicationDates.readDate("<head>" + LINK + reordered + "</head>", ID));
        assertNull(VideoPublicationDates.readDate("<head>" + LINK + DATE + reordered + "</head>", ID));
    }

    @Test(timeout = 2000) public void rejectsLargeUnterminatedTagsWithoutRescanning() {
        var html = new StringBuilder("<head>");
        for (int i = 0; i < 100000; i++) html.append("<meta x='");
        assertNull(VideoPublicationDates.readDate(html.toString(), ID));
    }

    @Test public void requiresOneDateInHeadAndOneMatchingCanonicalLink() {
        for (String markup : new String[]{
                LINK + "<script>" + DATE + "</script>", LINK + "<!--" + DATE + "-->",
                LINK + "<template>" + DATE + "</template>", LINK + "</head><body>" + DATE,
                LINK + DATE.replace("<meta ", "<meta! "),
                "<script></script!>" + LINK + DATE + "</script>",
                LINK + DATE + DATE, LINK + LINK + DATE, DATE,
                LINK.replace(ID, "abcdefghijk") + DATE, LINK + DATE.replace("12-05", "02-30"),
                LINK + DATE.replace("datePublished", "uploadDate")
        }) assertNull(VideoPublicationDates.readDate("<head>" + markup + "</head>", ID));
    }

    @Test public void formatsRelativeAgesFromAConsistentCalendarDay() {
        var context = InstrumentationRegistry.getInstrumentation().getTargetContext();
        LocalDate today = LocalDate.of(2026, 12, 6);
        assertEquals("Today", VideoPublication.format(context, today, today));
        assertEquals("1 day ago", VideoPublication.format(context, today.minusDays(1), today));
        assertEquals("1 week ago", VideoPublication.format(context, today.minusWeeks(1), today));
        assertEquals("3 months ago", VideoPublication.format(context, today.minusMonths(3), today));
        assertEquals("2 years ago", VideoPublication.format(context, today.minusYears(2), today));
        assertNull(VideoPublication.format(context, today.plusDays(1), today));
    }
}
