import assert from 'node:assert/strict';
import { chromium } from 'playwright';

const url = process.argv[2] || new URL('index.html', import.meta.url).href;
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH || '/opt/data/.local/bin/chromium' });
try {
  for (const width of [1100, 800, 360, 320]) {
    const page = await browser.newPage({ viewport: { width, height: 900 } });
    const errors = [], external = [];
    page.on('pageerror', e => errors.push(e.message));
    page.on('request', request => {
      if (new URL(request.url()).origin !== new URL(url).origin) external.push(request.url());
    });
    await page.goto(url);
    {
      const study = page.locator('.study');
      const button = name => study.getByRole('button', { name, exact:true });
      const dialog = study.getByRole('dialog', { name: 'Manage identities for Alex Morgan' });
      const more = button('More options for Alex Morgan');
      const rows = study.locator('.identity-group .identity');
      const trigger = study.locator('.trigger');
      const manage = async () => {
        await more.click();
        await page.keyboard.press('Enter');
        assert.ok(await dialog.isVisible());
        assert.ok(await dialog.evaluate(element => {
          const bounds = element.getBoundingClientRect(), stage = element.closest('.stage').getBoundingClientRect();
          return bounds.left >= stage.left && bounds.right <= stage.right && bounds.top >= stage.top && bounds.bottom <= stage.bottom;
        }));
      };
      const close = async () => {
        await page.keyboard.press('Escape');
        assert.ok(!(await dialog.isVisible()));
        assert.ok(await more.evaluate(el => el === document.activeElement));
      };
      assert.ok(await dialog.isVisible());
      if (width === 1100 && process.env.INITIAL_SHOT) await page.screenshot({ path: process.env.INITIAL_SHOT, fullPage: true });
      await button('Close identity manager').click();
      assert.ok(!(await dialog.isVisible()));
      assert.equal(await rows.count(), 2);
      await rows.first().click();
      assert.match(await trigger.innerText(), /Studio Notes/);
      await trigger.click();
      await manage();
      await button('Hide Studio Notes').click();
      assert.match(await study.locator('.feedback').innerText(), /only visible identity.*now using Alex Morgan/);
      assert.equal(await button('Hide Alex Morgan').count(), 0);
      assert.ok(await button('Show Studio Notes').isVisible());
      const hiddenRow = dialog.locator('.section-label').filter({ hasText:'Hidden from account picker' }).locator('+ .editrow');
      assert.equal(await hiddenRow.locator('b').innerText(), 'Studio Notes');
      if (width === 1100 && process.env.STATE_SHOT) await page.screenshot({ path: process.env.STATE_SHOT, fullPage: true });
      await button('Done').click();
      assert.ok(!(await dialog.isVisible()));
      assert.ok(await more.evaluate(el => el === document.activeElement));
      assert.equal(await rows.count(), 0);
      assert.equal(await study.locator('.picker .tag').count(), 1);
      assert.deepEqual(await study.locator('.picker small').allTextContents(), ['Google login', 'Google login']);
      assert.match(await trigger.innerText(), /Alex Morgan/);
      await manage();
      await button('Show Studio Notes').click();
      await button('Make Studio Notes default').click();
      await close();
      assert.equal(await rows.count(), 2);
      assert.match(await rows.first().innerText(), /Default/);
      assert.equal(await rows.last().getAttribute('aria-pressed'), 'true');
      await button('Switch to Jamie Chen').click();
      await trigger.click();
      await button('Switch to Alex Morgan').click();
      assert.match(await trigger.innerText(), /Studio Notes/);
      await trigger.click();
      await manage();
      await button('Hide Studio Notes').click();
      assert.match(await study.locator('.edit').innerText(), /Alex Morgan\s+Default/);
      await close();
      assert.equal(await rows.count(), 0);
      const {scroll, client, overflow} = await page.evaluate(() => {
        const {scrollWidth:scroll, clientWidth:client} = document.documentElement;
        const overflow = [...document.querySelectorAll('body *')].filter(el => el.getBoundingClientRect().right > client).map(el => `${el.tagName}.${el.className}`);
        return {scroll, client, overflow};
      });
      assert.equal(scroll, client, `${width}px: ${overflow.join(', ')}`);
    }
    assert.deepEqual(errors, []);
    assert.deepEqual(external, []);
    await page.close();
    console.log(`PASS ${width}px · separate dialog, default, hide/show, fallback, keyboard and layout`);
  }
} finally {
  await browser.close();
}
