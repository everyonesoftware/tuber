package com.everyonesoftware.yourtube;

import java.net.URI;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Pattern;

final class HistoryResults {
    private static final Pattern VIDEO_ID = Pattern.compile("[A-Za-z0-9_-]{11}");
    private HistoryResults() { }

    static List<YouTubeAuth.Video> filter(List<YouTubeAuth.Video> history, String query) {
        String needle = query.trim();
        if (needle.isEmpty()) return history;
        List<YouTubeAuth.Video> matches = new ArrayList<>();
        for (var video : history) {
            if (matches(video.title(), needle) || matches(video.channel(), needle)) matches.add(video);
        }
        return matches;
    }

    private static boolean matches(String text, String needle) {
        if (text == null) return false;
        for (int i = 0; i <= text.length() - needle.length(); i++) {
            if (text.regionMatches(true, i, needle, 0, needle.length())) return true;
        }
        return false;
    }

    static boolean isVideoId(String videoId) { return videoId != null && VIDEO_ID.matcher(videoId).matches(); }

    static URI watchUri(String videoId) {
        return isVideoId(videoId) ? URI.create("https://www.youtube.com/watch?v=" + videoId) : null;
    }
}
