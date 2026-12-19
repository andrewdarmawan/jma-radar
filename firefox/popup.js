// Toolbar popup: radar for the selected place, the next hours of forecast, and saved places.
// Adapted from the web app (../index.html); places and caches live in browser.storage.local so the
// background script can read the selected place for the toolbar badge.
/* global L, OM, APP_URL, REG, regionOf, RV_PERM, getJson, jmaFrames, rvFrames, rainKey */
(async () => {
const PAST = 6;            // frames of history (6 x 5 min = 30 min)
const STEP_MS = 450;       // animation speed
const HOURS = 24;          // forecast columns
const $ = id => document.getElementById(id);
const esc = s => String(s).replace(/[&<>"']/g, c => ({ '&': '&amp;', '<': '&lt;', '>': '&gt;', '"': '&quot;', "'": '&#39;' }[c]));
const msg = t => { $('msg').textContent = t; $('msg').style.display = t ? 'block' : 'none'; };
const S = browser.storage.local;
const store = (k, v) => S.set({ [k]: v }).catch(() => {});

const st = await S.get(['places', 'here', 'pos', 'fc', 'rain', 'region', 'regHere']);

// ---------- places ----------
// places: saved [{name, lat, lon}]. here: the selected place {name, lat, lon, gps?}.
let places = st.places || [];
let here = st.here || null;
// Until a place is chosen or a location fix arrives, `here` is a placeholder (def: true) and every open tries
// to locate (the first open's macOS location prompt can close the popup before the fix lands).
const firstRun = (!here && !st.pos) || !!(here && here.def);
if (!here) {
  const p = st.pos;
  here = p ? { name: 'Current location', lat: p[0], lon: p[1], gps: true } : { ...REG.jp.home, def: true };
  store('here', here); // the badge follows the selected place
}
// region: 'jp' or 'au', which data sources to use. A place inside either country picks it; the 🇯🇵/🇦🇺 chip toggles.
let region = regionOf(here) || (REG[st.region] ? st.region : 'jp');
const regHere = st.regHere || {}; // the last place used in each region, so the toggle can go back to it
const same = (a, b) => Math.abs(a.lat - b.lat) < 1e-4 && Math.abs(a.lon - b.lon) < 1e-4;
const savedIdx = () => here.gps ? -1 : places.findIndex(p => same(p, here));

// Map, legend and zoom per region. JMA nowcast tiles exist only at even zoom levels, so in Japan zoom snaps to even numbers.
const VIEW = {
  jp: { base: 'https://cyberjapandata.gsi.go.jp/xyz/pale/{z}/{x}/{y}.png', baseAttr: '地理院タイル', snap: 2, maxZoom: 12,
    legend: [['80', '#b40068'], ['50', '#ff2800'], ['30', '#ff9900'], ['20', '#faf500'], ['10', '#0041ff'], ['5', '#218cff'], ['1', '#a0d2ff']] },
  au: { base: 'https://{s}.basemaps.cartocdn.com/light_all/{z}/{x}/{y}.png',
    baseAttr: '© <a href="https://www.openstreetmap.org/copyright">OpenStreetMap</a> © <a href="https://carto.com/attributions">CARTO</a>',
    snap: 1, maxZoom: 10,
    // RainViewer "Universal Blue" (its only free colour scheme), labelled in approximate mm/h.
    legend: [['100', '#ffaaff'], ['50', '#c10000'], ['25', '#ff4400'], ['10', '#ffaa00'], ['5', '#ffee00'], ['3', '#005588'], ['0.6', '#00a3e0'], ['0.3', '#88ddee']] }
};
const map = L.map('map', { zoomControl: false, zoomSnap: VIEW[region].snap, zoomDelta: VIEW[region].snap, minZoom: 4,
  maxZoom: VIEW[region].maxZoom, attributionControl: true }).setView([here.lat, here.lon], 8);
map.attributionControl.setPrefix(false);
// Links in the attribution open in a new tab (the popup can't navigate).
map.attributionControl.getContainer().addEventListener('click', e => {
  const a = e.target.closest('a'); if (!a) return;
  e.preventDefault(); browser.tabs.create({ url: a.href }); window.close();
});
let baseLayer = null;
function applyRegion() {
  const R = VIEW[region];
  if (baseLayer) map.removeLayer(baseLayer);
  baseLayer = L.tileLayer(R.base, { maxZoom: 12, maxNativeZoom: 12, attribution: R.baseAttr }).addTo(map);
  baseLayer.bringToBack();
  map.options.zoomSnap = map.options.zoomDelta = R.snap;
  map.setMaxZoom(R.maxZoom);
  const z = Math.min(R.maxZoom, R.snap === 2 ? Math.round(map.getZoom() / 2) * 2 : Math.round(map.getZoom()));
  if (z !== map.getZoom()) map.setZoom(z, { animate: false });
  $('legend').innerHTML = R.legend.map(([v, c]) => `<span><i style="background:${c}"></i>${v}</span>`).join('');
}
applyRegion();
const me = L.marker([here.lat, here.lon], { icon: L.divIcon({ className: '', html: '<div class="me"></div>', iconSize: [14, 14] }), interactive: false }).addTo(map);
const setDot = () => { const el = me.getElement(); if (el) el.firstChild.classList.toggle('pin', !here.gps); };
setDot();

function select(p, opts = {}) {
  const moved = !same(p, here);
  here = { name: p.name, lat: +p.lat, lon: +p.lon, ...(p.gps ? { gps: true } : {}) };
  store('here', here);
  const r = regionOf(here);
  if (r && r !== region) setRegion(r); // a place in Australia gets Australian data, and the other way round
  if (regionOf(here) === region) { regHere[region] = here; store('regHere', regHere); }
  me.setLatLng([here.lat, here.lon]);
  setDot();
  if (moved || opts.recenter) map.setView([here.lat, here.lon], map.getZoom());
  renderChips();
  renderRain();
  if (moved || opts.force) forecast(true);
}

// Switch data sources. From the toggle, also go to the last place used in that region if the current one is outside it.
let lastPos = st.pos || null;
function setRegion(r, fromToggle) {
  region = r; store('region', r);
  applyRegion();
  clearRadar(); refresh();
  if (fromToggle) {
    regToggles++; // a location fix requested before this toggle must not switch straight back
    // A remembered GPS fix is only "current location" if the latest fix is still in that region; otherwise pin it.
    const p = regHere[r], gpsThere = lastPos && regionOf({ lat: lastPos[0], lon: lastPos[1] }) === r;
    if (regionOf(here) !== r) select(!p ? REG[r].home : p.gps && !gpsThere ? { name: p.name, lat: p.lat, lon: p.lon } : p, { recenter: true, force: true });
    else { renderChips(); renderRain(); forecast(true); }
  }
}

let locating = false, regToggles = 0;
function locate(recenter) {
  if (!navigator.geolocation) { msg('Location not supported'); return; }
  locating = true; renderChips();
  const toggles = regToggles;
  navigator.geolocation.getCurrentPosition(async pos => {
    locating = false;
    const lat = pos.coords.latitude, lon = pos.coords.longitude;
    store('pos', [lat, lon]); lastPos = [lat, lon];
    if (toggles !== regToggles && regionOf({ lat, lon }) !== region) { renderChips(); return; } // toggled away meanwhile
    // Keep the old label while the town name loads, then fill it in.
    const keep = here.gps && Math.abs(here.lat - lat) < 0.01 && Math.abs(here.lon - lon) < 0.01;
    select({ name: keep ? here.name : 'Current location', lat, lon, gps: true }, { recenter });
    if (keep && here.name !== 'Current location') return; // same spot, already named (Nominatim asks clients not to repeat lookups)
    const name = await townName(lat, lon);
    if (name && here.gps && same(here, { lat, lon })) {
      here.name = name; store('here', here);
      if (regHere[region] && same(regHere[region], here)) { regHere[region] = here; store('regHere', regHere); }
      renderChips(); renderHead(); renderRain();
    }
  }, () => {
    locating = false; renderChips();
    if (recenter) { msg('Location unavailable. Check macOS Location Services for Firefox.'); setTimeout(() => msg(''), 4000); }
  }, { enableHighAccuracy: false, maximumAge: 300000, timeout: 10000 });
}

async function townName(lat, lon) {
  if (regionOf({ lat, lon }) === 'au') try {
    const j = await getJson(`https://nominatim.openstreetmap.org/reverse?format=jsonv2&zoom=14&accept-language=en&lat=${lat.toFixed(5)}&lon=${lon.toFixed(5)}`);
    const a = j.address || {};
    return a.suburb || a.town || a.village || a.city_district || a.city || null;
  } catch (e) { return null; }
  try {
    const j = await getJson(`https://mreversegeocoder.gsi.go.jp/reverse-geocoder/LonLatToAddress?lat=${lat.toFixed(5)}&lon=${lon.toFixed(5)}`);
    return (j.results && j.results.lv01Nm && j.results.lv01Nm !== '－') ? j.results.lv01Nm : null;
  } catch (e) { return null; }
}

function renderChips() {
  const si = savedIdx();
  let h = `<button class="chip${here.gps ? ' on' : ''}" data-a="gps" title="Use my current location">📍${locating ? '…' : (here.gps ? ' ' + esc(here.name) : '')}</button>`;
  places.forEach((p, i) => { h += `<button class="chip${i === si ? ' on' : ''}" data-i="${i}">${esc(p.name)}</button>`; });
  if (!here.gps && si < 0) h += `<button class="chip on tmp" data-a="tmp" title="Not saved: open search to save it">${esc(here.name)} ☆</button>`;
  h += `<button class="chip" data-a="find" title="Search and manage places">🔍</button>`;
  h += `<button class="chip" data-a="reg" title="Switch between Japanese and Australian data">${REG[region].label}</button>`;
  $('top').innerHTML = h;
}
$('top').onclick = e => {
  const b = e.target.closest('button'); if (!b) return;
  if (b.dataset.i != null) select(places[+b.dataset.i], { recenter: true });
  else if (b.dataset.a === 'gps') locate(true);
  else if (b.dataset.a === 'reg') setRegion(region === 'jp' ? 'au' : 'jp', true);
  else openSheet();
};

// ---------- search / manage sheet ----------
function openSheet() {
  $('sheet').classList.add('open');
  $('q').value = ''; $('res').innerHTML = ''; $('save').style.display = '';
  renderSave(); renderSaved();
  setTimeout(() => $('q').focus(), 50);
}
const closeSheet = () => { $('q').blur(); $('sheet').classList.remove('open'); };
$('qx').onclick = closeSheet;
document.addEventListener('keydown', e => { if (e.key === 'Escape' && $('sheet').classList.contains('open')) { e.preventDefault(); closeSheet(); } });

function renderSave() {
  if (savedIdx() >= 0) { $('save').innerHTML = ''; return; }
  const def = here.gps ? (places.length ? '' : 'Home') : here.name;
  $('save').innerHTML = `<div class="sec">Save the current place (${here.lat.toFixed(3)}, ${here.lon.toFixed(3)})</div>
<div class="row"><input id="sname" value="${esc(def)}" placeholder="Name, e.g. Home or Work" maxlength="24"><button id="sbtn">Save</button></div>`;
  $('sbtn').onclick = () => {
    const name = $('sname').value.trim() || here.name;
    places.push({ name, lat: here.lat, lon: here.lon }); store('places', places);
    select({ name, lat: here.lat, lon: here.lon }); // becomes a saved, fixed place
    renderSave(); renderSaved();
  };
}

function renderSaved() {
  $('saved').innerHTML = places.length ? places.map((p, i) => `<div class="row" data-i="${i}">
<input value="${esc(p.name)}" maxlength="24" aria-label="Name">
<button data-a="up" title="Move left"${i ? '' : ' disabled'}>↑</button><button data-a="del" title="Delete">✕</button></div>`).join('')
    : '<div class="hint">Nothing saved yet. Search for a place or click 📍, then save it here with a name like Home or Work.</div>';
}
$('saved').onchange = e => {
  const r = e.target.closest('.row'); if (!r || e.target.tagName !== 'INPUT') return;
  const p = places[+r.dataset.i], name = e.target.value.trim(); if (!name) return;
  const wasHere = !here.gps && same(p, here);
  p.name = name; store('places', places);
  if (wasHere) { here.name = name; store('here', here); renderHead(); renderRain(); }
  renderChips();
};
$('saved').onclick = e => {
  const b = e.target.closest('button'); if (!b) return;
  const i = +b.closest('.row').dataset.i;
  if (b.dataset.a === 'del') places.splice(i, 1);
  else if (b.dataset.a === 'up' && i > 0) places.splice(i - 1, 0, places.splice(i, 1)[0]);
  store('places', places); renderSaved(); renderSave(); renderChips();
};

let results = [], qTimer = null, qSeq = 0, qAbort = null;
const hasJa = s => /[぀-ヿ㐀-鿿]/.test(s);
$('q').oninput = e => { clearTimeout(qTimer); if (e.isComposing && /[^\x00-\x7F]/.test($('q').value)) return; qTimer = setTimeout(search, 300); }; // wait for IME conversion (しぶ → 渋谷)
$('q').addEventListener('compositionend', () => { clearTimeout(qTimer); qTimer = setTimeout(search, 300); });
$('q').onkeydown = e => { if (e.key === 'Enter' && !e.isComposing) { clearTimeout(qTimer); search(); } };

async function search() {
  const q = $('q').value.trim(), seq = ++qSeq;
  if (qAbort) qAbort.abort();
  const sig = (qAbort = new AbortController()).signal;
  $('save').style.display = q ? 'none' : '';
  if (!q) { $('res').innerHTML = ''; return; }
  $('res').innerHTML = '<div class="hint">Searching…</div>';
  const cc = region === 'au' ? 'AU' : 'JP';
  // Open-Meteo knows cities, towns and landmarks in many languages; GSI knows every Japanese address.
  const om = q.length < 2 ? Promise.resolve([]) :
    getJson(`https://geocoding-api.open-meteo.com/v1/search?name=${encodeURIComponent(q)}&count=10&language=${region === 'au' ? 'en' : 'ja'}&format=json`, sig)
      .then(j => (j.results || []).map(r => ({ name: r.name, lat: r.latitude, lon: r.longitude,
        sub: [r.admin1, r.admin2, r.country_code !== cc ? r.country : ''].filter(Boolean).join(' · '), jp: r.country_code === cc })))
      .catch(() => []);
  const gsi = !hasJa(q) ? Promise.resolve([]) :
    getJson(`https://msearch.gsi.go.jp/address-search/AddressSearch?q=${encodeURIComponent(q)}`, sig)
      .then(j => (j || []).slice(0, 8).map(f => ({ name: f.properties.title, lat: f.geometry.coordinates[1], lon: f.geometry.coordinates[0], sub: '住所', jp: true })))
      .catch(() => []);
  const [a, b] = await Promise.all([om, gsi]);
  if (seq !== qSeq) return;
  const out = [];
  // Places in the current region first (then GSI addresses), then the rest of the world.
  for (const r of [...a.filter(r => r.jp), ...b, ...a.filter(r => !r.jp)])
    if (!out.some(o => Math.abs(o.lat - r.lat) < 0.01 && Math.abs(o.lon - r.lon) < 0.01)) out.push(r);
  results = out.slice(0, 12);
  $('res').innerHTML = results.length ? results.map((r, i) =>
    `<div class="row go" data-i="${i}"><div class="nm">${esc(r.name)}<small>${esc(r.sub || '')}</small></div><button data-a="save">☆ Save</button></div>`).join('')
    : '<div class="hint">No matches. Try another spelling, or a station or ward name.</div>';
}
$('res').onclick = e => {
  const r = e.target.closest('.row'); if (!r || !r.dataset.i) return;
  const p = results[+r.dataset.i];
  if (e.target.closest('button')) {
    if (!places.some(x => same(x, p))) { places.push({ name: p.name, lat: p.lat, lon: p.lon }); store('places', places); }
  }
  select({ name: p.name, lat: p.lat, lon: p.lon }, { recenter: true });
  closeSheet();
};

$('full').onclick = e => { e.preventDefault(); browser.tabs.create({ url: APP_URL }); window.close(); };

// ---------- radar frames ----------
let frames = [], layers = [], cur = -1, timer = null, nowIdx = 0, source = 'jma', rSeq = 0;
const hhmm = ms => new Date(ms).toLocaleTimeString('ja-JP', { hour: '2-digit', minute: '2-digit' });

function layerFor(i) {
  if (!layers[i]) {
    const f = frames[i];
    layers[i] = L.tileLayer(f.url, { opacity: 0, maxNativeZoom: f.maxNative, maxZoom: 12, minZoom: 4,
      attribution: source === 'jma' ? '気象庁' : 'RainViewer', keepBuffer: 0, updateWhenIdle: true }).addTo(map);
  }
  return layers[i];
}

function show(i) {
  if (i === cur) return;
  layerFor(i).setOpacity(0.75);
  if (cur >= 0 && layers[cur]) layers[cur].setOpacity(0);
  cur = i;
  const f = frames[i];
  $('slider').value = i;
  $('time').className = f.fut ? 'f' : '';
  const d = Math.round((f.t - frames[nowIdx].t) / 60000);
  $('time').innerHTML = `<b>${hhmm(f.t)}</b><small>${d === 0 ? '最新 (観測)' : (d > 0 ? '+' + d + '分 予報' : d + '分')}</small>`;
}

function clearRadar() {
  play(false);
  layers.forEach(l => l && map.removeLayer(l));
  layers = []; cur = -1; frames = [];
  $('slider').max = 0; $('time').className = ''; $('time').innerHTML = '<b>--:--</b><small>loading</small>';
}

const preloadAll = () => frames.forEach((_, i) => layerFor(i));

function play(on) {
  clearInterval(timer); timer = null;
  $('play').textContent = on ? '❚❚' : '▶';
  if (!on) return;
  preloadAll();
  timer = setInterval(() => show((cur + 1) % frames.length), STEP_MS);
}
$('play').onclick = () => {
  play(!timer);
  // On pause with RainViewer, drop the hidden frames so panning doesn't reload all of them (100 requests a minute).
  if (!timer && source === 'rv') layers.forEach((l, i) => { if (l && i !== cur) { map.removeLayer(l); layers[i] = null; } });
};
$('slider').oninput = e => { play(false); preloadAll(); show(+e.target.value); };

async function refresh() {
  let fr = null, src, note = '';
  const seq = ++rSeq;
  if (region === 'au') {
    // Australia: RainViewer only, the past hour of 10-minute frames (its free tiles have no radar forecast).
    try { fr = await rvFrames(PAST); src = 'rv'; } catch (e) { note = 'Radar data unavailable. Check connection.'; }
  } else {
    try { fr = await jmaFrames(PAST); src = 'jma'; }
    catch (e) {
      try { fr = await rvFrames(PAST); src = 'rv'; note = 'JMA unavailable, using RainViewer'; }
      catch (e2) { note = 'Radar data unavailable. Check connection.'; }
    }
  }
  if (seq !== rSeq) return; // the region changed while this was loading
  msg(note);
  if (!fr) return;
  if (frames.length && fr[fr.length - 1].url === frames[frames.length - 1].url && fr.length === frames.length) return; // unchanged
  clearRadar(); frames = fr; source = src;
  nowIdx = frames.findIndex(f => f.fut) - 1;
  if (nowIdx < 0) nowIdx = frames.length - 1;
  $('slider').max = frames.length - 1;
  show(nowIdx);
  // Warm the other frames once the latest one is on screen, so Play is smooth.
  // Not with RainViewer: it allows 100 requests a minute, and hidden frames reload on every pan and zoom.
  const first = layers[nowIdx];
  if (source !== 'rv') first.once('load', () => setTimeout(() => { if (layers[nowIdx] === first) preloadAll(); }, 300));
}

// ---------- rain now / soon (computed by the background script for the badge) ----------
let rain = st.rain || null;
// Installs updated from a Japan-only version don't have RainViewer access (Firefox grants new site access only on install).
let rvOk = await browser.permissions.contains(RV_PERM).catch(() => true);
function renderRain() {
  const el = $('nc'), r = rain;
  if (region === 'au' && !rvOk) {
    el.style.display = 'block'; el.className = 'soon';
    el.innerHTML = 'The rain badge in Australia needs access to RainViewer. <button id="rvok">Allow</button>';
    $('rvok').onclick = () => browser.permissions.request(RV_PERM).then(ok => {
      rvOk = ok; renderRain(); if (ok) browser.runtime.sendMessage('check').catch(() => {});
    }).catch(() => {});
    return;
  }
  if (!r || r.key !== rainKey(here) || r.error || Date.now() - r.at > 15 * 60e3) { el.style.display = 'none'; return; }
  el.style.display = 'block';
  const rv = r.src === 'rv', mmh = v => v === 0 ? 'under 1' : (rv ? 'about ' : '') + v + '+';
  if (r.now >= 0) { el.className = 'wet'; el.textContent = `☂ Raining now (${mmh(r.now)} mm/h) by ${rv ? 'RainViewer' : 'JMA'} radar at ${hhmm(r.obs)}`; }
  else if (r.soon) { el.className = 'soon'; el.textContent = `☂ Rain likely in about ${r.soon.min} min (${mmh(r.soon.lv)} mm/h), ${rv ? 'RainViewer' : 'JMA'} nowcast`; }
  else if (rv) { el.className = ''; el.textContent = `No rain here right now (RainViewer radar, ${hhmm(r.obs)}; no radar forecast)`; }
  else { el.className = ''; el.textContent = `No rain expected here in the next hour (JMA nowcast, ${hhmm(r.obs)})`; }
}
browser.storage.onChanged.addListener((ch, area) => { if (area === 'local' && ch.rain) { rain = ch.rain.newValue; renderRain(); } });
browser.permissions.onAdded.addListener(() => { rvOk = true; renderRain(); });

// ---------- forecast ----------
// Japan: temperature, rain amount, wind and weather from JMA's models (MSM) via Open-Meteo. JMA's models have no rain
// probability, so that comes from Open-Meteo's default blend in a second, parallel request.
// Australia: Open-Meteo's default best match, which has rain probability itself, in one request.
const WX = c => c == null ? ['', ''] : c <= 1 ? ['☀️', '🌙'] : c === 2 ? ['⛅', '☁️'] : c === 3 ? ['☁️', '☁️'] : c <= 48 ? ['🌫️', '🌫️']
  : c <= 55 ? ['🌦️', '🌧️'] : c <= 67 ? ['🌧️', '🌧️'] : c <= 77 ? ['🌨️', '🌨️'] : c <= 82 ? ['🌦️', '🌧️'] : c <= 86 ? ['🌨️', '🌨️'] : ['⛈️', '⛈️'];
const fmtMm = v => v == null ? '' : v < 0.05 ? '' : v < 10 ? v.toFixed(1) : Math.round(v);
const arrow = d => d == null ? '' : `<i style="transform:rotate(${Math.round(d)}deg)">↓</i>`;
const rnd = v => v == null ? '–' : Math.round(v);
let fcAt = 0, fcSeq = 0, shownStart = 0;
const fcKey = p => region + ':' + p.lat.toFixed(2) + ',' + p.lon.toFixed(2); // ~1 km; the models' grids are coarser

async function fetchForecast(p, reg) {
  const q = `latitude=${p.lat.toFixed(2)}&longitude=${p.lon.toFixed(2)}&timezone=auto&timeformat=unixtime&forecast_hours=${HOURS + 3}`;
  const jp = reg === 'jp';
  const [m, pr] = await Promise.all([
    getJson(`${OM}?${q}${jp ? '&models=jma_seamless' : ''}&wind_speed_unit=ms` +
      '&current=temperature_2m,wind_speed_10m,wind_direction_10m,is_day' +
      '&hourly=temperature_2m,precipitation,weather_code,wind_speed_10m,wind_direction_10m,is_day' + (jp ? '' : ',precipitation_probability')),
    jp ? getJson(`${OM}?${q}&hourly=precipitation_probability`).catch(() => null) : null
  ]);
  const hp = {}, pp = pr || (jp ? null : m);
  if (pp) (pp.hourly.time || []).forEach((t, i) => hp[t] = (pp.hourly.precipitation_probability || [])[i]);
  const H = m.hourly, C = m.current;
  return {
    off: m.utc_offset_seconds || 0,
    cur: C && C.temperature_2m != null ? { t: C.time, tp: C.temperature_2m, ws: C.wind_speed_10m, wd: C.wind_direction_10m, day: C.is_day } : null,
    // Each column is the hour STARTING at t. Temperature, wind and is_day are instants valid at t; rain, rain chance
    // and the weather code are for the preceding hour, so the t..t+1h values are on the row stamped t + 1h.
    h: H.time.slice(0, -1).map((t, i) => ({ t, tp: H.temperature_2m[i], ws: H.wind_speed_10m[i], wd: H.wind_direction_10m[i],
      day: H.is_day[i], mm: H.precipitation[i + 1], c: H.weather_code[i + 1], p: hp[t + 3600] }))
  };
}

function renderHead() {
  $('fcp').textContent = (here.gps ? '📍 ' : '') + here.name;
  $('fcu').textContent = fcAt ? 'Updated ' + hhmm(fcAt) : '';
}

function renderForecast(f) {
  const now = Date.now() / 1000;
  const loc = t => new Date((t + f.off) * 1000); // read with getUTC* to get the place's local time
  let s = f.h.findIndex(h => h.t + 3600 > now); // the hour in progress
  if (s < 0) s = 0;
  const hs = f.h.slice(s, s + HOURS);
  if (hs.length && f.cur && f.cur.t >= hs[0].t && f.cur.t < hs[0].t + 3600)
    hs[0] = { ...hs[0], tp: f.cur.tp, ws: f.cur.ws ?? hs[0].ws, wd: f.cur.wd ?? hs[0].wd, day: f.cur.day ?? hs[0].day };
  shownStart = hs.length ? hs[0].t : 0;
  const maxMm = Math.max(4, ...hs.map(h => h.mm || 0));
  let html = '<div class="hl"><span></span><span></span><span>°C</span><span>%</span><span>mm</span><span></span><span>m/s</span></div>';
  hs.forEach((h, i) => {
    const d = loc(h.t), hr = d.getUTCHours();
    const top = i === 0 ? '<span class="d">Now</span>' : hr === 0 ? `<span class="d">${d.getUTCMonth() + 1}/${d.getUTCDate()}</span>` : `<span class="t">${hr}時</span>`;
    const mm = fmtMm(h.mm);
    html += `<div class="hc${hr === 0 && i ? ' d0' : ''}">${top}<span class="i">${WX(h.c)[h.day === 0 ? 1 : 0]}</span>
<span class="tp">${rnd(h.tp)}°</span><span class="p">${h.p == null ? '–' : rnd(h.p) + '%'}</span>
<span class="mm">${mm ? `<i style="height:${Math.min(100, h.mm / maxMm * 100).toFixed(0)}%"></i>` : ''}<span class="${mm ? 'wet' : ''}">${mm || '·'}</span></span>
<span class="w">${arrow(h.wd)}</span><span class="t">${rnd(h.ws)}</span></div>`;
  });
  $('hrs').innerHTML = html;
}

// Last forecasts for up to 8 places, so switching between saved places is instant.
let fcCache = st.fc || {};
const firstHour = f => (f.h.find(h => h.t + 3600 > Date.now() / 1000) || {}).t || 0;
const inflight = {};
async function forecast(placeChanged) {
  const p = here, key = fcKey(p), seq = ++fcSeq;
  const c = fcCache[key];
  if (placeChanged || !fcAt) {
    if (c && Date.now() - c.at < 6 * 3600e3) { fcAt = c.at; renderHead(); renderForecast(c.f); }
    else { fcAt = 0; renderHead(); $('hrs').innerHTML = '<div class="hint">Loading forecast…</div>'; }
  } else if (c && firstHour(c.f) !== shownStart) renderForecast(c.f);
  if (c && Date.now() - c.at < 10 * 60e3) { renderHead(); return; } // fresh enough
  try {
    const f = await (inflight[key] || (inflight[key] = fetchForecast(p, region).finally(() => delete inflight[key])));
    fcCache[key] = { at: Date.now(), f };
    Object.keys(fcCache).sort((a, b) => fcCache[b].at - fcCache[a].at).slice(8).forEach(k => delete fcCache[k]);
    store('fc', fcCache);
    if (seq !== fcSeq) return;
    fcAt = fcCache[key].at; renderHead(); renderForecast(f);
  } catch (e) {
    if (seq !== fcSeq) return;
    if (!fcAt) $('hrs').innerHTML = '<div class="hint">Forecast unavailable. Check connection.</div>';
  }
}

// ---------- start ----------
renderChips(); renderHead(); renderRain();
refresh();
forecast(true);
if (here.gps || firstRun) locate(false);
// Ask the background for a fresh rain check if its last one is old (it also runs every 5 minutes on its own).
if (!rain || rain.key !== rainKey(here) || Date.now() - rain.at > 5 * 60e3) browser.runtime.sendMessage('check').catch(() => {});
setInterval(() => { refresh(); forecast(false); }, 120000);
})();
