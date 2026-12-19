// Shared by the popup and the background script.
/* exported JMA, OM, APP_URL, REG, regionOf, RV_PERM, getJson, jmaFrames, rvFrames, tileXY, rainAt, RAIN_LEVELS, RV_LEVELS, rainKey */
const JMA = 'https://www.jma.go.jp/bosai/jmatile/data/nowc/';
const OM = 'https://api.open-meteo.com/v1/forecast';
const APP_URL = 'https://andrewdarmawan.github.io/jma-radar/';

// Japan uses JMA's radar, GSI's map and JMA's models. Australia uses RainViewer's radar (the BoM has no public radar
// tiles any more, and its ACCESS models stopped reaching Open-Meteo in 2025), a CARTO/OSM map and Open-Meteo's best match.
// Same boxes as the web app.
const REG = {
  jp: { label: '🇯🇵 JP', home: { name: 'Tokyo', lat: 35.681, lon: 139.767 },
    box: p => p.lat > 20 && p.lat < 46.5 && p.lon > 122 && p.lon < 154 },
  au: { label: '🇦🇺 AU', home: { name: 'Sydney', lat: -33.869, lon: 151.209 },
    box: p => p.lat > -45 && p.lat < -9 && p.lon > 112 && p.lon < 155 }
};
const regionOf = p => Object.keys(REG).find(r => REG[r].box(p)) || null;
// Reading RainViewer tile pixels (the Australian badge) needs this site access. Firefox grants manifest host permissions
// only on a fresh install, not on an update, so the popup offers a button to request it.
const RV_PERM = { origins: ['https://*.rainviewer.com/*'] };

async function getJson(url, signal) {
  const r = await fetch(url, { cache: 'no-store', signal });
  if (!r.ok) throw new Error(r.status);
  return r.json();
}

const ts = s => Date.UTC(+s.slice(0, 4), +s.slice(4, 6) - 1, +s.slice(6, 8), +s.slice(8, 10), +s.slice(10, 12));

// JMA high-resolution nowcast: the last `past` observed frames, then JMA's forecast frames (5-minute steps to +60 min).
// Same selection as the web app.
async function jmaFrames(past) {
  const [n1, n2] = await Promise.all([getJson(JMA + 'targetTimes_N1.json'), getJson(JMA + 'targetTimes_N2.json').catch(() => [])]);
  const obs = n1.filter(t => t.basetime === t.validtime && (!t.elements || t.elements.includes('hrpns')))
    .sort((a, b) => a.validtime.localeCompare(b.validtime)).slice(-(past + 1));
  if (!obs.length) throw new Error('no frames');
  const base = obs[obs.length - 1].basetime;
  const fut = n2.filter(t => t.basetime === base && t.validtime > base && (!t.elements || t.elements.includes('hrpns')))
    .sort((a, b) => a.validtime.localeCompare(b.validtime));
  const mk = (t, f) => ({ t: ts(t.validtime), fut: f, url: `${JMA}${t.basetime}/none/${t.validtime}/surf/hrpns/{z}/{x}/{y}.png`,
    maxNative: 10, src: 'jma' });
  return obs.map(t => mk(t, false)).concat(fut.map(t => mk(t, true)));
}

// RainViewer: the last `past` frames (10-minute steps, free tiles go back 2 hours) plus a nowcast if it ever offers one.
// `url` is for the map (smoothed); `raw` is unsmoothed with snow drawn as rain, for reading pixels.
async function rvFrames(past) {
  const j = await getJson('https://api.rainviewer.com/public/weather-maps.json');
  const all = (j.radar.past || []).slice(-(past + 1)).map(f => ({ ...f, fut: false }))
    .concat((j.radar.nowcast || []).map(f => ({ ...f, fut: true })));
  if (!all.length) throw new Error('no frames');
  return all.map(f => ({ t: f.time * 1000, fut: f.fut, url: `${j.host}${f.path}/256/{z}/{x}/{y}/2/1_1.png`,
    raw: `${j.host}${f.path}/256/{z}/{x}/{y}/2/0_0.png`, maxNative: 7, src: 'rv' }));
}

function tileXY(lat, lon, z) {
  const n = 2 ** z, r = lat * Math.PI / 180;
  return [(lon + 180) / 360 * n, (1 - Math.log(Math.tan(r) + 1 / Math.cos(r)) / Math.PI) / 2 * n];
}

// JMA rainfall intensity colours (mm/h, lower bound of each band).
const RAIN_LEVELS = [
  [0, [242, 242, 255]], [1, [160, 210, 255]], [5, [33, 140, 255]], [10, [0, 65, 255]],
  [20, [250, 245, 0]], [30, [255, 153, 0]], [50, [255, 40, 0]], [80, [180, 0, 104]]
];

// RainViewer "Universal Blue" (its only free colour scheme) stops, as approximate mm/h; 0 = under 1 mm/h.
// Its colours shade smoothly between stops, so a pixel takes the lower stop of the segment it lies on (a lower bound,
// like the JMA bands) unless it is right at the upper one.
const RV_LEVELS = [
  [0, [136, 221, 238]], [0, [0, 163, 224]], [1, [0, 127, 180]], [3, [0, 85, 136]], [5, [255, 238, 0]], [10, [255, 170, 0]],
  [25, [255, 68, 0]], [50, [193, 0, 0]], [100, [255, 170, 255]], [100, [255, 78, 255]]
];

// Nearest segment between consecutive Universal Blue stops; its lower stop's value, or the upper's if the pixel is at it.
function rvLevel(r, g, b) {
  let best = 1e9, lv = 0;
  for (let k = 0; k < RV_LEVELS.length - 1; k++) {
    const [v0, a] = RV_LEVELS[k], [v1, c] = RV_LEVELS[k + 1];
    const e = [c[0] - a[0], c[1] - a[1], c[2] - a[2]], p = [r - a[0], g - a[1], b - a[2]];
    const t = Math.max(0, Math.min(1, (p[0] * e[0] + p[1] * e[1] + p[2] * e[2]) / (e[0] ** 2 + e[1] ** 2 + e[2] ** 2)));
    const dist = (p[0] - t * e[0]) ** 2 + (p[1] - t * e[1]) ** 2 + (p[2] - t * e[2]) ** 2;
    if (dist < best) { best = dist; lv = t > 0.9 ? v1 : v0; }
  }
  return lv;
}

// Rain intensity band (mm/h lower bound) at a place in one radar frame, or -1 for none.
// Reads a 3x3 block of pixels around the place (about 450 m across for JMA at zoom 10, 3 km for RainViewer at zoom 7)
// and takes the heaviest.
async function rainAt(frame, lat, lon) {
  const rv = frame.src === 'rv', z = rv ? 7 : 10, [fx, fy] = tileXY(lat, lon, z);
  const x = Math.floor(fx), y = Math.floor(fy);
  const url = (frame.raw || frame.url).replace('{z}', z).replace('{x}', x).replace('{y}', y);
  const r = await fetch(url);
  if (r.status === 404) return -1; // no tile where nothing falls
  if (!r.ok) throw new Error(r.status);
  const img = await createImageBitmap(await r.blob());
  const c = document.createElement('canvas');
  c.width = img.width; c.height = img.height;
  const g = c.getContext('2d', { willReadFrequently: true });
  g.drawImage(img, 0, 0);
  const px = Math.min(img.width - 2, Math.max(1, Math.floor((fx - x) * img.width)));
  const py = Math.min(img.height - 2, Math.max(1, Math.floor((fy - y) * img.height)));
  const d = g.getImageData(px - 1, py - 1, 3, 3).data;
  let best = -1;
  for (let i = 0; i < d.length; i += 4) {
    if (d[i + 3] < 128) continue;
    if (rv) {
      // Under 15 dBZ (drizzle, clutter) Universal Blue is a translucent beige layer: not counted, like the legend.
      if (d[i + 3] < 250) continue;
      const mx = Math.max(d[i], d[i + 1], d[i + 2]), mn = Math.min(d[i], d[i + 1], d[i + 2]);
      // 65 dBZ and up is pure white. Other greys are a notice or placeholder tile, not rain.
      const lv = mn >= 240 ? 100 : mx - mn < 30 ? -1 : rvLevel(d[i], d[i + 1], d[i + 2]);
      if (lv > best) best = lv;
      continue;
    }
    let lv = -1, dist = 1e9;
    for (const [v, [R, G, B]] of RAIN_LEVELS) {
      const e = (d[i] - R) ** 2 + (d[i + 1] - G) ** 2 + (d[i + 2] - B) ** 2;
      if (e < dist) { dist = e; lv = v; }
    }
    if (dist < 3 * 40 * 40 && lv > best) best = lv; // ignore pixels that match no band (e.g. borders)
  }
  return best;
}

const rainKey = p => p ? p.lat.toFixed(3) + ',' + p.lon.toFixed(3) : '';
