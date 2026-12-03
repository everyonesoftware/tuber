import { discoverAndroidDownload, discoverWindows, gh, repository } from './publication.mjs';
import { renderTable, withDownloadTable } from './download-table.mjs';
const write=process.argv.includes('--write');
const latest=()=>JSON.parse(gh('api',`repos/${repository}/releases/latest`));
const target=write ? latest() : null;
const windows=discoverWindows()?.manifest;
const android=discoverAndroidDownload({verifySource:true});
if(!windows && !android) { console.log('No verified publications; download table unchanged.'); process.exit(0); }
console.log(renderTable(windows,android));
if(!write) process.exit(0);

// GitHub release body GET/PATCH has no CAS; serialize automation and reject changes visible before writing.
if(!Number.isSafeInteger(target.id) || target.id<1 || target.draft!==false || target.prerelease!==false) throw new Error('Invalid Latest release target');
const updated=withDownloadTable(target.body??'',windows,android);
if(updated!==target.body) {
 const current=latest();
 if(current.id!==target.id || current.body!==target.body) throw new Error('Concurrent Latest release or description edit');
 gh('api','--method','PATCH',`repos/${repository}/releases/${target.id}`,'-f',`body=${updated}`);
 const checked=latest();
 if(checked.id!==target.id || checked.body!==updated) throw new Error('Latest release description readback failed');
}
console.log('Verified release current-downloads table.');
