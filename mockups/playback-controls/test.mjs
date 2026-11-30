import assert from 'node:assert/strict';
import { pathToFileURL } from 'node:url';
import { chromium } from 'playwright';

const target = process.argv[2];
const url = target?.startsWith('/') ? pathToFileURL(target).href : target ?? new URL('index.html', import.meta.url).href;
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH || '/opt/data/.local/bin/chromium' });
try {
  for (const width of [1280, 1024, 731, 390, 320]) {
    const page = await browser.newPage({ viewport: { width, height: 900 } });
    const errors = [];
    page.on('pageerror', error => errors.push(error.message));
    await page.goto(url);
    await page.locator('.poster').evaluateAll(images => Promise.all(images.map(image => image.decode())));
    const find = type => page.locator(`[data-design=${type}]`);
    const button = (root, name) => root.getByRole('button', { name, exact: true });
    const focus = async locator => assert.ok(await locator.evaluate(el => el === document.activeElement));
    const noOverflow = () => page.evaluate(() => {
      if (document.documentElement.scrollWidth > document.documentElement.clientWidth) return false;
      return [...document.querySelectorAll('.card:not([hidden]) .stage')].every(stage => {
        const { left, right } = stage.getBoundingClientRect();
        return [...stage.querySelectorAll('.controls button, .controls .icon, .clock')].every(el => {
          const rect = el.getBoundingClientRect();
          return rect.left >= left && rect.right <= right;
        });
      });
    });
    assert.ok(await noOverflow(), `control overflow at ${width}`);
    const direct = find('direct');
    assert.deepEqual(await page.locator('.card:visible').evaluateAll(cards => cards.map(card => card.dataset.design)), ['direct']);
    assert.deepEqual(await direct.locator('.transport [data-menu]').evaluateAll(items => items.map(item => [item.dataset.menu, item.textContent.trim()])),
      [['download', ''], ['speed', ''], ['quality', ''], ['captions', '']]);
    assert.equal(await direct.getByRole('button', { name: 'Player settings' }).count(), 0);
    const controls = direct.locator('.transport .icon');
    const rows = () => controls.evaluateAll(items => new Set(items.map(item => item.getBoundingClientRect().top)).size);
    assert.equal(await rows(), 1);
    if (width === 1280 && process.env.DIRECT_SHOT) await page.screenshot({ path: process.env.DIRECT_SHOT, fullPage: true });
    for (const [type, name, initialValue, next] of [['speed', 'Playback speed', '1.25×', '2×'], ['quality', 'Video quality', 'Auto', '360p'], ['captions', 'Subtitles / CC', 'Off', 'English']]) {
      const trigger = direct.locator(`[data-menu=${type}]`);
      const menu = direct.getByRole('menu', { name });
      assert.ok(!(await menu.isVisible()));
      await trigger.click();
      await focus(menu.getByRole('menuitemradio', { name: initialValue, checked: true }));
      if (type === 'quality' && width === 1280 && process.env.DIRECT_MENU_SHOT) await page.screenshot({ path: process.env.DIRECT_MENU_SHOT, fullPage: true });
      await page.keyboard.press('End');
      await focus(menu.getByRole('menuitemradio', { name: next }));
      const flyout = await direct.locator('.menu').boundingBox();
      const anchor = await trigger.boundingBox();
      const stage = await direct.locator('.stage').boundingBox();
      assert.ok(flyout.y + flyout.height < anchor.y && flyout.y >= stage.y && flyout.x >= stage.x && flyout.x + flyout.width <= stage.x + stage.width);
      await page.keyboard.press('Enter');
      await focus(trigger);
      assert.equal(await trigger.innerText(), '');
      assert.equal(await direct.locator('.clock').innerText(), '2:18 / 15:50');
      await page.keyboard.press('Enter');
      assert.ok(await menu.getByRole('menuitemradio', { name: next, checked: true }).isVisible());
      await page.keyboard.press('Escape');
      await focus(trigger);
      assert.ok(!(await menu.isVisible()));
    }
    assert.ok(await direct.getByText('[Footsteps on the stone path]', { exact: true }).isVisible());
    await button(direct, 'Subtitles / CC (on)').click();
    await direct.getByRole('menuitemradio', { name: 'Off', exact: true }).click();
    assert.ok(!(await direct.locator('.subtitle').isVisible()));
    await button(page, 'Narrow window').click();
    assert.ok(await noOverflow());
    assert.equal(await rows(), 1);
    await button(page, 'Narrow window').click();
    await button(page, 'Earlier layouts').click();
    await button(page, 'Reset sample').click();
    assert.ok(!(await direct.isVisible()));
    assert.ok(await noOverflow());
    for (const type of ['compact', 'labeled', 'quick']) {
      const card = find(type);
      assert.equal(await card.locator('.choice:visible').count(), 2);
      for (const key of ['speed', 'quality']) {
        const trigger = card.locator(`[data-menu=${key}]`);
        await trigger.click();
        const menu = card.getByRole('menu');
        assert.ok(await menu.isVisible());
        const { x, y, width: w, height: h } = await card.locator('.menu').boundingBox();
        const stage = await card.locator('.stage').boundingBox(), anchor = await trigger.boundingBox();
        assert.ok(x >= stage.x && x + w <= stage.x + stage.width && y >= stage.y && y + h < anchor.y,
          `${width} ${type}/${key} menu should fit above launcher`);
        await page.keyboard.press('End');
        const last = menu.getByRole('menuitemradio').last();
        await focus(last);
        await page.keyboard.press('Enter');
        const selected = key === 'speed' ? '2×' : '360p';
        assert.deepEqual(await page.locator(`.choice[data-menu=${key}] .value`).allTextContents(), Array(3).fill(selected));
        assert.deepEqual(await page.locator('.clock:visible').allTextContents(), Array(4).fill('2:18 / 15:50'));
        await focus(trigger);
        await page.keyboard.press('Enter');
        assert.equal(await menu.getByRole('menuitemradio', { checked: true }).innerText(), `${selected}\n✓`);
        await page.keyboard.press('Escape');
        assert.ok(!(await menu.isVisible()));
        await focus(trigger);
        await button(page, 'Reset sample').click();
      }
    }
    const gear = button(find('current'), 'Player settings');
    await gear.click();
    await find('current').getByRole('menuitem', { name: 'Video quality · Auto' }).click();
    assert.ok(await find('current').getByRole('menu', { name: 'Video quality' }).isVisible());
    await page.keyboard.press('Escape');
    assert.ok(await find('current').getByRole('menu', { name: 'Player settings' }).isVisible());
    await page.keyboard.press('Escape');
    await focus(gear);
    await button(find('labeled'), 'Player settings').click();
    assert.deepEqual(await find('labeled').getByRole('menuitem').allTextContents(), ['Captions · Off›']);
    await find('labeled').getByRole('menuitem').click();
    await find('labeled').getByRole('menuitemradio', { name: 'English' }).click();
    await button(find('compact'), 'Play').click();
    assert.equal(await page.getByRole('button', { name: 'Pause', exact: true }).count(), 4);
    await button(find('compact'), 'Mute').click();
    assert.equal(await page.getByRole('button', { name: 'Unmute', exact: true }).count(), 4);
    const seek = find('quick').getByRole('slider', { name: 'Playback position' });
    await seek.focus();
    await page.keyboard.press('ArrowRight');
    assert.deepEqual(await page.locator('.clock:visible').allTextContents(), Array(4).fill('2:19 / 15:50'));
    await button(page, 'Reset sample').click();
    assert.deepEqual(await page.locator('.clock:visible').allTextContents(), Array(4).fill('2:18 / 15:50'));
    await button(page, 'Narrow window').click();
    assert.equal(await button(page, 'Narrow window').getAttribute('aria-pressed'), 'true');
    assert.ok(await noOverflow(), `narrow toggle overflow at ${width}`);
    await button(page, 'Narrow window').click();
    if (width === 1280 && process.env.STUDY_SHOT) {
      await page.evaluate(() => { document.activeElement.blur(); scrollTo(0, 0); });
      await page.screenshot({ path: process.env.STUDY_SHOT, fullPage: true });
    }
    if (width === 1280 && process.env.MENU_SHOT) {
      await button(find('compact'), 'Video quality: Auto').click();
      await page.screenshot({ path: process.env.MENU_SHOT, fullPage: true });
    }
    await button(page, 'Selected layout').click();
    assert.ok(await direct.isVisible());
    assert.deepEqual(errors, []);
    await page.close();
  }
  console.log('Playback study passed file rendering, artwork, all picker variants, keyboard focus, synchronization, reset, and narrow layouts at five widths.');
} finally {
  await browser.close();
}
