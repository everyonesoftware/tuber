package com.everyonesoftware.yourtube;

import java.util.Locale;

final class TvSeekPreviewState {
    record Target(long positionMs, long durationMs) {
        String time() {
            long seconds = positionMs / 1000;
            long hours = seconds / 3600;
            return hours == 0
                    ? String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60)
                    : String.format(Locale.ROOT, "%d:%02d:%02d", hours, seconds / 60 % 60, seconds % 60);
        }

        int left(int trackStart, int trackEnd, int stageWidth, int cardWidth, int margin) {
            int center = trackStart + (int) Math.round((trackEnd - trackStart) * (positionMs / (double) durationMs));
            return Math.max(margin, Math.min(stageWidth - margin - cardWidth, center - cardWidth / 2));
        }
    }

    private Target current;
    private int activationKey;
    private long activationDownTime;

    Target target(long positionMs, long durationMs) {
        if (durationMs <= 0) { clear(); return null; }
        long clamped = Math.max(0, Math.min(positionMs, durationMs));
        if (current == null || current.positionMs != clamped || current.durationMs != durationMs) {
            current = new Target(clamped, durationMs);
        }
        return current;
    }

    boolean owns(Target target) { return target != null && current == target; }
    void clear() { current = null; }

    boolean activation(int key, long downTime, boolean down, boolean initial, boolean eligible, Runnable activate) {
        if (activationKey == key && activationDownTime == downTime) {
            if (!down) activationKey = 0;
            return true;
        }
        if (!eligible || !down || !initial) return false;
        activationKey = key;
        activationDownTime = downTime;
        activate.run();
        return true;
    }
}
