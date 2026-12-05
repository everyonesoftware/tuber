using System.Runtime.InteropServices;
using System.Runtime.InteropServices.ComTypes;
using System.Text;
using Microsoft.UI.Dispatching;

namespace YourTube.App;

internal sealed partial class TaskbarRelaunch
{
    private static readonly Guid ShellLinkClass = new("00021401-0000-0000-C000-000000000046");
    private static readonly Guid TaskbarListClass = new("56FDF344-FD6D-11D0-958A-006097C9A090");
    private DispatcherQueueTimer? pendingRefresh;
    public string ShortcutStatus { get; private set; } = "not applied";

    private void SyncShortcut(nint hwnd, string root, string processId, string iconPath)
    {
        try
        {
            var programs = Environment.GetFolderPath(Environment.SpecialFolder.Programs);
            if (string.IsNullOrEmpty(programs)) return;
            var path = Path.Combine(programs, "Tuber.lnk");
            if (!File.Exists(path) || (File.GetAttributes(path) & FileAttributes.ReparsePoint) != 0)
            {
                ShortcutStatus = "skipped (managed Start shortcut unavailable)";
                return;
            }
            var link = (IShellLink)CreateShellObject(ShellLinkClass);
            try
            {
                var file = (IPersistFile)link;
                file.Load(path, 0); // STGM_READ; no Resolve, which may retarget the shortcut.
                string expected = Path.Combine(root, "current", "Tuber.exe");
                if (!MatchesShortcut(link, path, expected, processId, out string reason))
                {
                    ShortcutStatus = $"skipped ({reason})";
                    return;
                }
                var currentIcon = new StringBuilder(32768);
                link.GetIconLocation(currentIcon, currentIcon.Capacity, out int index);
                if (index == 0 && string.Equals(currentIcon.ToString(), iconPath, StringComparison.OrdinalIgnoreCase))
                {
                    ShortcutStatus = "already matches theme";
                    return;
                }
                link.SetIconLocation(iconPath, 0);
                file.Save(path, true);
                file.Load(path, 0);
                currentIcon.Clear();
                link.GetIconLocation(currentIcon, currentIcon.Capacity, out index);
                if (index != 0 || !string.Equals(currentIcon.ToString(), iconPath, StringComparison.OrdinalIgnoreCase) ||
                    !MatchesShortcut(link, path, expected, processId, out _))
                {
                    ShortcutStatus = "shortcut readback differed";
                    return;
                }
            }
            finally { Marshal.ReleaseComObject(link); }

            SHChangeNotify(0x2000, 0x1005, path, 0); // SHCNE_UPDATEITEM, SHCNF_PATHW | SHCNF_FLUSH
            ShortcutStatus = "updated Start shortcut";
            // Before first activation Explorer will create the button using the updated shortcut.
            if (IsWindowVisible(hwnd))
                ScheduleTaskbarRefresh(hwnd);
        }
        catch (Exception error) { ShortcutStatus = $"shortcut or taskbar refresh failed (0x{error.HResult:X8})"; }
    }

    private void ScheduleTaskbarRefresh(nint hwnd)
    {
        // Shell notification delivery doesn't mean Explorer has updated the running group.
        var timer = DispatcherQueue.GetForCurrentThread().CreateTimer();
        timer.Interval = TimeSpan.FromSeconds(1);
        timer.IsRepeating = false;
        timer.Tick += (sender, _) =>
        {
            if (!ReferenceEquals(pendingRefresh, sender)) return;
            pendingRefresh = null;
            if (!IsWindowVisible(hwnd)) return;
            try
            {
                RefreshTaskbarButton(hwnd);
                ShortcutStatus = "updated Start shortcut; requested taskbar refresh";
            }
            catch (Exception error) { ShortcutStatus = $"taskbar refresh failed (0x{error.HResult:X8})"; }
        };
        pendingRefresh = timer;
        timer.Start();
    }

    private void CancelTaskbarRefresh()
    {
        pendingRefresh?.Stop();
        pendingRefresh = null;
    }

    private static bool MatchesShortcut(IShellLink link, string path, string expected, string processId, out string reason)
    {
        var target = new StringBuilder(32768);
        link.GetPath(target, target.Capacity, 0, 0); // Read the target without invoking Resolve.
        if (!string.Equals(target.ToString(), expected, StringComparison.OrdinalIgnoreCase))
        {
            reason = "shortcut target differs";
            return false;
        }
        reason = "shortcut app identity differs";
        // Query the Shell namespace's effective identity, as Start does. The raw link's
        // in-memory property store may omit the AppUserModelID read from the disk link.
        dynamic shell = Activator.CreateInstance(Type.GetTypeFromProgID("Shell.Application", throwOnError: true)!)!;
        object? folder = null, item = null;
        try
        {
            folder = shell.NameSpace(Path.GetDirectoryName(path));
            if (folder is null) return false;
            item = ((dynamic)folder).ParseName(Path.GetFileName(path));
            return item is not null && string.Equals(((dynamic)item).ExtendedProperty("System.AppUserModel.ID") as string,
                processId, StringComparison.Ordinal);
        }
        finally
        {
            if (item is not null) Marshal.ReleaseComObject(item);
            if (folder is not null) Marshal.ReleaseComObject(folder);
            Marshal.ReleaseComObject(shell);
        }
    }

    private static void RefreshTaskbarButton(nint hwnd)
    {
        var taskbar = (ITaskbarList)CreateShellObject(TaskbarListClass);
        try
        {
            taskbar.HrInit();
            try { taskbar.DeleteTab(hwnd); }
            finally { taskbar.AddTab(hwnd); }
        }
        finally { Marshal.ReleaseComObject(taskbar); }
    }

    private static object CreateShellObject(Guid clsid) => Activator.CreateInstance(Type.GetTypeFromCLSID(clsid, throwOnError: true)!)!;

    [ComImport, Guid("000214F9-0000-0000-C000-000000000046"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IShellLink
    {
        void GetPath([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder path, int capacity, nint findData, uint flags);
        void GetIDList(out nint pidl);
        void SetIDList(nint pidl);
        void GetDescription([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder text, int capacity);
        void SetDescription([MarshalAs(UnmanagedType.LPWStr)] string text);
        void GetWorkingDirectory([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder path, int capacity);
        void SetWorkingDirectory([MarshalAs(UnmanagedType.LPWStr)] string path);
        void GetArguments([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder text, int capacity);
        void SetArguments([MarshalAs(UnmanagedType.LPWStr)] string text);
        void GetHotkey(out ushort hotkey);
        void SetHotkey(ushort hotkey);
        void GetShowCmd(out int command);
        void SetShowCmd(int command);
        void GetIconLocation([Out, MarshalAs(UnmanagedType.LPWStr)] StringBuilder path, int capacity, out int index);
        void SetIconLocation([MarshalAs(UnmanagedType.LPWStr)] string iconPath, int index);
    }

    [ComImport, Guid("56FDF342-FD6D-11D0-958A-006097C9A090"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface ITaskbarList
    {
        void HrInit();
        void AddTab(nint hwnd);
        void DeleteTab(nint hwnd);
    }

    [DllImport("shell32.dll", ExactSpelling = true, CharSet = CharSet.Unicode)]
    private static extern void SHChangeNotify(int eventId, uint flags, string path, nint unused);

    [DllImport("user32.dll", ExactSpelling = true)]
    [return: MarshalAs(UnmanagedType.Bool)]
    private static extern bool IsWindowVisible(nint hwnd);
}
