"""Bakes the picture of the Earth for the globe of Ski-In 2 ("הגלובוס"): v2/app/src/main/assets/globe/globe.webp.

    python -I -X utf8 v2/tools/build_globe.py            (from the repo root)

Reads   data-sources/universe/globe/ne_50m_admin_0_countries.geojson   (Natural Earth, public domain)
Writes  v2/app/src/main/assets/globe/globe.webp   equirectangular 4096 x 2048: longitude -180 at x = 0,
                                                  latitude 90 at y = 0, the same layout as the first app's globe

It is a port of the first app's tools/build_globe.py without what that globe needed and this one does not: no
groups of sites, no id map, no json and no site dots, because the app draws its markers live over the ball.
What is left is a calm, natural Earth on which land and sea are told apart at a glance on a phone:

  sea     deep blue, lighter over the shelf near every coast
  land    muted natural tones by latitude: green in the wet tropics and the temperate belt, tan and ochre in
          the dry subtropics (more so far from the coast), dark green-grey in the boreal belt, tundra above it
  ice     Greenland and Antarctica as snow, and land near the poles fades into it
  lines   faint country borders and a light rim along the coasts
  grain   fine noise over everything, so that nothing is flat when the camera comes close

There is no climate data behind the colours on purpose: the globe is for finding a ski site, not for reading
the land, and a belt by latitude is enough for it to look like the Earth.
"""
import json
import os
import sys

import numpy as np
from PIL import Image, ImageDraw
from scipy import ndimage

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SRC = os.path.join(ROOT, 'data-sources', 'universe', 'globe', 'ne_50m_admin_0_countries.geojson')
OUT = os.path.join(ROOT, 'v2', 'app', 'src', 'main', 'assets', 'globe', 'globe.webp')

# Worked on at this size, stored at half of it: the halving smooths the drawn polygon edges.
W, H = 8192, 4096
# The sizes below were chosen at 4096 wide. Lines grow more slowly than the picture (SL), so that a bigger
# picture gives finer borders rather than fatter ones.
S = W / 4096.0
SL = S ** 0.5
# Columns copied from the other side before blurring or measuring distances, so that the seam at 180 degrees
# does not show (Chukotka, Fiji).
PAD = 256
# The stored picture must stay under this many bytes; the WebP quality is lowered step by step until it does.
MAX_BYTES = 700_000
QUALITY = (88, 84, 80, 76, 72, 68, 64, 60)

# Countries painted as ice.
ICE = {'Greenland', 'Antarctica'}

# Sea: the open ocean and the shelf near the coast, and how far out the shelf reaches (texels at 4096 wide).
DEEP = (0.055, 0.135, 0.270)
SHELF = (0.160, 0.335, 0.450)
SHELF_TEX = 12.0
# An island smaller than this (texels at 4096) gets only a narrow shelf: a broad halo round every speck of the
# Pacific would look like the app's own ice-blue site markers ("נקודה בכחול קרח").
ISLAND_TEX = 40
ISLAND_SHELF_TEX = 2.5
# Land by absolute latitude, degrees: (latitude, wet colour, dry colour). Between two rows the colours blend.
# How dry a place is decides between the two: see DRY_BY_LAT.
BELTS = (
    (0.0, (0.235, 0.355, 0.200), (0.400, 0.400, 0.250)),
    (10.0, (0.270, 0.380, 0.215), (0.520, 0.470, 0.300)),
    (20.0, (0.285, 0.380, 0.220), (0.690, 0.590, 0.400)),
    (28.0, (0.310, 0.390, 0.230), (0.720, 0.610, 0.420)),
    (38.0, (0.310, 0.400, 0.240), (0.560, 0.520, 0.360)),
    (48.0, (0.290, 0.390, 0.240), (0.450, 0.460, 0.310)),
    (55.0, (0.225, 0.330, 0.225), (0.330, 0.380, 0.270)),
    (63.0, (0.205, 0.290, 0.225), (0.260, 0.320, 0.250)),
    (68.0, (0.360, 0.385, 0.330), (0.380, 0.400, 0.340)),
    (72.0, (0.560, 0.570, 0.540), (0.560, 0.570, 0.540)),
)
# How dry land is by absolute latitude (0 wet, 1 dry), before the distance from the sea is taken into account.
DRY_BY_LAT = ((0.0, 0.15), (8.0, 0.20), (15.0, 0.55), (22.0, 0.95), (30.0, 0.85), (38.0, 0.45),
              (48.0, 0.25), (60.0, 0.05), (90.0, 0.0))
# Where a belt by latitude is plainly wrong, a soft patch moves it: (latitude, longitude, radius in degrees,
# change of dryness). The east sides of the continents in the subtropics are wet (monsoon), the hearts of Asia
# and of western North America are dry.
PATCHES = (
    (27.0, 112.0, 11.0, -0.75),      # south and east China
    (20.0, 100.0, 8.0, -0.55),       # Indochina
    (24.0, 88.0, 6.0, -0.55),        # Bengal
    (16.0, 77.0, 6.0, -0.25),        # southern India
    (36.0, 132.0, 7.0, -0.55),       # Korea and Japan
    (33.0, -85.0, 9.0, -0.65),       # the south-east of the United States
    (40.0, -80.0, 8.0, -0.35),       # the east of the United States
    (-25.0, -50.0, 9.0, -0.65),      # southern Brazil
    (-30.0, 151.0, 6.0, -0.55),      # the east coast of Australia
    (-37.0, 146.0, 4.0, -0.40),      # Victoria
    (-30.0, 30.0, 5.0, -0.35),       # Natal
    (45.0, 105.0, 12.0, 0.55),       # Mongolia and the Gobi
    (44.0, 65.0, 13.0, 0.45),        # Kazakhstan and the steppes of Central Asia
    (35.0, 85.0, 9.0, 0.35),         # the Tarim and Tibet
    (38.0, -113.0, 9.0, 0.55),       # the Great Basin and the south-west of the United States
    (-45.0, -68.0, 6.0, 0.45),       # Patagonia
    (-24.0, -69.0, 5.0, 0.55),       # Atacama
)
# Near a coast land is wetter: dryness is scaled from COAST_WET at the shore to 1 this far inland (texels at 4096).
COAST_WET = 0.45
INLAND_TEX = 60.0
# Snow and ice, and the latitudes over which polar land fades into it.
SNOW = (0.900, 0.930, 0.955)
SNOW_FROM, SNOW_TO = 70.0, 80.0


def lerp_rows(x, rows, k):
    """Column k of a table of (x, value...) rows, interpolated at x."""
    xs = np.array([r[0] for r in rows], np.float32)
    return np.interp(x, xs, np.array([r[k] for r in rows], np.float32)).astype(np.float32)


def belt_colour(alat, k):
    """The wet (k = 1) or dry (k = 2) land colour of BELTS at every absolute latitude of a column, (n, 3)."""
    xs = [b[0] for b in BELTS]
    return np.stack([np.interp(alat, xs, [b[k][c] for b in BELTS]) for c in range(3)], -1).astype(np.float32)


def noise(rng, sigma):
    """Smooth noise with mean 0 and deviation 1 that wraps round the globe east to west."""
    n = rng.standard_normal((H, W), dtype=np.float32)
    n = ndimage.gaussian_filter(n, sigma, mode=('nearest', 'wrap'))
    return (n - n.mean()) / n.std()


def wrapped(fn, a):
    """fn applied to a with columns from the other side of the seam, so the result runs across 180 degrees."""
    p = np.concatenate([a[:, -PAD:], a, a[:, :PAD]], axis=1)
    return fn(p)[:, PAD:-PAD]


def main():
    sys.stdout.reconfigure(encoding='utf-8')
    os.makedirs(os.path.dirname(OUT), exist_ok=True)

    # ---- which country every texel is (0 = sea)
    feats = json.load(open(SRC, encoding='utf-8'))['features']
    polys = []
    ice_ids = set()
    for k, f in enumerate(feats):
        if f['properties']['NAME'] in ICE:
            ice_ids.add(k + 1)
        g = f['geometry']
        for poly in ([g['coordinates']] if g['type'] == 'Polygon' else g['coordinates']):
            ring = np.array(poly[0])
            area = 0.5 * abs(np.dot(ring[:-1, 0], ring[1:, 1]) - np.dot(ring[1:, 0], ring[:-1, 1]))
            polys.append((area, k + 1, ring))
    img = Image.new('I', (W, H), 0)
    dr = ImageDraw.Draw(img)
    for area, cid, ring in sorted(polys, key=lambda t: -t[0]):       # the small ones on top of the big ones
        pts = [((x + 180.0) / 360.0 * W, (90.0 - y) / 180.0 * H) for x, y in ring]
        if len(pts) >= 3:
            dr.polygon(pts, fill=cid)
    country = np.array(img, dtype=np.int32)
    del img, dr
    land = country > 0
    ice = np.isin(country, list(ice_ids))

    lat = (90.0 - (np.arange(H, dtype=np.float32) + 0.5) / H * 180.0)[:, None]
    alat = np.abs(lat)
    rng = np.random.default_rng(11)
    fine = noise(rng, 0.8 * S)          # the grain seen close up
    mid = noise(rng, 5.0 * S)           # soft mottling of the land and the sea
    broad = noise(rng, 40.0 * S)        # patches the size of a region, so that a belt is not one flat colour

    coast = wrapped(ndimage.distance_transform_edt, ~land).astype(np.float32)     # sea texels: to the land
    lab, n_lab = ndimage.label(land)
    sizes = np.bincount(lab.ravel())
    big = (sizes >= ISLAND_TEX * S * S)[lab] & land
    del lab
    coast_big = wrapped(ndimage.distance_transform_edt, ~big).astype(np.float32)  # sea texels: to land that is not a speck
    inland = wrapped(ndimage.distance_transform_edt, land).astype(np.float32)     # land texels: to the sea

    # ---- sea
    shelf = np.maximum(np.exp(-coast_big / (SHELF_TEX * S)), np.exp(-coast / (ISLAND_SHELF_TEX * S)))[:, :, None]
    rgb = np.array(DEEP, np.float32) + (np.array(SHELF, np.float32) - np.array(DEEP, np.float32)) * shelf
    rgb *= (1.0 + 0.025 * mid + 0.015 * fine)[:, :, None]
    # the polar seas a little greyer and lighter, as they look under a low sun
    rgb += (0.05 * np.clip((alat - 55.0) / 30.0, 0, 1))[:, :, None].astype(np.float32)
    del shelf, coast, coast_big, big

    # ---- land
    dry = lerp_rows(alat, DRY_BY_LAT, 1)
    dry = dry * (COAST_WET + (1.0 - COAST_WET) * np.clip(inland / (INLAND_TEX * S), 0, 1))
    lon = ((np.arange(W, dtype=np.float32) + 0.5) / W * 360.0 - 180.0)[None, :]
    for plat, plon, rad, delta in PATCHES:
        dlon = (lon - plon + 180.0) % 360.0 - 180.0
        d2 = ((lat - plat) ** 2 + (dlon * np.cos(np.radians(plat))) ** 2) / (rad * rad)
        dry = dry + delta * np.exp(-d2).astype(np.float32)
    dry = np.clip(dry + 0.10 * broad, 0, 1)
    wet = belt_colour(alat[:, 0], 1)[:, None, :]
    dryc = belt_colour(alat[:, 0], 2)[:, None, :]
    ground = wet + (dryc - wet) * dry[:, :, None]
    ground *= (1.0 + 0.045 * broad + 0.035 * mid + 0.030 * fine)[:, :, None]
    # polar land fades into snow, and the two ice countries are snow outright
    snow = np.clip((alat - SNOW_FROM) / (SNOW_TO - SNOW_FROM), 0, 1) + np.zeros((1, W), np.float32)
    snow = np.where(ice, 1.0, snow).astype(np.float32)
    snow_c = np.array(SNOW, np.float32) * (1.0 + 0.020 * mid + 0.015 * fine)[:, :, None]
    ground = ground + (snow_c - ground) * snow[:, :, None]
    del snow_c, dry
    rgb = np.where(land[:, :, None], ground, rgb)
    del ground

    # ---- lines: faint country borders, a light rim along the coasts
    edge = np.zeros(country.shape, bool)
    edge[:, 1:] |= country[:, 1:] != country[:, :-1]
    edge[1:, :] |= country[1:, :] != country[:-1, :]
    border = wrapped(lambda a: ndimage.gaussian_filter(a, 0.8 * SL), (edge & land).astype(np.float32))
    border = np.where(snow > 0.5, border * 0.5, border)        # on the ice a border is a hint, not a line
    rgb *= (1.0 - 0.20 * np.clip(border * 2.5, 0, 1))[:, :, None]
    rim = (np.exp(-inland / (1.8 * SL)) * land).astype(np.float32) * (1.0 - snow)
    rgb += 0.075 * rim[:, :, None]
    # a dark hairline on the sea side of every coast makes the land stand out even where both are dim
    sea_line = wrapped(lambda a: ndimage.gaussian_filter(a, 0.9 * SL), (edge & ~land | ndimage.binary_dilation(land) & ~land).astype(np.float32))
    rgb *= (1.0 - 0.18 * np.clip(sea_line * 2.0, 0, 1))[:, :, None]
    del border, rim, sea_line, edge, inland

    pic = Image.fromarray((np.clip(rgb, 0, 1) * 255 + 0.5).astype(np.uint8), 'RGB')
    del rgb
    pic = pic.resize((W // 2, H // 2), Image.LANCZOS)
    for q in QUALITY:
        pic.save(OUT, quality=q, method=6)
        size = os.path.getsize(OUT)
        print('quality %d: %d bytes' % (q, size))
        if size <= MAX_BYTES:
            break
    else:
        raise SystemExit('the picture stays over %d bytes even at quality %d' % (MAX_BYTES, QUALITY[-1]))
    print('wrote %s (%d x %d, %d bytes)' % (OUT, W // 2, H // 2, size))


if __name__ == '__main__':
    main()
