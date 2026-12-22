'use strict';
const $ = id => document.getElementById(id);
const show = (id, on) => { $(id).hidden = !on; };
const store = {
  get() { try { return sessionStorage.getItem('session') || ''; } catch { return ''; } },
  set(v) { try { sessionStorage.setItem('session', v); } catch { /* private mode: lasts until a reload */ } },
};
let session = store.get();

/** Sends key=value pairs and returns the answer the same way. Throws {message, status}. */
async function call(path, data) {
  const r = await fetch(path, {
    method: data ? 'POST' : 'GET', headers: { 'X-Session': session }, cache: 'no-store',
    body: data ? new URLSearchParams(data) : undefined,
  });
  const answer = new URLSearchParams(await r.text());
  if (!r.ok) throw Object.assign(new Error(answer.get('error') || 'Something went wrong.'), { status: r.status });
  return answer;
}

function deviceName() {
  const ua = navigator.userAgent;
  if (/iPhone/.test(ua)) return 'iPhone';
  if (/iPad/.test(ua) || (/Macintosh/.test(ua) && navigator.maxTouchPoints > 1)) return 'iPad';
  if (/Android/.test(ua)) return 'Android browser';
  if (/Macintosh/.test(ua)) return 'Mac';
  if (/Windows/.test(ua)) return 'Windows computer';
  return 'Web browser';
}

function say(text) { $('message').textContent = text || ''; show('message', !!text); }

function clock(ms) {
  const s = Math.floor(ms / 1000), two = n => String(n).padStart(2, '0');
  return s >= 3600 ? `${Math.floor(s / 3600)}:${two(Math.floor(s / 60) % 60)}:${two(s % 60)}` : `${Math.floor(s / 60)}:${two(s % 60)}`;
}

function size(b) {
  return b < 0 ? '' : b < 1e6 ? `${Math.ceil(b / 1000)} KB` : b < 1e9 ? `${(b / 1e6).toFixed(1)} MB` : `${(b / 1e9).toFixed(2)} GB`;
}

function make(tag, className, text) {
  const e = document.createElement(tag);
  if (className) e.className = className;
  if (text !== undefined) e.textContent = text;
  return e;
}

/** Connects with the code from the QR address, or the one typed in, then calls ready(name of the device). */
function start(ready) {
  const begin = name => { $('device').textContent = name; show('join', false); show('connected', true); say(''); ready(name); };
  const join = async code => {
    $('connect').disabled = true;
    try {
      const answer = await call('/pair', { code: code.toUpperCase().replace(/[^A-Z0-9]/g, ''), name: deviceName() });
      session = answer.get('session');
      store.set(session);
      begin(answer.get('name'));
    } catch (e) {
      say(e.status ? e.message : "Can't reach the other device. Check that both are on the same Wi-Fi.");
      show('join', true);
    }
    $('connect').disabled = false;
  };
  $('join').addEventListener('submit', e => { e.preventDefault(); join($('code').value); });
  const code = new URLSearchParams(location.hash.slice(1)).get('c');
  history.replaceState(null, '', location.pathname);
  // Scanning again while this page is open only changes the part after #, which doesn't reload it.
  addEventListener('hashchange', () => location.reload());
  if (code) join(code);
  else if (session) resume().then(begin, () => { session = ''; store.set(''); show('join', true); });
  else show('join', true);
}

/** The connection ended for good. */
function expired(text) {
  session = ''; store.set('');
  say(text); show('connected', false); show('join', true);
}
