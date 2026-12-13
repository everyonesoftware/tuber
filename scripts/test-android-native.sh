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
# From this point, emit only sanitized instrumentation diagnostics.
trap - ERR
status=0
timeout 600 "${adb[@]}" shell am instrument -w -r "$p.test/androidx.test.runner.AndroidJUnitRunner" > "$work/instrumentation.log" 2>/dev/null || status=$?
if (( status != 0 )); then
    printf 'Android native instrumentation command failed\n' >&2
    exit "$status"
fi
tr -d '\r' < "$work/instrumentation.log" > "$work/results.log"
expected=$(grep -hc '@Test' apps/android/app/src/androidTest/java/com/everyonesoftware/yourtube/*Test.java | awk '{sum += $1} END {print sum}')
# Keep the gate predicates below, but never echo an unvalidated runner line.
awk -v ok="OK ($expected tests)" '
    $0 == ok || /^INSTRUMENTATION_STATUS_CODE: -[1-9][0-9]?$/ {print; next}
    /^FAILURES/ {print "FAILURES!!!"}
    /^shortMsg=/ {print "Instrumentation runner reported an error"}
' "$work/results.log"
if grep -Eq '^FAILURES|^shortMsg=|^INSTRUMENTATION_STATUS_CODE: -' "$work/results.log"; then
    # A stage must be the first line of the matching completion stack and on the
    # selector's exact allowlist. A bare UI callback frame can corroborate a stage,
    # but only a bare test-method frame supplies a line number.
    awk -v pkg="$p." '
        BEGIN {
            marker="INSTRUMENTATION_STATUS: stack=" pkg "PhoneUiStageFailure: "
            n=split("fullscreen-fixture-ready fullscreen-enter fullscreen-picture-resume fullscreen-picture-pause fullscreen-paused-controls fullscreen-seek-before-skips fullscreen-rewind fullscreen-forward fullscreen-short-picture fullscreen-short-rewind fullscreen-short-seek fullscreen-short-forward fullscreen-center-play", ids)
            for (i=1; i<=n; i++) allowed[pkg "PlaybackTest#fullscreenPictureTapsPauseAndResume", marker ids[i]]=ids[i]
            n=split("chapters-fixture-ready chapters-open chapters-row-viewport chapters-player-scroll chapters-last-row-visible chapters-last-row-click chapters-seek-paused chapters-picture-restored chapters-scroll-before-replace chapters-replacement-ready chapters-replacement-at-picture", ids)
            for (i=1; i<=n; i++) allowed[pkg "PlaybackTest#chapterRowsRemainReachableInAShortWindow", marker ids[i]]=ids[i]
            n=split("progress-open progress-expand-discovery progress-incompatible-outcome progress-initial-copy progress-initial-escape progress-first-retry progress-first-retry-copy progress-retry-ready progress-retry-collapsed progress-retry-copy progress-retry-expand progress-retry-escape progress-reopen", ids)
            for (i=1; i<=n; i++) allowed[pkg "SignInFlowTest#progressCopiesCollapsedDiscoveryAndRetryStartsFresh", marker ids[i]]=ids[i]
        }
        {sub(/\r$/, "")}
        /^INSTRUMENTATION_/ {in_stack=0}
        /^INSTRUMENTATION_STATUS: class=/ {c=substr($0, index($0,"=")+1); classes++}
        /^INSTRUMENTATION_STATUS: test=/ {t=substr($0, index($0,"=")+1); methods++}
        /^INSTRUMENTATION_STATUS: stack=/ {
            in_stack=1; stacks++
            if (stacks == 1 && (active_class "#" active_test, $0) in allowed)
                stage=allowed[active_class "#" active_test, $0]
            next
        }
        in_stack && prefix != "" && index($0, prefix) == 1 {
            suffix=substr($0, length(prefix)+1)
            if (length(suffix) <= 6 && suffix ~ /^[1-9][0-9]*[)]$/) {
                line=substr(suffix, 1, length(suffix)-1)
                matches++
            }
        }
        in_stack && stage != "" && lambda_prefix != "" && index($0, lambda_prefix) == 1 {
            if (substr($0, length(lambda_prefix)+1) ~ lambda_suffix) lambda_matches++
        }
        /^INSTRUMENTATION_STATUS_CODE: |^INSTRUMENTATION_RESULT: |^INSTRUMENTATION_CODE: / {
            valid=(classes == 1 && methods == 1 && c ~ /^[A-Za-z0-9_.$]+$/ && t ~ /^[A-Za-z0-9_]+$/)
            if ($0 ~ /^INSTRUMENTATION_STATUS_CODE: -/ && valid) {
                label="Instrumentation failed: " c "#" t
                if ($0 ~ /^INSTRUMENTATION_STATUS_CODE: -[12]$/ &&
                    c == active_class && t == active_test && stacks == 1) {
                    if (matches == 1) label=label " (line " line ")"
                    if (stage != "" && (matches == 1 || (matches == 0 && lambda_matches == 1)))
                        label=label " (stage " stage ")"
                }
                print label
            }
            active_class=active_test=prefix=lambda_prefix=lambda_suffix=""
            if ($0 == "INSTRUMENTATION_STATUS_CODE: 1" && valid && index(c,pkg) == 1) {
                simple=substr(c, length(pkg)+1)
                if (simple ~ /^[A-Za-z_][A-Za-z0-9_]*Test$/) {
                    active_class=c; active_test=t
                    prefix="\tat " c "." t "(" simple ".java:"
                    lambda_prefix="\tat " c ".lambda$" t "$"
                    lambda_suffix="^[0-9]+[(]" simple "[.]java:[1-9][0-9]?[0-9]?[0-9]?[0-9]?[)]$"
                }
            }
            c=t=line=stage=""
            classes=methods=stacks=matches=lambda_matches=0
        }
    ' "$work/instrumentation.log"
    exit 1
fi
grep -Fxq "OK ($expected tests)" "$work/results.log"
[[ $(grep -c '^INSTRUMENTATION_STATUS_CODE: 0$' "$work/results.log") == "$expected" ]]
