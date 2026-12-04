using System.Xml.Linq;
using YourTube.App;

internal static class AppearanceTests
{
    public static void Run(string root)
    {
        VerifyPreference();
        string app = Path.Combine(root, "apps/windows/YourTube.App");
        var shell = XDocument.Load(Path.Combine(app, "Shell.xaml"));
        XNamespace x = "http://schemas.microsoft.com/winfx/2006/xaml";
        XElement? Find(string name) => shell.Descendants().SingleOrDefault(e => (string?)e.Attribute(x + "Name") == name);
        var brand = Find("AppBrand");
        StateTests.Verify(brand?.Elements().Any(e => (string?)e.Attribute("Text") == "Tuber") == true &&
            Find("BrandIcon")?.Name.LocalName == "Image", "native Tuber lockup includes live artwork");
        var project = XDocument.Load(Path.Combine(app, "YourTube.App.csproj"));
        string? Property(string name) => project.Descendants(name).SingleOrDefault()?.Value;
        StateTests.Verify(Property("AssemblyName") == "Tuber" && Property("Product") == "Tuber" &&
            Property("ApplicationIcon") == "Assets/Tuber.ico", "native Tuber executable and Root Cellar launcher identity");

        var chooser = Find("AppearanceTheme");
        StateTests.Verify(chooser?.Name.LocalName == "ComboBox" && chooser.Ancestors().Contains(Find("SettingsPanel")) &&
            chooser.Elements().Select(e => (string?)e.Attribute("Content")).SequenceEqual(new[] { "Root Cellar", "Ember Yam" }),
            "both approved themes are keyboard-selectable in native Settings");
        var theme = File.ReadAllText(Path.Combine(app, "MainWindow.Appearance.cs"));
        StateTests.Verify(theme.Contains("chooser.SelectionChanged +=") && theme.Contains("ApplyAppearance();") &&
            theme.Contains("titleBar.SetColors(") && theme.Contains("ApplyThemeIcons(palette.Icon)") && theme.Contains("AppearancePreference.TrySave"),
            "theme selection updates the existing window, caption, and icon and persists immediately");
        StateTests.Verify(!theme.Contains("new MainWindow") && !theme.Contains("XamlReader.Load") && !theme.Contains("RenderSession") &&
            !theme.Contains("NavigateAsync"), "appearance applies without recreating UI, routing, or reloading account state");
        var resources = shell.Root!.Elements().First(e => e.Name.LocalName == "Grid.Resources");
        string? Color(string dictionary, string key) => (string?)resources.Descendants().First(e => (string?)e.Attribute(x + "Key") == dictionary)
            .Elements().SingleOrDefault(e => (string?)e.Attribute(x + "Key") == key)?.Attribute("Color");
        StateTests.Verify(Color("Default", "TuberSurface") == "#22291f" && Color("Default", "TuberAccent") == "#c8df9f" &&
            Color("HighContrast", "TuberSurface") == "{ThemeResource SystemColorWindowColor}" &&
            Color("HighContrast", "TuberAccent") == "{ThemeResource SystemColorHighlightColor}" &&
            theme.Contains("ThemeSettings.CreateForWindowId(AppWindow.Id)") &&
            theme.Contains("appearanceAccessibility.Changed += ContrastChanged") &&
            theme.Contains("appearanceAccessibility.Changed -= ContrastChanged") && !theme.Contains("HighContrastChanged"),
            "Root Cellar defaults delegate contrast colors and updates to Windows");
        var normal = resources.Descendants().First(e => (string?)e.Attribute(x + "Key") == "Default");
        StateTests.Verify(normal.Elements().All(e => Color("HighContrast", (string)e.Attribute(x + "Key")!)?.StartsWith("{ThemeResource SystemColor") == true),
            "every themed shell brush uses a system color role in high contrast");
        Console.WriteLine("PASS: Tuber branding, native theme wiring and contrast resources.");
    }

    private static void VerifyPreference()
    {
        var profile = Directory.CreateTempSubdirectory("tuber-appearance-");
        try
        {
            var path = Path.Combine(profile.FullName, "settings", "appearance.txt");
            StateTests.Verify(AppearancePreference.Load(path) == TuberTheme.RootCellar, "new profiles default to Root Cellar");
            StateTests.Verify(AppearancePreference.TrySave(path, TuberTheme.EmberYam) &&
                File.ReadAllText(path) == "ember-yam" && AppearancePreference.Load(path) == TuberTheme.EmberYam,
                "Ember Yam survives independent preference load");
            StateTests.Verify(AppearancePreference.TrySave(path, TuberTheme.RootCellar) &&
                File.ReadAllText(path) == "root-cellar" && AppearancePreference.Load(path) == TuberTheme.RootCellar,
                "returning to Root Cellar replaces the prior choice");
            File.WriteAllText(path, "ember-yam\n" + new string('x', 64));
            StateTests.Verify(AppearancePreference.Load(path) == TuberTheme.RootCellar, "malformed preference safely defaults");
            var blocked = Directory.CreateDirectory(Path.Combine(profile.FullName, "locked"));
            var destination = blocked.CreateSubdirectory("appearance.txt");
            StateTests.Verify(!AppearancePreference.TrySave(destination.FullName, TuberTheme.EmberYam) &&
                blocked.GetFileSystemInfos().Select(item => item.Name).SequenceEqual(new[] { "appearance.txt" }) && destination.Exists,
                "write failure preserves existing destination and cleans only staging");
        }
        finally { profile.Delete(recursive: true); }
        Console.WriteLine("PASS: appearance preference defaults, saves, reloads, and handles malformed or unavailable storage.");
    }
}