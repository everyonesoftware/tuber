import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { chromium } from 'playwright';

const target = process.argv[2];
const url = target?.startsWith('/') ? pathToFileURL(target).href : target ?? new URL('index.html', import.meta.url).href;
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH || '/opt/data/.local/bin/chromium' });
const long = 'https://www.youtube.com/watch?v=DemoVideo01';
const short = 'https://youtu.be/DemoVideo01';
try {
  for (const width of [1050, 510, 390, 320]) {
    const page = await browser.newPage({ viewport: { width, height: 750 }, permissions: ['clipboard-read', 'clipboard-write'] });
    const errors = [];
    page.on('pageerror', error => errors.push(error.message));
    await page.goto(url);
    await page.locator('.poster').evaluate(image => image.decode());
    const panel = page.getByRole('dialog', { name: 'Share video' });
    const share = page.getByRole('button', { name: 'Share video' });
    const link = page.getByRole('textbox', { name: 'YouTube link' });
    const copy = page.getByRole('button', { name: 'Copy link' });
    const timestamp = page.getByRole('checkbox', { name: 'Include playback position' });
    const shortened = page.getByRole('checkbox', { name: 'Use short link' });
    assert.ok(await panel.isVisible());
    assert.equal(await copy.innerText(), '');
    assert.ok(await copy.locator('svg').isVisible());
    assert.ok(await copy.evaluate(button => {
      const b = button.getBoundingClientRect();
      const field = document.querySelector('#share-url');
      const f = field.getBoundingClientRect();
      return b.right < f.right && b.top >= f.top && b.bottom <= f.bottom &&
        f.right - parseFloat(getComputedStyle(field).paddingRight) <= b.left;
    }), `copy icon must sit inside the field without covering text at ${width}px`);
    assert.equal(await link.inputValue(), long);
    assert.equal(await timestamp.isChecked(), false);
    assert.equal(await shortened.isChecked(), false);
    assert.ok(await panel.evaluate(el => {
      const stage = el.parentElement.getBoundingClientRect();
      const transport = document.querySelector('.transport').getBoundingClientRect();
      const bounds = el.getBoundingClientRect();
      const fits = r => r.left >= stage.left && r.right <= stage.right;
      return document.documentElement.scrollWidth === document.documentElement.clientWidth &&
        fits(bounds) && fits(transport) && bounds.top >= stage.top && bounds.bottom < transport.top &&
        [...document.querySelectorAll('.transport .icon, .clock')].every(el => fits(el.getBoundingClientRect()));
    }), `player or flyout overflow at ${width}px`);
    if (width === 1050 && process.env.SHARE_SHOT) await page.screenshot({ path: process.env.SHARE_SHOT, fullPage: true });
    if (width === 320 && process.env.SHARE_NARROW_SHOT) await page.screenshot({ path: process.env.SHARE_NARROW_SHOT, fullPage: true });
    await timestamp.press('Space');
    assert.equal(await link.inputValue(), `${long}&t=138s`);
    await shortened.click();
    assert.equal(await link.inputValue(), `${short}?t=138s`);
    await copy.click();
    await page.getByText('Link copied', { exact: true }).waitFor();
    await page.evaluate(() => {
      const paste = document.createElement('input');
      paste.id = 'clipboard-check';
      document.body.append(paste);
      paste.focus();
    });
    await page.keyboard.press('Control+v');
    assert.equal(await page.locator('#clipboard-check').inputValue(), `${short}?t=138s`);
    await page.locator('#clipboard-check').evaluate(el => el.remove());
    await timestamp.click();
    assert.equal(await link.inputValue(), short);
    assert.equal(await page.locator('#copy-status').innerText(), '');
    await page.keyboard.press('Escape');
    assert.equal(await panel.isVisible(), false);
    assert.ok(await share.evaluate(el => el === document.activeElement));
    const seek = page.getByRole('slider');
    await seek.press('Home');
    await seek.press('ArrowRight');
    await share.press('Enter');
    assert.ok(await link.evaluate(el => el === document.activeElement));
    assert.equal(await page.locator('#start-at').innerText(), '0:01');
    await timestamp.click();
    assert.equal(await link.inputValue(), `${short}?t=1s`);
    await page.getByRole('button', { name: 'Close share menu' }).click();
    assert.equal(await panel.isVisible(), false);
    await share.click();
    await page.locator('h1').click();
    assert.equal(await panel.isVisible(), false);
    assert.deepEqual(errors, []);
    await page.close();
  }
  const denied = await browser.newPage();
  await denied.addInitScript(() => Object.defineProperty(navigator, 'clipboard', { value: { writeText: () => Promise.reject(new Error('Clipboard blocked')) } }));
  await denied.goto(url);
  await denied.getByRole('button', { name: 'Copy link' }).click();
  await denied.getByText('Couldn’t copy automatically. Copy the selected link.').waitFor();
  assert.ok(await denied.locator('#share-url').evaluate(el => el === document.activeElement && el.selectionStart === 0 && el.selectionEnd === el.value.length));
  console.log('Share mockup passed: four widths, all URL modes, real clipboard, denial fallback, seek snapshot and dismissal.');
} finally {
  await browser.close();
}
