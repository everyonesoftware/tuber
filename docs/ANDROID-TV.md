# Tuber for Android TV

The native **Living Room** development build is a separate Android TV package (`com.everyonesoftware.tuber.tv`). It uses the Root Cellar artwork, a persistent side rail, a prominent D-pad focus outline, and real Back navigation. Home shows empty states for recommendations and subscriptions. Their actions lead to the corresponding destination. Back returns to Home and restores the control that opened the destination.

Search, Subscriptions, History, and Settings are native screens. This initial slice does not look up videos, sign in, show live feeds, or play video. It has no network permission and ships no illustrative mockup data. The phone APK and release/update feeds are unchanged.

## Build and check

Use JDK 17 or newer and Android SDK Platform 36. Run the repository's Android Gradle wrapper against the standalone TV project:

```sh
bash apps/android/gradlew -p apps/android-tv assembleDebug lintDebug
node --test tests/android-tv.test.mjs
```

Use a task-owned Android TV AVD with a name beginning `tuber-living-room-`. Verify that it finished booting before installing:

```sh
adb -s "$SERIAL" emu avd name
adb -s "$SERIAL" shell getprop sys.boot_completed
adb -s "$SERIAL" install -r apps/android-tv/build/outputs/apk/debug/TuberTV-debug.apk
node apps/android-tv/smoke.mjs adb "$SERIAL"
```

The smoke resolves the Leanback launcher and sends real D-pad and Back key events. This is emulator evidence, not physical-TV acceptance or release verification.
