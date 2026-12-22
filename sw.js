// NoorWayz service worker: works offline after the first visit, and turns on cross-origin isolation
// (faster multi-threaded WebAssembly) by adding COOP/COEP headers to this site's own files.
const CACHE = 'noorwayz-v1';
const BIG = /\/(models|ort|icons)\//;
self.addEventListener('install', e => self.skipWaiting());
self.addEventListener('activate', e => e.waitUntil((async () => {
  for (const k of await caches.keys()) if (k !== CACHE) await caches.delete(k);
  await self.clients.claim();
})()));
function isolate(r) {
  if (!r || r.status === 0 || r.type === 'opaque') return r;
  const h = new Headers(r.headers);
  h.set('Cross-Origin-Opener-Policy', 'same-origin');
  h.set('Cross-Origin-Embedder-Policy', 'require-corp');
  h.set('Cross-Origin-Resource-Policy', 'same-origin');
  return new Response(r.body, { status: r.status, statusText: r.statusText, headers: h });
}
self.addEventListener('fetch', e => {
  const u = new URL(e.request.url);
  if (e.request.method !== 'GET' || u.origin !== location.origin) return;
  e.respondWith((async () => {
    const c = await caches.open(CACHE);
    if (BIG.test(u.pathname)) {                     // models and runtime: cache first (they are large)
      const hit = await c.match(e.request);
      if (hit) return isolate(hit);
      const r = await fetch(e.request);
      if (r.ok) c.put(e.request, r.clone());
      return isolate(r);
    }
    try {                                           // pages and code: network first, so updates arrive
      const r = await fetch(e.request);
      if (r.ok) c.put(e.request, r.clone());
      return isolate(r);
    } catch (err) {
      return isolate(await c.match(e.request) || await c.match('./index.html'));
    }
  })());
});
