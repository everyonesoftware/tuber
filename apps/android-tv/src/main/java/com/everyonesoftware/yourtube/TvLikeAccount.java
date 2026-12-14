package com.everyonesoftware.yourtube;

import java.util.function.BooleanSupplier;
import okhttp3.Call;

/** The player uses the same status parser, write admission and readback as the phone. */
final class TvLikeAccount {
    static volatile Call.Factory httpForTest;

    private static final class Live {
        static final VideoAccountClient CLIENT = new VideoAccountClient();
    }

    static Boolean request(boolean liveAccount, YouTubeAuth.Session session, YouTubeAuth.Identity selected,
                           String video, Boolean wanted, BooleanSupplier retired, VideoAccountClient.MutationWrite write)
            throws YouTubeAuth.Failure, InterruptedException {
        var fixture = httpForTest;
        if (fixture == null && !liveAccount) throw new YouTubeAuth.Failure(YouTubeAuth.Problem.INVALID_RESPONSE);
        var client = fixture == null ? Live.CLIENT : new VideoAccountClient(fixture);
        return wanted == null ? client.readLike(session, selected, video, retired)
                : client.changeLike(session, selected, video, wanted, retired, write);
    }

    private TvLikeAccount() { }
}
