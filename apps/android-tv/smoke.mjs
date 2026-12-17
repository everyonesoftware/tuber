import assert from 'node:assert/strict';
import { execFileSync } from 'node:child_process';
import { setTimeout as delay } from 'node:timers/promises';

const [adb, serial] = process.argv.slice(2);
assert.ok(adb && /^emulator-\d+$/.test(serial ?? ''), 'Pass the adb path and a task-owned emulator serial.');
const run = (...args) => execFileSync(adb, ['-s', serial, ...args], {encoding:'utf8', timeout:18000}).trim();
const packageName = 'com.everyonesoftware.tuber.tv';
const activity = `${packageName}/.LivingRoomActivity`;
const dumpPath = '/data/local/tmp/tuber-tv-smoke.xml';
assert.match(run('emu','avd','name'), /^tuber-living-room-/);
assert.equal(run('shell','getprop','sys.boot_completed'), '1');
assert.equal(run('shell','cmd','package','query-activities','--brief','--components','-a',
  'android.intent.action.MAIN','-c','android.intent.category.LEANBACK_LAUNCHER','-p',packageName), activity);
run('shell','am','force-stop',packageName);
assert.match(run('shell','am','start','-W','-a','android.intent.action.MAIN','-c',
  'android.intent.category.LEANBACK_LAUNCHER','-n',activity), /Status: ok/);

async function screen(focused, ...visible) {
  let xml = '';
  for (let attempt = 0; attempt < 3; attempt++) {
    await delay(180);
    try {
      run('shell','uiautomator','dump',dumpPath);
      xml = run('shell','cat',dumpPath);
    } catch { continue; }
    if (xml.includes(`package="${packageName}"`)) break;
  }
  assert.ok(xml.includes(`package="${packageName}"`), 'Tuber TV must own the visible window');
  const nodes = xml.match(/<node\b[^>]*>/g) ?? [];
  assert.ok(nodes.some(node => node.includes('focused="true"') &&
    (node.includes(`content-desc="${focused}"`) || node.includes(`text="${focused}"`))),
  `Expected focused: ${focused}; actual: ${nodes.find(node => node.includes('focused="true"')) ?? 'none'}`);
  for (const label of visible) assert.ok(xml.includes(`text="${label}"`), `Expected visible: ${label}`);
  return nodes;
}
function cleanHome(nodes) {
  for (const label of ['Browse', 'Recommended', 'From your subscriptions', 'Open Search', 'View subscriptions']) {
    assert.ok(!nodes.some(node => node.includes(`text="${label}"`) ||
      node.includes(`content-desc="${label}"`)), `Unexpected signed-out Home control: ${label}`);
  }
  assert.equal(nodes.filter(node => node.includes('content-desc="Home"')).length, 1, 'Only the Home rail button should be named Home');
}
function cleanSearch(nodes) {
  assert.ok(nodes.some(node => node.includes('content-desc="Search videos"')), 'Search editor must be present');
  for (const label of ['Browse', 'Search YouTube', 'Submit search', 'Close search', 'Back to Home']) {
    assert.ok(!nodes.some(node => node.includes(`text="${label}"`) || node.includes(`content-desc="${label}"`)),
      `Unexpected Search control: ${label}`);
  }
}
async function waitForKeyboard(visible) {
  const deadline = Date.now() + 8000;
  do {
    if (/\bmInputShown=true\b/.test(run('shell','dumpsys','input_method')) === visible) return;
    await delay(180);
  } while (Date.now() < deadline);
  assert.fail(`Expected TV keyboard to be ${visible ? 'shown' : 'hidden'}`);
}
const key = name => run('shell','input','keyevent',`KEYCODE_${name}`);
const diagnosticsPath = '/sdcard/Download/Tuber/diagnostics/tuber-tv.txt';
const sharedLog = () => run('shell', `if test -f ${diagnosticsPath}; then cat ${diagnosticsPath}; fi`);
const logAbsent = () => run('shell', `if test ! -e ${diagnosticsPath}; then echo absent; fi`) === 'absent';
async function openDiagnostics() {
  for (let i = 0; i < 6; i++) key('DPAD_DOWN');
  await screen('Settings');
  key('DPAD_CENTER');
  key('DPAD_RIGHT'); await screen('Back to Home');
  key('DPAD_DOWN'); await screen('Check for updates');
  key('DPAD_DOWN'); await screen('Diagnostics');
  key('DPAD_CENTER');
  const nodes = await screen('Save logs for ADB');
  return nodes.find(node => node.includes('text="Save logs for ADB"') && node.includes('checkable="true"'));
}
async function logMatches(predicate, label) {
  for (let i = 0; i < 12; i++) {
    const current = sharedLog();
    if (predicate(current)) return current;
    await delay(200);
  }
  assert.fail(label);
}
try {
  const home = await screen('Home','Subscriptions','History');
  cleanHome(home);
  const wordmark = home.find(node => node.includes('text="Tuber"'));
  assert.ok(wordmark?.includes('focusable="false"'), 'Expanded rail must show a non-focusable Tuber label');
  const searchButtons = home.filter(node => node.includes('content-desc="Search"'));
  assert.equal(searchButtons.length, 1, 'Search must have one sidebar entry');
  const gear = home.find(node => node.includes('content-desc="Settings"'));
  const bounds = node => node.match(/bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"/).slice(1).map(Number);
  const homeButton = home.find(node => node.includes('content-desc="Home"'));
  const history = home.find(node => node.includes('content-desc="History"'));
  const [homeX, , , homeBottom] = bounds(homeButton);
  const [searchX, searchY] = bounds(searchButtons[0]);
  const [settingsX, settingsY] = bounds(gear);
  const [, , , historyBottom] = bounds(history);
  assert.ok(searchX === homeX && searchY >= homeBottom, 'Search must be below Home in the sidebar');
  assert.ok(settingsX === homeX && settingsY > historyBottom, 'Settings must be at the bottom of the sidebar');
  key('DPAD_UP'); await screen('Home');
  key('DPAD_DOWN'); await screen('Search');
  key('ENTER'); cleanSearch(await screen('Search'));
  key('DPAD_RIGHT');
  const searchScreen = await screen('Search videos');
  cleanSearch(searchScreen);
  assert.ok(!searchScreen.some(node => node.includes('text="Tuber"')), 'Collapsed rail must hide the Tuber label');
  key('BACK'); cleanHome(await screen('Search'));
  key('DPAD_DOWN'); await screen('Subscriptions');
  key('DPAD_CENTER');
  const subscriptions = await screen('Subscriptions', 'Connect YouTube in Settings to see your subscriptions.');
  assert.equal(subscriptions.filter(node => node.includes('text="Subscriptions"')).length, 1,
    'Only the expanded rail should show the Subscriptions label');
  for (const label of ['Browse', 'All Subscriptions', 'Latest uploads', 'Refresh Subscriptions', 'Subscribed Channels', 'Back to Home', 'Load more subscriptions']) {
    assert.ok(!subscriptions.some(node => node.includes(`text="${label}"`) || node.includes(`content-desc="${label}"`)),
      `Unexpected Subscriptions label: ${label}`);
  }
  key('BACK'); cleanHome(await screen('Subscriptions'));
  key('DPAD_DOWN'); key('DPAD_CENTER');
  const historyPage = await screen('History','Connect YouTube in Settings to see your watch history.');
  assert.equal(historyPage.filter(node => node.includes('text="History"')).length, 1,
    'Only the expanded rail should show the History label');
  for (const label of ['Browse', 'Recently watched', 'Refresh History', 'Back to Home']) {
    assert.ok(!historyPage.some(node => node.includes(`text="${label}"`) || node.includes(`content-desc="${label}"`)),
      `Unexpected History label: ${label}`);
  }
  key('DPAD_RIGHT'); await screen('History','Connect YouTube in Settings to see your watch history.');
  key('DPAD_UP'); await screen('Subscriptions');
  key('DPAD_UP'); await screen('Search');
  key('DPAD_CENTER'); cleanSearch(await screen('Search'));
  key('DPAD_RIGHT'); await screen('Search videos');
  key('DPAD_UP'); await screen('Search videos');
  key('DPAD_LEFT'); await screen('Search');
  key('DPAD_RIGHT'); await screen('Search videos');
  key('BACK'); await screen('Search','Connect YouTube in Settings to see your watch history.');
  key('BACK');
  const fromHistory = await screen('History');
  cleanHome(fromHistory);
  assert.ok(fromHistory.some(node => node.includes('content-desc="Home"') && node.includes('selected="true"')),
    'Remote Back from History must select Home');
  for (const [label, message] of [
    ['Likes', 'Connect YouTube in Settings to see your liked videos.'],
    ['Playlists', 'Connect YouTube in Settings to see your playlists.'],
  ]) {
    key('DPAD_DOWN'); await screen(label);
    key('DPAD_CENTER'); await screen(label, message);
    key('BACK'); cleanHome(await screen(label));
  }
  key('DPAD_DOWN'); await screen('Settings');
  key('DPAD_CENTER'); await screen('Settings','Appearance');
  key('DPAD_RIGHT'); await screen('Back to Home');
  key('DPAD_DOWN'); await screen('Check for updates');
  key('DPAD_UP'); await screen('Back to Home');
  key('DPAD_UP'); await screen('Connect YouTube');
  key('DPAD_CENTER'); await screen('Connect YouTube','Back');
  key('BACK'); await screen('Connect YouTube');
  key('DPAD_UP'); await screen('Update YouTube History');
  key('DPAD_UP'); await screen('SponsorBlock');
  key('DPAD_UP'); await screen('Ember Yam');
  // Scrolling to a radio button need not reveal its section heading.
  key('DPAD_UP'); await screen('Root Cellar');
  key('DPAD_DOWN'); await screen('Ember Yam');
  key('DPAD_DOWN'); await screen('SponsorBlock');
  key('DPAD_DOWN'); await screen('Update YouTube History');
  key('DPAD_DOWN'); await screen('Connect YouTube');
  key('DPAD_DOWN'); await screen('Back to Home');
  key('BACK'); cleanHome(await screen('Settings'));
  for (const label of ['Playlists', 'Likes', 'History', 'Subscriptions', 'Search']) {
    key('DPAD_UP'); await screen(label);
  }
  key('DPAD_CENTER'); cleanSearch(await screen('Search'));
  key('DPAD_RIGHT'); await screen('Search videos');
  key('DPAD_CENTER'); await waitForKeyboard(true);
  run('shell','input','text','fixture');
  // The TV input method owns D-pad keys while open. Back dismisses it first.
  key('BACK'); await waitForKeyboard(false);
  await screen('Search videos','fixture');
  key('DPAD_DOWN'); cleanSearch(await screen('Search videos','fixture'));
  key('BACK'); cleanHome(await screen('Search'));
  key('DPAD_UP'); await screen('Home');
  key('DPAD_RIGHT'); await screen('Home');
  console.log('Passed: Android TV launcher, simplified Home, destinations, signed-out account panel, D-pad and Back focus restoration.');
  if (Number(run('shell','getprop','ro.build.version.sdk')) >= 29) {
    assert.ok((await openDiagnostics())?.includes('checked="false"'), 'Shared logging must default off');
    assert.ok(logAbsent(), 'No shared log before consent');
    key('DPAD_CENTER');
    await logMatches(log => / INFO ANDROID_API \d+/.test(log), 'Enabling must create an ADB-readable timeline');
    key('BACK'); await screen('Diagnostics');
    key('BACK'); await screen('Settings');
    await logMatches(log => / INFO HOME\b/.test(log), 'The timeline must contain the real Home interaction');
    run('shell','am','force-stop',packageName);
    assert.match(sharedLog(), / INFO HOME\b/, 'The log must be readable while the app is stopped');
    assert.match(run('shell','am','start','-W','-n',activity), /Status: ok/);
    await screen('Home');
    assert.ok((await openDiagnostics())?.includes('checked="true"'), 'Consent must survive a cold launch');
    key('DPAD_DOWN'); await screen('CLEAR LOGS');
    key('DPAD_CENTER');
    await logMatches(logAbsent, 'Clear must remove the current file');
    key('DPAD_RIGHT'); await screen('OK');
    key('DPAD_CENTER'); await screen('Diagnostics');
    key('BACK'); await screen('Settings');
    await logMatches(log => / INFO HOME\b/.test(log) && / INFO ANDROID_API \d+/.test(log),
      'Logging must continue with metadata after Clear');
    key('DPAD_CENTER');
    key('DPAD_RIGHT'); await screen('Back to Home');
    key('DPAD_DOWN'); key('DPAD_DOWN'); await screen('Diagnostics');
    key('DPAD_CENTER'); await screen('Save logs for ADB');
    key('DPAD_CENTER');
    await logMatches(logAbsent, 'Turning logging off must remove the shared log');
    key('BACK'); await screen('Diagnostics');
    key('BACK'); await screen('Settings');
    assert.ok(logAbsent(), 'Navigation must not recreate a disabled log');
    run('shell','am','force-stop',packageName);
    assert.match(run('shell','am','start','-W','-n',activity), /Status: ok/);
    await screen('Home');
    assert.ok((await openDiagnostics())?.includes('checked="false"'), 'Opt-out must survive a cold launch');
    assert.ok(logAbsent(), 'A cold launch must not recreate a disabled log');
    key('BACK'); await screen('Diagnostics');
    console.log('Passed: ADB diagnostics opt-in, events, stopped-app readback, cold launch, clear, and opt-out.');
  }
} finally {
  run('shell','rm','-f',dumpPath);
}
