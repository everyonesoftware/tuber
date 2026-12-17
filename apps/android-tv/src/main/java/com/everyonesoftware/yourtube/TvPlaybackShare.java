package com.everyonesoftware.yourtube;

import android.app.Activity;
import android.app.AlertDialog;
import com.everyonesoftware.tuber.tv.R;
import java.util.function.BooleanSupplier;
import java.util.function.Consumer;

/** Share opens a preview of the canonical link, without copying or launching another app. */
final class TvPlaybackShare {
    static String watchLink(String videoId) {
        var uri = HistoryResults.watchUri(videoId);
        return uri == null ? null : uri.toASCIIString();
    }

    /** Caller owns showing, retiring and restoring focus for this playback option. */
    static AlertDialog dialog(Activity activity, String videoId, BooleanSupplier stillOwned,
                              Consumer<String> copyLink) {
        String link = watchLink(videoId);
        if (link == null || activity.isFinishing() || !stillOwned.getAsBoolean()) return null;
        return new AlertDialog.Builder(activity).setTitle(R.string.tv_playback_share)
                .setMessage(link)
                .setNegativeButton(android.R.string.cancel, null)
                .setPositiveButton(R.string.tv_playback_copy_link, (window, which) -> {
                    if (window instanceof AlertDialog dialog && dialog.isShowing()
                            && !activity.isFinishing() && stillOwned.getAsBoolean()) copyLink.accept(link);
                }).create();
    }

    private TvPlaybackShare() { }
}
