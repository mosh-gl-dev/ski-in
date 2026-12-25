"""Top-down before/after drawing of a site's doc with a batch applied; changed ids are highlighted.

    python -I -X utf8 tools/sitedoc/preview.py 3e67d6a45d39 --batch b1.json [--batch b2.json ...] --out p.png
    python -I -X utf8 tools/sitedoc/preview.py 3e67d6a45d39 --golden tools/sitedoc/golden/05_owner_compound_response.json --out p.png

A --batch file is a batch envelope or a model response (ops/reply_he/ask/focus). All but the last are the
history; the last is the change drawn. --golden takes the case's ctx, history and input. North is up, metres.
"""
import argparse
import json
import os
import sys

import matplotlib
matplotlib.use('Agg')
import matplotlib.pyplot as plt  # noqa: E402
import matplotlib.patheffects as pe  # noqa: E402

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import ops  # noqa: E402

GRADE = {'green': '#2e7d32', 'blue': '#1e63c6', 'red': '#d32f2f', 'black': '#17181b', 'other': '#8a8f94', 'link': '#b8bcc0'}
HILITE = '#ffd400'


def load_input(path, site, n):
    d = json.load(open(path, encoding='utf-8'))
    if 'reply_he' in d:
        b, errs = ops.batch_from_response(d, site, 1, 'preview-%d' % n)
        if errs:
            raise SystemExit('%s: %s' % (path, errs))
        return b
    return d


def draw(ax, st, changed, new_ids, extent, title):
    x0, x1, y0, y1 = extent
    H = None
    objs = st['objects']

    def inside(P):
        return any(x0 <= p[0] <= x1 and y0 <= p[1] <= y1 for p in P)

    def line(P, **kw):
        ax.plot([p[0] for p in P], [p[1] for p in P], solid_capstyle='round', **kw)

    for oid in sorted(objs):                                   # runs first, under the lifts
        o = objs[oid]
        if o['kind'] not in ('run', 'seg') or o.get('gone'):
            continue
        g = o.get('props', {}).get('grade', 'other')
        polys = [(s['line'], s.get('grade', g)) for s in o.get('segs', [])] if o['kind'] == 'run' else [(o['line'], g)]
        for P, gg in polys:
            if not inside(P):
                continue
            ls = (0, (2, 2)) if o.get('deleted') else '-'
            if oid in changed:
                line(P, color=HILITE, lw=7, alpha=0.8, zorder=2)
            line(P, color=GRADE.get(gg, '#8a8f94'), lw=1.4, alpha=0.35 if o.get('deleted') else 0.9, ls=ls, zorder=3)
    for oid in sorted(objs):
        o = objs[oid]
        if o['kind'] != 'lift' or o.get('gone'):
            continue
        P = ops.lift_chain(o)
        if not inside(P):
            continue
        col = o.get('props', {}).get('colour') or '#444444'
        ls = (0, (3, 2)) if o.get('deleted') else '-'
        if oid in changed:
            line(P, color=HILITE, lw=9, alpha=0.85, zorder=4)
        line(P, color=col, lw=2.6, ls=ls, alpha=0.35 if o.get('deleted') else 1.0, zorder=5)
        ax.plot([P[0][0], P[-1][0]], [P[0][1], P[-1][1]], 's', color=col, ms=4, zorder=6)
        mid = ops.point_at(P, 0.65 if oid in changed else 0.5)[0]     # off the middle, where added things often sit
        lab = ' '.join(x for x in (o.get('ref'), o.get('name')) if x)
        if oid in changed:
            pr = o.get('props', {})
            lab += ' (%s)' % ' '.join(str(x) for x in (pr.get('lift_kind'), pr.get('seats'), pr.get('state')) if x)
        if lab and x0 <= mid[0] <= x1 and y0 <= mid[1] <= y1:
            ax.text(mid[0], mid[1], lab, fontsize=8 if oid in changed else 6, zorder=9,
                    fontweight='bold' if oid in changed else 'normal', ha='center', va='bottom',
                    path_effects=[pe.withStroke(linewidth=2.5, foreground='white')])
    for oid in sorted(objs):
        o = objs[oid]
        if o['kind'] not in ('place', 'prop', 'crowd', 'note') or o.get('gone'):
            continue
        x, y = o['at']
        if not (x0 <= x <= x1 and y0 <= y <= y1):
            continue
        k = o.get('props', {}).get('place_kind', o['kind'])
        mk = {'food': 'o', 'peak': '^', 'village': 'D', 'landmark': 'p', 'prop': '.', 'crowd': 'x', 'note': 'P'}.get(k, 'o')
        hot = oid in changed
        if hot:
            ax.plot([x], [y], 'o', color=HILITE, ms=18, alpha=0.85, zorder=7)
        alpha = 0.35 if o.get('deleted') else 1
        if oid in new_ids:                                    # black star with a white rim, above labels
            ax.plot([x], [y], '*', color='#111111', mec='white', mew=1.2, ms=16, alpha=alpha, zorder=10)
        else:
            ax.plot([x], [y], mk, color='#c62828' if hot else '#333333', ms=7 if hot else 4, alpha=alpha, zorder=8)
        lab = o.get('name') or o.get('text') or (k if oid in new_ids else '')
        if oid in new_ids and not o.get('name'):
            lab = '%s (%s)' % (k, oid[:10])
        if lab and (hot or o['kind'] == 'place'):
            ax.text(x + 15, y + 15, lab, fontsize=8 if hot else 5.5, zorder=9, fontweight='bold' if hot else 'normal',
                    path_effects=[pe.withStroke(linewidth=2.5, foreground='white')])
    ax.set_xlim(x0, x1)
    ax.set_ylim(y0, y1)
    ax.set_aspect('equal')
    ax.set_title(title, fontsize=10)
    ax.set_xlabel('east, m')
    ax.set_ylabel('north, m')
    ax.grid(True, lw=0.3, alpha=0.4)


def extent_of(states, ids, pad=500, min_side=1600):
    xs, ys = [], []
    for st in states:
        for oid in ids:
            o = st['objects'].get(oid)
            if not o:
                continue
            P = [o['at']] if 'at' in o else (ops.lift_chain(o) if o['kind'] == 'lift' else [p for P in ops.run_polys(o) for p in P])
            xs += [p[0] for p in P]
            ys += [p[1] for p in P]
    if not xs:
        xs, ys = [-2000, 2000], [-2000, 2000]
    cx, cy = (min(xs) + max(xs)) / 2, (min(ys) + max(ys)) / 2
    side = max(max(xs) - min(xs), max(ys) - min(ys)) + 2 * pad
    side = max(side, min_side)
    return cx - side / 2, cx + side / 2, cy - side / 2, cy + side / 2


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('site')
    ap.add_argument('--batch', action='append', default=[])
    ap.add_argument('--golden')
    ap.add_argument('--ctx', help='ctx JSON (ops.Ctx fields)')
    ap.add_argument('--out', required=True)
    a = ap.parse_args()
    base = ops.load_doc(a.site)
    ctxd = json.loads(a.ctx) if a.ctx else {}
    hist, crowd, batch = [], [], None
    if a.golden:
        c = json.load(open(a.golden, encoding='utf-8'))
        ctxd = c.get('ctx', ctxd)
        hist, crowd = c.get('history', []), c.get('crowd', [])
        if 'response' in c:
            m = dict(c.get('batch_meta') or {})
            batch, errs = ops.batch_from_response(c['response'], a.site, m.pop('base_rev', 1), m.pop('batch', 'resp'))
            if errs:
                raise SystemExit(errs)
        else:
            batch = c.get('batch')
    else:
        bs = [load_input(p, a.site, n) for n, p in enumerate(a.batch)]
        hist, batch = bs[:-1], (bs[-1] if bs else None)
    ctx = ops.Ctx(ctxd, a.site)
    if batch is None:
        raise SystemExit('nothing to draw: give --batch or --golden')
    out = ops.propose(base, crowd, hist, batch, ctx)
    if not out['ok']:
        raise SystemExit('batch rejected: %s' % out['errors'])
    d = out['diff']
    changed = sorted({i for v in d.values() for i in v if not i.startswith('terrain:')})
    new_ids = set(d['NEW'])
    ext = extent_of([out['prev'], out['effective']], changed)
    fig, axs = plt.subplots(1, 2, figsize=(16, 8.4), dpi=110)
    draw(axs[0], out['prev'], set(changed), set(), ext, 'before')
    summary = '; '.join('%s %s' % (k, ', '.join(i if not i.startswith('u:') else i[:10] for i in v)) for k, v in d.items() if v)
    draw(axs[1], out['effective'], set(changed), new_ids, ext, 'after: ' + summary)
    fig.suptitle('%s  %s  batch %s' % (base.get('title', {}).get('en', a.site), a.site, out['batch'].get('batch')), fontsize=11)
    fig.tight_layout()
    os.makedirs(os.path.dirname(os.path.abspath(a.out)), exist_ok=True)
    fig.savefig(a.out)
    print('wrote', a.out, '|', summary)


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    main()
