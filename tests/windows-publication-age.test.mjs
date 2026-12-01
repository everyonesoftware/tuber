import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

const library = readFileSync(new URL('../apps/windows/YourTube.App/LibraryView.cs', import.meta.url), 'utf8');
const home = readFileSync(new URL('../apps/windows/YourTube.App/HomeView.cs', import.meta.url), 'utf8');
const renderer = library.split('private void BindLibraryCard(')[1].split('private async Task LoadLibraryImageAsync(')[0];

test('Home shelves and library cards share the inline publication age and exact-date tooltip', () => {
  assert.match(home, /=> BindLibraryCard\(feed, button, card, video, caption\)/);
  assert.match(library, /BindLibraryCard\(feed, container, host, video\)/);
  assert.match(renderer, /video\.PublishedAge/);
  assert.match(renderer, /video\.PublishedDate/);
  assert.match(renderer, /ToolTipService\.SetToolTip\(ageLabel,/);
  assert.match(renderer, /labels\.Children\.Add\(metadata\)/);
  assert.match(renderer, /var description = [^\n]+publication/);
});

test('History enriches missing ages in the shared card without replacing the bound video', () => {
  assert.match(renderer, /BrowseView\.History/);
  assert.match(renderer, /historyPublicationDates\.LoadAsync\(video\.VideoId, request\.Token\)/);
  assert.match(renderer, /ReferenceEquals\(identity, controller\?\.SelectedAccount\)/);
  assert.match(renderer, /ReferenceEquals\(request, current\.Request\)/);
  assert.match(renderer, /SetPublication\(HistoryPublicationDates\.FormatAge\(/);
  assert.doesNotMatch(renderer, /video with|ItemsSource\s*=/);
});

test('Subscription cards can format a supplied date without a public metadata lookup', () => {
  assert.match(renderer, /SetPublication\(video\.PublishedAge \?\? \(video\.PublishedDate is \{ \} date \? HistoryPublicationDates\.FormatAge\(date, today\) : null\), video\.PublishedDate\)/);
  assert.match(renderer, /var identity = shelfCaptionHeight is null && controller\?\.View == BrowseView\.History/);
  assert.match(renderer, /var publication = identity is not null && video\.PublishedAge is null && video\.PublishedDate is null/);
});
