(function(){
var n=navigator,ua=n.userAgent||'',w=window,d=document,L=location;
try{if(w.top!==w.self)return;}catch(e){return;}
if(!/^(www\.)?gmtv\.app$/.test(L.hostname)||/^\/(user|app)(\/|$)/.test(L.pathname))return;
if(n.webdriver||/bot|spider|crawl|slurp|google-|googleother|mediapartners|lighthouse|headless|externalagent|facebookexternalhit|preview|bytespider|petal|yandex|baidu|sogou|ahrefs|semrush|python|curl|wget/i.test(ua))return;
if(/GimyTVApp|\bTV\b|SmartTV|BRAVIA|\bAFT[A-Z]|CrKey|SHIELD|Tizen|Web0S/i.test(ua))return;
if(!(/Mobi|Android|iPhone|iPod|HarmonyOS|Windows Phone/i.test(ua)||(/Macintosh/.test(ua)&&n.maxTouchPoints>1)))return;
var K='gm_mig_skip',H=108e5;
try{localStorage.setItem(K+'_t','1');localStorage.removeItem(K+'_t');var t=+localStorage.getItem(K)||0;if(t&&Date.now()-t<H)return;}catch(e){return;}
var D=['gimy','as'].join('.'),SAME=0;
w.__gmPop=1;
function hit(e){try{if(n.sendBeacon)n.sendBeacon('/manifest.json?gm='+e);}catch(x){}}
function dest(){
var u='https://'+D+'/';
if(!SAME)return u;
var f=d.getElementById('player-frame'),m=f&&/^(\d{1,10})-(\d{1,3})-(\d{1,5})$/.exec(f.getAttribute('data-ep')||'');
return m?u+'ep/'+m[1]+'-'+m[2]+'-'+m[3]+'.html':u;
}
var zh=false;try{zh=localStorage.getItem('gimy_zh')==='s';}catch(e){}
var T=zh?{lang:'zh-Hans',close:'关闭',lead:'为提供更稳定的服务，现已升级迁移至新网址：',b1:'您的账号及相关资料不受影响，',b2:'可直接在新网站登录使用，请您尽快收藏新网址！',go:'前往新站',no:'暂不前往'}
:{lang:'zh-Hant',close:'關閉',lead:'為提供更穩定的服務，現已升級遷移至新網址：',b1:'您的帳號及相關資料不受影響，',b2:'可直接在新網站登入使用，請您盡快收藏新網址！',go:'前往新站',no:'暫不前往'};
var CSS=':host{all:initial;--bg:#fff;--fg:#0f0f0f;--sub:#606060;--line:rgba(0,0,0,.08);--grab:rgba(0,0,0,.16);--tile:#f2f2f2;--brand:#fe474b;--brand-strong:#d9282d;--brand-press:#bf2025;--url:#d9282d;--on-brand:#fff;--scrim:rgba(15,15,15,.5);font-family:"Roboto",-apple-system,BlinkMacSystemFont,"Segoe UI","PingFang TC","Noto Sans TC","Microsoft JhengHei",sans-serif}'+
':host(.dark){--bg:#212121;--fg:#dedede;--sub:#aaa;--line:rgba(255,255,255,.1);--grab:rgba(255,255,255,.22);--tile:#303030;--url:#ff6b63;--scrim:rgba(0,0,0,.66)}'+
'.ov{position:fixed;top:0;right:0;bottom:0;left:0;z-index:2147483000;display:flex;align-items:center;justify-content:center;padding:16px;background:var(--scrim);-webkit-backdrop-filter:blur(4px);backdrop-filter:blur(4px);animation:fade .2s ease-out both}'+
'.card{position:relative;box-sizing:border-box;width:100%;max-width:400px;max-height:100%;overflow:auto;padding:32px 28px 24px;background:var(--bg);color:var(--fg);border-radius:16px;box-shadow:0 24px 64px rgba(0,0,0,.28);text-align:center;outline:none;animation:pop .24s cubic-bezier(.2,.8,.2,1) both}'+
'.grab{display:none}'+
'.x{position:absolute;top:10px;right:10px;width:44px;height:44px;display:flex;align-items:center;justify-content:center;padding:0;border:0;border-radius:50%;background:transparent;color:var(--sub);cursor:pointer;transition:background-color .15s,color .15s}'+
'.x:hover{background:var(--line);color:var(--fg)}'+
'.x svg{width:20px;height:20px;display:block}'+
'.hero{display:flex;align-items:center;justify-content:center;gap:14px;margin:4px 0 22px}'+
'.tile{width:56px;height:56px;flex:none;border-radius:14px;background:var(--tile);overflow:hidden}'+
'.tile img{width:100%;height:100%;display:block;object-fit:cover}'+
'.old{opacity:.5;filter:grayscale(1)}'+
'.new{box-shadow:0 0 0 2px var(--bg),0 0 0 3.5px var(--brand),0 6px 18px rgba(254,71,75,.28)}'+
'.flow{display:flex;gap:6px}'+
'.flow i{width:6px;height:6px;border-radius:50%;background:var(--brand);opacity:.25;animation:dot 1.2s ease-in-out infinite}'+
'.flow i:nth-child(2){animation-delay:.2s}.flow i:nth-child(3){animation-delay:.4s}'+
'p{margin:0}'+
'.lead{font-size:14px;line-height:1.6;color:var(--sub)}'+
'.url{margin:6px 0 14px;font-size:30px;line-height:1.2;font-weight:700;letter-spacing:.01em;color:var(--url)}'+
'.body{margin-bottom:24px;font-size:14px;line-height:1.7;color:var(--sub)}'+
'.acts{display:flex;flex-direction:column;gap:8px}'+
'.acts button{height:46px;padding:0 16px;border:0;border-radius:999px;font:inherit;font-size:15px;cursor:pointer;transition:background-color .15s,color .15s,transform .15s}'+
'.go{background:var(--brand-strong);color:var(--on-brand);font-weight:600}'+
'.go:hover{background:var(--brand-press)}'+
'.go:active{transform:scale(.98)}'+
'.no{background:transparent;color:var(--sub);font-weight:500}'+
'.no:hover{background:var(--line);color:var(--fg)}'+
'button{-webkit-tap-highlight-color:transparent;touch-action:manipulation}'+
'button:focus-visible{outline:2px solid var(--brand);outline-offset:2px}'+
'@keyframes fade{from{opacity:0}}'+
'@keyframes pop{from{opacity:0;transform:translateY(8px) scale(.98)}}'+
'@keyframes up{from{transform:translateY(100%)}}'+
'@keyframes dot{0%,100%{opacity:.25}40%{opacity:1}}'+
'@media (max-width:599px){.ov{align-items:flex-end;padding:0}.card{max-width:none;max-height:100%;overflow:auto;border-radius:20px 20px 0 0;padding:12px 20px calc(20px + env(safe-area-inset-bottom));animation-name:up;animation-duration:.28s}.grab{display:block;width:36px;height:4px;margin:0 auto 18px;border-radius:2px;background:var(--grab)}.x{top:6px;right:6px}.hero{margin-top:2px}.url{font-size:28px}.acts button{height:48px}}'+
'@media (max-height:480px){.ov{align-items:center;padding:8px 12px;padding:8px max(12px,env(safe-area-inset-right)) 8px max(12px,env(safe-area-inset-left))}.card{max-width:520px;border-radius:16px;padding:16px 24px;animation-name:pop;animation-duration:.24s}.grab,.hero{display:none}.x{top:4px;right:4px}.lead,.body{font-size:13px;line-height:1.5}.lead{padding:0 28px}.url{margin:2px 0 6px;font-size:24px}.body{margin-bottom:12px}.acts{flex-direction:row-reverse}.acts button{flex:1;height:44px}}'+
'@media (prefers-reduced-motion:reduce){.ov,.card{animation:none}.flow i{animation:none;opacity:.6}}';
var X='<svg viewBox="0 0 24 24" aria-hidden="true" focusable="false"><path d="M6 6l12 12M18 6L6 18" stroke="currentColor" stroke-width="2" stroke-linecap="round" fill="none"/></svg>';
function ad(){w.__gmPop=0;var f=w.__gmAd;w.__gmAd=null;if(f)try{f();}catch(e){}}
function run(){
var fo=d.activeElement;
if(d.getElementById('gm-mig')||!d.body||d.fullscreenElement||d.webkitFullscreenElement||(fo&&/^(INPUT|TEXTAREA|SELECT|IFRAME)$/.test(fo.tagName)))return ad();
var el=d.createElement('div');el.id='gm-mig';
var sr=el.attachShadow?el.attachShadow({mode:'open'}):null;if(!sr)return ad();
var root=d.documentElement;
function theme(){el.classList.toggle('dark',root.getAttribute('data-theme')==='dark');}
theme();
var mo=w.MutationObserver?new MutationObserver(theme):null;if(mo)mo.observe(root,{attributes:true,attributeFilter:['data-theme']});
var ic='<img alt="" src="/android-chrome-192x192.png" width="56" height="56">';
sr.innerHTML='<style>'+CSS+'</style><div class="ov"><div class="card" lang="'+T.lang+'" role="dialog" aria-modal="true" aria-labelledby="t" aria-describedby="b" tabindex="-1"><div class="grab"></div><button class="x" type="button" aria-label="'+T.close+'">'+X+'</button><div class="hero" aria-hidden="true"><span class="tile old">'+ic+'</span><span class="flow"><i></i><i></i><i></i></span><span class="tile new">'+ic+'</span></div><p class="lead" id="t">'+T.lead+'</p><p class="url"></p><p class="body" id="b">'+T.b1+'<br>'+T.b2+'</p><div class="acts"><button class="go" type="button">'+T.go+'</button><button class="no" type="button">'+T.no+'</button></div></div></div>';
sr.querySelector('.url').textContent=D;
var card=sr.querySelector('.card'),bt=[].slice.call(sr.querySelectorAll('button')),ov=root.style.overflow,open=1;
function skip(){try{localStorage.setItem(K,String(Date.now()));}catch(e){}}
function shut(){if(!open)return;open=0;root.style.overflow=ov;d.removeEventListener('keydown',key,true);if(mo)mo.disconnect();if(el.parentNode)el.parentNode.removeChild(el);ad();}
function close(r){hit(r);skip();shut();}
function key(e){
if(e.key==='Escape'||e.keyCode===27){e.preventDefault();close('esc');return;}
if(e.key==='Tab'||e.keyCode===9){e.preventDefault();var i=bt.indexOf(sr.activeElement),k=e.shiftKey?(i<=0?bt.length-1:i-1):(i<0||i>=bt.length-1?0:i+1);bt[k].focus();}
}
sr.querySelector('.go').addEventListener('click',function(){hit('go');skip();L.href=dest();});
sr.querySelector('.no').addEventListener('click',function(){close('no');});
sr.querySelector('.x').addEventListener('click',function(){close('x');});
w.addEventListener('pageshow',function(e){if(e.persisted)shut();});
d.addEventListener('keydown',key,true);
d.body.appendChild(el);root.style.overflow='hidden';hit('show');
try{card.focus({preventScroll:true});}catch(e){card.focus();}
}
var im=new Image(),dn=0,to=setTimeout(function(){fin(0);},4000);
function fin(ok){if(dn)return;dn=1;clearTimeout(to);if(!ok)return ad();if(d.readyState==='loading')d.addEventListener('DOMContentLoaded',run);else run();}
im.onload=function(){fin(im.naturalWidth>0);};im.onerror=function(){fin(0);};
im.src='https://'+D+'/apple-touch-icon.png?c='+Math.floor(Date.now()/6e5);
})();
