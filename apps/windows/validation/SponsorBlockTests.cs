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
        Check(state.TrySkip(sponsor, 2, 20, 100) == 5, "active segment seeks to the exact end");
        Check(state.Undo(101) == 1 && state.Find(mixed, 2, 20, canAutoSkip: true) is null, "Undo returns to the start and suppresses overlapping re-skips");
        Check(state.Undo(101) is null, "Undo is consumed once");
        Check(state.Find(mixed, 5, 20, canAutoSkip: true) == intro && state.Find(enabled, 5, 20, canAutoSkip: true) is null,
            "Ask respects exact boundary and category Off");
        Check(state.TrySkip(intro, 9, 20, 100) is null && state.TrySkip(intro, 8, 8, 100) is null,
            "stale prompt or out-of-duration target cannot seek");
        Check(state.TrySkip(intro, 8, 20, 100) == 9 && state.Undo(7100) is null, "Undo expires without blocking playback");
        Check(state.Find(mixed, 6, 20, canAutoSkip: true) is null, "backward seeks do not replay consumed skips within a visit");
        state.Bind(null);
        Check(state.Segments.Count == 0, "teardown clears the visit");
        await VerifyPausedOverlap(mixed);
        if (wiring) VerifyWiring(root);
        Console.WriteLine("PASS: SponsorBlock opt-in, persistence, visit ownership and skip/undo policy.");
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
        Check(Named("SponsorBlockNotice").Attribute("Visibility")?.Value == "Collapsed" &&
            Named("SponsorBlockAction").Ancestors().Contains(Named("PlayerStage")), "native prompt starts hidden inside Theater and fullscreen stage");
        Check(Named("SponsorBlockMarks").Attribute("IsHitTestVisible")?.Value == "False" &&
            Named("SponsorBlockMarks").Parent == Named("PlayerSeek").Parent, "timeline marks do not intercept the seek hit target");
        var code = File.ReadAllText(Path.Combine(app, "PlaybackSponsorBlock.cs"));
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
