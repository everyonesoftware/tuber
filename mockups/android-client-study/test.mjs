import assert from 'node:assert/strict';
import {pathToFileURL} from 'node:url';
import {chromium} from 'playwright';
const target=process.argv[2]??new URL('index.html',import.meta.url).href;
const url=target.startsWith('/')?pathToFileURL(target).href:target;
const browser=await chromium.launch({executablePath:process.env.CHROMIUM_PATH,args:['--no-sandbox']});
try {
 for(const width of [1080, 721, 390, 320]){
  const page=await browser.newPage({viewport:{width,height:width>721?860:810}});
  const errors=[],requests=[];
  page.on('pageerror',e=>errors.push(e.message));
  page.on('request',r=>{if(/^https?:/.test(r.url())&&r.url()!==url)requests.push(r.url());});
  await page.goto(url);
  const click=s=>page.locator(s).click();
  const action=(key,scope='')=>click(`${scope} [data-act="${key}"]`.trim());
  const jump=dest=>click(`.jumps [data-go="${dest}"]`);
  const has=async (txt,scope='#screen')=>assert.ok((await page.locator(scope).innerText()).includes(txt),`${scope} lacks ${txt} (${width}px)`);
  const tab=name=>page.locator('nav').getByRole('button',{name,exact:true});
  const checkTabs=async active=>{
   assert.deepEqual(await page.locator('nav button').allTextContents(),['Home','Subscriptions','History','You'],`Phone tabs (${width}px)`);
   assert.deepEqual(await page.locator('nav [aria-current="page"]').allTextContents(),[active],`Current phone tab (${width}px)`);
  };
  const geometry=async()=>{
   assert.equal(await page.evaluate(()=>document.documentElement.scrollWidth-document.documentElement.clientWidth),0);
   assert.equal(await page.locator('#screen').evaluate(el=>el.scrollWidth-el.clientWidth),0);
   if(await page.locator('#sheet').isVisible()){
    const sheet=await page.locator('#sheet').boundingBox(),phone=await page.locator('#phone').boundingBox();
    assert.ok(sheet.x>=phone.x&&sheet.x+sheet.width<=phone.x+phone.width&&sheet.y+sheet.height<=810+(width>721?50:0));
   }
  };
  await has('Recommended'); await geometry();
  assert.equal(await page.locator('button[data-layout="feed"]').getAttribute('aria-pressed'),'true');
  assert.equal(await page.locator('#screen .feed:not(.compact)').count(),2);
  await checkTabs('Home');
  const imageCount=await page.locator('img').evaluateAll(async imgs=>{await Promise.all(imgs.map(i=>i.decode()));return imgs.length;});
  assert.ok(imageCount>=8);
  if(process.env.CAPTURE&&width===1080)await page.screenshot({path:`${process.env.CAPTURE}-home.png`});
  await tab('History').click();await has('Recently watched');await checkTabs('History');
  await tab('You').click();await click('#screen [data-go="History"]');await checkTabs('History');
  assert.equal(await page.locator('#screen .card').count(),3);
  await action('search-toggle');await page.locator('#query').pressSequentially('plain');
  assert.equal(await page.locator('#screen .card').count(),1);await has('The $587 billion question');
  await click('button[data-layout="history"]');await checkTabs('History');
  assert.equal(await page.locator('#query').inputValue(),'plain'); assert.equal(await page.locator('#screen .card').count(),1);
  await action('clear-search');await action('search-toggle');
  assert.equal(await page.locator('#screen .feed.compact').count(),1);
  await tab('Home').click();await checkTabs('Home');
  await tab('History').press('Enter');await has('Recently watched');await checkTabs('History');
  if(process.env.CAPTURE&&width===1080)await page.screenshot({path:`${process.env.CAPTURE}-history.png`});
  await action('older');assert.equal(await page.locator('#screen .card').count(),5);await geometry();
  await jump('Subscriptions');await click('[data-value="Studio Frames"]');await has('3D became');
  assert.equal(await page.locator('#screen .card').count(),2);
  await click('#screen [data-id="4"]');await has('3D became');await geometry();
  assert.deepEqual(await page.locator('#toolbar button').evaluateAll(buttons=>buttons.map(button=>button.getAttribute('aria-label'))),['Close player']);
  assert.equal(await page.locator('#screen').getByText('More to watch',{exact:true}).count(),0);
  await action('save','#screen');await has('Watch Later','#sheet');await geometry();
  await click('[data-save="0"]');await action('new-list');await page.locator('#list-name').fill('Trip list');
  await click('#new-list-form button[type=submit]');await has('Trip list','#sheet');
  await page.keyboard.press('Escape');assert.equal(await page.locator('#sheet').isVisible(),false);
  await page.locator('[aria-label="Captions"]').click();await page.locator('#sheet').getByText('English',{exact:true}).click();await has('[Sample captions]');
  await action('full');await geometry();await page.locator('[aria-label="Exit fullscreen"]').click();
  await action('player-options');await action('quality');await page.locator('#sheet').getByText('720p',{exact:true}).click();
  if(process.env.CAPTURE&&width===1080){await page.mouse.move(0,0);await page.screenshot({path:`${process.env.CAPTURE}-watch.png`});}
  await page.getByRole('button',{name:'Close player',exact:true}).press('Enter');
  await checkTabs('Subscriptions');await has('3D became');
  assert.equal(await page.locator('.watch-stage').count(),0);
  assert.ok(await page.locator('#screen').evaluate(el=>el===document.activeElement));
  const browse=await page.locator('#screen').boundingBox(),nav=await page.locator('#nav').boundingBox();
  assert.ok(Math.abs(browse.y+browse.height-nav.y)<1,'Browse content reaches the tab bar');
  await click('#screen [data-id="4"]');await has('3D became');
  await action('download','#screen');await page.locator('#download-mode').selectOption('Audio only');await page.locator('#download-format').selectOption('MP3');
  await page.locator('#download-quality').selectOption('192 kbps');await action('download-location');await geometry();await action('download-start');
  await has('MP3 · 192 kbps · Downloading');await click('#screen [data-act="file-info"][data-id="2"]');
  await action('finish-download');await has('MP3 · 192 kbps · Completed');
  await jump('You');await click('#screen [data-go="Playlists"]');await has('Trip list');await page.locator('#screen').getByText('Trip list',{exact:true}).click();await has('3D became');
  await jump('Home');await action('search-toggle');await page.locator('#query').fill('garage');await page.locator('#query').press('Enter');await has('Sample public video results');assert.equal(await page.locator('#screen .card').count(),1);
  await action('browse-options');await action('demo');await page.locator('#sheet').getByText('Feed error',{exact:true}).click();await has('Couldn’t load Home');await page.locator('#screen').getByRole('button',{name:'Retry',exact:true}).click();await has('Sample public video results');
  await action('account','#toolbar');await click('#sheet [data-act="switch-id"][data-id="1"]');await jump('History');await has('Can it park');assert.equal(await page.locator('#query').count(),0);
  await jump('You');await action('account','#screen');await action('signout');await action('confirm-signout');await has('Not connected');
  await action('file','#screen');await page.locator('#sheet').getByText('Local video sample.mp4',{exact:true}).click();await has('Local video sample');
  await action('close-watch');await action('connect','#screen');await action('approve');await click('[data-act="connect-id"][data-id="0"]');await has('Recommended');await geometry();
  assert.deepEqual(errors,[]);assert.deepEqual(requests,[]);
  await page.close();
  console.log(`Passed: ${width}px on ${url}`);
 }
} finally {await browser.close();}
