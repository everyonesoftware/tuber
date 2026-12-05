using System.Runtime.InteropServices;
using System.Security.Cryptography;
using Velopack.Locators;

namespace YourTube.App;

internal sealed partial class TaskbarRelaunch
{
    private const uint RelaunchCommand = 2, RelaunchIcon = 3, RelaunchName = 4, AppId = 5;
    private static readonly Guid AppModel = new("9F4C2855-9F79-4B39-A8D0-E1D42DE1D5F3");
    private uint owned;
    public string Status { get; private set; } = "not applied";

    public void Apply(nint hwnd, string iconPath)
    {
        CancelTaskbarRefresh();
        try
        {
            var locator = VelopackLocator.Current;
            var processId = ReadProcessId(out _);
            if (locator.RootAppDir is not { } root || string.IsNullOrEmpty(processId) ||
                !string.Equals(locator.AppUserModelId, processId, StringComparison.Ordinal))
            {
                Status = "skipped (no matching installed process identity)";
                ShortcutStatus = Status;
                return;
            }
            var launcher = Path.Combine(root, "Tuber.exe");
            using var artwork = File.OpenRead(iconPath);
            var hash = Convert.ToHexString(SHA256.HashData(artwork));
            var shellIcon = Path.Combine(AppContext.BaseDirectory, "Assets", "Shell", hash + ".dll");
            if (!File.Exists(launcher) || !File.Exists(shellIcon))
            {
                Status = "skipped (installed launcher or Shell icon unavailable)";
                ShortcutStatus = Status;
                return;
            }
            ApplyProperties(hwnd, processId, $"\"{launcher}\"", shellIcon + ",0");
            SyncShortcut(hwnd, root, processId, shellIcon);
        }
        catch (Exception error) { Status = $"failed (0x{error.HResult:X8})"; }
    }

    private void ApplyProperties(nint hwnd, string processId, string command, string iconResource)
    {
        var store = OpenStore(hwnd);
        try
        {
            if (owned == 0)
                for (uint id = RelaunchCommand; id <= AppId; id++)
                    if (!Matches(store, id, null))
                    {
                        Status = "skipped (window already has relaunch properties)";
                        return;
                    }
            Set(store, RelaunchCommand, command);
            Set(store, RelaunchIcon, iconResource);
            Set(store, RelaunchName, "Tuber");
            Set(store, AppId, processId);
            Status = Matches(store, AppId, processId) && Matches(store, RelaunchIcon, iconResource) &&
                Matches(store, RelaunchCommand, command) && Matches(store, RelaunchName, "Tuber")
                ? "verified in window properties" : "write completed, readback differed";
        }
        catch
        {
            ClearOwned(store);
            throw;
        }
        finally { Marshal.ReleaseComObject(store); }
    }

    public void Clear(nint hwnd)
    {
        CancelTaskbarRefresh();
        if (owned == 0) return;
        try
        {
            var store = OpenStore(hwnd);
            try { ClearOwned(store); }
            finally { Marshal.ReleaseComObject(store); }
        }
        catch (COMException) { } // A disappearing window must not prevent shutdown.
    }

    private void ClearOwned(IPropertyStore store)
    {
        for (uint id = AppId; id >= RelaunchCommand; id--)
        {
            var key = new PropertyKey(AppModel, id);
            PropVariant empty = default;
            if ((owned & (1u << (int)id)) != 0 && store.SetValue(ref key, ref empty) >= 0)
                owned &= ~(1u << (int)id);
        }
    }

    private void Set(IPropertyStore store, uint id, string text)
    {
        var key = new PropertyKey(AppModel, id);
        var value = new PropVariant { Type = 31, Text = Marshal.StringToCoTaskMemUni(text) }; // VT_LPWSTR
        try
        {
            Marshal.ThrowExceptionForHR(store.SetValue(ref key, ref value));
            owned |= 1u << (int)id;
        }
        finally { Marshal.FreeCoTaskMem(value.Text); }
    }

    private static bool Matches(IPropertyStore store, uint id, string? expected)
    {
        var key = new PropertyKey(AppModel, id);
        int result = store.GetValue(ref key, out var value);
        try
        {
            Marshal.ThrowExceptionForHR(result);
            return expected is null ? value.Type == 0 :
                value.Type == 31 && string.Equals(Marshal.PtrToStringUni(value.Text), expected, StringComparison.Ordinal);
        }
        finally { _ = PropVariantClear(ref value); }
    }

    private static IPropertyStore OpenStore(nint hwnd)
    {
        Guid iid = typeof(IPropertyStore).GUID;
        Marshal.ThrowExceptionForHR(SHGetPropertyStoreForWindow(hwnd, ref iid, out var store));
        return store;
    }


    internal static string? ReadProcessId(out int result)
    {
        result = GetCurrentProcessExplicitAppUserModelID(out nint id);
        try { return result == 0 && id != 0 ? Marshal.PtrToStringUni(id) : null; }
        finally { if (id != 0) Marshal.FreeCoTaskMem(id); }
    }

    [StructLayout(LayoutKind.Sequential)]
    private struct PropertyKey(Guid format, uint id)
    {
        public Guid Format = format;
        public uint Id = id;
    }

    [StructLayout(LayoutKind.Explicit, Size = 24)] // Tuber's Windows target is x64.
    private struct PropVariant
    {
        [FieldOffset(0)] public ushort Type;
        [FieldOffset(8)] public nint Text;
    }

    [ComImport, Guid("886D8EEB-8CF2-4446-8D02-CDBA1DBDCF99"), InterfaceType(ComInterfaceType.InterfaceIsIUnknown)]
    private interface IPropertyStore
    {
        [PreserveSig] int GetCount(out uint count);
        [PreserveSig] int GetAt(uint index, out PropertyKey key);
        [PreserveSig] int GetValue(ref PropertyKey key, out PropVariant value);
        [PreserveSig] int SetValue(ref PropertyKey key, ref PropVariant value);
    }

    [DllImport("shell32.dll", ExactSpelling = true)]
    private static extern int SHGetPropertyStoreForWindow(nint hwnd, ref Guid iid, [MarshalAs(UnmanagedType.Interface)] out IPropertyStore store);

    [DllImport("shell32.dll", ExactSpelling = true)]
    private static extern int GetCurrentProcessExplicitAppUserModelID(out nint id);

    [DllImport("ole32.dll", ExactSpelling = true)]
    private static extern int PropVariantClear(ref PropVariant value);
}
