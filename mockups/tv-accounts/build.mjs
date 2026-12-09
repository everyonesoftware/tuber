import { readFile, writeFile } from 'node:fs/promises';

const template = await readFile(new URL('./study.html', import.meta.url), 'utf8');
const artwork = await readFile(new URL('../../apps/android/app/src/main/res/drawable-nodpi/tuber_root_cellar.png', import.meta.url));
const activationQr = await readFile(new URL('./activation-qr.svg', import.meta.url));
const output = process.argv[2];
if (!output) throw new Error('Usage: node mockups/tv-accounts/build.mjs <output.html>');
await writeFile(output, template
  .replaceAll('{{LOGO}}', `data:image/png;base64,${artwork.toString('base64')}`)
  .replaceAll('{{ACTIVATION_QR}}', `data:image/svg+xml;base64,${activationQr.toString('base64')}`));
