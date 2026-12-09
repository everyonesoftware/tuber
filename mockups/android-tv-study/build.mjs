import { readFile, writeFile } from 'node:fs/promises';
import { pathToFileURL } from 'node:url';
import { resolve } from 'node:path';

const load = (path) => readFile(new URL(path, import.meta.url));
const data = async (mime, path) => `data:image/${mime};base64,${(await load(path)).toString('base64')}`;
const [markup, css, js, logo, art] = await Promise.all([
  load('study.html'), load('study.css'), load('study.js'),
  data('png', '../../apps/android/app/src/main/res/drawable-nodpi/tuber_root_cellar.png'),
  Promise.all(Array.from({length: 9}, (_, index) => data('jpeg', `../thumb-${index}.jpg`))),
]);
const output = pathToFileURL(resolve(process.argv[2] ?? 'Tuber Android TV.html'));
await writeFile(output, markup.toString().replaceAll('{{LOGO}}', () => logo)
  .replace('{{ART}}', () => JSON.stringify(art)).replace('/* STUDY_CSS */', () => css.toString())
  .replace('/* STUDY_JS */', () => js.toString()));
console.log(output.href);
