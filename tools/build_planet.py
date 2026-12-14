"""Bake the small planet ("universe") of one geographic group of ski sites.

Every site of the group is a RIGID patch at true scale (its lifts and runs keep their real shape and
real heights); only the empty country between the sites is thrown away. The patches are spread over
the whole sphere (little sea, as the user asked), keeping who lies north / east of whom where it can,
and the sites of one destination stay together. Between them: meadows, forests, lakes, roads with
traffic, villages, animals and a few landmarks of the region.

Input : data-sources/openskimap/out/groups_cache.pkl, site_feats.pkl, resort_groups.json
        (tools/groups_extract.py, tools/build_resort_groups.py)
Output: data-sources/universe/planet/<name>.json + <name>.bin   (read by planet.html, later by the app)

Run:  python -I tools/build_planet.py at --area 20000 [--name at_20k]

Units: kilometres on the ground, metres for heights. Planet axes: +Y is the north pole, the middle
of the group faces +Z. Everything is deterministic (seeded by the group id).
"""
import argparse, json, math, os, pickle, struct, sys, time, zlib

import numpy as np
from scipy import ndimage
from scipy.spatial import cKDTree

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'data-sources', 'openskimap', 'out')
OUT = os.path.join(ROOT, 'data-sources', 'universe', 'planet')

CELL = 0.1          # km, raster of one site
FLANK = 2.2         # km of mountain side kept around the pistes
SLOPE = 550.0       # m per km: how fast a mountain side falls outside the pistes
GAP = 0.6           # km of valley between two sites
MIN_KM = 1.0        # sites with fewer km of pistes are not on the planet

LANDMARKS = {
    'at': ['ferrisWheel', 'hohensalzburg', 'onionChurch', 'goldenRoof'],
    'ch': ['chapelBridge', 'swissChalet', 'clockTower'],
    'fr': ['eiffelTower', 'arcDeTriomphe', 'moulinRouge', 'montSaintMichel'],
    'it': ['colosseum', 'pisaTower', 'veniceRialto', 'duomoFlorence'],
    'de': ['brandenburgGate', 'neuschwanstein', 'dutchWindmill', 'atomium'],
    'iberia': ['sagradaFamilia', 'torreBelem', 'spanishWindmill'],
    'atlantic': ['bigBen', 'stonehenge', 'towerBridge', 'geyser'],
    'no': ['staveChurch', 'vikingShip'],
    'se': ['dalaHorse', 'swedishRedCottage'],
    'fi': ['lighthouse', 'saunaCabin'],
    'visegrad': ['pragueCastle', 'charlesBridgeTower', 'budapestParliament'],
    'balkan_w': ['mostarBridge', 'bledIslandChurch'],
    'balkan_e': ['parthenon', 'branCastle', 'rilaMonastery', 'kievDomes'],
    'caucasus': ['hagiaSophia', 'gergetiChurch', 'maidenTower', 'pyramids', 'domeOfRock', 'ararat'],
    'ru': ['stBasil', 'kremlinTower', 'matryoshka'],
    'central_asia': ['yurt', 'registan', 'stupa', 'tajMahal'],
    'east_asia': ['greatWall', 'pagoda', 'templeOfHeaven', 'koreanGate'],
    'jp_hokkaido': ['torii', 'sakuraTree', 'bulletTrain'],
    'jp_tohoku': ['torii', 'japaneseCastle', 'sakuraTree'],
    'jp_central': ['fuji', 'japaneseCastle', 'torii', 'bulletTrain'],
    'jp_west': ['japaneseCastle', 'torii', 'sakuraTree'],
    'us_newengland': ['coveredBridge', 'lighthouseNE', 'statueOfLiberty'],
    'us_east': ['statueOfLiberty', 'capitolDome', 'coveredBridge'],
    'us_midwest': ['redBarnSilo', 'lighthouseNE'],
    'us_colorado': ['mesaButte', 'saguaro', 'grizzlyBear'],
    'us_rockies': ['oldFaithful', 'grizzlyBear', 'mesaButte'],
    'us_pacific': ['goldenGate', 'spaceNeedle', 'grizzlyBear'],
    'ca_west': ['totemPole', 'logCabinCanoe', 'inukshuk'],
    'ca_east': ['cnTower', 'mapleTree', 'inukshuk'],
    'latam': ['christRedeemer', 'moai', 'llama', 'machuPicchu'],
    'south': ['sydneyOpera', 'uluru', 'kiwiBird', 'kangaroo', 'tableMountain'],
}

T0 = time.time()


def log(*a):
    print('[%6.1fs]' % (time.time() - T0), *a, flush=True)


# ------------------------------------------------------------------------------------------ sphere
def icosphere(n):
    """Geodesic sphere, 10 n^2 + 2 vertices. MUST stay in step with icosphere() in planet.html
    (same faces, same loops, same order of creation): the height of vertex k belongs to vertex k."""
    t = (1.0 + math.sqrt(5.0)) / 2.0
    base = [(-1, t, 0), (1, t, 0), (-1, -t, 0), (1, -t, 0), (0, -1, t), (0, 1, t), (0, -1, -t), (0, 1, -t),
            (t, 0, -1), (t, 0, 1), (-t, 0, -1), (-t, 0, 1)]
    faces = [0, 11, 5, 0, 5, 1, 0, 1, 7, 0, 7, 10, 0, 10, 11, 1, 5, 9, 5, 11, 4, 11, 10, 2, 10, 7, 6, 7, 1, 8,
             3, 9, 4, 3, 4, 2, 3, 2, 6, 3, 6, 8, 3, 8, 9, 4, 9, 5, 2, 4, 11, 6, 2, 10, 8, 6, 7, 9, 8, 1]
    ids = {}
    pos = []
    tri = []

    def vertex(f, i, j):
        cw = sorted(((faces[f * 3], n - i - j), (faces[f * 3 + 1], i), (faces[f * 3 + 2], j)))
        key = tuple(c for c in cw if c[1])
        v = ids.get(key)
        if v is not None:
            return v
        x = y = z = 0.0
        for c, w in key:
            x += base[c][0] * w; y += base[c][1] * w; z += base[c][2] * w
        l = math.sqrt(x * x + y * y + z * z)
        ids[key] = len(pos)
        pos.append((x / l, y / l, z / l))
        return len(pos) - 1

    for f in range(20):
        for j in range(n):
            for i in range(n - j):
                a = vertex(f, i, j); b = vertex(f, i + 1, j); c = vertex(f, i, j + 1)
                tri.append((a, b, c))
                if i + j < n - 1:
                    tri.append((b, vertex(f, i + 1, j + 1), c))
    return np.array(pos), np.array(tri, dtype=np.int32)


def frames(c):
    """East and north unit vectors at the points c (K,3)."""
    y = np.array([0.0, 1.0, 0.0])
    n = y[None, :] - (c @ y)[:, None] * c
    ln = np.linalg.norm(n, axis=1)
    bad = ln < 1e-6
    n[bad] = np.array([1.0, 0.0, 0.0])[None, :] - c[bad, 0:1] * c[bad]
    n /= np.linalg.norm(n, axis=1)[:, None]
    e = np.cross(n, c)
    return e, n


def exp_map(c, e, n, x, y, R):
    """Local (x east, y north) km around the point c -> unit vectors."""
    d = np.hypot(x, y)
    a = d / R
    s = np.where(d > 1e-9, np.sin(a) / np.maximum(d, 1e-9), 1.0 / R)
    return c * np.cos(a)[..., None] + (e * x[..., None] + n * y[..., None]) * s[..., None]


def log_map(c, e, n, p, R):
    """Unit vectors p -> local (x, y) km around the point c."""
    dot = np.clip(p @ c, -1.0, 1.0)
    a = np.arccos(dot)
    t = p - dot[:, None] * c
    lt = np.linalg.norm(t, axis=1)
    k = np.where(lt > 1e-12, a * R / np.maximum(lt, 1e-12), 0.0)
    return (t @ e) * k, (t @ n) * k


# ------------------------------------------------------------------------------------------- noise
def _hash(ix, iy, iz, seed):
    h = (ix.astype(np.uint32) * np.uint32(374761393) + iy.astype(np.uint32) * np.uint32(668265263)
         + iz.astype(np.uint32) * np.uint32(2147483647) + np.uint32((int(seed) * 1274126177) & 0xFFFFFFFF))
    h = (h ^ (h >> np.uint32(13))) * np.uint32(1274126177)
    h = h ^ (h >> np.uint32(16))
    return (h & np.uint32(0xFFFFFF)).astype(np.float64) / float(0xFFFFFF)


def vnoise(q, seed):
    i = np.floor(q).astype(np.int64)
    f = q - i
    f = f * f * (3 - 2 * f)
    out = 0.0
    for dx in (0, 1):
        for dy in (0, 1):
            for dz in (0, 1):
                w = (f[:, 0] if dx else 1 - f[:, 0]) * (f[:, 1] if dy else 1 - f[:, 1]) * (f[:, 2] if dz else 1 - f[:, 2])
                out = out + w * _hash(i[:, 0] + dx, i[:, 1] + dy, i[:, 2] + dz, seed)
    return out


def fbm(q, seed, octaves):
    out = 0.0; amp = 1.0; tot = 0.0
    for o in range(octaves):
        out = out + amp * vnoise(q * (2 ** o) + 17.3 * o, seed + o)
        tot += amp; amp *= 0.5
    return out / tot


# -------------------------------------------------------------------------------------------- sites
class Site:
    pass


def load_sites(group):
    d = pickle.load(open(os.path.join(SRC, 'groups_cache.pkl'), 'rb'))
    feats = d['feats']
    sf = pickle.load(open(os.path.join(SRC, 'site_feats.pkl'), 'rb'))
    rg = json.load(open(os.path.join(SRC, 'resort_groups.json'), encoding='utf-8'))
    ginfo = next(g for g in rg['groups'] if g['id'] == group)
    dest_title = {x['id']: (x['title'], x.get('he')) for x in rg['dests']}
    out = []
    for r in rg['sites']:
        if group not in r['groups'] or r['km'] < MIN_KM or r['id'] not in sf:
            continue
        s = Site()
        s.id, s.title, s.he, s.km, s.lifts, s.dest = r['id'], r['title'], r.get('he') or '', r['km'], r['lifts'], r.get('dest')
        s.area0 = r['areas'][0] if r['areas'] else ''
        fl = [feats[i] for i in sf[r['id']]]
        lon = np.concatenate([np.array(f[4])[:, 0] for f in fl]); lat = np.concatenate([np.array(f[4])[:, 1] for f in fl])
        s.lon0, s.lat0 = float((lon.min() + lon.max()) / 2), float((lat.min() + lat.max()) / 2)
        kx = math.cos(math.radians(s.lat0)) * 111.32
        s.lines = []
        for f in fl:
            p = np.array(f[4], dtype=np.float64)
            z = np.array(f[9], dtype=np.float64)
            xy = np.stack([(p[:, 0] - s.lon0) * kx, (p[:, 1] - s.lat0) * 111.2], axis=1)
            if f[0] == 'l':
                cls = 4
            else:
                cls = {'novice': 0, 'easy': 0, 'intermediate': 1, 'advanced': 2, 'expert': 2}.get(f[7], 3)
                if not (f[8] & 2):
                    cls = 5                          # a connection
            s.lines.append((cls, bool(f[8] & 1), xy, z))
        out.append(s)
    return ginfo, dest_title, out


def densify(xy, z, step):
    seg = np.hypot(np.diff(xy[:, 0]), np.diff(xy[:, 1]))
    L = np.concatenate([[0.0], np.cumsum(seg)])
    if L[-1] <= 0:
        return xy[:1], z[:1]
    t = np.linspace(0.0, L[-1], max(2, int(L[-1] / step) + 2))
    ok = z > -9000
    zz = np.interp(t, L[ok], z[ok]) if ok.sum() >= 1 else np.full(len(t), -9999.0)
    return np.stack([np.interp(t, L, xy[:, 0]), np.interp(t, L, xy[:, 1])], axis=1), zz


def build_raster(s):
    pts, zs, run = [], [], []
    for cls, poly, xy, z in s.lines:
        p, zz = densify(xy, z, CELL * 0.5)
        pts.append(p); zs.append(zz); run.append(np.full(len(p), cls != 4))
    P = np.concatenate(pts); Z = np.concatenate(zs); isrun = np.concatenate(run)
    s.x0, s.y0 = P[:, 0].min() - FLANK, P[:, 1].min() - FLANK
    nx = int((P[:, 0].max() + FLANK - s.x0) / CELL) + 2
    ny = int((P[:, 1].max() + FLANK - s.y0) / CELL) + 2
    ix = ((P[:, 0] - s.x0) / CELL).astype(int); iy = ((P[:, 1] - s.y0) / CELL).astype(int)
    present = np.zeros((ny, nx), bool); present[iy, ix] = True
    runs = np.zeros((ny, nx), bool); runs[iy[isrun], ix[isrun]] = True
    okz = Z > -9000
    if okz.sum() >= 3:
        s.zmin = float(np.percentile(Z[okz], 1.5)); s.zmax = float(Z[okz].max())
        sm = np.zeros((ny, nx)); cn = np.zeros((ny, nx))
        np.add.at(sm, (iy[okz], ix[okz]), np.maximum(0.0, Z[okz] - s.zmin)); np.add.at(cn, (iy[okz], ix[okz]), 1.0)
        m = cn > 0
        val = np.where(m, sm / np.maximum(cn, 1), 0.0)
        filled = val.copy(); known = m.copy()
        for sig in (1, 2, 4, 8, 16, 32, 64, 128):
            den = ndimage.gaussian_filter(m.astype(float), sig)
            est = ndimage.gaussian_filter(val, sig) / np.maximum(den, 1e-12)
            take = (~known) & (den > 1e-6)
            filled[take] = est[take]; known |= take
            if known.all():
                break
        filled[~known] = 0.0
    else:
        # no heights in the map data: a plain hill as high as such a small place usually is
        s.zmin, s.zmax = 0.0, 0.0
        filled = np.full((ny, nx), min(500.0, 90.0 + 45.0 * math.sqrt(s.km)))
    d = ndimage.distance_transform_edt(~present) * CELL
    H = np.maximum(0.0, filled - SLOPE * np.maximum(0.0, d - 0.15))
    H = ndimage.gaussian_filter(H, 1.3)
    H[d > FLANK - 0.2] = 0.0
    s.H = H
    s.Dp = (ndimage.distance_transform_edt(~runs) * CELL) if runs.any() else np.full((ny, nx), 9.0)
    s.top = float(H.max())
    ty, tx = np.unravel_index(int(np.argmax(H)), H.shape)
    s.top_xy = (s.x0 + tx * CELL, s.y0 + ty * CELL)
    # the village: the lowest point any lift or run reaches
    if okz.any():
        k = int(np.argmin(np.where(okz, Z, 1e9)))
        s.base_xy = (float(P[k, 0]), float(P[k, 1]))
    else:
        s.base_xy = (float(P[0, 0]), float(P[0, 1]))
    # the body for the layout: a few discs that cover the pistes
    cy, cx = np.nonzero(present)
    Q = np.stack([s.x0 + cx * CELL, s.y0 + cy * CELL], axis=1)
    ext = max(Q[:, 0].max() - Q[:, 0].min(), Q[:, 1].max() - Q[:, 1].min())
    rt = max(1.0, 0.28 * ext)
    cen = [Q[np.argmax(np.hypot(*(Q - Q.mean(0)).T))]] if ext > 2 * rt else [Q.mean(0)]
    for _ in range(11):
        dist = np.min(np.stack([np.hypot(*(Q - c).T) for c in cen]), axis=0)
        if dist.max() <= rt:
            break
        cen.append(Q[int(np.argmax(dist))])
    cen = np.array(cen)
    for _ in range(6):
        lab = np.argmin(np.stack([np.hypot(*(Q - c).T) for c in cen]), axis=0)
        cen = np.array([Q[lab == k].mean(0) if (lab == k).any() else cen[k] for k in range(len(cen))])
    lab = np.argmin(np.stack([np.hypot(*(Q - c).T) for c in cen]), axis=0)
    s.discs = [(float(cen[k][0]), float(cen[k][1]), float(np.hypot(*(Q[lab == k] - cen[k]).T).max()) + 0.75)
               for k in range(len(cen)) if (lab == k).any()]
    s.reach = max(math.hypot(x, y) + r for x, y, r in s.discs)
    s.foot = sum(math.pi * r * r for _, _, r in s.discs)


def sample(grid, s, x, y, cval):
    return ndimage.map_coordinates(grid, [(y - s.y0) / CELL, (x - s.x0) / CELL], order=1, mode='constant', cval=cval)


# ------------------------------------------------------------------------------------------- layout
def layout(sites, R, rng):
    """Site centres on the sphere: real directions, radii squeezed so that the sites fill the globe,
    then pushed apart until no two bodies overlap."""
    lat = np.radians([s.lat0 for s in sites]); lon = np.radians([s.lon0 for s in sites])
    w = np.array([s.foot for s in sites])
    p3 = np.stack([np.cos(lat) * np.cos(lon), np.cos(lat) * np.sin(lon), np.sin(lat)], axis=1)
    c0 = (p3 * w[:, None]).sum(0); c0 /= np.linalg.norm(c0)
    lat0, lon0 = math.asin(c0[2]), math.atan2(c0[1], c0[0])
    dl = lon - lon0
    rho = np.arccos(np.clip(np.sin(lat0) * np.sin(lat) + np.cos(lat0) * np.cos(lat) * np.cos(dl), -1, 1))
    brg = np.arctan2(np.sin(dl) * np.cos(lat), np.cos(lat0) * np.sin(lat) - np.sin(lat0) * np.cos(lat) * np.cos(dl))
    order = np.argsort(rho, kind='stable')
    cum = np.cumsum(w[order]) - w[order] / 2
    theta = np.empty(len(sites))
    theta[order] = np.arccos(1 - 2 * 0.96 * cum / w.sum())
    c = np.stack([np.sin(theta) * np.sin(brg), np.sin(theta) * np.cos(brg), np.cos(theta)], axis=1)
    target = c.copy()
    body = np.concatenate([np.full(len(s.discs), i) for i, s in enumerate(sites)])
    dxy = np.array([(x, y) for s in sites for x, y, r in s.discs]); dr = np.array([r for s in sites for x, y, r in s.discs])
    rmax = dr.max()
    dests = {}
    for i, s in enumerate(sites):
        if s.dest:
            dests.setdefault(s.dest, []).append(i)
    pairs_d = [(a, b) for m in dests.values() for k, a in enumerate(m) for b in m[k + 1:]]
    worst = 0.0
    reach = np.array([s.reach for s in sites])
    # the free land an even spread would leave between two neighbours
    room = max(1.0, 1.6 * (math.sqrt(4 * math.pi * R * R / len(sites)) - 2 * float(np.mean(reach))))
    spread_its = 1800
    for it in range(6000):
        e, n = frames(c)
        P = exp_map(c[body], e[body], n[body], dxy[:, 0], dxy[:, 1], R)
        tree = cKDTree(P)
        pr = tree.query_pairs(2 * math.sin(min(1.5, (2 * rmax + GAP) / R / 2)), output_type='ndarray')
        disp = np.zeros_like(c)
        worst = 0.0
        if len(pr):
            a, b = pr[:, 0], pr[:, 1]
            keep = body[a] != body[b]
            a, b = a[keep], b[keep]
            dist = R * np.arccos(np.clip(np.einsum('ij,ij->i', P[a], P[b]), -1, 1))
            ov = dr[a] + dr[b] + GAP - dist
            hit = ov > 0
            a, b, ov = a[hit], b[hit], ov[hit]
            if len(a):
                worst = float(ov.max())
                t = P[a] - P[b]
                t /= np.maximum(np.linalg.norm(t, axis=1), 1e-9)[:, None]
                # the small one gives way more than the big one
                wa = w[body[b]] / (w[body[a]] + w[body[b]])
                np.add.at(disp, body[a], t * (ov * wa * 0.55)[:, None])
                np.add.at(disp, body[b], -t * (ov * (1 - wa) * 0.55)[:, None])
        # early on the sites also spread out: every site likes a ring of free land around it, so the
        # globe fills evenly instead of crowding where the real country happens to be long
        if it < spread_its:
            ct = cKDTree(c)
            cp = ct.query_pairs(2 * math.sin(min(1.5, (2 * reach.max() + room) / R / 2)), output_type='ndarray')
            if len(cp):
                a2, b2 = cp[:, 0], cp[:, 1]
                gap = R * np.arccos(np.clip(np.einsum('ij,ij->i', c[a2], c[b2]), -1, 1)) - reach[a2] - reach[b2]
                near = gap < room
                a2, b2, gap = a2[near], b2[near], gap[near]
                same = np.array([sites[i].dest is not None and sites[i].dest == sites[j].dest for i, j in zip(a2, b2)], bool) if len(a2) else np.zeros(0, bool)
                a2, b2, gap = a2[~same], b2[~same], gap[~same]
                t = c[a2] - c[b2]
                t /= np.maximum(np.linalg.norm(t, axis=1), 1e-9)[:, None]
                f = 0.35 * (1 - np.maximum(gap, 0) / room) * (1 - it / spread_its)
                np.add.at(disp, a2, t * f[:, None]); np.add.at(disp, b2, -t * f[:, None])
        # a destination stays together; everything drifts gently home
        for a, b in pairs_d:
            dist = R * math.acos(max(-1.0, min(1.0, float(c[a] @ c[b]))))
            far = dist - (sites[a].reach + sites[b].reach + 2 * GAP)
            if far > 0:
                t = c[b] - c[a]; t /= max(1e-9, np.linalg.norm(t))
                disp[a] += t * min(0.6, far * 0.08); disp[b] -= t * min(0.6, far * 0.08)
        home = target - c
        disp += home * R * (0.0015 if it < spread_its else 0.0)
        step = np.linalg.norm(disp, axis=1)
        disp *= np.minimum(1.0, 0.8 / np.maximum(step, 1e-9))[:, None]
        if it % 7 == 0:
            disp += rng.normal(0, 0.004, disp.shape) * (worst > 0.3)      # shake a jam loose
        c = c + disp / R
        c /= np.linalg.norm(c, axis=1)[:, None]
        if worst < 0.03 and it > spread_its:
            break
    log('layout: %d sites, %d iterations, worst overlap left %.2f km' % (len(sites), it + 1, worst))
    return c, worst, it + 1


# ------------------------------------------------------------------------------------------ terrain
class Planet:
    def __init__(self, sites, c, R, seed):
        self.sites, self.c, self.R, self.seed = sites, c, R, seed
        self.e, self.n = frames(c)
        self.thr = None

    def site_fields(self, P):
        """Per point: height of the highest site surface there (m), which site, distance to a piste (km),
        clearance to the nearest site body (km, negative inside)."""
        K = len(P)
        h = np.zeros(K); idx = np.full(K, -1); dp = np.full(K, 9.0); clear = np.full(K, 9.0)
        for i, s in enumerate(self.sites):
            reach = s.reach + FLANK + 1.0
            m = P @ self.c[i] > math.cos(min(math.pi, reach / self.R))
            if not m.any():
                continue
            x, y = log_map(self.c[i], self.e[i], self.n[i], P[m], self.R)
            hh = sample(s.H, s, x, y, 0.0)
            dd = sample(s.Dp, s, x, y, 9.0)
            cl = np.min(np.stack([np.hypot(x - dx, y - dy) - r for dx, dy, r in s.discs]), axis=0)
            mi = np.nonzero(m)[0]
            better = hh > h[mi]
            idx[mi[better]] = i
            h[mi] = np.maximum(h[mi], hh)
            dp[mi] = np.minimum(dp[mi], dd)
            clear[mi] = np.minimum(clear[mi], cl)
        return h, idx, dp, clear

    def fields(self, P):
        hs, idx, dp, clear = self.site_fields(P)
        q = P * self.R
        # away from the pistes a mountain is not a dome: ridges stand out and gullies cut in
        rid = 1.0 - np.abs(2.0 * fbm(q / 1.25, self.seed + 91, 3) - 1.0)
        away = np.clip((dp - 0.2) / 0.45, 0, 1)
        hs = hs * (1.0 + away * (0.62 * rid - 0.3))
        lake_n = fbm(q / 4.2, self.seed + 11, 3)
        hill = fbm(q / 3.2, self.seed + 23, 4)
        forest = fbm(q / 2.4, self.seed + 37, 3)
        flower = fbm(q / 1.1, self.seed + 51, 2)
        if self.thr is None:
            free = clear > 0.9
            # about 4.5 percent of the globe is water, never more than a third of the free land
            want = min(0.045 * len(P), 0.33 * free.sum())
            self.thr = float(np.sort(lake_n[free])[int(want)]) if free.sum() > 10 and want >= 1 else -1.0
        shore = np.clip((lake_n - self.thr) / 0.05, 0, 1)
        shore = np.where(clear > 0.9, shore, np.maximum(shore, np.clip((0.9 - clear) / 0.5, 0, 1)))
        # water where this is negative; it goes through zero smoothly, so the phone can draw the shore
        # as a contour inside the triangles instead of along their edges
        ws = np.maximum(lake_n - self.thr, (1.2 - clear) * 0.08)
        lake = ws < 0
        low = (12.0 + 420.0 * np.clip(hill - 0.3, 0, 1) ** 1.5 * 1.7) * (shore * shore * (3 - 2 * shore))
        low = np.where(lake, 0.0, low)
        h = np.maximum(hs, low)
        depth = np.clip((self.thr - lake_n) / 0.035, 0, 1)
        return dict(h=h, hs=hs, low=low, idx=idx, dp=dp, clear=clear, lake=lake, shore=shore, forest=forest, flower=flower, lake_n=lake_n, depth=depth, ws=ws)


def colours(F, sites):
    K = len(F['h'])
    top = np.array([s.top for s in sites] + [1.0])[F['idx']]
    on_site = F['hs'] > F['low'] + 1.0
    rel = np.where(on_site, F['hs'] / np.maximum(top, 1.0), 0.0)
    meadow = np.array([124, 178, 86.0]); meadow2 = np.array([150, 190, 92.0]); wood = np.array([58, 112, 62.0])
    sand = np.array([214, 200, 150.0]); water = np.array([64, 140, 196.0]); deep = np.array([40, 104, 170.0])
    snow = np.array([246, 249, 253.0]); rock = np.array([150, 146, 140.0]); alp = np.array([112, 156, 84.0])
    f = np.clip((F['forest'] - 0.48) / 0.1, 0, 1)[:, None]
    fl = np.clip((F['flower'] - 0.6) / 0.1, 0, 1)[:, None]
    col = meadow * (1 - fl) + meadow2 * fl
    col = col * (1 - f) + wood * f
    sh = np.clip(F['shore'] / 0.35, 0, 1)[:, None]
    col = np.where((F['clear'] > 0.9)[:, None], sand * (1 - sh) + col * sh, col)
    # a mountain: forest at its foot, alp, rock, and snow wherever there is a piste or it is high
    t = np.clip(F['hs'] / 700.0, 0, 1)[:, None]
    side = wood * (1 - np.clip(t * 2.2, 0, 1)) + alp * np.clip(t * 2.2, 0, 1)
    side = side * (1 - np.clip((t - 0.55) * 2.5, 0, 1)) + rock * np.clip((t - 0.55) * 2.5, 0, 1)
    # snow is not painted here: the phone draws its ragged edge from this field (snow above one half)
    sn = np.maximum(np.clip(1.0 - (F['dp'] - 0.1) / 0.5, 0, 1), np.clip((rel - 0.2) / 0.5, 0, 1) * (F['hs'] > 250))
    sn = np.where(on_site & ~F['lake'], sn, 0.0)
    col = np.where(on_site[:, None], side, col)
    # (water is not painted here: the phone draws it from the 'water' field, over this sandy bed)
    col = np.where(F['lake'][:, None], sand * 0.9, col)
    return np.clip(col, 0, 255).astype(np.uint8), np.clip(np.round(sn * 127), 0, 127).astype(np.uint8)


class Surface:
    """The baked mesh as a height function: what is drawn ON the ground (pistes, roads, trees) takes its
    height from the very triangles the phone draws, so nothing sinks into a slope or floats over it."""

    def __init__(self, V, T, h):
        self.V, self.T, self.h = V, T, h
        self.tree = cKDTree(V)
        adj = np.full((len(V), 6), -1, dtype=np.int32)
        fill = np.zeros(len(V), dtype=np.int32)
        for k in range(3):
            v = T[:, k]
            order = np.argsort(v, kind='stable')
            vs = v[order]
            first = np.searchsorted(vs, vs, side='left')
            slot = fill[vs] + (np.arange(len(vs)) - first)
            ok = slot < 6
            adj[vs[ok], slot[ok]] = order[ok]
            np.add.at(fill, v, 1)
        self.adj = adj

    def height(self, P):
        P = P / np.linalg.norm(P, axis=1)[:, None]
        _, near = self.tree.query(P)
        out = self.h[near].astype(np.float64)
        done = np.zeros(len(P), bool)
        for k in range(6):
            t = self.adj[near, k]
            todo = (~done) & (t >= 0)
            if not todo.any():
                continue
            tri = self.T[t[todo]]
            a, b, c = self.V[tri[:, 0]], self.V[tri[:, 1]], self.V[tri[:, 2]]
            q = P[todo]
            # where the ray from the centre through q meets the flat triangle: q = (u a + v b + w c) / s
            M = np.stack([a, b, c], axis=2)
            uvw = np.linalg.solve(M, q[:, :, None])[:, :, 0]
            uvw /= uvw.sum(1)[:, None]
            inside = (uvw > -1e-6).all(1)
            ids = np.nonzero(todo)[0][inside]
            out[ids] = (uvw[inside] * self.h[tri[inside]]).sum(1)
            done[ids] = True
        return out


def simplify3(W, tol):
    """Douglas-Peucker on a 3-D polyline (km), keeps the ends."""
    n = len(W)
    if n < 3:
        return np.arange(n)
    keep = np.zeros(n, bool); keep[0] = keep[-1] = True
    stack = [(0, n - 1)]
    while stack:
        a, b = stack.pop()
        if b - a < 2:
            continue
        seg = W[b] - W[a]
        L = float(seg @ seg)
        rel = W[a + 1:b] - W[a]
        if L < 1e-12:
            d = np.einsum('ij,ij->i', rel, rel)
        else:
            t = np.clip(rel @ seg / L, 0, 1)
            off = rel - t[:, None] * seg
            d = np.einsum('ij,ij->i', off, off)
        k = int(np.argmax(d))
        if d[k] > tol * tol:
            keep[a + 1 + k] = True
            stack.append((a, a + 1 + k)); stack.append((a + 1 + k, b))
    return np.nonzero(keep)[0]


# -------------------------------------------------------------------------------------------- roads
def arc(a, b, step_km, R):
    ang = math.acos(max(-1.0, min(1.0, float(a @ b))))
    k = max(2, int(ang * R / step_km) + 1)
    t = np.linspace(0, 1, k)[:, None]
    if ang < 1e-6:
        return np.repeat(a[None, :], k, 0)
    return (np.sin((1 - t) * ang) * a + np.sin(t * ang) * b) / math.sin(ang)


def build_roads(pl, nodes, V, T, F, surf, seed):
    """Roads between the villages (and to the landmarks). Each road is the cheapest way over the mesh:
    it keeps to flat ground, goes round lakes, mountains and pistes, and wanders a little; a stretch
    that already carries a road is cheap, so roads join into a network with junctions instead of
    running side by side. Returns smooth polylines (unit vectors) with their heights."""
    from scipy.sparse import csr_matrix
    from scipy.sparse.csgraph import dijkstra
    R = pl.R
    n = len(nodes)
    E = np.concatenate([T[:, [0, 1]], T[:, [1, 2]], T[:, [2, 0]]])
    E = np.unique(np.sort(E, axis=1), axis=0)
    a, b = E[:, 0], E[:, 1]
    L = np.linalg.norm(V[a] - V[b], axis=1) * R
    slope = np.abs(F['h'][a] - F['h'][b]) / (L * 1000.0)
    hs = np.maximum(F['hs'][a], F['hs'][b]) * (np.maximum(F['hs'][a], F['hs'][b]) > np.maximum(F['low'][a], F['low'][b]) + 1.0)
    wander = fbm((V[a] + V[b]) * 0.5 * R / 1.3, seed + 77, 2)
    w = L * (1.0 + (slope / 0.05) ** 2 + hs / 60.0 + 1.6 * wander)
    w = np.where(np.minimum(F['dp'][a], F['dp'][b]) < 0.12, w * 12.0, w)          # not across a piste
    w = np.where(F['lake'][a] | F['lake'][b], w * 80.0, w)                         # round the lake
    w = np.where(np.minimum(F['ws'][a], F['ws'][b]) < 0.012, w * 3.0, w)           # and not on its beach
    K = len(V)
    M = csr_matrix((np.concatenate([np.arange(len(E)), np.arange(len(E))]) + 1.0, (np.concatenate([a, b]), np.concatenate([b, a]))), shape=(K, K))
    eid = M.data.astype(np.int64) - 1
    M.data = w[eid]
    _, nv = cKDTree(V).query(nodes)

    # which villages get a road between them: a spanning tree of near neighbours plus a few loops
    tree = cKDTree(nodes)
    _, nb = tree.query(nodes, k=min(n, 7))
    cand = sorted({(min(i, int(j)), max(i, int(j))) for i in range(n) for j in np.atleast_1d(nb[i])[1:] if int(j) != i})
    dist = {e: math.acos(max(-1.0, min(1.0, float(nodes[e[0]] @ nodes[e[1]])))) * R for e in cand}
    parent = list(range(n))

    def find(x):
        while parent[x] != x:
            parent[x] = parent[parent[x]]; x = parent[x]
        return x
    deg = [0] * n
    want = {}
    for e in sorted(cand, key=lambda e: dist[e]):
        i, j = e
        fa, fb = find(i), find(j)
        if fa != fb:
            parent[fb] = fa
        elif deg[i] >= 3 or deg[j] >= 3 or dist[e] > 7.0:
            continue
        deg[i] += 1; deg[j] += 1
        want.setdefault(i, []).append(j)
    used = np.zeros(len(E), bool)
    key = {(int(x), int(y)): k for k, (x, y) in enumerate(E)}
    for i in sorted(want, key=lambda i: -len(want[i])):
        far = max(dist[(min(i, j), max(i, j))] for j in want[i])
        d, pred = dijkstra(M, directed=False, indices=int(nv[i]), return_predecessors=True, limit=float(w.mean() / L.mean() * far * 60.0))
        for j in want[i]:
            v = int(nv[j])
            if not np.isfinite(d[v]):
                continue
            while v != int(nv[i]) and pred[v] >= 0:
                u = int(pred[v])
                k = key[(min(u, v), max(u, v))]
                if not used[k]:
                    used[k] = True
                    w[k] *= 0.3
                v = u
        M.data = w[eid]

    # the used edges as chains between junctions and ends
    ua, ub = E[used, 0], E[used, 1]
    nbrs = {}
    for x, y in zip(ua.tolist(), ub.tolist()):
        nbrs.setdefault(x, []).append(y); nbrs.setdefault(y, []).append(x)
    seen = set()
    chains = []
    ends = [v for v, l in nbrs.items() if len(l) != 2]
    for v0 in ends:
        for v1 in nbrs[v0]:
            if (v0, v1) in seen:
                continue
            chain = [v0, v1]
            seen.add((v0, v1)); seen.add((v1, v0))
            while len(nbrs[chain[-1]]) == 2:
                nxt = [x for x in nbrs[chain[-1]] if x != chain[-2]]
                if not nxt or (chain[-1], nxt[0]) in seen:
                    break
                seen.add((chain[-1], nxt[0])); seen.add((nxt[0], chain[-1]))
                chain.append(nxt[0])
            chains.append(chain)
    roads = []
    for chain in chains:
        P = V[chain].copy()
        if len(P) < 2:
            continue
        for _ in range(3):                                  # the zigzag of the mesh becomes a line
            if len(P) > 2:
                P[1:-1] = 0.25 * P[:-2] + 0.5 * P[1:-1] + 0.25 * P[2:]
        for _ in range(2):                                  # and its corners become bends (Chaikin)
            Q = np.empty((2 * len(P), 3))
            Q[0] = P[0]; Q[-1] = P[-1]
            Q[1:-1:2] = 0.75 * P[:-1] + 0.25 * P[1:]
            Q[2::2][:len(P) - 1] = 0.25 * P[:-1] + 0.75 * P[1:]
            P = Q
        P /= np.linalg.norm(P, axis=1)[:, None]
        keep = simplify3(P * (R + np.maximum(surf.height(P), 1.0)[:, None] / 1000.0), 0.003)
        P = P[keep]
        if len(P) < 2:
            continue
        h = np.maximum(surf.height(P), 1.0) + 3.0
        roads.append((P, h, np.zeros(len(P), bool)))
    return roads


# --------------------------------------------------------------------------------------------- main
def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('group')
    ap.add_argument('--area', type=float, default=0.0, help='surface of the planet, km2 (0 = 3 x footprint, 10,000..25,000)')
    ap.add_argument('--name', default='')
    a = ap.parse_args()
    sys.stdout.reconfigure(encoding='utf-8')
    os.makedirs(OUT, exist_ok=True)
    name = a.name or a.group
    seed = zlib.crc32(a.group.encode()) & 0xFFFF
    rng = np.random.default_rng(seed)

    ginfo, dest_title, sites = load_sites(a.group)
    for s in sites:
        build_raster(s)
    foot = sum(s.foot for s in sites)
    area = a.area or min(25000.0, max(4000.0, 3.0 * foot))
    R = math.sqrt(area / (4 * math.pi))
    log('%s: %d sites, footprint %.0f km2 (discs), planet %.0f km2, radius %.1f km, fill %.0f%%' % (a.group, len(sites), foot, area, R, 100 * foot / area))
    c, worst, iters = layout(sites, R, rng)
    pl = Planet(sites, c, R, seed)

    n = int(min(192, max(96, 32 * math.ceil(R / 0.2 / 32))))     # a multiple of 32: the phone cuts it into patches with 3 levels of detail
    V, T = icosphere(n)
    log('mesh: n %d, %d vertices, %d triangles, edge about %.0f m' % (n, len(V), len(T), 1107.0 * R / n))
    F = pl.fields(V)
    col, snow_f = colours(F, sites)
    log('terrain: highest %.0f m, water %.1f%%, snow and mountain %.1f%%' % (F['h'].max(), 100 * F['lake'].mean(), 100 * (F['hs'] > F['low'] + 1).mean()))

    blobs = []
    index = {}

    def put(key, arr):
        b = np.ascontiguousarray(arr).tobytes()
        off = sum(len(x) for x in blobs)
        index[key] = {'off': off, 'n': int(arr.size), 'type': str(arr.dtype)}
        blobs.append(b + b'\0' * ((4 - len(b) % 4) % 4))

    hq = np.clip(F['h'] + 0.5, 0, 65535).astype(np.uint16)
    surf = Surface(V, T, hq.astype(np.float64))
    W = V * (R + hq[:, None] / 1000.0)
    fn = np.cross(W[T[:, 1]] - W[T[:, 0]], W[T[:, 2]] - W[T[:, 0]])
    vn = np.zeros_like(W)
    for k in range(3):
        np.add.at(vn, T[:, k], fn)
    vn /= np.maximum(np.linalg.norm(vn, axis=1), 1e-12)[:, None]
    put('height', hq)
    put('colour', col)
    put('snow', snow_f)
    put('normal', np.clip(np.round(vn * 127), -127, 127).astype(np.int8))

    # pistes and lifts: every line as it is on the real mountain, draped on the site's own surface
    line_pts, line_cnt, line_cls = [], [], []
    labels = []
    bases = []
    hardware = []
    n_lines = 0
    for i, s in enumerate(sites):
        ci, ei, ni = c[i][None, :], pl.e[i][None, :], pl.n[i][None, :]
        line0 = n_lines
        for cls, poly, xy, z in s.lines:
            p, _ = densify(xy, z, 0.045)
            if poly:
                continue                                # (an area piste is already white ground)
            U = exp_map(np.repeat(ci, len(p), 0), np.repeat(ei, len(p), 0), np.repeat(ni, len(p), 0), p[:, 0], p[:, 1], R)
            hh = surf.height(U)
            if cls == 4:
                # a lift hangs on a cable between its stations, above the ground
                span = np.linspace(hh[0], hh[-1], len(hh))
                ground = hh
                hh = np.maximum(hh, span) + 46.0
                Wl = U * (R + hh[:, None] / 1000.0)
                keep = simplify3(Wl, 0.006)
                # its hardware: a station at each end, a pylon every 300 m or so, each as tall as the cable there
                d3 = U[-1] - U[0]
                step = max(1, int(round(0.3 / 0.045)))
                for q in list(range(step, len(U) - step // 2, step)):
                    hardware.append(('liftPylon', U[q], ground[q], d3, (hh[q] - ground[q]) / 1000.0))
                for q in (0, len(U) - 1):
                    hardware.append(('liftStation', U[q], ground[q], d3 if q == 0 else -d3, 0.085))
            else:
                Wl = U * (R + (hh[:, None] + 3.0) / 1000.0)
                keep = simplify3(Wl, 0.004)
            line_pts.append(Wl[keep].astype(np.float32)); line_cnt.append(len(keep)); line_cls.append(cls)
            n_lines += 1
        top = exp_map(c[i], pl.e[i], pl.n[i], np.array(s.top_xy[0]), np.array(s.top_xy[1]), R)
        base = exp_map(c[i], pl.e[i], pl.n[i], np.array(s.base_xy[0]), np.array(s.base_xy[1]), R)
        bases.append(base)
        dt = dest_title.get(s.dest) if s.dest else None
        labels.append({'id': s.id, 'area': s.area0, 't': s.title, 'h': s.he, 'km': s.km, 'lifts': s.lifts, 'top': round(s.top),
                       'p': [round(float(v), 5) for v in top], 'c': [round(float(v), 5) for v in c[i]], 'r': round(s.reach, 2),
                       'dest': s.dest, 'dt': dt[0] if dt else None, 'dh': dt[1] if dt else None, 'l0': line0, 'ln': n_lines - line0})
    put('line_pts', np.concatenate(line_pts)); put('line_cnt', np.array(line_cnt, dtype=np.uint32)); put('line_cls', np.array(line_cls, dtype=np.uint8))
    bases = np.array(bases)

    log('lines: %d, %d points' % (n_lines, sum(line_cnt)))
    put('water', np.clip(np.round(128.0 + F['ws'] / 0.06 * 127.0), 1, 255).astype(np.uint8))

    # ---- a cloud of random spots: each one will be taken by what fits there
    K = int(min(140000, area * 7.0))
    S = rng.normal(size=(K, 3)); S /= np.linalg.norm(S, axis=1)[:, None]
    G = pl.fields(S)
    Gh = surf.height(S)
    on_site = G['hs'] > G['low'] + 1.0

    # landmarks of the region: in the widest free meadows, far from each other; roads lead to them
    names = LANDMARKS.get(a.group, [])
    cand = np.nonzero(~G['lake'] & ~on_site & (G['clear'] > 1.0) & (G['shore'] > 0.8))[0]
    marks = []
    gates = []
    if len(cand) and names:
        chosen = [int(cand[np.argmax(G['clear'][cand])])]
        while len(chosen) < len(names):
            d = np.min(np.stack([np.arccos(np.clip(S[cand] @ S[k], -1, 1)) for k in chosen]), axis=0) * np.minimum(1.0, G['clear'][cand] / 2.0)
            chosen.append(int(cand[np.argmax(d)]))
        for nm, k in zip(names, chosen):
            marks.append({'k': nm, 'p': [round(float(v), 5) for v in S[k]], 'h': round(float(Gh[k]) / 1000.0, 4),
                          'hd': round(float(rng.random() * 6.283), 3), 's': 0.85})
            e1, n1 = frames(S[k][None, :])
            g = exp_map(S[k][None, :], e1, n1, np.array([0.62]), np.array([0.0]), R)[0]
            gates.append(g / np.linalg.norm(g))
    log('landmarks:', ', '.join(m['k'] for m in marks) or 'none (no free meadow)')

    nodes = np.concatenate([bases, np.array(gates)]) if gates else bases
    roads = build_roads(pl, nodes, V, T, F, surf, seed) if len(nodes) > 1 else []
    rp, rc = [], []
    for path, h, lake in roads:
        rp.append((path * (R + h[:, None] / 1000.0)).astype(np.float32)); rc.append(len(path))
    if rp:
        put('road_pts', np.concatenate(rp)); put('road_cnt', np.array(rc, dtype=np.uint32))
    road_tree = cKDTree(np.concatenate([p for p, _, _ in roads])) if roads else None
    log('roads: %d, %d points' % (len(roads), sum(len(p) for p, _, _ in roads)))

    # ---- things on the ground
    road_d = road_tree.query(S)[0] * R if road_tree is not None else np.full(K, 99.0)
    near_road = road_d < 0.13
    land = ~G['lake'] & ~near_road & (G['shore'] > 0.5)
    used = np.zeros(K, bool)
    inst = {}

    def take(kind, mask, count, scale, jitter=0.25, heading=None):
        ids = np.nonzero(mask & ~used)[0][:count]
        used[ids] = True
        if not len(ids):
            return ids
        sc = scale * (1 + jitter * (rng.random(len(ids)) * 2 - 1))
        hd = rng.random(len(ids)) * 2 * math.pi if heading is None else heading
        rows = np.concatenate([S[ids], (Gh[ids] / 1000.0)[:, None], np.atleast_1d(hd)[:, None] if np.ndim(hd) else np.full((len(ids), 1), hd), sc[:, None]], axis=1)
        inst.setdefault(kind, []).append(rows.astype(np.float32))
        return ids

    forest = G['forest'] > 0.5
    foot_of = on_site & (G['hs'] < 420) & (G['dp'] > 0.14)
    tree_n = int(min(9000, area * 0.42))
    take('coniferSnowy', on_site & (G['hs'] >= 420) & (G['hs'] < 900) & (G['dp'] > 0.16) & (G['forest'] > 0.45), tree_n // 8, 0.10)
    take('conifer', foot_of & (G['forest'] > 0.38), tree_n // 4, 0.11)
    take('conifer2', land & ~on_site & forest & (G['low'] > 70), tree_n // 4, 0.11)
    take('broadleaf', land & ~on_site & forest, tree_n // 4, 0.09)
    take('broadleaf2', land & ~on_site & (G['forest'] > 0.44), tree_n // 8, 0.085)
    take('bush', land & ~on_site & (G['forest'] > 0.4), tree_n // 10, 0.04)
    meadow = land & ~on_site & (G['forest'] < 0.42) & (G['clear'] > 0.15)
    take('flowerPatch', meadow & (G['flower'] > 0.58), int(area * 0.05), 0.075)
    take('rock', on_site & (G['hs'] > 500) & (G['dp'] > 0.2), int(area * 0.012), 0.05, 0.5)
    take('haystack', meadow & (G['flower'] < 0.45), int(area * 0.004), 0.035)
    take('barn', meadow & (G['low'] < 120), int(area * 0.0022), 0.085)

    def herd(kind, heads, mask, count, scale):
        seeds = np.nonzero(mask & ~used)[0][:count]
        for k in seeds:
            used[k] = True
            m = int(heads[0] + rng.integers(0, heads[1] - heads[0] + 1))
            e1, n1 = frames(S[k][None, :])
            off = rng.normal(0, 0.07, (m, 2))
            P = exp_map(np.repeat(S[k][None, :], m, 0), np.repeat(e1, m, 0), np.repeat(n1, m, 0), off[:, 0], off[:, 1], R)
            P /= np.linalg.norm(P, axis=1)[:, None]
            Fh = pl.fields(P)
            ok = ~Fh['lake']
            rows = np.concatenate([P[ok], (surf.height(P[ok]) / 1000.0)[:, None], (rng.random(ok.sum()) * 6.283)[:, None],
                                   (scale * (0.85 + 0.3 * rng.random(ok.sum())))[:, None]], axis=1)
            inst.setdefault(kind, []).append(rows.astype(np.float32))
    herd('cow', (4, 8), meadow & (G['clear'] > 0.3), int(area * 0.0035), 0.05)
    herd('sheep', (5, 9), meadow & (G['low'] > 60), int(area * 0.0012), 0.035)
    herd('horse', (2, 4), meadow, int(area * 0.0007), 0.05)
    herd('deer', (2, 4), land & ~on_site & (G['forest'] > 0.46) & (G['forest'] < 0.52), int(area * 0.001), 0.045)

    # a village under every site: chalets around the bottom station, a church under the bigger ones
    for i, s in enumerate(sites):
        m = int(3 + min(9, s.km / 9))
        e1, n1 = frames(bases[i][None, :])
        ang = rng.random(m) * 6.283; rad = 0.12 + 0.3 * np.sqrt(rng.random(m))
        P = exp_map(np.repeat(bases[i][None, :], m, 0), np.repeat(e1, m, 0), np.repeat(n1, m, 0), rad * np.cos(ang), rad * np.sin(ang), R)
        P /= np.linalg.norm(P, axis=1)[:, None]
        Fh = pl.fields(P)
        ok = ~Fh['lake'] & (Fh['dp'] > 0.05)
        rows = np.concatenate([P[ok], (surf.height(P[ok]) / 1000.0)[:, None], (rng.random(ok.sum()) * 6.283)[:, None],
                               (0.075 * (0.85 + 0.3 * rng.random(ok.sum())))[:, None]], axis=1).astype(np.float32)
        if len(rows):
            inst.setdefault('chalet', []).append(rows[1:] if s.km >= 15 and len(rows) > 1 else rows)
            if s.km >= 15:
                ch = rows[:1].copy(); ch[:, 5] = 0.13
                inst.setdefault('churchSmall', []).append(ch)
            sm = rows[-1:].copy(); sm[:, 5] = 0.03
            if s.km >= 8:
                inst.setdefault('snowman', []).append(sm)

    # boats on the lakes, balloons in the air
    lake_ids = np.nonzero(G['lake'] & (G['shore'] < 0.25))[0][:max(3, int(area * 0.0012))]
    if len(lake_ids):
        inst.setdefault('boat', []).append(np.concatenate([S[lake_ids], np.zeros((len(lake_ids), 1)), (rng.random(len(lake_ids)) * 6.283)[:, None],
                                                           np.full((len(lake_ids), 1), 0.07)], axis=1).astype(np.float32))
    # more life: by the road, on the water, up on the mountain
    roadside = ~G['lake'] & ~on_site & (road_d > 0.13) & (road_d < 0.22) & (G['shore'] > 0.5)
    take('streetLamp', roadside & (G['clear'] < 1.2), int(area * 0.004), 0.05, 0.1)
    take('roadSign', roadside, int(area * 0.002), 0.035, 0.1)
    take('picnicTable', roadside & (G['forest'] > 0.4), int(area * 0.0012), 0.035)
    take('beehives', meadow & (G['flower'] > 0.6), int(area * 0.001), 0.04)
    take('hayBales', meadow & (G['flower'] < 0.4), int(area * 0.003), 0.04)
    take('scarecrow', meadow & (G['flower'] < 0.5), int(area * 0.0008), 0.045)
    take('windmillSmall', meadow & (G['low'] < 100), int(area * 0.0005), 0.11)
    take('tent', land & ~on_site & (G['forest'] > 0.43) & (G['forest'] < 0.5), int(area * 0.0012), 0.04)
    take('campfire', land & ~on_site & (G['forest'] > 0.43) & (G['forest'] < 0.5), int(area * 0.0008), 0.022)
    take('hikers', land & ~on_site & (G['low'] > 90), int(area * 0.0015), 0.03)
    take('cyclist', roadside, int(area * 0.001), 0.028)
    take('fox', land & ~on_site & (G['forest'] > 0.5), int(area * 0.0008), 0.03)
    take('hare', meadow, int(area * 0.0008), 0.02)
    take('fountain', roadside & (G['clear'] < 0.7), int(area * 0.0006), 0.05)
    high = on_site & (G['dp'] > 0.2)
    take('ibex', high & (G['hs'] > 450), int(area * 0.004), 0.04)
    take('marmot', high & (G['hs'] > 250) & (G['hs'] < 600), int(area * 0.003), 0.022)
    take('alpineHut', high & (G['hs'] > 300) & (G['dp'] < 0.4), int(area * 0.004), 0.07)
    take('wayCross', on_site & (G['hs'] > 0.93 * np.array([x.top for x in sites] + [9e9])[G['idx']]), int(area * 0.004), 0.06, 0.1)
    take('stBernard', on_site & (G['dp'] > 0.14) & (G['dp'] < 0.22), int(area * 0.0015), 0.022)
    take('snowFort', on_site & (G['dp'] > 0.14) & (G['dp'] < 0.25) & (G['hs'] < 300), int(area * 0.0015), 0.03)
    take('sledders', on_site & (G['dp'] > 0.13) & (G['dp'] < 0.2) & (G['hs'] < 250), int(area * 0.002), 0.024)
    take('skiRack', on_site & (G['dp'] > 0.12) & (G['dp'] < 0.18) & (G['hs'] < 200), int(area * 0.002), 0.024)
    take('snowGroomer', on_site & (G['dp'] > 0.11) & (G['dp'] < 0.16), int(area * 0.002), 0.04)

    def afloat(kind, mask, count, scale):
        ids = np.nonzero(mask & ~used)[0][:count]
        used[ids] = True
        if len(ids):
            inst.setdefault(kind, []).append(np.concatenate([S[ids], np.zeros((len(ids), 1)), (rng.random(len(ids)) * 6.283)[:, None],
                                                             (scale * (0.85 + 0.3 * rng.random(len(ids))))[:, None]], axis=1).astype(np.float32))
    water = G['lake']
    afloat('swan', water & (G['ws'] > -0.02), int(area * 0.002), 0.03)
    afloat('ducks', water & (G['ws'] > -0.012), int(area * 0.0015), 0.035)
    afloat('waterLilies', water & (G['ws'] > -0.008), int(area * 0.002), 0.05)
    afloat('rowBoat', water & (G['ws'] < -0.015), int(area * 0.0012), 0.045)
    afloat('sailboat2', water & (G['ws'] < -0.03), int(area * 0.0012), 0.075)
    afloat('pedalo', water & (G['ws'] < -0.01) & (G['ws'] > -0.03), int(area * 0.0008), 0.035)
    afloat('buoyRed', water & (G['ws'] < -0.02), int(area * 0.0006), 0.02)
    afloat('lakeIsland', water & (G['ws'] < -0.04), int(area * 0.0004), 0.16)
    shoreline = ~G['lake'] & (G['ws'] < 0.006) & (G['clear'] > 1.3)
    take('fisherman', shoreline, int(area * 0.001), 0.028)
    take('boathouse', shoreline, int(area * 0.0005), 0.07)
    take('pier', shoreline, int(area * 0.0005), 0.07)

    # the hardware of the lifts, facing along the cable (the phone's frame: east = (0,1,0) x up)
    if hardware:
        U = np.array([hw[1] for hw in hardware]); D = np.array([hw[3] for hw in hardware])
        ref = np.where((np.abs(U[:, 1]) > 0.99)[:, None], np.array([1.0, 0, 0]), np.array([0, 1.0, 0]))
        east = np.cross(ref, U); east /= np.linalg.norm(east, axis=1)[:, None]
        north = np.cross(U, east)
        hd = np.arctan2((D * east).sum(1), (D * north).sum(1))
        for kind in ('liftPylon', 'liftStation'):
            sel = np.array([hw[0] == kind for hw in hardware])
            if sel.any():
                inst.setdefault(kind, []).append(np.concatenate([U[sel], (np.array([hw[2] for hw in hardware])[sel] / 1000.0)[:, None], hd[sel][:, None],
                                                                 np.array([hw[4] for hw in hardware])[sel][:, None]], axis=1).astype(np.float32))
    counts = {}
    for kind, rows in sorted(inst.items()):
        arr = np.concatenate(rows)
        put('inst_' + kind, arr); counts[kind] = len(arr)
    log('things:', ', '.join('%s %d' % kv for kv in counts.items()))

    # traffic: who drives on which road, from where, how fast (the page moves them)
    traffic = []
    for ri, (path, h, lake) in enumerate(roads):
        L = float(np.linalg.norm(np.diff(path, axis=0), axis=1).sum() * R)
        for _ in range(int(rng.poisson(max(0.6, L / 1.1)))):
            u = rng.random()
            kind = 'car' if u < 0.58 else 'camperVan' if u < 0.68 else 'bus' if u < 0.76 else 'truck' if u < 0.84 else 'tractor' if u < 0.89 else 'cyclist' if u < 0.93 else 'motorcycle'
            speed = {'car': 0.10, 'camperVan': 0.075, 'bus': 0.07, 'truck': 0.07, 'tractor': 0.03, 'cyclist': 0.025, 'motorcycle': 0.16}[kind] * (0.8 + 0.4 * rng.random())
            traffic.append({'r': ri, 'k': kind, 'u': round(float(rng.random()), 4), 'v': round(float(speed), 4), 'd': 1 if rng.random() < 0.5 else -1,
                            'tint': int(rng.integers(0, 6))})

    meta = {'v': 1, 'group': a.group, 'name': name, 'he': ginfo['he'], 'en': ginfo['en'], 'area': round(area), 'R': round(R, 4), 'n': n,
            'check': [round(float(v), 6) for v in V[len(V) // 3]], 'footprint': round(foot), 'overlap_left': round(worst, 3),
            'layout_iterations': iters, 'water': round(float(F['lake'].mean()), 4), 'mountain': round(float((F['hs'] > F['low'] + 1).mean()), 4),
            'highest': round(float(F['h'].max())), 'sites': labels, 'traffic': traffic, 'landmarks': marks, 'things': counts, 'bin': index}
    with open(os.path.join(OUT, name + '.bin'), 'wb') as fh:
        for b in blobs:
            fh.write(b)
    json.dump(meta, open(os.path.join(OUT, name + '.json'), 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
    log('wrote %s.json %d bytes, %s.bin %d bytes' % (name, os.path.getsize(os.path.join(OUT, name + '.json')), name, os.path.getsize(os.path.join(OUT, name + '.bin'))))


if __name__ == '__main__':
    main()
