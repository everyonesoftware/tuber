using System.Globalization;
using System.Runtime.InteropServices;
using Windows.Security.Credentials;
using YourTube.Core;

namespace YourTube.App;

internal sealed class CoreApi(YouTubeClient client) : IYouTubeApi
{
    public Task<YouTubeClient.WatchRecord> RecordWatchStartAsync(YouTubeSession session, YouTubeAccount account, string videoId, TimeSpan duration, TimeSpan position, CancellationToken cancellationToken) => client.RecordWatchStartAsync(session, account, videoId, duration, position, cancellationToken);
    public Task RecordWatchProgressAsync(YouTubeSession session, YouTubeAccount account, YouTubeClient.WatchRecord record, TimeSpan start, TimeSpan end, CancellationToken cancellationToken) => client.RecordWatchProgressAsync(session, account, record, start, end, cancellationToken);
    public Task<WatchLookupComparison> CompareWatchLookupsAsync(YouTubeSession session, YouTubeAccount account, string videoId, CancellationToken cancellationToken) => client.CompareWatchLookupsAsync(session, account, videoId, cancellationToken);
    public Task<DeviceAuthorization> BeginSignInAsync(string deviceId, CancellationToken cancellationToken) => client.BeginSignInAsync(deviceId, cancellationToken);
    public Task<YouTubeSession> CompleteSignInAsync(DeviceAuthorization authorization, CancellationToken cancellationToken) => client.CompleteSignInAsync(authorization, cancellationToken);
    public Task<YouTubeSession> RefreshSessionAsync(string refreshToken, CancellationToken cancellationToken) => client.RefreshSessionAsync(refreshToken, cancellationToken);
    public Task<IReadOnlyList<YouTubeAccount>> GetAccountsAsync(YouTubeSession session, CancellationToken cancellationToken) => client.GetAccountsAsync(session, cancellationToken);
    public Task<SubscriptionsPage> GetSubscriptionsAsync(YouTubeSession session, YouTubeAccount account, string? continuation, CancellationToken cancellationToken) => client.GetSubscriptionsAsync(session, account, continuation, cancellationToken);
    public Task<SubscriptionsPage> GetSubscriptionChannelAsync(YouTubeSession session, YouTubeAccount account, SubscribedChannel channel, string? continuation, CancellationToken cancellationToken) => client.GetSubscriptionChannelAsync(session, account, channel, continuation, cancellationToken);
    public Task<VideoChannelSubscription?> GetVideoChannelSubscriptionAsync(YouTubeSession session, YouTubeAccount account, string videoId, CancellationToken cancellationToken) => client.GetVideoChannelSubscriptionAsync(session, account, videoId, cancellationToken);
    public Task SetChannelSubscriptionAsync(YouTubeSession session, YouTubeAccount account, VideoChannelSubscription channel, bool subscribed, CancellationToken cancellationToken) => client.SetChannelSubscriptionAsync(session, account, channel, subscribed, cancellationToken);
    public Task<VideoAccountState> GetVideoAccountStateAsync(YouTubeSession session, YouTubeAccount account, string videoId, CancellationToken cancellationToken) => client.GetVideoAccountStateAsync(session, account, videoId, cancellationToken);
    public Task<bool?> GetVideoAccountValueAsync(YouTubeSession session, YouTubeAccount account, string videoId, VideoAccountAction action, CancellationToken cancellationToken) => client.GetVideoAccountValueAsync(session, account, videoId, action, cancellationToken);
    public Task SetVideoAccountActionAsync(YouTubeSession session, YouTubeAccount account, string videoId, VideoAccountAction action, bool enabled, CancellationToken cancellationToken) => client.SetVideoAccountActionAsync(session, account, videoId, action, enabled, cancellationToken);
    public Task<IReadOnlyList<SavedList>> GetSavedListsAsync(YouTubeSession session, YouTubeAccount account, string videoId, CancellationToken cancellationToken) => client.GetSavedListsAsync(session, account, videoId, cancellationToken);
    public Task SetSavedListMembershipAsync(YouTubeSession session, YouTubeAccount account, string videoId, string listId, bool enabled, CancellationToken cancellationToken) => client.SetSavedListMembershipAsync(session, account, videoId, listId, enabled, cancellationToken);
    public Task<string> CreateSavedListAsync(YouTubeSession session, YouTubeAccount account, string videoId, string title, SavedListVisibility visibility, CancellationToken cancellationToken) => client.CreateSavedListAsync(session, account, videoId, title, visibility, cancellationToken);
    public Task<HistoryPage> GetLikedVideosAsync(YouTubeSession session, YouTubeAccount account, string? continuation, CancellationToken cancellationToken) => client.GetLikedVideosAsync(session, account, continuation, cancellationToken);
    public Task<SavedListsPage> GetSavedListsPageAsync(YouTubeSession session, YouTubeAccount account, string? continuation, CancellationToken cancellationToken) => client.GetSavedListsPageAsync(session, account, continuation, cancellationToken);
    public Task<HistoryPage> GetSavedListVideosAsync(YouTubeSession session, YouTubeAccount account, SavedListSummary list, string? continuation, CancellationToken cancellationToken) => client.GetSavedListVideosAsync(session, account, list, continuation, cancellationToken);
    public Task<HomePage> GetHomeAsync(YouTubeSession session, YouTubeAccount account, string? continuation, CancellationToken cancellationToken) => client.GetHomeAsync(session, account, continuation, cancellationToken);
    public Task<HistoryPage> GetHistoryAsync(YouTubeSession session, YouTubeAccount account, string? continuation, CancellationToken cancellationToken) => client.GetHistoryAsync(session, account, continuation, cancellationToken);
}

internal sealed class VaultTokenStore : ITokenStore, ILoginDirectory
{
    private const string Resource = "EveryoneSoftware.YourTube.RefreshToken";
    private const string SelectionResource = "EveryoneSoftware.YourTube.AccountSelection";
    private const string LoginInfoResource = "EveryoneSoftware.YourTube.LoginInfo";
    private const string LegacyLogin = "device-session";
    private const string CredentialMutex = @"Local\EveryoneSoftware.YourTube.CredentialLocker";
    private readonly PasswordVault vault;
    private readonly string userName;
    private readonly LoginDiskGuards guards = new(DeviceIdentity.ProfileDirectory);
    private long lastRemembered;

    public VaultTokenStore() : this(new PasswordVault(), LegacyLogin) { }
    private VaultTokenStore(PasswordVault vault, string userName) => (this.vault, this.userName) = (vault, userName);

    private static bool IsMissing(COMException error) => error.HResult == unchecked((int)0x80070490);
    private static bool IsLoginId(string id) => id == LegacyLogin || Guid.TryParseExact(id, "N", out _);

    public ITokenStore Open(string id) => ForLogin(id);
    private VaultTokenStore ForLogin(string id) => IsLoginId(id)
        ? new(vault, id) : throw new ArgumentException("Invalid login reference.", nameof(id));

    public IReadOnlyList<SavedLogin> LoadLogins()
    {
        IReadOnlyList<PasswordCredential> credentials;
        try { credentials = vault.FindAllByResource(Resource); }
        catch (COMException error) when (IsMissing(error)) { return []; }

        return credentials.Select(credential => credential.UserName).Where(IsLoginId).Distinct(StringComparer.Ordinal)
            .Select(id => ForLogin(id).ReadLoginInfo()).OrderByDescending(info => info.LastUsed)
            .ThenBy(info => info.Login.Id, StringComparer.Ordinal).Select(info => info.Login).ToArray();
    }

    private (SavedLogin Login, long LastUsed) ReadLoginInfo()
    {
        string? value = null;
        try { value = LoadCredential(LoginInfoResource); }
        catch (Exception error) when (error is COMException or UnauthorizedAccessException) { }
        var separator = value?.IndexOf(':') ?? -1;
        if (value is not null && separator > 0 && long.TryParse(value.AsSpan(0, separator), NumberStyles.None,
            CultureInfo.InvariantCulture, out var ticks) && ticks <= DateTime.MaxValue.Ticks && separator < value.Length - 1)
            return (new(userName, value[(separator + 1)..], guards.IsRemovalPending(userName)), ticks);
        return (new(userName, userName == LegacyLogin ? "Saved account" : $"Saved account · {userName[..6]}", guards.IsRemovalPending(userName)), 0);
    }

    public void Remember(string id, string label)
    {
        var target = ForLogin(id);
        if (target.Find(Resource) is null) return;
        lastRemembered = Math.Max(DateTime.UtcNow.Ticks, lastRemembered + 1);
        var text = SavedLogin.NormalizeLabel(label);
        var value = lastRemembered.ToString(CultureInfo.InvariantCulture) + ":" + text;
        vault.Add(new PasswordCredential(LoginInfoResource, id, value));
    }

    public void Remove(string id) => ForLogin(id).Clear();

    private PasswordCredential? Find(string resource)
    {
        try { return vault.Retrieve(resource, userName); }
        catch (COMException error) when (IsMissing(error)) { return null; }
    }
    public string? Load() => guards.IsRemovalPending(userName) ? null : LoadCredential(Resource);
    private string? LoadCredential(string resource)
    {
        var credential = Find(resource);
        if (credential is null) return null;
        credential.RetrievePassword();
        return credential.Password;
    }
    public void Save(string refreshToken)
    {
        if (string.IsNullOrWhiteSpace(refreshToken)) throw new InvalidOperationException("Missing refresh token.");
        // PasswordVault replaces the exact resource/user pair. Never remove first:
        // an interrupted replacement must not intentionally discard a good login.
        vault.Add(new PasswordCredential(Resource, userName, refreshToken));
    }

    public bool Rotate(string expected, string replacement) => WithCredentialLock(() =>
    {
        // A second YourTube window may have signed out or rotated this grant.
        if (!string.Equals(Load(), expected, StringComparison.Ordinal)) return false;
        if (!string.Equals(expected, replacement, StringComparison.Ordinal)) Save(replacement);
        return true;
    });

    private static T WithCredentialLock<T>(Func<T> work)
    {
        using var mutex = new Mutex(false, CredentialMutex);
        try
        {
            if (!mutex.WaitOne(TimeSpan.FromSeconds(2))) throw new InvalidOperationException("Credential storage is busy.");
        }
        catch (AbandonedMutexException) { }
        try { return work(); }
        finally { mutex.ReleaseMutex(); }
    }
    // The optional choice must not block sign-in or switching if its storage is unavailable.
    public string? LoadAccountSelection()
    {
        try { return LoadCredential(SelectionResource); }
        catch (Exception error) when (error is COMException or UnauthorizedAccessException) { return null; }
    }
    public void SaveAccountSelection(string selection)
    {
        try { vault.Add(new PasswordCredential(SelectionResource, userName, selection)); }
        catch (Exception error) when (error is COMException or UnauthorizedAccessException or ArgumentException) { }
    }
    public bool TrySaveAccountSelection(string expected, string selection) => WithCredentialLock(() =>
    {
        if (!string.Equals(Load(), expected, StringComparison.Ordinal)) return false;
        vault.Add(new PasswordCredential(SelectionResource, userName, selection));
        return true;
    });

    public bool ClearIfMatches(string expected) => WithCredentialLock(() =>
    {
        if (!string.Equals(Load(), expected, StringComparison.Ordinal)) return false;
        guards.Remove(userName, ClearCredentials);
        return true;
    });

    public void Clear() => WithCredentialLock(() => { guards.Remove(userName, ClearCredentials); return true; });

    private void ClearCredentials()
    {
        // The directory enumerates credentials, not labels. Orphaned metadata
        // must never keep a signed-out grant visible or restorable.
        RemoveCredential(Resource);
        foreach (var metadata in new[] { SelectionResource, LoginInfoResource })
            try { RemoveCredential(metadata); }
            catch (Exception error) when (error is COMException or UnauthorizedAccessException) { }
    }
    private void RemoveCredential(string resource)
    {
        var credential = Find(resource);
        if (credential is not null) vault.Remove(credential);
    }
}

internal static class DeviceIdentity
{
    public static string ProfileDirectory => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData), "EveryoneSoftware", "YourTube");
    public static string LoadOrCreate()
    {
        var folder = ProfileDirectory;
        Directory.CreateDirectory(folder);
        var path = Path.Combine(folder, "device-id.txt");
        if (File.Exists(path) && Guid.TryParse(File.ReadAllText(path), out var existing)) return existing.ToString("D");
        var id = Guid.NewGuid().ToString("D");
        File.WriteAllText(path, id);
        return id;
    }
}
