# 雨雲 Radar widget (Android)

A tiny native app whose main job is a home screen widget showing the latest
JMA rain radar around you on a GSI base map. No Play Store, no ads, no tracking.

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
- Bottom-left label: time of the radar image. "RainViewer" appears when JMA was unreachable and the fallback was used.
- Open the app to update your location or change the map size (130 km across by default).

## How it refreshes

- Every 5 minutes, using a non-wakeup alarm. It never wakes the phone, so while the screen is
  off (Doze) updates pause, and the widget catches up as soon as you turn the screen on.
- Unchanged radar frames are skipped. Base map tiles are cached for 30 days, so each refresh
  downloads one small JSON file and a handful of radar tiles (tens of KB).
- Some phones (Xiaomi, OPPO, etc.) kill background apps aggressively. If the widget stops
  updating, set the app's battery usage to "Unrestricted".

## Location

The location is saved when you open the app (coarse location only). In the background the widget
also uses the phone's last known location if Android allows it, which keeps it roughly current.

## Building

GitHub Actions (`.github/workflows/android.yml`) builds the APK on every push that touches
`android/` and publishes it as the `android-latest` release. Locally: `gradle -p android assembleRelease`
with JDK 17 and the Android SDK.

The APK is signed with `android/sideload.jks` (password `jmaradar`), committed on purpose so every
build can update the previous install. It is only meant for personal sideloading.
