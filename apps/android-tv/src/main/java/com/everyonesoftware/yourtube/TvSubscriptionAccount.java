package com.everyonesoftware.yourtube;

import java.util.function.BooleanSupplier;
import okhttp3.Call;

/** Reuse the provider's exact-video owner binding, fixed write endpoint and readback. */
final class TvSubscriptionAccount {
    static volatile Call.Factory httpForTest;

    private static final class Live {
        static final VideoAccountClient CLIENT = new VideoAccountClient();
    }

    static VideoAccountClient.ChannelSubscription request(boolean liveAccount, YouTubeAuth.Session session,
            YouTubeAuth.Identity selected, String video, VideoAccountClient.ChannelSubscription expected,
            boolean wanted, BooleanSupplier retired, VideoAccountClient.SubscriptionWrite write)
            throws YouTubeAuth.Failure, InterruptedException {
        var fixture = httpForTest;
        if ((fixture == null && !liveAccount) || (expected == null) != (write == null)) {
            throw new YouTubeAuth.Failure(YouTubeAuth.Problem.INVALID_RESPONSE);
        }
        var client = fixture == null ? Live.CLIENT : new VideoAccountClient(fixture);
        return expected == null ? client.readSubscription(session, selected, video, retired)
                : client.changeSubscription(session, selected, video, expected, wanted, retired, write);
    }

    private TvSubscriptionAccount() { }
}
