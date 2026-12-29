// NoorWayz (نور وايز) — vision assistant for blind users
// YOLO11n (native ONNX Runtime on Android) + friendly Arabic guidance + day-long recording for family + SOS
{
const SZ = 416, IOU = 0.45, CONF = 0.45;
const EN = ['person','bicycle','car','motorcycle','airplane','bus','train','truck','boat','traffic light','fire hydrant','stop sign','parking meter','bench','bird','cat','dog','horse','sheep','cow','elephant','bear','zebra','giraffe','backpack','umbrella','handbag','tie','suitcase','frisbee','skis','snowboard','sports ball','kite','baseball bat','baseball glove','skateboard','surfboard','tennis racket','bottle','wine glass','cup','fork','knife','spoon','bowl','banana','apple','sandwich','orange','broccoli','carrot','hot dog','pizza','donut','cake','chair','couch','potted plant','bed','dining table','toilet','tv','laptop','mouse','remote','keyboard','cell phone','microwave','oven','toaster','sink','refrigerator','book','clock','vase','scissors','teddy bear','hair drier','toothbrush'];
const AR = ['شخص','دراجة','سيارة','دراجة نارية','طائرة','حافلة','قطار','شاحنة','قارب','إشارة مرور','صنبور حريق','لافتة قف','عداد موقف','مقعد','طائر','قطة','كلب','حصان','خروف','بقرة','فيل','دب','حمار وحشي','زرافة','حقيبة ظهر','مظلة','حقيبة يد','ربطة عنق','حقيبة سفر','قرص طائر','زلاجات','لوح تزلج','كرة','طائرة ورقية','مضرب','قفاز','لوح تزلج بعجلات','لوح ركوب الأمواج','مضرب تنس','زجاجة','كأس','كوب','شوكة','سكين','ملعقة','وعاء','موزة','تفاحة','شطيرة','برتقالة','بروكلي','جزرة','نقانق','بيتزا','كعكة دونات','كعكة','كرسي','أريكة','نبتة','سرير','طاولة','مرحاض','شاشة','حاسوب محمول','فأرة حاسوب','جهاز تحكم','لوحة مفاتيح','هاتف','ميكروويف','فرن','محمصة','حوض','ثلاجة','كتاب','ساعة','مزهرية','مقص','دمية دب','مجفف شعر','فرشاة أسنان'];
// typical real-world height (m) used for rough distance
const H = {person:1.7,bicycle:1.1,car:1.5,motorcycle:1.2,bus:3.2,train:3.8,truck:3.2,'traffic light':0.9,'fire hydrant':0.7,'stop sign':0.75,bench:0.9,cat:0.3,dog:0.55,horse:1.6,cow:1.4,sheep:0.8,chair:0.9,couch:0.9,bed:0.6,'dining table':0.75,toilet:0.75,refrigerator:1.7,tv:0.6,laptop:0.25,suitcase:0.6,backpack:0.5,'potted plant':0.6,bottle:0.25,cup:0.12,'cell phone':0.15,umbrella:1.0};
const VEH = new Set(['car','bus','truck','motorcycle','bicycle','train']);
const $ = id => document.getElementById(id);
const A = window.Android || null;
const NATIVE = !!(A && A.isNative && A.isNative());   // Android app: camera + YOLO run natively
const ORT_BASE = window.ORT_BASE || 'https://cdn.jsdelivr.net/npm/onnxruntime-web@1.20.1/dist/';
if(NATIVE) document.documentElement.classList.add('native');
const vid = $('vid'), ov = $('ov'), octx = ov.getContext('2d');
const pre = document.createElement('canvas'); pre.width = pre.height = SZ;
const pctx = pre.getContext('2d', { willReadFrequently: true });
const input = new Float32Array(3*SZ*SZ);

// ---------- prefs (stored natively so the SOS service can read them) ----------
const DEF = { v:4, lang:'ar', rate:1.0, narrate:true, beeps:true, record:true, audio:true, capGB:8, dark:true, name:'', phone:'' };
let P = { ...DEF };
try{ Object.assign(P, JSON.parse((A && A.getPrefs ? A.getPrefs() : localStorage.getItem('basira')) || '{}')); }catch(e){}
if((P.v||0) < 4){ P.v = 4; P.lang = 'ar'; P.beeps = true; saveP(); }   // v4: Arabic voice by default
function saveP(){ const s = JSON.stringify(P); try{ A && A.setPrefs ? A.setPrefs(s) : localStorage.setItem('basira', s); }catch(e){} }

// Clear standard Arabic, written so Arabic voices read it right: numbers as words with correct agreement,
// and «بُعد» with a damma so it is read as "distance", not «بَعد» ("after").
const STEPS_AR = ['','خطوة واحدة','خطوتين','ثلاث خطوات','أربع خطوات','خمس خطوات','ست خطوات','سبع خطوات','ثماني خطوات','تسع خطوات','عشر خطوات'];
const ONES_G = ['','واحد','اثنين','ثلاثة','أربعة','خمسة','ستة','سبعة','ثمانية','تسعة','عشرة'];          // after «نحو»
const TENS_G = ['','عشرة','عشرين','ثلاثين','أربعين','خمسين','ستين','سبعين','ثمانين','تسعين'];
const ONES_N = ['','واحد','اثنان','ثلاثة','أربعة','خمسة','ستة','سبعة','ثمانية','تسعة','عشرة'];          // after «هناك»
const TENS_N = ['','عشرة','عشرون','ثلاثون','أربعون','خمسون','ستون','سبعون','ثمانون','تسعون'];
function metresAr(n){
  if(n<=1) return 'متر واحد'; if(n===2) return 'مترين'; if(n<=10) return ONES_G[n]+' أمتار';
  if(n===11) return 'أحد عشر مترًا'; if(n===12) return 'اثني عشر مترًا'; if(n<20) return ONES_G[n-10]+' عشر مترًا';
  if(n<100) return (n%10 ? ONES_G[n%10]+' و' : '') + TENS_G[Math.floor(n/10)] + ' مترًا';
  return 'مئة متر';
}
// a counted masculine noun as the subject: w = {one, two, few (3–10, plural), many (11+, singular accusative)}
function countAr(n, w){
  if(n===1) return w.one; if(n===2) return w.two; if(n<=10) return ONES_N[n]+' '+w.few;
  if(n===11) return 'أحد عشر '+w.many; if(n===12) return 'اثنا عشر '+w.many; if(n<20) return ONES_N[n-10]+' عشر '+w.many;
  return (n%10 ? ONES_N[n%10]+' و' : '') + TENS_N[Math.floor(n/10)] + ' ' + w.many;
}
const T = {
  ar:{ pos:['على يسارك','أمامك مباشرة','على يمينك'], there:'هناك ', comma:'، ', and:'، و', none:'لا يوجد شيء أمامك الآن، والطريق خالٍ.',
       far:d=>{ const n=Math.max(1,Math.round(d/0.7)); if(n<=10) return 'على بُعد '+STEPS_AR[n];
                return 'على بُعد نحو '+metresAr(d<12.5 ? Math.round(d) : Math.round(d/5)*5); },
       more:n=>'وهناك '+countAr(n,{one:'شيء آخر',two:'شيئان آخران',few:'أشياء أخرى',many:'شيئًا آخر'})+' حولك',
       people:n=>'هناك '+countAr(n,{one:'شخص واحد',two:'شخصان',few:'أشخاص',many:'شخصًا'})+' حولك',
       ready:'أهلًا بك، أنا نور وايز، وأنا معك. سأنبّهك إذا اقترب منك شيء. وإذا أردت أن تعرف ما أمامك، فالمس الشاشة.', recOn:' والتسجيل يعمل حتى تطمئن أسرتك عليك.',
       help:'هل أنت بخير؟ إذا احتجت إلى مساعدة، فاضغط مطوّلًا على زر رفع الصوت، وسأتصل بأسرتك.', test:'أهلًا، هذا صوتي. إذا كنت تسمعني بوضوح، فكل شيء على ما يرام.',
       noVoice:'لا يوجد صوت عربي على الهاتف. حمّله من إعدادات تحويل النص إلى كلام.' },
  en:{ pos:['on your left','in front of you','on your right'], there:'a ', comma:', ', and:', and ', none:'Nothing in front of you right now, the way is clear',
       far:d=>{ const n=Math.max(1,Math.round(d/0.7)); return n===1 ? 'one step away' : n<=10 ? `${n} steps away` : `about ${Math.round(d)} meters away`; },
       more:n=>`and ${n} more things around you`, people:n=>`${n} people around you`,
       ready:"Hi, I'm NoorWayz and I'm with you. I'll let you know if something gets close. Tap the screen any time to hear what's in front of you.", recOn:' Recording is on so your family can check in.',
       help:'Are you okay? If you need help, hold the volume up button and I will call your family.', test:'Hi, this is my voice. If you can hear me clearly, all is good.',
       noVoice:'No Arabic voice found.' }
};
const t = () => T[P.lang] || T.ar;
const nm = c => (P.lang==='en' ? EN : AR)[c];
const pos3 = o => o.pos==='left'?0:o.pos==='right'?2:1;
const KIND = { ar:['شيء','جدار','عمود'], en:['something','wall','pole'] };
const lbl = o => o.c < 0 ? KIND[P.lang==='en'?'en':'ar'][o.kind] : nm(o.c);

window.toast = s => toast(s);
function toast(s){ const e=$('toast'); e.textContent=s; e.style.display='block'; clearTimeout(toast.h); toast.h=setTimeout(()=>e.style.display='none',2600); }
function speak(text, urgent=false){
  if(A && A.speak){ A.speak(text, P.lang, P.rate, urgent); return; }
  if(!window.speechSynthesis) return;
  if(urgent) speechSynthesis.cancel();
  const u = new SpeechSynthesisUtterance(text); u.lang = P.lang==='en'?'en-US':'ar-EG'; u.rate = P.rate; speechSynthesis.speak(u);
}
const speaking = () => A && A.isSpeaking ? A.isSpeaking() : !!(window.speechSynthesis && speechSynthesis.speaking);
const vibrate = p => { try{ navigator.vibrate && navigator.vibrate(p); }catch(e){} };

// ---------- model ----------
let session, inName, outName;
async function fetchProgress(url){
  const r = await fetch(url), total = +r.headers.get('Content-Length') || 12.8e6;
  const rd = r.body.getReader(), parts = []; let got = 0;
  for(;;){ const {done, value} = await rd.read(); if(done) break; parts.push(value); got += value.length;
    $('bar').firstElementChild.style.width = Math.min(100, got/total*100)+'%'; }
  const buf = new Uint8Array(got); let o = 0; for(const p of parts){ buf.set(p,o); o += p.length; } return buf;
}
const loadScript = src => new Promise((ok, no) => { const e=document.createElement('script'); e.src=src; e.onload=ok; e.onerror=no; document.head.appendChild(e); });
async function loadModel(){
  await loadScript(ORT_BASE + 'ort.webgpu.min.js');
  ort.env.wasm.wasmPaths = ORT_BASE;
  ort.env.wasm.numThreads = self.crossOriginIsolated ? Math.min(4, navigator.hardwareConcurrency||2) : 1;
  const model = await fetchProgress('yolo11s.onnx');
  $('msg').textContent = 'تجهيز المحرك…';
  const wasm = await ort.InferenceSession.create(model, { executionProviders:['wasm'], graphOptimizationLevel:'all' });
  session = wasm; let label = `CPU ×${ort.env.wasm.numThreads}`;
  if(navigator.gpu){
    try{
      const gpu = await ort.InferenceSession.create(model, { executionProviders:['webgpu'] });
      const tt = new Float32Array(3*SZ*SZ); let x = 12345;
      for(let i=0;i<tt.length;i++){ x=(x*1103515245+12345)&0x7fffffff; tt[i]=((i%SZ)/SZ+(x%1000)/4000)%1; }
      const n = wasm.inputNames[0], o = wasm.outputNames[0];
      const a = (await wasm.run({[n]:new ort.Tensor('float32',tt,[1,3,SZ,SZ])}))[o].data;
      const b = (await gpu.run({[n]:new ort.Tensor('float32',tt.slice(),[1,3,SZ,SZ])}))[o].data;
      const N = a.length/84; let dB=0, dC=0;
      for(let i=0;i<a.length;i++){ const d=Math.abs(a[i]-b[i]); if(i<4*N) dB=Math.max(dB,d); else dC=Math.max(dC,d); }
      if(dB<3 && dC<0.03 && !isNaN(dB+dC)){ session = gpu; label = 'GPU'; } else gpu.release?.();
    }catch(e){ console.warn('WebGPU unavailable', e); }
  }
  $('ep').textContent = label; $('iEng').textContent = label;
  inName = session.inputNames[0]; outName = session.outputNames[0];
}

// ---------- camera ----------
let stream = null;
async function startCamera(){
  const v = { facingMode:'environment', width:{ideal:1280}, height:{ideal:720} };
  try{ stream = await navigator.mediaDevices.getUserMedia({ video:v, audio: P.record && P.audio }); }
  catch(e){ stream = await navigator.mediaDevices.getUserMedia({ video:v, audio:false }); }
  vid.srcObject = stream; await vid.play();
}

// ---------- detection ----------
let busy = false, dets = [], objs = [], frames = 0, fpsT = performance.now();
function preprocess(){
  const vw=vid.videoWidth, vh=vid.videoHeight, r=Math.min(SZ/vw,SZ/vh), nw=Math.round(vw*r), nh=Math.round(vh*r), dx=(SZ-nw)/2, dy=(SZ-nh)/2;
  pctx.fillStyle='#727272'; pctx.fillRect(0,0,SZ,SZ); pctx.drawImage(vid,dx,dy,nw,nh);
  const d=pctx.getImageData(0,0,SZ,SZ).data, Q=SZ*SZ;
  for(let i=0,p=0;i<Q;i++,p+=4){ input[i]=d[p]/255; input[i+Q]=d[p+1]/255; input[i+2*Q]=d[p+2]/255; }
  return {r,dx,dy,vw,vh};
}
function iou(a,b){ const x1=Math.max(a.x,b.x),y1=Math.max(a.y,b.y),x2=Math.min(a.x+a.w,b.x+b.w),y2=Math.min(a.y+a.h,b.y+b.h),i=Math.max(0,x2-x1)*Math.max(0,y2-y1); return i/(a.w*a.h+b.w*b.h-i); }
function post(out, m){
  const data=out.data, N=out.dims[2], nc=out.dims[1]-4, cand=[];
  for(let j=0;j<N;j++){ let best=0,cls=-1; for(let c=0;c<nc;c++){ const s=data[(4+c)*N+j]; if(s>best){best=s;cls=c;} }
    if(best<CONF) continue; const cx=data[j],cy=data[N+j],w=data[2*N+j],h=data[3*N+j];
    cand.push({x:(cx-w/2-m.dx)/m.r,y:(cy-h/2-m.dy)/m.r,w:w/m.r,h:h/m.r,s:best,c:cls}); }
  cand.sort((a,b)=>b.s-a.s); const keep=[];
  for(const d of cand){ if(keep.every(k=>k.c!==d.c||iou(k,d)<IOU)) keep.push(d); if(keep.length>=50) break; }
  return keep;
}
function enrich(list, vw, vh){
  const f = vh >= vw ? vh/1.23 : vh/0.73;          // focal length from ~63° / ~40° vertical FOV
  return list.map(d=>{
    const name = EN[d.c], cx = (d.x + d.w/2)/vw;
    const pos = cx < 0.33 ? 'left' : cx > 0.67 ? 'right' : 'ahead';
    const dist = Math.max(0.3, Math.min(30, (H[name]||0.5) * f / Math.max(1, d.h)));
    return { ...d, name, pos, dist, key: name+'|'+pos };
  }).sort((a,b)=>a.dist-b.dist);
}
async function detect(){
  if(busy || !session || vid.readyState<2) return; busy = true;
  try{ const m=preprocess(), t0=performance.now();
    const res = await session.run({[inName]:new ort.Tensor('float32',input,[1,3,SZ,SZ])});
    $('ms').textContent = Math.round(performance.now()-t0);
    dets = post(res[outName], m); dets.vw=m.vw; dets.vh=m.vh; objs = enrich(dets, m.vw, m.vh); frames++;
  }catch(e){ console.error(e); }
  busy = false;
}
// native: [x,y,w,h,cls,trackId,dist,pos(0 left,1 ahead,2 right),level]
let nativeQuiet = 0;
// depth: [x,y,w,h,dist,kind(0 something,1 wall,2 pole),pos,level] — obstacles YOLO has no name for
window.nativeDepth = ok => { window.depthOk = ok; };
window.engineExtra = s => { if(engine !== '—' && !engine.includes(s)){ engine += s; try{ $('iEng').textContent = engine; }catch(e){} } };
window.nativeDets = (arr, vw, vh, ms, alert, dep) => {
  dets = arr.map(a=>({x:a[0],y:a[1],w:a[2],h:a[3],c:a[4],id:a[5],dist:a[6],pos:['left','ahead','right'][a[7]],level:a[8],name:EN[a[4]]}));
  if(dep && !dets.some(d => d.level && Math.abs(d.dist - dep[4]) < 0.7))
    dets.push({x:dep[0],y:dep[1],w:dep[2],h:dep[3],c:-1,dist:dep[4],kind:dep[5],pos:['left','ahead','right'][dep[6]],level:dep[7],name:['obstacle','wall','pole'][dep[5]]});
  dets.sort((a,b)=>a.dist-b.dist);
  dets.vw=vw; dets.vh=vh; objs = dets.map(d=>({...d, key:d.name+'|'+d.pos})); frames++; $('ms').textContent = ms;
  if(alert) nativeQuiet = Date.now() + 3500;
};
let heat = 0;
let saver = false;
const engLabel = () => engine + (heat>=2 ? ' · hot, slowed' : '') + (saver ? ' · battery saver' : '');
window.nativeThermal = s => { heat = s; $('iEng').textContent = engLabel(); };
window.nativePower = low => { saver = !!low; $('iEng').textContent = engLabel(); };
let engine = '—', lastDraw = 0;
function draw(){
  if(P.dark) return;
  const n = performance.now(); if(n - lastDraw < 66) return; lastDraw = n;   // ~15 fps overlay is enough
  const cw=ov.clientWidth, ch=ov.clientHeight, dpr=devicePixelRatio||1;
  if(ov.width!==cw*dpr||ov.height!==ch*dpr){ ov.width=cw*dpr; ov.height=ch*dpr; }
  octx.setTransform(dpr,0,0,dpr,0,0); octx.clearRect(0,0,cw,ch); if(!dets.vw) return;
  const s=Math.max(cw/dets.vw,ch/dets.vh), ox=(cw-dets.vw*s)/2, oy=(ch-dets.vh*s)/2;
  octx.lineWidth=3; octx.font='600 14px system-ui'; octx.textBaseline='top';
  for(const o of objs){ const x=ox+o.x*s,y=oy+o.y*s,txt=`${lbl(o)} ${o.dist.toFixed(1)}m`, col=(o.level===2||(!NATIVE&&VEH.has(o.name)))?'#ff4d5e':'#ffd400';
    octx.strokeStyle=col; octx.strokeRect(x,y,o.w*s,o.h*s); const tw=octx.measureText(txt).width+10;
    octx.fillStyle=col; octx.fillRect(x,Math.max(0,y-21),tw,21); octx.fillStyle='#000'; octx.fillText(txt,x+5,Math.max(0,y-21)+3); }
}
function loop(){ if(!NATIVE) detect(); draw();
  const now=performance.now(); if(now-fpsT>1000){ $('fps').textContent=(frames*1000/(now-fpsT)).toFixed(1); frames=0; fpsT=now; }
  if(P.dark) setTimeout(loop, 500); else requestAnimationFrame(loop); }

// ---------- speech guidance (calm: each thing is mentioned once) ----------
// Close objects and collisions are handled natively (beeps, vibration, one short sentence).
// Here we only narrate useful new things, once per object, never on top of other speech.
const IMPORTANT = new Set(['wall','pole','obstacle','person','car','bus','truck','motorcycle','bicycle','train','traffic light','stop sign','bench','chair','couch','dining table','bed','toilet','dog','cat','potted plant','fire hydrant','suitcase','refrigerator','sink','tv']);
const toldId = new Set(), toldCls = new Map();
let lastTalk = 0;
function phrase(o){ const T_=t(); return T_.there + lbl(o) + ' ' + T_.pos[pos3(o)] + T_.comma + T_.far(o.dist); }
function describeNow(){
  vibrate(30);
  if(!objs.length){ speak(t().none, true); return; }
  const top = objs.slice(0,3).map(phrase), people = objs.filter(o=>o.name==='person').length;
  let s = top.join(t().and);
  if(objs.length > 3) s += '. ' + t().more(objs.length-3);
  if(people > 2) s = t().people(people) + '. ' + s;
  speak(s, true); lastTalk = Date.now();
  for(const o of objs){ if(o.id) toldId.add(o.id); toldCls.set(o.name, Date.now()); }
}
window.describeNow = describeNow;
let lastWarn = new Map();
function guide(){
  const now = Date.now();
  if(!NATIVE){                                   // browser fallback: simple hazard warning
    for(const o of objs){
      const hazard = (VEH.has(o.name) && o.dist < 5) || (o.pos==='ahead' && o.dist < 1.0);
      if(!hazard || now - (lastWarn.get(o.key)||0) < 6000) continue;
      lastWarn.set(o.key, now); speak((P.lang==='en'?'Careful, ':'انتبه، ') + phrase(o), true); vibrate([200,100,200]); return;
    }
  }
  if(!P.narrate || speaking() || now < nativeQuiet || (A && A.quiet && A.quiet())) return;
  if(now - lastTalk < 5000) return;              // leave breathing room between sentences
  const fresh = objs.filter(o => o.dist < 6 && (IMPORTANT.has(o.name) || o.dist < 2.5) && !o.level
    && !(o.id && toldId.has(o.id)) && now - (toldCls.get(o.name)||0) > 25000);
  if(!fresh.length) return;
  const pick = fresh.slice(0, 2);
  speak(pick.map(phrase).join(t().and)); lastTalk = now;
  for(const o of pick){ if(o.id) toldId.add(o.id); toldCls.set(o.name, now); }
  if(toldId.size > 500) toldId.clear();
}
setInterval(()=>{ if(session || NATIVE) guide(); }, 700);

// ---------- GPS ----------
const S = { lat:null, lon:null, acc:null, spd:null };
window.nativeLocation = (lat, lon, acc, spd) => {
  Object.assign(S, { lat, lon, acc, spd: spd==null?null:spd*3.6 });
  $('iGps').textContent = `${lat.toFixed(5)}, ${lon.toFixed(5)} ±${Math.round(acc||0)}m`;
  $('iSpd').textContent = S.spd==null ? '—' : S.spd.toFixed(1)+' km/h';
};
function startGPS(){
  $('iGps').textContent = 'Searching…';
  if(A && A.startGps){ A.startGps(); return; }
  navigator.geolocation?.watchPosition(p=>window.nativeLocation(p.coords.latitude,p.coords.longitude,p.coords.accuracy,p.coords.speed),
    ()=>{}, { enableHighAccuracy:true, maximumAge:0, timeout:30000 });
}

// ---------- safety events ----------
let events = 0, lastMotion = 0, crowdSince = 0, lastCrowd = 0;
function logEvent(type){ events++; $('iEv').textContent = events; protect = true; track.push(row(type)); }
window.onSos = () => logEvent('SOS');
addEventListener('devicemotion', e=>{
  const r=e.rotationRate||{}, a=e.acceleration;
  if(!a || a.x==null) return;
  const amag=Math.hypot(a.x,a.y,a.z), rot=Math.hypot(r.alpha||0,r.beta||0,r.gamma||0), now=Date.now();
  if((amag>12 || rot>300) && now-lastMotion>10000){       // jolt / push / fall
    lastMotion=now; logEvent('HARSH_MOTION'); vibrate(300); speak(t().help, true);
  }
});
setInterval(()=>{                                          // several people very close for a while
  const near = objs.filter(o=>o.name==='person' && o.dist<1.5).length, now=Date.now();
  if(near>=2){ if(!crowdSince) crowdSince=now; if(now-crowdSince>10000 && now-lastCrowd>60000){ lastCrowd=now; logEvent('PEOPLE_CLOSE'); } }
  else crowdSince=0;
}, 1000);

// ---------- recording (5-minute segments for the family) ----------
const SEG_MS = 5*60*1000;
let recOn=false, segTimer=null, protect=false, track=[];
const stamp = () => { const d=new Date(), z=n=>String(n).padStart(2,'0'); return `${d.getFullYear()}-${z(d.getMonth()+1)}-${z(d.getDate())}_${z(d.getHours())}-${z(d.getMinutes())}-${z(d.getSeconds())}`; };
function row(ev=''){
  const seen = [...new Set(objs.slice(0,5).map(o=>o.name))].join(';');
  return [new Date().toISOString(), ev, S.lat??'', S.lon??'', S.spd==null?'':S.spd.toFixed(1), objs.filter(o=>o.name==='person').length, `"${seen}"`].join(',');
}
setInterval(()=>{ if(recOn) track.push(row()); $('iSeen').textContent = objs.slice(0,3).map(o=>o.name).join(', ') || '—'; }, 1000);
function csvNow(){ return 'time,event,lat,lon,speed_kmh,people,seen\n' + track.join('\n'); }
let videoOk = false;
function cut(cont){                                    // close the current 5-minute file (native, hardware H.264)
  A.recCut(protect, csvNow(), cont); protect = false; track = [];
}
function setRecording(on){
  if(!NATIVE || !videoOk){ $('recp').textContent='REC n/a'; $('iRec').textContent='Not available'; return; }
  if(on){ A.recStart(!!P.audio, +P.capGB || 8); if(!recOn){ recOn = true; protect=false; track=[]; clearInterval(segTimer); segTimer = setInterval(()=>cut(true), SEG_MS); } }
  else if(recOn){ recOn = false; clearInterval(segTimer); cut(false); }
  $('recp').textContent = recOn ? 'REC ●' : 'REC off'; $('recp').classList.toggle('on', recOn);
  $('iRec').textContent = recOn ? ('On → Movies/NoorWayz' + (window.labelsInVideo ? ' · labels' : '')) : 'Off';
}

// ---------- settings ----------
const ui = { pLang:'lang', pRate:'rate', pNarrate:'narrate', pBeeps:'beeps', pRecord:'record', pAudio:'audio', pCap:'capGB', pDark:'dark', pName:'name', pPhone:'phone' };
function fillSheet(){ for(const [id,k] of Object.entries(ui)){ const e=$(id); e.type==='checkbox' ? e.checked=!!P[k] : e.value=P[k]; } $('pRateV').textContent=(+P.rate).toFixed(1)+'×'; }
function readSheet(){ for(const [id,k] of Object.entries(ui)){ const e=$(id); P[k] = e.type==='checkbox' ? e.checked : (e.type==='range'||e.type==='number') ? +e.value : e.value.trim(); } }
function applyDark(){ $('dark').style.display = P.dark ? 'flex' : 'none'; if(P.dark) octx.clearRect(0,0,ov.width,ov.height); A && A.setDim && A.setDim(!!P.dark); }
$('pRate').oninput = e => $('pRateV').textContent = (+e.target.value).toFixed(1)+'×';
$('gear').onclick = e => { e.stopPropagation(); fillSheet(); $('sheet').style.display='block'; A && A.setDim && A.setDim(false); };
$('close').onclick = () => {
  const hadAudio = P.audio; readSheet(); saveP(); $('sheet').style.display='none'; applyDark();
  if(recOn && hadAudio !== P.audio) cut(true);       // next file uses the new audio setting
  setRecording(P.record); toast(P.lang==='en'?'Saved':'تم الحفظ');
};
$('tSpeak').onclick = () => { readSheet(); speak(t().test, true); };
$('tSos').onclick = () => { readSheet(); saveP(); A && A.sos ? A.sos() : toast('SOS works in the Android app'); };
$('stage').addEventListener('click', e => { if(e.target.id!=='gear') describeNow(); });

// ---------- start ----------
function ready(){
  startGPS(); $('splash').style.display='none'; applyDark();
  setRecording(P.record);
  setTimeout(()=>{ speak(t().ready + (recOn ? t().recOn : ''), true); lastTalk = Date.now();
    if(P.lang!=='en' && A && A.arabicVoice && !A.arabicVoice()) toast(t().noVoice); }, 600);
  requestAnimationFrame(loop);
}
window.nativeReady = (eng, vOk, ovOk) => {             // Android: model + camera are up
  engine = eng + (window.depthOk ? ' + Depth V2' : ''); videoOk = vOk; window.labelsInVideo = !!ovOk; $('ep').textContent = engine; $('iEng').textContent = engine;
  if(eng === 'error'){ $('msg').textContent = 'Model failed to load'; return; }
  ready();
};
async function start(){
  $('go').style.display='none'; $('msg').textContent='تشغيل الكاميرا…';
  try{ await startCamera(); }catch(e){ $('msg').textContent='Camera error: '+e.message; $('go').style.display='block'; return; }
  ready();
}
$('go').onclick = start;
if(NATIVE){ $('msg').textContent='تجهيز الكاميرا والذكاء الاصطناعي…'; $('bar').firstElementChild.style.width='60%'; A.startCamera(); }
else loadModel().then(()=>{ $('msg').textContent='جاهز'; $('go').style.display='block'; })
  .catch(e=>{ $('msg').textContent='Error: '+e.message; console.error(e); });
}
