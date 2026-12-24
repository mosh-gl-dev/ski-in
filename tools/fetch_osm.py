"""Cuts the OpenStreetMap extract of a country into the sites of a group: buildings, streets, streams, cliffs,
lifts with their pylons, huts, peaks - everything within REACH km of the pistes and lifts of a site.

Input : data-sources/osm/austria.osm.pbf   https://download.geofabrik.de/europe/austria.html   (ODbL)
Output: data-sources/osm/sites/<site id>.pkl = list of {'type', 'tags', 'lon', 'lat'} (a node: numbers, a way: arrays)

Run (needs pyosmium, so in its own environment):
  data-sources/pyenv/Scripts/python tools/fetch_osm.py at data-sources/osm/austria.osm.pbf [more.pbf ...] [--new]
"""
import math, os, pickle, sys, time

import numpy as np
import osmium
from scipy import ndimage

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_planet as bp  # noqa: E402

OUT = os.path.join(bp.ROOT, 'data-sources', 'osm', 'sites')
REACH = 1.9
CELL = 0.001            # degrees of latitude; a degree of longitude is cut twice as coarse
STREETS = {'trunk', 'primary', 'secondary', 'tertiary', 'unclassified', 'residential', 'living_street', 'pedestrian', 'service',
           'trunk_link', 'primary_link', 'secondary_link', 'tertiary_link', 'motorway'}
FOOD = {'restaurant', 'cafe', 'bar', 'pub', 'fast_food', 'nightclub', 'biergarten'}
KEYS = ('building', 'highway', 'waterway', 'aerialway', 'natural', 'man_made', 'barrier', 'amenity', 'tourism', 'shop', 'place', 'railway', 'leisure')
KEEP = KEYS + ('name', 'name:he', 'name:en', 'ref', 'ele', 'building:levels', 'building:material', 'building:colour', 'roof:shape', 'roof:colour', 'roof:material',
               'aerialway:occupancy', 'aerialway:bubble', 'aerialway:capacity', 'aerialway:heating', 'tunnel', 'covered', 'layer', 'bridge', 'height', 'historic', 'stars', 'operator', 'service', 'religion')


def wanted_way(t):
    if 'building' in t and t['building'] != 'no':
        return True
    if t.get('highway') in STREETS:
        return True
    if t.get('waterway') in ('river', 'stream', 'canal'):
        return True
    if 'aerialway' in t or t.get('railway') in ('funicular', 'rail', 'narrow_gauge'):
        return True
    if t.get('natural') in ('cliff', 'water', 'glacier') or t.get('barrier') == 'avalanche_protection' or t.get('man_made') in ('avalanche_protection', 'snow_fence'):
        return True
    return t.get('tourism') == 'alpine_hut' or t.get('leisure') in ('pitch', 'ice_rink')


def wanted_node(t):
    return (t.get('aerialway') in ('pylon', 'station') or t.get('natural') in ('peak', 'saddle') or t.get('amenity') in FOOD or t.get('tourism') is not None
            and t.get('tourism') != 'information' or 'shop' in t or t.get('place') in ('village', 'hamlet', 'town', 'city', 'suburb', 'isolated_dwelling')
            or t.get('man_made') in ('snow_cannon', 'cross') or t.get('amenity') == 'place_of_worship')


def mask_of(sites):
    """cell of the country -> the sites that want what is there."""
    lo0 = min(s.lon0 for s in sites) - 1; la0 = min(s.lat0 for s in sites) - 1
    cells = {}
    for i, s in enumerate(sites):
        kx = math.cos(math.radians(s.lat0)) * 111.32
        P = np.concatenate([bp.densify(ln[2], ln[3], 0.05)[0] for ln in s.lines])
        tw = s.real.towns() if s.real else []
        step = 0.1
        lo = np.min([P.min(0)] + [(x - r, y - r) for x, y, r in tw], axis=0) - REACH - 0.3; hi = np.max([P.max(0)] + [(x + r, y + r) for x, y, r in tw], axis=0) + REACH + 0.3
        nx, ny = ((hi - lo) / step).astype(int) + 1
        g = np.ones((ny, nx), bool)
        g[((P[:, 1] - lo[1]) / step).astype(int), ((P[:, 0] - lo[0]) / step).astype(int)] = False
        near = ndimage.distance_transform_edt(g) * step < REACH
        yy, xx = np.mgrid[0:ny, 0:nx]
        X, Y = lo[0] + (xx + .5) * step, lo[1] + (yy + .5) * step
        for x, y, r in tw:
            near |= np.hypot(X - x, Y - y) < r + 0.3
        if s.land is not None:          # (the valley between the parts of the site)
            near |= bp.land_mask(s.land, lo[0] + step / 2, lo[1] + step / 2, nx, ny, step)
        for dx in (-.03, .03):
            for dy in (-.03, .03):
                cx = ((s.lon0 + (X[near] + dx) / kx - lo0) / (2 * CELL)).astype(int); cy = ((s.lat0 + (Y[near] + dy) / 111.2 - la0) / CELL).astype(int)
                for k in set((cy * 100000 + cx).tolist()):
                    cells.setdefault(k, set()).add(i)
    return lo0, la0, {k: tuple(v) for k, v in cells.items()}


def main():
    sys.stdout.reconfigure(encoding='utf-8')
    t0 = time.time()
    os.makedirs(OUT, exist_ok=True)
    _, _, sites = bp.load_sites(sys.argv[1])
    new = '--new' in sys.argv          # only the sites that have no cut yet
    if new:
        sites = [s for s in sites if not os.path.exists(os.path.join(OUT, s.id + '.pkl'))]
    lo0, la0, cells = mask_of(sites)
    print('%d sites, %d cells, %.0fs' % (len(sites), len(cells), time.time() - t0), flush=True)
    got = [[] for _ in sites]
    seen = set()

    def at(lon, lat):
        return cells.get(int((lat - la0) / CELL) * 100000 + int((lon - lo0) / (2 * CELL)))

    for path in [a for a in sys.argv[2:] if a != '--new']:
        fp = osmium.FileProcessor(path, osmium.osm.NODE | osmium.osm.WAY).with_locations().with_filter(osmium.filter.EmptyTagFilter()).with_filter(osmium.filter.KeyFilter(*KEYS))
        n = 0
        for o in fp:
            n += 1
            if n % 2000000 == 0:
                print('  %s: %d objects, %.0fs' % (os.path.basename(path), n, time.time() - t0), flush=True)
            if o.is_node():
                w = at(o.location.lon, o.location.lat)
                if not w or ('n', o.id) in seen:
                    continue
                t = {k.k: k.v for k in o.tags if k.k in KEEP}
                if not wanted_node(t):
                    continue
                seen.add(('n', o.id))
                e = {'type': 'node', 'id': o.id, 'tags': t, 'lon': o.location.lon, 'lat': o.location.lat}
            else:
                nd = o.nodes
                m = len(nd)
                if m < 2:
                    continue
                w = set()
                for k in {0, m // 2, m - 1} if m < 12 else range(0, m, 3):
                    q = nd[k].location
                    if q.valid():
                        w.update(at(q.lon, q.lat) or ())
                if not w or ('w', o.id) in seen:
                    continue
                t = {k.k: k.v for k in o.tags if k.k in KEEP}
                if not wanted_way(t):
                    continue
                seen.add(('w', o.id))
                q = [(x.location.lon, x.location.lat) for x in nd if x.location.valid()]
                e = {'type': 'way', 'id': o.id, 'tags': t, 'lon': np.array([a for a, _ in q]), 'lat': np.array([b for _, b in q])}
            for i in w:
                got[i].append(e)
    tot = 0
    for s, el in zip(sites, got):
        pickle.dump(el, open(os.path.join(OUT, s.id + '.pkl'), 'wb'), protocol=4)
        b = sum('building' in e['tags'] for e in el)
        tot += b
        print('%-46s %6d things, %5d buildings, %3d lifts, %4d pylons, %4d cliffs, %4d streams' % (
            s.title[:46], len(el), b, sum(e['type'] == 'way' and 'aerialway' in e['tags'] for e in el), sum(e['tags'].get('aerialway') == 'pylon' for e in el),
            sum(e['tags'].get('natural') == 'cliff' for e in el), sum('waterway' in e['tags'] for e in el)))
    print('all: %d buildings, %.0fs' % (tot, time.time() - t0))


if __name__ == '__main__':
    main()
