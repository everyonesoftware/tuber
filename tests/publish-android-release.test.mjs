import test from 'node:test';
import assert from 'node:assert/strict';
import { execFileSync, spawnSync } from 'node:child_process';
import { existsSync, mkdirSync, mkdtempSync, readFileSync, rmSync, writeFileSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { delimiter, join } from 'node:path';
import { fileURLToPath } from 'node:url';
import { manifestName, sha256 } from '../scripts/release-tools.mjs';

const publisher=fileURLToPath(new URL('../scripts/publish-android-release.mjs',import.meta.url));
const repo='everyonesoftware/yourtube', tag='v0.1.42-android', apk='YourTube-0.1.42.apk';
const names=[apk,apk+'.sha256','build.json'];
const signer='a33a5795b34a59d9c7df53f787c2c112508cd7c81d5be78392a9e6a247ab21ee';
const posix={skip:process.platform==='win32'?'fixture requires POSIX tool shims':false};

const ghFixture=String.raw`#!/usr/bin/env node
const fs=require('node:fs'), path=require('node:path'), crypto=require('node:crypto');
const a=process.argv.slice(2), file=process.env.GH_FIXTURE, f=JSON.parse(fs.readFileSync(file));
const base='repos/${repo}/', tag='${tag}', id=42, url='https://github.com/${repo}/releases/tag/'+tag;
const emit=x=>console.log(JSON.stringify(x));
const fail=message=>{ console.error('gh: '+message); process.exit(1); };
const value=key=>a[a.indexOf(key)+1];
const field=key=>a.find(v=>v.startsWith(key+'='))?.slice(key.length+1);
const save=()=>fs.writeFileSync(file,JSON.stringify(f));
const downloadUrl=(tag,name)=>'https://github.com/${repo}/releases/download/'+tag+'/'+name;
fs.appendFileSync(f.log,JSON.stringify(a)+'\n');
if(a[0]==='release' && a[1]==='download' && a[2]===f.windows?.tag_name) {
 for(const {name} of f.windows.assets) if(name===value('--pattern') || (value('--pattern')==='*.sha256' && name.endsWith('.sha256'))) fs.copyFileSync(path.join(f.history,name),path.join(value('--dir'),name));
} else if(a[0]==='api') {
 const method=a.includes('--method')?value('--method'):'GET';
 const endpoint=a.find(v=>v.startsWith(base) || v.startsWith('https://uploads.github.com/') || v==='graphql');
 if(endpoint===base+'releases' && method==='POST') {
  if(f.release) fail('duplicate release (HTTP 422)');
  if(field('draft')!=='true' || field('prerelease')!=='false' || field('tag_name')!==tag) fail('invalid create');
  f.release={id,tag_name:tag,name:field('name'),target_commitish:field('target_commitish'),body:field('body'),draft:true,prerelease:false,html_url:url};
  if(f.badDraft) f.release.target_commitish='e'.repeat(40);
  save(); emit({id});
 } else if(endpoint===base+'releases/'+id && method==='PATCH') {
  if(!f.release?.draft || field('draft')!=='false' || field('prerelease')!=='false' || field('make_latest')!=='true') fail('invalid promotion');
  f.release.draft=false; f.release.prerelease=!!f.badPromotion; f.tagSha??=f.head;
  if(field('body')!==undefined) f.release.body=field('body');
  if(f.replaceOnPromotion) f.assets[0].id+=1000;
  save(); emit(f.release);
 } else if(endpoint===base+'releases/'+id) {
  if(!f.release) fail('Not Found (HTTP 404)');
  emit(f.release);
 } else if(endpoint===base+'releases/tags/'+tag || endpoint===base+'releases/latest') {
  if(!f.release || f.release.draft) fail('Not Found (HTTP 404)');
  emit(f.release);
 } else if(endpoint==='graphql') {
  emit({data:{repository:{release:f.release?.draft?{databaseId:id,isDraft:true}:null}}});
 } else if(endpoint===base+'releases?per_page=100&page=1') {
  // A draft is deliberately absent from both the REST list and public tag lookup.
  emit(f.windows?[f.windows]:[]);
 } else if(endpoint===base+'releases/7/assets?per_page=100&page=1') {
  emit(f.windows.assets);
 } else if(endpoint===base+'releases/'+id+'/assets?per_page=100&page=1') {
  emit(f.assets);
 } else if(endpoint===base+'git/ref/tags/'+tag) {
  if(f.tagFailure) fail('Unavailable (HTTP 503)');
  if(!f.tagSha) fail('Not Found (HTTP 404)');
  emit({object:{type:'commit',sha:f.tagSha}});
 } else if(endpoint===base+'git/ref/tags/'+f.windows?.tag_name) {
  emit({object:{type:'commit',sha:f.head}});
 } else if(endpoint?.startsWith('https://uploads.github.com/'+base+'releases/'+id+'/assets?name=') && method==='POST') {
  const name=new URL(endpoint).searchParams.get('name');
  if(!f.release?.draft || f.assets.some(x=>x.name===name)) fail('duplicate or non-draft upload');
  const file=value('--input');
  if(path.basename(file)!==name || !a.includes('Content-Type: application/octet-stream')) fail('incorrect upload input');
  const bytes=fs.readFileSync(file), asset={name,id:101+f.assets.length,size:bytes.length,digest:'sha256:'+crypto.createHash('sha256').update(bytes).digest('hex'),state:'uploaded',browser_download_url:downloadUrl(tag,name)};
  fs.writeFileSync(path.join(f.remote,name),bytes); f.assets.push(asset); save(); emit(asset);
 } else if(endpoint?.startsWith(base+'releases/assets/') && a.includes('Accept: application/octet-stream')) {
  const asset=f.assets.find(x=>x.id===Number(endpoint.split('/').at(-1)));
  if(!asset) fail('unknown asset');
  const bytes=fs.readFileSync(path.join(f.remote,asset.name));
  process.stdout.write((f.tamper===asset.name || (!f.release.draft && f.tamperPublic===asset.name))?Buffer.concat([bytes,Buffer.from('!')]):bytes);
 } else fail('unexpected API '+JSON.stringify(a));
} else fail('unexpected gh '+JSON.stringify(a));
`;

function fixture(t, {windows=false, ...flags}={}) {
 const root=mkdtempSync(join(tmpdir(),'yourtube-android-publish-fixture-'));
 t.after(()=>rmSync(root,{recursive:true,force:true}));
 const git=(...args)=>execFileSync('git',args,{cwd:root,encoding:'utf8',stdio:['ignore','pipe','pipe']}).trim();
 git('init','--initial-branch=main');
 git('-c','user.name=Fixture','-c','user.email=fixture@example.invalid','commit','--quiet','--allow-empty','-m','Fixture');
 const head=git('rev-parse','HEAD');
 const dir=join(root,'artifacts','android-release'), remote=join(root,'remote'), history=join(root,'history');
 const sdk=join(root,'sdk','build-tools','36.0.0');
 for(const folder of [dir,remote,history,sdk]) mkdirSync(folder,{recursive:true});
 const put=(name,data)=>writeFileSync(join(dir,name),data);
 const manifest={platform:'android',packageId:'com.everyonesoftware.yourtube',version:'0.1.42',versionCode:42,sourceSha:head,signed:true,signerSha256:signer};
 const bytes=Buffer.from([0x50,0x4b,0x03,0x04,0,0xff]);
 put(apk,bytes); put(apk+'.sha256',`${sha256(bytes)}  ${apk}\n`); put('build.json',JSON.stringify(manifest)+'\n');
 const shim=(name,body)=>writeFileSync(name,body,{mode:0o755});
 shim(join(root,'gh'),ghFixture);
 shim(join(sdk,'aapt'),`#!/bin/sh
[ "$#" = 3 ] && [ "$1" = dump ] && [ "$2" = badging ] && [ -s "$3" ] || exit 2
case "$3" in */${apk}) ;; *) exit 2 ;; esac
printf "package: name='%s' versionCode='%s' versionName='%s' platformBuildVersionName='16'\\n" "\${FAKE_PACKAGE:-${manifest.packageId}}" "\${FAKE_CODE:-42}" "\${FAKE_VERSION:-0.1.42}"
`);
 shim(join(sdk,'apksigner'),`#!/bin/sh
[ "$#" = 4 ] && [ "$1" = verify ] && [ "$2" = --verbose ] && [ "$3" = --print-certs ] && [ -s "$4" ] || exit 2
case "$4" in */${apk}) ;; *) exit 2 ;; esac
[ -z "$FAKE_SIGNATURE_FAILURE" ] || exit 1
printf 'Signer #1 certificate SHA-256 digest: %s\\n' "\${FAKE_SIGNER:-${signer}}"
[ -z "$FAKE_EXTRA_SIGNER" ] || printf 'Signer #2 certificate SHA-256 digest: %s\\n' "${signer}"
`);
 const state=join(root,'state.json'), log=join(root,'log');
 const initial={head,remote,history,log,assets:[],...flags};
 if(windows) {
  const version='0.1.21', tag='v'+version;
  const winAssets=['YourTubeWindows-win-x64-Setup.exe',`YourTubeWindows-${version}-win-x64-full.nupkg`,'releases.win-x64.json'].map(name=>{
   const data=Buffer.from('Windows '+name), digest=sha256(data);
   writeFileSync(join(history,name),data);
   writeFileSync(join(history,name+'.sha256'),`${digest}  ${name}\n`);
   return {name,sha256:digest};
  });
  writeFileSync(join(history,manifestName),JSON.stringify({schemaVersion:1,platform:'windows',packageId:'YourTubeWindows',channel:'win-x64',version,tag,sourceSha:head,assets:winAssets}));
  const assets=[manifestName,...winAssets.flatMap(({name})=>[name,name+'.sha256'])].map(name=>{
   const data=readFileSync(join(history,name));
   return {name,size:data.length,digest:`sha256:${sha256(data)}`,state:'uploaded',browser_download_url:`https://github.com/${repo}/releases/download/${tag}/${name}`};
  });
  initial.windows={id:7,tag_name:tag,draft:false,prerelease:false,assets};
 }
 writeFileSync(state,JSON.stringify(initial));
 const readState=()=>JSON.parse(readFileSync(state));
 const update=change=>{const current=readState(); change(current); writeFileSync(state,JSON.stringify(current));};
 const run=(env={})=>spawnSync(process.execPath,[publisher,'artifacts/android-release'],{cwd:root,encoding:'utf8',env:{...process.env,GITHUB_SHA:head,GITHUB_RUN_NUMBER:'42',ANDROID_HOME:join(root,'sdk'),PATH:root+delimiter+process.env.PATH,GH_FIXTURE:state,...env}});
 const calls=()=>existsSync(log)?readFileSync(log,'utf8').trim().split('\n').map(line=>JSON.parse(line)):[];
 const pending=(count=0)=>{
  update(f=>{
   f.release={id:42,tag_name:tag,name:'YourTube 0.1.42 for Android',target_commitish:head,body:'Owner notes.',draft:true,prerelease:false,html_url:`https://github.com/${repo}/releases/tag/${tag}`};
   f.assets=names.slice(0,count).map((name,i)=>{
    const bytes=readFileSync(join(dir,name));
    writeFileSync(join(remote,name),bytes);
    return {name,id:101+i,size:bytes.length,state:'uploaded',digest:`sha256:${sha256(bytes)}`,browser_download_url:`https://github.com/${repo}/releases/download/${tag}/${name}`};
   });
  });
 };
 return {dir,remote,head,manifest,put,run,calls,readState,update,pending};
}

const mutations=calls=>calls.filter(args=>args.includes('--method') && ['POST','PATCH','DELETE'].includes(args[args.indexOf('--method')+1]));

test('publishes exactly three verified Android assets as a full release with Windows download links',posix,t=>{
 const f=fixture(t,{windows:true});
 const result=f.run();
 assert.equal(result.status,0,result.stderr);
 const {release,assets,tagSha}=f.readState();
 assert.equal(release.tag_name,tag);
 assert.equal(release.draft,false);
 assert.equal(release.prerelease,false);
 assert.equal(tagSha,f.head);
 assert.deepEqual(assets.map(a=>a.name).sort(),[...names].sort());
 for(const name of names) assert.deepEqual(readFileSync(join(f.remote,name)),readFileSync(join(f.dir,name)));
 const windows=`https://github.com/${repo}/releases/download/v0.1.21/YourTubeWindows-win-x64-Setup.exe`;
 assert.ok(release.body.includes(`[Installer](${windows})`));
 assert.ok(release.body.includes(`[SHA-256](${windows}.sha256)`));
 assert.ok(release.body.includes(`[APK](https://github.com/${repo}/releases/download/${tag}/${apk})`));
 assert.match(release.body,/\n\| Android \| [^|]+\|.*\n\| Windows x64 \| 0\.1\.21 \|/);
 assert.doesNotMatch(release.body,/^## Android download$/m);
 const calls=f.calls();
 const promote=calls.findIndex(a=>a.includes('--method') && a.includes('PATCH'));
 const downloads=calls.map((a,i)=>a.includes('Accept: application/octet-stream')?i:-1).filter(i=>i>=0);
 assert.equal(downloads.filter(i=>i<promote).length,3);
 assert.equal(downloads.filter(i=>i>promote).length,3);
 assert.deepEqual(JSON.parse(result.stdout),{tag,sourceSha:f.head,verifiedAssets:3,url:release.html_url});
});

test('rejects noncanonical run numbers before interpreting stage filenames',posix,t=>{
 const f=fixture(t);
 for(const value of ['','0','042','42\n',' 42','4.2','100000']) {
  const result=f.run({GITHUB_RUN_NUMBER:value});
  assert.notEqual(result.status,0);
  assert.match(result.stderr,/Invalid GITHUB_RUN_NUMBER/,JSON.stringify(value));
 }
 assert.deepEqual(f.calls(),[]);
});

test('local artifact and APK validation fail before contacting GitHub',posix,async t=>{
 const cases=[
  ['wrong checkout',/workflow SHA/,()=>({GITHUB_SHA:'e'.repeat(40)})],
  ['different run',/exactly the signed Android APK/,()=>({GITHUB_RUN_NUMBER:'41'})],
  ['unexpected staged asset',/exactly the signed Android APK/,f=>{f.put('other.apk','extra');}],
  ['missing checksum',/exactly the signed Android APK/,f=>{rmSync(join(f.dir,apk+'.sha256'));}],
  ['digest mismatch',/checksum sidecar mismatch/,f=>{f.put(apk,Buffer.alloc(6));}],
  ['sidecar wrong filename',/checksum sidecar mismatch/,f=>{f.put(apk+'.sha256',`${sha256(readFileSync(join(f.dir,apk)))}  different.apk\n`);}],
  ['different source in manifest',/build manifest identity/,f=>{f.put('build.json',JSON.stringify({...f.manifest,sourceSha:'e'.repeat(40)}));}],
  ['unsigned manifest',/build manifest identity/,f=>{f.put('build.json',JSON.stringify({...f.manifest,signed:false}));}],
  ['wrong manifest code',/build manifest identity/,f=>{f.put('build.json',JSON.stringify({...f.manifest,versionCode:'42'}));}],
  ['wrong manifest signer',/build manifest identity/,f=>{f.put('build.json',JSON.stringify({...f.manifest,signerSha256:'e'.repeat(64)}));}],
  ['actual APK package mismatch',/APK identity/,()=>({FAKE_PACKAGE:'com.example.other'})],
  ['actual APK version code mismatch',/APK identity/,()=>({FAKE_CODE:'41'})],
  ['actual APK version name mismatch',/APK identity/,()=>({FAKE_VERSION:'0.1.41'})],
  ['different APK signer',/APK signer/,()=>({FAKE_SIGNER:'e'.repeat(64)})],
  ['additional APK signer',/APK signer/,()=>({FAKE_EXTRA_SIGNER:'1'})],
  ['invalid signature',/apksigner/,()=>({FAKE_SIGNATURE_FAILURE:'1'})],
 ];
 for(const [name,message,change] of cases) await t.test(name,sub=>{
  const f=fixture(sub), result=f.run(change(f));
  assert.notEqual(result.status,0);
  assert.match(result.stderr,message);
  assert.deepEqual(f.calls(),[]);
 });
});

test('a partial draft without a tag is repaired by ID without replacing its existing asset or notes',posix,t=>{
 const f=fixture(t,{windows:true}); f.pending(1);
 const result=f.run();
 assert.equal(result.status,0,result.stderr);
 const writes=mutations(f.calls());
 assert.equal(writes.length,3);
 assert.deepEqual(writes.flatMap(a=>a.filter(v=>v.startsWith('https://uploads.github.com/')).map(v=>new URL(v).searchParams.get('name'))),names.slice(1));
 assert.equal(f.readState().assets[0].id,101);
 assert.match(f.readState().release.body,/^Owner notes\./);
 assert.match(f.readState().release.body,/\[Installer\]/);
 assert.ok(f.calls().some(a=>a.includes(`repos/${repo}/releases/42`)));
});

test('a published rerun verifies the immutable assets without mutating the release',posix,t=>{
 const f=fixture(t); f.pending(3);
 f.update(state=>{state.tagSha=f.head; state.release.draft=false;});
 const result=f.run();
 assert.equal(result.status,0,result.stderr);
 assert.deepEqual(mutations(f.calls()),[]);
 assert.equal(f.calls().filter(a=>a.includes('Accept: application/octet-stream')).length,3);
 assert.equal(f.readState().release.body,'Owner notes.');
});

test('release conflicts fail closed without modifying existing releases',posix,async t=>{
 const cases=[
  ['draft target mismatch',/draft identity/,state=>{state.release.target_commitish='e'.repeat(40);}],
  ['draft title mismatch',/draft identity/,state=>{state.release.name='Wrong release';}],
  ['wrong existing tag',/tag source mismatch/,state=>{state.tagSha='e'.repeat(40);}],
  ['tag service failure',/HTTP 503/,state=>{state.tagFailure=true;}],
  ['digest conflict',/metadata or digest/,state=>{state.assets[0].digest='sha256:'+'e'.repeat(64);}],
  ['byte conflict before repair',/remote asset byte mismatch/,state=>{state.tamper=apk;}],
  ['unexpected asset',/metadata or digest/,state=>{state.assets[0].name='unexpected.apk';}],
  ['partial public release',/incomplete assets/, (state,f)=>{state.tagSha=f.head; state.release.draft=false;}],
  ['public release missing digest needed for download discovery',/metadata or digest/, (state,f)=>{state.tagSha=f.head; state.release.draft=false; state.assets[0].digest=null;},3],
 ];
 for(const [name,message,change,count=1] of cases) await t.test(name,sub=>{
  const f=fixture(sub); f.pending(count); f.update(state=>change(state,f));
  const result=f.run();
  assert.notEqual(result.status,0);
  assert.match(result.stderr,message);
  assert.deepEqual(mutations(f.calls()),[]);
 });
});

test('invalid draft creation readback prevents any upload',posix,t=>{
 const f=fixture(t,{badDraft:true});
 const result=f.run();
 assert.notEqual(result.status,0);
 assert.match(result.stderr,/draft identity/);
 assert.equal(mutations(f.calls()).length,1);
});

test('new draft byte mismatch blocks promotion',posix,t=>{
 const f=fixture(t,{tamper:'build.json'});
 const result=f.run();
 assert.notEqual(result.status,0);
 assert.match(result.stderr,/remote asset byte mismatch: build\.json/);
 assert.equal(f.readState().release.draft,true);
 assert.ok(!mutations(f.calls()).some(a=>a.includes('PATCH')));
});

test('post-promotion readback detects mismatched bytes, asset IDs and release status',posix,async t=>{
 for(const [flags,message] of [[{tamperPublic:apk},/remote asset byte mismatch/],[{replaceOnPromotion:true},/asset changed/],[{badPromotion:true},/full release identity/]]) await t.test(Object.keys(flags)[0],sub=>{
  const f=fixture(sub,flags);
  const result=f.run();
  assert.notEqual(result.status,0);
  assert.match(result.stderr,message);
  assert.ok(mutations(f.calls()).some(a=>a.includes('PATCH')));
  assert.equal(result.stdout,'');
 });
});
