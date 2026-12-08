using YourTube.Playback;

namespace YourTube.App;

internal sealed class SponsorBlockVisit
{
    private object? owner;
    private CancellationTokenSource? request;
    private readonly HashSet<SponsorSegment> consumed = [];
    private (SponsorSegment Segment, TimeSpan Origin)? lastSkip;
    private long undoUntil;

    public IReadOnlyList<SponsorSegment> Segments { get; private set; } = [];
    public bool LookupStarted { get; private set; }

    public bool Bind(object? catalog)
    {
        if (ReferenceEquals(owner, catalog)) return false;
        var previous = request;
        request = null;
        owner = catalog;
        LookupStarted = false;
        Segments = [];
        consumed.Clear();
        ClearUndo();
        previous?.Cancel();
        return true;
    }

    // Called on the UI dispatcher; replacement invalidates ownership before cancellation.
    public async Task<bool> LoadAsync(object catalog, Func<CancellationToken, Task<IReadOnlyList<SponsorSegment>>> fetch)
    {
        if (!ReferenceEquals(owner, catalog) || LookupStarted) return false;
        LookupStarted = true;
        using var operation = new CancellationTokenSource();
        request = operation;
        IReadOnlyList<SponsorSegment> result;
        try { result = await fetch(operation.Token); }
        catch (OperationCanceledException) { result = []; }
        if (!ReferenceEquals(request, operation) || !ReferenceEquals(owner, catalog)) return false;
        request = null;
        Segments = result;
        return true;
    }

    public SponsorSegment? Find(SponsorBlockPreference preference, double position, double duration, bool canAutoSkip)
    {
        if (!preference.Enabled) return null;
        SponsorSegment? ask = null;
        foreach (var segment in Segments)
        {
            if (!Eligible(segment, position, duration)) continue;
            var mode = preference.Mode(segment.Category);
            if (mode == SponsorMode.Auto && canAutoSkip) return segment;
            if (mode == SponsorMode.Ask) ask ??= segment;
        }
        return ask;
    }

    private bool Eligible(SponsorSegment segment, double position, double duration) =>
        position >= segment.Start && position < segment.End && segment.End <= duration && !consumed.Contains(segment);

    public double? TrySkip(SponsorSegment segment, TimeSpan position, TimeSpan duration, long now)
    {
        if (!Segments.Contains(segment) || !Eligible(segment, position.TotalSeconds, duration.TotalSeconds)) return null;
        consumed.Add(segment);
        lastSkip = (segment, position);
        undoUntil = now + 7_000;
        return segment.End;
    }

    public bool CanUndo(long now) => lastSkip is not null && now < undoUntil;

    public static string ActionText(string? category) => category switch
    {
        null => "Undo skip",
        "sponsor" => "Skip sponsor",
        "intro" => "Skip intro",
        "outro" => "Skip outro",
        "selfpromo" => "Skip self-promotion",
        "interaction" => "Skip interaction reminder",
        "preview" => "Skip preview or recap",
        "filler" => "Skip filler",
        "music_offtopic" => "Skip non-music section",
        _ => "Skip segment"
    };

    public TimeSpan? Undo(long now)
    {
        if (!CanUndo(now) || lastSkip is not { } skipped) return null;
        ClearUndo();
        // Suppress other active overlaps for this visit so Undo cannot immediately skip again.
        foreach (var segment in Segments)
            if (segment.Start < skipped.Segment.End && segment.End > skipped.Segment.Start) consumed.Add(segment);
        return skipped.Origin;
    }

    public void ClearUndo() => lastSkip = null;
}