import { copyFileSync, lstatSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { buildChangelog, checkpointPublications } from './release-changelog.mjs';
import { discoverWindows, windowsPublications, windowsReleaseCandidates } from './publication.mjs';
import { manifestName, maxManifestBytes, releaseAssets, sha256, unexpectedWindowsAsset, validateManifest } from './release-tools.mjs';

const [first,second,version,sourceSha,tag] = process.argv.slice(2);
const enrich = first === '--enrich';
const input = enrich ? second : first;
if (!input || !second || (!enrich && tag !== `v${version}`)) throw new Error('Invalid Windows release preparation arguments');
function read(name, limit) {
  const path = join(input,name);
  const stat = lstatSync(path);
  if (!stat.isFile() || !stat.size || stat.size > limit) throw new Error(`Invalid Windows staged file: ${name}`);
  return readFileSync(path);
}
const manifest = validateManifest(JSON.parse(read(manifestName,maxManifestBytes)),{requireCurrentInstaller:true});
if (manifest.version !== version || manifest.sourceSha !== sourceSha) throw new Error('Windows release source or version mismatch');
const files = [];
for (const {name,sha256:digest} of releaseAssets(manifest)) {
  if (sha256(read(name,1024*1024*1024)) !== digest || read(`${name}.sha256`,1024).toString('utf8').trim() !== `${digest}  ${name}`) {
    throw new Error(`Windows artifact or sidecar digest mismatch: ${name}`);
  }
  files.push(name,`${name}.sha256`);
}
const unexpected = unexpectedWindowsAsset(readdirSync(input),files);
if (unexpected) throw new Error(`Unexpected Windows staged asset: ${unexpected}`);
if (enrich) {
  if (Object.hasOwn(manifest,'changelog')) throw new Error('Expected the original Windows package manifest');
  function timed(label,run) {
    const start=performance.now();
    try { return run(); }
    finally { console.log(`Windows release: ${label} (${Math.round(performance.now()-start)} ms)`); }
  }
  const candidates=timed('list publications',windowsReleaseCandidates);
  // Only use embedded assets to check coverage, never as verification of the
  // checkpoint itself. If a listing looks incomplete, use paginated readback.
  const tags=candidates.every(({assets})=>Array.isArray(assets) && assets.length<30)
    ? candidates.filter(({assets})=>assets.some(({name})=>name===manifestName)).map(({tag_name})=>tag_name) : [];
  const previous=tags.length ? timed('verify newest Windows publication',()=>discoverWindows(candidates)) : null;
  const checkpoint=previous && timed('validate changelog checkpoint',()=>checkpointPublications({manifest:previous.manifest,tags}));
  const head={version,sha:sourceSha};
  let changelog;
  if (checkpoint) {
    try { changelog=timed('append new changelog segment',()=>buildChangelog({head,publications:[],checkpoint})); }
    catch { console.log('Windows release: checkpoint did not join the offered history'); }
  }
  if (!changelog) {
    const publications=timed('verify historical Windows publications',()=>Array.from(windowsPublications(candidates),({manifest:m})=>({version:m.version,sha:m.sourceSha})));
    changelog=timed('reconstruct cumulative changelog',()=>buildChangelog({head,publications}));
  }
  const bytes = Buffer.from(JSON.stringify({...manifest,changelog})+'\n');
  if (bytes.length > maxManifestBytes) throw new Error('Complete Windows manifest exceeds 1 MiB');
  writeFileSync(join(input,manifestName),bytes);
} else {
  const notes = manifest.changelog;
  if (notes?.schema !== 1 || notes.platform !== 'windows' || notes.head?.version !== version || notes.head?.sha !== sourceSha) {
    throw new Error('Windows in-app changelog evidence is missing');
  }
  for (const name of [...files,manifestName]) copyFileSync(join(input,name),join(second,name));
  const download = manifest.installer.name;
  console.log(JSON.stringify({download,checksum:`${download}.sha256`}));
}
