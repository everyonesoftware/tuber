import { readFileSync } from 'node:fs';
import assert from 'node:assert/strict';
import test from 'node:test';

const panel = readFileSync(new URL('./src/main/java/com/everyonesoftware/yourtube/TvVideoFeedPanel.java', import.meta.url), 'utf8');

test('Subscriptions mounts a direct channel column and three video tiles per row', () => {
    assert.match(panel, /SUBSCRIPTION_COLUMNS\s*=\s*3\b/);
    assert.match(panel, /subscriptionBody\.addView\(channelColumn,[\s\S]*?subscriptionBody\.addView\(scrollPane\(rows\),/);
    assert.match(panel, /addChannelChoice\(current, null\)/);
    assert.match(panel, /chooseFilter\(current, channel\)/);
});

test('TV video cards are one playback target and move directly between adjacent tiles', () => {
    assert.doesNotMatch(panel, /tv_channel_more|tv_channel_options_for|channelOptions\(/);
    assert.match(panel, /TvPlaybackActivity\.open\(host, video\)/);
    assert.match(panel, /card\.setNextFocusRightId\(col \+ 1 < SUBSCRIPTION_COLUMNS && i \+ 1 < cards\.size\(\)\s*\? cards\.get\(i \+ 1\)\.action\(\)\.getId\(\)/);
});

test('TV browse surfaces share a duration badge on the thumbnail', () => {
    const read = name => readFileSync(new URL(`./src/main/java/com/everyonesoftware/yourtube/${name}.java`, import.meta.url), 'utf8');
    for (const source of [panel, read('TvHomePanel'), read('TvSearchPanel')]) assert.match(source, /new TvVideoCard\(/);
    assert.match(read('TvVideoCard'), /TvVideoThumbnail\.create\(host, thumbnails, video\)/);
    const thumbnail = read('TvVideoThumbnail');
    assert.match(thumbnail, /duration != null && !duration\.isBlank\(\)/);
    assert.match(thumbnail, /Gravity\.BOTTOM \| Gravity\.END/);
});
