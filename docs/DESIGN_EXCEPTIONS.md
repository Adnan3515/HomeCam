# AF Cam — Design And Content Exceptions

Places where AF Cam knowingly differs from `DESIGN_SYSTEM.md` or `NAMING_AND_CONTENT_RULES.md`.
"Pending" means the owner has not confirmed the exception yet.

| Screen | Rule | What AF Cam Does | Reason | Date | Approved By |
|---|---|---|---|---|---|
| Workers, Playback | Workers cannot access Playback | Playback can be turned on for a Worker Type. It is off by default and limited to the cameras the owner selects. | Requested in the Feature Enhancement prompt | 2026-12-16 | Pending |
| All | Inter typeface | Uses the phone's own sans-serif font | Allowed fallback; keeps the app small and follows the phone's language and text size | 2026-12-16 | Pending |
| All | High-contrast theme | Only Light, Dark and System themes | Not built yet | 2026-12-16 | Pending |
| All | Text in string resources | Text is in the Kotlin source | The app has one language; needed before adding a second one | 2026-12-16 | Pending |
| Home, 9 Cameras | Visible overflow action on every tile | Actions open with a long press; the button is hidden | A 48 dp button would cover most of a small tile | 2026-12-16 | Pending |
| Recorder Settings | Canonical field labels | Fields AF Cam doesn't know are shown with the recorder's own name, in Title Case | The recorder decides which fields exist; hiding them would remove settings | 2026-12-16 | Pending |
| Recording Schedule | Continuous, Motion and Alarm colours | Combined types reuse the Motion or Alarm colour with the marks M/A and M+A; Event uses green with E | The rules name three types, the recorder has six | 2026-12-16 | Pending |
| Home | Tapping a camera opens Live View | A tap shows the camera's buttons; a double tap opens it in full screen. **Open Live View** is one of the buttons | Requested by the owner | 2026-12-16 | Owner |
| Home | Equal gutters between tiles; state under the name | Cameras touch, with a thin line between them. The name lies on the video, and "Live" is not written; problems still are | Requested by the owner | 2026-12-16 | Owner |
| Home, Playback | Video keeps its own shape | With the phone sideways the cameras fill the whole screen, so the picture is a little wider than in portrait | Requested by the owner: cameras as big as possible | 2026-12-16 | Pending |
