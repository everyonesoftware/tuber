package com.everyonesoftware.yourtube;

import static org.junit.Assert.*;

import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Rect;
import android.view.View;
import android.view.ViewGroup;
import android.widget.LinearLayout;
import android.widget.TextView;
import com.everyonesoftware.tuber.tv.LivingRoomActivity;
import com.everyonesoftware.tuber.tv.R;
import java.io.File;
import java.io.FileOutputStream;
import java.lang.reflect.InvocationTargetException;
import java.nio.charset.StandardCharsets;
import java.util.List;
import okhttp3.OkHttpClient;
import okhttp3.Protocol;
import okhttp3.Response;
import okhttp3.ResponseBody;

/** Runs the same assertions and draws the same production panel on both runtimes. */
final class HomeLayoutProbe {
    static final String STEM = "tv-home-layout-v1";

    static void withOfflineImages(Runnable probe) {
        var original = VideoThumbnails.httpForTest;
        VideoThumbnails.httpForTest = new OkHttpClient.Builder().addInterceptor(chain -> new Response.Builder()
                .request(chain.request()).protocol(Protocol.HTTP_1_1).code(404).message("Synthetic image")
                .body(ResponseBody.create(new byte[0], null)).build()).build();
        try {
            probe.run();
        } finally {
            VideoThumbnails.httpForTest = original;
        }
    }

    static void run(LivingRoomActivity activity, File output) {
        try {
            var panelField = LivingRoomActivity.class.getDeclaredField("homePanel");
            panelField.setAccessible(true);
            var panel = (TvHomePanel) panelField.get(activity);
            var rootField = TvHomePanel.class.getDeclaredField("root");
            rootField.setAccessible(true);
            var root = (LinearLayout) rootField.get(panel);
            // Feed only the renderer. The pilot does not certify account startup or network delivery.
            assertNull(activity.playbackSelection());
            assertNotNull(root.getParent());
            root.setVisibility(View.VISIBLE);
            var status = TvHomePanel.class.getDeclaredMethod("showStatus", int.class);
            status.setAccessible(true);
            for (int label : new int[] {R.string.recommendations_loading, R.string.recommendations_failed}) {
                status.invoke(panel, label);
                assertNotNull(find(root, activity.getString(label)));
            }
            find(root, activity.getString(R.string.recommendations_failed)).setVisibility(View.GONE);
            var addShelf = TvHomePanel.class.getDeclaredMethod("addShelf", YouTubeAuth.HomeShelf.class);
            addShelf.setAccessible(true);
            addShelf.invoke(panel, new YouTubeAuth.HomeShelf("Recommended", List.of(
                    video("fixture0001", "First recommendation"), video("fixture0002", "Second recommendation"))));
            addShelf.invoke(panel, new YouTubeAuth.HomeShelf("Shorts", List.of(video("fixture0003", "First short"))));
            float density = activity.getResources().getDisplayMetrics().density;
            int width = Math.round(880 * density);
            root.measure(View.MeasureSpec.makeMeasureSpec(width, View.MeasureSpec.EXACTLY),
                    View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            root.layout(0, 0, width, root.getMeasuredHeight());

            var recommended = bounds(root, find(root, "Recommended"));
            var refreshView = find(root, activity.getString(R.string.refresh_recommendations));
            var refresh = bounds(root, refreshView);
            var first = bounds(root, find(root, "First recommendation, Fixture Channel, 2 days ago, 4:32"));
            var second = bounds(root, find(root, "Second recommendation, Fixture Channel, 2 days ago, 4:32"));
            var shorts = bounds(root, find(root, "Shorts"));
            var shortCard = bounds(root, find(root, "First short, Fixture Channel, 2 days ago, 4:32"));
            assertHeader(recommended, refresh);
            int displacement = recommended.bottom - refresh.top;
            refreshView.offsetTopAndBottom(displacement);
            try {
                var displaced = bounds(root, refreshView);
                assertThrows("Moving Refresh below the title must be caught", AssertionError.class,
                        () -> assertHeader(recommended, displaced));
            } finally {
                refreshView.offsetTopAndBottom(-displacement);
            }
            assertEquals(first.top, second.top);
            assertTrue(first.right < second.left);
            assertTrue(recommended.bottom <= first.top && first.bottom <= shorts.top && shorts.bottom <= shortCard.top);
            for (Rect card : List.of(first, second, shortCard)) {
                assertTrue("Card must fit the measured panel", new Rect(0, 0, width, root.getHeight()).contains(card));
                assertEquals(185, Math.round(card.width() / density));
                assertEquals(73, Math.round(card.height() / density));
            }
            assertEquals(10, Math.round((second.left - first.right) / density));
            assertTrue(output.isDirectory() || output.mkdirs());
            String report = "scenario=" + STEM + "\nloading=visible\nerror=visible\n"
                    + "header=beside-refresh\nmutation=rejected\ncards=First recommendation|Second recommendation|First short\n"
                    + "metadata=Fixture Channel, 2 days ago, 4:32\ncardWidthDp=" + Math.round(first.width() / density)
                    + "\ncardHeightDp=" + Math.round(first.height() / density)
                    + "\ncardGapDp=" + Math.round((second.left - first.right) / density) + "\n";
            var image = Bitmap.createBitmap(root.getWidth(), root.getHeight(), Bitmap.Config.ARGB_8888);
            try (var file = new FileOutputStream(new File(output, STEM + ".png"))) {
                var canvas = new Canvas(image);
                canvas.drawColor(0xff182218);
                root.draw(canvas);
                assertTrue("Save rendered panel", image.compress(Bitmap.CompressFormat.PNG, 100, file));
            } finally {
                image.recycle();
            }
            try (var file = new FileOutputStream(new File(output, STEM + ".txt"))) {
                file.write(report.getBytes(StandardCharsets.UTF_8));
            }
        } catch (InvocationTargetException error) {
            throw new AssertionError("Production renderer failed", error.getCause());
        } catch (ReflectiveOperationException | java.io.IOException error) {
            throw new AssertionError("Could not run Home layout probe", error);
        }
    }

    private static void assertHeader(Rect heading, Rect refresh) {
        assertTrue("Refresh must be beside the first shelf heading", refresh.left >= heading.right
                && refresh.top < heading.bottom && heading.top < refresh.bottom);
    }

    private static YouTubeAuth.Video video(String id, String title) {
        return new YouTubeAuth.Video(id, title, "Fixture Channel", null, "2 days ago", null, "4:32");
    }

    private static Rect bounds(ViewGroup root, View view) {
        assertNotNull("Expected visible fixture view", view);
        assertTrue("Expected laid-out view", view.getWidth() > 0 && view.getHeight() > 0);
        var rect = new Rect(0, 0, view.getWidth(), view.getHeight());
        root.offsetDescendantRectToMyCoords(view, rect);
        return rect;
    }

    private static View find(View view, String label) {
        if (view.getVisibility() != View.VISIBLE) return null;
        if (view instanceof TextView text && (label.contentEquals(text.getText())
                || text.getContentDescription() != null && label.contentEquals(text.getContentDescription()))) return view;
        if (view instanceof ViewGroup group) {
            for (int i = 0; i < group.getChildCount(); i++) {
                var match = find(group.getChildAt(i), label);
                if (match != null) return match;
            }
        }
        return null;
    }
}
