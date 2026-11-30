using System.Runtime.InteropServices;
using YourTube.Core;

namespace YourTube.App;

internal sealed record SavedLogin(string Id, string Label, bool RemovalPending = false)
{
    internal Uri? AvatarUri { get; init; }

    internal static string NormalizeLabel(string label)
    {
        var text = string.IsNullOrWhiteSpace(label) ? "Saved account" : label.Trim();
        return text.Length > 160 ? text[..(char.IsHighSurrogate(text[159]) ? 159 : 160)] : text;
    }
}

internal interface ILoginDirectory
{
    IReadOnlyList<SavedLogin> LoadLogins();
    ITokenStore Open(string id);
    void Remember(string id, string label);
    void Remove(string id);
}

internal sealed partial class SessionController
{
    internal const int MaxSavedLogins = 6;
    public IReadOnlyList<SavedLogin> SavedLogins { get; private set; } = [];
    public string? ActiveLoginId { get; private set; }
    private bool addingLogin;
    private readonly HashSet<string> removalPending = new(StringComparer.Ordinal);
    private bool CanRestoreLogin(SavedLogin login) => !login.RemovalPending && !removalPending.Contains(login.Id);

    private void MarkRemovalPending(string id)
    {
        removalPending.Add(id);
        SavedLogins = SavedLogins.Select(login => login.Id == id ? login with { RemovalPending = true, AvatarUri = null } : login).ToArray();
    }

    public async Task AddLoginAsync()
    {
        if (loginDirectory is null || Phase is SessionPhase.Authorizing or SessionPhase.Restoring) return;
        if (SavedLogins.Count >= MaxSavedLogins)
        {
            Status = "Sign out of an account before adding another.";
            Changed?.Invoke();
            return;
        }

        var previousPhase = Phase;
        var view = View;
        var op = epoch.Begin();
        epoch.Commit(op.Id, () =>
        {
            addingLogin = true; Appending = false; Busy = true; Phase = SessionPhase.Authorizing;
            Status = "Requesting a device code…"; Changed?.Invoke();
        });
        try
        {
            var authorization = await api.BeginSignInAsync(deviceId, op.Token);
            if (!epoch.Commit(op.Id, () =>
            {
                Authorization = authorization; Status = "Enter this code on the activation page. Waiting for your authorization…";
                Changed?.Invoke();
            })) return;
            op.Token.ThrowIfCancellationRequested();
            var signedIn = await api.CompleteSignInAsync(authorization, op.Token);
            op.Token.ThrowIfCancellationRequested();
            var accounts = await api.GetAccountsAsync(signedIn, op.Token);
            if (accounts.Count == 0) throw new YouTubeException("no_accounts", "No YouTube accounts were returned. No login was added.");
            var selected = accounts.Count == 1 ? accounts[0] : null;
            if (!epoch.Commit(op.Id, () =>
            {
                var id = Guid.NewGuid().ToString("N");
                var nextStore = loginDirectory.Open(id);
                nextStore.Save(signedIn.RefreshToken);
                store = nextStore;
                ActiveLoginId = id;
                ClearFeed();
                session = signedIn;
                Accounts = accounts;
                Identities = IdentityPreferences.FromSaved(accounts, null);
                SelectedAccount = selected;
                if (selected is not null) SeedIdentityDefault(signedIn, selected);
                RememberLogin(LoginLabelIdentity(accounts));
                Authorization = null; addingLogin = false; Phase = SessionPhase.SignedIn;
                Status = selected is null ? "Choose an account to load this view." : "";
            })) return;
            if (selected is not null && view != BrowseView.Settings) await FetchHistoryAsync(selected, false, false, restoring: op);
        }
        catch (Exception error)
        {
            epoch.Commit(op.Id, () =>
            {
                Authorization = null; addingLogin = false; Phase = previousPhase;
                Status = error is YouTubeException safe ? safe.Message : "Could not add the account. Check your connection or Windows credential storage, then retry.";
            });
        }
        finally { Finish(op.Id); }
    }

    public Task SwitchLoginAsync(string id)
    {
        if (loginDirectory is null || Phase is SessionPhase.Authorizing or SessionPhase.Restoring ||
            id == ActiveLoginId || !SavedLogins.Any(login => login.Id == id && CanRestoreLogin(login))) return Task.CompletedTask;
        return RestoreAsync([id], View);
    }

    private static YouTubeAccount? LoginLabelIdentity(IReadOnlyList<YouTubeAccount> accounts) =>
        accounts.FirstOrDefault(account => account.PageId is null) ?? accounts.FirstOrDefault();

    private void RememberLogin(YouTubeAccount? account)
    {
        if (loginDirectory is null || ActiveLoginId is not { } id) return;
        var label = account is null ? SavedLogins.FirstOrDefault(login => login.Id == id)?.Label ?? "Saved account" :
            string.IsNullOrWhiteSpace(account.Handle) ? account.Name : $"{account.Name} · {account.Handle}";
        SavedLogins = new[] { new SavedLogin(id, label) { AvatarUri = account?.AvatarUri } }
            .Concat(SavedLogins.Where(login => login.Id != id)).ToArray();
        try { loginDirectory.Remember(id, label); }
        catch (Exception error) when (error is InvalidOperationException or UnauthorizedAccessException or COMException) { }
    }

    private void RemoveLogin(string id)
    {
        try { loginDirectory!.Remove(id); }
        catch (LoginRemovalPendingException) { MarkRemovalPending(id); throw; }
        removalPending.Remove(id);
        SavedLogins = SavedLogins.Where(login => login.Id != id).ToArray();
    }

    private bool RemoveExpiredLogin(string id, string expectedToken)
    {
        bool removed;
        try { removed = store.ClearIfMatches(expectedToken); }
        catch (LoginRemovalPendingException) { MarkRemovalPending(id); throw; }
        if (removed) SavedLogins = SavedLogins.Where(login => login.Id != id).ToArray();
        return removed;
    }

    public async Task<string?> SignOutLoginAsync(string id)
    {
        if (loginDirectory is null || Phase is SessionPhase.Authorizing or SessionPhase.Restoring || !SavedLogins.Any(login => login.Id == id)) return null;
        const string pending = "This login is signed out. Try Sign out again to finish removing it from Windows.";
        const string failed = "Windows could not sign out that account. Try Sign out again.";
        string? failure = null;
        if (id != ActiveLoginId)
        {
            // No epoch change: an inactive login cannot own any current feed work.
            try { RemoveLogin(id); }
            catch (LoginRemovalPendingException) { Status = failure = pending; }
            catch { Status = failure = failed; }
            Changed?.Invoke();
            return failure;
        }

        var view = View;
        var op = epoch.Begin();
        string[] fallback = [];
        epoch.Commit(op.Id, () =>
        {
            Busy = false; Appending = false;
            try
            {
                RemoveLogin(id);
                ClearPrivateState();
                fallback = SavedLogins.Where(CanRestoreLogin).Select(login => login.Id).ToArray();
                Status = "Signed out on this device.";
            }
            catch (LoginRemovalPendingException)
            {
                ClearPrivateState();
                Status = failure = pending;
            }
            catch { Status = failure = failed; }
            if (fallback.Length == 0) Changed?.Invoke();
        });
        if (fallback.Length != 0) await RestoreAsync(fallback, view, tryRemaining: true);
        return failure;
    }
}
