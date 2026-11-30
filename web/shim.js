/* TradF Web bridge: implements the APK's window.Native API in the browser.
   Market data comes from the viewer's Bitget connector, the plan lives in
   GitHub (f21men/btc-quant/plan.json, the same file the APK reads), and the
   trade journal plus analysis snapshots live in this artifact's database. */
{
const OWNER = 'f21men', REPO = 'btc-quant', PATH = 'plan.json', BRANCH = 'main';
const LS = {
  get(k, d) { try { const v = localStorage.getItem('tradfw-' + k); return v == null ? d : v } catch (e) { return d } },
  set(k, v) { try { localStorage.setItem('tradfw-' + k, v) } catch (e) {} },
  del(k) { try { localStorage.removeItem('tradfw-' + k) } catch (e) {} }
};
const DEFAULT_PLAN = window.__TRADF_DEFAULT_PLAN__ || '{"levels":[],"setups":[],"alerts":[]}';
let CFG_STR = LS.get('cfg', DEFAULT_PLAN), SHA = LS.get('sha', ''), INFO = { remote: LS.get('remote', ''), checked: +LS.get('checked', 0), synced: +LS.get('synced', 0), error: '' };
let LAST = LS.get('last', '{}');
const reply = (id, obj) => setTimeout(() => window.__cb && window.__cb(id, typeof obj === 'string' ? obj : JSON.stringify(obj)), 0);
const idf = (n, d = 0) => Number(n).toLocaleString('id-ID', { minimumFractionDigits: d, maximumFractionDigits: d });
const escH = s => String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));

/* ---------- toast ---------- */
function toast(msg, kind) {
  let t = document.getElementById('wtoast');
  if (!t) { t = document.createElement('div'); t.id = 'wtoast'; t.setAttribute('role', 'status');
    t.style.cssText = 'position:fixed;left:50%;top:10px;transform:translateX(-50%);z-index:20;max-width:92vw;padding:10px 14px;border-radius:8px;font:600 13px system-ui;box-shadow:0 6px 24px #0008;transition:opacity .3s';
    document.body.appendChild(t) }
  t.style.background = kind === 'err' ? '#f6465d' : kind === 'ok' ? '#0ecb81' : '#1fc7d4'; t.style.color = '#0b0e11';
  t.textContent = msg; t.style.opacity = '1'; clearTimeout(toast.h); toast.h = setTimeout(() => t.style.opacity = '0', 4500);
}

/* ---------- capabilities ---------- */
let mcpP = null, dbP = null;
function mcp() { if (!window.claude) return Promise.resolve(null); if (!mcpP) mcpP = (async () => { try { return await window.claude.use('mcp') } catch (e) { return null } })(); return mcpP }
function dbh() { if (!window.claude) return Promise.resolve(null); if (!dbP) dbP = (async () => { try { return await window.claude.use('db') } catch (e) { return null } })(); return dbP }
const errMsg = e => {
  const c = e && e.code;
  return ({ needs_reauth: 'Sambungkan ulang connector di Settings → Connectors', server_not_connected: 'Connector belum tersambung di claude.ai', approval_required: 'Perlu izin akses connector', not_in_manifest: 'Akses connector tidak diizinkan untuk halaman ini' }[c]) || (e && e.message) || 'gagal';
};
function payload(r) {
  let p = r && r.payload;
  if (typeof p === 'string') { try { p = JSON.parse(p) } catch (e) {} }
  return p;
}

/* ---------- Bitget (via connector) ---------- */
const memo = {};
async function bitget(name, params, ttl) {
  const key = name + JSON.stringify(params), m = memo[key];
  if (m && Date.now() - m.t < ttl) return m.v;
  const x = await mcp(); if (!x) throw { code: 'capability_disabled', message: 'Data live hanya saat dibuka di claude.ai' };
  const r = await x.callTool('Bitget', 'read', { name, params }, { cache: { staleTime: Math.min(ttl, 30000), gcTime: 120000 } });
  const v = payload(r); memo[key] = { t: Date.now(), v }; return v;
}
async function candles(gran, limit) {
  const d = await bitget('getKlineCandlestick', { category: 'USDT-FUTURES', symbol: 'BTCUSDT', interval: gran, limit: String(limit) }, gran === '15m' ? 20000 : 60000);
  return ((d && d.data) || []).map(r => r.map(Number)).sort((a, b) => a[0] - b[0]);
}
async function webGet(url) {
  if (url.includes('raw.githubusercontent.com')) { const f = url.split('/main/')[1].split('?')[0]; return JSON.parse((await ghRead(f)).text) }
  if (url.includes('/ticker')) {
    const d = await bitget('getTickers', { category: 'USDT-FUTURES', symbol: 'BTCUSDT' }, 8000);
    const t = d && d.data && d.data[0]; if (!t) throw { message: 'ticker kosong' };
    return { data: [{ lastPr: t.lastPrice, change24h: t.price24hPcnt, high24h: t.highPrice24h, low24h: t.lowPrice24h, baseVolume: t.volume24h, fundingRate: t.fundingRate, markPrice: t.markPrice }] };
  }
  const q = new URL(url).searchParams;
  return { data: (await candles(q.get('granularity'), +(q.get('limit') || 200))).map(r => r.map(String)) };
}

/* ---------- GitHub plan ---------- */
async function ghRead(path = PATH) {
  const x = await mcp(); if (!x) throw { code: 'capability_disabled', message: 'GitHub hanya bisa diakses saat dibuka di claude.ai' };
  const r = await x.callTool('GitHub', 'get_file_contents', { owner: OWNER, repo: REPO, path, ref: 'refs/heads/' + BRANCH }, { cache: false });
  let text = '', sha = '';
  for (const b of (r.content || [])) {
    if (b.type === 'resource' && b.resource && typeof b.resource.text === 'string') text = b.resource.text;
    if (b.type === 'text' && typeof b.text === 'string') { const m = b.text.match(/SHA:\s*([0-9a-f]{40})/i); if (m) sha = m[1]; else if (!text && b.text.trim().startsWith('{')) text = b.text }
  }
  const p = payload(r);
  if (!text && p && typeof p === 'object' && p.setups) text = JSON.stringify(p);
  if (!text && p && typeof p === 'object' && typeof p.content === 'string') { try { text = decodeURIComponent(escape(atob(p.content.replace(/\s/g, '')))) } catch (e) {} sha = sha || p.sha || '' }
  if (!text) throw { message: path + ' tidak terbaca' };
  JSON.parse(text);
  return { text, sha };
}
function stamp() { return new Date().toLocaleString('id-ID', { timeZone: 'Asia/Makassar', day: '2-digit', month: 'short', year: 'numeric', hour: '2-digit', minute: '2-digit', hour12: false }) + ' WITA' }
/* Apply a change to the newest plan on GitHub and commit it, so the APK picks it up. */
async function ghMutate(mut, message) {
  const x = await mcp(); if (!x) throw { message: 'Simpan ke GitHub hanya saat dibuka di claude.ai' };
  const cur = await ghRead();
  const obj = mut(JSON.parse(cur.text));
  obj.updated = stamp() + ' · edit web';
  const text = JSON.stringify(obj, null, 2);
  await x.callTool('GitHub', 'create_or_update_file', { owner: OWNER, repo: REPO, path: PATH, branch: BRANCH, content: text, message, sha: cur.sha });
  CFG_STR = JSON.stringify(obj); LS.set('cfg', CFG_STR); INFO.remote = obj.updated; LS.set('remote', obj.updated);
  INFO.synced = Date.now(); LS.set('synced', INFO.synced); memo.gh = null;
  return obj;
}
async function syncPlan() {
  const r = await ghRead(); const o = JSON.parse(r.text);
  INFO.checked = Date.now(); LS.set('checked', INFO.checked); INFO.error = '';
  const upd = o.updated || '';
  if (upd && upd === INFO.remote && CFG_STR === JSON.stringify(o)) return 'Plan sudah terbaru (' + upd + ')';
  CFG_STR = JSON.stringify(o); LS.set('cfg', CFG_STR); SHA = r.sha; LS.set('sha', SHA);
  INFO.remote = upd; LS.set('remote', upd); INFO.synced = Date.now(); LS.set('synced', INFO.synced);
  return 'Plan dimuat (' + upd + ')';
}

/* ---------- criteria engine (same rules as the APK) ---------- */
function rsi(c, n = 14) {
  if (c.length <= n) return 50; let g = 0, l = 0;
  for (let i = 1; i <= n; i++) { const d = c[i] - c[i - 1]; d > 0 ? g += d : l -= d } g /= n; l /= n;
  for (let i = n + 1; i < c.length; i++) { const d = c[i] - c[i - 1]; g = (g * (n - 1) + Math.max(d, 0)) / n; l = (l * (n - 1) + Math.max(-d, 0)) / n }
  return l === 0 ? 100 : 100 - 100 / (1 + g / l);
}
async function evaluate() {
  const cfg = JSON.parse(CFG_STR), setups = cfg.setups || [], risk = +(cfg.risk || 2.5), now = Date.now();
  const k15 = await candles('15m', 100), k1h = await candles('1H', 100);
  const closed = k15.filter(k => k[0] + 9e5 <= now), h1c = k1h.filter(k => k[0] + 36e5 <= now);
  const price = k15[k15.length - 1][4], r1 = rsi(k1h.map(k => k[4])), cands = closed.slice(-2), lastH = h1c[h1c.length - 1];
  let NEWSJ = null; try { NEWSJ = JSON.parse((await ghRead('news.json')).text) } catch (e) {}
  const evNear = NEWSJ ? (NEWSJ.events || []).find(e => e.impact === 'high' && Math.abs(e.ts - now) <= 9e5) : null;
  const out = [];
  setups.forEach((s, si) => {
    const id = s.id || 'S' + (si + 1);
    if (s.enabled === false) { out.push({ id, status: 'OFF' }); return }
    const short = String(s.side || 'SHORT').toUpperCase() === 'SHORT', maxRun = s.maxRun ?? 300, volMult = s.volMult ?? 1.5, rsiMin = s.rsiMin ?? 30, rsiMax = s.rsiMax ?? 70;
    const cancelled = !!lastH && ((s.cancel1hCloseAbove != null && lastH[4] > s.cancel1hCloseAbove) || (s.cancel1hCloseBelow != null && lastH[4] < s.cancel1hCloseBelow));
    let best = null;
    for (const k of cands) {
      const idx = closed.indexOf(k), prev = closed.slice(Math.max(0, idx - 20), idx);
      const avg = prev.length ? prev.reduce((a, x) => a + x[5], 0) / prev.length : k[5], volX = avg > 0 ? k[5] / avg : 0, rng = Math.max(k[2] - k[3], 1e-9);
      const checks = [], add = (n, ok, i) => checks.push({ n, ok: !!ok, i });
      if (short) {
        add('Harga di zona', k[2] >= s.zLo && k[2] < s.sl, `high ${idf(k[2])} · zona ${idf(s.zLo)}–${idf(s.zHi)}`);
        add('Candle 15m reject close', k[4] < k[1] && k[4] < s.confirm && (k[2] - Math.max(k[1], k[4])) >= .3 * rng, `close ${idf(k[4])} harus < ${idf(s.confirm)}, merah, ekor atas`);
        add('RSI 1H > ' + rsiMin, r1 > rsiMin, 'RSI 1H ' + r1.toFixed(1));
      } else {
        add('Harga di zona', k[3] <= s.zHi && k[3] > s.sl, `low ${idf(k[3])} · zona ${idf(s.zLo)}–${idf(s.zHi)}`);
        add('Candle 15m reject close', k[4] > k[1] && k[4] > s.confirm && (Math.min(k[1], k[4]) - k[3]) >= .3 * rng, `close ${idf(k[4])} harus > ${idf(s.confirm)}, hijau, ekor bawah`);
        add('RSI 1H < ' + rsiMax, r1 < rsiMax, 'RSI 1H ' + r1.toFixed(1));
      }
      add('Volume ≥ ' + volMult + '×', s.needVol ? volX >= volMult : true, volX.toFixed(1) + '× rata-rata 20' + (s.needVol ? '' : ' (bonus)'));
      add('Belum lari > ' + maxRun, Math.abs(price - s.entry) <= maxRun, `harga ${idf(price)} · entry ${idf(s.entry)}`);
      if (s.sweep != null) add('Klaster likuidasi tersapu', short ? closed.slice(-6).some(x => x[2] >= s.sweep) : closed.slice(-6).some(x => x[3] <= s.sweep), 'klaster ' + idf(s.sweep));
      add('Tidak ada rilis data besar ±15 menit', !evNear, evNear ? evNear.name + ' (jeda dulu)' : 'aman');
      if (s.pre1hCloseBelow != null) add('Close 1H < ' + idf(s.pre1hCloseBelow), h1c.slice(-8).some(x => x[4] < s.pre1hCloseBelow), 'konfirmasi breakdown');
      if (s.pre1hCloseAbove != null) add('Close 1H > ' + idf(s.pre1hCloseAbove), h1c.slice(-8).some(x => x[4] > s.pre1hCloseAbove), 'konfirmasi breakout');
      const ok = checks.filter(c => c.ok).length, all = ok === checks.length;
      const o = { id, side: short ? 'SHORT' : 'LONG', candle: k[0], ok, total: checks.length, checks, status: cancelled ? 'BATAL' : all ? 'VALID' : 'MENUNGGU' };
      if (!best || ok >= best.ok) best = o;
      if (all && !cancelled) {
        const key = 'n_' + id + '_' + k[0];
        if (!LS.get(key, '')) { LS.set(key, '1'); const size = risk / (Math.abs(s.entry - s.sl) / s.entry);
          toast(`${id} ${short ? 'SHORT' : 'LONG'} VALID · entry ${idf(s.entry)} SL ${idf(s.sl)} TP ${idf(s.tp1)} · posisi ±$${idf(size)}`, 'ok') }
      }
    }
    out.push(best || { id, status: 'NO DATA' });
  });
  const rep = { time: now, price, rsi1h: r1, setups: out };
  LAST = JSON.stringify(rep); LS.set('last', LAST);
  snapshot(rep, cfg);
  return rep;
}
let lastSnap = 0;
async function snapshot(rep, cfg) {
  const db = await dbh(); if (!db) return;
  if (Date.now() - lastSnap < 60000) return; lastSnap = Date.now();
  try {
    await db.doc('snapshot/latest').set({ time: rep.time, price: rep.price, rsi1h: Math.round(rep.rsi1h * 10) / 10, plan: cfg.updated || '',
      setups: rep.setups.map(s => ({ id: s.id, status: s.status, ok: s.ok || 0, total: s.total || 0, fails: (s.checks || []).filter(c => !c.ok).map(c => c.n) })) });
  } catch (e) {}
}

/* ---------- alerts (stored in plan.json so the APK gets them) ---------- */
function alertsList() {
  let a = []; try { a = JSON.parse(CFG_STR).alerts || [] } catch (e) {}
  return a.filter(x => x && x.p != null).map((x, i) => { const dir = x.dir || 'cross', id = x.id || 'P' + (i + 1), key = 'plan_' + id + '_' + Math.round(x.p) + '_' + dir;
    return { id, p: +x.p, dir, t: x.t || '', src: String(id).startsWith('W') ? 'user' : 'plan', key, fired: +LS.get('fired_' + key, 0) } });
}
function tick(price) {
  const prev = parseFloat(LS.get('lastPx', '')); LS.set('lastPx', String(price));
  if (!isFinite(prev)) return [];
  const lo = Math.min(prev, price), hi = Math.max(prev, price), fired = [];
  alertsList().forEach(a => {
    if (a.fired || a.p < lo || a.p > hi) return;
    const up = prev < a.p; if (a.dir === 'above' && !up) return; if (a.dir === 'below' && up) return;
    LS.set('fired_' + a.key, String(Date.now())); fired.push(a);
    toast(`🔔 BTC ${idf(a.p)} tersentuh (${up ? 'naik ▲' : 'turun ▼'})${a.t ? ' · ' + a.t : ''}`, 'info');
  });
  return fired;
}

/* ---------- Native shim ---------- */
const run = (id, fn) => { Promise.resolve().then(fn).then(v => reply(id, v), e => reply(id, { error: errMsg(e) })) };
window.Native = {
  get: (url, id) => run(id, () => webGet(url)),
  check: (id) => run(id, () => evaluate()),
  syncPlan: (id) => run(id, async () => { try { return { msg: await syncPlan() } } catch (e) { INFO.error = errMsg(e); throw e } }),
  planInfo: () => JSON.stringify(INFO),
  getConfig: () => CFG_STR,
  saveConfig: (s) => {
    let o; try { o = JSON.parse(s); if (!Array.isArray(o.setups)) return 'Plan harus punya "setups"' } catch (e) { return 'JSON tidak valid' }
    const base = INFO.remote;
    ghMutate(cur => { if (base && cur.updated && cur.updated !== base) throw { message: 'Plan di GitHub sudah lebih baru. Tekan "Ambil plan terbaru" dulu.' }; return o }, 'Plan diubah lewat TradF Web')
      .then(() => toast('Plan tersimpan ke GitHub. APK memuatnya dalam ±15 menit.', 'ok'), e => toast('Gagal simpan: ' + errMsg(e), 'err'));
    CFG_STR = JSON.stringify(o); LS.set('cfg', CFG_STR); return 'ok';
  },
  resetConfig: () => { LS.del('cfg'); CFG_STR = DEFAULT_PLAN; syncPlan().then(() => window.onAppResume && window.onAppResume(), () => {}) },
  last: () => LAST,
  lastError: () => '',
  notifAllowed: () => true, batteryFree: () => true,
  askNotif() {}, askBattery() {}, testNotif() { toast('Notifikasi push hanya di APK. Di web, alert muncul sebagai pesan ini.', 'info') },
  setFast() {}, fastOn: () => false,
  version: () => 'web',
  alerts: () => JSON.stringify(alertsList()),
  addAlert: (json) => {
    let a; try { a = JSON.parse(json) } catch (e) { return 'Alert tidak valid' }
    if (!(+a.p > 0)) return 'Harga tidak valid';
    const al = { id: 'W' + Date.now().toString(36), p: +a.p, dir: a.dir || 'cross', t: a.t || '' };
    const o = JSON.parse(CFG_STR); (o.alerts = o.alerts || []).push(al); CFG_STR = JSON.stringify(o); LS.set('cfg', CFG_STR);
    ghMutate(cur => { (cur.alerts = cur.alerts || []).push(al); return cur }, 'Alert ' + al.p + ' ditambah lewat TradF Web')
      .then(() => { toast('Alert ' + idf(al.p) + ' tersimpan, ikut masuk APK.', 'ok'); window.onAppResume && window.onAppResume() }, e => toast('Alert belum tersimpan ke GitHub: ' + errMsg(e), 'err'));
    return 'ok';
  },
  delAlert: (id) => {
    const o = JSON.parse(CFG_STR); o.alerts = (o.alerts || []).filter(x => x.id !== id); CFG_STR = JSON.stringify(o); LS.set('cfg', CFG_STR);
    ghMutate(cur => { cur.alerts = (cur.alerts || []).filter(x => x.id !== id); return cur }, 'Alert dihapus lewat TradF Web')
      .then(() => toast('Alert dihapus dari plan.', 'ok'), e => toast('Gagal hapus di GitHub: ' + errMsg(e), 'err'));
  },
  rearm: (key) => LS.del('fired_' + key),
  tick: (price) => JSON.stringify(tick(+price))
};

/* ---------- periodic work while the page is open ---------- */
let lastCandle = 0;
setInterval(async () => {
  if (document.hidden) return;
  const slot = Math.floor(Date.now() / 9e5);
  if (slot !== lastCandle && Date.now() % 9e5 > 40000) { lastCandle = slot; try { await evaluate() } catch (e) {} }
}, 20000);
setInterval(async () => {
  if (document.hidden) return;
  try { const before = INFO.remote; await syncPlan(); if (INFO.remote !== before) { toast('Plan baru: ' + INFO.remote, 'info'); window.onAppResume && window.onAppResume() } } catch (e) {}
}, 180000);

/* ---------- trade journal (artifact database, readable by Claude) ---------- */
function journalUi() {
  const sec = document.querySelector('section[data-tab="setup"]'); if (!sec || document.getElementById('jr')) return;
  const box = document.createElement('div'); box.className = 'sec'; box.id = 'jr';
  box.innerHTML = `<h2>Jurnal trade <small id="jrSt">tersinkron ke Claude</small></h2>
   <div class="note" id="jrDay" style="margin:0 0 8px"></div>
   <form class="frm" id="jrF">
     <select id="jrS" aria-label="Setup"></select>
     <select id="jrD" aria-label="Arah"><option value="SHORT">Short</option><option value="LONG">Long</option></select>
     <input id="jrE" class="m" inputmode="decimal" placeholder="Entry" aria-label="Harga entry">
     <input id="jrL" class="m" inputmode="decimal" placeholder="Stop loss" aria-label="Stop loss">
     <input id="jrZ" class="m full" inputmode="decimal" placeholder="Nilai posisi ($), mis. 300" aria-label="Nilai posisi">
     <button type="submit" class="btn pri full">Catat entry</button>
   </form>
   <div class="note r" id="jrMsg"></div><div id="jrList"></div>
   <div class="note">Catatan ini tersimpan di database TradF Web, jadi Claude bisa membacanya saat menganalisa. Tutup posisi di sini dengan harga keluar untuk menghitung PnL.</div>`;
  sec.appendChild(box);
  const fillSetups = () => { let s = []; try { s = JSON.parse(CFG_STR).setups || [] } catch (e) {}
    document.getElementById('jrS').innerHTML = s.map(x => `<option value="${escH(x.id)}">${escH(x.id)} · ${escH(x.side || '')}</option>`).join('') + '<option value="lain">Di luar plan</option>' };
  fillSetups(); setInterval(fillSetups, 60000);
  document.getElementById('jrF').addEventListener('submit', ev => { ev.preventDefault(); addTrade() });
  document.getElementById('jrList').addEventListener('click', ev => { const b = ev.target.closest('button[data-close]'); if (b) closeTrade(b.dataset.close) });
  document.getElementById('jrS').addEventListener('change', e => { try { const s = (JSON.parse(CFG_STR).setups || []).find(x => x.id === e.target.value);
    if (s) { document.getElementById('jrD').value = String(s.side).toUpperCase(); document.getElementById('jrE').value = s.entry; document.getElementById('jrL').value = s.sl } } catch (x) {} });
  journalData();
}
let TRADES = [];
async function journalData() {
  const db = await dbh(), msg = document.getElementById('jrMsg'), st = document.getElementById('jrSt');
  if (!db) { st.textContent = 'tidak tersinkron (buka di claude.ai)'; return }
  const tm = setTimeout(() => { msg.textContent = 'Jurnal belum bisa dimuat. Data mungkin belum terbaru.' }, 10000);
  db.collection('trades').orderBy('at', 'desc').limit(60).onSnapshot(s => { clearTimeout(tm); if (!s.metadata.fromCache) msg.textContent = '';
    TRADES = s.docs.map(d => Object.assign({ _id: d.id }, d.data())); renderJournal() }, e => { clearTimeout(tm); msg.textContent = 'Jurnal tidak bisa dimuat: ' + (e.message || e.code) });
}
async function addTrade() {
  const db = await dbh(), msg = document.getElementById('jrMsg');
  if (!db) { msg.textContent = 'Jurnal hanya tersimpan saat dibuka di claude.ai.'; return }
  const num = id => parseFloat(String(document.getElementById(id).value).replace(/[^0-9.]/g, ''));
  let plan = ''; try { plan = JSON.parse(CFG_STR).updated || '' } catch (e) {}
  const t = { setup: document.getElementById('jrS').value, side: document.getElementById('jrD').value, entry: num('jrE'), sl: num('jrL'), size: num('jrZ'), status: 'open', at: Date.now(),
    day: new Date().toLocaleDateString('en-CA', { timeZone: 'Asia/Makassar' }), plan };
  if (!(t.entry > 0) || !(t.sl > 0) || !(t.size > 0)) { msg.textContent = 'Isi entry, stop loss dan nilai posisi.'; return }
  try { await db.collection('trades').add(t); msg.textContent = ''; ['jrE', 'jrL', 'jrZ'].forEach(i => document.getElementById(i).value = '') }
  catch (e) { msg.textContent = 'Gagal mencatat: ' + (e.message || e.code) }
}
async function closeTrade(id) {
  const db = await dbh(), msg = document.getElementById('jrMsg'), t = TRADES.find(x => x._id === id); if (!db || !t) return;
  const inp = document.getElementById('x_' + id), exit = parseFloat(String(inp.value).replace(/[^0-9.]/g, ''));
  if (!(exit > 0)) { inp.focus(); return }
  const pnl = (exit - t.entry) / t.entry * t.size * (t.side === 'LONG' ? 1 : -1);
  try { await db.collection('trades').doc(id).update({ status: 'closed', exit, pnl: Math.round(pnl * 100) / 100, closedAt: Date.now() }) } catch (e) { msg.textContent = 'Gagal menutup: ' + (e.message || e.code) }
}
function renderJournal() {
  const day = new Date().toLocaleDateString('en-CA', { timeZone: 'Asia/Makassar' }), today = TRADES.filter(t => t.day === day);
  const pnl = today.filter(t => t.status === 'closed').reduce((a, t) => a + (+t.pnl || 0), 0);
  const stop = pnl >= 5 ? ' · TARGET TERCAPAI, berhenti' : pnl <= -5 ? ' · BATAS RUGI, berhenti' : today.length >= 2 ? ' · jatah 2 trade habis' : '';
  document.getElementById('jrDay').innerHTML = `Hari ini: <b>${today.length}/2</b> trade · PnL <b class="${pnl >= 0 ? 'g' : 'r'}">${pnl >= 0 ? '+' : '−'}$${Math.abs(pnl).toFixed(2)}</b>${stop}`;
  document.getElementById('jrList').innerHTML = TRADES.slice(0, 12).map(t => {
    const r = Math.abs(t.entry - t.sl) / t.entry * t.size;
    return `<div class="al"><div class="mx"><span class="side ${t.side === 'LONG' ? 'L' : 'S'}">${t.side === 'LONG' ? 'Long' : 'Short'}</span> <b>${escH(t.setup)}</b> <span class="m">${idf(t.entry)}</span>
      <small>SL ${idf(t.sl)} · posisi $${idf(t.size)} · risiko ±$${r.toFixed(2)} · ${new Date(t.at).toLocaleString('id-ID', { timeZone: 'Asia/Makassar', day: '2-digit', month: 'short', hour: '2-digit', minute: '2-digit', hour12: false })}</small>
      ${t.status === 'closed' ? `<small>Keluar ${idf(t.exit)} · <b class="${t.pnl >= 0 ? 'g' : 'r'}">${t.pnl >= 0 ? '+' : '−'}$${Math.abs(t.pnl).toFixed(2)}</b></small>` : ''}</div>
      ${t.status === 'open' ? `<input id="x_${escH(t._id)}" class="m" inputmode="decimal" placeholder="Harga keluar" style="width:110px" aria-label="Harga keluar"><button class="sbtn" data-close="${escH(t._id)}">Tutup</button>` : ''}</div>`
  }).join('') || '<div class="note">Belum ada trade tercatat.</div>';
}

/* ---------- web-only adjustments ---------- */
document.addEventListener('DOMContentLoaded', () => {
  const css = document.createElement('style');
  css.textContent = '#fastSw{display:none}';
  document.head.appendChild(css);
  const plan = document.querySelector('section[data-tab="plan"]');
  if (plan) { const secs = plan.querySelectorAll('.sec'); const n = secs[1];
    if (n) n.innerHTML = '<div id="sys" hidden></div><h2>Versi web</h2><div class="note" style="margin-top:0">TradF Web memakai data, plan dan alert yang sama dengan APK. Plan &amp; alert yang disimpan di sini masuk ke GitHub dan dimuat APK dalam ±15 menit. Notifikasi push dan pengecekan saat ditutup hanya ada di APK; di web, alert dan setup VALID muncul sebagai pesan di atas layar selama halaman terbuka.</div><div class="note">Hanya membaca data publik Bitget. Tidak bisa membuka/menutup order. Bukan saran keuangan.</div>' }
  const al = document.querySelector('section[data-tab="alert"]');
  if (al) { const secs = al.querySelectorAll('.sec'); if (secs[1]) secs[1].style.display = 'none' }
  const sn = document.querySelector('section[data-tab="setup"] .sec .note');
  if (sn) sn.textContent = 'Di web, kriteria dicek otomatis ±40 detik setelah setiap candle 15m close selama halaman terbuka. Pengecekan saat ditutup dan notifikasi push ada di APK.';
  journalUi();
});
}
