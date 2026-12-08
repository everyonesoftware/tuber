import { createHash } from 'node:crypto';

export const manifestName = 'yourtube-windows.json';
export const maxManifestBytes = 1024 * 1024;

const androidTools = ['scripts/build-android.sh', 'scripts/test-android-native.sh'];
const androidControl = ['scripts/select-android.mjs', 'scripts/publish-android-release.mjs'];
const androidFixtures = 'apps/windows/YourTube.Playback.NativeValidation/Fixtures/';
export function selectsAndroid(paths) {
  return paths.some(path => path.startsWith('apps/android/') || androidTools.includes(path) ||
    ['.github/workflows/ci.yml', 'scripts/release-tools.mjs'].includes(path) ||
    ['manifest.mpd', 'audio.mp4', 'video.mp4'].some(name => path === androidFixtures + name));
}

// Ignore only the exact Android CI wiring. Compare every other workflow byte,
// so unknown layouts, shared settings and changes to Windows still rebuild.
export function affectsWindowsWorkflow(before, after) {
  const signCondition = "github.event_name == 'workflow_dispatch' && github.ref == 'refs/heads/main' && inputs.sign_android";
  const signedBlock = [
    `      artifact-name: \${{ ${signCondition} && 'android-signed' || 'android-unsigned' }}-\${{ github.sha }}`,
    '      artifact-path: artifacts/android-ci',
    `      signing-enabled: \${{ ${signCondition} }}`,
    '    secrets:',
    ...['keystore-base64', 'keystore-password', 'key-alias', 'key-password'].map(name =>
      `      ${name}: \${{ ${signCondition} && secrets.ANDROID_${name.toUpperCase().replaceAll('-', '_')} || '' }}`),
    '  windows:',
  ].join('\n');
  const publicBuild = [
    "    if: github.repository == 'everyonesoftware/yourtube' && github.ref == 'refs/heads/main' && needs.validate.outputs.android == 'true'",
    '    uses: everyonesoftware/workflows-common/.github/workflows/build-android-v1.yml@PIN',
    '    permissions:', '      contents: read', '    with:', '      build-script: scripts/build-android.sh',
    '      version: 0.1.${{ github.run_number }}', '      artifact-name: android-signed-${{ github.sha }}',
    '      artifact-path: artifacts/android-ci', '      signing-enabled: true', '    secrets:',
    ...['keystore-base64', 'keystore-password', 'key-alias', 'key-password'].map(name =>
      `      ${name}: \${{ secrets.ANDROID_${name.toUpperCase().replaceAll('-', '_')} }}`),
    '  windows:',
  ].join('\n');
  const androidPublish = [
    '      - uses: actions/download-artifact@v4',
    "        if: needs.android.result == 'success'", '        with:',
    '          name: android-signed-${{ github.sha }}', '          path: artifacts/android-release',
    '      - name: Set up Android publication verification', "        if: needs.android.result == 'success'",
    `        run: '"$ANDROID_HOME/cmdline-tools/latest/bin/sdkmanager" "build-tools;36.0.0"'`,
    '      - name: Publish verified Android assets', "        if: needs.android.result == 'success'",
    '        run: node scripts/publish-android-release.mjs artifacts/android-release',
    '        env:', '          GH_TOKEN: ${{ github.token }}', '',
  ].join('\n');
  const withoutAndroid = text => text
    .replace(/(^    uses: everyonesoftware\/workflows-common\/\.github\/workflows\/build-android-v1\.yml@)[0-9a-f]{40}$/m, '$1PIN')
    .replace(publicBuild, "    if: needs.validate.outputs.android == 'true'\n    uses: everyonesoftware/workflows-common/.github/workflows/build-android-v1.yml@PIN\n    permissions:\n      contents: read\n    with:\n      build-script: scripts/build-android.sh\n      version: 0.1.${{ github.run_number }}\n      artifact-name: android-unsigned-${{ github.sha }}\n      artifact-path: artifacts/android-ci\n      signing-enabled: false\n  windows:")
    .replace(/^  release:\n    needs: \[validate, windows, android\]$/m, '  release:\n    needs: [validate, windows]')
    .replace(" && (needs.android.result == 'success' || needs.android.result == 'skipped')\n    runs-on: ubuntu-latest\n    permissions:\n      contents: write", '\n    runs-on: ubuntu-latest\n    permissions:\n      contents: write')
    .replace(androidPublish, '')
    .replace('  workflow_dispatch:\n    inputs:\n      sign_android:\n        description: Build a signed Android release candidate\n        type: boolean\n        default: false\npermissions:', '  workflow_dispatch:\npermissions:')
    .replace(signedBlock, "      artifact-name: android-unsigned-${{ github.sha }}\n      artifact-path: artifacts/android-ci\n      signing-enabled: false\n  windows:")
    .replace(/^(jobs:\n  validate:\n    runs-on: ubuntu-latest\n)    permissions:\n      contents: read\n      actions: read\n(    outputs:\n      windows: \$\{\{ steps\.select\.outputs\.windows \}\}\n)      android: \$\{\{ steps\.android\.outputs\.android \}\}\n/m, '$1$2')
    .replace(/^      - id: android\n        run: node scripts\/select-android\.mjs\n        env:\n          GH_TOKEN: \$\{\{ github\.token \}\}\n(?=  android:\n)/m, '')
    .replace(/^  android:\n    needs: validate\n    if: needs\.validate\.outputs\.android == 'true'\n    uses: everyonesoftware\/workflows-common\/\.github\/workflows\/build-android-v1\.yml@PIN\n    permissions:\n      contents: read\n    with:\n      build-script: scripts\/build-android\.sh\n      version: 0\.1\.\$\{\{ github\.run_number \}\}\n      artifact-name: android-unsigned-\$\{\{ github\.sha \}\}\n      artifact-path: artifacts\/android-ci\n      signing-enabled: (?:true|false)\n(?=  windows:\n)/m, '');
  return withoutAndroid(before) !== withoutAndroid(after);
}

export function selectsWindows(paths) {
  return paths.some(path => {
    if (path.startsWith('apps/android/') || androidTools.includes(path) || androidControl.includes(path)) return false;
    if (/^apps\/windows\/YourTube\.(Playback|Settings)\.NativeValidation\//.test(path) ||
        ['scripts/test-windows-playback.ps1', 'scripts/test-windows-settings.ps1'].includes(path)) return false;
    if (path.startsWith('apps/windows/') || ['global.json', '.github/workflows/ci.yml', 'scripts/build-windows.ps1', 'scripts/test-windows-native.ps1'].includes(path)) return true;
    if (['.github/workflows/live-playback.yml', '.github/workflows/windows-fixtures.yml'].includes(path)) return false;
    if (/^(docs\/|mockups\/|tests\/)/.test(path) || ['README.md', 'AGENTS.md', 'THIRD-PARTY-NOTICES.md', '.gitignore', 'package.json', 'package-lock.json', 'scripts/release-tools.mjs', 'scripts/release-changelog.mjs', 'scripts/select-windows.mjs', 'scripts/current-downloads.mjs', 'scripts/publish-release.mjs', 'scripts/publication.mjs', 'scripts/download-table.mjs'].includes(path)) return false;
    return true;
  });
}
export function validateManifest(manifest, {requireVersionedInstaller = false, requireCurrentInstaller = false} = {}) {
  const m = manifest;
  if (m?.schemaVersion !== 1 || m.platform !== 'windows' || m.packageId !== 'YourTubeWindows' || m.channel !== 'win-x64' || !/^0\.1\.[1-9]\d{0,4}$/.test(m.version) || Number(m.version.split('.')[2]) > 65534 || m.tag !== `v${m.version}` || !/^[a-f0-9]{40}$/.test(m.sourceSha)) throw new Error('Invalid Windows publication identity');
  const name = m.installer?.name;
  const current = name === `Tuber-windows-x64-${m.version}.exe`;
  const legacySetup = 'YourTubeWindows-win-x64-Setup.exe';
  const packageName = `YourTubeWindows-${m.version}-win-x64-full.nupkg`;
  if (requireCurrentInstaller && !current) throw new Error('Invalid or missing versioned Windows installer');
  const required = [...(current ? [] : [legacySetup]), packageName, 'releases.win-x64.json'];
  if (!Array.isArray(m.assets) || m.assets.length !== required.length || !required.every(name => m.assets.filter(a => a.name === name && /^[a-f0-9]{64}$/.test(a.sha256)).length === 1)) throw new Error('Incomplete Windows publication inventory');
  if (current) {
    if (!/^[a-f0-9]{64}$/.test(m.installer.sha256)) throw new Error('Invalid or missing versioned Windows installer');
    if (Object.hasOwn(m, 'fullPackage')) throw new Error('Unexpected Windows package alias');
  } else if (requireVersionedInstaller || Object.hasOwn(m, 'installer')) {
    const alias = m.assets.find(a => a.name === legacySetup);
    const branded = name === `Tuber-${m.version}-win-x64-Setup.exe`;
    if ((!branded && name !== `YourTubeWindows-${m.version}-win-x64-Setup.exe`) || m.installer.sha256 !== alias.sha256) throw new Error('Invalid or missing versioned Windows installer');
    if (branded !== Object.hasOwn(m, 'fullPackage') || branded &&
        (m.fullPackage?.name !== `Tuber-${m.version}-win-x64-full.nupkg` || m.fullPackage.sha256 !== m.assets.find(a => a.name === packageName).sha256)) {
      throw new Error('Invalid or missing branded Windows package alias');
    }
  } else if (Object.hasOwn(m, 'fullPackage')) {
    throw new Error('Windows package alias requires the branded installer');
  }
  return m;
}
export function releaseAssets(manifest) {
  return [...manifest.assets, ...[manifest.installer, manifest.fullPackage].filter(Boolean)];
}
// Shared releases can also carry Android payloads and the shared release index.
export function unexpectedWindowsAsset(names, expected) {
  const windowsPayload = /^(?:(?:Tuber|YourTubeWindows)-[^/]*\.(?:exe|nupkg)|releases\.win-x64\.json|yourtube-windows\.json)(?:\.sha256)?$/i;
  const allowed = new Set([manifestName, ...expected]);
  return names.find(name => windowsPayload.test(name) && !allowed.has(name));
}
export function sha256(bytes) { return createHash('sha256').update(bytes).digest('hex'); }
export const repository = 'everyonesoftware/tuber';
const previousRepository = 'everyonesoftware/yourtube';
export function publishedAssetUrl(url, tag, name) {
  return [repository, previousRepository].some(repo => url === `https://github.com/${repo}/releases/download/${tag}/${name}`);
}
export function verifyPublishedInventory(manifest, release) {
  const assets = releaseAssets(manifest);
  const unexpected = unexpectedWindowsAsset(release.assets.map(a => a.name), assets.flatMap(({name}) => [name, name + '.sha256']));
  if (unexpected) throw new Error(`Unexpected published Windows asset: ${unexpected}`);
  for(const item of assets) {
    for(const name of [item.name,item.name+'.sha256']) {
      const matching=release.assets.filter(a=>a.name===name);
      if(matching.length!==1 || !publishedAssetUrl(matching[0].browser_download_url,manifest.tag,name) || matching[0].size<=0) throw new Error('Missing/ambiguous published asset or checksum');
      if(name===item.name && matching[0].digest!==`sha256:${item.sha256}`) throw new Error('Missing or mismatched published asset digest');
    }
  }
  return true;
}
