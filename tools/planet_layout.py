"""Where the sites of a group stand on its planet, so that the planet reads like the map of the country: whoever is north of
a place on the map is north of it here, neighbours stay neighbours, and only the empty land between them is thrown away.

1. flat(): the real map with the empty land taken out. Every pair of neighbours wants to stand as it stands on the map, with
   its gap shortened (a gap under NEAR km stays exactly as it is, so that two mountains that really face each other
   over a valley still do); bodies never overlap.
2. ball(): the flat map laid round the sphere. Every site carries its own compass (e, n). The pairs of neighbours hold each other
   in the place and direction they have on the flat map, and the free land is shared out until there is no empty quarter.

Used by tools/build_planet.py for the groups in MAPPED.
"""
import json
import math
import os

import numpy as np
from scipy.sparse import coo_matrix, identity
from scipy.sparse.linalg import splu
from scipy.spatial import Delaunay, cKDTree

NEAR = 3.0      # km: a gap up to this is kept as it is on the map
FAR = 0.05      # how much of the rest of a gap is left
WIDEST = 6.0    # km: no gap between neighbours is wished wider than this
GAP = 0.6       # km between two bodies at least


def flat_xy(sites):
    """The map in kilometres (conic, true along the middle parallel)."""
    lat = np.radians([s.lat0 for s in sites]); lon = np.radians([s.lon0 for s in sites])
    la0 = (lat.min() + lat.max()) / 2; lo0 = (lon.min() + lon.max()) / 2
    n = math.sin(la0); r0 = 1 / math.tan(la0)
    r = r0 - (lat - la0); th = n * (lon - lo0)
    return np.stack([r * np.sin(th), r0 - r * np.cos(th)], axis=1) * 6371.0


def bodies(sites):
    body = np.concatenate([np.full(len(s.discs), i) for i, s in enumerate(sites)])
    d = np.array([q for s in sites for q in s.discs], dtype=float)
    return body, d[:, :2], d[:, 2]


def closest(sites, X, i, j):
    """(gap between the bodies of i and j, the direction in which they are nearest)."""
    a = np.array(sites[i].discs); b = np.array(sites[j].discs)
    v = (X[j] + b[None, :, :2]) - (X[i] + a[:, None, :2])
    L = np.hypot(v[..., 0], v[..., 1]); g = L - a[:, None, 2] - b[None, :, 2]
    k = np.unravel_index(int(np.argmin(g)), g.shape)
    return float(g[k]), v[k] / max(1e-9, L[k])


def neighbours(sites, X, across=230.0):
    """Who stands next to whom on the map: (i, j, gap, direction)."""
    tri = Delaunay(X + np.random.default_rng(5).normal(0, 1e-6, X.shape))
    E = {tuple(sorted((int(t[a]), int(t[b])))) for t in tri.simplices for a, b in ((0, 1), (1, 2), (0, 2))}
    for i, near in enumerate(cKDTree(X).query(X, k=min(len(X), 6))[1]):       # (a big body between two small ones hides nobody)
        E |= {tuple(sorted((i, int(j)))) for j in near if j != i}
    out = []
    for i, j in sorted(E):
        g, u = closest(sites, X, i, j)
        out.append((i, j, g, u))
    best = {}
    for i, j, g, _ in out:
        for a in (i, j):
            best.setdefault(a, []).append(g)
    best = {a: sorted(v) for a, v in best.items()}
    # (a line right across the country ties nobody, unless it is one of the nearest of somebody: Corsica)
    return [(i, j, g, u) for i, j, g, u in out if g < across or g <= best[i][min(2, len(best[i]) - 1)] or g <= best[j][min(2, len(best[j]) - 1)]]


def wish(g):
    return g if g < NEAR else min(WIDEST, NEAR + (g - NEAR) * FAR)


def part_flat(X, body, dxy, dr, w, gap=GAP, share=0.5):
    """One push of overlapping bodies apart: (moves, worst overlap)."""
    P = X[body] + dxy
    pr = cKDTree(P).query_pairs(2 * dr.max() + gap, output_type='ndarray')
    D = np.zeros_like(X); cnt = np.zeros(len(X)); worst = 0.0
    if len(pr):
        a, b = pr[:, 0], pr[:, 1]; k = body[a] != body[b]; a, b = a[k], b[k]
        v = P[a] - P[b]; L = np.maximum(np.hypot(*v.T), 1e-9); ov = dr[a] + dr[b] + gap - L; h = ov > 0
        a, b, v, L, ov = a[h], b[h], v[h], L[h], ov[h]
        if len(a):
            worst = float(ov.max()); t = v / L[:, None] * (ov * share)[:, None]; wa = (w[body[b]] / (w[body[a]] + w[body[b]]))[:, None]
            np.add.at(D, body[a], t * wa); np.add.at(D, body[b], -t * (1 - wa)); np.add.at(cnt, body[a], 1); np.add.at(cnt, body[b], 1)
    return D, worst


def flat(sites, log=print):
    X = flat_xy(sites); n = len(sites)
    E = neighbours(sites, X)
    body, dxy, dr = bodies(sites); w = np.array([s.foot for s in sites])
    I = np.array([e[0] for e in E]); J = np.array([e[1] for e in E]); g = np.array([e[2] for e in E]); u = np.array([e[3] for e in E])
    T = X[J] - X[I] - u * (g - np.array([wish(q) for q in g]))[:, None]
    k = 1.0 / (1.0 + np.maximum(g, 0) / 8.0)
    A = coo_matrix((np.concatenate([k, k, -k, -k]), (np.concatenate([I, J, I, J]), np.concatenate([I, J, J, I]))), shape=(n, n)).tocsc()
    b = np.zeros((n, 2)); np.add.at(b, J, T * k[:, None]); np.add.at(b, I, -T * k[:, None])
    solve = splu((A + identity(n, format='csc') * 1e-6).tocsc())
    Y = solve.solve(b)
    # the springs against the bodies: a wish held back by those in the way, again and again
    hold = splu((A + identity(n, format='csc') * 0.35).tocsc())
    for it in range(800):
        Y = hold.solve(b + 0.35 * Y)
        for _ in range(25):
            D, worst = part_flat(Y, body, dxy, dr, w)
            Y = Y + D
            if worst < 0.05:
                break
    for _ in range(3000):
        D, worst = part_flat(Y, body, dxy, dr, w)
        Y = Y + D
        if worst < 0.02:
            break
    Y -= (Y * w[:, None]).sum(0) / w.sum()
    log('flat map: %d pairs of neighbours, worst overlap %.2f km' % (len(E), worst))
    return X, Y, E


def turned(c, e, v):
    """c, e carried along the tangent step v (radians): the new place and the same compass."""
    a = np.linalg.norm(v, axis=1); d = v / np.maximum(a, 1e-12)[:, None]
    c2 = c * np.cos(a)[:, None] + d * np.sin(a)[:, None]
    k = (e * d).sum(1)[:, None]
    e2 = e + k * (d * (np.cos(a) - 1)[:, None] - c * np.sin(a)[:, None])
    c2 /= np.linalg.norm(c2, axis=1)[:, None]
    e2 -= (e2 * c2).sum(1)[:, None] * c2
    return c2, e2 / np.linalg.norm(e2, axis=1)[:, None]


def exp_at(c, e, n, xy, R):
    L = np.hypot(xy[:, 0], xy[:, 1]); a = L / R; k = np.where(L > 1e-9, np.sin(a) / np.maximum(L, 1e-9), 1 / R)
    return c * np.cos(a)[:, None] + (e * xy[:, :1] + n * xy[:, 1:2]) * k[:, None]


def to(c, p, R):
    """The step (km, tangent at c) from c to p."""
    co = np.clip((c * p).sum(1), -1, 1); v = p - c * co[:, None]
    return v / np.maximum(np.linalg.norm(v, axis=1), 1e-12)[:, None] * (np.arccos(co) * R)[:, None]


def net(Y):
    """The neighbours as a net of triangles that covers the whole ball: one more point, the last, stands for the rim of the map
    and is tied to all who live there."""
    n = len(Y); d = Delaunay(Y); T = d.simplices.copy()
    a, b, c = Y[T[:, 0]], Y[T[:, 1]], Y[T[:, 2]]
    left = (b[:, 0] - a[:, 0]) * (c[:, 1] - a[:, 1]) - (b[:, 1] - a[:, 1]) * (c[:, 0] - a[:, 0]) < 0
    T[left] = T[left][:, ::-1]
    e = {(int(t[i]), int(t[(i + 1) % 3])) for t in T for i in range(3)}
    rim = [(j, i, n) for i, j in e if (j, i) not in e]
    return np.concatenate([T, np.array(rim)]), [q[1] for q in rim]


def det(T, c):
    return np.einsum('ij,ij->i', c[T[:, 0]], np.cross(c[T[:, 1]], c[T[:, 2]]))


def ball(sites, Y, R, log=print, steps=4000, middle=(0.0, 0.0), soft=0.6, even=0.012):
    n = len(sites); body, dxy, dr = bodies(sites); w = np.array([s.foot for s in sites]); body_w = w[body]
    T3, rim = net(Y)
    # laid round the ball from the middle of the map outwards; the rim closes round the back like a purse
    mid = Y.mean(0)
    for k_ in range(4000):                              # (the middle of the smallest circle round it)
        far = int(np.argmax(np.hypot(*(Y - mid).T))); mid = mid + (Y[far] - mid) / (k_ + 2)
    mid = mid + np.array(middle)
    V = Y - mid; br = np.arctan2(V[:, 1], V[:, 0]); r = np.hypot(*V.T)
    hull = np.full(n, 1.0)
    for i, t in enumerate(br):                          # how far the rim is in the direction of everybody
        for q in T3[T3[:, 2] == n]:
            p1, p2 = V[q[0]], V[q[1]]
            if _hits(p1, p2, t):
                x = math.cos(t) * p1[1] - math.sin(t) * p1[0]; y = math.cos(t) * p2[1] - math.sin(t) * p2[0]
                m = p1 + (p2 - p1) * (x / (x - y) if x != y else 0.5); hull[i] = max(hull[i], math.hypot(*m))
    u = np.minimum(1.0, r / hull); o = np.argsort(u, kind='stable'); cum = np.cumsum(w[o]) - w[o] / 2
    th = np.empty(n); th[o] = np.arccos(1 - 2 * 0.95 * cum / w.sum())
    c = np.stack([np.sin(th) * np.cos(br), np.sin(th) * np.sin(br), np.cos(th)], axis=1)
    c = np.concatenate([c, [[0.0, 0.0, -1.0]]])
    nb = [sorted({int(x) for t in T3 if i in t for x in t} - {i}) for i in range(n + 1)]
    for it in range(400):                               # (and the net is combed until no triangle lies on its face)
        if det(T3, c).min() > 1e-5:
            break
        c = c + 0.3 * np.array([c[q].mean(0) / np.linalg.norm(c[q].mean(0)) for q in nb]); c /= np.linalg.norm(c, axis=1)[:, None]
    log('net: %d triangles, %d on their face after %d rounds' % (len(T3), int((det(T3, c) <= 0).sum()), it))
    g0 = c[n].copy(); c = c[:n]; e = None
    E = neighbours(sites, Y, 25.0)
    I = np.array([q[0] for q in E]); J = np.array([q[1] for q in E]); g = np.array([q[2] for q in E])
    T = Y[J] - Y[I]; k = 1.0 / (0.5 + np.maximum(g, 0) / 2.0)
    deg = np.zeros(n); np.add.at(deg, I, k); np.add.at(deg, J, k)
    S = np.random.default_rng(11).normal(size=(9000, 3)); S /= np.linalg.norm(S, axis=1)[:, None]
    pull = np.zeros((n, 3)); ghost = g0

    def compass(e, part):
        nn = np.cross(c, e); va = to(c[I], c[J], R); vb = to(c[J], c[I], R)
        ta = np.arctan2((va * nn[I]).sum(1), (va * e[I]).sum(1)) - np.arctan2(T[:, 1], T[:, 0])
        tb = np.arctan2((vb * nn[J]).sum(1), (vb * e[J]).sum(1)) - np.arctan2(-T[:, 1], -T[:, 0])
        s1 = np.zeros(n); s2 = np.zeros(n)
        np.add.at(s1, I, k * np.sin(ta)); np.add.at(s2, I, k * np.cos(ta)); np.add.at(s1, J, k * np.sin(tb)); np.add.at(s2, J, k * np.cos(tb))
        turn = np.arctan2(s1, s2) * part
        return e * np.cos(turn)[:, None] + nn * np.sin(turn)[:, None]

    def spring(ca, ea, cb, t):
        """Where b should go, seen from a: its direction is worth more than its distance, and too near more than too far."""
        na = np.cross(ca, ea); want = exp_at(ca, ea, na, t, R); v = to(cb, want, R)
        out = to(cb, ca, R); out /= np.maximum(np.linalg.norm(out, axis=1), 1e-9)[:, None]          # (towards a)
        along = (v * out).sum(1)[:, None]
        return v - out * along * np.where(along > 0, soft, 0.3)

    def go(c, e, D, most, fold=False):
        """A step that turns no triangle of the net over: who would do that stays where they are."""
        D = D - (D * c).sum(1)[:, None] * c
        L = np.linalg.norm(D, axis=1); D = D * np.minimum(1, most / np.maximum(L, 1e-9))[:, None]
        if fold:
            return turned(c, e, D / R)
        before = det(T3, np.concatenate([c, ghost[None]]))
        for _ in range(12):
            c2, e2 = turned(c, e, D / R)
            d2 = det(T3, np.concatenate([c2, ghost[None]]))
            bad = T3[(d2 < 4e-4) & (d2 < before)]
            if not len(bad):
                return c2, e2
            q = np.unique(bad); q = q[q < n]; D[q] *= 0.4 if _ < 10 else 0.0
        return turned(c, e, D * 0)
    up = np.tile([0.0, 1.0, 0.0], (n, 1)); e = np.cross(up, c); e = np.where(np.linalg.norm(e, axis=1)[:, None] < 1e-3, [1.0, 0, 0], e); e /= np.linalg.norm(e, axis=1)[:, None]
    for _ in range(60):
        e = compass(e, 0.6)
    for it in range(steps):
        q = it / steps
        ghost = c[rim].mean(0); ghost /= np.linalg.norm(ghost)
        D = np.zeros((n, 3)); np.add.at(D, J, spring(c[I], e[I], c[J], T) * k[:, None]); np.add.at(D, I, spring(c[J], e[J], c[I], -T) * k[:, None])
        D *= (0.4 / deg)[:, None]
        # the compass of a site is turned to where its neighbours really are
        e = compass(e, 0.3)
        # the free land is shared out: every site goes to the middle of the land that is nearest to it
        if it % 8 == 0:
            nn = np.cross(c, e); P = exp_at(c[body], e[body], nn[body], dxy, R)
            own = np.argmax(np.cos(np.clip(np.arccos(np.clip(S @ P.T, -1, 1)) - dr[None] / R, 0, math.pi)) + 1e-9 * dr[None], axis=1)
            who = body[own]; free = R * np.arccos(np.clip((S * P[own]).sum(1), -1, 1)) - dr[own]
            f = np.maximum(free, 0)                         # (land under a body pulls nobody; the further it lies empty, the more)
            v = to(c[who], S, R); v /= np.maximum(np.linalg.norm(v, axis=1), 1e-9)[:, None]
            pull = np.zeros((n, 3)); np.add.at(pull, who, v * (f ** 1.5)[:, None])
            pull *= (4 * math.pi * R * R / len(S)) / np.maximum(np.sqrt(w), 4.0)[:, None] * even
        D += pull * min(1.0, (1 - q) / 0.15)
        c, e = go(c, e, D, 0.8)
        for push in range(3 if q < 0.8 else 10 if it < steps - 1 else 4000):
            nn = np.cross(c, e); P = exp_at(c[body], e[body], nn[body], dxy, R)
            pr = cKDTree(P).query_pairs(2 * math.sin(min(1.5, (2 * dr.max() + GAP) / R / 2)), output_type='ndarray'); worst = 0.0
            i1, j1 = pr[:, 0], pr[:, 1]; m = body[i1] != body[j1]; i1, j1 = i1[m], j1[m]
            L = R * np.arccos(np.clip((P[i1] * P[j1]).sum(1), -1, 1)); ov = dr[i1] + dr[j1] + GAP - L; m = ov > 0
            i1, j1, ov = i1[m], j1[m], ov[m]
            if not len(ov):
                break
            worst = float(ov.max()); t = P[i1] - P[j1]; t /= np.maximum(np.linalg.norm(t, axis=1), 1e-9)[:, None]
            wa = body_w[j1] / (body_w[i1] + body_w[j1]); D = np.zeros((n, 3))
            np.add.at(D, body[i1], t * (ov * wa * 0.5)[:, None]); np.add.at(D, body[j1], -t * (ov * (1 - wa) * 0.5)[:, None])
            c, e = go(c, e, D, 1.0, push > 300)        # (the last squeeze may let a small one slip past another)
            if worst < 0.02:
                break
    log('ball: worst overlap left %.2f km' % worst)
    return c, e, np.cross(c, e), worst


def _hits(p, q, t):
    """Whether the ray from the middle at the angle t crosses the side p-q."""
    x = math.cos(t) * p[1] - math.sin(t) * p[0]; y = math.cos(t) * q[1] - math.sin(t) * q[0]
    if x * y > 1e-9:
        return False
    k = x / (x - y) if x != y else 0.5; m = p + (q - p) * k
    return m[0] * math.cos(t) + m[1] * math.sin(t) > 0


def upright(c, e, i):
    """The whole ball turned so that site i faces the one who opens the planet, with its north up."""
    M = np.stack([e[i], np.cross(c[i], e[i]), c[i]])
    return c @ M.T, e @ M.T


FILE = os.path.join(os.path.dirname(os.path.abspath(__file__)), 'planet_layout_%s.json')


def kept(group, sites, R, log=print):
    """The arrangement chosen for a group (tools/planet_layout_<group>.json: site id -> its place and its east), or a new one when a
    site came or went, or the planet has another size."""
    path = FILE % group
    d = json.load(open(path, encoding='utf-8')) if os.path.exists(path) else {}
    at = d.get('at') or {}
    if abs(d.get('R', 0) - R) < 1e-3 and all(s.id in at for s in sites):
        c = np.array([at[s.id][:3] for s in sites]); e = np.array([at[s.id][3:] for s in sites])
        c /= np.linalg.norm(c, axis=1)[:, None]; e -= (e * c).sum(1)[:, None] * c; e /= np.linalg.norm(e, axis=1)[:, None]
        worst = overlap(sites, c, e, R)
        log('layout: as kept in %s, worst overlap %.2f km' % (os.path.basename(path), worst))
        return c, e, worst
    X, Y, _ = flat(sites, log)
    c, e, n, worst = ball(sites, Y, R, log, middle=(15.0, 0.0), soft=0.45, even=0.008)
    return (*upright(c, e, max(range(len(sites)), key=lambda i: sites[i].km)), worst)


def overlap(sites, c, e, R):
    body, dxy, dr = bodies(sites); P = exp_at(c[body], e[body], np.cross(c, e)[body], dxy, R)
    L = dr[:, None] + dr[None] - R * np.arccos(np.clip(P @ P.T, -1, 1)); L[body[:, None] == body[None]] = -9
    return max(0.0, float(L.max()))


def keep(group, sites, c, e, R, note=''):
    c, e = upright(c, e, max(range(len(sites)), key=lambda i: sites[i].km))
    json.dump({'_about': 'Where every site stands on the planet (x, y, z) and which way its east is (x, y, z). Made by tools/planet_layout.py. ' + note, 'R': round(R, 6),
               'at': {s.id: [round(float(v), 6) for v in (*c[i], *e[i])] for i, s in enumerate(sites)}}, open(FILE % group, 'w', encoding='utf-8'), indent=0)


def judge(sites, c, e, R, log=print):
    """How much of the map is left: for every site its five nearest on the map."""
    X = flat_xy(sites); n = len(sites); nn = np.cross(c, e); body, dxy, dr = bodies(sites)
    P = exp_at(c[body], e[body], nn[body], dxy, R)
    gapp = np.full((n, n), 1e9); gapr = np.full((n, n), 1e9)
    Q = X[body] + dxy
    L = R * np.arccos(np.clip(P @ P.T, -1, 1)) - dr[:, None] - dr[None]; np.minimum.at(gapp, (body[:, None].repeat(len(body), 1), body[None].repeat(len(body), 0)), L)
    L = np.hypot(Q[:, None, 0] - Q[None, :, 0], Q[:, None, 1] - Q[None, :, 1]) - dr[:, None] - dr[None]; np.minimum.at(gapr, (body[:, None].repeat(len(body), 1), body[None].repeat(len(body), 0)), L)
    np.fill_diagonal(gapp, 1e9); np.fill_diagonal(gapr, 1e9)
    kept, err, wide = 0, [], []
    for i in range(n):
        a = np.argsort(gapr[i])[:5]; b = np.argsort(gapp[i])[:7]; kept += len(set(a) & set(b))
        for j in a:
            v = to(c[i][None], c[j][None], R)[0]
            t = math.atan2(v @ nn[i], v @ e[i]) - math.atan2(X[j, 1] - X[i, 1], X[j, 0] - X[i, 0]); err.append(abs(math.degrees(math.atan2(math.sin(t), math.cos(t))))); wide.append(gapp[i, j])
    S = np.random.default_rng(1).normal(size=(40000, 3)); S /= np.linalg.norm(S, axis=1)[:, None]
    hole = np.full(len(S), 99.0)
    for p, r in zip(P, dr):
        hole = np.minimum(hole, R * np.arccos(np.clip(S @ p, -1, 1)) - r)
    err = np.array(err)
    log('neighbours kept %.0f%%, direction off by %.0f deg (half), %.0f (nine of ten); gap to a neighbour %.1f km (half), %.1f (nine of ten); widest empty spot %.1f km from anybody, %.0f%% of the planet more than 4 km' % (
        100 * kept / 5 / n, np.median(err), np.quantile(err, .9), np.median(wide), np.quantile(wide, .9), hole.max(), 100 * (hole > 4).mean()))
    return gapp, gapr
