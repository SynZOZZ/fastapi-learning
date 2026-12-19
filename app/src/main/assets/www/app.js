// Basira — vision assistant for blind users
// YOLOv8n (ONNX Runtime Web) + spoken guidance + day-long recording for family + SOS
{
const SZ = 416, IOU = 0.45, CONF = 0.45;
const EN = ['person','bicycle','car','motorcycle','airplane','bus','train','truck','boat','traffic light','fire hydrant','stop sign','parking meter','bench','bird','cat','dog','horse','sheep','cow','elephant','bear','zebra','giraffe','backpack','umbrella','handbag','tie','suitcase','frisbee','skis','snowboard','sports ball','kite','baseball bat','baseball glove','skateboard','surfboard','tennis racket','bottle','wine glass','cup','fork','knife','spoon','bowl','banana','apple','sandwich','orange','broccoli','carrot','hot dog','pizza','donut','cake','chair','couch','potted plant','bed','dining table','toilet','tv','laptop','mouse','remote','keyboard','cell phone','microwave','oven','toaster','sink','refrigerator','book','clock','vase','scissors','teddy bear','hair drier','toothbrush'];
const AR = ['شخص','عجلة','عربية','موتوسيكل','طيارة','أتوبيس','قطر','عربية نقل','مركب','إشارة مرور','حنفية حريق','علامة قف','عداد ركن','دكة','عصفورة','قطة','كلب','حصان','خروف','بقرة','فيل','دب','حمار وحشي','زرافة','شنطة ضهر','شمسية','شنطة إيد','كرافتة','شنطة سفر','فريزبي','زلاجات','لوح تزلج','كورة','طيارة ورق','مضرب بيسبول','جوانتي','سكيت بورد','لوح ركمجة','مضرب تنس','إزازة','كاس','كوباية','شوكة','سكينة','معلقة','طبق','موزة','تفاحة','ساندوتش','برتقانة','بروكلي','جزرة','هوت دوج','بيتزا','دونات','كيكة','كرسي','كنبة','زرع','سرير','ترابيزة','تواليت','شاشة','لابتوب','ماوس','ريموت','كيبورد','موبايل','ميكروويف','فرن','محمصة','حوض','تلاجة','كتاب','ساعة','فازة','مقص','دبدوب','سشوار','فرشة سنان'];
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
const DEF = { lang:'ar', rate:1.0, narrate:true, record:true, audio:true, capGB:8, dark:true, name:'', phone:'' };
let P = { ...DEF };
try{ Object.assign(P, JSON.parse((A && A.getPrefs ? A.getPrefs() : localStorage.getItem('basira')) || '{}')); }catch(e){}
function saveP(){ const s = JSON.stringify(P); try{ A && A.setPrefs ? A.setPrefs(s) : localStorage.setItem('basira', s); }catch(e){} }

const T = {
  ar:{ left:'على شمالك', ahead:'قدامك', right:'على يمينك', close:'قريب جداً', m:n=>`حوالي ${n} متر`,
       warn:'انتبه، ', none:'مفيش حاجة واضحة قدامك', more:n=>`وفيه ${n} حاجات تانية`, people:n=>`فيه ${n} أشخاص حواليك`,
       ready:'بصيرة جاهزة. المس الشاشة أو اضغط خفض الصوت عشان أوصف لك اللي قدامك.', recOn:' التسجيل شغال.',
       help:'لو محتاج مساعدة، اضغط مطوّل على زرار رفع الصوت.', test:'ده اختبار الصوت. أنا شغالة كويس.' },
  en:{ left:'on your left', ahead:'ahead', right:'on your right', close:'very close', m:n=>`about ${n} meters`,
       warn:'Careful, ', none:'Nothing clear ahead', more:n=>`and ${n} more things`, people:n=>`${n} people around you`,
       ready:'Basira is ready. Tap the screen or press volume down to hear what is in front of you.', recOn:' Recording is on.',
       help:'If you need help, hold the volume up button.', test:'This is a voice test. I am working.' }
};
const t = () => T[P.lang] || T.ar;
const nm = c => (P.lang==='en' ? EN : AR)[c];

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
  const model = await fetchProgress('yolov8n.onnx');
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
window.nativeDets = (arr, vw, vh, ms) => {
  dets = arr.map(a=>({x:a[0],y:a[1],w:a[2],h:a[3],s:a[4],c:a[5]})); dets.vw=vw; dets.vh=vh;
  objs = enrich(dets, vw, vh); frames++; $('ms').textContent = ms;
};
let heat = 0;
window.nativeThermal = s => { heat = s; $('iEng').textContent = engine + (s>=2 ? ' · hot, slowed' : ''); };
let engine = '—', lastDraw = 0;
function draw(){
  if(P.dark) return;
  const n = performance.now(); if(n - lastDraw < 66) return; lastDraw = n;   // ~15 fps overlay is enough
  const cw=ov.clientWidth, ch=ov.clientHeight, dpr=devicePixelRatio||1;
  if(ov.width!==cw*dpr||ov.height!==ch*dpr){ ov.width=cw*dpr; ov.height=ch*dpr; }
  octx.setTransform(dpr,0,0,dpr,0,0); octx.clearRect(0,0,cw,ch); if(!dets.vw) return;
  const s=Math.max(cw/dets.vw,ch/dets.vh), ox=(cw-dets.vw*s)/2, oy=(ch-dets.vh*s)/2;
  octx.lineWidth=3; octx.font='600 14px system-ui'; octx.textBaseline='top';
  for(const o of objs){ const x=ox+o.x*s,y=oy+o.y*s,txt=`${nm(o.c)} ${o.dist.toFixed(1)}m`, col=VEH.has(o.name)?'#ff4d5e':'#ffd400';
    octx.strokeStyle=col; octx.strokeRect(x,y,o.w*s,o.h*s); const tw=octx.measureText(txt).width+10;
    octx.fillStyle=col; octx.fillRect(x,Math.max(0,y-21),tw,21); octx.fillStyle='#000'; octx.fillText(txt,x+5,Math.max(0,y-21)+3); }
}
function loop(){ if(!NATIVE) detect(); draw();
  const now=performance.now(); if(now-fpsT>1000){ $('fps').textContent=(frames*1000/(now-fpsT)).toFixed(1); frames=0; fpsT=now; }
  requestAnimationFrame(loop); }

// ---------- speech guidance ----------
const said = new Map();       // key -> {t, dist}
let lastWarn = new Map();
function distText(d){ return d < 1 ? t().close : t().m(d < 3 ? d.toFixed(1) : Math.round(d)); }
function phrase(o){ return `${nm(o.c)} ${t()[o.pos]}${P.lang==="en"?",":"،"} ${distText(o.dist)}`; }
function describeNow(){
  vibrate(30);
  if(!objs.length){ speak(t().none, true); return; }
  const top = objs.slice(0,4).map(phrase), people = objs.filter(o=>o.name==='person').length;
  let s = top.join('. ');
  if(objs.length > 4) s += '. ' + t().more(objs.length-4);
  if(people > 2) s = t().people(people) + '. ' + s;
  speak(s, true); for(const o of objs) said.set(o.key, {t:Date.now(), dist:o.dist});
}
window.describeNow = describeNow;
function guide(){
  const now = Date.now();
  // 1) hazards: vehicles within 6 m, or anything very close straight ahead
  for(const o of objs){
    const hazard = (VEH.has(o.name) && o.dist < 6) || (o.pos==='ahead' && o.dist < 1.2);
    if(!hazard) continue;
    if(now - (lastWarn.get(o.key)||0) < 4000) continue;
    lastWarn.set(o.key, now); said.set(o.key, {t:now, dist:o.dist});
    speak(t().warn + phrase(o), true); vibrate(VEH.has(o.name) ? [250,100,250,100,250] : [200,100,200]);
    return;
  }
  if(!P.narrate || speaking()) return;
  // 2) narration: new things, or things that got much closer
  const fresh = objs.filter(o=>{ const s=said.get(o.key); return !s || now-s.t > 15000 || o.dist < s.dist*0.6; }).slice(0,2);
  if(!fresh.length) return;
  speak(fresh.map(phrase).join('. '));
  for(const o of fresh) said.set(o.key, {t:now, dist:o.dist});
}
setInterval(()=>{ if(session || NATIVE) guide(); }, 1200);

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
    lastMotion=now; logEvent('HARSH_MOTION'); vibrate(400); speak(t().help, true);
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
  $('iRec').textContent = recOn ? 'On → Movies/Basira' : 'Off';
}

// ---------- settings ----------
const ui = { pLang:'lang', pRate:'rate', pNarrate:'narrate', pRecord:'record', pAudio:'audio', pCap:'capGB', pDark:'dark', pName:'name', pPhone:'phone' };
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
  speak(t().ready + (recOn ? t().recOn : ''), true);
  requestAnimationFrame(loop);
}
window.nativeReady = (eng, vOk) => {                   // Android: model + camera are up
  engine = eng; videoOk = vOk; $('ep').textContent = eng; $('iEng').textContent = eng;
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
