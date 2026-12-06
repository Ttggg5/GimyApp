/*
 * Injected into every frame of the site (document-start script).
 *
 *  - All frames: controls the main <video> of the frame (play / pause / seek)
 *    and relays commands to child iframes with postMessage, so the player can
 *    be driven even when it lives in a cross-origin iframe.
 *  - Top frame only: window.__gimyNav – D-pad "spatial navigation" over the
 *    clickable elements of the page, player maximising ("player mode"),
 *    search, next episode.
 *
 * The native side talks to it with evaluateJavascript() and gets reports back
 * through window.GimyBridge.postMessage(json).
 */
(function () {
  'use strict';
  if (window.__gimyInstalled) return;
  window.__gimyInstalled = true;

  var isTop = false;
  try { isTop = window === window.top; } catch (e) { isTop = false; }

  function bridge(obj) {
    try {
      if (window.GimyBridge && window.GimyBridge.postMessage) {
        window.GimyBridge.postMessage(JSON.stringify(obj));
      }
    } catch (e) { /* ignore */ }
  }

  /* ------------------------------------------------------------------ */
  /* Video control (every frame)                                         */
  /* ------------------------------------------------------------------ */

  function mainVideo() {
    var vids = document.getElementsByTagName('video');
    var best = null, bestScore = -1;
    for (var i = 0; i < vids.length; i++) {
      var v = vids[i];
      var r = v.getBoundingClientRect();
      var score = r.width * r.height + 1;
      if (!v.paused) score *= 4;
      if (isFinite(v.duration) && v.duration > 120) score *= 2;
      if (score > bestScore) { bestScore = score; best = v; }
    }
    return best;
  }

  function report(v, osd) {
    bridge({
      t: 'video',
      osd: !!osd,
      cur: v.currentTime || 0,
      dur: isFinite(v.duration) ? v.duration : 0,
      paused: !!v.paused
    });
  }

  function videoCmd(cmd, arg) {
    var v = mainVideo();
    if (!v) return false;
    switch (cmd) {
      case 'toggle':
        if (v.paused) playVideo(v); else v.pause();
        break;
      case 'play':
        playVideo(v);
        break;
      case 'pause':
        v.pause();
        break;
      case 'seek':
        var t = (v.currentTime || 0) + (+arg || 0);
        if (isFinite(v.duration)) t = Math.min(t, Math.max(0, v.duration - 1));
        v.currentTime = Math.max(0, t);
        break;
      case 'status':
        break;
      default:
        return false;
    }
    report(v, true);
    return true;
  }

  function playVideo(v) {
    try {
      var p = v.play();
      if (p && p.then) {
        p.then(function () { report(v, false); }, function () { bridge({ t: 'playfail' }); });
      }
    } catch (e) { bridge({ t: 'playfail' }); }
  }

  function broadcast(msg) {
    var frames = document.querySelectorAll('iframe, frame');
    for (var i = 0; i < frames.length; i++) {
      try { if (frames[i].contentWindow) frames[i].contentWindow.postMessage(msg, '*'); } catch (e) { /* ignore */ }
    }
  }

  window.addEventListener('message', function (e) {
    var d = e.data;
    if (!d || typeof d !== 'object' || d.__gimy !== 'video') return;
    // Only accept commands coming from the parent frame.
    if (e.source !== window.parent) return;
    videoCmd(d.cmd, d.arg);
    broadcast(d);
  }, false);

  window.__gimyVideo = function (cmd, arg) {
    var ok = videoCmd(cmd, arg);
    broadcast({ __gimy: 'video', cmd: cmd, arg: arg });
    return ok;
  };

  // Tell the app when playback starts/stops (keeps the screen on).
  ['play', 'pause', 'ended'].forEach(function (type) {
    document.addEventListener(type, function (e) {
      if (e.target && e.target.tagName === 'VIDEO') report(e.target, false);
    }, true);
  });

  if (!isTop) return;

  /* ------------------------------------------------------------------ */
  /* Spatial navigation (top frame)                                      */
  /* ------------------------------------------------------------------ */

  var FOCUS = '__gimy-focus';
  var FOCUS_SM = '__gimy-focus-sm';
  var CSS =
    '.' + FOCUS + '{outline:4px solid #ffc107 !important;outline-offset:-4px !important;' +
    'box-shadow:0 0 0 3px rgba(0,0,0,.65),0 0 22px 6px rgba(255,193,7,.55) !important;' +
    'filter:brightness(1.12);}' +
    '.' + FOCUS_SM + '{outline:3px solid #ffc107 !important;outline-offset:2px !important;' +
    'background-color:rgba(255,193,7,.28) !important;border-radius:4px;}' +
    'html.__gimy-pm,html.__gimy-pm body{overflow:hidden !important;}' +
    '.__gimy-pa{transform:none !important;filter:none !important;contain:none !important;' +
    'z-index:2147483646 !important;will-change:auto !important;}' +
    '.__gimy-player{position:fixed !important;left:0 !important;top:0 !important;right:0 !important;bottom:0 !important;' +
    'width:100vw !important;height:100vh !important;max-width:none !important;max-height:none !important;' +
    'min-width:0 !important;min-height:0 !important;margin:0 !important;padding:0 !important;border:0 !important;' +
    'transform:none !important;z-index:2147483647 !important;background:#000 !important;outline:none !important;box-shadow:none !important;}' +
    'video.__gimy-player{object-fit:contain !important;}';

  function ensureStyle() {
    if (document.getElementById('__gimy-style')) return;
    var s = document.createElement('style');
    s.id = '__gimy-style';
    s.textContent = CSS;
    (document.head || document.documentElement).appendChild(s);
  }

  var PRIMARY = 'a[href],button,input:not([type=hidden]),select,textarea,summary,iframe,video,' +
    '[contenteditable=""],[contenteditable=true]';
  var SECONDARY = '[onclick],[role=button],[role=link],[role=tab],[role=menuitem],[role=option],' +
    '[tabindex]:not([tabindex="-1"]),label[for]';
  var POINTER = 'li,span,div,i,img,label,em,strong,dd,dt,p,h3,h4';

  var cache = null;
  var dirty = true;
  var cur = null;
  var lastHover = null;

  function markDirty() { dirty = true; }
  function observe() {
    try {
      new MutationObserver(markDirty).observe(document.documentElement, {
        childList: true, subtree: true, attributes: true, attributeFilter: ['class', 'style', 'hidden']
      });
    } catch (e) { /* ignore */ }
  }
  if (document.documentElement) observe();
  window.addEventListener('resize', markDirty);

  function isTextInput(el) {
    if (!el) return false;
    if (el.isContentEditable) return true;
    var tag = el.tagName;
    if (tag === 'TEXTAREA') return true;
    if (tag !== 'INPUT') return false;
    var t = (el.getAttribute('type') || 'text').toLowerCase();
    return ['text', 'search', 'email', 'url', 'tel', 'password', 'number', ''].indexOf(t) >= 0;
  }

  function hasHScrollAncestor(el) {
    var p = el.parentElement, n = 0;
    while (p && p !== document.body && n++ < 12) {
      if (p.scrollWidth > p.clientWidth + 4) {
        var ox = getComputedStyle(p).overflowX;
        if (ox === 'auto' || ox === 'scroll') return true;
      }
      p = p.parentElement;
    }
    return false;
  }

  function usable(el) {
    var r = el.getBoundingClientRect();
    if (r.width < 4 || r.height < 4) return false;
    if (el.disabled) return false;
    var cs = getComputedStyle(el);
    if (cs.visibility === 'hidden' || cs.display === 'none' || +cs.opacity === 0) return false;
    if (r.right <= 0 || r.left >= window.innerWidth) {
      if (!hasHScrollAncestor(el)) return false;
    }
    // Ignore huge invisible overlays (ad click-catchers) that cover the page.
    if (el.tagName !== 'IFRAME' && el.tagName !== 'VIDEO' &&
        r.width >= window.innerWidth * 0.98 && r.height >= window.innerHeight * 0.98 &&
        !el.textContent.trim() && !el.querySelector('img,video,iframe')) return false;
    return true;
  }

  function collect() {
    if (!dirty && cache) return cache;
    ensureStyle();
    var list = [];
    var seen = new Set();
    var prim = document.querySelectorAll(PRIMARY);
    for (var i = 0; i < prim.length; i++) {
      var el = prim[i];
      // Skip things nested inside another link/button – the outer one wins.
      var outer = el.parentElement && el.parentElement.closest('a[href],button');
      if (outer) continue;
      if (el.tagName === 'A') {
        var href = el.getAttribute('href') || '';
        if ((href === '#' || href === '') && !el.onclick && !el.className && !el.textContent.trim()) continue;
      }
      seen.add(el);
      list.push(el);
    }
    var sec = document.querySelectorAll(SECONDARY);
    for (var j = 0; j < sec.length; j++) {
      var s = sec[j];
      if (seen.has(s)) continue;
      if (s.closest('a[href],button')) continue;
      if (s.querySelector(PRIMARY)) continue;
      seen.add(s);
      list.push(s);
    }
    // Elements that only look clickable (cursor:pointer) – e.g. tabs wired up
    // with addEventListener. Limited to keep this fast on TV hardware.
    var ptr = document.querySelectorAll(POINTER);
    var max = Math.min(ptr.length, 4000);
    for (var k = 0; k < max; k++) {
      var p = ptr[k];
      if (seen.has(p)) continue;
      var cs = getComputedStyle(p);
      if (cs.cursor !== 'pointer') continue;
      var par = p.parentElement;
      if (par && getComputedStyle(par).cursor === 'pointer') continue;
      if (p.closest('a[href],button,[onclick],[role=button]')) continue;
      if (p.querySelector(PRIMARY + ',' + SECONDARY)) continue;
      seen.add(p);
      list.push(p);
    }
    cache = list;
    dirty = false;
    return list;
  }

  function rectOf(el) {
    var r = el.getBoundingClientRect();
    return {
      l: r.left, t: r.top, r: r.right, b: r.bottom, w: r.width, h: r.height,
      cx: r.left + r.width / 2, cy: r.top + r.height / 2
    };
  }

  function score(a, b, dir) {
    var major, minor, align;
    switch (dir) {
      case 'down':
        if (b.cy <= a.cy + 1 || b.t <= a.t + 1) return -1;
        major = Math.max(0, b.t - a.b);
        minor = Math.max(0, b.l - a.r, a.l - b.r);
        align = Math.abs(b.cx - a.cx);
        return major + minor * 2 + align * 0.15;
      case 'up':
        if (b.cy >= a.cy - 1 || b.b >= a.b - 1) return -1;
        major = Math.max(0, a.t - b.b);
        minor = Math.max(0, b.l - a.r, a.l - b.r);
        align = Math.abs(b.cx - a.cx);
        return major + minor * 2 + align * 0.15;
      case 'right':
        if (b.cx <= a.cx + 1 || b.l <= a.l + 1) return -1;
        major = Math.max(0, b.l - a.r);
        minor = Math.max(0, b.t - a.b, a.t - b.b);
        if (minor > 24) return -1; // stay on the same row
        align = Math.abs(b.cy - a.cy);
        return major + minor * 4 + align * 0.3;
      case 'left':
        if (b.cx >= a.cx - 1 || b.r >= a.r - 1) return -1;
        major = Math.max(0, a.l - b.r);
        minor = Math.max(0, b.t - a.b, a.t - b.b);
        if (minor > 24) return -1; // stay on the same row
        align = Math.abs(b.cy - a.cy);
        return major + minor * 4 + align * 0.3;
    }
    return -1;
  }

  function inViewport(r) {
    return r.b > 0 && r.t < window.innerHeight && r.r > 0 && r.l < window.innerWidth;
  }

  function setFocus(el, noScroll) {
    if (cur && cur !== el) {
      cur.classList.remove(FOCUS, FOCUS_SM);
      try { cur.dispatchEvent(new MouseEvent('mouseout', { bubbles: true })); } catch (e) { /* ignore */ }
      try { cur.dispatchEvent(new MouseEvent('mouseleave', { bubbles: false })); } catch (e) { /* ignore */ }
    }
    cur = el;
    if (!el) return;
    var r = el.getBoundingClientRect();
    el.classList.add(r.height < 56 || r.width < 56 ? FOCUS_SM : FOCUS);
    try {
      if (!isTextInput(el) && el.tagName !== 'IFRAME' && typeof el.focus === 'function') el.focus({ preventScroll: true });
    } catch (e) { /* ignore */ }
    try { el.dispatchEvent(new MouseEvent('mouseover', { bubbles: true })); } catch (e) { /* ignore */ }
    try { el.dispatchEvent(new MouseEvent('mouseenter', { bubbles: false })); } catch (e) { /* ignore */ }
    if (!noScroll) {
      var margin = Math.min(80, window.innerHeight * 0.12);
      if (r.top < margin || r.bottom > window.innerHeight - margin || r.left < 0 || r.right > window.innerWidth) {
        try { el.scrollIntoView({ block: 'center', inline: 'nearest', behavior: 'smooth' }); }
        catch (e) { el.scrollIntoView(); }
      }
    }
  }

  function curValid() {
    return cur && cur.isConnected && usable(cur);
  }

  function scrollPage(dy) {
    var before = scrollY;
    var el = document.scrollingElement || document.documentElement;
    var sb = el.scrollTop;
    window.scrollBy({ top: dy, behavior: 'smooth' });
    // smooth scroll is async; report based on whether scrolling is possible
    var max = el.scrollHeight - window.innerHeight;
    if (dy > 0) return sb < max - 2 || before < max - 2;
    return sb > 2 || before > 2;
  }

  function firstVisible(items) {
    var best = null, bestS = Infinity;
    for (var i = 0; i < items.length; i++) {
      if (!usable(items[i])) continue;
      var r = rectOf(items[i]);
      if (!inViewport(r) || r.t < 0) continue;
      var s = r.t * 2 + r.l;
      if (s < bestS) { bestS = s; best = items[i]; }
    }
    return best;
  }

  function move(dir) {
    var items = collect();
    if (!curValid()) {
      var f = firstVisible(items);
      if (f) { setFocus(f); return 'moved'; }
      if (dir === 'up' || dir === 'down') {
        return scrollPage((dir === 'down' ? 1 : -1) * window.innerHeight * 0.6) ? 'scrolled' : 'edge';
      }
      return 'edge';
    }
    var a = rectOf(cur);
    var best = null, bestS = Infinity, bestR = null;
    for (var i = 0; i < items.length; i++) {
      var el = items[i];
      if (el === cur || el.contains(cur) || cur.contains(el)) continue;
      var b = rectOf(el);
      if (b.w < 4 || b.h < 4) continue;
      var s = score(a, b, dir);
      if (s < 0 || s >= bestS) continue;
      if (!usable(el)) continue;
      bestS = s; best = el; bestR = b;
    }
    var vh = window.innerHeight;
    if (best && (dir === 'up' || dir === 'down')) {
      // The next element is far away: scroll first so the content in
      // between (text, images) can be seen.
      var gap = dir === 'down' ? bestR.t - a.b : a.t - bestR.b;
      var far = gap > vh * 0.75;
      if (far && scrollPage((dir === 'down' ? 1 : -1) * vh * 0.6)) return 'scrolled';
    }
    if (best) { setFocus(best); return 'moved'; }
    if (dir === 'up' || dir === 'down') {
      return scrollPage((dir === 'down' ? 1 : -1) * vh * 0.6) ? 'scrolled' : 'edge';
    }
    return 'edge';
  }

  /* ------------------------------------------------------------------ */
  /* Player detection / player mode                                     */
  /* ------------------------------------------------------------------ */

  function findPlayer() {
    var els = document.querySelectorAll('video, iframe, embed, object');
    var best = null, bestA = 0;
    for (var i = 0; i < els.length; i++) {
      var el = els[i];
      var r = el.getBoundingClientRect();
      if (r.width < 200 || r.height < 110) continue;
      var cs = getComputedStyle(el);
      if (cs.display === 'none' || cs.visibility === 'hidden') continue;
      var area = r.width * r.height;
      if (el.tagName === 'VIDEO') area *= 1.3;
      if (area > bestA) { bestA = area; best = el; }
    }
    return best;
  }

  function isPlayer(el) {
    if (!el) return false;
    if (el.tagName !== 'IFRAME' && el.tagName !== 'VIDEO' && el.tagName !== 'EMBED' && el.tagName !== 'OBJECT') return false;
    return el === findPlayer();
  }

  var playerEl = null;
  function playerMode(on) {
    ensureStyle();
    var html = document.documentElement;
    if (!on) {
      if (playerEl) playerEl.classList.remove('__gimy-player');
      var pa = document.querySelectorAll('.__gimy-pa');
      for (var i = 0; i < pa.length; i++) pa[i].classList.remove('__gimy-pa');
      html.classList.remove('__gimy-pm');
      var el = playerEl;
      playerEl = null;
      if (el) setTimeout(function () { setFocus(el); }, 50);
      return true;
    }
    var p = (cur && isPlayer(cur)) ? cur : findPlayer();
    if (!p) return false;
    if (cur) cur.classList.remove(FOCUS, FOCUS_SM);
    playerEl = p;
    p.classList.add('__gimy-player');
    var a = p.parentElement;
    while (a && a !== document.body && a !== html) {
      a.classList.add('__gimy-pa');
      a = a.parentElement;
    }
    html.classList.add('__gimy-pm');
    return true;
  }

  /* ------------------------------------------------------------------ */
  /* Text inputs / search                                               */
  /* ------------------------------------------------------------------ */

  function setValue(el, text) {
    if (el.isContentEditable) { el.textContent = text; }
    else {
      var proto = el.tagName === 'TEXTAREA' ? HTMLTextAreaElement.prototype : HTMLInputElement.prototype;
      var desc = Object.getOwnPropertyDescriptor(proto, 'value');
      if (desc && desc.set) desc.set.call(el, text); else el.value = text;
    }
    el.dispatchEvent(new Event('input', { bubbles: true }));
    el.dispatchEvent(new Event('change', { bubbles: true }));
  }

  function submitFrom(el) {
    var form = el.form || el.closest('form');
    if (form) {
      var btn = form.querySelector('button[type=submit],input[type=submit],button:not([type]),input[type=image]');
      if (btn) { btn.click(); return; }
      if (form.requestSubmit) form.requestSubmit(); else form.submit();
      return;
    }
    ['keydown', 'keypress', 'keyup'].forEach(function (type) {
      el.dispatchEvent(new KeyboardEvent(type, { key: 'Enter', code: 'Enter', keyCode: 13, which: 13, bubbles: true }));
    });
    // A search button right next to the input?
    var parent = el.parentElement;
    for (var n = 0; parent && n < 3; n++, parent = parent.parentElement) {
      var b = parent.querySelector('button,[class*=search] a,[class*=submit],[type=submit]');
      if (b && b !== el) { b.click(); return; }
    }
  }

  function findSearchInput() {
    var sels = [
      'input[name=wd]', 'input[type=search]', 'form[action*=search] input[type=text]',
      'form[action*=search] input:not([type])', 'input[name*=search i]', 'input[name=q]', 'input[name=keyword]',
      'input[placeholder*="搜"]', 'input[placeholder*="search" i]', '[class*=search] input[type=text]'
    ];
    for (var i = 0; i < sels.length; i++) {
      var list;
      try { list = document.querySelectorAll(sels[i]); } catch (e) { continue; }
      // Prefer a visible one, but a hidden (collapsed) input still works.
      var hidden = null;
      for (var j = 0; j < list.length; j++) {
        var r = list[j].getBoundingClientRect();
        if (r.width > 0 && r.height > 0) return list[j];
        if (!hidden) hidden = list[j];
      }
      if (hidden) return hidden;
    }
    return null;
  }

  /* ------------------------------------------------------------------ */
  /* Next episode                                                       */
  /* ------------------------------------------------------------------ */

  function goLink(a) {
    var href = a.getAttribute('href') || '';
    if (href && href !== '#' && href.indexOf('javascript:') !== 0) { location.href = a.href; }
    else a.click();
  }

  function nextEpisode() {
    var links = document.querySelectorAll('a');
    var re = /下一集|下集|下一話|下一话|next\s*ep/i;
    for (var i = 0; i < links.length; i++) {
      var t = (links[i].textContent || links[i].title || '').trim();
      if (t.length < 12 && re.test(t)) {
        var h = links[i].getAttribute('href') || '';
        if (h && h !== '#' && links[i].href !== location.href) { goLink(links[i]); return true; }
      }
    }
    // Fallback: the link to the current page inside an episode list -> next sibling.
    var here = location.href.split('#')[0];
    for (var k = 0; k < links.length; k++) {
      if (links[k].href.split('#')[0] !== here) continue;
      var li = links[k].closest('li') || links[k];
      var next = li.nextElementSibling;
      while (next) {
        var a = next.tagName === 'A' ? next : next.querySelector('a[href]');
        if (a && a.href && a.href !== location.href) { goLink(a); return true; }
        next = next.nextElementSibling;
      }
    }
    return false;
  }

  /* ------------------------------------------------------------------ */
  /* API for the app                                                    */
  /* ------------------------------------------------------------------ */

  window.__gimyNav = {
    move: function (dir) { return move(dir); },

    /** What should happen when OK is pressed on the focused element. */
    click: function () {
      if (!curValid()) {
        return JSON.stringify({ k: 'none' });
      }
      var el = cur;
      if (isTextInput(el)) {
        return JSON.stringify({
          k: 'input',
          v: el.isContentEditable ? el.textContent : (el.value || ''),
          p: el.getAttribute('placeholder') || '',
          pw: (el.getAttribute('type') || '').toLowerCase() === 'password'
        });
      }
      var r = el.getBoundingClientRect();
      var l = Math.max(0, r.left), t = Math.max(0, r.top);
      var rr = Math.min(window.innerWidth, r.right), b = Math.min(window.innerHeight, r.bottom);
      if (rr <= l || b <= t) { el.scrollIntoView({ block: 'center' }); r = el.getBoundingClientRect(); l = r.left; t = r.top; rr = r.right; b = r.bottom; }
      var x = (l + rr) / 2, y = (t + b) / 2;
      var kind = 'tap';
      if (isPlayer(el)) kind = 'player';
      else {
        var hit = document.elementFromPoint(x, y);
        if (hit && hit !== el && !el.contains(hit) && !hit.contains(el)) {
          // Something covers the element: click it directly instead.
          try { el.click(); } catch (e) { /* ignore */ }
          return JSON.stringify({ k: 'done' });
        }
      }
      return JSON.stringify({ k: kind, x: x, y: y, vw: window.innerWidth });
    },

    setInput: function (text, submit) {
      if (!cur || !isTextInput(cur)) return 'false';
      setValue(cur, text);
      if (submit) submitFrom(cur);
      return 'true';
    },

    search: function (q) {
      var el = findSearchInput();
      if (!el) return 'false';
      setValue(el, q);
      submitFrom(el);
      return 'true';
    },

    player: function (on) { return String(playerMode(on)); },
    hasPlayer: function () { return String(!!findPlayer()); },

    /** Put the focus on the video player (if the page has one). */
    focusPlayer: function () {
      if (curValid()) return 'false';
      var p = findPlayer();
      if (!p) return 'false';
      var r = p.getBoundingClientRect();
      if (r.width < window.innerWidth * 0.45) return 'false';
      setFocus(p);
      return 'true';
    },

    nextEp: function () { return String(nextEpisode()); },

    scroll: function (dy) { window.scrollBy({ top: dy, behavior: 'smooth' }); return 'true'; },

    reset: function () { setFocus(null); markDirty(); return 'true'; }
  };
})();
