# 雨雲 Radar widget (Android)

A tiny native app whose main job is a home screen widget showing the latest
rain radar around you. No Play Store, no ads, no tracking.

## Japan and Australia

The widget picks its data sources from your saved location, the same way the PWA's 🇯🇵/🇦🇺 toggle does:

- **In Japan**: JMA radar (1 km) on a GSI base map, and an hourly strip from JMA's MSM via Open-Meteo.
- **Anywhere else, Australia included**: RainViewer radar (the BoM no longer offers public radar tiles) on a
  CARTO/OpenStreetMap base map, and an hourly strip from Open-Meteo's best-match forecast. RainViewer's free tiles are
  coarser (they stop at zoom 7) and use its blue-to-red colour scale, as in the PWA's Australia legend.

After flying between countries, open the app once so it picks up your new location; the widget switches by itself.

## Install

1. On your phone, open the latest release:
   https://github.com/andrewdarmawan/jma-radar/releases/tag/android-latest
2. Tap **jma-radar-widget.apk** to download it, then open the download.
3. Android asks to allow installs from your browser ("Install unknown apps"). Allow it, go back, tap **Install**.
   If Play Protect warns about an unknown developer, choose **Install anyway**.
4. Open **雨雲 Radar**, allow location, then tap **Add widget to home screen**
   (or long-press the home screen → Widgets → 雨雲 Radar). Resize it however you like.

Updating: install a newer APK the same way; it installs over the old one and keeps the widget.

## Using it

- **Tap the map**: refresh now (a spinner shows in the corner).
- **↗ button**: opens the full radar PWA (animation, forecast) at https://andrewdarmawan.github.io/jma-radar/.
- Bottom-left label: time of the radar image. "RainViewer" appears outside Japan, or in Japan when JMA was unreachable and the fallback was used.
- **Next few hours** (when the widget is at least about 120 × 140 dp, e.g. 2×2 or bigger): a strip under the map with
  3 to 6 hours, depending on width. Each column shows the hour (19時 = temperature at 19:00, rain from 19:00 to 20:00), weather, temperature, and
  rain amount in mm when rain is expected, otherwise the chance of rain. Same Open-Meteo data as the PWA (JMA MSM in Japan, best match elsewhere).
  It is fetched at most every 30 minutes (two small JSON requests in parallel, also after a failure), only when a widget is big enough to show it, and hides itself if no forecast newer than 6 hours is available.
- Open the app to update your location or change the map size (130 km across by default).

## How it refreshes

- Every 5 minutes, using a non-wakeup alarm. It never wakes the phone (the system's own periodic
  widget update is turned off), so while the screen is off updates pause, and the widget catches
  up as soon as you turn the screen on. The alarm is set again after a reboot or an app update.
- Unchanged radar frames are skipped. If some radar tiles fail to load, the label says "partial"
  and the next refresh tries again, so gaps are never mistaken for "no rain".
- A refresh gives up after about 25 seconds on a bad connection and shows "tap to retry". Base map tiles are cached for 30 days, so each refresh
  downloads one small JSON file and a handful of radar tiles (tens of KB).
- Some phones (Xiaomi, OPPO, etc.) kill background apps aggressively. If the widget stops
  updating, set the app's battery usage to "Unrestricted".

## Location

The location is saved when you open the app (coarse location only), and the widget redraws right
away if you have moved. Android doesn't give location to apps in the background, so after travelling,
open the app once to move the widget.

## Building

GitHub Actions (`.github/workflows/android.yml`) builds the APK on every push that touches
`android/` and publishes it as the `android-latest` release. Locally: `gradle -p android assembleRelease`
with JDK 17 and the Android SDK.

Only pushes to `main` publish the release; other branches just build an unsigned check APK.
The signing key lives in two repository secrets, `ANDROID_KEYSTORE_B64` (the base64 keystore,
alias `sideload`) and `ANDROID_KEYSTORE_PASSWORD`. Keep the same key forever: a different key
means uninstalling the app before the next install.
