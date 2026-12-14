package com.everyonesoftware.yourtube;

import android.content.Context;
import androidx.media3.common.Player;
import com.everyonesoftware.tuber.tv.R;
import java.util.List;
import java.util.Locale;

/** Projects the current playback attempt's parsed creator chapters into the remote chooser. */
final class TvPlaybackChapters {
    static boolean canChoose(Player player, List<VideoChapters.Chapter> chapters) {
        return !chapters.isEmpty() && player.isCommandAvailable(Player.COMMAND_SEEK_IN_CURRENT_MEDIA_ITEM)
                && chapters.get(chapters.size() - 1).startMs() < player.getDuration();
    }

    static String[] labels(Context context, List<VideoChapters.Chapter> chapters) {
        var labels = new String[chapters.size()];
        for (int i = 0; i < labels.length; i++) {
            var chapter = chapters.get(i);
            labels[i] = context.getString(R.string.tv_playback_chapter_choice, formatTime(chapter.startSeconds()),
                    chapter.title());
        }
        return labels;
    }

    static int currentIndex(Player player, List<VideoChapters.Chapter> chapters) {
        return chapters.indexOf(VideoChapters.at(chapters, player.getCurrentPosition() / 1000.0));
    }

    private static String formatTime(long seconds) {
        return seconds >= 3600
                ? String.format(Locale.getDefault(), "%d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
                : String.format(Locale.getDefault(), "%d:%02d", seconds / 60, seconds % 60);
    }

    private TvPlaybackChapters() {}
}
