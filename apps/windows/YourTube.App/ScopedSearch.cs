using YourTube.Core;

namespace YourTube.App;

// UI-thread state. Home is remote; private views only project their loaded snapshot.
internal sealed class ScopedSearch(Func<string, CancellationToken, Task<IReadOnlyList<HistoryVideo>>> findPublic) : IDisposable
{
    private object? owner;
    private BrowseView view;
    private IReadOnlyList<HistoryVideo> source = [];
    private CancellationTokenSource? pending;
    private CancellationTokenSource? historyPaging;
    // -1 fills the initial viewport. An edge gesture asks for content beyond the old extent.
    private double? historyEdge;
    public bool HasHistoryDemand => historyEdge.HasValue;
    public CancellationToken HistoryPagingToken => historyPaging?.Token ?? new CancellationToken(canceled: true);
    public string Query { get; private set; } = "";
    public bool Active => Query.Length != 0;
    public bool Busy => pending is not null;
    public bool Failed { get; private set; }
    public IReadOnlyList<HistoryVideo> Videos { get; private set; } = [];

    public bool Bind(object? identity, BrowseView scope, IReadOnlyList<HistoryVideo> snapshot)
    {
        bool changed = !ReferenceEquals(owner, identity) || view != scope;
        if (changed) Clear();
        owner = identity;
        view = scope;
        if (!ReferenceEquals(source, snapshot))
        {
            source = snapshot;
            if (Active && view != BrowseView.Home) Project();
        }
        return changed;
    }

    public async Task SubmitAsync(string text)
    {
        if (owner is null || view == BrowseView.Settings) return;
        Clear();
        Query = text.Trim();
        if (!Active) return;
        if (view != BrowseView.Home)
        {
            if (view == BrowseView.History)
            {
                historyPaging = new();
                historyEdge = -1;
            }
            Project();
            return;
        }
        using var request = new CancellationTokenSource();
        pending = request;
        try
        {
            var results = await findPublic(Query, request.Token);
            if (ReferenceEquals(request, pending)) Videos = results;
        }
        catch (Exception)
        {
            if (ReferenceEquals(request, pending)) Failed = true;
        }
        finally
        {
            if (ReferenceEquals(request, pending)) pending = null;
        }
    }

    private void Project()
    {
        var words = Query.Split((char[]?)null, StringSplitOptions.RemoveEmptyEntries);
        var matches = source.Where(video => words.All(word => video.Title.Contains(word, StringComparison.OrdinalIgnoreCase) ||
            video.Channel.Contains(word, StringComparison.OrdinalIgnoreCase))).ToArray();
        // A feed continuation with no new matches must not replace the playback queue snapshot.
        if (!Videos.SequenceEqual(matches, ReferenceEqualityComparer.Instance)) Videos = matches;
    }

    public bool NeedHistoryPage(double viewport, double extent, double remaining, bool edgeInput)
    {
        if (!Active || view != BrowseView.History || viewport <= 0) return false;
        if (edgeInput && remaining <= 1 && historyEdge is null)
        {
            historyPaging ??= new();
            historyEdge = extent;
        }
        if (historyEdge is not double edge) return false;
        if (extent >= viewport - 1 && (edge < 0 || extent > edge + 1)) historyEdge = null;
        return historyEdge.HasValue;
    }

    public string GetHistoryStatus(bool busy, bool canPage, bool pageFailed, string feedStatus)
    {
        if (!Active || view != BrowseView.History) return "";
        var progress = $"{Videos.Count:N0} {(Videos.Count == 1 ? "match" : "matches")} · {source.Count:N0} {(source.Count == 1 ? "video" : "videos")} checked";
        // One search can span several requests and the layout passes between them.
        if (HasHistoryDemand && (busy || (canPage && !pageFailed)))
            return $"Searching history… · {progress}";
        if (!busy && !string.IsNullOrWhiteSpace(feedStatus)) return $"{progress} · {feedStatus}";
        if (canPage && !pageFailed) return $"{progress} · Scroll down at the bottom to search farther.";
        return $"{progress} · No more history returned by YouTube.";
    }

    public void PauseHistoryPaging()
    {
        var obsolete = historyPaging;
        historyPaging = null;
        historyEdge = null;
        obsolete?.Cancel();
        obsolete?.Dispose();
    }

    public void Clear()
    {
        PauseHistoryPaging();
        var obsolete = pending;
        pending = null;
        Query = "";
        Videos = [];
        Failed = false;
        obsolete?.Cancel();
    }

    public void Dispose() { Clear(); owner = null; source = []; }
}
