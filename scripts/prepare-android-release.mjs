import { stageAndroidRelease } from './publish-android-release.mjs';

const [input,target,version,sourceSha,tag] = process.argv.slice(2);
const run = /^0\.1\.([1-9]\d{0,4})$/.exec(version ?? '')?.[1];
if (!input || !target || !run || !/^[a-f0-9]{40}$/.test(sourceSha ?? '') || ![`v${version}`,`v${version}-android`].includes(tag)) {
  throw new Error('Invalid Android release preparation arguments');
}
const {apk} = stageAndroidRelease(input,target,sourceSha,run);
console.log(JSON.stringify({download:apk,checksum:`${apk}.sha256`}));
