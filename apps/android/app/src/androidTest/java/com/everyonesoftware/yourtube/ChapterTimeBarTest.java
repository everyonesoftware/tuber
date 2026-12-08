package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.view.View;
import androidx.media3.common.util.UnstableApi;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import androidx.test.platform.app.InstrumentationRegistry;
import java.util.Arrays;
import java.util.Collections;
import java.util.concurrent.ExecutionException;
import java.util.concurrent.FutureTask;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
@UnstableApi
public final class ChapterTimeBarTest {
    @Test public void marksRecolorTheNativeTrackWithoutAddingASecondBar() throws Throwable {
        verifyOnMainThread(false);
    }

    @Test public void marksRecolorChapterSurfacesWithoutFillingTheGaps() throws Throwable {
        verifyOnMainThread(true);
    }

    @Test public void firstMarkWinsOnBothSidesOfAnOverlappedChapterBoundary() throws Throwable {
        onMainThread(() -> assertOverlapPrecedence(true));
    }

    @Test public void firstMarkWinsOnTheContinuousNativeTrack() throws Throwable {
        onMainThread(() -> assertOverlapPrecedence(false));
    }

    private static void verifyOnMainThread(boolean chapters) throws Throwable {
        onMainThread(() -> assertInlineMarks(chapters));
    }

    private static void onMainThread(Runnable assertion) throws Throwable {
        var task = new FutureTask<Void>(assertion, null);
        InstrumentationRegistry.getInstrumentation().runOnMainSync(task);
        try { task.get(); }
        catch (ExecutionException failure) { throw failure.getCause(); }
    }

    private static void assertInlineMarks(boolean chapters) {
        var bar = new ChapterTimeBar(InstrumentationRegistry.getInstrumentation().getTargetContext());
        // An odd height exercises the native integer track origin.
        int width = 400, height = 101, center = height / 2;
        bar.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(height, View.MeasureSpec.EXACTLY));
        bar.layout(0, 0, width, height);
        bar.palette(0xffeebbee, 0xff4a5054);
        bar.setDuration(10000);
        bar.setPosition(3800);
        bar.setBufferedPosition(7200);
        if (chapters) bar.chapters(Arrays.asList(new VideoChapters.Chapter(0, "Start"),
                new VideoChapters.Chapter(5, "Middle"), new VideoChapters.Chapter(9, "End")));
        Bitmap original = draw(bar);
        bar.sponsorSegments(Arrays.asList(
                new SponsorBlock.Segment(SponsorBlock.Category.SPONSOR, 1000, 2800, 10000),
                new SponsorBlock.Segment(SponsorBlock.Category.INTRO, 3500, 7000, 10000)));
        Bitmap marked = draw(bar);
        int sponsor = marked.getPixel(80, center), intro = marked.getPixel(240, center);
        assertNotEquals("Sponsor must color the existing played track", original.getPixel(80, center), sponsor);
        assertNotEquals("Intro must color the existing unplayed/buffered track", original.getPixel(240, center), intro);
        assertNotEquals("Different categories must not share one color", sponsor, intro);
        assertEquals("Native thumb stays in front of the mark", original.getPixel(154, center), marked.getPixel(154, center));
        assertEquals("Unmarked track is unchanged", original.getPixel(302, center), marked.getPixel(302, center));
        if (chapters) {
            int gap = original.getPixel(200, center);
            assertTrue("The chapter gap is open apart from antialiasing", Color.alpha(gap) < 32);
            assertEquals("A mark crossing a chapter boundary must not fill its gap", gap, marked.getPixel(200, center));
        }
        for (int x : new int[]{80, 240}) for (int y = 0; y < height; y++) {
            if (original.getPixel(x, y) == 0) assertEquals("No separate timeline stripe", 0, marked.getPixel(x, y));
        }
        bar.sponsorSegments(Collections.emptyList());
        assertTrue("Clearing marks restores the original rendering", original.sameAs(draw(bar)));
    }

    private static void assertOverlapPrecedence(boolean chapters) {
        var bar = new ChapterTimeBar(InstrumentationRegistry.getInstrumentation().getTargetContext());
        bar.measure(View.MeasureSpec.makeMeasureSpec(400, View.MeasureSpec.EXACTLY),
                View.MeasureSpec.makeMeasureSpec(101, View.MeasureSpec.EXACTLY));
        bar.layout(0, 0, 400, 101);
        bar.palette(0xffeebbee, 0xff4a5054);
        bar.setDuration(10000);
        if (chapters) bar.chapters(Arrays.asList(new VideoChapters.Chapter(0, "Start"),
                new VideoChapters.Chapter(5, "Middle"), new VideoChapters.Chapter(9, "End")));
        var first = new SponsorBlock.Segment(SponsorBlock.Category.SPONSOR, 1000, 6500, 10000);
        var later = new SponsorBlock.Segment(SponsorBlock.Category.INTRO, 3500, 8500, 10000);
        bar.sponsorSegments(Collections.singletonList(first));
        Bitmap firstOnly = draw(bar);
        bar.sponsorSegments(Collections.singletonList(later));
        Bitmap laterOnly = draw(bar);
        bar.sponsorSegments(Arrays.asList(first, later));
        Bitmap overlap = draw(bar);
        for (int x : new int[]{175, 222}) {
            assertNotEquals("Fixture must put both category colors at x=" + x,
                    firstOnly.getPixel(x, 50), laterOnly.getPixel(x, 50));
            assertEquals("First eligible mark must win at x=" + x,
                    firstOnly.getPixel(x, 50), overlap.getPixel(x, 50));
        }
        assertEquals("Non-overlapping tail still uses the later category", laterOnly.getPixel(291, 50), overlap.getPixel(291, 50));
    }

    private static Bitmap draw(View view) {
        Bitmap image = Bitmap.createBitmap(view.getWidth(), view.getHeight(), Bitmap.Config.ARGB_8888);
        view.draw(new Canvas(image));
        return image;
    }
}