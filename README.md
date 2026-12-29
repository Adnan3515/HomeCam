# AF Cam

**One Android app for a Hikvision NVR and its IP cameras, at home and away.**
At home it talks straight to the recorder over Wi-Fi, which is fast, full quality and needs no cloud. Away from home it goes through the EZVIZ cloud on mobile data. It switches between the two by itself.

AF Cam replaces using two apps (Hik-Connect on Wi-Fi and EZVIZ on mobile data). It adds an NVR-style playback screen, almost every recorder setting, and **Workers**: people who may only view chosen cameras, only on the home network.

> **Download:** [`apk/AFCam.apk`](apk/AFCam.apk) (or from the [**Releases**](../../releases/latest) page) and install it on an Android phone (Android 7.0 or newer).
> The first time it opens, the app asks for an **install code**. Ask the owner for it.

---

## Screenshots

<table>
<tr>
<td align="center"><img src="docs/screenshots/home.png" width="220" alt="Home"><br><b>Home</b><br>every camera at a glance</td>
<td align="center"><img src="docs/screenshots/live.png" width="220" alt="Live View"><br><b>Live View</b><br>sound, talk, record, PTZ</td>
<td align="center"><img src="docs/screenshots/playback.png" width="220" alt="Playback"><br><b>Playback</b><br>several cameras in sync</td>
</tr>
<tr>
<td align="center"><img src="docs/screenshots/settings.png" width="220" alt="Recorder Settings"><br><b>Recorder Settings</b><br>the recorder's own menu</td>
<td align="center"><img src="docs/screenshots/schedule.png" width="220" alt="Recording Schedule"><br><b>Recording Schedule</b><br>types marked by letter and colour</td>
<td align="center"><img src="docs/screenshots/cameras.png" width="220" alt="IP Cameras"><br><b>IP Cameras</b><br>add, edit, activate</td>
</tr>
<tr>
<td align="center"><img src="docs/screenshots/delete.png" width="220" alt="Delete Recordings"><br><b>Delete Recordings</b><br>one camera or all</td>
<td align="center"><img src="docs/screenshots/worker.png" width="220" alt="Worker Phone"><br><b>Worker Phone</b><br>only the assigned cameras</td>
<td align="center"><img src="docs/screenshots/install-code.png" width="220" alt="Install Code"><br><b>Install Code</b><br>asked once on each phone</td>
</tr>
</table>

<sub>Real app screens drawn on a computer with a made-up recorder. The video boxes are empty on purpose. There is also a <a href="docs/screenshots/home-dark.png">dark theme</a>.</sub>

---

## Contents
- [Screenshots](#screenshots)
- [What it does](#what-it-does)
- [How it works](#how-it-works)
- [Workers](#workers)
- [Security](#security)
- [Updates](#updates)
- [Setting up](#setting-up)
- [Building from source](#building-from-source)
- [Limits](#limits)

---

## What it does

### Live View
- Grid of 1, 4 or 9 cameras with live previews. Tap one for full screen.
- HD/SD, sound, two-way talk, pan/tilt/zoom, snapshot, and recording to the phone.
- Hide cameras you don't need, rename them, and **drag cameras into any order** (Home → ⋮ → Arrange Cameras).
- Pinch or double tap to zoom, in Live View and Playback.
- Video that stops reconnects by itself, and can be reloaded by hand. The loading percentage shows real progress.
- Step to the previous or next camera in full screen.

### Playback
- **1 / 4 / 8 / 9 / 16** windows. Tick several cameras and they play the same moment together.
- **Month calendar** that marks the days with recordings.
- **24-hour time bar** that zooms (30 min, 1 h, 2 h, 6 h, 24 h): blue for continuous recording, red for motion, orange for alarm. Tap or drag to jump to a time.
- Back and Forward 30 s, Select Time, Pause, speeds from ×1/4 to ×16, full screen.
- **Normal / Event** tabs: the Event tab lists motion and alarm clips, with filters.
- Snapshot and save a clip to the phone.

### Recorder Settings
Almost everything in the recorder's web page, in the app:

| Group | Examples |
|---|---|
| System | device info, time, users, ONVIF users, password-reset email, maintenance, logs, firmware |
| Network | TCP/IP, ports, DDNS, email, platform access (EZVIZ QR code and unbind) |
| Cameras | add, remove, change IP address, activate, change camera passwords, swap channels, H.265 |
| Video / Image | streams, OSD, display, privacy masks |
| Events | motion (with an area editor on a live picture), tampering, video loss, recorder problems, actions, detection schedules |
| Storage | recording schedules (weekly and holiday), hard drives, drive health, bad sectors, network drives |

Changes are sent only when you tap **Save**, and leaving a page with unsaved changes asks first.
Format, reboot, reset and firmware ask you to type a confirmation word and scan your fingerprint.

### Delete Recordings
- **Per camera:** keep only N days, or **Delete All**. AF Cam stops showing that camera's old video at once, while the recorder erases it from the disk. A progress bar shows how much has been erased.
- **Everything:** format the disk.

### Other
Events with pictures, background notifications, an in-app gallery, **Online Users** (which workers have the app open now), light and dark themes, searching the Wi-Fi network for the recorder, and blocking a camera so other devices can't see it.

---

## How it works

```
                 ┌──────────── home Wi-Fi ────────────┐
   Phone ────────┤  Hikvision HCNetSDK (port 8000)    ├──► NVR ──► IP cameras
  (AF Cam)       │  + ISAPI over the SDK / web port   │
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

## Workers

For staff who should only **view some cameras, and only at home**.

1. **Owner's phone:** Settings → **Workers**.
   - Make Worker Types, for example "Guard" with 12 cameras and "Helper" with 6.
   - Add each worker and choose their type.
2. AF Cam creates a **user on the recorder** for each worker. That user can only view those cameras: no Recorder Settings, PTZ or Talk. **The recorder itself enforces this**, so it holds whatever app the worker uses.
   - Playback is off. The owner can turn it on for a Worker Type, for chosen cameras, and turn it off again.
3. **Worker's phone:** install AF Cam, enter the install code, then choose **Worker — Scan Code** and scan the QR code shown on the owner's phone.
   - If their phone can't scan, choose **Worker — Type Code** and type the short code shown under the QR code.
4. The worker's app has no settings. It shows only their cameras, and only on the home network unless you allow more.
5. **Mobile Access (optional, off by default):** Workers → the worker → **Mobile Access**. That worker can then also view their cameras over mobile data or other Wi-Fi, through EZVIZ. They get their own EZVIZ sub-account, limited to their cameras, and never your EZVIZ login. Their phone receives access while AF Cam is open on both phones on the home Wi-Fi, and renews it the same way at least once a week.

Changing a type's cameras updates every worker of that type. **New Password** cuts off a lost phone. **Delete Worker** removes the worker's recorder login.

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
| Tap-jacking | Taps are ignored while another app draws over AF Cam. |
| Dangerous actions | Format, reboot, reset and firmware ask for a typed word and a fingerprint. |

---

## Network Performance

AF Cam uses the network the phone is connected to and never swaps it for another one because it is slow. At home it stays on the direct connection to the recorder, however weak the Wi-Fi is. On mobile data it uses EZVIZ.

- A single large camera starts in HD when the network carries it, and changes to SD and back by itself.
- Several cameras use their light preview stream and start in order.
- **Settings → Network Performance** shows the response time, speed and interruptions, and has the settings for quality, data and buffering.
- **Reduce Previews** on that page lowers the bitrate limit of the recorder's preview streams. Recordings don't change. This helps most on weak Wi-Fi and mobile data.

To measure: `tools/speed.sh` runs the player on a phone; `tools/slow_relay.py` imitates a slow or interrupted network.

## Updates

The owner's phone checks this repository's latest release once a day, or with **Settings → App Updates → Check**. It installs an update only if the update file is signed with the same key as the installed app, and Android asks before installing. Worker phones are updated by hand.

To publish a version: raise `versionCode` and `versionName`, build, run `tools/MakeRelease.java`, and attach `AFCam.apk`, `update.json` and `update.json.sig` to a GitHub release. Keep the signing key safe: without it, installed apps can't be updated.

---

## Setting up (owner)

1. Install the APK and enter the install code. Choose **Owner — Set Up Recorder**.
2. **Recorder:** tap *Scan Wi-Fi*, pick the recorder, enter the admin password and tap *Test*.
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
./gradlew testReleaseUnitTest  # tests; pictures of every screen go to app/build/screens
```

- **Main libraries:** EZVIZ Open Platform SDK 5.34 (with Hikvision HCNetSDK and PlayM4), OkHttp, Gson, ZXing, zxing-cpp, AndroidX CameraX, AndroidX Biometric and WorkManager.
- **Toolchain:** Kotlin 2.2, AGP 8.13. Screens are built with Android Views (no Compose).
- **Signing:** the published APK is signed with a development key. Use your own key for wider distribution.

### Design and wording
Colours, sizes and text styles come from `design-tokens/` (`python tools/make_tokens.py`), icons from `tools/make_icons.py`. The rules are in [DESIGN_SYSTEM.md](DESIGN_SYSTEM.md) and [NAMING_AND_CONTENT_RULES.md](NAMING_AND_CONTENT_RULES.md), the known differences in [docs/DESIGN_EXCEPTIONS.md](docs/DESIGN_EXCEPTIONS.md). `DesignRulesTest` checks new code against them.

### Project layout
```
app/src/main/java/com/afcam/viewer/
├── Connection.kt        Wi-Fi or cloud, camera list
├── LocalApi.kt          recorder: SDK login, ISAPI, search, users
├── CloudApi.kt          EZVIZ cloud
├── CamPlayer.kt         one player for LAN and cloud, live and playback
├── HikPlayback.kt       LAN playback (HCNetSDK + PlayM4)
├── Workers.kt           workers, QR and typed codes
├── WorkerCloud.kt       Mobile Access of workers
├── Access.kt            what a worker phone may do
├── Presence.kt          online users
├── Updater.kt           app updates
├── Prefs.kt, Secrets.kt settings and encrypted secrets
├── rec/                 recorder settings screens (ISAPI forms, schedules, areas…)
└── ui/                  home grid, live, playback, storage, workers, lock screens
```

---

## Limits
- **Deleting one camera's video:** the recorder can't erase one camera's video instantly; the shortest setting is 1 day. AF Cam hides the deleted video at once, and the recorder erases it within about 24 hours. Formatting the disk erases everything immediately.
- **Firmware:** recorder settings were built for the DS-7632NI-K2. Other Hikvision recorders work if their firmware offers the same ISAPI addresses.
- **Cloud live view** depends on your EZVIZ developer plan.

AF Cam is an independent project. It is not made or endorsed by Hikvision or EZVIZ.
