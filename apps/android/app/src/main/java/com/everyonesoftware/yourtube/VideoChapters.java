package com.everyonesoftware.yourtube;

import java.util.ArrayList;
import java.util.Collections;
import java.util.List;

/** Bounded creator-chapter parser; follows the Windows VideoChapters description rules. */
final class VideoChapters {
    private static final int MAX_DESCRIPTION_LENGTH = 65_536;
    private static final int MAX_TITLE_LENGTH = 256;
    private static final int MAX_CHAPTERS = 256;
    private static final int MIN_CHAPTER_SECONDS = 10;

    record Chapter(long startSeconds, String title) {
        long startMs() { return startSeconds * 1000; }
    }

    /** Returns the single valid consecutive timestamp block, or an empty list. */
    static List<Chapter> parse(String description, long durationSeconds) {
        if (description == null || description.isEmpty() || description.length() > MAX_DESCRIPTION_LENGTH
                || durationSeconds < 3 * MIN_CHAPTER_SECONDS) return Collections.emptyList();

        long latestStart = durationSeconds - MIN_CHAPTER_SECONDS;
        List<Chapter> result = Collections.emptyList();
        var block = new ArrayList<Chapter>();
        boolean invalid = false;
        boolean corrections = false;
        for (int next = 0; next < description.length();) {
            int end = next;
            while (end < description.length() && !isLineBreak(description.charAt(end))) end++;
            String line = trim(description, next, end);
            next = end + 1;
            if (next < description.length() && description.charAt(end) == '\r' && description.charAt(next) == '\n') next++;

            int firstColon = 0;
            while (firstColon < line.length() && isDigit(line.charAt(firstColon))) firstColon++;
            if (firstColon > 0 && firstColon < line.length() && line.charAt(firstColon) == ':') {
                if (corrections || invalid) continue;
                var chapter = block.size() == MAX_CHAPTERS ? null : readChapter(line, firstColon);
                // A malformed row poisons its block; do not accept a partial list.
                if (chapter == null || chapter.startSeconds() > latestStart || (block.isEmpty()
                        ? chapter.startSeconds() != 0
                        : chapter.startSeconds() - block.get(block.size() - 1).startSeconds() < MIN_CHAPTER_SECONDS)) {
                    invalid = true;
                } else block.add(chapter);
                continue;
            }

            if (!invalid && block.size() >= 3) {
                if (!result.isEmpty()) return Collections.emptyList();
                result = Collections.unmodifiableList(new ArrayList<>(block));
            }
            block.clear();
            invalid = false;
            if (!line.isEmpty()) {
                corrections = asciiEqualsIgnoreCase(line, "correction:") || asciiEqualsIgnoreCase(line, "corrections:");
            }
        }
        if (!invalid && block.size() >= 3) {
            return result.isEmpty() ? Collections.unmodifiableList(block) : Collections.emptyList();
        }
        return result;
    }

    /** Finds the latest start at or before a finite playback position. */
    static Chapter at(List<Chapter> chapters, double seconds) {
        if (!Double.isFinite(seconds) || seconds < 0) return null;
        int low = 0, high = chapters.size();
        while (low < high) {
            int middle = low + (high - low) / 2;
            if (chapters.get(middle).startSeconds() <= seconds) low = middle + 1;
            else high = middle;
        }
        return low == 0 ? null : chapters.get(low - 1);
    }

    private static Chapter readChapter(String line, int firstColon) {
        long leading = 0;
        for (int i = 0; i < firstColon; i++) {
            leading = leading * 10 + line.charAt(i) - '0';
            if (leading > Integer.MAX_VALUE) return null;
        }
        int start = firstColon + 1;
        int part = clockPart(line, start);
        if (part < 0) return null;
        long seconds = leading * 60 + part;
        start += 2;
        if (start < line.length() && line.charAt(start) == ':') {
            part = clockPart(line, start + 1);
            if (part < 0) return null;
            seconds = seconds * 60 + part;
            start += 3;
        }
        if (start >= line.length() || (!isWhitespace(line.charAt(start)) && !isTitleSeparator(line.charAt(start)))) return null;
        while (start < line.length() && isWhitespace(line.charAt(start))) start++;
        if (start < line.length() && isTitleSeparator(line.charAt(start))) start++;
        while (start < line.length() && isWhitespace(line.charAt(start))) start++;
        int titleLength = line.length() - start;
        return titleLength > 0 && titleLength <= MAX_TITLE_LENGTH ? new Chapter(seconds, line.substring(start)) : null;
    }

    private static int clockPart(String line, int start) {
        if (start + 1 >= line.length()) return -1;
        char tens = line.charAt(start), ones = line.charAt(start + 1);
        return tens >= '0' && tens <= '5' && isDigit(ones) ? (tens - '0') * 10 + ones - '0' : -1;
    }

    private static String trim(String text, int start, int end) {
        while (start < end && isWhitespace(text.charAt(start))) start++;
        while (start < end && isWhitespace(text.charAt(end - 1))) end--;
        return text.substring(start, end);
    }

    private static boolean isWhitespace(char c) {
        return (c >= '\t' && c <= '\r') || c == '\u0085' || Character.isSpaceChar(c);
    }

    private static boolean isLineBreak(char c) {
        return c == '\n' || c == '\r' || c == '\f' || c == '\u0085' || c == '\u2028' || c == '\u2029';
    }

    private static boolean isDigit(char c) { return c >= '0' && c <= '9'; }

    private static boolean isTitleSeparator(char c) { return c == '-' || c == '–' || c == '—' || c == '|'; }

    private static boolean asciiEqualsIgnoreCase(String value, String lowercase) {
        if (value.length() != lowercase.length()) return false;
        for (int i = 0; i < value.length(); i++) {
            char c = value.charAt(i);
            if ((c >= 'A' && c <= 'Z' ? c + ('a' - 'A') : c) != lowercase.charAt(i)) return false;
        }
        return true;
    }

    private VideoChapters() {}
}