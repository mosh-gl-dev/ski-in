"""The baked ground of some sites from above, with the light from the north-west as on a map: is the valley a
valley?   python -I -X utf8 tools/ground_preview.py at_20k out.png <site id> [<site id> ...]"""
import json, os, sys, tempfile
import numpy as np
from PIL import Image, ImageDraw
from scipy.spatial import cKDTree
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_planet as bp

name, out, ids = sys.argv[1], sys.argv[2], sys.argv[3:]
m = json.load(open(os.path.join(bp.OUT, name + '.json'), encoding='utf-8'))
raw = open(os.path.join(bp.OUT, name + '.bin'), 'rb').read()
sec = lambda k: np.frombuffer(raw, dtype=m['bin'][k]['type'], count=m['bin'][k]['n'], offset=m['bin'][k]['off'])
cache = os.path.join(tempfile.gettempdir(), 'ico%d.npz' % m['n'])
if os.path.exists(cache):
    V = np.load(cache)['V']
else:
    V, _ = bp.icosphere(m['n']); np.savez(cache, V=V)
R = m['R']; tree = cKDTree(V)
h = sec('height').astype(float); col = sec('colour').reshape(-1, 3).astype(float); snow = sec('snow').astype(float) / 127; water = sec('water').astype(float)
pts = sec('line_pts').reshape(-1, 3); cnt = sec('line_cnt'); cls = sec('line_cls'); start = np.concatenate([[0], np.cumsum(cnt)]).astype(np.int64)
S = 620; tiles = []
for sid in ids:
    s = next(q for q in m['sites'] if q['id'] == sid)
    c = np.array(s['c']); e = np.array(s['e']); n = np.cross(c, e)
    half = s['r'] + 1.8; px = 2 * half / S
    y, x = np.mgrid[0:S, 0:S]; x = (x + .5) * px - half; y = half - (y + .5) * px
    P = bp.exp_map(c, e, n, x.ravel(), y.ravel(), R)
    d, k = tree.query(P, k=4); w = 1 / np.maximum(d, 1e-7) ** 2; w /= w.sum(1)[:, None]
    H = (h[k] * w).sum(1).reshape(S, S); C = (col[k] * w[..., None]).sum(1).reshape(S, S, 3); Sn = (snow[k] * w).sum(1).reshape(S, S); Wa = (water[k] * w).sum(1).reshape(S, S)
    gy, gx = np.gradient(H, px * 1000); N = np.stack([-gx, gy, np.ones_like(gx)], -1); N /= np.linalg.norm(N, axis=2)[..., None]
    lit = np.clip(N @ (np.array([-.5, .5, .6]) / np.linalg.norm([.5, .5, .6])), 0, 1); steep = 1 - N[..., 2]
    sn = np.clip((Sn - .43 - .5 * steep) / .14, 0, 1)[..., None]
    I = C * (1 - sn) + np.array([242, 247, 255.]) * sn
    I = np.where((Wa < 128)[..., None], np.array([50, 120, 190.]), I) * (0.45 + 0.75 * lit[..., None])
    im = Image.fromarray(np.clip(I, 0, 255).astype(np.uint8)); dr = ImageDraw.Draw(im)
    for l in range(s['l0'], s['l0'] + s['ln']):
        q = pts[start[l]:start[l + 1]].astype(float); q = q / np.linalg.norm(q, axis=1)[:, None]
        a, b = bp.log_map(c, e, n, q, R)
        dr.line([((u + half) / px, (half - v) / px) for u, v in zip(a, b)], fill={4: (20, 20, 20), 8: (30, 130, 230)}.get(int(cls[l]), (220, 50, 60)), width=1 if cls[l] != 8 else 2)
    dr.text((6, 4), '%s  %.0f km, top %d m' % (s['t'], 2 * half, s['top']), fill=(0, 0, 0)); tiles.append(im)
cols = min(3, len(tiles)); rows = -(-len(tiles) // cols)
sh = Image.new('RGB', (cols * S, rows * S))
for k, im in enumerate(tiles):
    sh.paste(im, (k % cols * S, k // cols * S))
sh.save(out); print(out)
