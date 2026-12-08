import { execFileSync } from 'node:child_process';
import { constants, copyFileSync, lstatSync, mkdtempSync, readdirSync, readFileSync, rmSync } from 'node:fs';
import { tmpdir } from 'node:os';
import { join } from 'node:path';
import { isDeepStrictEqual } from 'node:util';
import { gh, repository, discoverWindows } from './publication.mjs';
import { withDownloadTable } from './download-table.mjs';
import { sha256 } from './release-tools.mjs';

const packageId='com.everyonesoftware.yourtube';
// Public fingerprint pinned independently of the workflow artifact/environment.
const signer='a33a5795b34a59d9c7df53f787c2c112508cd7c81d5be78392a9e6a247ab21ee';
const shaPattern=/^[a-f0-9]{40}$/;
const maxApkBytes=256*1024*1024;
const apiRoot=`repos/${repository}`;
const jsonApi=(path,...args)=>JSON.parse(gh('api',`${apiRoot}/${path}`,...args));
const positiveId=id=>Number.isSafeInteger(id) && id>0;

function optional404(action) {
 try { return action(); }
 catch(error) {
  if(!/HTTP 404\b/.test(String(error.stderr))) throw error;
  return null;
 }
}

function checkTag(tag,sourceSha,allowMissing) {
 // Only a missing REF is recoverable, not a missing object in an annotated chain.
 const ref=optional404(()=>jsonApi(`git/ref/tags/${tag}`));
 if(ref===null && allowMissing) return;
 let object=ref?.object;
 const seen=new Set();
 while(object?.type==='tag') {
  if(!shaPattern.test(object.sha) || seen.has(object.sha) || seen.size>=16) throw new Error('Invalid Android annotated tag chain');
  seen.add(object.sha);
  const annotated=jsonApi(`git/tags/${object.sha}`);
  if(annotated.sha!==object.sha) throw new Error('Android annotated tag readback mismatch');
  object=annotated.object;
 }
 if(object?.type!=='commit' || object.sha!==sourceSha) throw new Error('Android release tag source mismatch');
}

function existingRelease(tag) {
 const published=optional404(()=>jsonApi(`releases/tags/${tag}`));
 if(published!==null) return published;
 // Drafts may have no tag and are not reliably returned by REST tag/list lookups.
 const [owner,name]=repository.split('/');
 const reply=JSON.parse(gh('api','graphql','-f',`owner=${owner}`,'-f',`name=${name}`,'-f',`tag=${tag}`,
  '-f','query=query AndroidReleaseByTag($owner:String!,$name:String!,$tag:String!){ repository(owner:$owner,name:$name){ release(tagName:$tag){ databaseId isDraft } } }'));
 const draft=reply.data?.repository?.release;
 if(reply.errors?.length || draft===undefined) throw new Error('Android draft lookup failed');
 if(draft===null) return null;
 if(draft.isDraft!==true || !positiveId(draft.databaseId)) throw new Error('Invalid Android draft lookup');
 const current=jsonApi(`releases/${draft.databaseId}`);
 if(current.id!==draft.databaseId || current.draft!==true) throw new Error('Android draft lookup/readback mismatch');
 return current;
}

function verifyRelease(release,{id,tag,title,sourceSha,draft}) {
 // Draft tags are pending; public source identity is the dereferenced Git tag.
 if(!positiveId(id) || release?.id!==id || release.tag_name!==tag || release.name!==title ||
    release.draft!==draft || release.prerelease!==false || (draft && release.target_commitish!==sourceSha) ||
    typeof release.body!=='string' || (!draft && release.html_url!==`https://github.com/${repository}/releases/tag/${tag}`)) {
  throw new Error(`Android ${draft?'draft':'full release'} identity readback failed`);
 }
}

function inventory(id,expected,downloadBase,draft) {
 // The maximum is three; a four-entry page proves overflow without further paging.
 const assets=jsonApi(`releases/${id}/assets?per_page=100&page=1`);
 if(!Array.isArray(assets) || assets.length>expected.size) throw new Error('Unexpected Android release asset inventory');
 const found=new Map(), ids=new Set();
 for(const asset of assets) {
  const entry=expected.get(asset?.name);
  if(!entry || found.has(asset.name) || !positiveId(asset.id) || ids.has(asset.id) || asset.state!=='uploaded' ||
     asset.size!==entry.size || ((!draft || asset.digest!=null) && asset.digest!==`sha256:${entry.digest}`) ||
     (!draft && asset.browser_download_url!==downloadBase+asset.name)) throw new Error('Unexpected Android release asset metadata or digest');
  found.set(asset.name,asset);
  ids.add(asset.id);
 }
 return found;
}

function preserveAssets(before,after,{promotion=false}={}) {
 const stable=asset=>{
  const {download_count,browser_download_url,...rest}=asset;
  return promotion ? rest : {...rest,browser_download_url};
 };
 for(const [name,asset] of before) {
  const current=after.get(name);
  // A provider-computed digest may first appear after upload. Inventory verifies its value.
  const previous=asset.digest==null && current?.digest!=null ? {...asset,digest:current.digest} : asset;
  if(!current || !isDeepStrictEqual(stable(previous),stable(current))) throw new Error('Existing Android release asset changed');
 }
}

function verifyRemoteBytes(assets,expected) {
 for(const [name,{id}] of assets) {
  const {size,digest}=expected.get(name);
  // Read by numeric asset ID so the draft's pending tag never controls the download.
  const bytes=execFileSync('gh',['api',`${apiRoot}/releases/assets/${id}`,'-H','Accept: application/octet-stream'],{
   maxBuffer:maxApkBytes+1024,timeout:5*60*1000,stdio:['ignore','pipe','pipe'],
  });
  if(bytes.length!==size || sha256(bytes)!==digest) throw new Error(`Android remote asset byte mismatch: ${name}`);
 }
}

function snapshotAndroid(dir,workspace,sourceSha,run,prefix) {
 const version=`0.1.${run}`, apk=`${prefix}-${version}.apk`, checksum=apk+'.sha256';
 const limits=new Map([[apk,maxApkBytes],[checksum,1024],['build.json',4096]]);
 const names=lstatSync(dir).isDirectory()?readdirSync(dir):[];
 if(names.length!==limits.size || names.some(name=>!limits.has(name))) throw new Error('Expected exactly the signed Android APK, checksum, and build.json');
 const expected=new Map();
 for(const [name,limit] of limits) {
  const input=join(dir,name), stat=lstatSync(input);
  if(!stat.isFile() || stat.size<1 || stat.size>limit) throw new Error(`Invalid staged Android file: ${name}`);
  const path=join(workspace,name);
  copyFileSync(input,path);
  const bytes=readFileSync(path);
  if(bytes.length!==stat.size) throw new Error(`Android staging changed during preflight: ${name}`);
  expected.set(name,{path,size:bytes.length,digest:sha256(bytes)});
 }
 const manifest=JSON.parse(readFileSync(expected.get('build.json').path,'utf8'));
 if(manifest?.platform!=='android' || manifest.packageId!==packageId || manifest.version!==version || manifest.versionCode!==Number(run) ||
    manifest.sourceSha!==sourceSha || manifest.signed!==true || manifest.signerSha256!==signer) throw new Error('Invalid signed Android build manifest identity');
 if(readFileSync(expected.get(checksum).path,'utf8')!==`${expected.get(apk).digest}  ${apk}\n`) throw new Error('Android checksum sidecar mismatch');
 if(!process.env.ANDROID_HOME) throw new Error('ANDROID_HOME is required for Android APK verification');
 const sdk=join(process.env.ANDROID_HOME,'build-tools','36.0.0');
 const options={encoding:'utf8',timeout:60_000,env:{...process.env,LC_ALL:'C'}};
 const path=expected.get(apk).path;
 const [packageLine]=execFileSync(join(sdk,'aapt'),['dump','badging',path],options).split(/\r?\n/);
 if(!packageLine.startsWith(`package: name='${packageId}' versionCode='${run}' versionName='${version}' `)) throw new Error('Unexpected Android APK identity or version');
 const report=execFileSync(join(sdk,'apksigner'),['verify','--verbose','--print-certs',path],options);
 const signers=report.split(/\r?\n/).filter(line=>/^Signer #\d+ certificate SHA-256 digest:/.test(line));
 if(signers.length!==1 || signers[0]!==`Signer #1 certificate SHA-256 digest: ${signer}`) throw new Error('Unexpected Android APK signer');
 return {version,apk,expected};
}

// Production hook: verify the exact new inventory before exposing any asset to
// the shared publisher.
export function stageAndroidRelease(dir,target,sourceSha,run) {
 if(!lstatSync(target).isDirectory()) throw new Error('Android staging target must be a real directory');
 const workspace=mkdtempSync(join(tmpdir(),'tuber-android-prepare-'));
 const created=[];
 try {
  const {apk,expected}=snapshotAndroid(dir,workspace,sourceSha,run,'Tuber-android');
  for(const [name,{path}] of expected) {
   const destination=join(target,name);
   copyFileSync(path,destination,constants.COPYFILE_EXCL);
   created.push(destination);
  }
  return {apk};
 } catch(error) {
  for(const path of created) rmSync(path);
  throw error;
 } finally { rmSync(workspace,{recursive:true,force:true}); }
}

function releaseNotes(body,version,apk,downloadBase) {
 const apkUrl=downloadBase+apk;
 return withDownloadTable(body,discoverWindows()?.manifest,{version,apkUrl,checksumUrl:apkUrl+'.sha256'});
}

function publish(dir,workspace,sourceSha,run) {
 // Historical standalone CLI has its own exact three-file format; the shared
 // production workflow never calls this publisher, and it cannot take new inputs.
 const {version,apk,expected}=snapshotAndroid(dir,workspace,sourceSha,run,'Tuber');
 const tag=`v${version}-android`, title=`Tuber ${version} for Android`;
 const downloadBase=`https://github.com/${repository}/releases/download/${tag}/`;
 let current=existingRelease(tag);
 const isPublic=current?.draft===false;
 checkTag(tag,sourceSha,!isPublic);
 let notes;
 if(!current) {
  notes=releaseNotes('',version,apk,downloadBase);
  const {id}=jsonApi('releases','--method','POST','-f',`tag_name=${tag}`,'-f',`target_commitish=${sourceSha}`,
   '-f',`name=${title}`,'-f',`body=${notes}`,'-F','draft=true','-F','prerelease=false');
  if(!positiveId(id)) throw new Error('Invalid Android draft creation response');
  current=jsonApi(`releases/${id}`);
  if(current.id!==id || current.body!==notes) throw new Error('Android draft creation readback mismatch');
 }
 const {id}=current, identity={id,tag,title,sourceSha};
 verifyRelease(current,{...identity,draft:!isPublic});
 const first=inventory(id,expected,downloadBase,!isPublic);
 if(isPublic && first.size!==expected.size) throw new Error('Published Android release has incomplete assets; refusing to modify it');
 verifyRemoteBytes(first,expected);
 if(!isPublic) {
  notes??=releaseNotes(current.body,version,apk,downloadBase);
  const beforeUpload=jsonApi(`releases/${id}`);
  verifyRelease(beforeUpload,{...identity,draft:true});
  if(beforeUpload.body!==current.body) throw new Error('Concurrent Android draft description edit');
  const live=inventory(id,expected,downloadBase,true);
  preserveAssets(first,live);
  if(live.size!==first.size) throw new Error('Concurrent Android draft asset upload');
  checkTag(tag,sourceSha,true);
  const uploaded=new Map(first);
  for(const [name,{path}] of expected) if(!first.has(name)) {
   const url=`https://uploads.github.com/${apiRoot}/releases/${id}/assets?name=${encodeURIComponent(name)}`;
   const asset=JSON.parse(gh('api',url,'--method','POST','-H','Content-Type: application/octet-stream','--input',path));
   if(asset.name!==name || !positiveId(asset.id)) throw new Error('Invalid Android asset upload response');
   uploaded.set(name,asset);
  }
  const draftAssets=inventory(id,expected,downloadBase,true);
  preserveAssets(uploaded,draftAssets);
  if(draftAssets.size!==expected.size) throw new Error('Android draft is missing verified assets');
  verifyRemoteBytes(new Map([...draftAssets].filter(([name])=>!first.has(name))),expected);
  preserveAssets(draftAssets,inventory(id,expected,downloadBase,true));
  const draft=jsonApi(`releases/${id}`);
  verifyRelease(draft,{...identity,draft:true});
  if(draft.body!==current.body) throw new Error('Concurrent Android draft description edit');
  checkTag(tag,sourceSha,true);
  jsonApi(`releases/${id}`,'--method','PATCH','-F','draft=false','-F','prerelease=false','-f','make_latest=true','-f',`body=${notes}`);
  verifyRelease(jsonApi(`releases/${id}`),{...identity,draft:false});
  const publishedAssets=inventory(id,expected,downloadBase,false);
  preserveAssets(draftAssets,publishedAssets,{promotion:true});
  if(publishedAssets.size!==expected.size) throw new Error('Published Android release has incomplete assets');
  verifyRemoteBytes(publishedAssets,expected);
  preserveAssets(publishedAssets,inventory(id,expected,downloadBase,false));
  if(jsonApi('releases/latest').id!==id) throw new Error('Android release was not promoted to Latest');
 } else {
  preserveAssets(first,inventory(id,expected,downloadBase,false));
 }
 checkTag(tag,sourceSha,false);
 const release=jsonApi(`releases/tags/${tag}`);
 verifyRelease(release,{...identity,draft:false});
 if(release.body!==(isPublic?current.body:notes)) throw new Error('Android release description readback mismatch');
 console.log(JSON.stringify({tag,sourceSha,verifiedAssets:expected.size,url:release.html_url}));
}

if (import.meta.main) {
 const dir=process.argv[2], run=process.env.GITHUB_RUN_NUMBER, sourceSha=process.env.GITHUB_SHA;
 if(!dir || process.argv.length!==3) throw new Error('Usage: node scripts/publish-android-release.mjs RELEASE_DIRECTORY');
 if(!/^[1-9]\d{0,4}$/.test(run??'')) throw new Error('Invalid GITHUB_RUN_NUMBER for Android release');
 if(!shaPattern.test(sourceSha??'') || sourceSha!==execFileSync('git',['rev-parse','--verify','HEAD'],{encoding:'utf8'}).trim()) throw new Error('Android checkout does not match the workflow SHA');
 const workspace=mkdtempSync(join(tmpdir(),'yourtube-android-publish-'));
 try { publish(dir,workspace,sourceSha,run); }
 finally { rmSync(workspace,{recursive:true,force:true}); }
}
