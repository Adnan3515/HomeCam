"""Turns design-tokens/*.json into Android resources. Run from the AFCam folder: python tools/make_tokens.py"""
import json, os

RES = 'app/src/main/res'
HEAD = '<?xml version="1.0" encoding="utf-8"?>\n<!-- Made by tools/make_tokens.py from design-tokens/. Do not edit by hand. -->\n<resources>\n'
load = lambda p: json.load(open(f'design-tokens/{p}', encoding='utf8'))
base, light, dark = load('tokens.json'), load('themes/light.json'), load('themes/dark.json')
assert light['color'].keys() == dark['color'].keys(), 'both themes need the same colours'


def write(folder, name, lines):
    os.makedirs(f'{RES}/{folder}', exist_ok=True)
    with open(f'{RES}/{folder}/{name}', 'w', encoding='utf8', newline='\n') as f:
        f.write(HEAD + ''.join(f'    {l}\n' for l in lines) + '</resources>\n')


ident = lambda s: s.replace('-', '_')
colors = lambda d: [f'<color name="{ident(k)}">{v}</color>' for k, v in d.items()]
write('values', 'tokens_color.xml', colors({**light['color'], **base['color']}))
write('values-night', 'tokens_color.xml', colors(dark['color']))
write('values', 'tokens_size.xml',
      [f'<dimen name="{g}_{ident(k)}">{v}dp</dimen>' for g in ('space', 'radius', 'size') for k, v in base[g].items()] +
      [f'<integer name="motion_{k}">{v}</integer>' for k, v in base['motion'].items()])
types = []
for k, (size, weight) in base['type'].items():
    name = ''.join(w.capitalize() for w in k.split('-'))
    font = 'monospace' if k == 'code' else 'sans-serif-medium' if weight in (500, 600) else 'sans-serif'
    types += [f'<style name="Type.{name}" parent="TextAppearance.AppCompat">',
              f'    <item name="android:textSize">{size}sp</item>',
              f'    <item name="android:fontFamily">{font}</item>',
              f'    <item name="android:textStyle">{"bold" if weight == 700 else "normal"}</item>',
              '    <item name="android:textColor">@color/ink</item>',
              '    <item name="android:letterSpacing">0</item>', '</style>']
write('values', 'tokens_type.xml', ['<style name="Type" parent="TextAppearance.AppCompat" />'] + types)
print('tokens written')
