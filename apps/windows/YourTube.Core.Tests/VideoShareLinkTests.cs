using Xunit;

namespace YourTube.Core.Tests;

public sealed class VideoShareLinkTests
{
    [Theory]
    [InlineData(null)]
    [InlineData("")]
    [InlineData("1234567890")]
    [InlineData("123456789012")]
    [InlineData("aB3_-defG01\n")]
    [InlineData("1234567890é")]
    [InlineData("123456789&x")]
    [InlineData("https://example.invalid/media?sig=fixture")]
    public void RejectsAnythingOtherThanAnExactVideoId(string? invalidId)
    {
        Assert.Null(VideoShareLink.Build(invalidId!, false, null));
        Assert.Null(VideoShareLink.Build(invalidId!, true, TimeSpan.FromSeconds(3)));
    }

    private const string Id = "aB3_-defG01";

    [Theory]
    [InlineData(false, 1389999999L, "https://www.youtube.com/watch?v=aB3_-defG01&t=138s")]
    [InlineData(true, 1389999999L, "https://youtu.be/aB3_-defG01?t=138s")]
    [InlineData(true, 0L, "https://youtu.be/aB3_-defG01?t=0s")]
    [InlineData(true, long.MinValue, "https://youtu.be/aB3_-defG01?t=0s")]
    [InlineData(false, long.MaxValue, "https://www.youtube.com/watch?v=aB3_-defG01&t=922337203685s")]
    public void IncludesNonnegativeWholeSecondsWhenPositionSupplied(bool shortLink, long ticks, string expected) =>
        Assert.Equal(expected, VideoShareLink.Build(Id, shortLink, TimeSpan.FromTicks(ticks)));

    [Theory]
    [InlineData(false, "https://www.youtube.com/watch?v=aB3_-defG01")]
    [InlineData(true, "https://youtu.be/aB3_-defG01")]
    public void BuildsPublicLinkWithoutPosition(bool shortLink, string expected) =>
        Assert.Equal(expected, VideoShareLink.Build(Id, shortLink, null));
}
