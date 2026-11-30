namespace YourTube.App;

// Only raised after the sign-out record is durable and the grant is no longer restorable.
internal sealed class LoginRemovalPendingException() : IOException("The saved login is blocked pending removal.");

internal sealed class LoginDiskGuards(string profile)
{
    public static IDisposable? TryAcquire(string profile)
    {
        Directory.CreateDirectory(profile);
        try
        {
            // Do not delete the lock file; hold its exclusive handle until the app exits.
            return new FileStream(Path.Combine(profile, "session.lock"), FileMode.OpenOrCreate, FileAccess.ReadWrite, FileShare.None);
        }
        catch (IOException error) when ((error.HResult & 0xffff) is 11 or 32 or 33) { return null; }
    }

    private string Marker(string id)
    {
        if (id != "device-session" && !Guid.TryParseExact(id, "N", out _))
            throw new ArgumentException("Invalid login reference.", nameof(id));
        return Path.Combine(profile, "signed-out-" + id);
    }

    public bool IsRemovalPending(string id)
    {
        try { _ = File.GetAttributes(Marker(id)); return true; }
        catch (FileNotFoundException) { return false; }
    }

    public void Remove(string id, Action removeCredential, Action<FileStream>? flushMarker = null)
    {
        var marker = Marker(id);
        if (!IsRemovalPending(id))
        {
            // A failed flush must never leave a visible sign-out record. Only
            // publish the marker once the staged bytes have reached the disk.
            var staging = marker + ".tmp";
            try
            {
                using (var written = new FileStream(staging, FileMode.Create, FileAccess.Write, FileShare.None,
                    bufferSize: 1, FileOptions.WriteThrough))
                {
                    written.WriteByte(1);
                    if (flushMarker is null) written.Flush(flushToDisk: true);
                    else flushMarker(written);
                }
                File.Move(staging, marker);
            }
            finally { DeleteIfPossible(staging); }
        }
        try { removeCredential(); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException or InvalidOperationException or System.Runtime.InteropServices.COMException)
        {
            throw new LoginRemovalPendingException();
        }
        DeleteIfPossible(marker);
    }

    private static void DeleteIfPossible(string path)
    {
        try { File.Delete(path); }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
    }
}
