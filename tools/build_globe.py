#!/usr/bin/env python3
"""The globe on which a region is chosen: the real continents, painted by our groups of ski sites.

    python -I -X utf8 tools/build_globe.py

Reads   data-sources/universe/globe/ne_50m_admin_0_countries.geojson   (Natural Earth, public domain)
        app/src/main/assets/resort_sites.json.gz                       (the sites and their groups)
Writes  app/src/main/assets/globe/globe.webp       the picture, equirectangular 4096 x 2048
        app/src/main/assets/globe/globe_id.png     which group every texel belongs to (0 = none, k = group k-1)
        app/src/main/assets/globe/globe.json       per group: id, names, where its label stands, colour, sites, km

A country that has ski sites belongs to the group of its sites; a country whose sites are in several
groups (USA, Canada, Japan, Russia) is cut where the nearest site changes its group. Land without
ski sites stays grey: there is nothing to open there.
"""
import colorsys
import gzip
import json
import math
import os
import sys

import numpy as np
from PIL import Image, ImageDraw, ImageFilter
from scipy import ndimage
from scipy.spatial import cKDTree

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'data-sources', 'universe', 'globe', 'ne_50m_admin_0_countries.geojson')
SITES = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'resort_sites.json.gz')
OUT = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'globe')
W, H = 8192, 4096          # worked on at this size, the picture is stored at half of it
S = W / 4096.0             # the sizes below were chosen at 4096: lines and dots grow more slowly than the picture,
SL = S ** 0.5              # so that zooming in on the globe shows finer borders and smaller dots
ICE = {'AQ', 'GL'}


def xyz(lat, lon):
    la, lo = np.radians(lat), np.radians(lon)
    return np.stack([np.cos(la) * np.cos(lo), np.cos(la) * np.sin(lo), np.sin(la)], axis=-1)


def main():
    sys.stdout.reconfigure(encoding='utf-8')
    os.makedirs(OUT, exist_ok=True)
    cat = json.load(gzip.open(SITES, 'rt', encoding='utf-8'))
    groups = cat['groups']
    gi = {g['id']: k for k, g in enumerate(groups)}
    sites = [s for s in cat['sites'] if s.get('g') and s['g'][0] in gi and ('la' in s)]

    # ---- which country every texel is
    feats = json.load(open(SRC, encoding='utf-8'))['features']
    polys = []
    for f in feats:
        p = f['properties']
        cc = p['ISO_A2'] if p['ISO_A2'] != '-99' else p.get('ISO_A2_EH', '-99')
        if cc == '-99':
            cc = {'N. Cyprus': 'CY', 'Somaliland': 'SO'}.get(p['NAME'], 'ZZ')
        g = f['geometry']
        for poly in ([g['coordinates']] if g['type'] == 'Polygon' else g['coordinates']):
            ring = np.array(poly[0])
            area = 0.5 * abs(np.dot(ring[:-1, 0], ring[1:, 1]) - np.dot(ring[1:, 0], ring[:-1, 1]))
            polys.append((area, cc, ring))
    ccs = sorted({c for _, c, _ in polys})
    ci = {c: k + 1 for k, c in enumerate(ccs)}
    img = Image.new('I', (W, H), 0)
    dr = ImageDraw.Draw(img)
    for area, cc, ring in sorted(polys, key=lambda t: -t[0]):       # the small ones on top of the big ones
        pts = [((x + 180.0) / 360.0 * W, (90.0 - y) / 180.0 * H) for x, y in ring]
        if len(pts) >= 3:
            dr.polygon(pts, fill=ci[cc])
    country = np.array(img, dtype=np.int32)
    land = country > 0

    # ---- which group every texel is
    by_cc = {}
    for s in sites:
        for c in s.get('c', []):
            by_cc.setdefault(c, []).append(s)
    yy, xx = np.mgrid[0:H, 0:W]
    lat = 90.0 - (yy + 0.5) / H * 180.0
    lon = (xx + 0.5) / W * 360.0 - 180.0
    gid = np.zeros((H, W), np.uint8)
    for cc, ss in by_cc.items():
        if cc not in ci or cc in ICE:
            continue
        m = country == ci[cc]
        if not m.any():
            continue
        gs = sorted({gi[s['g'][0]] for s in ss})
        if len(gs) == 1:
            gid[m] = gs[0] + 1
        else:
            tree = cKDTree(xyz(np.array([s['la'] for s in ss]), np.array([s['ln'] for s in ss])))
            _, near = tree.query(xyz(lat[m], lon[m]))
            gid[m] = np.array([gi[s['g'][0]] + 1 for s in ss], np.uint8)[near]
    # a speck of another group inside a group is noise, not a border
    gid = np.where(land, ndimage.median_filter(gid, size=int(4 * S) + 1), 0).astype(np.uint8)

    # ---- the picture
    n = len(groups)
    cols = np.zeros((n + 1, 3))
    for k in range(n):
        h = (0.07 + k * 0.381966) % 1.0
        cols[k + 1] = colorsys.hsv_to_rgb(h, 0.40 + 0.10 * (k % 3), 0.78 + 0.08 * (k % 2))
    rng = np.random.default_rng(7)
    grain = ndimage.gaussian_filter(rng.random((H, W), dtype=np.float32), 6 * S, mode='wrap')
    grain = (grain - grain.mean()) / grain.std()
    coast = ndimage.distance_transform_edt(~land)
    inland = ndimage.distance_transform_edt(land)
    sea = np.array([0.045, 0.16, 0.36]) + np.array([0.10, 0.22, 0.26])[None, None, :] * np.exp(-coast / (14.0 * S))[:, :, None]
    sea = sea * (1.0 + 0.05 * grain[:, :, None]) * (0.86 + 0.14 * np.cos(np.radians(lat)))[:, :, None]
    rgb = sea
    plain = np.array([0.36, 0.40, 0.39]) * (1.0 + 0.07 * grain[:, :, None])
    rgb = np.where(land[:, :, None], plain, rgb)
    painted = cols[gid] * (0.93 + 0.07 * np.clip(grain, -2, 2)[:, :, None] * 0.5 + 0.07 * np.clip(inland / (30.0 * S), 0, 1)[:, :, None])
    rgb = np.where((gid > 0)[:, :, None], painted, rgb)
    for cc in ICE:
        if cc in ci:
            rgb = np.where((country == ci[cc])[:, :, None], np.array([0.90, 0.94, 0.97]) * (1.0 + 0.03 * grain[:, :, None]), rgb)

    def edges(a):
        e = np.zeros(a.shape, bool)
        e[:, 1:] |= a[:, 1:] != a[:, :-1]
        e[1:, :] |= a[1:, :] != a[:-1, :]
        return e

    # borders of countries: faint; borders of groups: a clear dark line; coasts: a light rim
    c_edge = ndimage.gaussian_filter((edges(country) & land).astype(np.float32), 0.9 * SL)
    g_edge = ndimage.gaussian_filter(ndimage.binary_dilation(edges(gid) & land, iterations=max(1, round(SL))).astype(np.float32), 1.0 * SL)
    rgb = rgb * (1.0 - 0.22 * np.clip(c_edge * 2.5, 0, 1)[:, :, None])
    rgb = rgb * (1.0 - 0.62 * np.clip(g_edge * 1.8, 0, 1)[:, :, None])
    rim = np.exp(-inland / (2.2 * SL)) * land
    rgb = rgb + 0.10 * rim[:, :, None]

    # the ski sites: little snowy dots, bigger where there is more to ski
    pic = Image.fromarray((np.clip(rgb, 0, 1) * 255).astype(np.uint8), 'RGB')
    dr = ImageDraw.Draw(pic, 'RGBA')
    for s in sorted(sites, key=lambda s: s.get('k', 0)):
        x = (s['ln'] + 180.0) / 360.0 * W
        y = (90.0 - s['la']) / 180.0 * H
        r = (0.8 + 0.75 * math.log10(1.0 + s.get('k', 0.0))) * SL
        rx = r / max(0.25, math.cos(math.radians(s['la'])))
        dr.ellipse([x - rx - 1, y - r - 1, x + rx + 1, y + r + 1], fill=(20, 30, 50, 110))
        dr.ellipse([x - rx, y - r, x + rx, y + r], fill=(255, 255, 255, 235))
    pic = pic.resize((W // 2, H // 2), Image.LANCZOS).filter(ImageFilter.UnsharpMask(1.2, 60, 2))
    pic.save(os.path.join(OUT, 'globe.webp'), quality=92, method=6)
    Image.fromarray(gid[::2, ::2], 'L').save(os.path.join(OUT, 'globe_id.png'), optimize=True)

    # ---- the groups: where the label stands, what is in them
    out = []
    for k, g in enumerate(groups):
        ss = [s for s in sites if gi[s['g'][0]] == k]
        if not ss:
            continue
        w = np.array([1.0 + s.get('k', 0.0) for s in ss])
        c = (xyz(np.array([s['la'] for s in ss]), np.array([s['ln'] for s in ss])) * w[:, None]).sum(axis=0)
        c /= np.linalg.norm(c)
        out.append(dict(k=k + 1, id=g['id'], he=g.get('he', ''), en=g.get('en', ''),
                        lat=round(math.degrees(math.asin(c[2])), 3), lon=round(math.degrees(math.atan2(c[1], c[0])), 3),
                        rgb=[int(round(v * 255)) for v in cols[k + 1]], sites=len(ss), km=int(round(sum(s.get('k', 0.0) for s in ss))),
                        texels=int((gid == k + 1).sum())))
    json.dump(dict(v=1, w=W // 2, h=H // 2, groups=out), open(os.path.join(OUT, 'globe.json'), 'w', encoding='utf-8'), ensure_ascii=False)
    for o in out:
        print('%-14s %4d sites %6d km  label %7.2f %8.2f  texels %d' % (o['id'], o['sites'], o['km'], o['lat'], o['lon'], o['texels']))
    print('wrote', OUT, {f: os.path.getsize(os.path.join(OUT, f)) for f in os.listdir(OUT)})


if __name__ == '__main__':
    main()
