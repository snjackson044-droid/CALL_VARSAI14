/* CallVars 4.4.12 stream-key capture. Injected on every page load, on DOM changes and every second for the first minute.
 * Walks the document, open shadow roots and same-origin iframes; reads input .value (the property React sets, not the
 * attribute); clicks Show / eye toggles next to fields labelled "stream key"; on Facebook picks "Streaming software" and
 * turns on "Use persistent stream key"; hooks every copy path (navigator.clipboard.writeText / write, execCommand('copy'),
 * the copy event, DataTransfer.setData) so a Copy button hands the value straight to CallVars.
 * Values go only to CVLive.found(kind, value), which validates the shape in Java. CVLive.report() receives counts only,
 * never a value. Nothing here logs. */
(function () {
  try {
    var B = window.CVLive;
    if (!B) return;
    var PID = window.__cvPid || '';
    var KEYRX = /^(FB-[0-9]{6,}-[0-9]+-[A-Za-z0-9_\-]{8,}|FB-[A-Za-z0-9_\-?&=.%]{16,}|live_[0-9]+_[A-Za-z0-9]{16,}|sk_[A-Za-z0-9_\-]{8,}|[a-z0-9]{4}(-[a-z0-9]{4}){3,4}|[0-9]{6,}\?s_[A-Za-z0-9_\-?&=.%]{12,})$/i;
    var LABRX = /stream ?key|streamkey|stream_key|clave de transmisi|chave de transmiss|cl[ée] de (stream|diffusion)|persistent key/i;
    var SERVRX = /server|stream url|rtmp|ingest|servidor/i;
    var MASKRX = /^[\u2022\u25CF*\u00B7.\s]+$/;
    var SHOWRX = /^(show|reveal|view|mostrar|ver|afficher)( (stream )?key)?$|show (stream )?key|reveal|visibility|eye/i;
    var NOTRX = /hide|reset|regenerate|copy|delete|remove|ocultar|restablecer/i;
    var st = {inputs: 0, password: 0, labelled: 0, masked: 0, iframes: 0, crossFrames: 0, shadowRoots: 0, toggles: 0,
      fbSoftware: 0, fbPersistent: 0, textHits: 0, sent: 0, hooks: 0};

    function send(k, v) {
      try { if (v && typeof v === 'string' && v.length < 400) { B.found(k, v.trim()); st.sent++; } } catch (e) {}
    }

    function selText(doc, w) {
      try {
        var ae = doc.activeElement;
        if (ae && (ae.tagName === 'INPUT' || ae.tagName === 'TEXTAREA') && typeof ae.selectionStart === 'number')
          return ae.value.substring(ae.selectionStart, ae.selectionEnd);
        return String(w.getSelection() || '');
      } catch (e) { return ''; }
    }

    function hook(w) {
      try {
        if (w.__cvLiveHooks2) return;
        w.__cvLiveHooks2 = 1;
        var doc = w.document, nav = w.navigator;
        try {
          if (nav.clipboard && nav.clipboard.writeText) {
            var ow = nav.clipboard.writeText.bind(nav.clipboard);
            nav.clipboard.writeText = function (t) { send('copy', String(t)); return ow(t); };
          }
        } catch (e) {}
        try {
          if (nav.clipboard && nav.clipboard.write) {
            var ow2 = nav.clipboard.write.bind(nav.clipboard);
            nav.clipboard.write = function (items) {
              try {
                (items || []).forEach(function (it) {
                  if (it.types && it.types.indexOf('text/plain') >= 0)
                    it.getType('text/plain').then(function (b) { return b.text(); }).then(function (t) { send('copy', t); });
                });
              } catch (e) {}
              return ow2(items);
            };
          }
        } catch (e) {}
        try {
          var DT = w.DataTransfer;
          if (DT && !DT.prototype.__cv) {
            DT.prototype.__cv = 1;
            var osd = DT.prototype.setData;
            DT.prototype.setData = function (f, d) { if (String(f).indexOf('text') >= 0) send('copy', String(d)); return osd.apply(this, arguments); };
          }
        } catch (e) {}
        doc.addEventListener('copy', function () { send('copy', selText(doc, w)); }, true);
        try {
          var oec = doc.execCommand.bind(doc);
          doc.execCommand = function (c) { if (String(c).toLowerCase() === 'copy') send('copy', selText(doc, w)); return oec.apply(doc, arguments); };
        } catch (e) {}
        // Re-scan whenever the page changes (React dashboards swap content without a page load).
        try {
          var t = 0;
          new w.MutationObserver(function () {
            if (t) return;
            t = setTimeout(function () { t = 0; try { if (window.__cvScan) window.__cvScan(); } catch (e) {} }, 400);
          }).observe(doc.documentElement, {childList: true, subtree: true, attributes: true, attributeFilter: ['value', 'type', 'aria-checked', 'aria-disabled']});
        } catch (e) {}
      } catch (e) {}
    }

    /** document + same-origin iframes (recursively) + every open shadow root. */
    function roots() {
      var out = [], seen = [];
      function addDoc(doc, w, depth) {
        if (!doc || depth > 4 || seen.indexOf(doc) >= 0) return;
        seen.push(doc);
        hook(w);
        addRoot(doc, 0);
        var fr = doc.querySelectorAll('iframe,frame');
        for (var i = 0; i < fr.length; i++) {
          st.iframes++;
          try {
            var cd = fr[i].contentDocument, cw = fr[i].contentWindow;
            if (cd && cw) addDoc(cd, cw, depth + 1); else st.crossFrames++;
          } catch (e) { st.crossFrames++; }
        }
      }
      function addRoot(r, depth) {
        if (!r || depth > 8) return;
        out.push(r);
        var all = r.querySelectorAll('*');
        for (var k = 0; k < all.length; k++) if (all[k].shadowRoot) { st.shadowRoots++; addRoot(all[k].shadowRoot, depth + 1); }
      }
      addDoc(document, window, 0);
      return out;
    }

    function rootDoc(el) { try { return el.getRootNode ? el.getRootNode() : el.ownerDocument; } catch (e) { return el.ownerDocument; } }

    function lab(el) {
      var s = [el.getAttribute('aria-label'), el.getAttribute('placeholder'), el.name, el.id, el.getAttribute('data-a-target'),
        el.getAttribute('data-testid'), el.getAttribute('title')].join(' ');
      try { if (el.labels) for (var i = 0; i < el.labels.length; i++) s += ' ' + el.labels[i].textContent; } catch (e) {}
      try {
        var lb = el.getAttribute('aria-labelledby'), rd = rootDoc(el);
        if (lb) lb.split(' ').forEach(function (x) { var n = rd.getElementById ? rd.getElementById(x) : null; if (n) s += ' ' + n.textContent; });
      } catch (e) {}
      var p = el.parentElement;
      for (var j = 0; j < 5 && p; j++, p = p.parentElement) { var t = (p.innerText || p.textContent || ''); if (t.length < 400) s += ' ' + t; }
      return s;
    }

    function clickable(scope) {
      return scope.querySelectorAll('button,[role="button"],[role="switch"],[role="checkbox"],[role="radio"],[role="tab"],[role="menuitem"],[role="option"],a,label,input[type="checkbox"],input[type="radio"],div[aria-label],span[aria-label],i[aria-label],svg[aria-label]');
    }

    function textOf(el) {
      return ((el.getAttribute && (el.getAttribute('aria-label') || el.getAttribute('title'))) || el.innerText || el.textContent || '').trim();
    }

    /** Show / eye toggle next to a masked stream-key field (at most 3 clicks per page, each field once). */
    function reveal(el) {
      if (el.__cvRevealed || (window.__cvToggles || 0) >= 3) return;
      el.__cvRevealed = 1;
      var p = el.parentElement;
      for (var j = 0; j < 4 && p; j++, p = p.parentElement) {
        var c = clickable(p);
        for (var i = 0; i < c.length; i++) {
          var t = textOf(c[i]);
          if (t.length > 0 && t.length < 30 && SHOWRX.test(t) && !NOTRX.test(t)) {
            try { c[i].click(); window.__cvToggles = (window.__cvToggles || 0) + 1; st.toggles++; } catch (e) {}
            return;
          }
        }
      }
    }

    /** Facebook Live Producer: pick Streaming software (never Webcam) and turn on the persistent key if offered. */
    function facebookSetup(r) {
      var c = clickable(r);
      for (var i = 0; i < c.length; i++) {
        var t = textOf(c[i]);
        if (t.length > 60) continue;
        if (/^streaming software$|^use streaming software$|^software de transmisi/i.test(t) && !window.__cvFbSoft) {
          try { c[i].click(); window.__cvFbSoft = 1; st.fbSoftware++; } catch (e) {}
        } else if (/persistent stream key/i.test(t) && !window.__cvFbPers) {
          var on = c[i].getAttribute('aria-checked') === 'true' || c[i].checked === true;
          if (!on) { try { c[i].click(); st.fbPersistent++; } catch (e) {} }
          window.__cvFbPers = 1;
        }
      }
    }

    function scanRoot(r) {
      var els = r.querySelectorAll('input,textarea');
      for (var i = 0; i < els.length; i++) {
        var el = els[i];
        st.inputs++;
        if ((el.type || '').toLowerCase() === 'password') st.password++;
        var v = '';
        try { v = String(el.value || '').trim(); } catch (e) {}
        var l = lab(el), keyish = LABRX.test(l);
        if (keyish) st.labelled++;
        if (keyish && (!v || MASKRX.test(v))) { st.masked++; reveal(el); continue; }
        if (keyish && (el.type || '').toLowerCase() === 'password') reveal(el);
        if (v.length < 8 || /\s/.test(v)) continue;
        if (/^rtmps?:\/\//i.test(v)) { send('server', v); continue; }
        if (keyish || KEYRX.test(v)) send('key', v);
      }
      // Keys shown as text (no input): labelled containers, then any leaf element shaped exactly like a key.
      var tx = r.querySelectorAll('[aria-label*="stream key" i],[class*="stream-key" i],[class*="streamkey" i],[class*="stream_key" i],' +
        '[id*="stream-key" i],[id*="streamkey" i],[data-testid*="stream-key" i],[data-a-target*="stream-key" i],[data-a-target*="stream_key" i],' +
        'code,span,div,p,td,strong,pre');
      for (var k = 0; k < tx.length; k++) {
        var e = tx[k];
        if (e.children && e.children.length > 0) continue;
        var s = ((e.textContent || '') + '').trim();
        if (s.length < 12 || s.length > 220 || /\s/.test(s)) continue;
        if (/^rtmps?:\/\//i.test(s)) { send('server', s); continue; }
        if (KEYRX.test(s)) { st.textHits++; send('key', s); }
      }
      if (PID === 'facebook') facebookSetup(r);
    }

    window.__cvScan = function () {
      st.inputs = st.password = st.labelled = st.masked = st.iframes = st.crossFrames = st.shadowRoots = st.textHits = 0;
      var rs = roots();
      for (var i = 0; i < rs.length; i++) { try { scanRoot(rs[i]); } catch (e) {} }
      st.hooks = window.__cvLiveHooks2 ? 1 : 0;
      try { if (B.report) B.report(JSON.stringify(st)); } catch (e) {}
    };
    window.__cvScan();
  } catch (e) {}
})();
