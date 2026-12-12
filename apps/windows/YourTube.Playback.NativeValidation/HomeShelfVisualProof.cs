using EveryoneSoftware.WindowsCommon;
using Microsoft.UI.Xaml;
using Microsoft.UI.Xaml.Automation.Peers;
using Microsoft.UI.Xaml.Automation.Provider;
using Microsoft.UI.Xaml.Controls;
using Microsoft.UI.Xaml.Markup;
using YourTube.App;
using YourTube.Core;
using static YourTube.Playback.NativeValidation.ProofApplication;

namespace YourTube.Playback.NativeValidation;

internal static class HomeShelfVisualProof
{
    internal static async Task<object> RunAsync(Window window, Action<string> stage)
    {
        stage("home-shelf-load-template");
        using var reader = new StreamReader(typeof(HomeShelfVisualProof).Assembly.GetManifestResourceStream("PlayerShell.xaml")!);
        var shell = (Grid)XamlReader.Load(reader.ReadToEnd());
        var page = (ScrollView)shell.FindName("HomeShelvesList");
        var rows = (ItemsRepeater)shell.FindName("HomeRows");
        var parent = (Grid)shell.FindName("LibraryFeeds");
        parent.Children.Remove(page);
        Grid.SetColumn(page, 0);
        page.Width = 350;
        page.Height = 500;
        page.Visibility = Visibility.Visible;
        using var host = new ShelfScrollHost(page);
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        var shortVideos = Enumerable.Range(0, 80).Select(i => new HistoryVideo($"fixture{i:D4}", $"Song {i}", "Fixture", "", null)).ToArray();
        var longVideos = shortVideos.ToArray();
        longVideos[^1] = longVideos[^1] with { Title = "One long title that needs a second line even when no cards after the first two are visible" };
        var shelves = Enumerable.Range(0, 80).Select(i => new HomeShelf($"Shelf {i}", shortVideos)).ToArray();
        (HomeShelf Shelf, HistoryVideo Video)? activation = null;
        int clearedCards = 0;
        rows.ElementPrepared += (_, args) =>
        {
            var row = (Grid)args.Element;
            if (row.Tag is not HomeShelfRow binding)
                row.Tag = binding = new HomeShelfRow(row, host, (_, _, card, video, captionHeight) =>
                {
                    card.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
                    card.RowDefinitions.Add(new RowDefinition { Height = new GridLength(captionHeight) });
                    var title = HomeShelfLayout.CreateTitle(video.Title);
                    Grid.SetRow(title, 1);
                    card.Children.Add(title);
                }, _ => clearedCards++, (shelf, video) => activation = (shelf, video));
            binding.Bind(shelves[args.Index], 1);
        };
        rows.ElementClearing += (_, args) => ((HomeShelfRow)((Grid)args.Element).Tag).Clear();
        rows.ItemsSource = shelves;
        window.Content = new Grid { Children = { page } };
        await Until(() => rows.TryGetElement(0) is Grid && rows.TryGetElement(1) is Grid, null, timeout.Token);
        var firstRow = (Grid)rows.TryGetElement(0);
        var binding = (HomeShelfRow)firstRow.Tag;
        var feed = (ScrollView)firstRow.Children[1];
        var cards = (ItemsRepeater)feed.Content;

        async Task<double> RowTop(double height, double itemHeight, double captionHeight)
        {
            await Until(() => Math.Abs(feed.ActualHeight - height) < 1 && cards.TryGetElement(0) is Grid card &&
                Math.Abs(card.ActualHeight - itemHeight) < 1 && ((Grid)((Button)card.Children[0]).Content).RowDefinitions[1].Height.Value == captionHeight &&
                rows.TryGetElement(1) is Grid { ActualHeight: > 0 }, null, timeout.Token);
            return rows.TryGetElement(1).TransformToVisual(page).TransformPoint(default).Y;
        }

        stage("home-shelf-compact-and-virtualized");
        var compact = await RowTop(198, 185, 44);
        Require(rows.TryGetElement(shelves.Length - 1) is null && cards.TryGetElement(shortVideos.Length - 1) is null);
        var firstCard = (Grid)cards.TryGetElement(0);
        stage("home-shelf-live-text-size");
        binding.ApplyTextScale(1.5);
        var enlarged = await RowTop(250, 237, 96);
        Require(ReferenceEquals(cards.ItemsSource, shortVideos) && ReferenceEquals(firstCard, cards.TryGetElement(0)) &&
            Math.Abs(enlarged - compact - 52) < 1);
        binding.ApplyTextScale(1);
        Require(Math.Abs(await RowTop(198, 185, 44) - compact) < 1);
        stage("home-shelf-offscreen-long-title");
        binding.Bind(new HomeShelf("Long title fixture", longVideos), 1);
        var full = await RowTop(218, 205, 64);
        Require(Math.Abs(full - compact - 20) < 1 && cards.TryGetElement(longVideos.Length - 1) is null);
        stage("home-shelf-rebind-compact");
        binding.Bind(shelves[0], 1);
        var compactAgain = await RowTop(198, 185, 44);
        Require(Math.Abs(compactAgain - compact) < 1);

        stage("home-shelf-focus-and-activate-offscreen-card");
        Require(binding.RestoreFocus(shortVideos[20]));
        await Until(() => cards.TryGetElement(20) is Grid element && element.Children[0] is Button { FocusState: not FocusState.Unfocused } && feed.HorizontalOffset > 0,
            null, timeout.Token);
        var target = (Button)((Grid)cards.TryGetElement(20)).Children[0];
        var peer = FrameworkElementAutomationPeer.FromElement(target) ?? FrameworkElementAutomationPeer.CreatePeerForElement(target);
        (peer as IInvokeProvider ?? throw new InvalidOperationException("The Home card has no Invoke automation pattern.")).Invoke();
        await Until(() => activation is not null, null, timeout.Token);
        Require(ReferenceEquals(activation!.Value.Shelf, shelves[0]) && ReferenceEquals(activation.Value.Video, shortVideos[20]));

        stage("home-shelf-clear-retired-cards");
        var clearedBefore = clearedCards;
        binding.Clear();
        Require(clearedCards > clearedBefore && !target.IsEnabled && !binding.RestoreFocus(shortVideos[20]));
        return new { compactNextRowTop = compact, fullNextRowTop = full, enlargedNextRowTop = enlarged, compactAgainNextRowTop = compactAgain,
            virtualizedRows = true, virtualizedCards = true, focusedAndActivatedOffscreenCard = true };
    }
}
