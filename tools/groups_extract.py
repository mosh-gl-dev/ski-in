"""Pass 1 of the resort grouping: stream the OpenSkiMap dumps once and cache a compact form.

Input : data-sources/openskimap/{ski_areas,lifts,runs}.geojson
Output: data-sources/openskimap/out/groups_cache.pkl
          areas: id -> {n, st, act, places[(cc, iso2, region, locality)], web, pt(lon,lat), src ids}
          feats: list of (kind 'r'|'l', areaIds, km, places[(cc, iso2)], pts[(lon,lat)...], minEl, maxEl, typ, flags)
                 flags: 1 polygon outline, 2 downhill, 4 connection, 8 backcountry (ungroomed route)
                 last item: elevation of every point, metres, -9999 unknown
        Only operating lifts and operating downhill/connection runs are kept (what makes a ski domain).

Run:  python -I tools/groups_extract.py
"""
import json, math, os, pickle, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'data-sources', 'openskimap')
OUT = os.path.join(SRC, 'out', 'groups_cache.pkl')
SKIP_LIFTS = {'railway', 'zip_line'}


def features(path):
    with open(path, encoding='utf-8') as fh:
        for line in fh:
            line = line.strip()
            if not line.startswith('{"type":"Feature"') and not line.startswith('{"properties"'):
                continue
            if line.endswith(','):
                line = line[:-1]
            if line.endswith(']}'):
                line = line[:-2]
            try:
                yield json.loads(line)
            except ValueError:
                continue


def places_of(p):
    out = []
    for pl in p.get('places') or []:
        if not pl:
            continue
        en = (pl.get('localized') or {}).get('en') or {}
        t = (pl.get('iso3166_1Alpha2'), pl.get('iso3166_2'), en.get('region'), en.get('locality'), en.get('country'))
        if t not in out:
            out.append(t)
    return out


def km_of(c):
    s = 0.0
    for i in range(1, len(c)):
        k = math.cos(math.radians((c[i][1] + c[i - 1][1]) / 2))
        s += math.hypot((c[i][0] - c[i - 1][0]) * k, c[i][1] - c[i - 1][1])
    return s * 111.32


def lines_of(g):
    """(points, is_polygon) for every line / outer ring of the geometry."""
    t, c = g.get('type'), g.get('coordinates') or []
    if t == 'LineString':
        return [(c, False)]
    if t == 'MultiLineString':
        return [(l, False) for l in c]
    if t == 'Polygon':
        return [(c[0], True)] if c else []
    if t == 'MultiPolygon':
        return [(p[0], True) for p in c if p]
    return []


def main():
    areas = {}
    for f in features(os.path.join(SRC, 'ski_areas.geojson')):
        p = f['properties']
        g = f['geometry']
        st = p.get('statistics') or {}
        km = 0.0
        for act, a in ((st.get('runs') or {}).get('byActivity') or {}).items():
            if act == 'downhill':
                for dv in (a.get('byDifficulty') or {}).values():
                    km += dv.get('lengthInKm') or 0
        lifts = sum((v.get('count') or 0) for v in ((st.get('lifts') or {}).get('byType') or {}).values())
        if g['type'] == 'Point':
            pt = tuple(g['coordinates'][:2])
        else:
            rings = [g['coordinates'][0]] if g['type'] == 'Polygon' else [q[0] for q in g['coordinates'] if q]
            allp = [q for r in rings for q in r]
            pt = (sum(q[0] for q in allp) / len(allp), sum(q[1] for q in allp) / len(allp)) if allp else None
        areas[p['id']] = {
            'n': p.get('name'), 'st': p.get('status'), 'act': p.get('activities') or [], 'places': places_of(p),
            'web': (p.get('websites') or [None])[0], 'pt': pt, 'km': km, 'lifts': lifts,
            'minEl': st.get('minElevation'), 'maxEl': st.get('maxElevation'),
            'osm': any(s.get('type') == 'openstreetmap' for s in p.get('sources') or []),
            'geom': g['type'],
        }
    print('areas', len(areas), flush=True)
    feats = []
    for kind, fn in (('l', 'lifts.geojson'), ('r', 'runs.geojson')):
        n = 0
        for f in features(os.path.join(SRC, fn)):
            n += 1
            if n % 100000 == 0:
                print(kind, n, len(feats), flush=True)
            p = f['properties']
            if p.get('status') not in (None, 'operating'):
                continue
            if kind == 'r':
                uses = p.get('uses') or []
                if 'downhill' not in uses and 'connection' not in uses:
                    continue
                typ = p.get('difficulty') or ''
            else:
                typ = p.get('liftType') or ''
                if typ in SKIP_LIFTS:
                    continue
            ids = tuple(a['properties']['id'] for a in (p.get('skiAreas') or []) if a.get('properties'))
            pl = tuple({(t[0], t[1]) for t in places_of(p)})
            flags = 0
            if kind == 'r':
                flags = (2 if 'downhill' in uses else 0) | (4 if 'connection' in uses else 0) | \
                        (8 if p.get('grooming') == 'backcountry' else 0)
            for c, poly in lines_of(f['geometry']):
                if len(c) < 2:
                    continue
                els = [q[2] for q in c if len(q) > 2 and q[2] is not None]
                feats.append((kind, ids, km_of(c), pl, tuple((round(q[0], 5), round(q[1], 5)) for q in c),
                              min(els) if els else None, max(els) if els else None, typ, flags | (1 if poly else 0),
                              tuple(int(round(q[2])) if len(q) > 2 and q[2] is not None else -9999 for q in c)))
    print('features', len(feats), flush=True)
    with open(OUT, 'wb') as fh:
        pickle.dump({'areas': areas, 'feats': feats}, fh, protocol=pickle.HIGHEST_PROTOCOL)
    print('wrote', OUT, os.path.getsize(OUT))


if __name__ == '__main__':
    main()
