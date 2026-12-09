import assert from 'node:assert/strict';
import { mkdir, readFile, writeFile } from 'node:fs/promises';
import { resolve } from 'node:path';
import { fileURLToPath, pathToFileURL } from 'node:url';
import { chromium } from 'playwright';

const source = new URL('./index.html', import.meta.url);
const output = resolve(process.argv[2] ?? '.');
await mkdir(output, { recursive: true });
const portable = resolve(output, 'tuber-android-subscriptions.html');
const html = await readFile(source, 'utf8');
const assets = [...new Set(html.match(/\.\.\/[\w./-]+\.(?:png|jpg)/g))];
assert.equal(assets.length, 9);
let standalone = html;
for (const asset of assets) {
  const bytes = await readFile(new URL(asset, source));
  standalone = standalone.replaceAll(asset, `data:image/${asset.endsWith('.png') ? 'png' : 'jpeg'};base64,${bytes.toString('base64')}`);
}
await writeFile(portable, standalone);

const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH || undefined });
const failures = [];
const url = process.env.STUDY_URL || pathToFileURL(portable).href;
const verifyImages = async (page) => {
  const loaded = await page.locator('.phone img:visible').evaluateAll(async imgs => {
    await Promise.all(imgs.map(img => img.decode()));
    return imgs.every(img => img.naturalWidth > 0 && img.src.startsWith('data:'));
  });
  assert.ok(loaded);
};
const fits = async (page) => assert.ok(await page.evaluate(() =>
  document.documentElement.scrollWidth === document.documentElement.clientWidth));
try {
  const page = await browser.newPage({ viewport: { width: 1320, height: 935 } });
  page.on('pageerror', error => failures.push(error.message));
  page.on('console', msg => { if (msg.type() === 'error') failures.push(msg.text()); });
  page.on('request', request => { if (/^https?:/.test(request.url()) && request.url() !== url) failures.push(request.url()); });
  await page.goto(url);
  assert.equal(await page.title(), 'Tuber for Android · Subscriptions design study');
  const a = page.locator('[data-layout=rail]');
  const b = page.locator('[data-layout=picker]');
  const c = page.locator('[data-layout=directory]');
  const counts = () => Promise.all([a,b,c].map(p => p.locator('.video').count()));
  const headers = () => page.locator('.phone .page').allTextContents();
  assert.deepEqual(await counts(), [8,8,8]);
  assert.deepEqual(await headers(), Array(3).fill('Subscriptions'));
  await verifyImages(page);
  await fits(page);
  if (!process.env.STUDY_URL) await page.screenshot({ path: resolve(output,'tuber-android-subscriptions.png'), fullPage:true });
  await a.getByRole('button',{name:'Road Test',exact:true}).click();
  assert.deepEqual(await counts(),[2,2,2]);
  assert.deepEqual(await headers(), Array(3).fill('Subscriptions'));
  assert.deepEqual(await page.locator('.video').evaluateAll(rows => [...new Set(rows.map(row=>row.dataset.owner))]), ['road']);
  assert.equal(await a.getByRole('button',{name:'Road Test',exact:true}).getAttribute('aria-pressed'),'true');
  await b.getByRole('button',{name:'Road Test',exact:true}).click();
  const sheet=b.getByRole('dialog',{name:'Choose a channel'});
  await sheet.getByRole('searchbox').fill('no such channel');
  assert.equal(await sheet.getByText('No matching channels.').count(),1);
  await sheet.getByRole('searchbox').fill('studio');
  assert.equal(await sheet.locator('.row').count(),1);
  await sheet.getByRole('button',{name:'Studio Frames'}).press('Enter');
  assert.deepEqual(await counts(),[2,2,2]);
  assert.equal(await b.locator('[data-picker]').textContent(),'Studio Frames');
  await b.locator('[data-picker]').click();
  await sheet.getByRole('searchbox').fill('tool');
  await page.keyboard.press('Escape');
  assert.equal(await sheet.count(),0);
  assert.ok(await b.locator('[data-picker]').evaluate(el=>el===document.activeElement));
  await c.getByRole('button',{name:'Channels',exact:true}).click();
  assert.equal(await c.locator('.row').count(),5);
  await c.getByRole('button',{name:'Retro Frame',exact:true}).click();
  assert.deepEqual(await counts(),[1,1,1]);
  await c.getByRole('button',{name:'All channels',exact:true}).click();
  assert.deepEqual(await counts(),[8,8,8]);
  const firstVideo=a.locator('.video').first();
  await firstVideo.click();
  assert.ok(await a.getByRole('dialog',{name:'Video preview'}).isVisible());
  await page.keyboard.press('Escape');
  assert.ok(await firstVideo.evaluate(el=>el===document.activeElement));
  for(const width of [961,960,412,320]){
    await page.setViewportSize({width,height:760});
    await fits(page);
    if(width>960)continue;
    for(const [id,p] of [['picker',b],['directory',c],['rail',a]]){
      await page.locator(`[data-layout-choice=${id}]`).click();
      assert.equal(await page.locator('.variant:visible').count(),1);
      assert.ok(await p.isVisible());
      await fits(page);
      await verifyImages(page);
    }
  }
  await page.locator('[data-layout-choice=picker]').click();
  await b.locator('[data-picker]').click();
  assert.ok(await sheet.getByRole('searchbox').isVisible());
  await sheet.getByRole('searchbox').fill('plain');
  await sheet.getByRole('button',{name:'Plain Numbers'}).click();
  await page.locator('[data-layout-choice=rail]').click();
  assert.equal(await a.locator('.video').count(),1);
  assert.equal(await a.locator('.video').getAttribute('data-owner'),'plain');
  assert.deepEqual(failures,[]);
  console.log(`Verified three layouts, filtering, previews, artwork, and 320–1320 px widths (${fileURLToPath(source)})`);
} finally {
  await browser.close();
}
