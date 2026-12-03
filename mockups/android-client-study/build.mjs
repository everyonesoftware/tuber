import {readFileSync, writeFileSync} from 'node:fs';
const file = name => new URL(name, import.meta.url);
const css = readFileSync(file('study.css'), 'utf8');
let script = readFileSync(file('study.js'), 'utf8');
const assets = [...script.matchAll(/(['"])(\.\.\/[^'"\n]+\.(?:png|jpg))\1/g)].map(match => match[2]);
const art = Array.from({length:10}, (_,i)=>`../published-dates/art-${i}.jpg`);
const data = path => `data:image/${path.endsWith('.png')?'png':'jpeg'};base64,${readFileSync(file(path)).toString('base64')}`;
for(const path of assets) script=script.replaceAll(path,data(path));
script=script.replace(/src:`\.\.\/published-dates\/art-\$\{([^}]+)\}\.jpg`/,(_,expr)=>`src:embeddedArt[${expr}]`);
script=`const embeddedArt=${JSON.stringify(art.map(data))};\n${script}`;
const output=readFileSync(file('index.html'),'utf8')
 .replace('<link rel="stylesheet" href="study.css">',()=>`<style>${css}</style>`)
 .replace('<script src="study.js"></script>',()=>`<script>${script.replace(/<\/script/gi,'<\\/script')}</script>`);
if(!process.argv[2]) throw new Error('Provide a destination for the standalone HTML');
writeFileSync(process.argv[2],output);
