# TV Home offscreen parity pilot

Can a JVM check catch a layout regression in Tuber's shipping Android TV Home panel without booting an emulator? This opt-in spike exercises one small scenario on both Robolectric and a headless Android TV AVD. It does not change production code, APK contents, the release workflow, or the required native fixture roster.

## Run from the repository root

This is a historical probe of the layout before the standalone Refresh control moved into the sidebar. To replay it, place this spike directory in a scratch export of `d3d5751585ea481677bc432dc4f9b48d43e13a70`, which still contains the renderer inspected by the probe. It is not a test of the current Home layout.

Use a sibling checkout of `everyonesoftware/android-common` with `tools/headless-android/` and the TV project's normal toolchain (JDK 17 or newer, Android SDK Platform 36). The device path also needs the `system-images;android-36;android-tv;x86_64` image and a free, even emulator port. On Windows Git Bash, use native paths (`cygpath -am`) for `JAVA_HOME`, `ANDROID_HOME`, `pilot`, and `common`.

```sh
pilot="$PWD/spikes/001-tv-home-parity"
common="$PWD/../android-common/tools/headless-android"
opts=(-p apps/android-tv -I "$common/jvm.init.gradle" -PheadlessAndroidProject=: "-PheadlessAndroidFixtures=$pilot")
bash apps/android/gradlew "${opts[@]}" \
  '-PheadlessAndroidOutput=<new JVM scratch directory>' \
  testDebugUnitTest --tests '*JvmHomeLayoutTest'

bash apps/android/gradlew "${opts[@]}" \
  assembleDebug assembleDebugAndroidTest
bash "$common/native.sh" tv '<new scratch directory>' \
  apps/android-tv/build/outputs/apk/debug/TuberTV-debug.apk \
  apps/android-tv/build/outputs/apk/androidTest/debug/TuberTV-debug-androidTest.apk \
  com.everyonesoftware.tuber.tv com.everyonesoftware.tuber.tv.test/androidx.test.runner.AndroidJUnitRunner \
  'com.everyonesoftware.yourtube.DeviceHomeLayoutTest#homeLayout' tv-home-layout-v1 6678

node "$common/evidence.mjs" compare tv-home-layout-v1 '<same JVM scratch directory>' '<same device scratch directory>'
```

Compare outputs only after both runners succeed. The native script creates a task-owned AVD, checks ownership before using it, and tears it down even on failure. It never acts on a physical TV. Neither path requires a foreground window. The JVM runner and AVD save their panel PNGs and text observations; neither opens an image viewer.

## Coverage

Both runners use the same fixture and assertions against the production `LivingRoomActivity` Home panel. The fixture invokes its render methods directly with synthetic data; it does not go through account startup or request handling. It checks visible loading and error labels, the recommendation/Shorts order, three cards and their metadata, the card dimensions and gap, and Refresh aligned beside the first heading. It shifts the actual Refresh view below the heading during the test and requires the same geometry assertion to reject that change before restoring the view and saving the PNG.

The comparison is semantic and geometric, not pixel-exact, and the PNG covers the Home panel, not the full activity. It does not validate actual focus delivery, D-pad/Back across windows, live or controlled media playback, scrolling under native input, signed package install, or account behavior. Use the existing native fixtures for those. Re-run the parity fixture when changing the SDK image, rendering toolkit, or covered layout; a passing JVM run does not establish parity for other layouts or Android versions.

## Verdict: partial

On the Windows development host, the same panel assertions passed in Robolectric's native graphics mode and on a headless API 36 Android TV AVD. Both rejected the deliberately displaced Refresh view. Both saved inspectable PNGs, with small text and layout differences and different pixel densities. The semantic reports matched exactly; no pixel tolerance has been certified.

- Cached JVM rerun, including Gradle startup: **18.3 s**.
- Headless fresh AVD with the debug APKs already built: **59 s boot + 10 s install + 7 s instrumentation**. This does not include APK build or AVD creation time, and is not a snapshot-backed benchmark.

Use the JVM runner for these specific layout assertions. Next, run the equivalent benchmark against a snapshot-backed AVD and add a focused native D-pad scenario separately rather than assuming that passing the renderer check covers focus across real windows.
