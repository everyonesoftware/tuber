using System.Xml.Linq;
using YourTube.App;
using YourTube.Playback;

internal static class SponsorBlockTests
{
    public static async Task Run(string root, bool wiring)
    {
        var defaults = new SponsorBlockPreference();
        Check(!defaults.Enabled && defaults.LookupCategories().Length == 0, "fresh profiles never look up segments");
        var enabled = defaults with { Enabled = true };
        Check(enabled.Mode("sponsor") == SponsorMode.Ask && enabled.LookupCategories().SequenceEqual(["sponsor"]),
            "Sponsors alone defaults to Ask to skip after opt-in");
        Check(SponsorBlockClient.Categories.Select(c => SponsorBlockVisit.ActionText(c.Id)).SequenceEqual([
                "Skip sponsor", "Skip intro", "Skip outro", "Skip self-promotion", "Skip interaction reminder",
                "Skip preview or recap", "Skip filler", "Skip non-music section"]) && SponsorBlockVisit.ActionText(null) == "Undo skip",
            "one action label per category uses natural singular wording, and Undo is explicit");
        var mixed = enabled.WithMode("sponsor", SponsorMode.Auto).WithMode("intro", SponsorMode.Ask);
        Check(mixed.LookupCategories().SequenceEqual(["sponsor", "intro"]), "Ask categories participate in lookup");
        var path = Path.Combine(Path.GetTempPath(), "tuber-sponsor-" + Guid.NewGuid().ToString("N"));
        try
        {
            Check(!SponsorBlockPreference.Load(path).Enabled, "missing preference fails closed");
            Check(mixed.TrySave(path) && SponsorBlockPreference.Load(path).Mode("intro") == SponsorMode.Ask &&
                SponsorBlockPreference.Load(path).Mode("sponsor") == SponsorMode.Auto &&
                SponsorBlockPreference.Load(path).Enabled, "settings survive restart");
            Check((mixed with { Enabled = false }).TrySave(path) && !SponsorBlockPreference.Load(path).Enabled &&
                SponsorBlockPreference.Load(path).Mode("intro") == SponsorMode.Ask, "opt-out retains category choices");
            File.WriteAllText(path, "1|1|2|1|0|0|0|0|0|999");
            Check(!SponsorBlockPreference.Load(path).Enabled, "corrupt preference never opts in");
        }
        finally { File.Delete(path); }

        var owner = new object();
        var first = new TaskCompletionSource<IReadOnlyList<SponsorSegment>>(TaskCreationOptions.RunContinuationsAsynchronously);
        var second = new TaskCompletionSource<IReadOnlyList<SponsorSegment>>(TaskCreationOptions.RunContinuationsAsynchronously);
        var state = new SponsorBlockVisit();
        var sponsor = new SponsorSegment("sponsor", 1, 5);
        var intro = new SponsorSegment("intro", 5, 9);
        var overlap = new SponsorSegment("sponsor", 2, 4);
        state.Bind(owner);
        var stale = state.LoadAsync(owner, _ => first.Task);
        var another = new object();
        state.Bind(another);
        var current = state.LoadAsync(another, _ => second.Task);
        first.SetResult([sponsor]);
        Check(!await stale && state.Segments.Count == 0, "late result after replacement cannot change the current visit");
        second.SetResult([sponsor, overlap, intro]);
        Check(await current && state.Segments.Count == 3, "active visit gets its segments");
        Check(state.Find(mixed, .99, 20, canAutoSkip: true) is null, "no skip before the start");
        Check(state.Find(mixed, 2, 20, canAutoSkip: true) == sponsor, "active Auto-skip wins overlap");
        var autoPosition = TimeSpan.FromTicks(21_234_567);
        var duration = TimeSpan.FromSeconds(20);
        Check(state.TrySkip(sponsor, autoPosition, duration, 100) == 5, "active segment seeks to the exact end");
        Check(state.Undo(101) == autoPosition && state.Find(mixed, autoPosition.TotalSeconds, 20, canAutoSkip: true) is null,
            "Auto Undo returns to the exact pre-skip position and suppresses overlapping re-skips");
        Check(state.Undo(101) is null, "Undo is consumed once");
        Check(state.Find(mixed, 5, 20, canAutoSkip: true) == intro && state.Find(enabled, 5, 20, canAutoSkip: true) is null,
            "Ask respects exact boundary and category Off");
        var late = TimeSpan.FromSeconds(8);
        Check(state.TrySkip(intro, TimeSpan.FromSeconds(9), duration, 100) is null && state.TrySkip(intro, late, late, 100) is null,
            "stale prompt or out-of-duration target cannot seek");
        Check(state.TrySkip(intro, late, duration, 100) == 9 && state.Undo(7100) is null, "Undo expires without blocking playback");
        Check(state.Find(mixed, 6, 20, canAutoSkip: true) is null, "backward seeks do not replay consumed skips within a visit");
        state.Bind(null);
        Check(state.Segments.Count == 0, "teardown clears the visit");
        await VerifyPausedOverlap(mixed);
        VerifyTrackMarks();
        if (wiring) VerifyWiring(root);
        Console.WriteLine("PASS: SponsorBlock opt-in, persistence, visit ownership, skip/Undo, action pill and inline track marks.");
    }

    private static async Task VerifyPausedOverlap(SponsorBlockPreference mixed)
    {
        var state = new SponsorBlockVisit();
        var owner = new object();
        var ask = new SponsorSegment("intro", 1, 5);
        var auto = new SponsorSegment("sponsor", 2, 6);
        state.Bind(owner);
        await state.LoadAsync(owner, _ => Task.FromResult<IReadOnlyList<SponsorSegment>>([ask, auto]));
        Check(state.Find(mixed, 3, 20, canAutoSkip: false) == ask, "paused overlap still offers Ask to skip");
        Check(state.Find(mixed, 5, 20, canAutoSkip: false) is null, "paused Auto-only segment does not offer a skip");
        Check(state.Find(mixed, 3, 20, canAutoSkip: true) == auto, "Auto-skip wins the same overlap on resume");
        var askPosition = TimeSpan.FromTicks(37_654_321);
        Check(state.TrySkip(ask, askPosition, TimeSpan.FromSeconds(20), 100) == 5 && state.Undo(101) == askPosition,
            "paused Ask Undo returns to the position at the Skip click, not the segment start");
        Check(state.Find(mixed, askPosition.TotalSeconds, 20, canAutoSkip: true) is null,
            "resuming after Ask Undo plays the original overlap without an immediate Auto skip");
    }

    private static void VerifyTrackMarks()
    {
        SponsorSegment[] segments = [new("sponsor", 10, 30), new("intro", 25, 45), new("outro", 80, 101)];
        var continuous = SponsorTrackMarks.Create(segments, new(0, 500), 5, 100);
        Check(continuous is [{ Start: 50, End: 150 }, { Start: 150, End: 225 }] && continuous[0].Rgb != continuous[1].Rgb,
            "continuous timeline shows distinct exact category spans, gives the first segment precedence in overlaps, and excludes invalid duration");
        var left = SponsorTrackMarks.Create(segments, new(0, 98), 5, 100);
        var right = SponsorTrackMarks.Create(segments, new(102, 298), 5, 100);
        Check(left is [{ Start: 50, End: 98 }] && right is [{ Start: 102, End: 150 }, { Start: 150, End: 225 }] &&
            left[0].Rgb == right[0].Rgb, "a single marker spanning a chapter gap leaves the gap open");
        var colors = SponsorTrackMarks.Create(SponsorBlockClient.Categories.Select((c, i) => new SponsorSegment(c.Id, i, i + 1)).ToArray(),
            new(0, 10), 1, 10);
        Check(colors.Select(c => c.Rgb).Distinct().Count() == SponsorBlockClient.Categories.Count &&
            SponsorTrackMarks.Create([], new(0, 500), 5, 100).Length == 0, "each supported category has its own color; empty visits have no marks");
    }

    private static void VerifyWiring(string root)
    {
        var app = Path.Combine(root, "apps", "windows", "YourTube.App");
        var xml = XDocument.Load(Path.Combine(app, "Shell.xaml"));
        XNamespace x = "http://schemas.microsoft.com/winfx/2006/xaml";
        XElement Named(string name) => xml.Descendants().Single(e => (string?)e.Attribute(x + "Name") == name);
        var master = Named("SponsorBlockEnabled");
        Check((string?)master.Attribute("IsOn") == "False" &&
            Named("SponsorBlockAttribution").Attribute("NavigateUri")?.Value == "https://sponsor.ajay.app/", "opt-in control and clickable attribution");
        var action = Named("SponsorBlockAction");
        Check(action.Name.LocalName == "Button" && action.Parent == Named("PlayerStage") &&
            action.Attribute("Visibility")?.Value == "Collapsed" && action.Attribute("HorizontalAlignment")?.Value == "Right" &&
            action.Attribute("VerticalAlignment")?.Value == "Bottom" && action.Attribute("CornerRadius")?.Value == "22" &&
            action.Descendants().Select(e => e.Name.LocalName).SequenceEqual(["StackPanel", "SymbolIcon", "TextBlock"]) &&
            action.Attribute("AutomationProperties.LiveSetting")?.Value == "Polite",
            "single accessible lower-right action pill with icon and text starts hidden inside the shared stage");
        Check(!xml.Descendants().Any(e => (string?)e.Attribute(x + "Name") is "SponsorBlockNotice" or "SponsorBlockUndo"),
            "the action pill replaces the notice and separate Undo button");
        var seekSurface = Named("PlayerSeekSurface");
        var track = Named("PlayerChapterTrack");
        Check(seekSurface.Elements().SequenceEqual([Named("PlayerSeek"), Named("PlayerChapterFocus"), track, Named("PlayerSeekHitArea")]) &&
            track.Attribute("IsHitTestVisible")?.Value == "False" &&
            track.Elements().SequenceEqual([Named("PlayerChapterSegments"), Named("PlayerChapterThumb")]),
            "SponsorBlock marks share the chapter track beneath the thumb and hit surface, without a second bar");
        var code = File.ReadAllText(Path.Combine(app, "PlaybackSponsorBlock.cs"));
        var captions = File.ReadAllText(Path.Combine(app, "PlaybackCaptions.cs"));
        var layout = File.ReadAllText(Path.Combine(app, "SponsorBlockActionLayout.cs"));
        Check(code.Contains("Symbol.Undo : Symbol.Next", StringComparison.Ordinal) && code.Contains("AutomationProperties.SetName(action, text)", StringComparison.Ordinal) &&
            captions.Contains("SponsorBlockActionLayout.Place", StringComparison.Ordinal) &&
            layout.Contains("transportHeight + 8", StringComparison.Ordinal) && layout.Contains("action.ActualHeight", StringComparison.Ordinal),
            "the pill switches accessible actions and reserves measured space above transport and below captions");
        var seek = File.ReadAllText(Path.Combine(app, "SeekPreview.cs"));
        Check(seek.Contains("SponsorTrackMarks.Create", StringComparison.Ordinal) &&
            seek.Contains("remaining, played, marks", StringComparison.Ordinal) &&
            code.Contains("UpdateChapterTrack();", StringComparison.Ordinal),
            "loaded marks use chapter geometry and the same hovering track height");
        foreach (XElement element in xml.Descendants().Where(e => ((string?)e.Attribute(x + "Name"))?.StartsWith("SponsorBlock", StringComparison.Ordinal) == true))
        {
            string name = (string)element.Attribute(x + "Name")!;
            if (name == "SponsorBlockAttribution") continue;
            Check(code.Contains($"C<{element.Name.LocalName}>(\"{name}\")", StringComparison.Ordinal), "matching runtime lookup for " + name);
        }
        Check(code.Contains("SetUserPlaybackPosition(active, view", StringComparison.Ordinal), "skip and Undo use native seek and History discontinuity");
    }

    private static void Check(bool condition, string detail) => StateTests.Verify(condition, "SponsorBlock: " + detail);
}
