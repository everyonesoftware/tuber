using Microsoft.UI.Dispatching;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Controls;
using Velopack;

namespace YourTube.App;

internal static class Program
{
    [STAThread]
    public static void Main()
    {
        // Lifecycle hooks must run before UI or credentials open. Installing is explicit.
        VelopackApp.Build().SetAutoApplyOnStartup(false).Run();
        // A second window must not retain access to a login the first signs out.
        using var profileAccess = LoginDiskGuards.TryAcquire(DeviceIdentity.ProfileDirectory);
        if (profileAccess is null) return;
        WinRT.ComWrappersSupport.InitializeComWrappers();
        Application.Start(callback =>
        {
            SynchronizationContext.SetSynchronizationContext(new DispatcherQueueSynchronizationContext(DispatcherQueue.GetForCurrentThread()));
            _ = new YourTubeApplication();
        });
    }
}

public sealed partial class YourTubeApplication : Application, Microsoft.UI.Xaml.Markup.IXamlMetadataProvider
{
    private readonly Microsoft.UI.Xaml.XamlTypeInfo.XamlControlsXamlMetaDataProvider metadata = new();
    private MainWindow? window;
    public Microsoft.UI.Xaml.Markup.IXamlType GetXamlType(Type type) => metadata.GetXamlType(type);
    public Microsoft.UI.Xaml.Markup.IXamlType GetXamlType(string name) => metadata.GetXamlType(name);
    public Microsoft.UI.Xaml.Markup.XmlnsDefinition[] GetXmlnsDefinitions() => metadata.GetXmlnsDefinitions();

    protected override void OnLaunched(LaunchActivatedEventArgs args)
    {
        try
        {
            // Application resources cannot be touched before WinUI initializes its core.
            StartupDiagnostics.Step("WinUI resources");
            Resources.MergedDictionaries.Add(new XamlControlsResources());
            Resources["SystemAccentColor"] = Windows.UI.Color.FromArgb(255, 192, 215, 174);
            StartupDiagnostics.Step("window construction");
            window = new MainWindow();
            StartupDiagnostics.Step("window activation");
            window.Activate();
        }
        catch (Exception error)
        {
            StartupDiagnostics.Failure(error);
            throw;
        }
    }
}

internal static class StartupDiagnostics
{
    private static readonly bool Enabled = Environment.GetEnvironmentVariable("TUBER_STARTUP_DIAGNOSTICS") == "1";
    private static string stage = "initialization";

    internal static void Step(string value) { if (Enabled) stage = value; }
    internal static void IconStatus(string value) { if (Enabled) Console.Error.WriteLine($"Tuber Start shortcut: {value}"); }

    internal static void Failure(Exception error)
    {
        if (!Enabled) return;
        Console.Error.WriteLine($"Tuber startup failed in {stage}: {error.GetType().FullName} (0x{error.HResult:X8})");
        foreach (var frame in new System.Diagnostics.StackTrace(error, false).GetFrames())
        {
            var method = frame.GetMethod();
            Console.Error.WriteLine($"  {method?.DeclaringType?.FullName}.{method?.Name}");
        }
        // Only the static embedded view's parser can emit detail. Never print an exception
        // message or inner exception from code that can see account or playback state.
        if (stage == "shell XAML") Console.Error.WriteLine(error.Message);
    }
}
