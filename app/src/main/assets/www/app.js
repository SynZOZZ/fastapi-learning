// YOLO Sensor Cam — camera + YOLOv8n (ONNX Runtime Web) + GPS + gyroscope/motion
{
const SZ = 416;               // model input size (must match exported ONNX)
const IOU = 0.45;
const LABELS = ['person','bicycle','car','motorcycle','airplane','bus','train','truck','boat','traffic light','fire hydrant','stop sign','parking meter','bench','bird','cat','dog','horse','sheep','cow','elephant','bear','zebra','giraffe','backpack','umbrella','handbag','tie','suitcase','frisbee','skis','snowboard','sports ball','kite','baseball bat','baseball glove','skateboard','surfboard','tennis racket','bottle','wine glass','cup','fork','knife','spoon','bowl','banana','apple','sandwich','orange','broccoli','carrot','hot dog','pizza','donut','cake','chair','couch','potted plant','bed','dining table','toilet','tv','laptop','mouse','remote','keyboard','cell phone','microwave','oven','toaster','sink','refrigerator','book','clock','vase','scissors','teddy bear','hair drier','toothbrush'];
const $ = id => document.getElementById(id);
const vid = $('vid'), ov = $('ov'), octx = ov.getContext('2d');
const pre = document.createElement('canvas'); pre.width = pre.height = SZ;
const pctx = pre.getContext('2d', { willReadFrequently: true });
const input = new Float32Array(3 * SZ * SZ);

let session, inName, outName, facing = 'environment', stream = null;
let conf = 0.4, busy = false, lastDets = [], frames = 0, fpsT = performance.now();
let logging = false, log = [], events = 0, lastEvent = 0;
const S = { lat:null, lon:null, acc:null, spd:null, hdg:null, alt:null,
            a:null, b:null, g:null, ra:0, rb:0, rg:0, ax:0, ay:0, az:0, amag:0, compass:null };

function toast(t){ const e=$('toast'); e.textContent=t; e.style.display='block'; clearTimeout(toast.h); toast.h=setTimeout(()=>e.style.display='none',2200); }
const f = (v, d=1) => v==null || isNaN(v) ? '—' : (+v).toFixed(d);

// ---------- model ----------
async function fetchProgress(url){
  const r = await fetch(url);
  const total = +r.headers.get('Content-Length') || 12.8e6;
  const rd = r.body.getReader(), parts = []; let got = 0;
  for(;;){ const {done, value} = await rd.read(); if(done) break; parts.push(value); got += value.length;
    $('bar').firstElementChild.style.width = Math.min(100, got/total*100) + '%';
    $('msg').textContent = `Loading YOLOv8n model… ${(got/1e6).toFixed(1)} MB`; }
  const buf = new Uint8Array(got); let o = 0; for(const p of parts){ buf.set(p, o); o += p.length; }
  return buf;
}
async function loadModel(){
  ort.env.wasm.wasmPaths = new URL('./', location.href).href;
  ort.env.wasm.numThreads = self.crossOriginIsolated ? Math.min(4, navigator.hardwareConcurrency || 2) : 1;
  const model = await fetchProgress('yolov8n.onnx');
  $('msg').textContent = 'Initialising runtime…';
  // CPU (WASM) is the reference; WebGPU is only used if it reproduces the CPU output.
  const wasm = await ort.InferenceSession.create(model, { executionProviders:['wasm'], graphOptimizationLevel:'all' });
  session = wasm; let label = `CPU ×${ort.env.wasm.numThreads}`;
  if(navigator.gpu){
    try{
      $('msg').textContent = 'Testing GPU…';
      const gpu = await ort.InferenceSession.create(model, { executionProviders:['webgpu'] });
      const t = new Float32Array(3*SZ*SZ); let x = 12345;
      for(let i=0;i<t.length;i++){ x = (x*1103515245+12345) & 0x7fffffff; t[i] = ((i % SZ) / SZ + (x % 1000)/4000) % 1; }
      const n = wasm.inputNames[0], o = wasm.outputNames[0];
      const a = (await wasm.run({[n]: new ort.Tensor('float32', t, [1,3,SZ,SZ])}))[o].data;
      const b = (await gpu.run({[n]: new ort.Tensor('float32', t.slice(), [1,3,SZ,SZ])}))[o].data;
      const N = a.length/84; let dBox=0, dCls=0;
      for(let i=0;i<a.length;i++){ const d=Math.abs(a[i]-b[i]); if(i<4*N) dBox=Math.max(dBox,d); else dCls=Math.max(dCls,d); }
      console.log('GPU check', dBox, dCls);
      if(dBox < 3 && dCls < 0.03 && !isNaN(dBox+dCls)){ session = gpu; label = 'GPU'; }
      else { gpu.release?.(); toast('GPU output wrong on this phone — using CPU'); }
    }catch(e){ console.warn('WebGPU unavailable', e); }
  }
  $('ep').textContent = label;
  inName = session.inputNames[0]; outName = session.outputNames[0];
  // warm-up
  await session.run({ [inName]: new ort.Tensor('float32', input, [1,3,SZ,SZ]) });
}

// ---------- camera ----------
async function startCamera(){
  if(stream) stream.getTracks().forEach(t=>t.stop());
  stream = await navigator.mediaDevices.getUserMedia({ audio:false,
    video:{ facingMode: facing, width:{ideal:1280}, height:{ideal:720} } });
  vid.srcObject = stream; await vid.play();
}

// ---------- YOLO ----------
function preprocess(){
  const vw = vid.videoWidth, vh = vid.videoHeight, r = Math.min(SZ/vw, SZ/vh);
  const nw = Math.round(vw*r), nh = Math.round(vh*r), dx = (SZ-nw)/2, dy = (SZ-nh)/2;
  pctx.fillStyle = '#727272'; pctx.fillRect(0,0,SZ,SZ);
  pctx.drawImage(vid, dx, dy, nw, nh);
  const d = pctx.getImageData(0,0,SZ,SZ).data, A = SZ*SZ;
  for(let i=0, p=0; i<A; i++, p+=4){ input[i]=d[p]/255; input[i+A]=d[p+1]/255; input[i+2*A]=d[p+2]/255; }
  return { r, dx, dy, vw, vh };
}
function iou(a,b){
  const x1=Math.max(a.x,b.x), y1=Math.max(a.y,b.y), x2=Math.min(a.x+a.w,b.x+b.w), y2=Math.min(a.y+a.h,b.y+b.h);
  const i=Math.max(0,x2-x1)*Math.max(0,y2-y1); return i/(a.w*a.h+b.w*b.h-i);
}
function postprocess(out, m){
  const data = out.data, [, C, N] = out.dims, nc = C - 4, cand = [];
  for(let j=0; j<N; j++){
    let best=0, cls=-1;
    for(let c=0; c<nc; c++){ const s=data[(4+c)*N+j]; if(s>best){best=s; cls=c;} }
    if(best < conf) continue;
    const cx=data[j], cy=data[N+j], w=data[2*N+j], h=data[3*N+j];
    cand.push({ x:(cx-w/2-m.dx)/m.r, y:(cy-h/2-m.dy)/m.r, w:w/m.r, h:h/m.r, s:best, c:cls });
  }
  cand.sort((a,b)=>b.s-a.s);
  const keep=[];
  for(const d of cand){ if(keep.every(k=>k.c!==d.c || iou(k,d)<IOU)) keep.push(d); if(keep.length>=100) break; }
  return keep;
}
async function detect(){
  if(busy || !session || vid.readyState < 2) return;
  busy = true;
  try{
    const m = preprocess(), t0 = performance.now();
    const res = await session.run({ [inName]: new ort.Tensor('float32', input, [1,3,SZ,SZ]) });
    $('ms').textContent = Math.round(performance.now()-t0);
    lastDets = postprocess(res[outName], m); lastDets.vw = m.vw; lastDets.vh = m.vh;
    frames++; renderDets();
  }catch(e){ console.error(e); }
  busy = false;
}
function color(c){ return `hsl(${(c*47)%360} 90% 55%)`; }
function draw(){
  const cw = ov.clientWidth, ch = ov.clientHeight, dpr = devicePixelRatio || 1;
  if(ov.width !== cw*dpr || ov.height !== ch*dpr){ ov.width = cw*dpr; ov.height = ch*dpr; }
  octx.setTransform(dpr,0,0,dpr,0,0); octx.clearRect(0,0,cw,ch);
  if(!lastDets.vw) return;
  const s = Math.max(cw/lastDets.vw, ch/lastDets.vh), ox = (cw-lastDets.vw*s)/2, oy = (ch-lastDets.vh*s)/2;
  octx.lineWidth = 2.5; octx.font = '600 13px system-ui'; octx.textBaseline = 'top';
  for(const d of lastDets){
    const x=ox+d.x*s, y=oy+d.y*s, w=d.w*s, h=d.h*s, col=color(d.c), t=`${LABELS[d.c]} ${(d.s*100|0)}%`;
    octx.strokeStyle=col; octx.strokeRect(x,y,w,h);
    const tw=octx.measureText(t).width+8; octx.fillStyle=col; octx.fillRect(x, Math.max(0,y-19), tw, 19);
    octx.fillStyle='#000'; octx.fillText(t, x+4, Math.max(0,y-19)+3);
  }
}
function summary(){ const c={}; for(const d of lastDets){ const n=LABELS[d.c]; c[n]=(c[n]||0)+1; } return c; }
function renderDets(){
  const c = summary(), k = Object.keys(c);
  $('dets').innerHTML = k.length ? k.map(n=>`<span class="tag">${n} × ${c[n]}</span>`).join('') : '<span style="color:var(--dim);font-size:12px">Nothing detected</span>';
}
function loop(){
  detect(); draw();
  const now = performance.now();
  if(now - fpsT > 1000){ $('fps').textContent = (frames*1000/(now-fpsT)).toFixed(1); frames=0; fpsT=now; }
  requestAnimationFrame(loop);
}

// ---------- GPS ----------
function setLoc(lat, lon, acc, spd, hdg, alt, src){
  Object.assign(S,{ lat, lon, acc, spd: spd==null?null:spd*3.6, hdg, alt });
  $('lat').textContent=f(S.lat,6); $('lon').textContent=f(S.lon,6); $('acc').textContent=f(S.acc,0)+' m'+(src?' '+src:'');
  $('spd').textContent=f(S.spd,1)+' km/h'; $('gh').textContent=f(S.hdg,0)+'°'; $('alt').textContent=f(S.alt,0)+' m';
}
window.nativeLocation = setLoc;   // called by the Android app with native GPS fixes
function startGPS(){
  $('lat').textContent = 'Searching…';
  if(window.Android && Android.startGps){ Android.startGps(); return; }
  if(!navigator.geolocation){ toast('GPS not available'); return; }
  navigator.geolocation.watchPosition(p=>{ const c=p.coords;
    setLoc(c.latitude, c.longitude, c.accuracy, c.speed, c.heading, c.altitude, '');
  }, e=>toast('GPS: '+e.message), { enableHighAccuracy:true, maximumAge:0, timeout:30000 });
}

// ---------- gyroscope / motion ----------
function startSensors(){
  const onOri = e=>{
    S.a=e.alpha; S.b=e.beta; S.g=e.gamma;
    S.compass = e.webkitCompassHeading ?? (e.absolute && e.alpha!=null ? (360-e.alpha)%360 : S.compass);
    $('ga').textContent=f(S.a,0)+'°'; $('gb').textContent=f(S.b,0)+'°'; $('gg').textContent=f(S.g,0)+'°';
    if(S.g!=null && S.b!=null){
      const pitch = Math.max(-45, Math.min(45, (S.b-90)));     // phone upright = 90°
      $('hz').style.transform = `translateY(${pitch*0.8}px) rotate(${-S.g}deg)`;
    }
    const h = S.compass ?? S.hdg;
    if(h!=null){ $('needle').style.transform=`rotate(${-h}deg)`; $('hdg').textContent=f(h,0)+'°'; }
  };
  if('ondeviceorientationabsolute' in window) addEventListener('deviceorientationabsolute', onOri);
  else addEventListener('deviceorientation', onOri);
  addEventListener('devicemotion', e=>{
    const r=e.rotationRate||{}, a=e.acceleration, g=e.accelerationIncludingGravity||{};
    S.ra=r.alpha||0; S.rb=r.beta||0; S.rg=r.gamma||0;
    if(a && a.x!=null){ S.ax=a.x; S.ay=a.y; S.az=a.z; S.amag=Math.hypot(a.x,a.y,a.z); }
    else if(g.x==null) return;
    else { S.ax=g.x||0; S.ay=g.y||0; S.az=g.z||0; S.amag=Math.abs(Math.hypot(S.ax,S.ay,S.az)-9.81); }
    const rot = Math.hypot(S.ra,S.rb,S.rg);
    $('rr').textContent=f(rot,0); $('am').textContent=f(S.amag,2);
    const now=performance.now();
    if((S.amag>7 || rot>250) && now-lastEvent>2000){      // harsh motion / sharp turn
      lastEvent=now; events++; $('ev').textContent=events;
      if(logging) push('HARSH_MOTION');
      if(navigator.vibrate) navigator.vibrate(80);
    }
  });
}

// ---------- logging ----------
const HEAD = 'time,event,lat,lon,acc_m,speed_kmh,gps_heading,compass,alpha,beta,gamma,rot_a,rot_b,rot_g,acc_x,acc_y,acc_z,acc_mag,det_count,detections';
function push(ev=''){
  const c=summary(), q=v=>v==null||isNaN(v)?'':(+v).toFixed(6).replace(/\.?0+$/,'');
  log.push([new Date().toISOString(), ev, q(S.lat), q(S.lon), q(S.acc), q(S.spd), q(S.hdg), q(S.compass), q(S.a), q(S.b), q(S.g),
    q(S.ra), q(S.rb), q(S.rg), q(S.ax), q(S.ay), q(S.az), q(S.amag), lastDets.length,
    '"'+Object.entries(c).map(([k,v])=>k+':'+v).join(';')+'"'].join(','));
}
setInterval(()=>{ if(logging) push(); }, 250);
$('recBtn').onclick = ()=>{
  logging=!logging; if(logging && !log.length) log=[];
  $('recBtn').textContent = logging ? 'Stop log' : 'Start log';
  $('recBtn').className = logging ? 'red' : 'pri';
  $('rec').textContent = logging ? 'REC ● '+log.length : 'REC off'; $('rec').classList.toggle('on', logging);
};
setInterval(()=>{ if(logging) $('rec').textContent='REC ● '+log.length; }, 1000);
$('save').onclick = ()=>{
  if(!log.length){ toast('Log is empty — tap Start log first'); return; }
  const name = 'yolo_sensor_' + new Date().toISOString().replace(/[:.]/g,'-') + '.csv';
  const csv = HEAD + '\n' + log.join('\n');
  if(window.Android && Android.saveCsv){ toast(Android.saveCsv(name, csv)); }
  else { const a=document.createElement('a'); a.href=URL.createObjectURL(new Blob([csv],{type:'text/csv'})); a.download=name; a.click(); toast('Saved '+name); }
  log=[];
};

// ---------- UI ----------
$('conf').oninput = e=>{ conf=+e.target.value; $('confv').textContent=conf.toFixed(2); };
$('flip').onclick = async ()=>{ facing = facing==='environment'?'user':'environment'; try{ await startCamera(); }catch(e){ toast('Camera: '+e.message); } };
$('grab').onclick = ()=> $('panel').classList.toggle('min');

async function start(){
  $('go').style.display='none'; $('msg').textContent='Starting camera…';
  try{
    // iOS-style permission prompt for motion (no-op on Android)
    if(typeof DeviceOrientationEvent!=='undefined' && DeviceOrientationEvent.requestPermission){
      try{ await DeviceOrientationEvent.requestPermission(); await DeviceMotionEvent.requestPermission(); }catch(e){}
    }
    await startCamera();
  }catch(e){ $('msg').textContent='Camera error: '+e.message; $('go').style.display='block'; return; }
  startGPS(); startSensors();
  $('splash').style.display='none';
  requestAnimationFrame(loop);
}
$('go').onclick = start;

loadModel().then(()=>{
  $('msg').textContent='Model ready'; $('bar').firstElementChild.style.width='100%';
  if(window.Android) start(); else $('go').style.display='block';
}).catch(e=>{ $('msg').textContent='Error: '+e.message; console.error(e); });
}
