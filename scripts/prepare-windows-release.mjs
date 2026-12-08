import { copyFileSync, lstatSync, readdirSync, readFileSync, writeFileSync } from 'node:fs';
import { join } from 'node:path';
import { buildChangelog } from './release-changelog.mjs';
import { windowsPublications } from './publication.mjs';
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
  const publications = Array.from(windowsPublications(),({manifest:m})=>({version:m.version,sha:m.sourceSha}));
  const changelog = buildChangelog({head:{version,sha:sourceSha},publications});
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
