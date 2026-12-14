# HomeCam

One Android app for the Hikvision NVR. It replaces Hik-Connect (on home Wi-Fi) and EZVIZ (on mobile data).

## How it connects
- **Home Wi-Fi:** the app connects straight to the NVR with Hikvision's own network SDK. This route is fast, gives full quality and doesn't use the cloud.
- **Mobile data or away from home:** the app goes through the EZVIZ cloud using the official EZVIZ Open Platform SDK.
- **Auto** mode (on the home screen) picks the route by itself and switches when the phone changes network. You can also force **Wi-Fi** or **Cloud**.

## Features
Live grid (1/4/9), full-screen live view, HD/SD, sound, two-way talk, PTZ and zoom, snapshots, and recording to the phone (saved to Pictures/HomeCam and Movies/HomeCam).
Playback from the NVR's disk with a 24-hour timeline, date picker, go-to-time, pause, speeds from 1/4× to 16×, snapshots and saving clips.
Alarm and motion events with pictures, arm/disarm, background alarm notifications, an in-app gallery, LAN scan to find the NVR, NVR info and reboot, and disk status.

## One-time setup (Settings)
1. **Recorder:** tap *Scan Wi-Fi* and pick the ★ RECORDER entry (DS-7632NI-K2). Then enter the NVR's admin password and tap *Test*.
2. **EZVIZ cloud:** sign in with your normal EZVIZ account at the developer site for your account's region. For Asia and the Middle East that's https://isgpopen.ezviz.com/console/home.html; Europe uses `ieuopen`, India `iindiaopen` and North America `iusopen`. Go to Account Settings → Appkey management and copy the **AppKey** and the **Secret** (press *Check* to show it). Paste them into the app and tap *Save & test*; the app works out the region by itself.
   Note: EZVIZ's developer plan is reported to be free for only 120 days, after which cloud live video needs a paid plan. A free alternative is a VPN such as Tailscale, which lets the Wi-Fi route work from anywhere.
3. If the video is encrypted, enter the 6-letter **verification code** printed on the NVR's label.

## Build
`gradlew assembleDebug` builds `app/build/outputs/apk/debug/app-debug.apk`. You need JDK 17+ and the Android SDK.
