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

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import site_reality as sr  # noqa: E402
import shapely  # noqa: E402
import town_mesh as tm  # noqa: E402

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'data-sources', 'openskimap', 'out')
OUT = os.path.join(ROOT, 'data-sources', 'universe', 'planet')

CELL = 0.1          # km, raster of one site
FLANK = 2.2         # km of mountain side kept around the pistes
SLOPE = 550.0       # m per km: how fast a mountain side falls outside the pistes
GAP = 0.6           # km of valley between two sites
CORE = 1.0          # km round the pistes where the ground is the real one; it ends, smoothly, at RIM
RIM = 3.0
GROUND = os.path.join(ROOT, 'data-sources', 'ground')      # tools/fetch_ground.py
MIN_KM = {'fr': 5.0, 'it': 5.0}     # sites with fewer km of pistes are not on the planet (the owner's decision, 2026-12-16)
MIN_KM_ELSE = 1.0
# km: in these groups the land between the parts of a site is real too, where they are less than twice this apart
# (Chamonix is five ski areas along one valley: the valley itself belongs to it)
FILL = {'fr': 4.5, 'it': 4.5, 'caucasus': 4.5, 'at': 3.5}
ISLANDS = {'corse'}                                      # a site that stands in a sea
MAPPED = {'fr'}         # planets arranged like the map of their country (planet_layout.py); the others only keep who is north and east of the middle
WINTER = {'fr'}         # planets where what lies high is deep in winter: frozen lakes, buried streams, white streets, no trees over the tree line
GREEN = {'fr'}          # countries whose easiest pistes are green, not blue
NEEDS_LIFT = {'it'}      # a place whose last lift is gone is not a ski site any more (Monesi, Panarotta, Pian del Frais)

PALE = {'dolomiti', 'drei_zinnen', 'val_di_fiemme', 'kronplatz', 'nevegal', 'plose'}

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

# How a village of France looks, by its mountains: (name, is it here(lat, lon), walls, share of bare wood above the ground
# floor, share of wooden balconies among the plastered houses, roofs, pitch of a roof)
FRENCH = [
    ('corse', lambda la, lo: lo > 8.4, ['#cfc3ad', '#e6d5b3', '#d9bf96', '#b9ad9a', '#ead9c0'], 0.02, 0.05, ['#a5573c', '#8a5a48', '#6b6660'], 0.40),
    ('vosges', lambda la, lo: la > 47.4, ['#f4efe6', '#ffffff', '#efe0c4', '#e9cfae', '#d8c2a8', '#f1d9c2'], 0.12, 0.25, ['#7a3b2c', '#8a4a38', '#5b3a33', '#4a4547'], 0.85),
    ('jura', lambda la, lo: la > 45.9 and lo < 6.2 or la > 46.5, ['#f2ece0', '#ffffff', '#e8dcc4', '#d8d2c4', '#c9b99c'], 0.18, 0.25, ['#7d4434', '#6a5148', '#5b5f63', '#8d969c'], 0.55),
    ('massif central', lambda la, lo: lo < 4.6 and la > 43.6, ['#8b857c', '#9c9488', '#b9ad9a', '#e9e0cf', '#d8cbb4', '#6f6a65'], 0.05, 0.12, ['#4c4f54', '#5b5e62', '#6a4a3e', '#57585a'], 0.70),
    ('pyrenees', lambda la, lo: la < 43.4 and lo < 3.2, ['#cfc8ba', '#e8e0cf', '#b5ab9b', '#f1ece2', '#a69b8b', '#ddcfb4'], 0.10, 0.30, ['#3f444b', '#4a4f56', '#363b42', '#55595e'], 0.85),
    ('southern alps', lambda la, lo: la < 44.95, ['#e9dcc2', '#f0e6d2', '#d9c5a0', '#c9bda8', '#efd9b8', '#b7a98f'], 0.28, 0.45, ['#6d4c3a', '#7b7f84', '#8a5f48', '#5d5046', '#4c4f54'], 0.60),
    ('prealps', lambda la, lo: la < 45.75 and lo < 5.98, ['#e6dcc8', '#d3c6ae', '#f2ece0', '#bfb39d', '#c8a67e'], 0.25, 0.35, ['#6a4a3c', '#5a5f64', '#7b4c3a', '#4c4f54'], 0.65),
    ('savoie', lambda la, lo: True, ['#f0e9dc', '#ffffff', '#e7dcc8', '#cfc4b2', '#bdb2a2', '#f3e6cd', '#d9c9ae'], 0.42, 0.72, ['#6b6d6f', '#55575a', '#7c7b78', '#4e4038', '#5a4a3e'], 0.42)]
# the tower of a village church, by the same mountains (models_france.js)
STEEPLE = {'corse': 'churchSouth', 'vosges': 'churchSlate', 'jura': 'churchComtois', 'massif central': 'churchSlate', 'pyrenees': 'churchSlate',
           'southern alps': 'churchSouth', 'prealps': 'churchSouth', 'savoie': 'churchSavoie'}


# ... and of Italy, with what is over the border of its spaces. Here every house is asked by itself: one space can be half Ladin and half Venetian
ITALIAN = [
    ('zermatt', lambda la, lo: la > 45.965 and 7.5 < lo < 7.95, ['#f4efe4', '#ffffff', '#e9dfcb', '#f0e4cc'], 0.62, 0.85, ['#54565a', '#63666a', '#4b4038', '#5a4a3e'], 0.50),
    ('savoy', lambda la, lo: lo < 6.884 and la > 45.5, ['#f0e9dc', '#ffffff', '#e7dcc8', '#cfc4b2', '#bdb2a2'], 0.42, 0.72, ['#6b6d6f', '#55575a', '#7c7b78', '#4e4038'], 0.42),
    ('etna', lambda la, lo: la < 39.0, ['#e8c9a0', '#e9b98c', '#f0dfc4', '#d99a72', '#4c4846', '#f3e9da'], 0.02, 0.06, ['#b0644a', '#a5573c', '#8f5a48'], 0.32),
    ('southern apennines', lambda la, lo: la < 42.75, ['#e6d3b0', '#d9c2a0', '#efe3cd', '#c9b79a', '#e9c79c', '#f1ece2', '#b9aa94'], 0.04, 0.14, ['#a35e44', '#93543f', '#8a5f4c', '#b0745a'], 0.36),
    ('apennines', lambda la, lo: la < 44.62 and lo > 9.0, ['#d9c8a8', '#e8d6b4', '#b7aa97', '#a69b8a', '#efe4d0', '#e3bd92', '#cfa981'], 0.05, 0.16, ['#8f553f', '#a0644c', '#7c7468', '#6f6a62'], 0.42),
    ('friuli', lambda la, lo: lo > 12.62, ['#f3ecdd', '#ffffff', '#efe0bf', '#e6cfa6', '#d8d0c2', '#f0d9c0'], 0.14, 0.40, ['#8a4c3a', '#7a4234', '#5a4a42', '#6b5a50'], 0.72),
    ('ampezzo', lambda la, lo: lo > 11.97 and la < 46.635 or lo > 11.8 and la < 46.505, ['#f6f1e6', '#ffffff', '#efe5d2', '#f2e2c4', '#e8dac2'], 0.40, 0.74, ['#4d4643', '#5b524c', '#6a5a4c', '#54585c'], 0.44),
    ('south tyrol', lambda la, lo: lo > 10.44 and la > 46.49 or 11.1 < lo < 11.63 and la > 46.33, ['#f7f2e8', '#ffffff', '#f5ead2', '#f0e0c0', '#f3e6cf', '#ece5d8'], 0.20, 0.80, ['#5a4438', '#6d4a3a', '#7c4e3c', '#4d4642', '#58504a'], 0.46),
    ('trentino', lambda la, lo: lo > 10.54 and la > 45.55, ['#f3e8d2', '#f8f3e8', '#ecd6ac', '#e8c99c', '#f1dcc0', '#dcc9a8', '#e9d9c4'], 0.18, 0.62, ['#7d4a38', '#8a5644', '#6a4a3c', '#5a4c44', '#94604a'], 0.46),
    ('livigno', lambda la, lo: la > 46.44 and lo < 10.30, ['#f3ece0', '#ffffff', '#e9dcc6', '#d9ccb6'], 0.52, 0.80, ['#5d5a58', '#6f6c69', '#54483e', '#77777a'], 0.44),
    ('lombardy', lambda la, lo: lo > 8.95 and la > 45.5, ['#efe2c8', '#f6efe2', '#d9ccb6', '#bdb3a4', '#e9c9a0', '#e2d4ba', '#f0dcc0'], 0.16, 0.50, ['#77797b', '#6a6c6e', '#7b5242', '#86614f', '#5c5450'], 0.48),
    ('walser', lambda la, lo: lo > 7.72 and la > 45.6, ['#cfc6b8', '#a79f92', '#efe6d6', '#b8ae9e', '#e2d4bc'], 0.42, 0.66, ['#8b8d8c', '#7a7d7e', '#6c6f70', '#95958f'], 0.46),
    ('aosta', lambda la, lo: la > 45.46, ['#b8ae9e', '#a79f92', '#d8cfc0', '#efe6d6', '#c9bda8', '#97908a'], 0.26, 0.58, ['#85888a', '#74777a', '#93948f', '#666a6c'], 0.44),
    ('piedmont', lambda la, lo: True, ['#e6d6b8', '#d9c3a0', '#bdb09c', '#a89d8c', '#efe4d0', '#e0b98e', '#cdbfa8'], 0.16, 0.42, ['#7f8283', '#6f7274', '#74503f', '#8a6350', '#5f5a56'], 0.50)]
STEEPLE.update({'zermatt': 'churchSlate', 'savoy': 'churchSavoie', 'etna': 'churchApennine', 'southern apennines': 'churchApennine', 'apennines': 'churchApennine', 'friuli': 'churchSavoie',
                'ampezzo': 'churchCampanile', 'south tyrol': 'churchTirol', 'trentino': 'churchCampanile', 'livigno': 'churchCampanile', 'lombardy': 'churchCampanile', 'walser': 'churchSouth',
                'aosta': 'churchSouth', 'piedmont': 'churchSouth'})


# ... and from Turkey over the Caucasus to Iran, with the Levant (the first that fits)
CAUCASIAN = [
    ('levant', lambda la, lo: la < 35.2 and lo < 37, ['#ead9b8', '#dfcda8', '#f1e6cf', '#d3bf98', '#e6d2ae', '#f3ede0'], 0.02, 0.10, ['#8d8880', '#a5a096', '#b0654a', '#9c9488'], 0.10),
    ('iran', lambda la, lo: lo > 48.6 and la < 39, ['#e3d3b2', '#d8c19a', '#efe6d3', '#c79d78', '#b98a66', '#dcd6ca'], 0.03, 0.12, ['#8f9296', '#7c5a48', '#a3a6a8', '#6f7f8a'], 0.16),
    ('armenia', lambda la, lo: 43.4 < lo < 46.6 and 38.7 < la < 41.2, ['#d6a98c', '#c48f74', '#e6cdb4', '#e9dfcf', '#b8a598', '#d9b79c'], 0.04, 0.16, ['#8a5040', '#9a9da0', '#6f7478', '#a5604a'], 0.34),
    ('azerbaijan', lambda la, lo: lo > 46.6 and la < 42, ['#e8dcc2', '#dccba8', '#f2ece0', '#cdb894', '#e4cfae'], 0.06, 0.22, ['#7c3f33', '#8d929a', '#5a6d5f', '#a04f3e'], 0.40),
    ('sochi', lambda la, lo: lo < 41 and la > 43.3, ['#efe4cf', '#f6f1e6', '#e3cfa8', '#d9b88c', '#ead6b8', '#c9a580'], 0.14, 0.46, ['#7a3b30', '#4f5a52', '#5a5e64', '#8a4a3a', '#6d4434'], 0.62),
    ('north caucasus', lambda la, lo: la > 43.12, ['#e6dac2', '#c98f6c', '#f1ebde', '#d8c4a2', '#b98262', '#e9e2d4'], 0.20, 0.34, ['#7a2f2a', '#3f6a52', '#8d939a', '#3f5f88', '#8a5540'], 0.52),
    ('georgia', lambda la, lo: lo > 41.5 and la > 41.1, ['#e4d6bd', '#cdbb9c', '#f0e7d6', '#b5a58c', '#d9bd98', '#c48d6e'], 0.12, 0.40, ['#8a3f34', '#7c6a5a', '#8d9298', '#9c5b43', '#5f6a66'], 0.46),
    ('troodos', lambda la, lo: lo > 32 and la < 35.5, ['#d8c6a4', '#b9a98e', '#efe4cf', '#c8b390'], 0.10, 0.22, ['#a5573f', '#96503b', '#b06a50'], 0.50),
    ('turkey', lambda la, lo: True, ['#f0e2c4', '#f4ecdc', '#e8c79c', '#e3b48c', '#efd9b4', '#dcd3c2', '#e9cfae'], 0.07, 0.30, ['#a8553f', '#9a4a36', '#b0654c', '#8f9498', '#7e4636'], 0.44)]
STEEPLE.update({'levant': 'churchSouth', 'iran': 'mosque', 'armenia': 'churchArmenian', 'azerbaijan': 'mosque', 'sochi': 'churchRussian', 'north caucasus': 'churchRussian', 'georgia': 'churchGeorgian',
                'troodos': 'churchApennine', 'turkey': 'mosque'})
TOWERS = {'churchTirol': 0.034, 'churchCampanile': 0.030, 'mosque': 0.029, 'churchGeorgian': 0.0195, 'churchArmenian': 0.0195, 'churchRussian': 0.0205}     # km, at 109 m2 of floor (the rest 0.0217)


def look_of(s, x=0.0, y=0.0):
    """How a house at (x, y) km of a site looks: the row of its mountains, None where that is not known (Austria has its own way)."""
    if not s.real.fine:
        return None
    if s.group in ('it', 'caucasus'):
        la, lo = s.lat0 + y / 111.2, s.lon0 + x / (math.cos(math.radians(s.lat0)) * 111.32)
        return next(q for q in (ITALIAN if s.group == 'it' else CAUCASIAN) if q[1](la, lo))
    return next(q for q in FRENCH if q[1](s.lat0, s.lon0))


def steeple(s, b, tags=None):
    """(model, size in km) of a house of prayer of the map: (x, y, square metres...)."""
    look, m2 = look_of(s, b[0], b[1]), b[2]
    if not look:
        return 'churchSpire', 0.052
    faith = (tags or {}).get('religion')
    model = 'mosque' if faith == 'muslim' else 'churchSouth' if faith == 'christian' and STEEPLE[look[0]] == 'mosque' else STEEPLE[look[0]]
    return model, TOWERS.get(model, 0.0217) * min(1.9, max(1.0, math.sqrt(m2 / (240.0 if model == 'mosque' else 109.0))))


STONE = ['#a79f92', '#b8ae9e', '#978f84', '#c4b9a6', '#8d877e']
CONCRETE = ['#d9d6ce', '#c9c6be', '#e7e3da', '#bdbab3', '#dcd0bd']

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
        if group not in r['groups'] or r['km'] < MIN_KM.get(group, MIN_KM_ELSE) or r['id'] not in sf or (group in NEEDS_LIFT and not r['lifts']):
            continue
        s = Site()
        s.id, s.title, s.he, s.km, s.lifts, s.dest = r['id'], r['title'], r.get('he') or '', r['km'], r['lifts'], r.get('dest')
        s.area0 = r['areas'][0] if r['areas'] else ''
        s.parts = r.get('parts') or []
        s.group = group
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
            ends = ((round(float(p[0, 0]), 5), round(float(p[0, 1]), 5)), (round(float(p[-1, 0]), 5), round(float(p[-1, 1]), 5)))
            s.lines.append((cls, bool(f[8] & 1), xy, z, f[7] if f[0] == 'l' else 'novice' if f[7] == 'novice' and cls == 0 and group in GREEN else '', ends))
        s.lines = skied(s.lines)
        s.real = sr.Reality(s) if sr.known(s.id, s.parts) else None
        for k, colour in s.real.recolour(s.lines) if s.real else []:
            s.lines[k] = ({'green': 0, 'blue': 0, 'red': 1, 'black': 2}[colour],) + s.lines[k][1:4] + ('novice' if colour == 'green' and group in GREEN else '', s.lines[k][5])
        s.land = land_of(s, FILL[group]) if group in FILL else None
        out.append(s)
    return ginfo, dest_title, out


def skied(lines):
    """The lines without those nobody skis: a tour (the Sellaronda, the Gebirgsjaeger) is drawn on the map as one
    ungraded line from valley to valley, along the cables of its lifts and on top of its pistes."""
    geo = [shapely.LineString(q[2]) if len(q[2]) > 1 and np.ptp(q[2], axis=0).max() > 0 else None for q in lines]
    over = shapely.union_all([g.buffer(0.045) for g, q in zip(geo, lines) if g is not None and q[0] == 4] or [shapely.Point(0, 0)])
    on = shapely.union_all([g.buffer(0.03) for g, q in zip(geo, lines) if g is not None and q[0] < 3 and not q[1]] or [shapely.Point(0, 0)])
    out = []
    for g, q in zip(geo, lines):
        if g is not None and q[0] in (3, 5) and not q[1] and g.length > 0.25 and max(g.intersection(over).length, g.intersection(on).length) > 0.85 * g.length:
            continue
        out.append(q)
    return out


def guessed_pylons(arc, ground, high, step, tram):
    """Where the map knows no pylons of a lift: (their places on the line, the height of the cable along it, m). The cable is
    as tight as a string laid over the ground; a pylon is as high as one is built, and over a gorge there is none."""
    y = ground + high
    hull = [0]
    for j in range(1, len(arc)):
        while len(hull) > 1 and (y[hull[-1]] - y[hull[-2]]) * (arc[j] - arc[hull[-2]]) <= (y[j] - y[hull[-2]]) * (arc[hull[-1]] - arc[hull[-2]]):
            hull.pop()
        hull.append(j)
    rope = np.interp(arc, arc[hull], y[hull])
    if tram:                                             # (an aerial tramway has very few towers: where its rope would touch the mountain)
        q = []
        for j in hull[1:-1]:
            if arc[j] > 0.15 and arc[-1] - arc[j] > 0.15 and (not q or arc[j] - arc[q[-1]] > 0.4):
                q.append(j)
    else:
        k = max(1, int(round(step / max(1e-6, arc[-1] / (len(arc) - 1)))))
        every = list(range(k, len(arc) - k // 2, k))
        q = [j for j in every if rope[j] - ground[j] < 90.0]
        if 2 * len(q) < len(every):                      # (a hollow slope from end to end: the lift goes down into it)
            q = every
    top = [y[0]] + [ground[j] + min(rope[j] - ground[j], max(high, 38.0)) for j in q] + [y[-1]]
    if tram:
        top = [rope[0]] + [rope[j] for j in q] + [rope[-1]]
    return q, np.maximum(np.interp(arc, arc[[0] + q + [len(arc) - 1]], top), ground + 0.35 * high)


def heart(s):
    """Where most of the skiing of a site is: (x, y, km around it that hold four fifths of the pistes of that mountain). The
    middle of the circle round a space of several mountains is often a field between them."""
    P = [densify(q[2], q[3], 0.1)[0] for q in s.lines if q[0] != 4]
    P = np.concatenate(P or [densify(q[2], q[3], 0.1)[0] for q in s.lines])
    Q = P[::max(1, len(P) // 1500)]
    near = np.array([np.exp(-((Q - q) ** 2).sum(1) / 2.5 ** 2).sum() for q in Q])
    m = Q[int(np.argmax(near))]                          # (the thick of it, always on a piste)
    d = np.hypot(*(P - m).T)
    return float(m[0]), float(m[1]), float(np.quantile(d[d < 8.0], 0.8))


def land_of(s, gap):
    """The land a site covers with the valleys between its parts: its pistes, lifts and towns with every gap
    narrower than 2 x gap closed, and a strip of land from each part to the next one where they are further apart
    (a shapely area in the plane of the site, km)."""
    lines = [shapely.LineString(ln[2]) for ln in s.lines if len(ln[2]) > 1 and np.ptp(ln[2], axis=0).max() > 0]
    towns = [shapely.Point(x, y).buffer(r) for x, y, r in (s.real.towns() if s.real else [])]
    a = shapely.union_all([q.simplify(0.02).buffer(gap, quad_segs=6) for q in lines + towns]).buffer(-gap + 0.05, quad_segs=6)
    parts = [shapely.Polygon(q.exterior) for q in shapely.get_parts(a)]
    strips = []
    joined, rest = parts[:1], parts[1:]
    while rest:
        d, i, j = min((p.distance(q), i, j) for i, p in enumerate(joined) for j, q in enumerate(rest))
        strips.append(shapely.shortest_line(joined[i], rest[j]).buffer(1.6))
        joined.append(rest.pop(j))
    return shapely.union_all(parts + strips)


def land_mask(land, x0, y0, nx, ny, cell):
    """Raster of land_of(): True on the cells whose middle it covers."""
    yy, xx = np.mgrid[0:ny, 0:nx]
    shapely.prepare(land)
    return shapely.contains_xy(land, x0 + xx * cell, y0 + yy * cell)


def densify(xy, z, step):
    seg = np.hypot(np.diff(xy[:, 0]), np.diff(xy[:, 1]))
    L = np.concatenate([[0.0], np.cumsum(seg)])
    if L[-1] <= 0:
        return xy[:1], z[:1]
    t = np.linspace(0.0, L[-1], max(2, int(L[-1] / step) + 2))
    ok = z > -9000
    zz = np.interp(t, L[ok], z[ok]) if ok.sum() >= 1 else np.full(len(t), -9999.0)
    return np.stack([np.interp(t, L, xy[:, 0]), np.interp(t, L, xy[:, 1])], axis=1), zz


def flowing(xy, sigma=0.022, step=0.008):
    """A piste as it is skied: the corners of the drawn line become turns (km; the ends stay where they are)."""
    p, _ = densify(xy, np.full(len(xy), -9999.0), step)
    n = len(p)
    if n < 8:
        return p
    d = np.hypot(*(p[1] - p[0]))
    k = int(max(1, min(round(sigma / d), n // 4)))
    x = np.arange(-3 * k, 3 * k + 1); w = np.exp(-0.5 * (x / k) ** 2); w /= w.sum()
    # (mirrored through its ends, so that they do not move)
    a = 2 * p[0] - p[1:3 * k + 1][::-1]; b = 2 * p[-1] - p[-3 * k - 1:-1][::-1]
    q = np.concatenate([a, p, b]) if len(a) == 3 * k and len(b) == 3 * k else np.pad(p, ((3 * k, 3 * k), (0, 0)), mode='edge')
    return np.stack([np.convolve(q[:, c], w, 'valid') for c in (0, 1)], axis=1)


def tree_line(s):
    """Metres above the sea where the last wood ends on the mountains of this site (the satellite takes shadows and dark rock for trees)."""
    return 2200.0 if s.lat0 > 45.15 else 2400.0


def treeless(s, x, y):
    """Where somebody looked and there is not one tree ("no_trees" of the hand file: lat, lon, km): 0 inside, 1 outside."""
    k = np.ones(np.shape(x))
    for q in (s.real.hand.get('no_trees') or []) if s.real else []:
        a, b = s.real.xy(q['lon'], q['lat'])
        k = np.minimum(k, smooth01((np.hypot(x - a, y - b) - q['km']) / 0.3))
    return k


def smooth01(x):
    x = np.clip(x, 0.0, 1.0)
    return x * x * (3.0 - 2.0 * x)


def raised(s, H):
    """The summits at their own height again: a satellite that measures every 30 m loses the top of a needle (148 m of the
    Matterhorn, 250 m of the Tre Cime), and the cells of the site lose some more."""
    if not s.real:
        return H
    up = np.zeros_like(H)
    k = int(math.ceil(0.35 / CELL))
    for x, y, el, famous in s.real.peaks():
        ix, iy = int(round((x - s.x0) / CELL)), int(round((y - s.y0) / CELL))
        if not (k <= ix < H.shape[1] - k and k <= iy < H.shape[0] - k):
            continue
        box = (slice(iy - k, iy + k + 1), slice(ix - k, ix + k + 1))
        miss = el - H[iy, ix]
        # (a summit that is lower than what stands right beside it, or much too high, is drawn in the wrong place)
        if miss < 4 or miss > (330 if famous else 90) or H[box].max() > el + 12:
            continue
        yy, xx = np.mgrid[-k:k + 1, -k:k + 1] * CELL
        up[box] = np.maximum(up[box], miss * np.exp(-0.5 * (xx ** 2 + yy ** 2) / 0.085 ** 2))
    return H + up


def real_ground(s, nx, ny, d):
    """The ground of the site as satellites measured it: s.H (metres above the valley), and the shares of
    forest, rock, ice, water and cliff in every cell. False when it was not fetched."""
    path = os.path.join(GROUND, s.id + '.npz')
    if not os.path.exists(path):
        return False
    g = np.load(path)
    step = float(g['step']); gx0, gy0 = float(g['x0']), float(g['y0'])
    h = g['h'].astype(np.float64); cover = g['cover']
    gy, gx = np.gradient(h, step * 1000.0)
    k = CELL / step
    Y, X = np.mgrid[0:ny, 0:nx]
    at = [(s.y0 + Y * CELL - gy0) / step, (s.x0 + X * CELL - gx0) / step]

    def cells(a, blur=0.5):
        # (the mean over the cell, so that nothing between two samples is lost)
        return ndimage.map_coordinates(ndimage.gaussian_filter(a.astype(np.float64), k * blur), at, order=1, mode='nearest')
    H = raised(s, cells(h, 0.35))
    s.zmin = float(np.percentile(H[d < 0.9], 0.5)) - 6.0          # the floor of the valley is the zero of the site
    s.zmax = float(H[d < 0.3].max())
    s.H = np.maximum(0.0, H - s.zmin)
    s.Forest = cells(g['tree'] / 255.0)
    s.Bare = cells(g['bare'] / 255.0)
    s.Ice = cells(cover == 70)
    s.Wat = cells(cover == 80, 0.4)
    s.Frozen = None
    if s.group in WINTER:
        s.Forest *= 1.0 - smooth01((H - tree_line(s)) / 80.0)
        s.Forest *= treeless(s, s.x0 + X * CELL, s.y0 + Y * CELL)
        hard = smooth01((H - 1250.0) / 150.0)                     # (up there a lake is a white plain from December to May)
        s.Frozen = s.Wat * hard; s.Wat = s.Wat * (1.0 - hard)
    steep = (np.hypot(gx, gy) > 0.8).astype(np.float64)           # steeper than 39 degrees
    if s.real:
        # and the cliffs somebody drew on the map
        from PIL import Image, ImageDraw
        im = Image.new('L', (h.shape[1], h.shape[0]), 0); dr = ImageDraw.Draw(im)
        for q in s.real.lines(lambda t: t.get('natural') == 'cliff'):
            dr.line([((x - gx0) / step, (y - gy0) / step) for x, y in q], fill=255, width=2)
        steep = np.maximum(steep, np.asarray(im) / 255.0 * (np.hypot(gx, gy) > 0.45))
    s.Cliff = cells(steep)
    return True


def build_raster(s):
    pts, zs, run = [], [], []
    for cls, poly, xy, z, _typ, _ends in s.lines:
        p, zz = densify(xy, z, CELL * 0.5)
        pts.append(p); zs.append(zz); run.append(np.full(len(p), cls != 4))
    P = np.concatenate(pts); Z = np.concatenate(zs); isrun = np.concatenate(run)
    # the towns down the valley that belong to a real resort (x, y, radius): no lift reaches them
    s.towns = s.real.towns() if s.real else []
    lo = np.min([P.min(0) - RIM] + [(x - r - RIM, y - r - RIM) for x, y, r in s.towns], axis=0)
    hi = np.max([P.max(0) + RIM] + [(x + r + RIM, y + r + RIM) for x, y, r in s.towns], axis=0)
    # the grid grows by whole cells: the arrangement of the globe is sensitive to the last digit of the discs
    gx, gy = P[:, 0].min() - FLANK, P[:, 1].min() - FLANK
    mx, my = int(math.ceil((gx - lo[0]) / CELL)), int(math.ceil((gy - lo[1]) / CELL))
    s.x0, s.y0 = gx - mx * CELL, gy - my * CELL
    nx = int((hi[0] - s.x0) / CELL) + 2
    ny = int((hi[1] - s.y0) / CELL) + 2
    ix = ((P[:, 0] - gx) / CELL).astype(int) + mx; iy = ((P[:, 1] - gy) / CELL).astype(int) + my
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
    s.Dp = (ndimage.distance_transform_edt(~runs) * CELL) if runs.any() else np.full((ny, nx), 9.0)
    yy, xx = np.mgrid[0:ny, 0:nx]
    near = d.copy()
    for x, y, r in s.towns:                 # (a town counts as a piste: the valley it lies in is real too)
        near = np.minimum(near, np.maximum(0.0, np.hypot(s.x0 + xx * CELL - x, s.y0 + yy * CELL - y) - r + 0.4))
    body = present
    if s.land is not None:
        inside = land_mask(s.land, s.x0, s.y0, nx, ny, CELL)
        near = np.minimum(near, ndimage.distance_transform_edt(~(inside | present)) * CELL)
        body = inside | present
    s.ground = real_ground(s, nx, ny, near)
    s.snow_all = 0.0
    if s.ground:
        s.W = smooth01((RIM - 0.1 - near) / (RIM - 0.1 - CORE))
        s.snow_all = 1.0
        H = np.where(d < 0.25, s.H, 0.0)     # (the top of the resort, not of a wall behind it)
    else:
        H = np.maximum(0.0, filled - SLOPE * np.maximum(0.0, d - 0.15))
        H = ndimage.gaussian_filter(H, 1.3)
        H[d > FLANK - 0.2] = 0.0
        s.H = H
        s.W = smooth01(H / 60.0)
        s.Forest = s.Bare = s.Ice = s.Wat = s.Cliff = s.Frozen = None
        if s.real:
            s.Forest, nf = s.real.forest_mask(s.x0, s.y0, nx, ny, CELL)
            s.Forest = ndimage.gaussian_filter(s.Forest, 0.8)
            log('%s: %d forest polygons, %.0f%% of the site wooded' % (s.real.key, nf, 100 * s.Forest.mean()))
    if s.real and s.real.hand.get('snow_all') is not None:
        s.snow_all = 1.0 if s.real.hand['snow_all'] else 0.0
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
    cy, cx = np.nonzero(body)
    Q = np.stack([gx + (cx - mx) * CELL, gy + (cy - my) * CELL], axis=1)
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
    s.discs += s.towns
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
def unjam(sites, c, R):
    """A small site that was pushed into a bay of a big one cannot get out again: it is lifted out and set down on the nearest
    free land of the globe."""
    n = 6000
    k = np.arange(n) + 0.5                               # (points spread evenly over the sphere)
    z = 1 - 2 * k / n; a = math.pi * (1 + math.sqrt(5)) * k
    spots = np.stack([np.sqrt(1 - z * z) * np.cos(a), np.sqrt(1 - z * z) * np.sin(a), z], axis=1)
    D = [np.array(s.discs, float) for s in sites]

    def body(i, at):
        e, nn = frames(at)
        return np.stack([exp_map(at, e, nn, np.full(len(at), x), np.full(len(at), y), R) for x, y, _ in D[i]], axis=1)
    for _ in range(12):
        U = [body(i, c[i][None])[0] for i in range(len(sites))]

        def over(P, r, skip):
            return max((float((r[:, None] + D[j][None, :, 2] - R * np.arccos(np.clip(P @ U[j].T, -1, 1))).max()), j) for j in range(len(sites)) if j != skip)
        worst, j, i = max(over(U[i], D[i][:, 2], i) + (i,) for i in range(len(sites)))
        if worst < 0.3:
            break
        i, j = sorted((i, j), key=lambda q: sites[q].foot)
        near = np.argsort(-(spots @ c[i]), kind='stable')
        P = body(i, spots[near])
        new = next((q for q in range(n) if over(P[q], D[i][:, 2], i)[0] < -0.2), None)
        if new is None:
            log('unjam: no free land for %s' % sites[i].title)
            break
        log('unjam: %s stood %.1f km inside %s, moved %.0f km' % (sites[i].title, worst, sites[j].title, R * math.acos(float(np.clip(spots[near[new]] @ c[i], -1, 1)))))
        c = c.copy()
        c[i] = spots[near[new]]
    return c


class Planet:
    def __init__(self, sites, c, R, seed):
        self.sites, self.c, self.R, self.seed = sites, c, R, seed
        self.e, self.n = frames(c)
        self.thr = None

    def site_fields(self, P):
        """What the sites say about the points P (K,3): w = how much of the ground there is real (0..1), h = its
        height (m), idx = whose it is, dp = distance to a piste (km), clear = to the nearest body (km, negative
        inside), and the cover: fr forest (-1 not known), bare, ice, wat, cliff, sa snow on everything."""
        K = len(P)
        o = dict(idx=np.full(K, -1), dp=np.full(K, 9.0), clear=np.full(K, 9.0), w=np.zeros(K), fr=np.full(K, -1.0), sa=np.zeros(K),
                 h=np.zeros(K), bare=np.zeros(K), ice=np.zeros(K), wat=np.zeros(K), cliff=np.zeros(K), frozen=np.zeros(K))
        tot = np.zeros(K); wood_k = np.zeros(K); wood_s = np.zeros(K)
        edge = fbm(P * self.R / 0.9, self.seed + 64, 3)       # (the snow of a site ends in tongues, not in a circle)
        for i, s in enumerate(self.sites):
            reach = s.reach + RIM + 0.5
            m = P @ self.c[i] > math.cos(min(math.pi, reach / self.R))
            if not m.any():
                continue
            mi = np.nonzero(m)[0]
            x, y = log_map(self.c[i], self.e[i], self.n[i], P[mi], self.R)
            dd = sample(s.Dp, s, x, y, 9.0)
            cl = np.min(np.stack([np.hypot(x - dx, y - dy) - r for dx, dy, r in s.discs]), axis=0)
            o['dp'][mi] = np.minimum(o['dp'][mi], dd)
            o['clear'][mi] = np.minimum(o['clear'][mi], cl)
            w = sample(s.W, s, x, y, 0.0)
            on = w > 0
            mi, x, y, cl, w, dd = mi[on], x[on], y[on], cl[on], w[on], dd[on]
            if not len(mi):
                continue
            more = w > o['w'][mi]
            o['idx'][mi[more]] = i
            o['w'][mi] = np.maximum(o['w'][mi], w)
            hh = sample(s.H, s, x, y, 0.0)
            if not s.ground:
                # away from the pistes a mountain is not a dome: ridges stand out and gullies cut in
                rid = 1.0 - np.abs(2.0 * fbm(P[mi] * self.R / 1.25, self.seed + 91, 3) - 1.0)
                hh = hh * (1.0 + np.clip((dd - 0.2) / 0.45, 0, 1) * (0.62 * rid - 0.3))
            # where two sites meet, each counts the more the nearer its pistes are
            k = w ** 3 / (1.01 - w) * np.exp(-np.clip(cl, -4.0, 4.0) / 0.4)      # (and inside the body of one of them its own ground wins: no mountain over the neighbour's village)
            tot[mi] += k
            o['h'][mi] += k * hh
            for key, grid in (('bare', s.Bare), ('ice', s.Ice), ('wat', s.Wat), ('cliff', s.Cliff), ('frozen', s.Frozen)):
                if grid is not None:
                    o[key][mi] += k * sample(grid, s, x, y, 0.0)
            if s.Forest is not None:
                # (as the rest: the wood of a neighbour does not grow over the bald top of this one)
                known = w > 0.25
                wood_k[mi[known]] += k[known]
                wood_s[mi[known]] += k[known] * sample(s.Forest, s, x[known], y[known], 0.0)
            o['sa'][mi] = np.maximum(o['sa'][mi], s.snow_all * smooth01((w + 0.9 * (edge[mi] - 0.5) - 0.3) / 0.3) if s.ground else s.snow_all * np.clip((1.1 - cl) / 0.5, 0, 1))
        for key in ('h', 'bare', 'ice', 'wat', 'cliff', 'frozen'):
            o[key] /= np.maximum(tot, 1e-12)
        o['fr'] = np.where(wood_k > 0, wood_s / np.maximum(wood_k, 1e-12), o['fr'])
        return o

    def fields(self, P):
        o = self.site_fields(P)
        hs, w, clear = o['h'], o['w'], o['clear']
        q = P * self.R
        lake_n = fbm(q / 4.2, self.seed + 11, 3)
        for i, s in enumerate(self.sites):
            if sr.KEYS.get(s.id) in ISLANDS:             # (its sea: most of the water of this planet lies round it)
                d = np.arccos(np.clip(P @ self.c[i], -1, 1)) * self.R
                lake_n = lake_n - 0.2 * np.clip((s.reach + 9.0 - d) / 7.0, 0, 1)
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
        low = (12.0 + 420.0 * np.clip(hill - 0.3, 0, 1) ** 1.5 * 1.7) * (shore * shore * (3 - 2 * shore))
        low = np.where(ws < 0, 0.0, low)
        # a real lake of a real site
        ws = np.where(w > 0.5, np.minimum(ws, (0.5 - o['wat']) * 0.12), ws)
        lake = ws < 0
        h = low * (1.0 - w) + hs * w
        depth = np.clip((self.thr - lake_n) / 0.035, 0, 1)
        return dict(h=h, hs=np.where(w > 0.3, hs, 0.0), on=w > 0.3, w=w, low=low, idx=o['idx'], dp=o['dp'], clear=clear, lake=lake, shore=shore, forest=forest,
                    flower=flower, lake_n=lake_n, depth=depth, ws=ws, forest_real=o['fr'], snow_all=o['sa'], bare=o['bare'], ice=o['ice'], cliff=o['cliff'], frozen=o['frozen'])


def colours(F, sites):
    K = len(F['h'])
    top = np.array([s.top for s in sites] + [1.0])[F['idx']]
    on_site = F['on']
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
    # wooded up to a made-up tree line - or, where the real mountain is known, where its forest really is
    wooded = np.where(F['forest_real'] >= 0, np.clip((F['forest_real'] - 0.2) / 0.47, 0, 1), 1 - np.clip(t[:, 0] * 2.2, 0, 1))[:, None]
    side = wood * wooded + alp * (1 - wooded)
    side = side * (1 - np.clip((t - 0.55) * 2.5, 0, 1)) + rock * np.clip((t - 0.55) * 2.5, 0, 1)
    # snow is not painted here: the phone draws its ragged edge from this field (snow above one half)
    sn = np.maximum(np.clip(1.0 - (F['dp'] - 0.1) / 0.5, 0, 1), np.clip((rel - 0.2) / 0.5, 0, 1) * (F['hs'] > 250))
    sn = np.where(on_site & ~F['lake'] & ~np.array([s.ground for s in sites] + [False])[F['idx']], sn, 0.0)
    # a real resort in winter is white all over: the valley, the meadows, the village. Only its forest stays dark
    grown = np.clip((F['w'] - 0.35) / 0.15, 0, 1)                         # (further out nobody plants its trees: no floor of a wood there either)
    woods = grown * np.clip((F['forest_real'] - 0.2) / 0.47, 0, 1)        # (a few trees between the houses are not a forest)
    sn = np.where(~F['lake'], np.maximum(sn, 0.95 * F['snow_all'] * (1.0 - 0.25 * woods) * (1.0 - 0.45 * np.clip(F['cliff'] * 1.3, 0, 1))), sn)
    # the real cover: rock, and the ice of the glaciers; a cliff is rock whatever grows on it
    ground = np.array([s.ground for s in sites] + [False])[F['idx']]
    stone = np.clip(np.maximum(F['bare'] * 1.2, F['cliff'] * 1.6), 0, 1)[:, None]
    # (what shows through thin snow is dead grass and dark spruce, not a summer meadow)
    winter = (F['snow_all'] > 0.3)[:, None]
    wooded = np.where(winter, wooded * grown[:, None], wooded)
    real = np.where(winter, np.array([48, 78, 58.0]), wood) * wooded + np.where(winter, np.array([196, 194, 182.0]), alp) * (1 - wooded)
    real = real * (1 - stone) + rock * stone
    real = real * (1 - F['ice'][:, None]) + np.array([206, 226, 240.0]) * F['ice'][:, None]
    # a frozen lake: blue ice where the wind swept the snow away
    ice = np.clip(F['frozen'] * 1.6 - 0.3, 0, 1)
    real = real * (1 - ice[:, None]) + np.array([178, 208, 228.0]) * ice[:, None]
    sn = np.where(ice > 0, np.minimum(sn, 0.95 - 0.40 * ice), sn)
    side = np.where(ground[:, None], real, side)
    mix = np.clip((F['w'] - 0.15) / 0.3, 0, 1)[:, None]
    col = np.where(on_site[:, None] | ground[:, None], side * mix + col * (1 - mix), col)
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
    hs = np.maximum(F['hs'][a], F['hs'][b])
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


def own_clear(s, x, y):
    """How far outside the body of the site itself a point of its plane lies, km (negative inside)."""
    d = np.array(s.discs)
    return np.min(np.hypot(x[:, None] - d[None, :, 0], y[:, None] - d[None, :, 1]) - d[None, :, 2], axis=1)


def make_room(pl):
    """A site may look any way on an imaginary globe: a real resort is turned, as little as possible,
    until its towns and its pistes are clear of the neighbours."""
    for i, s in enumerate(pl.sites):
        if not s.towns:
            continue
        d = np.array(s.discs)
        near = [j for j, o in enumerate(pl.sites) if j != i and
                pl.R * math.acos(max(-1.0, min(1.0, float(pl.c[i] @ pl.c[j])))) < s.reach + o.reach + 3.0]
        e0, n0 = pl.e[i].copy(), pl.n[i].copy()

        def room(deg):
            a = math.radians(deg)
            e, n = e0 * math.cos(a) + n0 * math.sin(a), n0 * math.cos(a) - e0 * math.sin(a)
            U = exp_map(pl.c[i], e, n, d[:, 0], d[:, 1], pl.R)
            best = (9.0, '')
            for j in near:
                x, y = log_map(pl.c[j], pl.e[j], pl.n[j], U, pl.R)
                best = min(best, (float((own_clear(pl.sites[j], x, y) - d[:, 2]).min()), pl.sites[j].title))
            return best, e, n
        # half a kilometre of room is enough; after that the smaller turn wins
        turn = max(range(-180, 180, 3), key=lambda g: (min(0.5, room(g)[0][0]), -abs(g)))
        before, after = room(0)[0], room(turn)
        pl.e[i], pl.n[i] = after[1], after[2]
        log('%s: turned %d degrees, room to the neighbours %.2f -> %.2f km (%s)' % (s.real.key, turn, before[0], after[0][0], after[0][1]))


def mine(pl, i, x, y):
    """Which points of the plane of site i are its own and not nearer to the body of a neighbour."""
    s = pl.sites[i]
    own = own_clear(s, x, y)
    ok = np.ones(len(x), bool)
    if s.id in sr.REAL:
        return ok                                       # (a place looked after by hand keeps all its land)
    U = None
    for j, o in enumerate(pl.sites):
        if j == i or pl.R * math.acos(max(-1.0, min(1.0, float(pl.c[i] @ pl.c[j])))) > s.reach + o.reach + 2 * RIM:
            continue
        if U is None:
            U = exp_map(pl.c[i], pl.e[i], pl.n[i], x, y, pl.R)
        a, b = log_map(pl.c[j], pl.e[j], pl.n[j], U, pl.R)
        ok &= own <= own_clear(o, a, b) - (1.0 if o.id in sr.REAL else 0.0)
    return ok


def drape(pl, surf, i, lines, tags, step, out):
    """Many lines of the plane of a site at once: (tag, points, directions, usable, height) of each."""
    if not lines:
        return
    P = [densify(g, np.full(len(g), -9999.0), step)[0] for g in lines]
    A = np.concatenate(P)
    U = exp_map(pl.c[i], pl.e[i], pl.n[i], A[:, 0], A[:, 1], pl.R)
    U /= np.linalg.norm(U, axis=1)[:, None]
    ok = own_clear(pl.sites[i], A[:, 0], A[:, 1]) < out
    ok[ok] &= mine(pl, i, A[ok, 0], A[ok, 1])
    ok[ok] &= ~pl.fields(U[ok])['lake']
    h = np.zeros(len(A)); h[ok] = surf.height(U[ok])
    at = 0
    for p, t in zip(P, tags):
        q = slice(at, at + len(p)); at += len(p)
        yield t, p, U[q], ok[q], h[q]


def parts_of(pl, surf, i, s):
    """The ski areas inside a space, to look for and to fly to: [name, Hebrew, x, y, z, height km, width of the view km, other names].
    Those written down by hand (tools/reality, "parts") first, then the sites the space was merged from."""
    out, at = [], []
    hand = (s.real.hand.get('parts') or []) if s.real else []
    for k, q in enumerate(hand + [q for q in s.parts if q['title']]):
        nm, he, also = q.get('name') or q['title'], q.get('he') or '', list(q.get('also') or [])
        x = (q['lon'] - s.lon0) * math.cos(math.radians(s.lat0)) * 111.32; y = (q['lat'] - s.lat0) * 111.2
        # (the same area in both lists - the same name, or nearly the same place: one row, with all of its names)
        same = next((o for o, (a, b) in zip(out, at) if nm == o[0] or (he and he == o[1]) or (k >= len(hand) and math.hypot(x - a, y - b) < 1.2)), None)
        if same is not None:
            same[7] += [w for w in [nm, he] + also if w and w not in same[7] and w != same[0] and w != same[1]]
            continue
        u = exp_map(pl.c[i][None, :], pl.e[i][None, :], pl.n[i][None, :], np.array([x]), np.array([y]), pl.R); u /= np.linalg.norm(u, axis=1)[:, None]
        out.append([nm, he] + [round(float(v), 5) for v in u[0]] + [round(float(surf.height(u)[0]) / 1000.0, 4), q['km'], also])
        at.append((x, y))
    return out if len(out) > 1 else []


def runs_of(ok, least):
    """(first, end) of every run of True at least this long."""
    out = []
    a = None
    for k, v in enumerate(list(ok) + [False]):
        if v and a is None:
            a = k
        elif not v and a is not None:
            if k - a >= least:
                out.append((a, k))
            a = None
    return out


# --------------------------------------------------------------------------------------------- main
def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('group')
    ap.add_argument('--area', type=float, default=0.0, help='surface of the planet, km2 (0 = 3 x footprint, 10,000..25,000)')
    ap.add_argument('--name', default='')
    ap.add_argument('--only', default='', help='keys of tools/reality/keys.json: a quick trial planet with these sites alone, each in its place')
    a = ap.parse_args()
    sys.stdout.reconfigure(encoding='utf-8')
    os.makedirs(OUT, exist_ok=True)
    name = a.name or a.group
    seed = zlib.crc32(a.group.encode()) & 0xFFFF
    rng = np.random.default_rng(seed)

    ginfo, dest_title, sites = load_sites(a.group)
    if a.only:
        sites = [s for s in sites if sr.KEYS.get(s.id) in a.only.split(',')]
    for s in sites:
        build_raster(s)
    foot = sum(s.foot for s in sites)
    area = a.area or min(25000.0, max(4000.0, 3.0 * foot))
    R = math.sqrt(area / (4 * math.pi))
    log('%s: %d sites, footprint %.0f km2 (discs), planet %.0f km2, radius %.1f km, fill %.0f%%' % (a.group, len(sites), foot, area, R, 100 * foot / area))
    # the sites are arranged by their pistes alone; the towns of a real resort are laid down the valley
    # afterwards, so that adding a village does not move the rest of the globe
    mapped = a.group in MAPPED
    whole = [(s, s.discs, s.reach, s.foot) for s in sites if s.towns and not mapped]
    for s, discs, _, _ in whole:
        s.discs = discs[:len(discs) - len(s.towns)]
        s.reach = max(math.hypot(x, y) + r for x, y, r in s.discs)
        s.foot = sum(math.pi * r * r for _, _, r in s.discs)
    if mapped:
        # (every body with its towns: here the place of each of them is the place it has on the map)
        import planet_layout
        c, east, worst = planet_layout.kept(a.group, sites, R, log)
        iters = 0
    else:
        c, worst, iters = layout(sites, R, rng)
        if worst > 0.3:
            c = unjam(sites, c, R)
    for s, discs, reach, foot_ in whole:
        s.discs, s.reach, s.foot = discs, reach, foot_
    pl = Planet(sites, c, R, seed)
    if mapped:
        pl.e, pl.n = east, np.cross(c, east)
    else:
        make_room(pl)

    # the ground of a real mountain needs a fine mesh: about 115 m; 48 x 48 of them are a patch of the phone
    n = int(min(384, max(192, 48 * math.ceil(R * 1.107 / 0.115 / 48))))
    V, T = icosphere(n)
    log('mesh: n %d, %d vertices, %d triangles, edge about %.0f m' % (n, len(V), len(T), 1107.0 * R / n))
    F = pl.fields(V)
    col, snow_f = colours(F, sites)
    log('terrain: highest %.0f m, water %.1f%%, snow and mountain %.1f%%' % (F['h'].max(), 100 * F['lake'].mean(), 100 * F['on'].mean()))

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
    line_pts, line_cnt, line_cls, line_kind, line_tint, line_seats = [], [], [], [], [], []
    labels = []
    bases = []
    hardware = []
    n_lines = 0
    STATION = {sr.CHAIR: ('liftStation', 0.085), sr.BUBBLE: ('liftStation', 0.085), sr.GONDOLA: ('stationGondola', 0.12),
               sr.BIG: ('stationGondola', 0.15), sr.TRAM: ('stationTram', 0.13), sr.DOUBLE: ('stationTram', 0.15), sr.DRAG: ('dragStation', 0.04)}
    PYLON = {sr.BIG: 'tramPylon', sr.TRAM: 'tramPylon', sr.DOUBLE: 'tramPylon', sr.DRAG: 'dragPylon'}
    for i, s in enumerate(sites):
        ci, ei, ni = c[i][None, :], pl.e[i][None, :], pl.n[i][None, :]
        line0 = n_lines
        lines = list(s.lines)
        lift_k = [k for k, ln in enumerate(lines) if ln[0] == 4]
        run_k = [k for k, ln in enumerate(lines) if ln[0] != 4]
        info, run_txt = {}, {}
        if s.real:
            info = dict(zip(lift_k, s.real.match_lifts([(lines[k][2], lines[k][4]) for k in lift_k])))
            run_txt = dict(zip(run_k, s.real.match_runs([lines[k][5] for k in run_k])))
            for x in s.real.extra_lifts():
                if s.id not in sr.REAL:
                    continue
                info[len(lines)] = {'name': x['name'], 'he': '', 'ref': '', 'kind': x['kind'], 'seats': 0, 'tint': 0, 'pylons': [], 'matched': True}
                lines.append((4, False, x['xy'], np.full(len(x['xy']), -9999.0), 'zip_line', None))
            for li, xy in s.real.new_lifts():
                info[len(lines)] = li
                lines.append((4, False, xy, np.full(len(xy), -9999.0), 'new', None))
            log('%s: %d of %d lifts matched to OpenStreetMap, %d with real pylons, %d runs numbered' % (
                s.real.name, sum(1 for v in info.values() if v['matched']), len(info), sum(1 for v in info.values() if len(v['pylons']) >= 2),
                sum(1 for v in run_txt.values() if v)))
        lift_names, run_names = [], []
        true = bool(s.real and s.real.hand.get('true_scale'))      # (everything in the size it has: nothing is in the way of anything)
        for k, (cls, poly, xy, z, typ, _ends) in enumerate(lines):
            p, _ = densify(xy, z, 0.045)
            if poly:
                continue                                # (an area piste is already white ground)
            if cls != 4 and s.real and s.real.fine:
                p = flowing(xy)
            if cls == 4 and (info.get(k) or {}).get('removed'):
                continue                                # (taken down since the map was drawn)
            U = exp_map(np.repeat(ci, len(p), 0), np.repeat(ei, len(p), 0), np.repeat(ni, len(p), 0), p[:, 0], p[:, 1], R)
            hh = surf.height(U)
            kind, tint, seats = 0, 0, 0
            if cls == 4:
                li = info.get(k) or {'name': '', 'he': '', 'ref': '', 'kind': sr.kind_of(typ), 'seats': 0, 'tint': 0, 'pylons': []}
                kind, tint, seats = li['kind'], li['tint'], li['seats']
                if li['name'] or li['ref']:
                    lift_names.append([n_lines - line0, li['name'], li['ref'], li['he']])
            if cls == 4 and kind in (sr.CARPET, sr.RAIL, sr.TUBE):
                # a moving carpet lies on the snow, a funicular on its track
                cls = 7
                Wl = U * (R + (hh[:, None] + 3.0) / 1000.0)
                keep = simplify3(Wl, 0.002)
            elif cls == 4:
                # a lift hangs on a cable between its stations and pylons, above the ground
                Hc = sr.CABLE_M[kind] * (0.36 if true else 1.0)
                arc = np.concatenate([[0.0], np.cumsum(np.hypot(*np.diff(p, axis=0).T))])
                ground = hh
                d3 = U[-1] - U[0]
                real_py = li['pylons'] if len(li['pylons']) >= 2 or (len(li['pylons']) == 1 and (arc[-1] < 0.7 or kind in (sr.TRAM, sr.DOUBLE))) else None
                if real_py is not None:
                    # the cable runs straight from one real pylon to the next: long spans over the valleys
                    sup = np.concatenate([[0.0], real_py, [arc[-1]]])
                    q_py = [int(np.argmin(np.abs(arc - a))) for a in real_py]
                    sup_h = np.interp(sup, arc, ground) + Hc
                    hh = np.maximum(np.interp(arc, sup, sup_h), ground + 0.35 * Hc)
                else:
                    q_py, hh = guessed_pylons(arc, ground, Hc, 0.2 if kind == sr.DRAG else 0.3, kind in (sr.TRAM, sr.DOUBLE))
                Wl = U * (R + hh[:, None] / 1000.0)
                keep = np.union1d(simplify3(Wl, 0.006), np.array(q_py, dtype=int)) if q_py else simplify3(Wl, 0.006)
                if kind != sr.ZIP:
                    for q in q_py:
                        hardware.append((PYLON.get(kind, 'liftPylon'), U[q], ground[q], d3, (hh[q] - ground[q]) / 1000.0, li.get('mast') or 0))
                    st = STATION.get(kind, ('liftStation', 0.085))
                    if true:
                        st = (st[0], {sr.GONDOLA: 0.045, sr.BIG: 0.05, sr.TRAM: 0.04, sr.DOUBLE: 0.045, sr.DRAG: 0.014}.get(kind, 0.036))
                    for q in (0, len(U) - 1):
                        # the station as it really looks: its own building, or the family it was built in
                        own = s.real.station(p[q]) if s.real else None
                        if s.real and s.real.modelled(p[q]):
                            continue                    # (the top of the Aiguille du Midi is a model of its own)
                        if li.get('station') and s.id not in sr.REAL:
                            s.real.paint.append((p[q][0], p[q][1], li['station'][1]))     # (its building takes the colour it really has)
                        if true and own is None and kind in (sr.GONDOLA, sr.BIG, sr.TRAM, sr.DOUBLE) and s.real.near_building(p[q], 0.035, 220.0):
                            s.real.halls.append((p[q][0], p[q][1]))
                            continue                    # (its own building stands there, with the real outline)
                        mdl, size, paint = st[0], st[1], 0
                        if own is not None:
                            if not own.get('model'):
                                continue                # (it shares the building of the lift next to it)
                            mdl, size, paint = own['model'], own.get('scale', size), sr.rgba(own.get('colour'))
                        elif li.get('station') and (kind in (sr.CHAIR, sr.BUBBLE, sr.CLOSED) or s.id not in sr.REAL):
                            mdl, paint = li['station'][0], sr.rgba(li['station'][1])
                        elif kind in (sr.CHAIR, sr.BUBBLE, sr.CLOSED) and (not s.real or s.real.key != 'gudauri'):
                            # nobody looked at this one: an old slow chair turns round a bare wheel beside a hut,
                            # a newer one under a hood of grey or white tin
                            if kind == sr.CHAIR and 0 < seats <= 3:
                                mdl, size = 'dragStation', 0.022
                            else:
                                mdl, paint = 'stationHood', sr.rgba(('#e9ecee', '#c3c9ce', '#8d959c', '#33373d', '#e9ecee')[zlib.crc32((li['name'] or str(k)).encode()) % 5])
                        elif kind in (sr.GONDOLA, sr.BIG) and own is None:
                            mdl, paint, size = 'stationShell', sr.rgba(('#dfe3e6', '#9aa3ab', '#3a3f46')[zlib.crc32((li['name'] or str(k)).encode()) % 3]), 0.04
                        if true:
                            s.real.kept.append((p[q][0], p[q][1]))
                        hardware.append((mdl, U[q], ground[q], d3 if q == 0 else -d3, size, paint))
            else:
                Wl = U * (R + (hh[:, None] + 3.0) / 1000.0)
                keep = simplify3(Wl, 0.002)
                kind = 1 if typ == 'novice' else 0          # (a green piste)
                if run_txt.get(k):
                    run_names.append([n_lines - line0, run_txt[k]])
            line_pts.append(Wl[keep].astype(np.float32)); line_cnt.append(len(keep)); line_cls.append(cls)
            line_kind.append(kind); line_tint.append(tint); line_seats.append(min(255, seats))
            n_lines += 1
        if s.real:
            water = s.real.rivers()
            for (g, _name, small), p, U, ok, hh in drape(pl, surf, i, [q[0] for q in water], water, 0.045, 1.3):
                if s.group in WINTER:
                    ok = ok & (hh + s.zmin < (1300.0 if small else 1750.0))
                for a0, b0 in runs_of(ok, 6):
                    Wl = U[a0:b0] * (R + (hh[a0:b0, None] + 2.0) / 1000.0)
                    keep = simplify3(Wl, 0.004)
                    line_pts.append(Wl[keep].astype(np.float32)); line_cnt.append(len(keep)); line_cls.append(8)
                    line_kind.append(small); line_tint.append(0); line_seats.append(0)
                    n_lines += 1
        if s.real and s.real.fine:
            rails = s.real.trains()
            for g, p, U, ok, hh in drape(pl, surf, i, rails, rails, 0.045, 1.3) if rails else []:
                for a0, b0 in runs_of(ok, 4):
                    Wl = U[a0:b0] * (R + (hh[a0:b0, None] + 2.5) / 1000.0)
                    keep = simplify3(Wl, 0.003)
                    line_pts.append(Wl[keep].astype(np.float32)); line_cnt.append(len(keep)); line_cls.append(7)
                    line_kind.append(sr.TRAIN); line_tint.append(0); line_seats.append(0)
                    n_lines += 1
        top = exp_map(c[i], pl.e[i], pl.n[i], np.array(s.top_xy[0]), np.array(s.top_xy[1]), R)
        base = exp_map(c[i], pl.e[i], pl.n[i], np.array(s.base_xy[0]), np.array(s.base_xy[1]), R)
        bases.append(base)
        dt = dest_title.get(s.dest) if s.dest else None
        parts = parts_of(pl, surf, i, s)
        hx, hy, hr = heart(s)
        mid = exp_map(c[i], pl.e[i], pl.n[i], np.array(hx), np.array(hy), R)
        labels.append({'id': s.id, 'area': s.area0, 't': s.title, 'h': s.he, 'km': s.km, 'lifts': s.lifts, 'top': round(s.top),
                       'p': [round(float(v), 5) for v in top], 'c': [round(float(v), 5) for v in c[i]], 'r': round(s.reach, 2), 'v': [round(float(v), 5) for v in mid], 'vr': round(hr, 2),
                       # where the site is on the real earth and which way east is here: a GPS position becomes a place on the planet
                       'll': [round(s.lat0, 6), round(s.lon0, 6)], 'e': [round(float(v), 6) for v in pl.e[i]],
                       'dest': s.dest, 'dt': dt[0] if dt else None, 'dh': dt[1] if dt else None, 'l0': line0, 'ln': n_lines - line0,
                       **({'parts': parts} if parts else {}),
                       **({'ts': 1} if true else {}), 'liftn': lift_names, 'runn': run_names})
    put('line_pts', np.concatenate(line_pts)); put('line_cnt', np.array(line_cnt, dtype=np.uint32)); put('line_cls', np.array(line_cls, dtype=np.uint8))
    put('line_kind', np.array(line_kind, dtype=np.uint8)); put('line_seats', np.array(line_seats, dtype=np.uint8)); put('line_tint', np.array(line_tint, dtype=np.uint32))
    bases = np.array(bases)

    log('lines: %d, %d points' % (n_lines, sum(line_cnt)))
    put('water', np.clip(np.round(128.0 + F['ws'] / 0.06 * 127.0), 1, 255).astype(np.uint8))

    # ---- a cloud of random spots: each one will be taken by what fits there
    K = int(min(140000, area * 7.0))
    S = rng.normal(size=(K, 3)); S /= np.linalg.norm(S, axis=1)[:, None]
    G = pl.fields(S)
    Gh = surf.height(S)
    on_site = G['on']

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

    # the real roads of the sites that are known: the highway through the resort, the village street
    real_roads = []
    white = {}                      # (how much snow lies on a road, by its number among the real ones)
    road_xy = {}
    street_xy = {}
    bases = bases.copy()
    for i, s in enumerate(sites):
        if not s.real:
            continue
        road_xy[i] = []
        if s.real.hand.get('true_scale'):
            # every street of the villages, as wide as it is; the one road that goes on is the main road
            s.r0 = len(real_roads)
            st = s.real.streets()
            fine = s.id in sr.REAL
            for (g, wide, _name), p, U, ok, hh in drape(pl, surf, i, [q[0] for q in st], st, 0.02 if fine else 0.035, 1.0):
                if not fine and wide < 0.1 and np.hypot(*np.diff(p, axis=0).T).sum() < 0.06:
                    continue                            # (the drive of a garage)
                for a0, b0 in runs_of(ok, 2):
                    P = U[a0:b0]
                    h = np.maximum(hh[a0:b0], 1.0)
                    keep = simplify3(P * (R + h[:, None] / 1000.0), 0.0008 if fine else 0.0016)
                    real_roads.append((P[keep], h[keep] + 1.0, np.zeros(len(keep), bool), wide))
                    if s.group in WINTER:
                        # the streets of a high village stay white; the road up to it is cleared
                        alt = h[keep] + s.zmin
                        white[len(real_roads) - 1] = np.clip((alt - 1350.0) / 350.0, 0, 1) * (1.0 if wide < 0.135 else 0.45)
                    if wide >= 0.13:
                        road_xy[i].append(p[a0:b0])
                    street_xy.setdefault(i, []).append(p[a0:b0])
            s.rn = len(real_roads) - s.r0
        for g, cls_, _name in [] if s.real.hand.get('true_scale') else s.real.roads():
            p, _ = densify(g, np.full(len(g), -9999.0), 0.04)
            U = exp_map(c[i], pl.e[i], pl.n[i], p[:, 0], p[:, 1], R)
            Fr = pl.fields(U)
            ok = (own_clear(s, p[:, 0], p[:, 1]) < 1.0) & ~Fr['lake']
            for a0, b0 in runs_of(ok, 8):
                P = U[a0:b0].copy()
                for _ in range(2):
                    P[1:-1] = 0.25 * P[:-2] + 0.5 * P[1:-1] + 0.25 * P[2:]
                P /= np.linalg.norm(P, axis=1)[:, None]
                keep = simplify3(P * (R + np.maximum(surf.height(P), 1.0)[:, None] / 1000.0), 0.004)
                P = P[keep]
                if len(P) >= 2:
                    real_roads.append((P, np.maximum(surf.height(P), 1.0) + 3.0, np.zeros(len(P), bool)))
                    road_xy[i].append(p[a0:b0])
        if road_xy[i]:
            # the roads of the planet arrive where the real road is nearest to the bottom station
            allp = np.concatenate(road_xy[i])
            k = int(np.argmin(np.hypot(allp[:, 0] - s.base_xy[0], allp[:, 1] - s.base_xy[1])))
            b = exp_map(c[i], pl.e[i], pl.n[i], np.array(allp[k, 0]), np.array(allp[k, 1]), R)
            bases[i] = b / np.linalg.norm(b)
            log('%s: %d stretches of real road, %.1f km' % (s.real.name, len(road_xy[i]), sum(float(np.hypot(*np.diff(q, axis=0).T).sum()) for q in road_xy[i])))
    nodes = np.concatenate([bases, np.array(gates)]) if gates else bases
    Vc, Tc = (V, T) if n <= 192 else icosphere(192)
    roads = build_roads(pl, nodes, Vc, Tc, F if n <= 192 else pl.fields(Vc), surf, seed) if len(nodes) > 1 else []
    for s in sites:
        if hasattr(s, 'r0'):
            s.r0 += len(roads)
    first_real = len(roads)
    roads += real_roads
    rp, rc = [], []
    rw = []
    narrow = [exp_map(c[i], pl.e[i], pl.n[i], np.concatenate(q)[:, 0], np.concatenate(q)[:, 1], R) for i, q in street_xy.items()]
    narrow = cKDTree(np.concatenate(narrow)) if narrow else None
    for path, h, lake, *wide in roads:
        rp.append((path * (R + h[:, None] / 1000.0)).astype(np.float32)); rc.append(len(path))
        w = np.full(len(path), wide[0] if wide else 1.0)
        if not wide:
            # a road of the planet comes down to the width of the real ones before it meets them
            if narrow is not None:
                w = np.minimum(w, 0.2 + 0.8 * np.clip((narrow.query(path / np.linalg.norm(path, axis=1)[:, None])[0] * R - 0.15) / 1.5, 0, 1))
        rw.append(np.round(w * 255).astype(np.uint8))
    if rp:
        put('road_w', np.concatenate(rw))
        if white:
            put('road_snow', np.concatenate([np.round(255 * white.get(k - first_real, np.zeros(len(q[0])))).astype(np.uint8) for k, q in enumerate(roads)]))
        put('road_pts', np.concatenate(rp)); put('road_cnt', np.array(rc, dtype=np.uint32))
    road_tree = cKDTree(np.concatenate([q[0] for q in roads])) if roads else None
    log('roads: %d, %d points' % (len(roads), sum(len(q[0]) for q in roads)))

    # ---- things on the ground
    road_d = road_tree.query(S)[0] * R if road_tree is not None else np.full(K, 99.0)
    near_road = road_d < 0.13
    land = ~G['lake'] & ~near_road & (G['shore'] > 0.5)
    used = np.zeros(K, bool)
    inst = {}
    tints = {}

    def place(kind, i, x, y, heading, scale, tint=None, up=0.0):
        """Things of a real site at their real places (x east, y north of the site's middle, km; up: metres over the ground)."""
        x = np.atleast_1d(np.asarray(x, float)); y = np.atleast_1d(np.asarray(y, float))
        if not len(x):
            return
        P = exp_map(c[i], pl.e[i], pl.n[i], x, y, R)
        P /= np.linalg.norm(P, axis=1)[:, None]
        # a heading in the site's plane is a heading on the planet only after the turn between the two norths
        e1, n1 = frames(P)
        dv = pl.e[i][None, :] * np.sin(heading)[:, None] + pl.n[i][None, :] * np.cos(heading)[:, None] if np.ndim(heading) else \
            np.repeat((pl.e[i] * math.sin(heading) + pl.n[i] * math.cos(heading))[None, :], len(x), 0)
        hd = np.arctan2((dv * e1).sum(1), (dv * n1).sum(1))
        rows = np.concatenate([P, ((surf.height(P) + up) / 1000.0)[:, None], hd[:, None], np.broadcast_to(np.asarray(scale, float), (len(x),))[:, None]], axis=1).astype(np.float32)
        at = sum(len(r) for r in inst.get(kind, []))
        inst.setdefault(kind, []).append(rows)
        if tint is not None:
            tints.setdefault(kind, []).append((at, np.broadcast_to(np.asarray(tint, np.uint32), (len(x),)).copy()))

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
    known = G['forest_real'] >= 0            # (the trees of a known mountain are planted below, where its forest is)
    take('coniferSnowy', on_site & ~known & (G['hs'] >= 420) & (G['hs'] < 900) & (G['dp'] > 0.16) & (G['forest'] > 0.45), tree_n // 8, 0.10)
    take('conifer', foot_of & ~known & (G['forest'] > 0.38), tree_n // 4, 0.11)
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

    # ---- a site that is known: its own village, its own forest, its huts and peaks
    site_places = {}
    site_crowds = {}

    town_v, town_i, town_r = [], [], []

    def town(i, s, B, streets, keep_out, clear_of, only=False):
        """Every building of a place in its real outline and height, with the facade it has where a photo showed it."""
        real = s.real
        rs = np.random.default_rng(real.seed + 5)
        known = real.faces
        fx = np.array([real.xy(q['lon'], q['lat']) for q in known]).reshape(-1, 2)
        st = np.concatenate(streets) if streets else np.zeros((0, 2))
        stree = cKDTree(st) if len(st) else None
        kept = np.array(real.kept).reshape(-1, 2)
        walls = [tm.rgb(h) for h in real.hand.get('walls') or ['#f3ead6', '#ffffff']]
        roofs = [tm.rgb(h) for h in ('#4a3a30', '#3f3a38', '#5a4a3e', '#4b4b4e', '#6a4a36')]
        woods = [(0.36, 0.23, 0.14), (0.28, 0.18, 0.11), (0.47, 0.31, 0.19), (0.33, 0.26, 0.21)]
        bx = np.array([b[0] for b in B]); by = np.array([b[1] for b in B])
        ok = clear_of(bx, by) < 0.95
        crowd = np.array([len(v) for v in cKDTree(np.stack([bx, by], axis=1)).query_ball_point(np.stack([bx, by], axis=1), 0.2)])
        used = set(); cells = {}; n = 0; named = 0
        for k in range(len(B)):
            x, y, area, heading, kind, name, levels = B[k]
            if not ok[k] or any(math.hypot(x - a, y - b) < r for a, b, r in keep_out):
                continue
            if len(kept) and area < 800 and np.hypot(kept[:, 0] - x, kept[:, 1] - y).min() < 0.024:
                continue                                # (the station of a chairlift has a model of its own)
            g = real.outlines[k]
            q = None
            if len(fx):
                # the photo belongs to the house it stands in, or to the nearest one a few metres away
                d = np.hypot(fx[:, 0] - x, fx[:, 1] - y)
                inside = shapely.contains_xy(shapely.geometry.Polygon(g).buffer(0.002), fx[:, 0], fx[:, 1]) & (d < 0.06)
                if inside.any():
                    j = int(np.argmin(np.where(inside, d, 9))); q = known[j]
                elif d.min() < 0.006:
                    q = known[int(np.argmin(d))]
            if only and not q:
                continue
            used.add(k)
            village = crowd[k] >= 5
            wall = walls[int(rs.integers(0, 6 if village and len(walls) > 5 else len(walls)))]; wood = woods[int(rs.integers(0, 4))]
            roofc = roofs[int(rs.integers(0, 5))]; roof = 'gable'
            fl = levels or (1 if kind in ('shed', 'chapel') or area < 45 else 2 if area < 110 or not village else 3 if area < 330 else 4)
            style = tm.BOARDS if kind == 'shed' else tm.TIMBER if not village else tm.BALCONY if rs.random() < 0.75 else tm.RENDER
            if style in (tm.BOARDS, tm.TIMBER):
                wall = woods[int(rs.integers(0, 4))]
            if kind == 'hotel' and not levels:
                fl = max(fl, 4)
            tower, bays, more = None, 0, {}
            if q and q.get('church'):
                pass                                    # (built from what the photos showed, below)
            elif q:
                named += 1
                fl = q.get('floors') or fl
                wall = tm.rgb(q['wall']); roof = q['roof']; roofc = tm.rgb(q['roofc']) if q.get('roofc') else roofc
                style = {'balcony': tm.BALCONY, 'timber': tm.TIMBER, 'glass': tm.GLASS, 'render': tm.RENDER}[q['style']]
                tower, bays = q.get('tower'), q.get('bays', 0)
                more = dict(upper=tm.rgb(q['upper']) if q.get('upper') else None, split=q.get('split', 1), shutters=q.get('shutters'),
                            pitch=q.get('pitch'), gablec=tm.rgb(q['gablec']) if q.get('gablec') else None)
                if real.fine and real.btags[k].get('ign:h'):
                    high = float(real.btags[k]['ign:h']) / tm.FLOOR_M      # (measured: better than floors counted on a photo)
                    # (but not where the house was built anew since, or is measured from the bottom of the slope it steps down)
                    fl = max(1, int(round(high))) if not q.get('floors') or 0.65 < high / q['floors'] < 1.4 else q['floors']
            elif area > 1500 or kind == 'station':
                roof = 'flat' if area > 1500 else 'gable'; style = tm.RENDER; wall = (0.80, 0.80, 0.78)
            if kind == 'church' and not (q and 'church' in q):
                used.discard(k)
                continue                                # (a model of its own, below)
            # its ground: the middle of the house; the walls go down as far as the slope does
            gu = exp_map(c[i], pl.e[i], pl.n[i], np.append(g[:, 0], x), np.append(g[:, 1], y), R)
            gh = surf.height(gu / np.linalg.norm(gu, axis=1)[:, None])
            m = cells.setdefault((int(math.floor(x / 0.4)), int(math.floor(y / 0.4))), tm.Mesh())
            near = None
            if stree is not None:
                dd, jj = stree.query([x, y])
                if dd < 0.09:
                    near = (st[jj] - (x, y)) * 1000.0
            v0 = len(m.v)
            if q and q.get('church'):
                at = [(np.array(real.xy(t['lon'], t['lat'])) - (x, y)) * 1000.0 for t in q.get('towers') or []]
                if tm.church(m, (g[:, :2] - (x, y)) * 1000.0, q, int(rs.integers(0, 256)), float(min(gh.min() - gh[-1], 0.0) - 2.0),
                             [(a[0], a[1], t) for a, t in zip(at, q.get('towers') or [])]):
                    m.where.append((v0, len(m.v), x, y, float(gh[-1])))
                    n += 1
                else:
                    used.discard(k)
                continue
            if tm.house(m, (g[:, :2] - (x, y)) * 1000.0, int(fl), style, wall, roof, roofc, wood, int(rs.integers(0, 256)), float(min(gh.min() - gh[-1], 0.0) - 2.0),
                        near, bays, tower, kind in ('hotel', 'shop', 'food'), **more):
                m.where.append((v0, len(m.v), x, y, float(gh[-1])))
                n += 1
        for m in cells.values():
            if not m.v:
                continue
            A = np.array(m.v, float)
            for a, b, x, y, h in m.where:
                A[a:b, 0] = x + A[a:b, 0] / 1000.0; A[a:b, 1] = y + A[a:b, 1] / 1000.0; A[a:b, 2] += h + 0.6
            U = exp_map(c[i], pl.e[i], pl.n[i], A[:, 0], A[:, 1], R); U /= np.linalg.norm(U, axis=1)[:, None]
            E = exp_map(c[i], pl.e[i], pl.n[i], A[:, 0] + 0.01, A[:, 1], R); E /= np.linalg.norm(E, axis=1)[:, None]
            E = E - U; E /= np.linalg.norm(E, axis=1)[:, None]; N = np.cross(U, E)
            rec = np.zeros(len(A), np.dtype([('p', '<f4', 3), ('n', 'i1', 4), ('c', 'u1', 4), ('t', '<i2', 2)]))
            rec['p'] = U * (R + A[:, 2:3] / 1000.0)
            rec['n'][:, :3] = np.round(127 * (E * A[:, 3:4] + N * A[:, 4:5] + U * A[:, 5:6])); rec['n'][:, 3] = A[:, 6]
            rec['c'][:, :3] = np.clip(np.round(255 * A[:, 7:10]), 0, 255); rec['c'][:, 3] = A[:, 10]
            rec['t'] = np.clip(np.round(A[:, 11:13] * 20), -32000, 32000)
            mid = rec['p'].mean(0); rad = float(np.linalg.norm(rec['p'] - mid, axis=1).max())
            base = sum(len(q) for q in town_v); first = sum(len(q) for q in town_i)
            town_v.append(rec); town_i.append(np.array(m.i, np.uint32).reshape(-1) + base)
            town_r.append([round(float(v), 4) for v in mid] + [round(rad, 4), first, len(town_i[-1])])
        log('%s: %d buildings in their real outline (%d with the facade of a photo), %d corners, %d triangles' % (
            real.key, n, named, sum(len(q) for q in town_v), sum(len(q) for q in town_i) // 3))
        if only:
            return used
        for k in range(len(B)):
            if B[k][4] == 'church' and ok[k] and k not in used:
                one = (real.hand.get('tints') or {}).get('churchSpire')
                mdl, size = steeple(s, B[k], real.btags[k])
                place(mdl, i, [B[k][0]], [B[k][1]], B[k][3], size, sr.rgba(one) if one else None)
        return n

    house_rows, quarters_out = [], []
    wood_rows, wood_at = [], {}

    def plain_houses(i, s, B, skip):
        """Every building of a place as one, two or three little saddle roofs of its real size and direction."""
        real = s.real
        rs = np.random.default_rng(real.seed + 5)
        bx = np.array([b[0] for b in B]); by = np.array([b[1] for b in B])
        ok = own_clear(s, bx, by) < 0.95
        ok[ok] &= mine(pl, i, bx[ok], by[ok])
        kept = np.array(real.kept).reshape(-1, 2)
        if len(kept):
            ok &= ~((cKDTree(kept).query(np.stack([bx, by], axis=1))[0] < 0.024) & (np.array([b[2] for b in B]) < 800))
        ok &= ~np.isin(np.arange(len(B)), list(skip)) & np.array([b[4] != 'church' for b in B])
        if not ok.any():
            return 0
        crowd = np.array([len(v) for v in cKDTree(np.stack([bx, by], axis=1)).query_ball_point(np.stack([bx, by], axis=1), 0.2)])
        west = s.lon0 < 10.12 and not real.fine       # Vorarlberg: shingles and bare wood instead of white walls with balconies
        walls = [tm.rgb(h) for h in real.hand.get('walls') or ['#f6eedd', '#ffffff', '#f7e7c2', '#f1dcbc', '#f3dfa4', '#f4ece0', '#ebc9a9', '#e7dfc9']]
        roofs = [tm.rgb(h) for h in ('#4a3a30', '#3f3a38', '#5a4a3e', '#4b4b4e', '#6a4a36', '#7a4632')]
        # the old middle of some towns: plastered fronts in their own colours, no balconies
        pals = [real.xy(q['lon'], q['lat']) + (float(q['km']), [tm.rgb(h) for h in q['walls']], q.get('style')) for q in real.hand.get('palettes') or []]
        look = look_of(s)
        if look:
            paints = {}
            pals = [p + (q.get('roofs'), q.get('flat')) for p, q in zip(pals, real.hand.get('palettes') or [])]
        paint = np.array([(a, b) for a, b, _ in real.paint]).reshape(-1, 2)
        halls = np.array(real.halls).reshape(-1, 2)
        churches = [real.xy(q['lon'], q['lat']) + (q,) for q in real.faces if q.get('church')]
        woods = [(0.36, 0.23, 0.14), (0.28, 0.18, 0.11), (0.47, 0.31, 0.19), (0.33, 0.26, 0.21)]
        rows = []
        for k in np.nonzero(ok)[0]:
            x, y, area, heading, kind, name, levels = B[k]
            if look:
                look = look_of(s, x, y)
                own_walls, own_roofs = real.colours_at(x, y)
                key = look[0], id(own_walls), id(own_roofs)
                if key not in paints:
                    paints[key] = [tm.rgb(h) for h in own_walls or look[2]], [tm.rgb(h) for h in own_roofs or look[5]]
                walls, roofs = paints[key]
            g = real.outlines[k]; t = real.btags[k]
            poly = shapely.geometry.Polygon((g - (x, y)) * 1000.0)
            if look and len(halls) and kind == 'house' and area > 150:
                d = np.hypot(halls[:, 0] - x, halls[:, 1] - y)
                if d.min() < 0.05 and poly.distance(shapely.geometry.Point((halls[int(np.argmin(d))] - (x, y)) * 1000.0)) < 4.0:
                    kind = 'station'                    # (a gondola ends inside it)
            if not poly.is_valid:
                poly = poly.buffer(0)
                if poly.geom_type != 'Polygon':
                    if not len(getattr(poly, 'geoms', [])):
                        continue
                    poly = max(poly.geoms, key=lambda q: q.area)
            poly = poly.simplify(0.35)
            if poly.is_empty or poly.geom_type != 'Polygon' or poly.area < 15:
                continue
            ax, ay, rects = tm.wings(poly)
            if not rects:
                continue
            village = crowd[k] >= 5
            fl = levels or (1 if kind in ('shed', 'chapel') or area < 45 else 2 if area < 130 or not village else 3 if area < 420 else 4)
            style = tm.BOARDS if kind == 'shed' else tm.TIMBER if not village or (west and rs.random() < 0.6) else tm.BALCONY if rs.random() < 0.75 else tm.RENDER
            wall = walls[int(rs.integers(0, len(walls)))]
            if style in (tm.BOARDS, tm.TIMBER):
                wall = woods[int(rs.integers(0, 4))]
            if kind == 'hotel' and not levels:
                fl = max(fl, 4)
            roofc = roofs[int(rs.integers(0, len(roofs)))]; pitch = 0.44
            tall = 0.0
            if look:
                # its walls as high as they were measured, of the stuff they are made of, in the fashion of its mountains
                tall = float(t.get('ign:h') or 0.0); rise = t.get('ign:rise'); mat = t.get('ign:wall'); pitch = look[6]
                fl = max(1, int(round(tall / tm.FLOOR_M))) if tall else fl
                big = tall > 14.0 and area > 250
                u = rs.random()
                if kind == 'shed':
                    style = tm.BOARDS
                elif mat == 'wood' or (u < look[3] * (1.0 if village else 1.6) and not big and mat != 'concrete'):
                    style = tm.TIMBER; wall = woods[int(rs.integers(0, 4))]
                else:
                    style = tm.BALCONY if rs.random() < (max(0.5, look[4]) if big else look[4]) else tm.RENDER
                    wall = walls[int(rs.integers(0, len(walls)))]
                    if mat == 'stone' and rs.random() < 0.6 and not own_walls:
                        wall = tm.rgb(STONE[int(rs.integers(0, 5))])
                    elif big and (mat == 'concrete' or rs.random() < 0.35):
                        wall = tm.rgb(CONCRETE[int(rs.integers(0, 5))])
                if rise is not None and rise < 0.9 and area > 160 or t.get('ign:roof') == 'concrete' and area > 160:
                    pitch = 0.0
                if tall and tall < 3.2:
                    tall = max(2.4, tall)
            if kind == 'station' or area > 1500 and kind != 'hotel' or t.get('roof:shape') == 'flat' or t.get('building') in ('roof', 'garages', 'industrial', 'retail'):
                pitch = 0.0; style = tm.RENDER; wall = (0.80, 0.80, 0.78)
                if look and (kind == 'station' or t.get('building') in ('roof', 'garages', 'garage', 'parking', 'industrial', 'warehouse') or t.get('amenity') == 'parking'):
                    style = tm.BOARDS; wall = tm.rgb(('#a9b0b5', '#8d959b', '#c4c8ca', '#77716a')[int(rs.integers(0, 4))])     # (ribbed metal, nobody lives there)
            if village and kind != 'shed' and pitch and not look:
                for px, py, pkm, pw, pst in pals:
                    if math.hypot(x - px, y - py) < pkm:
                        wall = pw[int(rs.integers(0, len(pw)))]
                        if pst == 'render':
                            style = tm.RENDER
            if look and kind not in ('shed', 'station'):
                for px, py, pkm, pw, pst, pr, pflat in pals:
                    if math.hypot(x - px, y - py) < pkm:
                        wall = pw[int(rs.integers(0, len(pw)))]
                        style = {'render': tm.RENDER, 'timber': tm.TIMBER, 'glass': tm.GLASS}.get(pst, tm.BALCONY)
                        if pr:
                            roofc = tm.rgb(pr[int(rs.integers(0, len(pr)))])
                        if pflat and area > 120:
                            pitch = 0.0
            if look and kind == 'chapel':
                style = tm.RENDER; wall = tm.rgb('#ece6da')
                near = min(churches, key=lambda q: math.hypot(q[0] - x, q[1] - y), default=None)
                if near and math.hypot(near[0] - x, near[1] - y) < 0.03:
                    wall, roofc = tm.rgb(near[2]['wall']), tm.rgb(near[2].get('roofc') or '#55585c')      # (a wing of the church of a photo)
            if len(paint) and area > 150:
                d = np.hypot(paint[:, 0] - x, paint[:, 1] - y); q = int(np.argmin(d))
                if d[q] < (0.045 if kind == 'station' else 0.03):
                    wall = tm.rgb(real.paint[q][2]); pitch = 0.0; style = tm.BOARDS if look and kind == 'station' else tm.RENDER
            for key in ('building:colour', 'roof:colour'):
                v = t.get(key) or ''
                if len(v) == 7 and v[0] == '#':
                    try:
                        q = tm.rgb(v)
                    except ValueError:
                        continue
                    if key[0] == 'b':
                        wall = q
                    else:
                        roofc = q
            h = min(75.0, tall) if tall else min(60.0, fl * tm.FLOOR_M + 0.4)
            if kind in ('hotel', 'shop', 'food'):
                style += tm.SHOPS
            for q, (u0, u1, v0, v1) in enumerate(rects[:4]):
                a, b = u1 - u0, v1 - v0
                n = int(round(max(a, b) / 16.0)) if min(a, b) > 20.0 and pitch else 1
                for w in range(max(1, n)):
                    r = (u0 + a * w / n, u0 + a * (w + 1) / n, v0, v1) if a >= b else (u0, u1, v0 + b * w / n, v0 + b * (w + 1) / n)
                    p = ax * (r[0] + r[1]) / 2 + ay * (r[2] + r[3]) / 2
                    hu, hv = (r[1] - r[0]) / 2, (r[3] - r[2]) / 2
                    dx = ax
                    if hv > hu:
                        hu, hv = hv, hu; dx = ay
                    rows.append((x + p[0] / 1000.0, y + p[1] / 1000.0, dx[0], dx[1], hu, hv, h - 0.2 * (q % 3), min(5.5, hv * pitch, 1.5 + (t.get('ign:rise') or 9.0)), style, *wall, *roofc))
        if not rows:
            return 0
        A = np.array(rows, float)
        U = exp_map(c[i], pl.e[i], pl.n[i], A[:, 0], A[:, 1], R); U /= np.linalg.norm(U, axis=1)[:, None]
        # the ground under the middle and under the four corners
        gh = surf.height(U); lo = gh.copy()
        for su in (-1, 1):
            for sv in (-1, 1):
                qx = A[:, 0] + (A[:, 2] * A[:, 4] * su - A[:, 3] * A[:, 5] * sv) / 1000.0; qy = A[:, 1] + (A[:, 3] * A[:, 4] * su + A[:, 2] * A[:, 5] * sv) / 1000.0
                Q = exp_map(c[i], pl.e[i], pl.n[i], qx, qy, R)
                lo = np.minimum(lo, surf.height(Q / np.linalg.norm(Q, axis=1)[:, None]))
        e1, n1 = frames(U)
        D = pl.e[i][None, :] * A[:, 2:3] + pl.n[i][None, :] * A[:, 3:4]
        du, dv = (D * e1).sum(1), (D * n1).sum(1); L = np.maximum(np.hypot(du, dv), 1e-9)
        rec = np.zeros(len(A), np.dtype([('p', '<f4', 3), ('a', '<i2', 2), ('s', '<u2', 4), ('w', 'u1', 4), ('r', 'u1', 4)]))
        rec['p'] = U * (R + (gh[:, None] + 0.6) / 1000.0)
        rec['a'] = np.round(np.stack([du / L, dv / L], axis=1) * 32767)
        rec['s'] = np.clip(np.round(A[:, 4:8] * 50), 0, 65535)
        rec['w'][:, :3] = np.clip(A[:, 9:12] * 255, 0, 255); rec['w'][:, 3] = A[:, 8]
        rec['r'][:, :3] = np.clip(A[:, 12:15] * 255, 0, 255); rec['r'][:, 3] = np.clip((gh - lo + 2.5) * 4, 0, 255)
        cell = np.floor(A[:, 0] / 0.5).astype(int) * 10000 + np.floor(A[:, 1] / 0.5).astype(int)
        order = np.argsort(cell, kind='stable'); rec = rec[order]; cell = cell[order]
        base = sum(len(q) for q in house_rows)
        cut = np.concatenate([[0], np.nonzero(np.diff(cell))[0] + 1, [len(cell)]])
        for a0, b0 in zip(cut[:-1], cut[1:]):
            P = rec['p'][a0:b0].astype(float); mid = P.mean(0)
            quarters_out.extend([round(float(v), 3) for v in mid] + [round(float(np.linalg.norm(P - mid, axis=1).max()) + 0.04, 3), base + int(a0), int(b0 - a0)])
        house_rows.append(rec)
        return len(rec)

    def wood(i, s):
        """How wooded every 50 m of the site is; the phone plants the trees."""
        g = np.load(os.path.join(GROUND, s.id + '.npz'))
        t = g['tree'].astype(np.float64); step = float(g['step'])
        ny, nx = t.shape[0] // 2, t.shape[1] // 2
        t = t[:ny * 2, :nx * 2].reshape(ny, 2, nx, 2).mean((1, 3))
        Y, X = np.mgrid[0:ny, 0:nx]
        x = (float(g['x0']) + (X + 0.5) * 2 * step - step / 2).ravel(); y = (float(g['y0']) + (Y + 0.5) * 2 * step - step / 2).ravel()
        if s.group in WINTER:
            z = g['h'].astype(np.float64)[:ny * 2, :nx * 2].reshape(ny, 2, nx, 2).mean((1, 3))
            t = t * (z < tree_line(s) + 50.0) * treeless(s, x, y).reshape(ny, nx)
        v = t.ravel() * (sample(s.W, s, x, y, 0.0) > 0.4) * np.clip((sample(s.Dp, s, x, y, 9.0) - 0.015) / 0.03, 0, 1)
        on = np.nonzero(v > 30)[0]
        v[on] *= mine(pl, i, x[on], y[on])
        v = (np.minimum(7, v / 32).astype(np.uint8) * 36).reshape(ny, nx)
        jj, ii = np.nonzero(v)
        if not len(jj):
            return
        v = v[jj.min():jj.max() + 1, ii.min():ii.max() + 1]
        wood_at[i] = [round(float(g['x0']) + ii.min() * 2 * step - step / 2, 4), round(float(g['y0']) + jj.min() * 2 * step - step / 2, 4), 2 * step, v.shape[1], v.shape[0], sum(len(q) for q in wood_rows)]
        wood_rows.append(v.ravel())

    def reality(i, s):
        real = s.real
        hand = real.hand
        rs = np.random.default_rng(real.seed)
        discs = np.array(s.discs)

        def clear_of(x, y):
            return np.min(np.hypot(x[:, None] - discs[None, :, 0], y[:, None] - discs[None, :, 1]) - discs[None, :, 2], axis=1)

        # what was built by hand stands alone: no house, tree or snow gun of the map inside it
        keep_out = [real.xy(q['lon'], q['lat']) + (q['km'],) for q in hand.get('clear') or []]

        def free(x, y):
            ok = np.ones(len(x), bool)
            for a, b, r in keep_out:
                ok &= np.hypot(x - a, y - b) > r
            return ok

        rd = np.concatenate(road_xy.get(i) or [np.zeros((0, 2))])
        rtree = cKDTree(rd) if len(rd) else None
        style = dict({'house': 'houseAlpine', 'hotel': 'hotelAlpine', 'grand': 'hotelGrand', 'church': 'churchSpire', 'chapel': 'chapel',
                      'food': 'mountainRestaurant', 'hut': 'alpineHut'}, **(hand.get('style') or {}))
        long_models = {style['hotel'], style['grand'], style['food']} | {q['model'] for q in hand.get('quarters') or []}
        palette = [sr.rgba(h) for h in (hand.get('walls') or ['#f3ead6', '#ffffff', '#f6e3b4', '#ead2c0', '#e6d9a8', '#dfe4e6', '#f1c9a0'])]

        # the houses: the real ones, the important ones first, as many as the toy scale has room for
        B = real.buildings()
        placed = []
        n_all = 0
        true = bool(hand.get('true_scale'))
        if true:
            if s.id in sr.REAL:
                n_all = town(i, s, B, street_xy.get(i) or [], keep_out, clear_of)
            elif B:
                seen_on_photo = town(i, s, B, street_xy.get(i) or [], keep_out, clear_of, True) if real.faces else ()
                n_all = plain_houses(i, s, B, seen_on_photo)
                ch = [(b, real.btags[k]) for k, b in enumerate(B) if b[4] == 'church' and k not in seen_on_photo and clear_of(np.array([b[0]]), np.array([b[1]]))[0] < 0.95 and mine(pl, i, np.array([b[0]]), np.array([b[1]]))[0]]
                for b, tags in ch:
                    mdl, size = steeple(s, b, tags)
                    place(mdl, i, [b[0]], [b[1]], b[3], size, palette[int(rs.integers(0, 3))] if mdl == 'churchSpire' else None)
            B = []
        if s.ground:
            wood(i, s)
        # a building that has its own model by hand (a known hotel) is not drawn a second time as a plain house
        # a quarter with a look of its own: {lat, lon, km, model} - every big house inside it is that model
        quarters = [real.xy(q['lon'], q['lat']) + (q.get('km', 0.3), q['model']) for q in hand.get('quarters') or []]
        own = [real.xy(h['lon'], h['lat']) + (h.get('scale', 0.08),) for h in hand.get('places') or [] if h.get('model') and h.get('lat') is not None]
        if B:
            bx = np.array([b[0] for b in B]); by = np.array([b[1] for b in B]); ar = np.array([b[2] for b in B])
            ok = (clear_of(bx, by) < 0.9) & (sample(s.Dp, s, bx, by, 9.0) > 0.07) & free(bx, by)
            btree = cKDTree(np.stack([bx, by], axis=1))
            crowd = np.array([len(v) for v in btree.query_ball_point(np.stack([bx, by], axis=1), 0.3)])
            rank = {'church': 0, 'hotel': 2, 'food': 3, 'shop': 3, 'house': 4, 'chapel': 1}
            order = sorted([k for k in range(len(B)) if ok[k] and B[k][4] in rank], key=lambda k: (rank[B[k][4]], -ar[k]))
            n_all = len(order)
            for k in order:
                x, y, area, heading, kind, name, levels = B[k]
                village = crowd[k] >= 6
                if kind == 'church':
                    model, sc = style['church'], 0.11
                elif kind == 'chapel':
                    model, sc = style['chapel'], 0.04
                elif not village:
                    model, sc = (style['food'], 0.075) if kind == 'food' or area > 350 else (style['hut'], 0.05)
                else:
                    sc = float(np.clip(0.026 + 0.0011 * math.sqrt(area), 0.032, 0.092))
                    if kind == 'hotel' and (area > 900 or levels >= 5):
                        model = style['grand']
                    elif kind == 'hotel' or area > 500:
                        model = style['hotel']
                    else:
                        model = style['house']
                    if area > 300:
                        for q in quarters:
                            if math.hypot(x - q[0], y - q[1]) < q[2]:
                                model = q[3]
                if any(math.hypot(x - q[0], y - q[1]) < 0.5 * (sc + q[2]) for q in placed):
                    continue
                if any(math.hypot(x - q[0], y - q[1]) < 0.6 * (sc + q[2]) for q in own):
                    continue
                # off the road, and looking at it
                if rtree is not None:
                    dr, kr = rtree.query([x, y])
                    away = np.array([x, y]) - rd[kr]
                    al = max(1e-6, float(np.hypot(*away)))
                    need = 0.034 + 0.36 * sc
                    if dr < need:
                        x, y = (rd[kr] + away / al * need).tolist()
                    if dr < 0.25:
                        face = math.atan2(-away[0], -away[1])
                        # the long side of a house keeps its real direction; only front or back is chosen
                        long_side = model in long_models
                        cands = [heading + (math.pi / 2 if long_side else 0.0) + q * math.pi for q in (0, 1)]
                        heading = min(cands, key=lambda a: abs((a - face + math.pi) % (2 * math.pi) - math.pi))
                    elif model in long_models:
                        heading += math.pi / 2
                placed.append((x, y, sc, model, heading, name))
            by_model = {}
            for q in placed:
                by_model.setdefault(q[3], []).append(q)
            for model, lst in by_model.items():
                a = np.array([(q[0], q[1], q[4], q[2]) for q in lst])
                tint = np.array([palette[int(rs.integers(0, len(palette)))] for _ in lst], np.uint32)
                one = (hand.get('tints') or {}).get(model)       # (the church of Ischgl is pale yellow)
                if one:
                    tint = np.full(len(lst), sr.rgba(one), np.uint32)
                place(model, i, a[:, 0], a[:, 1], a[:, 2], a[:, 3], tint if one or model not in ('churchSpire', 'chapel', 'alpineHut', 'mountainRestaurant') else None)

        # the forest: trees where the real one stands (the phone plants those of a measured site)
        ny, nx = s.Forest.shape
        n_try = 1 if s.ground else 260000 if true else int(min(40000, nx * ny * 0.6))
        tx = s.x0 + rs.random(n_try) * (nx - 1) * CELL; ty = s.y0 + rs.random(n_try) * (ny - 1) * CELL
        ok = (sample(s.Forest, s, tx, ty, 0.0) > 0.55) & (sample(s.Dp, s, tx, ty, 9.0) > (0.04 if true else 0.11)) & (clear_of(tx, ty) < 0.9)
        if rtree is not None and not true:
            ok &= rtree.query(np.stack([tx, ty], axis=1))[0] > 0.1
        ok &= free(tx, ty)
        if s.group in WINTER:
            ok &= sample(s.H, s, tx, ty, 0.0) + s.zmin < tree_line(s)
        for q in placed:
            ok &= np.hypot(tx - q[0], ty - q[1]) > 0.6 * q[2] + 0.03
        if true and not s.ground:
            near = cKDTree(np.concatenate([np.concatenate(real.outlines)] + (street_xy.get(i) or [])))
            dn = near.query(np.stack([tx, ty], axis=1))[0]
            ok &= dn > 0.03
            # deep in the wood the trees stand in clumps of five; along its edges one by one
            deep = ok & (sample(s.Forest, s, tx, ty, 0.0) > 0.8) & (sample(s.Dp, s, tx, ty, 9.0) > 0.07) & (dn > 0.05)
            k = np.nonzero(deep)[0][:8200]
            place('treeClump', i, tx[k], ty[k], rs.random(len(k)) * 6.283, 0.052 * (0.8 + 0.45 * rs.random(len(k))))
            ok &= ~deep
        most = 2600 if true else 700
        tx, ty = tx[ok][:most], ty[ok][:most]
        if len(tx):
            hgt = sample(s.H, s, tx, ty, 0.0)
            lo = (hgt < 450) if not true else (rs.random(len(hgt)) < 0.8)
            tall = 0.42 if true else 1.0
            place('conifer', i, tx[lo], ty[lo], rs.random(int(lo.sum())) * 6.283, tall * 0.10 * (0.8 + 0.4 * rs.random(int(lo.sum()))))
            place('coniferSnowy', i, tx[~lo], ty[~lo], rs.random(int((~lo).sum())) * 6.283, tall * 0.095 * (0.8 + 0.4 * rs.random(int((~lo).sum()))))

        def thin(P, gap, most):
            keep = []
            for q in P:
                if all(math.hypot(q[0] - k[0], q[1] - k[1]) >= gap for k in keep):
                    keep.append(q)
                    if len(keep) >= most:
                        break
            return np.array(keep).reshape(-1, P.shape[1] if len(P) else 2)

        # the furniture of the pistes: snow guns along them, avalanche barriers on the steep sides
        guns = real.points(lambda t: t.get('man_made') == 'snow_cannon')
        if len(guns):
            guns = guns[(clear_of(guns[:, 0], guns[:, 1]) < 0.5) & free(guns[:, 0], guns[:, 1])]
            guns = thin(guns[rs.permutation(len(guns))], 0.16, 140)
            if len(guns):
                place('snowCannon', i, guns[:, 0], guns[:, 1], rs.random(len(guns)) * 6.283, 0.0085 if true else 0.024)
        fences = [(g.mean(0)[0], g.mean(0)[1], math.atan2(g[-1][0] - g[0][0], g[-1][1] - g[0][1]) + math.pi / 2)
                  for g in real.lines(lambda t: t.get('man_made') == 'avalanche_protection' or t.get('barrier') == 'avalanche_protection')]
        if fences:
            fences = np.array(fences)
            fences = fences[(clear_of(fences[:, 0], fences[:, 1]) < 0.8) & (sample(s.Dp, s, fences[:, 0], fences[:, 1], 9.0) > 0.08)]
            fences = thin(fences[rs.permutation(len(fences))], 0.13, 110)
            if len(fences):
                place('avalancheFence', i, fences[:, 0], fences[:, 1], fences[:, 2], 0.045 if true else 0.07)

        # the places with a name: peaks, huts, hamlets, and what was found by hand
        out = []

        def label(name, he, kind, x, y, lift_m=0.0):
            u = exp_map(c[i], pl.e[i], pl.n[i], np.array([x]), np.array([y]), R)
            u /= np.linalg.norm(u, axis=1)[:, None]
            out.append([name, he or '', kind] + [round(float(v), 5) for v in u[0]] + [round(float(surf.height(u)[0] + lift_m) / 1000.0, 4)])

        lift_ends = np.array([ln[2][k] for ln in s.lines if ln[0] == 4 for k in (0, -1)]).reshape(-1, 2)
        seen = set()
        hand_at = []
        for h in hand.get('places') or []:
            if h.get('lat') is None:
                continue
            x, y = real.xy(h['lon'], h['lat'])
            far = clear_of(np.array([x]), np.array([y]))[0]
            if far > 1.0:
                # a landmark down the road from the pistes: only where the planet has free land for it
                if not h.get('far') or far > 6.0:
                    continue
                uf = exp_map(c[i], pl.e[i], pl.n[i], np.array([x]), np.array([y]), R)
                uf /= np.linalg.norm(uf, axis=1)[:, None]
                Ff = pl.fields(uf)
                if Ff['lake'][0] or (Ff['on'][0] and own_clear(s, np.array([x]), np.array([y]))[0] > 1.0):
                    log('%s: no room for %s' % (real.key, h['name']))
                    continue
            if h.get('model'):
                place(h['model'], i, [x], [y], math.radians(h.get('heading', 0.0)), h.get('scale', 0.08), sr.rgba(h.get('colour')) if h.get('colour') else None, h.get('up', 0.0))
            label(h['name'], h.get('he'), {'peak': 0, 'food': 1, 'village': 2}.get(h.get('kind'), 3), x, y, 1000.0 * h.get('scale', 0.0))
            seen.add(h['name'].lower())
            hand_at.append((x, y))
        for q in hand.get('props') or []:
            x, y = real.xy(q['lon'], q['lat'])
            up = q.get('up', 0.0)
            if 'el' in q:                               # (a rock of the mountain: its foot is so many metres above the sea)
                u = exp_map(c[i], pl.e[i], pl.n[i], np.array([x]), np.array([y]), R); u /= np.linalg.norm(u, axis=1)[:, None]
                up = q['el'] - s.zmin - float(surf.height(u)[0])
            place(q['model'], i, [x], [y], math.radians(q.get('heading', 0.0)), q['scale'], sr.rgba(q['colour']) if q.get('colour') else None, up)
            if q.get('label'):
                label(q['name'], q.get('he'), 3, x, y, 1000.0 * q['scale'])
                seen.add(q['name'].lower())
        for q in hand.get('crowds') or []:
            # a crowd: middle, the way it looks, half width and half depth (km), how many, 1 = a party
            x, y = real.xy(q['lon'], q['lat'])
            a = math.radians(q.get('heading', 0.0))
            u = exp_map(c[i], pl.e[i], pl.n[i], np.array([x, x + 0.05 * math.sin(a)]), np.array([y, y + 0.05 * math.cos(a)]), R)
            u /= np.linalg.norm(u, axis=1)[:, None]
            f = u[1] - u[0]; f /= np.linalg.norm(f)
            site_crowds.setdefault(i, []).append([round(float(v), 6) for v in u[0]] + [round(float(v), 4) for v in f] + [q['w'], q['d'], q['n'], 1 if q.get('party') else 0])
        osm = real.osm_places()
        peaks = sorted([q for q in osm if q[0] == 'peak'], key=lambda q: -float((q[4].get('ele') or '0').replace(',', '.').split()[0] or 0) if (q[4].get('ele') or '0').replace(',', '.').split()[0].replace('.', '').isdigit() else 0)
        n_peaks = 0
        for kind, name, x, y, tags in peaks + [q for q in osm if q[0] != 'peak']:
            if name.lower() in seen or clear_of(np.array([x]), np.array([y]))[0] > (0.0 if kind == 'peak' else 0.6):
                continue
            if any(math.hypot(x - q[0], y - q[1]) < 0.22 for q in hand_at):
                continue                                # (already there, under the name found by hand)
            if kind == 'peak':
                if n_peaks >= 14 or not len(lift_ends) or np.hypot(lift_ends[:, 0] - x, lift_ends[:, 1] - y).min() > 0.45:
                    continue
                n_peaks += 1
                ele = (tags.get('ele') or '').split('.')[0]
                label(name + (' ' + ele if ele.isdigit() else ''), '', 0, x, y)
            elif kind == 'food':
                label(name, '', 1, x, y, 40.0)
            elif kind == 'village':
                label(name, (hand.get('he') or {}).get(name) or tags.get('name:he') or '', 2, x, y, 60.0)
            else:
                continue
            seen.add(name.lower())
        site_places[i] = out
        log('%s: %d of %d houses placed, %d trees, %d snow guns, %d avalanche barriers, %d named places' % (
            real.name, n_all if true else len(placed), n_all if true else len(real.buildings()), len(tx), len(guns), len(fences), len(out)))
        return true or len(placed) >= 10

    # a village under every site: chalets around the bottom station, a church under the bigger ones
    for i, s in enumerate(sites):
        if s.real and reality(i, s):
            continue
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
    tiny = 0.3 if all(s.ground for s in sites) else 1.0
    take('ibex', high & (G['hs'] > 450), int(area * 0.004), 0.04 * tiny)
    take('marmot', high & (G['hs'] > 250) & (G['hs'] < 600), int(area * 0.003), 0.022 * tiny)
    take('alpineHut', high & (tiny == 1.0) & (G['hs'] > 300) & (G['dp'] < 0.4), int(area * 0.004), 0.07 * tiny)
    take('wayCross', on_site & (G['hs'] > 0.93 * np.array([x.top for x in sites] + [9e9])[G['idx']]), int(area * 0.004), 0.06 * tiny, 0.1)
    take('stBernard', on_site & (G['dp'] > 0.14) & (G['dp'] < 0.22), int(area * 0.0015), 0.022 * tiny)
    take('snowFort', on_site & (G['dp'] > 0.14) & (G['dp'] < 0.25) & (G['hs'] < 300), int(area * 0.0015), 0.03 * tiny)
    take('sledders', on_site & (G['dp'] > 0.13) & (G['dp'] < 0.2) & (G['hs'] < 250), int(area * 0.002), 0.024 * tiny)
    take('skiRack', on_site & (G['dp'] > 0.12) & (G['dp'] < 0.18) & (G['hs'] < 200), int(area * 0.002), 0.024 * tiny)
    take('snowGroomer', on_site & (G['dp'] > 0.11) & (G['dp'] < 0.16), int(area * 0.002), 0.04 * tiny)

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
        for kind in sorted({hw[0] for hw in hardware}):
            sel = np.array([hw[0] == kind for hw in hardware])
            if sel.any():
                paint = np.array([hw[5] for hw in hardware], np.uint32)[sel]
                if paint.any():
                    tints.setdefault(kind, []).append((sum(len(r) for r in inst.get(kind, [])), paint))
                inst.setdefault(kind, []).append(np.concatenate([U[sel], (np.array([hw[2] for hw in hardware])[sel] / 1000.0)[:, None], hd[sel][:, None],
                                                                 np.array([hw[4] for hw in hardware])[sel][:, None]], axis=1).astype(np.float32))
    if house_rows:
        put('house', np.concatenate(house_rows).view('<u4'))
        log('plain houses: %d roofs in %d quarters' % (sum(len(q) for q in house_rows), len(quarters_out) // 6))
    if wood_rows:
        put('wood', np.concatenate(wood_rows))
        log('woods: %d sites, %.1f MB' % (len(wood_at), sum(len(q) for q in wood_rows) / 1e6))
    if town_v:
        put('town_v', np.concatenate(town_v).view('<u4')); put('town_i', np.concatenate(town_i))
    counts = {}
    for kind, rows in sorted(inst.items()):
        arr = np.concatenate(rows)
        put('inst_' + kind, arr); counts[kind] = len(arr)
        if kind in tints:
            tv = np.zeros(len(arr), np.uint32)
            for at, vals in tints[kind]:
                tv[at:at + len(vals)] = vals
            put('tint_' + kind, tv)
    log('things:', ', '.join('%s %d' % kv for kv in counts.items()))

    # traffic: who drives on which road, from where, how fast (the page moves them)
    traffic = []
    for ri, (path, h, lake, *wide) in enumerate(roads):
        if wide and (wide[0] < 0.1 or len(traffic) > 3600):
            continue                                    # (no traffic in the alleys)
        L = float(np.linalg.norm(np.diff(path, axis=0), axis=1).sum() * R)
        for _ in range(int(rng.poisson(max(0.6, L / 1.1) if not wide else L / (0.5 if wide[0] > 0.15 else 1.6)))):
            u = rng.random()
            kind = 'car' if u < 0.58 else 'camperVan' if u < 0.68 else 'bus' if u < 0.76 else 'truck' if u < 0.84 else 'tractor' if u < 0.89 else 'cyclist' if u < 0.93 else 'motorcycle'
            speed = {'car': 0.10, 'camperVan': 0.075, 'bus': 0.07, 'truck': 0.07, 'tractor': 0.03, 'cyclist': 0.025, 'motorcycle': 0.16}[kind] * (0.8 + 0.4 * rng.random()) * (0.22 if wide else 1.0)
            traffic.append({'r': ri, 'k': kind, 'u': round(float(rng.random()), 4), 'v': round(float(speed), 4), 'd': 1 if rng.random() < 0.5 else -1,
                            'tint': int(rng.integers(0, 6))})

    # the pale mountains: round these sites the bare rock is dolomite, not granite (x, y, z, cosine of how far)
    pale = [[round(float(v), 5) for v in c[i]] + [round(math.cos((s.reach + RIM) / R), 5)] for i, s in enumerate(sites) if sr.KEYS.get(s.id) in PALE]

    meta = {'v': 1, 'group': a.group, 'name': name, 'he': ginfo['he'], 'en': ginfo['en'], 'area': round(area), 'R': round(R, 4), 'n': n,
            'check': [round(float(v), 6) for v in V[len(V) // 3]], 'footprint': round(foot), 'overlap_left': round(worst, 3),
            'layout_iterations': iters, 'water': round(float(F['lake'].mean()), 4), 'mountain': round(float(F['on'].mean()), 4),
            'highest': round(float(F['h'].max())), 'sites': [dict(l, places=site_places.get(k, []), **({'crowds': site_crowds[k]} if k in site_crowds else {}), **({'wood': wood_at[k]} if k in wood_at else {}),
                                        **({'r0': sites[k].r0, 'rn': sites[k].rn} if getattr(sites[k], 'rn', 0) else {})) for k, l in enumerate(labels)], 'traffic': traffic, **({'town': town_r} if town_r else {}), **({'quarters': quarters_out} if quarters_out else {}), 'landmarks': marks, **({'pale': pale} if pale else {}), 'things': counts, 'bin': index}
    with open(os.path.join(OUT, name + '.bin'), 'wb') as fh:
        for b in blobs:
            fh.write(b)
    json.dump(meta, open(os.path.join(OUT, name + '.json'), 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
    if any(s.ground for s in sites):
        import relief
        share = relief.bake(sys.modules[__name__], pl, n, os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'planets', name + '.relief'))
        log('relief: %.0f%% of the planet has more of it than the mesh shows' % (100 * share))
    log('wrote %s.json %d bytes, %s.bin %d bytes' % (name, os.path.getsize(os.path.join(OUT, name + '.json')), name, os.path.getsize(os.path.join(OUT, name + '.bin'))))


if __name__ == '__main__':
    main()
