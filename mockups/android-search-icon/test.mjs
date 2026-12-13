import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { chromium } from 'playwright';

const url = pathToFileURL(process.argv[2]).href;
const browser = await chromium.launch({ executablePath: process.argv[3] });
try {
  const page = await browser.newPage({ viewport: { width: 1160, height: 850 } });
  const remote = [], errors = [];
  page.on('request', r => { if (/^https?:/.test(r.url())) remote.push(r.url()); });
  page.on('pageerror', error => errors.push(error.message));
  await page.goto(url);
  const home = page.getByRole('region',{name:'Home preview'}), history = page.getByRole('region',{name:'History preview'});
  const hInput = home.getByRole('textbox',{name:'Search YouTube'}), histInput = history.getByRole('textbox',{name:'Search loaded History'});
  assert.equal(await page.getByRole('textbox').count(),0);
  assert.ok(await home.getByRole('heading',{name:'Recommended'}).isVisible());
  assert.equal(await history.locator('.history .card').count(),8);
  assert.ok(await home.boundingBox().then(async left => left.x + left.width <= (await history.boundingBox()).x));
  const offset = await home.locator('.viewport').evaluate(el => { el.scrollTop = 100; return el.scrollTop; });
  const railOffset = await home.locator('.rail').first().evaluate(el => { el.scrollLeft = 80; return el.scrollLeft; });
  assert.ok(offset > 0 && railOffset > 0);
  await home.getByRole('button',{name:'Open search: Search YouTube'}).click();
  assert.equal(await hInput.evaluate(el => el === document.activeElement),true);
  await hInput.fill('Final Fantasy');
  assert.ok(await home.getByRole('heading',{name:'Recommended'}).isVisible());
  await hInput.press('Enter');
  assert.ok(await home.getByRole('heading',{name:'Results for “Final Fantasy”'}).isVisible());
  assert.equal(await home.locator('.results .card').count(),2);
  const video = home.locator('.results .card').first();
  await video.click();
  assert.ok(await page.getByRole('dialog').isVisible());
  await page.getByRole('button',{name:'Close video'}).click();
  await page.waitForFunction(() => document.activeElement?.matches('[data-start=Home] .results .card'));
  await hInput.fill('does not exist');
  await home.getByRole('button',{name:'Submit search'}).click();
  assert.ok(await home.getByText('Try a different title or channel.').isVisible());
  await home.getByRole('button',{name:'Close search'}).click();
  assert.equal(await hInput.count(),0);
  assert.equal(await home.getByRole('button',{name:'Open search: Search YouTube'}).evaluate(el => el === document.activeElement),true);
  assert.equal(await home.locator('.viewport').evaluate(el => el.scrollTop),offset);
  assert.equal(await home.locator('.rail').first().evaluate(el => el.scrollLeft),railOffset);

  await history.getByRole('button',{name:'Open search: Search loaded History'}).click();
  assert.equal(await histInput.evaluate(el => el === document.activeElement),true);
  assert.equal(await history.getByRole('button',{name:'Submit search'}).count(),0);
  await histInput.fill('Final Fantasy');
  assert.equal(await history.locator('.results .card').count(),1);
  assert.ok(await history.getByText('1 match in loaded History').isVisible());
  await histInput.fill('does not exist');
  assert.ok(await history.getByText('No loaded videos match.').isVisible());
  await history.getByRole('button',{name:'Clear query'}).click();
  assert.ok(await history.locator('.history').isVisible());
  await histInput.press('Escape');
  assert.equal(await histInput.count(),0);
  await history.getByRole('button',{name:'Subscriptions'}).click();
  assert.equal(await history.getByRole('button',{name:/open search/i}).count(),0);
  await history.getByRole('button',{name:'History'}).click();
  assert.ok(await history.getByRole('button',{name:'Open search: Search loaded History'}).isVisible());

  for (const width of [320,390]) {
    await page.setViewportSize({width,height:800});
    for (const panel of [home,history]) {
      await panel.getByRole('button',{name:/open search/i}).click();
      await panel.getByRole('textbox').fill('Final Fantasy');
      await panel.locator('.searchclip').evaluate(node => Promise.all(node.parentNode.getAnimations().map(a => a.finished)));
      assert.ok(await panel.locator('.searchbox').evaluate(el => {
        const bounds = el.getBoundingClientRect(), field = el.querySelector('input').getBoundingClientRect();
        return bounds.left >= 0 && bounds.right <= innerWidth && field.width >= 135;
      }));
      await panel.getByRole('button',{name:'Close search'}).click();
    }
    assert.equal(await page.evaluate(() => document.documentElement.scrollWidth),width);
  }
  assert.ok(await page.locator('.phone img').evaluateAll(imgs => imgs.every(i => i.naturalWidth > 0)));
  assert.deepEqual(errors,[]);
  assert.deepEqual(remote,[]);
  console.log('Passed: offline standalone file, both search flows, focus and scroll return, video round trip, subscriptions, 320/390px layouts.');
} finally { await browser.close(); }
