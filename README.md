# 雨雲 Radar: fast PWA + Android widget + Firefox extension

Firefox toolbar popup with a rain badge: see [firefox/README.md](firefox/README.md).

## The app

Files: `index.html`, `sw.js`, `manifest.webmanifest`, `leaflet.js`/`leaflet.css` (bundled, no CDN), two icons. About 50 KB gzipped in total.

- Opens on your last known location immediately, then refines with GPS.
- Shows the latest JMA high-resolution nowcast (高解像度降水ナウキャスト) frame first, then preloads the last 30 minutes of observations plus the JMA forecast out to +60 minutes. ▶ plays the loop, the slider scrubs. Future frames show in orange as "+N分 予報".
- Base map is GSI 地理院タイル (pale), radar is JMA's own tiles. If JMA's time list can't be fetched, it falls back to RainViewer (past frames only, lower zoom).
- Zoom snaps to even levels (4 to 12), because JMA currently serves nowcast tiles only at even zooms.
- Refreshes itself every 2 minutes while open and whenever you return to it.

### Japan / Australia
- The 🇯🇵 JP / 🇦🇺 AU chip at the end of the top row switches data sources. Picking a place (or a GPS fix) inside Australia or Japan switches automatically; the chip takes you back to the last place you used in the other country.
- Australia: radar is RainViewer (the BoM retired its public radar tile API in Dec 2024). The app shows the past hour; its free tiles allow only the past 2 hours, zoom up to 7 (the map stops at 10) and 100 requests a minute, with no radar forecast. Base map is CARTO light (OpenStreetMap data). The forecast is Open-Meteo's default best-match blend (BoM's ACCESS model stopped reaching Open-Meteo in 2025), including rain chance in one request. The 📍 town name comes from OpenStreetMap Nominatim.
- The legend in Australia is RainViewer's Universal Blue scale, labelled in approximate mm/h.
- The Firefox extension and the Android widget app have the same Japan/Australia switching. The KWGT Widget button is still Japan-only.

### Places
- The row of chips at the top switches the radar and forecast between places. 📍 uses your current location (labelled with the town name from GSI).
- 🔍 opens search. It queries Open-Meteo geocoding (cities, towns, landmarks, in Japanese or romaji) and, for Japanese text, GSI's address search (any 住所). Tap a result to go there, or ☆ Save to keep it as a chip.
- In the same screen you can save the current place under a name (Home, Work…), rename, reorder (↑) or delete saved places. Everything is stored on the phone only.

### Forecast (below the radar)
- Swipe the 48-hour strip: weather, temperature, rain chance, rain amount (mm, with a bar), wind direction and speed (m/s). Then a 7-day list with low/high, rain chance, total rain and max wind.
- Data: Open-Meteo with `models=jma_seamless` (JMA MSM for the first days, GSM after), no API key. JMA's models have no rain probability, so that one number comes from Open-Meteo's default blend in a second, parallel request.
- The last forecast is cached per place and shown instantly on launch; it is refetched when older than 10 minutes.

### Install on Android
1. Open the hosted URL in Chrome.
2. Menu ⋮ → **Add to Home screen** → **Install**.
3. Allow location the first time.

### Speed (measured in a headless Pixel 7 emulation with JMA responses simulated at 80 ms)
- First launch: radar visible in about 0.5 s.
- Later launches: app shell comes from the service worker cache. Radar visible in about 0.2 s plus however long JMA takes to answer.
- On a real phone over 4G/5G expect roughly 1 to 2 seconds to the first radar frame. The app itself is near-instant; the remaining time is the network round trips to JMA.

## The widget (KWGT)

Android's built-in widget update schedule has a 30-minute minimum (`updatePeriodMillis`), so ordinary widgets can't show radar that's minutes old. KWGT runs its own update service and can refresh much more often. JMA publishes a new frame every 5 minutes, so 5 to 15 minutes is the useful range. Android's battery saver (Doze) still delays background updates while the screen is off; the widget usually catches up when you unlock.

Setup (one-time, about 10 minutes):
1. Install **KWGT** (and KWGT Pro, a one-time purchase of a few hundred yen, needed to load custom web formulas and save your widget).
2. Open the radar app → tap **Widget**. It shows the exact values for your location. Keep that screen open (or copy the values somewhere).
3. Long-press home screen → Widgets → KWGT → drag a 4×4 (or 2×2) widget onto the screen. Tap it to open the editor.
4. **Globals** tab → **+** → Text → name it `t` → paste the formula from the app:
   `$wg("https://www.jma.go.jp/bosai/jmatile/data/nowc/targetTimes_N1.json", json, ".[0].basetime")$`
   This fetches JMA's latest observation time.
5. **Items** tab → **+** → **Stack Layer**, set Stack to a 2×2 grid (or use an Overlap group per tile).
6. For each of the four tiles: add an **Overlap Group**, then inside it add two **Image** items:
   - First image: bitmap = the "Base map image URL" from the app.
   - Second image: bitmap → formula → paste the "Radar image URL (formula)". Set alpha to about 75%.
   For a simpler single-tile widget, use only the single tile the app names.
7. Optional: add a small Text item with `$gv(t)$` so you can see which UTC frame time the widget is showing.
8. Touch → **Open link** → the app URL from the panel, so tapping the widget opens the full radar.
9. Save (💾).

Make it refresh reliably:
- KWGT settings → **Advanced** → Update mode → **Fast** (the Kustom docs say this allows near-real-time updates at some battery cost).
- KWGT settings → Web/RSS refresh interval → shortest option.
- Android Settings → Apps → KWGT → Battery → **Unrestricted**.
- Add a Touch action → Kustom Action → **Force Web/RSS update** on the time label as a manual refresh.

Untested parts: I couldn't reach JMA from my build environment, so the `$wg` JSON path (`.[0].basetime`) assumes JMA's time list puts the newest entry first, as community code does. If the widget shows a blank radar layer, check the value of `t` in KWGT's Globals tab; it should be a 14-digit time like `20261201023000`.

## Zero-effort alternative
Yahoo!天気 should have a native 雨雲レーダー home-screen widget using JMA data (I haven't checked the current version). It needs no setup and the widget itself has no ads, but the app does. Worth trying first if the KWGT setup feels like too much.
