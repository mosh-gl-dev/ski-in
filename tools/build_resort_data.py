"""Build compact ski-resort data for the Ski-In app from OpenSkiMap GeoJSON dumps.

Input  (data-sources/openskimap): ski_areas.geojson, lifts.geojson, runs.geojson
        from https://tiles.openskimap.org/geojson/  (c) OpenStreetMap contributors, ODbL,
        processed by OpenSkiMap.org.
Output (data-sources/openskimap/out):
  areas_world.json.gz      every ski area in the world: name, country, centre, bbox, stats, outline polygon
  europe_resorts.zip       one <areaId>.json per European ski area: its downhill runs and lifts (3D polylines)
  summary.json             counts, per country

Run:  python -I tools/build_resort_data.py
"""
import gzip, json, math, os, sys, zipfile, collections

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'data-sources', 'openskimap')
OUT = os.path.join(SRC, 'out')

EUROPE = set('AD AL AT BA BE BG BY CH CY CZ DE DK EE ES FI FO FR GB GE GR HR HU IE IS IT LI LT LU LV MC MD ME MK '
             'MT NL NO PL PT RO RS SE SI SK SM TR UA VA XK AM AZ'.split())
KEEP_USES = {'downhill', 'snow_park', 'sled', 'connection', 'skitour'}


def features(path):
    """Stream features from a GeoJSON file that has one feature per line."""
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


def r5(v):
    return round(v, 5)


def simplify(pts, tol):
    """Douglas-Peucker on [lon,lat,...] points, tolerance in degrees (lat scale)."""
    if len(pts) < 3:
        return pts
    k = math.cos(math.radians(pts[0][1]))
    keep = [False] * len(pts)
    keep[0] = keep[-1] = True
    stack = [(0, len(pts) - 1)]
    while stack:
        a, b = stack.pop()
        ax, ay = pts[a][0] * k, pts[a][1]
        bx, by = pts[b][0] * k, pts[b][1]
        dx, dy = bx - ax, by - ay
        L = dx * dx + dy * dy
        best, bi = 0.0, -1
        for i in range(a + 1, b):
            px, py = pts[i][0] * k, pts[i][1]
            if L == 0:
                d = math.hypot(px - ax, py - ay)
            else:
                t = max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / L))
                d = math.hypot(px - ax - t * dx, py - ay - t * dy)
            if d > best:
                best, bi = d, i
        if best > tol and bi > 0:
            keep[bi] = True
            stack.append((a, bi))
            stack.append((bi, b))
    return [p for p, f in zip(pts, keep) if f]


def hull(points):
    pts = sorted(set(points))
    if len(pts) < 3:
        return pts
    def cross(o, a, b):
        return (a[0] - o[0]) * (b[1] - o[1]) - (a[1] - o[1]) * (b[0] - o[0])
    lo, up = [], []
    for p in pts:
        while len(lo) >= 2 and cross(lo[-2], lo[-1], p) <= 0:
            lo.pop()
        lo.append(p)
    for p in reversed(pts):
        while len(up) >= 2 and cross(up[-2], up[-1], p) <= 0:
            up.pop()
        up.append(p)
    return lo[:-1] + up[:-1]


def buffer_ring(ring, meters):
    """Push hull vertices outward from the centroid by `meters` (cheap buffer)."""
    if not ring:
        return ring
    cx = sum(p[0] for p in ring) / len(ring)
    cy = sum(p[1] for p in ring) / len(ring)
    k = math.cos(math.radians(cy))
    out = []
    for x, y in ring:
        dx, dy = (x - cx) * k * 111320.0, (y - cy) * 111320.0
        d = math.hypot(dx, dy) or 1.0
        s = (d + meters) / d
        out.append((cx + dx * s / (k * 111320.0), cy + dy * s / 111320.0))
    return out


def flat(coords):
    """[[lon,lat,ele],...] -> [lon,lat,ele,lon,lat,ele,...] rounded; ele -9999 when missing."""
    out = []
    for c in coords:
        out.append(r5(c[0])); out.append(r5(c[1]))
        out.append(int(round(c[2])) if len(c) > 2 and c[2] is not None else -9999)
    return out


def lines_of(geom):
    t = geom.get('type')
    c = geom.get('coordinates') or []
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
    os.makedirs(OUT, exist_ok=True)
    areas = {}
    for f in features(os.path.join(SRC, 'ski_areas.geojson')):
        p = f['properties']
        place = (p.get('places') or [{}])[0] or {}
        en = (place.get('localized') or {}).get('en') or {}
        st = p.get('statistics') or {}
        runs_km = 0.0
        diff = collections.Counter()
        for act, a in ((st.get('runs') or {}).get('byActivity') or {}).items():
            for dname, dv in (a.get('byDifficulty') or {}).items():
                if act == 'downhill':
                    runs_km += dv.get('lengthInKm') or 0
                    diff[dname] += dv.get('count') or 0
        lifts = sum((v.get('count') or 0) for v in ((st.get('lifts') or {}).get('byType') or {}).values())
        g = f['geometry']
        rings = []
        if g['type'] == 'Polygon':
            rings = [g['coordinates'][0]]
        elif g['type'] == 'MultiPolygon':
            rings = [poly[0] for poly in g['coordinates'] if poly]
        areas[p['id']] = {
            'id': p['id'], 'n': p.get('name'), 'cc': place.get('iso3166_1Alpha2'), 'reg': en.get('region'),
            'loc': en.get('locality'), 'country': en.get('country'), 'st': p.get('status'),
            'act': p.get('activities') or [], 'km': round(runs_km, 1), 'lifts': lifts, 'diff': dict(diff),
            'minEl': st.get('minElevation'), 'maxEl': st.get('maxElevation'),
            'web': (p.get('websites') or [None])[0], 'conv': p.get('runConvention'),
            '_rings': rings, '_pt': g['coordinates'] if g['type'] == 'Point' else None, '_pts': [],
            '_runs': [], '_lifts': [],
        }
    print('ski areas', len(areas), flush=True)

    def attach(kind, path):
        n = kept = 0
        for f in features(path):
            n += 1
            p = f['properties']
            ids = [a['properties']['id'] for a in (p.get('skiAreas') or []) if a.get('properties')]
            ids = [i for i in ids if i in areas]
            if not ids:
                continue
            ls = lines_of(f['geometry'])
            if not ls:
                continue
            if kind == 'run':
                uses = p.get('uses') or []
                if not (set(uses) & KEEP_USES):
                    # nordic-only etc: still use it for the outline of point-only areas, but do not store
                    for i in ids:
                        a = areas[i]
                        if not a['_rings']:
                            for c, _ in ls:
                                a['_pts'].extend((r5(q[0]), r5(q[1])) for q in c[::4])
                    continue
                rec = {'n': p.get('name'), 'ref': p.get('ref'), 'd': p.get('difficulty'), 'u': uses,
                       'g': p.get('grooming'), 'lit': p.get('lit'), 'ow': p.get('oneway')}
            else:
                rec = {'n': p.get('name'), 'ref': p.get('ref'), 't': p.get('liftType'), 'cap': p.get('capacity'),
                       'occ': p.get('occupancy'), 'dur': p.get('duration'), 'st': p.get('status')}
            rec = {k: v for k, v in rec.items() if v not in (None, [], '')}
            geoms = []
            for c, is_poly in ls:
                c = simplify(c, 0.00002) if len(c) > 4 else c   # ~2 m
                geoms.append({'p': 1, 'c': flat(c)} if is_poly else {'c': flat(c)})
            rec['geo'] = geoms
            s = json.dumps(rec, ensure_ascii=False, separators=(',', ':'))
            for i in ids:
                a = areas[i]
                if not a['_rings']:
                    for c, _ in ls:
                        a['_pts'].extend((r5(q[0]), r5(q[1])) for q in c[::3])
                        a['_pts'].append((r5(c[-1][0]), r5(c[-1][1])))
                if a['cc'] in EUROPE:
                    a['_runs' if kind == 'run' else '_lifts'].append(s)
                    kept += 1
            if n % 100000 == 0:
                print(kind, n, flush=True)
        print(kind, 'features', n, 'stored for Europe', kept, flush=True)

    attach('lift', os.path.join(SRC, 'lifts.geojson'))
    attach('run', os.path.join(SRC, 'runs.geojson'))

    world = []
    per_country = collections.Counter()
    eu_with_detail = 0
    with zipfile.ZipFile(os.path.join(OUT, 'europe_resorts.zip'), 'w', zipfile.ZIP_DEFLATED, compresslevel=9) as z:
        for a in areas.values():
            rings = [[(q[0], q[1]) for q in simplify(r, 0.0002)] for r in a['_rings']]   # ~20 m
            src = 'osm'
            if not rings and len(a['_pts']) >= 3:
                h = hull(a['_pts'])
                if len(h) >= 3:
                    rings = [buffer_ring(h, 150.0)]
                    src = 'hull'
            allp = [q for r in rings for q in r]
            if allp:
                bbox = [min(q[0] for q in allp), min(q[1] for q in allp), max(q[0] for q in allp), max(q[1] for q in allp)]
                lon, lat = (bbox[0] + bbox[2]) / 2, (bbox[1] + bbox[3]) / 2
            elif a['_pt']:
                lon, lat = a['_pt'][0], a['_pt'][1]
                bbox = [lon - 0.01, lat - 0.007, lon + 0.01, lat + 0.007]
                src = 'point'
            else:
                continue
            detail = a['cc'] in EUROPE and (a['_runs'] or a['_lifts'])
            rec = {k: v for k, v in a.items() if not k.startswith('_') and v not in (None, [], {}, '')}
            rec.update({'lat': r5(lat), 'lon': r5(lon), 'bbox': [r5(v) for v in bbox], 'src': src,
                        'poly': [[v for q in r for v in (r5(q[0]), r5(q[1]))] for r in rings]})
            if detail:
                rec['det'] = 1
                eu_with_detail += 1
                z.writestr(a['id'] + '.json', '{"id":"%s","runs":[%s],"lifts":[%s]}' % (
                    a['id'], ','.join(a['_runs']), ','.join(a['_lifts'])))
            world.append(rec)
            per_country[a['cc'] or '??'] += 1
    world.sort(key=lambda r: (-(r.get('km') or 0), r.get('n') or ''))
    with gzip.open(os.path.join(OUT, 'areas_world.json.gz'), 'wt', encoding='utf-8', compresslevel=9) as fh:
        json.dump({'v': 1, 'source': 'OpenSkiMap.org / OpenStreetMap contributors (ODbL)', 'areas': world}, fh,
                  ensure_ascii=False, separators=(',', ':'))
    summary = {'areas_world': len(world), 'europe_areas': sum(v for k, v in per_country.items() if k in EUROPE),
               'europe_areas_with_runs_or_lifts': eu_with_detail,
               'with_osm_polygon': sum(1 for r in world if r['src'] == 'osm'),
               'with_derived_outline': sum(1 for r in world if r['src'] == 'hull'),
               'point_only': sum(1 for r in world if r['src'] == 'point'),
               'per_country': dict(per_country.most_common())}
    json.dump(summary, open(os.path.join(OUT, 'summary.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    sys.stdout.reconfigure(encoding='utf-8')
    print(json.dumps({k: v for k, v in summary.items() if k != 'per_country'}, indent=1))
    for fn in os.listdir(OUT):
        print(fn, os.path.getsize(os.path.join(OUT, fn)))
    for r in world:
        if 'Ischgl' in (r.get('n') or ''):
            print('ISCHGL', {k: v for k, v in r.items() if k != 'poly'}, 'poly pts', sum(len(p) // 2 for p in r['poly']))


if __name__ == '__main__':
    main()
