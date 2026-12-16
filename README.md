# ScrollGate

Instagram without the endless scroll, for Android.

ScrollGate is a small accessibility-service app that watches which Instagram screen is open and limits only the parts built for doomscrolling. You get a daily scroll budget. Once it's used up, those parts stay blocked for the rest of the day, and everything else in Instagram keeps working.

| Always open | Uses scroll time, then blocked |
|---|---|
| DMs and Instants | Home feed: covered below the stories row |
| Reels sent to you in DMs | Reels tab: blacked out, sound muted |
| Stories | Explore: covered right below the search bar |
| Profiles, search, posting | Swiping on to more reels after one you were sent |

## Features

- **Daily budget:** 10 minutes by default, resets at midnight. While you're on a limited screen, a small chip shows the time left (`⏳ 4:32 left today`).
- **Custom minutes:** type any daily limit (0–600), or use − / + in steps of 5.
- **No cheating in the moment:** lowering the limit applies right away. Raising it starts tomorrow.
- **Clean blocks:** the black cover leaves Instagram's nav pill usable, so you can always switch tabs. It appears the moment you tap a tab, and it's gone within about ¼ second of leaving Instagram.
- **Sent reels play clean:** nothing covers a reel someone sent you. With no scroll time left, swiping on to the next reel takes you back to the chat with a short *Can't watch more reels today* message.
- **Minimal app screen:** a Notion-style page with light and dark mode, a live counter and progress bar, and everything on one screen.
- **Private:** no internet permission, and the only thing it stores is your daily scroll time. Android sends it events from Instagram only, and it reads only Instagram's screen. For other apps it learns only that a non-Instagram window is in front.
- **Language independent:** screens are detected by Instagram's internal view IDs, not by on-screen text.

## Install

Download `ScrollGate.apk` from [Releases](../../releases).

Google Play Protect blocks sideloaded apps that use Accessibility when they're installed from a browser, WhatsApp or a file manager. Installing over USB with ADB works:

```
adb install -r ScrollGate.apk
```

Then open ScrollGate, tap the red **ScrollGate is off** callout and turn ScrollGate on. If the switch is greyed out (Android 13+), go to Settings → Apps → ScrollGate → ⋮ → **Allow restricted settings**.

Updating with `adb install -r` keeps your settings and today's timer.

## Emergency

- **Pause it:** Settings → Accessibility → ScrollGate → off. The block goes away at once, and your timer is kept. Turn it back on when you're done.
- **Reset the timer:** Settings → Apps → ScrollGate → Storage → **Clear storage**. Android also turns the service off when you do this, so open ScrollGate and turn it on again. After a reset, the first limit you set applies right away.

## Build

Needs the Android SDK (platform 36, build-tools 36.0.0) and a JDK. There's no Gradle: `build.ps1` calls aapt2, javac, d8, zipalign and apksigner directly.

```powershell
powershell -ExecutionPolicy Bypass -File .\build.ps1
```

The first build creates a signing key in `keystore/` (git-ignored). Keep it, because updates must be signed with the same key to install over the old version. Bump `--version-code` in `build.ps1` for each release.

## How it works

`GateService` is limited to Instagram (`android:packageNames`). On each Instagram screen change it reads the view tree on a background thread, one read at a time, and sorts the screen into one of these:

- `HOME_FEED`: Home tab selected, or the Home top bar / stories row on screen, with no back button
- `EXPLORE_GRID`: Search tab selected, search bar not in use
- `REELS_TAB`: full-screen reels viewer opened from the Reels tab
- `SINGLE_REEL` / `REEL_SWIPED`: reels viewer opened from anywhere else, before and after a swipe

Tab taps are handled straight from the click event, using positions remembered from earlier reads, so the block doesn't wait for Instagram's UI thread. Leaving Instagram is detected from the window list (is an Instagram window active?), checked every 250 ms while Instagram is open. Time on limited screens comes out of the daily budget. Overlays are `TYPE_ACCESSIBILITY_OVERLAY` windows, so no "draw over other apps" permission is needed.

Instagram changes its layout often. If a screen is detected wrong, open **Troubleshooting** in the app, turn on **Show debug info on Instagram**, open that screen, then tap **Copy last Instagram screen info** to get the view IDs.

Tested with Instagram 459 on Android 17.

## License

MIT
