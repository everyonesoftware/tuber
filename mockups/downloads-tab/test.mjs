import assert from 'node:assert/strict';
import { chromium } from 'playwright';
import { pathToFileURL } from 'node:url';
const target = process.argv[2] ?? new URL('index.html', import.meta.url).href;
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH || '/opt/data/.local/bin/chromium' });
try {
  for (const width of [1280, 760, 390, 320]) {
    const page = await browser.newPage({ viewport: { width, height: 850 } });
    const errors = [];
    page.on('pageerror', error => errors.push(error.message));
    page.on('download', () => errors.push('Unexpected file download'));
    await page.goto(target.startsWith('/') ? pathToFileURL(target).href : target);
    await page.locator('img').evaluateAll(images => Promise.all(images.map(image => image.decode())));
    const button = name => page.getByRole('button', { name, exact: true });
    const text = id => page.locator(`#${id}`).innerText();
    assert.equal(await page.locator('nav [aria-current=page]').innerText(), 'Downloads');
    assert.equal(await text('summary'), '1 in progress · 1 needs attention · 3 completed');
    assert.equal(await page.locator('#progress').getAttribute('value'), '64');
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth === document.documentElement.clientWidth));
    if (width === 1280 && process.env.SHOT) await page.screenshot({ path: process.env.SHOT, fullPage: true });
    await button('Cancel').focus();
    await page.keyboard.press('Enter');
    assert.equal(await text('summary'), '1 needs attention · 3 completed');
    assert.equal(await page.evaluate(() => document.activeElement.id), 'cleanup');
    await button('Retry cleanup').click();
    assert.match(await text('issue-detail'), /still unavailable/);
    await button('Retry cleanup').click();
    assert.equal(await text('summary'), '3 completed');
    assert.match(await text('feedback'), /Incomplete file removed/);
    assert.equal(await page.evaluate(() => document.activeElement.id), 'completed-heading');
    await button('Show in folder: Night train through the mountains').click();
    assert.match(await text('feedback'), /Show in folder: Night train/);
    await page.getByRole('article').last().getByRole('button', { name: 'Open' }).click();
    assert.match(await text('feedback'), /Open: How to read a city/);
    await button('Show empty state').click();
    assert.equal(await page.getByRole('heading', { name: 'No downloads yet' }).count(), 1);
    await button('Show sample downloads').click();
    assert.equal(await text('summary'), '3 completed');
    await button('Reset demo').click();
    assert.equal(await text('summary'), '1 in progress · 1 needs attention · 3 completed');
    assert.deepEqual(errors, []);
    await page.close();
  }
  console.log('Downloads tab: layout, assets, cancellation, cleanup, file actions and empty state passed at all four widths.');
} finally { await browser.close(); }
