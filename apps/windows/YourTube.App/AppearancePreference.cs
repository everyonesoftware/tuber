namespace YourTube.App;

internal enum TuberTheme { RootCellar, EmberYam }

internal static class AppearancePreference
{
    public static TuberTheme Load(string path)
    {
        try
        {
            using var reader = File.OpenText(path);
            Span<char> value = stackalloc char[16];
            int length = reader.ReadBlock(value);
            if (value[..length].SequenceEqual("ember-yam")) return TuberTheme.EmberYam;
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        return TuberTheme.RootCellar;
    }

    public static bool TrySave(string path, TuberTheme theme)
    {
        if (theme is not (TuberTheme.RootCellar or TuberTheme.EmberYam)) return false;
        string temporary = path + "." + Guid.NewGuid().ToString("N") + ".tmp";
        bool ownsTemporary = false;
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            using (var file = new FileStream(temporary, FileMode.CreateNew, FileAccess.Write, FileShare.None))
            {
                ownsTemporary = true;
                using var writer = new StreamWriter(file);
                writer.Write(theme == TuberTheme.EmberYam ? "ember-yam" : "root-cellar");
            }
            File.Move(temporary, path, overwrite: true);
            ownsTemporary = false;
            return true;
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { return false; }
        finally
        {
            if (ownsTemporary)
            {
                try { File.Delete(temporary); }
                catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
            }
        }
    }
}