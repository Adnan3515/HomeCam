"""AF Cam's icons: one outline family (shapes from Lucide, lucide.dev, ISC licence). Run from the AFCam folder.
python tools/make_icons.py [preview.html]"""
import sys

OUT = 'app/src/main/res/drawable'


def circle(x, y, r): return f'M{x-r} {y}a{r} {r} 0 1 0 {2*r} 0a{r} {r} 0 1 0 {-2*r} 0'
def rect(x, y, w, h, r=2):
    return (f'M{x+r} {y}h{w-2*r}a{r} {r} 0 0 1 {r} {r}v{h-2*r}a{r} {r} 0 0 1 {-r} {r}h{-(w-2*r)}a{r} {r} 0 0 1 {-r} {-r}'
            f'v{-(h-2*r)}a{r} {r} 0 0 1 {r} {-r}z')


SPEAKER = 'M11 4.702a.705.705 0 0 0-1.203-.498L6.413 7.587A1.4 1.4 0 0 1 5.416 8H3a1 1 0 0 0-1 1v6a1 1 0 0 0 1 1h2.416a1.4 1.4 0 0 1 .997.413l3.383 3.384A.705.705 0 0 0 11 19.298z'
GLASS = circle(11, 11, 8) + 'M21 21l-4.35-4.35M8 11h6'
ICONS = {
    'home': 'M15 21v-8a1 1 0 0 0-1-1h-4a1 1 0 0 0-1 1v8M3 10a2 2 0 0 1 .709-1.528l7-5.999a2 2 0 0 1 2.582 0l7 5.999A2 2 0 0 1 21 10v9a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2z',
    'playback': circle(12, 12, 10) + 'M10 8l6 4-6 4z',
    'settings': 'M12.22 2h-.44a2 2 0 0 0-2 2v.18a2 2 0 0 1-1 1.73l-.43.25a2 2 0 0 1-2 0l-.15-.08a2 2 0 0 0-2.73.73l-.22.38a2 2 0 0 0 .73 2.73l.15.1a2 2 0 0 1 1 1.72v.51a2 2 0 0 1-1 1.74l-.15.09a2 2 0 0 0-.73 2.73l.22.38a2 2 0 0 0 2.73.73l.15-.08a2 2 0 0 1 2 0l.43.25a2 2 0 0 1 1 1.73V20a2 2 0 0 0 2 2h.44a2 2 0 0 0 2-2v-.18a2 2 0 0 1 1-1.73l.43-.25a2 2 0 0 1 2 0l.15.08a2 2 0 0 0 2.73-.73l.22-.39a2 2 0 0 0-.73-2.73l-.15-.08a2 2 0 0 1-1-1.74v-.5a2 2 0 0 1 1-1.74l.15-.09a2 2 0 0 0 .73-2.73l-.22-.38a2 2 0 0 0-2.73-.73l-.15.08a2 2 0 0 1-2 0l-.43-.25a2 2 0 0 1-1-1.73V4a2 2 0 0 0-2-2z' + circle(12, 12, 3),
    'live': 'M16 13l5.223 3.482a.5.5 0 0 0 .777-.416V7.87a.5.5 0 0 0-.752-.432L16 10.5' + rect(2, 6, 14, 12),
    'sound_on': SPEAKER + 'M16 9a5 5 0 0 1 0 6M19.364 18.364a9 9 0 0 0 0-12.728',
    'sound_off': SPEAKER + 'M22 9l-6 6M16 9l6 6',
    'mic': 'M12 2a3 3 0 0 0-3 3v7a3 3 0 0 0 6 0V5a3 3 0 0 0-3-3zM19 10v2a7 7 0 0 1-14 0v-2M12 19v3',
    'ptz': 'M5 9l-3 3 3 3M9 5l3-3 3 3M15 19l-3 3-3-3M19 9l3 3-3 3M2 12h20M12 2v20',
    'snapshot': 'M14.5 4h-5L7 7H4a2 2 0 0 0-2 2v9a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2V9a2 2 0 0 0-2-2h-3z' + circle(12, 13, 3),
    'record': circle(12, 12, 10) + circle(12, 12, 4),
    'calendar': 'M8 2v4M16 2v4M3 10h18' + rect(3, 4, 18, 18),
    'alarm': 'M6 8a6 6 0 0 1 12 0c0 7 3 9 3 9H3s3-2 3-9M10.3 21a1.94 1.94 0 0 0 3.4 0',
    'storage': 'M22 12H2M5.45 5.11L2 12v6a2 2 0 0 0 2 2h16a2 2 0 0 0 2-2v-6l-3.45-6.89A2 2 0 0 0 16.76 4H7.24a2 2 0 0 0-1.79 1.11zM6 16h.01M10 16h.01',
    'network': rect(16, 16, 6, 6, 1) + rect(2, 16, 6, 6, 1) + rect(9, 2, 6, 6, 1) + 'M5 16v-3a1 1 0 0 1 1-1h12a1 1 0 0 1 1 1v3M12 12V8',
    'shield': 'M20 13c0 5-3.5 7.5-7.66 8.95a1 1 0 0 1-.67-.01C7.5 20.5 4 18 4 13V6a1 1 0 0 1 1-1c2 0 4.5-1.2 6.24-2.72a1.17 1.17 0 0 1 1.52 0C14.51 3.81 17 5 19 5a1 1 0 0 1 1 1z',
    'people': 'M16 21v-2a4 4 0 0 0-4-4H6a4 4 0 0 0-4 4v2M22 21v-2a4 4 0 0 0-3-3.87M16 3.13a4 4 0 0 1 0 7.75' + circle(9, 7, 4),
    'person': 'M19 21v-2a4 4 0 0 0-4-4H9a4 4 0 0 0-4 4v2' + circle(12, 7, 4),
    'scan': rect(3, 3, 5, 5, 1) + rect(16, 3, 5, 5, 1) + rect(3, 16, 5, 5, 1) + 'M21 16h-3a2 2 0 0 0-2 2v3M21 21v.01M12 7v3a2 2 0 0 1-2 2H7M3 12h.01M12 3h.01M12 16v.01M16 12h1M21 12v.01M12 21v-1',
    'delete': 'M3 6h18M19 6v14c0 1-1 2-2 2H7c-1 0-2-1-2-2V6M8 6V4c0-1 1-2 2-2h4c1 0 2 1 2 2v2M10 11v6M14 11v6',
    'reload': 'M3 12a9 9 0 0 1 9-9 9.75 9.75 0 0 1 6.74 2.74L21 8M21 3v5h-5M21 12a9 9 0 0 1-9 9 9.75 9.75 0 0 1-6.74-2.74L3 16M8 16H3v5',
    'more': circle(12, 12, 1) + circle(12, 5, 1) + circle(12, 19, 1),
    'fullscreen': 'M8 3H5a2 2 0 0 0-2 2v3M21 8V5a2 2 0 0 0-2-2h-3M3 16v3a2 2 0 0 0 2 2h3M16 21h3a2 2 0 0 0 2-2v-3',
    'fullscreen_exit': 'M8 3v3a2 2 0 0 1-2 2H3M21 8h-3a2 2 0 0 1-2-2V3M3 16h3a2 2 0 0 1 2 2v3M16 21v-3a2 2 0 0 1 2-2h3',
    'zoom_in': GLASS + 'M11 8v6', 'zoom_out': GLASS,
    'zoom_reset': 'M4 14h6v6M20 10h-6V4M14 10l7-7M3 21l7-7',
    'play': 'M6 3l14 9-14 9z', 'pause': rect(14, 4, 4, 16, 1) + rect(6, 4, 4, 16, 1), 'stop': rect(5, 5, 14, 14),
    'faster': 'M13 19l9-7-9-7zM2 19l9-7-9-7z', 'slower': 'M11 19l-9-7 9-7zM22 19l-9-7 9-7z',
    'back': 'M3 12a9 9 0 1 0 9-9 9.75 9.75 0 0 0-6.74 2.74L3 8M3 3v5h5',
    'forward': 'M21 12a9 9 0 1 1-9-9c2.52 0 4.93 1 6.74 2.74L21 8M21 3v5h-5',
    'prev': 'M15 18l-6-6 6-6', 'next': 'M9 18l6-6-6-6', 'up': 'M18 15l-6-6-6 6', 'down': 'M6 9l6 6 6-6',
    'prev2': 'M11 17l-5-5 5-5M18 17l-5-5 5-5', 'next2': 'M6 17l5-5-5-5M13 17l5-5-5-5',
    'arrow_back': 'M12 19l-7-7 7-7M19 12H5',
    'lock': rect(3, 11, 18, 11) + 'M7 11V7a5 5 0 0 1 10 0v4',
    'key': 'M15.5 7.5l2.3 2.3a1 1 0 0 0 1.4 0l2.1-2.1a1 1 0 0 0 0-1.4L19 4M21 2l-9.6 9.6' + circle(7.5, 15.5, 5.5),
    'warning': 'M21.73 18l-8-14a2 2 0 0 0-3.48 0l-8 14A2 2 0 0 0 4 21h16a2 2 0 0 0 1.73-3M12 9v4M12 17h.01',
    'check': 'M20 6L9 17l-5-5', 'close': 'M18 6L6 18M6 6l12 12', 'add': 'M5 12h14M12 5v14',
    'grid': rect(3, 3, 7, 7, 1) + rect(14, 3, 7, 7, 1) + rect(14, 14, 7, 7, 1) + rect(3, 14, 7, 7, 1),
    'update': 'M21 15v4a2 2 0 0 1-2 2H5a2 2 0 0 1-2-2v-4M7 10l5 5 5-5M12 15V3',
    'image': rect(3, 3, 18, 18) + circle(9, 9, 2) + 'M21 15l-3.086-3.086a2 2 0 0 0-2.828 0L6 21',
    'info': circle(12, 12, 10) + 'M12 16v-4M12 8h.01',
    'cloud': 'M17.5 19H9a7 7 0 1 1 6.71-9h1.79a4.5 4.5 0 1 1 0 9z',
    'wifi': 'M12 20h.01M2 8.82a15 15 0 0 1 20 0M5 12.859a10 10 0 0 1 14 0M8.5 16.429a5 5 0 0 1 7 0',
    'theme': circle(12, 12, 10) + 'M12 18a6 6 0 0 0 0-12z',
    'edit': 'M21.174 6.812a1 1 0 0 0-3.986-3.987L3.842 16.174a2 2 0 0 0-.5.83l-1.321 4.352a.5.5 0 0 0 .623.622l4.353-1.32a2 2 0 0 0 .83-.497zM15 5l4 4',
    'hide': 'M10.733 5.076a10.744 10.744 0 0 1 11.205 6.575 1 1 0 0 1 0 .696 10.747 10.747 0 0 1-1.444 2.49M14.084 14.158a3 3 0 0 1-4.242-4.242M17.479 17.499a10.75 10.75 0 0 1-15.417-5.151 1 1 0 0 1 0-.696 10.75 10.75 0 0 1 4.446-5.143M2 2l20 20',
    'show': 'M2.062 12.348a1 1 0 0 1 0-.696 10.75 10.75 0 0 1 19.876 0 1 1 0 0 1 0 .696 10.75 10.75 0 0 1-19.876 0' + circle(12, 12, 3),
    'filter': 'M3 6h18M7 12h10M10 18h4',
    'recorder': rect(2, 2, 20, 8) + rect(2, 14, 20, 8) + 'M6 6h.01M6 18h.01',
    'arrange': circle(9, 12, 1) + circle(9, 5, 1) + circle(9, 19, 1) + circle(15, 12, 1) + circle(15, 5, 1) + circle(15, 19, 1),
    'offline': 'M12 20h.01M8.5 16.429a5 5 0 0 1 7 0M5 12.859a10 10 0 0 1 5.17-2.69M19 12.859a10 10 0 0 0-2.007-1.523M2 8.82a15 15 0 0 1 4.177-2.643M22 8.82a15 15 0 0 0-11.288-3.764M2 2l20 20',
}
# Drawn by Android itself (title bar), so they carry their own colour.
TINTED = {'arrow_back', 'more'}
VEC = '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n    android:width="24dp" android:height="24dp" android:viewportWidth="24" android:viewportHeight="24"{tint}>\n{body}</vector>\n'
if __name__ == '__main__':
    for n, p in ICONS.items():
        open(f'{OUT}/ic_{n}.xml', 'w', newline='\n').write(VEC.format(tint=' android:tint="@color/ink"' if n in TINTED else '', body=
            f'    <path android:strokeColor="#FFFFFFFF" android:strokeWidth="2" android:strokeLineCap="round" android:strokeLineJoin="round"\n        android:pathData="{p}" />\n'))
    if len(sys.argv) > 1:
        open(sys.argv[1], 'w').write('<body style="background:#222;color:#fff;font:12px sans-serif">' + ''.join(
            f'<div style="display:inline-block;width:84px;margin:6px;text-align:center"><svg width=40 height=40 viewBox="0 0 24 24" fill="none" stroke="#fff" stroke-width="2" stroke-linecap="round" stroke-linejoin="round"><path d="{p}"/></svg><br>{n}</div>'
            for n, p in ICONS.items()))
