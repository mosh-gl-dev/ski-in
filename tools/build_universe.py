"""Bake the "universe" of the Ski-In 3D viewer: LAYOUT stage (no tiles, no heights, no .skiu yet).

A universe is a flat plane (metres, north up) in which every ski domain is a RIGID block at true scale
and only the empty space between the blocks is shrunk, so that all of Europe fits on one small continent.

Input  (data-sources/openskimap): ski_areas.geojson, lifts.geojson, runs.geojson  (raw OpenSkiMap dumps,
        (c) OpenStreetMap contributors, ODbL)  and  tools/universe_layout.json (parameters + manual anchors).
Output (data-sources/universe/out):
  layout_eu.json        block key -> Enu origin + universe position (+ hull, members). A later run can pin it
                        with --pin so that a re-bake does not move the map.
  warp_eu.json          the continuous piecewise-linear map W: vertices (lon, lat, u, v) + triangles
  borders_eu.json       imaginary country borders (polylines in universe metres)
  enu_vectors_eu.json   test vectors for a Kotlin parity test of Enu and of block -> universe
  summary_eu.json       measured numbers and the result of every bake assert
  layout_eu.png         preview of the universe;  layout_eu_real.png  the same blocks at their real positions

Run:  python tools/build_universe.py            (add --no-cache after the OpenSkiMap dumps changed,
                                                  --pin data-sources/universe/out/layout_eu.json to pin)

Pipeline
  1. load      downhill ski areas of the universe's countries, their runs and lifts (each feature once)
  2. blocks    domains (areas sharing a run or lift) -> convex hull + margin -> merge intersecting hulls
               up to a size limit -> make the rest disjoint. A block is rigid: inside it U = P + Enu(lat, lon).
  3. clusters  country x massif; the Alps are forced into one cluster
  4. layout    two linear least-squares solves on real bearings (blocks inside a cluster, then clusters).
               The target of a pair is the real vector between the two nearest hull points with its length
               replaced by the line integral of the scale field s = f'(2 * distance to the nearest block),
               f(g) = g0 + s*ln(1 + (g - g0)/s): an empty gap of width g becomes f(g), never larger than g.
  5. warp      Delaunay over hull vertices + Steiner points + outer frame; hull vertices map rigidly,
               Steiner points harmonically. Bake asserts: every hull edge present, blocks disjoint, no
               flipped triangle, run-vertex round trip < 0.5 m, no outside point mapped into a hull.
  6. borders   Voronoi in universe space over run/lift vertices labelled by each feature's own country.
  7. preview   PNGs + summary.

Everything is deterministic: sorted processing, no randomness. Asserts raise BakeError (exit code 2).
"""
import argparse, collections, gzip, hashlib, json, math, os, pickle, sys, time

import numpy as np

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'data-sources', 'openskimap')
OUT = os.path.join(ROOT, 'data-sources', 'universe', 'out')
CONFIG = os.path.join(ROOT, 'tools', 'universe_layout.json')

KEEP_USES = {'downhill', 'snow_park', 'sled', 'connection', 'skitour'}     # what the app stores (build_resort_data.py)
HULL_USES = {'downhill', 'snow_park', 'connection'}                        # what shapes a block
DIFFS = ['novice', 'easy', 'intermediate', 'advanced', 'expert', 'freeride', 'extreme', 'other']
CACHE_VERSION = 4


class BakeError(Exception):
    """A bake assert failed. Never downgraded to a warning."""


def log(*a):
    print('[%7.1fs]' % (time.time() - T0), *a, flush=True)


T0 = time.time()
for _s in (sys.stdout, sys.stderr):
    try:
        _s.reconfigure(encoding='utf-8')
    except Exception:
        pass


# --------------------------------------------------------------------------------------------------------
# Enu: MUST stay identical to app/src/main/java/app/skiin/viewer/ViewerGeo.kt (class Enu).
# --------------------------------------------------------------------------------------------------------
class Enu:
    """Local tangent-plane projection (east / north metres) around a fixed origin. Works on numpy arrays."""

    def __init__(self, lat0, lon0):
        self.lat0 = float(lat0)
        self.lon0 = float(lon0)
        phi = math.radians(min(89.0, max(-89.0, self.lat0)))
        self.m_per_deg_lat = 111132.954 - 559.822 * math.cos(2 * phi) + 1.175 * math.cos(4 * phi)
        self.m_per_deg_lon = max(1.0, 111412.84 * math.cos(phi) - 93.5 * math.cos(3 * phi) + 0.118 * math.cos(5 * phi))

    def east(self, lon):
        d = np.asarray(lon, dtype=np.float64) - self.lon0
        d = np.where(d > 180.0, d - 360.0, np.where(d < -180.0, d + 360.0, d))
        return d * self.m_per_deg_lon

    def north(self, lat):
        return (np.asarray(lat, dtype=np.float64) - self.lat0) * self.m_per_deg_lat

    def lat(self, north):
        return np.clip(self.lat0 + np.asarray(north, dtype=np.float64) / self.m_per_deg_lat, -90.0, 90.0)

    def lon(self, east):
        l = self.lon0 + np.asarray(east, dtype=np.float64) / self.m_per_deg_lon
        return np.where(l > 180.0, l - 360.0, np.where(l < -180.0, l + 360.0, l))

    def xy(self, lon, lat):
        return np.stack([self.east(lon), self.north(lat)], axis=-1)

    def lonlat(self, xy):
        xy = np.asarray(xy, dtype=np.float64)
        return np.stack([self.lon(xy[..., 0]), self.lat(xy[..., 1])], axis=-1)


# --------------------------------------------------------------------------------------------------------
# 1. load
# --------------------------------------------------------------------------------------------------------
def raw_features(path):
    """Stream features from an OpenSkiMap GeoJSON dump (one feature per line)."""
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


def lines_of(geom):
    t = geom.get('type')
    c = geom.get('coordinates') or []
    if t == 'LineString':
        return [c]
    if t == 'MultiLineString':
        return list(c)
    if t == 'Polygon':
        return [c[0]] if c else []
    if t == 'MultiPolygon':
        return [p[0] for p in c if p]
    return []


def countries_of(props):
    out = []
    for pl in props.get('places') or []:
        cc = (pl or {}).get('iso3166_1Alpha2')
        if cc and cc not in out:
            out.append(cc)
    return out


def load(cfg, use_cache):
    """Areas of the universe and their runs / lifts, straight from the raw dumps.

    Returns (areas, feats):
      areas  id -> dict(id, name, cc, ccs, km, lifts, lon, lat)             (in scope only)
      feats  dict of parallel lists / arrays, one entry per polyline:
             kind (0 run, 1 lift), hull (shapes a block), diff, ccs (tuple of countries), areas (tuple of ids),
             start (offset into lon / lat, n + 1 entries), lon, lat
    """
    countries = sorted(set(cfg['countries']))
    files = [os.path.join(SRC, n) for n in ('ski_areas.geojson', 'lifts.geojson', 'runs.geojson')]
    sig = hashlib.sha1(json.dumps([CACHE_VERSION, countries, [(os.path.getsize(f), int(os.path.getmtime(f))) for f in files]]
                                  ).encode()).hexdigest()
    cache = os.path.join(OUT, 'cache', 'features_%s.pkl.gz' % cfg['universe'])
    if use_cache and os.path.exists(cache):
        with gzip.open(cache, 'rb') as fh:
            got = pickle.load(fh)
        if got.get('sig') == sig:
            log('load: cache hit', cache)
            return got['areas'], got['feats']
    cset = set(countries)
    areas = {}
    skipped = collections.Counter()
    for f in raw_features(files[0]):
        p = f['properties']
        ccs = countries_of(p)
        if ccs and not (set(ccs) & cset):
            continue                       # another universe (an area without places is resolved by its features)
        if 'downhill' not in (p.get('activities') or []):
            skipped['not downhill (nordic only / no activity)'] += 1
            continue
        if p.get('status') != 'operating':
            skipped['downhill but not operating'] += 1
            continue
        st = p.get('statistics') or {}
        km = 0.0
        for dv in ((((st.get('runs') or {}).get('byActivity') or {}).get('downhill') or {}).get('byDifficulty') or {}).values():
            km += dv.get('lengthInKm') or 0.0
        nlifts = sum((v.get('count') or 0) for v in ((st.get('lifts') or {}).get('byType') or {}).values())
        g = f['geometry']
        pts = [q for ring in lines_of(g) for q in ring] if g['type'] != 'Point' else [g['coordinates']]
        lon = (min(q[0] for q in pts) + max(q[0] for q in pts)) / 2
        lat = (min(q[1] for q in pts) + max(q[1] for q in pts)) / 2
        areas[p['id']] = {'id': p['id'], 'name': p.get('name') or '', 'cc': ccs[0] if ccs else None, 'ccs': ccs,
                          'km': round(km, 2), 'lifts': nlifts, 'lon': lon, 'lat': lat}
    log('load: candidate areas', len(areas))

    kind, hull, diff, fccs, fareas, start, lon, lat = [], [], [], [], [], [0], [], []
    votes = collections.defaultdict(collections.Counter)
    for k, path in ((1, files[1]), (0, files[2])):
        n = 0
        for f in raw_features(path):
            n += 1
            if n % 200000 == 0:
                log('load:', os.path.basename(path), n)
            p = f['properties']
            ids = sorted({a['properties']['id'] for a in (p.get('skiAreas') or []) if a.get('properties')} & areas.keys())
            if not ids:
                continue
            uses = set(p.get('uses') or [])
            if k == 0 and not (uses & KEEP_USES):
                continue
            ccs = tuple(countries_of(p))
            for i in ids:
                for c in ccs:
                    votes[i][c] += 1
            operating = p.get('status') in (None, 'operating')
            h = operating and (k == 1 or bool(uses & HULL_USES))
            d = DIFFS.index(p['difficulty']) if p.get('difficulty') in DIFFS else -1
            for c in lines_of(f['geometry']):
                if len(c) < 2:
                    continue
                kind.append(k); hull.append(h); diff.append(d); fccs.append(ccs); fareas.append(tuple(ids))
                lon.extend(q[0] for q in c); lat.extend(q[1] for q in c)
                start.append(len(lon))
    # the country of an area = the country most of its runs and lifts are in (places[0] of an area that
    # touches a border is often the neighbour); then drop what is out of scope
    for a in areas.values():
        if votes[a['id']]:
            a['cc'] = sorted(votes[a['id']].items(), key=lambda kv: (-kv[1], kv[0]))[0][0]
            if a['cc'] not in a['ccs']:
                a['ccs'] = [a['cc']] + a['ccs']
    for a in areas.values():
        if a['cc'] not in cset:
            skipped['country out of scope (%s)' % a['cc']] += 1
    areas = {i: a for i, a in areas.items() if a['cc'] in cset}
    keep = [j for j in range(len(kind)) if any(i in areas for i in fareas[j])]
    start = np.asarray(start, dtype=np.int64)
    lon = np.asarray(lon, dtype=np.float64)
    lat = np.asarray(lat, dtype=np.float64)
    sel = np.concatenate([np.arange(start[j], start[j + 1]) for j in keep]) if keep else np.zeros(0, np.int64)
    feats = {
        'kind': np.asarray([kind[j] for j in keep], dtype=np.int8),
        'hull': np.asarray([hull[j] for j in keep], dtype=bool),
        'diff': np.asarray([diff[j] for j in keep], dtype=np.int8),
        'ccs': [fccs[j] for j in keep],
        'areas': [tuple(i for i in fareas[j] if i in areas) for j in keep],
        'start': np.concatenate([[0], np.cumsum([start[j + 1] - start[j] for j in keep])]).astype(np.int64),
        'lon': lon[sel], 'lat': lat[sel],
    }
    log('load: areas in scope', len(areas), 'polylines', len(keep), 'vertices', len(sel), 'skipped', dict(skipped))
    os.makedirs(os.path.dirname(cache), exist_ok=True)
    with gzip.open(cache, 'wb', compresslevel=3) as fh:
        pickle.dump({'sig': sig, 'areas': areas, 'feats': feats, 'skipped': dict(skipped)}, fh, protocol=4)
    return areas, feats


# --------------------------------------------------------------------------------------------------------
# 2. blocks
# --------------------------------------------------------------------------------------------------------
class Block:
    """A rigid piece of the universe: U = pos + Enu(lat0, lon0)(lat, lon) for every point inside `hull`."""
    __slots__ = ('key', 'name', 'cc', 'members', 'core', 'disc_r', 'lat0', 'lon0', 'enu', 'hull_xy', 'hull_ll',
                 'cluster', 'q', 'pos', 'km')

    def frame(self, pin=None):
        """Enu origin = centre of the core's bounding box (rounded, so that it can be stored exactly)."""
        if pin is not None:
            self.lat0, self.lon0 = pin
        else:
            self.lon0 = round(float(self.core[:, 0].min() + self.core[:, 0].max()) / 2, 5)
            self.lat0 = round(float(self.core[:, 1].min() + self.core[:, 1].max()) / 2, 5)
        self.enu = Enu(self.lat0, self.lon0)


def ring_ccw(xy):
    """Vertices of a ring without the closing duplicate, counter-clockwise."""
    xy = np.asarray(xy, dtype=np.float64)
    if len(xy) > 1 and np.all(xy[0] == xy[-1]):
        xy = xy[:-1]
    x, y = xy[:, 0], xy[:, 1]
    if np.sum(x * np.roll(y, -1) - np.roll(x, -1) * y) < 0:
        xy = xy[::-1]
    return np.ascontiguousarray(xy)


def diameter(xy):
    d = xy[:, None, :] - xy[None, :, :]
    return float(np.sqrt((d * d).sum(-1).max()))


def densify(xy, max_len):
    """Split the edges of a closed ring so that none is longer than max_len."""
    out = []
    for i in range(len(xy)):
        a, b = xy[i], xy[(i + 1) % len(xy)]
        k = max(1, int(math.ceil(float(np.hypot(*(b - a))) / max_len)))
        for t in range(k):
            out.append(a + (b - a) * (t / k))
    return np.asarray(out)


def build_blocks(cfg, areas, feats, pin):
    import shapely
    from shapely import STRtree
    P = cfg['blocks']
    margin = P['margin_km'] * 1000.0
    G = Enu(cfg['anchor']['lat'], cfg['anchor']['lon'])       # one affine frame for all intersection tests
    n = len(feats['kind'])
    start, lon, lat = feats['start'], feats['lon'], feats['lat']

    # domains: areas that share a run or a lift
    parent = {i: i for i in areas}

    def find(x):
        while parent[x] != x:
            parent[x] = parent[parent[x]]
            x = parent[x]
        return x

    for j in range(n):
        if feats['hull'][j]:
            ids = feats['areas'][j]
            for b in ids[1:]:
                ra, rb = find(ids[0]), find(b)
                if ra != rb:
                    parent[max(ra, rb)] = min(ra, rb)
    pts = collections.defaultdict(list)
    for j in range(n):
        if feats['hull'][j]:
            pts[find(feats['areas'][j][0])].append((start[j], start[j + 1]))
    members = collections.defaultdict(list)
    for i in sorted(areas):
        members[find(i)].append(i)

    def core_of(ll):
        """Convex hull (lon/lat vertices) of lon/lat points; convexity is affine-invariant, so G is fine."""
        g = shapely.convex_hull(shapely.multipoints(G.xy(ll[:, 0], ll[:, 1])))
        c = np.asarray(g.exterior.coords)[:-1] if g.geom_type == 'Polygon' else np.asarray(g.coords)
        return G.lonlat(c)

    def rank(i):
        a = areas[i]
        return (-a['km'], -a['lifts'], i)

    blocks = []
    for root in sorted(members):
        b = Block()
        b.members = sorted(members[root], key=rank)
        if root in pts:
            sel = np.concatenate([np.arange(s, e) for s, e in pts[root]])
            b.core = core_of(np.stack([lon[sel], lat[sel]], axis=1))
            b.disc_r = 0.0
        else:                                   # index-only area(s): a disc sized by the area's km
            a = areas[b.members[0]]
            b.core = np.array([[a['lon'], a['lat']]])
            b.disc_r = 1000.0 * min(P['disc_max_km'], P['disc_min_km'] + P['disc_km_per_sqrt_km'] * math.sqrt(a['km']))
        blocks.append(b)
    n_domains = len(blocks)
    n_disc = sum(1 for b in blocks if b.disc_r > 0)

    def outline(b):
        """Frame + margin hull of a block (metres in its own Enu)."""
        b.frame()
        c = b.enu.xy(b.core[:, 0], b.core[:, 1])
        g = shapely.convex_hull(shapely.multipoints(c)).buffer(b.disc_r if b.disc_r > 0 else margin, quad_segs=P['arc_segments'])
        b.hull_xy = ring_ccw(g.exterior.coords)
        b.hull_ll = b.enu.lonlat(b.hull_xy)

    def gpoly(ll):
        return shapely.polygons(G.xy(ll[:, 0], ll[:, 1]))

    def core_gap(a, b):
        """Real distance (m) between two cores, measured in an Enu frame between them."""
        e = Enu((a.lat0 + b.lat0) / 2, (a.lon0 + b.lon0) / 2)
        ga = shapely.convex_hull(shapely.multipoints(e.xy(a.core[:, 0], a.core[:, 1])))
        gb = shapely.convex_hull(shapely.multipoints(e.xy(b.core[:, 0], b.core[:, 1])))
        return shapely.distance(ga, gb), ga, gb, e

    for b in blocks:
        outline(b)
    # merge intersecting hulls (or nearly: closer than the clip gap), strongest overlap first, while the
    # result stays under the size limit.
    # Cores that touch (or nearly) cannot be separated by a line and merge regardless of size.
    forced = 0
    rounds = 0
    while True:
        rounds += 1
        polys = np.array([gpoly(b.hull_ll) for b in blocks])
        tree = STRtree(polys)
        ia, ib = tree.query(polys, predicate='dwithin', distance=P['clip_gap_km'] * 1000.0)
        m = ia < ib
        ia, ib = ia[m], ib[m]
        if len(ia) == 0:
            break
        inter = shapely.area(shapely.intersection(polys[ia], polys[ib]))
        strength = inter / np.minimum(shapely.area(polys[ia]), shapely.area(polys[ib]))
        order = sorted(range(len(ia)), key=lambda k: (-round(float(strength[k]), 9), blocks[ia[k]].members[0], blocks[ib[k]].members[0]))
        used = set()
        dead = set()
        for k in order:
            i, j = int(ia[k]), int(ib[k])
            if i in used or j in used:
                continue
            a, b = blocks[i], blocks[j]
            core = core_of(np.concatenate([a.core, b.core]))
            e = Enu(float(core[:, 1].mean()), float(core[:, 0].mean()))
            diag = diameter(e.xy(core[:, 0], core[:, 1])) + 2 * margin
            close = core_gap(a, b)[0] < P['min_core_gap_km'] * 1000.0
            if diag > P['max_diag_km'] * 1000.0 and not close:
                continue
            if diag > P['max_diag_km'] * 1000.0:
                forced += 1
            a.members = sorted(a.members + b.members, key=rank)
            a.core = core
            a.disc_r = 0.0 if len(core) > 1 else max(a.disc_r, b.disc_r)
            outline(a)
            used.update((i, j))
            dead.add(j)
        if not dead:
            break
        blocks = [b for k, b in enumerate(blocks) if k not in dead]
    # the pairs that are left intersect (or nearly) only in their margins: cut both along the line half way
    # between the cores, leaving the clip gap between them
    polys = [gpoly(b.hull_ll) for b in blocks]
    tree = STRtree(np.array(polys))
    ia, ib = tree.query(np.array(polys), predicate='dwithin', distance=P['clip_gap_km'] * 1000.0)
    cuts = sorted((int(i), int(j)) for i, j in zip(ia, ib) if i < j)
    half = P['clip_gap_km'] * 500.0
    big = 5e6
    for i, j in cuts:
        a, b = blocks[i], blocks[j]
        d, ga, gb, e = core_gap(a, b)
        pa, pb = [np.asarray(q.coords[0]) for q in shapely.shortest_line(ga, gb).boundary.geoms]
        nrm = (pb - pa) / d
        mid = (pa + pb) / 2
        tan = np.array([-nrm[1], nrm[0]])
        for blk, k, sgn in ((a, i, -1.0), (b, j, 1.0)):
            p0 = mid + sgn * half * nrm                       # the half-plane of this block starts here
            quad = np.array([p0 - big * tan, p0 + big * tan, p0 + big * tan + sgn * big * nrm, p0 - big * tan + sgn * big * nrm])
            cut = shapely.intersection(polys[k], gpoly(e.lonlat(quad)))
            if cut.geom_type != 'Polygon' or cut.is_empty:
                raise BakeError('clipping block %s against %s left no polygon' % (blk.members[0], (b if blk is a else a).members[0]))
            polys[k] = cut
    for k, b in enumerate(blocks):
        ll = G.lonlat(ring_ccw(polys[k].exterior.coords))
        key = b.members[0]
        b.key, b.name, b.cc = key, areas[key]['name'], areas[key]['cc']
        b.km = max(areas[i]['km'] for i in b.members)
        b.frame(pin.get(key) if pin else None)
        b.hull_xy = densify(b.enu.xy(ll[:, 0], ll[:, 1]), P['hull_edge_max_km'] * 1000.0)
        b.hull_ll = b.enu.lonlat(b.hull_xy)
        b.cluster = b.q = b.pos = None
    blocks.sort(key=lambda b: b.key)
    stats = {'domains': n_domains, 'index_only_areas': n_disc, 'blocks': len(blocks), 'merge_rounds': rounds,
             'forced_merges_over_limit': forced, 'margin_cuts': len(cuts),
             'blocks_with_several_areas': sum(1 for b in blocks if len(b.members) > 1)}
    log('blocks:', stats)
    return blocks, stats


# --------------------------------------------------------------------------------------------------------
# 3. clusters
# --------------------------------------------------------------------------------------------------------
EARTH_R = 6371008.8


def unit3(lon, lat):
    lo, la = np.radians(lon), np.radians(lat)
    return np.stack([np.cos(la) * np.cos(lo), np.cos(la) * np.sin(lo), np.sin(la)], axis=-1)


def chord_m(c):
    """Chord length on the unit sphere -> great-circle metres."""
    return 2.0 * EARTH_R * np.arcsin(np.clip(c / 2.0, 0.0, 1.0))


class Cluster:
    __slots__ = ('name', 'cc', 'idx', 'enu', 'pos')


def build_clusters(cfg, blocks):
    """Country x massif. Forced clusters (the Alps) are polygons in tools/universe_layout.json."""
    from matplotlib.path import Path
    C = cfg['clusters']
    name = [None] * len(blocks)
    centres = np.array([[b.lon0, b.lat0] for b in blocks])
    for f in C.get('forced', []):
        inside = Path(np.asarray(f['polygon'], dtype=np.float64)).contains_points(centres)
        for k in np.nonzero(inside)[0]:
            if name[k] is None:
                name[k] = f['name']
    by_cc = collections.defaultdict(list)
    for k, b in enumerate(blocks):
        if name[k] is None:
            by_cc[b.cc].append(k)
    radius = np.array([float(np.hypot(b.hull_xy[:, 0], b.hull_xy[:, 1]).max()) for b in blocks])
    u = unit3(centres[:, 0], centres[:, 1])
    for cc in sorted(by_cc):
        idx = by_cc[cc]
        gap = chord_m(np.linalg.norm(u[idx][:, None, :] - u[idx][None, :, :], axis=-1)) - radius[idx][:, None] - radius[idx][None, :]
        comp = list(range(len(idx)))

        def find(x):
            while comp[x] != x:
                comp[x] = comp[comp[x]]
                x = comp[x]
            return x

        for i, j in zip(*np.nonzero(gap < C['link_km'] * 1000.0)):
            if i < j:
                ri, rj = find(i), find(j)
                if ri != rj:
                    comp[max(ri, rj)] = min(ri, rj)
        groups = collections.defaultdict(list)
        for i in range(len(idx)):
            groups[find(i)].append(idx[i])
        for g in groups.values():
            top = sorted(g, key=lambda k: (-blocks[k].km, blocks[k].key))[0]
            nm = '%s:%s' % (cc, blocks[top].name or blocks[top].key[:8])
            for k in g:
                name[k] = nm
    forced = {f['name']: f for f in C.get('forced', [])}
    out = {}
    for k, b in enumerate(blocks):
        c = out.get(name[k])
        if c is None:
            c = out[name[k]] = Cluster()
            c.name, c.idx, c.pos = name[k], [], None
            c.cc = None if name[k] in forced else b.cc
        c.idx.append(k)
        b.cluster = name[k]
    clusters = [out[k] for k in sorted(out)]
    for c in clusters:
        o = forced.get(c.name, {}).get('origin')
        if o is None:
            o = [round(float(centres[c.idx, 0].mean()), 3), round(float(centres[c.idx, 1].mean()), 3)]
        c.enu = Enu(o[1], o[0])
    log('clusters:', len(clusters), 'largest', sorted(((len(c.idx), c.name) for c in clusters), reverse=True)[:6])
    return clusters


# --------------------------------------------------------------------------------------------------------
# 4. layout
# --------------------------------------------------------------------------------------------------------
def m_per_deg(lat):
    """Metres per degree of latitude / longitude at `lat` (the series of Enu)."""
    phi = np.radians(lat)
    return (111132.954 - 559.822 * np.cos(2 * phi) + 1.175 * np.cos(4 * phi),
            111412.84 * np.cos(phi) - 93.5 * np.cos(3 * phi) + 0.118 * np.cos(5 * phi))


def f_shrink(g, g0, s):
    """Universe width of an empty gap of real width g. Never larger than g."""
    g = np.asarray(g, dtype=np.float64)
    return np.where(g <= g0, g, g0 + s * np.log1p(np.maximum(g - g0, 0.0) / s))


def f_prime(g, g0, s):
    return np.where(g <= g0, 1.0, 1.0 / (1.0 + np.maximum(g - g0, 0.0) / s))


class ScaleField:
    """Real distance (metres) from any place to the nearest block, on a lon/lat raster.

    Crossing an empty gap of width g straight through, the distance d to the nearest block runs 0 .. g/2 .. 0,
    so the integral of f'(2d) along the way is exactly f(g): the local scale f'(2d) shrinks every gap by f
    and leaves everything within g0/2 of a block at true scale.
    """

    def __init__(self, cfg, blocks):
        from scipy.spatial import cKDTree
        from matplotlib.path import Path
        S = cfg['shrink']
        ll = np.concatenate([b.hull_ll for b in blocks])
        self.dlon, self.dlat = S['field_cell_deg']
        self.lat_ref = cfg['anchor']['lat']
        self.lon0 = math.floor(ll[:, 0].min() - S['field_pad_deg'][0])
        self.lat0 = math.floor(ll[:, 1].min() - S['field_pad_deg'][1])
        self.nx = int(math.ceil((ll[:, 0].max() + S['field_pad_deg'][0] - self.lon0) / self.dlon))
        self.ny = int(math.ceil((ll[:, 1].max() + S['field_pad_deg'][1] - self.lat0) / self.dlat))
        # samples of every hull boundary; `owner` = block index of each sample
        samp, owner = [], []
        for k, b in enumerate(blocks):
            p = b.enu.lonlat(densify(b.hull_xy, S['boundary_sample_m']))
            samp.append(p)
            owner.append(np.full(len(p), k, dtype=np.int32))
        self.samples = np.concatenate(samp)
        self.owner = np.concatenate(owner)
        self.sstart = np.concatenate([[0], np.cumsum([len(p) for p in samp])])
        self.samples3 = unit3(self.samples[:, 0], self.samples[:, 1])
        tree = cKDTree(self.samples3)
        glon = self.lon0 + (np.arange(self.nx) + 0.5) * self.dlon
        glat = self.lat0 + (np.arange(self.ny) + 0.5) * self.dlat
        d = np.empty((self.ny, self.nx), dtype=np.float32)
        for y0 in range(0, self.ny, 64):
            la, lo = np.meshgrid(glat[y0:y0 + 64], glon, indexing='ij')
            c, _ = tree.query(unit3(lo.ravel(), la.ravel()), workers=-1)
            d[y0:y0 + 64] = chord_m(c).reshape(la.shape)
        for b in blocks:                                             # inside a hull the distance is 0
            x0 = int((b.hull_ll[:, 0].min() - self.lon0) / self.dlon)
            x1 = int((b.hull_ll[:, 0].max() - self.lon0) / self.dlon) + 1
            y0 = int((b.hull_ll[:, 1].min() - self.lat0) / self.dlat)
            y1 = int((b.hull_ll[:, 1].max() - self.lat0) / self.dlat) + 1
            la, lo = np.meshgrid(glat[y0:y1], glon[x0:x1], indexing='ij')
            ins = Path(b.hull_ll).contains_points(np.stack([lo.ravel(), la.ravel()], axis=1)).reshape(la.shape)
            d[y0:y1, x0:x1][ins] = 0.0
        self.d = d

    def dist(self, lon, lat):
        ix = np.clip(((lon - self.lon0) / self.dlon).astype(np.int64), 0, self.nx - 1)
        iy = np.clip(((lat - self.lat0) / self.dlat).astype(np.int64), 0, self.ny - 1)
        return self.d[iy, ix]

    def gap_targets(self, a, b, g0, s, step, max_samples):
        """Shrunk real vectors from points a to points b ((n, 2) lon/lat).

        Returns (T, L, R): T = real direction (bearing at the latitudes passed) x L, L = integral of the
        local scale along the straight lon/lat segment (metres), R = real length of the segment.
        """
        n = len(a)
        T = np.zeros((n, 2))
        L = np.zeros(n)
        R = np.zeros(n)
        if n == 0:
            return T, L, R
        dll = b - a
        mlat, mlon = m_per_deg((a[:, 1] + b[:, 1]) / 2)
        rough = np.hypot(dll[:, 0] * mlon, dll[:, 1] * mlat)
        m = np.clip(np.ceil(rough / step), 2, max_samples)
        m = (2 ** np.ceil(np.log2(m))).astype(np.int64)             # few distinct sample counts -> vectorised
        for mm in np.unique(m):
            sel_all = np.nonzero(m == mm)[0]
            t = (np.arange(mm) + 0.5) / mm
            chunk = max(1, 3_000_000 // int(mm))
            for c0 in range(0, len(sel_all), chunk):
                sel = sel_all[c0:c0 + chunk]
                lon = a[sel, 0, None] + dll[sel, 0, None] * t
                lat = a[sel, 1, None] + dll[sel, 1, None] * t
                sc = f_prime(2.0 * self.dist(lon, lat), g0, s)
                kla, klo = m_per_deg(lat)
                de = dll[sel, 0, None] / mm * klo
                dn = dll[sel, 1, None] / mm * kla
                dl = np.hypot(de, dn)
                L[sel] = (sc * dl).sum(1)
                re, rn = de.sum(1), dn.sum(1)
                R[sel] = np.hypot(re, rn)
                T[sel, 0], T[sel, 1] = re, rn
        ok = R > 0
        T[ok] *= (L[ok] / R[ok])[:, None]
        return T, L, R


def neighbours(field, blocks):
    """Pairs of blocks with nothing between them, each with the tie rod (two hull samples) that joins them.

    Two blocks are neighbours when a Delaunay edge between their hull samples is a Gabriel edge (no other
    sample inside the sphere that has the edge as diameter). Unlike plain Delaunay this never links two far
    ends of the continent across everything that lies between them; the graph is still connected.
    The Delaunay triangulation on the globe is the convex hull of the samples as 3D unit vectors.
    Returns (bi, bj, sa, sb): block indices (bi < bj) and the sample indices of the shortest such edge.
    """
    from scipy.spatial import ConvexHull, cKDTree
    s = ConvexHull(field.samples3).simplices
    e = np.concatenate([s[:, [0, 1]], s[:, [1, 2]], s[:, [0, 2]]])
    e = np.unique(np.sort(e, axis=1), axis=0)
    e = e[field.owner[e[:, 0]] != field.owner[e[:, 1]]]
    p, q = field.samples3[e[:, 0]], field.samples3[e[:, 1]]
    r = np.linalg.norm(p - q, axis=1) / 2
    d, _ = cKDTree(field.samples3).query((p + q) / 2)
    e, r = e[d >= r * (1 - 1e-9)], r[d >= r * (1 - 1e-9)]
    oa, ob = field.owner[e[:, 0]], field.owner[e[:, 1]]
    swap = oa > ob
    e[swap] = e[swap][:, ::-1]
    oa, ob = field.owner[e[:, 0]], field.owner[e[:, 1]]
    order = np.lexsort((e[:, 1], e[:, 0], r, ob, oa))             # per block pair: the shortest edge first
    e, oa, ob = e[order], oa[order], ob[order]
    first = np.ones(len(e), dtype=bool)
    first[1:] = (oa[1:] != oa[:-1]) | (ob[1:] != ob[:-1])
    return oa[first], ob[first], e[first, 0], e[first, 1]


def solve_net(n, ties, bearings, x0, fixed=None):
    """Linear least squares for n positions x (n, 2).

    ties      (I, J, T, w):     w * |x[J] - x[I] - T|^2               keeps a shrunk real vector
    bearings  (I, J, U, beta):  w * |(x[J] - x[I]) x U|^2             keeps a real bearing U (unit vectors),
                                                                       whatever the distance
    The translation is fixed by a vanishing pull towards x0, or by `fixed` (index -> position) when given.
    """
    A = np.zeros((2 * n, 2 * n))
    rhs = np.zeros(2 * n)

    def add(I, J, K, t):
        """Pairs with 2x2 stiffness K (m, 2, 2) and target t (m, 2) for x[J] - x[I]."""
        Kt = np.einsum('mab,mb->ma', K, t)
        for a in range(2):
            for b in range(2):
                np.add.at(A, (2 * I + a, 2 * I + b), K[:, a, b])
                np.add.at(A, (2 * J + a, 2 * J + b), K[:, a, b])
                np.add.at(A, (2 * I + a, 2 * J + b), -K[:, a, b])
                np.add.at(A, (2 * J + a, 2 * I + b), -K[:, a, b])
            np.add.at(rhs, 2 * J + a, Kt[:, a])
            np.add.at(rhs, 2 * I + a, -Kt[:, a])

    I, J, T, w = ties
    if len(I):
        add(I, J, w[:, None, None] * np.eye(2)[None], T)
    I, J, U, beta = bearings
    if len(I) and beta > 0:
        # all bearings of a node together weigh `beta` times its ties (the weaker node of a pair counts)
        S = np.zeros(n)
        np.add.at(S, ties[0], ties[3])
        np.add.at(S, ties[1], ties[3])
        w = beta * np.minimum(S[I], S[J]) / max(1, n - 1)
        P = np.eye(2)[None] - U[:, :, None] * U[:, None, :]         # projector on the normal of the bearing
        add(I, J, w[:, None, None] * P, np.zeros((len(I), 2)))
    x = np.array(x0, dtype=np.float64).reshape(-1)
    if fixed:
        fx = np.array(sorted(fixed))
        fx2 = np.stack([2 * fx, 2 * fx + 1], axis=1).ravel()
        free2 = np.setdiff1d(np.arange(2 * n), fx2)
        x[fx2] = np.array([fixed[k] for k in fx]).ravel()
        if len(free2):
            x[free2] = np.linalg.solve(A[np.ix_(free2, free2)], rhs[free2] - A[np.ix_(free2, fx2)] @ x[fx2])
        return x.reshape(n, 2)
    eps = 1e-9 * float(np.diag(A).mean())
    return np.linalg.solve(A + eps * np.eye(2 * n), rhs + eps * x).reshape(n, 2)


def real_bearing(lon_a, lat_a, lon_b, lat_b):
    """Unit vectors (east, north) of the real bearing a -> b, measured at the middle latitude."""
    mlat, mlon = m_per_deg((np.asarray(lat_a) + np.asarray(lat_b)) / 2)
    v = np.stack([(np.asarray(lon_b) - lon_a) * mlon, (np.asarray(lat_b) - lat_a) * mlat], axis=-1)
    d = np.hypot(v[..., 0], v[..., 1])
    return v / np.maximum(d, 1e-9)[..., None], d


class Layout:
    """The two least-squares levels: blocks inside each cluster, then the clusters.

    Every pair of neighbouring blocks is joined by a tie: the real vector between two hull points, its length
    replaced by the shrunk length (ScaleField.gap_targets). On top of that every pair of nodes of a level,
    however far apart, can keep its real bearing with a small weight (off by default: all bearings together
    pin the map to its real shape and fight the shrinking).
    """

    def __init__(self, cfg, blocks, clusters, field):
        self.cfg, self.blocks, self.clusters, self.field = cfg, blocks, clusters, field
        S = cfg['shrink']
        gmin = S['min_weight_gap_km'] * 1000.0
        step, smax = S['sample_step_km'] * 1000.0, S['max_samples']
        of = {c.name: i for i, c in enumerate(clusters)}
        self.cl_of = np.array([of[b.cluster] for b in blocks])
        local = np.zeros(len(blocks), dtype=np.int64)
        for c in clusters:
            local[c.idx] = np.arange(len(c.idx))
        bi, bj, sa, sb = neighbours(field, blocks)
        bi, bj, sa, sb = self.connect_clusters(bi, bj, sa, sb)
        same = self.cl_of[bi] == self.cl_of[bj]
        lon0 = np.array([b.lon0 for b in blocks])
        lat0 = np.array([b.lat0 for b in blocks])

        def rods(sel, par):
            """Tie data of the selected neighbour pairs: offsets of both rod ends + shrunk rod."""
            a, b = field.samples[sa[sel]], field.samples[sb[sel]]
            Tg, L, _ = field.gap_targets(a, b, par['g0_km'] * 1000.0, par['s_km'] * 1000.0, step, smax)
            ua = np.array([blocks[k].enu.xy(p[0], p[1]) for k, p in zip(bi[sel], a)]).reshape(-1, 2)
            ub = np.array([blocks[k].enu.xy(p[0], p[1]) for k, p in zip(bj[sel], b)]).reshape(-1, 2)
            return ua, ub, Tg, 1.0 / (L + gmin) ** 2

        # level 2: per cluster, ties between neighbouring blocks + bearings between all pairs of blocks
        self.level2 = {}
        for ci, c in enumerate(clusters):
            n = len(c.idx)
            if n < 2:
                continue
            sel = np.nonzero(same & (self.cl_of[bi] == ci))[0]
            ua, ub, Tg, w = rods(sel, S['in_cluster'])
            I, J = np.triu_indices(n, 1)
            idx = np.array(c.idx)
            U, _ = real_bearing(lon0[idx[I]], lat0[idx[I]], lon0[idx[J]], lat0[idx[J]])
            self.level2[c.name] = {'ties': [local[bi[sel]], local[bj[sel]], ua - ub + Tg, w],
                                   'bearings': [I, J, U, S['bearing_weight_in_cluster']]}
        # level 1: ties between neighbouring blocks of different clusters + bearings between all clusters
        sel = np.nonzero(~same)[0]
        ua, ub, Tg, w = rods(sel, S['between_clusters'])
        self.t1 = {'bi': bi[sel], 'bj': bj[sel], 'ua': ua, 'ub': ub, 'Tg': Tg, 'w': w}
        n = len(clusters)
        I, J = np.triu_indices(n, 1)
        clon = np.array([c.enu.lon0 for c in clusters])
        clat = np.array([c.enu.lat0 for c in clusters])
        U, _ = real_bearing(clon[I], clat[I], clon[J], clat[J])
        self.b1 = [I, J, U, S['bearing_weight_between_clusters']]
        self.apply_links(gmin)
        self.stats = {'neighbour_pairs': int(len(bi)), 'ties_inside_clusters': int(same.sum()),
                      'ties_between_clusters': int((~same).sum())}

    def connect_clusters(self, bi, bj, sa, sb):
        """Blocks of one cluster whose neighbours all belong to other clusters still need a tie to their own
        cluster: join the pieces of every cluster by the shortest rod between them."""
        from scipy.spatial import cKDTree
        f = self.field
        extra = []
        for ci, c in enumerate(self.clusters):
            if len(c.idx) < 2:
                continue
            comp = {k: k for k in c.idx}

            def find(x):
                while comp[x] != x:
                    comp[x] = comp[comp[x]]
                    x = comp[x]
                return x

            for a, b in zip(bi, bj):
                if self.cl_of[a] == ci and self.cl_of[b] == ci:
                    ra, rb = find(int(a)), find(int(b))
                    if ra != rb:
                        comp[max(ra, rb)] = min(ra, rb)
            smp = np.nonzero(self.cl_of[f.owner] == ci)[0]
            while True:
                root = np.array([find(int(k)) for k in f.owner[smp]])
                if len(set(root.tolist())) == 1:
                    break
                first = root == root.min()
                d, nn = cKDTree(f.samples3[smp[~first]]).query(f.samples3[smp[first]])
                k = int(np.argmin(d))
                a, b = int(smp[first][k]), int(smp[~first][nn[k]])
                if f.owner[a] > f.owner[b]:
                    a, b = b, a
                extra.append((int(f.owner[a]), int(f.owner[b]), a, b))
                ra, rb = find(int(f.owner[a])), find(int(f.owner[b]))
                comp[max(ra, rb)] = min(ra, rb)
        if extra:
            e = np.array(extra)
            bi, bj = np.concatenate([bi, e[:, 0]]), np.concatenate([bj, e[:, 1]])
            sa, sb = np.concatenate([sa, e[:, 2]]), np.concatenate([sb, e[:, 3]])
        self.extra_ties = len(extra)
        return bi, bj, sa, sb

    def apply_links(self, gmin):
        """Manual anchors: a link fixes the bearing and gap between two clusters (by name or by country)."""
        from scipy.spatial import cKDTree
        f, cl, t1 = self.field, self.clusters, self.t1
        self.links_used = []
        s_cl = self.cl_of[f.owner]
        for ln in self.cfg.get('links', []):
            A = [i for i, c in enumerate(cl) if c.name == ln['from'] or c.cc == ln['from']]
            B = [i for i, c in enumerate(cl) if c.name == ln['to'] or c.cc == ln['to']]
            if not A or not B:
                raise BakeError('link %s -> %s: no such cluster or country' % (ln['from'], ln['to']))
            pa = np.nonzero(np.isin(s_cl, A))[0]
            pb = np.nonzero(np.isin(s_cl, B))[0]
            d, nn = cKDTree(f.samples3[pb]).query(f.samples3[pa])
            k = int(np.argmin(d))
            a, b = int(pa[k]), int(pb[nn[k]])
            ka, kb = int(f.owner[a]), int(f.owner[b])
            br = math.radians(ln['bearing_deg'])
            gap = ln['gap_km'] * 1000.0
            w = ln.get('weight', 100.0) / (gap + gmin) ** 2
            t1['bi'] = np.append(t1['bi'], ka)
            t1['bj'] = np.append(t1['bj'], kb)
            t1['ua'] = np.vstack([t1['ua'], self.blocks[ka].enu.xy(*f.samples[a])])
            t1['ub'] = np.vstack([t1['ub'], self.blocks[kb].enu.xy(*f.samples[b])])
            t1['Tg'] = np.vstack([t1['Tg'], gap * np.array([math.sin(br), math.cos(br)])])
            t1['w'] = np.append(t1['w'], w)
            # the real bearing of this pair of clusters no longer applies
            ca, cb = int(self.cl_of[ka]), int(self.cl_of[kb])
            I, J = self.b1[0], self.b1[1]
            keep = ~(((I == ca) & (J == cb)) | ((I == cb) & (J == ca)))
            self.b1[0], self.b1[1], self.b1[2] = I[keep], J[keep], self.b1[2][keep]
            self.links_used.append({'from': cl[ca].name, 'to': cl[cb].name, 'bearing_deg': ln['bearing_deg'],
                                    'gap_km': ln['gap_km'], 'real_gap_km': round(float(chord_m(d[k])) / 1000.0, 1)})

    def solve_blocks(self):
        """Level 2: position q of every block origin in the local frame of its cluster."""
        for c in self.clusters:
            x0 = np.array([c.enu.xy(self.blocks[k].lon0, self.blocks[k].lat0) for k in c.idx]).reshape(-1, 2)
            if c.name in self.level2:
                l2 = self.level2[c.name]
                x0 = solve_net(len(c.idx), l2['ties'], l2['bearings'], x0)
            for i, k in enumerate(c.idx):
                self.blocks[k].q = x0[i]

    def solve_clusters(self):
        """Level 1: position of every cluster frame, then pos of every block."""
        cl, bl, t1 = self.clusters, self.blocks, self.t1
        q = np.array([b.q for b in bl])
        T = (q[t1['bi']] + t1['ua']) - (q[t1['bj']] + t1['ub']) + t1['Tg']
        G = Enu(self.cfg['anchor']['lat'], self.cfg['anchor']['lon'])
        x0 = np.array([G.xy(c.enu.lon0, c.enu.lat0) for c in cl]).reshape(-1, 2)
        x = solve_net(len(cl), [self.cl_of[t1['bi']], self.cl_of[t1['bj']], T, t1['w']], self.b1, x0) if len(cl) > 1 else x0
        x = x - x[[c.name for c in cl].index(self.cfg['origin_cluster'])]
        for i, c in enumerate(cl):
            c.pos = x[i]
            for k in c.idx:
                bl[k].pos = c.pos + bl[k].q


def real_gap(a, b):
    """Real distance (m) between the hulls of two blocks, measured in an Enu frame between them."""
    import shapely
    e = Enu((a.lat0 + b.lat0) / 2, (a.lon0 + b.lon0) / 2)
    return float(shapely.distance(shapely.polygons(e.xy(a.hull_ll[:, 0], a.hull_ll[:, 1])),
                                  shapely.polygons(e.xy(b.hull_ll[:, 0], b.hull_ll[:, 1]))))


class Blender:
    """Shepard weights of the blocks nearest to given points, for any placement of the (rigid) blocks.

        w_j = 1 / rho_j - 1 / rho_cut      (0 beyond rho_cut, normalised)

    rho_j = distance from the point to block j, rho_cut = distance of the first block that is left out, so a
    block fades out before it is dropped and anything blended with these weights is continuous. On a hull
    the block's own weight is 1.
    """

    def __init__(self, cfg, blocks):
        import shapely
        Wc = cfg['warp']
        self.kb, self.K = Wc['blend_blocks'], Wc['blend_samples']
        self.polys = np.array([shapely.polygons(b.hull_xy) for b in blocks])        # block metres
        samp = [densify(b.hull_xy, Wc['blend_sample_m']) for b in blocks]
        self.s_xy = np.concatenate(samp)
        self.s_own = np.concatenate([np.full(len(q), i) for i, q in enumerate(samp)])

    def weights(self, z, pos):
        """z (n, 2) points, pos (blocks, 2) block positions -> (w (n, kb), block index (n, kb))."""
        import shapely
        from scipy.spatial import cKDTree
        kb, K = self.kb, self.K
        dist, idx = cKDTree(pos[self.s_own] + self.s_xy).query(z, k=K, workers=-1)
        own = self.s_own[idx]
        # candidates: the first kb + 1 distinct blocks among the K nearest hull samples
        order = np.argsort(own, axis=1, kind='stable')
        so = np.take_along_axis(own, order, axis=1)
        first = np.ones(so.shape, dtype=bool)
        first[:, 1:] = so[:, 1:] != so[:, :-1]
        rank = np.sort(np.where(first, order, K), axis=1)[:, :kb + 1]
        valid = rank < K
        blk = np.take_along_axis(own, np.minimum(rank, K - 1), axis=1)
        rho = np.where(valid, shapely.distance(shapely.points(z[:, None, :] - pos[blk]), self.polys[blk]), np.inf)
        pick = np.argsort(rho, axis=1, kind='stable')
        rho = np.take_along_axis(rho, pick, axis=1)
        blk = np.take_along_axis(blk, pick, axis=1)[:, :kb]
        cut = np.minimum(rho[:, kb], np.where(valid.all(axis=1), np.inf, dist[:, -1]))   # no unseen block is nearer
        w = np.clip(1.0 / np.maximum(rho[:, :kb], 1e-6) - 1.0 / cut[:, None], 0.0, None)
        w[:, 0] = np.maximum(w[:, 0], 1e-12)                         # the nearest block always counts
        return w / w.sum(axis=1, keepdims=True), blk


def mercator(cfg, lon, lat, lat_true):
    """Mercator metres around the anchor, true to scale at latitude lat_true (larger north of it)."""
    r = EARTH_R * math.cos(math.radians(lat_true))
    psi = lambda la: np.log(np.tan(np.pi / 4 + np.radians(la) / 2))
    return np.stack([r * np.radians(np.asarray(lon) - cfg['anchor']['lon']),
                     r * (psi(np.asarray(lat)) - psi(cfg['anchor']['lat']))], axis=-1)


def flow(cfg, blocks, target, pinned):
    """Move the blocks from reality to their universe positions in small steps, never letting two collide.

    Start: every block (rigid, true size) at the Mercator position of its origin. The projection is conformal
    and nowhere below true scale, so the blocks are arranged exactly as in reality and do not overlap.
    Every step moves each block a little (at most `step_m`, less than any block is wide) towards `target`,
    the least-squares layout; a block whose move would bring it closer to another one than the minimum gap
    stays where it is for that step and tries again later. So no block ever passes through another one:
    the universe is a continuous deformation of reality, and the same motion, run backwards on any point of
    the plane, is the map W^-1 (see Warp.unflow).
    Returns (stages, stats): block positions at `stages` moments of the motion, (n, blocks, 2); the first is
    the start arrangement, the last one the layout.
    """
    import shapely
    from shapely import STRtree
    Fc, Lc = cfg['flow'], cfg['layout']
    nb = len(blocks)
    lat_true = min(b.hull_ll[:, 1].min() for b in blocks) - 1.0
    A = mercator(cfg, [b.lon0 for b in blocks], [b.lat0 for b in blocks], lat_true)
    need0 = Lc['min_gap_km'] * 1000.0
    step = Fc['step_m']
    nv = np.array([len(b.hull_xy) for b in blocks])
    v_own = np.repeat(np.arange(nb), nv)
    v_xy = np.concatenate([b.hull_xy for b in blocks])

    def polygons(P):
        return shapely.polygons(shapely.linearrings(P[v_own] + v_xy, indices=v_own))

    # pairs that are really closer than the minimum gap may stay that close (but not much closer)
    need = {}
    polys = polygons(A)
    ia, ib = STRtree(polys).query(polys, predicate='dwithin', distance=3.0 * need0)
    for i, j in sorted((int(i), int(j)) for i, j in zip(ia, ib) if i < j):
        need[(i, j)] = Lc['gap_tolerance'] * min(need0, real_gap(blocks[i], blocks[j]))
    default_need = Lc['gap_tolerance'] * need0

    def candidates(P, reach):
        polys = polygons(P)
        ia, ib = STRtree(polys).query(polys, predicate='dwithin', distance=reach)
        m = ia < ib
        ia, ib = ia[m], ib[m]
        nd = np.array([need.get((int(i), int(j)), default_need) for i, j in zip(ia, ib)])
        return ia, ib, nd

    def violating(P, cand):
        ia, ib, nd = cand
        polys = polygons(P)
        bad = shapely.distance(polys[ia], polys[ib]) < nd * (1 - 1e-9)
        return ia[bad], ib[bad]

    ia, ib = violating(A, candidates(A, need0))
    if len(ia):
        raise BakeError('flow: %d pairs of blocks collide in the start arrangement, e.g. %s / %s'
                        % (len(ia), blocks[ia[0]].key, blocks[ib[0]].key))
    N = int(math.ceil(float(np.hypot(*(target - A).T).max()) / step))
    refresh = Fc['refresh_steps']
    reach = need0 + 2.0 * step * refresh                             # nothing farther apart can meet before the refresh
    record = max(1, int(round(N / Fc['stages'])))
    P = A.copy()
    stages = [A.copy()]
    blocked_steps = 0
    s = 0
    while True:
        if s % refresh == 0:
            cand = candidates(P, reach)
        left = target - P
        dist = np.hypot(left[:, 0], left[:, 1])
        if dist.max() < 1e-6 or s >= Fc['max_steps_factor'] * N:
            break
        frac = 1.0 / max(1, N - s)                                   # arrive together after N steps ...
        move = left * np.minimum(1.0, np.maximum(frac, 0.0) if s < N else 1.0)
        length = np.hypot(move[:, 0], move[:, 1])
        move *= np.minimum(1.0, step / np.maximum(length, 1e-12))[:, None]      # ... but never faster than `step`
        Q = P + move
        frozen = np.zeros(nb, dtype=bool)
        while True:
            bi, bj = violating(Q, cand)
            hit = np.unique(np.concatenate([bi, bj]))
            hit = hit[~frozen[hit]]
            if len(bi) == 0:
                break
            if len(hit) == 0:
                raise BakeError('flow: step %d: blocks that did not move collide' % s)
            Q[hit] = P[hit]
            frozen[hit] = True
        if s >= N and not (np.hypot(*(Q - P).T) > 1e-9).any():
            break                                                    # whoever has not arrived is blocked for good
        blocked_steps += int(frozen.sum())
        P = Q
        s += 1
        if s % record == 0:
            stages.append(P.copy())
    if not np.array_equal(stages[-1], P):
        stages.append(P.copy())
    off = np.hypot(*(P - target).T)
    stats = {'steps': s, 'stages': len(stages), 'step_m': step, 'block_steps_blocked': blocked_steps,
             'blocks_short_of_least_squares_position': int((off > 1.0).sum()),
             'max_distance_from_least_squares_km': round(float(off.max()) / 1000.0, 2)}
    return np.array(stages), stats


# --------------------------------------------------------------------------------------------------------
# 5. warp
# --------------------------------------------------------------------------------------------------------
V_HULL, V_RING, V_STEINER, V_FRAME = 0, 1, 2, 3


class Warp:
    """The continuous piecewise-linear map W: (lon, lat) <-> universe metres.

    One triangulation, built in the UNIVERSE plane once the blocks are placed: the hull vertices of every
    block, a ring of free points just outside every hull, Steiner points in the gaps and an outer frame.
    A hull vertex has both positions by definition (U = pos + Enu of its block), so inside a hull W is exactly
    pos + Enu. The REAL position of every other vertex comes from running the flow backwards, see unflow().
    The frame is a rectangle in the universe; its real image is the domain of W.
    """

    def __init__(self, cfg, blocks, stages):
        import shapely
        from shapely import STRtree
        from scipy.spatial import Delaunay, cKDTree
        self.cfg, self.blocks = cfg, blocks
        Wc = cfg['warp']
        self.k = math.cos(math.radians(cfg['anchor']['lat']))
        self.lon_c, self.lat_c = cfg['anchor']['lon'], cfg['anchor']['lat']
        up = np.array([shapely.polygons(b.pos + b.hull_xy) for b in blocks])
        tree = STRtree(up)
        # rings: every hull vertex pushed outwards, by at most a part of the distance to the nearest other block
        rings = []
        reach = Wc['ring_km'] * 1000.0 / Wc['ring_fraction']
        for i, b in enumerate(blocks):
            h = b.pos + b.hull_xy
            e = np.roll(h, -1, axis=0) - h
            nrm = np.stack([e[:, 1], -e[:, 0]], axis=1) / np.hypot(e[:, 0], e[:, 1])[:, None]     # outward (ccw ring)
            out = nrm + np.roll(nrm, 1, axis=0)
            out /= np.hypot(out[:, 0], out[:, 1])[:, None]
            d = np.full(len(h), reach)
            pts = shapely.points(h)
            for j in tree.query(up[i], predicate='dwithin', distance=reach):
                if j != i:
                    d = np.minimum(d, shapely.distance(pts, up[j]))
            rings.append(h + out * (Wc['ring_fraction'] * d)[:, None])
        # Steiner points: a fine lattice near the blocks, a coarse one in the open, both in staggered rows
        hull_all = np.concatenate([b.pos + b.hull_xy for b in blocks])
        pad = Wc['frame_pad_km'] * 1000.0
        x0, y0, x1, y1 = hull_all[:, 0].min() - pad, hull_all[:, 1].min() - pad, hull_all[:, 0].max() + pad, hull_all[:, 1].max() + pad
        self.frame_uv = (x0, y0, x1, y1)
        near = cKDTree(np.concatenate([densify(b.pos + b.hull_xy, 1000.0) for b in blocks]))

        def lattice(step, lo, hi):
            rows = []
            for r in range(1, int((y1 - y0) / (step * 0.866))):
                xs = np.arange(x0 + step * (0.5 if r % 2 else 1.0), x1 - 0.25 * step, step)
                rows.append(np.stack([xs, np.full(len(xs), y0 + r * step * 0.866)], axis=1))
            p = np.concatenate(rows)
            d = near.query(p)[0]
            return p[(d >= lo) & (d < hi)]

        fine, coarse = Wc['steiner_fine_km'] * 1000.0, Wc['steiner_km'] * 1000.0
        reach2 = Wc['steiner_fine_reach_km'] * 1000.0
        steiner = np.concatenate([lattice(fine, Wc['steiner_clear_km'] * 1000.0, reach2), lattice(coarse, reach2, np.inf)])
        # frame: parameter (s, t) in [0, 1]^2, counter-clockwise from the south-west corner
        nfx = max(2, int(round((x1 - x0) / (Wc['frame_step_km'] * 1000.0))))
        nfy = max(2, int(round((y1 - y0) / (Wc['frame_step_km'] * 1000.0))))
        tx, ty = np.arange(nfx) / nfx, np.arange(nfy) / nfy
        st = np.concatenate([np.stack([tx, 0 * tx], 1), np.stack([0 * ty + 1, ty], 1),
                             np.stack([1 - tx, 0 * tx + 1], 1), np.stack([0 * ty, 1 - ty], 1)])
        frame = np.stack([x0 + st[:, 0] * (x1 - x0), y0 + st[:, 1] * (y1 - y0)], axis=1)
        hull = [b.hull_xy.copy() for b in blocks]                   # block metres; refined below
        extra = np.zeros((0, 2))
        nring = sum(len(r) for r in rings)
        for it in range(Wc['max_refine_rounds']):
            nh = np.array([len(h) for h in hull])
            hstart = np.concatenate([[0], np.cumsum(nh)])
            uv = np.concatenate([b.pos + h for b, h in zip(blocks, hull)] + rings + [steiner, extra, frame])
            kind = np.concatenate([np.full(hstart[-1], V_HULL), np.full(nring, V_RING),
                                   np.full(len(steiner) + len(extra), V_STEINER), np.full(len(frame), V_FRAME)]).astype(np.int8)
            owner = np.full(len(uv), -1, dtype=np.int32)
            owner[:hstart[-1]] = np.repeat(np.arange(len(blocks)), nh)
            owner[hstart[-1]:hstart[-1] + nring] = np.concatenate([np.full(len(r), i) for i, r in enumerate(rings)])
            tri = Delaunay(uv)
            if len(tri.coplanar):
                raise BakeError('warp: %d vertices dropped by the triangulation (duplicate points)' % len(tri.coplanar))
            s = tri.simplices
            edges = np.concatenate([s[:, [0, 1]], s[:, [1, 2]], s[:, [0, 2]]])
            edges = np.unique(np.sort(edges, axis=1).astype(np.int64) @ np.array([len(uv), 1]))
            # every hull edge must be an edge of the triangulation: split the missing ones
            he_a = np.arange(hstart[-1])
            he_b = he_a + 1
            he_b[hstart[1:] - 1] = hstart[:-1]
            key = np.minimum(he_a, he_b).astype(np.int64) * len(uv) + np.maximum(he_a, he_b)
            missing = he_a[~np.isin(key, edges)]
            # a triangle of three hull vertices outside the hulls would tie blocks rigidly together: break it
            fixed3 = (kind[s] == V_HULL).all(1) & ((owner[s[:, 0]] != owner[s[:, 1]]) | (owner[s[:, 0]] != owner[s[:, 2]]))
            if len(missing) == 0 and not fixed3.any():
                break
            for i in np.unique(owner[missing]):
                loc = np.sort(missing[owner[missing] == i] - hstart[i])[::-1]
                xy = hull[i]
                for a in loc:                                       # from the back, so indices stay valid
                    xy = np.insert(xy, a + 1, (xy[a] + xy[(a + 1) % len(xy)]) / 2, axis=0)
                hull[i] = xy
            if fixed3.any():
                extra = np.concatenate([extra, uv[s[fixed3]].mean(axis=1)])
        else:
            raise BakeError('warp: %d hull edges still missing and %d rigid gap triangles after %d rounds'
                            % (len(missing), int(fixed3.sum()), Wc['max_refine_rounds']))
        self.hull_xy = hull                                          # refined hulls (same shape, more vertices)
        self.uv, self.kind, self.owner, self.tri, self.hstart = uv, kind, owner, tri, hstart
        a, b_, c = uv[s[:, 0]], uv[s[:, 1]], uv[s[:, 2]]
        area = (b_[:, 0] - a[:, 0]) * (c[:, 1] - a[:, 1]) - (b_[:, 1] - a[:, 1]) * (c[:, 0] - a[:, 0])
        self.simplices = np.where((area < 0)[:, None], s[:, [0, 2, 1]], s)      # counter-clockwise in the universe
        self.uv_area = np.abs(area) / 2
        ins = (kind[s] == V_HULL).all(1)
        self.tri_block = np.where(ins, owner[s[:, 0]], -1)                      # block of a triangle, -1 = gap
        self.refine_rounds = it + 1
        # real positions: hull vertices and frame are given, the free vertices are interpolated
        ll = np.zeros((len(uv), 2))
        for i, b in enumerate(blocks):
            ll[hstart[i]:hstart[i + 1]] = b.enu.lonlat(hull[i])
        # the hull vertices map by definition as U = pos + Enu(lon, lat) of these very lon / lat values
        for i, b in enumerate(blocks):
            sl = slice(hstart[i], hstart[i + 1])
            self.uv[sl] = b.pos + b.enu.xy(ll[sl, 0], ll[sl, 1])
        free = kind != V_HULL
        ll[free] = self.unflow(self.uv[free], stages)
        self.ll = ll
        p = self.plane(self.ll)
        sx = self.simplices
        a, b_, c = p[sx[:, 0]], p[sx[:, 1]], p[sx[:, 2]]
        plane_area = ((b_[:, 0] - a[:, 0]) * (c[:, 1] - a[:, 1]) - (b_[:, 1] - a[:, 1]) * (c[:, 0] - a[:, 0])) / 2
        mlat, mlon = m_per_deg(self.ll[sx][:, :, 1].mean(axis=1))
        self.real_area = plane_area * mlat * mlon / self.k          # m^2, signed: <= 0 means flipped
        self.flipped = np.nonzero(self.real_area <= 0)[0]

    def plane(self, ll):
        """The real plane: an affine image of (lon, lat), roughly metric around the anchor."""
        return np.stack([(ll[..., 0] - self.lon_c) * self.k, ll[..., 1] - self.lat_c], axis=-1)

    def unflow(self, y, stages):
        """Real (lon, lat) of universe points y: the flow of the blocks, run backwards on the plane.

        One step of the flow moved block j by d_j. The plane between the blocks follows as the blend
        sum w_j * d_j (Blender): rigidly with a block at its hull, evenly stretched across a gap. A step is
        small against the gaps, so the blended shift cannot fold the plane, and the composition of all steps
        is a continuous one-to-one map from the universe back to the start arrangement. From there to
        (lon, lat) it is the same blend once more, of the blocks' own maps Enu_j^-1.
        (A harmonic interpolation cannot be used: next to a rigid block it folds over as soon as the far field
        is scaled by less than 1/2.)
        """
        bl = self.blocks
        blender = Blender(self.cfg, bl)
        z = np.array(y, dtype=np.float64)
        for s in range(len(stages) - 1, 0, -1):
            w, blk = blender.weights(z, stages[s])
            z -= (w[..., None] * (stages[s][blk] - stages[s - 1][blk])).sum(axis=1)
        w, blk = blender.weights(z, stages[0])
        lat0 = np.array([b.lat0 for b in bl])
        lon0 = np.array([b.lon0 for b in bl])
        klat = np.array([b.enu.m_per_deg_lat for b in bl])
        klon = np.array([b.enu.m_per_deg_lon for b in bl])
        lon = lon0[blk] + (z[:, None, 0] - stages[0][blk, 0]) / klon[blk]
        lat = lat0[blk] + (z[:, None, 1] - stages[0][blk, 1]) / klat[blk]
        return np.stack([(w * lon).sum(axis=1), (w * lat).sum(axis=1)], axis=1)

    # ---- point mapping -------------------------------------------------------------------------------
    @staticmethod
    def _bary(p, a, b, c):
        v0, v1, v2 = b - a, c - a, p - a
        den = v0[:, 0] * v1[:, 1] - v1[:, 0] * v0[:, 1]
        l1 = (v2[:, 0] * v1[:, 1] - v1[:, 0] * v2[:, 1]) / den
        l2 = (v0[:, 0] * v2[:, 1] - v2[:, 0] * v0[:, 1]) / den
        return np.stack([1 - l1 - l2, l1, l2], axis=1)

    def forward(self, lon, lat):
        """W: real -> universe. Returns (uv, triangle index into self.simplices; -1 = outside the frame)."""
        if not hasattr(self, 'finder'):
            from matplotlib.tri import Triangulation
            q = self.plane(self.ll)
            self.finder = Triangulation(q[:, 0], q[:, 1], self.simplices).get_trifinder()
        p = self.plane(np.stack([np.asarray(lon, dtype=np.float64), np.asarray(lat, dtype=np.float64)], axis=-1))
        t = np.asarray(self.finder(p[:, 0], p[:, 1]))
        ok = t >= 0
        s = self.simplices[t[ok]]
        q = self.plane(self.ll)
        bc = self._bary(p[ok], q[s[:, 0]], q[s[:, 1]], q[s[:, 2]])
        uv = np.full((len(p), 2), np.nan)
        uv[ok] = np.einsum('ni,nij->nj', bc, self.uv[s])
        return uv, t

    def inverse(self, uv):
        """W^-1: universe -> (lon, lat). Returns (lonlat, triangle index into self.simplices; -1 = outside)."""
        t = self.tri.find_simplex(uv)
        ok = t >= 0
        s = self.simplices[t[ok]]
        bc = self._bary(uv[ok], self.uv[s[:, 0]], self.uv[s[:, 1]], self.uv[s[:, 2]])
        ll = np.full((len(uv), 2), np.nan)
        ll[ok] = np.einsum('ni,nij->nj', bc, self.ll[s])
        return ll, t


def in_scope(cfg, areas, feats):
    """The resorts the universe carries: at least scope.min_km of downhill runs, plus the scope.per_country
    largest of every country whatever their size (so that no country with skiing is empty).

    Every area also gets a 'tier': 0 = drawn from far (>= scope.far_km, or one of the per_country largest),
    1 = appears when the camera comes closer. Smaller resorts are not in the universe at all.
    """
    S = cfg['scope']
    by_cc = collections.defaultdict(list)
    for a in areas.values():
        by_cc[a['cc']].append(a)
    top = set()
    for cc in sorted(by_cc):
        ranked = sorted(by_cc[cc], key=lambda a: (-a['km'], -a['lifts'], a['id']))
        top.update(a['id'] for a in ranked[:S['per_country']])
    kept = {}
    for i in sorted(areas):
        a = areas[i]
        if a['km'] >= S['min_km'] or i in top:
            a = dict(a)
            a['tier'] = 0 if (a['km'] >= S['far_km'] or i in top) else 1
            kept[i] = a
    fa = [tuple(i for i in ids if i in kept) for ids in feats['areas']]
    keep = [j for j in range(len(fa)) if fa[j]]
    start = feats['start']
    sel = np.concatenate([np.arange(start[j], start[j + 1]) for j in keep]) if keep else np.zeros(0, np.int64)
    out = {
        'kind': feats['kind'][keep], 'hull': feats['hull'][keep], 'diff': feats['diff'][keep],
        'ccs': [feats['ccs'][j] for j in keep], 'areas': [fa[j] for j in keep],
        'start': np.concatenate([[0], np.cumsum([start[j + 1] - start[j] for j in keep])]).astype(np.int64),
        'lon': feats['lon'][sel], 'lat': feats['lat'][sel],
    }
    log('scope: areas', len(kept), 'of', len(areas), 'far tier', sum(1 for a in kept.values() if a['tier'] == 0),
        'polylines', len(keep), 'vertices', len(sel))
    return kept, out


def main():
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    ap.add_argument('--no-cache', action='store_true', help='re-read the raw OpenSkiMap dumps')
    ap.add_argument('--pin', help='layout_*.json of an earlier bake: its blocks keep their universe position')
    args = ap.parse_args()
    cfg = json.load(open(CONFIG, encoding='utf-8'))
    os.makedirs(OUT, exist_ok=True)
    areas, feats = load(cfg, not args.no_cache)
    areas, feats = in_scope(cfg, areas, feats)
    pin = None
    blocks, block_stats = build_blocks(cfg, areas, feats, pin)
    clusters = build_clusters(cfg, blocks)
    field = ScaleField(cfg, blocks)
    log('field:', field.d.shape, 'samples', len(field.samples))
    layout = Layout(cfg, blocks, clusters, field)
    log('layout:', layout.stats)
    layout.solve_blocks()
    log('solved: blocks inside clusters')
    layout.solve_clusters()
    log('solved: clusters')
    stages, flow_stats = flow(cfg, blocks, np.array([b.pos for b in blocks]), {})
    for b, q in zip(blocks, stages[-1]):
        b.pos = q
    log('flow:', flow_stats)
    warp = Warp(cfg, blocks, stages)
    log('warp: vertices', len(warp.uv), 'triangles', len(warp.simplices), 'refine rounds', warp.refine_rounds,
        {n: int((warp.kind == k).sum()) for n, k in (('hull', V_HULL), ('ring', V_RING), ('steiner', V_STEINER), ('frame', V_FRAME))},
        'flipped', len(warp.flipped))
    import universe_finish
    universe_finish.finish(sys.modules[__name__], cfg, areas, feats, blocks, clusters, warp)


if __name__ == '__main__':
    try:
        main()
    except BakeError as e:
        print('BAKE FAILED:', e, file=sys.stderr, flush=True)
        sys.exit(2)
