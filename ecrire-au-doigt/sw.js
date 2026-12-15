/* Écrire au doigt : fonctionnement hors ligne (même si le réseau bloque github.io) */
const APP='tasso-ecrire-v6',SHELL=['./','./index.html','./manifest.webmanifest','./icon-192.png','./icon-512.png','./icon-mask-512.png'];
self.addEventListener('install',e=>{e.waitUntil(caches.open(APP).then(c=>c.addAll(SHELL.map(x=>new Request(x,{cache:'reload'})))).then(()=>self.skipWaiting()))});
self.addEventListener('activate',e=>{e.waitUntil(caches.keys().then(ks=>Promise.all(ks.filter(k=>k.startsWith('tasso-ecrire-')&&k!==APP).map(k=>caches.delete(k)))).then(()=>self.clients.claim()))});
const FONTS=/^https:\/\/fonts\.(googleapis|gstatic)\.com$/;
self.addEventListener('fetch',e=>{const u=new URL(e.request.url);
  if(e.request.method!=='GET')return;
  if(u.searchParams.has('maj'))return;   // recherche de mise à jour : toujours la version en ligne, jamais la copie
  const base=new URL('./',self.registration.scope).pathname,rel=u.pathname.startsWith(base)?u.pathname.slice(base.length):null;
  // Seulement les fichiers de ce dossier : les sous-dossiers ont leur propre gestionnaire.
  const meme=u.origin===location.origin&&rel!==null&&!rel.includes('/');
  if(!meme&&!FONTS.test(u.origin))return;
  e.respondWith((async()=>{const c=await caches.open(APP),nav=e.request.mode==='navigate',key=nav?'./index.html':e.request,hit=await c.match(key,{ignoreSearch:true});
    // Copie enregistrée d'abord (démarrage immédiat), mise à jour en arrière-plan pour le lancement suivant.
    const net=(async()=>{const ac=new AbortController(),t=setTimeout(()=>ac.abort(),hit?20000:10000);
      try{const r=await fetch(meme?u.origin+u.pathname:e.request,{signal:ac.signal,cache:meme?'no-cache':'default'});if(r.ok||r.type==='opaque')await c.put(key,r.clone());return r}finally{clearTimeout(t)}})();
    if(hit){e.waitUntil(net.catch(()=>{}));return hit}
    try{return await net}catch(err){return(await c.match('./index.html'))||Response.error()}})())});
