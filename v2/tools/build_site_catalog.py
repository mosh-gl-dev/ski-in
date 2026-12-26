"""Builds the site catalogue of Ski-In 2: v2/app/src/main/assets/sites/sites.bin.

    python -I -X utf8 v2/tools/build_site_catalog.py            (from the repo root)

It reads two assets of the first app and changes neither:
  app/src/main/assets/resort_sites.json.gz   the sites (tools/build_resort_groups.py)
  app/src/main/assets/resorts_world.skibin   the outline of every ski area (tools/pack_resorts.py)

A site's outline is the outlines of its areas, each thinned to SIMPLIFY_M. An area with no outline gives its
box. The app adds the margin itself ("שטח האתר": the outline and 2 km), so the outline here is the bare one.

The file, all numbers big-endian (java.io.DataInputStream), read by core/sites/SiteCatalog.kt:

    "SKSC"  u8 version (2)  i32 number of sites  u16 UNIT_M
    per site:
      6 bytes   id (the 12 hex digits of the first app's site id)
      u16 + UTF-8   name in English (or the local name)
      u16 + UTF-8   name in Hebrew, empty when there is none
      u8 + 2 bytes each   countries (ISO 3166 alpha-2)
      i32 i32   centre: latitude and longitude in 1e-5 degrees
      u8        number of outline polygons
      per polygon:  u8 number of points, then per point  i16 east  i16 north,
                    in UNIT_M metres from the centre (flat ground around the centre, EARTH_R_M)
      u16       piste km times 10, clamped to 65535 ("ק״מ מסלולים" of the globe's site card)
      u16       number of lifts
      i16 i16   lowest and highest point of the site, metres ("גובה הפסגה" is the highest)
    A field the first app's catalogue does not have is written as 0.

Version 1 had no fields after the outline; SiteCatalog.kt still reads it (they stay 0 there).
"""
import gzip
import json
import math
import os
import struct
import sys
import zlib

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SITES = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'resort_sites.json.gz')
AREAS = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'resorts_world.skibin')
OUT = os.path.join(ROOT, 'v2', 'app', 'src', 'main', 'assets', 'sites', 'sites.bin')

# A site is kept when it has at least this much piste or this many lifts. The first app's list hides the
# rest (a single village tow) for the same reason: nobody travels to them, and each one would wake the
# recording within 100 km of it.
MIN_KM = 1.0
MIN_LIFTS = 2
# An outline point may move this far when the outline is thinned, metres. The app's margin is 2,000.
SIMPLIFY_M = 150.0
# Outline coordinates are whole multiples of this, metres.
UNIT_M = 50
# The version of the file this script writes.
VERSION = 2
# The same radius as Geo.EARTH_R_M in core/sites/Geo.kt.
EARTH_R_M = 6_371_000.0
M_PER_DEG = EARTH_R_M * math.pi / 180.0


def read_areas(path):
    """id -> (box, rings) of every area of the world index. Rings are [lat, lon, lat, lon, ...]."""
    d = gzip.open(path).read()
    o = [0]

    def u(fmt):
        v = struct.unpack_from('>' + fmt, d, o[0])
        o[0] += struct.calcsize('>' + fmt)
        return v

    def s():
        n, = u('H')
        b = d[o[0]:o[0] + n]
        o[0] += n
        return b.decode('utf-8')

    if d[:4] != b'SKIR':
        raise SystemExit('not a resort index: ' + path)
    o[0] = 4
    ver, n = u('Bi')
    if ver != 1:
        raise SystemExit('unknown index version %d' % ver)
    out = {}
    for _ in range(n):
        i = s()
        for _ in range(6):
            s()
        u('BBfH')
        u('8H')
        u('hh')
        lat, lon, w, so, e, no = [v / 1e5 for v in u('6i')]
        rings = []
        for _ in range(u('B')[0]):
            pn, = u('H')
            rings.append([v / 1e5 for v in u('%di' % (pn * 2))])
        out[i] = ((min(w, e), min(so, no), max(w, e), max(so, no)), [r for r in rings if len(r) >= 6])
    return out


def ring_order(areas):
    """True when the rings are stored latitude first. Decided from the data: a ring lies inside its box."""
    lat_first = lon_first = 0
    for (w, s, e, n), rings in areas.values():
        for r in rings:
            a, b = r[0], r[1]
            if s - 0.01 <= a <= n + 0.01 and w - 0.01 <= b <= e + 0.01:
                lat_first += 1
            if s - 0.01 <= b <= n + 0.01 and w - 0.01 <= a <= e + 0.01:
                lon_first += 1
    return lat_first >= lon_first


def thin(pts, tol):
    """Douglas-Peucker on a closed ring of (x, y) metres."""
    if len(pts) > 1 and pts[0] == pts[-1]:
        pts = pts[:-1]
    if len(pts) <= 3:
        return pts
    # split the ring at its two farthest-apart points, thin each half
    a = 0
    b = max(range(len(pts)), key=lambda k: (pts[k][0] - pts[0][0]) ** 2 + (pts[k][1] - pts[0][1]) ** 2)

    def dp(seg):
        if len(seg) <= 2:
            return seg
        (x1, y1), (x2, y2) = seg[0], seg[-1]
        dx, dy = x2 - x1, y2 - y1
        ln = math.hypot(dx, dy)
        best, far = -1.0, 0
        for k in range(1, len(seg) - 1):
            px, py = seg[k]
            d = math.hypot(px - x1, py - y1) if ln == 0 else abs(dy * (px - x1) - dx * (py - y1)) / ln
            if d > best:
                best, far = d, k
        if best <= tol:
            return [seg[0], seg[-1]]
        return dp(seg[:far + 1])[:-1] + dp(seg[far:])

    one = dp(pts[a:b + 1])
    two = dp(pts[b:] + [pts[a]])
    return one[:-1] + two[:-1]


def main():
    sys.stdout.reconfigure(encoding='utf-8')
    cat = json.load(gzip.open(SITES))
    areas = read_areas(AREAS)
    lat_first = ring_order(areas)
    buf, kept, n_poly, n_pts, n_box = [], 0, 0, 0, 0
    for s in cat['sites']:
        if s.get('k', 0) < MIN_KM and s.get('n', 0) < MIN_LIFTS:
            continue
        lat0, lon0 = s['la'], s['ln']
        kx = math.cos(math.radians(lat0)) * M_PER_DEG

        def flat(lat, lon):
            dl = (lon - lon0 + 540.0) % 360.0 - 180.0
            return (dl * kx, (lat - lat0) * M_PER_DEG)

        polys = []
        for a in s['r']:
            box, rings = areas[a]
            if not rings:
                w, so, e, no = box
                rings = [[so, w, so, e, no, e, no, w]] if lat_first else [[w, so, e, so, e, no, w, no]]
                n_box += 1
            for r in rings:
                pts = [flat(r[k], r[k + 1]) if lat_first else flat(r[k + 1], r[k]) for k in range(0, len(r), 2)]
                q = []
                for x, y in thin(pts, SIMPLIFY_M):
                    p = (int(round(x / UNIT_M)), int(round(y / UNIT_M)))
                    if not q or q[-1] != p:
                        q.append(p)
                if len(q) > 1 and q[0] == q[-1]:
                    q.pop()
                polys.append(q)
        if not polys:
            polys = [[(0, 0)]]
        if len(polys) > 255 or any(len(p) > 255 for p in polys):
            raise SystemExit('outline too long: ' + s['t'])
        sid = bytes.fromhex(s['i'])
        if len(sid) != 6:
            raise SystemExit('bad site id: ' + s['i'])
        en, he = s['t'].encode('utf-8'), s.get('h', '').encode('utf-8')
        cc = [c.encode('ascii') for c in s.get('c', []) if len(c) == 2]
        buf.append(sid + struct.pack('>H', len(en)) + en + struct.pack('>H', len(he)) + he)
        buf.append(struct.pack('>B', len(cc)) + b''.join(cc))
        buf.append(struct.pack('>iiB', int(round(lat0 * 1e5)), int(round(lon0 * 1e5)), len(polys)))
        for p in polys:
            buf.append(struct.pack('>B', len(p)))
            for x, y in p:
                if not (-32768 <= x <= 32767 and -32768 <= y <= 32767):
                    raise SystemExit('outline too far from the centre: ' + s['t'])
                buf.append(struct.pack('>hh', x, y))
            n_pts += len(p)
        n_poly += len(polys)
        km10 = min(65535, max(0, int(round(s.get('k', 0.0) * 10))))
        lifts = min(65535, max(0, int(s.get('n', 0))))
        low = max(-32768, min(32767, int(round(s.get('lo', 0)))))
        top = max(-32768, min(32767, int(round(s.get('hi', 0)))))
        buf.append(struct.pack('>HHhh', km10, lifts, low, top))
        kept += 1
    raw = b'SKSC' + struct.pack('>BiH', VERSION, kept, UNIT_M) + b''.join(buf)
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, 'wb') as fh:
        fh.write(raw)
    print('sites %d of %d, polygons %d (%d from a box), points %d' % (kept, len(cat['sites']), n_poly, n_box, n_pts))
    print('%s: %d bytes, about %d bytes inside the APK (deflate)' % (OUT, len(raw), len(zlib.compress(raw, 9))))


if __name__ == '__main__':
    main()
