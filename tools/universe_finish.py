#!/usr/bin/env python3
"""Stages 6 and 7 of the universe bake (see build_universe.py): the imaginary countries and the sea, the bake
asserts, the output files and the preview pictures. Imported by build_universe.py; not run on its own.
"""
import collections, hashlib, json, math, os, time

import numpy as np

RUN_COLOURS = {0: '#2e9e4f', 1: '#2b6fd6', 2: '#d63a2b', 3: '#1c1c1c', 4: '#1c1c1c', 5: '#e08a1e', 6: '#e08a1e',
               7: '#8a8f98', -1: '#8a8f98'}
LIFT_COLOUR = '#5b5f66'


def polyline_blocks(blocks, feats):
    """Index of the block of every polyline (the block of its first area)."""
    of_area = {}
    for bi, b in enumerate(blocks):
        for m in b.members:
            of_area[m] = bi
    return np.array([of_area[ids[0]] for ids in feats['areas']], dtype=np.int64)


def universe_vertices(blocks, feats, pb):
    """Universe position of every run / lift vertex: rigid, U = pos + Enu_block(lat, lon)."""
    per_vertex = np.repeat(pb, np.diff(feats['start']))
    uv = np.empty((len(feats['lon']), 2))
    for bi in np.unique(pb):
        m = per_vertex == bi
        b = blocks[bi]
        uv[m] = b.pos + b.enu.xy(feats['lon'][m], feats['lat'][m])
    return uv, per_vertex


def country_raster(B, cfg, blocks, feats, pb, uv, frame):
    """Imaginary countries and the sea on a grid in universe space.

    A cell belongs to the country of the nearest run / lift vertex (a vertex is labelled by its feature's own
    country when the feature has exactly one, else by the country of its block). A cell further than
    land.reach_km from every block is sea. Returns (codes, grid of indices into codes with -1 = sea, x0, y0,
    cell, label of every vertex).
    """
    from scipy.spatial import cKDTree
    L = cfg['land']
    cell = L['cell_km'] * 1000.0
    codes = sorted({b.cc for b in blocks} | {c[0] for c in feats['ccs'] if len(c) == 1})
    idx = {c: i for i, c in enumerate(codes)}
    lab_poly = np.array([idx[c[0]] if len(c) == 1 else idx[blocks[bi].cc] for c, bi in zip(feats['ccs'], pb)], dtype=np.int16)
    lab = np.repeat(lab_poly, np.diff(feats['start']))
    x0, y0, x1, y1 = frame
    xs = np.arange(x0 + cell / 2, x1, cell)
    ys = np.arange(y0 + cell / 2, y1, cell)
    gx, gy = np.meshgrid(xs, ys)
    q = np.stack([gx.ravel(), gy.ravel()], axis=1)
    grid = lab[cKDTree(uv).query(q)[1]].astype(np.int16)
    hull = cKDTree(np.concatenate([B.densify(b.pos + b.hull_xy, 1000.0) for b in blocks]))
    grid[hull.query(q)[0] > L['reach_km'] * 1000.0] = -1
    return codes, grid.reshape(len(ys), len(xs)), x0, y0, cell, lab


def check_bake(B, cfg, blocks, feats, warp, uv, raster):
    """The bake asserts. Every one raises BakeError; nothing is downgraded to a warning."""
    import shapely
    from shapely import STRtree
    codes, grid, x0, y0, cell, lab = raster
    res = {}
    if len(warp.flipped):
        raise B.BakeError('warp: %d flipped triangles' % len(warp.flipped))
    res['flipped_triangles'] = 0
    polys = np.array([shapely.polygons(b.pos + b.hull_xy) for b in blocks])
    a, b_ = STRtree(polys).query(polys, predicate='intersects')
    over = [(int(i), int(j)) for i, j in zip(a, b_) if i < j and polys[i].intersection(polys[j]).area > 1.0]
    if over:
        raise B.BakeError('blocks overlap in the universe: %s' % [(blocks[i].name, blocks[j].name) for i, j in over[:5]])
    res['overlapping_blocks'] = 0
    # round trip of run vertices through W (a deterministic sample: every k-th vertex)
    n = len(uv)
    sel = np.arange(0, n, max(1, n // 20000))
    ll, t = warp.inverse(uv[sel])
    if (t < 0).any():
        raise B.BakeError('warp: %d sampled run vertices outside the frame' % int((t < 0).sum()))
    mlat, mlon = B.m_per_deg(feats['lat'][sel])
    err_inv = np.hypot((ll[:, 0] - feats['lon'][sel]) * mlon, (ll[:, 1] - feats['lat'][sel]) * mlat)
    fw, t2 = warp.forward(feats['lon'][sel], feats['lat'][sel])
    if (t2 < 0).any():
        raise B.BakeError('warp: %d sampled run vertices have no forward image' % int((t2 < 0).sum()))
    err_fwd = np.hypot(fw[:, 0] - uv[sel, 0], fw[:, 1] - uv[sel, 1])
    res['round_trip_sample'] = int(len(sel))
    res['round_trip_inverse_max_m'] = float(err_inv.max())
    res['round_trip_forward_max_m'] = float(err_fwd.max())
    lim = 0.5
    if err_inv.max() > lim or err_fwd.max() > lim:
        raise B.BakeError('warp: run vertex round trip %.3f m inverse / %.3f m forward, limit %.2f m'
                          % (err_inv.max(), err_fwd.max(), lim))
    # every run vertex lies in a cell of its own country, or next to one (the raster is coarse: one cell of slack)
    ci = np.clip(((uv[sel, 0] - x0) / cell).astype(int), 0, grid.shape[1] - 1)
    ri = np.clip(((uv[sel, 1] - y0) / cell).astype(int), 0, grid.shape[0] - 1)
    ok = np.zeros(len(sel), dtype=bool)
    for dr in (-1, 0, 1):
        for dc in (-1, 0, 1):
            ok |= grid[np.clip(ri + dr, 0, grid.shape[0] - 1), np.clip(ci + dc, 0, grid.shape[1] - 1)] == lab[sel]
    res['sampled_vertices_outside_own_country'] = int((~ok).sum())
    if (~ok).any():
        raise B.BakeError('countries: %d sampled run vertices are not in or next to their own country' % int((~ok).sum()))
    return res


def great_circle_km(lat1, lon1, lat2, lon2):
    la1, lo1, la2, lo2 = map(math.radians, (lat1, lon1, lat2, lon2))
    h = math.sin((la2 - la1) / 2) ** 2 + math.cos(la1) * math.cos(la2) * math.sin((lo2 - lo1) / 2) ** 2
    return 2 * 6371.0 * math.asin(math.sqrt(h))


def compass_deg(lat1, lon1, lat2, lon2):
    """Initial great-circle bearing, degrees clockwise from north."""
    la1, la2, dl = math.radians(lat1), math.radians(lat2), math.radians(lon2 - lon1)
    return math.degrees(math.atan2(math.sin(dl) * math.cos(la2),
                                   math.cos(la1) * math.sin(la2) - math.sin(la1) * math.cos(la2) * math.cos(dl))) % 360


def write_outputs(B, cfg, areas, blocks, clusters, feats, warp, uv, raster, tier, checks):
    u = cfg['universe']
    codes, grid, x0, y0, cell, lab = raster
    layout = {'universe': u, 'anchor': cfg['anchor'], 'blocks': {
        b.key: {'name': b.name, 'cc': b.cc, 'km': b.km, 'tier': tier[b.key], 'lat0': b.lat0, 'lon0': b.lon0,
                'u': round(float(b.pos[0]), 2), 'v': round(float(b.pos[1]), 2), 'members': sorted(b.members)}
        for b in blocks}}
    with open(os.path.join(B.OUT, 'layout_%s.json' % u), 'w', encoding='utf-8') as fh:
        json.dump(layout, fh, ensure_ascii=False, indent=0, sort_keys=True)
    with open(os.path.join(B.OUT, 'warp_%s.json' % u), 'w') as fh:
        json.dump({'vertices': [[round(float(p[0]), 6), round(float(p[1]), 6), round(float(q[0]), 2), round(float(q[1]), 2)]
                                for p, q in zip(warp.ll, warp.uv)],
                   'triangles': np.asarray(warp.simplices).tolist()}, fh)
    # test vectors for the Kotlin parity test: Enu of a block, and block -> universe
    vec = []
    for b in sorted(blocks, key=lambda b: (-b.km, b.key))[:40]:
        for xy in b.hull_xy[:3]:
            lon, lat = (float(v) for v in b.enu.lonlat(xy))
            e, n = float(b.enu.east(lon)), float(b.enu.north(lat))
            vec.append({'block': b.key, 'lat0': b.lat0, 'lon0': b.lon0, 'lat': lat, 'lon': lon, 'east': e, 'north': n,
                        'u': float(b.pos[0]) + e, 'v': float(b.pos[1]) + n})
    with open(os.path.join(B.OUT, 'enu_vectors_%s.json' % u), 'w') as fh:
        json.dump(vec, fh, indent=0)

    def find(name):
        c = [b for b in blocks if any(name.lower() in areas[m]['name'].lower() for m in b.members)]
        return max(c, key=lambda b: b.km) if c else None

    pairs = []
    for n1, n2 in cfg.get('report_pairs', []):
        a, b_ = find(n1), find(n2)
        if a is None or b_ is None:
            pairs.append({'a': n1, 'b': n2, 'missing': n1 if a is None else n2})
            continue
        uk = float(np.hypot(*(a.pos - b_.pos))) / 1000.0
        rk = great_circle_km(a.lat0, a.lon0, b_.lat0, b_.lon0)
        pairs.append({'a': n1, 'b': n2, 'real_km': round(rk, 1), 'universe_km': round(uk, 1), 'ratio': round(uk / rk, 3),
                      'real_bearing_deg': round(compass_deg(a.lat0, a.lon0, b_.lat0, b_.lon0)),
                      'universe_bearing_deg': round(math.degrees(math.atan2(b_.pos[0] - a.pos[0], b_.pos[1] - a.pos[1])) % 360)})
    hull_all = np.concatenate([b.pos + b.hull_xy for b in blocks])
    summary = {
        'universe': u, 'areas': len(areas), 'blocks': len(blocks), 'clusters': len(clusters),
        'far_tier_blocks': sum(1 for b in blocks if tier[b.key] == 0),
        'blocks_per_country': dict(sorted(collections.Counter(b.cc for b in blocks).items())),
        'universe_extent_km': [round(float(np.ptp(hull_all[:, 0])) / 1000, 1), round(float(np.ptp(hull_all[:, 1])) / 1000, 1)],
        'run_lift_polylines': int(len(feats['kind'])), 'vertices': int(len(uv)),
        'warp_vertices': int(len(warp.uv)), 'warp_triangles': int(len(warp.simplices)),
        'country_cell_km': cfg['land']['cell_km'], 'land_cells': int((grid >= 0).sum()), 'sea_cells': int((grid < 0).sum()),
        'checks': checks, 'pairs': pairs, 'seconds': round(time.time() - B.T0, 1),
    }
    with open(os.path.join(B.OUT, 'summary_%s.json' % u), 'w', encoding='utf-8') as fh:
        json.dump(summary, fh, ensure_ascii=False, indent=1)
    return summary


def label_of(b):
    return ''.join(ch for ch in b.name.split(',')[0] if ord(ch) < 0x250).strip()[:28] or b.cc


def preview(B, cfg, blocks, feats, uv, raster, tier):
    import matplotlib
    matplotlib.use('Agg')
    import matplotlib.pyplot as plt
    from matplotlib.collections import LineCollection, PolyCollection
    u = cfg['universe']
    codes, grid, x0, y0, cell, lab = raster
    km = 1000.0
    labelled = [b for b in blocks if b.km >= cfg['preview']['label_km'] or (tier[b.key] == 0 and b.km < cfg['scope']['far_km'])]
    # ---- the universe
    h, w = grid.shape
    img = np.zeros((h, w, 3))
    img[:] = (0.20, 0.47, 0.74)                                                        # sea
    for i, c in enumerate(codes):
        t = (int(hashlib.sha1(c.encode()).hexdigest()[:4], 16) % 100) / 100.0
        img[grid == i] = (0.36 + 0.16 * t, 0.62 + 0.10 * (1 - t), 0.30 + 0.10 * t)     # a green per country
    ext = (x0 / km, (x0 + w * cell) / km, y0 / km, (y0 + h * cell) / km)
    fig, ax = plt.subplots(figsize=(30.0, 30.0 * h / w), dpi=100)
    ax.imshow(img, origin='lower', extent=ext, interpolation='nearest', zorder=0)
    xs = (x0 + (np.arange(w) + 0.5) * cell) / km
    ys = (y0 + (np.arange(h) + 0.5) * cell) / km
    ax.contour(xs, ys, grid, levels=np.arange(-0.5, len(codes)), colors='#27402a', linewidths=0.9, zorder=1)
    ax.add_collection(PolyCollection([(b.pos + b.hull_xy) / km for b in blocks], facecolors='#f7fafc',
                                     edgecolors='#c9d3dc', linewidths=0.3, zorder=2))
    start = feats['start']
    for kind, lw in ((0, 0.35), (1, 0.25)):
        segs, cols = [], []
        for j in np.nonzero(feats['kind'] == kind)[0]:
            segs.append(uv[start[j]:start[j + 1]] / km)
            cols.append(RUN_COLOURS[int(feats['diff'][j])] if kind == 0 else LIFT_COLOUR)
        ax.add_collection(LineCollection(segs, colors=cols, linewidths=lw, zorder=3))
    for i, c in enumerate(codes):
        rr, cc_ = np.nonzero(grid == i)
        if len(rr):
            ax.text(xs[int(np.median(cc_))], ys[int(np.median(rr))], c, fontsize=22, weight='bold', color='#12331a',
                    alpha=0.55, ha='center', va='center', zorder=4)
    for b in labelled:
        ax.text(b.pos[0] / km, (b.pos[1] + b.hull_xy[:, 1].max()) / km + 1.0, label_of(b), fontsize=6.5,
                color='#10202c', ha='center', va='bottom', zorder=5)
    ax.set_xlim(ext[0], ext[1]); ax.set_ylim(ext[2], ext[3])
    ax.set_aspect('equal'); ax.axis('off')
    fig.subplots_adjust(0, 0, 1, 1)
    fig.savefig(os.path.join(B.OUT, 'layout_%s.png' % u))
    plt.close(fig)
    # ---- the same blocks where they really are
    k = math.cos(math.radians(cfg['anchor']['lat']))
    fig, ax = plt.subplots(figsize=(30, 18), dpi=100)
    ax.set_facecolor('#dfe7ee')
    polys = []
    for b in blocks:
        ll = b.enu.lonlat(b.hull_xy)
        polys.append(np.stack([ll[:, 0] * k, ll[:, 1]], axis=1))
    ax.add_collection(PolyCollection(polys, facecolors='#3b6ea8', edgecolors='#3b6ea8', linewidths=1.2))
    for b in labelled:
        ax.text(b.lon0 * k, b.lat0 + 0.08, label_of(b), fontsize=6.5, ha='center')
    ax.autoscale(); ax.set_aspect('equal'); ax.axis('off')
    fig.subplots_adjust(0, 0, 1, 1)
    fig.savefig(os.path.join(B.OUT, 'layout_%s_real.png' % u))
    plt.close(fig)


def finish(B, cfg, areas, feats, blocks, clusters, warp):
    """B = the build_universe module (BakeError, log, OUT, densify, m_per_deg, T0)."""
    pb = polyline_blocks(blocks, feats)
    uv, _ = universe_vertices(blocks, feats, pb)
    raster = country_raster(B, cfg, blocks, feats, pb, uv, warp.frame_uv)
    B.log('countries:', len(raster[0]), 'grid', raster[1].shape, 'land cells', int((raster[1] >= 0).sum()))
    tier = {b.key: min(areas[m].get('tier', 1) for m in b.members) for b in blocks}
    # where every block is (universe km, relative to the frame of the picture): written before the asserts too,
    # it only needs the rigid placement of the blocks, not the warp between them
    x0, y0 = raster[2], raster[3]
    with open(os.path.join(B.OUT, 'blocks_%s.json' % cfg['universe']), 'w', encoding='utf-8') as fh:
        json.dump({'frame_km': [x0 / 1000.0, y0 / 1000.0, raster[1].shape[1] * raster[4] / 1000.0, raster[1].shape[0] * raster[4] / 1000.0],
                   'blocks': [{'key': b.key, 'name': b.name, 'cc': b.cc, 'km': b.km, 'tier': tier[b.key],
                               'x': round(float(b.pos[0]) / 1000.0, 3), 'y': round(float(b.pos[1]) / 1000.0, 3),
                               'r': round(float(np.hypot(b.hull_xy[:, 0], b.hull_xy[:, 1]).max()) / 1000.0, 3),
                               'lat0': b.lat0, 'lon0': b.lon0,
                               'members': [{'id': m, 'name': areas[m]['name'], 'km': areas[m]['km'],
                                            'lat': areas[m]['lat'], 'lon': areas[m]['lon']} for m in sorted(b.members)]}
                              for b in blocks]}, fh, ensure_ascii=False)
    B.log('blocks written')
    # the pictures are written BEFORE the asserts, so that a failed bake can still be looked at
    try:
        preview(B, cfg, blocks, feats, uv, raster, tier)
        B.log('preview written')
    except OSError as e:
        # (a picture that is open in a viewer cannot be replaced on Windows: not a reason to lose the bake)
        B.log('preview NOT written:', e)
    checks = check_bake(B, cfg, blocks, feats, warp, uv, raster)
    summary = write_outputs(B, cfg, areas, blocks, clusters, feats, warp, uv, raster, tier, checks)
    B.log('summary:', json.dumps(summary, ensure_ascii=False))
