#!/usr/bin/env bash
# Install and launch the exact publishable APK, then run native tests on a debug build.
set -euo pipefail
export LC_ALL=C
apk=${1:?Signed APK required}
p=com.everyonesoftware.yourtube
serial=emulator-5554
sdk=${ANDROID_HOME:?Android SDK required}
image='system-images;android-29;default;x86_64'
work=$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/yourtube-android-smoke.XXXXXXXX")
emu_pid=''
cleanup() {
    if [[ -n $emu_pid ]]; then kill "$emu_pid" 2>/dev/null || true; wait "$emu_pid" 2>/dev/null || true; fi
    rm -rf -- "$work"
}
trap cleanup EXIT
trap 'if [[ -f $work/emulator.log ]]; then tail -40 "$work/emulator.log"; fi' ERR
export ANDROID_AVD_HOME="$work/avd"
mkdir -p "$ANDROID_AVD_HOME"
adb=("$sdk/platform-tools/adb" -s "$serial")
[[ -z $("$sdk/platform-tools/adb" devices | awk -v serial="$serial" '$1==serial') ]]
if [[ ${GITHUB_ACTIONS:-} == true ]]; then
    sudo chmod a+rw /dev/kvm
    accel=on
else
    accel=off
fi
if [[ ! -f $sdk/system-images/android-29/default/x86_64/package.xml ]]; then
    "$sdk/cmdline-tools/latest/bin/sdkmanager" "$image"
fi
printf 'no\n' | "$sdk/cmdline-tools/latest/bin/avdmanager" create avd -n yourtube-ci -k "$image"
"$sdk/emulator/emulator" -avd yourtube-ci -port 5554 -no-window -no-audio -no-snapshot -no-boot-anim \
    -accel "$accel" -gpu off -feature -Vulkan -memory 1024 -cores 2 -skin 412x915 \
    -camera-back none -camera-front none > "$work/emulator.log" 2>&1 &
emu_pid=$!
booted=false
start=$SECONDS
while (( SECONDS - start < 300 )); do
    kill -0 "$emu_pid"
    if [[ $(timeout 5 "${adb[@]}" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r') == 1 ]] &&
       timeout 8 "${adb[@]}" shell pm path android | grep -q '^package:'; then
        booted=true
        break
    fi
    sleep 2
done
[[ $booted == true ]]
timeout 8 "${adb[@]}" emu avd name | tr -d '\r' | grep -Fxq yourtube-ci
printf 'Installing signed APK on API 29\n'
timeout 90 "${adb[@]}" install --no-streaming "$apk"
installed=$(timeout 15 "${adb[@]}" shell dumpsys package "$p" | tr -d '\r')
grep -Fxq "    versionName=$RELEASE_VERSION" <<< "$installed"
grep -Fq "versionCode=${RELEASE_VERSION##*.} " <<< "$installed"
timeout 45 "${adb[@]}" shell input keyevent 82
launcher_args=(-a android.intent.action.MAIN -c android.intent.category.LAUNCHER)
launcher=$(timeout 15 "${adb[@]}" shell cmd package query-activities --components "${launcher_args[@]}" -p "$p" | tr -d '\r')
[[ $launcher == "$p/.RootCellarLauncher" ]]
timeout 60 "${adb[@]}" shell am start -W "${launcher_args[@]}" -n "$launcher" | tee "$work/launch.log"
grep -q '^Status: ok' "$work/launch.log"
timeout 15 "${adb[@]}" shell dumpsys activity activities | grep -F " $p/" | grep -F mResumedActivity
found=false
for attempt in 1 2 3; do
    timeout 40 "${adb[@]}" shell uiautomator dump /sdcard/yourtube-smoke.xml
    ui=$(timeout 15 "${adb[@]}" shell cat /sdcard/yourtube-smoke.xml)
    if [[ $ui == *'text="Sign in to YouTube"'* && $ui == *'content-desc="Settings"'* &&
          $ui != *'text="Continue without signing in"'* && $ui != *'text="Open a video file"'* ]]; then
        found=true
        break
    fi
done
[[ $found == true ]]
printf 'Exact signed APK installed and reached Welcome\n'
timeout 45 "${adb[@]}" uninstall "$p"
timeout 90 "${adb[@]}" install --no-streaming apps/android/app/build/outputs/apk/debug/app-debug.apk
timeout 90 "${adb[@]}" install --no-streaming apps/android/app/build/outputs/apk/androidTest/debug/app-debug-androidTest.apk
timeout 600 "${adb[@]}" shell am instrument -w -r "$p.test/androidx.test.runner.AndroidJUnitRunner" > "$work/instrumentation.log"
tr -d '\r' < "$work/instrumentation.log" > "$work/results.log"
expected=$(grep -hc '@Test' apps/android/app/src/androidTest/java/com/everyonesoftware/yourtube/*Test.java | awk '{sum += $1} END {print sum}')
grep -E '^OK |^FAILURES|^shortMsg=|^INSTRUMENTATION_STATUS_CODE: -' "$work/results.log" || true
if grep -Eq '^FAILURES|^shortMsg=|^INSTRUMENTATION_STATUS_CODE: -' "$work/results.log"; then
    # Emit test identities only, not fixture data, assertion values, or raw diagnostics.
    awk '/^INSTRUMENTATION_STATUS: class=/ {c=$0; sub(/^[^=]*=/,"",c)}
         /^INSTRUMENTATION_STATUS: test=/ {t=$0; sub(/^[^=]*=/,"",t)}
         /^INSTRUMENTATION_STATUS_CODE: -/ && c ~ /^[A-Za-z0-9_.$]+$/ && t ~ /^[A-Za-z0-9_]+$/ {print "Instrumentation failed: " c "#" t}' "$work/results.log"
    exit 1
fi
grep -Fxq "OK ($expected tests)" "$work/results.log"
[[ $(grep -c '^INSTRUMENTATION_STATUS_CODE: 0$' "$work/results.log") == "$expected" ]]
