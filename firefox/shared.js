// Shared by the popup and the background script.
/* exported JMA, OM, APP_URL, getJson, jmaFrames, tileXY, rainAt, RAIN_LEVELS, rainKey */
const JMA = 'https://www.jma.go.jp/bosai/jmatile/data/nowc/';
const OM = 'https://api.open-meteo.com/v1/forecast';
const APP_URL = 'https://andrewdarmawan.github.io/jma-radar/';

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
  const mk = (t, f) => ({ t: ts(t.validtime), fut: f, url: `${JMA}${t.basetime}/none/${t.validtime}/surf/hrpns/{z}/{x}/{y}.png`, maxNative: 10 });
  return obs.map(t => mk(t, false)).concat(fut.map(t => mk(t, true)));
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

// Rain intensity band (mm/h lower bound) at a place in one radar frame, or -1 for none.
// Reads a 3x3 block of pixels (about 450 m across at zoom 10) around the place and takes the heaviest.
async function rainAt(frame, lat, lon) {
  const z = 10, [fx, fy] = tileXY(lat, lon, z);
  const x = Math.floor(fx), y = Math.floor(fy);
  const url = frame.url.replace('{z}', z).replace('{x}', x).replace('{y}', y);
  const r = await fetch(url);
  if (r.status === 404) return -1; // JMA has no tile where nothing falls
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
