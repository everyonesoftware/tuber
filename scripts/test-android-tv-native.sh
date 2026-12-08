#!/usr/bin/env bash
# Install and exercise the exact signed APK on a dedicated, disposable TV AVD.
set -euo pipefail
export LC_ALL=C
fail() { printf '%s\n' "$*" >&2; exit 1; }
apk=${1:-}
[[ -f $apk ]] || fail 'Signed Android TV APK required.'
[[ ${RELEASE_VERSION:-} =~ ^0\.1\.[1-9][0-9]{0,8}$ ]] || fail 'Invalid Android TV smoke version.'
sdk=${ANDROID_HOME:?Android SDK required}
image='system-images;android-36;android-tv;x86_64'
package_id=com.everyonesoftware.tuber.tv
port=5556
# A local diagnostic run may choose a separate free port without affecting CI.
if [[ ${GITHUB_ACTIONS:-} != true ]]; then port=${TV_SMOKE_PORT:-$port}; fi
[[ $port =~ ^[1-9][0-9]{3}$ ]] && (( port >= 5554 && port <= 6684 && port % 2 == 0 )) || fail 'Invalid Android TV emulator port.'
serial=emulator-$port
adb_bin="$sdk/platform-tools/adb"
emulator="$sdk/emulator/emulator"
avdmanager="$sdk/cmdline-tools/latest/bin/avdmanager"
sdkmanager="$sdk/cmdline-tools/latest/bin/sdkmanager"
apksigner=("$sdk/build-tools/36.0.0/apksigner")
if [[ ${OSTYPE:-} == msys* || ${OSTYPE:-} == cygwin* ]]; then
    adb_bin+=.exe
    emulator+=.exe
    avdmanager+=.bat
    sdkmanager+=.bat
    apksigner=("${JAVA_HOME:?JDK required}/bin/java.exe" -jar "$sdk/build-tools/36.0.0/lib/apksigner.jar")
fi
# Local probes may use a disposable signer; the producer and prepare hook pin
# production independently and this script cannot stage an artifact by itself.
"${apksigner[@]}" verify "$apk"
local_sum=$(sha256sum "$apk")
local_digest=${local_sum%% *}
adb=("$adb_bin" -s "$serial")
devices=$("$adb_bin" devices)
[[ -z $(awk -v serial="$serial" '$1==serial' <<< "$devices") ]] || fail "Android TV emulator serial is already in use: $serial"

work=$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/tuber-tv-smoke.XXXXXXXX")
name="tuber-living-room-${work##*.}"
emu_pid=''
owns_avd() {
    local actual
    actual=$(timeout 8 "${adb[@]}" emu avd name 2>/dev/null | tr -d '\r') && [[ ${actual%%$'\n'*} == "$name" ]]
}
cleanup() {
    local status=$? attempt
    if (( status != 0 )) && [[ -f $work/emulator.log ]]; then tail -40 "$work/emulator.log" >&2; fi
    if [[ -n $emu_pid ]]; then
        if owns_avd; then
            timeout 10 "${adb[@]}" emu kill >/dev/null 2>&1 || true
            for (( attempt=0; attempt<10; attempt++ )); do
                kill -0 "$emu_pid" 2>/dev/null || break
                sleep 1
            done
        fi
        kill "$emu_pid" 2>/dev/null || true
        wait "$emu_pid" 2>/dev/null || true
    fi
    # Windows can still hold the QEMU lock files briefly after its wrapper exits.
    for (( attempt=0; attempt<10; attempt++ )); do
        if rm -rf -- "$work" 2>/dev/null; then return "$status"; fi
        sleep 1
    done
    rm -rf -- "$work" || return 1
    return "$status"
}
trap cleanup EXIT
trap 'exit 130' INT
trap 'exit 143' TERM
export ANDROID_AVD_HOME="$work/avd"
mkdir -p "$ANDROID_AVD_HOME"
if [[ ${OSTYPE:-} == msys* || ${OSTYPE:-} == cygwin* ]]; then ANDROID_AVD_HOME=$(cygpath -m "$ANDROID_AVD_HOME"); fi
if [[ ${GITHUB_ACTIONS:-} == true && ! -w /dev/kvm ]]; then sudo chmod a+rw /dev/kvm; fi
if [[ ! -f $sdk/system-images/android-36/android-tv/x86_64/package.xml ]]; then
    "$sdkmanager" "$image"
fi
printf 'no\n' | "$avdmanager" create avd -n "$name" -k "$image" -d tv_1080p
"$emulator" -avd "$name" -port "$port" -no-window -no-audio -no-snapshot -no-boot-anim \
    -accel on -gpu swiftshader_indirect -feature -Vulkan -memory 2048 -cores 2 \
    -camera-back none -camera-front none > "$work/emulator.log" 2>&1 &
emu_pid=$!
booted=false
start=$SECONDS
while (( SECONDS - start < 420 )); do
    kill -0 "$emu_pid" || fail 'Android TV emulator exited before boot.'
    if owns_avd &&
       [[ $(timeout 5 "${adb[@]}" shell getprop sys.boot_completed 2>/dev/null | tr -d '\r') == 1 ]] &&
       [[ $(timeout 8 "${adb[@]}" shell pm path android 2>/dev/null | tr -d '\r') == package:* ]]; then
        booted=true
        break
    fi
    sleep 2
done
[[ $booted == true ]] || fail 'Android TV emulator did not boot.'
owns_avd || fail 'Android TV emulator ownership could not be verified.'
[[ $(timeout 8 "${adb[@]}" shell getprop ro.build.version.sdk | tr -d '\r') == 36 &&
   $(timeout 8 "${adb[@]}" shell getprop ro.product.cpu.abi | tr -d '\r') == x86_64 &&
   $(timeout 10 "${adb[@]}" shell pm has-feature android.software.leanback | tr -d '\r') == true ]] || fail 'Unexpected Android TV emulator API, ABI, or Leanback feature.'

printf 'Installing signed APK on API 36 Android TV (%s)\n' "$serial"
timeout 120 "${adb[@]}" install --no-streaming "$apk"
installed=$(timeout 15 "${adb[@]}" shell dumpsys package "$package_id" | tr -d '\r')
grep -Fxq "    versionName=$RELEASE_VERSION" <<< "$installed" || fail 'Unexpected installed Android TV version name.'
grep -Fq "versionCode=${RELEASE_VERSION##*.} " <<< "$installed" || fail 'Unexpected installed Android TV version code.'
base=$(timeout 12 "${adb[@]}" shell pm path "$package_id" | tr -d '\r')
[[ $base =~ ^package:(/data/app/[-A-Za-z0-9/._=~]+/base\.apk)$ ]] || fail 'Unexpected installed Android TV APK path.'
remote_sum=$(MSYS2_ARG_CONV_EXCL='*' timeout 30 "${adb[@]}" shell sha256sum "${BASH_REMATCH[1]}" | tr -d '\r')
[[ ${remote_sum%% *} == "$local_digest" ]] || fail 'Installed Android TV APK bytes differ from the candidate.'
timeout 20 "${adb[@]}" shell input keyevent KEYCODE_WAKEUP
timeout 360 node apps/android-tv/smoke.mjs "$adb_bin" "$serial"
printf 'Exact signed Android TV APK installed and passed native smoke.\n'
