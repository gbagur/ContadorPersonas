/* Panel web del contador de peatones. Sin dependencias salvo ECharts (servido localmente). */
'use strict';

const $ = (s, el = document) => el.querySelector(s);
const $$ = (s, el = document) => Array.from(el.querySelectorAll(s));
const NF = new Intl.NumberFormat('es-AR');
const NF1 = new Intl.NumberFormat('es-AR', { minimumFractionDigits: 1, maximumFractionDigits: 1 });
const PF = new Intl.NumberFormat('es-AR', { style: 'percent', maximumFractionDigits: 0 });
const DOW = ['Lun', 'Mar', 'Mié', 'Jue', 'Vie', 'Sáb', 'Dom'];
const G_SEC = { '5s': 5, '1m': 60, '5m': 300, '10m': 600, '30m': 1800, '1h': 3600, '1d': 86400, '1w': 604800, '1M': 2592000 };
const G_LABEL = { '5s': '5 s', '1m': '1 min', '5m': '5 min', '10m': '10 min', '30m': '30 min', '1h': '1 hora', '1d': '1 día', '1w': '1 semana', '1M': '1 mes' };

const S = {
  cfg: null,
  status: null,
  tab: 'live',
  charts: {},
  lastMsg: 0,
  live: { buckets: [], today: null },
  hist: { preset: '7d', from: null, to: null, g: 'auto', mode: 'lines', total: false, rate: false, cmp: 'none', points: [], gUsed: null, zoomStack: [] },
  pat: { range: '28' },
  data: { page: 0 },
  timers: {},
};

// ---------------------------------------------------------------- utilidades

function cssVar(v) { return getComputedStyle(document.documentElement).getPropertyValue(v).trim(); }
function colors() { return { ab: cssVar('--ab'), ba: cssVar('--ba'), total: cssVar('--total'), fg: cssVar('--fg'), muted: cssVar('--muted'), grid: cssVar('--grid'), card: cssVar('--card'), bg: cssVar('--bg') }; }
function n(v) { return v == null ? '—' : NF.format(v); }
function n1(v) { return v == null ? '—' : NF1.format(v); }
function pad(x) { return String(x).padStart(2, '0'); }
function fmtDate(ms) { const d = new Date(ms); return `${pad(d.getDate())}/${pad(d.getMonth() + 1)}/${d.getFullYear()}`; }
function fmtHM(ms) { const d = new Date(ms); return `${pad(d.getHours())}:${pad(d.getMinutes())}`; }
function fmtHMS(ms) { const d = new Date(ms); return `${fmtHM(ms)}:${pad(d.getSeconds())}`; }
function fmtDateTime(ms) { return `${fmtDate(ms)} ${fmtHM(ms)}`; }
function fmtByG(ms, g) {
  const d = new Date(ms);
  switch (g) {
    case '5s': return fmtHMS(ms);
    case '1m': case '5m': case '10m': case '30m': case '1h': return `${DOW[(d.getDay() + 6) % 7]} ${pad(d.getDate())}/${pad(d.getMonth() + 1)} ${fmtHM(ms)}`;
    case '1d': return `${DOW[(d.getDay() + 6) % 7]} ${fmtDate(ms)}`;
    case '1w': return `Semana del ${fmtDate(ms)}`;
    case '1M': return d.toLocaleDateString('es-AR', { month: 'long', year: 'numeric' });
    default: return fmtDateTime(ms);
  }
}
function toLocalInput(ms) { const d = new Date(ms); return `${d.getFullYear()}-${pad(d.getMonth() + 1)}-${pad(d.getDate())}T${pad(d.getHours())}:${pad(d.getMinutes())}`; }
function startOfDay(ms) { const d = new Date(ms); d.setHours(0, 0, 0, 0); return d.getTime(); }
function fmtDuration(sec) {
  if (sec == null) return '—';
  const d = Math.floor(sec / 86400), h = Math.floor(sec % 86400 / 3600), m = Math.floor(sec % 3600 / 60);
  return d > 0 ? `${d} d ${h} h` : h > 0 ? `${h} h ${m} min` : `${m} min`;
}
function labelAB() { return S.cfg ? S.cfg.labels.ab : 'A→B'; }
function labelBA() { return S.cfg ? S.cfg.labels.ba : 'B→A'; }

async function api(path, params = {}) {
  const u = new URL(path, location.origin);
  for (const [k, v] of Object.entries(params)) if (v != null) u.searchParams.set(k, v);
  const r = await fetch(u, { cache: 'no-store' });
  const j = await r.json().catch(() => ({}));
  if (!r.ok) { const e = new Error(j.error || r.statusText); e.status = r.status; e.body = j; throw e; }
  return j;
}
function csvUrl(from, to, g) {
  const u = new URL('/api/export.csv', location.origin);
  u.searchParams.set('from', from); u.searchParams.set('to', to); u.searchParams.set('g', g);
  return u.toString();
}

function chart(id) {
  let c = S.charts[id];
  if (!c || c.isDisposed()) {
    c = echarts.init(document.getElementById(id), null, { renderer: 'canvas', locale: 'EN' });
    S.charts[id] = c;
  }
  return c;
}
function resizeVisible() { for (const c of Object.values(S.charts)) if (!c.isDisposed() && c.getDom().offsetParent) c.resize(); }
window.addEventListener('resize', () => { clearTimeout(S.timers.rs); S.timers.rs = setTimeout(resizeVisible, 120); });

function base() {
  const c = colors();
  return {
    backgroundColor: 'transparent',
    textStyle: { color: c.fg, fontFamily: 'system-ui, -apple-system, Segoe UI, Roboto, sans-serif' },
    grid: { left: 48, right: 16, top: 34, bottom: 30, containLabel: false },
    legend: { top: 0, textStyle: { color: c.fg }, icon: 'roundRect', itemWidth: 12, itemHeight: 8 },
    tooltip: { trigger: 'axis', backgroundColor: c.card, borderColor: c.grid, textStyle: { color: c.fg }, confine: true },
    toolbox: { right: 4, top: -4, feature: { saveAsImage: { title: 'PNG', name: 'contador', backgroundColor: c.card } }, iconStyle: { borderColor: c.muted } },
  };
}
function yAxis(extra = {}) {
  const c = colors();
  return Object.assign({ type: 'value', minInterval: 1, axisLine: { show: false }, splitLine: { lineStyle: { color: c.grid } }, axisLabel: { color: c.muted } }, extra);
}
function timeAxis(g, extra = {}) {
  const c = colors();
  return Object.assign({
    type: 'time', axisLine: { lineStyle: { color: c.grid } }, splitLine: { show: false },
    axisLabel: {
      color: c.muted, hideOverlap: true,
      formatter: (v) => {
        const d = new Date(v);
        if (g === '1M') return d.toLocaleDateString('es-AR', { month: 'short', year: '2-digit' });
        if (g === '1d' || g === '1w') return `${pad(d.getDate())}/${pad(d.getMonth() + 1)}`;
        if (d.getHours() === 0 && d.getMinutes() === 0 && d.getSeconds() === 0) return `${DOW[(d.getDay() + 6) % 7]} ${pad(d.getDate())}/${pad(d.getMonth() + 1)}`;
        return g === '5s' ? fmtHMS(v) : fmtHM(v);
      },
    },
  }, extra);
}

// ---------------------------------------------------------------- tema

function applyTheme(t) {
  if (t === 'auto') delete document.documentElement.dataset.theme; else document.documentElement.dataset.theme = t;
  try { localStorage.setItem('theme', t); } catch (_) { }
  $('#themeBtn').title = `Tema: ${t === 'auto' ? 'automático' : t === 'dark' ? 'oscuro' : 'claro'}`;
}
$('#themeBtn').addEventListener('click', () => {
  let cur = 'auto';
  try { cur = localStorage.getItem('theme') || 'auto'; } catch (_) { }
  applyTheme(cur === 'auto' ? 'dark' : cur === 'dark' ? 'light' : 'auto');
  for (const c of Object.values(S.charts)) c.dispose();
  S.charts = {};
  renderTab(true);
});
try { applyTheme(localStorage.getItem('theme') || 'auto'); } catch (_) { applyTheme('auto'); }

// ---------------------------------------------------------------- pestañas y URL

$$('.tab').forEach((b) => b.addEventListener('click', () => setTab(b.dataset.tab)));
function setTab(t, fromHash = false) {
  S.tab = t;
  $$('.tab').forEach((b) => b.classList.toggle('active', b.dataset.tab === t));
  $$('.tab-panel').forEach((p) => p.classList.toggle('hidden', p.id !== `tab-${t}`));
  if (!fromHash) writeHash();
  renderTab();
  setTimeout(resizeVisible, 30);
}
function writeHash() {
  const p = new URLSearchParams();
  if (S.tab === 'hist' || S.tab === 'data') {
    const h = S.hist;
    p.set('preset', h.preset);
    if (h.preset === 'custom') { p.set('from', new Date(h.from).toISOString()); p.set('to', new Date(h.to).toISOString()); }
    if (h.g !== 'auto') p.set('g', h.g);
    if (h.mode !== 'lines') p.set('mode', h.mode);
    if (h.total) p.set('total', '1');
    if (h.rate) p.set('rate', '1');
    if (h.cmp !== 'none') p.set('cmp', h.cmp);
  }
  if (S.tab === 'patterns') p.set('range', S.pat.range);
  const q = p.toString();
  history.replaceState(null, '', `#${S.tab}${q ? '?' + q : ''}`);
}
function readHash() {
  const h = location.hash.replace(/^#/, '');
  const [tab, q] = h.split('?');
  const p = new URLSearchParams(q || '');
  const H = S.hist;
  if (p.get('preset')) H.preset = p.get('preset');
  if (H.preset === 'custom' && p.get('from') && p.get('to')) { H.from = Date.parse(p.get('from')); H.to = Date.parse(p.get('to')); }
  if (p.get('g')) H.g = p.get('g');
  if (p.get('mode')) H.mode = p.get('mode');
  H.total = p.get('total') === '1';
  H.rate = p.get('rate') === '1';
  if (p.get('cmp')) H.cmp = p.get('cmp');
  if (p.get('range')) S.pat.range = p.get('range');
  return ['live', 'hist', 'patterns', 'data'].includes(tab) ? tab : 'live';
}

function renderTab(force = false) {
  clearInterval(S.timers.tab);
  if (S.tab === 'live') { loadLive(); S.timers.tab = setInterval(loadToday, 60000); }
  else if (S.tab === 'hist') { syncHistControls(); loadHist(); }
  else if (S.tab === 'patterns') loadPatterns();
  else if (S.tab === 'data') loadData(force);
}

// ---------------------------------------------------------------- estado y tiempo real

function setLabels() {
  $$('.lbl-ab').forEach((e) => (e.textContent = labelAB()));
  $$('.lbl-ba').forEach((e) => (e.textContent = labelBA()));
}

function updateStatus(st) {
  S.status = Object.assign(S.status || {}, st);
  const s = S.status;
  const pill = $('#statusPill');
  const stale = s.lastFrameAgoMs != null && s.lastFrameAgoMs > 15000;
  if (s.counting === false && !s.paused) { pill.className = 'pill pill-off'; pill.textContent = '● Detenido'; }
  else if (s.paused) { pill.className = 'pill pill-pause'; pill.textContent = '● En pausa'; }
  else if (stale) { pill.className = 'pill pill-off'; pill.textContent = '● Sin imagen'; }
  else { pill.className = 'pill pill-on'; pill.textContent = s.quality === 'DEGRADADO' ? '● Contando (degradado)' : '● Contando'; }
  const bits = [];
  if (s.fps != null) bits.push(`${n1(s.fps)} FPS`);
  if (s.night != null) bits.push(s.night ? '🌙 noche' : '☀ día');
  if (s.batteryTempC) bits.push(`${n1(s.batteryTempC)} °C`);
  if (s.battery >= 0) bits.push(`🔋 ${s.battery}%${s.charging ? ' ⚡' : ''}`);
  if (s.throttled) bits.push('carga reducida por temperatura');
  $('#deviceMeta').textContent = bits.join(' · ');
  if (s.todayAB != null && S.tab === 'live') setTodayKpis(s.todayAB, s.todayBA);
  if (s.version) $('#ver').textContent = `v${s.version}`;
  renderDevice();
}

function setAlert(msg) {
  const a = $('#alert');
  if (msg) { a.textContent = msg; a.classList.remove('hidden'); } else a.classList.add('hidden');
}

function connectStream() {
  const es = new EventSource('/api/stream');
  es.addEventListener('hello', (e) => { S.lastMsg = Date.now(); updateStatus(JSON.parse(e.data)); });
  es.addEventListener('status', (e) => { S.lastMsg = Date.now(); updateStatus(JSON.parse(e.data)); });
  es.addEventListener('bucket', (e) => {
    S.lastMsg = Date.now();
    const b = JSON.parse(e.data);
    onBucket(b);
  });
  es.onerror = () => { /* EventSource reintenta solo */ };
  setInterval(() => {
    const ago = Date.now() - S.lastMsg;
    if (S.lastMsg === 0 || ago > 15000) setAlert('⚠ Sin conexión con el contador. Reintentando…');
    else if (S.status && S.status.lastFrameAgoMs > 15000) setAlert('⚠ El contador no está recibiendo imagen de la cámara.');
    else if (S.status && S.status.counting === false && !S.status.paused) setAlert('El contador está detenido: no se están registrando datos.');
    else setAlert(null);
  }, 5000);
}

function onBucket(b) {
  const L = S.live.buckets;
  L.push({ t: b.t, ab: b.ab, ba: b.ba, q: b.q });
  const cut = Date.now() - 15 * 60 * 1000;
  while (L.length && L[0].t < cut) L.shift();
  if (S.tab === 'live') renderLiveChart();
  if (S.tab === 'hist' && S.hist.gUsed === '5s' && S.hist.to >= Date.now() - 30000) {
    clearTimeout(S.timers.hr); S.timers.hr = setTimeout(() => loadHist(true), 500);
  }
}

// ---------------------------------------------------------------- EN VIVO

async function loadLive() {
  try {
    const j = await api('/api/live');
    S.live.buckets = j.recent.map((r) => ({ t: Date.parse(r.t), ab: r.ab, ba: r.ba, q: r.q }));
    S.live.rate = j.rate5m; S.live.ratePrev = j.ratePrev5m;
    S.live.todayStart = Date.parse(j.todayStart);
    updateStatus(j.status);
    setTodayKpis(j.today.ab, j.today.ba);
    renderLiveChart();
    loadToday();
  } catch (e) { console.warn(e); }
}

function trend(now, prev) {
  if (now == null || prev == null) return ['', ''];
  if (now > prev * 1.1 + 0.1) return ['▲', 'up'];
  if (now < prev * 0.9 - 0.1) return ['▼', 'down'];
  return ['=', ''];
}

function setTodayKpis(ab, ba) {
  const tot = ab + ba;
  $('#kAB').textContent = n(ab); $('#kBA').textContent = n(ba); $('#kTotal').textContent = n(tot);
  $('#kABshare').textContent = tot ? PF.format(ab / tot) : '—';
  $('#kBAshare').textContent = tot ? PF.format(ba / tot) : '—';
  const r = S.live.rate || {}, p = S.live.ratePrev || {};
  $('#kABrate').textContent = r.ab != null ? `${n1(r.ab)} pers/min` : 'sin datos recientes';
  $('#kBArate').textContent = r.ba != null ? `${n1(r.ba)} pers/min` : 'sin datos recientes';
  const [ta, ca] = trend(r.ab, p.ab), [tb, cb] = trend(r.ba, p.ba);
  $('#kABtrend').textContent = ta; $('#kABtrend').className = `trend ${ca}`;
  $('#kBAtrend').textContent = tb; $('#kBAtrend').className = `trend ${cb}`;
  $('#kTotalSub').textContent = r.ab != null ? `${n1((r.ab || 0) + (r.ba || 0))} pers/min (últimos 5 min)` : '';
}

function renderLiveChart() {
  const c = colors();
  const now = Date.now();
  const L = S.live.buckets;
  const opt = Object.assign(base(), {
    grid: { left: 44, right: 12, top: 30, bottom: 26 },
    xAxis: timeAxis('5s', { min: now - 15 * 60 * 1000, max: now }),
    yAxis: yAxis({ axisLabel: { color: c.muted, formatter: (v) => Math.abs(v) } }),
    tooltip: Object.assign(base().tooltip, {
      formatter: (ps) => {
        const t = ps[0].value[0];
        return `${fmtHMS(t)}–${fmtHMS(t + 5000)}<br>` + ps.map((p) => `${p.marker}${p.seriesName}: <b>${Math.abs(p.value[1])}</b>`).join('<br>');
      },
    }),
    series: [
      { name: labelAB(), type: 'bar', stack: 'm', barCategoryGap: '10%', color: c.ab, data: L.map((b) => [b.t, b.ab]), large: true },
      { name: labelBA(), type: 'bar', stack: 'm', color: c.ba, data: L.map((b) => [b.t, -b.ba]), large: true },
    ],
  });
  opt.toolbox.show = false;
  chart('chLive').setOption(opt, true);
}

async function loadToday() {
  const now = Date.now();
  const from = startOfDay(now);
  try {
    const j = await api('/api/series', { from: new Date(from).toISOString(), to: new Date(now).toISOString(), g: '10m' });
    const pts = j.points.map((p) => ({ t: Date.parse(p.t), ab: p.ab, ba: p.ba }));
    const c = colors();
    let ca = 0, cb = 0;
    const cum = pts.map((p) => { ca += p.ab || 0; cb += p.ba || 0; return [p.t, ca, cb, p.ab == null]; });
    const end = from + 86400000;
    const o1 = Object.assign(base(), {
      xAxis: timeAxis('10m', { min: from, max: end }),
      yAxis: yAxis(),
      series: [
        { name: labelAB(), type: 'line', step: 'end', showSymbol: false, color: c.ab, areaStyle: { opacity: 0.08 }, data: cum.map((x) => [x[0], x[1]]) },
        { name: labelBA(), type: 'line', step: 'end', showSymbol: false, color: c.ba, areaStyle: { opacity: 0.08 }, data: cum.map((x) => [x[0], x[2]]) },
      ],
    });
    chart('chCum').setOption(o1, true);
    const o2 = Object.assign(base(), {
      xAxis: timeAxis('10m', { min: from, max: end }),
      yAxis: yAxis(),
      tooltip: Object.assign(base().tooltip, { formatter: (ps) => `${fmtHM(ps[0].value[0])}–${fmtHM(ps[0].value[0] + 600000)}<br>` + ps.map((p) => `${p.marker}${p.seriesName}: <b>${p.value[1] == null ? 'sin datos' : p.value[1]}</b>`).join('<br>') }),
      series: [
        { name: labelAB(), type: 'bar', color: c.ab, barGap: '0%', data: pts.map((p) => [p.t, p.ab]) },
        { name: labelBA(), type: 'bar', color: c.ba, data: pts.map((p) => [p.t, p.ba]) },
      ],
    });
    chart('chToday').setOption(o2, true);
  } catch (e) { console.warn(e); }
}

function renderDevice() {
  const s = S.status; if (!s) return;
  const thermal = ['normal', 'leve', 'moderado', 'severo', 'crítico', 'emergencia', 'apagado'][s.thermalStatus] || '—';
  const items = [
    ['Estado', s.counting ? 'Contando' : s.paused ? 'En pausa' : 'Detenido'],
    ['En marcha desde', s.startedAt ? fmtDateTime(Date.parse(s.startedAt)) : '—'],
    ['Tiempo en marcha', s.uptimeSec != null ? fmtDuration(s.uptimeSec) : '—'],
    ['Cuadros por segundo', n1(s.fps)],
    ['Inferencia', s.inferenceMs != null ? `${s.inferenceMs} ms (${s.backend || '—'}, ${s.inputSize || '—'} px)` : '—'],
    ['Modo', s.night ? 'Noche' : 'Día'],
    ['Temperatura batería', s.batteryTempC ? `${n1(s.batteryTempC)} °C` : '—'],
    ['Estado térmico', thermal + (s.throttled ? ' (carga reducida)' : '')],
    ['Batería', s.battery >= 0 ? `${s.battery}%${s.charging ? ' · cargando' : ' · SIN CARGADOR'}` : '—'],
    ['Calidad', s.quality || '—'],
    ['Último bloque', s.lastBucket ? fmtHMS(Date.parse(s.lastBucket)) : '—'],
    ['Navegadores conectados', s.clients != null ? s.clients : '—'],
  ];
  $('#deviceGrid').innerHTML = items.map(([k, v]) => `<div><span>${k}</span>${v}</div>`).join('');
}

// ---------------------------------------------------------------- HISTÓRICO

function presetRange(p) {
  const now = Date.now();
  const d0 = startOfDay(now);
  switch (p) {
    case '1h': return [now - 3600e3, now];
    case 'today': return [d0, now];
    case 'yesterday': { const y = new Date(d0); y.setDate(y.getDate() - 1); return [y.getTime(), d0]; }
    case '7d': return [now - 7 * 86400e3, now];
    case '30d': return [now - 30 * 86400e3, now];
    case 'month': { const m = new Date(d0); m.setDate(1); return [m.getTime(), now]; }
    default: return [S.hist.from || now - 7 * 86400e3, S.hist.to || now];
  }
}

function syncHistControls() {
  const H = S.hist;
  if (H.preset !== 'custom') [H.from, H.to] = presetRange(H.preset);
  $('#hPreset').value = H.preset;
  $('#hFrom').value = toLocalInput(H.from);
  $('#hTo').value = toLocalInput(H.to);
  $('#hG').value = H.g;
  $$('input[name="hMode"]').forEach((r) => (r.checked = r.value === H.mode));
  $('#hTotal').checked = H.total;
  $('#hRate').checked = H.rate;
  $('#hCmp').value = H.cmp;
  // Granularidades finas solo dentro de la retención (RF-61b).
  const oldest = S.cfg && S.cfg.oldestFine ? Date.parse(S.cfg.oldestFine) : null;
  const fineOk = oldest != null && H.from >= oldest - 600e3;
  $$('#hG option').forEach((o) => {
    if (['5s', '1m', '5m'].includes(o.value)) {
      o.disabled = !fineOk;
      o.textContent = G_LABEL[o.value] + (fineOk ? '' : ' (no disponible)');
    }
  });
  const nt = $('#hNotice');
  if (!fineOk && S.cfg) {
    nt.textContent = `El detalle fino (5 s, 1 min, 5 min) solo está disponible para los últimos ${S.cfg.retentionDays} días` + (oldest ? ` (desde ${fmtDateTime(oldest)})` : '') + '. Para rangos anteriores se usa el histórico de 10 min.';
    nt.classList.remove('hidden');
  } else nt.classList.add('hidden');
}

function bindHistControls() {
  $('#hPreset').addEventListener('change', (e) => { S.hist.preset = e.target.value; S.hist.zoomStack = []; histChanged(); });
  const custom = () => {
    const f = Date.parse($('#hFrom').value), t = Date.parse($('#hTo').value);
    if (isFinite(f) && isFinite(t) && t > f) { S.hist.preset = 'custom'; S.hist.from = f; S.hist.to = t; S.hist.zoomStack = []; histChanged(); }
  };
  $('#hFrom').addEventListener('change', custom);
  $('#hTo').addEventListener('change', custom);
  $('#hPrev').addEventListener('click', () => shiftRange(-1));
  $('#hNext').addEventListener('click', () => shiftRange(1));
  $('#hG').addEventListener('change', (e) => { S.hist.g = e.target.value; histChanged(); });
  $$('input[name="hMode"]').forEach((r) => r.addEventListener('change', () => { S.hist.mode = r.value; writeHash(); renderHist(); }));
  $('#hTotal').addEventListener('change', (e) => { S.hist.total = e.target.checked; writeHash(); renderHist(); });
  $('#hRate').addEventListener('change', (e) => { S.hist.rate = e.target.checked; writeHash(); renderHist(); });
  $('#hCmp').addEventListener('change', (e) => { S.hist.cmp = e.target.value; histChanged(); });
}

function shiftRange(dir) {
  const H = S.hist;
  let f = new Date(H.from), t = new Date(H.to);
  if (H.preset === 'month') { f.setMonth(f.getMonth() + dir); t = new Date(f); t.setMonth(t.getMonth() + 1); }
  else if (H.preset === 'today' || H.preset === 'yesterday') { f.setDate(f.getDate() + dir); t = new Date(f); t.setDate(t.getDate() + 1); }
  else { const span = H.to - H.from; f = new Date(H.from + dir * span); t = new Date(H.to + dir * span); }
  H.preset = 'custom'; H.from = f.getTime(); H.to = Math.min(t.getTime(), Date.now() + 86400e3 * 400);
  H.zoomStack = [];
  histChanged();
}

function histChanged() { syncHistControls(); writeHash(); loadHist(); }

async function loadHist(silent = false) {
  const H = S.hist;
  if (H.preset !== 'custom') [H.from, H.to] = presetRange(H.preset);
  const params = { from: new Date(H.from).toISOString(), to: new Date(H.to).toISOString(), g: H.g };
  try {
    const [ser, sum] = await Promise.all([api('/api/series', params), api('/api/summary', params)]);
    H.gUsed = ser.g;
    H.points = ser.points.map((p) => ({ t: Date.parse(p.t), ab: p.ab, ba: p.ba, cov: p.cov }));
    $('#hGinfo').textContent = ser.auto ? `(auto: ${G_LABEL[ser.g]})` : '';
    H.cmpPoints = null;
    if (H.cmp !== 'none') {
      const shift = H.cmp === 'week' ? 7 * 86400e3 : H.to - H.from;
      try {
        const c = await api('/api/series', { from: new Date(H.from - shift).toISOString(), to: new Date(H.to - shift).toISOString(), g: ser.g });
        H.cmpPoints = c.points.map((p) => ({ t: Date.parse(p.t) + shift, ab: p.ab, ba: p.ba, cov: p.cov }));
        H.cmpLabel = H.cmp === 'week' ? 'semana anterior' : 'período anterior';
      } catch (_) { H.cmpPoints = null; }
    }
    renderSummary(sum);
    renderHist();
    $('#hCsv').href = csvUrl(params.from, params.to, ser.g);
    const fineOk = !$('#hG option[value="5s"]').disabled;
    $('#hCsvRaw').href = csvUrl(params.from, params.to, '5s');
    $('#hCsvRaw').classList.toggle('disabled', !fineOk || (H.to - H.from) > 7 * 86400e3);
  } catch (e) {
    if (e.status === 422) { H.g = 'auto'; syncHistControls(); writeHash(); return loadHist(); }
    if (!silent) { const nt = $('#hNotice'); nt.textContent = `Error: ${e.message}`; nt.classList.remove('hidden'); }
  }
  clearInterval(S.timers.hist);
  if (S.tab === 'hist' && H.to >= Date.now() - 60000) {
    S.timers.hist = setInterval(() => { if (H.preset !== 'custom') loadHist(true); }, H.gUsed === '5s' ? 5000 : 60000);
  }
}

function renderSummary(s) {
  const peak = (p) => (p ? `${n(p.value)} · ${fmtByG(Date.parse(p.t), s.g)}` : '—');
  const cells = [
    ['ab', `Total ${labelAB()}`, n(s.total.ab), s.share.ab != null ? PF.format(s.share.ab) + ' del total' : ''],
    ['ba', `Total ${labelBA()}`, n(s.total.ba), s.share.ba != null ? PF.format(s.share.ba) + ' del total' : ''],
    ['', 'Total', n(s.total.all), `${n(s.intervalsWithData)} de ${n(s.intervals)} intervalos con datos`],
    ['ab', `Tasa media ${labelAB()}`, s.ratePerMin.ab != null ? n1(s.ratePerMin.ab) : '—', s.ratePerHour.ab != null ? `${n(Math.round(s.ratePerHour.ab))} pers/h · pers/min` : 'pers/min'],
    ['ba', `Tasa media ${labelBA()}`, s.ratePerMin.ba != null ? n1(s.ratePerMin.ba) : '—', s.ratePerHour.ba != null ? `${n(Math.round(s.ratePerHour.ba))} pers/h · pers/min` : 'pers/min'],
    ['ab', `Pico ${labelAB()} (${G_LABEL[s.g]})`, s.peak.ab ? n(s.peak.ab.value) : '—', s.peak.ab ? fmtByG(Date.parse(s.peak.ab.t), s.g) : ''],
    ['ba', `Pico ${labelBA()} (${G_LABEL[s.g]})`, s.peak.ba ? n(s.peak.ba.value) : '—', s.peak.ba ? fmtByG(Date.parse(s.peak.ba.t), s.g) : ''],
    ['', 'Hora pico (total)', s.peakHour ? fmtHM(Date.parse(s.peakHour.t)) : '—', s.peakHour ? `${n(s.peakHour.value)} personas · ${fmtDate(Date.parse(s.peakHour.t))}` : ''],
    ['', 'Cobertura', PF.format(s.coverage), `${fmtDuration(s.coveredSeconds)} con datos`],
  ];
  $('#summary').innerHTML = cells.map(([cls, k, v, sub]) => `<div class="sum ${cls}"><div class="k">${k}</div><div class="v">${v}</div><div class="s">${sub}</div></div>`).join('');
}

/** Rangos sin datos → zonas sombreadas (RF-63). */
function gapAreas(points, gSec) {
  const areas = [];
  let start = null;
  for (let i = 0; i < points.length; i++) {
    const p = points[i];
    if (p.ab == null) { if (start == null) start = p.t; }
    else if (start != null) { areas.push([{ xAxis: start }, { xAxis: p.t }]); start = null; }
  }
  if (start != null && points.length) areas.push([{ xAxis: start }, { xAxis: points[points.length - 1].t + gSec * 1000 }]);
  return areas;
}

function valueOf(p, key, H, gSec) {
  const v = p[key];
  if (v == null) return null;
  if (!H.rate) return v;
  const minutes = (p.cov || 0) * gSec / 60;
  return minutes > 0 ? Math.round(v / minutes * 100) / 100 : null;
}

function renderHist() {
  const H = S.hist;
  const c = colors();
  const g = H.gUsed || '1h';
  const gSec = G_SEC[g];
  const pts = H.points;
  const ab = pts.map((p) => [p.t, valueOf(p, 'ab', H, gSec)]);
  const ba = pts.map((p) => [p.t, valueOf(p, 'ba', H, gSec)]);
  const tot = pts.map((p) => [p.t, p.ab == null ? null : valueOf({ ab: p.ab + p.ba, cov: p.cov }, 'ab', H, gSec)]);
  const many = pts.length > 300;
  const gaps = gapAreas(pts, gSec);
  const unit = H.rate ? ' pers/min' : '';
  const tip = Object.assign(base().tooltip, {
    formatter: (ps) => {
      const t = ps[0].value[0];
      const p = pts.find((x) => x.t === t);
      let s = `<b>${fmtByG(t, g)}</b><br>`;
      for (const q of ps) {
        const v = q.value[1];
        s += `${q.marker}${q.seriesName}: <b>${v == null ? 'sin datos' : (H.rate ? n1(Math.abs(v)) : n(Math.abs(v)))}${v == null ? '' : unit}</b><br>`;
      }
      if (p) s += `<span style="color:${c.muted}">Cobertura: ${PF.format(p.cov)}${p.cov > 0 && p.cov < 1 ? ' (parcial)' : ''}</span>`;
      return s;
    },
  });
  const zoom = [
    { type: 'inside', xAxisIndex: 0, filterMode: 'none' },
    { type: 'slider', xAxisIndex: 0, height: 18, bottom: 4, filterMode: 'none', borderColor: c.grid, textStyle: { color: c.muted }, labelFormatter: (v) => fmtByG(v, g) },
  ];
  const gapSeries = { name: '_gaps', type: 'line', data: [], markArea: { silent: true, itemStyle: { color: c.muted, opacity: 0.12 }, data: gaps }, tooltip: { show: false } };
  let series;
  if (H.mode === 'mirror') {
    series = [
      { name: labelAB(), type: 'bar', stack: 'm', color: c.ab, large: many, data: ab },
      { name: labelBA(), type: 'bar', stack: 'm', color: c.ba, large: many, data: ba.map(([t, v]) => [t, v == null ? null : -v]) },
    ];
  } else if (H.mode === 'stack') {
    series = [
      { name: labelAB(), type: 'bar', stack: 's', color: c.ab, large: many, data: ab },
      { name: labelBA(), type: 'bar', stack: 's', color: c.ba, large: many, data: ba },
    ];
  } else {
    const line = (name, col, data) => ({ name, type: 'line', color: col, data, showSymbol: pts.length < 60, symbolSize: 5, connectNulls: false, sampling: 'lttb', lineStyle: { width: 2 }, areaStyle: { opacity: 0.07 } });
    series = [line(labelAB(), c.ab, ab), line(labelBA(), c.ba, ba)];
  }
  if (H.total) series.push({ name: 'Total', type: 'line', color: c.total, data: tot, showSymbol: false, connectNulls: false, lineStyle: { width: 1.5, type: 'dashed' } });
  if (H.cmpPoints && H.mode === 'lines') {
    const cab = H.cmpPoints.map((p) => [p.t, valueOf(p, 'ab', H, gSec)]);
    const cba = H.cmpPoints.map((p) => [p.t, valueOf(p, 'ba', H, gSec)]);
    series.push({ name: `${labelAB()} (${H.cmpLabel})`, type: 'line', color: c.ab, data: cab, showSymbol: false, lineStyle: { width: 1, type: 'dotted' }, connectNulls: false });
    series.push({ name: `${labelBA()} (${H.cmpLabel})`, type: 'line', color: c.ba, data: cba, showSymbol: false, lineStyle: { width: 1, type: 'dotted' }, connectNulls: false });
  }
  series.push(gapSeries);
  const main = chart('chMain');
  main.setOption(Object.assign(base(), {
    grid: { left: 52, right: 16, top: 36, bottom: 54 },
    legend: Object.assign(base().legend, { data: series.filter((s) => s.name !== '_gaps').map((s) => s.name) }),
    tooltip: tip,
    xAxis: timeAxis(g, { min: H.from, max: H.to }),
    yAxis: yAxis({ minInterval: H.rate ? 0 : 1, axisLabel: { color: c.muted, formatter: (v) => (H.rate ? n1(Math.abs(v)) : n(Math.abs(v))) } }),
    dataZoom: zoom,
    series,
  }), true);
  bindZoom(main);

  // Small multiples con la misma escala Y (RF-74).
  const maxV = Math.max(1, ...ab.map((x) => x[1] || 0), ...ba.map((x) => x[1] || 0));
  const small = (id, name, col, data) => {
    chart(id).setOption(Object.assign(base(), {
      grid: { left: 46, right: 12, top: 18, bottom: 26 },
      legend: { show: false },
      tooltip: tip,
      xAxis: timeAxis(g, { min: H.from, max: H.to }),
      yAxis: yAxis({ max: Math.ceil(maxV * 1.05), minInterval: H.rate ? 0 : 1 }),
      series: [
        { name, type: pts.length > 150 ? 'line' : 'bar', color: col, data, showSymbol: false, connectNulls: false, areaStyle: { opacity: 0.15 }, large: many, sampling: 'lttb' },
        Object.assign({}, gapSeries),
      ],
    }), true);
  };
  small('chAB', labelAB(), c.ab, ab);
  small('chBA', labelBA(), c.ba, ba);

  // Flujo neto (RF-75).
  const net = pts.map((p) => [p.t, p.ab == null ? null : valueOf({ ab: p.ab - p.ba, cov: p.cov }, 'ab', H, gSec)]);
  chart('chNet').setOption(Object.assign(base(), {
    grid: { left: 46, right: 12, top: 18, bottom: 26 },
    legend: { show: false },
    tooltip: Object.assign(base().tooltip, { formatter: (ps) => { const v = ps[0].value[1]; return `<b>${fmtByG(ps[0].value[0], g)}</b><br>Neto: <b>${v == null ? 'sin datos' : (v > 0 ? '+' : '') + (H.rate ? n1(v) : n(v))}</b> ${v > 0 ? '(predomina ' + labelAB() + ')' : v < 0 ? '(predomina ' + labelBA() + ')' : ''}`; } }),
    xAxis: timeAxis(g, { min: H.from, max: H.to }),
    yAxis: yAxis({ minInterval: H.rate ? 0 : 1 }),
    series: [{
      name: 'Neto', type: 'bar', large: many, data: net,
      itemStyle: { color: (p) => (p.value[1] >= 0 ? c.ab : c.ba) },
    }, Object.assign({}, gapSeries)],
  }), true);

  if (S.tab === 'data') renderDataTable();
}

/** Zoom: al acercarse se piden datos más finos (RF-76); doble clic vuelve al rango anterior. */
function bindZoom(ch) {
  ch.off('datazoom');
  ch.on('datazoom', () => {
    clearTimeout(S.timers.zoom);
    S.timers.zoom = setTimeout(() => {
      const H = S.hist;
      const dz = ch.getOption().dataZoom[0];
      const span = H.to - H.from;
      const f = H.from + span * (dz.start / 100);
      const t = H.from + span * (dz.end / 100);
      if (H.g === 'auto' && t - f < span * 0.5 && t - f > 60e3) {
        H.zoomStack.push([H.preset, H.from, H.to]);
        H.preset = 'custom'; H.from = Math.round(f); H.to = Math.round(t);
        syncHistControls(); writeHash(); loadHist();
      }
    }, 700);
  });
  ch.getZr().off('dblclick');
  ch.getZr().on('dblclick', () => {
    const H = S.hist;
    const prev = H.zoomStack.pop();
    if (prev) { [H.preset, H.from, H.to] = prev; syncHistControls(); writeHash(); loadHist(); }
    else ch.dispatchAction({ type: 'dataZoom', start: 0, end: 100 });
  });
}

// ---------------------------------------------------------------- PATRONES

function patRange() {
  const now = Date.now();
  if (S.pat.range === 'all') {
    const o = S.cfg && S.cfg.oldestHistory ? Date.parse(S.cfg.oldestHistory) : now - 365 * 86400e3;
    return [startOfDay(o), now];
  }
  return [startOfDay(now - (parseInt(S.pat.range, 10) - 1) * 86400e3), now];
}

async function loadPatterns() {
  $('#pRange').value = S.pat.range;
  const [f, t] = patRange();
  const params = { from: new Date(f).toISOString(), to: new Date(t).toISOString() };
  try {
    const [hourly, heat, week, days] = await Promise.all([
      api('/api/profile/hourly', params), api('/api/heatmap', params), api('/api/weekdays', params), api('/api/days', params),
    ]);
    $('#pInfo').textContent = `${heat.days} días con datos entre ${fmtDate(f)} y ${fmtDate(t)}`;
    renderHourly(hourly);
    renderHeat(heat);
    renderWeek(week);
    S.pat.days = days.days;
    renderDays();
  } catch (e) { $('#pInfo').textContent = `Error: ${e.message}`; }
}

function renderHourly(j) {
  const c = colors();
  const hours = j.hours.map((h) => `${pad(h.hour)} h`);
  chart('chHourly').setOption(Object.assign(base(), {
    xAxis: { type: 'category', data: hours, axisLabel: { color: c.muted }, axisLine: { lineStyle: { color: c.grid } } },
    yAxis: yAxis({ minInterval: 0 }),
    tooltip: Object.assign(base().tooltip, { formatter: (ps) => `<b>${ps[0].axisValue}–${pad((parseInt(ps[0].axisValue, 10) + 1) % 24)} h</b><br>` + ps.map((p) => `${p.marker}${p.seriesName}: <b>${p.value == null ? 'sin datos' : n1(p.value)}</b> pers/h (promedio)`).join('<br>') + `<br><span style="color:${c.muted}">${j.hours[ps[0].dataIndex].samples} días con datos</span>` }),
    series: [
      { name: labelAB(), type: 'bar', color: c.ab, data: j.hours.map((h) => h.ab) },
      { name: labelBA(), type: 'bar', color: c.ba, data: j.hours.map((h) => h.ba) },
    ],
  }), true);
}

function renderHeat(j) {
  const c = colors();
  const nt = $('#hmNotice');
  if (j.days < 7) { nt.textContent = `El mapa de calor necesita al menos 7 días de datos para ser representativo (hay ${j.days}).`; nt.classList.remove('hidden'); }
  else nt.classList.add('hidden');
  const hours = Array.from({ length: 24 }, (_, i) => pad(i));
  const one = (id, m, col, name) => {
    const data = [];
    let max = 1;
    m.forEach((row, d) => row.forEach((v, h) => { if (v != null) { data.push([h, d, Math.round(v * 10) / 10]); max = Math.max(max, v); } }));
    chart(id).setOption(Object.assign(base(), {
      grid: { left: 44, right: 12, top: 10, bottom: 60 },
      legend: { show: false },
      tooltip: { trigger: 'item', backgroundColor: c.card, borderColor: c.grid, textStyle: { color: c.fg }, formatter: (p) => `${DOW[p.value[1]]} ${hours[p.value[0]]}–${pad((p.value[0] + 1) % 24)} h<br>${name}: <b>${n1(p.value[2])}</b> pers/h (promedio)` },
      xAxis: { type: 'category', data: hours, axisLabel: { color: c.muted }, splitArea: { show: false }, axisLine: { show: false } },
      yAxis: { type: 'category', data: DOW, inverse: true, axisLabel: { color: c.muted }, axisLine: { show: false } },
      visualMap: { min: 0, max: Math.ceil(max), calculable: true, orient: 'horizontal', left: 'center', bottom: 4, itemHeight: 120, itemWidth: 10, textStyle: { color: c.muted }, inRange: { color: [c.bg, col] } },
      series: [{ type: 'heatmap', data, itemStyle: { borderColor: c.card, borderWidth: 1 }, emphasis: { itemStyle: { borderColor: c.fg } } }],
    }), true);
  };
  one('chHeatAB', j.ab, c.ab, labelAB());
  one('chHeatBA', j.ba, c.ba, labelBA());
}

function renderWeek(j) {
  const c = colors();
  chart('chWeek').setOption(Object.assign(base(), {
    xAxis: { type: 'category', data: DOW, axisLabel: { color: c.muted }, axisLine: { lineStyle: { color: c.grid } } },
    yAxis: yAxis({ minInterval: 0 }),
    tooltip: Object.assign(base().tooltip, { formatter: (ps) => `<b>${ps[0].axisValue}</b> (${j.weekdays[ps[0].dataIndex].days} días)<br>` + ps.map((p) => `${p.marker}${p.seriesName}: <b>${p.value == null ? 'sin datos' : n(Math.round(p.value))}</b> por día`).join('<br>') }),
    series: [
      { name: labelAB(), type: 'bar', color: c.ab, data: j.weekdays.map((w) => w.ab) },
      { name: labelBA(), type: 'bar', color: c.ba, data: j.weekdays.map((w) => w.ba) },
    ],
  }), true);
}

const daySort = { key: 'date', dir: -1 };
function renderDays() {
  const rows = (S.pat.days || []).slice();
  const k = daySort.key;
  rows.sort((a, b) => ((a[k] ?? -1) > (b[k] ?? -1) ? 1 : (a[k] ?? -1) < (b[k] ?? -1) ? -1 : 0) * daySort.dir);
  const cols = [['date', 'Fecha'], ['ab', labelAB()], ['ba', labelBA()], ['total', 'Total'], ['peakHour', 'Hora pico'], ['coverage', 'Cobertura']];
  const arrow = (key) => (daySort.key === key ? (daySort.dir > 0 ? ' ▲' : ' ▼') : '');
  const head = `<thead><tr>${cols.map(([key, l]) => `<th data-k="${key}">${l}${arrow(key)}</th>`).join('')}</tr></thead>`;
  const body = rows.map((d) => {
    const dt = new Date(d.date + 'T12:00:00');
    return `<tr><td>${DOW[(dt.getDay() + 6) % 7]} ${fmtDate(dt.getTime())}</td><td class="ab">${n(d.ab)}</td><td class="ba">${n(d.ba)}</td><td><b>${n(d.total)}</b></td>` +
      `<td>${d.peakHour == null ? '—' : `${pad(d.peakHour)}–${pad((d.peakHour + 1) % 24)} h (${n(d.peakHourTotal)})`}</td><td>${PF.format(d.coverage)}</td></tr>`;
  }).join('');
  $('#daysTable').innerHTML = head + `<tbody>${body || '<tr><td colspan="6" class="muted">Sin datos</td></tr>'}</tbody>`;
  $$('#daysTable th').forEach((th) => th.addEventListener('click', () => {
    const key = th.dataset.k;
    if (daySort.key === key) daySort.dir *= -1; else { daySort.key = key; daySort.dir = key === 'date' ? -1 : -1; }
    renderDays();
  }));
}

// ---------------------------------------------------------------- DATOS

async function loadData(force) {
  if (!S.hist.points.length || force) { syncHistControls(); await loadHist(true); }
  renderDataTable();
  const now = new Date().toISOString();
  const oh = S.cfg && S.cfg.oldestHistory ? S.cfg.oldestHistory : new Date(Date.now() - 86400e3).toISOString();
  $('#dlHist10').href = csvUrl(oh, now, '10m');
  $('#dlHour').href = csvUrl(oh, now, '1h');
  $('#dlDay').href = csvUrl(oh, now, '1d');
  if (S.cfg && S.cfg.oldestFine) { $('#dlRaw').href = csvUrl(S.cfg.oldestFine, now, '5s'); $('#dlRaw').classList.remove('disabled'); }
  else $('#dlRaw').classList.add('disabled');
  $('#retInfo').textContent = S.cfg ? `${S.cfg.retentionDays} días` : '';
  try {
    const ev = await api('/api/events', { from: new Date(Date.now() - 7 * 86400e3).toISOString(), to: now });
    $('#eventsTable').innerHTML = '<thead><tr><th>Fecha y hora</th><th>Evento</th><th>Detalle</th></tr></thead><tbody>' +
      (ev.events.map((e) => `<tr><td>${fmtDateTime(Date.parse(e.t))}:${pad(new Date(Date.parse(e.t)).getSeconds())}</td><td style="text-align:left">${e.type}</td><td style="text-align:left">${e.detail || ''}</td></tr>`).join('') || '<tr><td colspan="3" class="muted">Sin eventos</td></tr>') + '</tbody>';
  } catch (_) { }
}

const PAGE = 50;
function renderDataTable() {
  const H = S.hist;
  const pts = H.points.slice().reverse();
  const pages = Math.max(1, Math.ceil(pts.length / PAGE));
  S.data.page = Math.min(S.data.page, pages - 1);
  const slice = pts.slice(S.data.page * PAGE, (S.data.page + 1) * PAGE);
  $('#dInfo').textContent = `${fmtDateTime(H.from)} → ${fmtDateTime(H.to)} · ${G_LABEL[H.gUsed] || ''} · ${n(pts.length)} intervalos`;
  $('#dataTable').innerHTML = `<thead><tr><th>Intervalo</th><th>${labelAB()}</th><th>${labelBA()}</th><th>Total</th><th>Cobertura</th></tr></thead><tbody>` +
    slice.map((p) => `<tr><td>${fmtByG(p.t, H.gUsed)}</td><td class="ab">${p.ab == null ? '—' : n(p.ab)}</td><td class="ba">${p.ba == null ? '—' : n(p.ba)}</td><td>${p.ab == null ? '—' : `<b>${n(p.ab + p.ba)}</b>`}</td><td>${PF.format(p.cov)}</td></tr>`).join('') + '</tbody>';
  $('#dPage').textContent = `Página ${S.data.page + 1} de ${pages}`;
}
$('#dPrev').addEventListener('click', () => { if (S.data.page > 0) { S.data.page--; renderDataTable(); } });
$('#dNext').addEventListener('click', () => { S.data.page++; renderDataTable(); });
$('#pRange').addEventListener('change', (e) => { S.pat.range = e.target.value; writeHash(); loadPatterns(); });

// ---------------------------------------------------------------- inicio

async function init() {
  bindHistControls();
  try {
    S.cfg = await api('/api/config');
  } catch (e) {
    setAlert('No se pudo leer la configuración del contador.');
  }
  setLabels();
  const tab = readHash();
  connectStream();
  setTab(tab, true);
  // Navegar a otro #enlace (marcador, atrás/adelante) actualiza la vista sin recargar.
  window.addEventListener('hashchange', () => { const t = readHash(); setTab(t, true); });
  // La configuración (nombres, retención) puede cambiar desde la app: se relee cada 5 min.
  setInterval(async () => { try { S.cfg = await api('/api/config'); setLabels(); } catch (_) { } }, 300000);
}
init();
