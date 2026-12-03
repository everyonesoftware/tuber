const icons = {
 home:'M3 10l9-7 9 7v10h-6v-6H9v6H3z', subs:'M4 9h16a1 1 0 0 1 1 1v9H3v-9a1 1 0 0 1 1-1z M7 6h10 M9 3h6 M10 12l5 2.5-5 2.5z', history:'M3 12a9 9 0 1 1 2 5.7 M3 5v7h7 M12 7v5l3 2', user:'M12 12a4 4 0 1 0 0-8 4 4 0 0 0 0 8z M4 21v-2c0-6 16-6 16 0v2', search:'M15.5 15.5 21 21 M18 10.5a7.5 7.5 0 1 1-15 0 7.5 7.5 0 0 1 15 0z', more:'M4 12h.1 M12 12h.1 M20 12h.1', back:'M19 12H5 M12 5l-7 7 7 7', next:'m9 5 7 7-7 7', close:'m6 6 12 12 M18 6 6 18', play:'m8 5 12 7-12 7z', pause:'M9 5v14 M15 5v14', down:'m6 9 6 6 6-6', full:'M8 4H4v4 M16 4h4v4 M4 16v4h4 M20 16v4h-4', settings:'M5 5h14v14H5z M8 9h8 M8 15h8 M10 7v4 M14 13v4', refresh:'M20 9a8 8 0 1 0 0 7 M20 4v5h-5', like:'M7 10v10H3V10z M7 19l3 1h8l3-8-2-2h-5l1-5-2-2-6 7', save:'M6 4h12v17l-6-4-6 4z', download:'M12 3v12 M7 10l5 5 5-5 M4 16v4h16v-4', share:'M12 15V3 M8 7l4-4 4 4 M6 11H4v9h16v-9h-2', folder:'M3 6h7l2 2h9v12H3z', cc:'M3 6h18v12H3z M10 10H7v4h3 M17 10h-3v4h3', list:'M4 6h16 M4 11h16 M4 16h9', check:'m5 12 4 4L19 6', copy:'M8 8h12v12H8z M16 5V4H4v12h1', file:'M5 3h9l5 5v13H5z M14 3v5h5', volume:'M3 9h4l5-4v14l-5-4H3z M15 9c2 1 2 5 0 6 M18 6c4 3 4 9 0 12'
};
const svg = (key) => `<svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="${key==='more'?3.2:1.8}" stroke-linecap="round" stroke-linejoin="round" aria-hidden="true"><path d="${icons[key]}"/></svg>`;
const act = (name, attrs='') => `data-act="${name}" ${attrs}`;
const go = (page) => `data-go="${page}"`;
const ib = (key,label,attrs) => `<button type="button" class="icon" title="${label}" aria-label="${label}" ${attrs}>${svg(key)}</button>`;
const pill = (label,attrs,style='',key='') => `<button type="button" class="pill ${style}" ${attrs}>${key?svg(key):''}${label}</button>`;
const row = (key,title,sub,attrs,end='next') => `<button type="button" class="row" ${attrs}>${svg(key)}<span><strong>${title}</strong>${sub?`<small>${sub}</small>`:''}</span>${end?`<span class="end">${svg(end)}</span>`:''}</button>`;
const escape = value => String(value).replace(/[&<>"']/g, c => ({'&':'&amp;','<':'&lt;','>':'&gt;','"':'&quot;',"'":'&#39;'}[c]));
const byId = id => document.getElementById(id);
const phone=byId('phone'), screen=byId('screen'), sheet=byId('sheet');
const logo = {root:'../../apps/android/app/src/main/res/drawable-nodpi/tuber_root_cellar.png', ember:'../../apps/android/app/src/main/res/drawable-nodpi/tuber_ember_yam.png'};
const videos = [
 ['The $587 billion question','Plain Numbers','15:49','2 days ago',67],
 ['Vagrant Story: a return to Lea Monde','Retro Frame','1:51:41','1 week ago',10],
 ['The AI harness you’ll actually use','Toolbench','26:03','1 day ago',42],
 ['Can it park itself in a tight garage?','Road Test','10:48','3 days ago',100],
 ['How 3D became hand-drawn animation','Studio Frames','11:36','5 days ago',25],
 ['How does that folding bike roll?','Road Test','0:42','1 day ago',null],
 ['Sketching a tiny city in 45 seconds','Studio Frames','0:45','4 days ago',null],
 ['A quiet desk refresh','Toolbench','0:39','6 days ago',null],
 ['Local video sample','On this device','0:39','',null]
].map(([title,channel,duration,age,progress],id)=>({title,channel,duration,age,progress,id,src:`../published-dates/art-${[0,1,2,3,4,5,7,9,9][id]}.jpg`}));
const channels=['Toolbench','Road Test','Studio Frames','Retro Frame'];
const accountSeed=()=>({liked:new Set([2,4]),subs:new Set(channels),lists:[{name:'Watch Later',privacy:'Private',ids:new Set([1,4])},{name:'Weekend queue',privacy:'Private',ids:new Set([2,3])}]});
const accounts=[accountSeed(),{liked:new Set([3]),subs:new Set(channels.slice(1)),lists:[{name:'Watch Later',privacy:'Private',ids:new Set([3])}]},{liked:new Set(),subs:new Set(channels),lists:[{name:'Watch Later',privacy:'Private',ids:new Set()}]}];
const identityNames=['Sam Rivera','Studio account','Jordan Lee'];
const state={layout:'feed',theme:'root',page:'Home',stack:[],memory:{},pos:{},historyCount:3, channel:'All',identity:0,logins:[0],hidden:false,defaultId:0,watch:null,playerFrom:null,local:false,playing:false,time:0,full:false,quality:'Auto',speed:'Normal',cc:'Off',volume:70,failed:false,downloads:[{id:3,format:'MP4',quality:'720p',status:'Completed'},{id:4,format:'M4A',quality:'Original',status:'Needs attention'}],formatMode:'Video + audio',downloadFormat:'MP4',downloadQuality:'720p',openedList:0,historyUpdates:true,startQuality:'720p',scenario:'Normal'};
const account=()=>accounts[state.identity];
const signed=()=>state.identity!==null;
const name=()=>signed()?identityNames[state.identity]:'Not connected';
const initial=name=>name[0];
const avatar=name=>`<span class="avatar" aria-hidden="true">${escape(initial(name))}</span>`;
const searchPages=['Home','Subscriptions','History'];
const pageMemory=()=>state.memory[state.page]??={open:false,query:'',applied:''};
const scopes={Home:'Search YouTube',Subscriptions:'Search loaded subscriptions',History:'Search loaded history'};
const navIcons={Home:'home',Subscriptions:'subs',History:'history',You:'user'};

const timeLabel = n => `${n>=3600?`${Math.floor(n/3600)}:`:''}${String(Math.floor(n/60)%60).padStart(n>=3600?2:1,'0')}:${String(n%60).padStart(2,'0')}`;
const duration = v => v.duration.split(':').reduce((sum,n)=>sum*60+Number(n),0);
const video = () => videos[state.watch];
const heading = (text, right='') => `<div class="section-heading"><h2>${text}</h2>${right}</div>`;
const placeholder = (title, text, extra='') => `<div class="notice empty"><strong>${title}</strong><p>${text}</p>${extra}</div>`;
const selected = (value)=>`aria-pressed="${value}"`;
function card(v,showProgress=false){
 const progress=showProgress&&signed()?(state.identity===0?v.progress:({3:34,4:60})[v.id]):null;
 return `<article class="card"><button type="button" class="card-main" ${act('watch',`data-id="${v.id}"`)}><span class="thumb"><img src="${v.src}" alt="" draggable="false">${progress!=null?`<span class="progress" role="img" aria-label="${progress}% watched"><b style="width:${progress}%"></b></span>`:''}</span><span class="meta">${avatar(v.channel)}<span><strong>${v.title}</strong><small>${v.channel}${v.age?` · ${v.age}`:''} · ${v.duration}</small></span></span></button></article>`;
}
function feed(ids,{compact=false,progress=false}={}){return `<div class="feed ${compact?'compact':''}">${ids.map(id=>card(videos[id],progress)).join('')}</div>`;}
function browse(){
 const {query,applied,open}=pageMemory(), p=state.page;
 const search=open?`<form class="searchbox" id="search-form"><input class="field" type="search" id="query" placeholder="${scopes[p]}" aria-label="${scopes[p]}" value="${escape(query)}">${ib('search','Submit search','data-submit')}</form>`:'';
 const channelIds=signed()?[...account().subs]:[];
 const chips=p==='Subscriptions'&&signed()?`<div class="chips" aria-label="Filter by channel">${['All',...channelIds].map(ch=>`<button class="chip" ${act('channel',`data-value="${ch}" ${selected(state.channel===ch)}`)}>${ch}</button>`).join('')}</div>`:'';
 if(!signed()&&p!=='Home')return placeholder('Connect YouTube',`Sign in to see ${p==='History'?'your watch history':'videos from your subscriptions'}.`,pill('Connect YouTube',act('connect'),'primary'));
 if(state.scenario==='Feed error')return search+chips+placeholder(`Couldn’t load ${p}`,'Your connection is unchanged.',pill('Retry',act('refresh'),'primary'));
 if(state.scenario==='Empty feed')return search+chips+placeholder('No videos here yet','Refresh to check again.');
 let ids=p==='Home'?[2,4,0,3,1]:p==='Subscriptions'?[2,4,3,1,5,6].filter(id=>account().subs.has(videos[id].channel)&&(state.channel==='All'||videos[id].channel===state.channel)):(state.identity===0?[0,1,4,2,3]:state.identity===1?[4,3,6,0,5]:[3,2,1]).slice(0,state.historyCount);
 if(p==='Home'&&!signed()&&!applied)return search+placeholder('Make Tuber yours','Connect YouTube for a personalized Home, or search for a public video.',pill('Connect YouTube',act('connect'),'primary')+pill('Open a local file',act('file')));
 const term=(p==='Home'?applied:query).trim().toLowerCase();
 if(term&&p==='Home')ids=videos.filter(v=>v.id<8).map(v=>v.id);
 if(term)ids=ids.filter(id=>[videos[id].title,videos[id].channel].some(s=>s.toLowerCase().includes(term)));
 const compact=state.layout==='history';
 let content=search+chips;
 if(term)content+=heading('Search results',`<button ${act('clear-search')}>Clear</button>`)+`<div class="summary">${p==='Home'?'Sample public video results':'Matches among loaded videos'} · ${ids.length}</div>`;
 if(!ids.length)return content+placeholder(term?'No matching videos':p==='History'?'No videos in History':'No videos here yet',term?'Try another title or channel.':'Refresh to check again.');
 if(p==='Home'&&!term){
  return content+heading('Recommended')+feed(ids.slice(0,2),{compact})+heading('Shorts')+`<div class="shorts">${[5,6,7].map(id=>card(videos[id])).join('')}</div>`+heading('More to watch')+feed(ids.slice(2),{compact});
 }
 if(p==='History'&&!term)content+=`<div class="summary">Recently watched</div>`;
 content+=feed(ids,{compact,progress:p!=='Home'});
 if(p==='History'&&state.historyCount<(state.identity===2?3:5)&&!term)content+=`<div class="tail">${pill('Load older videos',act('older'))}</div>`;
 if(p==='History'&&state.historyCount>3&&!term)content+='<div class="summary">All sample videos loaded</div>';
 return content;
}
function library(){
 const p=state.page;
 if(p==='You')return `<div class="pad"><div class="hero-account">${avatar(name())}<div><h2>${name()}</h2><p>${signed()?'YouTube identity':'Use Tuber with or without an account'}</p></div></div>${pill(signed()?'Switch account':'Connect YouTube',act(signed()?'account':'connect'),'primary')}<div class="group">${row('history','History','Recently watched',go('History'))}${row('like','Likes','Videos you’ve liked',go('Likes'))}${row('list','Playlists','Including Watch Later',go('Playlists'))}</div><div class="group">${row('download','Downloads','Files saved on this device',go('Downloads'))}${row('folder','Open a local file','Play a file from your phone',act('file'))}${row('settings','Settings','Appearance, playback and app updates',go('Settings'))}</div></div>`;
 if(!signed())return placeholder('Connect YouTube',`Sign in to open ${p.toLowerCase()}.`,pill('Connect YouTube',act('connect'),'primary'));
 if(p==='Likes')return account().liked.size?feed([...account().liked],{compact:true,progress:true}):placeholder('No liked videos yet','Videos you like appear here.');
 if(p==='Playlists')return `<div class="pad">${account().lists.map((l,i)=>row('list',escape(l.name),`${l.ids.size} videos · ${l.privacy}`,act('playlist',`data-id="${i}"`))).join('')}</div>`;
 const l=account().lists[state.openedList];
 return l.ids.size?feed([...l.ids],{compact:true,progress:true}):placeholder('This playlist is empty','Open a video and choose Save to add it.');
}
function downloads(){
 const group=(title,statuses)=>{const entries=state.downloads.map((d,i)=>({...d,i})).filter(d=>statuses.includes(d.status));return entries.length?`<div class="group"><h3>${title}</h3>${entries.map(d=>`${row('file',videos[d.id].title,`${d.format} · ${d.quality} · ${d.status}`,act('file-info',`data-id="${d.i}"`))}${d.status==='Downloading'?'<progress class="meter" value="58" max="100" aria-label="Download progress"></progress>':''}`).join('')}</div>`:'';};
 return `<div class="pad"><p>Files on this device, separate from YouTube playlists.</p>${group('In progress',['Downloading'])}${group('Completed',['Completed'])}${group('Needs attention',['Needs attention','Canceled'])}${pill('Open a local file',act('file'))}</div>`;
}
function settings(){return `<div class="pad"><div class="group"><p class="label">Appearance</p>${row('settings','App theme',state.theme==='root'?'Root Cellar':'Ember Yam',act('theme'))}</div><div class="group"><p class="label">Playback</p>${row('play','Auto startup quality',state.startQuality,act('startup'))}${row('history','Update YouTube History',state.historyUpdates?'On · selected identity':'Off',act('history-toggle'),state.historyUpdates?'check':'')}<p class="controls-note">Separate from playback. A connected identity and provider support are required.</p></div><div class="group"><p class="label">App</p>${row('refresh','App updates','Android version and release notes',act('updates'))}</div></div>`;}
function watchScreen(){
 const v=video();
 const play=state.playing?'pause':'play', playLabel=state.playing?'Pause':'Play';
 const stage=`<div class="watch-stage"><img src="${v.src}" alt=""><span class="stage-tag">${state.local?'Local file':'Playback preview'}</span>${state.failed?`<div class="stage-error"><strong>Couldn’t start playback</strong><p>Sample startup failure</p>${pill('Retry playback',act('retry-play'),'primary')}</div>`:`<button class="center-play" ${act('play')} aria-label="${playLabel} video">${svg(play)}</button>${state.cc!=='Off'?'<span class="caps">[Sample captions]</span>':''}`}</div>`;
 const tools=`<div class="transport"><input type="range" min="0" max="${duration(v)}" value="${state.time}" id="seek" aria-label="Seek video"><div class="tools">${ib(play,playLabel,act('play'))}<small><span id="elapsed">${timeLabel(state.time)}</span> / ${v.duration}</small>${ib('list','Chapters',act('chapter'))}${ib('cc','Captions',act('captions'))}${ib('settings','Player settings',act('player-options'))}${ib('full',state.full?'Exit fullscreen':'Fullscreen',act('full'))}</div></div>`;
 if(state.full)return `<div class="player-expanded">${stage}${tools}</div>`;
 const like=signed()&&account().liked.has(v.id), saved=signed()&&account().lists.some(l=>l.ids.has(v.id));
 const channelSub=signed()&&account().subs.has(v.channel);
 return `${stage}${tools}<div class="pad"><h2 class="watch-title">${v.title}</h2><p>${v.channel}${v.age?` · ${v.age}`:''}</p>${state.local?'':`<div class="actions">${signed()?pill(like?'Liked':'Like',act('like',selected(like)),'','like')+pill(saved?'Saved':'Save',act('save',selected(saved)),'','save'):''}${pill('Share',act('share'),'','share')}${pill('Download',act('download'),'','download')}</div><div class="group">${row('subs',v.channel,channelSub?'Subscribed':signed()?'Subscribe to channel':'Sign in to subscribe',act('subscribe'),channelSub?'check':'next')}</div><details><summary>Description</summary><p>Sample description and creator chapters for this video.</p></details>`}${row('list','Playback progress','Startup steps, timings and retry',act('diagnostics'))}</div>`;
}
function render({scroll=screen.scrollTop}={}){
 const p=state.page;
 phone.dataset.layout=state.layout; phone.dataset.theme=state.theme;
 document.querySelectorAll('[data-layout]:is(button)').forEach(b=>b.setAttribute('aria-pressed',b.dataset.layout===state.layout));
 const tabs=['Home','Subscriptions','History','You'];
 let head=p==='Home'?`<div class="brand"><img src="${logo[state.theme]}" alt="">Tuber</div>`:`${!tabs.includes(p)?ib(p==='Watch'?'down':'back',p==='Watch'?'Minimize player':'Back',act(p==='Watch'?'minimize':'back')):''}<div class="bar-title" data-page="${p}">${p==='Playlist'?escape(account().lists[state.openedList].name):p==='Watch'?'Now playing':p}</div>`;
 if(searchPages.includes(p))head+=ib('search','Search '+p,act('search-toggle'))+ib('more',p+' options',act('browse-options'));
 if(p==='Home'||p==='Subscriptions')head+=`<button class="icon" aria-label="Accounts" ${act('account')}>${avatar(name())}</button>`;
 if(p==='You')head+=ib('settings','Settings',go('Settings'));
 if(['Likes','Playlists','Playlist'].includes(p))head+=ib('refresh','Refresh '+p,act('refresh'));
 if(p==='Watch')head+=ib('close','Close player',act('close-watch'));
 byId('toolbar').innerHTML=head;
 byId('toolbar').hidden=state.full;
 byId('toolbar').style.display=state.full?'none':'';
 screen.innerHTML=searchPages.includes(p)?browse():['You','Likes','Playlists','Playlist'].includes(p)?library():p==='Downloads'?downloads():p==='Settings'?settings():watchScreen();
 const active=['Likes','Playlists','Playlist','Downloads','Settings'].includes(p)?'You':p;
 byId('nav').innerHTML=p==='Watch'?'':tabs.map(t=>`<button class="nav-btn" ${go(t)} ${active===t?'aria-current="page"':''}><span>${svg(navIcons[t])}</span>${t}</button>`).join('');
 byId('mini').innerHTML=p!=='Watch'&&state.watch!==null?`<div class="mini-row"><button class="mini-title" ${act('restore-watch')}><img src="${video().src}" alt="">${video().title}</button>${ib(state.playing?'pause':'play',state.playing?'Pause mini player':'Play mini player',act('play'))}${ib('close','Dismiss mini player',act('close-watch'))}</div>`:'';
 screen.scrollTop=scroll;
}
function navigate(p,root=false){
 if(state.page===p&&!root)return;
 if(state.page!=='Watch')state.pos[state.page]=screen.scrollTop;
 if(root)state.stack=[];
 else if(state.page!=='Watch'&&p!==state.page)state.stack.push(state.page);
 if(state.page==='Watch')state.full=false;
 state.page=p;
 render({scroll:state.pos[p]??0});
 screen.focus({preventScroll:true});
}
function back(){
 if(sheet.open){sheet.close();return;}
 if(state.full){state.full=false;render();return;}
 if(state.page==='Watch'){leaveWatch(false);return;}
 const mem=state.memory[state.page];
 if(mem?.open){mem.open=false;mem.query='';mem.applied='';render();return;}
 const prev=state.stack.pop()??(state.page==='Home'?'Home':'You');
 state.page=prev==='You'&&prev===state.page?'Home':prev;
 render({scroll:state.pos[state.page]??0});
 screen.focus({preventScroll:true});
}
function startWatch(id){
 if(state.page!=='Watch'){
  state.playerFrom={page:state.page,scroll:screen.scrollTop}; state.pos[state.page]=screen.scrollTop;
 }
 state.watch=id;state.local=id===8;state.page='Watch';state.playing=false;state.failed=state.scenario==='Playback error'&&!state.local;
 state.time=state.local?0:(signed()&&state.identity===0&&videos[id].progress<100?Math.floor((videos[id].progress??0)*duration(videos[id])/100):0);
 state.full=false;state.cc='Off';state.quality='Auto';state.speed='Normal';render({scroll:0});screen.focus({preventScroll:true});
}
function leaveWatch(close){
 if(close){state.watch=null;state.playing=false;}
 state.full=false;
 if(state.page==='Watch'){
  state.page=state.playerFrom?.page??'Home';render({scroll:state.playerFrom?.scroll??0});screen.focus({preventScroll:true});
 }else render();
}
let modal='', opener;
function positionSheet(){
 const box=phone.getBoundingClientRect();
 sheet.style.position='fixed';
 sheet.style.left=`${box.left+phone.clientLeft}px`;
 sheet.style.right='auto';
 sheet.style.width=`${phone.clientWidth}px`;
 sheet.style.bottom=`${Math.max(0,innerHeight-box.bottom+phone.clientTop)}px`;
 sheet.style.maxHeight=`${Math.min(phone.clientHeight*.8,innerHeight-20)}px`;
}
addEventListener('resize',positionSheet);
addEventListener('scroll',positionSheet,{passive:true});
function show(title,body){
 sheet.innerHTML=`<div class="handle" aria-hidden="true"></div><div class="sheet-head"><h2 id="sheet-title">${title}</h2>${ib('close','Close sheet',act('dismiss'))}</div><div class="sheet-body">${body}</div>`;
 if(!sheet.open){opener=document.activeElement;positionSheet();sheet.showModal();}
 sheet.querySelector('[autofocus]')?.focus();
}
const done=()=>`<div class="form-actions">${pill('Done',act('dismiss'),'primary')}</div>`;
const choices=(items,current,key)=>items.map((label,i)=>row('check',label,'',act('choice',`data-key="${key}" data-id="${i}" ${selected(current===label)}`),current===label?'check':'')).join('');
const preferenceChoices={quality:['Auto','1080p','720p','480p'],speed:['0.75×','Normal','1.25×','1.5×','2×'],cc:['Off','English','English (auto-generated)'],startQuality:['Use system default','1080p','720p','480p']};
const chapterTimes=[0,32,125];
const chapterNames=['Introduction','How it works','The practical part'];
const options = values=>values.map(value=>`<option>${value}</option>`).join('');
const currentFormats=()=>state.formatMode==='Video + audio'?['MP4','WebM']:['M4A','MP3'];
const formatQualities=()=>state.downloadFormat==='M4A'?['Original']:state.downloadFormat==='MP3'?['High (variable)','256 kbps','192 kbps','128 kbps']:['1080p','720p','480p'];
let sharePosition=false, shareShort=false;
const shareLink=()=>`https://${shareShort?'youtu.be/demo-only':'www.youtube.com/watch?v=demo-only'}${sharePosition?(shareShort?'?':'&')+'t='+state.time+'s':''}`;
function openSheet(which,id=0){
 modal=which;
 switch(which){
 case 'browse-options': show(`${state.page} options`,row('refresh',`Refresh ${state.page}`,'',act('refresh'))+row('settings','Demo states','Normal, empty or retry',act('demo')));break;
 case 'demo': show('Demo states',['Normal','Empty feed','Feed error','Playback error'].map((v,i)=>row('check',v,'',act('scenario',`data-id="${i}"`),state.scenario===v?'check':'')).join(''));break;
 case 'account': show('Accounts',`${signed()?`<div class="hero-account">${avatar(name())}<div><h2>${name()}</h2><p>Active YouTube identity</p></div></div><p class="label">Saved Google logins</p>${state.logins.map(l=>row('user',identityNames[l],l===0?'Personal Google login':'Second Google login',act('switch-login',`data-id="${l}"`),l===(state.identity===1?0:state.identity)?'check':'next')).join('')}${state.identity!==2&&!state.hidden?`<p class="label">YouTube identities</p>${[0,1].map(i=>row('user',identityNames[i],'',act('switch-id',`data-id="${i}"`),state.identity===i?'check':'')).join('')}`:''}${state.logins.includes(0)?row('settings','Manage identities','Visibility and default for the personal login',act('manage')):''}${row('user','Sign out',`Remove ${state.identity===2?identityNames[2]:identityNames[0]} from this device`,act('signout'))}`:''}${state.logins.length<2?row('user',signed()?'Add another account':'Connect YouTube','Continue in your browser',act('connect')):''}`);break;
 case 'manage': show('Manage identities',`<p>Personal Google login</p>${row('user',identityNames[0],state.defaultId===0?'Default identity':'Make default',act('default-id','data-id="0"'))}${!state.hidden?row('user',identityNames[1],state.defaultId===1?'Default identity':'Make default',act('default-id','data-id="1"')):''}${row('user',state.hidden?'Show Studio account':'Hide Studio account','A Google login must have at least one visible identity.',act('hide-id'))}${done()}`);break;
 case 'connect': show('Connect YouTube',`<p>In Tuber, you approve access in your browser, then choose a YouTube identity here. This study never opens Google or displays a real device code.</p>${pill('Simulate browser approval',act('approve'),'primary')}${pill('Cancel',act('dismiss'))}`);break;
 case 'choose': show('Choose an identity',(state.logins.includes(0)?[2]:[0,1]).map(i=>row('user',identityNames[i],'Sample YouTube identity',act('connect-id',`data-id="${i}"`))).join(''));break;
 case 'signout': show('Sign out?',`<p>Removes ${state.identity===2?identityNames[2]:identityNames[0]} and its YouTube identities from Tuber on this device. It does not sign you out of Google in your browser.</p><div class="form-actions">${pill('Cancel',act('dismiss','autofocus'))}${pill('Sign out',act('confirm-signout'),'primary')}</div>`);break;
 case 'file': show('Open a local file',`<p>Android’s file picker would open here. Try the offline player without sharing a file or signing in.</p>${row('file','Local video sample.mp4','On this device',act('watch','data-id="8"'))}`);break;
 case 'theme': show('App theme',row('settings','Root Cellar','Sage green',act('set-theme','data-value="root"'),state.theme==='root'?'check':'')+row('settings','Ember Yam','Warm plum',act('set-theme','data-value="ember"'),state.theme==='ember'?'check':''));break;
 case 'startup':show('Auto startup quality',choices(preferenceChoices.startQuality,state.startQuality,'startQuality'));break;
 case 'updates':show('App updates','<p>Android version and release notes belong here. No update feed is contacted in this study.</p>'+pill('Check for updates',act('check-update'))+'<p id="update-status" role="status"></p>');break;
 case 'player-options': show('Player settings',row('settings','Quality',state.quality,act('quality'))+row('play','Playback speed',state.speed,act('speed'))+`<label>${svg('volume')} Volume <input class="meter" id="volume" type="range" min="0" max="100" value="${state.volume}"></label>`);break;
 case 'quality':show('Quality',choices(preferenceChoices.quality,state.quality,'quality'));break;
 case 'speed':show('Playback speed',choices(preferenceChoices.speed,state.speed,'speed'));break;
 case 'captions':show('Captions',choices(preferenceChoices.cc,state.cc,'cc'));break;
 case 'chapter':show('Chapters',chapterNames.map((n,i)=>chapterTimes[i]<duration(video())?row('play',n,timeLabel(chapterTimes[i]),act('jump-chapter',`data-id="${i}"`)):'').join(''));break;
 case 'diagnostics':show('Playback progress',`<p>Sample startup timeline</p><div class="group">${['Load video details','Find video streams','Open native player','Confirm advancing playback'].map((t,i)=>i===1?`<details><summary>${t} · 0.38 s</summary><p>Sample stream checks: 4 of 4 checked</p></details>`:`<div class="row">${svg(state.failed&&i>=2?'close':'check')}<span><strong>${t}</strong><small>${state.failed&&i>=2?'Not reached':['0.12 s','','0.24 s','0.18 s'][i]}</small></span></div>`).join('')}</div>${pill('Copy startup summary',act('summary-copy'))}${state.failed?pill('Retry playback',act('retry-play'),'primary'):''}<p role="status" id="copy-status"></p>`);break;
 case 'subscribe': {const sub=account().subs.has(video().channel);show(sub?'Unsubscribe?':'Subscribe?',`<p>${video().channel} · ${name()}</p><div class="form-actions">${pill('Cancel',act('dismiss','autofocus'))}${pill(sub?'Unsubscribe':'Subscribe',act('confirm-sub'),'primary')}</div>`);break;}
 case 'save': show('Save to…',`<p>YouTube playlists · ${name()}</p>${account().lists.map((l,i)=>`<label class="row"><input type="checkbox" data-save="${i}" ${l.ids.has(video().id)?'checked':''}><span><strong>${escape(l.name)}</strong><small>${l.privacy}</small></span></label>`).join('')}${row('list','New playlist','',act('new-list'))}${done()}`);break;
 case 'new-list': show('New playlist',`<form id="new-list-form"><label>Title<input class="field" id="list-name" maxlength="48" required autofocus></label><label>Visibility<select class="field" id="privacy">${options(['Private','Unlisted','Public'])}</select></label><p>Creating this playlist adds the current video to it.</p><div class="form-actions">${pill('Cancel',act('save'))}<button class="pill primary" type="submit">Create</button></div></form>`);break;
 case 'share':show('Share video',`<label for="share-url">Sample YouTube link</label><div class="pair"><input class="field" id="share-url" value="${shareLink()}" readonly>${ib('copy','Copy link',act('copy'))}</div><label><input type="checkbox" id="share-pos" ${sharePosition?'checked':''}> Include position (${timeLabel(state.time)})</label><label><input type="checkbox" id="share-short" ${shareShort?'checked':''}> Use short link</label><p id="copy-status" role="status"></p>`);break;
 case 'download':{
  const drop=(label,control,values,current)=>`<label>${label}<select class="field" id="${control}">${values.map(v=>`<option ${v===current?'selected':''}>${v}</option>`).join('')}</select></label>`;
  show('Download formats',`<p>Only save videos you’re allowed to download. This study doesn’t create files.</p>${drop('Media','download-mode',['Video + audio','Audio only'],state.formatMode)}<div class="pair file-pair">${drop('Format','download-format',currentFormats(),state.downloadFormat)}${drop('Quality','download-quality',formatQualities(),state.downloadQuality)}</div><div class="form-actions">${pill('Choose location',act('download-location'),'primary')}</div>`);break;}
 case 'download-location':show('Save to device',`<p>${video().title} · ${state.downloadFormat} · ${state.downloadQuality}</p><label>File name<input class="field" value="tuber-sample.${state.downloadFormat.toLowerCase()}"></label><p>Sample folder: Downloads</p><div class="form-actions">${pill('Cancel',act('dismiss'))}${pill('Start sample download',act('download-start'),'primary')}</div>`);break;
 case 'file-info':{const d=state.downloads[id]; const rowAction=(title,key)=>row('file',title,'',act(key,`data-id="${id}"`));show(d.status,`<p>${videos[d.id].title} · ${d.format} · ${d.quality}</p>${d.status==='Completed'?rowAction('Open file','open-file')+rowAction('Show in Files','show-file'):d.status==='Downloading'?rowAction('Cancel download','cancel-download')+rowAction('Finish sample download','finish-download'):rowAction('Retry cleanup','clean-download')}`);break;}
 case 'show-file':show('Show in Files','<p>The Android Files app would show the saved video in Downloads.</p>'+done());break;
 }
}
function resetIdentity(id){
 state.identity=id;state.historyCount=3;state.channel='All';state.memory={};state.pos={};state.stack=[];
 state.watch=null;state.local=false;state.playing=false;state.full=false;state.failed=false;
 state.page=id===null?'You':'Home';sheet.close();render({scroll:0});screen.focus({preventScroll:true});
}
function mainAction(el){
 const {act:action,value,key}=el.dataset, id=Number(el.dataset.id??0);
 switch(action){
 case 'back':back();break;
 case 'minimize':leaveWatch(false);break;
 case 'close-watch':leaveWatch(true);break;
 case 'restore-watch':state.playerFrom={page:state.page,scroll:screen.scrollTop};state.page='Watch';render({scroll:0});break;
 case 'watch':sheet.close();startWatch(id);break;
 case 'play':if(!state.failed){if(state.time>=duration(video()))state.time=0;state.playing=!state.playing;render();}break;
 case 'retry-play':sheet.close();state.failed=false;state.playing=true;render();break;
 case 'full':state.full=!state.full;render({scroll:0});break;
 case 'jump-chapter':state.time=chapterTimes[id];sheet.close();render();break;
 case 'choice':state[key]=preferenceChoices[key][id];sheet.close();render();break;
 case 'search-toggle':{const m=pageMemory();m.open=!m.open;if(!m.open){m.query='';m.applied='';}render({scroll:0});byId('query')?.focus();break;}
 case 'clear-search': pageMemory().query='';pageMemory().applied='';render({scroll:0});byId('query')?.focus();break;
 case 'channel':state.channel=value;render({scroll:0});break;
 case 'older':state.historyCount=5;render();break;
 case 'refresh':sheet.close();if(state.page==='History')state.historyCount=3;if(state.scenario!=='Playback error')state.scenario='Normal';render({scroll:0});break;
 case 'scenario':state.scenario=['Normal','Empty feed','Feed error','Playback error'][id];sheet.close();render({scroll:0});break;
 case 'playlist':state.openedList=id;navigate('Playlist');break;
 case 'account':openSheet(signed()?'account':'connect');break;
 case 'switch-login':resetIdentity(id===0?state.defaultId:id);break;
 case 'switch-id':resetIdentity(id);break;
 case 'default-id':state.defaultId=id;openSheet('manage');break;
 case 'hide-id':state.hidden=!state.hidden;if(state.hidden){state.defaultId=0;if(state.identity===1){resetIdentity(0);openSheet('manage');break;}}openSheet('manage');break;
 case 'approve':openSheet('choose');break;
 case 'connect-id':state.logins.push(id===2?2:0);resetIdentity(id);break;
 case 'confirm-signout':state.logins=state.logins.filter(l=>l!==(state.identity===2?2:0));resetIdentity(state.logins.length?(state.logins[0]===0?state.defaultId:2):null);break;
 case 'set-theme':state.theme=value;sheet.close();render();break;
 case 'history-toggle':state.historyUpdates=!state.historyUpdates;render();break;
 case 'check-update':byId('update-status').textContent='No live Android update check in this prototype.';break;
 case 'like': account().liked.has(video().id)?account().liked.delete(video().id):account().liked.add(video().id);render();document.querySelector('#screen [data-act="like"]')?.focus({preventScroll:true});break;
 case 'subscribe': openSheet(signed()?'subscribe':'connect');break;
 case 'confirm-sub':{const subs=account().subs,ch=video().channel;if(subs.has(ch)){subs.delete(ch);if(state.channel===ch)state.channel='All';}else subs.add(ch);sheet.close();render();break;}
 case 'share':sharePosition=false;shareShort=false;openSheet('share');break;
 case 'copy':case 'summary-copy':{
  const text=action==='copy'?shareLink():'Tuber design study · sample startup summary · no live measurements';
  const status=byId('copy-status');
  navigator.clipboard?.writeText(text).then(()=>{status.textContent='Copied sample text.';},()=>{status.textContent='Copy unavailable in this preview.';});
  if(!navigator.clipboard)status.textContent='Copy unavailable in this preview.';
  break;}
 case 'download-start':state.downloads.push({id:state.watch,format:state.downloadFormat,quality:state.downloadQuality,status:'Downloading'});sheet.close();navigate('Downloads');break;
 case 'finish-download':state.downloads[id].status='Completed';sheet.close();render();break;
 case 'cancel-download':state.downloads[id].status='Canceled';sheet.close();render();break;
 case 'clean-download':state.downloads.splice(id,1);sheet.close();render();break;
 case 'open-file':sheet.close();startWatch(8);break;
 case 'dismiss':sheet.close();break;
 default:openSheet(action,id);
 }
}
document.addEventListener('click',e=>{
 const el=e.target.closest('button');if(!el)return;
 if(el.dataset.layout){state.layout=el.dataset.layout;render();return;}
 if(el.dataset.go){const dest=el.dataset.go;navigate(dest,el.closest('nav')!==null);if(el.closest('.jumps'))phone.scrollIntoView({block:'nearest'});return;}
 if(el.hasAttribute('data-submit')){e.preventDefault();el.closest('form').requestSubmit();return;}
 if(el.dataset.act){mainAction(el);if(el.closest('.jumps'))phone.scrollIntoView({block:'nearest'});}
});
document.addEventListener('submit',e=>{
 e.preventDefault();
 if(e.target.id==='search-form'){pageMemory().applied=pageMemory().query;render({scroll:0});byId('query')?.focus();}
 if(e.target.id==='new-list-form'){
  const input=byId('list-name'),n=input.value.trim();if(!n){input.value='';input.reportValidity();return;}
  account().lists.push({name:n,privacy:byId('privacy').value,ids:new Set([video().id])});openSheet('save');
 }
});
document.addEventListener('input',e=>{
 const el=e.target;
 if(el.id==='query'){
  const m=pageMemory();m.query=el.value;
  if(state.page!=='Home'){
   const form=el.closest('form');
   const updated=document.createElement('template');updated.innerHTML=browse();
   updated.content.querySelector('form')?.remove();
   while(form.nextSibling)form.nextSibling.remove();
   screen.append(updated.content);
  }
 }
 if(el.id==='seek'){state.time=Number(el.value);byId('elapsed').textContent=timeLabel(state.time);}
 if(el.id==='volume')state.volume=Number(el.value);
});
document.addEventListener('change',e=>{
 const el=e.target;
 if(el.hasAttribute('data-save')){const ids=account().lists[el.dataset.save].ids;el.checked?ids.add(video().id):ids.delete(video().id);}
 if(el.id==='share-pos'||el.id==='share-short'){sharePosition=byId('share-pos').checked;shareShort=byId('share-short').checked;byId('share-url').value=shareLink();}
 if(el.id==='download-mode'||el.id==='download-format'){
  if(el.id==='download-mode'){state.formatMode=el.value;state.downloadFormat=currentFormats()[0];}
  else state.downloadFormat=el.value;
  state.downloadQuality=formatQualities()[0];openSheet('download');byId(el.id)?.focus();
 }
 if(el.id==='download-quality')state.downloadQuality=el.value;
});
sheet.addEventListener('close',()=>{
 if(sheet.open)return;
 if(modal==='save'||modal==='new-list')render();
 if(opener?.isConnected)opener.focus({preventScroll:true});
 else if(state.page==='Watch')document.querySelector(`#screen [data-act="${modal}"]`)?.focus({preventScroll:true});
});
document.addEventListener('keydown',e=>{if(e.key==='Escape'&&!sheet.open&&phone.contains(document.activeElement)){e.preventDefault();back();}});
setInterval(()=>{
 if(!state.playing||state.watch===null)return;
 const total=duration(video());state.time=Math.min(total,state.time+1);
 if(byId('seek')){byId('seek').value=state.time;byId('elapsed').textContent=timeLabel(state.time);}
 if(state.time===total){state.playing=false;render();}
},1000);
render({scroll:0});
