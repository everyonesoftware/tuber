using YourTube.App;
using YourTube.Core;
using static StateTests;

internal static class ChannelSubscriptionStateTests
{
    private const string VideoId = "abcdefghijk";
    private const string ChannelId = "UCabcdefghijklmnopqrstuv";

    public static async Task Run()
    {
        bool subscribed = false;
        bool applyWrite = true;
        int reads = 0, writes = 0, feedReads = 0;
        var row = new SubscribedChannel("Fixture channel", false);
        var api = new TestApi
        {
            VideoSubscription = (account, video, _) =>
            {
                Verify(ReferenceEquals(account, TestApi.B) && video == VideoId, "subscription lookup follows the selected brand and exact video");
                reads++;
                return Task.FromResult<VideoChannelSubscription?>(new(ChannelId, "Fixture channel", subscribed));
            },
            WriteSubscription = (account, channel, target, _) =>
            {
                Verify(ReferenceEquals(account, TestApi.B) && channel.ChannelId == ChannelId, "subscription write uses the selected identity and resolved channel ID");
                writes++;
                if (applyWrite) subscribed = target;
                return Task.CompletedTask;
            },
            Subscriptions = (_, _) =>
            {
                feedReads++;
                return Task.FromResult(new SubscriptionsPage(subscribed ? [row] : [], [], null, null));
            },
            SubscriptionChannel = (_, selected, _) =>
            {
                Verify(ReferenceEquals(selected, row), "only the refreshed channel's own route may be fetched");
                return Task.FromResult(new SubscriptionsPage([], [], null, null));
            }
        };
        var controller = new SessionController(api, new TestStore { Value = "fixture-refresh" }, "fixture-device");
        await controller.InitializeAsync();
        await controller.SelectAccountAsync(TestApi.B);
        await controller.NavigateAsync(BrowseView.Subscriptions);
        var initial = await controller.ReadVideoSubscriptionAsync(TestApi.B, VideoId, default);
        Verify(initial is { IsSubscribed: false } && reads == 1 && writes == 0, "opening a video must read subscription state without writing");

        var added = await controller.ChangeVideoSubscriptionAsync(TestApi.B, VideoId, initial!, true, default);
        Verify(added is { Channel.IsSubscribed: true, Confirmed: true } && reads == 3 && writes == 1, "subscribe must check the current channel, send once and read back");
        Verify(feedReads == 1, "the Subscriptions feed must not refresh while Theater is open");
        var committed = await controller.RefreshChangedSubscriptionsAsync();
        Verify(committed is not null && controller.OwnsSubscriptionRefresh(committed) && feedReads == 2 && controller.Channels.SequenceEqual([row]),
            "return to Subscriptions loads its real updated snapshot and grants scoped focus ownership");
        await controller.RefreshChangedSubscriptionsAsync();
        Verify(feedReads == 2, "a fresh snapshot does not reload repeatedly");

        await controller.SelectSubscriptionChannelAsync(row);
        Verify(!controller.OwnsSubscriptionRefresh(committed!), "selection invalidates an already committed snapshot's focus ownership");
        applyWrite = false;
        var unconfirmed = await controller.ChangeVideoSubscriptionAsync(TestApi.B, VideoId, added!.Channel!, false, default);
        Verify(unconfirmed is { Channel.IsSubscribed: true, Confirmed: false } && writes == 2, "write acknowledgement alone is not a confirmed unsubscribe");
        await controller.RefreshChangedSubscriptionsAsync();
        Verify(feedReads == 3 && ReferenceEquals(controller.SelectedSubscriptionChannel, row), "a failed unsubscribe refreshes the rail but preserves its selected channel");

        using var closing = new CancellationTokenSource();
        var closingRead = new TaskCompletionSource<VideoChannelSubscription?>(TaskCreationOptions.RunContinuationsAsynchronously);
        api.VideoSubscription = (_, _, _) => closingRead.Task;
        var duringClose = controller.ChangeVideoSubscriptionAsync(TestApi.B, VideoId, added.Channel!, false, closing.Token);
        closing.Cancel();
        closingRead.SetResult(added.Channel);
        Verify(await duringClose is null && writes == 2, "retiring a video during the window-close drain prevents a late write");

        var heldRead = new TaskCompletionSource<VideoChannelSubscription?>(TaskCreationOptions.RunContinuationsAsynchronously);
        api.VideoSubscription = (_, _, _) => heldRead.Task;
        var stale = controller.ChangeVideoSubscriptionAsync(TestApi.B, VideoId, added.Channel!, false, default);
        await controller.SelectAccountAsync(TestApi.A);
        heldRead.SetResult(added.Channel);
        Verify(await stale is null && writes == 2, "an identity change before dispatch rejects the old video write even if the transport ignores cancellation");
        Verify(await controller.ReadVideoSubscriptionAsync(TestApi.B, VideoId, default) is null, "an old identity cannot fetch subscription state");
        await controller.SelectAccountAsync(TestApi.B);
        await controller.SelectSubscriptionChannelAsync(row);
        api.VideoSubscription = (_, _, _) => Task.FromResult<VideoChannelSubscription?>(added.Channel);
        await controller.ChangeVideoSubscriptionAsync(TestApi.B, VideoId, added.Channel!, false, default);
        var lateAggregate = new TaskCompletionSource<SubscriptionsPage>(TaskCreationOptions.RunContinuationsAsynchronously);
        var freshAggregate = new SubscriptionsPage([row], [], null, null);
        int refreshCalls = 0;
        api.Subscriptions = (_, _) => ++refreshCalls == 1 ? lateAggregate.Task : Task.FromResult(freshAggregate);
        var superseded = controller.RefreshChangedSubscriptionsAsync();
        await controller.SelectSubscriptionChannelAsync(null);
        lateAggregate.SetResult(freshAggregate);
        Verify(await superseded is null && controller.SelectedSubscriptionChannel is null,
            "a superseded reconciliation cannot report a committed snapshot or restore focus into the new scope");
        Console.WriteLine("PASS: channel membership is read back, scoped to the selected identity, and refreshes Subscriptions after Theater.");
    }
}
