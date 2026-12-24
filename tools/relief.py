"""The relief of the real mountains between the corners of the mesh: how much steeper, and which way, the ground is at every
40-50 m than the triangles the phone draws (about 120 m). The phone lights the ground with it and finds the cliffs by it.

  app/src/main/assets/planets/<name>.relief = "SKRL" | uint32 T | 10 rhombi x T rows x T columns x 2 bytes
      the two bytes: slope to the east and to the north (127 = none, one step = 1/80 m a metre), in the frame frames() gives.
      Texel (i, j) lies at column i n / (T - 1), row j n / (T - 1) of the grid of its rhombus (tools/pack_planet.py).
"""
import os, struct
import numpy as np
from scipy import ndimage

T = 1024
STEP = 80.0


def directions(corners, n, grid):
    """The unit vectors of the texels of a rhombus, as they fall between the corners of its mesh."""
    P = grid(corners, n).reshape(n + 1, n + 1, 3)
    at = np.linspace(0, n, T)
    k = np.minimum(at.astype(int), n - 1); f = (at - k)[:, None]
    rows = P[k] * (1 - f[:, :, None]) + P[k + 1] * f[:, :, None]
    Q = rows[:, k] * (1 - f[None]) + rows[:, k + 1] * f[None]
    return (Q / np.linalg.norm(Q, axis=2)[:, :, None]).reshape(-1, 3)


def bake(bp, pl, n, path):
    import pack_planet as pp
    fine = []
    for s in pl.sites:
        if not s.ground:
            fine.append(None); continue
        g = np.load(os.path.join(bp.GROUND, s.id + '.npz'))
        h = g['h'].astype(np.float32); step = float(g['step'])
        # what is left of the mountain when everything the mesh can show is taken away
        r = ndimage.gaussian_filter(h, 0.02 / step) - ndimage.gaussian_filter(h, 0.09 / step)
        gy, gx = np.gradient(r, step * 1000.0)
        dry = 1.0 - np.clip(ndimage.gaussian_filter((g['cover'] == 80).astype(np.float32), 1.0) * 2, 0, 1)
        fine.append((gx * dry, gy * dry, float(g['x0']), float(g['y0']), step))
    out = np.full((10, T * T, 2), 127, np.uint8)
    for r, corners in enumerate(pp.rhombi()):
        U = directions(corners, n, pp.grid)
        acc = np.zeros((T * T, 2)); tot = np.zeros(T * T)
        for i, s in enumerate(pl.sites):
            if fine[i] is None:
                continue
            m = np.nonzero(U @ pl.c[i] > np.cos(min(np.pi, (s.reach + bp.RIM + 0.5) / pl.R)))[0]
            if not len(m):
                continue
            x, y = bp.log_map(pl.c[i], pl.e[i], pl.n[i], U[m], pl.R)
            w = bp.sample(s.W, s, x, y, 0.0)
            on = w > 0.02
            m, x, y, w = m[on], x[on], y[on], w[on]
            if not len(m):
                continue
            gx, gy, x0, y0, step = fine[i]
            at = [(y - y0) / step, (x - x0) / step]
            a = ndimage.map_coordinates(gx, at, order=1, mode='nearest'); b = ndimage.map_coordinates(gy, at, order=1, mode='nearest')
            e1, n1 = bp.frames(U[m])
            D = pl.e[i][None] * a[:, None] + pl.n[i][None] * b[:, None]
            k = w ** 3 / (1.01 - w)
            acc[m] += np.stack([(D * e1).sum(1), (D * n1).sum(1)], axis=1) * (k * w)[:, None]; tot[m] += k
        on = tot > 0
        out[r, on] = np.clip(np.round(127 + STEP * acc[on] / tot[on, None]), 0, 254).astype(np.uint8)
    with open(path, 'wb') as fh:
        fh.write(b'SKRL'); fh.write(struct.pack('<I', T)); fh.write(out.tobytes())
    return float((out != 127).any(2).mean())
