"""Read a packed .planet file (tools/pack_planet.py, app/.../planet/PlanetData.kt) and map between a
site's baked directions and its site-local metre frame.

    "SKPL" | uint32 length of the JSON | JSON (utf-8, padded to 4) | typed sections

The file is read once into memory; a re-bake while a tool runs does not affect that run.
"""
import hashlib
import json
import math
import os
import struct

import numpy as np

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
PLANETS = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'planets')

VERT = np.dtype([('p', '<f4', 3), ('n', 'i1', 4), ('c', 'u1', 4)])

# PlanetRenderer.LIFT_* / site_reality kinds (line_kind of a lift line)
LIFT_KIND = {1: 'chair', 2: 'bubble', 3: 'gondola', 4: 'big', 5: 'tram', 6: 'double', 7: 'drag', 8: 'carpet',
             9: 'zip', 10: 'closed', 11: 'rail', 12: 'tube', 13: 'train'}
# line_cls values
CLS_NAME = {0: 'easy', 1: 'intermediate', 2: 'advanced', 3: 'other', 4: 'lift', 5: 'link', 7: 'ground_lift', 8: 'river'}
PLACE_KIND = {0: 'peak', 1: 'food', 2: 'village', 3: 'landmark'}


def sha1(b):
    return hashlib.sha1(b).hexdigest()


class Planet:
    def __init__(self, name_or_path):
        path = name_or_path if name_or_path.endswith('.planet') else os.path.join(PLANETS, name_or_path + '.planet')
        self.path = path
        self.name = os.path.basename(path)[:-len('.planet')]
        raw = open(path, 'rb').read()
        if raw[:4] != b'SKPL':
            raise ValueError('%s: not a planet file' % path)
        n = struct.unpack('<I', raw[4:8])[0]
        self.header_bytes = raw[8:8 + n]
        self.header_sha1 = sha1(self.header_bytes)
        self.file_sha1 = sha1(raw)
        self.header = json.loads(self.header_bytes)
        self.base = 8 + n
        self.raw = raw
        self.R = float(self.header['R'])
        self.bin = self.header['bin']
        self.sites = self.header['sites']
        self._cache = {}

    def has(self, key):
        return key in self.bin

    def section(self, key):
        if key not in self._cache:
            e = self.bin[key]
            dt = VERT if e['type'] == 'vert' else np.dtype(e['type']).newbyteorder('<')
            self._cache[key] = np.frombuffer(self.raw, dtype=dt, count=e['n'], offset=self.base + e['off'])
        return self._cache[key]

    # ---- lines
    @property
    def line_cnt(self):
        return self.section('line_cnt').astype(np.int64)

    @property
    def line_start(self):
        if 'line_start' not in self._cache:
            c = self.line_cnt
            self._cache['line_start'] = np.concatenate([[0], np.cumsum(c)])
        return self._cache['line_start']

    @property
    def line_pts(self):
        return self.section('line_pts').reshape(-1, 3)

    def line(self, l):
        s = self.line_start
        return self.line_pts[s[l]:s[l + 1]].astype(np.float64)

    def line_bytes(self, l0, ln):
        """The bytes of the line sections of a range: ties a bind to the exact baked geometry."""
        s = self.line_start
        out = [self.line_pts[s[l0]:s[l0 + ln]].tobytes()]
        for k in ('line_cnt', 'line_cls', 'line_kind', 'line_seats', 'line_tint'):
            out.append(self.section(k)[l0:l0 + ln].tobytes())
        return b''.join(out)

    # ---- per site
    def site(self, site_id):
        for s in self.sites:
            if s['id'] == site_id:
                return s
        raise KeyError('site %s is not in planet %s' % (site_id, self.name))

    def site_lines(self, site):
        """Per line of the site (relative index): dict with pts (N x 3 float64), cls, kind, seats, tint."""
        l0, ln = site['l0'], site['ln']
        cls, kind = self.section('line_cls'), self.section('line_kind')
        seats, tint = self.section('line_seats'), self.section('line_tint')
        return [{'rel': i, 'pts': self.line(l0 + i), 'cls': int(cls[l0 + i]), 'kind': int(kind[l0 + i]),
                 'seats': int(seats[l0 + i]), 'tint': int(tint[l0 + i])} for i in range(ln)]

    def instances(self):
        """model -> rows (N x 6: direction x3, height km, heading rad, scale km)."""
        return {k[5:]: self.section(k).reshape(-1, 6) for k in sorted(self.bin) if k.startswith('inst_')}

    def instance_tints(self):
        return {k[5:]: self.section(k) for k in sorted(self.bin) if k.startswith('tint_')}


class Frame:
    """Site-local metres [e, n] around site.ll, exactly as Planet.place (PlanetData.kt) maps lat/lon:
    e = (lon - lon0) * 111320 * cos(lat0), n = (lat - lat0) * 111200, then exp_map around site.c / site.e."""

    def __init__(self, site, R):
        self.lat0, self.lon0 = float(site['ll'][0]), float(site['ll'][1])
        self.c = np.array(site['c'], float)
        self.e = np.array(site['e'], float)
        self.n = np.cross(self.c, self.e)
        self.R = R
        self.kx = 111320.0 * math.cos(math.radians(self.lat0))

    def ll_to_m(self, lat, lon):
        return (np.asarray(lon, float) - self.lon0) * self.kx, (np.asarray(lat, float) - self.lat0) * 111200.0

    def m_to_dir(self, em, nm):
        """Metres -> unit directions (Planet.place: c cos a + (e x + n y) sin(a)/d, normalised)."""
        x = np.atleast_1d(np.asarray(em, float)) / 1000.0
        y = np.atleast_1d(np.asarray(nm, float)) / 1000.0
        d = np.hypot(x, y)
        a = d / self.R
        k = np.where(d > 1e-9, np.sin(a) / np.maximum(d, 1e-9), 1.0 / self.R)
        u = self.c[None, :] * np.cos(a)[:, None] + (self.e[None, :] * x[:, None] + self.n[None, :] * y[:, None]) * k[:, None]
        return u / np.linalg.norm(u, axis=1)[:, None]

    def dir_to_m(self, P):
        """Points or directions (N x 3) -> metres (N x 2); the exact inverse of m_to_dir (two Newton steps on top
        of log_map, since the rounded c and e of the header are not exactly orthonormal)."""
        P = np.atleast_2d(np.asarray(P, float))
        U = P / np.linalg.norm(P, axis=1)[:, None]
        dot = np.clip(U @ self.c / np.linalg.norm(self.c), -1.0, 1.0)
        a = np.arccos(dot)
        t = U - dot[:, None] * self.c[None, :] / np.linalg.norm(self.c)
        lt = np.linalg.norm(t, axis=1)
        k = np.where(lt > 1e-12, a * self.R / np.maximum(lt, 1e-12), 0.0)
        xy = np.stack([(t @ self.e) * k, (t @ self.n) * k], axis=1) * 1000.0
        for _ in range(3):
            V = self.m_to_dir(xy[:, 0], xy[:, 1])
            d = U - V
            # tangent-plane correction (metres per unit of direction is R km)
            xy = xy + np.stack([d @ self.e, d @ self.n], axis=1) * self.R * 1000.0
        return xy

    def ang_m(self, U, V):
        """Distance along the planet between two sets of directions, metres."""
        U = np.atleast_2d(U); V = np.atleast_2d(V)
        U = U / np.linalg.norm(U, axis=1)[:, None]; V = V / np.linalg.norm(V, axis=1)[:, None]
        return np.arccos(np.clip((U * V).sum(1), -1.0, 1.0)) * self.R * 1000.0


def point_seg_dist(P, A):
    """Distance of every point of P (N x 2) to the polyline A (M x 2)."""
    P = np.atleast_2d(P); A = np.atleast_2d(A)
    if len(A) == 1:
        return np.hypot(*(P - A[0]).T)
    a, b = A[:-1], A[1:]
    ab = b - a
    L2 = np.maximum((ab ** 2).sum(1), 1e-12)
    t = np.clip(((P[:, None, :] - a[None]) * ab[None]).sum(2) / L2[None], 0.0, 1.0)
    q = a[None] + t[..., None] * ab[None]
    return np.sqrt(((P[:, None, :] - q) ** 2).sum(2)).min(1)


def hausdorff(A, B):
    """Symmetric max distance between two polylines, by their vertices against the other's segments."""
    return max(float(point_seg_dist(A, B).max()), float(point_seg_dist(B, A).max()))


def simplify(P, tol):
    """Douglas-Peucker on a 2D polyline; keeps the ends. Returns the kept indices."""
    n = len(P)
    if n <= 2:
        return list(range(n))
    keep = np.zeros(n, bool); keep[0] = keep[-1] = True
    stack = [(0, n - 1)]
    while stack:
        i, j = stack.pop()
        if j <= i + 1:
            continue
        d = point_seg_dist(P[i + 1:j], P[[i, j]])
        k = int(np.argmax(d))
        if d[k] > tol:
            m = i + 1 + k
            keep[m] = True
            stack.append((i, m)); stack.append((m, j))
    return [int(i) for i in np.nonzero(keep)[0]]
