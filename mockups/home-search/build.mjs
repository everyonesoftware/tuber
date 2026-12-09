import { createServer } from 'node:http';
import { readFile, writeFile } from 'node:fs/promises';
import { videos } from '../search-study/reference.mjs';

const here = name => new URL(name, import.meta.url);
const dataUrl = async (asset, type) => `data:${type};base64,${(await readFile(here(asset))).toString('base64')}`;
const shelves = [
  { title: 'Recommended', ids: [3, 2, 1, 0, 4] },
  { title: 'Gaming', ids: [23, 6, 9] },
  { title: 'More videos', ids: [24, 25, 18, 20] },
];
const fixture = {
  mark: await dataUrl('../../apps/android/app/src/main/res/drawable-nodpi/tuber_root_cellar.png', 'image/png'),
  shelves,
  videos: Object.fromEntries(await Promise.all(shelves.flatMap(shelf => shelf.ids).map(async id =>
    [id, { ...videos[id], image: await dataUrl(`../search-study/art/${id}.jpg`, 'image/jpeg') }]
  ))),
};
const portable = here('./Tuber-Home-Search.html');
const placeholder = '/* FIXTURE */ null';
const template = await readFile(here('./study.html'), 'utf8');
if (!template.includes(placeholder)) throw new Error('Missing fixture placeholder');
await writeFile(portable, template.replace(placeholder, () => JSON.stringify(fixture).replaceAll('<', '\\u003c')));
console.log(`Built ${portable.pathname}`);

if (process.argv.includes('--serve')) {
  const host = '127.0.0.1';
  const route = '/tuber-home-search';
  const server = createServer(async (req, res) => {
    if (!['GET', 'HEAD'].includes(req.method) || req.url !== route) { res.writeHead(404).end(); return; }
    try {
      const body = await readFile(portable);
      res.writeHead(200, { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' });
      res.end(req.method === 'HEAD' ? undefined : body);
    } catch { res.writeHead(500).end(); }
  });
  server.listen(0, host, () => console.log(`http://${host}:${server.address().port}${route}`));
}
