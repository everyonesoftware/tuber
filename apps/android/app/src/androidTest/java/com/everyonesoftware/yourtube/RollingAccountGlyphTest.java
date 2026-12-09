package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import androidx.test.ext.junit.runners.AndroidJUnit4;
import org.junit.Test;
import org.junit.runner.RunWith;

@RunWith(AndroidJUnit4.class)
public final class RollingAccountGlyphTest {
    private static final int ACCENT = 0xffc8df9f;
    private static final int BACKGROUND = 0xff22291f;

    @Test public void eachShapeRollsUpAndRepeatsWithAStaticReducedMotionFrame() {
        for (boolean bookmark : new boolean[]{false, true}) {
            var glyph = new RollingAccountGlyph(bookmark);
            glyph.setBounds(0, 0, 96, 96);
            glyph.setState(Color.WHITE, ACCENT, BACKGROUND, false, true);
            Bitmap start = frame(glyph, 0, true);
            Bitmap shifted = frame(glyph, 200, true);
            int first = firstAccentRow(start), after = firstAccentRow(shifted);
            assertTrue(first >= 0 && after >= 0);
            assertTrue("Stripe must move up within the outline", after < first);
            assertTrue("Pending frame repeats after 800 ms", start.sameAs(frame(glyph, 800, true)));
            assertTrue("Reduced motion retains the initial stripe", start.sameAs(frame(glyph, 200, false)));
            assertEquals(Color.TRANSPARENT, start.getPixel(1, first));
            glyph.setState(Color.WHITE, ACCENT, BACKGROUND, true, false);
            assertFalse(start.sameAs(frame(glyph, 0, true)));
            assertTrue(frame(glyph, 0, true).sameAs(frame(glyph, 200, true)));
        }
    }

    private static Bitmap frame(RollingAccountGlyph glyph, long time, boolean animate) {
        var bitmap = Bitmap.createBitmap(96, 96, Bitmap.Config.ARGB_8888);
        glyph.drawFrame(new Canvas(bitmap), time, animate);
        return bitmap;
    }

    private static int firstAccentRow(Bitmap bitmap) {
        for (int y = 0; y < bitmap.getHeight(); y++)
            for (int x = 0; x < bitmap.getWidth(); x++)
                if (bitmap.getPixel(x, y) == ACCENT) return y;
        return -1;
    }
}
