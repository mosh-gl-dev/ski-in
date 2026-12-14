#!/usr/bin/env python3
"""The resorts of a universe for the app's globe: assets/universe/<u>_preview_blocks.json.

Reads data-sources/universe/out/blocks_<u>.json (written by build_universe.py) and the crop of the map picture
(assets/universe/<u>_preview.json) and writes, for every block, its position in kilometres east / north of
the middle of the cropped picture - the plane the globe maps onto the sphere - with its name, its size and the
id of its largest ski area (the id the resort index of the app knows).

    python tools/universe_blocks_asset.py [eu]
"""
import json, os, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
u = sys.argv[1] if len(sys.argv) > 1 else 'eu'
src = json.load(open(os.path.join(ROOT, 'data-sources', 'universe', 'out', 'blocks_%s.json' % u), encoding='utf-8'))
assets = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'universe')
pic = json.load(open(os.path.join(assets, '%s_preview.json' % u), encoding='utf-8'))

fx, fy, fw, fh = src['frame_km']                      # the frame the picture was drawn from (west, south, width, height)
x0, y0, x1, y1 = pic['crop_px']                       # the crop, in pixels of the full picture (y down)
kpp = pic['km_per_px']
cx = fx + (x0 + x1) / 2.0 * kpp                       # the middle of the crop, universe km
cy = fy + fh - (y0 + y1) / 2.0 * kpp

out = []
for b in sorted(src['blocks'], key=lambda b: b['key']):
    big = max(b['members'], key=lambda m: (m['km'], m['id']))
    # 'გუდაური, Gudauri, Гудаури': the first name in Latin letters when there is one (the app's labels are Latin / Hebrew)
    parts = [x.strip() for x in (b['name'] or big['name'] or '').split(',') if x.strip()]
    latin = [x for x in parts if all(ord(ch) < 0x250 for ch in x)]
    name = (latin or parts or [''])[0]
    out.append({'id': big['id'], 'name': name, 'cc': b['cc'], 'km': b['km'], 'tier': b['tier'],
                'x': round(b['x'] - cx, 3), 'y': round(b['y'] - cy, 3), 'r': b['r']})
path = os.path.join(assets, '%s_preview_blocks.json' % u)
with open(path, 'w', encoding='utf-8') as fh_:
    json.dump({'universe': u, 'blocks': out}, fh_, ensure_ascii=False, separators=(',', ':'))
half_w, half_h = pic['size_px'][0] * kpp / 2, pic['size_px'][1] * kpp / 2
outside = [b['name'] for b in out if abs(b['x']) > half_w or abs(b['y']) > half_h]
print(len(out), 'blocks ->', path, os.path.getsize(path), 'bytes; outside the picture:', len(outside), outside[:5])
for n in ('Ischgl', 'Dolomiti', 'Gudauri', 'Hermon'):
    print(n, [(b['name'], b['x'], b['y'], b['r']) for b in out if n.lower() in b['name'].lower()][:2])
