// Runs inside every page and frame Surge's hidden browser opens. It starts the players (muted), and reports
// the page as it looks after its own scripts ran, plus the media links those scripts asked for.
(function () {
  'use strict';
  if (window.__surge) return;
  var queue = [];
  Object.defineProperty(window, '__surge', { value: queue });
  var sent = {}, count = 0, roots = [], lastHtml = 0, ticks = 0, clicked = [];
  var MEDIA = /\.(m3u8|mpd|mp4|m4v|webm|mkv|mov|flv|mp3|m4a|aac|flac|ogg|opus|wav)(?=[?#&"'\\\s]|$)/i;

  function post(o) {
    o.p = location.href;
    var m = JSON.stringify(o);
    if (window.surgeFound && typeof window.surgeFound.postMessage === 'function') window.surgeFound.postMessage(m);
    else queue.push(m);
  }
  function url(u, how, name) {
    if (!u || typeof u !== 'string' || count > 600) return;
    try { u = new URL(u, document.baseURI || location.href).href; } catch (e) { return; }
    if (!/^https?:/i.test(u) || sent[u]) return;
    sent[u] = 1; count++;
    post({ t: 'url', u: u, h: how, n: name || '' });
  }

  // Answers the page's scripts get from their server: playlists, and lists of video links.
  function answer(link, type, text) {
    if (!text || text.length > 4000000) return;
    var head = text.slice(0, 600);
    if (/^\s*#EXTM3U/.test(head)) url(link, 'stream');
    else if (/<MPD[\s>]/.test(head)) url(link, 'stream');
    else if (MEDIA.test(text) && count < 600) post({ t: 'code', b: text.slice(0, 1500000) });
  }
  var texty = /json|text|mpegurl|dash|xml|javascript|octet-stream/i;
  try {
    var realFetch = window.fetch;
    if (realFetch) window.fetch = function () {
      var p = realFetch.apply(this, arguments);
      p.then(function (r) {
        var type = r.headers.get('content-type') || '';
        var size = +(r.headers.get('content-length') || 0);
        if (r.ok && texty.test(type) && size < 4000000 && r.type !== 'opaque')
          if (!/octet-stream/i.test(type) || /m3u8|mpd/i.test(r.url)) r.clone().text().then(function (t) { answer(r.url, type, t); }, function () {});
      }, function () {});
      return p;
    };
  } catch (e) {}
  try {
    var send = XMLHttpRequest.prototype.send;
    XMLHttpRequest.prototype.send = function () {
      var x = this;
      x.addEventListener('load', function () {
        try {
          var type = x.getResponseHeader('content-type') || '';
          if (x.responseType === '' || x.responseType === 'text') answer(x.responseURL, type, x.responseText);
          else if (x.responseType === 'json' && x.response) answer(x.responseURL, type, JSON.stringify(x.response));
        } catch (e) {}
      });
      return send.apply(this, arguments);
    };
  } catch (e) {}
  // Parts of a page built as web components are hidden from the outside; remember them as they are made.
  try {
    var attach = Element.prototype.attachShadow;
    Element.prototype.attachShadow = function () {
      var r = attach.apply(this, arguments);
      roots.push(r);
      return r;
    };
  } catch (e) {}

  function each(selector, fn) {
    [document].concat(roots).forEach(function (r) {
      try { Array.prototype.forEach.call(r.querySelectorAll(selector), fn); } catch (e) {}
    });
  }
  function html() {
    var b = document.documentElement ? document.documentElement.outerHTML : '';
    roots.forEach(function (r) { b += r.innerHTML; });
    if (b.length > 5000000) b = b.slice(0, 5000000);
    if (Math.abs(b.length - lastHtml) < 200) return;
    lastHtml = b.length;
    post({ t: 'html', b: b });
  }

  var PLAY = '.vjs-big-play-button,.jw-icon-display,.jw-display-icon-container,.plyr__control--overlaid,.fp-play,.mejs__overlay-button,' +
    '.ytp-large-play-button,.play-button,.playbutton,.btn-play,.play-btn,.video-play,.player-play,.big-play,.bmpui-ui-playbacktoggle-overlay button,' +
    '[class*="play-overlay" i],[class*="playOverlay" i],[id*="play-button" i],button[aria-label^="play" i],button[title^="play" i],[data-testid*="play" i]';
  // Sound off before anything plays, so music from another app on the phone goes on undisturbed.
  try {
    var realPlay = HTMLMediaElement.prototype.play;
    HTMLMediaElement.prototype.play = function () { this.muted = true; return realPlay.apply(this, arguments); };
    window.addEventListener('play', function (e) { if (e.target && 'muted' in e.target) e.target.muted = true; }, true);
  } catch (e) {}
  var started = [], since = [];
  function start() {
    var playing = false, known = false;
    each('video,audio', function (v) {
      v.muted = true;
      var src = v.currentSrc || v.src || '';
      if (/^https?:/i.test(src)) { known = true; url(src, 'media', v.title); }
      var i = started.indexOf(v);
      if (!v.paused) {
        // A few seconds are enough to see where the video comes from. More would only use up mobile data.
        if (i < 0) { started.push(v); since.push(ticks); playing = true; }
        else if (ticks - since[i] >= 4) v.pause();
        else playing = true;
      } else if (i < 0 && !/^https?:/i.test(src) && started.length < 3) {
        // The link is hidden behind a script: play it, and the script has to ask for it.
        started.push(v); since.push(ticks); playing = true;
        var p = v.play();
        if (p && p.catch) p.catch(function () {});
      }
    });
    if (playing || known) return;
    var n = 0;
    each(PLAY, function (b) {
      if (n >= 2 || clicked.length >= 8 || clicked.indexOf(b) >= 0) return;
      var link = b.closest('a[href]');
      if (link && !/^(#|javascript:)/i.test(link.getAttribute('href') || '')) return;
      var box = b.getBoundingClientRect();
      if (box.width < 8 || box.height < 8) return;
      clicked.push(b); n++;
      b.click();
    });
  }
  function tick() {
    ticks++;
    try {
      start();
      if (window.top === window && ticks > 1 && ticks <= 7) window.scrollBy(0, Math.round(window.innerHeight * 1.5)); // lets lazy pictures and players load
      if (ticks === 2 || ticks === 5 || ticks === 9 || ticks === 14) html();
      performance.getEntriesByType('resource').forEach(function (e) {
        if (/\.(m3u8|mpd)(\?|$)/i.test(e.name)) url(e.name, 'stream');
        else if (e.initiatorType === 'video' || e.initiatorType === 'audio') url(e.name, 'media');
      });
    } catch (e) {}
    if (ticks < 20) setTimeout(tick, 1000);
  }
  // Boxes that would stop the page until someone answers.
  try { window.alert = function () {}; window.confirm = function () { return false; }; window.prompt = function () { return null; }; window.print = function () {}; } catch (e) {}
  if (document.readyState === 'loading') document.addEventListener('DOMContentLoaded', function () { setTimeout(tick, 300); });
  else setTimeout(tick, 100);
})();
