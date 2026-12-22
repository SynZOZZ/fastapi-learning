// NoorWayz (نور وايز) — web version for iPhone (Safari) and Android (Chrome). Nothing to install.
// YOLO11n names objects; Depth Anything V2 (metric) finds walls, poles and any obstacle; friendly Arabic voice.
'use strict';
const $ = id => document.getElementById(id);
const isIOS = /iPad|iPhone|iPod/.test(navigator.userAgent) || (navigator.platform === 'MacIntel' && navigator.maxTouchPoints > 1);

// ---------------- labels and phrases ----------------
const EN = ['person','bicycle','car','motorcycle','airplane','bus','train','truck','boat','traffic light','fire hydrant','stop sign','parking meter','bench','bird','cat','dog','horse','sheep','cow','elephant','bear','zebra','giraffe','backpack','umbrella','handbag','tie','suitcase','frisbee','skis','snowboard','sports ball','kite','baseball bat','baseball glove','skateboard','surfboard','tennis racket','bottle','wine glass','cup','fork','knife','spoon','bowl','banana','apple','sandwich','orange','broccoli','carrot','hot dog','pizza','donut','cake','chair','couch','potted plant','bed','dining table','toilet','tv','laptop','mouse','remote','keyboard','cell phone','microwave','oven','toaster','sink','refrigerator','book','clock','vase','scissors','teddy bear','hair drier','toothbrush'];
const AR = ['شخص','عجلة','عربية','موتوسيكل','طيارة','أتوبيس','قطر','عربية نقل','مركب','إشارة مرور','حنفية حريق','علامة قف','عداد ركن','دكة','عصفورة','قطة','كلب','حصان','خروف','بقرة','فيل','دب','حمار وحشي','زرافة','شنطة ضهر','شمسية','شنطة إيد','كرافتة','شنطة سفر','فريزبي','زلاجات','لوح تزلج','كورة','طيارة ورق','مضرب','جوانتي','سكيت بورد','لوح ركمجة','مضرب تنس','إزازة','كاس','كوباية','شوكة','سكينة','معلقة','طبق','موزة','تفاحة','ساندوتش','برتقانة','بروكلي','جزرة','هوت دوج','بيتزا','دونات','كيكة','كرسي','كنبة','زرع','سرير','ترابيزة','تواليت','شاشة','لابتوب','ماوس','ريموت','كيبورد','موبايل','ميكروويف','فرن','محمصة','حوض','تلاجة','كتاب','ساعة','فازة','مقص','دبدوب','سشوار','فرشة سنان'];
const HGT = {person:1.7,bicycle:1.1,car:1.5,motorcycle:1.2,bus:3.2,train:3.8,truck:3.2,'traffic light':0.9,'fire hydrant':0.7,'stop sign':0.75,bench:0.9,cat:0.3,dog:0.55,horse:1.6,cow:1.4,sheep:0.8,chair:0.9,couch:0.9,bed:0.6,'dining table':0.75,toilet:0.75,refrigerator:1.7,tv:0.6,laptop:0.25,suitcase:0.6,backpack:0.5,'potted plant':0.6,bottle:0.25,cup:0.12,'cell phone':0.15,umbrella:1.0,sink:0.9,oven:0.9,microwave:0.3,clock:0.3,book:0.25,vase:0.3};
const VEH = new Set(['car','bus','truck','motorcycle','bicycle','train']);
const IMPORTANT = new Set(['wall','pole','obstacle','person','car','bus','truck','motorcycle','bicycle','train','traffic light','stop sign','bench','chair','couch','dining table','bed','toilet','dog','cat','potted plant','fire hydrant','suitcase','refrigerator','sink','tv']);

const DEF = { lang:'ar', rate:1.0, narrate:true, beeps:true, dark:false, record:false, audio:true, name:'', phone:'' };
let P = { ...DEF };
try { Object.assign(P, JSON.parse(localStorage.getItem('noorwayz') || '{}')); } catch (e) {}
const saveP = () => { try { localStorage.setItem('noorwayz', JSON.stringify(P)); } catch (e) {} };
const en = () => P.lang === 'en';
const name = c => (en() ? EN : AR)[c] || '?';
const kind = k => en() ? ['something', 'a wall', 'a pole'][k] : ['حاجة', 'حيطة', 'عمود'][k];
const kindShort = k => en() ? ['obstacle', 'wall', 'pole'][k] : ['عائق', 'حيطة', 'عمود'][k];
const where = p => en() ? ['on your left', 'right in front of you', 'on your right'][p] : ['على شمالك', 'قدامك', 'على يمينك'][p];
const STEPS = ['', 'خطوة واحدة', 'خطوتين', 'تلات خطوات', 'أربع خطوات', 'خمس خطوات', 'ست خطوات', 'سبع خطوات', 'تمن خطوات', 'تسع خطوات', 'عشر خطوات'];
function far(d) {
  const s = Math.max(1, Math.round(d / 0.7));
  if (en()) return s === 1 ? 'one step away' : s <= 10 ? `${s} steps away` : `about ${Math.round(d)} meters away`;
  return s <= 10 ? 'على بعد ' + STEPS[s] : `على بعد حوالي ${Math.round(d)} متر`;
}

function toast(s) { const e = $('toast'); e.textContent = s; e.style.display = 'block'; clearTimeout(toast.h); toast.h = setTimeout(() => e.style.display = 'none', 3500); }
const vibrate = p => { try { navigator.vibrate && navigator.vibrate(p); } catch (e) {} };

// ---------------- voice ----------------
let voices = [];
const loadVoices = () => { try { voices = speechSynthesis.getVoices(); } catch (e) {} };
if (window.speechSynthesis) { loadVoices(); speechSynthesis.onvoiceschanged = loadVoices; }
function pickVoice() {
  const L = en() ? 'en' : 'ar';
  const vs = voices.filter(v => v.lang && v.lang.toLowerCase().replace('_', '-').startsWith(L));
  const pref = en() ? ['en-us', 'en-gb'] : ['ar-eg', 'ar-sa', 'ar-001', 'ar'];
  for (const p of pref) { const v = vs.find(v => v.lang.toLowerCase().replace('_', '-') === p); if (v) return v; }
  return vs[0] || null;
}
// every new sentence replaces the old one: old sentences in a queue are what makes speech feel late
function say(text, urgent = false) {
  $('said').textContent = text; $('said').style.display = 'block';
  if (!window.speechSynthesis) return;
  if (!urgent && speechSynthesis.speaking) return;
  const u = new SpeechSynthesisUtterance(text);
  const v = pickVoice(); if (v) u.voice = v;
  u.lang = v ? v.lang : (en() ? 'en-US' : 'ar-SA'); u.rate = P.rate; u.pitch = 1.05;
  if (speechSynthesis.speaking || speechSynthesis.pending) { speechSynthesis.cancel(); setTimeout(() => speechSynthesis.speak(u), 40); }
  else speechSynthesis.speak(u);
}
const speaking = () => !!(window.speechSynthesis && speechSynthesis.speaking);

// ---------------- beeps (parking-sensor style) ----------------
let ac = null;
function audioInit() {
  if (ac) return;
  try { ac = new (window.AudioContext || window.webkitAudioContext)(); } catch (e) { return; }
  try { if (navigator.audioSession && !(P.record && P.audio)) navigator.audioSession.type = 'playback'; } catch (e) {}
}
function beep(freq, ms, vol) {
  if (!ac) return;
  if (ac.state === 'suspended') ac.resume();
  const o = ac.createOscillator(), g = ac.createGain(), t = ac.currentTime;
  o.type = 'sine'; o.frequency.value = freq;
  g.gain.setValueAtTime(0, t); g.gain.linearRampToValueAtTime(vol, t + 0.006); g.gain.linearRampToValueAtTime(0, t + ms / 1000);
  o.connect(g); g.connect(ac.destination); o.start(t); o.stop(t + ms / 1000 + 0.02);
}
let beepMode = 0, beepAt = -1e9, beepN = 0, nextBeep = 0;
setInterval(() => {
  const now = performance.now(), m = now - beepAt < 600 ? beepMode : 0;
  if (!m || now < nextBeep) return;
  if (m === 2) { beep(1320, 70, 0.5); if (beepN++ % 3 === 0) vibrate(60); nextBeep = now + 230; }
  else { beep(880, 45, 0.35); beepN = 0; nextBeep = now + 850; }
}, 40);

// ---------------- tracker: ids, distance, approach speed, alert level ----------------
class Tracker {
  constructor() { this.next = 1; this.tracks = []; }
  update(dets, W, H, now) {
    const used = new Array(dets.length).fill(false);
    for (const t of this.tracks) {
      let best = -1, bi = 0.25;
      dets.forEach((d, i) => { if (used[i] || d.c !== t.cls) return; const v = iou(t, d); if (v > bi) { bi = v; best = i; } });
      if (best >= 0) {
        used[best] = true; const d = dets[best], dt = (now - t.last) / 1000;
        if (dt >= 0.01 && dt <= 0.6) t.rate = 0.6 * t.rate + 0.4 * (Math.log(Math.max(1, d.h)) - Math.log(Math.max(1, t.h))) / dt;
        const a = 0.55; t.x += a * (d.x - t.x); t.y += a * (d.y - t.y); t.w += a * (d.w - t.w); t.h += a * (d.h - t.h);
        t.hits++; t.last = now;
      }
    }
    dets.forEach((d, i) => { if (!used[i]) this.tracks.push({ id: this.next++, cls: d.c, x: d.x, y: d.y, w: d.w, h: d.h, hits: 1, last: now, rate: 0, level: 0, rawSince: 0, spoken: 0, calmSince: 0, muted: false, mutedDist: 0, dist: 99, pos: 1, ttc: Infinity }); });
    this.tracks = this.tracks.filter(t => now - t.last <= 700);
    const f = H >= W ? H / 1.23 : H / 0.73;
    for (const t of this.tracks) {
      t.name = EN[t.cls]; t.vehicle = VEH.has(t.name);
      let dist = (HGT[t.name] || 0.5) * f / Math.max(1, t.h);
      const area = (t.w * t.h) / (W * H);
      if (area > 0.35) dist = Math.min(dist, 0.7); else if (area > 0.2) dist = Math.min(dist, 1.2);
      t.dist = Math.min(30, Math.max(0.3, dist));
      const cx = (t.x + t.w / 2) / W; t.pos = cx < 0.33 ? 0 : cx > 0.67 ? 2 : 1;
      t.ttc = t.rate > 0.08 ? 1 / t.rate : Infinity;
      const l = t.x / W, r = (t.x + t.w) / W, inPath = r > 0.3 && l < 0.7;
      let raw = 0;
      if (t.hits < 2) raw = 0;
      else if (t.vehicle && (t.dist < 4 || (t.ttc < 2.5 && t.dist < 12))) raw = 2;
      else if (t.vehicle && t.dist < 8) raw = 1;
      else if (inPath && (t.dist < 0.9 || (t.ttc < 1.5 && t.dist < 2.5))) raw = 2;
      else if (inPath && t.dist < 1.8) raw = 1;
      if (raw >= t.level) { t.level = raw; t.rawSince = 0; }
      else { if (!t.rawSince) t.rawSince = now; if (now - t.rawSince > 500) { t.level = raw; t.rawSince = 0; } }
      if (t.level > 0 && t.ttc === Infinity) { if (!t.calmSince) t.calmSince = now; if (!t.muted && now - t.calmSince > 6000) { t.muted = true; t.mutedDist = t.dist; } }
      else t.calmSince = 0;
      if (t.muted && (t.dist < t.mutedDist * 0.7 || t.level === 0)) { t.muted = false; t.calmSince = 0; }
    }
    return this.tracks.filter(t => t.hits >= 2).sort((a, b) => a.dist - b.dist);
  }
}
function iou(a, b) {
  const x1 = Math.max(a.x, b.x), y1 = Math.max(a.y, b.y), x2 = Math.min(a.x + a.w, b.x + b.w), y2 = Math.min(a.y + a.h, b.y + b.h);
  const i = Math.max(0, x2 - x1) * Math.max(0, y2 - y1); return i / (a.w * a.h + b.w * b.h - i + 1e-6);
}

// ---------------- obstacles from depth: walls, poles, anything in the way; drop-offs ----------------
const CAM_H = 1.3;
const med = a => { a.sort((x, y) => x - y); return a[a.length >> 1]; };
class DepthFinder {
  constructor() { this.scale = 1; this.drop = false; }
  analyse(d, W, H, f, pitchDeg) {
    const q = W * H, pitch = pitchDeg * Math.PI / 180, gz = new Float32Array(H);
    for (let y = 0; y < H; y++) { const a = Math.atan((y - H / 2) / f), below = pitch + a; gz[y] = below > 0.07 ? (CAM_H / Math.sin(below)) * Math.cos(a) : Infinity; }
    const x0 = Math.floor(W * 0.25), x1 = Math.floor(W * 0.75);
    // calibrate the scale on the visible floor (two bands of rows must agree)
    const r1 = [], r2 = [], ya = Math.floor(H * 0.78), yb = Math.floor(H * 0.87), yc = Math.floor(H * 0.97);
    for (let y = ya; y < yc; y++) { if (!isFinite(gz[y])) continue; for (let x = x0; x < x1; x++) (y < yb ? r1 : r2).push(gz[y] / Math.max(0.05, d[y * W + x])); }
    if (r1.length > 50 && r2.length > 50) { const m1 = med(r1), m2 = med(r2), m = (m1 + m2) / 2; if (m >= 0.6 && m <= 1.7 && Math.abs(m1 - m2) / m < 0.15) this.scale = Math.min(1.7, Math.max(0.6, 0.92 * this.scale + 0.08 * m)); }
    if (this.scale !== 1) for (let i = 0; i < q; i++) d[i] *= this.scale;
    const obs = new Uint8Array(q);
    for (let y = 0; y < H; y++) { const g = gz[y]; for (let x = 0; x < W; x++) { const i = y * W + x, z = d[i]; obs[i] = (z > 0.05 && z < 2.5 && z < 0.72 * g) ? 1 : 0; } }
    let valid = 0, deep = 0;
    for (let y = Math.floor(H * 0.72); y < Math.floor(H * 0.95); y++) {
      if (!isFinite(gz[y]) || gz[y] > 4) continue;
      for (let x = x0; x < x1; x++) { const z = d[y * W + x]; if (z <= 0.05) continue; valid++; if (z > 1.6 * gz[y] && z - gz[y] > 0.5) deep++; }
    }
    this.drop = valid > 150 && deep > valid * 0.45;
    const y0 = Math.floor(H * 0.06), y1 = Math.floor(H * 0.92); const near = []; let tot = 0, sx = 0;
    for (let y = y0; y < y1; y++) for (let x = x0; x < x1; x++) { tot++; const i = y * W + x; if (obs[i]) { near.push(d[i]); sx += x; } }
    if (near.length < tot * 0.04) return null;
    const n = near.length; near.sort((a, b) => a - b); const dist = near[Math.floor(n * 0.15)];
    let bx0 = W, by0 = H, bx1 = -1, by1 = -1, cnt = 0; const lim = dist + 0.45;
    for (let y = 0; y < H; y++) for (let x = 0; x < W; x++) { const i = y * W + x; if (obs[i] && d[i] < lim) { cnt++; if (x < bx0) bx0 = x; if (x > bx1) bx1 = x; if (y < by0) by0 = y; if (y > by1) by1 = y; } }
    if (bx1 < 0) return null;
    const bw = (bx1 - bx0 + 1) / W, bh = (by1 - by0 + 1) / H, fill = cnt / ((bx1 - bx0 + 1) * (by1 - by0 + 1));
    const k = (bw > 0.6 && bh > 0.35 && fill > 0.5) ? 1 : (bw < 0.32 && bh > 0.45) ? 2 : 0;
    const cx = sx / n / W;
    return { dist, kind: k, x: bx0 / W, y: by0 / H, w: bw, h: bh, pos: cx < 0.42 ? 0 : cx > 0.58 ? 2 : 1 };
  }
}

// ---------------- models (ONNX Runtime Web: WebGPU, else WebAssembly) ----------------
const SZ = 416, DW = 168, DH = 224;
let yoloS = null, yIn = 'images', yOut = 'output0', depthS = null, dIn = 'pixel_values', engine = '';
const loadScript = src => new Promise((ok, no) => { const e = document.createElement('script'); e.src = src; e.onload = ok; e.onerror = no; document.head.appendChild(e); });
async function fetchModel(url, label) {
  const r = await fetch(url); if (!r.ok) throw new Error(url + ' ' + r.status);
  const total = +r.headers.get('content-length') || 0;
  if (!r.body || !total) return new Uint8Array(await r.arrayBuffer());
  const rd = r.body.getReader(), buf = new Uint8Array(total); let got = 0;
  for (;;) { const { done, value } = await rd.read(); if (done) break; buf.set(value, got); got += value.length; $('prog').textContent = `${label} ${Math.round(got / total * 100)}%`; }
  return buf;
}
let gpuChain = Promise.resolve();
const onGPU = fn => (gpuChain = gpuChain.then(fn, fn));     // one inference at a time
async function loadModels() {
  $('prog').textContent = en() ? 'Loading…' : 'بيحمّل…';
  await loadScript('ort/ort.webgpu.min.js');
  ort.env.wasm.wasmPaths = new URL('ort/', location.href).href;
  ort.env.wasm.numThreads = self.crossOriginIsolated ? Math.min(4, navigator.hardwareConcurrency || 2) : 1;
  let adapter = null;
  try { adapter = navigator.gpu ? await navigator.gpu.requestAdapter() : null; } catch (e) {}
  const yb = await fetchModel('models/yolo11n.onnx', en() ? 'Object model' : 'نموذج الأشياء');
  const cpu = await ort.InferenceSession.create(yb, { executionProviders: ['wasm'], graphOptimizationLevel: 'all' });
  yIn = cpu.inputNames[0]; yOut = cpu.outputNames[0];
  yoloS = cpu; engine = `YOLO11n · CPU×${ort.env.wasm.numThreads}`;
  if (adapter) {
    try {   // some phone GPUs give wrong numbers: compare with the CPU once before trusting the GPU
      const gpu = await ort.InferenceSession.create(yb, { executionProviders: ['webgpu'] });
      const t = new Float32Array(3 * SZ * SZ); for (let i = 0; i < t.length; i++) t[i] = ((i * 2654435761) % 1000) / 1000;
      const a = (await cpu.run({ [yIn]: new ort.Tensor('float32', t, [1, 3, SZ, SZ]) }))[yOut].data;
      const b = (await gpu.run({ [yIn]: new ort.Tensor('float32', t.slice(), [1, 3, SZ, SZ]) }))[yOut].data;
      let md = 0; for (let i = 0; i < a.length; i += 7) md = Math.max(md, Math.abs(a[i] - b[i]) / (1 + Math.abs(a[i])));
      if (md < 0.05) { yoloS = gpu; engine = 'YOLO11n · GPU'; cpu.release && cpu.release(); }
    } catch (e) { console.warn('webgpu yolo', e); }
  }
  const cpuDepth = /[?&]depthcpu/.test(location.search);       // debug: run the distance model on the CPU
  if (adapter || cpuDepth) {     // distance model: the half-size copy first, checked against reference values on this phone's GPU
    let ref = null;
    try { ref = await (await fetch('models/depth_ref.json')).json(); } catch (e) {}
    const pat = new Float32Array(3 * DW * DH);
    for (let i = 0; i < pat.length; i++) pat[i] = ((i * 2654435761) % 1000) / 1000 * 2 - 1;     // same pattern as the export script
    for (const [file, label] of (cpuDepth ? [['models/depth_fp32.onnx', ' (cpu)']] : [['models/depth_fp16.onnx', ''], ['models/depth_fp32.onnx', ' (full)']])) {
      try {
        const db = await fetchModel(file, (en() ? 'Distance model' : 'نموذج المسافات') + label);
        const s = await ort.InferenceSession.create(db, { executionProviders: [cpuDepth ? 'wasm' : 'webgpu'] });
        dIn = s.inputNames[0];
        const o = (await s.run({ [dIn]: new ort.Tensor('float32', pat.slice(), [1, 3, DH, DW]) }))[s.outputNames[0]].data;
        let ok = o.length >= DW * DH, diff = 0;
        if (ok && ref) { for (let k = 0; k < ref.idx.length; k++) diff += Math.abs(o[ref.idx[k]] - ref.val[k]); diff /= ref.idx.length; ok = isFinite(diff) && diff < 0.2; }
        console.log('depth', file, 'diff', diff);
        if (ok) { depthS = s; engine += ' + Depth V2'; break; }
        s.release && s.release();
      } catch (e) { console.warn('depth', file, e); }
    }
  }
  $('eng').textContent = 'NoorWayz · ' + engine;
  $('prog').textContent = '';
}

// ---------------- camera, tilt, location, motion ----------------
const vid = $('vid');
let stream = null, pitch = 0, pitchKnown = false, gps = null;
async function startCamera() {
  const video = { facingMode: { ideal: 'environment' }, width: { ideal: 640 }, height: { ideal: 480 }, frameRate: { ideal: 30, max: 30 } };
  try { stream = await navigator.mediaDevices.getUserMedia({ video, audio: P.record && P.audio }); }
  catch (e) { stream = await navigator.mediaDevices.getUserMedia({ video, audio: false }); }
  vid.srcObject = stream; await vid.play();
}
async function askSensors() {
  try { if (window.DeviceOrientationEvent && DeviceOrientationEvent.requestPermission) await DeviceOrientationEvent.requestPermission(); } catch (e) {}
  try { if (window.DeviceMotionEvent && DeviceMotionEvent.requestPermission) await DeviceMotionEvent.requestPermission(); } catch (e) {}
  // beta = 90 when the phone stands upright: the back camera then looks at the horizon
  addEventListener('deviceorientation', e => { if (e.beta != null) { pitch = 90 - e.beta; pitchKnown = true; } });
  let lastJolt = 0;
  addEventListener('devicemotion', e => {
    const a = e.acceleration, r = e.rotationRate; if (!a) return;
    const acc = Math.hypot(a.x || 0, a.y || 0, a.z || 0), rot = r ? Math.hypot(r.alpha || 0, r.beta || 0, r.gamma || 0) : 0;
    const now = performance.now();
    if ((acc > 12 || rot > 300) && now - lastJolt > 20000) {
      lastJolt = now; recProtect = true; vibrate(300);
      say(en() ? 'Are you okay? If you need help, press and hold the red button and I will contact your family.'
               : 'إنت كويس؟ لو محتاج مساعدة، دوس مطوّل على الزرار الأحمر وهكلم أسرتك.', true);
    }
  });
  if (navigator.geolocation) navigator.geolocation.watchPosition(p => { gps = p.coords; }, () => {}, { enableHighAccuracy: true, maximumAge: 5000 });
}
let wake = null;
async function keepAwake() { try { if (navigator.wakeLock) wake = await navigator.wakeLock.request('screen'); } catch (e) {} }
document.addEventListener('visibilitychange', () => {
  if (document.visibilityState === 'visible') { keepAwake(); if (ac && ac.state === 'suspended') ac.resume(); }
  else if (rec && rec.state === 'recording') rec.stop();      // the browser pauses the camera in the background
});

// ---------------- detection loop ----------------
const pre = document.createElement('canvas'); pre.width = pre.height = SZ;
const pctx = pre.getContext('2d', { willReadFrequently: true });
const yBuf = new Float32Array(3 * SZ * SZ);
const dc = document.createElement('canvas'); dc.width = DW; dc.height = DH;
const dctx = dc.getContext('2d', { willReadFrequently: true });
const dBuf = new Float32Array(3 * DW * DH);
const MEAN = [0.485, 0.456, 0.406], STD = [0.229, 0.224, 0.225];
const tracker = new Tracker(), finder = new DepthFinder();
let list = [], ds = null, running = false, yBusy = false, dBusy = false, lastDepthT = 0, VW = 480, VH = 640;

async function runYolo() {
  VW = vid.videoWidth; VH = vid.videoHeight; if (!VW || !VH) return;
  const r = Math.min(SZ / VW, SZ / VH), nw = Math.round(VW * r), nh = Math.round(VH * r), dx = (SZ - nw) / 2, dy = (SZ - nh) / 2;
  pctx.fillStyle = '#727272'; pctx.fillRect(0, 0, SZ, SZ); pctx.drawImage(vid, dx, dy, nw, nh);
  const px = pctx.getImageData(0, 0, SZ, SZ).data, q = SZ * SZ;
  for (let i = 0; i < q; i++) { yBuf[i] = px[i * 4] / 255; yBuf[i + q] = px[i * 4 + 1] / 255; yBuf[i + 2 * q] = px[i * 4 + 2] / 255; }
  const out = (await onGPU(() => yoloS.run({ [yIn]: new ort.Tensor('float32', yBuf, [1, 3, SZ, SZ]) })))[yOut];
  const [, c, n] = out.dims, D = out.data, cand = [];
  for (let j = 0; j < n; j++) {
    let best = 0, cls = -1;
    for (let k = 4; k < c; k++) { const v = D[k * n + j]; if (v > best) { best = v; cls = k - 4; } }
    if (best < 0.4) continue;
    const cx = D[j], cy = D[n + j], w = D[2 * n + j], h = D[3 * n + j];
    cand.push({ x: (cx - w / 2 - dx) / r, y: (cy - h / 2 - dy) / r, w: w / r, h: h / r, s: best, c: cls });
  }
  cand.sort((a, b) => b.s - a.s); const dets = [];
  for (const a of cand) { if (dets.every(b => b.c !== a.c || iou(a, b) < 0.45)) dets.push(a); if (dets.length >= 40) break; }
  const now = performance.now();
  list = tracker.update(dets, VW, VH, now);
  const d = ds && now - ds.at < 900 ? ds : null;
  if (!handleAlerts(list, d, now)) narrate(list, d, now);
}

async function runDepth() {
  dctx.drawImage(vid, 0, 0, DW, DH);
  const px = dctx.getImageData(0, 0, DW, DH).data, q = DW * DH;
  for (let i = 0; i < q; i++) for (let k = 0; k < 3; k++) dBuf[i + k * q] = (px[i * 4 + k] / 255 - MEAN[k]) / STD[k];
  const o = await onGPU(() => depthS.run({ [dIn]: new ort.Tensor('float32', dBuf, [1, 3, DH, DW]) }));
  const d = Float32Array.from(o[depthS.outputNames[0]].data.subarray(0, q));
  const ob = finder.analyse(d, DW, DH, DH / 1.23, pitch);
  updateDepth(ob, pitchKnown && finder.drop, performance.now());   // no tilt sensor → no stairs guess
}

// smoothing of the depth obstacle
let dDist = 99, dRate = 0, dLast = 0, dHits = 0, dMiss = 0, dLevel = 0, dLow = 0, dCalm = 0, dMuted = false, dMutedDist = 0, dropHits = 0, dropSaid = -1e9;
function updateDepth(o, drop, now) {
  if (o) {
    dMiss = 0; const dt = (now - dLast) / 1000;
    if (dHits > 0 && dt >= 0.05 && dt <= 1.2) { dRate = 0.5 * dRate + 0.5 * (dDist - o.dist) / dt; dDist = 0.5 * dDist + 0.5 * o.dist; }
    else { dDist = o.dist; dRate = 0; }
    dLast = now; dHits++;
    const ttc = dRate > 0.2 ? dDist / dRate : Infinity;
    const raw = dHits < 2 ? 0 : (dDist < 1.1 || (ttc < 1.8 && dDist < 2.2)) ? 2 : dDist < 1.9 ? 1 : 0;
    if (raw >= dLevel) { dLevel = raw; dLow = 0; } else { if (!dLow) dLow = now; if (now - dLow > 600) { dLevel = raw; dLow = 0; } }
    if (dLevel > 0 && ttc === Infinity) { if (!dCalm) dCalm = now; if (!dMuted && now - dCalm > 6000) { dMuted = true; dMutedDist = dDist; } } else dCalm = 0;
    if (dMuted && (dDist < dMutedDist * 0.7 || dLevel === 0)) { dMuted = false; dCalm = 0; }
    ds = { dist: dDist, kind: o.kind, x: o.x, y: o.y, w: o.w, h: o.h, pos: o.pos, level: dLevel, ttc, muted: dMuted, at: now };
  } else if (++dMiss >= 2) { dHits = 0; dLevel = 0; dMuted = false; dCalm = 0; ds = null; }
  dropHits = drop ? dropHits + 1 : 0;
  if (dropHits === 3 && now - dropSaid > 15000 && now > quietUntil) {
    dropSaid = now; quietUntil = now + 3000; vibrate([90, 120, 90]);
    say(en() ? 'Heads up, the ground drops ahead. Maybe stairs or a kerb.' : 'خد بالك، الأرض نازلة قدامك. ممكن سلم أو رصيف.', !speaking());
  }
}

// ---------------- alerts, narration, describe ----------------
const spokeCls = new Map(), toldId = new Set(), toldCls = new Map();
let quietUntil = 0, lastTalk = -1e9, dSpoken = 0, dZero = 0;
function handleAlerts(list, d, now) {
  let mode = 0;
  const covered = !!d && list.some(t => t.level > 0 && Math.abs(t.dist - d.dist) < 0.7);
  if (d && d.level > 0 && !covered && !d.muted) mode = d.level;
  if (!d || d.level === 0) { if (!dZero) dZero = now; if (now - dZero > 1500) dSpoken = 0; } else dZero = 0;
  for (const t of list) {
    if (t.level === 0 && t.dist > 2.5) t.spoken = 0;
    if (t.muted || t.level === 0 || (t.vehicle && t.level === 1)) continue;
    mode = Math.max(mode, t.level);
  }
  beepMode = P.beeps ? mode : 0; beepAt = performance.now();
  for (const t of [...list].sort((a, b) => b.level - a.level || a.dist - b.dist)) {
    if (t.level <= t.spoken) continue;
    const lvl = t.level; t.spoken = lvl;
    if (now - (spokeCls.get(t.cls) ?? -1e9) < (lvl === 2 ? 4000 : 10000)) continue;
    if (lvl === 1 && speaking()) continue;
    spokeCls.set(t.cls, now);
    const n = name(t.cls), w = where(t.pos), f = far(t.dist);
    const msg = en()
      ? (lvl === 2 && t.vehicle ? `Careful! A ${n} ${w}. Please stay where you are.` : lvl === 2 && t.ttc < 1.5 ? `Stop! There's a ${n} ${w}, ${f}.` : lvl === 2 ? `Careful, there's a ${n} ${w}, ${f}.` : t.vehicle ? `Heads up, there's a ${n} ${w}.` : `Heads up, a ${n} ${w}, ${f}.`)
      : (lvl === 2 && t.vehicle ? `حاسب! فيه ${n} ${w}. خليك مكانك لحظة.` : lvl === 2 && t.ttc < 1.5 ? `اقف! فيه ${n} ${w}، ${f}.` : lvl === 2 ? `حاسب، فيه ${n} ${w}، ${f}.` : t.vehicle ? `خد بالك، فيه ${n} ${w}.` : `خد بالك، فيه ${n} ${w}، ${f}.`);
    say(msg, true); if (lvl === 2) vibrate([180, 90, 180]);
    quietUntil = now + 3500; return true;
  }
  if (d && !covered && d.level > dSpoken) {
    const lvl = d.level; dSpoken = lvl; const key = -10 - d.kind;
    if (now - (spokeCls.get(key) ?? -1e9) >= (lvl === 2 ? 4000 : 10000) && !(lvl === 1 && speaking())) {
      spokeCls.set(key, now);
      const n = kind(d.kind), w = where(d.pos), f = far(d.dist);
      const msg = en() ? (lvl === 2 ? (d.ttc < 1.5 ? `Stop! There's ${n} ${w}, ${f}.` : `Careful, there's ${n} ${w}, ${f}.`) : `Heads up, ${n} ${w}, ${f}.`)
                       : (lvl === 2 ? (d.ttc < 1.5 ? `اقف! فيه ${n} ${w}، ${f}.` : `حاسب، فيه ${n} ${w}، ${f}.`) : `خد بالك، فيه ${n} ${w}، ${f}.`);
      say(msg, true); if (lvl === 2) vibrate([180, 90, 180]);
      quietUntil = now + 3500; return true;
    }
  }
  return false;
}
function things(list, d) {
  const out = list.map(t => ({ name: t.name, label: name(t.cls), dist: t.dist, pos: t.pos, level: t.level, id: t.id }));
  if (d && !list.some(t => t.level > 0 && Math.abs(t.dist - d.dist) < 0.7)) out.push({ name: ['obstacle', 'wall', 'pole'][d.kind], label: kind(d.kind), dist: d.dist, pos: d.pos, level: d.level, id: null });
  return out.sort((a, b) => a.dist - b.dist);
}
const phrase = o => en() ? `${/^(a |something)/.test(o.label) ? o.label : 'a ' + o.label} ${where(o.pos)}, ${far(o.dist)}` : `فيه ${o.label} ${where(o.pos)}، ${far(o.dist)}`;
function narrate(list, d, now) {
  if (!P.narrate || speaking() || now < quietUntil || now - lastTalk < 5000) return;
  const fresh = things(list, d).filter(o => o.dist < 6 && (IMPORTANT.has(o.name) || o.dist < 2.5) && !o.level && !(o.id && toldId.has(o.id)) && now - (toldCls.get(o.name) ?? -1e9) > 25000);
  if (!fresh.length) return;
  const pick = fresh.slice(0, 2);
  say(pick.map(phrase).join(en() ? ', and ' : '، و')); lastTalk = now;
  for (const o of pick) { if (o.id) toldId.add(o.id); toldCls.set(o.name, now); }
  if (toldId.size > 500) toldId.clear();
}
function describeNow() {
  vibrate(30); audioInit();
  const now = performance.now(), d = ds && now - ds.at < 900 ? ds : null, all = things(list, d);
  if (!all.length) { say(en() ? 'Nothing in front of you right now, the way is clear.' : 'مفيش حاجة قدامك دلوقتي، الطريق فاضي.', true); return; }
  let s = all.slice(0, 3).map(phrase).join(en() ? ', and ' : '، و');
  if (all.length > 3) s += en() ? `. And ${all.length - 3} more things around you.` : `. وفيه ${all.length - 3} حاجات تانية حواليك.`;
  say(s, true); lastTalk = now;
  for (const o of all) { if (o.id) toldId.add(o.id); toldCls.set(o.name, now); }
}

// ---------------- drawing (screen + recording) ----------------
const ov = $('ov'), octx = ov.getContext('2d');
function items() {
  const out = list.slice(0, 12).map(t => ({ x: t.x / VW, y: t.y / VH, w: t.w / VW, h: t.h / VH, label: `${name(t.cls)}  ${t.dist.toFixed(1)}${en() ? ' m' : ' م'}`, level: t.level }));
  const d = ds && performance.now() - ds.at < 900 ? ds : null;
  if (d) out.push({ x: d.x, y: d.y, w: d.w, h: d.h, label: `${kindShort(d.kind)}  ${d.dist.toFixed(1)}${en() ? ' m' : ' م'}`, level: d.level });
  return out;
}
function paint(ctx, its, ox, oy, sw, sh, fs) {
  ctx.lineWidth = Math.max(2, fs / 5); ctx.font = `bold ${fs}px -apple-system, "Segoe UI", Tahoma, sans-serif`; ctx.textBaseline = 'top'; ctx.textAlign = 'left';
  for (const b of its) {
    const col = b.level === 2 ? '#ff4d5e' : '#ffd400', x = ox + b.x * sw, y = oy + b.y * sh;
    ctx.strokeStyle = col; ctx.strokeRect(x, y, b.w * sw, b.h * sh);
    const tw = ctx.measureText(b.label).width + fs * 0.6, th = fs * 1.35, ty = y < th + 4 ? y : y - th;
    ctx.fillStyle = col; ctx.fillRect(x, ty, tw, th); ctx.fillStyle = '#000'; ctx.fillText(b.label, x + fs * 0.3, ty + fs * 0.18);
  }
}
function draw() {
  const dpr = devicePixelRatio || 1, w = innerWidth, h = innerHeight;
  if (ov.width !== Math.round(w * dpr) || ov.height !== Math.round(h * dpr)) { ov.width = Math.round(w * dpr); ov.height = Math.round(h * dpr); }
  octx.setTransform(dpr, 0, 0, dpr, 0, 0); octx.clearRect(0, 0, w, h);
  if (P.dark || !VW) return;
  const s = Math.max(w / VW, h / VH), sw = VW * s, sh = VH * s;
  paint(octx, items(), (w - sw) / 2, (h - sh) / 2, sw, sh, 14);
}

// ---------------- recording for the family (kept in the browser, shareable) ----------------
const rc = document.createElement('canvas'); rc.width = 480; rc.height = 640; const rctx = rc.getContext('2d');
let rec = null, chunks = [], recStart = 0, recProtect = false, lastRecDraw = 0, recMime = '';
const stampName = () => { const d = new Date(), z = n => String(n).padStart(2, '0'); return `${d.getFullYear()}-${z(d.getMonth() + 1)}-${z(d.getDate())}_${z(d.getHours())}-${z(d.getMinutes())}-${z(d.getSeconds())}`; };
function pickMime() { if (!window.MediaRecorder) return ''; for (const m of ['video/mp4;codecs=avc1', 'video/mp4', 'video/webm;codecs=vp9', 'video/webm;codecs=vp8', 'video/webm']) if (MediaRecorder.isTypeSupported(m)) return m; return ''; }
function recBegin() {
  if (!P.record || !stream || rec) return;
  recMime = pickMime(); if (!recMime || !rc.captureStream) { toast(en() ? 'This browser cannot record video.' : 'المتصفح ده مش بيقدر يسجل فيديو.'); return; }
  const cs = rc.captureStream(15);
  if (P.audio) stream.getAudioTracks().forEach(t => cs.addTrack(t));
  try { rec = new MediaRecorder(cs, { mimeType: recMime, videoBitsPerSecond: 1200000 }); } catch (e) { rec = null; return; }
  chunks = []; const label = stampName(); const startedAt = Date.now();
  rec.ondataavailable = e => { if (e.data && e.data.size) chunks.push(e.data); };
  rec.onstop = async () => {
    const blob = new Blob(chunks, { type: recMime.split(';')[0] }); chunks = []; rec = null;
    const nm = `noorwayz_${label}${recProtect ? '_ALERT' : ''}.${recMime.includes('mp4') ? 'mp4' : 'webm'}`;
    recProtect = false;
    if (blob.size > 10000) { await dbPut({ name: nm, blob, size: blob.size, time: startedAt, alert: nm.includes('_ALERT') }); await enforceCap(); }
    if (P.record && document.visibilityState === 'visible') recBegin();
  };
  rec.start(10000); recStart = Date.now(); $('rec').style.display = 'block';
}
function recEnd() { if (rec && rec.state === 'recording') rec.stop(); $('rec').style.display = 'none'; }
function recFrame() {
  const now = performance.now(); if (!rec || now - lastRecDraw < 66) return; lastRecDraw = now;
  rctx.drawImage(vid, 0, 0, 480, 640);
  paint(rctx, items(), 0, 0, 480, 640, 16);
  const st = 'NoorWayz  ' + new Date().toLocaleString('en-GB');
  rctx.font = 'bold 16px sans-serif'; rctx.fillStyle = 'rgba(0,0,0,.55)'; rctx.fillRect(8, 8, rctx.measureText(st).width + 16, 26);
  rctx.fillStyle = '#fff'; rctx.fillText(st, 16, 13);
  if (Date.now() - recStart > 5 * 60 * 1000 && rec.state === 'recording') rec.stop();      // 5-minute files
}
// IndexedDB store for the clips
const dbOpen = () => new Promise((ok, no) => { const r = indexedDB.open('noorwayz', 1); r.onupgradeneeded = () => r.result.createObjectStore('clips', { keyPath: 'name' }); r.onsuccess = () => ok(r.result); r.onerror = () => no(r.error); });
async function dbTx(mode, fn) { const db = await dbOpen(); return new Promise((ok, no) => { const tx = db.transaction('clips', mode), st = tx.objectStore('clips'); const r = fn(st); tx.oncomplete = () => ok(r && r.result); tx.onerror = () => no(tx.error); }); }
const dbPut = c => dbTx('readwrite', s => s.put(c)).catch(e => toast(String(e)));
const dbAll = () => dbTx('readonly', s => s.getAll()).catch(() => []);
const dbDel = n => dbTx('readwrite', s => s.delete(n));
async function enforceCap() {
  const all = (await dbAll()) || []; let total = all.reduce((a, c) => a + c.size, 0);
  let cap = 2e9; try { const e = await navigator.storage.estimate(); cap = Math.min(cap, (e.quota || cap) * 0.6); } catch (e) {}
  for (const c of all.sort((a, b) => a.time - b.time)) { if (total <= cap) break; if (c.alert) continue; await dbDel(c.name); total -= c.size; }
}
async function showClips() {
  const all = ((await dbAll()) || []).sort((a, b) => b.time - a.time), box = $('clips'); box.innerHTML = '';
  $('used').textContent = `${(all.reduce((a, c) => a + c.size, 0) / 1e6).toFixed(0)} MB`;
  if (!all.length) { box.textContent = en() ? 'No recordings yet.' : 'مفيش تسجيلات لسه.'; return; }
  for (const c of all) {
    const row = document.createElement('div'); row.className = 'clip';
    const sp = document.createElement('span'); sp.textContent = `${c.alert ? '⚠️ ' : ''}${c.name.replace('noorwayz_', '')} · ${(c.size / 1e6).toFixed(1)} MB`;
    const sh = document.createElement('button'); sh.className = 'btn'; sh.textContent = en() ? 'Share' : 'مشاركة';
    sh.onclick = async () => {
      const file = new File([c.blob], c.name, { type: c.blob.type });
      if (navigator.canShare && navigator.canShare({ files: [file] })) { try { await navigator.share({ files: [file], title: c.name }); } catch (e) {} }
      else { const a = document.createElement('a'); a.href = URL.createObjectURL(c.blob); a.download = c.name; a.click(); setTimeout(() => URL.revokeObjectURL(a.href), 10000); }
    };
    const del = document.createElement('button'); del.className = 'btn'; del.textContent = '🗑'; del.setAttribute('aria-label', en() ? 'Delete' : 'مسح');
    del.onclick = async () => { await dbDel(c.name); showClips(); };
    row.append(sp, sh, del); box.appendChild(row);
  }
}

// ---------------- SOS ----------------
let sosStage = 0, sosAt = 0;
function sos() {
  vibrate([300, 100, 300]); recProtect = true;
  const phone = (P.phone || '').replace(/[^+0-9]/g, '');
  if (!phone) { say(en() ? 'No family number is saved yet. Ask your family to add it in settings.' : 'مفيش رقم أسرة متسجل. خلي حد من أسرتك يضيفه من الإعدادات.', true); return; }
  const now = Date.now();
  if (sosStage === 1 && now - sosAt < 120000) { sosStage = 0; location.href = 'tel:' + phone; return; }   // second time: call
  sosStage = 1; sosAt = now;
  const who = P.name || (en() ? 'NoorWayz user' : 'مستخدم نور وايز');
  const w = gps ? `https://maps.google.com/?q=${gps.latitude.toFixed(6)},${gps.longitude.toFixed(6)}` : (en() ? 'unknown' : 'غير معروف');
  const body = en() ? `EMERGENCY from NoorWayz: ${who} needs help. Location: ${w}` : `استغاثة من نور وايز: ${who} محتاج مساعدة. الموقع: ${w}`;
  say(en() ? 'Opening the emergency message to your family. Press send. Hold the red button again to call them.' : 'بفتح رسالة الاستغاثة لأسرتك، دوس إرسال. ولو عايز تكلمهم، دوس مطوّل على الزرار الأحمر تاني.', true);
  setTimeout(() => { location.href = `sms:${phone}${isIOS ? '&' : '?'}body=${encodeURIComponent(body)}`; }, 1800);
}
(() => {   // hold to trigger; a double tap also works (VoiceOver / TalkBack users)
  const b = $('sos'); let h = null;
  const down = e => { e.preventDefault(); b.classList.add('hold'); h = setTimeout(() => { h = null; b.classList.remove('hold'); sos(); }, 1200); };
  const up = () => { b.classList.remove('hold'); if (h) { clearTimeout(h); h = null; } };
  b.addEventListener('pointerdown', down); b.addEventListener('pointerup', up); b.addEventListener('pointercancel', up); b.addEventListener('pointerleave', up);
  let lastClick = 0; b.addEventListener('click', () => { const n = Date.now(); if (n - lastClick < 500) sos(); lastClick = n; });
})();

// ---------------- settings ----------------
const ui = { pLang: 'lang', pRate: 'rate', pNarrate: 'narrate', pBeeps: 'beeps', pDark: 'dark', pRecord: 'record', pAudio: 'audio', pName: 'name', pPhone: 'phone' };
function fillSheet() { for (const [id, k] of Object.entries(ui)) { const e = $(id); if (e.type === 'checkbox') e.checked = !!P[k]; else e.value = P[k]; } $('pRateV').textContent = (+P.rate).toFixed(1); }
function readSheet() { for (const [id, k] of Object.entries(ui)) { const e = $(id); P[k] = e.type === 'checkbox' ? e.checked : e.type === 'range' ? +e.value : e.value; } saveP(); }
$('gear').onclick = () => { fillSheet(); showClips(); $('sheet').style.display = 'block'; };
$('pRate').oninput = () => { $('pRateV').textContent = (+$('pRate').value).toFixed(1); };
$('close').onclick = () => {
  const wasRec = P.record; readSheet(); $('sheet').style.display = 'none';
  $('dark').style.display = P.dark ? 'block' : 'none'; vid.style.opacity = P.dark ? 0 : 1;
  if (P.record && !wasRec) recBegin(); if (!P.record && wasRec) recEnd();
  say(en() ? 'Saved.' : 'اتحفظ.', true);
};
$('tap').onclick = describeNow;

// ---------------- start ----------------
function loop() {
  if (running && vid.readyState >= 2) {
    if (!yBusy && yoloS) { yBusy = true; runYolo().catch(e => console.warn(e)).finally(() => { yBusy = false; }); }
    if (!dBusy && depthS && performance.now() - lastDepthT > 150) { dBusy = true; lastDepthT = performance.now(); runDepth().catch(e => console.warn(e)).finally(() => { dBusy = false; }); }
    draw(); recFrame();
  }
  requestAnimationFrame(loop);
}
$('go').onclick = async () => {
  $('go').disabled = true; audioInit();
  if (window.speechSynthesis) { const u = new SpeechSynthesisUtterance(' '); u.volume = 0; speechSynthesis.speak(u); }   // unlocks speech on iPhone
  await askSensors();
  try { await startCamera(); }
  catch (e) { $('go').disabled = false; $('prog').textContent = en() ? 'Please allow the camera.' : 'من فضلك اسمح باستخدام الكاميرا.'; return; }
  keepAwake();
  try { await loadModels(); }
  catch (e) { $('go').disabled = false; $('prog').textContent = (en() ? 'Could not load the model: ' : 'مقدرتش أحمّل النموذج: ') + e.message; return; }
  $('start').style.display = 'none'; running = true;
  $('dark').style.display = P.dark ? 'block' : 'none'; vid.style.opacity = P.dark ? 0 : 1;
  if (!depthS) toast(en() ? 'Wall and pole warnings need a newer browser (WebGPU). Objects still work.' : 'تحذير الحيطان والأعمدة محتاج متصفح أحدث. التعرف على الأشياء شغال.');
  say(en() ? "Hi, I'm NoorWayz and I'm with you. I'll let you know if something gets close. Tap the screen any time to hear what's in front of you."
           : 'أهلاً بيك، أنا نور وايز ومعاك. هنبهك لو فيه حاجة قريبة منك. ولو عايز تعرف إيه اللي قدامك، المس الشاشة.', true);
  lastTalk = performance.now();
  if (P.record) recBegin();
};
requestAnimationFrame(loop);

// offline + home-screen app; also turns on multi-threading where the browser allows it
if ('serviceWorker' in navigator) {
  navigator.serviceWorker.register('sw.js').then(() => {
    if (!self.crossOriginIsolated && navigator.serviceWorker.controller && !sessionStorage.getItem('coi')) { sessionStorage.setItem('coi', '1'); location.reload(); }
  }).catch(() => {});
}
