import assert from 'node:assert/strict';
import { chromium } from 'playwright';

const url = new URL('index.html', import.meta.url).href;
const browser = await chromium.launch({ executablePath: process.env.CHROMIUM_PATH || undefined });
try {
  for (const width of [1120, 390, 320]) {
    const page = await browser.newPage({ viewport: { width, height: 820 } });
    const errors = [], network = [];
    page.on('pageerror', error => errors.push(error.message));
    page.on('request', request => { if (/^https?:/.test(request.url())) network.push(request.url()); });
    await page.goto(url);
    const button = name => page.getByRole('button', { name, exact: true });
    const fits = async () => assert.ok(await page.evaluate(() => document.documentElement.scrollWidth === innerWidth), `overflow at ${width}px`);
    const focused = async locator => assert.ok(await locator.evaluate(el => el === document.activeElement));
    const cascades = 'A quiet morning in the Cascades';
    const more = button(`More actions for ${cascades}`);
    const watch = button(`Watch ${cascades}`);
    const dialog = page.getByRole('dialog', { name: 'Unsubscribe from Field Notes?' });
    await fits();
    if (width === 1120 && process.env.SUBSCRIPTION_STUDY_SHOT) await page.screenshot({ path: process.env.SUBSCRIPTION_STUDY_SHOT });
    await more.press('Enter');
    await focused(button('Subscribe to Field Notes'));
    await fits();
    await page.keyboard.press('Escape');
    await focused(more);
    assert.equal(await more.getAttribute('aria-expanded'), 'false');
    await more.click();
    await button('Subscribe to Field Notes').click();
    await focused(more);
    await more.click();
    await button('Unsubscribe from Field Notes').click();
    assert.ok(await dialog.isVisible());
    await focused(button('Cancel'));
    await button('Cancel').click();
    await dialog.waitFor({ state: 'hidden' });
    await focused(more);

    await watch.click();
    await fits();
    assert.ok(await button('Subscribed to Field Notes').isVisible());
    await button('Subscribed to Field Notes').click();
    await page.keyboard.press('Escape');
    await dialog.waitFor({ state: 'hidden' });
    await focused(button('Subscribed to Field Notes'));
    await button('Subscribed to Field Notes').click();
    await button('Unsubscribe').click();
    await button('Subscribe to Field Notes').waitFor();
    await focused(button('Subscribe to Field Notes'));
    assert.ok(await page.getByRole('heading', { name: cascades }).isVisible());
    await button('Subscribe to Field Notes').click();
    await button('Back to Home').click();
    await focused(watch);

    await button('Subscriptions').click();
    await button('Field Notes').click();
    await fits();
    assert.equal(await page.locator('.card').count(), 2);
    await more.click();
    await button('Unsubscribe from Field Notes').click();
    await button('Unsubscribe').click();
    await more.waitFor({ state: 'detached' });
    assert.equal(await button('Field Notes').count(), 0);
    assert.equal(await button('All channels').getAttribute('aria-pressed'), 'true');
    await focused(button('All channels'));

    await button('History').click();
    await fits();
    assert.equal(await page.locator('.history .card').count(), 5);
    const historyMore = button('More actions for The warmth of old tape machines');
    await historyMore.click();
    const historyScroll = await page.evaluate(() => scrollY);
    await button('Unsubscribe from Signal Studio').click();
    await button('Unsubscribe').click();
    await page.getByRole('dialog').waitFor({ state: 'hidden' });
    await page.getByRole('status').filter({ hasText: 'Unsubscribed from Signal Studio.' }).waitFor({ state: 'attached' });
    await focused(historyMore);
    assert.equal(await page.evaluate(() => scrollY), historyScroll);
    assert.equal(await page.locator('.history .card').count(), 5);
    await more.click();
    await button('Subscribe to Field Notes').click();
    await button('Subscriptions').click();
    assert.ok(await button('Field Notes').isVisible());
    assert.equal(await button('Signal Studio').count(), 0);
    await button('Reset demo').click();
    assert.ok(await page.getByRole('heading', { name: 'Home', exact: true }).isVisible());
    await more.click();
    assert.ok(await button('Subscribe to Field Notes').isVisible());
    assert.deepEqual(errors, []);
    assert.deepEqual(network, []);
    console.log(`Pass at ${width}px: Watch, Home, Subscriptions, History, focus, reset; no network requests.`);
    await page.close();
  }
} finally {
  await browser.close();
}
