# AF Cam — Design System

**Document:** `DESIGN_SYSTEM.md`  
**Product:** AF Cam  
**Platform:** Android  
**Status:** Official Product Design Authority — Mandatory  
**Version:** 1.0.0  
**Based On:** AF Cam product specification and the supplied Universal All design-system reference  
**Applies To:** Every AF Cam screen, component, state, setup flow, notification, worker experience, and future module

---

## Table Of Contents

1. Purpose And Authority
2. Product And UX Principles
3. Brand And Visual Direction
4. Color System
5. Typography
6. Spacing, Sizing, And Density
7. Android App Shell And Navigation
8. Layout And Responsive Behavior
9. Shared Component Standards
10. AF Cam Screen Specifications
11. Camera Video And Playback Design
12. Connection And Network-State Design
13. Recorder Settings Design
14. Worker Experience
15. Security, Privacy, And Destructive Actions
16. Interaction, Motion, And Gestures
17. Iconography
18. Themes
19. Accessibility
20. Content And UX Writing
21. Performance And Reliability
22. Design Tokens And Implementation
23. Design Governance
24. Quality Assurance
25. Definition Of Done
26. Appendix A — Token Quick Reference
27. Appendix B — Approved AF Cam UI Terminology

---

# 1. Purpose And Authority

## 1.1 Purpose

This document defines AF Cam's visual identity, component behavior, screen layouts, interaction patterns, accessibility requirements, and implementation rules.

AF Cam is one Android application for a Hikvision NVR and its connected IP cameras:

- At home, it connects directly to the recorder over Wi-Fi.
- Away from home, it uses the EZVIZ cloud route over mobile data.
- It automatically selects the available route.
- It provides Live View, synchronized multi-camera Playback, recorder settings, recording management, events, and restricted live-only Worker accounts.

The interface must make these capabilities easy to understand without hiding important operational details. Video is the primary content. Controls, navigation, and status should remain quiet, predictable, and efficient.

## 1.2 Authority Order

When design instructions conflict, apply this order:

1. `DESIGN_SYSTEM.md` — this document.
2. `NAMING_AND_CONTENT_RULES.md`.
3. Existing approved AF Cam components and design tokens.
4. Approved feature specifications.
5. Individual screen implementation.

A screen may use a specialized layout when the task requires it, but it must preserve the shared visual language, interaction rules, accessibility, and truthful device-state reporting.

## 1.3 Scope And Product Boundaries

This design system covers the Android application described in the supplied AF Cam product material.

It does not assume that AF Cam has a Windows application, web dashboard, multi-recorder workspace, or features not documented in the product specification.

The product material identifies Android 7.0 or newer as the stated installation baseline. Actual minimum SDK and device support must be verified against the current build configuration before being changed.

---

# 2. Product And UX Principles

## 2.1 Primary Design Goals

1. **Video First:** Camera footage receives the largest and clearest area of the interface.
2. **Operational Clarity:** Users can tell whether the recorder, each camera, and the active connection route are available.
3. **Fast Access:** Home, Live View, and Playback are reachable with minimal navigation.
4. **Professional And Calm:** Avoid visual noise, oversized decorative cards, gradients, and unnecessary animation.
5. **Predictable Controls:** The same action uses the same icon, name, placement, and behavior throughout the app.
6. **Safe Administration:** Destructive recorder operations require explicit confirmation and strong authentication.
7. **Honest Permissions:** Worker limitations and owner-only actions are never obscured.
8. **Resilient Networking:** A route change must be visible when it affects the user, while automatic switching should not interrupt the workflow unnecessarily.
9. **Touch Friendly:** Primary controls remain usable on phones and tablets.
10. **Accessible:** State is never communicated by color alone.

## 2.2 Visual Formula

> Warm neutral canvas + white work surfaces + near-black typography + one structural blue + restrained status colors + subtle borders + video-led layouts.

## 2.3 What AF Cam Must Not Look Like

- A generic social-media dashboard.
- A marketing landing page with oversized hero cards.
- A gaming interface with glowing outlines and neon gradients.
- A cluttered CCTV control panel where every action is equally prominent.
- A set of unrelated screens with different button shapes, icon families, and colors.
- A screen that hides recording, connection, microphone, or security state to look cleaner.

---

# 3. Brand And Visual Direction

## 3.1 Brand Character

AF Cam should feel:

- Reliable
- Secure
- Modern
- Quiet
- Precise
- Practical
- Professional

The brand should be recognizable through consistent typography, spacing, iconography, and the primary blue action color rather than decorative artwork.

## 3.2 Logo And App Icon

- Use a simple, original AF Cam mark.
- The mark may combine a camera lens and a home outline, but must remain legible at Android launcher sizes.
- Do not imitate Hikvision or EZVIZ logos.
- Do not use third-party vendor logos as the AF Cam app icon.
- Keep the icon visually simple; avoid small text inside the icon.
- Use the same approved mark on the splash screen, app icon, and About screen.

## 3.3 Vendor Branding

Hikvision and EZVIZ are supported technology references, not AF Cam visual brands.

- Use vendor names only where required for setup, connection explanation, or technical details.
- Do not imply that AF Cam is made, endorsed, or certified by those vendors.
- Do not copy vendor app screens, logos, or proprietary artwork.

---

# 4. Color System

All colors must be centralized as design tokens. Do not hard-code colors in screen implementations.

The base palette follows the supplied Universal All design reference, adapted for a camera-monitoring application.

## 4.1 Structural Colors

| Token | Light | Dark | Usage |
|---|---|---|---|
| `color.canvas` | `#FFFFFF` | `#191919` | Main video and content surfaces |
| `color.canvas-soft` | `#F6F5F4` | `#202020` | App background, navigation, dashboards |
| `color.surface` | `#FFFFFF` | `#252525` | Cards, fields, panels, dialogs |
| `color.surface-raised` | `#FFFFFF` | `#2C2C2C` | Menus, sheets, popovers |
| `color.surface-sunken` | `#EFEEEC` | `#161616` | Input wells, timeline tracks, secondary panels |
| `color.ink` | `#0D0D0D` | `#EBEBEA` | Primary text |
| `color.ink-secondary` | `#31302E` | `#C7C6C3` | Secondary text |
| `color.ink-muted` | `#615D59` | `#9B9A97` | Supporting labels |
| `color.ink-faint` | `#A39E98` | `#6F6E69` | Placeholder and non-essential metadata only |
| `color.primary` | `#0075DE` | `#0075DE` | Primary action, selection, progress |
| `color.primary-hover` | `#0068C8` | `#1A84E8` | Pointer hover where applicable |
| `color.primary-active` | `#005BAB` | `#005BAB` | Pressed state |
| `color.primary-text` | `#0075DE` | `#4DA3F0` | Links and blue text |
| `color.primary-soft` | `#E7F1FB` | `#1B2F44` | Selected rows and subtle selection |
| `color.on-primary` | `#FFFFFF` | `#FFFFFF` | Text on primary blue |
| `color.hairline` | `#E6E6E6` | `#2F2F2F` | Dividers and subtle borders |
| `color.border-strong` | `#DDDDDD` | `#3A3A3A` | Input and control borders |
| `color.scrim` | `rgba(15,15,15,0.40)` | `rgba(0,0,0,0.60)` | Modal and sheet backdrop |

## 4.2 Semantic Status Colors

| Token | Light | Dark | Meaning |
|---|---|---|---|
| `color.success` | `#16803C` | `#4CC26B` | Connected, saved, verified, completed |
| `color.success-soft` | `#EAF6EE` | `#1E3325` | Soft success background |
| `color.warning` | `#A86400` | `#E39A3B` | Attention, degraded, pending |
| `color.warning-soft` | `#FFF5E5` | `#3A2C17` | Soft warning background |
| `color.danger` | `#C43232` | `#F07070` | Failed, blocked, destructive |
| `color.danger-soft` | `#FCEEEE` | `#3D2222` | Soft danger background |
| `color.danger-fill` | `#C43232` | `#C43232` | Destructive button |
| `color.info` | `#0075DE` | `#4DA3F0` | Informational, connecting, progress |
| `color.info-soft` | `#EAF3FC` | `#1B2F44` | Soft information background |

### Status Rules

- Pair every status color with a text label or recognizable icon.
- Green means a verified successful state, not merely an attempted connection.
- Yellow/orange means attention is needed or state is uncertain.
- Red means failure, blocked state, or destructive action.
- Gray means inactive, unavailable, or not currently connected.
- Do not use the primary blue for generic decoration.

## 4.3 Video Surface Colors

Video surfaces require a separate neutral treatment:

- Video viewport background: `#111111`.
- Letterbox/pillarbox background: `#080808`.
- Video control overlay: black at approximately 60% opacity.
- Overlay text and icons: white.
- Disabled overlay controls: white at reduced opacity, with a disabled accessibility state.
- Focus outline: primary blue with sufficient contrast.

These are media-surface tokens, not a second brand accent.

## 4.4 Playback Timeline Colors

The AF Cam product specification defines the following recording categories:

| Recording Type | Token | Color |
|---|---|---|
| Continuous | `timeline.continuous` | `#0075DE` |
| Motion | `timeline.motion` | `#C43232` |
| Alarm | `timeline.alarm` | `#DD8A00` |
| Empty timeline | `timeline.empty` | Neutral surface-sunken |

Timeline categories must also have labels or a legend. Do not rely on color alone.

## 4.5 Color Rules

- Structural blue is the only general-purpose action accent.
- Status colors are reserved for actual status.
- Timeline colors are reserved for recording-type encoding.
- Do not create a unique accent color for each camera.
- Do not assign colors to cameras in a way that users could confuse with security status.
- Use neutral surfaces for most cards and settings.
- Check contrast in both light and dark themes.

---

# 5. Typography

## 5.1 Font

**Primary font:** Inter.

Use the bundled Inter font where licensing and project packaging permit. Otherwise use the Android system sans-serif fallback consistently.

**Monospace:** JetBrains Mono or the Android monospace fallback for:

- IP addresses
- Ports
- MAC addresses
- Firmware versions
- Technical logs
- Timestamps in dense playback controls
- Short codes and identifiers

## 5.2 Type Scale

| Token | Android Size | Weight | Usage |
|---|---:|---:|---|
| `type.page-title` | 28sp | 700 | Main screen title |
| `type.heading-2` | 22sp | 700 | Major section heading |
| `type.heading-3` | 20sp | 700 | Dialog and card heading |
| `type.title` | 18sp | 600 | Panel title |
| `type.subtitle` | 16sp | 600 | Group heading |
| `type.body-lg` | 16sp | 400 | Important explanatory text |
| `type.body-md` | 15sp | 400 | Standard body text |
| `type.body-sm` | 14sp | 400 | Dense rows and menus |
| `type.label` | 14sp | 500 | Field labels and navigation |
| `type.button` | 15sp | 600 | Standard button |
| `type.button-lg` | 16sp | 600 | Primary mobile button |
| `type.caption` | 12sp | 400 | Timestamps and metadata |
| `type.eyebrow` | 11sp | 600 | Compact uppercase group labels |
| `type.code` | 13sp | 400 | Technical identifiers |

## 5.3 Typography Rules

- Use 700 only for major headings.
- Use 400 for normal reading text.
- Use 500–600 for labels, buttons, and navigation.
- Use tabular numerals for timestamps, durations, frame counts, and playback speed.
- Do not use all-caps sentences.
- Do not shrink essential text to fit a camera card.
- Respect Android font scaling up to 200%.
- Truncate only when the full value is available in a details view or accessible label.

---

# 6. Spacing, Sizing, And Density

## 6.1 Spacing Scale

Use an 8dp base rhythm with a 4dp half-step.

| Token | Value |
|---|---:|
| `space.0` | 0dp |
| `space.1` | 4dp |
| `space.2` | 8dp |
| `space.3` | 12dp |
| `space.4` | 16dp |
| `space.5` | 20dp |
| `space.6` | 24dp |
| `space.7` | 28dp |
| `space.8` | 32dp |
| `space.10` | 40dp |
| `space.12` | 48dp |
| `space.16` | 64dp |

Do not introduce arbitrary per-screen spacing values. Add a token only when a reusable requirement exists.

## 6.2 Touch Targets

- Minimum interactive target: 48 × 48dp.
- Icon buttons: 48dp touch target even when the glyph is 20–24dp.
- Bottom navigation item: at least 48dp high; use the platform's standard navigation dimensions.
- Timeline scrubber handle: provide a generous touch region around the visible handle.
- Small playback actions must not be packed so tightly that accidental taps become likely.

## 6.3 Radii

| Token | Value | Usage |
|---|---:|---|
| `radius.xs` | 4dp | Small input details |
| `radius.sm` | 5dp | Compact chips |
| `radius.md` | 8dp | Buttons and fields |
| `radius.lg` | 12dp | Cards and dialogs |
| `radius.xl` | 16dp | Bottom sheets and large surfaces |

Avoid excessive pill shapes. Reserve fully rounded shapes for chips, status indicators, and system controls where appropriate.

## 6.4 Density

AF Cam is a touch-first mobile application.

- Default: Comfortable.
- Do not provide a compact mode that reduces touch targets below 48dp.
- Camera grids may use tighter internal spacing to maximize video area, but controls remain touch-friendly.
- Tablet layouts may display more cameras and wider settings panels.

---

# 7. Android App Shell And Navigation

## 7.1 Main Navigation

Use a bottom navigation bar with three primary destinations:

1. **Home** — camera overview and connection status.
2. **Playback** — recorded footage, calendar, timeline, and events.
3. **Settings** — recorder configuration and application preferences.

Live View is opened by selecting a camera from Home. This keeps the primary navigation focused while allowing a camera to occupy the full screen.

If the current implementation has a different established navigation structure, migrate deliberately and preserve all supported workflows.

## 7.2 Top App Bar

The top app bar contains:

- Current screen title.
- Active connection status or route indicator where relevant.
- Screen-specific overflow menu.
- Back navigation on secondary screens.

Do not place unrelated global actions in every screen header.

## 7.3 Owner Navigation

Owner experience may expose:

- Home
- Playback
- Recorder Settings
- Workers
- Events
- App Preferences
- About

Workers must not see owner navigation or owner-only menus.

## 7.4 Worker Navigation

Worker experience has no navigation drawer, overflow menu, Playback, Recorder Settings, or Workers management.

It contains only the assigned camera list and Live View.

Do not display disabled owner controls to workers. Omit unavailable features from the worker interface entirely.

## 7.5 Navigation Behavior

- Android Back returns to the previous logical screen.
- Back from full-screen Live View returns to the camera grid.
- Back from a nested settings editor returns to its parent settings group.
- Preserve the selected camera and playback context when navigating back.
- Do not unexpectedly return to Home after a connection route change.

---

# 8. Layout And Responsive Behavior

## 8.1 Phone Layout

- Single-column layout.
- 16dp horizontal page gutters.
- Bottom navigation for owner mode.
- Video tiles use the available width while preserving the source aspect ratio.
- Settings use grouped rows and section headers.
- Bottom sheets replace most contextual pop-up menus.

## 8.2 Tablet Layout

For wider Android devices:

- Use a navigation rail or expanded navigation layout.
- Display more camera tiles per row.
- Keep camera labels and controls readable.
- Use a two-pane settings layout when width permits.
- Keep Playback timeline controls reachable without excessive scrolling.
- Do not stretch a single camera viewport beyond a useful aspect ratio.

## 8.3 Camera Grid

Supported Home live layouts in the supplied product specification:

- 1 Camera
- 4 Cameras
- 9 Cameras

Playback layouts in the supplied product specification:

- 1, 4, 8, 9, or 16 windows.

Rules:

- Keep equal gutters between tiles.
- Use a consistent aspect ratio for tiles unless the video source requires letterboxing.
- Camera name appears in a compact overlay or immediately below the video.
- Connection/stream failure appears inside the affected tile.
- Do not let a failed tile collapse the grid or change the position of other cameras.
- Tapping a tile opens that camera in full-screen Live View or selects it in Playback, depending on the current screen.
- The selected tile has a clear border or overlay state.

## 8.4 Full-Screen Video

- Hide non-essential app chrome.
- Keep essential controls available through a clear overlay.
- Allow a tap to reveal or hide controls.
- Never hide an active recording indicator, microphone/talk state, or connection failure.
- Provide an obvious exit from full-screen mode.
- Respect device orientation and preserve selected camera state.

---

# 9. Shared Component Standards

Every reusable component must have documented default, pressed, focused, selected, disabled, loading, and error states where applicable.

## 9.1 Buttons

### Primary

- Blue fill.
- White label.
- 8dp radius.
- Used for the main action in a screen or dialog.

### Secondary

- Neutral surface.
- Hairline or strong border as appropriate.
- Dark text.
- Used for a safe alternative action.

### Text / Ghost

- No filled surface by default.
- Used for low-emphasis actions such as `Cancel` or secondary navigation.

### Destructive

- Red fill for high-risk destructive confirmation actions.
- Red text or icon for destructive-quiet actions.
- Never use red for ordinary navigation.

Rules:

- One primary action per region.
- Button labels follow `NAMING_AND_CONTENT_RULES.md`.
- Disabled controls must be truly disabled and have an accessible state.
- Never create decorative or non-functional buttons.

## 9.2 Cards

Use cards for:

- Camera preview tiles.
- Recorder summary.
- Worker records.
- Event summaries.
- Settings groups where a card improves grouping.

Cards use:

- White surface in light theme.
- Dark neutral surface in dark theme.
- 1dp hairline border.
- 12dp radius.
- 16dp internal padding for normal content.

Do not wrap every settings row in its own card. Prefer grouped sections and dividers.

## 9.3 Inputs

- Persistent label above the input.
- 48dp minimum height.
- 8dp radius.
- Clear validation state.
- Correct keyboard type.
- Password and secret fields masked by default.
- Provide a reveal toggle with an accessible label.
- Preserve entered values after recoverable errors.

## 9.4 Toggles

Use switches for immediate binary settings, such as enabling an optional preference.

Do not use a switch for actions that execute once, such as Format, Reboot, or Delete.

## 9.5 Dialogs

Use dialogs for:

- Confirming destructive operations.
- Confirming recorder-level changes.
- Explaining a required permission.
- Resolving a critical connection or authentication issue.

Dialog structure:

1. Specific title.
2. Short factual explanation.
3. Target or scope details when relevant.
4. Primary and secondary actions.
5. Additional authentication requirement if applicable.

## 9.6 Bottom Sheets

Use bottom sheets for:

- Camera overflow actions.
- Camera arrangement options.
- Event filters.
- Playback layout selection.
- Contextual actions on mobile.

Bottom sheets must support system Back and swipe dismissal unless an active destructive operation requires explicit resolution.

## 9.7 Status Chips

Use compact chips for:

- Connected
- Connecting
- Disconnected
- Recording
- Motion
- Alarm
- Worker
- Home Network
- Cloud Connection

A chip must include text, not just a colored dot.

## 9.8 Toasts And Inline Feedback

Use brief confirmation feedback:

- `Changes Saved`
- `Snapshot Saved`
- `Worker Added`
- `Camera Hidden`

Use inline alerts for persistent conditions:

- Recorder disconnected.
- Cloud credentials missing.
- Storage unavailable.
- Playback unavailable.

Do not use a toast as the only explanation for a failed destructive operation.

## 9.9 Loading And Empty States

Loading:

- Use skeletons for camera metadata and settings lists.
- Use a neutral loading state in video tiles.
- Avoid fake progress percentages.
- Keep the screen stable while data loads.

Empty:

- `No Cameras Found`
- `No Recordings Found`
- `No Events Found`
- `No Workers Added`

Each empty state may provide one relevant action, such as `Refresh`, `Scan Wi-Fi`, or `Change Date`.

---

# 10. AF Cam Screen Specifications

## 10.1 First Launch And Install Code

Purpose: authorize installation before entering the app.

Layout:

- AF Cam mark and title.
- Install Code field.
- Reveal/hide control if the code is masked.
- Primary `Continue` button.
- Concise error state for an invalid code or retry delay.

Rules:

- Do not expose the stored code.
- Show a clear retry delay after repeated incorrect attempts.
- Do not reveal whether a partial code is correct.
- Avoid unrelated settings or navigation before authorization.

## 10.2 Role Selection

After install authorization, the user chooses:

- `Owner — Set Up Recorder`
- `Worker — Scan Code`
- `Worker — Type Code`

Make the difference clear without a long paragraph. Owner and Worker flows must remain separate.

## 10.3 Owner Setup Wizard

Recommended step sequence:

1. `Set Up Recorder`
2. `Scan Wi-Fi`
3. Select the discovered recorder.
4. Enter recorder credentials.
5. `Test`
6. Configure EZVIZ cloud access for remote use.
7. Enter verification code if video encryption requires it.
8. Finish setup and open Home.

Rules:

- Show the current step and allow Back where safe.
- Do not lose entered credentials after a recoverable test failure.
- Clearly identify the selected recorder before saving.
- Keep local recorder setup distinct from cloud setup.
- Never imply cloud access is configured until the credentials have been tested successfully.

## 10.4 Home

Purpose: immediate camera overview.

Recommended hierarchy:

1. Top app bar: `Home`.
2. Connection route indicator.
3. Camera grid.
4. Camera-specific status.
5. Camera layout selector.
6. Camera overflow actions.
7. Bottom navigation.

Camera tile anatomy:

- Video preview.
- Camera name.
- Optional channel metadata.
- Stream state.
- Small overflow action.

Home must prioritize live camera previews over decorative summary cards.

Supported live layouts are 1, 4, and 9 cameras.

## 10.5 Live View

Purpose: focus on one camera and its controls.

Video viewport takes priority.

Controls:

- HD / SD
- Sound
- Talk
- PTZ
- Snapshot
- Record
- Previous Camera
- Next Camera
- Full Screen

Rules:

- Show only controls supported by the selected camera and active route.
- Show a visible state for Sound, Talk, and Record.
- Request microphone permission only when the user initiates Talk.
- Do not show Talk as active until the audio session is confirmed.
- PTZ controls must be unavailable when the current account or camera does not support them.
- Record means saving video to the phone, not changing the recorder's scheduled recording configuration.
- Show a clear failure state if a snapshot or phone recording cannot be saved.

## 10.6 Playback

Purpose: search and review recorder footage.

Recommended hierarchy:

1. Top bar: `Playback`.
2. Camera selection.
3. Playback layout selector.
4. Calendar.
5. Normal / Event tabs.
6. 24-hour timeline.
7. Playback controls.

Supported playback layouts: 1, 4, 8, 9, and 16 windows.

### Calendar

- Show a month view.
- Mark dates that contain recordings.
- Distinguish the selected date clearly.
- Do not imply a date contains footage until recorder data confirms it.

### Timeline

- 24-hour scale.
- Zoom options: 30 min, 1 h, 2 h, 6 h, 24 h.
- Continuous: blue.
- Motion: red.
- Alarm: orange.
- Tap or drag to seek.
- Keep selected time visible.
- Provide a legend and accessible labels for each recording type.

### Playback Controls

- Back 30 s
- Play / Pause
- Forward 30 s
- Playback Speed: ×1/4 through ×16
- Full Screen
- Snapshot
- Save Clip

Multiple selected cameras must be synchronized to the same selected moment. If a camera has no footage at that moment, show its own empty state without shifting the other camera timelines.

## 10.7 Events

Purpose: review motion and alarm events.

- Display event time, camera name, event type, and thumbnail where available.
- Provide filters for Motion and Alarm.
- Tapping an event opens the corresponding playback moment.
- Do not display an event as verified if the recorder has not returned it.
- Keep event thumbnails visually distinct from live previews.

## 10.8 Recorder Settings

Use grouped settings sections:

- System
- Network
- Cameras
- Video / Image
- Events
- Storage

Examples of documented settings include device information, users, ONVIF users, time, maintenance, logs, firmware, TCP/IP, ports, DDNS, email, platform access, camera configuration, streams, OSD, privacy masks, motion areas, tamper, video loss, linkage, arming schedules, recording schedules, HDD management, S.M.A.R.T., and bad-sector tests.

Rules:

- Keep the group structure recognizable.
- Use standard form controls.
- Clearly distinguish read-only device information from editable settings.
- Show unsaved changes.
- Use a persistent Save action where a form contains multiple dependent fields.
- Do not invent settings unsupported by the recorder's reported capabilities.
- If a setting is unavailable on a particular recorder or firmware, explain that it is unsupported or unavailable rather than showing a non-functional control.

## 10.9 Recording Management

Use the name `Delete Recordings`.

Per-camera workflow:

- Select the camera.
- Choose the retention period or `Delete All`.
- Explain that AF Cam may hide old footage immediately while the recorder physically erases it later.
- Show actual progress only when the recorder reports it.

All-storage workflow:

- Use `Format` for disk formatting.
- Identify the recorder and disk.
- Require typed confirmation and biometric/device authentication as specified by the product behavior.

Never represent hiding footage in AF Cam as proof that the recorder has already erased the underlying data.

## 10.10 Workers

Owner-only management screen.

- List workers.
- Show Worker Type.
- Show assigned camera count.
- Add Worker.
- Edit Worker Type.
- New Password.
- Delete Worker.

A Worker Type defines the camera set shared by workers of that type. Changing the type updates its workers.

Worker details must not display the worker's password or QR secret after creation. Provide a secure replacement flow.

## 10.11 Worker Code

- Show a QR code and short typed code.
- Make the target Worker and Worker Type clear.
- Provide a concise expiration or revocation state if supported by the implementation.
- Do not display the install code or recorder administrator password on this screen.
- Provide a safe way to regenerate credentials.

## 10.12 App Preferences

Recommended groups:

- Security
- Notifications
- Appearance
- Connection
- About

Do not mix recorder configuration with app-only preferences.

---

# 11. Camera Video And Playback Design

## 11.1 Video Rendering

- Preserve the original video aspect ratio.
- Use black letterboxing rather than stretching or cropping important scene content.
- Do not place text over important scene areas unless required for controls or status.
- Keep overlays translucent and compact.
- Do not obscure a camera's field of view with persistent large buttons.

## 11.2 Stream Quality

HD / SD selection must reflect the stream actually requested and received.

- Show the current selection.
- Show a loading state while switching.
- Show an error if the requested stream is unavailable.
- Do not claim HD while displaying an SD stream.

## 11.3 Audio And Talk

- Sound and Talk are distinct actions.
- Show microphone state while Talk is active.
- Make it clear which camera is receiving two-way audio.
- Stop or visibly terminate Talk when leaving the relevant session.
- Never activate the microphone silently.

## 11.4 Phone Recording And Snapshot

- Explain the relevant Android storage/media permission only when required.
- Show the saved result only after the file has been written successfully.
- Provide a failure state for insufficient storage or write failure.
- Do not claim that a clip was saved when only a request was sent.

## 11.5 PTZ

- Use a recognizable directional pad or joystick control.
- Keep movement controls separate from zoom controls.
- Provide a clear stop action where the underlying PTZ operation supports it.
- Do not show PTZ to Worker accounts.
- Disable controls when the camera or recorder reports that PTZ is unavailable.

## 11.6 Playback Synchronization

- Selected cameras share the same target time.
- Seeking updates all selected playback windows.
- Each camera reports its own playback availability.
- Do not silently skip a camera with no footage.
- Playback speed and pause state should remain synchronized where supported.
- A failed stream must not stop the rest of the playback grid unless the underlying playback session requires it.

---

# 12. Connection And Network-State Design

## 12.1 Route Concepts

AF Cam has two documented connection paths:

1. Direct recorder access over the home Wi-Fi network.
2. EZVIZ cloud access over mobile data.

The app selects the route automatically.

## 12.2 Route Indicator

Use a compact status element in Home and relevant connection screens:

- `Home Network`
- `Cloud Connection`
- `Connecting`
- `Disconnected`

Show more detail in a connection panel:

- Active route.
- Recorder identity.
- Last successful connection time, if available.
- Current failure reason, if known.
- Retry action.

## 12.3 Automatic Switching

- Detect network changes without forcing the user through setup again.
- Preserve the camera list and selected camera when possible.
- Show a brief `Connection Switched` message when the route change is meaningful.
- Do not show success until the new route is confirmed.
- Avoid repeated notifications for rapid route flapping.
- If both routes fail, show a persistent disconnected state and a useful next step.

## 12.4 Error Separation

Distinguish:

- Phone has no network.
- Recorder cannot be reached.
- Recorder login failed.
- EZVIZ cloud unavailable.
- Cloud credentials invalid or missing.
- Camera stream unavailable.
- Playback unavailable.
- Camera verification code required or incorrect.

Do not collapse all failures into `Connection Error`.

---

# 13. Recorder Settings Design

## 13.1 General Structure

Settings screen uses a grouped list or category index.

Categories:

- System
- Network
- Cameras
- Video / Image
- Events
- Storage

Each category opens a dedicated page with:

- Page title.
- Optional breadcrumb/back navigation.
- Section headings.
- Labeled controls.
- Save behavior.
- Inline validation and error feedback.

## 13.2 Dynamic Forms

The product material describes a generic form engine based on recorder XML and capability lists.

Design rules:

- Render only controls supported by the recorder's returned capabilities.
- Preserve a stable label and control order.
- Use the same control style for the same data type.
- Show read-only values as read-only.
- Display validation errors next to the affected field.
- Avoid exposing raw XML or ISAPI addresses in normal UI.
- Technical diagnostics may expose the relevant protocol detail in an advanced information view.

## 13.3 Schedules And Area Editors

Schedules and motion areas are specialized controls.

- Show a clear legend.
- Keep selected ranges visible.
- Provide a way to clear or reset a selection.
- Distinguish active, inactive, and selected schedule regions with labels or patterns as well as color.
- Motion-area editing must clearly show the camera snapshot used as the editing background.
- Do not imply a change was saved until the recorder confirms it.

## 13.4 Firmware And Maintenance

- Show the current firmware version.
- Identify the target recorder.
- Explain possible interruption before maintenance actions.
- Do not fabricate compatibility or update availability.
- Require strong confirmation for reboot, reset, or firmware operations where specified.

---

# 14. Worker Experience

## 14.1 Worker Product Contract

A Worker may:

- View live video from assigned cameras.
- Use AF Cam only on the home network.

A Worker may not:

- Use Playback.
- Open Recorder Settings.
- Use PTZ.
- Use Talk.
- Use the EZVIZ cloud route.
- Access cameras not assigned to the Worker Type.

The recorder enforces the worker's recorder-account permissions.

## 14.2 Worker Home

- Show only assigned cameras.
- Use the same camera tile visual language as Owner Home.
- Do not show owner-only menus.
- Do not show disabled Playback or Settings navigation.
- If the phone is not on the home network, show `Home Network Required`.
- Never fall back to cloud access for a Worker.

## 14.3 Revocation

When an Owner changes a Worker password or deletes a Worker:

- Show the action result only after the recorder account operation succeeds.
- Make revocation state clear.
- Do not imply that a lost phone is disconnected before the recorder credential has actually been changed or removed.

---

# 15. Security, Privacy, And Destructive Actions

## 15.1 Security-Relevant Indicators

Never hide:

- Active Talk/microphone state.
- Active phone recording state.
- Current connection route.
- Recorder disconnection.
- Worker restrictions.
- Security lock state.
- Pending destructive operation.

## 15.2 Secrets

Passwords, EZVIZ AppKey, Secret, tokens, install codes, worker codes, and verification codes:

- Are masked by default.
- Must not appear in logs, notifications, screenshots, or recent-app previews where the OS allows protection.
- Must not be copied to analytics or crash reports.
- Must not be placed in error text.
- Must be stored using the secure storage design described by the product implementation.

The product material describes encrypted secrets using the Android hardware-backed Keystore where available. Do not promise hardware-backed protection on devices where it is unavailable unless the implementation verifies it.

## 15.3 App Lock

- Offer optional biometric authentication.
- Support the device PIN fallback where the platform API permits.
- Explain the lock before enabling it.
- Avoid repeated prompts during a short, active session unless the security policy requires them.

## 15.4 Screen Capture

The product material describes blocking screenshots and hiding sensitive app previews unless the Owner allows screenshots.

- Respect the configured screenshot policy.
- Protect sensitive screens where Android permits.
- Do not show sensitive app content in the recent-apps preview.
- Clearly communicate when the Owner has enabled screenshots.

## 15.5 Destructive Actions

The following require a dedicated destructive confirmation:

- Format disk.
- Reboot recorder.
- Factory reset.
- Firmware operation where data or availability may be affected.
- Delete all recordings.
- Remove a recorder camera or account where the operation is irreversible.

For operations identified by the product specification as requiring it, require both:

1. Typed confirmation word.
2. Biometric or device authentication.

Confirmation must identify the target and explain the real consequence.

## 15.6 Recording Deletion Truthfulness

The documented recorder limitation states that an individual camera's recordings cannot be erased instantly; the app may hide old footage immediately while the recorder removes it later, within approximately 24 hours. Formatting the disk erases all data immediately.

The UI must preserve this distinction. Do not describe a hidden recording as physically erased.

---

# 16. Interaction, Motion, And Gestures

## 16.1 Motion Tokens

| Token | Duration | Usage |
|---|---:|---|
| `motion.instant` | 0ms | Reduced-motion replacement |
| `motion.fast` | 120ms | Press, toggle, selection |
| `motion.normal` | 180ms | Menu, tab, panel transition |
| `motion.slow` | 260ms | Dialog, drawer, bottom sheet |
| `motion.deliberate` | 320ms | Large layout transition |

Easing:

- Standard: `cubic-bezier(0.2, 0, 0, 1)`.
- Enter: `cubic-bezier(0.05, 0.7, 0.1, 1)`.
- Exit: `cubic-bezier(0.3, 0, 0.8, 0.15)`.

## 16.2 Motion Principles

- Motion explains a state change.
- No bounce, parallax, or decorative loops.
- Never delay an action for animation.
- Do not animate video tiles on every frame or data refresh.
- Respect Android system animation and reduced-motion settings.

## 16.3 Gestures

Allowed when discoverable and not the only way to perform an action:

- Tap camera tile to open.
- Pinch timeline to zoom if implemented consistently with visible zoom controls.
- Drag timeline to seek.
- Tap video to show/hide controls.
- Swipe between cameras only when an explicit visual cue or adjacent-camera control also exists.

Never make a destructive action gesture-only.

## 16.4 Timeline Interaction

- Touching the timeline should show the target time.
- Dragging should update the seek preview.
- Release commits the seek.
- Keep the timeline scale stable during a drag.
- Provide accessible alternatives to precision gestures.

---

# 17. Iconography

Use one consistent open-source icon family, preferably Material Symbols or an established Lucide-compatible set already used by the project.

Rules:

- Use outline icons consistently for standard actions.
- Use filled or selected variants only for active state.
- Do not mix emoji, vendor icons, and unrelated icon libraries.
- Use recognizable symbols.
- Same action, same icon everywhere.
- Icon-only buttons require accessibility labels.

Suggested icon mapping:

| Feature | Icon Concept |
|---|---|
| Home | House |
| Playback | Play Circle / Film |
| Settings | Settings |
| Cameras | Video |
| Sound | Volume |
| Talk | Microphone |
| PTZ | Move / Joystick |
| Snapshot | Camera |
| Record | Circle |
| Calendar | Calendar |
| Events | Bell |
| Storage | Hard Drive |
| Network | Network |
| Security | Shield |
| Workers | Users |
| Scan | Scan QR |
| Delete | Trash |
| Refresh | Refresh |
| More | More Vertical |
| Full Screen | Maximize |

Do not use an icon as the only indication of a critical security state.

---

# 18. Themes

## 18.1 Required Themes

- Light
- Dark
- System

High Contrast should be supported where practical and must remain compatible with Android accessibility settings.

## 18.2 Theme Rules

- Theme changes must not alter functionality.
- Video remains on a dark media surface in both themes.
- Status colors must remain legible.
- Inputs and dialogs must use theme tokens.
- Do not hard-code light-theme colors in camera overlays.
- Preserve theme choice across app restarts.

---

# 19. Accessibility

Target WCAG 2.2 AA principles where applicable to the native Android interface.

Requirements:

- Minimum 48dp touch targets.
- Text contrast target of at least 4.5:1 for normal text.
- UI component and focus contrast target of at least 3:1.
- TalkBack labels for all controls.
- Logical focus order.
- Text scaling up to 200% without clipping essential actions.
- Status not communicated by color alone.
- Reduced motion support.
- Accessible alternatives to timeline gestures.
- No hover-only interactions.
- Dialog focus must be managed correctly.
- Camera names and connection states must be announced meaningfully.

For video tiles, provide an accessibility summary such as:

`Front Door, Connected, Live Video`

Do not announce rapidly changing frame content through TalkBack.

---

# 20. Content And UX Writing

`NAMING_AND_CONTENT_RULES.md` is the single authority for visible names and wording.

Key requirements:

- Pascal Case for screen names, menu names, buttons, and labels.
- Normal sentence grammar for explanatory text.
- One- or two-word button labels.
- Canonical terms: Home, Live View, Playback, Recorder Settings, Workers, Worker Types, Home Network, Cloud Connection.
- Distinguish phone recording from recorder-scheduled recording.
- Never overstate connection, deletion, encryption, or worker permissions.
- Keep notifications concise and free of secrets.

---

# 21. Performance And Reliability

Video monitoring is latency-sensitive. Visual design must support real system behavior.

## 21.1 Camera Grid

- Avoid unnecessary re-layout when one camera disconnects.
- Keep tile dimensions stable during loading and reconnection.
- Do not decode or render hidden camera streams unnecessarily.
- Pause or release streams according to lifecycle and playback requirements.
- Avoid expensive animations on live grids.

## 21.2 Playback

- Keep timeline interactions responsive.
- Do not block UI while recorder data is loading.
- Preserve the selected date, time, and cameras when possible.
- Show partial availability when only some selected cameras have footage.
- Do not invent progress when the recorder does not report it.

## 21.3 Connection Changes

- Debounce repeated network changes.
- Avoid duplicate reconnect messages.
- Preserve user navigation and camera selection when possible.
- Clearly distinguish a connection attempt from a confirmed connection.

## 21.4 Performance Review

Measure:

- Cold and warm startup.
- Time to first usable camera preview.
- Camera grid scroll and interaction responsiveness.
- Playback seek response.
- Time to open Recorder Settings.
- Memory and battery use during extended live viewing.
- Recovery after network switching.

Performance budgets should be established from real supported devices and SDK behavior rather than guessed.

---

# 22. Design Tokens And Implementation

## 22.1 Single Source Of Truth

Maintain one canonical token source, for example:

- `design-tokens/tokens.json`
- `design-tokens/themes/light.json`
- `design-tokens/themes/dark.json`
- `design-tokens/themes/high-contrast.json`

Generate Android token outputs from this source. Do not hand-edit generated files.

## 22.2 Token Naming

Use:

`category.role[-variant][-state]`

Categories:

- `color`
- `type`
- `font`
- `space`
- `size`
- `icon`
- `radius`
- `border`
- `elevation`
- `motion`
- `ease`
- `opacity`
- `z`

## 22.3 Android Implementation

The supplied project description identifies Android Views rather than Compose in the current implementation. Therefore:

- Implement tokens in the existing Android architecture.
- Do not introduce Compose solely to implement this design system.
- Use shared style resources and reusable custom views/components where appropriate.
- Keep design tokens separate from feature business logic.
- Use Android resource qualifiers or an equivalent theme mechanism for light and dark modes.
- Respect the project's actual Kotlin, Android Gradle Plugin, SDK, and minimum Android versions.

If the implementation later migrates to Compose, map the same token source into a Compose theme rather than creating a new visual system.

## 22.4 Prohibited Practices

- Raw color values in individual screen code.
- Arbitrary padding and margins.
- Per-screen custom button styling.
- Duplicate versions of shared components.
- New font families without approval.
- New accent colors without approval.
- Fake progress indicators.
- Placeholder controls presented as functional.

---

# 23. Design Governance

## 23.1 Mandatory Rules

1. Read this document before UI work.
2. Read `NAMING_AND_CONTENT_RULES.md`.
3. Reuse shared components.
4. Use centralized tokens.
5. Keep the video content visually dominant.
6. Keep Home, Live View, and Playback behavior consistent.
7. Never hide security-relevant state.
8. Never invent a device capability.
9. Never show owner-only actions to Workers.
10. Never imply that hidden recordings are physically erased.
11. Do not create controls that do nothing.
12. Do not use color as the only status indicator.
13. Respect Android platform behavior and accessibility.
14. Document approved exceptions.
15. Update this document when an approved system-wide design decision changes.

## 23.2 Required AI Workflow

Before implementing a UI change, an AI coding agent must:

1. Read `DESIGN_SYSTEM.md`.
2. Read `NAMING_AND_CONTENT_RULES.md`.
3. Inspect existing screens, components, and tokens.
4. Identify the closest approved layout pattern.
5. Reuse existing components where possible.
6. Confirm the feature is supported by the product specification and current implementation.
7. Implement loading, empty, error, disabled, and success states as appropriate.
8. Check light and dark themes.
9. Check phone and tablet layouts where supported.
10. Test TalkBack, text scaling, and touch targets.
11. Run relevant tests and visual checks.
12. Report limitations and deviations honestly.

## 23.3 Exception Process

An exception is allowed only when:

- A genuine product requirement cannot be met by the existing system.
- The exception improves usability, accessibility, or functional clarity.
- It does not create a separate visual identity.
- The exception is documented with screen, rule, reason, date, and approver.
- System-wide changes receive product-owner approval.

---

# 24. Quality Assurance

## Visual

- [ ] Warm neutral background and white/dark work surfaces are consistent.
- [ ] Primary blue is used only for action, focus, selection, and progress.
- [ ] Video surfaces use the approved dark media treatment.
- [ ] Typography follows the scale.
- [ ] Spacing, radii, and borders use tokens.
- [ ] Icons come from the approved icon family.
- [ ] Status colors are semantic and labeled.
- [ ] Light and dark themes are checked.

## Navigation And Layout

- [ ] Owner and Worker navigation are distinct.
- [ ] Home, Live View, Playback, and Recorder Settings are predictable.
- [ ] Phone and tablet layouts are checked where supported.
- [ ] No accidental horizontal overflow.
- [ ] Back navigation preserves useful context.
- [ ] Camera grids remain stable when one stream fails.

## Functionality

- [ ] Every button performs its advertised action.
- [ ] Loading and error states reflect real operations.
- [ ] Connection route labels reflect confirmed state.
- [ ] Playback synchronization behaves as specified.
- [ ] Timeline colors have a legend and accessible labels.
- [ ] No fake progress or unsupported settings.
- [ ] Recorder changes are confirmed before showing success.

## Security And Privacy

- [ ] Secrets are masked.
- [ ] Secrets do not appear in logs or notifications.
- [ ] Talk and phone recording states are visible.
- [ ] Worker restrictions are enforced and communicated.
- [ ] Destructive actions identify their target and consequence.
- [ ] Required typed and biometric confirmations are implemented.
- [ ] Screenshot and recent-app protections follow the configured policy.
- [ ] Recording deletion messaging accurately describes recorder limitations.

## Accessibility

- [ ] Touch targets are at least 48dp.
- [ ] Contrast is checked.
- [ ] TalkBack labels are meaningful.
- [ ] Text scaling is checked.
- [ ] Status is not communicated by color alone.
- [ ] Reduced motion is respected.
- [ ] Timeline gestures have accessible alternatives.

---

# 25. Definition Of Done

A AF Cam screen is complete only when:

- It follows this design system.
- It follows the naming and content rules.
- It uses approved tokens and shared components.
- It reflects real application capabilities and device state.
- All required interaction states are implemented.
- It works in supported themes and screen sizes.
- It meets touch and accessibility requirements.
- Security-relevant states are visible.
- Existing functionality remains intact.
- Tests and visual review pass.
- Any limitation or exception is documented.

**AF Cam Design Standard:** Video First. Status Always Clear. Controls Always Predictable. Security Never Hidden. No Fake Capabilities.
