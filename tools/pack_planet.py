#!/usr/bin/env python3
"""Packs a baked planet (tools/build_planet.py) into the one file the app reads:
app/src/main/assets/planets/<name>.planet

    "SKPL" | uint32 length of the JSON | JSON (utf-8) | padding to 4 | sections

The ground is stored as 10 rhombi (two faces of the icosahedron each), every one a full
(n+1) x (n+1) grid in row order. A square patch of such a grid has the same index pattern wherever
it lies, so the app needs one small index buffer per level of detail. Vertices on the seams are
simply stored twice with the same values.

    python -I tools/pack_planet.py at_20k caucasus_5k
"""
import json
import math
import os
import struct
import sys

import numpy as np
from scipy.spatial import cKDTree

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_planet as bp  # noqa: E402

ROOT = bp.ROOT
SRC = bp.OUT
DST = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'planets')

T = (1.0 + math.sqrt(5.0)) / 2.0
BASE = np.array([(-1, T, 0), (1, T, 0), (-1, -T, 0), (1, -T, 0), (0, -1, T), (0, 1, T), (0, -1, -T), (0, 1, -T),
                 (T, 0, -1), (T, 0, 1), (-T, 0, -1), (-T, 0, 1)], float)
FACES = [0, 11, 5, 0, 5, 1, 0, 1, 7, 0, 7, 10, 0, 10, 11, 1, 5, 9, 5, 11, 4, 11, 10, 2, 10, 7, 6, 7, 1, 8,
         3, 9, 4, 3, 4, 2, 3, 2, 6, 3, 6, 8, 3, 8, 9, 4, 9, 5, 2, 4, 11, 6, 2, 10, 8, 6, 7, 9, 8, 1]


def rhombi():
    """10 pairs of faces that share an edge: corners (A, B, C, D), faces ABC and BDC, both
    counter-clockwise seen from outside."""
    faces = [tuple(FACES[i * 3:i * 3 + 3]) for i in range(20)]
    nb = {i: [j for j in range(20) if j != i and len(set(faces[i]) & set(faces[j])) == 2] for i in range(20)}
    pair = {}

    def go():
        free = [i for i in range(20) if i not in pair]
        if not free:
            return True
        i = min(free, key=lambda k: sum(1 for j in nb[k] if j not in pair))
        for j in nb[i]:
            if j not in pair:
                pair[i] = j; pair[j] = i
                if go():
                    return True
                del pair[i]; del pair[j]
        return False

    assert go()
    out = []
    for i in range(20):
        j = pair[i]
        if j < i:
            continue
        shared = [v for v in faces[i] if v in faces[j]]
        a = [v for v in faces[i] if v not in shared][0]
        d = [v for v in faces[j] if v not in shared][0]
        b, c = shared
        A, B, C = BASE[a], BASE[b], BASE[c]
        if np.dot(np.cross(B - A, C - A), A) < 0:
            b, c = c, b
        out.append((a, b, c, d))
    return out


def grid(corners, n):
    A, B, C, D = (BASE[k] for k in corners)
    i, j = np.meshgrid(np.arange(n + 1), np.arange(n + 1))       # row j, column i
    i = i.ravel()[:, None].astype(float); j = j.ravel()[:, None].astype(float)
    lo = A * (n - i - j) + B * i + C * j
    hi = D * (i + j - n) + C * (n - i) + B * (n - j)
    P = np.where(i + j <= n, lo, hi)
    return P / np.linalg.norm(P, axis=1)[:, None]


def pack(name):
    meta = json.load(open(os.path.join(SRC, name + '.json'), encoding='utf-8'))
    raw = open(os.path.join(SRC, name + '.bin'), 'rb').read()

    def sec(key):
        e = meta['bin'][key]
        return np.frombuffer(raw, dtype=e['type'], count=e['n'], offset=e['off'])

    n = meta['n']; R = meta['R']
    V, _ = bp.icosphere(n)
    assert np.allclose(V[len(V) // 3], meta['check'], atol=1e-5), 'the mesh is not the mesh of the bake'
    tree = cKDTree(V)
    height = sec('height').astype(np.float64)
    colour = sec('colour').reshape(-1, 3)
    normal = sec('normal').reshape(-1, 3)
    water = sec('water') if 'water' in meta['bin'] else np.full(len(V), 255, np.uint8)

    snow = sec('snow').astype(np.int8) if 'snow' in meta['bin'] else np.zeros(len(V), np.int8)

    rh = rhombi()
    side = (n + 1) * (n + 1)
    vt = np.dtype([('p', '<f4', 3), ('n', 'i1', 4), ('c', 'u1', 4)])
    verts = np.zeros(10 * side, vt)
    hgrid = np.zeros(10 * side, '<u2')
    for k, corners in enumerate(rh):
        P = grid(corners, n)
        d, idx = tree.query(P)
        assert d.max() < 1e-6, 'a grid point without its vertex (%g)' % d.max()
        s = slice(k * side, (k + 1) * side)
        verts['p'][s] = V[idx] * (R + height[idx, None] / 1000.0)
        verts['n'][s, :3] = normal[idx]
        verts['n'][s, 3] = snow[idx]
        verts['c'][s, :3] = colour[idx]
        verts['c'][s, 3] = water[idx]
        hgrid[s] = height[idx]

    blobs = []; index = {}; off = 0

    def put(key, arr):
        nonlocal off
        b = arr.tobytes()
        index[key] = {'off': off, 'n': int(arr.size) if arr.dtype != vt else len(arr), 'type': 'vert' if arr.dtype == vt else str(arr.dtype)}
        blobs.append(b); off += len(b)
        if off % 4:
            blobs.append(b'\0' * (4 - off % 4)); off += 4 - off % 4

    put('verts', verts)
    put('hgrid', hgrid)
    for key in meta['bin']:
        if key in ('height', 'colour', 'normal', 'water', 'snow'):
            continue
        put(key, sec(key))
    out = {k: v for k, v in meta.items() if k not in ('bin', 'check')}
    out['rhombi'] = [[[round(float(x), 9) for x in BASE[c] / np.linalg.norm(BASE[c])] for c in corners] for corners in rh]
    out['bin'] = index
    js = json.dumps(out, ensure_ascii=False, separators=(',', ':')).encode('utf-8')
    js += b' ' * (-len(js) % 4)
    os.makedirs(DST, exist_ok=True)
    path = os.path.join(DST, name + '.planet')
    with open(path, 'wb') as fh:
        fh.write(b'SKPL'); fh.write(struct.pack('<I', len(js))); fh.write(js)
        for b in blobs:
            fh.write(b)
    print('%s: n %d, %d vertices, %.1f MB' % (name, n, len(verts), os.path.getsize(path) / 1e6))


if __name__ == '__main__':
    for nm in sys.argv[1:]:
        pack(nm)
