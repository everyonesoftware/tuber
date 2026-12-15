# Tuber for Android TV

The native **Living Room** app is a separate Android TV package (`com.everyonesoftware.tuber.tv`). It uses the Root Cellar artwork, a persistent side rail, and a prominent D-pad focus outline. After signing in, **Home** automatically loads the selected YouTube profile’s first page of shelves, including Shorts when returned. Move left and right between videos and up or down between shelves. Where more recommendations are available, press **Down** from the last shelf and select **Load more recommendations**. Press **Enter** or **OK** on **Home** in the side rail to refresh the first page and focus its first recommendation. Existing shelves stay available if refresh or paging fails.

Open **Subscriptions** or **History** in the side rail to load the first page for the selected profile. In Subscriptions, choose **All Subscriptions** or a channel from the left column. Videos appear in a three-column grid, with one focus stop per card. To refresh the selected feed, press **Enter** or **OK** on **Subscriptions** in the side rail again. History shows video cards, not a timestamped watch log. Refresh keeps the current rows if it fails. Select a card to play it in Tuber and press Back to return to that card.

Home starts with the recommendation shelves. The main panel uses the full height inside the screen margins. The side rail shows labels while it has focus, including **Tuber** next to the logo and the signed-in Google account name next to the avatar. It collapses to icons when focus moves to the page. The logo and its label are skipped by the D-pad. Move down from **Home** to **Search**, **Subscriptions**, and **History**. **Settings** is pinned near the bottom, immediately above the account button when signed in. Press **Left** from the leading page controls to reach the active sidebar entry; press **Right** from **Home** to focus the first video without refreshing.

**Search YouTube** accepts keywords with or without signing in. Submit from the TV keyboard, or close the keyboard with Back and move down to **Submit search**. Results show the first page of public videos, with thumbnails and available channel, publication age, and duration. Search does not use account credentials or browser cookies. With the keyboard closed, Back returns to the control that opened Search and clears its query. The app ships no illustrative mockup data.

Select a result to open the native TV player. It uses the phone app’s credential-free resolver for on-demand H.264/AAC playback. Use the remote to open **Speed** or **Quality**. Quality lists the heights supported by the device for that video; **Auto** restores automatic selection. Back closes a choice menu before leaving the player. Leaving the player returns to the selected result. If the video is unavailable, you can retry or explicitly open it in YouTube. This unsupported interface does not work for every video or network.

**Settings → Update YouTube History** is on by default and can be turned off. When enabled and the selected YouTube profile has a usable cached session, the app can send experimental watch-progress reports to that profile. This runs separately from video resolution and is not required for playback.

## YouTube accounts

Open **Settings → Connect YouTube**. On your phone or computer, scan the TV’s QR code or open the displayed address, enter the on-screen code, and review the device approval. The QR contains only the allowlisted HTTPS activation address, not a device code or token. The TV never asks for your Google password. Choose a personal YouTube profile or linked brand channel after approval.

Once signed in, select the circular Google account picture at the bottom of the side rail to switch between the Google sign-ins saved on this TV. If the picture is unavailable, the button shows the account's initial. Each sign-in remembers its separate YouTube profile. **Add Google account** opens a new pairing; **Switch YouTube profile** changes the linked channel for the current sign-in. **Sign out** removes the current sign-in on this TV, not from Google elsewhere. The most recently used remaining sign-in is selected next.

Tuber caches the account picture's address separately from credentials, in encrypted local storage, so the side rail can reload the image after a restart. When no address is cached, Tuber can look it up in the background after Home loads, using Home’s existing session. It never renews authorization just for the picture. The initial remains visible if the picture is unavailable.

This uses the same unsupported YouTube TV device authorization as the phone app; see [the account contract](GOOGLE-AUTH.md). Selecting a saved sign-in does not require an account request. Profile lookup and approval use the provider. The TV stores refresh grants, profile routes, labels, and account order together in one encrypted file backed by Android Keystore. Sign-out removes the saved account in one write without a separate key-deletion step. Access tokens and approval codes are not saved. If the app stops during renewal and can't recover the replacement grant, sign out of that account and connect it again. Sign-ins saved by a development build that used the older split-file layout must also be connected again. No live account acceptance is implied by the emulator tests.

## Phone-to-TV parity checklist

This tracks native Android phone features, not the mockups or Windows-only features. TV supports device pairing and profile selection, multiple saved Google sign-ins, public search, paged feeds, and native playback.

| Phone capability | Android TV implementation |
| --- | --- |
| Home recommendations and Shorts | The first page loads automatically, with refresh and remote-controlled paging. Cards show publication age when available and can look up missing dates for visible cards without using the signed-in account. |
| Subscriptions | All Subscriptions and individual channels have independent paging, retry, and retained state within a verified profile. The TV subscription list is read-only. |
| History | The first page loads and refreshes. **Load older videos** requests another page without discarding existing cards. **Search History** filters loaded cards locally without a request and keeps the query on same-profile playback return. |
| Playback and resume | Search, Home, Subscriptions, and History can open native playback. TV remembers positions in memory for the current verified profile and discards them on identity changes. |
| Playback controls | Speed, quality, **Subtitles / CC**, **Chapters**, and **Video information** are implemented. Chapters are available when the video supplies valid creator chapters. Video information shows available metadata and a scrollable description, and can copy the canonical YouTube link. **Startup diagnostics** shows timings and status for the current playback attempt. Speed and supported manual quality survive replacement within the same screen; captions start Off on a replacement player. Phone rotation is not a TV control. |
| SponsorBlock | Opt-in settings, per-category modes, Skip, Undo, and seek-bar category markers are implemented. |
| Account actions | The player supports Like, Remove like, playlist membership, and playlist creation for the verified profile. Edits require readback before showing success. The TV Subscriptions page does not offer subscribe or unsubscribe controls. Live-provider acceptance is separate from the native fixtures. |
| History reporting | **Update YouTube History** is on by default, with a persistent opt-out. Reporting uses a fresh cached credential for the verified profile only, does not refresh credentials, and sends bounded checkpoints based on native playback progress. Live-provider acceptance is separate from the synthetic fixtures. |
| Settings | Root Cellar and Ember Yam persist across launches, and **Current Version** reads the installed TV package. **Check for updates** selects only Android TV releases and validates the newer package before handing off to the system installer. A complete system-installer upgrade has not yet been verified. |

Phone **Download** is unavailable, and the phone does not yet have dedicated Likes or Playlists browsing screens. Those are not existing phone features to port. Playback of files from device storage is out of scope on all platforms.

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
