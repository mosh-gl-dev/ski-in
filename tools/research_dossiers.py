"""One small file per site of a group for whoever researches it: where it is, its villages, and every lift and piste
of the map with its number, kind, seats, length and heights.

  python -I -X utf8 tools/research_dossiers.py fr
Needs  tools/reality/keys.json  {site id: key}.   Output: data-sources/research/<group>/in/<key>.json
"""
import json, os, sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_planet as bp  # noqa: E402
import groups_extract as ge  # noqa: E402


def main():
    group = sys.argv[1]
    _, _, sites = bp.load_sites(group)
    keys = json.load(open(os.path.join(bp.ROOT, 'tools', 'reality', 'keys.json'), encoding='utf-8'))
    rg = {r['id']: r for r in json.load(open(os.path.join(bp.SRC, 'resort_groups.json'), encoding='utf-8'))['sites']}
    want = {}
    for s in sites:
        for ln in s.lines:
            want.setdefault(ln[5], set()).add(s.id)
    got = {s.id: {'lifts': [], 'runs': []} for s in sites}
    for what in ('lifts', 'runs'):
        for f in ge.features(os.path.join(ge.SRC, what + '.geojson')):
            p = f['properties']
            for pts, _poly in ge.lines_of(f['geometry']):
                a = (round(pts[0][0], 5), round(pts[0][1], 5)); b = (round(pts[-1][0], 5), round(pts[-1][1], 5))
                for sid in want.get((a, b), want.get((b, a), ())):
                    z = [q[2] for q in pts if len(q) > 2]
                    if what == 'lifts':
                        got[sid]['lifts'].append({'name': p.get('name'), 'ref': p.get('ref'), 'type': p.get('liftType'), 'seats': p.get('occupancy'), 'bubble': p.get('bubble'),
                                                  'status': p.get('status'), 'm': round(ge.km_of(pts) * 1000), 'from_m': round(z[0]) if z else None, 'to_m': round(z[-1]) if z else None,
                                                  'a': [round(a[1], 5), round(a[0], 5)], 'b': [round(b[1], 5), round(b[0], 5)]})
                    elif p.get('name') or p.get('ref'):
                        got[sid]['runs'].append(' '.join(str(x) for x in (p.get('ref'), p.get('name'), '(%s)' % p.get('difficulty')) if x))
    out = os.path.join(bp.ROOT, 'data-sources', 'research', group, 'in')
    os.makedirs(out, exist_ok=True)
    for s in sites:
        r = rg[s.id]; P = np.concatenate([ln[2] for ln in s.lines])
        kx = np.cos(np.radians(s.lat0)) * 111.32
        g = got[s.id]
        json.dump({'key': keys[s.id], 'id': s.id, 'title': s.title, 'he': s.he, 'km': s.km, 'also': r['alias'], 'villages': r['locs'], 'web': r['web'],
                   'middle': [round(s.lat0, 5), round(s.lon0, 5)], 'heights_m': [r['minEl'], r['maxEl']],
                   'box': {'south': round(s.lat0 + P[:, 1].min() / 111.2, 4), 'north': round(s.lat0 + P[:, 1].max() / 111.2, 4),
                           'west': round(s.lon0 + P[:, 0].min() / kx, 4), 'east': round(s.lon0 + P[:, 0].max() / kx, 4)},
                   'lifts': sorted(g['lifts'], key=lambda q: -q['m']), 'runs': sorted(set(g['runs']))[:150]},
                  open(os.path.join(out, keys[s.id] + '.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
        print('%-16s %3d lifts (%d named) %3d runs' % (keys[s.id], len(g['lifts']), sum(1 for q in g['lifts'] if q['name']), len(g['runs'])))


if __name__ == '__main__':
    main()
