"""Ground heights of one site on a regular metre grid, for the ops core on the PC and the golden tests.

The phone asks Planet.heightKm directly; the PC and the JVM tests read this fixture instead. Each node is
Planet.heightKm (PlanetData.kt: locate + the triangle interpolation of hgrid) at the direction that
Planet.place gives for the node's site metres, so uphill/downhill here is the phone's uphill/downhill.

    python -I -X utf8 tools/sitedoc/make_heights.py 3e67d6a45d39 [--planet at_20k] [--step 100]

Writes data-sources/sitedocs/heights/<site>.heights.json (deterministic):
    {"heights": "sitedoc-heights/1", "site", "planet", "header_sha1", "step_m", "e0", "n0", "nx", "ny",
     "unit": "m", "i16le_b64": base64 of nx*ny int16 little-endian, row-major from (e0, n0), n rows}
Heights are planet ground heights above the base sphere in metres (heightKm * 1000, rounded).
"""
import argparse
import base64
import json
import os
import sys

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from planet_io import Planet, Frame, ROOT  # noqa: E402
from sitedoc_common import SITE_PLANET, write  # noqa: E402

HEIGHTS_DIR = os.path.join(ROOT, 'data-sources', 'sitedocs', 'heights')
MARGIN_KM = 1.5          # beyond site r + 1 km (EDGE_KM), so gradients at the edge still have neighbours


def heights_path(site):
    return os.path.join(HEIGHTS_DIR, site + '.heights.json')


class Ground:
    """numpy port of Planet.locate + Planet.heightKm (PlanetData.kt)."""

    def __init__(self, planet):
        self.n = int(planet.header['n'])
        self.side = self.n + 1
        self.per = self.side * self.side
        self.hgrid = planet.section('hgrid').astype(np.float64)
        rh = np.array(planet.header['rhombi'], float)            # 10 x 4 x 3, corners A B C D
        inv = []
        for r in range(10):
            A, B, C, D = rh[r]
            inv.append(np.linalg.inv(np.stack([A, B, C], axis=1)))   # triangle (A, B, C)
            inv.append(np.linalg.inv(np.stack([D, C, B], axis=1)))   # triangle (D, C, B)
        self.inv = np.array(inv)                                   # 20 x 3 x 3

    def height_m(self, U):
        U = np.atleast_2d(U)
        W = np.einsum('tij,pj->pti', self.inv, U)                  # P x 20 x 3 barycentric (unnormalised)
        s = W.sum(2)
        m = np.where(s > 0, W.min(2) / np.where(s > 0, s, 1), -np.inf)
        ok = m >= 0
        first = np.where(ok.any(1), ok.argmax(1), m.argmax(1))    # the first triangle that holds it, else the nearest
        w = W[np.arange(len(U)), first] / s[np.arange(len(U)), first][:, None]
        w = np.maximum(w, 0.0)
        w = w / w.sum(1)[:, None]
        w1, w2 = w[:, 1], w[:, 2]
        even = (first & 1) == 0
        i = np.where(even, w1 * self.n, (1 - w1) * self.n)
        j = np.where(even, w2 * self.n, (1 - w2) * self.n)
        r = first >> 1
        i0 = np.minimum(self.n - 1, np.floor(i)).astype(np.int64)
        j0 = np.minimum(self.n - 1, np.floor(j)).astype(np.int64)
        fx, fy = i - i0, j - j0
        b = r * self.per + j0 * self.side + i0
        h = self.hgrid
        h00, h10, h01, h11 = h[b], h[b + 1], h[b + self.side], h[b + self.side + 1]
        lo = h00 + fx * (h10 - h00) + fy * (h01 - h00)
        hi = h11 + (1 - fx) * (h01 - h11) + (1 - fy) * (h10 - h11)
        return np.where(fx + fy <= 1, lo, hi)                     # hgrid is in metres (heightKm = h / 1000)


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('site')
    ap.add_argument('--planet')
    ap.add_argument('--step', type=int, default=100)
    a = ap.parse_args()
    planet = Planet(a.planet or SITE_PLANET[a.site])
    site = planet.site(a.site)
    F = Frame(site, planet.R)
    G = Ground(planet)
    half = int(np.ceil((site['r'] + 1.0 + MARGIN_KM) * 1000 / a.step)) * a.step
    axis = np.arange(-half, half + a.step, a.step, dtype=np.float64)
    E, N = np.meshgrid(axis, axis)                                  # rows = north
    U = F.m_to_dir(E.ravel(), N.ravel())
    H = np.floor(G.height_m(U) + 0.5).astype('<i2')
    out = {'heights': 'sitedoc-heights/1', 'site': a.site, 'planet': planet.name, 'header_sha1': planet.header_sha1,
           'step_m': a.step, 'e0': -half, 'n0': -half, 'nx': len(axis), 'ny': len(axis), 'unit': 'm',
           'i16le_b64': base64.b64encode(H.tobytes()).decode('ascii')}
    write(heights_path(a.site), json.dumps(out, sort_keys=True, separators=(',', ':')) + '\n')
    print('%s: %d x %d nodes at %d m, heights %d..%d m, header %s' % (a.site, len(axis), len(axis), a.step,
                                                                     H.min(), H.max(), planet.header_sha1[:12]))


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    main()
