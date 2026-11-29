using Microsoft.UI.Xaml;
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
        var template = (DataTemplate)shell.Resources["HomeShelfTemplate"];
        var host = (Grid)template.LoadContent();
        var feed = (GridView)host.Children[1];
        feed.Width = 350; // The last title is initially offscreen.
        var nextRow = new TextBlock { Text = "Recently uploaded" };
        var stack = new StackPanel();
        stack.Children.Add(host);
        stack.Children.Add(nextRow);
        window.Content = stack;
        using var timeout = new CancellationTokenSource(TimeSpan.FromSeconds(15));
        var shortVideos = Enumerable.Range(0, 6).Select(i => new HistoryVideo($"fixture{i:D4}", $"Song {i}", "Fixture", "", null)).ToArray();
        var longVideos = shortVideos.ToArray();
        longVideos[^1] = longVideos[^1] with { Title = "One long title that needs a second line even when no cards after the first two are visible" };
        feed.Loaded += (_, _) => HomeShelfLayout.ApplyItemHeight(feed);
        feed.ContainerContentChanging += (_, args) =>
        {
            if (args.ItemContainer.ContentTemplateRoot is not Grid card) return;
            card.RowDefinitions.Clear();
            card.Children.Clear();
            if (args.InRecycleQueue || args.Item is not HistoryVideo video) return;
            HomeShelfLayout.ApplyItemHeight(feed);
            card.RowDefinitions.Add(new RowDefinition { Height = new GridLength(1, GridUnitType.Star) });
            card.RowDefinitions.Add(new RowDefinition { Height = new GridLength(HomeShelfLayout.CaptionHeight(feed)) });
            var title = HomeShelfLayout.CreateTitle(video.Title);
            Grid.SetRow(title, 1);
            card.Children.Add(title);
            args.Handled = true;
        };

        void Bind(IReadOnlyList<HistoryVideo> videos)
        {
            feed.ItemsSource = null;
            HomeShelfLayout.Apply(feed, videos, 1);
            feed.ItemsSource = videos;
        }

        async Task<double> RowTop(double height, double itemHeight, double captionHeight)
        {
            await Until(() => Math.Abs(feed.ActualHeight - height) < 1 && feed.ItemsPanelRoot is ItemsWrapGrid { ItemHeight: var item } &&
                item == itemHeight && nextRow.ActualHeight > 0, null, timeout.Token);
            Require(HomeShelfLayout.CaptionHeight(feed) == captionHeight);
            return nextRow.TransformToVisual(stack).TransformPoint(default).Y;
        }

        stage("home-shelf-compact");
        Bind(shortVideos);
        var compact = await RowTop(198, 185, 44);
        var panel = feed.ItemsPanelRoot;
        await Until(() => feed.ContainerFromItem(shortVideos[0]) is GridViewItem { ContentTemplateRoot: Grid { RowDefinitions.Count: 2 } }, null, timeout.Token);
        var firstCard = (Grid)((GridViewItem)feed.ContainerFromItem(shortVideos[0])).ContentTemplateRoot;
        stage("home-shelf-live-text-size");
        HomeShelfLayout.Apply(feed, shortVideos, 1.5);
        var enlarged = await RowTop(250, 237, 96);
        Require(ReferenceEquals(feed.ItemsSource, shortVideos) && firstCard.RowDefinitions[1].Height.Value == 96 &&
            Math.Abs(enlarged - compact - 52) < 1);
        HomeShelfLayout.Apply(feed, shortVideos, 1);
        Require(Math.Abs(await RowTop(198, 185, 44) - compact) < 1 && firstCard.RowDefinitions[1].Height.Value == 44);
        stage("home-shelf-offscreen-long-title");
        Bind(longVideos);
        var full = await RowTop(218, 205, 64);
        Require(ReferenceEquals(panel, feed.ItemsPanelRoot) && Math.Abs(full - compact - 20) < 1);
        stage("home-shelf-rebind-compact");
        Bind(shortVideos);
        var compactAgain = await RowTop(198, 185, 44);
        Require(ReferenceEquals(panel, feed.ItemsPanelRoot) && Math.Abs(compactAgain - compact) < 1);
        return new { compactNextRowTop = compact, fullNextRowTop = full, enlargedNextRowTop = enlarged, compactAgainNextRowTop = compactAgain };
    }
}
