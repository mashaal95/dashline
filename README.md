# Dashline

Google Maps on a Yamaha NaviLite (StreetCross) TFT dash, through Android Auto. No ADB, no Wi-Fi,
no screen lock: Dashline acts as an Android Auto head unit on the phone itself
(Android Auto's "head unit server", 127.0.0.1:5277), decodes the projected Maps picture, and
streams it to the dash over Bluetooth with the turn-by-turn panel filled from Android Auto's
instrument-cluster feed.

## One-time setup
1. Pair the bike's dash (YCCU…) in Bluetooth settings.
2. Android Auto settings → tap **Version** 10× → developer mode.
3. Android Auto ⋮ → **Start head unit server** (again after every phone restart).
4. Open Dashline → **Start ride**.

## How it fits together
```
Google Maps ─▶ Android Auto ──TLS/H.264──▶ aa/AndroidAutoLink ─▶ AaVideoDecoder (YUV→480x240 JPEG)
                     └─ nav cluster feed ─▶ AaNavigationBridge ─▶ NavigationState
ride/DashFrameSource (map, or our own turn card) ─▶ dash/DashEngine ──NaviLite/RFCOMM──▶ dash
```
- `aa/` Android Auto head unit: transport (framing + TLS), session, video decoder, nav feed.
- `dash/` NaviLite protocol: codec, handshake, stop-and-wait image streaming.
- `ride/` foreground service, auto-start on bike connect, turn-card fallback.
- `ui/` Compose UI.

## Build
`./gradlew :app:assembleRelease` → `app/build/outputs/apk/release/app-release.apk` (R8-minified,
signed with the local debug key). The Android Auto head unit certificate must be present at
`app/src/main/assets/aa/` (`cert.pem`, `key.pem`; the public desktop-head-unit certificate).

## License
Derived from Pillion. PolyForm Noncommercial 1.0.0 — see LICENSE.md.

Required Notice: Copyright 2026 the Pillion authors.

Third-party: dash frames are encoded with [libjpeg-turbo](https://libjpeg-turbo.org) 3.1.0
(IJG and Modified BSD licences). This software is based in part on the work of the Independent JPEG
Group. The full notices ship in the APK at `assets/licenses/libjpeg-turbo.txt`.
