import assert from 'node:assert/strict';
import { chromium } from 'playwright';

const file = new URL('./Tuber-Home-Search.html', import.meta.url).href;
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH });
const screenshotDir = process.env.TUBER_SCREENSHOTS;
try {
  const urls = [file, ...process.argv.slice(2)];
  for (const url of urls) {
    for (const width of [1080, 390, 320]) {
      const page = await browser.newPage({ viewport: { width, height: 860 }, isMobile: width < 500, hasTouch: width < 500 });
      const errors = [], external = [];
      page.on('pageerror', error => errors.push(error.message));
      page.on('request', request => { if (/^https?:/.test(request.url()) && request.url() !== url) external.push(request.url()); });
      await page.goto(url);
      assert.equal(page.url(),url);
      const query = page.locator('#query'), rail = page.locator('.rail').first(), viewport = page.locator('#viewport');
      const overflow = () => page.evaluate(() => document.documentElement.scrollWidth > document.documentElement.clientWidth);
      const decode = async selector => page.locator(selector).evaluateAll(async images => {
        await Promise.all(images.map(image => image.decode()));
        return images.length > 0 && images.every(image => image.naturalWidth > 0);
      });
      assert.equal(await query.inputValue(),'');
      assert.ok(await page.getByRole('heading',{ name:'Recommended' }).isVisible());
      assert.ok(await decode('#mark, #browse img'));
      assert.equal(await overflow(),false);
      if (url === file && width === 1080 && screenshotDir) await page.screenshot({ path: `${screenshotDir}/Tuber-Home-Browse.png`, fullPage: true });
      await rail.evaluate(node => { node.scrollLeft = 185; });
      await viewport.evaluate(node => { node.scrollTop = 110; });
      const offset = await viewport.evaluate(node => node.scrollTop);
      assert.ok(offset > 0);
      await page.getByRole('button',{name:'Open search'}).click();
      assert.ok(await query.evaluate(node => node === document.activeElement));
      assert.ok(!await page.getByRole('heading',{name:'Recommended'}).isVisible());
      await query.fill('Final Fantasy');
      await query.press('Enter');
      assert.equal(await page.locator('.result').count(),2);
      assert.match(await page.locator('.result').first().innerText(),/FINAL FANTASY VI/);
      assert.match(await page.locator('.result').last().innerText(),/Final Fantasy X/);
      assert.ok(await decode('#list img'));
      assert.ok(await page.getByRole('button',{name:'Home',exact:true}).isVisible());
      assert.equal(await overflow(),false);
      const field = await page.locator('.query').boundingBox(), clear = await page.locator('#clear').boundingBox(), send = await page.locator('#submit').boundingBox();
      assert.ok(clear.width >= 48 && send.width >= 48 && send.x + send.width <= field.x + field.width);
      if (url === file && width === 1080 && screenshotDir) {
        await page.mouse.move(0,0);
        await page.screenshot({ path: `${screenshotDir}/Tuber-Home-Results.png`, fullPage: true });
      }
      const first = page.locator('.result').first();
      await first.click();
      await page.getByRole('dialog').waitFor();
      assert.ok(await decode('#player-art img'));
      await page.keyboard.press('Escape');
      await page.getByRole('dialog').waitFor({state:'hidden'});
      await page.waitForFunction(() => document.activeElement === document.querySelector('.result'));
      assert.equal(await query.inputValue(),'Final Fantasy');
      await page.getByRole('button',{name:'Back to Home feed'}).click();
      assert.equal(await viewport.evaluate(node => node.scrollTop),offset);
      assert.equal(await rail.evaluate(node => node.scrollLeft),185);
      assert.ok(await page.getByRole('button',{name:'Open search'}).evaluate(node => node === document.activeElement));
      await page.getByRole('button',{name:'Open search'}).click();
      await page.getByRole('button',{name:'NBA',exact:true}).click();
      assert.equal(await page.locator('.result').count(),2);
      assert.ok((await page.locator('.result').allInnerTexts()).every(text => /NBA/.test(text)));
      await page.getByRole('button',{name:'Clear query'}).click();
      await query.fill('no match on this planet');
      await page.getByRole('button',{name:'Submit search'}).click();
      assert.ok(await page.getByRole('heading',{name:/No results/}).isVisible());
      await page.getByRole('button',{name:'Edit search'}).click();
      assert.equal(await query.evaluate(node => node.selectionEnd - node.selectionStart),'no match on this planet'.length);
      await query.press('Escape');
      assert.ok(await page.getByRole('heading',{name:'Recommended'}).isVisible());
      await page.locator('[data-stage=results]').click();
      assert.equal(await page.locator('.result').count(),2);
      await page.locator('[data-stage=browse]').click();
      assert.ok(await page.getByRole('heading',{name:'Recommended'}).isVisible());
      assert.deepEqual(errors,[]);
      assert.deepEqual(external,[]);
      await page.close();
      console.log(`PASS ${url} at ${width}px`);
    }
  }
} finally { await browser.close(); }
