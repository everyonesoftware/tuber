package com.everyonesoftware.yourtube;

import android.content.Context;
import android.content.SharedPreferences;
import java.util.function.BooleanSupplier;

/** TV-local preference; a requested setting is not permission to use an unavailable transport. */
public final class TvHistoryPolicy {
    private static final String FILE = "tv-history-reporting";
    private static final String KEY = "updateYoutubeHistory";
    private static final Object CONSENT = new Object();
    private static Object generation = new Object();
    private static boolean saveFailed;
    private final SharedPreferences preferences;

    TvHistoryPolicy(SharedPreferences preferences) {
        this.preferences = preferences;
    }

    public static TvHistoryPolicy from(Context context) {
        return new TvHistoryPolicy(context.getSharedPreferences(FILE, Context.MODE_PRIVATE));
    }

    public boolean requested() {
        synchronized (CONSENT) {
            try {
                // Phone defaults on for a normal launch. TV remembers an explicit choice across launches.
                return !saveFailed && preferences.getBoolean(KEY, true);
            } catch (ClassCastException invalidPreference) {
                return false;
            }
        }
    }

    boolean enabled(boolean transportAvailable) {
        return transportAvailable && requested();
    }

    BooleanSupplier capture() {
        synchronized (CONSENT) {
            if (!requested()) return () -> false;
            var captured = generation;
            return () -> {
                synchronized (CONSENT) { return generation == captured && requested(); }
            };
        }
    }

    // All Settings writes go through this process-wide generation, including an unsaved opt-out.
    public boolean setRequested(boolean requested) {
        synchronized (CONSENT) {
            if (!requested) generation = new Object();
            saveFailed = !preferences.edit().putBoolean(KEY, requested).commit();
            return !saveFailed;
        }
    }
}
