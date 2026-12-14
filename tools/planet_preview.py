"""Quick look at a baked planet on the PC: two orthographic faces (front, back) as one PNG.
Run:  python -I tools/planet_preview.py caucasus_10k"""
import json, os, sys
import numpy as np
from PIL import Image
sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from build_planet import icosphere, OUT

name = sys.argv[1]
m = json.load(open(os.path.join(OUT, name + '.json'), encoding='utf-8'))
raw = open(os.path.join(OUT, name + '.bin'), 'rb').read()
def arr(k):
    b = m['bin'][k]
    return np.frombuffer(raw, dtype=b['type'], count=b['n'], offset=b['off'])
V, T = icosphere(m['n'])
assert np.allclose(V[len(V) // 3], m['check'], atol=1e-5)
h = arr('height').astype(float); col = arr('colour').reshape(-1, 3).astype(float); nrm = arr('normal').reshape(-1, 3).astype(float) / 127
R = m['R']; W = V * (R + h[:, None] / 1000 * 1.0)
S = 1100; img = np.zeros((S, S * 2, 3), np.uint8); img[:] = (8, 12, 28)
light = np.array([-0.4, 0.5, 0.75]); light /= np.linalg.norm(light)
for side, sx in ((1, 0), (-1, S)):
    P = W * np.array([side, 1, side]); N = nrm * np.array([side, 1, side])
    tri = T[(P[T[:, 0], 2] > 0) | (P[T[:, 1], 2] > 0)]
    # splat triangle centres (3 sub-samples each), far first
    for wgt in ((0.6, 0.2, 0.2), (0.2, 0.6, 0.2), (0.2, 0.2, 0.6), (1 / 3, 1 / 3, 1 / 3)):
        c = sum(P[tri[:, k]] * wgt[k] for k in range(3)); cc = sum(col[tri[:, k]] * wgt[k] for k in range(3)); nn = sum(N[tri[:, k]] * wgt[k] for k in range(3))
        o = np.argsort(c[:, 2])
        sh = np.clip(nn @ light, 0, 1) * 0.75 + 0.3
        px = ((c[:, 0] / (R * 1.12) + 1) * S / 2).astype(int); py = ((1 - c[:, 1] / (R * 1.12)) * S / 2).astype(int)
        ok = (px >= 0) & (px < S) & (py >= 0) & (py < S)
        o = o[ok[o]]
        img[py[o], sx + px[o]] = np.clip(cc[o] * sh[o, None], 0, 255)
    lp = arr('line_pts').reshape(-1, 3) * np.array([side, 1, side]); lp = lp[lp[:, 2] > 0]
    px = ((lp[:, 0] / (R * 1.12) + 1) * S / 2).astype(int); py = ((1 - lp[:, 1] / (R * 1.12)) * S / 2).astype(int)
    img[py, sx + px] = (200, 30, 40)
    if 'road_pts' in m['bin']:
        rp = arr('road_pts').reshape(-1, 3) * np.array([side, 1, side]); rp = rp[rp[:, 2] > 0]
        px = ((rp[:, 0] / (R * 1.12) + 1) * S / 2).astype(int); py = ((1 - rp[:, 1] / (R * 1.12)) * S / 2).astype(int)
        img[py, sx + px] = (70, 70, 80)
Image.fromarray(img).save(os.path.join(OUT, name + '_preview.png'))
print('wrote', name + '_preview.png')
