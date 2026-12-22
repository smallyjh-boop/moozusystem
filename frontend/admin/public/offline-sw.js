/*
 * 断网时刷新 / 重新打开后台用的离线页（H2）。只做一件事：页面导航失败（或代理返回 502–504）时返回下面这个小页面，
 * 它读本地存储里的员工断网凭证，再确认一次确实断网，然后跳到店内网关员工页。
 * 不缓存任何接口、页面、脚本：离线页的内容就写在本文件里，联网时所有请求照常直接走网络，新版本发布不会被它卡住。
 * 只有装了网关的门店才会注册（src/utils/offline/index.ts）。
 */
const OFFLINE_HTML = `<!doctype html>
<html lang="zh-CN"><head><meta charset="utf-8"><meta name="viewport" content="width=device-width,initial-scale=1">
<title>网络中断</title><style>
body{margin:0;min-height:100vh;display:flex;align-items:center;justify-content:center;background:#f3f5f8;color:#1f2430;font:16px/1.6 -apple-system,"PingFang SC","Microsoft YaHei",sans-serif}
main{max-width:420px;padding:24px;text-align:center}h1{font-size:22px;margin:0 0 8px}p{color:#5d6472;margin:0 0 18px}
button{min-height:46px;padding:0 22px;border:0;border-radius:8px;background:#1f5fbf;color:#fff;font:inherit}
</style></head><body><main><h1>网络中断</h1><p id="t" data-testid="offline-text">正在确认网络…</p>
<button id="go" hidden data-testid="offline-go">打开店内收银页面</button></main><script>
(function(){
  var t=document.getElementById('t'),go=document.getElementById('go'),fails=0,JUMP='MOOZU_OFFLINE_JUMP_AT';
  function lan(u){var m=/^https?:\\/\\/(\\d{1,3})\\.(\\d{1,3})\\.\\d{1,3}\\.\\d{1,3}(:\\d{1,5})?$/.exec(u||'');
    return !!m&&(+m[1]===10||(+m[1]===172&&+m[2]>=16&&+m[2]<=31)||(+m[1]===192&&+m[2]===168))}
  function pass(){try{var p=JSON.parse(localStorage.getItem('MOOZU_OFFLINE_PASS')||'null');
    return p&&p.expiresAtMs>Date.now()&&lan(p.gatewayUrl)?p:null}catch(e){return null}}
  function open(){var p=pass();if(!p)return;sessionStorage.setItem(JUMP,String(Date.now()));
    location.assign(p.gatewayUrl+'/staff/#'+new URLSearchParams({pass:p.pass,key:p.key,back:location.href,reason:'net'}).toString())}
  go.onclick=open;
  function check(){
    var c=new AbortController(),k=setTimeout(function(){c.abort()},4000);
    fetch(location.href,{cache:'no-store',signal:c.signal}).then(function(r){clearTimeout(k);
      if(r.status>=502&&r.status<=504)throw 0;location.reload()}).catch(function(){clearTimeout(k);fails++;
      if(fails>=3){
        if(!pass()){t.textContent='网络恢复后会自动打开。'}
        else if(pass().onSite&&Date.now()-Number(sessionStorage.getItem(JUMP)||0)>120000){t.textContent='正在转到店内收银页面，网络恢复后自动回来…';open();return}
        else{t.textContent='请确认本机连着店内网络，再打开店内收银页面。网络恢复后会自动回到后台。';go.hidden=false}
      }
      setTimeout(check,2000)})}
  check();
})();
</script></body></html>`

function offlinePage() {
  return new Response(OFFLINE_HTML, {
    status: 503,
    headers: { 'Content-Type': 'text/html; charset=utf-8', 'Cache-Control': 'no-store' }
  })
}

self.addEventListener('install', () => self.skipWaiting())
self.addEventListener('activate', (e) => e.waitUntil(self.clients.claim()))
self.addEventListener('fetch', (e) => {
  if (e.request.mode !== 'navigate' || e.request.method !== 'GET') return // 其余请求不经手
  e.respondWith(
    fetch(e.request).then(
      (r) => (r.status >= 502 && r.status <= 504 ? offlinePage() : r),
      () => offlinePage()
    )
  )
})
