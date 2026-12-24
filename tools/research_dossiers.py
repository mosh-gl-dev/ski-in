"""One small file per site of a group for whoever researches it: where it is, its villages, and every lift and piste
of the map with its number, kind, seats, length and heights.

  python -I -X utf8 tools/research_dossiers.py fr
Needs  tools/reality/keys.json  {site id: key}. A space too big for one person is cut into fragments (FRAGMENTS): every lift goes to the
nearest of the points of a fragment, and each fragment has its own files, <key>~<fragment>.json, which the bake puts together again.   Output: data-sources/research/<group>/in/<key>.json
"""
import json, os, sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_planet as bp  # noqa: E402
import groups_extract as ge  # noqa: E402


# (lat, lon) of the valleys of each fragment
FRAGMENTS = {
    'dolomiti': {'gardena': [(46.556, 11.72), (46.54, 11.64), (46.575, 11.76)], 'badia': [(46.55, 11.87), (46.497, 11.875), (46.437, 11.87), (46.60, 11.90)],
                 'fassa': [(46.47, 11.75), (46.43, 11.68), (46.41, 11.60), (46.49, 11.79)],
                 'cortina': [(46.54, 12.13), (46.51, 12.03), (46.46, 12.22), (46.58, 12.26)], 'civetta': [(46.43, 12.03), (46.39, 12.08), (46.36, 12.13)]},
    'val_di_fiemme': {'fiemme': [(46.36, 11.53), (46.26, 11.49), (46.345, 11.45)], 'rolle': [(46.37, 11.80), (46.345, 11.69), (46.27, 11.78)]},
    'matterhorn': {'cervinia': [(45.93, 7.65), (45.87, 7.62), (45.85, 7.63), (45.81, 7.55)], 'zermatt': [(46.0, 7.75), (45.97, 7.71), (45.98, 7.80)]},
}


def fragments(d):
    """The dossier of a space as one dossier per fragment (or as it is)."""
    cut = FRAGMENTS.get(d['key'])
    if not cut:
        return [d]
    out = []
    names = list(cut); pts = [(n, la, lo) for n in names for la, lo in cut[n]]
    own = {n: [] for n in names}
    for l in d['lifts']:
        la, lo = (l['a'][0] + l['b'][0]) / 2, (l['a'][1] + l['b'][1]) / 2
        own[min(pts, key=lambda q: (q[1] - la) ** 2 + ((q[2] - lo) * 0.69) ** 2)[0]].append(l)
    for n in names:
        L = own[n]; P = np.array([l[e] for l in L for e in ('a', 'b')])
        out.append({**d, 'key': d['key'] + '~' + n, 'fragment_of': d['title'], 'title': n, 'middle': [round(float(v), 5) for v in P.mean(0)],
                    'box': {'south': round(float(P[:, 0].min()), 4), 'north': round(float(P[:, 0].max()), 4), 'west': round(float(P[:, 1].min()), 4), 'east': round(float(P[:, 1].max()), 4)}, 'lifts': L})
    return out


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
        doc = {'key': keys[s.id], 'id': s.id, 'title': s.title, 'he': s.he, 'km': s.km, 'also': r['alias'], 'villages': r['locs'], 'web': r['web'],
                   'middle': [round(s.lat0, 5), round(s.lon0, 5)], 'heights_m': [r['minEl'], r['maxEl']],
                   'box': {'south': round(s.lat0 + P[:, 1].min() / 111.2, 4), 'north': round(s.lat0 + P[:, 1].max() / 111.2, 4),
                           'west': round(s.lon0 + P[:, 0].min() / kx, 4), 'east': round(s.lon0 + P[:, 0].max() / kx, 4)},
                   'lifts': sorted(g['lifts'], key=lambda q: -q['m']), 'runs': sorted(set(g['runs']))[:150]}
        for q in fragments(doc):
            json.dump(q, open(os.path.join(out, q['key'] + '.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
        print('%-16s %3d lifts (%d named) %3d runs' % (keys[s.id], len(g['lifts']), sum(1 for q in g['lifts'] if q['name']), len(g['runs'])))


if __name__ == '__main__':
    main()
