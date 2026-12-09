const tv = document.querySelector('#tv');
const stage = document.querySelector('#stage');
const full = document.querySelector('#fullscreen');
const exitFull = document.querySelector('#exit-fullscreen');
const videos = [
  ['The quiet side of Japan','Frame by Frame','18:42'],
  ['A desk that makes room for ideas','Everyday Objects','12:08'],
  ['Into the mountains','Field Notes','24:16'],
  ['The camera I take everywhere','Still Life','14:32'],
  ['A better morning ritual','Slow Sunday','9:54'],
  ['A night under a million stars','Beyond Earth','21:07'],
  ['The architecture of everyday spaces','Form & Function','16:25'],
  ['A forest walk with no destination','Field Notes','32:10'],
  ['Records I come back to','Side A','17:39'],
];
const recommended = [0,1,2,3];
const updates = [4,5,7,8];
const history = [2,6,8,0];
const paths = {
  Home:'<path d="m3 10 9-7 9 7v10h-7v-7h-4v7H3z"/>',
  Search:'<circle cx="10" cy="10" r="6"/><path d="m15 15 6 6"/>',
  Subscriptions:'<rect x="3" y="7" width="18" height="14" rx="2"/><path d="M8 3h8m-6 8 5 3-5 3z"/>',
  History:'<path d="M3 11a9 9 0 1 1 2 7M3 4v7h7m2-4v6l4 2"/>',
  Settings:'<circle cx="12" cy="12" r="3"/><path d="m9 3-1 3-3 1-2 5 2 5 3 1 1 3h6l1-3 3-1 2-5-2-5-3-1-1-3z"/>',
  Play:'<path d="m8 4 12 8-12 8z"/>', Back:'<path d="m15 4-8 8 8 8"/>',
};
const icon = (name) => `<svg class="icon" viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.7" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true">${paths[name]}</svg>`;
const safe = (value) => value.replaceAll('&','&amp;').replaceAll('<','&lt;').replaceAll('>','&gt;');
const action = (id, text, style = '') => `<button data-id="${id}" class="action ${style}">${text}</button>`;
const art = (index, cls) => `<img class="${cls}" src="${ART[index]}" alt="">`;
const title = (label, kicker = 'YOUR VIDEOS') => `<p class="eyebrow">${kicker}</p><h2 class="page-title">${label}</h2>`;
const tile = (i) => {
  const [name, channel, duration] = videos[i];
  return `<button class="tile" data-id="video-${i}"><span class="picture">${art(i, '')}<span class="duration">${duration}</span></span><b>${name}</b><small>${channel}</small></button>`;
};
const shelf = (name, ids) => `<section class="shelf"><h3>${name}</h3><div class="tiles">${ids.map(tile).join('')}</div></section>`;
const destinations = ['Home','Search','Subscriptions','History'];
const nav = () => `<nav class="navigation" aria-label="Tuber destinations">${destinations.map(n => `<button data-id="nav-${n}"${n === route ? ' aria-current="page"' : ''}>${icon(n)}${n}</button>`).join('')}</nav>`;
const channels = [['All', updates],['Slow Sunday',[4]],['Beyond Earth',[5]],['Field Notes',[7]],['Side A',[8]]];
let layout = 'rail', route = 'Home', channel = 0, query = '', draft = '', editing = false;
let player = null, returnTo = null, settingsFrom = null;

function home() {
  if (layout === 'hero') return `<header class="hero-head">${title(videos[0][0], 'RECOMMENDED FOR YOU')}<p class="subtitle">${videos[0][1]} · ${videos[0][2]}</p>${action('spotlight', `${icon('Play')} Watch`, 'primary')}</header>${shelf('More recommendations', recommended.slice(1).concat(6))}${shelf('From your subscriptions', updates)}`;
  if (layout === 'grid') return `${title('Home', 'BROWSE')}<div class="tiles">${[...recommended, ...updates, 6].map(tile).join('')}</div>`;
  return `${title('Home', 'BROWSE')}${shelf('Recommended', recommended)}${shelf('From your subscriptions', updates)}`;
}
function search() {
  const results = videos.map((_, i) => i).filter(i => videos[i].slice(0,2).join(' ').toUpperCase().includes(query.trim()));
  return title('Search YouTube', 'PUBLIC VIDEOS') + (editing ? `<div class="keyboard-wrap"><p class="draft" aria-live="polite">${safe(draft || 'Type with the remote')}</p><div class="keys">${[...'ABCDEFGHIJKLMNOPQRSTUVWXYZ0123456789'].map(key => `<button class="key" data-id="key-${key}">${key}</button>`).join('')}</div><div class="actions">${action('space','Space')}${action('erase','Delete')}${action('clear','Clear')}${action('submit','Search','primary')}</div></div>` : `${action('edit', query ? safe(query) : 'Enter a title, topic, or channel', 'query')}${query ? (results.length ? shelf('Results', results) : '<p class="subtitle">No matching sample videos.</p>') : ''}`);
}
function content() {
  if (route === 'Home') return home();
  if (route === 'Search') return search();
  if (route === 'History') return `${title('History', 'SAMPLE ACCOUNT')}${shelf('Recently watched', history)}`;
  if (route === 'Subscriptions') return `${title('Subscriptions', 'SAMPLE ACCOUNT')}<div class="chips" aria-label="Filter by channel">${channels.map(([name], i) => `<button class="chip" data-id="channel-${i}" aria-pressed="${i === channel}">${name}</button>`).join('')}</div>${shelf('Latest uploads', channels[channel][1])}`;
  return `${title('Settings', 'TUBER ON THIS TV')}<div class="panels"><section class="panel"><h3>Account</h3><p>Sample viewer · No YouTube account connected</p></section><section class="panel"><h3>Appearance</h3><p>Root Cellar</p></section><div>${action('settings-back', `${icon('Back')} Back`)}</div></div>`;
}
function clock(seconds) { return `${Math.floor(seconds / 60)}:${String(seconds % 60).padStart(2,'0')}`; }
function playback() {
  const [name, channelName, duration] = videos[player.index];
  return `${art(player.index, 'player-art')}<div class="player-shade"></div><div class="player-top">${action('player-back', `${icon('Back')} Back`)}<div><h2>${name}</h2><p>${channelName}</p></div></div><span class="sim">SIMULATED PLAYBACK</span><div class="transport"><div class="meter" aria-hidden="true"><i></i></div><span class="time"></span><div class="actions">${action('rewind', '−10 sec')}${action('toggle', player.running ? 'Pause' : 'Play', 'primary')}${action('forward', '+10 sec')}</div></div>`;
}
function updateClock() {
  if (!player) return;
  tv.querySelector('.meter i').style.width = `${100 * player.seconds / player.total}%`;
  tv.querySelector('.time').textContent = `${clock(player.seconds)} / ${videos[player.index][2]}`;
}
function control(id) { return [...tv.querySelectorAll('button')].find(el => el.dataset.id === id); }
function focusControl(id) {
  const target = control(id);
  if (!target) { tv.focus({preventScroll:true}); return; }
  target.focus({preventScroll:true});
  const pane = target.closest('.pane');
  if (!pane) return;
  const bounds = pane.getBoundingClientRect(), rect = target.getBoundingClientRect(), scale = bounds.width / pane.offsetWidth;
  if (rect.bottom > bounds.bottom - 11 * scale) pane.scrollTop += (rect.bottom - bounds.bottom) / scale + 14;
  else if (rect.top < bounds.top + 11 * scale) pane.scrollTop += (rect.top - bounds.top) / scale - 14;
}
function draw(focusId, scroll = 0) {
  const hero = !player && layout === 'hero' && route === 'Home';
  tv.className = player ? 'player' : layout;
  tv.dataset.route = player ? 'Player' : route;
  tv.innerHTML = player ? playback() : `${hero ? `${art(0,'hero-art')}<div class="hero-shade"></div>` : ''}<header class="top"><div class="brand"><img src="${LOGO}" alt="">Tuber</div>${layout === 'rail' ? '' : nav()}<button class="settings" data-id="settings" aria-label="Settings">${icon('Settings')}</button></header>${layout === 'rail' ? `${nav()}<span class="rail-rule" aria-hidden="true"></span><div class="rail-note"><span class="avatar" aria-hidden="true">V</span>Sample viewer</div>` : ''}<div class="pane">${content()}</div>`;
  if (player) updateClock();
  else tv.querySelector('.pane').scrollTop = scroll;
  if (focusId) focusControl(focusId);
}
function initial() { return layout === 'hero' ? 'spotlight' : 'video-0'; }
function go(next) {
  if (next === 'Settings' && route !== 'Settings') settingsFrom = route;
  route = next; editing = false;
  draw(({Home:initial(), Search:'edit', Subscriptions:`channel-${channel}`, History:`video-${history[0]}`, Settings:'settings-back'})[next]);
}
function back() {
  if (player) {
    player = null;
    draw(returnTo.id, returnTo.scroll);
    return;
  }
  if (editing) { editing = false; draw('edit'); return; }
  if (route === 'Settings') { route = settingsFrom || 'Home'; draw('settings'); return; }
  if (route !== 'Home') { go('Home'); return; }
  focusControl('nav-Home');
}
function activate(id) {
  if (id.startsWith('nav-')) return go(id.slice(4));
  if (id === 'settings') return go('Settings');
  if (id === 'settings-back' || id === 'player-back') return back();
  if (id === 'spotlight' || id.startsWith('video-')) {
    const index = id === 'spotlight' ? 0 : Number(id.slice(6));
    const [minutes, seconds] = videos[index][2].split(':').map(Number);
    player = {index, seconds:0, total:60 * minutes + seconds, running:true};
    returnTo = {id, scroll:tv.querySelector('.pane').scrollTop};
    return draw('toggle');
  }
  if (player) {
    if (id === 'toggle') {
      if (player.seconds === player.total) player.seconds = 0;
      player.running = !player.running;
      control('toggle').textContent = player.running ? 'Pause' : 'Play';
    }
    if (id === 'forward') player.seconds = Math.min(player.total, player.seconds + 10);
    if (id === 'rewind') player.seconds = Math.max(0, player.seconds - 10);
    tick(false);
    return;
  }
  if (id.startsWith('channel-')) { channel = Number(id.slice(8)); return draw(id); }
  if (id === 'edit') { draft = query; editing = true; return draw('key-A'); }
  if (id === 'submit') { query = draft; editing = false; return draw('edit'); }
  if (id === 'clear') draft = '';
  else if (id === 'erase') draft = draft.slice(0, -1);
  else if (id === 'space' || id.startsWith('key-')) draft = (draft + (id === 'space' ? ' ' : id.slice(4))).slice(0, 42);
  if (editing) tv.querySelector('.draft').textContent = draft || 'Type with the remote';
}
function tick(advance) {
  if (!player) return;
  if (advance && player.running) player.seconds++;
  if (player.seconds === player.total && player.running) { player.running = false; control('toggle').textContent = 'Play'; }
  updateClock();
}
function move(key) {
  const current = document.activeElement;
  if (current === tv) { focusControl(route === 'Home' ? initial() : `nav-${route}`); return; }
  const center = (button) => { const r = button.getBoundingClientRect(); return [r.x + r.width / 2, r.y + r.height / 2]; };
  const [x,y] = center(current);
  const vertical = key === 'ArrowDown' || key === 'ArrowUp';
  const sign = key === 'ArrowLeft' || key === 'ArrowUp' ? -1 : 1;
  const inNav = current.closest('nav');
  if (layout === 'rail' && !editing && key === 'ArrowLeft' && !inNav && current.closest('.pane') && current === current.parentElement.querySelector('button')) {
    return focusControl(route === 'Settings' ? 'settings' : `nav-${route}`);
  }
  if (editing && current.closest('.keyboard-wrap') && !current.closest('.keys') && key === 'ArrowUp') {
    const col = ['space','erase','clear','submit'].indexOf(current.dataset.id);
    if (col >= 0) return focusControl(`key-${'123456789'[col]}`);
  }
  const options = [...tv.querySelectorAll(editing ? '.keyboard-wrap button' : 'button')].filter(b => b !== current);
  const ranked = options.map(b => {
    const [bx,by] = center(b);
    const primary = sign * (vertical ? by-y : bx-x);
    const cross = Math.abs(vertical ? bx-x : by-y);
    const navPenalty = layout === 'rail' && vertical && Boolean(inNav) !== Boolean(b.closest('nav')) ? 1000 : 0;
    return {b, primary, score:primary + 3 * cross + navPenalty};
  }).filter(({primary,score}) => primary > 2 && score < 1000).sort((a,b) => a.score-b.score);
  if (ranked[0]) focusControl(ranked[0].b.dataset.id);
}
tv.addEventListener('click', event => {
  const target = event.target.closest('[data-id]');
  if (target) { focusControl(target.dataset.id); activate(target.dataset.id); }
});
tv.addEventListener('keydown', event => {
  if (['ArrowLeft','ArrowRight','ArrowUp','ArrowDown'].includes(event.key)) {
    event.preventDefault(); move(event.key);
  } else if (['Escape','Backspace','BrowserBack'].includes(event.key)) {
    event.preventDefault(); back();
  }
});
document.querySelector('.chooser').addEventListener('click', event => {
  const button = event.target.closest('[data-layout]');
  if (!button) return;
  layout = button.dataset.layout;
  document.querySelectorAll('[data-layout]').forEach(el => el.setAttribute('aria-pressed', String(el === button)));
  player = null; editing = false; route = 'Home'; draw(initial());
});
function resize() { tv.style.setProperty('--scale', Math.min(stage.clientWidth / 1280, stage.clientHeight / 720)); }
new ResizeObserver(resize).observe(stage);
full.addEventListener('click', async () => {
  try { await stage.requestFullscreen(); }
  catch { full.textContent = 'Full screen unavailable here'; }
});
exitFull.addEventListener('click', () => document.exitFullscreen());
document.addEventListener('fullscreenchange', () => {
  resize();
  exitFull.hidden = document.fullscreenElement !== stage;
  if (document.fullscreenElement === stage) focusControl(player ? 'toggle' : route === 'Home' ? initial() : `nav-${route}`);
  else full.focus({preventScroll:true});
});
draw(initial());
setInterval(() => tick(true), 1000);
