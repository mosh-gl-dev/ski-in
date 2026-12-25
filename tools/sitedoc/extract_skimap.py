#!/usr/bin/env python3
"""Cut the OpenSkiMap lifts and runs of one site out of the big (git-ignored) dumps, keeping their ids, so
that make_doc.py can run on any clone.

Input : data-sources/openskimap/{lifts,runs}.geojson, data-sources/openskimap/out/resort_groups.json
        (the features of the site's ski areas, plus the area-less ones inside their bounding box)
Output: data-sources/sitedocs/src/<site>.skimap.json   (sorted, deterministic)

    python -I -X utf8 tools/sitedoc/extract_skimap.py 3e67d6a45d39
"""
import json
import os
import re
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from planet_io import ROOT  # noqa: E402

SKI = os.path.join(ROOT, 'data-sources', 'openskimap')
OUT = os.path.join(ROOT, 'data-sources', 'sitedocs', 'src')
KEEP = ('id', 'type', 'name', 'ref', 'liftType', 'difficulty', 'uses', 'status', 'bubble', 'occupancy', 'capacity', 'grooming', 'oneway')


def features(path, needles):
    with open(path, encoding='utf-8') as fh:
        for line in fh:
            if not any(n in line for n in needles):
                continue
            line = line.strip().rstrip(',')
            if line.endswith(']}'):
                line = line[:-2]
            try:
                yield json.loads(line)
            except ValueError:
                continue


MARGIN = 0.01        # degrees round the bounding box of the site's own features


def coords(g):
    if g['type'] == 'LineString':
        return g['coordinates']
    if g['type'] in ('Polygon', 'MultiLineString'):
        return [c for part in g['coordinates'] for c in part]
    if g['type'] == 'MultiPolygon':
        return [c for poly in g['coordinates'] for part in poly for c in part]
    return [g['coordinates']] if g['type'] == 'Point' else []


def src_key(s):
    """'way/22995191' of OpenStreetMap -> 'osm:way/22995191'."""
    return {'openstreetmap': 'osm'}.get(s['type'], s['type']) + ':' + s['id']


def slim(f):
    p = f['properties']
    out = {k: p.get(k) for k in KEEP if p.get(k) not in (None, '', [], {})}
    out['src'] = sorted(src_key(s) for s in p.get('sources') or [])
    st = []
    for q in p.get('stations') or []:
        qp = q.get('properties') or {}
        c = q['geometry']['coordinates']
        st.append({'id': qp.get('id'), 'name': qp.get('name'), 'position': qp.get('position'), 'll': [c[1], c[0]],
                   'src': sorted(src_key(s) for s in qp.get('sources') or [])})
    if st:
        out['stations'] = st
    g = f['geometry']
    out['geom'] = g['type']
    if g['type'] == 'LineString':
        out['ll'] = [[c[1], c[0]] for c in g['coordinates']]
    elif g['type'] == 'Polygon':
        out['ll'] = [[c[1], c[0]] for c in g['coordinates'][0]]
    elif g['type'] == 'MultiLineString':
        out['parts'] = [[[c[1], c[0]] for c in part] for part in g['coordinates']]
    elif g['type'] == 'MultiPolygon':
        out['parts'] = [[[c[1], c[0]] for c in poly[0]] for poly in g['coordinates']]
    return out


def main(site_id):
    rg = json.load(open(os.path.join(SKI, 'out', 'resort_groups.json'), encoding='utf-8'))
    rec = next(r for r in rg['sites'] if r['id'] == site_id)
    areas = set(rec['areas'])
    out = {'format': 'sitedoc-skimap/1', 'site': site_id, 'areas': sorted(areas)}
    got = {}
    for kind, fn in (('lifts', 'lifts.geojson'), ('runs', 'runs.geojson')):
        got[kind] = [f for f in features(os.path.join(SKI, fn), areas)
                     if any(a['properties']['id'] in areas for a in f['properties'].get('skiAreas') or [])]
    # features that belong to no ski area but lie among the site's own (short links, area-less pistes): the
    # grouping puts them into the site (tools/build_resort_groups.py), so the bake draws them too
    pts = [c for k in got for f in got[k] for c in coords(f['geometry'])]
    lo = (min(c[0] for c in pts) - MARGIN, min(c[1] for c in pts) - MARGIN)
    hi = (max(c[0] for c in pts) + MARGIN, max(c[1] for c in pts) + MARGIN)
    out['bbox'] = [round(lo[1], 5), round(lo[0], 5), round(hi[1], 5), round(hi[0], 5)]
    for kind, fn in (('lifts', 'lifts.geojson'), ('runs', 'runs.geojson')):
        free = [f for f in features(os.path.join(SKI, fn), ['"skiAreas":[]'])
                if not f['properties'].get('skiAreas') and all(lo[0] <= c[0] <= hi[0] and lo[1] <= c[1] <= hi[1] for c in coords(f['geometry']))]
        F = [slim(f) for f in got[kind]] + [dict(slim(f), no_area=True) for f in free]
        out[kind] = sorted(F, key=lambda q: q['id'])
        print(kind, len(got[kind]), '+', len(free), 'without an area')
    os.makedirs(OUT, exist_ok=True)
    path = os.path.join(OUT, site_id + '.skimap.json')
    with open(path, 'w', encoding='utf-8', newline='\n') as fh:
        json.dump(out, fh, ensure_ascii=False, sort_keys=True, separators=(',', ':'))
        fh.write('\n')
    print('->', path, os.path.getsize(path), 'bytes')


def write_out(out):
    os.makedirs(OUT, exist_ok=True)
    path = os.path.join(OUT, out['site'] + '.skimap.json')
    with open(path, 'w', encoding='utf-8', newline='\n') as fh:
        json.dump(out, fh, ensure_ascii=False, sort_keys=True, separators=(',', ':'))
        fh.write('\n')
    return path


ID_RE = re.compile(r'"id":\s*"([^"]+)"')


def main_many(site_ids, force=False):
    """The same output as main() for many sites, in one pass over each dump (the runs dump is ~0.9 GB).
    Sites with an extract already are left alone unless [force]. Sites without a resort group are skipped."""
    rg = json.load(open(os.path.join(SKI, 'out', 'resort_groups.json'), encoding='utf-8'))
    recs = {r['id']: r for r in rg['sites']}
    todo = [s for s in site_ids if s in recs and (force or not os.path.exists(os.path.join(OUT, s + '.skimap.json')))]
    if not todo:
        return []
    by_area = {}
    for s in todo:
        for a in recs[s]['areas']:
            by_area.setdefault(a, []).append(s)
    got = {s: {'lifts': [], 'runs': []} for s in todo}
    free = {'lifts': [], 'runs': []}
    for kind, fn in (('lifts', 'lifts.geojson'), ('runs', 'runs.geojson')):
        with open(os.path.join(SKI, fn), encoding='utf-8') as fh:
            for line in fh:
                noarea = '"skiAreas":[]' in line
                if not noarea and not any(i in by_area for i in ID_RE.findall(line)):
                    continue
                line = line.strip().rstrip(',')
                if line.endswith(']}'):
                    line = line[:-2]
                try:
                    f = json.loads(line)
                except ValueError:
                    continue
                sa = f['properties'].get('skiAreas') or []
                if not sa:
                    if noarea:
                        cs = coords(f['geometry'])
                        if cs:
                            free[kind].append((min(c[0] for c in cs), min(c[1] for c in cs), max(c[0] for c in cs), max(c[1] for c in cs), f))
                    continue
                hit = set()
                for a in sa:
                    hit.update(by_area.get(a['properties']['id'], ()))
                for s in hit:
                    got[s][kind].append(f)
        print(kind, 'scanned', file=sys.stderr)
    done = []
    for s in todo:
        g = got[s]
        pts = [c for k in g for f in g[k] for c in coords(f['geometry'])]
        if not pts:
            print('no OpenSkiMap features for', s, file=sys.stderr)
            continue
        lo = (min(c[0] for c in pts) - MARGIN, min(c[1] for c in pts) - MARGIN)
        hi = (max(c[0] for c in pts) + MARGIN, max(c[1] for c in pts) + MARGIN)
        out = {'format': 'sitedoc-skimap/1', 'site': s, 'areas': sorted(set(recs[s]['areas']))}
        out['bbox'] = [round(lo[1], 5), round(lo[0], 5), round(hi[1], 5), round(hi[0], 5)]
        for kind in ('lifts', 'runs'):
            fr = [f for x0, y0, x1, y1, f in free[kind] if lo[0] <= x0 and x1 <= hi[0] and lo[1] <= y0 and y1 <= hi[1]]
            F = [slim(f) for f in g[kind]] + [dict(slim(f), no_area=True) for f in fr]
            out[kind] = sorted(F, key=lambda q: q['id'])
        write_out(out)
        done.append(s)
    return done


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    if sys.argv[1] == '--planet':                    # every site of a planet that has no extract yet
        from planet_io import Planet  # noqa: E402
        print(main_many([q['id'] for q in Planet(sys.argv[2]).sites], force='--force' in sys.argv))
    else:
        main(sys.argv[1])
