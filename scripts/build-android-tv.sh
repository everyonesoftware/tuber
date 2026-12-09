#!/usr/bin/env bash
# Production signing uses the same trusted inputs and pinned signer as Android phone.
set -euo pipefail
set +x
export LC_ALL=C
fail() { printf '%s\n' "$*" >&2; exit 1; }

[[ ${RELEASE_SIGNING_ENABLED:-} == true || ${RELEASE_SIGNING_ENABLED:-} == false ]] || fail 'Invalid Android TV signing mode.'
if [[ $RELEASE_SIGNING_ENABLED == true ]]; then
    [[ ( ${GITHUB_EVENT_NAME:-} == push || ${GITHUB_EVENT_NAME:-} == workflow_dispatch ) && ${GITHUB_REF:-} == refs/heads/main && ${GITHUB_REPOSITORY:-} == everyonesoftware/tuber ]] || fail 'Android TV signing requires a trusted Tuber main run.'
    for setting in RELEASE_KEYSTORE_BASE64 RELEASE_KEYSTORE_PASSWORD RELEASE_KEY_ALIAS RELEASE_KEY_PASSWORD; do
        [[ -n ${!setting:-} ]] || fail "Missing Android TV signing input: $setting"
    done
fi
[[ ${RELEASE_VERSION:-} =~ ^0\.1\.[1-9][0-9]{0,8}$ ]] || fail 'Invalid Android TV build version.'
[[ ${RELEASE_ARTIFACT_DIR:-} == artifacts/android-tv-ci ]] || fail 'Unexpected Android TV staging path.'
[[ ! -L artifacts && ! -e $RELEASE_ARTIFACT_DIR && ! -L $RELEASE_ARTIFACT_DIR ]] || fail 'Android TV staging directory already exists or has an unsafe parent.'
source_sha=$(git rev-parse --verify HEAD)
[[ -z ${GITHUB_SHA:-} || $source_sha == "$GITHUB_SHA" ]] || fail 'Android TV checkout does not match the workflow SHA.'
shallow=$(git rev-parse --is-shallow-repository)
count=$(git rev-list --count "$source_sha")
[[ $shallow == false && $RELEASE_VERSION == "0.1.$count" ]] || fail 'Android TV build version must match the full Git commit count.'
require_exact_checkout() {
    local head status
    head=$(git rev-parse --verify HEAD)
    status=$(git status --porcelain --untracked-files=all)
    [[ ${GITHUB_SHA:-} == "$source_sha" && $head == "$source_sha" && -z $status ]] || fail 'Signed Android TV packaging requires the exact, clean workflow checkout.'
}
if [[ $RELEASE_SIGNING_ENABLED == true ]]; then require_exact_checkout; fi

tasks=(:lintDebug :assembleRelease)
if [[ $RELEASE_SIGNING_ENABLED == true ]]; then tasks+=(:assembleDebug :assembleDebugAndroidTest); fi
env -u RELEASE_KEYSTORE_BASE64 -u RELEASE_KEYSTORE_PASSWORD -u RELEASE_KEY_ALIAS -u RELEASE_KEY_PASSWORD \
    bash apps/android/gradlew -p apps/android-tv -PtuberTvBuildVersion="$RELEASE_VERSION" \
    "${tasks[@]}" --console=plain --max-workers=2

apk=apps/android-tv/build/outputs/apk/release/TuberTV-release-unsigned.apk
sdk_bin="${ANDROID_HOME:?Android SDK required}/build-tools/36.0.0"
aapt=("$sdk_bin/aapt")
apksigner=("$sdk_bin/apksigner")
if [[ ${OSTYPE:-} == msys* || ${OSTYPE:-} == cygwin* ]]; then
    aapt=("$sdk_bin/aapt.exe")
    apksigner=("${JAVA_HOME:?JDK required}/bin/java.exe" -jar "$sdk_bin/lib/apksigner.jar")
fi
badging=$("${aapt[@]}" dump badging "$apk" | tr -d '\r')
package_line=${badging%%$'\n'*}
version_code=${RELEASE_VERSION##*.}
package_id=com.everyonesoftware.tuber.tv
[[ $package_line == "package: name='$package_id' versionCode='$version_code' versionName='$RELEASE_VERSION' "* ]] || fail 'Unexpected Android TV APK identity or version.'
grep -Eq "^leanback-launchable-activity: name='com\.everyonesoftware\.tuber\.tv\.LivingRoomActivity' +.*banner='[^']+'" <<< "$badging" || fail 'Unexpected Android TV Leanback launcher or banner.'
if signing_report=$("${apksigner[@]}" verify "$apk" 2>&1 | tr -d '\r') ||
    [[ $signing_report != $'DOES NOT VERIFY\nERROR: Missing META-INF/MANIFEST.MF' ]]; then
    fail 'Could not confirm that the Android TV release APK is unsigned.'
fi

name="Tuber-android-tv-$RELEASE_VERSION-unsigned.apk"
fingerprint=null
if [[ $RELEASE_SIGNING_ENABLED == true ]]; then
    umask 077
    private=$(mktemp -d "${RUNNER_TEMP:-${TMPDIR:-/tmp}}/tuber-tv-signing.XXXXXXXX")
    trap 'rm -rf -- "$private"' EXIT
    printf '%s' "$RELEASE_KEYSTORE_BASE64" | base64 --decode > "$private/key.jks"
    unset RELEASE_KEYSTORE_BASE64
    name="Tuber-android-tv-$RELEASE_VERSION.apk"
    "${apksigner[@]}" sign --ks "$private/key.jks" --ks-type JKS --ks-key-alias "$RELEASE_KEY_ALIAS" \
        --ks-pass env:RELEASE_KEYSTORE_PASSWORD --key-pass env:RELEASE_KEY_PASSWORD --out "$private/$name" "$apk"
    unset RELEASE_KEYSTORE_PASSWORD RELEASE_KEY_PASSWORD RELEASE_KEY_ALIAS
    rm -- "$private/key.jks"
    signer=a33a5795b34a59d9c7df53f787c2c112508cd7c81d5be78392a9e6a247ab21ee
    verified=$("${apksigner[@]}" verify --verbose --print-certs "$private/$name" | tr -d '\r')
    signers=$(awk '/^Signer #[0-9]+ certificate SHA-256 digest:/ {print}' <<< "$verified")
    [[ $signers == "Signer #1 certificate SHA-256 digest: $signer" ]] || fail 'Unexpected Android TV APK signer.'
    apk="$private/$name"
    fingerprint="\"$signer\""
    bash scripts/test-android-tv-native.sh "$apk" \
        apps/android-tv/build/outputs/apk/debug/TuberTV-debug.apk \
        apps/android-tv/build/outputs/apk/androidTest/debug/TuberTV-debug-androidTest.apk
    require_exact_checkout
    umask 022
fi

# Do not reuse a staging directory, even when a concurrent build creates it.
[[ ! -L artifacts ]] || fail 'Unsafe Android TV staging parent.'
mkdir -p -- artifacts
mkdir -- "$RELEASE_ARTIFACT_DIR"
cp -- "$apk" "$RELEASE_ARTIFACT_DIR/$name"
(
    cd -- "$RELEASE_ARTIFACT_DIR"
    sum=$(sha256sum --binary "$name")
    printf '%s  %s\n' "${sum%% *}" "$name" > "$name.sha256"
    printf '{"platform":"android-tv","packageId":"%s","version":"%s","versionCode":%s,"sourceSha":"%s","signed":%s,"signerSha256":%s}\n' \
        "$package_id" "$RELEASE_VERSION" "$version_code" "$source_sha" "$RELEASE_SIGNING_ENABLED" "$fingerprint" > build.android-tv.json
)
