# 雨雲 Radar for Firefox

A toolbar button that opens a small popup with:
- the JMA rain radar around the selected place (▶ plays the last 30 minutes plus JMA's forecast to +60 minutes),
- a line saying whether it is raining there now, or how soon rain is expected (from the JMA nowcast),
- the next 24 hours of forecast (weather, °C, rain chance, mm, wind), same data as the web app,
- your saved places as chips, 📍 for your current location, and 🔍 to search and manage places,
- "Full app ↗" to open the web app with the 7-day forecast,
- a 🇯🇵 JP / 🇦🇺 AU chip that switches data sources, like the web app.

The toolbar icon also gets a **rain badge** for the selected place, updated every 5 minutes while Firefox is running:
- a number such as `1`, `5`, `20` = raining now, at least that many mm/h (☂ = under 1 mm/h), coloured like the radar legend;
- `15m` (orange) = rain expected in about 15 minutes;
- no badge = no rain in the next hour. Hover the icon for the details.

### Japan / Australia
Picking a place (or a 📍 fix) inside Japan or Australia switches to that country's data by itself; the chip at the end of the top row takes you to the last place you used in the other country.
- Japan: JMA radar with JMA's forecast frames to +60 minutes, GSI map, JMA models via Open-Meteo, GSI town names.
- Australia: RainViewer radar for the past hour (the BoM has no public radar tiles; RainViewer's free tiles have no radar forecast and stop at zoom 7), CARTO/OpenStreetMap map, Open-Meteo's best-match forecast, OpenStreetMap Nominatim town names. The legend is RainViewer's Universal Blue scale in approximate mm/h.
- The badge in Australia shows rain now only (approximate mm/h, coloured like the AU legend), never the `15m` "rain soon" badge, since there is no radar forecast.

Saved places are stored in Firefox only (the web app's places on your phone are separate), so add them once with 🔍.

## Install (once)

1. Download https://github.com/andrewdarmawan/jma-radar/releases/download/firefox-latest/jma-radar-firefox.xpi
2. In Firefox open `about:addons`, click the ⚙ gear → **Install Add-on From File…**, pick `jma-radar-firefox.xpi` from Downloads, and click **Add**. Firefox asks you to allow location data and search terms to be sent: that is the place you pick going to JMA, RainViewer, Open-Meteo, GSI and OpenStreetMap for the radar, forecast and place search. Nothing else leaves your computer.
3. Pin it: click the puzzle-piece icon in the toolbar → ⚙ next to 雨雲 Radar → **Pin to Toolbar**.
4. For 📍 to work on a Mac: System Settings → Privacy & Security → Location Services → turn on Firefox.

Updates install themselves: Firefox checks the `updates.json` next to the XPI about once a day.

The rain badge in Australia reads RainViewer's radar tiles, which needs access to RainViewer. A fresh install has it; Firefox doesn't grant it to an install updated from the Japan-only version, so the popup shows an **Allow** button in Australia until you grant it (or allow it in `about:addons` → 雨雲 Radar → Permissions).

## How it is built and signed

Regular Firefox only installs add-ons signed by Mozilla. This one is signed as an **unlisted** (self-distributed) add-on: Mozilla checks and signs it automatically, but it does not appear on addons.mozilla.org.

`.github/workflows/firefox.yml` runs on every push that touches `firefox/`:
- `npm ci` installs `web-ext` from `firefox/package-lock.json`, then `firefox/build.sh 1.<run number>.<attempt>` assembles `firefox/dist` (the extension files plus the shared `leaflet.js`/`leaflet.css` from the repo root) and `web-ext lint` checks it.
- On `main` only, `web-ext sign --channel unlisted` uploads it to Mozilla and waits for the signed XPI, then replaces the XPI and `updates.json` in the `firefox-latest` release.

Signing needs two repository secrets, created once:
1. Sign in at https://addons.mozilla.org/developers/addon/api/key/ with a Mozilla account (create one if needed; accept the developer agreement if asked).
2. Click **Generate new credentials**. Keep the page open.
3. In GitHub: repo **Settings → Secrets and variables → Actions → New repository secret**:
   - `AMO_JWT_ISSUER` = the **JWT issuer** value (looks like `user:12345678:123`)
   - `AMO_JWT_SECRET` = the **JWT secret** value
4. Re-run the latest "Firefox extension" workflow on main (Actions tab → Firefox extension → Run workflow).

## Try it without signing

`firefox/build.sh`, then in Firefox open `about:debugging#/runtime/this-firefox` → **Load Temporary Add-on…** → pick `firefox/dist/manifest.json`. It stays until Firefox restarts. Or `npm ci --prefix firefox && firefox/node_modules/.bin/web-ext run -s firefox/dist`.
