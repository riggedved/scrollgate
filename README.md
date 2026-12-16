# ScrollGate

Instagram without the endless scroll, for Android.

ScrollGate is a small accessibility-service app that watches which Instagram screen is open and limits only the parts built for doomscrolling. You keep a daily scroll budget; once it's used up, those parts are blocked for the rest of the day.

| Always allowed | Uses scroll time, then blocked |
|---|---|
| DMs and Instants | Home feed (covered below the stories row) |
| Reels sent to you in DMs | Reels tab (blacked out, sound muted) |
| Stories | Explore grid (covered below the search bar) |
| Profiles, search, posting | Swiping to more reels after one you were sent (goes back to the chat) |

- **Daily budget:** 10 minutes by default; resets at midnight. A small chip shows the time left while you scroll.
- **No cheating in the moment:** lowering the limit applies right away; raising it starts tomorrow.
- **Private:** no internet permission. It stores only your daily scroll time on the phone. Android sends it events from Instagram only, and it reads only Instagram's screen; for other apps it sees nothing but the fact that a non-Instagram window is in front.
- **Language independent:** screens are detected by Instagram's internal view IDs, not by on-screen text.

## Install

Download `ScrollGate.apk` from [Releases](../../releases).

Google Play Protect blocks sideloaded apps that use Accessibility when they're installed from a browser, WhatsApp or a file manager. Installing over USB with ADB works:

```
adb install -r ScrollGate.apk
```

Then open ScrollGate, tap **Open Accessibility settings** and turn it on. If the switch is greyed out (Android 13+): Settings → Apps → ScrollGate → ⋮ → **Allow restricted settings**.

## Build

Needs the Android SDK (platform 36, build-tools 36.0.0) and a JDK. No Gradle: `build.ps1` calls aapt2, javac, d8, zipalign and apksigner directly.

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

The first build creates a signing key in `keystore/` (git-ignored). Keep it: updates must be signed with the same key to install over the old version.

## How it works

`GateService` reads Instagram's view tree on each screen change and classifies the screen:

- `HOME_FEED`: Home tab selected, no back button
- `EXPLORE_GRID`: Search tab selected, search bar not in use
- `REELS_TAB`: full-screen reels viewer with the Reels tab selected
- `SINGLE_REEL` / `REEL_SWIPED`: reels viewer opened from anywhere else, before / after a swipe

Time on scroll screens comes out of the daily budget. Overlays are `TYPE_ACCESSIBILITY_OVERLAY` windows, so no "draw over other apps" permission is needed.

Instagram changes its layout often. If a screen is detected wrong, turn on **Show debug info on Instagram** in the app, open that screen, then use **Copy last Instagram screen info** to get the view IDs.

Tested with Instagram 459 on Android 17.

## License

MIT
