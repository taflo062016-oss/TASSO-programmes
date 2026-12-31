/* TASSO' Topo : hors ligne + mise à jour (version 0.22.8) */
const APP='tasso-topo-2208',SHELL=['./','./index.html','./manifest.webmanifest','./icon-192.png','./icon-512.png','./icon-mask-512.png'];
self.addEventListener('install',e=>{e.waitUntil(caches.open(APP).then(c=>c.addAll(SHELL.map(x=>new Request(x,{cache:'reload'})))).then(()=>self.skipWaiting()))});
self.addEventListener('activate',e=>{e.waitUntil(caches.keys().then(ks=>Promise.all(ks.filter(k=>k.startsWith('tasso-topo-')&&k!==APP&&k!=='tasso-topo-lib').map(k=>caches.delete(k)))).then(()=>self.clients.claim()))});
const FONTS=/^https:\/\/fonts\.(googleapis|gstatic)\.com$/;
async function avecDelai(req,ms){const ac=new AbortController(),t=setTimeout(()=>ac.abort(),ms);try{return await fetch(req,{signal:ac.signal,cache:'no-cache'})}finally{clearTimeout(t)}}
async function rafraichirIndex(){const c=await caches.open(APP);const r=await avecDelai(new URL('./index.html',self.registration.scope).href,20000);if(!r.ok)return false;const old=await c.match('./index.html');const a=old?await old.clone().text():'';const b=await r.clone().text();if(a!==b){await c.put('./index.html',r);return true}return false}
const prevenir=()=>self.clients.matchAll({type:'window'}).then(cs=>cs.forEach(c=>c.postMessage({type:'maj-dispo'})));
self.addEventListener('message',e=>{if(e.data&&e.data.type==='actualiser'){const src=e.source;e.waitUntil(rafraichirIndex().then(chg=>src.postMessage({type:'actualise',chg}),()=>src.postMessage({type:'actualise',erreur:1})))}});
self.addEventListener('fetch',e=>{const u=new URL(e.request.url);if(e.request.method!=='GET')return;
  if(u.pathname.endsWith('/version.json'))return; /* toujours en ligne */
  const base=new URL('./',self.registration.scope).pathname,rel=u.pathname.startsWith(base)?u.pathname.slice(base.length):null;const meme=u.origin===location.origin&&rel!==null&&(!rel.includes('/')||rel.startsWith('lib/'));
  const PDFJS=u.origin==='https://cdnjs.cloudflare.com'&&u.pathname.startsWith('/ajax/libs/pdf.js/');if(!meme&&!FONTS.test(u.origin)&&!PDFJS)return;
  if(meme&&rel.startsWith('lib/')){e.respondWith((async()=>{const c=await caches.open('tasso-topo-lib');const hit=await c.match(u.href,{ignoreSearch:true});if(hit)return hit;const r=await fetch(u.href);if(r.ok)await c.put(u.href,r.clone());return r})());return} /* bibliothèques : téléchargées une seule fois, sans délai limite */
  e.respondWith((async()=>{const c=await caches.open(APP),nav=e.request.mode==='navigate'||rel===''||rel==='index.html';const key=nav?'./index.html':e.request;const hit=await c.match(key,{ignoreSearch:true});
    if(nav){if(hit){e.waitUntil(rafraichirIndex().then(chg=>{if(chg)return prevenir()}).catch(()=>{}));return hit}try{const r=await avecDelai(e.request,10000);if(r.ok)await c.put('./index.html',r.clone());return r}catch(x){return Response.error()}}
    if(hit){e.waitUntil(avecDelai(meme?u.href:e.request,20000).then(r=>{if(r.ok||r.type==='opaque')return c.put(key,r)}).catch(()=>{}));return hit}
    try{const r=await avecDelai(meme?u.href:e.request,10000);if(r.ok||r.type==='opaque')await c.put(key,r.clone());return r}catch(x){return Response.error()}})())});
