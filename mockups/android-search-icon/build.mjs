import { readFile, writeFile } from 'node:fs/promises';
import { videos } from '../search-study/reference.mjs';

const here = name => new URL(name, import.meta.url);
const data = async (path, type) => `data:${type};base64,${(await readFile(here(path))).toString('base64')}`;
const shelves = [
  { title: 'Recommended', ids: [3, 1, 2, 0] },
  { title: 'Gaming', ids: [23, 6, 9] },
  { title: 'More videos', ids: [24, 25, 18, 20] },
];
const history = [[1,'65%'],[2,''],[24,'38%'],[3,''],[6,'19%'],[19,''],[25,''],[20,'']];
const catalog = [...new Set([...shelves.flatMap(shelf => shelf.ids),19,14,21])];
const ids = [...new Set([...catalog,...history.map(([id]) => id)])];
const fixture = {
  shelves, history, catalog,
  mark: await data('../../apps/android/app/src/main/res/drawable-nodpi/tuber_root_cellar.png','image/png'),
  videos: Object.fromEntries(await Promise.all(ids.map(async id => [id, {
    ...videos[id], image: await data(`../search-study/art/${id}.jpg`,'image/jpeg'),
  }]))),
};
const placeholder = '/* FIXTURE */ null';
const view = await readFile(here('study.html'),'utf8');
if (!view.includes(placeholder)) throw new Error('Missing fixture placeholder');
const target = process.argv[2] ?? here('Tuber-Android-Search.html');
await writeFile(target,view.replace(placeholder,() => JSON.stringify(fixture).replaceAll('<','\\u003c')));
console.log(`Wrote ${target}`);
