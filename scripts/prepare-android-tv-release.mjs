import { execFileSync } from 'node:child_process';
import { createHash } from 'node:crypto';
import { constants, closeSync, fstatSync, lstatSync, mkdtempSync, openSync, readdirSync, readSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { isDeepStrictEqual } from 'node:util';

const packageId = 'com.everyonesoftware.tuber.tv';
const signerSha256 = 'a33a5795b34a59d9c7df53f787c2c112508cd7c81d5be78392a9e6a247ab21ee';
const metadataName = 'build.android-tv.json';
const [input, target, version, sourceSha, tag, ...extra] = process.argv.slice(2);
const code = /^0\.1\.([1-9][0-9]{0,8})$/.exec(version ?? '')?.[1];
if (!input || !target || !code || !/^[a-f0-9]{40}$/.test(sourceSha ?? '') || tag !== `v${version}` || extra.length) {
  throw new Error('Invalid Android TV release preparation arguments');
}
const download = `Tuber-android-tv-${version}.apk`, checksum = `${download}.sha256`;
const options = {encoding:'utf8', timeout:60_000, env:{...process.env, LC_ALL:'C'}};
const git = (...args) => execFileSync('git', args, options).trim();
function requireExactCheckout() {
  if (git('rev-parse','--verify','HEAD') !== sourceSha || git('status','--porcelain','--untracked-files=all') !== '') {
    throw new Error('Android TV preparation requires the exact, clean release checkout');
  }
}
requireExactCheckout();
if (git('rev-parse','--is-shallow-repository') !== 'false' || git('rev-list','--count',sourceSha) !== code) {
  throw new Error('Android TV release version must match the full Git commit count');
}
const limits = new Map([[download, 256 * 1024 * 1024], [checksum, 1024], [metadataName, 4096]]);
const names = lstatSync(input).isDirectory() ? readdirSync(input) : [];
if (names.length !== limits.size || names.some(name => !limits.has(name))) {
  throw new Error(`Expected exactly the signed Android TV APK, checksum, and ${metadataName}`);
}
if (!lstatSync(target).isDirectory()) throw new Error('Android TV staging target must be a real directory');
const existing = new Set(readdirSync(target));
if (existing.has(download) || existing.has(checksum)) throw new Error('Android TV staging asset already exists');

function readAsset(name) {
  const path = join(input,name), original = lstatSync(path);
  if (!original.isFile() || original.nlink !== 1 || original.size < 1 || original.size > limits.get(name)) {
    throw new Error(`Invalid Android TV input file: ${name}`);
  }
  const fd = openSync(path, constants.O_RDONLY | (constants.O_NOFOLLOW ?? 0));
  try {
    const opened = fstatSync(fd);
    if (opened.ino !== original.ino || opened.dev !== original.dev || opened.size !== original.size) {
      throw new Error(`Android TV input changed during verification: ${name}`);
    }
    const bytes = Buffer.alloc(opened.size);
    // Bound the read even if a non-cooperating writer appends after fstat.
    for (let offset = 0; offset < bytes.length;) {
      const count = readSync(fd, bytes, offset, bytes.length - offset);
      if (!count) throw new Error(`Android TV input changed during verification: ${name}`);
      offset += count;
    }
    return bytes;
  } finally { closeSync(fd); }
}

const metadata = JSON.parse(readAsset(metadataName).toString('utf8'));
if (!isDeepStrictEqual(metadata, {platform:'android-tv',packageId,version,versionCode:Number(code),sourceSha,signed:true,signerSha256})) {
  throw new Error('Invalid signed Android TV build manifest identity');
}
const sidecar = readAsset(checksum), apk = readAsset(download);
const digest = createHash('sha256').update(apk).digest('hex');
if (!sidecar.equals(Buffer.from(`${digest}  ${download}\n`))) throw new Error('Android TV checksum sidecar mismatch');
if (!process.env.ANDROID_HOME) throw new Error('ANDROID_HOME is required for Android TV APK verification');
const sdk = join(process.env.ANDROID_HOME,'build-tools','36.0.0');
const isWindows = process.platform === 'win32';
const aapt = join(sdk,isWindows ? 'aapt.exe' : 'aapt');
const apksigner = isWindows ? join(process.env.JAVA_HOME ?? '', 'bin','java.exe') : join(sdk,'apksigner');
const signerArgs = isWindows ? ['-jar', join(sdk,'lib','apksigner.jar')] : [];
const scratch = mkdtempSync(join(process.env.RUNNER_TEMP || tmpdir(), 'tuber-tv-verify-'));
try {
  const snapshot = join(scratch,download);
  writeFileSync(snapshot,apk,{flag:'wx',mode:0o600});
  const [packageLine, ...badging] = execFileSync(aapt,['dump','badging',snapshot],options).split(/\r?\n/);
  if (!packageLine.startsWith(`package: name='${packageId}' versionCode='${code}' versionName='${version}' `)) {
    throw new Error('Unexpected Android TV APK identity or version');
  }
  if (!badging.some(line => /^leanback-launchable-activity: name='com\.everyonesoftware\.tuber\.tv\.LivingRoomActivity' +.*banner='[^']+'/.test(line)) ||
      badging.some(line => /^(application-debuggable|launchable-activity:)/.test(line))) {
    throw new Error('Unexpected Android TV Leanback launcher or banner, or APK is debuggable');
  }
  const signers = execFileSync(apksigner,[...signerArgs,'verify','--verbose','--print-certs',snapshot],options)
    .split(/\r?\n/).filter(line => /^Signer #\d+ certificate SHA-256 digest:/.test(line));
  if (!isDeepStrictEqual(signers,[`Signer #1 certificate SHA-256 digest: ${signerSha256}`])) throw new Error('Unexpected Android TV APK signer');
  requireExactCheckout();

  // Only publish the verified snapshot bytes; never overwrite any staged asset.
  const created = [];
  try {
    for (const [name, bytes] of [[download, apk], [checksum, sidecar]]) {
      const path = join(target,name), fd = openSync(path,'wx',0o644);
      created.push(path);
      try { writeFileSync(fd,bytes); } finally { closeSync(fd); }
    }
  } catch (error) {
    for (const path of created) rmSync(path);
    throw error;
  }
  console.log(JSON.stringify({download,checksum}));
} finally { rmSync(scratch,{recursive:true,force:true}); }
