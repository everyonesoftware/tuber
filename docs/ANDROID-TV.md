# Tuber for Android TV

The native **Living Room** app is a separate Android TV package (`com.everyonesoftware.tuber.tv`). It uses the Root Cellar artwork, a persistent side rail, and a prominent D-pad focus outline. After signing in, **Home** automatically loads the selected YouTube profile’s first page of shelves, including Shorts when returned. Press **Down** on the last shelf to request more shelves, or **Right** on the last video in a shelf to request more videos in that shelf, when YouTube offers more. The focused video shows a repeating border while loading. If you stay on that video, focus advances in the direction you pressed when new content arrives. If loading more shelves fails, use **Retry loading recommendations**; if loading more videos in a shelf fails, press **Right** at the edge again. Press **Enter** or **OK** on **Home** in the side rail to refresh the first page without moving focus.

Open **Subscriptions** or **History** in the side rail to load the first page for the selected profile. In Subscriptions, **All Subscriptions** appears in the left column together with the loaded channel list. Videos appear in a three-column grid. Press **Down** on the last loaded row to request more videos, or press it again to retry after a failed load. To return to Home, press **Back** or select **Home** in the rail. Moving focus or returning to an already loaded filter does not refresh its videos. Press **Enter** or **OK** on the active channel or **All Subscriptions** to refresh its grid. Pressing it on **Subscriptions** in the main side rail again also refreshes the active filter. History shows video cards, not a timestamped watch log. Refresh keeps the current rows if it fails. Select a card to play it in Tuber and press Back to return to that card.

Home starts with the recommendation shelves. The main panel uses the full height inside the screen margins. The side rail shows labels while it has focus, including **Tuber** next to the logo and the signed-in Google account name next to the avatar. It collapses to icons when focus moves to the page. The logo and its label are skipped by the D-pad. Move down from **Home** to **Search**, **Subscriptions**, and **History**. **Settings** is pinned near the bottom, immediately above the account button when signed in. **Enter** or **OK** selects a destination or subscription channel and normally keeps focus on that item. Press **Right** to enter the page or grid without refreshing; press **Left** from the leading page controls to return toward the rail.

**Search** accepts keywords with or without signing in. Choose the TV keyboard’s Search action, or press **Enter** in the field with a hardware keyboard. Press **Down** from the field to enter the three-column results grid. The field stays visible as you scroll. With the keyboard closed, **Back** returns to the previous page. When you reopen Search, it keeps the query and loaded results and focuses the last video you highlighted, without submitting again. This state is kept in memory while using the app and resets when you switch YouTube profiles. Search does not use account credentials or browser cookies. The app ships no illustrative mockup data.

Select a result to open the native TV player. It uses the phone app’s credential-free resolver for on-demand H.264/AAC playback. Use the remote to open **Speed** or **Quality**. Quality lists the heights supported by the device for that video; **Auto** restores automatic selection. Back closes a choice menu before leaving the player. Leaving the player returns to the selected result. If the video is unavailable, you can retry or explicitly open it in YouTube. This unsupported interface does not work for every video or network.

**Settings → Update YouTube History** is on by default and can be turned off. When enabled and the selected YouTube profile has a usable cached session, the app can send experimental watch-progress reports to that profile. This runs separately from video resolution and is not required for playback.

## History

The **History** page keeps its name in the side rail only. Press **Right** to enter **Search loaded History**, then **Down** to reach the video list. Each row puts the channel and available publication age beside the thumbnail, below the title. To refresh, press **Enter** or **OK** on **History** in the side rail while the page is already open. Use **Load older videos** to page beyond the current results. To return to Home, press **Back** on the remote or select **Home** in the side rail.

## Likes and Playlists

Open **Likes** in the side rail to browse liked videos for the selected YouTube profile. In **Playlists**, select a playlist to load its videos in the three-column grid to the right. Press **Right** to enter the grid and collapse the selector to artwork only; press **Left** from the first grid column to return to the selector and restore its labels. The two panes scroll independently. Press **Down** past the last loaded row to show more when available, or **Back** to close the selected playlist and leave focus on its entry. Select the active destination again in the rail to refresh. Browsing these pages is read-only and does not change your likes, playlists, or saved videos.

Playlist rows show a stacked cover with a representative video thumbnail when the index supplies one. If the artwork is unavailable, the stack shows a playlist icon instead; the app does not open each playlist just to find cover art.

Playlists automatically retries brief network and server failures, but does not automatically retry a rate-limited browse response or one with `Retry-After`. If a refresh still fails, the already-loaded rows stay visible for the currently verified profile.

## YouTube accounts

Open **Settings → Connect YouTube**. On your phone or computer, scan the TV’s QR code or open the displayed address, enter the on-screen code, and review the device approval. The QR contains only the allowlisted HTTPS activation address, not a device code or token. The TV never asks for your Google password. Choose a personal YouTube profile or linked brand channel after approval.

Once signed in, select the circular Google account picture at the bottom of the side rail to switch between the Google sign-ins saved on this TV. If the picture is unavailable, the button shows the account's initial. Each sign-in remembers its separate YouTube profile. **Add Google account** opens a new pairing; **Switch YouTube profile** changes the linked channel for the current sign-in. **Sign out** removes the current sign-in on this TV, not from Google elsewhere. The most recently used remaining sign-in is selected next.

Tuber caches the account picture's address separately from credentials, in encrypted local storage, so the side rail can reload the image after a restart. When no address is cached, Tuber can look it up in the background after Home loads, using Home’s existing session. It never renews authorization just for the picture. The initial remains visible if the picture is unavailable.

This uses the same unsupported YouTube TV device authorization as the phone app; see [the account contract](GOOGLE-AUTH.md). Selecting a saved sign-in does not require an account request. Profile lookup and approval use the provider. The TV stores refresh grants, profile routes, labels, and account order together in one encrypted file backed by Android Keystore. Sign-out removes the saved account in one write without a separate key-deletion step. Access tokens and approval codes are not saved. If the app stops during renewal and can't recover the replacement grant, sign out of that account and connect it again. Sign-ins saved by a development build that used the older split-file layout must also be connected again. No live account acceptance is implied by the emulator tests.

## Phone-to-TV parity checklist

This tracks native Android phone features, not the mockups or Windows-only features. TV supports device pairing and profile selection, multiple saved Google sign-ins, public search, paged feeds, and native playback.

| Phone capability | Android TV implementation |
| --- | --- |
| Home recommendations and Shorts | The first page loads automatically, with manual refresh and D-pad paging at the bottom and right edges. Pressing **Right** from the side rail returns to the last focused Home video if it is still on the page. Visible cards can look up missing publication dates without using the signed-in account, and retry once after a temporary failure. |
| Subscriptions | The channel list and video grid scroll independently. The list shows only channel images while the grid has focus, and restores names when you return to the list. All Subscriptions and individual channels have independent paging, retry, and retained state within a verified profile. The side rail returns to the last focused channel, and the channel list returns to the last focused video in the active grid. Moving focus does not change the selected channel. The TV subscription list is read-only. |
| History | The first page loads and refreshes. **Load older videos** requests another page without discarding existing cards. **Search History** filters loaded cards locally without a request and keeps the query on same-profile playback return. Like other TV video cards, History shows known watch progress along the bottom of the thumbnail and announces the percentage to screen readers. |
| Playback and resume | Search, Home, Subscriptions, and History can open native playback. TV remembers positions in memory for the current verified profile and discards them on identity changes. |
| Playback controls | The fullscreen overlay hides during uninterrupted playback. From Play/Pause, press **Down** to focus the seek bar, **Left/Right** to scrub, and **OK/Enter** to play or pause. While seeking, the timestamp follows the selected position; a thumbnail appears when YouTube supplies a usable storyboard. Press **Down** again for the direct Speed, Quality, **Subtitles / CC**, and Share controls, or **Up** from Play/Pause for the optional Chapters, **Startup diagnostics**, and **Video information** controls. **Back** dismisses a dialog or returns from the player. Chapters require valid creator chapter metadata. Share can copy the canonical YouTube link. Speed and supported manual quality survive replacement within the same screen; captions start Off on a replacement player. |
| SponsorBlock | Opt-in settings, per-category modes, Skip, Undo, and seek-bar category markers are implemented. |
| Account actions | The player offers Like, Save, and Subscribe for the verified profile. Account edits require readback before showing success. The TV Subscriptions page remains read-only. Live-provider acceptance is separate from the native fixtures. |
| History reporting | **Update YouTube History** is on by default, with a persistent opt-out. Reporting uses a fresh cached credential for the verified profile only, does not refresh credentials, and sends bounded checkpoints based on native playback progress. Live-provider acceptance is separate from the synthetic fixtures. |
| Settings | Root Cellar and Ember Yam persist across launches, and **Current Version** reads the installed TV package. **Check for updates** selects only Android TV releases and validates the newer package before handing off to the system installer. A complete system-installer upgrade has not yet been verified. |

Phone **Download** is unavailable, and the phone does not yet have dedicated Likes or Playlists browsing screens. Those are not existing phone features to port. Playback of files from device storage is out of scope on all platforms.

## Diagnostics over ADB

On Android 10 or later, open **Settings → Diagnostics → Save logs for ADB**. It is off by default. When enabled, Tuber writes a bounded timeline of selected navigation, account/feed operations, and playback events to shared Downloads. It records fixed event names, UTC time, the installed build and Android API level, and numeric player error codes. It does not capture raw exceptions, credentials, search terms, video identifiers, or URLs, and it never uploads the file. Shared Downloads is not app-private.

Use the explicitly authorized TV serial. Tuber need not be open to read the file:

```sh
adb -s "$SERIAL" pull /sdcard/Download/Tuber/diagnostics/tuber-tv.txt
```

Tuber prunes entries seven days old on startup and hourly while running, and discards older entries sooner at the 256 KiB limit. **Clear logs** removes the current file without turning logging off. Turning logging off stops recording and removes the file. This is an app-event timeline, not a full Android crash dump.

## Releases

Use the **Android TV** row in the [latest release's Current Downloads](https://github.com/everyonesoftware/tuber/releases/latest). Its download is `Tuber-android-tv-<version>.apk`, not the Android phone APK. Install it on Android TV; this app does not use the phone or Windows in-app updater.

The shared release workflow builds Android TV independently, signs it with Tuber's release key, and checks the exact signed APK on an Android TV emulator. Before staging, it removes the signed app and runs native account, search, and playback fixtures on a clean debug install on the same emulator. The debug APKs are never published. The APK version and build code come from the full Git commit count. TV-only releases use a plain `v0.1.N` tag so installed phone clients can still read the latest release index and find their own APK. The release description includes a separate Android TV What's New section when TV ships; unchanged platforms retain their original downloads.

## Build and check

Use JDK 17 or newer and Android SDK Platform 36. Run the repository's Android Gradle wrapper against the standalone TV project:

```sh
bash apps/android/gradlew -p apps/android-tv assembleDebug lintDebug
node --test tests/android-tv.test.mjs
```

Build the account instrumentation APK with `bash apps/android/gradlew -p apps/android-tv assembleDebugAndroidTest`, install both debug APKs on the owned TV AVD, then run `adb -s "$SERIAL" shell am instrument -w com.everyonesoftware.tuber.tv.test/androidx.test.runner.AndroidJUnitRunner`. Fixtures use synthetic provider responses and the native Keystore. Live approval with your own account is a separate check.

Use a task-owned Android TV AVD with a name beginning `tuber-living-room-`. Verify that it finished booting before installing:

```sh
adb -s "$SERIAL" emu avd name
adb -s "$SERIAL" shell getprop sys.boot_completed
adb -s "$SERIAL" install -r apps/android-tv/build/outputs/apk/debug/TuberTV-debug.apk
node apps/android-tv/smoke.mjs adb "$SERIAL"
```

The smoke resolves the Leanback launcher and sends real D-pad and Back key events. This is emulator evidence, not physical-TV acceptance or release verification.
