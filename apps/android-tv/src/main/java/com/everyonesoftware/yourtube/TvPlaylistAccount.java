package com.everyonesoftware.yourtube;

import java.util.function.BooleanSupplier;
import okhttp3.Call;

/** An isolated playlist transport seam; synthetic accounts cannot fall back to live requests. */
final class TvPlaylistAccount {
    static volatile Call.Factory httpForTest;

    @FunctionalInterface interface Operation<T> {
        T run(VideoAccountClient client, YouTubeAuth.Session session, YouTubeAuth.Identity identity,
              BooleanSupplier retired) throws YouTubeAuth.Failure, InterruptedException;
    }

    static <T> T request(boolean liveAccount, YouTubeAuth.Session session, YouTubeAuth.Identity identity,
                         BooleanSupplier retired, Operation<T> operation)
            throws YouTubeAuth.Failure, InterruptedException {
        var fixture = httpForTest;
        if (fixture == null && !liveAccount) throw new YouTubeAuth.Failure(YouTubeAuth.Problem.INVALID_RESPONSE);
        return operation.run(fixture == null ? Live.CLIENT : new VideoAccountClient(fixture), session, identity, retired);
    }

    private static final class Live {
        static final VideoAccountClient CLIENT = new VideoAccountClient();
    }

    private TvPlaylistAccount() { }
}
