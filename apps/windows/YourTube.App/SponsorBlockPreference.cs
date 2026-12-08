using YourTube.Playback;

namespace YourTube.App;

internal enum SponsorMode { Off, Ask, Auto }

internal sealed record SponsorBlockPreference(bool Enabled = false)
{
    private string Modes { get; init; } = "10000000";

    public static string SettingsPath => Path.Combine(Environment.GetFolderPath(Environment.SpecialFolder.LocalApplicationData),
        "EveryoneSoftware", "YourTube", "sponsorblock.txt");

    private static int Index(string category)
    {
        for (int i = 0; i < SponsorBlockClient.Categories.Count; i++)
            if (SponsorBlockClient.Categories[i].Id == category) return i;
        return -1;
    }

    public SponsorMode Mode(string category) => Index(category) is int index and >= 0 ? (SponsorMode)(Modes[index] - '0') : SponsorMode.Off;

    public SponsorBlockPreference WithMode(string category, SponsorMode mode)
    {
        int index = Index(category);
        if (index < 0 || !Enum.IsDefined(mode)) return this;
        char[] modes = Modes.ToCharArray();
        modes[index] = (char)('0' + (int)mode);
        return this with { Modes = new string(modes) };
    }

    public string[] LookupCategories() => Enabled
        ? SponsorBlockClient.Categories.Where(c => Mode(c.Id) != SponsorMode.Off).Select(c => c.Id).ToArray() : [];

    public static SponsorBlockPreference Load(string path)
    {
        try
        {
            using var reader = File.OpenText(path);
            Span<char> value = stackalloc char[13];
            int length = reader.ReadBlock(value);
            var modes = value[4..12];
            if (length == 12 && value[0] == '1' && value[1] == '|' && value[2] is '0' or '1' && value[3] == '|' &&
                modes.IndexOfAnyExceptInRange('0', '2') == -1)
                return new(value[2] == '1') { Modes = new string(modes) };
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        return new();
    }

    public bool TrySave(string path)
    {
        string temporary = path + "." + Guid.NewGuid().ToString("N") + ".tmp";
        try
        {
            Directory.CreateDirectory(Path.GetDirectoryName(path)!);
            File.WriteAllText(temporary, $"1|{(Enabled ? '1' : '0')}|{Modes}");
            File.Move(temporary, path, overwrite: true);
            return true;
        }
        catch (Exception error) when (error is IOException or UnauthorizedAccessException) { return false; }
        finally
        {
            try { File.Delete(temporary); }
            catch (Exception error) when (error is IOException or UnauthorizedAccessException) { }
        }
    }
}