namespace YourTube.Core;

public sealed record SavedListSummary(string Id, string Title);

public sealed record SavedListsPage(IReadOnlyList<SavedListSummary> Lists, string? Continuation, string? Message);
