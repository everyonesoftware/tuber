using System.Diagnostics;
using System.Reflection;
using YourTube.App;

internal static class LoginDiskGuardsTests
{
    public static void Run()
    {
        var profile = Path.Combine(Path.GetTempPath(), "yourtube-profile-" + Guid.NewGuid().ToString("N"));
        Directory.CreateDirectory(profile);
        try
        {
            using (var first = LoginDiskGuards.TryAcquire(profile))
            {
                StateTests.Verify(first is not null && Probe(profile) == 3,
                    "a second application cannot open an active Windows profile");
            }
            StateTests.Verify(Probe(profile) == 0, "closing the application releases its profile for relaunch");

            string granted = Guid.NewGuid().ToString("N"), sibling = Guid.NewGuid().ToString("N");
            var journal = new LoginDiskGuards(profile);
            bool called = false;
            try { journal.Remove(sibling, () => called = true, _ => throw new IOException("Fixture flush failure")); }
            catch (IOException error) when (error is not LoginRemovalPendingException) { }
            StateTests.Verify(!called && !new LoginDiskGuards(profile).IsRemovalPending(sibling),
                "a failed staging flush publishes no sign-out marker and touches no credential");
            bool threw = false, present = true;
            try
            {
                journal.Remove(granted, () =>
                {
                    StateTests.Verify(new LoginDiskGuards(profile).IsRemovalPending(granted),
                        "the exact logout marker is durable before Credential Locker removal starts");
                    throw new IOException("Fixture removal failure");
                });
            }
            catch (LoginRemovalPendingException) { threw = true; }
            var relaunched = new LoginDiskGuards(profile);
            StateTests.Verify(threw && present && relaunched.IsRemovalPending(granted) && !relaunched.IsRemovalPending(sibling),
                "failed deletion remains blocked after restart without affecting the other login");
            relaunched.Remove(granted, () => present = false);
            StateTests.Verify(!present && !new LoginDiskGuards(profile).IsRemovalPending(granted),
                "an explicit cleanup retry removes the grant and retires the durable marker");
            Console.WriteLine("PASS: exclusive local profile lifetime and durable, account-scoped sign-out retry.");
        }
        finally { Directory.Delete(profile, recursive: true); }
    }

    private static int Probe(string profile)
    {
        var executable = Environment.ProcessPath ?? throw new InvalidOperationException("Missing validation executable path.");
        var start = new ProcessStartInfo(executable) { UseShellExecute = false };
        if (Path.GetFileNameWithoutExtension(executable).Equals("dotnet", StringComparison.OrdinalIgnoreCase))
            start.ArgumentList.Add(Assembly.GetExecutingAssembly().Location);
        start.ArgumentList.Add("--probe-profile-lock");
        start.ArgumentList.Add(profile);
        using var child = Process.Start(start) ?? throw new InvalidOperationException("Could not start validation executable.");
        if (!child.WaitForExit(5000))
        {
            child.Kill();
            throw new TimeoutException("Profile-lock validation did not finish.");
        }
        return child.ExitCode;
    }
}
