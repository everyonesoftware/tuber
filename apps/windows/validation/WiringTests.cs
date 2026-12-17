using System.Text.RegularExpressions;
using System.Xml.Linq;
using YourTube.App;
using YourTube.Playback;

internal static class WiringTests
{
    private static void DownloadQualityRoundTrip()
    {
        MediaExportOption[] mp4 = [new(MediaExportFormat.Mp4, 1080, 100), new(MediaExportFormat.Mp4, 720, 80), new(MediaExportFormat.Mp4, 480, 50)];
        MediaExportOption[] webm = [new(MediaExportFormat.WebM, 1080, 100), new(MediaExportFormat.WebM, 720, 80)];
        MediaExportOption[] mp3 = [new(MediaExportFormat.Mp3, null, 100), new(MediaExportFormat.Mp3, null, 80) { AudioBitrateKbps = 192 }];
        var saved = new Dictionary<MediaExportFormat, (int? Height, int? Bitrate)> { [MediaExportFormat.Mp4] = (480, null) };
        var video = new DownloadQualitySelection(saved);
        var audio = new DownloadQualitySelection(saved);
        StateTests.Verify(video.InitialIndex(MediaExportFormat.Mp4, mp4) == 2, "MP4 initially uses the saved export preference");
        video.Remember(mp4[1]);
        StateTests.Verify(video.InitialIndex(MediaExportFormat.WebM, webm) == 0, "a pending MP4 choice does not change the WebM default");
        video.Remember(webm[1]);
        StateTests.Verify(video.InitialIndex(MediaExportFormat.Mp4, mp4) == 1, "MP4 → WebM → MP4 restores the unsaved MP4 quality");
        StateTests.Verify(video.InitialIndex(MediaExportFormat.WebM, webm) == 1, "returning to WebM restores its own pending quality");
        StateTests.Verify(audio.InitialIndex(MediaExportFormat.Mp3, mp3) == 0, "video choices do not affect the audio row");
        audio.Remember(mp3[1]);
        StateTests.Verify(audio.InitialIndex(MediaExportFormat.Mp3, mp3) == 1, "the audio row remembers its pending bitrate");
        StateTests.Verify(video.InitialIndex(MediaExportFormat.Mp4, [mp4[0], mp4[2]]) == 1, "an unavailable pending quality falls back to the saved preference");
        StateTests.Verify(new DownloadQualitySelection(saved).InitialIndex(MediaExportFormat.Mp4, mp4) == 2 && saved.Count == 1,
            "dismissed choices do not overwrite the saved export preferences for a new flyout");
        Console.WriteLine("PASS: Download quality round trips are format-scoped and last only for the open flyout.");
    }

    private static void VerifySavedListPicker(string app, string code, XElement button, XNamespace x, Func<string, XElement> named)
    {
        var save = File.ReadAllText(Path.Combine(app, "PlaybackSavedLists.cs"));
        var card = named("SavedListPicker");
        var editor = named("SavedListEditor");
        var choices = named("SavedListVisibility");
        StateTests.Verify(card.Ancestors().Any(e => (string?)e.Attribute("AutomationProperties.Name") == "Save to playlist") &&
            (string?)named("SavedListRetry").Attribute("Content") == "Reload playlists" &&
            (string?)named("SavedListNew").Attribute("Content") == "New playlist" &&
            editor.Descendants().Any(e => (string?)e.Attribute("Text") == "New playlist") &&
            save.Contains("Could not load playlists.") && save.Contains("No editable playlists yet."),
            "the Save picker uses playlist wording in its controls, accessible name and feedback");
        StateTests.Verify(button.Descendants().Any(element => element.Name.LocalName == "Flyout" &&
                (string?)element.Attribute("FlyoutPresenterStyle") == "{StaticResource DownloadFormatsPresenter}") &&
            card.Parent == editor.Parent && card.Ancestors().Any(element => element.Name.LocalName == "DataTemplate") &&
            (string?)editor.Attribute("Visibility") == "Collapsed" &&
            (string?)named("SavedListTitle").Attribute("Header") == "Title" &&
            (string?)named("SavedListCancel").Attribute("Content") == "Cancel" &&
            (string?)named("SavedListCreate").Attribute("Content") == "Create" &&
            (string?)choices.Attribute("SelectedIndex") == "0" &&
            choices.Elements().Select(element => (string?)element.Attribute("Content")).SequenceEqual(new[] { "Private", "Unlisted", "Public" }) &&
            editor.Descendants().All(element => element.Name.LocalName != "ToggleSwitch"),
            "the Save card uses one native flyout and an in-place creation form with Private selected and no unsupported collaboration switch");
        var template = card.Ancestors().Single(element => element.Name.LocalName == "DataTemplate");
        foreach (Match lookup in Regex.Matches(save, @"\((?<type>\w+)\)panel\.FindName\(""(?<name>[^""]+)""\)"))
            StateTests.Verify(template.Descendants().Any(e => (string?)e.Attribute(x + "Name") == lookup.Groups["name"].Value && e.Name.LocalName == lookup.Groups["type"].Value),
                "typed Save lookup resolves inside the instantiated template: " + lookup.Groups["name"].Value);
        var opening = Regex.Match(save, @"(?s)flyout\.Opening \+=.*?\r?\n        \};").Value;
        StateTests.Verify(opening.Contains("ReloadAsync(opening") && !opening.Contains("MembershipAsync") && !opening.Contains("CreateSavedListAsync") &&
            Regex.IsMatch(save, @"(?s)if \(list\.ContainsVideo is not \{ \} contains\).*?ReloadAsync\(opening.*?return;.*?SetSavedListMembershipAsync\(context.Video.VideoId, list.Id, !contains, token\)") &&
            Regex.IsMatch(save, @"(?s)catch \(YouTubeException\).*?Could not confirm.*?ReloadAsync\(opening") &&
            Regex.Matches(save, @"\.CreateSavedListAsync\(").Count == 1,
            "each opening only reloads; unknown membership only rechecks; explicit writes use the selected row and uncertain creation reloads without repeating the write");
        StateTests.Verify(save.Contains("list.Visibility is { } privacy") && save.Contains("list.Title") &&
            save.Contains("Membership unknown") && save.Contains("Saved") && save.Contains("Not saved") && !save.Contains("new Image"),
            "provider rows show title, privacy when known and all three membership states without fabricated images");
        StateTests.Verify(save.Contains("its visibility may differ from what you chose. Check the playlist and its visibility before creating another."),
            "uncertain creation warns that YouTube may have used different visibility and prompts verification before another attempt");
        StateTests.Verify(code.Contains("WireSavedLists();") &&
            Regex.IsMatch(code, @"bool interacting = [^;]*\bplayerSaveOpen\b") &&
            Regex.IsMatch(code, @"// Escape belongs to the open menu first\.\s*if \([^;]*\bplayerSaveOpen\b[^;]*\) return;") &&
            Regex.IsMatch(code, @"void HidePlayerFlyouts\([^)]*\)\s*\{[^}]*HideSavedListFlyout\(\);") &&
            save.Contains("OwnsVideoAccountContext(opening.Context)") &&
            Regex.IsMatch(save, @"(?s)savedListOpening = null;.*?previous\.Lifetime\.Cancel\(\);") &&
            Regex.IsMatch(save, @"(?s)flyout\.Closing \+=.*?RetireSavedListOpening\(\);.*?visibility\.IsDropDownOpen = false;") &&
            save.Contains("button.Focus(FocusState.Keyboard)") && save.Contains("title.Focus(FocusState.Programmatic)") &&
            save.Contains("args.Key != VirtualKey.Escape || args.Handled || visibility.IsDropDownOpen") &&
            save.Contains("FocusManager.GetFocusedElement(xr)") && save.Contains("list.Id == focusListId") &&
            !save.Contains("context.Busy") && !save.Contains("VideoAccountAction.Like"),
            "Save holds the controls visible, owns Escape first, restores native focus, and retires stale openings with playback or identity");
        Console.WriteLine("PASS: native Save picker and creation subview, read-only opening, explicit writes, and player lifecycle wiring.");
    }

    private static void VerifyAccountLibraryRoutes(XElement navigation, XNamespace x, string window,
        string library, string search, string app)
    {
        var expected = new[] { "Home", "Subscriptions", "History", "Likes", "Playlists", "Downloads", "Settings" };
        var buttons = navigation.Elements().ToArray();
        var labels = buttons.Select(button => (string?)button.Descendants().Single(e => e.Name.LocalName == "TextBlock").Attribute("Text"));
        StateTests.Verify(labels.SequenceEqual(expected), "the native rail presents all seven destinations in order");
        foreach (var (name, route) in new[] { ("LikesButton", "Likes"), ("SavedListsButton", "SavedLists") })
        {
            var button = buttons.Single(e => (string?)e.Attribute(x + "Name") == name);
            StateTests.Verify((string?)button.Attribute("IsEnabled") == "False" &&
                window.Contains($"C<Button>(\"{name}\").Click += async (_, _) => await NavigateAsync(BrowseView.{route})") &&
                window.Contains($"SetLibraryDestination(C<Button>(\"{name}\"), ") &&
                library.Contains($"BrowseView.{route} => \"{name}\""), $"{route} uses signed-in navigation and the native focus fallback");
        }
        var xml = navigation.Document!;
        XElement Named(string name) => xml.Descendants().Single(e => (string?)e.Attribute(x + "Name") == name);
        var grid = Named("HistoryList");
        var lists = Named("SavedListsIndex");
        StateTests.Verify((string?)lists.Attribute("AutomationProperties.Name") == "Playlists" &&
            (string?)Named("SavedListsBackButton").Attribute("Content") == "Back to playlists" &&
            (string?)Named("SavedListsPageButton").Attribute("Content") == "Load more playlists" &&
            window.Contains("SetLibraryDestination(C<Button>(\"SavedListsButton\"), \"Playlists\"") &&
            window.Contains("BrowseView.SavedLists => selectedList?.Title ?? \"Playlists\""),
            "playlist navigation, header, paging and accessible labels use the same terminology");
        StateTests.Verify(lists.Name.LocalName == "ListView" && lists.Parent == grid.Parent &&
            (string?)lists.Attribute("Grid.Column") == (string?)grid.Attribute("Grid.Column") &&
            (string?)lists.Attribute("Visibility") == "Collapsed" &&
            (string?)lists.Attribute("IsItemClickEnabled") == "True" &&
            lists.Descendants().Any(e => e.Name.LocalName == "ItemsStackPanel") &&
            Named("SavedListsPageButton").Ancestors().Contains(lists) &&
            Named("SavedListsBackButton").Ancestors().Contains(Named("BrowseHeader")),
            "Saved Lists uses a bounded virtualized native list with a paging footer and a detail Back button");
        var saved = File.ReadAllText(Path.Combine(app, "SavedListsView.cs"));
        StateTests.Verify(window.Contains("WireSavedListsView();") && window.Contains("RenderSavedListsView(") &&
            saved.Contains("current.SavedLists") && saved.Contains("Text = item.Title") &&
            saved.Contains("current.SavedLists.Any(item => ReferenceEquals(item, list))") &&
            saved.Contains("current.SelectSavedListAsync(list)") && saved.Contains("current.SelectSavedListAsync(null)") &&
            saved.Contains("current.LoadHistoryAsync(append: true)") && saved.Contains("current.AppendFailed ? \"Retry loading more playlists\"") &&
            saved.Contains("Busy: false, Continuation: not null"),
            "Saved Lists renders actual selected-account titles and navigates and pages through guarded controller operations");
        StateTests.Verify(window.Contains("IsVideoGridRoute") && library.Contains("view is BrowseView.Likes or BrowseView.History or BrowseView.Subscriptions") &&
            library.Contains("owner.SelectedSavedList") && library.Contains("owner.SelectedSavedList, savedList") &&
            saved.Contains("current.SelectedAccount, account") && saved.Contains("list => list.Id == listId") &&
            saved.Contains("ScrollIntoView(target)"),
            "Likes and saved-list details use the shared video grid, with guarded playlist and card focus restoration");
        StateTests.Verify(search.Contains("IsSearchRoute") && search.Contains("view is BrowseView.Home or BrowseView.Subscriptions or BrowseView.History"),
            "new private destinations cannot fall through to public search");
        Console.WriteLine("PASS: native Likes and Saved Lists routes, shared playback grid, paging, and focus wiring.");
    }

    public static void Run(string root)
    {
        PlaybackProgressSummaryTests.Run();
        DownloadQualityRoundTrip();
        var app = Path.Combine(root, "apps/windows/YourTube.App");
        StateTests.Verify(File.Exists(Path.Combine(app, "Shell.xaml")), "native shell resource exists");
        var xml = XDocument.Load(Path.Combine(app, "Shell.xaml"));
        XNamespace x = "http://schemas.microsoft.com/winfx/2006/xaml";
        var names = xml.Root!.DescendantsAndSelf().Where(e => e.Attribute(x + "Name") is not null).ToDictionary(e => e.Attribute(x + "Name")!.Value, e => e.Name.LocalName);
        var code = File.ReadAllText(Path.Combine(app, "MainWindow.cs"));
        StateTests.Verify(names.TryGetValue("PlayerSubscriptionButton", out var playerSubscription) && playerSubscription == "Button" &&
            names.TryGetValue("ChannelSubscriptionButton", out var channelSubscription) && channelSubscription == "Button" &&
            names.TryGetValue("PlayerChannelButton", out var playerChannel) && playerChannel == "Button",
            "native video and channel details both expose subscription actions, with a channel link below the player");
        var channelView = File.ReadAllText(Path.Combine(app, "ChannelSubscriptionView.cs"));
        var subscribe = xml.Descendants().Single(element => (string?)element.Attribute(x + "Name") == "PlayerSubscriptionButton");
        var subscriptionArt = xml.Descendants().SingleOrDefault(e => (string?)e.Attribute(x + "Key") == "PlayerSubscriptionArtworkTemplate");
        XElement? SubscriptionPart(string part) => subscriptionArt?.Descendants().SingleOrDefault(e => (string?)e.Attribute(x + "Name") == "Subscription" + part);
        StateTests.Verify((string?)subscribe.Parent?.Attribute(x + "Name") == "PlayerTrailingControls" &&
            (string?)subscribe.ElementsBeforeSelf().Last().Attribute(x + "Name") == "PlayerSaveButton" &&
            (string?)subscribe.ElementsAfterSelf().First().Attribute(x + "Name") == "PlayerDownloadButton" &&
            subscribe.Attribute("Content") is null &&
            (string?)SubscriptionPart("Confirmed")?.Attribute("Fill") == "{ThemeResource PlayerAccountAccentBrush}" &&
            (string?)SubscriptionPart("Check")?.Attribute("Stroke") == "{ThemeResource PlayerAccountCheckBrush}" &&
            SubscriptionPart("Check")?.Attribute("Fill") is null &&
            (string?)SubscriptionPart("Band")?.Attribute("Visibility") == "Collapsed" &&
            channelView.Contains("CreateRollingArtwork(\"Subscription\")") &&
            channelView.Contains("subscriptionArtwork.SetState(channel?.IsSubscribed, subscriptionChanging, volumeMotionSettings.AnimationsEnabled)") &&
            Regex.IsMatch(channelView, @"subscriptionChanging = true;\s*subscriptionNotice = null;\s*RenderSubscriptionActions\(\);\s*var result = await context.Controller.ChangeVideoSubscriptionAsync") &&
            Regex.IsMatch(channelView, @"subscriptionBusy = subscriptionChanging = false;\s*videoSubscription = result is \{ Confirmed: true \}") &&
            channelView.Contains("ToolTipService.SetToolTip(player, action)") &&
            !channelView.Contains("player.Content ="),
            "subscription keeps the play outline and uses the shared rolling band only during a confirmed user-requested change");
        var cardView = File.ReadAllText(Path.Combine(app, "LibraryView.cs"));
        var homeTemplate = xml.Descendants().Single(element => (string?)element.Attribute(x + "Key") == "HomeShelfTemplate");
        var homeCard = homeTemplate.Descendants().Single(element => element.Name.LocalName == "ItemsRepeater.ItemTemplate");
        StateTests.Verify(homeCard.Descendants().Count(element => element.Name.LocalName == "Button") == 1 &&
            !homeCard.Descendants().Any(element => element.Attributes().Any(attr => attr.Name.LocalName.EndsWith("Flyout", StringComparison.Ordinal))),
            "Home cards have only the native playback button and no flyout");
        var cardBinding = Regex.Match(cardView, @"private void BindLibraryCard\([^\r\n]*\)[\s\S]*?\r?\n    \}").Value;
        StateTests.Verify(cardBinding.Contains("Play video.") && cardBinding.Contains("host.Children.Add(cover)") &&
            cardBinding.Contains("host.Children.Add(labels)") && !cardBinding.Contains("Button") &&
            !cardBinding.Contains("Flyout") && !cardBinding.Contains("BrowseSubscription"),
            "the shared library/search card shows video art and labels with an accessible playback target but no overflow trigger");
        StateTests.Verify(!names.ContainsKey("BrowseSubscriptionNotice") &&
            channelView.Contains("ConfirmUnsubscribeAsync(channel)") && channelView.Contains("DefaultButton = ContentDialogButton.Close") &&
            channelView.Contains("await current.RefreshChangedSubscriptionsAsync(() => OwnsFeed() && ReferenceEquals(current.SelectedSubscriptionChannel, route))") &&
            channelView.Contains("bool OwnsRefresh() => OwnsFeed() && search.Query == query"),
            "subscription actions retain confirmation and guarded rail reconciliation from Theater, without a browse-card notice");
        var windowClose = Regex.Match(code, @"private void OnWindowClosing\([^\r\n]*\)[\s\S]*?\r?\n    \}").Value;
        StateTests.Verify(Regex.IsMatch(windowClose, @"playerFlyoutsClosing = true;\s*playback\.BeginWindowClose\(\);\s*RetireSubscriptionContext\(\);[\s\S]*?FinishWindowCloseAsync"),
            "window closing retires channel actions before any deferred close drain");
        var overlayUpdate = Regex.Match(code, @"private void UpdatePlayerOverlay\(\)[\s\S]*?\r?\n    \}").Value;
        StateTests.Verify(Regex.IsMatch(overlayUpdate,
                @"(?s)if \(!ready\)\s*\{\s*SetPlaybackDisplayRequest\(false\);.*?return;.*?keepDisplayOn = view\.PlaybackState == MediaPlaybackState\.Playing && view\.NaturalVideoHeight > 0 &&\s*IsPlaybackStageVisible\(\);.*?SetPlaybackDisplayRequest\(keepDisplayOn\);"),
            "the native playback tick holds a display request only while Theater is playing video, and releases it when Theater is no longer ready");
        var stageVisibility = Regex.Match(code, @"private bool IsPlaybackStageVisible\(\)[\s\S]*?\r?\n    \}").Value;
        StateTests.Verify(stageVisibility.Contains("IsIconic(WinRT.Interop.WindowNative.GetWindowHandle(this))") &&
            stageVisibility.Contains("theater.ViewportHeight > 0") && stageVisibility.Contains("theater.VerticalOffset < stage.ActualHeight"),
            "minimizing in either presenter mode or scrolling the stage out of view releases the display request");
        StateTests.Verify(Regex.IsMatch(code, @"Closed \+= \(_, _\) =>\s*\{\s*closed = true;\s*SetPlaybackDisplayRequest\(false\);"),
            "window close releases the display request before playback teardown");
        var libraryCode = File.ReadAllText(Path.Combine(app, "LibraryView.cs"));
        var homeCode = File.ReadAllText(Path.Combine(app, "HomeView.cs"));
        var homeRowCode = File.ReadAllText(Path.Combine(app, "HomeShelfRow.cs"));
        var searchCode = File.ReadAllText(Path.Combine(app, "SearchView.cs"));
        var seekCode = File.ReadAllText(Path.Combine(app, "SeekPreview.cs"));
        var ffmpegCode = File.ReadAllText(Path.Combine(app, "FfmpegSettings.cs"));
        var accountSwitcherPath = Path.Combine(app, "AccountSwitcher.cs");
        var accountSwitcher = File.Exists(accountSwitcherPath) ? File.ReadAllText(accountSwitcherPath) : "";
        StateTests.Verify(names.TryGetValue("TheaterPlayer", out var playerType) && playerType == "MediaPlayerElement", "Theater uses a genuine native MediaPlayerElement");
        XElement Named(string name) => xml.Descendants().Single(e => (string?)e.Attribute(x + "Name") == name);
        var createDisclosure = xml.Descendants().SingleOrDefault(e => (string?)e.Attribute(x + "Name") == "SavedListCreateDisclosure");
        StateTests.Verify(createDisclosure?.Name.LocalName == "TextBlock" &&
            (string?)createDisclosure.Attribute("TextWrapping") == "Wrap" &&
            (string?)createDisclosure.Attribute("Text") == "Creating a playlist adds this video to it. With Public or Unlisted visibility, other people may see the video in the playlist." &&
            createDisclosure.ElementsAfterSelf().Contains(Named("SavedListVisibility")) &&
            createDisclosure.Parent == Named("SavedListEditor"),
            "the Create form discloses current-video membership and visibility before the privacy choice and commit");
        VerifyAccountLibraryRoutes(Named("LibraryNavigation"), x, code, libraryCode, searchCode, app);
        StateTests.Verify(names.TryGetValue("DownloadsButton", out var downloadsButtonType) && downloadsButtonType == "Button" &&
            Named("DownloadsButton").Parent == Named("LibraryNavigation") &&
            Named("DownloadsButton").ElementsAfterSelf().FirstOrDefault() == Named("SettingsButton") &&
            (string?)Named("DownloadsButton").Attribute("IsEnabled") != "False" &&
            Named("DownloadsPanel").Parent == Named("WorkspaceContent") &&
            (string?)Named("DownloadsPanel").Attribute("Visibility") == "Collapsed" &&
            (string?)Named("DownloadsPanel").Attribute("HorizontalScrollMode") == "Disabled" &&
            code.Contains("WireDownloads();") && code.Contains("RenderDownloadsRoute();") &&
            Regex.IsMatch(code, @"HistoryPanel""\)\.Visibility = ToVisibility\([^;]*!downloadsVisible"),
            "Downloads is a local native destination in the responsive rail, separate from the feed and available before sign-in");
        var player = Named("TheaterPlayer");
        var theater = Named("TheaterPanel");
        var stage = Named("PlayerStage");
        StateTests.Verify((string?)player.Attribute("Stretch") == "Uniform" &&
            (string?)theater.Attribute("HorizontalScrollMode") == "Disabled" &&
            code.Contains("PlayerStageLayout.FitHeight(viewportWidth, viewportHeight)") &&
            code.Contains("theater.SizeChanged += (_, args) => ResizePlayerStage(args.NewSize.Width, args.NewSize.Height);"),
            "the windowed stage fits the scroll viewport in both dimensions without distorting the picture");
        StateTests.Verify(stage.Parent == Named("TheaterDetails").Parent &&
            stage.ElementsAfterSelf().Contains(Named("TheaterDetails")), "details remain below the video in the same scroller");
        StateTests.Verify(names.ContainsKey("PlayerBrowserNotice") && Named("PlayerBrowserNotice").Parent == Named("TheaterDetails") &&
            (string?)Named("PlayerBrowserNotice").Attribute("AutomationProperties.LiveSetting") == "Polite" &&
            Regex.IsMatch(code, @"if \(video is not null\) ShowPlayerBrowserNotice\(message\);\s*else") &&
            Regex.IsMatch(code, @"if \(!ReferenceEquals\(selected, watchSelection\)\)\s*\{\s*ShowPlayerBrowserNotice\(null\);"),
            "a failed Open YouTube launch is announced beside the action and clears when the video changes");
        StateTests.Verify(!names.ContainsKey("TheaterHeader") && !names.ContainsKey("PlayerBackButton") &&
            !names.ContainsKey("PlayerSettingsPageButton"), "Theater has no separate navigation or app Settings row");
        var overlay = xml.Descendants().SingleOrDefault(e => (string?)e.Attribute(x + "Name") == "PlayerOverlay");
        StateTests.Verify(overlay is not null && player.Parent == overlay.Parent && (string?)player.Attribute("AreTransportControlsEnabled") == "False",
            "one custom native transport overlay shares the video stage instead of a below-video strip");
        StateTests.Verify(names.TryGetValue("PlayerCaptionOverlay", out var captionOverlayType) && captionOverlayType == "Border" &&
            Named("PlayerCaptionOverlay").Parent == stage && Named("PlayerCaptionOverlay").ElementsAfterSelf().Contains(overlay) &&
            (string?)Named("PlayerCaptionOverlay").Attribute("IsHitTestVisible") == "False" &&
            (string?)Named("PlayerCaptionOverlay").Attribute("Visibility") == "Collapsed" &&
            names.TryGetValue("PlayerCaptionText", out var captionTextType) && captionTextType == "TextBlock" &&
            Named("PlayerCaptionText").Parent == Named("PlayerCaptionOverlay"),
            "captions are initially off, plain text and independent of the fading transport and video tap hit testing");
        var captionCode = File.ReadAllText(Path.Combine(app, "PlaybackCaptions.cs"));
        var directMenus = new[] { ("PlayerSpeedButton", "Playback speed"), ("PlayerQualityButton", "Video quality"), ("PlayerCaptionsButton", "Subtitles / CC") };
        var playerRow = Named("PlayerFullscreen").Parent!;
        StateTests.Verify(playerRow.Elements().Any(button => (string?)button.Attribute(x + "Name") == "PlayerSaveButton" &&
                button.Name.LocalName == "Button" && (string?)button.Attribute("AutomationProperties.Name") == "Save" &&
                (string?)button.Attribute("ToolTipService.ToolTip") == "Save" && button.Attribute("Content") is null &&
                button.Elements().Any(icon => icon.Name.LocalName == "Grid" && (string?)icon.Attribute(x + "Name") == "PlayerSaveArtwork") &&
                button.Descendants().Any(flyout => flyout.Name.LocalName == "Flyout" && (string?)flyout.Attribute("Placement") == "TopEdgeAlignedRight")),
            "Save is an accessible icon-only action in the existing transport row with a native upward flyout");
        VerifySavedListPicker(app, code, Named("PlayerSaveButton"), x, Named);
        StateTests.Verify(new[] { ("PlayerLikeButton", "Like video") }.All(entry =>
                names.TryGetValue(entry.Item1, out var type) && type == "Button" && Named(entry.Item1).Parent == playerRow &&
                Named(entry.Item1).Attribute("Content") is null && Named(entry.Item1).Elements().Any(e => e.Name.LocalName is "FontIcon" or "PathIcon" or "Grid") &&
                (string?)Named(entry.Item1).Attribute("AutomationProperties.Name") == entry.Item2 &&
                (string?)Named(entry.Item1).Attribute("AutomationProperties.ItemStatus") == "Unknown" &&
                (string?)Named(entry.Item1).Attribute("ToolTipService.ToolTip") == entry.Item2 &&
                (bool?)Named(entry.Item1).Attribute("IsEnabled") == false),
            "Like starts unknown and disabled as an accessible native button in the shared transport row");
        StateTests.Verify(names.TryGetValue("PlayerVideoAccountStatus", out var accountStatus) && accountStatus == "TextBlock" &&
            Named("PlayerVideoAccountStatus").Parent == Named("PlayerTransport") &&
            (string?)Named("PlayerVideoAccountStatus").Attribute("AutomationProperties.LiveSetting") == "Polite" &&
            (string?)Named("PlayerVideoAccountStatus").Attribute("Visibility") == "Collapsed",
            "player account-action feedback is an initially hidden polite live region in the shared transport");
        var accountActionPath = Path.Combine(app, "PlaybackAccountActions.cs");
        var accountActionCode = File.Exists(accountActionPath) ? File.ReadAllText(accountActionPath) : "";
        var saveArtworkCode = File.ReadAllText(Path.Combine(app, "PlaybackSavedLists.cs"));
        StateTests.Verify(!accountActionCode.Contains("Checking Like status…") && !accountActionCode.Contains("Updating Like…") &&
            Regex.IsMatch(accountActionCode, @"context\.UserOperation = userOperation;\s*RenderVideoLike\(null\);") &&
            accountActionCode.Contains("RenderVideoLike(userOperation ? notice : null)") &&
            accountActionCode.Contains("likeArtwork.SetState(value, context?.UserOperation == true") &&
            !names.ContainsKey("PlayerLikeIndicator"),
            "Like startup stays silent; explicit actions show the glyph pending before any await, and confirmed state replaces the pending glyph");
        StateTests.Verify(new[] { "PlayerLikeArtwork", "PlayerSaveArtwork" }.All(name =>
                (string?)Named(name).Attribute("Width") == "18" && (string?)Named(name).Attribute("Height") == "18" &&
                (string?)Named(name).Attribute("IsHitTestVisible") == "False") &&
            Regex.IsMatch(saveArtworkCode, @"(?s)SetSavedListUpdate\(opening, true, rowIcon\);.*?await context\.Controller\.SetSavedListMembershipAsync") &&
            Regex.IsMatch(saveArtworkCode, @"(?s)void ShowLists\([^)]*\)\s*\{.*?opening\.Context\.UpdateSaveMembership\(lists\);.*?SetSavedListUpdate\(opening, false\);") &&
            Regex.IsMatch(saveArtworkCode, @"(?s)savedListOpening = null;.*?StopSavedListUpdate\(previous\);.*?previous\.Lifetime\.Cancel\(\);"),
            "Save animates the selected row and toolbar on explicit edits, renders membership only from returned rows, and retires artwork with the picker");
        var rollingIcon = File.ReadAllText(Path.Combine(app, "RollingAccountIcon.cs"));
        foreach (var action in new[] { "Like", "Save" })
        {
            var template = xml.Descendants().Single(e => (string?)e.Attribute(x + "Key") == $"Player{action}ArtworkTemplate");
            StateTests.Verify(new[] { "Outline", "Confirmed", "Band" }.All(layer =>
                    Named(action + layer).Name.LocalName == "Path" && Named(action + layer).Parent == template.Elements().Single() &&
                    (string?)Named(action + layer).Attribute("Stretch") == "None") &&
                Named(action + "Outline").Attribute("Data") is { } outline &&
                (string?)Named(action + "Band").Attribute("Data") == outline.Value &&
                (string?)Named(action + "Confirmed").Attribute("Data") == outline.Value &&
                (string?)Named(action + "Confirmed").Attribute("Fill") == "{ThemeResource PlayerAccountAccentBrush}",
                $"{action} layers instantiate separate WinUI geometry objects from identical path data");
        }
        StateTests.Verify(!Regex.IsMatch(rollingIcon, @"\.Data\s*=") &&
            rollingIcon.Contains("SpreadMethod = GradientSpreadMethod.Repeat") && rollingIcon.Contains("EndPoint = new Point(0, CycleHeight)") &&
            rollingIcon.Contains("From = 0, To = -CycleHeight") && !rollingIcon.Contains("AutoReverse") &&
            rollingIcon.Contains("if (animate && View.IsLoaded) StartRoll(offset);") &&
            rollingIcon.Contains("View.Loaded +=") && rollingIcon.Contains("View.Unloaded +=") &&
            rollingIcon.Contains("bool filled = !working && selected == true;"),
            "the fixed gradient rolls upward by exactly one period without reversing; reduced motion retains the band and only confirmed states fill");
        StateTests.Verify(code.Contains("WireVideoAccountActions();") &&
            accountActionCode.Contains("_ = UseVideoLikeAsync(userOperation: false);") &&
            accountActionCode.Contains("Click += async (_, _) => await UseVideoLikeAsync(userOperation: true)") &&
            accountActionCode.Contains("userOperation && known is { } value ? !value : null") &&
            Regex.IsMatch(accountActionCode, @"(?s)if \(desired is null\)\s*\{[^}]*GetVideoAccountStateAsync\(context.Video.VideoId, VideoAccountAction.Like, token\).*?else.*?SetVideoAccountActionAsync\(context.Video.VideoId, VideoAccountAction.Like, desired.Value, token\)") &&
            !accountActionCode.Contains("VideoAccountAction.WatchLater") && !accountActionCode.Contains("GetSavedListsAsync"),
            "startup and unknown Like only read the Like endpoint; only explicitly toggling known Like can write");
        StateTests.Verify(Regex.IsMatch(code, @"UpdateVideoAccountContext\(showTheater && !showChannelDetails \? selected : null\);") &&
            Regex.IsMatch(code, @"closingTheater = true;\s*RetireVideoAccountContext\(\);") &&
            Regex.IsMatch(windowClose, @"RetireVideoAccountContext\(\);[\s\S]*?FinishWindowCloseAsync") &&
            Regex.IsMatch(code, @"Closed \+= \(_, _\) =>\s*\{\s*closed = true;[\s\S]*?RetireVideoAccountContext\(\);"),
            "leaving the visible Theater or closing it or the window retires account actions before close drains");
        StateTests.Verify(Regex.IsMatch(accountActionCode, @"(?s)videoAccountContext = null;.*?previous\.Lifetime\.Cancel\(\);") &&
            accountActionCode.Contains("ReferenceEquals(controller.SelectedAccount, context.Account)") &&
            accountActionCode.Contains("controller.ActiveLoginId == context.LoginId") &&
            accountActionCode.Contains("ReferenceEquals(playback.Selected, context.Video)") &&
            Regex.IsMatch(accountActionCode, @"(?s)catch \(YouTubeException\).*?if \(!OwnsVideoAccountContext\(context\)\) return;.*?context.IsLiked = liked;") &&
            Regex.IsMatch(accountActionCode, @"(?s)if \(context\.Busy\)\s*\{.*?if \(userOperation && !context\.UserOperation\).*?context\.UserOperation = true;\s*RenderVideoLike\(null\);\s*UpdatePlayerControlsVisibility\(\);\s*\}\s*return;") &&
            accountActionCode.Contains("userOperation = context.UserOperation;") && accountActionCode.Contains("button.IsEnabled = context is not null;") &&
            accountActionCode.Contains("C<Button>(\"PlayerSaveButton\").IsEnabled = true;") && !accountActionCode.Contains("InteractivePlayer") &&
            Regex.IsMatch(accountActionCode, @"videoAccountContext = null;\s*HideSavedListFlyout\(\);") &&
            accountActionCode.Contains("Retry checking") &&
            accountActionCode.Contains("value == true") && accountActionCode.Contains("AutomationProperties.SetItemStatus"),
            "Like and Save belong to the chosen account and logical video independent of media readiness and Like busy state");
        StateTests.Verify(names.TryGetValue("PlayerTransportScroll", out var accountTransportScroll) && accountTransportScroll == "ScrollViewer" &&
            playerRow.Parent!.Parent == Named("PlayerTransportScroll") && Named("PlayerTransportScroll").Parent == Named("PlayerTransport") &&
            (string?)Named("PlayerTransportScroll").Attribute("HorizontalScrollMode") == "Enabled" &&
            (string?)Named("PlayerTransportScroll").Attribute("HorizontalScrollBarVisibility") == "Auto" &&
            (string?)Named("PlayerTransportScroll").Attribute("VerticalScrollMode") == "Disabled" &&
            code.Contains("row.Width = Math.Max(row.MinWidth, stageWidth - padding.Left - padding.Right);") &&
            code.Contains("videoAccountContext is { UserOperation: true }"),
            "extreme widths keep every transport action reachable in one native row, and an explicit account operation keeps its feedback visible");
        Console.WriteLine("PASS: native Like remains independent from Save, with unknown-state retry and playback ownership.");
        var share = playerRow.Elements().SingleOrDefault(e => (string?)e.Attribute("AutomationProperties.Name") == "Share video");
        StateTests.Verify(share?.Name.LocalName == "Button" && share.Attribute("Content") is null &&
            share.Elements().Any(e => e.Name.LocalName is "PathIcon" or "FontIcon" or "SymbolIcon") &&
            share.Descendants().Any(e => e.Name.LocalName == "Flyout" &&
                ((string?)e.Attribute("Placement"))?.StartsWith("Top", StringComparison.Ordinal) == true),
            "Share video is an accessible icon-only transport button with its own upward native flyout");
        var shareCode = File.ReadAllText(Path.Combine(app, "PlaybackShare.cs"));
        var shareCard = Named("ShareUrl").Ancestors().Single(e => e.Name.LocalName == "DataTemplate");
        var templateKey = (string)shareCard.Attribute(x + "Key")!;
        StateTests.Verify(shareCode.Contains($"(DataTemplate)root.Resources[\"{templateKey}\"]") && shareCode.Contains("flyout.Content = panel;"),
            "the Share flyout hosts the production share card template");
        foreach (Match lookup in Regex.Matches(shareCode, @"\((?<type>\w+)\)panel\.FindName\(""(?<name>[^""]+)""\)"))
            StateTests.Verify(shareCard.Descendants().Any(e => (string?)e.Attribute(x + "Name") == lookup.Groups["name"].Value && e.Name.LocalName == lookup.Groups["type"].Value),
                "typed Share lookup resolves inside the instantiated template: " + lookup.Groups["name"].Value);
        var opening = Regex.Match(shareCode, @"(?s)flyout\.Opening \+=.*?\r?\n        \};").Value;
        var copying = Regex.Match(shareCode, @"(?s)copy\.Click \+=.*?\r?\n        \};").Value;
        StateTests.Verify(opening.Contains("owner = InteractivePlayer;") && opening.Contains("video = playback.Selected;") &&
            opening.Contains("!watchProgress.IsSeeking") && opening.Contains("active.Player.PlaybackSession.Position") && opening.Contains("snapshot = position;") &&
            opening.Contains("includePosition.IsEnabled = snapshot.HasValue;") && shareCode.Contains("ReferenceEquals(owner, InteractivePlayer)") &&
            shareCode.Contains("ReferenceEquals(video, playback.Selected)") &&
            Regex.IsMatch(shareCode, @"IsCurrent\(\) \? VideoShareLink\.Build\(video!\.VideoId, shortLink\.IsChecked == true,\s*includePosition\.IsChecked == true \? snapshot : null\)"),
            "Share snapshots the committed native position on opening and rebuilds the displayed link from both options for the same active video");
        foreach (var option in new[] { "includePosition", "shortLink" })
            foreach (var transition in new[] { "Checked", "Unchecked" })
                StateTests.Verify(shareCode.Contains($"{option}.{transition} += (_, _) => RefreshLink();"),
                    $"Share refreshes the displayed link on {option}.{transition} without requiring a click");
        StateTests.Verify(Regex.Matches(shareCode, @"\bClipboard\.").Count == 1 &&
            Regex.IsMatch(copying, @"(?s)if \(!IsCurrent\(\) \|\| url\.Text\.Length == 0\) return;.*?package\.SetText\(url\.Text\);.*?copied = Clipboard\.SetContentWithOptions\(") &&
            copying.Contains("IsAllowedInHistory = false") && copying.Contains("IsRoamable = false") &&
            copying.Contains("catch (Exception) { copied = false; }") && copying.Contains("if (!copied) { url.Focus(FocusState.Programmatic); url.SelectAll(); }") &&
            copying.Contains("feedback.Text = copied ? \"Link copied\""),
            "only explicit Copy writes the current displayed link, disables roaming and history, and selects the link on clipboard failure");
        var shareUrl = Named("ShareUrl");
        var shareCopy = Named("ShareCopy");
        StateTests.Verify(shareUrl.Name.LocalName == "TextBox" && (string?)shareUrl.Attribute("IsReadOnly") == "True" &&
            (string?)shareUrl.Attribute("AutomationProperties.Name") == "YouTube link" &&
            shareCopy.Name.LocalName == "Button" && shareCopy.Parent == shareUrl.Parent && shareUrl.ElementsAfterSelf().Contains(shareCopy) &&
            (string?)shareCopy.Attribute("HorizontalAlignment") == "Right" && (string?)shareCopy.Attribute("AutomationProperties.Name") == "Copy link" &&
            shareCopy.Elements().Single().Name.LocalName == "FontIcon" && shareCopy.Attribute("Content") is null,
            "the selectable, read-only YouTube link field has a trailing icon-only copy command inside its grid");
        StateTests.Verify(shareCard.Descendants().Where(e => e.Name.LocalName == "CheckBox").Select(e => (string?)e.Attribute("Content"))
                .SequenceEqual(new[] { "Include playback position", "Use short link" }) &&
            Named("ShareFeedback").Ancestors().Contains(shareCard) && (string?)Named("ShareFeedback").Attribute("AutomationProperties.LiveSetting") == "Polite" &&
            Named("ShareClose").Ancestors().Contains(shareCard) && (string?)Named("ShareClose").Attribute("AutomationProperties.Name") == "Close share menu",
            "the native share card offers both link options, an accessible close button, and copy feedback");
        StateTests.Verify(code.Contains("WireVideoShare();") &&
            Regex.IsMatch(code, @"bool interacting = [^;]*\bplayerShareOpen\b") &&
            Regex.IsMatch(code, @"// Escape belongs to the open menu first\.\s*if \([^;]*\bplayerShareOpen\b[^;]*\) return;") &&
            Regex.IsMatch(code, @"void HidePlayerFlyouts\([^)]*\)\s*\{[^}]*PlayerShareFlyout\.Hide\(\);") &&
            code.Contains("C<Button>(\"PlayerShareButton\").IsEnabled = enabled;"),
            "Share keeps the transport visible, leaves Escape to the flyout, and closes with the other player flyouts");
        StateTests.Verify(Regex.IsMatch(shareCode, @"flyout\.Opened \+= [^\n]*if \(IsCurrent\(\)\) url\.Focus\(") &&
            Regex.IsMatch(shareCode, @"if \(args\.Key != VirtualKey\.Escape\) return;\s*args\.Handled = true;\s*Dismiss\(\);") &&
            Regex.IsMatch(shareCode, @"(?s)flyout\.Closed \+=.*?restoreFocus && IsCurrent\(\).*?playerShareOpen = false;.*?url\.Text = clock\.Text = feedback\.Text = string\.Empty;.*?if \(focusButton\) button\.Focus\(FocusState\.Keyboard\)"),
            "opening focuses the URL; Escape dismisses without toggling fullscreen and closing clears the old link before restoring launcher focus");
        Console.WriteLine("PASS: native video share template, transport lifecycle, playback snapshot and explicit clipboard wiring.");
        StateTests.Verify(!names.ContainsKey("PlayerSettingsGear") &&
            playerRow.Elements().Select(e => (string?)e.Attribute(x + "Name")).SequenceEqual(
                new[] { "PlayerLikeButton", "PlayerSaveButton", "PlayerSubscriptionButton", "PlayerDownloadButton", "PlayerSpeedButton", "PlayerQualityButton", "PlayerCaptionsButton", (string?)share!.Attribute(x + "Name"), "PlayerFullscreen" }) &&
            directMenus.All(entry => playerRow.Elements().Any(button => (string?)button.Attribute(x + "Name") == entry.Item1 &&
                button.Name.LocalName == "Button" && (string?)button.Attribute("AutomationProperties.Name") == entry.Item2 &&
                (string?)button.Attribute("ToolTipService.ToolTip") == entry.Item2 && button.Attribute("Content") is null &&
                button.Elements().Count(child => child.Name.LocalName is "PathIcon" or "Grid") == 1 &&
                button.Descendants().Any(child => child.Name.LocalName == "MenuFlyout" && (string?)child.Attribute("Placement") == "TopEdgeAlignedRight"))),
            "Speed, Quality and CC are icon-only sibling buttons with their own upward flyouts; no gear remains");
        var leadingControls = Named("PlayerPlay").Parent!;
        StateTests.Verify(Named("PlayerVolumeGroup").Parent == leadingControls && leadingControls.Parent == playerRow.Parent &&
            (double?)leadingControls.Attribute("ColumnSpacing") >= 10 &&
            (double?)playerRow.Attribute("Spacing") >= 10 &&
            (double?)playerRow.Parent!.Attribute("ColumnSpacing") >= 10,
            "both groups in the bottom playback row leave at least 10 DIPs between neighboring buttons and between the groups");
        StateTests.Verify((string?)playerRow.Parent!.Attribute(x + "Name") == "PlayerTransportRow" &&
            (string?)leadingControls.Attribute(x + "Name") == "PlayerLeadingControls" &&
            (string?)playerRow.Attribute(x + "Name") == "PlayerTrailingControls" && Regex.IsMatch(code,
                @"(?s)private void ResizePlayerTransport\(double stageWidth\).*?var spacing = stageWidth < 574 \? 4d : 10d;\s*C<Grid>\(""PlayerTransportRow""\)\.ColumnSpacing = spacing;\s*C<Grid>\(""PlayerLeadingControls""\)\.ColumnSpacing = spacing;\s*C<StackPanel>\(""PlayerTrailingControls""\)\.Spacing = spacing;.*?bool compact = stageWidth < 516;.*?if \(slot.Width == slotWidth\) return;"),
            "narrow stages budget the added subscription slot and update spacing even when the reserved volume slot stays the same size");
        StateTests.Verify(code.Contains("WirePlayerFlyout(PlayerFlyout(\"PlayerCaptionsButton\"), PopulateCaptionFlyout);") &&
            captionCode.Contains("playbackResolver.GetCaptionTracks(catalog)") && captionCode.Contains("Captions unavailable") &&
            captionCode.Contains("AddChoice(\"Off\", null);") && captionCode.Contains("track.IsAutomatic") &&
            captionCode.Contains("Loading captions…") && captionCode.Contains("Could not load captions"),
            "the direct CC flyout offers Off, real language tracks and caption availability/loading/error feedback");
        StateTests.Verify(directMenus.All(entry => Named(entry.Item1).Descendants().Any(e => e.Name.LocalName == "PathIcon" &&
                (string?)e.Attribute("Width") == "18" && (string?)e.Attribute("Height") == "18" &&
                Regex.Matches((string)e.Attribute("Data")!, @"\d+(?:\.\d+)?").All(n => double.Parse(n.Value, System.Globalization.CultureInfo.InvariantCulture) <= 18))) &&
            code.Contains("ResizePlayerTransport(args.NewSize.Width);") && code.Contains("var slotWidth = compact ? 48d : 78d;") &&
            code.Contains("((RectangleGeometry)slot.Clip).Rect = new Windows.Foundation.Rect(0, 0, slotWidth, slot.Height);") &&
            code.Contains("transform.X = timeTransform.X = volumeRevealed ? 0 : -slotWidth;") &&
            Regex.IsMatch(windowClose, @"if \(allowWindowClose\) return;\s*playerFlyoutsClosing = true;\s*playback\.BeginWindowClose\(\);\s*RetireSubscriptionContext\(\);\s*HidePlayerFlyouts\(\);") &&
            code.Contains("InteractivePlayer => !closed && !playerFlyoutsClosing"),
            "direct icons fit their slots, compact transport reflows the reserved volume slot, and startup of window close retires the flyouts");
        StateTests.Verify(code.Contains("RefreshCaptionCatalog(showTheater ? source?.Catalog : null);") &&
            code.Contains("RefreshCaptionCatalog(null);") &&
            Regex.IsMatch(captionCode, @"if \(ReferenceEquals\(captionCatalog, catalog\)\) return;\s*captionCatalog = catalog;\s*ResetCaptionSelection\(\);"),
            "caption selection and in-flight work reset on catalog change and close, not a same-catalog native quality replacement");
        StateTests.Verify(Regex.IsMatch(captionCode, @"captionRequest = null;\s*previous\?\.Cancel\(\);") &&
            Regex.IsMatch(captionCode, @"await playbackResolver\.GetCaptionCuesAsync\(catalog, track, request.Token\)[\s\S]*?!ReferenceEquals\(captionRequest, request\)[\s\S]*?!OwnsCaptionCatalog\(catalog\)[\s\S]*?captionTimeline = timeline;"),
            "a superseded language, Off, or video replacement cannot render delayed caption data");
        StateTests.Verify(Regex.IsMatch(code, @"private void OnWindowClosing\([^\r\n]*\)\s*\{\s*if \(allowWindowClose\) return;\s*playerFlyoutsClosing = true;\s*playback\.BeginWindowClose\(\);[\s\S]*?RetireCaptionsForClose\(\);\s*if \(drainingWindowWatch\)") &&
            Regex.IsMatch(captionCode, @"void RetireCaptionsForClose\(\)\s*\{\s*captionsClosing = true;\s*RefreshCaptionCatalog\(null\);") &&
            Regex.IsMatch(captionCode, @"bool OwnsCaptionCatalog\(PlaybackMedia catalog\) => !closed && !captionsClosing") &&
            captionCode.Contains("|| !OwnsCaptionCatalog(catalog)) return;"),
            "deferred window close retires pending captions before draining and blocks a new selection during shutdown");
        StateTests.Verify(overlayUpdate.Contains("UpdateCaptionText(view.Position);") &&
            Regex.IsMatch(code, @"(?s)view.SeekCompleted \+= SeekCompleted;.*?ShowCaptionText\(null\);\s*watchProgress\.BeginSeek\(\);\s*view\.Position = target;") &&
            code.Contains("UpdateCaptionText(sender.Position)") && captionCode.Contains("captionTimeline?.TextAt(position)") &&
            code.Contains("SizeChanged += (_, _) => UpdateCaptionPlacement();") && captionCode.Contains("C<StackPanel>(\"PlayerTransport\").ActualHeight"),
            "caption lookup samples the actual native clock, clears at seek, and stays above the transport without depending on its opacity");
        StateTests.Verify(code.Contains("WirePlayerFlyout(PlayerFlyout(\"PlayerSpeedButton\"), PopulateSpeedFlyout);") &&
            code.Contains("WirePlayerFlyout(PlayerFlyout(\"PlayerQualityButton\"), PopulateQualityFlyout);") &&
            code.Contains("openPlayerFlyouts.Add(flyout);") && code.Contains("openPlayerFlyouts.Remove(flyout);") &&
            code.Contains("bool interacting = openPlayerFlyouts.Count > 0 ||") &&
            Regex.IsMatch(code, @"// Escape belongs to the open menu first\.\s*if \(openPlayerFlyouts.Count > 0 \|\|") &&
            Regex.IsMatch(code, @"private void SetFullscreen\([^\r\n]+\)\s*\{[^}]*HidePlayerFlyouts\(\);") &&
            Regex.IsMatch(code, @"boundSession = source;[\s\S]*?HidePlayerFlyouts\(retireItems: true, hideSavedLists: false\);") &&
            code.Contains("if (retireItems) flyout.Items.Clear();"),
            "media flyouts dismiss on source or presenter changes; the logical video's Save picker can survive native source attachment");
        Console.WriteLine("PASS: Theater caption controls, plain-text overlay and playback lifecycle wiring.");
        var close = xml.Descendants().SingleOrDefault(e => (string?)e.Attribute(x + "Name") == "PlayerCloseButton");
        var transport = Named("PlayerTransport");
        var progress = xml.Descendants().SingleOrDefault(e => (string?)e.Attribute(x + "Name") == "PlayerProgressButton");
        StateTests.Verify(overlay?.Name.LocalName == "Grid" && overlay.Attribute("Background") is null &&
            close?.Name.LocalName == "Button" && close.Ancestors().Contains(overlay) && transport.Parent == overlay &&
            transport.ElementsAfterSelf().Any(e => close.Ancestors().Contains(e)) && (string?)transport.Attribute("VerticalAlignment") == "Bottom" &&
            (string?)close.Parent?.Attribute("HorizontalAlignment") == "Right" && (string?)close.Parent?.Attribute("VerticalAlignment") == "Top" &&
            (string?)close.Attribute("AutomationProperties.Name") == "Close video",
            "the top-right close action and bottom transport share a fading overlay that leaves the video surface tappable");
        StateTests.Verify(progress?.Name.LocalName == "Button" && progress.Parent == close!.Parent && progress.ElementsAfterSelf().FirstOrDefault() == close &&
            (string?)progress.Attribute("AutomationProperties.Name") == "Playback progress" &&
            progress.Descendants().Any(e => e.Name.LocalName == "Flyout" && ((string?)e.Attribute("Placement"))?.StartsWith("Bottom", StringComparison.Ordinal) == true),
            "a native playback progress flyout opens below the hamburger immediately left of the close button");
        var ns = xml.Root!.Name.Namespace;
        var download = xml.Descendants().SingleOrDefault(e => (string?)e.Attribute(x + "Name") == "PlayerDownloadButton");
        var chevron = xml.Descendants().SingleOrDefault(e => (string?)e.Attribute(x + "Name") == "PlayerDownloadOptionsButton");
        StateTests.Verify(download?.Name.LocalName == "Button" && download.Ancestors().Contains(transport) &&
            chevron is null && download.ElementsAfterSelf().FirstOrDefault() == Named("PlayerSpeedButton") &&
            (string?)download.Attribute("AutomationProperties.Name") == "Download video" &&
            download.Descendants(ns + "Flyout").Any(e => (string?)e.Attribute("Placement") == "TopEdgeAlignedRight" &&
                (string?)e.Attribute("FlyoutPresenterStyle") == "{StaticResource DownloadFormatsPresenter}"),
            "a native Download flyout is anchored immediately left of the three direct playback options");
        var downloadCode = File.ReadAllText(Path.Combine(app, "PlaybackDownload.cs"));
        var downloadFlyout = Regex.Match(downloadCode, @"private void PopulateDownloadFormats\(\)[\s\S]*?\r?\n    \}").Value;
        StateTests.Verify(Regex.IsMatch(downloadFlyout,
            @"if \(width < 250\)[\s\S]*?Grid\.SetRow\(quality, 1\);\s*Grid\.SetRow\(save, 2\);[\s\S]*?else\s*\{[\s\S]*?Grid\.SetColumn\(quality, 1\);\s*Grid\.SetColumn\(save, 2\);") &&
            downloadFlyout.Contains("new Grid { ColumnSpacing = 6, RowSpacing = 6 }") &&
            downloadFlyout.Contains("VerticalScrollMode = ScrollMode.Enabled, VerticalScrollBarVisibility = ScrollBarVisibility.Auto"),
            "at a 240-DIP window, each Download group stacks its full-width dropdowns above the icon in the vertical scroller; wide cards keep the three columns");
        StateTests.Verify(!downloadCode.Contains("PlayerDownloadButton.Click +=") &&
            Regex.Matches(downloadFlyout, @"\bAddRow\(").Count == 3 &&
            Regex.IsMatch(downloadFlyout, @"AddRow\(""Video \+ audio"", ""\\uE714"", MediaExportFormat\.Mp4, MediaExportFormat\.WebM\);\s*AddRow\(""Audio only"", ""\\uE8D6"", MediaExportFormat\.M4a, MediaExportFormat\.Mp3\);") &&
            Regex.IsMatch(downloadFlyout, @"row\.Children\.Add\(format\);\s*row\.Children\.Add\(quality\);\s*row\.Children\.Add\(save\);"),
            "the transport icon opens two action groups, each retaining format, quality and download control order");
        StateTests.Verify(Regex.IsMatch(downloadFlyout, @"void AddRow\([\s\S]*?var selection = new DownloadQualitySelection\(downloadPreferences\);\s*bool restoringQuality = false;\s*quality\.SelectionChanged \+= [\s\S]*?if \(!restoringQuality && choice is not null\) selection\.Remember\(choice\);") &&
            Regex.IsMatch(downloadFlyout, @"format\.SelectionChanged \+= [\s\S]*?restoringQuality = true;\s*quality\.SelectedIndex = selection\.InitialIndex\(fileFormat, choices\);\s*restoringQuality = false;"),
            "each newly built row remembers explicit selections separately from programmatic restores and saved export preferences");
        StateTests.Verify(Regex.IsMatch(downloadFlyout, @"format\.SelectionChanged \+= [\s\S]*?quality\.Items\.Clear\(\);[\s\S]*?choice\.Format == fileFormat") &&
            Regex.Matches(downloadFlyout, @"DownloadCurrentVideoAsync\(").Count == 1 &&
            Regex.IsMatch(downloadFlyout, @"var save = new Button \{ Content = new FontIcon \{ Glyph = ""\\uE896""") &&
            downloadFlyout.Contains("AutomationProperties.SetName(save, action)") &&
            Regex.IsMatch(downloadFlyout, @"save\.Click \+= [\s\S]*?!playerDownloadOpen \|\| !ReferenceEquals\(PlayerDownloadFlyout\.Content, panel\)[\s\S]*?option\.Format != fileFormat\) return;\s*await DownloadCurrentVideoAsync\(catalog, option, DownloadFormatLabel\(fileFormat\)\);") &&
            Regex.IsMatch(downloadCode, @"downloadPicking = true;\s*PlayerDownloadFlyout\.Hide\(\);[\s\S]*?DownloadSaveDialog\.Pick\("),
            "format changes refresh only that row's qualities; only its named download icon dismisses the flyout and starts Save As for the matching selection");
        StateTests.Verify(code.Contains("WirePlaybackDownload();") && code.Contains("openPlayerFlyouts.Count > 0 || playerProgressOpen || playerDownloadOpen") &&
            code.Contains("RefreshPlaybackDownloadContext();") &&
            downloadCode.Contains("playbackResolver.GetExportOptions(catalog)") && !downloadCode.Contains("ResolveAsync("),
            "the anchored menu keeps transport visible, dismisses before fullscreen Escape, and reads only the current catalog");
        var saveCode = File.ReadAllText(Path.Combine(app, "DownloadSaveDialog.cs"));
        StateTests.Verify(downloadCode.Contains("DownloadSaveDialog.Pick(") &&
            saveCode.Contains("[new FileTypeFilter(formatLabel, \"*\" + extension)]") &&
            saveCode.Contains("NoTestFileCreate") &&
            downloadCode.Contains("new FileOpenPicker(AppWindow.Id)") && downloadCode.Contains("IsFfmpegPath(") &&
            downloadCode.Contains("var exportChoice = (catalog.VideoId, option.Format, option.Height, option.AudioBitrateKbps);") &&
            Regex.IsMatch(downloadCode, @"if \(option\.Format != MediaExportFormat\.M4a\)\s*\{[\s\S]*?portableFfmpeg\.OpenAsync\(token\)[\s\S]*?ffmpegPath = managedFfmpeg\?\.Installation\.Path;\s*if \(ffmpegPath is null \|\| ffmpegFallback == \(exportChoice, ffmpegPath\)\)\s*\{[\s\S]*?new FileOpenPicker") &&
            Regex.IsMatch(downloadCode, @"if \(error\.Code == ""ffmpeg_failed"" && managedFfmpeg is not null\)\s*ffmpegFallback = \(exportChoice, managedFfmpeg\.Installation\.Path\);") &&
            Regex.IsMatch(downloadCode, @"await downloadTransfer;[\s\S]*?finally\s*\{\s*managedFfmpeg\?\.Dispose\(\);") &&
            downloadCode.Contains("OwnsDownloadCatalog(catalog)") && downloadCode.Contains("playbackResolver.ExportAsync(catalog, option, destination, ffmpegPath, progress, token, downloadJournal)"),
            "only an explicitly selected destination and, for converted formats, ffmpeg are passed to the current catalog's export");
        var downloadsCode = File.ReadAllText(Path.Combine(app, "DownloadsView.cs"));
        StateTests.Verify(Regex.IsMatch(downloadCode, @"if \(double\.IsFinite\(value\) && value >= 0\.99\) job\.MarkCommitAdmitted\(\);\s+uiProgress\.Report\(value\);") &&
            downloadCode.Contains("DownloadCommitting ? \"Saving download…\" : \"Finishing download…\"") &&
            downloadCode.Contains("if (!CanCancelDownload || downloadRequest is not { } request) return;") &&
            downloadCode.Contains("cancel.IsEnabled = transferring && CanCancelDownload;") &&
            downloadsCode.Contains("downloadCancelButton.IsEnabled = CanCancelDownload;"),
            "conversion stays cancelable; publication disables Cancel, including a queued Cancel click");
        StateTests.Verify(Regex.IsMatch(downloadCode, @"if \(closing \|\| activeDownload is null\) downloadRequest\?\.Cancel\(\);") &&
            Regex.IsMatch(downloadCode, @"if \(!OwnsDownloadCatalog\(catalog\) \|\| token.IsCancellationRequested\) return;\s*downloadPicking = false;\s*activeDownload =") &&
            Regex.IsMatch(downloadCode, @"new Progress<double>\(value =>\s*\{\s*if \(!ReferenceEquals\(downloadRequest, request\)[^;]+return;") &&
            downloadCode.Contains("RefreshDownloadsAsync()"),
            "player changes retire selection only, admitted exports report by request identity, and completion refreshes durable rows");
        StateTests.Verify(new[] { "DownloadActiveGroup", "DownloadCleanupGroup", "DownloadCompletedGroup", "DownloadsEmpty" }
            .All(name => Named(name).Ancestors().Contains(Named("DownloadsPanel"))) &&
            (string?)Named("DownloadsFeedback").Attribute("AutomationProperties.LiveSetting") == "Polite" &&
            downloadsCode.Contains("root.Loaded += (_, _) => downloadRecovery ??= InitializeDownloadsAsync()") &&
            Regex.IsMatch(downloadsCode, @"await RefreshDownloadsAsync\(\);\s*try\s*\{\s*await Task\.Run\(downloadJournal\.RecoverPending\);") &&
            downloadsCode.Contains("var snapshot = await Task.Run(downloadJournal.ReadLocal);") &&
            !downloadsCode.Contains("downloadJournal.Read()") &&
            !downloadsCode.Contains("File.Delete(") && !downloadsCode.Contains("Directory.EnumerateFiles("),
            "native Downloads groups use the stored journal and recovery is off the UI thread and limited to exact obligations");
        StateTests.Verify(!downloadCode.Contains("downloadRecovery") && !downloadCode.Contains("Preparing downloads…"),
            "pending startup recovery does not gate admission after the user picks all export inputs");
        StateTests.Verify(Regex.IsMatch(downloadCode, @"activeDownload = new\([^;]+;\s*(?://[^\r\n]*\s+)?\+\+downloadSnapshotGeneration;\s*downloadSnapshotLoading = false;") &&
            Regex.IsMatch(downloadsCode, @"if \(closed \|\| drainingWindowWatch \|\| generation != downloadSnapshotGeneration\) return;\s*hasDownloadSnapshot = true;\s*ApplyDownloadSnapshot\(snapshot\);") &&
            Regex.IsMatch(downloadsCode, @"finally\s*\{\s*if \(!closed && !drainingWindowWatch && activeDownload is null\) await RefreshDownloadsAsync\(\);"),
            "admission retires stale snapshots, and startup recovery requests a fresh local read once idle without replacing a live export row");
        var launchDownload = Regex.Match(downloadsCode, @"private async Task LaunchDownloadAsync\([^\r\n]*\)[\s\S]*?\r?\n    \}").Value;
        StateTests.Verify(Regex.IsMatch(launchDownload,
            @"try\s*\{\s*using var lease = await Task\.Run\(\(\) => downloadJournal\.AcquireCompleted\(receipt\.Id\)\);\s*if \(!IsDownloadsVisit\(visit\) \|\| !downloadSnapshot\.Completed.Contains\(receipt\)\) return;") &&
            Regex.IsMatch(launchDownload, @"StorageFile\.GetFileFromPathAsync\(lease\.Path\);\s*if \(!IsDownloadsVisit\(visit\) \|\| !downloadSnapshot\.Completed\.Contains\(receipt\)\) return;") &&
            Regex.IsMatch(launchDownload, @"else\s*\{\s*var folder = await StorageFolder\.GetFolderFromPathAsync\(Path\.GetDirectoryName\(lease\.Path\)!\);\s*if \(!IsDownloadsVisit\(visit\) \|\| !downloadSnapshot\.Completed\.Contains\(receipt\)\) return;[^}]*options\.ItemsToSelect\.Add\(file\);\s*launched = await Launcher\.LaunchFolderAsync\(folder, options\);") &&
            launchDownload.Contains("await Launcher.LaunchFileAsync(file)") && !launchDownload.Contains("ResolveCompletedPath"),
            "completed row actions hold the verified file lease through both awaited launches and recheck receipt and visit after storage awaits");
        var actionThemes = close!.Parent!.Element(ns + "StackPanel.Resources")?.Element(ns + "ResourceDictionary")?
            .Element(ns + "ResourceDictionary.ThemeDictionaries");
        string? ActionColor(string theme, string key) => (string?)actionThemes?.Elements(ns + "ResourceDictionary")
            .SingleOrDefault(e => (string?)e.Attribute(x + "Key") == theme)?.Elements(ns + "SolidColorBrush")
            .SingleOrDefault(e => (string?)e.Attribute(x + "Key") == key)?.Attribute("Color");
        foreach (var state in new[] { "PointerOver", "Pressed" })
        {
            StateTests.Verify(ActionColor("Default", "ButtonForeground" + state) == "White" &&
                Regex.IsMatch(ActionColor("Default", "ButtonBackground" + state) ?? "", @"^#[0-4][0-9A-F][0-4][0-9A-F][0-4][0-9A-F]$"),
                $"top-right player buttons retain white glyphs on an opaque dark fill over bright video in {state}");
            StateTests.Verify(ActionColor("HighContrast", "ButtonForeground" + state) == "{ThemeResource SystemColorHighlightTextColor}" &&
                ActionColor("HighContrast", "ButtonBackground" + state) == "{ThemeResource SystemColorHighlightColor}",
                $"top-right player buttons honor system high-contrast colors in {state}");
        }
        var progressCode = File.ReadAllText(Path.Combine(app, "PlaybackProgressFlyout.cs"));
        StateTests.Verify(progressCode.Contains("details.Children.Add(reachabilityDetails);") &&
            progressCode.Contains("PlaybackProgressSummary.ReachabilityLines(state.Discovery, includeCount: false)"),
            "reachability diagnostics stay inside Find video streams and use the sanitized formatter");
        StateTests.Verify(progressCode.Contains("playerReadyToggle.IsChecked = false;") &&
            progressCode.Contains("PlaybackProgressSummary.PlayerReadyLines(state)") &&
            progressCode.Contains("PlaybackProgressSummary.PlayerReadyStep ? playerReadyToggle") &&
            progressCode.Contains("toggle.Checked +=") && progressCode.Contains("toggle.Unchecked +="),
            "Player ready is an attempt-scoped disclosure populated from the same snapshot formatter as Copy");
        StateTests.Verify(Regex.IsMatch(progressCode, @"progressCopy\.Click \+= \(_, _\) => CopyPlaybackSummary\(\);") &&
            Regex.IsMatch(progressCode, @"void CopyPlaybackSummary\(\)\s*\{\s*if \(closed \|\| !playerProgressOpen \|\| settingsVisible[^;]+return;") &&
            progressCode.Contains("PlaybackProgressSummary.Format(state, startupAutoHeight, AppVersion,") &&
            progressCode.Contains("selected.VideoId, playback.StartupRetryCount, playback.PreviousStartup, playback.StartupAttemptIsAutomatic)") &&
            progressCode.Contains("Includes the YouTube video ID. Review before sharing an unlisted video.") &&
            Regex.Matches(progressCode, @"\bClipboard\.").Count == 1 &&
            progressCode.Contains("IsAllowedInHistory = false, IsRoamable = false") &&
            progressCode.Contains("AutomationProperties.SetLiveSetting(copyFeedback, AutomationLiveSetting.Polite)") &&
            progressCode.Contains("AutomationEvents.LiveRegionChanged"),
            "explicit activation copies an allowlisted summary of the current attempt with accessible clipboard feedback");
        StateTests.Verify(!xml.Descendants().Any(e => (string?)e.Attribute("Header") == "Parallel reachability checks" ||
            ((string?)e.Attribute(x + "Name"))?.StartsWith("ReachabilityChecks", StringComparison.Ordinal) == true) &&
            !code.Contains("ReachabilityPreference", StringComparison.Ordinal) &&
            Named("StartupQualityChooser").Parent == Named("WatchHistorySync").Parent,
            "Playback Settings keeps Auto startup quality and history reporting, with no reachability preference");
        StateTests.Verify(Regex.IsMatch(code, @"StartStartupTiming\(\)\s*\{\s*startupAutoHeight = startupQuality;\s*return PlaybackTiming\.StartForStartup\(\);") &&
            Regex.IsMatch(code, @"StartStartupTiming\)\s*\{\s*StartupRetryDelay = Task\.Delay,\s*FindRecentProgressAsync = \(id, ct\) => controller\?\.FindRecentProgressAsync\(id, ct\)") &&
            code.Contains("CreateAsync(playbackResolver, media, ct, timing, startupAutoHeight)") &&
            Regex.IsMatch(progressCode, @"displayedStartup = timing;\s*discoveryToggle\.IsChecked = false;\s*playerReadyToggle\.IsChecked = false;\s*SetCopyFeedback\(string\.Empty\);"),
            "each new attempt, including Retry, captures its settings and clears the previous disclosure and clipboard feedback");
        var recoveryStatus = Named("PlayerStartupRecovery");
        StateTests.Verify(recoveryStatus.Parent?.Parent == Named("PlayerStage") &&
            (string?)recoveryStatus.Attribute("Visibility") == "Collapsed" &&
            (string?)recoveryStatus.Attribute("TextWrapping") == "Wrap" &&
            (string?)recoveryStatus.Attribute("AutomationProperties.LiveSetting") == "Polite" &&
            (string?)recoveryStatus.Parent?.Attribute("IsHitTestVisible") == "False" &&
            code.Contains("UpdateStartupRecovery();") && progressCode.Contains("status.Visibility = ToVisibility(message.Length > 0);") &&
            progressCode.Contains("Still trying to start playback"),
            "automatic retry status is visible directly on the common stage, accessible, and never blocks the close action");
        StateTests.Verify(!progressCode.Contains("Timing is for this startup attempt", StringComparison.Ordinal) &&
            progressCode.Contains("progressNote.Visibility = ToVisibility(note.Length > 0);") &&
            progressCode.Contains("Playback started, then stopped. You can retry."),
            "successful startup has no persistent guidance; retry guidance remains available");
        StateTests.Verify(!Regex.IsMatch(progressCode, @"MaxHeight\s*=\s*\d") &&
            progressCode.Contains("scroll.MaxHeight = Math.Max(80, xamlRoot.Size.Height - 90);") &&
            progressCode.Contains("VerticalScrollBarVisibility = ScrollBarVisibility.Auto"),
            "the expanded checklist can use the available window height with scrolling only as an overflow fallback");
        var startupSample = Regex.Match(code, @"ObserveStartupClock\(!playback\.QualityBusy[^;]*;");
        StateTests.Verify(startupSample.Success && !startupSample.Value.Contains("watchProgress", StringComparison.Ordinal),
            "startup clock observation must not wait indefinitely for the History seek-completion gate");
        StateTests.Verify(overlayUpdate.Contains("overlay.Visibility = ToVisibility(theaterActive);") &&
            overlayUpdate.Contains("var transport = C<StackPanel>(\"PlayerTransport\");") &&
            overlayUpdate.Contains("bool accountOnly = theaterActive && playback.Error is not null && (videoAccountContext is not null || subscriptionContext is not null);") &&
            overlayUpdate.Contains("transport.Visibility = ToVisibility(ready || accountOnly);") &&
            overlayUpdate.Contains("seekSurface.Visibility = ToVisibility(ready);") &&
            overlayUpdate.Contains("C<Grid>(\"PlayerLeadingControls\").Visibility = ToVisibility(ready);") &&
            Regex.IsMatch(overlayUpdate, @"(?s)foreach \(var name in new\[\] \{ ""PlayerDownloadButton"", ""PlayerSpeedButton"", ""PlayerQualityButton"",\s*""PlayerCaptionsButton"", ""PlayerShareButton"", ""PlayerFullscreen"" \}\)\s*C<Button>\(name\)\.Visibility = ToVisibility\(ready\);") &&
            Named("PlayerSeek").Parent == Named("PlayerSeekSurface") &&
            Named("PlayerError").Parent == Named("TheaterDetails") && Named("PlayerRetryButton").Ancestors().Contains(Named("TheaterDetails")) &&
            Regex.IsMatch(overlayUpdate, @"(?s)if \(!ready\).*?playerRunning = false;.*?playerClock\?\.Stop\(\);\s*UpdatePlayerControlsVisibility\(\);\s*return;"),
            "the transport stays hidden during startup; failed playback keeps the account actions and Close reachable without media controls");
        var closeTheater = Regex.Match(code, @"private async Task CloseVideoAsync\(\)[\s\S]*?\r?\n    \}").Value;
        StateTests.Verify(code.Contains("C<Button>(\"PlayerCloseButton\").Click += async (_, _) => await CloseVideoAsync();") &&
            Regex.IsMatch(closeTheater, @"await FlushWatchProgressAsync\(budget\.Token\);[\s\S]*?playback\.Back\(\);\s*RestoreLibraryFocus\(origin\);\s*QueueSubscriptionFeedRefresh\(origin\);"),
            "close returns to the feed and restores its focus before queuing a changed-subscription refresh");
        StateTests.Verify(Regex.IsMatch(closeTheater, @"if \(playback\.Active is \{ IsOpened: true, StartingFromPosition: false, HasFailed: false \} active\)") &&
            !closeTheater.Contains("InteractivePlayer", StringComparison.Ordinal),
            "Theater X samples the committed opened player even while quality confirmation disables the transport");
        StateTests.Verify(Regex.IsMatch(closeTheater,
            @"MediaPlaybackState\.Paused[\s\S]*?watchProgress\.SettledPosition\(active, view\.Position, view\.NaturalDuration\)[\s\S]*?playback\.RememberPosition\(active, position\);[\s\S]*?closingTheater = true;"),
            "Theater X captures a settled paused position separately from watched time, before tearing down its source");
        StateTests.Verify(Regex.IsMatch(closeTheater, @"closingTheater = true;[\s\S]*?playback\.StopForClose\(\);[\s\S]*?await FlushWatchProgressAsync"),
            "Theater X retires playback and pending quality before awaiting History");
        StateTests.Verify(code.Contains("stage.PointerEntered +=") && code.Contains("UIElement.PointerMovedEvent") &&
            code.Contains("stage.PointerExited +=") && code.Contains("overlay.OpacityTransition") &&
            Regex.IsMatch(code, @"bool show = PlayerControlsVisibility\.ShouldShow\(playerRunning, lastPlayerActivity, Environment\.TickCount64, interacting\);") &&
            code.Contains("overlay.IsHitTestVisible = show;"),
            "routed activity drives the same transport fade in both modes without leaving an invisible mouse hit target");
        var videoHitArea = xml.Descendants().SingleOrDefault(e => (string?)e.Attribute(x + "Name") == "PlayerVideoHitArea");
        StateTests.Verify(videoHitArea is not null && videoHitArea.Parent == player.Parent &&
            (string?)videoHitArea.Attribute("Background") == "Transparent" && videoHitArea.ElementsBeforeSelf().Contains(player) &&
            videoHitArea.ElementsAfterSelf().Contains(overlay!), "video clicks have a dedicated hit target behind the transport controls");
        var feedback = xml.Descendants().SingleOrDefault(e => (string?)e.Attribute(x + "Name") == "PlayerTapFeedback");
        StateTests.Verify(feedback is not null && feedback.Parent == player.Parent &&
            feedback.ElementsBeforeSelf().Contains(videoHitArea!) && feedback.ElementsAfterSelf().Contains(overlay!) &&
            (string?)feedback.Attribute("HorizontalAlignment") == "Center" && (string?)feedback.Attribute("VerticalAlignment") == "Center" &&
            (string?)feedback.Attribute("Opacity") == "0" && (string?)feedback.Attribute("IsHitTestVisible") == "False" &&
            (string?)feedback.Attribute("AutomationProperties.AccessibilityView") == "Raw" && Named("PlayerTapIcon").Ancestors().Contains(feedback),
            "play/pause feedback starts hidden, centered above the video, and never intercepts input");
        StateTests.Verify(Regex.IsMatch(code, @"C<Border>\(""PlayerVideoHitArea""\)\.Tapped\s*\+=\s*\([^\r\n]*\)\s*=>\s*\{\s*if \(args\.PointerDeviceType != Microsoft\.UI\.Input\.PointerDeviceType\.Mouse && !C<Grid>\(""PlayerOverlay""\)\.IsHitTestVisible\)\s*\{\s*lastPlayerActivity = Environment\.TickCount64;\s*UpdatePlayerControlsVisibility\(\);\s*\}\s*else TogglePlayerPlayback\(showFeedback: true\);\s*args\.Handled = true;"),
            "touch and pen taps reveal hidden controls without pausing playback; other video taps still toggle playback");
        StateTests.Verify(
            code.Contains("C<Button>(\"PlayerPlay\").Click += (_, _) => TogglePlayerPlayback();") &&
            Regex.IsMatch(code, @"void TogglePlayerPlayback\(bool showFeedback = false\)\s*\{\s*if \(InteractivePlayer is") &&
            code.Contains("if (accepted && showFeedback && ReferenceEquals(active, InteractivePlayer)) ShowPlayerTapFeedback(pause);"),
            "only video taps that send a command to the current player show feedback; the button shares the guarded toggle");
        StateTests.Verify(Regex.IsMatch(code, @"if \(playback\.QualityBusy\)\s*\{[^}]*playerTapFade\?\.Stop\(\);"),
            "feedback resets when quality switching starts, before a candidate can attach");
        var fullscreenChange = Regex.Match(code, @"private void SetFullscreen\(bool enabled, bool restoreFocus\)[\s\S]*?\r?\n    \}").Value;
        StateTests.Verify(player.Ancestors().Contains(theater) && fullscreenChange.Length > 0 &&
            !Regex.IsMatch(fullscreenChange, @"\.Children\.(Add|Remove|Clear|Insert|RemoveAt)\("),
            "entering and exiting fullscreen keeps the live media and overlay attached to the same Theater tree");
        foreach (var (name, type) in new[] { ("PlayerSeek", "Slider"), ("PlayerPlay", "Button"), ("PlayerMute", "Button"),
            ("PlayerVolume", "Slider"), ("PlayerSpeedButton", "Button"), ("PlayerQualityButton", "Button"),
            ("PlayerCaptionsButton", "Button"), ("PlayerFullscreen", "Button") })
            StateTests.Verify(Named(name).Name.LocalName == type && Named(name).Ancestors().Contains(transport), "native action inside the bottom transport: " + name);
        var volume = Named("PlayerVolume");
        var mute = Named("PlayerMute");
        var volumeGroup = Named("PlayerVolumeGroup");
        var slot = xml.Descendants().SingleOrDefault(e => (string?)e.Attribute(x + "Name") == "PlayerVolumeSlot");
        var reveal = volume.Parent;
        StateTests.Verify(slot is not null && slot.Parent == volumeGroup && reveal?.Parent == slot && mute.Parent == volumeGroup &&
            (string?)slot.Attribute("Width") == "78" && (string?)slot.Attribute("Height") == "36" &&
            (string?)slot.Attribute("Background") == "Transparent" && (string?)slot.Attribute("IsHitTestVisible") == "False" &&
            slot.Attribute("Visibility") is null && volumeGroup.Attribute("Background") is null &&
            (string?)reveal.Attribute("Visibility") == "Collapsed" &&
            (string?)volume.Attribute("IsTabStop") == "False" && mute.ElementsAfterSelf().Contains(slot),
            "a permanently sized, clipped volume slot leaves the transport geometry unchanged and has no closed hover target");
        StateTests.Verify((string?)slot?.Element(ns + "Grid.Clip")?.Element(ns + "RectangleGeometry")?.Attribute("Rect") == "0,0,78,36" &&
            (string?)reveal?.Attribute("Padding") == "4,0,4,0" &&
            (string?)reveal?.Element(ns + "Border.RenderTransform")?.Element(ns + "TranslateTransform")?.Attribute("X") ==
                "-" + (string?)slot?.Attribute("Width"),
            "the slot and clip include trailing room for the full-volume thumb ring without narrowing the slider or leaving it partly visible when closed");
        var time = Named("PlayerTime");
        StateTests.Verify(time.Parent == volumeGroup.Parent && (string?)time.Attribute("Grid.Column") == "2" &&
            (string?)time.Attribute("IsHitTestVisible") == "False" &&
            (string?)time.Element(ns + "TextBlock.RenderTransform")?.Element(ns + "TranslateTransform")?.Attribute("X") ==
                "-" + (string?)slot?.Attribute("Width"),
            "the timing text starts directly after the speaker without becoming part of the volume hover target");
        StateTests.Verify(code.Contains("slide.Children.Add(CreateMotion(transform));") &&
            code.Contains("slide.Children.Add(CreateMotion(timeTransform));") &&
            code.Contains("transform.X = timeTransform.X = target;"),
            "the timing text follows the slider on the same animation and also follows immediate resets");
        StateTests.Verify(code.Contains("volumeGroup.PointerEntered +=") && code.Contains("volumeGroup.PointerExited +=") &&
            code.Contains("volumeGroup.GotFocus +=") && code.Contains("volumeGroup.LostFocus +=") &&
            code.Contains("bool show = volumeHovered || volumePointer is not null || volumeOpenedByTouch ||") &&
            code.Contains("mute.FocusState == FocusState.Keyboard || volume.FocusState == FocusState.Keyboard") &&
            code.Contains("SetVolumeReveal(show);") &&
            code.Contains("volumeGroup.AddHandler(UIElement.PointerCaptureLostEvent") &&
            overlayUpdate.Contains("ResetVolumeVisibility();") &&
            !code.Contains("C<Slider>(\"PlayerVolume\").Visibility = ToVisibility(args.NewSize.Width"),
            "volume follows hover and keyboard focus, stays open during a drag, and is not forced open by resizing");
        StateTests.Verify(code.Contains("To = target") && code.Contains("TranslateTransform.X") &&
            code.Contains("if (!ReferenceEquals(volumeSlide, slide)) return;") && code.Contains("volume.IsTabStop = show;") &&
            code.Contains("ResetVolumeVisibility(immediately: false);") && code.Contains(".AnimationsEnabled"),
            "the slider slides both ways without moving its slot, ignores retired animation callbacks, and respects animation settings");
        StateTests.Verify(Regex.IsMatch(code, @"volumeOpenedByTouch = true;\s*volumePointer = args\.Pointer\.PointerId;\s*lastPlayerActivity = Environment\.TickCount64;") &&
            Regex.IsMatch(code, @"if \(released\) lastPlayerActivity = Environment\.TickCount64;") &&
            code.Contains("released && VisualTreeHelper.FindElementsInHostCoordinates(") &&
            code.Contains("args.GetCurrentPoint(null).Position, volumeGroup, includeAllElements: false") &&
            code.Contains("element == mute || element == slot"),
            "touch or pen gets a fresh idle interval and drag completion restores hover only after release over the visible control");
        StateTests.Verify(Regex.IsMatch(code, @"void PopulateQualityFlyout\(MenuFlyout flyout, NativePlaybackSession active\)\s*\{\s*AddQuality\(null\);\s*foreach \(var height in active\.Catalog\.Qualities\.Select\(q => q\.Height\)\.Distinct\(\)\.OrderDescending\(\)\) AddQuality\(height\);") &&
            code.Contains("IsChecked = playback.QualityHeight == height") && code.Contains("IsChecked = Math.Abs(currentRate - rate) < 0.01") &&
            captionCode.Contains("IsChecked = track is null") && captionCode.Contains("Visibility = ToVisibility(captionTimeline is not null)"),
            "the direct flyouts check only current options from playback and show the CC indicator only for a loaded track");
        var hitArea = xml.Descendants().SingleOrDefault(e => (string?)e.Attribute(x + "Name") == "PlayerSeekHitArea");
        var slider = Named("PlayerSeek");
        var thumb = Named("PlayerChapterThumb");
        var transportResources = transport.Element(ns + "StackPanel.Resources")?.Element(ns + "ResourceDictionary");
        var transportThemes = transportResources?.Element(ns + "ResourceDictionary.ThemeDictionaries");
        XElement? Template(string key) => transportResources?.Elements(ns + "ControlTemplate")
            .SingleOrDefault(e => (string?)e.Attribute(x + "Key") == key);
        var volumeTemplate = Template("PlayerVolumeTemplate");
        var volumeThumb = volumeTemplate?.Descendants(ns + "Thumb").SingleOrDefault(e => (string?)e.Attribute(x + "Name") == "HorizontalThumb");
        var thumbTemplate = Template("PlayerSliderThumbTemplate");
        StateTests.Verify((string?)volume.Attribute("Template") == "{StaticResource PlayerVolumeTemplate}" &&
            thumb.Name.LocalName == "Thumb" && (string?)thumb.Attribute("Template") == "{StaticResource PlayerSliderThumbTemplate}" &&
            (string?)volumeThumb?.Attribute("Template") == (string?)thumb.Attribute("Template") &&
            thumbTemplate is not null && !thumbTemplate.Descendants(ns + "VisualState").Any(),
            "both slider thumbs use one static visual template instead of the volume thumb scaling independently on hover or press");
        var thumbLayers = thumbTemplate!.Descendants(ns + "Ellipse").ToArray();
        StateTests.Verify(volumeTemplate!.Descendants(ns + "VisualState").Any(e =>
            (string?)e.Attribute(x + "Name") == "FocusEngagedHorizontal" &&
            e.Descendants(ns + "Setter").Any(s => (string?)s.Attribute("Target") == "FocusBorder.(Control.IsTemplateFocusTarget)" && (string?)s.Attribute("Value") == "False") &&
            e.Descendants(ns + "Setter").Any(s => (string?)s.Attribute("Target") == "HorizontalThumb.(Control.IsTemplateFocusTarget)" && (string?)s.Attribute("Value") == "True")),
            "gamepad engagement moves the native focus visual from the track to the volume thumb");
        string? BrushColor(string theme, string key) => (string?)transportThemes?.Elements(ns + "ResourceDictionary")
            .SingleOrDefault(d => (string?)d.Attribute(x + "Key") == theme)?.Elements(ns + "SolidColorBrush")
            .SingleOrDefault(b => (string?)b.Attribute(x + "Key") == key)?.Attribute("Color");
        StateTests.Verify(thumbLayers.Length == 2 &&
            (string?)thumbLayers[0].Attribute("Fill") == "{ThemeResource SliderOuterThumbBackground}" &&
            (string?)thumbLayers[0].Attribute("Stroke") == "{ThemeResource SliderThumbBorderBrush}" &&
            (string?)thumbLayers[1].Attribute("Fill") == "{ThemeResource SliderThumbBackground}" &&
            (string?)thumbLayers[1].Attribute("Width") == "12" && (string?)thumbLayers[1].Attribute("Height") == "12" &&
            (string?)thumb.Attribute("Width") == "18" && (string?)thumb.Attribute("Height") == "18" &&
            (string?)thumb.Attribute("Canvas.Top") == "2" &&
            (string?)volumeThumb?.Attribute("Width") == "18" && (string?)volumeThumb?.Attribute("Height") == "18" &&
            (string?)thumbTemplate.Element(ns + "Grid")?.Attribute("Margin") == "-2" &&
            (string?)Named("PlayerChapterTrack").Attribute("Height") == "22" &&
            seekCode.Contains("Canvas.SetLeft(thumb, x - thumb.Width / 2);") &&
            BrushColor("Default", "SliderOuterThumbBackground") == "#465342" &&
            BrushColor("HighContrast", "SliderOuterThumbBackground") == "{ThemeResource SystemColorButtonFaceColor}",
            "seek uses the same dark-collar markers and system contrast fallback as the native volume slider");
        StateTests.Verify((string?)slider.Attribute("Foreground") == "{ThemeResource SliderTrackValueFill}" &&
            (string?)slider.Attribute("Background") == "{ThemeResource SliderTrackFill}" &&
            (string?)volume.Attribute("Foreground") == (string?)slider.Attribute("Foreground") &&
            (string?)volume.Attribute("Background") == (string?)slider.Attribute("Background") &&
            seekCode.Contains("nameof(slider.Foreground)") && seekCode.Contains("nameof(slider.Background)") &&
            seekCode.Contains("ChapterHeight = 4;") &&
            BrushColor("Default", "SliderThumbBackground") == "#c8df9f" &&
            BrushColor("Default", "SliderTrackValueFill") == "#c8df9f" &&
            BrushColor("HighContrast", "SliderTrackValueFill") == "{ThemeResource SystemColorHighlightColor}",
            "both tracks use the same Root Cellar fill, neutral remainder and thickness while preserving high contrast");
        StateTests.Verify(BrushColor("HighContrast", "SliderTrackFill") == "{ThemeResource SystemColorButtonTextColor}" &&
            volumeTemplate!.Descendants(ns + "Rectangle").Any(e => (string?)e.Attribute(x + "Name") == "HorizontalTrackRect" &&
                (string?)e.Attribute("Fill") == "{TemplateBinding Background}" && (string?)e.Attribute("Height") == "4") &&
            volumeTemplate.Descendants(ns + "Rectangle").Any(e => (string?)e.Attribute(x + "Name") == "HorizontalDecreaseRect" &&
                (string?)e.Attribute("Fill") == "{TemplateBinding Foreground}" && (string?)e.Attribute("Height") == "4"),
            "the native volume template retains both track parts, using the same four-DIP rails and enabled high-contrast palette as seek");
        StateTests.Verify(hitArea is not null && hitArea.Parent == slider.Parent && hitArea.ElementsBeforeSelf().Contains(slider) &&
            (string?)slider.Attribute("IsHitTestVisible") == "False", "pointer scrubs do not reach the native slider template before capture");
        StateTests.Verify(!names.ContainsKey("PlayerChapterMarks") && names.ContainsKey("PlayerChapterTrack") &&
            Named("PlayerChapterTrack").Parent == slider.Parent &&
            (string?)Named("PlayerChapterTrack").Attribute("IsHitTestVisible") == "False" &&
            (string?)Named("PlayerChapterTrack").Attribute("AutomationProperties.AccessibilityView") == "Raw" &&
            (string?)Named("PlayerChapterTrack").Attribute("Visibility") == "Collapsed" &&
            names.ContainsKey("PlayerSeekPreview") && Named("PlayerSeekPreview").Ancestors().Contains(overlay!) &&
            (string?)Named("PlayerSeekPreview").Attribute("IsHitTestVisible") == "False" &&
            (string?)Named("PlayerSeekPreview").Attribute("Visibility") == "Collapsed",
            "a segmented chapter track replaces tick marks without intercepting input or altering the hidden preview");
        StateTests.Verify(seekCode.Contains("ChapterTrackLayout.Create(seekChapters, slider.Maximum, width)") &&
            (string?)slider.Attribute("Opacity") == "0" && (string?)slider.Attribute("UseSystemFocusVisuals") == "False" &&
            !seekCode.Contains("slider.Opacity") &&
            Regex.IsMatch(code, @"seek\.ValueChanged \+= [^\r\n]*\s*\{\s*UpdateChapterProgress\(args\.NewValue\);\s*if \(updatingTransport"),
            "seek always uses the custom visuals while the native Slider still controls keyboard and automation input");
        StateTests.Verify(code.Contains("hitArea.PointerEntered +=") && code.Contains("hitArea.PointerExited +=") &&
            code.Contains("else PreviewSeekHover(args);") && code.Contains("SetSeekChapters(description, catalog.Duration);") &&
            code.Contains("SetSeekChapters(catalog?.Description, catalog?.Duration ?? TimeSpan.Zero);"),
            "hover previews without seeking, and both initial and deferred descriptions supply the active chapter list");
        StateTests.Verify(seekCode.Contains("ShowSeekPreview(seek.Maximum * fraction, fraction, mouseHover: true);") &&
            seekCode.Contains("UpdateChapterHover(chapter, seekPreviewMouseHover);") &&
            seekCode.Contains("chapterSegments.Count == 1 ? 0") &&
            seekCode.Contains("chapterSegments.Count > 1 ? VideoChapters.At(seekChapters, seekPreviewSeconds) : null;") &&
            seekCode.Contains("chapter is null ? timestamp :") &&
            Regex.IsMatch(seekCode, @"private void HideSeekPreview\(\)\s*\{\s*if \(closed\) return;\s*seekPreviewMouseHover = false;\s*UpdateChapterHover\(null\);"),
            "mouse hover enlarges the chapter or single continuous segment, without inventing chapter titles");
        StateTests.Verify(seekCode.Contains("double seconds = slider.Maximum * seekPreviewFraction;") &&
            seekCode.Contains("ShowSeekPreview(seconds, seekPreviewFraction, mouseHover: true);") &&
            seekCode.Contains("SetHeight(index, ChapterHeight * 1.2);") &&
            seekCode.Contains("remaining.Height = played.Height = height;"),
            "rebuilding at a new duration remaps stationary hover and both parts of that chapter grow by 20 percent");
        StateTests.Verify(Regex.IsMatch(seekCode, @"if \(layout\.Length == 0\)\s*\{[^}]*HideSeekPreview\(\);[^}]*return;"),
            "an unavailable seek track clears stale hover rather than exposing the native visuals");
        StateTests.Verify(Regex.IsMatch(seekCode, @"var layout = C<Grid>\(""PlayerSeekSurface""\)\.Visibility == Visibility\.Visible\s*\? ChapterTrackLayout\.Create") &&
            seekCode.Contains("if (!slider.IsEnabled) HideSeekPreview();") && seekCode.Contains("if (!seek.IsEnabled || width <= 0"),
            "visible transport keeps the custom track during quality changes, but disabled seeking cannot show a hover preview");
        StateTests.Verify(Regex.IsMatch(overlayUpdate,
            @"bool seekJustShown = ready && seekSurface\.Visibility != Visibility\.Visible;") &&
            Regex.IsMatch(overlayUpdate, @"seek\.Maximum = Math\.Max\(duration, 1\);\s*if \(seekJustShown \|\| seekabilityChanged \|\| durationChanged\) UpdateChapterTrack\(\);"),
            "reopening the same video redraws the cleared seek track even when duration, seekability and size are unchanged");
        StateTests.Verify(names.ContainsKey("PlayerSeekThumbnail") && Named("PlayerSeekThumbnail").Ancestors().Contains(Named("PlayerSeekPreview")) &&
            (string?)Named("PlayerSeekThumbnail").Attribute("Visibility") == "Collapsed" &&
            code.Contains("ResetSeekStoryboard(catalog);") && seekCode.Contains("UpdateSeekThumbnail();") &&
            seekCode.Contains("playbackResolver.GetStoryboardSheetAsync(") && seekCode.Contains("OwnsSeekStoryboard(state)") &&
            seekCode.Contains("state.Board?.FrameAt(seekPreviewSeconds)"),
            "only the current seek target gets a storyboard frame, in an optional image slot inside the text preview");
        StateTests.Verify(code.Contains("hitArea.CapturePointer(args.Pointer)") && code.Contains("hitArea.PointerMoved +=") &&
            code.Contains("hitArea.PointerReleased +=") && code.Contains("if (commit && active is not null"), "captured drag previews on the hit surface and commits only on release");
        foreach (var edge in new[] { "PointerCaptureLost", "PointerCanceled" })
            StateTests.Verify(code.Split('\n').Single(line => line.Contains($"hitArea.{edge} +=")).Contains("commit: false"), "interrupted scrub cancels: " + edge);
        var scrub = Regex.Match(code, @"private void PreviewScrub\([^\r\n]*\)[\s\S]*?\r?\n    \}").Value;
        var sizing = Regex.Match(code, @"stage\.SizeChanged \+= [\s\S]*?(?=C<Button>\(""PlayerPlay""\))").Value;
        StateTests.Verify(code.Contains("if (!canSeek) CancelScrub();") &&
            Regex.IsMatch(scrub, @"!seek\.IsEnabled[^\r\n]*ReferenceEquals\(seekOwner, InteractivePlayer\)[\s\S]*?CancelScrub\(\);[\s\S]*?return;[\s\S]*?seek\.Value ="),
            "losing seekability or playback ownership invalidates a captured drag before it can preview or commit");
        StateTests.Verify(sizing.Contains("HideSeekPreview();"), "height-only stage resize invalidates the old preview geometry");
        StateTests.Verify(Regex.IsMatch(code, @"active\.Prepare\(\);\s+ApplyPlayerAudio\(active\);\s+if \(playback\.HistoryResumePosition\(active\.Media\.Duration\) is \{ \} resumePosition\)\s+_ = StartPlaybackFromHistoryAsync\(active, resumePosition\);\s+else\s+\{\s+active\.Open\(\);") &&
            code.Contains("await active.StartFromPositionAsync(resumePosition, OwnsStartup)") &&
            code.Contains("playerAudio.ToggleMute()"),
            "new videos inherit window volume and mute before they can play");
        StateTests.Verify(code.Contains("active.Failed += () => _ = playback.FailInitialPlaybackAsync(active, active.StartingFromPosition, active.StartupRetryAllowed);") &&
            Regex.IsMatch(code, @"!await active\.StartFromPositionAsync\(resumePosition, OwnsStartup\) && OwnsStartup\(\)\)\s*await playback\.FailInitialPlaybackAsync\(active, historyResume: true, canRetry: active\.StartupRetryAllowed\);"),
            "either native failure callback order during startup preserves Retry from the beginning");
        StateTests.Verify(code.Contains("ChangeQualityAsync(active, height") && code.Contains("playbackResolver.ForQuality(active.Catalog, height)"), "native quality menu drives the validated manifest switch");
        StateTests.Verify(!names.ContainsKey("PlayerOverlayNext") && !names.ContainsKey("PlayerNextButton") &&
            !code.Contains("playback.NextAsync()"), "Theater has no dedicated Next button");
        foreach (var action in new[] { "PlayerRetryButton", "PlayerOpenYouTubeButton" })
            StateTests.Verify(code.Contains($"C<Button>(\"{action}\").Click +="), "native player action wired: " + action);
        StateTests.Verify(code.Contains("playback.Selected is not null || controller is not"), "hidden browse rows cannot activate over Theater");
        StateTests.Verify(code.Contains("await OpenVideoAsync(video)") && code.Contains("playback.SelectAsync(video)"), "feed activation uses the native membership boundary");
        StateTests.Verify(names.TryGetValue("ChannelsList", out var channelType) && channelType == "ListView", "native subscribed channel list exists alongside the video feed");
        foreach (var button in new[] { "HistoryButton", "SubscriptionsButton" })
            StateTests.Verify(code.Contains($"C<Button>(\"{button}\").Click +="), "native browse navigation wired: " + button);
        StateTests.Verify(code.Contains("controller.NavigateAsync(view)") && code.Contains("controller.Channels") && code.Contains("RenderChannelRow"), "subscriptions navigation and native channel rows use real controller state");
        var channelRow = code[code.IndexOf("private void RenderChannelRow", StringComparison.Ordinal)..code.IndexOf("private IReadOnlyList<HistoryVideo> PlaybackFeed", StringComparison.Ordinal)];
        StateTests.Verify(channelRow.Contains("Grid.SetColumn(label, 1)") && channelRow.Contains("channel?.AvatarUri") &&
            channelRow.Contains("libraryThumbnails.LoadAvatarAsync(uri, request.Token)"), "channel art precedes its label and uses the bounded public avatar loader");
        StateTests.Verify(channelRow.Contains("channel?.HasNewContent == true") && channelRow.Contains("Child = row") &&
            channelRow.Contains("Background = hasNewVideos ?") && !channelRow.Contains("Text = \"New content\"") &&
            channelRow.Contains("{name}, new videos"), "new videos highlight the whole channel row without a visible badge and remain announced");
        StateTests.Verify(channelRow.Contains("channelImages.Remove(container, out var previous)") &&
            channelRow.Split("!OwnsChannelImage(container, request)", StringSplitOptions.None).Length == 3 &&
            code.Split("CancelChannelImages();", StringSplitOptions.None).Length >= 3,
            "channel art is canceled on recycling, snapshot replacement and shutdown and checked before and after decode");
        var services = File.ReadAllText(Path.Combine(app, "WindowsServices.cs"));
        StateTests.Verify(services.Contains("=> client.GetSubscriptionsAsync(session, account, continuation, cancellationToken)"), "native subscription API forwards to the real core client");
        StateTests.Verify(code.Contains("controller.View == BrowseView.Subscriptions") && code.Contains("!settingsVisible") && code.Contains("controller.Videos.Any(v => ReferenceEquals(v, video))"), "explicit video activation is bound to the visible current feed");
        StateTests.Verify(code.Contains("new HttpClientHandler { AllowAutoRedirect = false, UseCookies = false }"), "OAuth transport refuses redirects and does not retain cookies");
        var historySwitch = Named("WatchHistorySync");
        var settingsHost = Named("SettingsHost");
        var updatesSection = settingsHost.Parent;
        var settingsSections = Named("SettingsPanel").Element(ns + "StackPanel");
        var settingsHeading = settingsSections?.Elements(ns + "TextBlock").Single(e => (string?)e.Attribute("Text") == "Settings");
        StateTests.Verify(updatesSection is not null && settingsHeading?.ElementsAfterSelf().FirstOrDefault() is { } appearanceSection &&
            Named("AppearanceTheme").Ancestors().Contains(appearanceSection) && appearanceSection.ElementsAfterSelf().FirstOrDefault() == updatesSection &&
            updatesSection.ElementsAfterSelf().Any(section => historySwitch.Ancestors().Contains(section)) &&
            code.Contains("C<ContentControl>(\"SettingsHost\").Content = updatesPanel.View;"),
            "the current version and updates panel remains below Appearance and above Playback");
        var ffmpeg = Named("FfmpegPanel");
        StateTests.Verify(updatesSection?.Name == ns + "Grid" && !settingsHost.HasElements &&
            !updatesSection.Descendants(ns + "Border").Any() && !updatesSection.Descendants(ns + "Button").Any() &&
            XNode.DeepEquals(updatesSection.Element(ns + "Grid.ColumnDefinitions"), ffmpeg.Parent?.Element(ns + "Grid.ColumnDefinitions")),
            "the shared updates card owns its chrome and actions; the shell only aligns it to the FFmpeg width cap");
        StateTests.Verify(ffmpeg.Parent == updatesSection?.ElementsAfterSelf().FirstOrDefault() &&
            ffmpeg.Parent!.ElementsAfterSelf().Any(section => historySwitch.Ancestors().Contains(section)) &&
            new[] { "FfmpegExecutable", "FfmpegVersion", "FfmpegStatus", "FfmpegCheck", "FfmpegDownload", "FfmpegProgress" }
                .All(name => Named(name).Ancestors().Contains(ffmpeg)) &&
            code.Contains("WireFfmpegSettings();") && code.Contains("_ = CheckFfmpegAsync(startup: true);") &&
            code.Contains("ffmpegLifetime.Cancel();") &&
            ffmpegCode.Contains(".Click += async (_, _) => await DownloadFfmpegAsync();") &&
            ffmpegCode.IndexOf("ffmpegBusy = true;", StringComparison.Ordinal) < ffmpegCode.IndexOf("portableFfmpeg.FindAsync", StringComparison.Ordinal),
            "native FFmpeg lives between app updates and Playback, reserves startup discovery, and downloads only on explicit activation");
        StateTests.Verify(historySwitch.Ancestors().Contains(Named("SettingsPanel")) &&
            (string?)historySwitch.Attribute("Header") == "Update YouTube History" && (string?)historySwitch.Attribute("IsOn") == "True",
            "Update YouTube History starts on in Playback settings");
        StateTests.Verify(code.Contains("!C<ToggleSwitch>(\"WatchHistorySync\").IsOn") && services.Contains("=> client.RecordWatchStartAsync("),
            "the switch still controls authenticated watch reporting");
        StateTests.Verify(code.Contains("watchProgress.Observe(") && code.Contains("TryRecordWatchProgressAsync(") &&
            code.Contains("playback.RememberPosition(active, position);") && code.Contains("collect: report") &&
            services.Contains("=> client.RecordWatchProgressAsync("),
            "advancing native clock reports watch progress through the authenticated account client");
        var userSeek = Regex.Match(code, @"private void SetUserPlaybackPosition\([^\r\n]*\)[\s\S]*?\r?\n    \}").Value;
        StateTests.Verify(code.Contains("SetUserPlaybackPosition(active, view, TimeSpan.Zero);") &&
            code.Contains("SetUserPlaybackPosition(active, view, TimeSpan.FromSeconds(") &&
            Regex.Matches(code, @"\bview\.Position\s*=(?!=)").Count == 1 &&
            Regex.IsMatch(userSeek, @"view\.SeekCompleted \+= SeekCompleted;[\s\S]*?watchProgress\.BeginSeek\(\);\s+view\.Position = target;") &&
            Regex.IsMatch(userSeek, @"if \(closed \|\| !ReferenceEquals\(playback\.Active, active\)\) return;\s*watchProgress\.CompleteSeek\(active\);") &&
            code.Contains("BindWatchSeekSource(source);") && code.Contains("BindWatchSeekSource(null);"),
            "scrub, keyboard seek and replay gate watch samples before setting Position and accept completion only from the current source");
        var closeDrain = Regex.Match(code, @"private async Task FinishWindowCloseAsync\([^\r\n]*\)[\s\S]*?\r?\n    \}").Value;
        var watchDrain = Regex.Match(code, @"private async Task FlushWatchProgressAsync\([^\r\n]*\)[\s\S]*?\r?\n    \}").Value;
        StateTests.Verify(code.Contains("new CancellationTokenSource(TimeSpan.FromMilliseconds(1500))") &&
            closeDrain.Contains("await FlushWatchProgressAsync(budget.Token);") &&
            Regex.IsMatch(watchDrain, @"start\.WaitAsync\(deadline\)[\s\S]*?pending\.WaitAsync\(deadline\)[\s\S]*?SendPendingWatchProgress\(final: true\)[\s\S]*?remaining\.WaitAsync\(deadline\)") &&
            code.Contains("watchProgress.DrainAsync(final,"),
            "close waits for an in-flight checkpoint and a final multi-range drain under the same 1.5 second budget");
        var closing = Regex.Match(code, @"private void OnWindowClosing\([^\r\n]*\)[\s\S]*?\r?\n    \}").Value;
        StateTests.Verify(Regex.IsMatch(closing, @"var transfer = downloadTransfer;\s+RetirePlaybackDownload\(closing: true\);[\s\S]*?FinishWindowCloseAsync\(budget, transfer\)") &&
            Regex.IsMatch(code, @"Closed \+= \(_, _\) =>\s*\{\s*closed = true;[\s\S]*?RetirePlaybackDownload\(closing: true\);[\s\S]*?playbackResolver.Dispose\(\);") &&
            Regex.IsMatch(closeDrain, @"var exportDrain = DrainClosingExportAsync\(transfer\);[\s\S]*?await exportDrain;[\s\S]*?if \(!closed\)\s*\{\s*ClearTaskbarRelaunch\(\);\s*Close\(\);") &&
            Regex.IsMatch(code, @"private static async Task DrainClosingExportAsync\(Task\? transfer\)[\s\S]*?transfer.WaitAsync\(TimeSpan.FromSeconds\(5\)\)[\s\S]*?catch \(TimeoutException\)"),
            "close cancels the captured export immediately and gives it an independent, bounded cleanup wait");
        StateTests.Verify(Regex.IsMatch(code, @"if \(compareWatchLookups\)\s*\{[^}]*\.IsOn = false;[^}]*Compare YouTube History lookups \(diagnostic\)"),
            "the diagnostic replacement still starts off");
        StateTests.Verify(code.Contains("root.KeyboardAcceleratorPlacementMode = KeyboardAcceleratorPlacementMode.Hidden;") &&
            code.Contains("AddFullscreenKey(Windows.System.VirtualKey.F11, toggle: true);") &&
            code.Contains("AddFullscreenKey(Windows.System.VirtualKey.Escape, toggle: false);"),
            "the window hides automatic shortcut popups without losing fullscreen keys");
        StateTests.Verify(code.Contains("var watchIdentity = controller is { Phase: SessionPhase.SignedIn } ? controller.SelectedAccount : null;") &&
            code.Contains("if (!ReferenceEquals(watchStatusIdentity, watchIdentity))") &&
            code.ReplaceLineEndings("\n").Contains("watchStatusIdentity = watchIdentity;\n            ResetWatchStatus();"),
            "watch status resets on account changes or sign-out, not when the same account opens Settings");
        var savedListsCode = File.ReadAllText(Path.Combine(app, "SavedListsView.cs"));
        var appearanceCode = File.ReadAllText(Path.Combine(app, "MainWindow.Appearance.cs"));
        foreach (Match lookup in Regex.Matches(code + libraryCode + homeCode + searchCode + seekCode + downloadCode + downloadsCode + ffmpegCode + captionCode + accountSwitcher + shareCode + accountActionCode + savedListsCode + appearanceCode, "C<(?<type>\\w+)>\\(\"(?<name>[^\"]+)\"\\)"))
            StateTests.Verify(names.TryGetValue(lookup.Groups["name"].Value, out var type) && type == lookup.Groups["type"].Value, "typed native control lookup matches XML: " + lookup.Groups["name"].Value);
        var library = Named("HistoryList");
        StateTests.Verify(Regex.IsMatch(libraryCode, @"var progress = .*BrowseView\.Subscriptions.*video\.PercentWatched") &&
            libraryCode.Contains("if (progress is > 0)") && libraryCode.Contains("% watched"),
            "subscription cards show known positive progress and include the percentage in their accessible name");
        var homeButton = xml.Descendants().SingleOrDefault(e => (string?)e.Attribute(x + "Name") == "HomeButton");
        StateTests.Verify(homeButton?.Name.LocalName == "Button" && homeButton.Parent == Named("LibraryNavigation") &&
            code.Contains("C<Button>(\"HomeButton\").Click += async (_, _) => await NavigateAsync(BrowseView.Home)"),
            "native Home is reachable through the shared browse navigation");
        StateTests.Verify(Named("LibraryNavigation").Parent is { } railScroll && railScroll.Name.LocalName == "ScrollViewer" &&
            libraryCode.Contains("railScroll.HorizontalScrollMode = compact ? ScrollMode.Enabled : ScrollMode.Disabled") &&
            libraryCode.Contains("railScroll.HorizontalScrollBarVisibility = compact ? ScrollBarVisibility.Auto : ScrollBarVisibility.Disabled") &&
            libraryCode.Contains("railScroll.VerticalScrollMode = compact ? ScrollMode.Disabled : ScrollMode.Enabled"),
            "narrow and short windows keep all destinations reachable instead of clipping trailing buttons");
        var home = Named("HomeShelvesList");
        var homeRows = home.Descendants().SingleOrDefault(e => e.Name.LocalName == "ItemsRepeater");
        StateTests.Verify(home.Name.LocalName == "ScrollView" &&
            (string?)home.Attribute("ContentOrientation") == "Vertical" && homeRows?.Descendants().Any(e =>
                e.Name.LocalName == "StackLayout" && (string?)e.Attribute("Orientation") == "Vertical") == true,
            "Home uses a bounded vertical ScrollView with virtualized rows");
        var homeRowTemplate = xml.Descendants().SingleOrDefault(e => (string?)e.Attribute(x + "Key") == "HomeShelfTemplate");
        var homeRowView = homeRowTemplate?.Descendants().SingleOrDefault(e => e.Name.LocalName == "ScrollView");
        StateTests.Verify((string?)homeRowView?.Attribute("ContentOrientation") == "Horizontal" &&
            (string?)homeRowView.Attribute("HorizontalScrollBarVisibility") == "Hidden" &&
            homeRowView.Elements().SingleOrDefault()?.Name.LocalName == "ItemsRepeater" && homeRowView.Descendants().Any(e =>
                e.Name.LocalName == "StackLayout" && (string?)e.Attribute("Orientation") == "Horizontal"),
            "each Home shelf virtualizes cards inside its own horizontal ScrollView");
        StateTests.Verify(home.Parent == library.Parent &&
            (string?)home.Attribute("Grid.Row") == (string?)library.Attribute("Grid.Row") &&
            (string?)home.Attribute("Visibility") == "Collapsed" &&
            code.Contains("C<ScrollView>(\"HomeShelvesList\").Visibility = ToVisibility(home && !search.Active)") &&
            code.Contains("C<GridView>(\"HistoryList\").Visibility = ToVisibility(videoGrid && !search.Active)"),
            "Home and the flat feed are mutually exclusive in the same finite viewport below shared feed status");
        StateTests.Verify(Named("BrowseSearch").Parent == Named("BrowseHeader") &&
            Named("ViewHeading").Ancestors().Contains(Named("BrowseHeader")) &&
            Named("RefreshButton").Parent == Named("BrowseHeader") &&
            (string?)Named("BrowseSearch").Attribute("Grid.Column") == "1" &&
            (string?)Named("RefreshButton").Attribute("Grid.Column") == "2" &&
            Named("SearchResultsPanel").Parent == library.Parent &&
            (string?)Named("SearchResultsList").Attribute("ItemTemplate") == (string?)library.Attribute("ItemTemplate"),
            "search is beside the browse title and reuses native cards in the finite feed viewport");
        StateTests.Verify(names.ContainsKey("HistorySearchRetryButton") &&
            Named("HistorySearchRetryButton").Parent?.Name.LocalName == "GridView.Footer" &&
            searchCode.Contains("ObservePagingInput(feed, QueueHistorySearchPage)") &&
            searchCode.Contains("current.LoadHistoryAsync(append: true, historySearch:") &&
            searchCode.Contains("feed.ItemsSource = searchResults"),
            "History search pages from its own viewport, keeps its live collection and exposes a native retry footer");
        StateTests.Verify(searchCode.Contains("search.GetHistoryStatus(") &&
            Regex.IsMatch(searchCode, @"if \(!needed\)\s*\{\s*RenderHistorySearchStatus\(current\);"),
            "History status spans page handoffs and settles when the viewport fills without another request");
        StateTests.Verify(!names.ContainsKey("HomeLoadMoreButton") &&
            Named("HomeRetryButton").Parent == homeRows?.Parent && Named("HomeRetryButton").ElementsBeforeSelf().Contains(homeRows) &&
            code.Contains("ToVisibility(home && controller.AppendFailed)"),
            "Home pagination needs no button unless the next-page request failed");
        StateTests.Verify(homeCode.Contains("page.ViewChanged +=") &&
            libraryCode.Contains("scrollable - offset <= viewport / 2") &&
            libraryCode.Contains("AppendFailed: false") && libraryCode.Contains("await current.LoadHistoryAsync(append: true)"),
            "scrolling near the end of Home requests its continuation but does not automatically retry failures");
        StateTests.Verify(homeCode.Contains("page.LayoutUpdated += (_, _) => queuePage(true)") && libraryCode.Contains("scrollable == 0"), "a laid-out Home feed too short to scroll continues even without mouse or keyboard input");
        StateTests.Verify(code.Contains("ToVisibility(browsing && busy && !current.Appending)") &&
            Regex.Matches(code, @"controller is (?:not )?\{ CanPlayFeed: true \}").Count >= 2 &&
            homeCode.Contains("CanPlayFeed: true, View: BrowseView.Home"),
            "a pending automatic Home request cannot expose a sign-out Cancel button or block playback of existing cards");
        var homeLayoutCode = File.ReadAllText(Path.Combine(app, "HomeShelfLayout.cs"));
        StateTests.Verify(homeRowView?.Descendants().Any(e => e.Name.LocalName == "Button") == true &&
            homeRowCode.IndexOf("ApplyTextScale(textScale);", StringComparison.Ordinal) <
                homeRowCode.IndexOf("cards.ItemsSource = shelf.Videos", StringComparison.Ordinal) &&
            homeRowCode.Contains("view.Height = HomeShelfLayout.ViewportHeight(captionHeight)") &&
            homeRowCode.Contains("card.Height = HomeShelfLayout.ItemHeight(captionHeight)") &&
            libraryCode.Contains("new GridLength(shelfCaptionHeight ?? HomeShelfLayout.FullCaptionHeight)"),
            "Home measures the entire shelf before binding cards and shortens the viewport, item slots and captions together without changing other feeds");
        StateTests.Verify(homeCode.Contains("libraryTextSettings.TextScaleFactorChanged += OnLibraryTextScaleChanged") &&
            homeCode.Contains("libraryTextSettings.TextScaleFactorChanged -= OnLibraryTextScaleChanged") &&
            homeRowCode.Contains("foreach (var card in realized.Keys) ResizeCard(card)") && homeRowCode.Contains(".RowDefinitions[1].Height") &&
            homeLayoutCode.Contains("probe.DesiredSize.Width > TitleWidth") && !homeLayoutCode.Contains("probe.IsTextTrimmed") &&
            !homeLayoutCode.Contains("ItemsSource"),
            "Windows text size changes resize realized Home captions without rebinding, and title fit uses native measured width before arrangement");
        StateTests.Verify(homeCode.Contains("new ShelfScrollHost(page)") && homeCode.Contains("homeScrollHost?.Dispose()") &&
            homeRowCode.Contains("arrows.Bind(view, host)") && homeRowCode.Contains("arrows.SetTitle(null)"),
            "Home uses the shared ScrollView host and relabels recycled arrows");
        StateTests.Verify(homeCode.Contains("rows.ElementClearing +=") && homeCode.Contains("binding.Clear()") &&
            homeRowCode.Contains("cards.ElementClearing +=") && homeRowCode.Contains("clearCard(button)") && homeCode.Contains("CancelLibraryImage, OpenHomeVideoAsync"),
            "recycling either level retires Home card image work");
        var description = Named("PlayerDescription");
        StateTests.Verify(!names.Keys.Any(name => name.StartsWith("PlayerQueue", StringComparison.Ordinal)) &&
            !code.Contains("playerQueue", StringComparison.OrdinalIgnoreCase), "Theater has no Up next shelf or wiring");
        StateTests.Verify(Named("TheaterDetails").Elements().Last() == description &&
            description.Ancestors().Contains(Named("TheaterPanel")) &&
            (string?)Named("TheaterPanel").Attribute("VerticalScrollBarVisibility") == "Auto" &&
            (string?)description.Attribute("TextWrapping") == "Wrap" && description.Attribute("MaxHeight") is null &&
            description.Attribute("MaxLines") is null && (string?)description.Attribute("IsTextSelectionEnabled") == "True",
            "the full selectable description wraps and scrolls with Theater details");
        StateTests.Verify(code.Contains("RenderHomeShelves(signedIn && home ? controller.HomeShelves : [])") &&
            homeRowCode.Contains("heading.Text = shelf.Title") && homeRowCode.Contains("cards.ItemsSource = shelf.Videos") &&
            homeCode.Contains("homeShelves.Add(shelves[i])") && Regex.IsMatch(homeCode, @"if \(!keepsPrefix\)\s*\{[^}]*homeShelves\.Clear\(\)"),
            "Home displays the ordered controller shelves and preserves existing rows on append");
        StateTests.Verify(homeCode.Contains("current.HomeShelves.Any(candidate => ReferenceEquals(candidate, shelf))") &&
            homeCode.Contains("shelf.Videos.Any(candidate => ReferenceEquals(candidate, video))") &&
            homeCode.Contains("await OpenVideoAsync(video)") && libraryCode.Contains("RestoreHomeFocus(origin)") &&
            homeCode.Contains("rows.GetOrCreateElement(index)") && homeRowCode.Contains("cards.GetOrCreateElement(index)") &&
            homeRowCode.Contains("button.Click += handler") && homeRowCode.Contains("button.Click -= handler"),
            "only current shelf cards open the native player, and Back targets the originating shelf");
        StateTests.Verify(Named("SettingsButton").Ancestors().Contains(Named("LibraryNavigation")), "Settings belongs to the same rail as the browse feeds");
        StateTests.Verify(libraryCode.Contains("else button.ClearValue(Control.ForegroundProperty);") && !libraryCode.Contains("button.Foreground = active ?"),
            "inactive navigation destinations restore the theme foreground instead of overriding it with a null brush");
        var titleBar = Named("TitleBar");
        var brand = Named("AppBrand");
        StateTests.Verify(!names.ContainsKey("ShellHeader") && brand.Parent == titleBar &&
            (string?)brand.Attribute("HorizontalAlignment") == "Left" &&
            Named("BrandIcon").Parent == brand && names["BrandIcon"] == "Image" &&
            brand.Elements().Any(e => (string?)e.Attribute("Text") == "Tuber"),
            "the app has no separate top bar; its brand is left aligned in the native title bar");
        var accountButton = Named("AccountButton");
        StateTests.Verify(!names.ContainsKey("ShellFooter") &&
            xml.Root!.Elements().Single(e => e.Name.LocalName == "Grid.RowDefinitions").Elements()
                .Select(e => (string?)e.Attribute("Height")).SequenceEqual(new[] { "Auto", "*" }),
            "the native shell has only a title bar and a full-height workspace, with no bottom row");
        StateTests.Verify(accountButton.Parent is { } railLayout && railLayout.Parent == Named("NavigationRail") &&
            Named("NavigationRailScroll").Parent == railLayout &&
            (string?)accountButton.Attribute("Grid.Row") == "1" &&
            (string?)accountButton.Attribute("HorizontalAlignment") == "Left" &&
            libraryCode.Contains("Grid.SetRow(account, compact ? 0 : 1);") &&
            libraryCode.Contains("Grid.SetColumn(account, compact ? 1 : 0);") &&
            (string?)accountButton.Descendants().SingleOrDefault(e => e.Name.LocalName == "Flyout")?.Attribute("Placement") == "TopEdgeAlignedLeft" &&
            code.Contains("C<Grid>(\"BrowseAndSettings\").Visibility = ToVisibility(!fullscreen && !showTheater);") &&
            fullscreenChange.Contains("Grid.SetRow(theater, enabled ? 0 : 1);") &&
            (string?)theater.Attribute("Grid.Row") == "1" && !names.ContainsKey("AccountChooser"),
            "the account menu is pinned outside the navigation scroller, moves beside compact navigation and stays out of Theater");
        StateTests.Verify(names.TryGetValue("AccountAvatar", out var avatarType) && avatarType == "Ellipse" &&
            Named("AccountAvatar").Ancestors().Contains(accountButton) &&
            (string?)Named("AccountAvatar").Attribute("Visibility") == "Collapsed" &&
            code.Contains("RenderAccountAvatar(signedIn ? controller.SelectedAccount : null)") &&
            code.Contains("ReferenceEquals(account, avatarAccount)") &&
            code.Contains("avatarRequest?.Cancel()"), "the account picture starts hidden and follows the selected identity without stale completions");
        StateTests.Verify(!names.ContainsKey("LoadMoreButton") && libraryCode.Contains("WireFeedPaging(feed)") &&
            Named("FeedRetryButton").Ancestors().Any(e => e.Parent == library && e.Name.LocalName == "GridView.Footer") &&
            code.Contains("ToVisibility(videoGrid && controller.AppendFailed)"),
            "Subscriptions and History page automatically through their grid and show a footer action only when paging is paused");
        StateTests.Verify(Named("FeedStatus").Ancestors().Contains(Named("LibraryContent")) &&
            Named("ShellStatus").Parent == Named("WorkspaceContent") &&
            (string?)Named("ShellStatus").Attribute("Visibility") == "Collapsed" &&
            Named("CancelButton").Ancestors().Contains(Named("ShellStatus")) &&
            (string?)Named("SettingsPanel").Attribute("Grid.Row") == "1",
            "feed feedback stays inline and session status and cancellation are above the workspace pages only when needed");
        StateTests.Verify(library.Name.LocalName == "GridView" && library.Descendants().Any(e =>
            e.Name.LocalName == "ItemsWrapGrid" && (string?)e.Attribute("Orientation") == "Horizontal") &&
            (string?)library.Attribute("IsItemClickEnabled") == "True" && names["SettingsHost"] == "ContentControl",
            "Library uses a native virtualized wrapping grid with item activation and retains Settings");
        StateTests.Verify(Named("ChannelsList").Ancestors().Contains(Named("SubscriptionRail")) &&
            Named("SubscriptionRail").Parent == library.Parent &&
            (string?)library.Attribute("Grid.Column") == "1" &&
            (string?)Named("ChannelsList").Attribute("SelectionMode") == "Single" &&
            !code.Contains("Latest videos from your channels") &&
            Named("SubscriptionsButton").Ancestors().Contains(Named("LibraryNavigation")) &&
            Named("HistoryButton").Ancestors().Contains(Named("LibraryNavigation")),
            "Subscriptions uses a selectable inline rail left of the existing video grid without the old subtitle");
        StateTests.Verify(code.Contains("libraryOrigin = video;") && code.Contains("RestoreLibraryFocus(origin)") &&
            libraryCode.Contains("ReferenceEquals(video, origin)") && libraryCode.Contains("feed.ScrollIntoView(target)") &&
            libraryCode.Contains("BrowserPolicy.VideoUri(origin.VideoId) is not null") &&
            libraryCode.Contains("ReferenceEquals(owner.SelectedSubscriptionChannel, route)") && libraryCode.Contains("search.Query != query"),
            "Back restores the original card from the current scope, including a validated video ID after a subscription refresh");
        StateTests.Verify(xml.Descendants().All(e => e.Attribute(x + "Class") is null && !e.Attributes().Any(a => a.Value.Contains("{x:Bind"))), "runtime XAML needs no generated code");
        StateTests.Verify(!xml.ToString().Contains("WebView"), "no embedded login browser");
        foreach (var button in new[] { "SignInButton", "OpenActivationButton", "CancelButton", "RefreshButton", "FeedRetryButton", "SettingsButton" })
            StateTests.Verify(code.Contains($"C<Button>(\"{button}\").Click +="), "native action wired: " + button);
        StateTests.Verify(Regex.IsMatch(code, @"var vault = new VaultTokenStore\(\);\s*controller = new SessionController\([^;]*, vault, DeviceIdentity\.LoadOrCreate\(\), vault\);"),
            "Windows configures the real session controller with both the legacy vault and the saved-login directory");
        var entryPoint = File.ReadAllText(Path.Combine(app, "Program.cs"));
        var vaultCode = File.ReadAllText(Path.Combine(app, "WindowsServices.cs"));
        StateTests.Verify(Regex.IsMatch(entryPoint, @"VelopackApp\.Build\(\)\.SetAutoApplyOnStartup\(false\)\.Run\(\);[\s\S]*?using var profileAccess = LoginDiskGuards\.TryAcquire\(DeviceIdentity\.ProfileDirectory\);\s*if \(profileAccess is null\) return;[\s\S]*?Application\.Start\(") &&
            vaultCode.Contains("public string? Load() => guards.IsRemovalPending(userName) ? null : LoadCredential(Resource)") &&
            vaultCode.Contains("ForLogin(id).ReadLoginInfo()") && vaultCode.Contains("value[(separator + 1)..], guards.IsRemovalPending(userName)"),
            "the Windows entry point holds the profile lock across WinUI startup, and the real vault lists pending accounts without restoring them");
        StateTests.Verify(code.Contains("WireAccountSwitcher();") && accountSwitcher.Contains("flyout.Opening +=") &&
            accountSwitcher.Contains("current.SavedLogins") && accountSwitcher.Contains("current.ActiveLoginId") &&
            accountSwitcher.Contains("await current.SwitchLoginAsync(login.Id)") && accountSwitcher.Contains("await current.AddLoginAsync()") &&
            accountSwitcher.Contains("await current.SelectAccountAsync(account)") && !accountSwitcher.Contains("current.Busy"),
            "the switcher opens from live saved login and YouTube identity state, without blocking on feed requests");
        StateTests.Verify(accountSwitcher.Contains("if (showIdentities) rows.Children.Add(BuildIdentityGroup(current, login.Id, identities, selected, canChange, avatarToken))") &&
            accountSwitcher.Contains("bool showIdentities = active && identities.Shown.Count > 1") &&
            accountSwitcher.Contains("Text = \"Manage identities\"") && accountSwitcher.Contains("options.Items.Add(manage)") &&
            accountSwitcher.Contains("await ShowIdentityManagerAsync(current, login)") &&
            Regex.IsMatch(accountSwitcher, @"current\.ActiveLoginId != loginId[^;]*return;\s*AccountSwitcherFlyout\.Hide\(\);\s*if \(!ReferenceEquals\(current\.SelectedAccount, account\)\) await current\.SelectAccountAsync\(account\)"),
            "YouTube identities are grouped only under their active Google login, and stale identity clicks cannot select an identity from another login");
        var identityManager = File.ReadAllText(Path.Combine(app, "IdentityManager.cs"));
        StateTests.Verify(accountSwitcher.Contains("login.AvatarUri") && accountSwitcher.Contains("account.AvatarUri") &&
            identityManager.Contains("BuildPickerAvatar(account.Name, account.AvatarUri,") &&
            accountSwitcher.Contains("libraryThumbnails.LoadAvatarAsync(uri, token)"),
            "saved logins and every identity row use their own photos through the bounded avatar loader");
        StateTests.Verify(identityManager.Contains("new ContentDialog") && identityManager.Contains("await dialog.ShowAsync();") &&
            identityManager.Contains("CloseButtonText = \"Done\"") && identityManager.Contains("Shown in account picker") &&
            identityManager.Contains("Hidden from account picker") && identityManager.Contains("Only visible identity") &&
            identityManager.Contains("current.EditIdentityAsync(login.Id, snapshot, account, edit)") &&
            identityManager.Contains("AccountSwitcherFlyout.ShowAt(AccountLauncher)") && code.Contains("identityManagerDialog?.Hide();"),
            "a separate owner-scoped native dialog edits shown and hidden identities and returns to the picker");
        StateTests.Verify(Regex.IsMatch(accountSwitcher, @"(?s)Children\.Add\(row\).*?Grid\.SetColumn\(more, 1\).*?Children\.Add\(more\)") &&
            accountSwitcher.Contains("More options for {label}") && accountSwitcher.Contains("Active") &&
            accountSwitcher.Contains("await ConfirmSignOutLoginAsync(current, login, label)"),
            "saved login rows separate primary activation from named, target-specific sign-out options");
        var confirmLogin = Regex.Match(accountSwitcher, @"private async Task ConfirmSignOutLoginAsync\([\s\S]*?\r?\n    \}").Value;
        StateTests.Verify(confirmLogin.Contains("Title = $\"Sign out of {label}?\"") && confirmLogin.Contains("CloseButtonText = \"Cancel\"") &&
            confirmLogin.Contains("DefaultButton = ContentDialogButton.Close") && confirmLogin.Contains("linked YouTube identities") &&
            Regex.IsMatch(confirmLogin, @"await dialog\.ShowAsync\(\) == ContentDialogResult\.Primary\s*&&[^;]*await current\.SignOutLoginAsync\(login\.Id\)"),
            "the target login and its linked identities are signed out only after explicit confirmation and revalidation");
        StateTests.Verify(confirmLogin.Contains("var failure = await current.SignOutLoginAsync(login.Id);") &&
            confirmLogin.Contains("Text = failure") && confirmLogin.Contains("await notice.ShowAsync();"),
            "sign-out failures use a route-independent dialog, including in Settings and Downloads");
        StateTests.Verify(code.Contains("CanChangeRoute => controller?.Phase != SessionPhase.Restoring") &&
            Regex.IsMatch(code, @"private async Task NavigateAsync\(BrowseView view\)\s*\{\s*if \(closed \|\| !CanChangeRoute\) return;") &&
            Regex.IsMatch(downloadsCode, @"private void ShowDownloads\(\)\s*\{\s*if \([^\n]*!CanChangeRoute[^\n]*\) return;") &&
            code.Contains("settings.IsEnabled = CanChangeRoute") && downloadsCode.Contains("enabled: CanChangeRoute, active: downloadsVisible") &&
            code.Contains("(!downloadsVisible || current.Phase == SessionPhase.Restoring)"),
            "Settings, Back and Downloads cannot change routes during restore, and the shared status remains visible on Downloads");
        StateTests.Verify(!accountSwitcher.Contains("Clear saved login") && accountSwitcher.Contains("Sign-out pending") &&
            accountSwitcher.Contains("row.IsEnabled = canChange && !login.RemovalPending") &&
            confirmLogin.Contains("most recently used remaining login") && confirmLogin.Contains("Retry sign-out"),
            "pending sign-out is retryable on its own row, cannot switch, and active sign-out explains MRU fallback");
        StateTests.Verify(code.Contains("Cancel restoring saved login") && !code.Contains("Cancel and clear session") &&
            (string?)Named("RestoreButton").Attribute("Content") == "Retry saved login" && code.Contains("await controller.InitializeAsync()"),
            "Cancel stops restoration without implying removal, and the sign-in screen offers explicit saved-login retry");
        StateTests.Verify(Regex.IsMatch(code, @"Content = root;\s*titleBar = new NativeTitleBar\(this, C<Border>\(""TitleBar""\),") &&
            fullscreenChange.Contains("if (!enabled) titleBar.RefreshInsets();") && code.Contains("titleBar.Dispose();") &&
            !code.Contains("AppWindow.TitleBar.") && !code.Contains("ExtendsContentIntoTitleBar"),
            "the shared native title bar owns caption styling and insets; fullscreen exit and close keep their lifecycle wiring");
        StateTests.Verify(code.Contains("SettingsHost\").Content = updatesPanel.View") && code.Contains("updatesPanel.Dispose()"), "Settings updater integration and disposal");
        StateTests.Verify(Regex.IsMatch(code, @"root\.Loaded\s*\+=\s*async[^;]*if \(initialized \|\| closed\) return;\s*initialized\s*=\s*true;\s*_\s*=\s*updatesPanel\.CheckOnStartupAsync\(\);\s*_\s*=\s*CheckFfmpegAsync\(startup: true\);[^;]*;\s*await InitializeServicesAsync\(\);"),
            "startup discovery is scheduled once without awaiting it or depending on account restoration");
        var dot = xml.Descendants().SingleOrDefault(e => (string?)e.Attribute(x + "Name") == "SettingsUpdateDot");
        StateTests.Verify(dot is not null && dot.Ancestors().Contains(Named("SettingsButton")) &&
            (string?)dot.Attribute("Visibility") == "Collapsed" && (string?)dot.Attribute("IsHitTestVisible") == "False" &&
            (string?)dot.Attribute("AutomationProperties.AccessibilityView") == "Raw", "Settings has a hidden, decorative update dot");
        StateTests.Verify(code.Contains("updatesPanel.UpdateAvailabilityChanged += RenderSettingsButton;") &&
            code.Contains("!settingsVisible && updatesPanel.HasUpdate") && code.Contains("Settings, update available"),
            "Settings badge follows updater state and announces the update through the existing button");

        var program = File.ReadAllText(Path.Combine(app, "Program.cs"));
        StateTests.Verify(program.IndexOf("SetAutoApplyOnStartup(false)", StringComparison.Ordinal) < program.IndexOf("InitializeComWrappers", StringComparison.Ordinal), "explicit Velopack lifecycle runs before WinUI");
        var project = XDocument.Load(Path.Combine(app, "YourTube.App.csproj"));
        StateTests.Verify(project.Descendants("WindowsAppSDKSelfContained").Single().Value == "true" && project.Descendants("SelfContained").Single().Value == "true", "native self-contained defaults preserved");
        StateTests.Verify(!project.Descendants("AssemblyVersion").Any() && !project.Descendants("FileVersion").Any(), "CI Version derives installed assembly/file version without frozen overrides");
        StateTests.Verify(project.Descendants("EmbeddedResource").Any(e => (string?)e.Attribute("LogicalName") == "YourTube.App.Shell.xaml"), "runtime shell logical resource name");
        StateTests.Verify(project.Descendants("ProjectReference").Any(e => (string?)e.Attribute("Include") == "../YourTube.Playback/YourTube.Playback.csproj"), "native app references the genuine credential-isolated resolver");
        var notice = project.Descendants("Content").Where(e => (string?)e.Attribute("Link") == "THIRD-PARTY-NOTICES.md").ToArray();
        StateTests.Verify(notice.Length == 1 && notice[0].Attribute("CopyToOutputDirectory")?.Value == "PreserveNewest" && notice[0].Attribute("CopyToPublishDirectory")?.Value == "PreserveNewest", "distributable notices are copied exactly once");
        var adapter = File.ReadAllText(Path.Combine(app, "NativePlaybackSource.cs"));
        foreach (var requirement in new[] { "AdaptiveMediaSource.CreateFromStreamAsync", "MediaSource.CreateFromAdaptiveMediaSource", "GetDeferral()", "resolver.ReadResourceAsync", "new DenyNetworkFilter()", "args.Result.ExtendedStatus", "deferral?.Complete()", "cancellation.Cancel()", "DownloadRequested -= DownloadRequested" })
            StateTests.Verify(adapter.Contains(requirement), "safe shared native AMS adapter: " + requirement);
        StateTests.Verify(!adapter.Contains("MainWindow") && !adapter.Contains("YourTube.Core"), "native adapter is source-linkable and independent of account/UI transport");
        Console.WriteLine("PASS: XML, typed controls, native action wiring, lifecycle and publish-default gates.");
    }
}
