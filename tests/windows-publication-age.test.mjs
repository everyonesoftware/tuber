import assert from 'node:assert/strict';
import { readFileSync } from 'node:fs';
import { test } from 'node:test';

const library = readFileSync(new URL('../apps/windows/YourTube.App/LibraryView.cs', import.meta.url), 'utf8');
const home = readFileSync(new URL('../apps/windows/YourTube.App/HomeView.cs', import.meta.url), 'utf8');
const search = readFileSync(new URL('../apps/windows/YourTube.App/SearchView.cs', import.meta.url), 'utf8');
const main = readFileSync(new URL('../apps/windows/YourTube.App/MainWindow.cs', import.meta.url), 'utf8');
const shell = readFileSync(new URL('../apps/windows/YourTube.App/Shell.xaml', import.meta.url), 'utf8');
const renderer = library.split('private void BindLibraryCard(')[1].split('private async Task LoadLibraryImageAsync(')[0];

test('Home shelves and library cards share the inline publication age and exact-date tooltip', () => {
  assert.match(home, /=> BindLibraryCard\(feed, button, card, video, caption\)/);
  assert.match(library, /BindLibraryCard\(feed, container, host, video\)/);
  assert.match(renderer, /video\.PublishedAge/);
  assert.match(renderer, /video\.PublishedDate/);
  assert.match(renderer, /SetPublicationLabel\(ageLabel, label, date\)/);
  assert.match(library, /ToolTipService\.SetToolTip\(label, exact\)/);
  assert.match(renderer, /labels\.Children\.Add\(metadata\)/);
  assert.match(renderer, /var description = [^\n]+publication/);
});

test('Every realized video card fills missing ages, including Home shelves and search', () => {
  assert.match(search, /feed\.ContainerContentChanging \+= \(_, args\) => RenderLibraryCard\(feed, args\)/);
  assert.match(renderer, /var identity = controller\?\.SelectedAccount;/);
  assert.match(renderer, /var publication = identity is not null && age is null \? LoadPublicationAsync\(\)/);
  assert.match(renderer, /publicationDates\.LoadAsync\(video\.VideoId, request\.Token\)/);
  assert.match(renderer, /ReferenceEquals\(identity, controller\?\.SelectedAccount\)/);
  assert.match(renderer, /ReferenceEquals\(request, current\.Request\)/);
  assert.doesNotMatch(renderer, /video with|ItemsSource\s*=/);
});

test('Theater publication is independent of the replaceable channel byline and retired with selection', () => {
  assert.match(shell, /<\/Grid>\s*<TextBlock x:Name="PlayerPublication"[^>]+Visibility="Collapsed"/);
  assert.match(main, /BindPlayerPublication\(showTheater \? selected : null\)/);
  const player = library.split('private void BindPlayerPublication(')[1].split('private async Task LoadLibraryImageAsync(')[0];
  assert.match(player, /playerPublicationRequest\?\.Cancel\(\)/);
  assert.match(player, /publicationDates\.LoadAsync\(video\.VideoId, request\.Token\)/);
  assert.match(player, /ReferenceEquals\(playback\.Selected, video\)/);
});
