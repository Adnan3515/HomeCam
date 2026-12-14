# HomeCam

**One Android app for a Hikvision NVR and its IP cameras, at home and away.**
At home it talks straight to the recorder over Wi-Fi, which is fast, full quality and needs no cloud. Away from home it goes through the EZVIZ cloud on mobile data. It switches between the two by itself.

HomeCam replaces using two apps (Hik-Connect on Wi-Fi and EZVIZ on mobile data). It adds an NVR-style playback screen, almost every recorder setting, and **workers**: people who may only watch live video of chosen cameras, only on the home network.

> **Download:** [`apk/HomeCam.apk`](apk/HomeCam.apk) (or from the [**Releases**](../../releases/latest) page) and install it on an Android phone (Android 7.0 or newer).
> The first time it opens, the app asks for an **install code**. Ask the owner for it.

---

## Screenshots

<table>
<tr>
<td align="center"><img src="docs/screenshots/home.svg" width="220"><br><b>Home</b> – all cameras, Wi-Fi or cloud</td>
<td align="center"><img src="docs/screenshots/live.svg" width="220"><br><b>Live view</b> – sound, talk, record, PTZ</td>
<td align="center"><img src="docs/screenshots/playback.svg" width="220"><br><b>Playback</b> – several cameras in sync</td>
</tr>
<tr>
<td align="center"><img src="docs/screenshots/calendar.svg" width="220"><br><b>Calendar &amp; events</b></td>
<td align="center"><img src="docs/screenshots/settings.svg" width="220"><br><b>Recorder settings</b></td>
<td align="center"><img src="docs/screenshots/delete.svg" width="220"><br><b>Delete recordings</b></td>
</tr>
<tr>
<td align="center"><img src="docs/screenshots/workers.svg" width="220"><br><b>Workers</b> – live-only users</td>
<td align="center"><img src="docs/screenshots/worker-code.svg" width="220"><br><b>Worker QR / typed code</b></td>
<td align="center"><img src="docs/screenshots/install-code.svg" width="220"><br><b>Install code</b></td>
</tr>
</table>

<sub>Drawings of the app's screens. The video boxes are left empty on purpose, and the camera and worker names and codes are examples.</sub>

---

## Contents
- [Screenshots](#screenshots)
- [What it does](#what-it-does)
- [How it works](#how-it-works)
- [Workers (live-only users)](#workers-live-only-users)
- [Security](#security)
- [Setting up](#setting-up)
- [Building from source](#building-from-source)
- [Limits](#limits)

---

## What it does

### Live view
- Grid of 1, 4 or 9 cameras with live previews. Tap one for full screen.
- HD/SD, sound, two-way talk, pan/tilt/zoom, snapshot, and recording to the phone.
- Hide cameras you don't need, rename them, and **drag cameras into any order** (⋮ → Arrange cameras).
- Step to the previous or next camera in full-screen view.

### Playback, like the recorder's own screen
- **1 / 4 / 8 / 9 / 16** windows. Tick several cameras and they play the same moment together.
- **Month calendar** that marks the days with recordings.
- **24-hour time bar** that zooms (30 min, 1 h, 2 h, 6 h, 24 h): blue for continuous recording, red for motion, orange for alarm. Tap or drag to jump to a time.
- Back and forward 30 s, pause, speeds from ×1/4 to ×16, full screen.
- **Normal / Event** tabs: the Event tab lists motion and alarm clips, with filters.
- Snapshot and save a clip to the phone.

### Recorder settings
Almost everything in the recorder's web page, in the app:

| Group | Examples |
|---|---|
| System | device info, time, users, ONVIF users, password-reset email, maintenance, logs, firmware |
| Network | TCP/IP, ports, DDNS, email, platform access (EZVIZ QR code and unbind) |
| Cameras | add, delete, edit IP, activate, change camera passwords, sort channels, H.265 |
| Video / image | streams, OSD, display, privacy masks |
| Events | motion (with an area editor drawn on a live snapshot), tamper, video loss, exceptions, linkage, arming schedules |
| Storage | recording schedules (weekly and holiday), HDD management, S.M.A.R.T., bad-sector test, advanced storage |

Changes that can't be undone (format, reboot, factory reset) ask you to type a confirmation word and scan your fingerprint.

### Deleting recordings
- **Per camera:** keep only N days, or **Delete all**. HomeCam stops showing that camera's old video at once, while the recorder erases it from the disk. A progress bar shows how much has been erased.
- **Everything:** format the disk.

### Other
Alarm and motion events with pictures, background alarm notifications, in-app gallery, searching the Wi-Fi network for the recorder, and blocking a camera so other devices can't see it.

---

## How it works

```
                 ┌──────────── home Wi-Fi ────────────┐
   Phone ────────┤  Hikvision HCNetSDK (port 8000)    ├──► NVR ──► IP cameras
  (HomeCam)      │  + ISAPI over the SDK / web port   │
                 └────────────────────────────────────┘
        │
        └──────── mobile data ──► EZVIZ Open Platform SDK ──► EZVIZ cloud ──► NVR
```

- **Choosing the route** (`Connection.kt`): on Wi-Fi the app first tries the recorder directly. On mobile data it goes straight to the cloud. Network changes are picked up automatically. The last camera list is remembered, so the app opens instantly.
- **On the home network** (`LocalApi.kt`, `HikPlayback.kt`): Hikvision's HCNetSDK (bundled in the EZVIZ SDK) handles login, live video, playback by time, recording and snapshots.
  - Settings use the recorder's **ISAPI** (the same XML interface as its web page), sent through the SDK connection.
  - User accounts and permissions go through the web port with a digest login, because the SDK connection won't change them.
- **In the cloud** (`CloudApi.kt`): the EZVIZ SDK handles live view, playback, talk and alarms with an AppKey and Secret.
- **Recorder settings** (`rec/`): each settings tab maps to one ISAPI address.
  - A generic form engine draws switches, lists and fields from the recorder's own XML and capability lists.
  - Special editors handle schedules, linkage and areas.
- **Playback** (`ui/PlaybackActivity.kt`, `ui/PlaybackViews.kt`): one player per window, all started at the same time. The calendar reads the recorder's monthly recording summary.

---

## Workers (live-only users)

For staff who should only **watch live video of some cameras, and only at home**.

1. **Owner's phone:** ⋮ → **Workers**.
   - Make worker types, for example "Guard" with 12 cameras and "Helper" with 6.
   - Add each worker and choose their type.
2. HomeCam creates a **user on the recorder** for each worker. That user can only watch live video of those cameras: no playback, no settings, no pan/tilt, no talk. **The recorder itself enforces this**, so it holds whatever app the worker uses.
3. **Worker's phone:** install HomeCam, enter the install code, then choose **Worker – scan code** and scan the QR code shown on the owner's phone.
   - If their phone can't scan, choose **Worker – type code** and type the short code shown under the QR code.
4. The worker's app has no menu, no playback and no settings. It shows only their cameras, and only on the home Wi-Fi; it never uses the cloud.

Changing a type's cameras updates every worker of that type. **New password** cuts off a lost phone. **Delete** removes the worker's recorder login.

---

## Security

| Protection | What it does |
|---|---|
| Install code | Asked once on every phone. Only a salted hash of it is in the app. Wrong guesses make you wait longer each time. |
| Fingerprint lock | Optional. The app asks for a fingerprint or the phone PIN when it opens. |
| Encrypted secrets | Recorder and camera passwords, the EZVIZ secret and tokens are encrypted with a key in the phone's hardware keystore. |
| No backups | App data is excluded from cloud and USB backups. The release build can't be debugged, so its data can't be read over USB. |
| Screenshots blocked | Screens can't be captured or recorded, and don't show in the recent-apps preview (unless the owner allows it). |
| Network | Encrypted connections only, except for the home recorder and the EZVIZ addresses that need plain HTTP. |
| Tap-jacking | Taps are ignored while another app draws over HomeCam. |
| Dangerous actions | Format, reboot, reset and firmware ask for a typed word and a fingerprint. |

---

## Setting up (owner)

1. Install the APK and enter the install code. Choose **Owner – set up the recorder**.
2. **Recorder:** tap *Scan Wi-Fi*, pick the ★ RECORDER entry, enter the admin password and tap *Test*.
3. **EZVIZ cloud (for mobile data):** sign in at the EZVIZ developer site for your region.
   - Asia and the Middle East: `isgpopen.ezviz.com`. Europe: `ieuopen`. India: `iindiaopen`. North America: `iusopen`.
   - Copy the **AppKey** and **Secret** into the app and tap *Save & test*. The app works out the region by itself.
4. If the video is encrypted, enter the 6-letter **verification code** from the recorder's label.

The EZVIZ developer plan is reported to be free for a limited time only. A VPN such as Tailscale is a free way to use the Wi-Fi route from anywhere.

---

## Building from source

You need JDK 17+ and the Android SDK (compileSdk 36).

```bash
./gradlew assembleRelease     # app/build/outputs/apk/release/app-release.apk
```

- **Main libraries:** EZVIZ Open Platform SDK 5.34 (with Hikvision HCNetSDK and PlayM4), OkHttp, Gson, ZXing, AndroidX Biometric and WorkManager.
- **Toolchain:** Kotlin 2.2, AGP 8.13. Screens are built with Android Views (no Compose).
- **Signing:** the published APK is signed with a development key. Use your own key for wider distribution.

### Project layout
```
app/src/main/java/com/homecam/viewer/
├── Connection.kt        Wi-Fi or cloud, camera list
├── LocalApi.kt          recorder: SDK login, ISAPI, search, users
├── CloudApi.kt          EZVIZ cloud
├── CamPlayer.kt         one player for LAN and cloud, live and playback
├── HikPlayback.kt       LAN playback (HCNetSDK + PlayM4)
├── Workers.kt           live-only users, QR and typed codes
├── Prefs.kt, Secrets.kt settings and encrypted secrets
├── rec/                 recorder settings screens (ISAPI forms, schedules, areas…)
└── ui/                  home grid, live, playback, storage, workers, lock screens
```

---

## Limits
- **Deleting one camera's video:** the recorder can't erase one camera's video instantly; the shortest setting is 1 day. HomeCam hides the deleted video at once, and the recorder erases it within about 24 hours. Formatting the disk erases everything immediately.
- **Firmware:** recorder settings were built for the DS-7632NI-K2. Other Hikvision recorders work if their firmware offers the same ISAPI addresses.
- **Cloud live view** depends on your EZVIZ developer plan.

HomeCam is an independent project. It is not made or endorsed by Hikvision or EZVIZ.
