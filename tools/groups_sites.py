"""Pass 2 of the resort grouping: physically connected ski domains ("sites") out of OpenSkiMap areas.

A site = lifts and downhill runs that touch each other (TIGHT_M), plus separate pieces that one
named OpenSkiMap area holds together when that area is one compact domain (LOOSE_M) and not a
ticket alliance spread over many valleys. Alliances become a tag ("pass") on their sites.

Input : data-sources/openskimap/out/groups_cache.pkl  (tools/groups_extract.py)
Output: data-sources/openskimap/out/sites.pkl
"""
import collections, math, os, pickle, sys

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUTD = os.path.join(ROOT, 'data-sources', 'openskimap', 'out')
TIGHT_M = 90.0     # features closer than this are one piece
LOOSE_M = 1200.0   # pieces of one named area closer than this are one domain (village walk / ski bus)


class UF:
    def __init__(self, n):
        self.p = list(range(n))
    def find(self, a):
        p = self.p
        while p[a] != a:
            p[a] = p[p[a]]
            a = p[a]
        return a
    def union(self, a, b):
        a, b = self.find(a), self.find(b)
        if a != b:
            self.p[b] = a


def densify(pts, step_deg):
    out = [pts[0]]
    for i in range(1, len(pts)):
        ax, ay = pts[i - 1]
        bx, by = pts[i]
        k = math.cos(math.radians(ay))
        d = math.hypot((bx - ax) * k, by - ay)
        n = int(d / step_deg)
        for j in range(1, n + 1):
            t = j / (n + 1)
            out.append((ax + (bx - ax) * t, ay + (by - ay) * t))
        out.append(pts[i])
    return out


def cells(pts, cell_m, ends_only):
    """Grid cells (about cell_m wide) the line passes through; a 1-degree latitude band keeps them square."""
    cy = cell_m / 111320.0
    src = (pts[0], pts[-1]) if ends_only else densify(pts, cy * 0.7)
    out = set()
    for x, y in src:
        band = int(round(y))
        k = max(0.05, math.cos(math.radians(band)))
        out.add((band, int(math.floor(x * k / cy)), int(math.floor(y / cy))))
    return out


def components(feats, idx, cell_m):
    """Union the features `idx` (indices into feats) that come within about cell_m of each other.

    A lift connects only at its two stations (it flies over the runs in between), and a station
    reaches one cell further than a run does: people walk from the lift to the piste.
    """
    uf = UF(len(idx))
    grid = {}
    for li, fi in enumerate(idx):
        f = feats[fi]
        lift = f[0] == 'l'
        for band, cx, cyy in cells(f[4], cell_m, lift):
            if lift:
                for dx in (-1, 0, 1):
                    for dy in (-1, 0, 1):
                        grid.setdefault((band, cx + dx, cyy + dy), []).append(li)
            else:
                grid.setdefault((band, cx, cyy), []).append(li)
    for members in grid.values():
        a = members[0]
        for b in members[1:]:
            uf.union(a, b)
    return [uf.find(i) for i in range(len(idx))]


def links(f):
    """Does this feature tie pistes into one domain? Lifts and marked pistes do; ungroomed routes
    between valleys and long walking / bus connections do not."""
    if f[0] == 'l':
        return True
    fl = f[8]
    if fl & 8 or f[7] in ('freeride', 'extreme'):
        return False
    if fl & 2:
        return True
    return f[2] <= 0.4            # connection only


def main():
    d = pickle.load(open(os.path.join(OUTD, 'groups_cache.pkl'), 'rb'))
    areas, feats = d['areas'], d['feats']
    n = len(feats)
    link_idx = [i for i in range(n) if links(feats[i])]
    rest_idx = [i for i in range(n) if not links(feats[i])]
    comp = [-1] * n
    for li, c in enumerate(components(feats, link_idx, TIGHT_M)):
        comp[link_idx[li]] = link_idx[c]
    # a route hangs on the piece that holds most of its (smallest) ski area; else on other routes
    akm = collections.defaultdict(collections.Counter)
    for i in link_idx:
        for a in feats[i][1]:
            akm[a][comp[i]] += feats[i][2]
    loose = []
    for i in rest_idx:
        cands = [a for a in feats[i][1] if akm.get(a)]
        if cands:
            a = min(cands, key=lambda q: sum(akm[q].values()))
            comp[i] = akm[a].most_common(1)[0][0]
        else:
            loose.append(i)
    for li, c in enumerate(components(feats, loose, TIGHT_M)):
        comp[loose[li]] = loose[c]
    ckm = collections.Counter()
    for i in range(n):
        ckm[comp[i]] += feats[i][2]
    print('features', n, 'linking', len(link_idx), 'tight pieces', len(ckm), flush=True)

    akm = collections.defaultdict(collections.Counter)
    afe = collections.defaultdict(list)
    for i, f in enumerate(feats):
        for a in f[1]:
            if a in areas:
                akm[a][comp[i]] += f[2]
                afe[a].append(i)

    # is a named area one compact domain? cluster its own features with the loose gap
    uf = UF(n)                       # over tight pieces (named by a feature index)
    alliance = {}
    for a, idx in afe.items():
        if len(akm[a]) < 2:
            continue
        lc = components(feats, idx, LOOSE_M)
        lkm = collections.Counter()
        piece_cluster = {}
        for li, i in enumerate(idx):
            lkm[lc[li]] += feats[i][2]
            piece_cluster.setdefault(comp[i], lc[li])
        tot = sum(lkm.values()) or 1e-9
        top, topkm = lkm.most_common(1)[0]
        compact = topkm / tot >= 0.8
        alliance[a] = not compact
        if not areas[a]['n'] or not compact:
            continue                 # only a named, compact area may hold separate pieces together
        first = None
        for piece, cl in piece_cluster.items():
            # the piece must belong mostly to this area, else a neighbour gets swallowed
            if cl != top or akm[a][piece] < 0.6 * ckm[piece]:
                continue
            if first is None:
                first = piece
            else:
                uf.union(first, piece)
    site_of = [uf.find(comp[i]) for i in range(n)]
    pickle.dump({'site_of': site_of, 'alliance': alliance, 'piece': comp}, open(os.path.join(OUTD, 'sites.pkl'), 'wb'),
                protocol=pickle.HIGHEST_PROTOCOL)
    print('sites', len(set(site_of)), 'alliances', sum(1 for v in alliance.values() if v))


if __name__ == '__main__':
    main()
