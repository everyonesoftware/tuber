import assert from 'node:assert/strict';
import { test } from 'node:test';
import { pathToFileURL } from 'node:url';
import { chromium } from 'playwright';

const path = process.argv[2] || process.env.TV_ACCOUNTS_HTML;
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH });
try {
  for (const width of [1360, 760, 360]) {
    await test(`Account flow, focus and TV geometry at ${width}px`, async () => {
      const page = await browser.newPage({ viewport: { width, height: 960 } });
      try {
        const requests = [], errors = [];
        page.on('request', r => { if (/^https?:/.test(r.url())) requests.push(r.url()); });
        page.on('pageerror', err => errors.push(err.message));
        await page.goto(pathToFileURL(path).href);
        const press = key => page.keyboard.press(key);
        const scene = id => page.locator(`[data-scene=${id}]`).click();
        async function at(state, focus) {
          assert.equal(await page.locator('#tv').getAttribute('data-state'), state);
          assert.equal(await page.evaluate(() => document.activeElement.id), focus);
          assert.equal(await page.locator('#tv :focus').evaluate(el => getComputedStyle(el).outlineStyle), 'solid');
          await page.locator('img').evaluateAll(imgs => Promise.all(imgs.map(img => img.decode())));
          const [tv, stage] = await Promise.all(['#tv', '.stage'].map(s => page.locator(s).boundingBox()));
          assert.ok(Math.abs(tv.width - stage.width) < 1 && Math.abs(tv.height - stage.height) < 1);
          assert.equal(await page.evaluate(() => document.documentElement.scrollWidth - document.documentElement.clientWidth), 0);
        }
        async function shot(name) {
          if (width === 1360 && process.env.CAPTURE) await page.screenshot({ path: `${process.env.CAPTURE}-${name}.png` });
        }
        await at('entry', 'start'); await shot('signed-out');
        await press('ArrowRight'); await press('Enter'); await at('guest', 'settings');
        await press('Escape'); await at('entry', 'guest');
        await press('ArrowLeft'); await press('Enter'); await at('pair', 'cancel-pair'); await shot('pair');
        const qr = page.getByRole('img', { name: 'QR code for youtube.com/activate' });
        assert.equal(await qr.count(), 1);
        assert.equal(await qr.evaluate(img => img.tabIndex), -1);
        const [qrBox, actionBox, footerBox] = await Promise.all([
          qr.boundingBox(), page.locator('#approve').boundingBox(), page.locator('.tv-footer').boundingBox(),
        ]);
        assert.ok(Math.abs(qrBox.width - qrBox.height) < 1);
        assert.ok(qrBox.y + qrBox.height < actionBox.y);
        assert.ok(actionBox.y + actionBox.height < footerBox.y);
        const firstCode = await page.locator('.code strong').innerText();
        await press('Escape'); await at('entry', 'start');
        await scene('expired'); await at('expired', 'retry'); await shot('expired');
        assert.equal(await qr.count(), 0);
        await press('Enter'); await at('pair', 'cancel-pair');
        assert.equal(await qr.count(), 1);
        assert.notEqual(await page.locator('.code strong').innerText(), firstCode);
        await press('ArrowRight'); await press('Enter'); await at('choose', 'alex'); await shot('pick-profile');
        await press('ArrowDown'); await press('Enter'); await at('connected', 'switch'); await shot('signed-in');
        assert.match(await page.locator('.profile').innerText(), /Trail Studio/);
        await press('Enter'); await at('choose', 'studio');
        await press('Escape'); await at('connected', 'switch');
        await press('ArrowRight'); await press('Enter'); await at('remove', 'keep'); await shot('sign-out');
        await press('Enter'); await at('connected', 'signout');
        await press('Enter'); await press('ArrowRight'); await press('Enter'); await at('entry', 'start');
        const avatar = page.locator('#account-avatar');
        assert.equal(await avatar.count(), 0);
        await scene('connected'); await at('connected', 'switch');
        const [wordmark, avatarBox] = await Promise.all([
          page.locator('.tv-head > span').first().boundingBox(), avatar.boundingBox(),
        ]);
        assert.ok(avatarBox.x > wordmark.x + wordmark.width && avatarBox.x - wordmark.x - wordmark.width < 24);
        await press('ArrowUp'); await at('connected', 'account-avatar'); await shot('account-avatar');
        await press('Enter'); await at('accounts', 'login-first'); await shot('switch-accounts');
        assert.match(await page.locator('.status').innerText(), /Active/);
        await press('Escape'); await at('connected', 'account-avatar');
        await avatar.click(); await at('accounts', 'login-first');
        await press('ArrowDown'); await at('accounts', 'login-second');
        await press('Enter'); await at('connected', 'account-avatar');
        assert.match(await avatar.getAttribute('aria-label'), /Jamie Chen/);
        await press('Enter'); await at('accounts', 'login-second');
        await press('ArrowUp'); await press('Enter'); await at('connected', 'account-avatar');
        assert.match(await avatar.getAttribute('aria-label'), /Trail Studio/);
        await page.locator('#signout').click(); await at('remove', 'keep');
        await press('ArrowRight'); await press('Enter'); await at('connected', 'account-avatar');
        assert.match(await avatar.getAttribute('aria-label'), /Jamie Chen/);
        await press('Enter'); await at('accounts', 'login-second');
        assert.equal(await page.locator('#login-first').count(), 0);
        await page.locator('#add').click(); await at('pair', 'cancel-pair');
        await press('Escape'); await at('accounts', 'add');
        await press('Enter'); await at('pair', 'cancel-pair');
        await press('ArrowRight'); await press('Enter'); await at('choose', 'alex');
        await press('Enter'); await at('connected', 'switch');
        await press('ArrowUp'); await press('Enter'); await at('accounts', 'login-first');
        assert.equal(await page.locator('.account-rows button').count(), 2);
        assert.deepEqual(requests, []);
        assert.deepEqual(errors, []);
      } finally { await page.close(); }
    });
  }
} finally { await browser.close(); }
