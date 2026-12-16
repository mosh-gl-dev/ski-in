"""The real houses of a real place, one by one: every outline of the map becomes walls and roofs.

Input is the plan of the site (km east, km north) and metres above the ground; build_planet.py puts the
result on the planet. Windows, balconies and planks are not triangles: the phone's shader draws them
from the metres along and up the wall (PlanetRenderer.TOWN_FS), so that a house is a few big faces.

A vertex: x km, y km, z m above the house's own ground level, normal (east, north, up), style, r, g, b, seed,
along m, up m. Styles: 0 plain, 1 snow on a roof, 2 render with windows, 3 the same with wooden
balconies, 4 glass, 5 timber with windows, 6 boards without windows, 7 a church: tall windows with a round head;
+8 = shop windows on the ground floor; +16 x colour = shutters beside the windows (SHUTTERS).
"""
import math

import numpy as np
import shapely
from shapely.geometry import Polygon, Point

PLAIN, SNOW, RENDER, BALCONY, GLASS, TIMBER, BOARDS, CHURCH = range(8)
SHOPS = 8
SHUTTERS = {'green': 16, 'red': 32, 'blue': 48, 'brown': 64}
FLOOR_M = 3.0
WOOD = (0.36, 0.23, 0.14)


def rgb(h):
    h = h.lstrip('#')
    return tuple(int(h[i:i + 2], 16) / 255.0 for i in (0, 2, 4))


class Mesh:
    def __init__(self):
        self.v = []; self.i = []; self.where = []

    def face(self, pts, normal, style, col, seed=0, uv=None):
        """A convex face: pts [(x m, y m, z m)] counter-clockwise from outside."""
        k = len(self.v)
        for q, p in enumerate(pts):
            a, b = uv[q] if uv else (0.0, 0.0)
            self.v.append((p[0], p[1], p[2], normal[0], normal[1], normal[2], style, col[0], col[1], col[2], seed, a, b))
        for q in range(1, len(pts) - 1):
            self.i.append((k, k + q, k + q + 1))

    def wall(self, a, b, z0, z1, style, col, seed):
        dx, dy = b[0] - a[0], b[1] - a[1]
        L = math.hypot(dx, dy)
        if L < 0.3:
            return
        n = max(1, round(L / 2.8))                       # (whole windows only: none is cut by a corner)
        u = n * 2.8
        self.face([(a[0], a[1], z0), (b[0], b[1], z0), (b[0], b[1], z1), (a[0], a[1], z1)], (dy / L, -dx / L, 0.0), style, col, seed,
                  [(0, z0), (u, z0), (u, z1), (0, z1)])


def biggest_rect(M):
    """The largest rectangle of ones: (area, row0, row1, col0, col1), ends not included."""
    best = (0, 0, 0, 0, 0)
    h = np.zeros(M.shape[1], int)
    for r in range(M.shape[0]):
        h = np.where(M[r], h + 1, 0)
        st = []
        for c in range(len(h) + 1):
            x = h[c] if c < len(h) else 0
            s = c
            while st and st[-1][1] >= x:
                s, y = st.pop()
                if y * (c - s) > best[0]:
                    best = (int(y * (c - s)), r + 1 - int(y), r + 1, s, c)
            st.append((s, x))
    return best


def wings(poly):
    """The outline as a few rectangles in its own frame: (origin, axis, [(u0, u1, v0, v1)], how much they cover)."""
    box = poly.minimum_rotated_rectangle
    q = np.array(box.exterior.coords)[:4]
    d = q[1] - q[0]; e = q[2] - q[1]
    if np.hypot(*e) > np.hypot(*d):
        d = e
    ax = d / np.hypot(*d); ay = np.array([-ax[1], ax[0]])
    P = np.array(poly.exterior.coords)
    U = P @ ax; V = P @ ay
    u0, u1, v0, v1 = U.min(), U.max(), V.min(), V.max()
    if poly.area > 0.88 * (u1 - u0) * (v1 - v0):
        return ax, ay, [(u0, u1, v0, v1)]
    c = max(0.6, math.sqrt(poly.area) / 34.0)
    nu, nv = max(2, int((u1 - u0) / c)), max(2, int((v1 - v0) / c))
    gu = u0 + (np.arange(nu) + 0.5) * (u1 - u0) / nu; gv = v0 + (np.arange(nv) + 0.5) * (v1 - v0) / nv
    X = gu[None, :, None] * ax + gv[:, None, None] * ay
    inside = shapely.contains_xy(poly, X[..., 0], X[..., 1])
    left = inside.copy(); total = inside.sum(); out = []
    for _ in range(6):
        a, r0, r1, c0, c1 = biggest_rect(left)
        w, h = (c1 - c0) * (u1 - u0) / nu, (r1 - r0) * (v1 - v0) / nv
        if a < 0.07 * total or min(w, h) < 4.0:
            break
        # a wing runs into the roof of the house behind it, as far as there is a house
        reach = int(min(w, h) / 2 / c)
        for _k in range(reach):
            if w >= h:
                if c0 > 0 and inside[r0:r1, c0 - 1].all() and not left[r0:r1, c0 - 1].any():
                    c0 -= 1
                if c1 < nu and inside[r0:r1, c1].all() and not left[r0:r1, c1].any():
                    c1 += 1
            else:
                if r0 > 0 and inside[r0 - 1, c0:c1].all() and not left[r0 - 1, c0:c1].any():
                    r0 -= 1
                if r1 < nv and inside[r1, c0:c1].all() and not left[r1, c0:c1].any():
                    r1 += 1
        left[r0:r1, c0:c1] = False
        out.append((u0 + c0 * (u1 - u0) / nu, u0 + c1 * (u1 - u0) / nu, v0 + r0 * (v1 - v0) / nv, v0 + r1 * (v1 - v0) / nv))
        if left.sum() < 0.08 * total:
            break
    return ax, ay, out


def gable(m, ax, ay, r, z, pitch, hip, roof, wood, seed, over=1.1, most=5.5):
    """A saddle roof (or a hipped one) with snow on it over one rectangle, the ridge along its long side."""
    u0, u1, v0, v1 = r
    if (v1 - v0) > (u1 - u0):
        ax, ay = ay, -ax
        u0, u1, v0, v1 = v0, v1, -u1, -u0
    w = (v1 - v0) / 2
    rise = min(most, w * pitch)
    sl = rise / w
    vm = (v0 + v1) / 2
    U0, U1, V0, V1 = u0 - over, u1 + over, v0 - over, v1 + over
    ze = z - over * sl                                   # (the eaves hang a little below the top of the wall)
    th = 0.55

    def P(u, v, h):
        p = ax * u + ay * v
        return (p[0], p[1], h)
    nn = math.hypot(1.0, sl)
    hp = min(w + over, (U1 - U0) / 2 - 0.2) if hip else 0.0
    top = z + rise + th
    for s in (1, -1):
        n = ay * s * sl / nn
        a, b = (U1, U0) if s > 0 else (U0, U1)
        ve = V1 if s > 0 else V0
        ha, hb = (-hp, hp) if s > 0 else (hp, -hp)
        m.face([P(a, ve, ze + th), P(b, ve, ze + th), P(b + hb, vm, top), P(a + ha, vm, top)], (n[0], n[1], 1 / nn), SNOW, roof, seed)
        m.face([P(a, ve, ze - 0.1), P(b, ve, ze - 0.1), P(b, ve, ze + th), P(a, ve, ze + th)], (ay[0] * s, ay[1] * s, 0.0), PLAIN, roof)
    for s in (1, -1):
        ue = U1 if s > 0 else U0
        uw = u1 if s > 0 else u0
        n = (ax[0] * s, ax[1] * s, 0.0)
        a, b = (V0, V1) if s > 0 else (V1, V0)
        if hip:
            q = rise / max(0.5, hp)
            k = math.hypot(1.0, q)
            m.face([P(ue, a, ze + th), P(ue, b, ze + th), P(ue - s * hp, vm, top)], (ax[0] * s * q / k, ax[1] * s * q / k, 1 / k), SNOW, roof, seed)
            m.face([P(ue, a, ze - 0.1), P(ue, b, ze - 0.1), P(ue, b, ze + th), P(ue, a, ze + th)], n, PLAIN, roof)
            continue
        m.face([P(ue, a, ze - 0.1), P(ue, vm, top - th - 0.1), P(ue, vm, top), P(ue, a, ze + th)], n, PLAIN, roof)
        m.face([P(ue, vm, top - th - 0.1), P(ue, b, ze - 0.1), P(ue, b, ze + th), P(ue, vm, top)], n, PLAIN, roof)
        a, b = (v0, v1) if s > 0 else (v1, v0)
        m.face([P(uw, a, z), P(uw, b, z), P(uw, vm, z + rise)], n, BOARDS, wood, seed, [(0, 0), (2 * w, 0), (w, rise)])
    return z + rise


def turret(m, x, y, r, h, style, wall, cap, capcol, seed, sides=12):
    """A round bay or a tower: cap = cone, dome or flat."""
    c = [(x + r * math.cos(2 * math.pi * k / sides), y + r * math.sin(2 * math.pi * k / sides)) for k in range(sides)]
    for k in range(sides):
        a, b = c[k], c[(k + 1) % sides]
        m.wall(a, b, -2.0, h, style, wall, seed)
    if cap == 'flat':
        m.face([(p[0], p[1], h) for p in c], (0, 0, 1), SNOW, capcol, seed)
        return
    o = r * 1.25
    e = [(x + o * math.cos(2 * math.pi * k / sides), y + o * math.sin(2 * math.pi * k / sides)) for k in range(sides)]
    H = r * (2.6 if cap == 'cone' else 1.0)
    for k in range(sides):
        a, b = e[k], e[(k + 1) % sides]
        am = 2 * math.pi * (k + 0.5) / sides
        q = H / o; nn = math.hypot(1, q)
        n = (math.cos(am) * q / nn, math.sin(am) * q / nn, 1 / nn)
        m.face([(a[0], a[1], h - 0.2), (b[0], b[1], h - 0.2), (x, y, h + H)], n, PLAIN if cap == 'cone' else SNOW, capcol, seed)


def house(m, P, floors, style, wall, roof='gable', roofcol=(0.29, 0.22, 0.17), wood=WOOD, seed=0, low=-3.0, street=None, bays=0, tower=None, hotel=False,
          upper=None, split=0, shutters=None, pitch=None, gablec=None):
    """One building. P: outline in m; floors; low: how far down the walls go (a slope); street: the nearest point of one.

    upper: the colour of the timber (or shingles) above the first `split` floors; gablec: of the boards in the gable."""
    poly = Polygon(P)
    if not poly.is_valid:
        poly = poly.buffer(0)
        if poly.geom_type != 'Polygon':
            poly = max(poly.geoms, key=lambda g: g.area)
    poly = shapely.set_precision(poly, 0.05).simplify(0.35)
    if poly.is_empty or poly.geom_type != 'Polygon' or poly.area < 8:
        return False
    poly = shapely.geometry.polygon.orient(poly, 1.0)
    h = floors * FLOOR_M + 0.4
    ax, ay, rects = wings(poly)
    c = np.array(poly.exterior.coords)
    for a, b in zip(c[:-1], c[1:]):
        st = style
        if style == BALCONY:
            # the balconies look out of the gables and at the street; the other walls have windows only
            d = (b - a) / max(1e-6, np.hypot(*(b - a)))
            ridge = ax
            if rects and (rects[0][3] - rects[0][2]) > (rects[0][1] - rects[0][0]):
                ridge = ay
            mid = (a + b) / 2
            faces_street = street is not None and (np.array([d[1], -d[0]]) @ (np.array(street) - mid)) > 0.6 * np.hypot(*(np.array(street) - mid))
            if abs(d @ ridge) > 0.6 and not faces_street:
                st = RENDER
        extra = (SHOPS if hotel else 0) + SHUTTERS.get(shutters, 0)
        if upper:
            zs = min(split, floors) * FLOOR_M
            m.wall(a, b, low, zs, st + extra, wall, seed)
            m.wall(a, b, zs, h, (TIMBER if st == RENDER else st) + SHUTTERS.get(shutters, 0), upper, seed)
        else:
            m.wall(a, b, low, h, st + extra, wall, seed)
    for t in shapely.constrained_delaunay_triangles(poly).geoms:
        q = np.array(shapely.geometry.polygon.orient(t, 1.0).exterior.coords)[:3]
        m.face([(p[0], p[1], h) for p in q], (0, 0, 1), SNOW, roofcol, seed)
    peak = h
    if roof in ('gable', 'hip'):
        # a very deep house is not under one huge roof: it is a row of gables side by side, as the big hotels are
        many = []
        for u0, u1, v0, v1 in rects:
            a, b = u1 - u0, v1 - v0
            n = int(round(max(a, b) / 16.0)) if min(a, b) > 20.0 else 1
            for q in range(n):
                many.append((u0 + a * q / n, u0 + a * (q + 1) / n, v0, v1) if a >= b else (u0, u1, v0 + b * q / n, v0 + b * (q + 1) / n))
        if len(many) > len(rects):
            roof = 'gable'
        rects = many
        for k, r in enumerate(rects):
            peak = max(peak, gable(m, ax, ay, r, h - (0.0 if k % 2 == 0 else 0.25), pitch or (0.44 if roof == 'gable' else 0.36), roof == 'hip' or False, roofcol, gablec or upper or wood, seed,
                                   most=12.0 if pitch else 5.5))
        if rects and poly.area < 700:
            # a chimney
            u0, u1, v0, v1 = rects[0]
            p = ax * (u0 + (u1 - u0) * 0.3) + ay * (v0 + (v1 - v0) * 0.36)
            q = [(p[0] - .6, p[1] - .6), (p[0] + .6, p[1] - .6), (p[0] + .6, p[1] + .6), (p[0] - .6, p[1] + .6)]
            for a, b in zip(q, q[1:] + q[:1]):
                dx, dy = b[0] - a[0], b[1] - a[1]
                m.face([(a[0], a[1], h), (b[0], b[1], h), (b[0], b[1], peak + 0.9), (a[0], a[1], peak + 0.9)], (dy / 1.2, -dx / 1.2, 0), PLAIN, (0.62, 0.58, 0.54))
            m.face([(a[0], a[1], peak + 0.9) for a in q], (0, 0, 1), SNOW, roofcol)
    if (bays or tower) and street is not None:
        s = np.array(street)
        walls = [(a, b) for a, b in zip(c[:-1], c[1:]) if np.hypot(*(b - a)) > 7]

        def looks(ab):
            a, b = ab; d = (b - a) / np.hypot(*(b - a)); o = s - (a + b) / 2
            return (np.array([d[1], -d[0]]) @ o) / max(1.0, np.hypot(*o)) * np.hypot(*(b - a))
        if bays and walls:
            a, b = max(walls, key=looks)
            for k in range(bays):
                p = a + (b - a) * (k + 0.5) / bays
                turret(m, p[0], p[1], 2.3, h - FLOOR_M * 0.6, RENDER, wall, 'flat', roofcol, seed)
        if tower:
            p = c[int(np.argmin(np.hypot(*(c - s).T)))]
            turret(m, p[0], p[1], 3.0, h + 2.5, RENDER, wall, tower, roofcol, seed)
    return True


def lathe(m, x, y, rings, col, turn=0.0, sides=12, style=PLAIN):
    """A body of revolution (an onion, a spire): rings [(radius, height)] from below; turn: where the first corner is."""
    an = [turn + 2 * math.pi * k / sides for k in range(sides)]
    for (r0, z0), (r1, z1) in zip(rings[:-1], rings[1:]):
        for k in range(sides):
            a, b = an[k], an[(k + 1) % sides]
            am = turn + 2 * math.pi * (k + 0.5) / sides
            q = [(x + r0 * math.cos(a), y + r0 * math.sin(a), z0), (x + r0 * math.cos(b), y + r0 * math.sin(b), z0),
                 (x + r1 * math.cos(b), y + r1 * math.sin(b), z1), (x + r1 * math.cos(a), y + r1 * math.sin(a), z1)]
            dr, dz = (r0 - r1) * math.cos(math.pi / sides), z1 - z0
            nn = math.hypot(dr, dz) or 1.0
            n = (math.cos(am) * dz / nn, math.sin(am) * dz / nn, dr / nn)
            if r1 < 0.02:
                q = q[:3]
            elif r0 < 0.02:
                q = [q[0], q[2], q[3]]
            m.face(q, n, style, col)


def stick(m, x, y, ax, ay, half, deep, z0, z1, col):
    """A bar: half its width along ax, half its depth along ay."""
    c = [ax * a * half + ay * b * deep + (x, y) for a, b in ((-1, -1), (1, -1), (1, 1), (-1, 1))]
    for p, q in zip(c, c[1:] + c[:1]):
        d = (q - p) / max(1e-6, np.hypot(*(q - p)))
        m.face([(p[0], p[1], z0), (q[0], q[1], z0), (q[0], q[1], z1), (p[0], p[1], z1)], (d[1], -d[0], 0.0), PLAIN, col)


ONION = [(1.10, 0.0), (0.92, 0.25), (1.16, 0.62), (1.22, 0.95), (1.08, 1.32), (0.70, 1.68), (0.34, 1.95), (0.16, 2.35), (0.07, 3.10), (0.0, 3.5)]
DOUBLE = [(1.10, 0.0), (0.80, 0.25), (1.05, 0.65), (1.05, 0.95), (0.62, 1.35), (0.42, 1.50), (0.42, 2.00), (0.62, 2.20), (0.55, 2.50), (0.22, 2.80), (0.07, 3.50), (0.0, 4.0)]


def steeple(m, x, y, ax, ay, t, low, seed):
    """The tower of a church: w wide, h high to the roof; cap: onion, double (capw: its size beside the tower),
    spire, pyramid or flat; sides 4 or 6."""
    w, h, sides = float(t['w']), float(t['h']), int(t.get('sides', 4))
    wall, cap = rgb(t.get('wall', '#f4f2ec')), rgb(t.get('capc', '#5a5550'))
    turn = math.atan2(ax[1], ax[0]) + math.pi / sides
    r = w / 2 / math.cos(math.pi / sides)
    c = [(x + r * math.cos(turn + 2 * math.pi * k / sides), y + r * math.sin(turn + 2 * math.pi * k / sides)) for k in range(sides)]
    bell = min(h - 1.0, 7.0)
    for a, b in zip(c, c[1:] + c[:1]):
        L = math.hypot(b[0] - a[0], b[1] - a[1]); n = ((b[1] - a[1]) / L, -(b[0] - a[0]) / L, 0.0)
        m.face([(a[0], a[1], low), (b[0], b[1], low), (b[0], b[1], h - bell), (a[0], a[1], h - bell)], n, PLAIN, wall)
        # (one opening of the bells in the middle of every side)
        m.face([(a[0], a[1], h - bell), (b[0], b[1], h - bell), (b[0], b[1], h), (a[0], a[1], h)], n, CHURCH, wall, seed,
               [(2.8 - L / 2, 0.0), (2.8 + L / 2, 0.0), (2.8 + L / 2, bell), (2.8 - L / 2, bell)])
    kind, z = t.get('cap', 'pyramid'), h
    if t.get('gablets'):
        g = w * 0.75
        for a, b in zip(c, c[1:] + c[:1]):
            L = math.hypot(b[0] - a[0], b[1] - a[1]); n = ((b[1] - a[1]) / L, -(b[0] - a[0]) / L, 0.0)
            e = ((a[0] + b[0]) / 2, (a[1] + b[1]) / 2, h + g)
            m.face([(a[0], a[1], h), (b[0], b[1], h), e], n, PLAIN, wall)
            for p, q in ((e, (a[0], a[1], h)), ((b[0], b[1], h), e)):
                k = np.cross(np.subtract(q, p), np.subtract((x, y, h + g), p)); k = k / np.linalg.norm(k)
                m.face([p, q, (x, y, h + g)] if k[2] > 0 else [q, p, (x, y, h + g)], k if k[2] > 0 else -k, PLAIN, cap)
    if kind in ('onion', 'double'):
        rings = [(a * w / 2 * float(t.get('capw', 1.0)), z + b * w / 2 * float(t.get('capw', 1.0))) for a, b in (ONION if kind == 'onion' else DOUBLE)]
        m.face([(p[0], p[1], z) for p in c], (0, 0, 1), PLAIN, cap)
        lathe(m, x, y, rings, cap, turn)
        z = rings[-1][1] - 0.5
    elif kind == 'flat':
        lathe(m, x, y, [(r * 1.12, z), (r * 1.12, z + 0.4), (0.0, z + 0.9)], cap, turn, sides)
        z += 0.8
    else:
        H = float(t.get('caph') or w * (0.45 if kind == 'pyramid' else 2.6))
        n = 8 if kind == 'spire' else sides
        lathe(m, x, y, [(r * (0.98 if t.get('gablets') else 1.15), z - 0.2), (0.0, z + H)], cap, math.atan2(ax[1], ax[0]) + math.pi / n, n)
        z += H - 0.2
    gold = (0.80, 0.64, 0.26)
    stick(m, x, y, ax, ay, 0.12, 0.12, z, z + 2.4, gold)
    stick(m, x, y, ax, ay, 0.65, 0.10, z + 1.5, z + 1.75, gold)
    if t.get('cross'):
        # a big cross on the front
        f = np.array(t['cross'], float); f = f / np.hypot(*f)
        k = max((ax, -ax, ay, -ay), key=lambda v: float(v @ f)); s = np.array([-k[1], k[0]]); p = np.array([x, y]) + k * (w / 2 + 0.12)
        stick(m, p[0], p[1], s, -k, 0.28, 0.12, h * 0.42, h * 0.80, (0.16, 0.12, 0.10))
        stick(m, p[0], p[1], s, -k, 1.5, 0.12, h * 0.68, h * 0.68 + 0.55, (0.16, 0.12, 0.10))


def church(m, P, q, seed=0, low=-3.0, towers=()):
    """A church: its outline as walls with tall windows, a steep roof over the nave, the choir and the chapels under
    roofs that lean on it, and its towers. q: wall, roofc, eaves (m), pitch; towers: [(x m, y m, {w, h, cap..})]."""
    poly = Polygon(P)
    if not poly.is_valid:
        poly = poly.buffer(0)
    poly = shapely.set_precision(poly, 0.05).simplify(0.35)
    if poly.is_empty or poly.geom_type != 'Polygon':
        return False
    poly = shapely.geometry.polygon.orient(poly, 1.0)
    wall, roofc = rgb(q['wall']), rgb(q.get('roofc', '#6b6660'))
    h = float(q.get('eaves', 7.0)); pitch = float(q.get('pitch', 1.0))
    ax, ay, rects = wings(poly)
    c = np.array(poly.exterior.coords)
    for a, b in zip(c[:-1], c[1:]):
        m.wall(a, b, low, h, CHURCH if np.hypot(*(b - a)) > 5.0 else PLAIN, wall, seed)
    if not rects:
        return False
    u0, u1, v0, v1 = max(rects, key=lambda r: (r[1] - r[0]) * (r[3] - r[2]))
    half = min(u1 - u0, v1 - v0) / 2
    top = gable(m, ax, ay, (u0, u1, v0, v1), h, pitch, False, roofc, wall, seed, over=0.5, most=half * pitch)
    nave = Polygon([tuple(ax * u + ay * v) for u, v in ((u0, v0), (u1, v0), (u1, v1), (u0, v1))])
    along, mid = (ax, (v0 + v1) / 2) if u1 - u0 >= v1 - v0 else (ay, (u0 + u1) / 2)
    across = ay if along is ax else ax
    rest = poly.difference(nave.buffer(0.05))
    for g in (rest.geoms if hasattr(rest, 'geoms') else [rest]):
        if g.is_empty or g.geom_type != 'Polygon' or g.area < 5:
            continue
        g = shapely.geometry.polygon.orient(g.simplify(0.2), 1.0)
        z = np.array(g.centroid.coords[0])
        lo, hi = (u0, u1) if along is ax else (v0, v1)
        s = z @ along
        if (s < lo or s > hi) and abs(z @ across - mid) < half * 0.6:
            # the choir: its roof comes to the end of the ridge
            p = along * (lo if s < lo else hi) + across * mid; zt = top
        else:
            e = np.clip(s, lo, hi); side = mid + (half * 0.75) * (1 if z @ across > mid else -1)
            p = along * e + across * side; zt = h + half * pitch * 0.25
            if not (lo < s < hi):
                p = z; zt = h + math.sqrt(g.area) * 0.4
        k = np.array(g.exterior.coords)
        for a, b in zip(k[:-1], k[1:]):
            n = np.cross((b[0] - a[0], b[1] - a[1], 0.0), (p[0] - a[0], p[1] - a[1], zt - h))
            if n[2] <= 1e-3:
                continue
            m.face([(a[0], a[1], h), (b[0], b[1], h), (p[0], p[1], zt)], n / np.linalg.norm(n), SNOW, roofc, seed)
    for x, y, t in towers:
        steeple(m, x, y, ax, ay, t, low, seed)
    return True
