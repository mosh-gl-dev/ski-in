"""The real ground round every site of a group, sampled from satellites.

For each site a window of its surroundings is read (nothing else is downloaded: the files are cloud
optimised, so only the needed tiles of them travel):

  height  Copernicus DEM GLO-30, 30 m, metres above the sea           (c) DLR / Airbus, provided by ESA
  cover   ESA WorldCover 2021 v200, 10 m: tree, grass, rock, ice, water...   (c) ESA WorldCover, CC BY 4.0

Output: data-sources/ground/<site id>.npz with
  h      int16 (ny, nx)  height, m, every STEP metres
  cover  uint8 (ny, nx)  the commonest class in the cell (WorldCover codes)
  tree   uint8 (ny, nx)  share of trees, 0..255
  bare   uint8 (ny, nx)  share of rock and bare ground, 0..255
  x0, y0, step           km in the site's own plane (x east, y north of lon0, lat0); row 0 is the south

Run (needs rasterio, so in its own environment):
  data-sources/pyenv/Scripts/python tools/fetch_ground.py at
"""
import concurrent.futures as cf
import math, os, sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_planet as bp  # noqa: E402

OUT = os.path.join(bp.ROOT, 'data-sources', 'ground')
STEP = 0.025            # km
MARGIN = 3.6            # km round the pistes and the towns
DEM = '/vsicurl/https://copernicus-dem-30m.s3.amazonaws.com/{n}/{n}.tif'
# over Armenia and Azerbaijan the DEM is not given out: there SRTM (NASA, 30 m, public domain) from the terrain tiles of AWS
SRTM = 'https://elevation-tiles-prod.s3.amazonaws.com/skadi/{a}/{a}{b}.hgt.gz'
COVER = '/vsicurl/https://esa-worldcover.s3.eu-central-1.amazonaws.com/v200/2021/map/ESA_WorldCover_10m_2021_v200_{}_Map.tif'
TREE, BARE = 10, 60


def ns(v):
    return ('N%02d' if v >= 0 else 'S%02d') % abs(v)


def ew(v):
    return ('E%03d' if v >= 0 else 'W%03d') % abs(v)


def window(url, lon0, lat0, lon1, lat1):
    """The pixels of a file inside a box: (array, lon of the first column's middle, lat of the first row's middle, steps)."""
    import rasterio
    from rasterio.windows import Window
    with rasterio.open(url) as f:
        t = f.transform
        c0 = max(0, int((lon0 - t.c) / t.a) - 2); c1 = min(f.width, int((lon1 - t.c) / t.a) + 3)
        r0 = max(0, int((lat1 - t.f) / t.e) - 2); r1 = min(f.height, int((lat0 - t.f) / t.e) + 3)
        if c1 <= c0 or r1 <= r0:
            return None
        a = f.read(1, window=Window(c0, r0, c1 - c0, r1 - r0))
        return a, t.c + (c0 + 0.5) * t.a, t.f + (r0 + 0.5) * t.e, t.a, t.e


def srtm(la, lo, lon0, lat0, lon1, lat1):
    """The same of one degree of SRTM (3601 x 3601, big-endian int16, from the north-west corner)."""
    import gzip, urllib.request
    raw = urllib.request.urlopen(urllib.request.Request(SRTM.format(a=ns(la), b=ew(lo)), headers={'User-Agent': 'map-research-script/0.1'}), timeout=120).read()
    a = np.frombuffer(gzip.decompress(raw), '>i2').astype(np.float32)
    n = int(math.sqrt(len(a))); a = a.reshape(n, n).copy(); d = 1.0 / (n - 1)
    if (a < -1000).any():
        from scipy import ndimage
        a = a[tuple(ndimage.distance_transform_edt(a < -1000, return_distances=False, return_indices=True))]
    c0, c1 = max(0, int((lon0 - lo) / d) - 2), min(n, int((lon1 - lo) / d) + 3)
    r0, r1 = max(0, int((la + 1 - lat1) / d) - 2), min(n, int((la + 1 - lat0) / d) + 3)
    return (a[r0:r1, c0:c1], lo + c0 * d, la + 1 - r0 * d, d, -d) if c1 > c0 and r1 > r0 else None


def site_window(s):
    P = np.concatenate([ln[2] for ln in s.lines])
    tw = s.real.towns() if s.real else []
    lo = np.min([P.min(0)] + [(x - r, y - r) for x, y, r in tw], axis=0) - MARGIN
    hi = np.max([P.max(0)] + [(x + r, y + r) for x, y, r in tw], axis=0) + MARGIN
    return lo, hi


def fetch(s):
    path = os.path.join(OUT, s.id + '.npz')
    if os.path.exists(path):
        return s.title, 'kept'
    from scipy import ndimage
    lo, hi = site_window(s)
    nx, ny = int((hi[0] - lo[0]) / STEP) + 1, int((hi[1] - lo[1]) / STEP) + 1
    kx = math.cos(math.radians(s.lat0)) * 111.32
    lon = s.lon0 + (lo[0] + np.arange(nx) * STEP) / kx; lat = s.lat0 + (lo[1] + np.arange(ny) * STEP) / 111.2
    box = (lon[0] - 0.002, lat[0] - 0.002, lon[-1] + 0.002, lat[-1] + 0.002)
    LON, LAT = np.meshgrid(lon, lat)
    h = np.full((ny, nx), np.nan)
    for la in range(math.floor(box[1]), math.floor(box[3]) + 1):
        for lo_ in range(math.floor(box[0]), math.floor(box[2]) + 1):
            n = 'Copernicus_DSM_COG_10_%s_00_%s_00_DEM' % (ns(la), ew(lo_))
            try:
                q = window(DEM.format(n=n), *box)
            except Exception as e:
                if '404' not in str(e) and 'does not exist' not in str(e) and 'not recognized' not in str(e):
                    raise
                q = srtm(la, lo_, *box)
            if q is None:
                continue
            a, x0, y0, dx, dy = q
            c, r = (LON - x0) / dx, (LAT - y0) / dy
            m = (c >= -1.5) & (r >= -1.5) & (c <= a.shape[1] + 0.5) & (r <= a.shape[0] + 0.5) & np.isnan(h)
            h[m] = ndimage.map_coordinates(a.astype(np.float32), [r[m], c[m]], order=1, mode='nearest')
    # the cover: how many of the 10 m pixels of a cell are of each kind
    kinds = [10, 20, 30, 40, 50, 60, 70, 80, 90, 95, 100]
    cnt = np.zeros((len(kinds), ny, nx), np.float32)
    for la in range(math.floor(box[1] / 3) * 3, math.floor(box[3] / 3) * 3 + 1, 3):
        for lo_ in range(math.floor(box[0] / 3) * 3, math.floor(box[2] / 3) * 3 + 1, 3):
            q = window(COVER.format(ns(la) + ew(lo_)), *box)
            if q is None:
                continue
            a, x0, y0, dx, dy = q
            ix = np.round(((x0 + np.arange(a.shape[1]) * dx - s.lon0) * kx - lo[0]) / STEP).astype(int)
            iy = np.round(((y0 + np.arange(a.shape[0]) * dy - s.lat0) * 111.2 - lo[1]) / STEP).astype(int)
            okx, oky = (ix >= 0) & (ix < nx), (iy >= 0) & (iy < ny)
            a = a[np.ix_(oky, okx)]
            flat = (iy[oky][:, None] * nx + ix[okx][None, :]).ravel()
            for k, v in enumerate(kinds):
                cnt[k] += np.bincount(flat, weights=(a == v).ravel(), minlength=nx * ny).reshape(ny, nx)
    tot = np.maximum(cnt.sum(0), 1)
    cover = np.array(kinds, np.uint8)[cnt.argmax(0)]
    cover[cnt.sum(0) == 0] = 0
    if np.isnan(h).any():
        return s.title, 'HOLES %d' % np.isnan(h).sum()
    np.savez_compressed(path, h=np.round(h).astype(np.int16), cover=cover, tree=np.round(cnt[0] / tot * 255).astype(np.uint8),
                        bare=np.round(cnt[5] / tot * 255).astype(np.uint8), x0=lo[0], y0=lo[1], step=STEP, lon0=s.lon0, lat0=s.lat0)
    return s.title, '%dx%d, %d..%d m, trees %.0f%% rock %.0f%% ice %.1f%%' % (
        nx, ny, h.min(), h.max(), 100 * (cnt[0] / tot).mean(), 100 * (cnt[5] / tot).mean(), 100 * (cnt[6] / tot).mean())


def main():
    sys.stdout.reconfigure(encoding='utf-8')
    os.makedirs(OUT, exist_ok=True)
    os.environ.update(GDAL_DISABLE_READDIR_ON_OPEN='EMPTY_DIR', CPL_VSIL_CURL_ALLOWED_EXTENSIONS='.tif', GDAL_HTTP_MAX_RETRY='5', GDAL_HTTP_RETRY_DELAY='2')
    _, _, sites = bp.load_sites(sys.argv[1])
    only = set(sys.argv[2:])
    sites = [s for s in sites if not only or s.id in only]
    bad = 0
    with cf.ThreadPoolExecutor(6) as ex:
        fs = {ex.submit(fetch, s): s for s in sites}
        for k, f in enumerate(cf.as_completed(fs)):
            try:
                t, r = f.result()
                if r.startswith('HOLES'):
                    bad += 1
            except Exception as e:
                t, r = fs[f].title, 'FAILED %s' % str(e)[:160]; bad += 1
            print('%3d/%d  %-44s %s' % (k + 1, len(sites), t[:44], r), flush=True)
    print('bad: %d' % bad)


if __name__ == '__main__':
    main()
