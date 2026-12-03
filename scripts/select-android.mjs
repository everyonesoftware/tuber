import { execFileSync } from 'node:child_process';
import { appendFileSync } from 'node:fs';
import { selectsAndroid } from './release-tools.mjs';
import { discoverAndroidDownload, repository } from './publication.mjs';

function findBaseline() {
  if (process.env.GITHUB_REPOSITORY !== repository) return null;
  const publication = discoverAndroidDownload({verifySource:true});
  if (!publication) return null;
  execFileSync('git', ['merge-base', '--is-ancestor', publication.sourceSha, 'HEAD'], {stdio: 'ignore'});
  return publication.sourceSha;
}

let baseline = null;
try { baseline = findBaseline(); }
catch { console.error('Android publication baseline unavailable; selecting a fresh build.'); }
const android = !baseline || selectsAndroid(execFileSync('git',
  ['diff', '--name-only', '-z', '--no-renames', baseline, 'HEAD'], {encoding: 'utf8'}).split('\0'));
console.log(JSON.stringify({android, baseline}));
if (process.env.GITHUB_OUTPUT) appendFileSync(process.env.GITHUB_OUTPUT, `android=${android}\n`);
