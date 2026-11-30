import assert from 'node:assert/strict';
import { chromium } from 'playwright';

const target = process.argv[2] || new URL('./index.html', import.meta.url).href;
const browser = await chromium.launch({ channel: 'chromium' });
try {
  const page = await browser.newPage({viewport:{width:1120,height:690}});
  const errors = [];
  const requests = [];
  page.on('pageerror', error => errors.push(error.message));
  page.on('request', req => requests.push(req.url()));
  await page.goto(target);
  const panel = page.getByRole('region', {name:'FFmpeg', exact:true});
  const status = value => panel.getByRole('status').getByText(value, {exact:true}).waitFor();
  const check = panel.getByRole('button', {name:'Check for FFmpeg updates'});
  const preset = page.getByLabel('Preview state');
  await status('Update available');
  assert.match(await panel.locator('#path').innerText(), /YourTube\\Tools\\FFmpeg\\bin\\ffmpeg\.exe$/);
  if (process.env.MOCKUP_CAPTURE) await page.screenshot({path:process.env.MOCKUP_CAPTURE,fullPage:true});
  await panel.getByRole('button', {name:'Download update'}).click();
  await status('Updating FFmpeg…');
  assert.equal(await panel.locator('#version').innerText(), '8.0.0');
  await panel.getByText('Verifying and configuring FFmpeg…').waitFor();
  await status('Up to date');
  assert.equal(await panel.locator('#version').innerText(), '8.0.1');

  await preset.selectOption('missing');
  assert.equal(await panel.locator('#path').innerText(), 'Not configured');
  assert.equal(await check.isVisible(), false);
  await panel.getByRole('button', {name:'Download and configure'}).press('Enter');
  await status('Setting up FFmpeg…');
  assert.equal(await panel.locator('#installed').isVisible(), false);
  await panel.getByText('Setup complete. YourTube is using this portable copy.').waitFor();
  assert.equal(await check.evaluate(el => el === document.activeElement), true);
  await check.press('Enter');
  await status('Checking for updates…');
  await status('Up to date');

  await preset.selectOption('failed');
  await status('Couldn’t check for updates');
  assert.equal(await panel.locator('#version').innerText(), '8.0.0');
  await check.click();
  await status('Checking for updates…');
  await status('Update available');
  assert.equal(await panel.locator('#version').innerText(), '8.0.0');

  for (const width of [661, 390, 320]) {
    await page.setViewportSize({width,height:700});
    for (const state of ['available','missing','current','failed']) {
      await preset.selectOption(state);
      assert.equal(await page.evaluate(() => document.documentElement.scrollWidth <= document.documentElement.clientWidth), true, `${width}px ${state} overflow`);
    }
  }
  assert.deepEqual(errors, []);
  assert.deepEqual(requests, [target], 'no external actions or assets');
  console.log('PASS: configured, setup, update, failed check and retry; keyboard focus; no overflow or external requests.');
} finally {
  await browser.close();
}
