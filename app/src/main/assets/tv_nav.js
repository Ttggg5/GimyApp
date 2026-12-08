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
    '.' + FOCUS + '{outline:4px solid #d8302b !important;outline-offset:-4px !important;' +
    'box-shadow:0 0 0 3px rgba(0,0,0,.65),0 0 22px 6px rgba(216,48,43,.55) !important;' +
    'filter:brightness(1.12);}' +
    '.' + FOCUS_SM + '{outline:3px solid #d8302b !important;outline-offset:2px !important;' +
    'background-color:rgba(216,48,43,.28) !important;border-radius:4px;}' +
    'html.__gimy-pm,html.__gimy-pm body{overflow:hidden !important;}' +
    '.__gimy-pa{transform:none !important;filter:none !important;contain:none !important;' +
    'z-index:2147483646 !important;will-change:auto !important;}' +
    '.__gimy-player{position:fixed !important;left:0 !important;top:0 !important;right:0 !important;bottom:0 !important;' +
    'width:100vw !important;height:100vh !important;max-width:none !important;max-height:none !important;' +
    'min-width:0 !important;min-height:0 !important;margin:0 !important;padding:0 !important;border:0 !important;' +
    'transform:none !important;z-index:2147483647 !important;background:#000 !important;outline:none !important;box-shadow:none !important;}' +
    'video.__gimy-player{object-fit:contain !important;}' +
    '#__gimy-native-play{position:absolute !important;left:0;top:0;right:0;bottom:0;width:100%;height:100%;' +
    'z-index:2147483000 !important;display:flex;flex-direction:column;align-items:center;justify-content:center;' +
    'gap:12px;margin:0;padding:0;border:0;border-radius:inherit;cursor:pointer;color:#fff;font-size:20px;' +
    'background-color:#000;background-size:cover;background-position:center;' +
    'box-shadow:inset 0 0 0 2000px rgba(0,0,0,.45);-webkit-tap-highlight-color:transparent;}' +
    '#__gimy-native-play .__gimy-np-icon{width:84px;height:84px;border-radius:50%;background:rgba(216,48,43,.95);' +
    'color:#fff;font-size:38px;line-height:84px;text-align:center;padding-left:6px;box-sizing:border-box;}' +
    '#__gimy-native-play .__gimy-np-text{font-weight:bold;text-shadow:0 1px 4px #000;}';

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
  var dlgReturn = null;   // element focused before a popup dialog opened
  var dlgTimer = 0;
  var autoTimer = 0;
  // Set once the remote (D-pad) is used. Until then nothing is focused
  // automatically, so touch users never see the focus frame.
  var navActive = false;

  function markDirty() {
    dirty = true;
    if (!dlgTimer) dlgTimer = setTimeout(checkDialog, 180);
  }
  // Observe the document node itself: at document-start there is no
  // <html> element yet, so observing documentElement would silently fail and
  // the element cache would never be refreshed.
  try {
    new MutationObserver(markDirty).observe(document, {
      childList: true, subtree: true, attributes: true, attributeFilter: ['class', 'style', 'hidden']
    });
  } catch (e) { /* ignore */ }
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

  function hereUrl() { return location.href.split('#')[0]; }

  /** [el] contains a visible element matching [sel] (hidden ones don't count). */
  function hasUsable(el, sel) {
    var list = el.querySelectorAll(sel);
    for (var i = 0; i < list.length && i < 30; i++) if (usable(list[i])) return true;
    return false;
  }

  /** Highlighted entry of a list (current episode, selected tab ...). */
  function isMarked(el) {
    if (el.hasAttribute('aria-current')) return true;
    if (el.getAttribute('aria-selected') === 'true' || el.getAttribute('aria-pressed') === 'true') return true;
    return /(^|\s)(active|current|cur|on|selected)(\s|$)/i.test(el.className || '');
  }

  function realHref(a) {
    var h = a.getAttribute('href') || '';
    return !!h && h.charAt(0) !== '#' && h.toLowerCase().indexOf('javascript:') !== 0;
  }

  /*
   * Cloudflare Turnstile ("verify you are human"). The checkbox lives in a
   * closed shadow root, so it is invisible to querySelectorAll: focus its host
   * element instead and tap where the checkbox is drawn.
   */
  function challengeBox() {
    var el = document.querySelector('.cf-turnstile');
    if (el) {
      var r0 = el.getBoundingClientRect();
      if (r0.width >= 100 && r0.height >= 40) { el.__gimyTs = true; return el; }
    }
    if (!window._cf_chl_opt && !document.querySelector('script[src*="/cdn-cgi/challenge-platform/"]')) return null;
    var divs = document.querySelectorAll('div');
    for (var i = 0; i < divs.length; i++) {
      var d = divs[i];
      if (d.children.length || d.textContent.trim()) continue;
      var r = d.getBoundingClientRect();
      if (r.height >= 50 && r.height <= 100 && r.width >= 250) { d.__gimyTs = true; return d; }
    }
    return null;
  }

  function collect() {
    if (!dirty && cache) return cache;
    ensureStyle();
    var list = [];
    var seen = new Set();
    var here = hereUrl();
    var cardLinks = new Map();
    var ts = challengeBox();
    if (ts) { seen.add(ts); list.push(ts); }
    var prim = document.querySelectorAll(PRIMARY);
    var npBox = document.getElementById(NP_ID);
    npBox = npBox && npBox.parentElement;
    for (var i = 0; i < prim.length; i++) {
      var el = prim[i];
      // The site's (unused) player under the native player button.
      if (npBox && el.tagName === 'IFRAME' && npBox.contains(el)) continue;
      // Skip things nested inside another link/button – the outer one wins.
      var outer = el.parentElement && el.parentElement.closest('a[href],button');
      if (outer) continue;
      if (el.tagName === 'A') {
        var href = el.getAttribute('href') || '';
        if ((href === '#' || href === '') && !el.onclick && !el.className && !el.textContent.trim()) continue;
        if (realHref(el)) {
          var abs = el.href.split('#')[0];
          // Links to the page we are on (title, cover...) are dead ends,
          // except the highlighted entry of a list (current episode).
          if (abs === here && !isMarked(el) && !el.hasAttribute('onclick')) continue;
          // Cards with two links to the same page (poster + title): keep one.
          var par = el.parentElement;
          if (par && par.getElementsByTagName('a').length <= 3) {
            var hs = cardLinks.get(par);
            if (hs && hs.indexOf(abs) >= 0) continue;
            if (!hs) cardLinks.set(par, hs = []);
            hs.push(abs);
          }
        }
      }
      seen.add(el);
      list.push(el);
    }
    var sec = document.querySelectorAll(SECONDARY);
    for (var j = 0; j < sec.length; j++) {
      var s = sec[j];
      if (seen.has(s)) continue;
      if (s.closest('a[href],button')) continue;
      if (hasUsable(s, PRIMARY)) continue;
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
    // Leaving a very wide element (player, description box) vertically:
    // enter the next row at its start, like reading, not in its middle.
    var wide = a.w > window.innerWidth * 0.5;
    switch (dir) {
      case 'down':
        if (b.cy <= a.cy + 1 || b.t <= a.t + 1) return -1;
        major = Math.max(0, b.t - a.b);
        minor = Math.max(0, b.l - a.r, a.l - b.r);
        align = wide ? Math.abs(b.l - a.l) : Math.abs(b.cx - a.cx);
        return major + minor * 2 + align * 0.15;
      case 'up':
        if (b.cy >= a.cy - 1 || b.b >= a.b - 1) return -1;
        major = Math.max(0, a.t - b.b);
        minor = Math.max(0, b.l - a.r, a.l - b.r);
        align = wide ? Math.abs(b.l - a.l) : Math.abs(b.cx - a.cx);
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

  /** Fixed or sticky (stays on screen while the page scrolls). */
  function isFixed(el) {
    for (var n = 0; el && el !== document.body && n < 20; n++, el = el.parentElement) {
      var p = getComputedStyle(el).position;
      if (p === 'fixed' || p === 'sticky') return true;
    }
    return false;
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

  /** Top-left visible element, page content before fixed bars. */
  function firstVisible(items) {
    var best = null, bestS = Infinity, fixedBest = null, fixedS = Infinity;
    for (var i = 0; i < items.length; i++) {
      var r = rectOf(items[i]);
      if (!inViewport(r) || r.t < 0) continue;
      var s = r.t * 2 + r.l;
      if ((s >= bestS && s >= fixedS) || !usable(items[i])) continue;
      if (isFixed(items[i])) {
        if (s < fixedS) { fixedS = s; fixedBest = items[i]; }
        continue;
      }
      if (s < bestS) { bestS = s; best = items[i]; }
    }
    return best || fixedBest;
  }

  /* ------------------------------------------------------------------ */
  /* Popup dialogs (e.g. the "switch line" / "player" menus)             */
  /* ------------------------------------------------------------------ */

  function openDialog() {
    var ds = document.querySelectorAll('dialog[open],[role=dialog],[role=alertdialog],[aria-modal=true]');
    for (var i = ds.length - 1; i >= 0; i--) {
      var d = ds[i];
      if (d.hidden) continue;
      var r = d.getBoundingClientRect();
      if (r.width < 60 || r.height < 40) continue;
      var cs = getComputedStyle(d);
      if (cs.display === 'none' || cs.visibility === 'hidden' || +cs.opacity === 0) continue;
      // Only real popups: modal, or something that can be closed.
      if (d.tagName !== 'DIALOG' && d.getAttribute('aria-modal') !== 'true' && !closeButton(d)) continue;
      return d;
    }
    return null;
  }

  function closeButton(d) {
    return d.querySelector('[class*=close],[aria-label*="關閉"],[aria-label*="关闭"],[aria-label*=close i],[data-dismiss],[data-close]');
  }

  function dialogItems(d, items) {
    var out = [];
    for (var i = 0; i < items.length; i++) {
      if (d.contains(items[i]) && usable(items[i])) out.push(items[i]);
    }
    return out;
  }

  function initialItem(list) {
    for (var i = 0; i < list.length; i++) if (isMarked(list[i])) return list[i];
    // Skip the close button if there is anything else.
    for (var j = 0; j < list.length; j++) if (!/close/i.test(list[j].className || '')) return list[j];
    return list[0];
  }

  /* ------------------------------------------------------------------ */
  /* Native player button (episode pages)                               */
  /* ------------------------------------------------------------------ */

  var NP_ID = '__gimy-native-play';
  var nativeWanted = false;

  /** Covers the site's player (#player-frame) with a "play" button for the app's player. */
  function nativeButton(on) {
    var old = document.getElementById(NP_ID);
    if (!on) {
      nativeWanted = false;
      if (old) old.remove();
      markDirty();
      return true;
    }
    nativeWanted = true;
    var pf = document.getElementById('player-frame');
    if (!pf) return false;
    if (old && pf.contains(old)) return true;
    if (old) old.remove();
    ensureStyle();
    var b = document.createElement('button');
    b.id = NP_ID;
    b.type = 'button';
    b.setAttribute('aria-label', '播放');
    b.innerHTML = '<span class="__gimy-np-icon">\u25B6</span><span class="__gimy-np-text">播放</span>';
    var pic = pf.getAttribute('data-pic');
    if (pic && /^https?:/i.test(pic)) b.style.backgroundImage = 'url("' + pic.replace(/["\\]/g, '') + '")';
    b.addEventListener('click', function (e) {
      e.preventDefault();
      e.stopPropagation();
      bridge({ t: 'native-play' });
    }, true);
    if (getComputedStyle(pf).position === 'static') pf.style.position = 'relative';
    pf.appendChild(b);
    markDirty();
    return true;
  }

  /** Moves the focus into a popup when it opens and back when it closes. */
  function checkDialog() {
    dlgTimer = 0;
    // The site may re-render its player box: put the button back.
    if (nativeWanted && !document.getElementById(NP_ID)) nativeButton(true);
    if (!navActive) return;
    if (playerEl) return;
    var d = openDialog();
    if (d) {
      if (cur && d.contains(cur) && curValid()) return;
      var list = dialogItems(d, collect());
      if (!list.length) return;
      if (cur && !d.contains(cur) && cur.isConnected) dlgReturn = cur;
      setFocus(initialItem(list), true);
    } else if (dlgReturn) {
      var back = dlgReturn;
      dlgReturn = null;
      if (!curValid() && back.isConnected && usable(back)) setFocus(back, true);
    }
  }

  function closeDialog(d) {
    var c = closeButton(d);
    if (c) { c.click(); }
    else if (d.tagName === 'DIALOG' && d.close) { d.close(); }
    else {
      var opts = { key: 'Escape', code: 'Escape', keyCode: 27, which: 27, bubbles: true };
      d.dispatchEvent(new KeyboardEvent('keydown', opts));
      document.dispatchEvent(new KeyboardEvent('keydown', opts));
    }
    markDirty();
  }

  function move(dir) {
    navActive = true;
    var items = collect();
    var dlg = openDialog();
    if (dlg) {
      var inDlg = dialogItems(dlg, items);
      if (inDlg.length) {
        if (!cur || !dlg.contains(cur) || !curValid()) {
          if (cur && !dlg.contains(cur) && cur.isConnected) dlgReturn = cur;
          setFocus(initialItem(inDlg));
          return 'moved';
        }
        items = inDlg;
      }
    } else if (dlgReturn) {
      checkDialog();
      if (curValid()) return 'moved';
    }
    if (!curValid()) {
      var ts = challengeBox();
      if (ts && usable(ts)) { setFocus(ts); return 'moved'; }
      var f = firstVisible(items);
      if (f) { setFocus(f); return 'moved'; }
      if (dir === 'up' || dir === 'down') {
        return scrollPage((dir === 'down' ? 1 : -1) * window.innerHeight * 0.6) ? 'scrolled' : 'edge';
      }
      return 'edge';
    }
    var a = rectOf(cur);
    var curFixed = isFixed(cur);
    var cands = [];
    for (var i = 0; i < items.length; i++) {
      var el = items[i];
      if (el === cur || el.contains(cur) || cur.contains(el)) continue;
      var b = rectOf(el);
      if (b.w < 4 || b.h < 4) continue;
      // From a fixed bar only go to what is on screen (not to content that
      // has scrolled away underneath it).
      if (curFixed && !inViewport(b)) continue;
      var s = score(a, b, dir);
      if (s >= 0) cands.push({ el: el, s: s, r: b });
    }
    cands.sort(function (x, y) { return x.s - y.s; });
    // Fixed elements (header, side menu, "back to top" button) stay on screen
    // while the page scrolls under them; from page content they are only a
    // fallback, otherwise the focus gets stuck on them.
    var best = null, bestR = null, fixedBest = null;
    for (var c = 0; c < cands.length && c < 60; c++) {
      if (!usable(cands[c].el)) continue;
      if (!curFixed && isFixed(cands[c].el)) {
        if (!fixedBest) fixedBest = cands[c];
        continue;
      }
      best = cands[c].el; bestR = cands[c].r;
      break;
    }
    if (!best && fixedBest) { best = fixedBest.el; bestR = fixedBest.r; }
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
      // Inside the site's player box (#player-frame, .watch-player ...).
      try { if (el.closest('[id*=player i],[class*=player i]')) area *= 1.5; } catch (e) { /* old engines */ }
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

  function shown(el) {
    var r = el.getBoundingClientRect();
    if (r.width === 0 && r.height === 0) return false; // display:none somewhere above
    return getComputedStyle(el).visibility !== 'hidden';
  }

  /** The <a> that follows [item] (an <a> or the <li> holding it) in its list. */
  function nextInList(item) {
    var here = hereUrl();
    for (var n = item.nextElementSibling; n; n = n.nextElementSibling) {
      var a = n.tagName === 'A' ? n : n.querySelector('a[href]');
      if (a && realHref(a) && a.href.split('#')[0] !== here && shown(a)) return a;
    }
    return null;
  }

  /** Looks like a list of episodes (not a menu, tabs or a pager)? */
  function episodeList(list) {
    var name = (list.className || '') + ' ' + (list.id || '');
    if (/pag/i.test(name)) return false;
    if (/ep|play|juji|series|集/i.test(name)) return true;
    var as = list.querySelectorAll('a'), num = 0;
    for (var i = 0; i < as.length; i++) if (/\d/.test(as[i].textContent)) num++;
    return as.length >= 3 && num >= as.length * 0.6;
  }

  function nextEpisode() {
    var here = hereUrl();
    // 1. An explicit "next episode" link (gmtv.app: .updown a[data-step=next]).
    var explicit = document.querySelectorAll('a[data-step=next]');
    for (var e = 0; e < explicit.length; e++) {
      if (realHref(explicit[e]) && explicit[e].href.split('#')[0] !== here) { goLink(explicit[e]); return true; }
    }
    var links = document.querySelectorAll('a');
    var re = /下一集|下集|下一話|下一话|next\s*ep/i;
    var hidden = null;
    for (var i = 0; i < links.length; i++) {
      var t = (links[i].textContent || links[i].title || '').trim();
      if (t.length < 12 && re.test(t) && realHref(links[i]) && links[i].href.split('#')[0] !== here) {
        if (shown(links[i])) { goLink(links[i]); return true; }
        if (!hidden) hidden = links[i];
      }
    }
    if (hidden) { goLink(hidden); return true; }
    // 2. The current episode inside a visible episode list -> the one after it.
    //    (A list = at least 3 links side by side; hidden line tabs are skipped.)
    var marked = [];
    for (var k = 0; k < links.length; k++) {
      var a = links[k];
      var self = a.href && a.href.split('#')[0] === here;
      if (!self && !isMarked(a)) continue;
      var item = (a.parentElement && a.parentElement.tagName === 'LI') ? a.parentElement : a;
      var list = item.parentElement;
      if (!list || list.children.length < 3 || !shown(a) || !episodeList(list)) continue;
      if (self) {
        var nx = nextInList(item);
        if (nx) { goLink(nx); return true; }
        return false; // last episode
      }
      marked.push(item);
    }
    for (var m = 0; m < marked.length; m++) {
      var nm = nextInList(marked[m]);
      if (nm) { goLink(nm); return true; }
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
      if (el.__gimyTs) {
        // Turnstile widget: the checkbox is drawn ~21px from its left edge.
        return JSON.stringify({ k: 'tap', x: r.left + 21, y: r.top + Math.min(r.height, 65) / 2, vw: window.innerWidth });
      }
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

    /**
     * Put the focus on the video player (or on a Cloudflare "verify you are
     * human" box). Players are often inserted by script after the page has
     * loaded, so keep looking for a few seconds until the user moves.
     */
    focusPlayer: function () {
      navActive = true; // only called by the app on TVs
      clearTimeout(autoTimer);
      var tries = 0;
      function attempt() {
        if (curValid()) return false;
        var ts = challengeBox();
        if (ts && usable(ts)) { markDirty(); setFocus(ts); return true; }
        var nb = document.getElementById(NP_ID);
        if (nb && usable(nb)) { markDirty(); setFocus(nb); return true; }
        var p = findPlayer();
        if (p && p.getBoundingClientRect().width >= window.innerWidth * 0.45) { setFocus(p); return true; }
        if (++tries < 16) autoTimer = setTimeout(attempt, 500);
        return false;
      }
      return String(attempt());
    },

    /** Show (true) or remove (false) the native player button on an episode page. */
    nativeButton: function (on) { return String(nativeButton(on)); },

    /** Back key: close an open popup first. 'true' when something was closed. */
    back: function () {
      var d = openDialog();
      if (d) { closeDialog(d); return 'true'; }
      var b = document.body;
      if (b && b.classList.contains('sidebar-open')) { b.classList.remove('sidebar-open'); markDirty(); return 'true'; }
      return 'false';
    },

    nextEp: function () { return String(nextEpisode()); },

    scroll: function (dy) { window.scrollBy({ top: dy, behavior: 'smooth' }); return 'true'; },

    reset: function () { setFocus(null); markDirty(); return 'true'; }
  };
})();
