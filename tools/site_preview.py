"""A flat picture of one site of a baked planet, to check its lifts, roads, houses and names
without a phone:  python -I -X utf8 tools/site_preview.py caucasus_5k fd890b34b239 [out.png] [zoom_km]"""
import json, os, sys
import numpy as np
import matplotlib
matplotlib.use('Agg')
import matplotlib.pyplot as plt

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_planet as bp

name, site_id = sys.argv[1], sys.argv[2]
out = sys.argv[3] if len(sys.argv) > 3 else os.path.join(bp.OUT, '%s_%s.png' % (name, site_id))
zoom = float(sys.argv[4]) if len(sys.argv) > 4 else 0.0
meta = json.load(open(os.path.join(bp.OUT, name + '.json'), encoding='utf-8'))
raw = open(os.path.join(bp.OUT, name + '.bin'), 'rb').read()
sec = lambda k: np.frombuffer(raw, dtype=meta['bin'][k]['type'], count=meta['bin'][k]['n'], offset=meta['bin'][k]['off'])
R = meta['R']
site = next(s for s in meta['sites'] if s['id'] == site_id)
c = np.array(site['c'])[None, :]
e, n = bp.frames(c)

def flat(P):
    P = P / np.linalg.norm(P, axis=1)[:, None]
    return bp.log_map(c[0], e[0], n[0], P, R)

fig, ax = plt.subplots(figsize=(16, 16), dpi=110)
ax.set_facecolor('#eef3f7')
pts = sec('line_pts').reshape(-1, 3); cnt = sec('line_cnt'); cls = sec('line_cls'); kind = sec('line_kind'); tint = sec('line_tint')
start = np.concatenate([[0], np.cumsum(cnt)]).astype(np.int64)
COL = {0: '#2a78ee', 1: '#e62b33', 2: '#111', 3: '#f79e1f', 5: '#9ea8bd', 7: '#444', 8: '#4a9be0'}
KN = {1: 'chair', 2: 'bubble', 3: 'gondola', 4: 'BIG', 5: 'TRAM', 6: 'DOUBLE', 7: 'drag', 8: 'carpet', 9: 'zip'}
mids = {}
for l in range(site['l0'], site['l0'] + site['ln']):
    x, y = flat(pts[start[l]:start[l + 1]])
    mids[l - site['l0']] = (x[len(x) // 2], y[len(y) // 2])
    if cls[l] == 4:
        t = int(tint[l]); col = '#%02x%02x%02x' % (t & 255, (t >> 8) & 255, (t >> 16) & 255) if t else '#333'
        ax.plot(x, y, color=col, lw=2.2 if kind[l] in (3, 4, 5, 6) else 1.3, ls='--' if kind[l] in (7, 9) else '-')
    else:
        ax.plot(x, y, color=COL.get(int(cls[l]), '#888'), lw=1.6 if cls[l] != 8 else 2.5, alpha=0.75)
for i, nm, ref, he in site.get('liftn', []):
    ax.annotate(('%s %s' % (ref, nm)).strip() + ' [%s]' % KN.get(int(kind[site['l0'] + i]), '?'), mids[i], fontsize=6.5, color='#000', bbox=dict(fc='#fff', ec='#333', lw=0.4, pad=0.8))
for i, txt in site.get('runn', []):
    ax.annotate(txt, mids[i], fontsize=5.5, color='#fff', ha='center', bbox=dict(boxstyle='round', fc=COL.get(int(cls[site['l0'] + i]), '#888'), ec='none', pad=0.15))
if 'road_pts' in meta['bin']:
    rp = sec('road_pts').reshape(-1, 3); rc = sec('road_cnt'); rs = np.concatenate([[0], np.cumsum(rc)]).astype(np.int64)
    for r in range(len(rc)):
        P = rp[rs[r]:rs[r + 1]]
        if (P / np.linalg.norm(P, axis=1)[:, None] @ c[0]).max() < np.cos((site['r'] + 2.5) / R):
            continue
        x, y = flat(P); ax.plot(x, y, color='#6b6f78', lw=3.5, solid_capstyle='round', zorder=1)
MARK = {'houseAlpine': ('s', '#b5651d', 5), 'houseCaucasus': ('s', '#b5651d', 5), 'hotelAlpine': ('s', '#d98c1f', 8), 'hotelGrand': ('s', '#d91f6a', 10),
        'apartmentBlock': ('s', '#7a4fd0', 9), 'churchSpire': ('P', '#000', 13), 'chapel': ('P', '#555', 7), 'mountainRestaurant': ('D', '#c22', 8),
        'alpineHut': ('D', '#844', 5), 'conifer': ('^', '#2e7d32', 3), 'coniferSnowy': ('^', '#5aa469', 3), 'snowCannon': ('.', '#e0b000', 4),
        'avalancheFence': ('_', '#555', 7), 'liftPylon': ('|', '#777', 4), 'tramPylon': ('|', '#000', 9), 'dragPylon': ('|', '#999', 3),
        'liftStation': ('o', '#0aa', 5), 'stationGondola': ('o', '#06c', 8), 'stationTram': ('o', '#00c', 9), 'dragStation': ('o', '#8cc', 3), 'chalet': ('s', '#a88', 4)}
for k in meta['bin']:
    if not k.startswith('inst_'):
        continue
    a = sec(k).reshape(-1, 6)
    near = a[:, :3] @ c[0] > np.cos((site['r'] + 1.5) / R)
    if not near.any():
        continue
    x, y = flat(a[near, :3].astype(float))
    m = MARK.get(k[5:], ('x', '#bbb', 3))
    ax.plot(x, y, m[0], color=m[1], ms=m[2], ls='none', label='%s %d' % (k[5:], near.sum()), alpha=0.85)
for p in site.get('places', []):
    x, y = flat(np.array([p[3:6]]))
    ax.annotate(p[0], (x[0], y[0]), fontsize=6, color=['#5a2ca0', '#b00', '#063', '#a05a00'][p[2]], style='italic')
ax.set_aspect('equal'); ax.legend(fontsize=7, loc='upper right', ncol=2)
if zoom:
    bx, by = flat(np.array([site['p']]))
    ax.set_xlim(-zoom, zoom); ax.set_ylim(-zoom, zoom)
ax.set_title('%s / %s   (km, north up)' % (name, site['t']))
fig.savefig(out, bbox_inches='tight')
print(out)
