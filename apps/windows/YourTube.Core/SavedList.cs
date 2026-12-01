namespace YourTube.Core;

public enum SavedListVisibility { Private, Unlisted, Public }

public sealed record SavedList(string Id, string Title, SavedListVisibility? Visibility, bool? ContainsVideo)
{
    public Uri? ThumbnailUri { get; init; }
}
