// Toolbar badge: is it raining at the selected place now, or will it within the hour (JMA nowcast)?
// Runs every 5 minutes (JMA publishes a new frame every 5 minutes) and whenever the selected place changes.
/* global jmaFrames, rainAt, rainKey */
const LEVEL_BG = { 0: '#a0d2ff', 1: '#a0d2ff', 5: '#218cff', 10: '#0041ff', 20: '#faf500', 30: '#ff9900', 50: '#ff2800', 80: '#b40068' };
const DARK_TEXT = new Set([0, 1, 20, 30]);
let running = null, again = false;

// One check at a time; a request that arrives mid-check (e.g. the place changed) runs once more afterwards.
function check() {
  if (running) { again = true; return running; }
  running = update().finally(() => { running = null; if (again) { again = false; check(); } });
  return running;
}

async function update() {
  const { here } = await browser.storage.local.get('here');
  if (!here) { await show(null); return; }
  let rain;
  try {
    const frames = await jmaFrames(0); // the latest observation, then the forecast frames
    const now = await rainAt(frames[0], here.lat, here.lon);
    rain = { key: rainKey(here), name: here.name, at: Date.now(), obs: frames[0].t, now, soon: null };
    if (now < 0) {
      // Look ahead through JMA's forecast frames for the first one with rain at this place.
      // Frames whose time has already passed are skipped; the lead time counts from now, not from the observation.
      const t0 = Date.now(), fut = frames.filter(f => f.fut && f.t > t0);
      const lv = await Promise.all(fut.map(f => rainAt(f, here.lat, here.lon).catch(() => -1)));
      const i = lv.findIndex(v => v >= 0);
      if (i >= 0) rain.soon = { min: Math.max(1, Math.round((fut[i].t - t0) / 60000)), lv: lv[i] };
    }
  } catch (e) {
    rain = { key: rainKey(here), name: here.name, at: Date.now(), error: true };
  }
  await browser.storage.local.set({ rain });
  await show(rain);
}

async function show(r) {
  const a = browser.action;
  let text = '', title = '雨雲 Radar', bg = '#4fc3f7', fg = '#04121f';
  if (r && r.error) { text = '?'; bg = '#5f6b7d'; fg = '#ffffff'; title = `雨雲 Radar: couldn't check the radar for ${r.name} (offline?)`; }
  else if (r && r.now >= 0) {
    text = r.now === 0 ? '☂' : String(r.now);
    bg = LEVEL_BG[r.now]; fg = DARK_TEXT.has(r.now) ? '#04121f' : '#ffffff';
    title = `Raining now at ${r.name} (${r.now === 0 ? 'under 1' : r.now + '+'} mm/h)`;
  } else if (r && r.soon) {
    text = r.soon.min + 'm'; bg = '#ffb74d';
    title = `Rain expected at ${r.name} in about ${r.soon.min} min`;
  } else if (r) title = `No rain at ${r.name} in the next hour`;
  await a.setBadgeText({ text });
  if (text) { await a.setBadgeBackgroundColor({ color: bg }); if (a.setBadgeTextColor) await a.setBadgeTextColor({ color: fg }); }
  await a.setTitle({ title });
}

browser.alarms.get('rain').then(a => { if (!a) browser.alarms.create('rain', { periodInMinutes: 5 }); });
browser.alarms.onAlarm.addListener(a => { if (a.name === 'rain') check(); });
browser.runtime.onStartup.addListener(check);
browser.runtime.onInstalled.addListener(check);
browser.storage.onChanged.addListener((ch, area) => {
  if (area !== 'local' || !ch.here) return;
  const o = ch.here.oldValue, n = ch.here.newValue;
  if (!o || !n || rainKey(o) !== rainKey(n) || o.name !== n.name) check();
});
browser.runtime.onMessage.addListener(m => { if (m === 'check') return check(); });
// No top-level check(): the event that woke this page (alarm, startup, place change, popup) already runs one.
