/* CallVars 4.4.12 auto Go live. Runs on the platform's producer page (Facebook Live Producer, YouTube Live Control Room,
 * Instagram, X, TikTok LIVE Producer) after CallVars' RTMP stream has connected. Returns one word to Java:
 * live (an End stream / End live button is showing), clicked (pressed an enabled Go live), disabled (Go live is there but
 * the page hasn't seen CallVars' signal yet), setup (picked Streaming software first), login, none. Reads and clicks only. */
(function () {
  try {
    var PID = window.__cvPid || '';
    if (/\/(login|signin|sign-in|accounts\/login|checkpoint)|accounts\.google\.com|\/i\/flow\/login/i.test(location.href)) return 'login';
    var LIVE = /^(end live video|end live|end stream|end broadcast|end live stream|stop streaming|finalizar transmisi[oó]n|terminar transmisi[oó]n)$/i;
    var GO = /^(go live|go live now|save & go live|save and go live|start streaming|start live|start live video|go live with streaming software|publish live video|transmitir en vivo|iniciar transmisi[oó]n)$/i;
    var SEL = 'button,[role="button"],[role="radio"],[role="tab"],[role="option"],ytcp-button,tp-yt-paper-button,div[aria-label],a,label';
    function roots() {
      var out = [];
      function add(r, d) {
        if (!r || d > 8) return;
        out.push(r);
        var all = r.querySelectorAll('*');
        for (var i = 0; i < all.length; i++) if (all[i].shadowRoot) add(all[i].shadowRoot, d + 1);
      }
      add(document, 0);
      var fr = document.querySelectorAll('iframe');
      for (var j = 0; j < fr.length; j++) { try { if (fr[j].contentDocument) add(fr[j].contentDocument, 1); } catch (e) {} }
      return out;
    }
    function txt(el) {
      var t = (el.innerText || el.textContent || '').replace(/\s+/g, ' ').trim();
      if (!t || t.length > 60) t = (el.getAttribute('aria-label') || '').trim();
      return t;
    }
    function off(el) {
      if (el.disabled || el.getAttribute('aria-disabled') === 'true' || el.hasAttribute('disabled')) return true;
      var p = el.closest ? el.closest('[aria-disabled="true"],[disabled]') : null;
      return !!p;
    }
    function shown(el) { try { var r = el.getBoundingClientRect(); return r.width > 0 && r.height > 0; } catch (e) { return true; } }
    var rs = roots(), go = null, goOff = false, soft = null;
    for (var i = 0; i < rs.length; i++) {
      var c = rs[i].querySelectorAll(SEL);
      for (var k = 0; k < c.length; k++) {
        var el = c[k], t = txt(el);
        if (!t || t.length > 60 || !shown(el)) continue;
        if (LIVE.test(t)) return 'live';
        if (PID === 'facebook' && !window.__cvFbSoft && /^streaming software$|^use streaming software$/i.test(t)) soft = el;
        if (GO.test(t)) { if (off(el)) goOff = true; else if (!go) go = el; }
      }
    }
    // Facebook: the source must be Streaming software (CallVars), never Webcam, before Go live.
    if (soft) { try { soft.click(); window.__cvFbSoft = 1; } catch (e) {} return 'setup'; }
    // Facebook: never press Go live unless the page is in streaming-software mode (else it could start a webcam live).
    if (go && PID === 'facebook' && !/stream key|streaming software/i.test((document.body && document.body.innerText) || '')) return 'disabled';
    if (go) { try { go.click(); } catch (e) { return 'none'; } return 'clicked'; }
    return goOff ? 'disabled' : 'none';
  } catch (e) { return 'none'; }
})();
