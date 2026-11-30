using YourTube.App;
using YourTube.Core;
using static StateTests;

internal static class MultiLoginStateTests
{
    private const string LegacyId = "device-session";
    private const string FirstVideo = "aaaaaaaaaaa";
    private const string SecondVideo = "bbbbbbbbbbb";
    private const string ThirdVideo = "ccccccccccc";
    private static readonly YouTubeAccount SecondOwner = new("Second owner", "@second", null);
    private static readonly YouTubeAccount ThirdOwner = new("Third owner", "@third", null);
    // Page IDs are only meaningful within the associated login.
    private static readonly YouTubeAccount ThirdBrand = new("Third brand", "@thirdbrand", TestApi.B.PageId);
    private static readonly TimeSpan GateTimeout = TimeSpan.FromSeconds(5);

    public static async Task Run()
    {
        await TransientIdentityDoesNotReplaceDefaultAsync();
        await ManagesVisibilityAndDefaultAcrossRestartsAsync();
        await HidingSelectedIdentityRetiresPendingFeedAsync();
        await IdentityEditsRequireTheSavedGrantAsync();
        await AddSingleIdentityPreservesLegacyLoginAsync();
        await SavedLoginPhotosFollowOwnerAndStayInMemoryAsync();
        await RestoresPerLoginChoicesAndMruAsync();
        await SignsOutOnlyTheRequestedLoginAsync();
        await FallbackSkipsUnavailableLoginAsync(missing: true);
        await FallbackSkipsUnavailableLoginAsync(missing: false);
        await FallbackStopsForRetryOnTransientFailureAsync();
        await FallbackFeedDenialPreservesGrantAsync();
        await SignOutRecordingFailureIsNotSuccessAsync();
        await SettingsRemainsCurrentDuringFallbackAsync();
        await PendingLoginCannotRestoreAsync();
        await CancelDoesNotSaveLateAuthorizationAsync();
        await SwitchRejectsLateFeedAsync();
    }

    private static async Task TransientIdentityDoesNotReplaceDefaultAsync()
    {
        var fixture = new Fixture();
        var fingerprint = Convert.ToHexString(System.Security.Cryptography.SHA256.HashData(
            System.Text.Encoding.UTF8.GetBytes(fixture.First.RefreshToken)));
        fixture.Legacy.AccountSelection = $"{fingerprint}:page:{TestApi.B.PageId}";
        var controller = fixture.CreateController();
        await controller.InitializeAsync();
        VerifyFeed(controller, TestApi.B, FirstVideo);
        var defaultChoice = fixture.Legacy.AccountSelection;
        await controller.SelectAccountAsync(TestApi.A);
        Verify(ReferenceEquals(controller.SelectedAccount, TestApi.A), "the picker can select a nondefault identity");
        Verify(fixture.Legacy.AccountSelection == defaultChoice, "a transient identity selection must not replace the saved default");
        var other = await fixture.AddSecondAsync(controller);
        await controller.SwitchLoginAsync(LegacyId);
        VerifyFeed(controller, TestApi.B, FirstVideo);
        await controller.SwitchLoginAsync(other);
        VerifyFeed(controller, SecondOwner, SecondVideo);
    }

    private static async Task ManagesVisibilityAndDefaultAcrossRestartsAsync()
    {
        var fixture = new Fixture();
        var controller = await fixture.RestoreLegacyAsync();
        var old = controller.Identities;
        Verify(ReferenceEquals(old.Default, TestApi.B) && old.Shown.Count == 2, "first identity choice seeds the default");
        var feed = controller.Videos;
        await controller.EditIdentityAsync(LegacyId, old, TestApi.A, IdentityEdit.MakeDefault);
        Verify(ReferenceEquals(controller.Identities.Default, TestApi.A) && ReferenceEquals(controller.SelectedAccount, TestApi.B) &&
            ReferenceEquals(controller.Videos, feed), "Make default changes a preference, not the current identity or feed");
        await controller.EditIdentityAsync(LegacyId, old, TestApi.B, IdentityEdit.Hide);
        Verify(controller.Identities.Shown.Count == 2, "an edit from an obsolete modal snapshot cannot mutate newer settings");
        await controller.EditIdentityAsync(LegacyId, controller.Identities, TestApi.B, IdentityEdit.Hide);
        VerifyFeed(controller, TestApi.A, FirstVideo);
        var sole = controller.Identities;
        Verify(sole.Shown.SequenceEqual([TestApi.A]) && sole.Hidden.SequenceEqual([TestApi.B]), "hiding selected routes to the default and leaves one shown identity");
        var requests = fixture.HomeRequests;
        await controller.EditIdentityAsync(LegacyId, sole, TestApi.A, IdentityEdit.Hide);
        await controller.SelectAccountAsync(TestApi.B);
        Verify(ReferenceEquals(controller.Identities, sole) && fixture.HomeRequests == requests, "last visible cannot be hidden and hidden identities cannot be selected");
        controller.Close();

        var regularRefresh = fixture.Api.RefreshByToken!;
        var rotated = new YouTubeSession(fixture.First.AccessToken, "fixture-rotated-refresh", fixture.First.ExpiresAt);
        fixture.Api.RefreshByToken = token => token == fixture.First.RefreshToken || token == rotated.RefreshToken
            ? Task.FromResult(rotated) : regularRefresh(token);
        var reopened = fixture.CreateController();
        await reopened.InitializeAsync();
        VerifyFeed(reopened, TestApi.A, FirstVideo);
        Verify(fixture.Legacy.Load() == rotated.RefreshToken && reopened.Identities.Hidden.SequenceEqual([TestApi.B]),
            "a matching credential rotation carries hidden identities and default across restart");
        await reopened.EditIdentityAsync(LegacyId, reopened.Identities, TestApi.B, IdentityEdit.Show);
        Verify(reopened.Identities.Hidden.Count == 0 && reopened.Identities.Shown.SequenceEqual([TestApi.A, TestApi.B]) &&
            ReferenceEquals(reopened.Identities.Default, TestApi.A), "restoring an identity does not change the default");
        var beforeSwitch = reopened.Identities;
        var second = await fixture.AddSecondAsync(reopened);
        await reopened.EditIdentityAsync(LegacyId, beforeSwitch, TestApi.B, IdentityEdit.Hide);
        VerifyFeed(reopened, SecondOwner, SecondVideo);
        await reopened.SwitchLoginAsync(LegacyId);
        await reopened.EditIdentityAsync(LegacyId, beforeSwitch, TestApi.B, IdentityEdit.Hide);
        Verify(reopened.Identities.Shown.Count == 2, "a dialog cannot edit another login or even the original login after a round trip");
        VerifyFeed(reopened, TestApi.A, FirstVideo);
        await reopened.SignOutLoginAsync(LegacyId);
        Verify(reopened.ActiveLoginId == second && fixture.Legacy.AccountSelection is null && reopened.Identities.Hidden.Count == 0,
            "sign-out removes the departing login's stored and in-memory preferences without affecting the fallback login");
        Console.WriteLine("PASS: identity preferences survive rotation and restart; hide, restore, stale and sign-out guards hold.");
    }

    private static async Task HidingSelectedIdentityRetiresPendingFeedAsync()
    {
        var fixture = new Fixture();
        var controller = await fixture.RestoreLegacyAsync();
        var thirdIdentity = new YouTubeAccount("Other fixture identity", null, "third-fixture-page");
        var accounts = fixture.Api.AccountsBySession!;
        fixture.Api.AccountsBySession = session => session.AccessToken == fixture.First.AccessToken
            ? Task.FromResult<IReadOnlyList<YouTubeAccount>>([TestApi.A, TestApi.B, thirdIdentity]) : accounts(session);
        await controller.InitializeAsync();
        var entered = NewGate<CancellationToken>();
        var late = NewGate<HomePage>();
        var regularHome = fixture.Api.HomeBySession!;
        fixture.Api.HomeBySession = (session, account, cursor, token) =>
        {
            if (!ReferenceEquals(account, TestApi.B) || cursor is null) return regularHome(session, account, cursor, token);
            entered.SetResult(token);
            return late.Task;
        };
        var pending = controller.LoadHistoryAsync(append: true);
        var token = await entered.Task.WaitAsync(GateTimeout);
        await controller.EditIdentityAsync(LegacyId, controller.Identities, TestApi.B, IdentityEdit.Hide).WaitAsync(GateTimeout);
        Verify(token.IsCancellationRequested && !pending.IsCompleted && ReferenceEquals(controller.Identities.Default, TestApi.A) &&
            controller.Identities.Shown.SequenceEqual([TestApi.A, thirdIdentity]), "hiding selected and default elects the first remaining identity and retires its old request");
        VerifyFeed(controller, TestApi.A, FirstVideo);
        late.SetResult(Page(ThirdVideo, "late"));
        await pending.WaitAsync(GateTimeout);
        VerifyFeed(controller, TestApi.A, FirstVideo);
    }

    private static async Task IdentityEditsRequireTheSavedGrantAsync()
    {
        var fixture = new Fixture();
        var controller = await fixture.RestoreLegacyAsync();
        var before = controller.Identities;
        var oldPreference = fixture.Legacy.AccountSelection;
        fixture.Legacy.Value = fixture.Second.RefreshToken;
        var failure = await controller.EditIdentityAsync(LegacyId, before, TestApi.B, IdentityEdit.Hide);
        Verify(failure is not null && ReferenceEquals(controller.Identities, before) && fixture.Legacy.AccountSelection == oldPreference,
            "failed compare-and-write keeps the active state and cannot overwrite preferences for a replaced grant");
        VerifyFeed(controller, TestApi.B, FirstVideo);
    }

    private static async Task AddSingleIdentityPreservesLegacyLoginAsync()
    {
        var fixture = new Fixture();
        var controller = await fixture.RestoreLegacyAsync();
        var storedChoice = fixture.Legacy.AccountSelection;
        var id = await fixture.AddSecondAsync(controller);

        Verify(fixture.Legacy.Value == fixture.First.RefreshToken && fixture.Legacy.AccountSelection == storedChoice,
            "adding a login preserves the previous login's credentials and identity choice");
        Verify(fixture.Directory.Open(id).Load() == fixture.Second.RefreshToken && fixture.Directory.Open(id).LoadAccountSelection() is not null,
            "the new login stores its own refresh token and automatic choice");
        Verify(controller.SavedLogins.Select(login => login.Id).SequenceEqual([id, LegacyId]),
            "the new login and the discoverable legacy login are both listed, active first");
        Verify(controller.SavedLogins[0].Label.Contains(SecondOwner.Name, StringComparison.Ordinal),
            "the new saved login is labeled with the provider identity");
        VerifyFeed(controller, SecondOwner, SecondVideo);
        Console.WriteLine("PASS: adding a single-identity login preserves the legacy login and opens the new feed.");
    }

    private static async Task SavedLoginPhotosFollowOwnerAndStayInMemoryAsync()
    {
        var fixture = new Fixture();
        var owner = TestApi.A with { AvatarUri = new Uri("https://lh3.googleusercontent.com/fixture-owner") };
        var brand = TestApi.B with { AvatarUri = new Uri("https://yt3.ggpht.com/fixture-brand") };
        var secondOwner = SecondOwner with { Name = new string('N', 159) + "\U0001F3AC", AvatarUri = new Uri("https://lh3.googleusercontent.com/fixture-second") };
        int enumerations = 0;
        fixture.Api.AccountsBySession = session =>
        {
            enumerations++;
            return Task.FromResult<IReadOnlyList<YouTubeAccount>>(session == fixture.First ? [brand, owner] : [secondOwner]);
        };
        fixture.Api.HomeBySession = (_, _, _, _) => Task.FromResult(Page(SecondVideo));
        var controller = fixture.CreateController();
        await controller.InitializeAsync();
        Uri? Photo(SessionController current, string id) => current.SavedLogins.Single(login => login.Id == id).AvatarUri;
        Verify(Photo(controller, LegacyId) == owner.AvatarUri, "the login takes the same owner identity's label and photo, not the first brand's");
        await controller.SelectAccountAsync(brand);
        Verify(Photo(controller, LegacyId) == owner.AvatarUri, "picking a brand does not change the Google login picture");
        var second = await fixture.AddSecondAsync(controller);
        Verify(fixture.Directory.LoadLogins().Single(login => login.Id == second).Label.Length == 159,
            "the directory fixture truncates a long login label without splitting a surrogate pair");
        await controller.SwitchLoginAsync(LegacyId);
        Verify(enumerations == 3 && Photo(controller, LegacyId) == owner.AvatarUri && Photo(controller, second) == secondOwner.AvatarUri,
            "switching retains distinct login photos without enumerating inactive accounts");
        Verify(fixture.Directory.LoadLogins().All(login => login.AvatarUri is null), "profile photo URLs are not written to the directory");
        controller.Close();
        Verify(controller.SavedLogins.All(login => login.AvatarUri is null), "closing drops the in-memory photos");
        var reopened = fixture.CreateController();
        await reopened.InitializeAsync();
        Verify(Photo(reopened, LegacyId) == owner.AvatarUri && Photo(reopened, second) is null,
            "startup learns only the restored login's photo");
        await reopened.SwitchLoginAsync(second);
        fixture.Directory.FailRemoval = LegacyId;
        await reopened.SignOutLoginAsync(LegacyId);
        Verify(Photo(reopened, LegacyId) is null && Photo(reopened, second) == secondOwner.AvatarUri,
            "pending removal drops only the signed-out login's photo");
        Console.WriteLine("PASS: login photos follow the label identity, stay scoped to each login and never persist.");
    }

    private static async Task RestoresPerLoginChoicesAndMruAsync()
    {
        var fixture = new Fixture();
        var controller = await fixture.RestoreLegacyAsync();
        var second = await fixture.AddSecondAsync(controller);
        var third = await fixture.AddThirdAsync(controller);
        Verify(controller.SavedLogins.Select(login => login.Id).SequenceEqual([third, second, LegacyId]),
            "a new multi-identity login is listed while its chooser is open");
        await controller.SelectAccountAsync(ThirdBrand);
        VerifyFeed(controller, ThirdBrand, ThirdVideo);
        await controller.SwitchLoginAsync(LegacyId);
        VerifyFeed(controller, TestApi.B, FirstVideo);
        await controller.SwitchLoginAsync(second);
        VerifyFeed(controller, SecondOwner, SecondVideo);
        controller.Close();

        var reopened = fixture.CreateController();
        var requests = fixture.HomeRequests;
        await reopened.InitializeAsync();
        Verify(reopened.ActiveLoginId == second && reopened.SavedLogins.Select(login => login.Id).SequenceEqual([second, LegacyId, third]),
            "relaunch restores the most recently used login and preserves MRU order");
        Verify(fixture.HomeRequests == requests + 1, "relaunch loads the active feed only");
        VerifyFeed(reopened, SecondOwner, SecondVideo);
        await reopened.SwitchLoginAsync(third);
        VerifyFeed(reopened, ThirdBrand, ThirdVideo);
        await reopened.SwitchLoginAsync(LegacyId);
        VerifyFeed(reopened, TestApi.B, FirstVideo);
        Console.WriteLine("PASS: the identity chooser, independent account choices, and MRU order survive a relaunch.");
    }

    private static async Task SignsOutOnlyTheRequestedLoginAsync()
    {
        var fixture = new Fixture();
        var controller = await fixture.RestoreLegacyAsync();
        var second = await fixture.AddSecondAsync(controller);
        var third = await fixture.AddThirdAsync(controller);
        await controller.SelectAccountAsync(ThirdBrand);
        var legacyStore = fixture.Legacy;
        var secondStore = fixture.Directory.Open(second);
        var thirdStore = fixture.Directory.Open(third);

        await controller.SignOutLoginAsync(third);
        Verify(controller.ActiveLoginId == second && thirdStore.Load() is null && thirdStore.LoadAccountSelection() is null,
            "active sign-out clears its store and restores the most recently used of the remaining logins");
        Verify(controller.SavedLogins.Select(login => login.Id).SequenceEqual([second, LegacyId]) && fixture.Legacy.Value == fixture.First.RefreshToken,
            "the less recently used login remains saved after MRU fallback");
        VerifyFeed(controller, SecondOwner, SecondVideo);
        var videos = controller.Videos;
        var requests = fixture.HomeRequests;

        await controller.SignOutLoginAsync(LegacyId);
        Verify(controller.ActiveLoginId == second && ReferenceEquals(controller.Videos, videos) && fixture.HomeRequests == requests,
            "signing out an inactive login does not clear, replace, or reload the active feed");
        Verify(legacyStore.Load() is null && legacyStore.LoadAccountSelection() is null && controller.SavedLogins.Select(login => login.Id).SequenceEqual([second]),
            "inactive sign-out clears only its saved login and identity choice");
        Verify(secondStore.Load() == fixture.Second.RefreshToken && secondStore.LoadAccountSelection() is not null,
            "the active login retains its saved credentials and choice");
        VerifyFeed(controller, SecondOwner, SecondVideo);

        await controller.SignOutLoginAsync(second);
        Verify(controller.Phase == SessionPhase.SignedOut && controller.ActiveLoginId is null && controller.SavedLogins.Count == 0 &&
            controller.SelectedAccount is null && controller.Accounts.Count == 0 && controller.Videos.Count == 0 && controller.Continuation is null && !controller.Busy,
            "signing out the last login clears all private session state");
        Verify(secondStore.Load() is null && secondStore.LoadAccountSelection() is null, "the last login leaves no saved credentials or choice");
        var reopened = fixture.CreateController();
        await reopened.InitializeAsync();
        Verify(reopened.Phase == SessionPhase.SignedOut && reopened.SavedLogins.Count == 0 && fixture.Directory.LoadLogins().Count == 0,
            "sign-out cannot rediscover an empty legacy slot on relaunch");
        Console.WriteLine("PASS: scoped sign-out leaves active data alone or restores the MRU login, then fully signs out.");
    }

    private static async Task FallbackSkipsUnavailableLoginAsync(bool missing)
    {
        var fixture = new Fixture();
        var controller = await fixture.RestoreLegacyAsync();
        var second = await fixture.AddSecondAsync(controller);
        var third = await fixture.AddThirdAsync(controller);
        var secondStore = fixture.Directory.GetStore(second);
        if (missing) secondStore.Clear();
        var attempts = new List<string>();
        var refresh = fixture.Api.RefreshByToken!;
        fixture.Api.RefreshByToken = token =>
        {
            attempts.Add(token);
            return token == fixture.Second.RefreshToken
                ? Task.FromException<YouTubeSession>(new YouTubeException("refresh_grant_rejected", "Fixture login expired."))
                : refresh(token);
        };

        await controller.SignOutLoginAsync(third);

        Verify(controller.ActiveLoginId == LegacyId && controller.SavedLogins.Select(login => login.Id).SequenceEqual([LegacyId]),
            missing ? "MRU fallback skips the missing credential" : "MRU fallback skips the permanently rejected credential");
        Verify(attempts.SequenceEqual(missing ? [fixture.First.RefreshToken] : [fixture.Second.RefreshToken, fixture.First.RefreshToken]) &&
            secondStore.Load() is null && secondStore.LoadAccountSelection() is null && fixture.Directory.LoadLogins().Select(login => login.Id).SequenceEqual([LegacyId]),
            "fallback probes the remaining logins in order and retains no expired credentials");
        VerifyFeed(controller, TestApi.B, FirstVideo);
    }

    private static async Task FallbackStopsForRetryOnTransientFailureAsync()
    {
        var fixture = new Fixture();
        var controller = await fixture.RestoreLegacyAsync();
        var second = await fixture.AddSecondAsync(controller);
        var third = await fixture.AddThirdAsync(controller);
        var attempts = new List<string>();
        var refresh = fixture.Api.RefreshByToken!;
        bool offline = true;
        fixture.Api.RefreshByToken = token =>
        {
            attempts.Add(token);
            return offline ? Task.FromException<YouTubeSession>(new YouTubeException("network_error", "Fixture offline. Retry saved login.")) : refresh(token);
        };

        await controller.SignOutLoginAsync(third);

        Verify(attempts.SequenceEqual([fixture.Second.RefreshToken]) && controller.Phase == SessionPhase.SignedOut && !controller.Busy &&
            controller.Status.Contains("Retry saved login") && controller.SavedLogins.Select(login => login.Id).SequenceEqual([second, LegacyId]) &&
            fixture.Directory.Open(second).Load() == fixture.Second.RefreshToken,
            "a transient failure keeps the candidate saved and exposes retry without trying the next login");
        offline = false;
        await controller.InitializeAsync();
        Verify(attempts.SequenceEqual([fixture.Second.RefreshToken, fixture.Second.RefreshToken]) && controller.ActiveLoginId == second,
            "explicit retry restores the same MRU candidate");
        VerifyFeed(controller, SecondOwner, SecondVideo);
    }

    private static async Task FallbackFeedDenialPreservesGrantAsync()
    {
        var fixture = new Fixture();
        var controller = await fixture.RestoreLegacyAsync();
        var second = await fixture.AddSecondAsync(controller);
        var third = await fixture.AddThirdAsync(controller);
        var home = fixture.Api.HomeBySession!;
        fixture.Api.HomeBySession = (session, account, cursor, token) => session.AccessToken == fixture.Second.AccessToken
            ? Task.FromException<HomePage>(new YouTubeException("auth_required", "Fixture feed denied.")) : home(session, account, cursor, token);
        await controller.SignOutLoginAsync(third);
        Verify(controller.ActiveLoginId == second && controller.Phase == SessionPhase.SignedIn && controller.Videos.Count == 0 &&
            fixture.Directory.Open(second).Load() == fixture.Second.RefreshToken && controller.Status == "Fixture feed denied.",
            "a feed denial after successful refresh and account lookup must not remove or bypass the grant");
    }

    private static async Task SignOutRecordingFailureIsNotSuccessAsync()
    {
        var fixture = new Fixture();
        var controller = await fixture.RestoreLegacyAsync();
        fixture.Directory.FailRecording = LegacyId;
        var failure = await controller.SignOutLoginAsync(LegacyId);
        Verify(failure is not null && failure.Contains("could not sign out") && controller.ActiveLoginId == LegacyId && controller.Phase == SessionPhase.SignedIn &&
            controller.SavedLogins.Single().RemovalPending == false && controller.Status.Contains("could not sign out"),
            "a failure before recording sign-out does not mark the live login signed out or pending deletion");
    }

    private static async Task SettingsRemainsCurrentDuringFallbackAsync()
    {
        var fixture = new Fixture();
        var controller = await fixture.RestoreLegacyAsync();
        var second = await fixture.AddSecondAsync(controller);
        await controller.NavigateAsync(BrowseView.Settings);
        var entered = NewGate<string>();
        var reply = NewGate<YouTubeSession>();
        fixture.Api.RefreshByToken = token => { entered.SetResult(token); return reply.Task; };

        var pending = controller.SignOutLoginAsync(second);
        Verify(await entered.Task.WaitAsync(GateTimeout) == fixture.First.RefreshToken &&
            controller.Phase == SessionPhase.Restoring && controller.Busy && controller.View == BrowseView.Settings,
            "the saved login is restoring on the existing Settings route");
        await controller.NavigateAsync(BrowseView.Home);
        Verify(controller.View == BrowseView.Settings, "Back cannot change the controller route during restore");

        var requests = fixture.HomeRequests;
        reply.SetResult(fixture.First);
        await pending.WaitAsync(GateTimeout);
        Verify(controller.Phase == SessionPhase.SignedIn && controller.ActiveLoginId == LegacyId &&
            controller.View == BrowseView.Settings && fixture.HomeRequests == requests,
            "successful fallback stays in Settings without loading a hidden feed");
        await controller.NavigateAsync(BrowseView.Home);
        Verify(fixture.HomeRequests == requests + 1, "Back loads the restored account's feed once restoration completes");
        VerifyFeed(controller, TestApi.B, FirstVideo);
    }

    private static async Task PendingLoginCannotRestoreAsync()
    {
        var fixture = new Fixture();
        var controller = await fixture.RestoreLegacyAsync();
        var second = await fixture.AddSecondAsync(controller);
        var third = await fixture.AddThirdAsync(controller);
        fixture.Directory.FailRemoval = second;
        await controller.SignOutLoginAsync(second);
        Verify(controller.SavedLogins.Any(login => login.Id == second && login.RemovalPending),
            "failed sign-out exposes the target as pending cleanup");
        await controller.SwitchLoginAsync(second);
        Verify(controller.ActiveLoginId == third, "a locally pending login cannot be switched to");
        await controller.SignOutLoginAsync(third);
        Verify(controller.ActiveLoginId == LegacyId, "fallback skips the more recent pending login");
        controller.Close();

        fixture.Directory.MarkPending(second); // Put the pending entry first to exercise startup discovery.
        controller = fixture.CreateController();
        await controller.InitializeAsync();
        Verify(controller.ActiveLoginId == LegacyId && controller.SavedLogins.Any(login => login.Id == second && login.RemovalPending),
            "startup skips but keeps the persisted pending login available for cleanup");
        await controller.SwitchLoginAsync(second);
        Verify(controller.ActiveLoginId == LegacyId, "a persisted pending login cannot be switched to either");
        fixture.Directory.FailRemoval = null;
        await controller.SignOutLoginAsync(second);
        Verify(controller.SavedLogins.All(login => login.Id != second) && fixture.Directory.LoadLogins().All(login => login.Id != second),
            "targeted sign-out can retry and finish pending cleanup");
    }

    private static async Task CancelDoesNotSaveLateAuthorizationAsync()
    {
        var fixture = new Fixture();
        var controller = await fixture.RestoreLegacyAsync();
        var entered = NewGate<CancellationToken>();
        var reply = NewGate<YouTubeSession>();
        fixture.Api.CompleteWithCancellation = token => { entered.SetResult(token); return reply.Task; };
        var pending = controller.AddLoginAsync();
        var token = await entered.Task.WaitAsync(GateTimeout);
        Verify(controller.Authorization is not null && !pending.IsCompleted, "the second device authorization is awaiting the provider");
        controller.Cancel();
        Verify(token.IsCancellationRequested && controller.Authorization is null && controller.ActiveLoginId == LegacyId,
            "cancel retires additional authorization without signing out the prior login");
        var canceledStatus = controller.Status;
        VerifyFeed(controller, TestApi.B, FirstVideo, canceledStatus);
        var saves = fixture.Directory.TotalSaves;
        reply.SetResult(fixture.Second);
        await pending.WaitAsync(GateTimeout);
        Verify(fixture.Directory.TotalSaves == saves && fixture.Directory.LoadLogins().Select(login => login.Id).SequenceEqual([LegacyId]) &&
            controller.SavedLogins.Select(login => login.Id).SequenceEqual([LegacyId]),
            "a late provider success cannot save or list a canceled login");
        Verify(fixture.Legacy.Value == fixture.First.RefreshToken && fixture.Legacy.AccountSelection is not null,
            "cancel preserves the original login's credential and identity choice");
        VerifyFeed(controller, TestApi.B, FirstVideo, canceledStatus);
        Console.WriteLine("PASS: canceling an additional login preserves the original feed and rejects late credentials.");
    }

    private static async Task SwitchRejectsLateFeedAsync()
    {
        var fixture = new Fixture();
        var controller = await fixture.RestoreLegacyAsync();
        var second = await fixture.AddSecondAsync(controller);
        await controller.SwitchLoginAsync(LegacyId);
        var entered = NewGate<CancellationToken>();
        var late = NewGate<HomePage>();
        var regularHome = fixture.Api.HomeBySession!;
        fixture.Api.HomeBySession = (session, account, cursor, token) =>
        {
            if (session.AccessToken != fixture.First.AccessToken || cursor is null)
                return regularHome(session, account, cursor, token);
            Verify(account == TestApi.B && cursor == Cursor(FirstVideo), "the pending page belongs to the original login and identity");
            entered.SetResult(token);
            return late.Task; // Intentionally ignore cancellation at the fake provider.
        };
        var pending = controller.LoadHistoryAsync(append: true);
        var token = await entered.Task.WaitAsync(GateTimeout);
        await controller.SwitchLoginAsync(second).WaitAsync(GateTimeout);
        Verify(token.IsCancellationRequested && !pending.IsCompleted && controller.ActiveLoginId == second,
            "switching logins cancels the old feed without waiting for the stale provider response");
        VerifyFeed(controller, SecondOwner, SecondVideo);
        late.SetResult(Page(FirstVideo, "late fixture response"));
        await pending.WaitAsync(GateTimeout);
        Verify(controller.ActiveLoginId == second, "the late response cannot change the active login");
        VerifyFeed(controller, SecondOwner, SecondVideo);
        Console.WriteLine("PASS: a late feed response cannot overwrite the new login's cards, cursor, or status.");
    }

    private static TaskCompletionSource<T> NewGate<T>() => new(TaskCreationOptions.RunContinuationsAsynchronously);
    private static string Cursor(string videoId) => $"next-{videoId}";
    private static HomePage Page(string videoId, string? message = null) =>
        new([new("Recommended", [new(videoId, "Fixture card", "Fixture channel", "3:00", null)])], Cursor(videoId), message);

    private static void VerifyFeed(SessionController controller, YouTubeAccount account, string videoId, string status = "") =>
        Verify(controller.Phase == SessionPhase.SignedIn && controller.SelectedAccount == account &&
            controller.Videos.Select(video => video.VideoId).SequenceEqual([videoId]) && controller.Continuation == Cursor(videoId) &&
            controller.Status == status && !controller.Busy && !controller.Appending && !controller.AppendFailed,
            "the selected login has only its own identity, Home cards, and pagination state");

    private sealed class Fixture
    {
        internal readonly TestApi Api = new();
        internal readonly TestDirectory Directory = new();
        internal readonly YouTubeSession First = Session("first");
        internal readonly YouTubeSession Second = Session("second");
        internal readonly YouTubeSession Third = Session("third");
        internal TestStore Legacy => Directory.GetStore(LegacyId);
        internal int HomeRequests;

        internal Fixture()
        {
            Legacy.Value = First.RefreshToken;
            Directory.Remember(LegacyId, "Legacy fixture");
            Api.RefreshByToken = token => Task.FromResult(new[] { First, Second, Third }.Single(session => session.RefreshToken == token));
            Api.AccountsBySession = session => Task.FromResult<IReadOnlyList<YouTubeAccount>>(session.AccessToken switch
            {
                var access when access == First.AccessToken => [TestApi.A, TestApi.B],
                var access when access == Second.AccessToken => [SecondOwner],
                var access when access == Third.AccessToken => [ThirdOwner, ThirdBrand],
                _ => throw new InvalidOperationException("Unexpected fixture session"),
            });
            Api.HomeBySession = (session, account, _, _) =>
            {
                HomeRequests++;
                var videoId = (session.AccessToken, account) switch
                {
                    var (access, identity) when access == First.AccessToken && (identity == TestApi.A || identity == TestApi.B) => FirstVideo,
                    var (access, identity) when access == Second.AccessToken && identity == SecondOwner => SecondVideo,
                    var (access, identity) when access == Third.AccessToken && identity == ThirdBrand => ThirdVideo,
                    _ => throw new InvalidOperationException("Account was paired with the wrong fixture session"),
                };
                return Task.FromResult(Page(videoId));
            };
        }

        internal SessionController CreateController() => new(Api, Legacy, "fixture-device", Directory);

        internal async Task<SessionController> RestoreLegacyAsync()
        {
            var controller = CreateController();
            await controller.InitializeAsync();
            Verify(controller.ActiveLoginId == LegacyId && controller.SavedLogins.Select(login => login.Id).SequenceEqual([LegacyId]) &&
                controller.Accounts.SequenceEqual([TestApi.A, TestApi.B]) && controller.SelectedAccount is null,
                "startup discovers the legacy login and keeps its multi-identity chooser");
            await controller.SelectAccountAsync(TestApi.B);
            VerifyFeed(controller, TestApi.B, FirstVideo);
            return controller;
        }

        internal async Task<string> AddSecondAsync(SessionController controller)
        {
            Api.Complete = () => Task.FromResult(Second);
            await controller.AddLoginAsync();
            Verify(controller.ActiveLoginId is { Length: > 0 } id && id != LegacyId,
                "adding a login selects a new slot instead of replacing the legacy login");
            return controller.ActiveLoginId!;
        }

        internal async Task<string> AddThirdAsync(SessionController controller)
        {
            var previousId = controller.ActiveLoginId;
            var requests = HomeRequests;
            Api.Complete = () => Task.FromResult(Third);
            await controller.AddLoginAsync();
            Verify(controller.ActiveLoginId is { Length: > 0 } id && id != LegacyId && id != previousId &&
                controller.Phase == SessionPhase.SignedIn && controller.Accounts.SequenceEqual([ThirdOwner, ThirdBrand]) &&
                controller.SelectedAccount is null && controller.Videos.Count == 0 && HomeRequests == requests,
                "adding a login with multiple identities opens its chooser without loading a private feed");
            return controller.ActiveLoginId!;
        }

        private static YouTubeSession Session(string name) =>
            new($"fixture-{name}-access", $"fixture-{name}-refresh", DateTimeOffset.UtcNow.AddHours(1));
    }

    private sealed class TestDirectory : ILoginDirectory
    {
        private readonly Dictionary<string, TestStore> stores = new(StringComparer.Ordinal);
        private readonly List<TestStore> allStores = [];
        private readonly List<SavedLogin> logins = [];
        internal string? FailRemoval;

        public IReadOnlyList<SavedLogin> LoadLogins() => logins.Where(login => stores.TryGetValue(login.Id, out var store) && store.Value is not null).ToArray();
        public ITokenStore Open(string id) => GetStore(id);
        internal int TotalSaves => allStores.Sum(store => store.Saves);

        internal TestStore GetStore(string id)
        {
            if (!stores.TryGetValue(id, out var store))
            {
                stores[id] = store = new TestStore();
                allStores.Add(store);
            }
            return store;
        }

        public void Remember(string id, string label)
        {
            logins.RemoveAll(login => login.Id == id);
            logins.Insert(0, new SavedLogin(id, SavedLogin.NormalizeLabel(label)));
        }

        internal string? FailRecording;

        public void Remove(string id)
        {
            if (id == FailRecording) throw new IOException("Fixture sign-out marker could not be recorded.");
            if (id == FailRemoval)
            {
                MarkPending(id);
                throw new LoginRemovalPendingException();
            }
            if (stores.TryGetValue(id, out var store)) store.Clear();
            stores.Remove(id);
            logins.RemoveAll(login => login.Id == id);
        }

        internal void MarkPending(string id)
        {
            var row = logins.Single(login => login.Id == id);
            logins.Remove(row);
            logins.Insert(0, row with { RemovalPending = true });
        }
    }
}
