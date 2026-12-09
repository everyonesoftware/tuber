import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { chromium } from 'playwright';

const target = process.argv[2];
const url = target?.startsWith('/') ? pathToFileURL(target).href : target ?? new URL('index.html', import.meta.url).href;
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH || '/opt/data/.local/bin/chromium' });
try {
  for (const width of [1000, 620, 390, 320]) {
    const page = await browser.newPage({ viewport: { width, height: 900 }, reducedMotion: width === 320 ? 'reduce' : 'no-preference' });
    const errors = [], requests = [];
    page.on('pageerror', error => errors.push(error.message));
    page.on('request', req => { if (/^https?:/.test(req.url())) requests.push(req.url()); });
    await page.clock.install();
    await page.goto(url);
    const like = page.locator('#like'), save = page.locator('#save'), picker = page.getByRole('dialog');
    const watch = page.getByRole('checkbox', { name: 'Watch Later' });
    const focus = locator => locator.evaluate(el => el === document.activeElement);
    const timer = () => page.clock.runFor(1400);
    const replay = () => page.getByRole('button', { name: 'Replay video loading' }).click();
    const select = page.getByRole('combobox', { name: 'Simulated confirmation' });
    assert.ok(await like.isVisible());
    if (width === 1000 && process.env.ACCOUNT_FEEDBACK_SHOT) await page.screenshot({ path: process.env.ACCOUNT_FEEDBACK_SHOT, fullPage: true });
    await replay();
    assert.equal(await like.isVisible(), false);
    assert.equal(await save.isVisible(), false);
    assert.equal(await page.locator('#transport').isVisible(), false);
    assert.equal(await picker.isVisible(), false);
    assert.equal(await page.locator('#notice').isVisible(), false);
    assert.equal(await page.locator('#loading').innerText(), 'Loading video…');
    await page.clock.runFor(1650);
    assert.ok(await like.isVisible());
    assert.ok(await save.isVisible());
    assert.equal(await page.locator('#loading').isVisible(), false);
    const collection = page.getByRole('combobox', { name: 'Animation collection' });
    assert.equal(await collection.inputValue(), 'fill');
    const variants = [
      ['Roll', '.fill-roll', 'transform'], ['Sweep', '.fill-sweep', 'transform'], ['Pulse', '.fill-pulse', 'opacity']
    ];
    const glyph = (button, group) => button.locator('svg').evaluate((svg, group) => {
      const { width, height } = svg.getBoundingClientRect();
      const shapes = [...(group ? svg.querySelector(group) : svg).children];
      return { width, height, shapes: shapes.map(el => {
        const { x, y, width, height } = el.getBBox();
        const { a, b, c, d, e, f } = el.getCTM();
        return [el.tagName, x, y, width, height, a, b, c, d, e, f];
      }) };
    }, group);
    const likeOutline = await glyph(like, null);
    const saveOutline = await glyph(save, null);
    for (const [variant, marker, property] of variants) {
      await page.locator('[data-variant="' + variant + '"]').click();
      const sample = page.locator(`[data-variant="${variant}"] ${marker}`).first();
      if (width !== 320) {
        assert.ok(await sample.evaluate((el, property) => {
          const [animation] = el.getAnimations();
          animation.pause();
          animation.currentTime = 0;
          const start = getComputedStyle(el)[property];
          animation.currentTime = 230;
          const later = getComputedStyle(el)[property];
          animation.play();
          return start !== later;
        }, property), `${variant} must visibly change over time`);
        if (variant === 'Roll') {
          const roll = await sample.evaluate(el => {
            const [loop] = el.getAnimations();
            loop.pause();
            const { duration } = loop.effect.getComputedTiming();
            const bands = [...el.querySelectorAll('rect')].map(rect => {
              const { y, height } = rect.getBBox();
              return { y, height };
            });
            const frames = [0, .25, .5, .999, 1, 1.25].map(phase => {
              loop.currentTime = phase * duration;
              return new DOMMatrixReadOnly(getComputedStyle(el).transform).m42;
            });
            loop.play();
            return { bands, frames };
          });
          const [first, second] = roll.bands;
          const [start, quarter, middle, beforeWrap, wrap, nextQuarter] = roll.frames;
          assert.equal(first.height, second.height);
          assert.ok(first.height > 0 && first.height < 12, 'moving band must not be a growing fill');
          assert.ok(start > quarter && quarter > middle && middle > beforeWrap);
          assert.ok(Math.abs(first.y + wrap - (second.y + beforeWrap)) < .05, 'next band lines up at the seam');
          assert.ok(Math.abs(quarter - nextQuarter) < .01, 'the next turn continues upward at the same speed');
        }
      }
      await like.press('Enter');
      assert.ok(await like.locator(marker).first().isVisible());
      const pendingColor = await like.locator(marker).evaluate(element => {
        const paint = element.closest('svg').querySelector('stop[offset=".5"]');
        return paint ? getComputedStyle(paint).stopColor : getComputedStyle(element).fill;
      });
      assert.deepEqual(await glyph(like, '.pending-silhouette'), likeOutline);
      assert.equal(await like.locator('.filled').count(), 0);
      assert.equal(await like.getAttribute('aria-pressed'), 'false');
      assert.equal(await like.getAttribute('aria-disabled'), 'true');
      assert.ok(await focus(like));
      if (width === 320) assert.equal(await like.locator(marker).first().evaluate(el => getComputedStyle(el).animationName), 'none');
      await like.press('Enter');
      await timer();
      assert.equal(await like.getAttribute('aria-pressed'), 'true');
      assert.ok(await like.locator('.filled').isVisible());
      assert.deepEqual(await glyph(like, '.filled'), likeOutline);
      assert.equal(await like.locator('.filled').evaluate(el => getComputedStyle(el).fill), pendingColor);
      await like.press('Space');
      assert.equal(await like.getAttribute('aria-pressed'), 'true');
      await timer();
      assert.equal(await like.getAttribute('aria-pressed'), 'false');
      await save.press('Enter');
      assert.ok(await picker.isVisible());
      assert.ok(await focus(watch));
      assert.equal(await save.getAttribute('data-on'), 'false');
      await watch.press('Space');
      assert.equal(await watch.getAttribute('aria-checked'), 'false');
      assert.ok(await watch.locator(marker).first().isVisible());
      assert.ok(await save.locator(marker).first().isVisible());
      assert.deepEqual(await glyph(save, '.pending-silhouette'), saveOutline);
      assert.equal(await save.locator('.filled').count(), 0);
      await timer();
      assert.equal(await watch.getAttribute('aria-checked'), 'true');
      assert.ok(await save.locator('.filled').isVisible());
      assert.deepEqual(await glyph(save, '.filled'), saveOutline);
      assert.ok(await focus(watch));
      await watch.press('Enter');
      await timer();
      assert.equal(await watch.getAttribute('aria-checked'), 'false');
      assert.equal(await save.getAttribute('data-on'), 'false');
      assert.ok(await picker.evaluate(el => { const a=el.getBoundingClientRect(), b=el.parentElement.getBoundingClientRect(); return a.left>=b.left && a.right<=b.right && a.top>=b.top; }));
      await page.keyboard.press('Escape');
      assert.equal(await picker.isVisible(), false);
      assert.ok(await focus(save));
    }
    await page.locator('#motion').press('Space');
    assert.equal(await page.locator('#motion').getAttribute('aria-pressed'), 'true');
    const motion = await page.locator('.fill-pulse').first().evaluate(el => {
      const style = getComputedStyle(el);
      return [style.animationName, style.animationPlayState];
    });
    assert.equal(width === 320 ? motion[0] : motion[1], width === 320 ? 'none' : 'paused');
    await like.press('Enter');
    await collection.selectOption('outline');
    assert.equal(await page.locator('#choices button').count(), 3);
    assert.ok(await like.locator('.marching-dashes').isVisible());
    assert.equal(await like.getAttribute('aria-pressed'), 'false');
    await timer();
    assert.equal(await like.getAttribute('aria-pressed'), 'true');
    await collection.selectOption('fill');
    assert.equal(await like.getAttribute('aria-pressed'), 'true');
    await page.locator('#reset').click();
    await select.selectOption('fail');
    await like.click();
    await timer();
    assert.equal(await like.getAttribute('aria-pressed'), 'false');
    assert.ok(await page.locator('#notice').isVisible());
    assert.equal(await page.locator('#notice-text').innerText(), 'Like change not confirmed. Use Like to recheck.');
    await like.press('Enter');
    await timer();
    assert.equal(await like.getAttribute('aria-pressed'), 'false');
    await save.click();
    await select.selectOption('fail');
    await watch.click();
    await timer();
    assert.equal(await watch.getAttribute('aria-checked'), 'false');
    assert.ok(await page.locator('#picker-error').isVisible());
    await page.getByRole('button', { name: 'Recheck lists' }).click();
    assert.equal(await watch.getAttribute('aria-checked'), 'false');
    await watch.press('Enter');
    await replay();
    await page.clock.runFor(1650);
    assert.equal(await save.getAttribute('data-on'), 'false');
    assert.equal(await picker.isVisible(), false);
    assert.ok(await page.evaluate(() => document.documentElement.scrollWidth === document.documentElement.clientWidth));
    assert.deepEqual(errors, []);
    assert.deepEqual(requests.filter(value => new URL(value).pathname !== new URL(url).pathname && new URL(value).pathname !== '/favicon.ico'), []);
    await page.close();
  }
  console.log('Like and Save study passed at 4 widths: 3 fill animations with shared accent and invariant geometry, outline comparison, confirmed state, loading, focus, failure, pause and reduced motion.');
} finally {
  await browser.close();
}
