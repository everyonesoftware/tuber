import assert from 'node:assert/strict';
import {join} from 'node:path';
import {chromium} from 'playwright';

const browser = await chromium.launch({executablePath: process.env.CHROMIUM_PATH || undefined});
const offline = new URL('./index.html', import.meta.url).href;
const output = process.argv[2];
const errors = [], requests = [];
try {
  const reopen = await browser.newPage();
  await reopen.clock.install();
  await reopen.goto(offline);
  await reopen.evaluate(() => {
    const scope = document.querySelector('[data-kind=details]');
    const click = selector => scope.querySelector(selector).click();
    click('.details [data-cmd=save]');
  });
  await reopen.clock.runFor(650);
  await reopen.evaluate(() => {
    const scope = document.querySelector('[data-kind=details]');
    const click = selector => scope.querySelector(selector).click();
    click('[data-id="1"]');
    click('.panel [data-cmd=close]');
    click('.details [data-cmd=save]');
  });
  const reopenedRow = reopen.locator('[data-kind=details] [data-id="1"]');
  await reopen.clock.runFor(650);
  assert.equal(await reopenedRow.count(), 0, 'Do not show stale memberships while a write is pending');
  await reopen.clock.runFor(2300);
  assert.equal(await reopenedRow.getAttribute('aria-checked'), 'true', 'Reopened picker reads the settled write');
  await reopen.close();
  const page = await browser.newPage({viewport:{width:1120,height:900},hasTouch:true});
  page.on('pageerror', error => errors.push(error.message));
  page.on('request', request => { if (/^https?:/.test(request.url())) requests.push(request.url()); });
  await page.goto(offline);
  const A = page.getByRole('region',{name:'In the player controls'});
  const B = page.getByRole('region',{name:'Beside the video details'});
  const like = scope => scope.locator('[data-cmd=like]:visible');
  const save = scope => scope.locator('[data-cmd=save]:visible');
  const button = (scope,name) => scope.getByRole('button',{name,exact:true});
  const list = (scope,name) => scope.getByRole('checkbox',{name});
  const is = async (target,key,value) => {
    await page.waitForFunction(([selector, attribute, expected]) => {
      const nodes = [...document.querySelectorAll(selector)];
      return nodes.find(node=>node.getClientRects().length)?.getAttribute(attribute)===expected;
    }, [target,key,value]);
  };
  const likeB = '[data-kind=details] .account.details [data-cmd=like]';
  async function checkDetailsIcons() {
    const copy = await B.locator('.metadata-copy').boundingBox();
    const likeBox = await like(B).boundingBox(), saveBox = await save(B).boundingBox();
    assert.ok(likeBox.x >= copy.x + copy.width && saveBox.x >= likeBox.x + likeBox.width);
    assert.ok(Math.abs(likeBox.y + likeBox.height/2 - (copy.y + copy.height/2)) < 1);
    for (const target of [like(B),save(B)]) {
      const box = await target.boundingBox();
      assert.ok(box.width >= 48 && box.height >= 48);
      assert.equal((await target.textContent()).trim(),'');
      assert.equal(await target.locator('svg').count(),1);
      assert.ok(await target.getAttribute('aria-label'));
    }
  }
  await checkDetailsIcons();
  async function checkRoll(target, shape) {
    const stripe = target.locator('.roll-window rect');
    const actual = await stripe.evaluate(rect => {
      const [animation] = rect.getAnimations();
      const {duration, iterations} = animation.effect.getTiming();
      animation.pause();
      const positions = [0, 400, 800].map(time => {
        animation.currentTime = time;
        const {m41,m42} = new DOMMatrix(getComputedStyle(rect).transform);
        return [m41,m42];
      });
      animation.play();
      return {duration, repeats:iterations===Infinity, positions, clip:rect.parentElement.getAttribute('clip-path')};
    });
    assert.deepEqual(actual,{duration:800,repeats:true,positions:[[0,0],[0,-11],[0,0]],clip:`url(#roll-${shape})`});
  }
  if (output) await page.screenshot({path:join(output,'Tuber-Android-Like-Save-Comparison.png'),fullPage:true});
  // Hold only this simulated write, not the browser's rendering clock.
  await like(B).evaluate(button => {
    const schedule = window.setTimeout;
    try {
      window.setTimeout = callback => { window.finishFixtureLike = callback; };
      button.click();
    } finally { window.setTimeout = schedule; }
  });
  assert.equal(await like(B).getAttribute('aria-busy'),'true');
  await checkRoll(like(B),'like');
  const frame = async time => {
    await like(B).locator('.roll-window rect').evaluate(async (rect,t) => {
      const [animation] = rect.getAnimations();
      animation.pause();
      await animation.ready;
      animation.currentTime = t;
      await new Promise(resolve => requestAnimationFrame(() => requestAnimationFrame(resolve)));
    },time);
    const png = await like(B).locator('svg').screenshot();
    return await page.evaluate(async base64 => {
      const image = new Image(); image.src=`data:image/png;base64,${base64}`; await image.decode();
      const canvas = document.createElement('canvas'); canvas.width=image.width; canvas.height=image.height;
      const ctx = canvas.getContext('2d'); ctx.drawImage(image,0,0);
      const pixels = ctx.getImageData(0,0,image.width,image.height).data;
      const accent = [];
      for (let i=0;i<pixels.length;i+=4) {
        if (pixels[i]===200 && pixels[i+1]===223 && pixels[i+2]===159) accent.push(i/4);
      }
      return {accent,width:image.width};
    },png.toString('base64'));
  };
  const firstFrame = await frame(0), movedFrame = await frame(200), repeatedFrame = await frame(800);
  assert.ok(firstFrame.accent.length && movedFrame.accent.length && repeatedFrame.accent.length, 'each phase must paint an accent stripe');
  const top = frame => Math.floor(frame.accent[0]/frame.width);
  assert.ok(top(movedFrame)<top(firstFrame),'accent pixels must move upward');
  assert.ok(Math.abs(top(firstFrame)-top(repeatedFrame))<=1,'the accent stripe must return to its starting position');
  await page.evaluate(() => { window.finishFixtureLike(); delete window.finishFixtureLike; });
  await is(likeB,'aria-pressed','true');
  assert.equal(await like(B).locator('.roll-window').isVisible(),false);
  await checkDetailsIcons();
  assert.equal(await like(A).getAttribute('aria-pressed'),'false');
  await like(B).press('Enter');
  await is(likeB,'aria-pressed','false');

  await save(B).tap();
  await B.getByText('Loading playlists…').waitFor();
  const watch = list(B,/Watch Later/), weekend = list(B,/Weekend watches/);
  await watch.waitFor();
  assert.equal(await watch.getAttribute('aria-checked'),'false');
  assert.equal(await weekend.getAttribute('aria-checked'),'true');
  if (output) await page.screenshot({path:join(output,'Tuber-Android-Like-Save.png'),fullPage:true});
  await watch.tap();
  assert.equal(await watch.getAttribute('aria-busy'),'true');
  assert.equal(await watch.getAttribute('aria-checked'),'false');
  await checkRoll(watch,'save');
  await is('[data-kind=details] [data-id="1"]','aria-checked','true');
  await watch.tap();
  await is('[data-kind=details] [data-id="1"]','aria-checked','false');
  await weekend.tap();
  await is('[data-kind=details] .account.details [data-cmd=save]','data-on','false');
  await page.keyboard.press('Escape');
  assert.ok(await save(B).evaluate(el=>el===document.activeElement));
  await save(B).tap();
  await button(B,'New playlist').tap();
  assert.equal(await B.getByLabel('Visibility').inputValue(),'Private');
  assert.equal(await button(B,'Create').isEnabled(),false);
  await B.getByLabel('Title').fill('Canceled title');
  await page.keyboard.press('Escape');
  assert.equal(await list(B,/Canceled title/).count(),0);
  assert.ok(await button(B,'New playlist').evaluate(el=>el===document.activeElement));
  await button(B,'New playlist').tap();
  await B.getByLabel('Title').fill('Forest trails');
  await button(B,'Create').tap();
  await list(B,/Forest trails/).waitFor();
  assert.equal(await list(B,/Forest trails Private/).getAttribute('aria-checked'),'true');
  await button(B,'Close Save picker').tap();

  await page.getByLabel('Simulated write result').selectOption('unknown');
  await like(B).tap();
  await B.locator('.notice').filter({hasText:'Like change not confirmed.'}).waitFor();
  assert.equal(await like(B).getAttribute('aria-pressed'),null);
  await button(B,'Dismiss Like message').tap();
  await like(B).tap();
  await is(likeB,'aria-pressed','true');
  await save(B).tap();
  await button(B,'New playlist').tap();
  await B.getByLabel('Title').fill('May already exist');
  await button(B,'Create').tap();
  await B.getByText(/may have been created/).waitFor();
  assert.equal(await button(B,'New playlist').count(),0);
  await button(B,'Reload playlists').tap();
  await list(B,/May already exist/).waitFor();
  assert.equal(await list(B,/May already exist/).count(),1);
  await button(B,'Close Save picker').tap();

  await button(B,'Fullscreen').tap();
  assert.ok(await B.locator('.dock [data-cmd=like]').isVisible());
  assert.equal(await B.locator('.details [data-cmd=like]').isVisible(),false);
  assert.equal(await like(B).getAttribute('aria-pressed'),'true');
  await page.getByLabel('Appearance').selectOption('ember');
  await save(B).tap();
  await watch.waitFor();
  await watch.tap();
  await button(B,'Reload playlists').waitFor();
  await button(B,'Reload playlists').tap();
  await watch.waitFor();
  assert.equal(await watch.getAttribute('aria-checked'),'true');
  await page.keyboard.press('Escape');
  if (output) {
    await page.getByRole('button',{name:'Reset demos'}).click();
    await save(B).tap();
    await watch.waitFor();
    await B.screenshot({path:join(output,'Tuber-Android-Like-Save-Fullscreen.png')});
    await page.keyboard.press('Escape');
  }
  await button(B,'Exit fullscreen').tap();
  assert.ok(await B.locator('.details [data-cmd=like]').isVisible());

  for (const width of [320, 412, 741]) {
    await page.setViewportSize({width,height:820});
    for (const orientation of ['portrait','landscape']) {
      await page.getByLabel('Layout').selectOption(orientation);
      assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth === document.documentElement.clientWidth));
      if (orientation === 'portrait') await checkDetailsIcons();
      for (const scope of [A,B]) {
        const target = await save(scope).boundingBox();
        assert.ok(target.width>=48 && target.height>=48);
        await save(scope).tap();
        await list(scope,/Watch Later/).waitFor();
        const phone = await scope.locator('.phone').boundingBox(), panel = await scope.getByRole('dialog').boundingBox();
        assert.ok(panel.x >= phone.x && panel.x+panel.width <= phone.x+phone.width+1);
        assert.ok(panel.y >= phone.y && panel.y+panel.height <= phone.y+phone.height+1);
        await button(scope,'Close Save picker').tap();
      }
    }
  }
  await page.getByLabel('Layout').selectOption('portrait');
  await page.emulateMedia({reducedMotion:'reduce'});
  await page.waitForFunction(() => matchMedia('(prefers-reduced-motion: reduce)').matches);
  await like(B).tap();
  assert.equal(await like(B).getAttribute('aria-busy'),'true');
  const motion = await like(B).locator('.roll-window rect').evaluate(rect => getComputedStyle(rect).animationName);
  assert.equal(motion,'none');
  assert.deepEqual(errors,[]);
  assert.deepEqual(requests,[]);
  console.log('PASS: rendered vertical roll and seamless repeat, reduced motion, Like and playlist flows, fullscreen, and narrow layouts; no network traffic.');
} finally {
  await browser.close();
}
