"""The height of every building of the French sites, and what its walls and roof are made of, as the IGN measured them
from the air: BD TOPO, theme batiment, (c) IGN, Licence Ouverte 2.0.   https://data.geopf.fr/wfs

Output: data-sources/ign/<site id>.pkl = list of (lon array, lat array, height of the walls m, rise of the roof m or None,
        floors or 0, wall code, roof code, kind, use, light)
        wall / roof code: the first digit counts - walls 1 stone 2 burrstone 3 concrete 4 brick 5 block 6 wood, roofs 1 tile 2 slate 3 zinc 4 concrete

Run:  python -I -X utf8 tools/fetch_ign.py fr [site id ...]
"""
import concurrent.futures as cf
import gzip, json, math, os, pickle, sys, time, urllib.parse, urllib.request

import numpy as np
from scipy import ndimage

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_planet as bp  # noqa: E402

OUT = os.path.join(bp.ROOT, 'data-sources', 'ign')
URL = 'https://data.geopf.fr/wfs/ows?'
PAGE = 5000
TILE = 1.5              # km
REACH = 1.9             # as tools/fetch_osm.py


def get(box, start):
    q = {'SERVICE': 'WFS', 'VERSION': '2.0.0', 'REQUEST': 'GetFeature', 'TYPENAMES': 'BDTOPO_V3:batiment', 'OUTPUTFORMAT': 'application/json', 'SRSNAME': 'EPSG:4326',
         'PROPERTYNAME': 'geometrie,cleabs,hauteur,nombre_d_etages,materiaux_des_murs,materiaux_de_la_toiture,nature,usage_1,construction_legere,altitude_minimale_sol,altitude_maximale_toit,etat_de_l_objet',
         'BBOX': '%.6f,%.6f,%.6f,%.6f,urn:ogc:def:crs:EPSG::4326' % box, 'COUNT': PAGE, 'STARTINDEX': start, 'SORTBY': 'cleabs'}
    for k in range(6):
        try:
            r = urllib.request.urlopen(urllib.request.Request(URL + urllib.parse.urlencode(q), headers={'User-Agent': 'map-research-script/0.1', 'Accept-Encoding': 'gzip'}), timeout=120)
            b = r.read()
            if r.headers.get('Content-Encoding') == 'gzip':
                b = gzip.decompress(b)
            return json.loads(b)['features']
        except Exception as e:
            if k == 5:
                raise
            time.sleep(4 * (k + 1))


def tiles(s):
    """The squares of the site that hold anything within REACH of its pistes, lifts, towns and valleys: (x, y) corners, km."""
    P = np.concatenate([bp.densify(ln[2], ln[3], 0.1)[0] for ln in s.lines])
    tw = s.real.towns() if s.real else []
    lo = np.min([P.min(0)] + [(x - r, y - r) for x, y, r in tw], axis=0) - REACH; hi = np.max([P.max(0)] + [(x + r, y + r) for x, y, r in tw], axis=0) + REACH
    st = 0.1; nx, ny = ((hi - lo) / st).astype(int) + 1
    g = np.ones((ny, nx), bool); g[((P[:, 1] - lo[1]) / st).astype(int), ((P[:, 0] - lo[0]) / st).astype(int)] = False
    near = ndimage.distance_transform_edt(g) * st < REACH
    yy, xx = np.mgrid[0:ny, 0:nx]; X, Y = lo[0] + xx * st, lo[1] + yy * st
    for x, y, r in tw:
        near |= np.hypot(X - x, Y - y) < r + 0.3
    if s.land is not None:
        near |= bp.land_mask(s.land, lo[0], lo[1], nx, ny, st)
    return sorted({(round(float(math.floor(x / TILE) * TILE), 3), round(float(math.floor(y / TILE) * TILE), 3)) for x, y in zip(X[near], Y[near])})


def fetch(s):
    path = os.path.join(OUT, s.id + '.pkl')
    if os.path.exists(path):
        return s.title, 'kept'
    kx = math.cos(math.radians(s.lat0)) * 111.32
    seen, out = set(), []
    for x, y in tiles(s):
        box = (s.lat0 + y / 111.2, s.lon0 + x / kx, s.lat0 + (y + TILE) / 111.2, s.lon0 + (x + TILE) / kx)
        start = 0
        while True:
            fs = get(box, start)
            for f in fs:
                p = f['properties']
                if p['cleabs'] in seen or p.get('etat_de_l_objet') not in (None, 'En service', 'En construction'):
                    continue
                seen.add(p['cleabs'])
                g = f['geometry']
                for poly in (g['coordinates'] if g['type'] == 'MultiPolygon' else [g['coordinates']]):
                    r = np.array(poly[0], float)
                    h = p.get('hauteur') or 0.0
                    rise = None
                    if h and p.get('altitude_maximale_toit') and p.get('altitude_minimale_sol'):
                        rise = p['altitude_maximale_toit'] - p['altitude_minimale_sol'] - h
                    out.append((r[:, 0], r[:, 1], float(h), rise, int(p.get('nombre_d_etages') or 0), p.get('materiaux_des_murs') or '', p.get('materiaux_de_la_toiture') or '',
                                p.get('nature') or '', p.get('usage_1') or '', bool(p.get('construction_legere'))))
            if len(fs) < PAGE:
                break
            start += PAGE
    pickle.dump(out, open(path, 'wb'), protocol=4)
    H = np.array([q[2] for q in out if q[2] > 0] or [0])
    return s.title, '%d buildings, %.0f%% with a height (middle %.1f, highest %.0f m), %.0f%% with materials' % (
        len(out), 100 * len(H) / max(1, len(out)), np.median(H), H.max(), 100 * np.mean([bool(q[5]) for q in out]) if out else 0)


def main():
    sys.stdout.reconfigure(encoding='utf-8')
    os.makedirs(OUT, exist_ok=True)
    _, _, sites = bp.load_sites(sys.argv[1])
    only = set(sys.argv[2:])
    sites = [s for s in sites if not only or s.id in only]
    bad = 0
    with cf.ThreadPoolExecutor(4) as ex:
        fs = {ex.submit(fetch, s): s for s in sites}
        for k, f in enumerate(cf.as_completed(fs)):
            try:
                t, r = f.result()
            except Exception as e:
                t, r = fs[f].title, 'FAILED %s' % str(e)[:160]; bad += 1
            print('%3d/%d  %-44s %s' % (k + 1, len(sites), t[:44], r), flush=True)
    print('bad: %d' % bad)


if __name__ == '__main__':
    main()
