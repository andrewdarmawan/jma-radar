// Toolbar badge: is it raining at the selected place now, or will it within the hour (JMA nowcast)?
// In Australia it reads RainViewer's latest frame (rain now only: RainViewer's free tiles have no forecast).
// Runs every 5 minutes (JMA publishes a new frame every 5 minutes) and whenever the selected place or region changes.
/* global REG, regionOf, RV_PERM, jmaFrames, rvFrames, rainAt, rainKey */
const BADGE = {
  jma: { bg: { 0: '#a0d2ff', 1: '#a0d2ff', 5: '#218cff', 10: '#0041ff', 20: '#faf500', 30: '#ff9900', 50: '#ff2800', 80: '#b40068' },
    dark: new Set([0, 1, 20, 30]) },
  rv: { bg: { 0: '#88ddee', 1: '#007fb4', 3: '#005588', 5: '#ffee00', 10: '#ffaa00', 25: '#ff4400', 50: '#c10000', 100: '#ffaaff' },
    dark: new Set([0, 5, 10, 100]) }
};
const SRC_NAME = { jma: 'JMA radar', rv: 'RainViewer radar' };
let running = null, again = false;

// One check at a time; a request that arrives mid-check (e.g. the place changed) runs once more afterwards.
function check() {
  if (running) { again = true; return running; }
  running = update().finally(() => { running = null; if (again) { again = false; check(); } });
  return running;
}

async function update() {
  const { here, region } = await browser.storage.local.get(['here', 'region']);
  if (!here) { await show(null); return; }
  // A place inside Japan or Australia uses that country's data; elsewhere, whatever the popup's toggle says.
  const reg = regionOf(here) || (REG[region] ? region : 'jp');
  let rain;
  try {
    // The latest observation, then any forecast frames.
    const frames = reg === 'au' ? (await rvFrames(0)) : await jmaFrames(0);
    const now = await rainAt(frames[0], here.lat, here.lon);
    rain = { key: rainKey(here), name: here.name, at: Date.now(), src: frames[0].src, obs: frames[0].t, now, soon: null };
    if (now < 0) {
      // Look ahead through JMA's forecast frames for the first one with rain at this place.
      // Frames whose time has already passed are skipped; the lead time counts from now, not from the observation.
      const t0 = Date.now(), fut = frames.filter(f => f.fut && f.t > t0);
      const lv = await Promise.all(fut.map(f => rainAt(f, here.lat, here.lon).catch(() => -1)));
      const i = lv.findIndex(v => v >= 0);
      if (i >= 0) rain.soon = { min: Math.max(1, Math.round((fut[i].t - t0) / 60000)), lv: lv[i] };
    }
  } catch (e) {
    rain = { key: rainKey(here), name: here.name, at: Date.now(), src: reg === 'au' ? 'rv' : 'jma', error: true };
    // Without site access the tile pixels can't be read: say so rather than "offline?".
    if (reg === 'au' && !(await browser.permissions.contains(RV_PERM).catch(() => true))) rain.perm = true;
  }
  await browser.storage.local.set({ rain });
  await show(rain);
}

async function show(r) {
  const a = browser.action;
  let text = '', title = '雨雲 Radar', bg = '#4fc3f7', fg = '#04121f';
  const B = BADGE[(r && r.src) || 'jma'], approx = r && r.src === 'rv' ? 'about ' : '';
  if (r && r.error) {
    text = '?'; bg = '#5f6b7d'; fg = '#ffffff';
    title = r.perm ? `雨雲 Radar: allow RainViewer access in the popup for the rain badge at ${r.name}` : `雨雲 Radar: couldn't check the radar for ${r.name} (offline?)`;
  }
  else if (r && r.now >= 0) {
    text = r.now === 0 ? '☂' : String(r.now);
    bg = B.bg[r.now] || '#5aa9ff'; fg = B.dark.has(r.now) ? '#04121f' : '#ffffff';
    title = `Raining now at ${r.name} (${r.now === 0 ? 'under 1' : approx + r.now + '+'} mm/h, ${SRC_NAME[r.src]})`;
  } else if (r && r.soon) {
    text = r.soon.min + 'm'; bg = '#ffb74d';
    title = `Rain expected at ${r.name} in about ${r.soon.min} min`;
  } else if (r) title = r.src === 'rv' ? `No rain at ${r.name} right now (RainViewer radar has no forecast)` : `No rain at ${r.name} in the next hour`;
  await a.setBadgeText({ text });
  if (text) { await a.setBadgeBackgroundColor({ color: bg }); if (a.setBadgeTextColor) await a.setBadgeTextColor({ color: fg }); }
  await a.setTitle({ title });
}

browser.alarms.get('rain').then(a => { if (!a) browser.alarms.create('rain', { periodInMinutes: 5 }); });
browser.alarms.onAlarm.addListener(a => { if (a.name === 'rain') check(); });
browser.runtime.onStartup.addListener(check);
browser.runtime.onInstalled.addListener(check);
browser.storage.onChanged.addListener((ch, area) => {
  if (area !== 'local') return;
  if (ch.region && !ch.here) { check(); return; } // only matters for a place outside both countries, but cheap
  if (!ch.here) return;
  const o = ch.here.oldValue, n = ch.here.newValue;
  if (!o || !n || rainKey(o) !== rainKey(n) || o.name !== n.name) check();
});
browser.runtime.onMessage.addListener(m => { if (m === 'check') return check(); });
browser.permissions.onAdded.addListener(() => check()); // RainViewer access granted from the popup
// No top-level check(): the event that woke this page (alarm, startup, place change, popup) already runs one.
