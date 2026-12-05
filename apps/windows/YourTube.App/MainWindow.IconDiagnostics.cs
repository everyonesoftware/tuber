using System.Reflection;
using System.Runtime.InteropServices;
using System.Security.Cryptography;
using Microsoft.UI.Xaml.Controls;

namespace YourTube.App;

internal sealed partial class MainWindow
{
    private string windowIconResult = "not applied";
    private string taskbarIconResult = "not applied";
    private readonly TaskbarRelaunch taskbarRelaunch = new();

    private void InitializeIconDiagnostics()
    {
        C<Expander>("IconDiagnostics").Expanding += (_, _) => RefreshIconDiagnostics();
        C<Button>("RefreshIconDiagnosticsButton").Click += (_, _) => RefreshIconDiagnostics();
    }

    private void ApplyThemeIcons(string asset)
    {
        var iconPath = Path.Combine(AppContext.BaseDirectory, "Assets", asset);
        windowIconResult = IconCall(() => AppWindow.SetIcon(iconPath));
        taskbarIconResult = IconCall(() => AppWindow.SetTaskbarIcon(iconPath));
        taskbarRelaunch.Apply(WinRT.Interop.WindowNative.GetWindowHandle(this), iconPath);
        StartupDiagnostics.IconStatus(taskbarRelaunch.ShortcutStatus);
        if (C<Expander>("IconDiagnostics").IsExpanded) RefreshIconDiagnostics();
    }

    private void ClearTaskbarRelaunch() => taskbarRelaunch.Clear(WinRT.Interop.WindowNative.GetWindowHandle(this));

    private void RestoreTaskbarRelaunch()
    {
        if (!closed) ApplyThemeIcons(TuberPalette.For(theme).Icon);
    }

    private void RefreshIconDiagnostics()
    {
        if (closed) return;
        var themeName = theme == TuberTheme.EmberYam ? "Ember Yam" : "Root Cellar";
        var asset = TuberPalette.For(theme).Icon;
        var version = typeof(MainWindow).Assembly.GetCustomAttribute<AssemblyInformationalVersionAttribute>()?.InformationalVersion ?? "unknown";
        var hwnd = WinRT.Interop.WindowNative.GetWindowHandle(this);
        var dpi = GetDpiForWindow(hwnd);
        const uint getIcon = 0x007F; // WM_GETICON
        string WindowIcon(int size) => SendMessageW(hwnd, getIcon, size, (nint)dpi) != 0 ? "present" : "not returned";
        C<TextBlock>("IconDiagnosticsText").Text = $"""
            Tuber build: {version}
            Windows: {Environment.OSVersion.Version}; window DPI: {dpi}
            Theme: {themeName}
            Asset: {asset} ({DescribeIconAsset(asset)})
            Window API: {windowIconResult}
            Taskbar API: {taskbarIconResult}
            Shell relaunch: {taskbarRelaunch.Status}
            Start shortcut: {taskbarRelaunch.ShortcutStatus}
            Window icon handles: large {WindowIcon(1)}, small {WindowIcon(0)}, small fallback {WindowIcon(2)}
            Process AppUserModelID: {DescribeIconGrouping()}

            These checks do not read the icon actually drawn by the taskbar.
            """;
    }

    private static string IconCall(Action apply)
    {
        try { apply(); return "returned successfully"; }
        // Only show HRESULT, not exception messages, which may include full local paths.
        catch (Exception error) { return $"failed (0x{error.HResult:X8})"; }
    }

    private static string DescribeIconAsset(string asset)
    {
        try
        {
            using var file = File.OpenRead(Path.Combine(AppContext.BaseDirectory, "Assets", asset));
            return $"{file.Length} bytes; SHA-256 {Convert.ToHexString(SHA256.HashData(file))}";
        }
        catch (FileNotFoundException) { return "missing"; }
        catch (DirectoryNotFoundException) { return "missing"; }
        catch (IOException error) { return $"unreadable (0x{error.HResult:X8})"; }
        catch (UnauthorizedAccessException) { return "access denied"; }
    }

    private static string DescribeIconGrouping()
    {
        var id = TaskbarRelaunch.ReadProcessId(out int result);
        const int noApplication = unchecked((int)0x80070490); // HRESULT_FROM_WIN32(ERROR_NOT_FOUND)
        const int notSetOnTestedWindows = unchecked((int)0x80004005); // E_FAIL with null ID observed without an explicit ID.
        return result switch
        {
            0 when id is not null => "explicit ID present",
            noApplication => "no explicit process ID (Windows may infer grouping)",
            notSetOnTestedWindows when id is null => "no explicit ID returned (0x80004005; Windows may infer grouping)",
            _ => $"query returned 0x{result:X8}",
        };
    }

    [DllImport("user32.dll", ExactSpelling = true)]
    private static extern nint SendMessageW(nint hwnd, uint message, nint wParam, nint lParam);

    [DllImport("user32.dll", ExactSpelling = true)]
    private static extern uint GetDpiForWindow(nint hwnd);
}
