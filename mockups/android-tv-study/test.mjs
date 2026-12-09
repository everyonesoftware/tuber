import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { chromium } from 'playwright';

const input = process.argv[2];
const url = /^https?:/.test(input) ? input : pathToFileURL(input).href;
const capture = process.env.CAPTURE;
const browser = await chromium.launch({executablePath:process.env.CHROMIUM_PATH});
try {
  for (const width of [1360, 760, 360]) {
    const page = await browser.newPage({viewport:{width,height:950}});
    page.setDefaultTimeout(7000);
    const errors = [], requests = [];
    page.on('pageerror', e => errors.push(e.message));
    page.on('request', r => { if (/^https?:/.test(r.url()) && r.url() !== url) requests.push(r.url()); });
    await page.clock.install();
    await page.goto(url);
    const press = (key) => page.keyboard.press(key);
    const control = (id) => page.locator(`#tv [data-id="${id}"]`);
    const active = () => page.evaluate(() => document.activeElement.dataset.id);
    const expectActive = async (id) => assert.equal(await active(), id, `Focus at ${width}px`);
    const route = () => page.locator('#tv').getAttribute('data-route');
    async function geometry() {
      await page.evaluate(() => new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve))));
      const [tv,stage] = await Promise.all(['#tv','#stage'].map(s => page.locator(s).boundingBox()));
      assert.ok(tv.width <= stage.width+1 && tv.height <= stage.height+1);
      assert.ok(Math.abs(tv.width / tv.height - 16/9) < .01);
      assert.ok(Math.abs(tv.x + tv.width/2 - stage.x - stage.width/2) < 1);
      assert.equal(await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth), 0);
      await page.locator('img').evaluateAll(imgs => Promise.all(imgs.map(img => img.decode())));
    }
    for (const [name, focus] of [['rail','video-0'],['hero','spotlight'],['grid','video-0']]) {
      await page.locator(`[data-layout="${name}"]`).click();
      await expectActive(focus);
      await geometry();
      assert.equal(await route(), 'Home');
      assert.equal(await page.locator('#tv :focus').evaluate(el => getComputedStyle(el).outlineStyle), 'solid');
      if (capture && width === 1360) await page.screenshot({path:`${capture}-${name}.png`});
      if (name !== 'hero') { await press('ArrowRight'); await expectActive('video-1'); }
      await press('Enter');
      assert.equal(await route(), 'Player');
      await expectActive('toggle');
      await press('Enter');
      assert.equal(await control('toggle').innerText(), 'Play');
      await page.clock.runFor(1200);
      assert.match(await page.locator('.time').innerText(), /^0:00 /);
      await press('ArrowRight'); await expectActive('forward'); await press('Enter');
      assert.match(await page.locator('.time').innerText(), /^0:10 /);
      if (capture && width === 1360 && name === 'hero') await page.screenshot({path:`${capture}-player.png`});
      await press('Escape');
      await expectActive(name === 'hero' ? focus : 'video-1');
    }
    await page.locator('[data-layout=rail]').click();
    await press('ArrowLeft'); await expectActive('nav-Home');
    await press('ArrowDown'); await expectActive('nav-Search');
    await press('Enter'); await expectActive('edit');
    await press('Enter'); await expectActive('key-A');
    await press('ArrowRight'); await expectActive('key-B');
    await press('ArrowDown'); await expectActive('key-K');
    await press('Enter'); await press('Escape'); await expectActive('edit');
    assert.match(await control('edit').innerText(), /Enter a title/);
    await press('Enter'); await press('Enter');
    await control('submit').click();
    assert.equal(await control('edit').innerText(), 'A');
    assert.ok(await page.locator('.tile').count() > 0);
    await control('nav-Subscriptions').click();
    await press('ArrowRight'); await expectActive('channel-1'); await press('Enter');
    assert.deepEqual(await page.locator('.tile b').allTextContents(), ['A better morning ritual']);
    await control('nav-History').click();
    assert.equal(await route(), 'History');
    await control('settings').click();
    assert.equal(await route(), 'Settings');
    await press('Escape'); await expectActive('settings');
    assert.equal(await route(), 'History');
    if (width === 1360) {
      await page.locator('#fullscreen').click();
      await page.waitForFunction(() => document.fullscreenElement?.id === 'stage');
      await geometry();
      await page.locator('#exit-fullscreen').click();
      await page.waitForFunction(() => !document.fullscreenElement);
      await page.waitForFunction(() => document.activeElement.id === 'fullscreen');
    }
    assert.deepEqual(errors, []);
    assert.deepEqual(requests, []);
    await page.close();
    console.log(`Passed ${width}px: all layouts, remote focus, player, search, subscriptions, Settings, offline assets${width === 1360 ? ', fullscreen' : ''}`);
  }
} finally { await browser.close(); }
