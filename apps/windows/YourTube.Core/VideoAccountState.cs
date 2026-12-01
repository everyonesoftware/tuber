namespace YourTube.Core;

public enum VideoAccountAction { Like, WatchLater }

public sealed record VideoAccountState(bool? IsLiked, bool? IsInWatchLater);
