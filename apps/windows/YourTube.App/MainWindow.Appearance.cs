using System.Runtime.InteropServices;
using EveryoneSoftware.WindowsCommon;
using Microsoft.UI;
using Microsoft.UI.System;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Media;
using Microsoft.UI.Xaml.Media.Imaging;
using Windows.UI;
using Windows.UI.ViewManagement;

namespace YourTube.App;

internal sealed partial class MainWindow
{
    private static readonly string AppearancePath = Path.Combine(DeviceIdentity.ProfileDirectory, "appearance.txt");
    private ThemeSettings? appearanceAccessibility;
    private readonly UISettings appearanceSystemColors = new();
    private TuberTheme theme;
    private readonly SolidColorBrush activeRailBackground = new();
    private readonly SolidColorBrush activeRailText = new();
    private readonly SolidColorBrush cardAccent = new();
    private readonly SolidColorBrush avatarAccent = new();
    private readonly SolidColorBrush avatarText = new();
    private readonly SolidColorBrush cardRaised = new();
    private readonly SolidColorBrush cardMuted = new();
    private readonly SolidColorBrush cardLine = new();

    private void InitializeAppearance()
    {
        appearanceAccessibility = ThemeSettings.CreateForWindowId(AppWindow.Id);
        theme = AppearancePreference.Load(AppearancePath);
        var chooser = C<ComboBox>("AppearanceTheme");
        chooser.SelectedIndex = (int)theme;
        ApplyAppearance();
        chooser.SelectionChanged += (_, _) =>
        {
            if (closed || chooser.SelectedIndex is not (0 or 1)) return;
            theme = (TuberTheme)chooser.SelectedIndex;
            ApplyAppearance();
            var status = C<TextBlock>("AppearanceStatus");
            bool saved = AppearancePreference.TrySave(AppearancePath, theme);
            status.Text = saved ? "" : "Theme changed for this session, but couldn't be saved.";
            status.Visibility = saved ? Visibility.Collapsed : Visibility.Visible;
        };
        appearanceAccessibility.Changed += ContrastChanged;
        appearanceSystemColors.ColorValuesChanged += SystemColorsChanged;
    }

    private void DisposeAppearance()
    {
        if (appearanceAccessibility is not null)
            appearanceAccessibility.Changed -= ContrastChanged;
        appearanceSystemColors.ColorValuesChanged -= SystemColorsChanged;
    }

    private void ContrastChanged(ThemeSettings _, object args) => QueueSystemAppearance();
    private void SystemColorsChanged(UISettings _, object args) => QueueSystemAppearance();

    private void QueueSystemAppearance() => DispatcherQueue.TryEnqueue(() =>
    {
        if (!closed) ApplySystemAppearance();
    });

    private void ApplyAppearance()
    {
        var palette = TuberPalette.For(theme);
        var shell = (ResourceDictionary)root.Resources.ThemeDictionaries["Default"];
        TuberPalette.Set(shell, palette.Surface, "TuberSurface", "TuberOnAccent", "PlayerAccountCheckBrush",
            "SolidBackgroundFillColorBaseBrush", "TextOnAccentFillColorPrimaryBrush", "TextOnAccentFillColorSecondaryBrush");
        TuberPalette.Set(shell, palette.Raised, "TuberRaised", "CardBackgroundFillColorDefaultBrush");
        TuberPalette.Set(shell, palette.Line, "TuberLine", "CardStrokeColorDefaultBrush", "DividerStrokeColorDefaultBrush");
        TuberPalette.Set(shell, palette.Accent, "TuberAccent", "PlayerAccountAccentBrush", "AccentTextFillColorPrimaryBrush", "AccentFillColorDefaultBrush");
        TuberPalette.Set(shell, palette.Text, "TuberText");
        TuberPalette.Set(shell, palette.Muted, "TuberMuted");
        TuberPalette.Set(shell, palette.Select, "TuberSelected");
        TuberPalette.Set(shell, palette.AccentHover, "AccentFillColorSecondaryBrush");
        TuberPalette.Set(shell, palette.AccentPressed, "AccentFillColorTertiaryBrush");

        var transport = (ResourceDictionary)C<StackPanel>("PlayerTransport").Resources.ThemeDictionaries["Default"];
        TuberPalette.Set(transport, palette.Accent, "SliderTrackValueFill", "SliderThumbBackground");
        TuberPalette.Set(transport, palette.Line, "SliderOuterThumbBackground");
        TuberPalette.Set(transport, palette.Track, "SliderTrackFill", "SliderThumbBorderBrush");
        updatesPanel.ApplyPalette(palette.Raised, palette.Line, palette.Accent, palette.Select, palette.Surface, palette.Muted);
        ApplySystemAppearance();

        // The executable and installer keep Root Cellar; the running taskbar button follows the theme.
        var iconPath = Path.Combine(AppContext.BaseDirectory, "Assets", palette.Icon);
        AppWindow.SetIcon(iconPath);
        AppWindow.SetTaskbarIcon(iconPath);
        C<Image>("BrandIcon").Source = new BitmapImage(new Uri($"ms-appx:///Assets/{palette.Artwork}")) { DecodePixelWidth = 64 };
    }

    private void ApplySystemAppearance()
    {
        var palette = TuberPalette.For(theme);
        bool contrast = appearanceAccessibility?.HighContrast == true;
        // WinUI theme resources handle the XAML automatically. Programmatic cards and native
        // caption buttons consume the same system window/highlight roles when contrast is on.
        Color surface = contrast ? SystemColor(SystemRole.Window) : palette.Surface;
        Color text = contrast ? SystemColor(SystemRole.WindowText) : palette.Text;
        Color selected = contrast ? SystemColor(SystemRole.Highlight) : palette.Select;
        Color muted = contrast ? text : palette.Muted;
        activeRailBackground.Color = selected;
        activeRailText.Color = contrast ? SystemColor(SystemRole.HighlightText) : palette.Accent;
        cardRaised.Color = contrast ? surface : palette.Raised;
        cardAccent.Color = contrast ? text : palette.Accent;
        avatarAccent.Color = contrast ? SystemColor(SystemRole.Highlight) : palette.Accent;
        avatarText.Color = contrast ? SystemColor(SystemRole.HighlightText) : palette.Surface;
        cardMuted.Color = muted;
        cardLine.Color = contrast ? text : palette.Line;
        titleBar.SetColors(new TitleBarColors(surface, text, surface, muted));
    }

    private enum SystemRole { Window = 5, WindowText = 8, Highlight = 13, HighlightText = 14 }

    private static Color SystemColor(SystemRole role)
    {
        uint color = GetSysColor((int)role);
        return ColorHelper.FromArgb(255, (byte)color, (byte)(color >> 8), (byte)(color >> 16));
    }

    [DllImport("user32.dll", ExactSpelling = true)]
    private static extern uint GetSysColor(int index);
}

internal sealed record TuberPalette(Color Surface, Color Raised, Color Text, Color Muted, Color Accent,
    Color Line, Color Select, Color Track, Color AccentHover, Color AccentPressed, string Artwork, string Icon)
{
    private static readonly TuberPalette RootCellar = new(Rgb(0x22291f), Rgb(0x2b3528), Rgb(0xf2f1e4), Rgb(0xc5cbba),
        Rgb(0xc8df9f), Rgb(0x465342), Rgb(0x3b4c33), Rgb(0x667260), Rgb(0xbed593), Rgb(0xaec383), "tuber-root-cellar.png", "Tuber.ico");
    private static readonly TuberPalette EmberYam = new(Rgb(0x251e25), Rgb(0x332632), Rgb(0xfff1ec), Rgb(0xd7becd),
        Rgb(0xffc19c), Rgb(0x574354), Rgb(0x503747), Rgb(0x796476), Rgb(0xf5b591), Rgb(0xe6a786), "tuber-ember-yam.png", "TuberEmberYam.ico");

    internal static TuberPalette For(TuberTheme theme) => theme == TuberTheme.EmberYam ? EmberYam : RootCellar;

    // Keeping brush identity is what updates already realized controls without rebuilding their tree.
    internal static void Set(ResourceDictionary dictionary, Color value, params string[] keys)
    {
        foreach (var key in keys) ((SolidColorBrush)dictionary[key]).Color = value;
    }

    private static Color Rgb(uint rgb) => ColorHelper.FromArgb(255, (byte)(rgb >> 16), (byte)(rgb >> 8), (byte)rgb);
}