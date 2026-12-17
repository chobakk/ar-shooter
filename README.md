# AR Shooter (working title)

Native Android AR shooter (Kotlin + ARCore). Version 1 works fully offline.

## Install on your phone (Galaxy S23 FE)
1. Open this repository's **Releases** page on your phone and download the newest `ArShooter-*.apk`.
2. Tap the downloaded file. If Android asks, allow "Install unknown apps" for your browser or Files app.
3. Open **AR Shooter**. Allow the camera. If asked, install/update "Google Play Services for AR".

## How to play (Phase 0 prototype)
- Follow the calibration screen: point at the floor, sweep slowly until the blue area fills the bar, tap START.
  Tap CALIBRATE at the top anytime to redo it, or SKIP to let the game guess the floor.
- Enemies walk in from in front of you. Aim with the crosshair by moving the phone, hold **FIRE**.
- When an enemy flashes red it is about to shoot: step sideways (about half a metre) or crouch to dodge.
- Headshots do double damage. XP and level are saved on the phone. The shotgun unlocks at level 8.
- Arrows at the screen edge point to enemies you can't see (red = about to shoot).

## Build
Every push builds the APK on GitHub Actions (`.github/workflows/build.yml`); pushes to `main` publish it on Releases.
Locally: Android SDK + JDK 17, then `gradle :app:assembleDebug`. Game logic tests: `gradle :app:testDebugUnitTest`.
