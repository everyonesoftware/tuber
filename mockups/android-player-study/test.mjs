import assert from 'node:assert/strict';
import {join} from 'node:path';
import {chromium} from 'playwright';

const [reviewUrl, output] = process.argv.slice(2);
const offline = new URL('./index.html', import.meta.url).href;
const browser = await chromium.launch({executablePath: process.env.CHROMIUM_PATH || undefined});
const names = ['Like video','Save','Download video','Playback speed','Video quality','Subtitles / CC','Share video','Fullscreen'];
try {
  for (const url of [offline, ...(reviewUrl ? [reviewUrl] : [])]) {
    const context = await browser.newContext({viewport:{width:1240,height:850}, hasTouch:true});
    const page = await context.newPage();
    const errors = [], requests = [];
    page.on('pageerror', error => errors.push(error.message));
    page.on('request', request => {if (/^https?:/.test(request.url())) requests.push(request.url());});
    await page.clock.install();
    await page.goto(url);
    const byButton = (name) => page.getByRole('button',{name,exact:true});
    const stage = page.locator('#stage'), device = page.locator('#device'), stats = byButton('Playback progress');
    const panel = page.getByRole('region',{name:'Playback progress'}), slider = page.getByRole('slider',{name:'Seek video'});
    const close = byButton('Close video');
    assert.ok(await page.getByRole('img',{name:'Wizards at Heat game recap illustration'}).isVisible());
    assert.ok(await page.locator('#actions').evaluate(el=>el.children.length===8));
    assert.deepEqual(await page.locator('#actions button').evaluateAll(items=>items.map(el=>el.getAttribute('aria-label'))), names);
    if (output && url===offline) await page.screenshot({path:join(output,'Tuber-Android-Windows-dock.png'),fullPage:true});
    await byButton('Fullscreen').tap();
    assert.ok(await byButton('Exit fullscreen').isVisible());
    assert.equal((await page.locator('.primary').boundingBox()).y,(await page.locator('#actions').boundingBox()).y);
    assert.ok((await stats.boundingBox()).x < (await close.boundingBox()).x);
    await stats.tap();
    assert.match(await panel.innerText(),/Playback started/);
    await page.locator('#first-step').tap();
    assert.ok(await panel.getByText(/reachable \(12\/12\)/).isVisible());
    if (output && url===offline) await page.screenshot({path:join(output,'Tuber-Android-fullscreen-stats.png'),fullPage:true});
    await page.keyboard.press('Escape');
    assert.ok(!await panel.isVisible());
    assert.ok(await stats.evaluate(el=>el===document.activeElement));
    assert.ok(await byButton('Exit fullscreen').isVisible());
    await byButton('Video quality').tap();
    await byButton('720p').tap();
    await byButton('Video quality').tap();
    assert.equal(await byButton('✓ 720p').getAttribute('aria-pressed'),'true');
    await page.keyboard.press('Escape');
    await slider.focus(); await page.keyboard.press('End');
    assert.equal(await page.locator('#clock').innerText(),'19:02 / 19:02');
    await page.keyboard.press('Home');
    await page.locator('#dock').getByRole('button',{name:'Play',exact:true}).tap();
    await page.clock.runFor(3900);
    assert.ok(await close.isVisible());
    assert.ok(!await byButton('Exit fullscreen').isVisible());
    await byButton('Toggle player controls').tap({position:{x:30,y:30}});
    await page.locator('#dock').getByRole('button',{name:'Pause',exact:true}).tap();
    const before = await slider.inputValue();
    await byButton('Exit fullscreen').tap();
    assert.equal(await slider.inputValue(),before);
    await page.getByRole('button',{name:/B · Touch overlay/}).tap();
    const prior = Number(await slider.inputValue());
    await byButton('Forward 15 seconds').tap();
    assert.equal(Number(await slider.inputValue()),prior+15);
    if (output && url===offline) await page.screenshot({path:join(output,'Tuber-Android-touch-overlay.png'),fullPage:true});
    await byButton('Simulate loading').tap();
    assert.match(await panel.innerText(),/Starting video/);
    assert.ok(!await byButton('Fullscreen').isVisible());
    assert.ok(await close.isVisible());
    await page.clock.runFor(2750);
    assert.match(await panel.innerText(),/Playback started/);
    assert.equal(await panel.locator('.ok:visible').count(),5);
    const sheet = await panel.boundingBox(), screen = await device.boundingBox();
    assert.ok(sheet.y > screen.y + 66);
    assert.ok(sheet.y + sheet.height < screen.y + screen.height);
    await stats.tap();
    await byButton('Fullscreen').tap();
    await close.tap();
    assert.ok(await byButton('Reopen sample video').isVisible());
    await byButton('Reopen sample video').tap();
    assert.equal(await slider.inputValue(),'78');
    await page.setViewportSize({width:320,height:740});
    for (const name of [/A · Windows dock/,/B · Touch overlay/]) {
      await page.getByRole('button',{name}).tap();
      for (const mode of ['Portrait','Landscape fullscreen']) {
        if (mode==='Landscape fullscreen') await byButton('Fullscreen').tap();
        assert.ok(await page.evaluate(()=>document.documentElement.scrollWidth===document.documentElement.clientWidth));
        const stageBox = await stage.boundingBox();
        const boxes = await page.locator('#actions button').evaluateAll(items=>items.map(el=>el.getBoundingClientRect().toJSON()));
        for (const {x,y,width,height} of boxes) {
          assert.equal(width,48);assert.equal(height,48);
          assert.ok(x>=stageBox.x && x+width<=stageBox.x+stageBox.width && y>=stageBox.y && y+height<=stageBox.y+stageBox.height);
        }
        assert.equal(new Set(boxes.map(box=>box.y)).size,2);
        await stats.tap();
        const bounds = await panel.boundingBox(), frame = await device.boundingBox();
        assert.ok(bounds.x>=frame.x && bounds.x+bounds.width<=frame.x+frame.width);
        assert.ok(bounds.y>=frame.y && bounds.y+bounds.height<=frame.y+frame.height);
        await close.tap();
        await byButton('Reopen sample video').tap();
      }
    }
    assert.deepEqual(errors,[]);
    if(url===offline) assert.deepEqual(requests,[]);
    else assert.ok(requests.every(request=>new URL(request).origin===new URL(url).origin));
    const popup = page.waitForEvent('popup');
    await page.getByRole('link',{name:/Pop out/}).click();
    const standalone = await popup;
    await standalone.waitForLoadState();
    assert.equal(standalone.url(),url);
    assert.ok(await standalone.getByRole('heading',{name:'The Windows player, on a phone'}).isVisible());
    await context.close();
    console.log(`PASS ${url} — both variants and orientations, eight 48px targets at 320px, stats, timeline, fullscreen/close, and Pop out`);
  }
} finally {
  await browser.close();
}
