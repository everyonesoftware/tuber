package com.everyonesoftware.yourtube;

import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.List;

/** In-memory snapshot for a single identity's History visit. */
final class HistoryPages {
    private static final int CARD_LIMIT = 250;
    private static final int PAGE_LIMIT = 12;
    private final HashSet<String> consumed = new HashSet<>();
    private List<YouTubeAuth.Video> videos;
    private String next;
    private String target;
    private boolean limited;

    void accept(String cursor, YouTubeAuth.HistoryPage result) {
        if (cursor == null) clear();
        else if (!cursor.equals(next) || !consumed.add(cursor)) return;
        var merged = videos == null ? new ArrayList<YouTubeAuth.Video>() : new ArrayList<>(videos);
        var ids = new HashSet<String>();
        for (var video : merged) ids.add(video.videoId());
        for (var video : result.videos()) {
            if (!ids.add(video.videoId())) continue;
            if (merged.size() >= CARD_LIMIT) { limited = true; break; }
            merged.add(video);
        }
        videos = Collections.unmodifiableList(merged);
        next = result.next();
        target = result.target();
        if (consumed.contains(next)) next = null;
        if (next != null && (videos.size() >= CARD_LIMIT || consumed.size() + 1 >= PAGE_LIMIT)) limited = true;
        if (limited) next = null;
    }

    List<YouTubeAuth.Video> videos() { return videos; }
    String next() { return next; }
    String target() { return target; }
    boolean limited() { return limited; }

    void clear() {
        consumed.clear();
        videos = null;
        next = null;
        target = null;
        limited = false;
    }
}
