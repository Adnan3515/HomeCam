# AF Cam — Naming And Content Rules

**Document:** `NAMING_AND_CONTENT_RULES.md`  
**Product:** AF Cam  
**Platform:** Android  
**Status:** Mandatory UI content standard  
**Version:** 1.0.0  
**Applies To:** Every screen, menu, button, dialog, notification, permission prompt, worker view, setup flow, and future feature

---

## 1. Purpose And Authority

This document defines the mandatory naming, terminology, capitalization, and user-facing writing rules for AF Cam.

AF Cam is an Android application for viewing and managing a Hikvision NVR and its connected IP cameras. It supports direct access on the home Wi-Fi network and EZVIZ cloud access away from home, with automatic route selection. It also includes synchronized multi-camera playback, recorder settings, recording management, alarms, and restricted live-only worker accounts.

All developers, designers, translators, and AI coding agents must follow this document whenever they create, modify, or review visible UI content.

### Authority Order

When wording conflicts, use this order:

1. This `NAMING_AND_CONTENT_RULES.md`.
2. `DESIGN_SYSTEM.md`.
3. Existing approved AF Cam terminology and shared components.
4. Feature-specific specifications.
5. Individual screen implementation.

A feature may add terminology only when its meaning is clear and it is approved for the shared glossary.

---

## 2. Core Writing Principles

Every visible string must be:

- Clear, concise, professional, and grammatically correct.
- Understandable to a non-technical camera owner.
- Consistent across setup, live view, playback, settings, and notifications.
- Honest about the current connection route and actual device state.
- Specific about the affected camera, recorder, recording, or account when risk is involved.
- Short enough to scan quickly, without removing information needed to make a safe decision.

Prefer direct language. Do not use marketing slogans, jokes, decorative copy, or vague technical language.

**Golden Rule:** A user must understand what a control does, what state the system is in, and what will happen before approving a consequential action.

---

## 3. Capitalization — Pascal Case

Use **Pascal Case / Title Case** for visible UI names: capitalize the first letter of each meaningful word.

Apply this consistently to:

- Screen and page titles.
- Navigation items and tabs.
- Buttons and menu actions.
- Field labels and section headings.
- Dialog titles and action labels.
- Camera and recorder management actions.
- Notification titles and status labels.

Examples:

| Preferred | Avoid |
|---|---|
| Live View | Live view |
| Playback | playback |
| Recorder Settings | Recorder settings |
| Arrange Cameras | Arrange cameras |
| Delete Recordings | Delete recordings |
| Connection Lost | Connection lost |
| Worker Access | Worker access |
| Save Changes | Save changes |

### Exceptions

Do not alter the spelling of:

- Brand and product names: `AF Cam`, `Hikvision`, `EZVIZ`.
- Protocols and technical standards: `ONVIF`, `ISAPI`, `TCP/IP`, `H.265`.
- Established abbreviations: `NVR`, `IP`, `HD`, `SD`, `PTZ`, `QR`.
- Technical identifiers, URLs, email addresses, firmware versions, IP addresses, MAC addresses, and code values.
- User-created camera, worker, or recorder names.

Do not force every word in a sentence, paragraph, or notification body into Title Case. Use normal sentence grammar for explanatory text.

---

## 4. Canonical Product Terminology

Use the following terms exactly and consistently.

| Concept | Approved Term | Do Not Alternate With |
|---|---|---|
| Application | AF Cam | AFCam, AF-Cam, HomeCam |
| Recorder | Recorder | DVR, Box, Server (unless technically accurate in context) |
| Network video recorder | NVR | Video Box |
| Connected video devices | Cameras | Cams, Devices (when cameras are specifically meant) |
| Main camera overview | Home | Dashboard, Camera Hub |
| Real-time camera screen | Live View | Live, Monitor (as a screen title) |
| Recorded video search and viewing | Playback | History, Recordings Player |
| Recorder configuration | Recorder Settings | Device Options |
| Local network connection | Home Network | LAN Mode (in user-facing copy) |
| Remote cloud route | Cloud Connection | Internet Mode |
| Route chosen automatically | Automatic Connection | Smart Link |
| Person with full app ownership | Owner | Admin (unless referring to the recorder's technical account) |
| Restricted live-only account | Worker | Staff Mode, Guest Admin |
| Worker permission group | Worker Type | Role Template |
| Camera selection/order controls | Arrange Cameras | Sort Cams |
| Recording removal workflow | Delete Recordings | Clean Video |
| Motion/alarm list | Events | Alerts History (unless specifically a notification history) |
| Recorder setup | Set Up Recorder | Add Box |
| Install authorization | Install Code | Activation Password |
| Camera verification value | Verification Code | Camera PIN |
| Camera movement controls | PTZ | Camera Joystick |

### Terminology Notes

- Use **Recorder** in normal user-facing text. Use **NVR** when a technical distinction is necessary.
- Use **Home Network** for the direct Wi-Fi path. Do not imply that the app is using the direct path merely because the phone is connected to Wi-Fi; the route must be confirmed.
- Use **Cloud Connection** only when the EZVIZ cloud route is actually active.
- Use **Worker** for the restricted live-only user experience. Do not imply that workers have playback, PTZ, talk, settings, or cloud access.
- Use **Delete Recordings** for the app workflow. Explain delayed physical erasure where relevant; never imply that the recorder instantly erases an individual camera's footage if it does not.

---

## 5. Button Naming Rules

Button labels must be short, action-oriented, and normally one or two words.

Use a verb for actions. Use a noun only for navigation or a mode selection.

| Preferred | Avoid |
|---|---|
| Connect | Connect To Recorder Now |
| Test | Test The Recorder Connection |
| Save | Save All Of Your Changes |
| Refresh | Reload The Camera List |
| Arrange | Arrange Your Cameras |
| Hide | Hide This Camera From The List |
| Show | Show This Camera Again |
| Snapshot | Take A Snapshot |
| Record | Start Recording To Your Phone |
| Talk | Start Two-Way Audio |
| Pause | Pause The Current Playback |
| Delete | Delete This Recording Now |
| Format | Format The Recorder Disk |
| Reboot | Restart Your Recorder Device |
| Reset | Reset All Recorder Settings |
| Scan | Scan The QR Code |
| Cancel | Cancel This Operation |
| Approve | Approve This Worker |
| Block | Block This Camera |
| New Password | Generate A New Worker Password |

### Button Rules

1. Use one primary action per screen region.
2. Put the primary action in the expected location and make it visually distinct.
3. Use `Save` for a simple save action and `Save Changes` when the context benefits from explicitness.
4. Use `Delete`, `Format`, `Reboot`, and `Reset` only for the corresponding operation.
5. Never label a destructive action `OK`, `Continue`, or `Done`.
6. Do not use ambiguous labels such as `Go`, `Proceed`, or `Apply` when a more specific verb is available.
7. Icon-only actions must have an accessible content description and a tooltip where supported.
8. A disabled button must have a clear reason available to the user.

---

## 6. Concise Content

Keep interface copy minimal, but never omit information required for safety or understanding.

### Preferred

- `Recorder Connected`
- `Cloud Connection Active`
- `Connection Lost`
- `No Cameras Found`
- `Playback Unavailable`
- `Changes Saved`
- `Recording Saved`
- `Worker Added`
- `Camera Hidden`
- `Delete All Recordings?`

### Avoid

- Long paragraphs beneath simple menu items.
- Repeating a title in its subtitle.
- Explaining a familiar icon with a full sentence.
- Promotional language such as “Enjoy the ultimate surveillance experience.”
- Vague feedback such as “Something went wrong” when a useful reason is known.

Use a single line where practical. Wrap only when the text is essential and cannot be shortened without losing meaning.

---

## 7. Status And Connection Wording

Connection status must describe the actual route and state. Do not infer a successful connection from the presence of Wi-Fi or mobile data.

| State | Approved Label | Optional Detail |
|---|---|---|
| Direct recorder route connected | `Home Network` | `Connected Directly` |
| EZVIZ route connected | `Cloud Connection` | `Connected Through EZVIZ` |
| Route selection in progress | `Connecting` | `Checking Available Connection` |
| No route available | `Disconnected` | `Recorder Unavailable` |
| Login rejected | `Authentication Failed` | `Check Recorder Credentials` |
| Cloud service unavailable | `Cloud Unavailable` | `Try Again Later` |
| Recorder reachable but stream unavailable | `Video Unavailable` | Show the actual stream error if known |
| Route changed | `Connection Switched` | Name the confirmed new route |

Rules:

- Show the active route near the Home or Live View connection context.
- Do not label the app `Offline` if only the cloud route is unavailable but the direct route is active.
- Do not label a camera `Online` unless its current state has been verified.
- Distinguish recorder connectivity from an individual camera's stream state.
- Use timestamps for stale status or last successful connection where available.
- Do not use color alone to communicate a connection state.

---

## 8. Camera And Recorder Content

### Camera Names

- Preserve user-defined camera names exactly unless the user edits them.
- Provide a clear fallback such as `Camera 01` when a name is missing.
- Do not silently rename a camera based on its channel number.
- Avoid truncating names in a way that makes two cameras indistinguishable. Provide the full name in details.
- Use channel identifiers as secondary metadata, not as the main title when a friendly name exists.

### Camera Actions

Use these exact labels:

- `Hide Camera`
- `Show Camera`
- `Rename Camera`
- `Arrange Cameras`
- `Block Camera`
- `Unblock Camera`
- `Open Live View`
- `Open Playback`

Do not use `Delete Camera` when the operation only hides a camera from the app. If the operation removes a camera from the recorder, say so explicitly and confirm the recorder-level effect.

### Recorder Details

Use consistent labels:

- `Recorder Name`
- `IP Address`
- `Port`
- `Username`
- `Password`
- `Firmware Version`
- `Connection`
- `Verification Code`
- `Platform Access`
- `Storage`
- `Hard Drive`
- `Device Time`

Mask passwords and secrets by default.

---

## 9. Live View And Playback Terminology

Use these terms consistently:

| Feature | Approved Label |
|---|---|
| Real-time video | Live View |
| Video layout | Camera Layout |
| One camera | 1 Camera |
| Four cameras | 4 Cameras |
| Nine cameras | 9 Cameras |
| Eight playback windows | 8 Cameras |
| Sixteen playback windows | 16 Cameras |
| Stream quality | HD / SD |
| Audio output | Sound |
| Two-way audio | Talk |
| Camera movement | PTZ |
| Still image capture | Snapshot |
| Save current stream to phone | Record |
| Recorded footage | Recording |
| Normal continuous footage | Continuous |
| Motion-triggered footage | Motion |
| Alarm-triggered footage | Alarm |
| Playback speed | Playback Speed |
| Date selection | Calendar |
| Timeline | Time Bar |
| Event-filtered footage | Event |
| Full timeline footage | Normal |

Do not use `Record` to mean recorder-scheduled recording. In Live View, `Record` means saving a video to the phone. Use `Scheduled Recording` or `Recorder Recording` when referring to the NVR's recording schedule.

### Time And Date

- Use the device's configured local time zone for displayed recording times.
- Use a clear date format appropriate to the device locale.
- Use 24-hour time in the playback timeline if that is the app's established recorder-style convention.
- Always show the selected date and time zone when ambiguity could affect a recording search.
- Do not silently convert a time during playback.

---

## 10. Worker Access Wording

Worker access is a restricted, local-network-only experience.

Use:

- `Workers`
- `Worker Types`
- `Add Worker`
- `Worker Name`
- `Worker Type`
- `Scan Code`
- `Type Code`
- `New Password`
- `Delete Worker`
- `Live View Only`
- `Home Network Only`

When explaining worker permissions, state the restrictions clearly:

- Workers can view only the cameras assigned to their Worker Type.
- Workers can use AF Cam only on the home network.
- Worker access does not use the EZVIZ cloud route.
- Workers cannot access Playback, Recorder Settings, PTZ, or Talk.
- The recorder enforces the worker's recorder-account permissions.

Do not describe a worker as an administrator, owner, or unrestricted user.

### Worker Empty And Error States

- `No Workers Added`
- `No Cameras Assigned`
- `Worker Code Expired`
- `Worker Access Revoked`
- `Home Network Required`
- `Worker Account Unavailable`

---

## 11. Security, Privacy, And Permission Copy

Security copy must be factual and specific. Never promise absolute security.

Preferred wording:

- `Fingerprint Lock`
- `Use Phone PIN`
- `Protect App Screens`
- `Allow Screenshots`
- `Encrypted Secrets`
- `Install Code Required`
- `Connection Security`
- `New Password`
- `Access Revoked`

Before an Android permission prompt, explain why the permission is needed in one concise sentence. Ask only for permissions required by the action the user initiated.

Do not say:

- “Your cameras are 100% secure.”
- “Nobody can access your video.”
- “All connections are encrypted” if documented exceptions exist.
- “Your data is never stored” if credentials, tokens, settings, or local media are stored.

If a connection uses an exception to the encrypted-connection policy, do not conceal it in technical documentation or security details.

---

## 12. Destructive And Irreversible Actions

Confirmation copy must identify:

1. The action.
2. The target device, disk, camera, or account.
3. The scope of the change.
4. Whether the action can be undone.
5. Any delay or limitation in the result.

Examples:

**Format confirmation**

- Title: `Format Recorder Disk?`
- Body: `This will erase all recordings on the selected recorder disk. This action cannot be undone.`
- Typed confirmation: `FORMAT`
- Actions: `Cancel` / `Format`

**Reboot confirmation**

- Title: `Reboot Recorder?`
- Body: `Live View and Playback will be interrupted while the recorder restarts.`
- Typed confirmation: `REBOOT`
- Actions: `Cancel` / `Reboot`

**Delete all recordings**

- Title: `Delete All Recordings?`
- Body: `AF Cam will stop showing the selected recordings immediately. The recorder may take time to erase the stored video.`
- Actions: `Cancel` / `Delete`

Never promise instant physical erasure of an individual camera's recordings when the recorder's limitation prevents it.

---

## 13. Notifications And Error Messages

### Notification Rules

- Keep the title short and use Pascal Case.
- Put the event and affected camera/recorder in the body.
- Include a timestamp when useful.
- Do not expose passwords, install codes, worker codes, verification codes, AppKey, Secret, or access tokens.
- Do not include sensitive live imagery in notifications unless the user has explicitly enabled that behavior and the platform permits it.

Examples:

- `Motion Detected` — `Front Door · 10:42 PM`
- `Recorder Disconnected` — `Home Recorder · Check Your Connection`
- `Connection Restored` — `Home Network · Home Recorder`
- `Storage Warning` — `Recorder Storage Requires Attention`

### Error Message Pattern

Use:

`[What Failed]. [Useful Next Step].`

Examples:

- `Recorder Login Failed. Check The Username And Password.`
- `No Cameras Found. Check The Recorder Connection.`
- `Cloud Connection Failed. Check Your EZVIZ Setup.`
- `Playback Unavailable. Select Another Time Range.`
- `Unable To Save Recording. Check Phone Storage.`

Do not invent a cause. If the cause is unknown, say what failed and offer a safe retry.

---

## 14. Forms And Field Labels

- Put labels above fields where space allows.
- Use persistent labels; do not rely on placeholder text as the only label.
- Mark required fields clearly.
- Use the correct keyboard type for IP addresses, ports, codes, and numeric values.
- Mask passwords and secrets by default.
- Provide a reveal control with an accessible name.
- Validate after entry or on submission; explain how to correct the field.
- Preserve entered values after recoverable errors.
- Do not clear a setup form because a connection test failed.

Preferred field labels:

`Recorder Name`, `IP Address`, `Port`, `Username`, `Password`, `AppKey`, `Secret`, `Verification Code`, `Install Code`, `Worker Name`, `Worker Type`.

---

## 15. Accessibility And Localization

- Every icon-only control requires a meaningful accessibility label.
- Status must be communicated with text or an icon as well as color.
- Avoid idioms, slang, jokes, and region-specific expressions.
- Keep strings short enough for translation expansion.
- Do not build UI text by concatenating sentence fragments.
- Format dates, numbers, and times using locale-aware platform APIs unless a specific technical timeline convention is required.
- Support Android font scaling without clipping essential text.
- Do not use capitalization as the only way to distinguish importance.

---

## 16. AI And Developer Rules

Before adding or changing UI copy:

1. Read this document.
2. Search for an existing approved term.
3. Reuse the exact term where the meaning is the same.
4. Follow Pascal Case for UI names and normal sentence case for explanatory text.
5. Keep buttons to one or two words.
6. Distinguish recorder actions from phone actions.
7. Distinguish Home Network from Cloud Connection.
8. State worker restrictions accurately.
9. Make destructive effects explicit.
10. Never invent a security guarantee, connection state, or device capability.
11. Add genuinely new terminology to the glossary.
12. Review all affected screens, notifications, accessibility labels, and tests.

### Final Content Review

- [ ] All screen and control names use the approved capitalization.
- [ ] Canonical terminology is used consistently.
- [ ] Buttons are short and action-oriented.
- [ ] No redundant helper text or promotional copy remains.
- [ ] Connection labels reflect verified route state.
- [ ] Recorder recording and phone recording are distinguished.
- [ ] Worker restrictions are accurate.
- [ ] Destructive actions describe their real scope and consequences.
- [ ] Secrets are never exposed in UI copy, logs, or notifications.
- [ ] Accessibility labels and translated strings are included.

**Final Standard:** Every label must be clear. Every action must be specific. Every status must be truthful. Every warning must explain the real consequence.
