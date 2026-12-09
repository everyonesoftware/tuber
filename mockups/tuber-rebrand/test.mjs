import assert from 'node:assert/strict';
import { readFile } from 'node:fs/promises';
import { join } from 'node:path';
import { chromium } from 'playwright';

const target = process.argv[2] ?? new URL('./index.html', import.meta.url).href;
const screenshotDir = process.env.TUBER_SCREENSHOT_DIR;
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH || undefined, args: ['--no-sandbox'] });
try {
  const page = await browser.newPage({ acceptDownloads: true, viewport: { width: 1440, height: 900 } });
  const errors = [];
  const requests = [];
  page.on('pageerror', error => errors.push(error.message));
  page.on('request', request => { if (/^https?:/.test(request.url())) requests.push(request.url()); });
  await page.goto(target);
  assert.equal(await page.title(), 'Tuber — three rebrand concepts');
  assert.deepEqual(await page.locator('.caption h2').allTextContents(), ['Root Cellar', 'Ember Yam', 'Golden Spud']);
  const empty = page.getByRole('button', { name: 'Empty state' });
  const history = page.getByRole('button', { name: 'History' });
  for (const width of [1440, 960, 731, 730, 390, 320]) {
    await page.setViewportSize({ width, height: 900 });
    for (const mode of ['history', 'empty']) {
      if (mode === 'history') await history.click();
      else { await empty.focus(); await page.keyboard.press('Space'); }
      assert.equal(await page.locator('.tiles:visible').count(), mode === 'history' ? 3 : 0);
      assert.equal(await page.locator('.empty:visible').count(), mode === 'empty' ? 3 : 0);
      assert.equal(await (mode === 'history' ? history : empty).getAttribute('aria-pressed'), 'true');
      assert.ok(await page.evaluate(() => document.documentElement.scrollWidth === document.documentElement.clientWidth), `page overflow at ${width} (${mode})`);
      assert.ok(await page.locator('.art use, .empty:visible use, .thumb:visible use, .proof use').evaluateAll(uses => uses.every(use => use.getBBox().width > 0)), 'all visible artwork resolves');
      if (width === 1440 && screenshotDir) {
        await page.evaluate(() => document.activeElement.blur());
        await page.mouse.move(0, 0);
        await page.screenshot({ path: join(screenshotDir, mode === 'empty' ? 'Tuber-empty-states.png' : 'Tuber-brand-concepts.png'), fullPage: true });
      }
    }
  }
  for (const theme of ['Root Cellar', 'Ember Yam', 'Golden Spud']) {
    const link = page.getByRole('link', { name: `Download ${theme} SVG` });
    const expected = await link.evaluate(el => {
      const symbol = document.getElementById(`mark-${el.closest('.concept').dataset.mark}`);
      return `<svg xmlns="http://www.w3.org/2000/svg" viewBox="${symbol.getAttribute('viewBox')}">${symbol.innerHTML}</svg>`;
    });
    const [download] = await Promise.all([page.waitForEvent('download'), link.click()]);
    assert.equal(download.suggestedFilename(), `tuber-${theme.toLowerCase().replaceAll(' ', '-')}.svg`);
    assert.equal(await readFile(await download.path(), 'utf8'), expected);
    assert.ok(await page.evaluate(async svg => {
      const image = new Image();
      image.src = 'data:image/svg+xml;charset=utf-8,' + encodeURIComponent(svg);
      await image.decode();
      return image.naturalWidth > 0;
    }, expected));
  }
  assert.deepEqual(errors, []);
  assert.deepEqual(requests.filter(url => url !== target), []);
  const staticPage = await browser.newPage({ javaScriptEnabled: false });
  await staticPage.goto(target);
  assert.equal(await staticPage.locator('.identity:visible').count(), 3);
  assert.equal(await staticPage.locator('.tiles:visible').count(), 3);
  console.log('3 themes × 2 views × 6 widths; 3 matching, decodable SVG downloads; offline and no-script opening verified.');
} finally {
  await browser.close();
}
