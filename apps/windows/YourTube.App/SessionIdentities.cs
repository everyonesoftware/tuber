using System.Text.Json;
using YourTube.Core;

namespace YourTube.App;

internal enum IdentityEdit { MakeDefault, Hide, Show }

// One snapshot per provider account list and preference revision. A popup's old
// commands cannot apply to a different saved login or overwrite a newer edit.
internal sealed class IdentityPreferences
{
    private const string Format = "identities-v1:";
    private readonly YouTubeAccount[] all;
    private readonly HashSet<string> uniqueKeys;
    private readonly string? defaultKey;
    private readonly HashSet<string> hiddenKeys;
    public static IdentityPreferences Empty { get; } = new([], null, []);
    public IReadOnlyList<YouTubeAccount> Shown { get; }
    public IReadOnlyList<YouTubeAccount> Hidden { get; }
    public YouTubeAccount? Default { get; }

    private IdentityPreferences(IReadOnlyList<YouTubeAccount> accounts, string? defaultKey, IEnumerable<string> hidden)
    {
        all = accounts.ToArray();
        uniqueKeys = all.GroupBy(Key, StringComparer.Ordinal).Where(group => group.Count() == 1)
            .Select(group => group.Key).ToHashSet(StringComparer.Ordinal);
        this.defaultKey = defaultKey;
        hiddenKeys = hidden.ToHashSet(StringComparer.Ordinal);
        var concealed = all.Where(account => uniqueKeys.Contains(Key(account)) && hiddenKeys.Contains(Key(account))).ToArray();
        // If the provider removed every previously shown identity, show the
        // remaining identities rather than trapping the user outside the feed.
        Hidden = concealed.Length == all.Length ? [] : concealed;
        Shown = all.Where(account => !Contains(Hidden, account)).ToArray();
        Default = Shown.FirstOrDefault(account => Key(account) == defaultKey && uniqueKeys.Contains(Key(account)))
            ?? (Shown.Count == 1 ? Shown[0] : null);
    }

    public static string Key(YouTubeAccount account) => account.PageId is null ? "owner" : "page:" + account.PageId;
    public static bool Contains(IReadOnlyList<YouTubeAccount> accounts, YouTubeAccount account) =>
        accounts.Any(candidate => ReferenceEquals(candidate, account));

    public static IdentityPreferences FromSaved(IReadOnlyList<YouTubeAccount> accounts, string? saved)
    {
        if (saved?.StartsWith(Format, StringComparison.Ordinal) != true)
            return new(accounts, saved, []); // Migrate the existing credential-bound choice as the default.
        try
        {
            var fields = JsonSerializer.Deserialize<string?[]>(saved[Format.Length..]);
            if (fields is { Length: > 0 } && fields.Skip(1).All(key => key is not null))
                return new(accounts, fields[0], fields.Skip(1).Select(key => key!));
        }
        catch (JsonException) { }
        return new(accounts, null, []);
    }

    public string Serialize() => Format + JsonSerializer.Serialize(new[] { defaultKey }.Concat(hiddenKeys.Order(StringComparer.Ordinal)));

    public IdentityPreferences? SeedDefault(YouTubeAccount account) => defaultKey is null &&
        Contains(Shown, account) && uniqueKeys.Contains(Key(account)) ? new(all, Key(account), hiddenKeys) : null;

    public bool CanEdit(YouTubeAccount account, IdentityEdit edit) => uniqueKeys.Contains(Key(account)) && (edit switch
    {
        IdentityEdit.MakeDefault => Contains(Shown, account) && !ReferenceEquals(Default, account),
        IdentityEdit.Hide => Contains(Shown, account) && Shown.Any(candidate => !ReferenceEquals(candidate, account) && uniqueKeys.Contains(Key(candidate))),
        IdentityEdit.Show => Contains(Hidden, account),
        _ => false
    });

    public IdentityPreferences? Edit(YouTubeAccount account, IdentityEdit edit, bool replaceSelected)
    {
        if (!CanEdit(account, edit)) return null;
        var key = Key(account);
        // Use the effective hidden set so an explicit edit can recover after the
        // provider removed the previously visible identities.
        var hidden = Hidden.Select(Key).Concat(hiddenKeys.Where(item => !all.Any(candidate => Key(candidate) == item)))
            .ToHashSet(StringComparer.Ordinal);
        var nextDefault = defaultKey ?? (Default is null ? null : Key(Default));
        if (edit == IdentityEdit.MakeDefault) nextDefault = key;
        if (edit == IdentityEdit.Show) hidden.Remove(key);
        if (edit == IdentityEdit.Hide)
        {
            hidden.Add(key);
            if (key == nextDefault || Default is null && (replaceSelected || Shown.Count == 2))
                nextDefault = Shown.FirstOrDefault(candidate => !ReferenceEquals(candidate, account) && uniqueKeys.Contains(Key(candidate))) is { } fallback
                    ? Key(fallback) : null;
        }
        return new(all, nextDefault, hidden);
    }
}

internal sealed partial class SessionController
{
    public IdentityPreferences Identities { get; private set; } = IdentityPreferences.Empty;

    private void SeedIdentityDefault(YouTubeSession current, YouTubeAccount account)
    {
        if (Identities.SeedDefault(account) is not { } next) return;
        try
        {
            if (SaveIdentityPreferences(current, next)) Identities = next;
        }
        catch (Exception error) when (IsIdentityStorageFailure(error)) { /* Automatic seeding is optional. */ }
    }

    private static bool IsIdentityStorageFailure(Exception error) => error is
        InvalidOperationException or UnauthorizedAccessException or System.Runtime.InteropServices.COMException or ArgumentException;

    private bool SaveIdentityPreferences(YouTubeSession current, IdentityPreferences next) =>
        store.TrySaveAccountSelection(current.RefreshToken, SelectionPrefix(current.RefreshToken) + next.Serialize());

    public async Task<string?> EditIdentityAsync(string loginId, IdentityPreferences snapshot, YouTubeAccount account, IdentityEdit edit)
    {
        var currentEpoch = epoch.Snapshot();
        (long Id, CancellationToken Token)? replacement = null;
        YouTubeAccount? fallback = null;
        string? failure = null;
        epoch.Commit(currentEpoch.Id, () =>
        {
            if (Phase != SessionPhase.SignedIn || View == BrowseView.Settings || ActiveLoginId != loginId ||
                !ReferenceEquals(snapshot, Identities) || session is not { } current ||
                !SavedLogins.Any(login => login.Id == loginId && CanRestoreLogin(login))) return;
            bool replaceSelected = edit == IdentityEdit.Hide && ReferenceEquals(SelectedAccount, account);
            if (snapshot.Edit(account, edit, replaceSelected) is not { } next) return;
            const string saveFailure = "Windows could not save these identity settings. No changes were made.";
            try
            {
                if (!SaveIdentityPreferences(current, next)) { failure = saveFailure; return; }
            }
            catch (Exception error) when (IsIdentityStorageFailure(error))
            {
                failure = saveFailure;
                return;
            }
            Identities = next;
            if (replaceSelected || SelectedAccount is null && next.Shown.Count == 1)
            {
                replacement = epoch.Begin();
                SelectedAccount = fallback = next.Default ?? next.Shown[0];
                ClearFeed();
            }
            else Changed?.Invoke();
        });
        if (replacement is { } op && fallback is not null)
        {
            try { await FetchHistoryAsync(fallback, append: false, switching: false, restoring: op); }
            finally { Finish(op.Id); }
        }
        return failure;
    }
}
