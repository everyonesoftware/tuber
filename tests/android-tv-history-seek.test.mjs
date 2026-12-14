import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import test from 'node:test';

const native = (name) => readFileSync(new URL(`../apps/android-tv/src/main/java/com/everyonesoftware/yourtube/${name}.java`, import.meta.url), 'utf8');

test('TV History authorization captured before account work cannot revive after the Settings writer retires it', () => {
    const policy = native('TvHistoryPolicy');
    const reporter = native('TvNativeHistory');
    const settings = readFileSync(new URL('../apps/android-tv/src/main/java/com/everyonesoftware/tuber/tv/LivingRoomActivity.java', import.meta.url), 'utf8');
    assert.match(settings, /historyToggle\.setOnCheckedChangeListener\s*\([^\n]*\n\s*if \(!historyPolicy\.setRequested\(checked\)\)/);
    assert.match(policy, /setRequested\(boolean requested\)[\s\S]*?if \(!requested\) generation = new Object\(\);[\s\S]*?\.commit\(\)/);
    assert.match(reporter, /var consent = policy\.capture\(\);\s*TvAccounts\.WORKER\.execute/);
    assert.match(reporter, /\(\) -> !retired && consent\.getAsBoolean\(\) && admitted\.isCurrent\(\)/);
});

test('TV History checkpoints Pause and foreground exit without retiring the reporter on Stop', () => {
    const activity = native('TvPlaybackActivity');
    const reporting = native('TvNativeHistory');
    assert.match(activity, /if \(attempt == owner && !playWhenReady && historyReporting != null\) historyReporting\.checkpoint\(\)/);
    assert.match(reporting, /void foreground\(boolean foreground\)[\s\S]*?if \(!foreground\) checkpoint\(\);/);
    assert.doesNotMatch(activity.match(/void onStop\(\) \{[\s\S]*?super\.onStop\(\);/)[0], /historyReporting\.retire\(/);
});

test('TV History opens the seek gate at the current ExoPlayer native start and samples only after confirmation', () => {
    const activity = native('TvPlaybackActivity');
    const reporting = native('TvNativeHistory');
    // Use the native ingress (also receives Media3 controls and SponsorBlock), not only chapter and startup commands.
    assert.match(activity, /void onSeekStarted\([^)]*\)\s*\{\s*if \(attempt == owner\) historyReporting\.seekStarted\(next\)/);
    assert.match(activity, /historyReporting\.positionDiscontinuity\(next, reason\)/);
    assert.match(reporting, /void seekStarted\(Player source\)\s*\{\s*if \(source != player\) return;\s*seekPending = true;/);
    // A generic discontinuity, pause, or elapsed time must not confirm a missing seek.
    assert.match(reporting, /if \(reason == Player\.DISCONTINUITY_REASON_SEEK\) seekPending = false;/);
    assert.match(reporting, /if \(!seekPending && player\.isPlaying\(\) && player\.getPlaybackState\(\) == Player\.STATE_READY\)/);
});
