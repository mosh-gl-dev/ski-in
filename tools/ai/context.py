"""Step 3: the per-turn context (the volatile tail of a request), from a fixture.

A fixture is what the phone would send, in site metres:
    {"heading_deg": 0, "span_m": 600, "center": [e, n], "finger": [e, n], "me": [e, n],
     "selected": "lift:b3", "riding": null, "visible": [ids] (optional, else computed), "profile": "phone",
     "focus_point": [e, n] | null (optional: the phone's focus point; else the focus of the last turn)}
"finger_ll" / "me_ll" / "center_ll" ([lat, lon]) are converted to site metres here and the GPS is dropped:
positions only ever leave as site metres and ids.

Ranking of candidates (as the phone, NavController.kt:307-340): selected > riding > finger (a point within
~26 dp, or within 80 m of a line) > on screen > me.

    python -I -X utf8 tools/ai/context.py 3e67d6a45d39 '{"finger": [-1308, 1259], "span_m": 600}'
"""
import json
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, os.path.join(ROOT, 'tools', 'sitedoc'))
import ops  # noqa: E402

LINE_M = 80          # finger within 80 m of a line
MAX_CAND = 6
MAX_VISIBLE = 60
MAX_TURNS = 3
KINDS = ('lift', 'run', 'seg', 'place', 'prop', 'crowd', 'note')


def ll_to_m(doc, ll):
    lat0, lon0 = doc['frame']['origin_ll']
    return [ops.rnd((ll[1] - lon0) * 111320 * math.cos(math.radians(lat0))), ops.rnd((ll[0] - lat0) * 111200)]


def frac_on(P, p):
    """(distance, fraction of length) of the point of polyline P nearest to p."""
    if len(P) < 2:
        return math.hypot(P[0][0] - p[0], P[0][1] - p[1]), 0.5
    L, acc, best = ops._plen(P), 0.0, None
    for i in range(len(P) - 1):
        a, b = P[i], P[i + 1]
        dx, dy = b[0] - a[0], b[1] - a[1]
        s2 = dx * dx + dy * dy
        f = 0.0 if s2 <= 0 else min(max(((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / s2, 0.0), 1.0)
        d = math.hypot(a[0] + f * dx - p[0], a[1] + f * dy - p[1])
        if best is None or d < best[0]:
            best = (d, (acc + f * math.sqrt(s2)) / L if L else 0.5)
        acc += math.sqrt(s2)
    return best


def alive(o):
    return not o.get('deleted') and not o.get('gone')


def locate(o, p, H):
    """(d_m, where) of point p against object o."""
    if o['kind'] in ops.RULES['point_kinds']:
        return math.hypot(o['at'][0] - p[0], o['at'][1] - p[1]), 'point'
    if o['kind'] == 'lift':
        d, t = frac_on(ops.lift_oriented(o, H), p)
        where = 'bottom' if t < 0.08 else 'top' if t > 0.92 else 'along t=%.2f' % t
    else:
        d = min(frac_on(P, p)[0] for P in ops.run_polys(o))
        q = ops.obj_nearest(o, p)
        where = 'on'
        if H is not None:
            S = ops._samples(ops.run_polys(o), 25.0)
            hs = [H.at(*s) for s in S]
            lo, hi = min(hs), max(hs)
            if hi - lo > 1:
                where = 'on h=%.2f' % ((H.at(*q) - lo) / (hi - lo))
    return d, (where if d <= 15 else 'beside, ' + where)


def candidates(doc, p, H, site_doc_kinds=KINDS):
    out = []
    for oid, o in doc['objects'].items():
        if o['kind'] not in site_doc_kinds or not alive(o):
            continue
        d, where = locate(o, p, H)
        if d <= LINE_M:
            out.append((round(d), oid, where))
    out.sort()
    keep = out[:MAX_CAND]                                     # every lift in range stays a candidate
    keep += [c for c in out[MAX_CAND:] if c[1].startswith('lift:')][:4]
    return sorted(keep)


def resolve_points(doc, fx):
    fx = dict(fx)
    for k in ('finger', 'me', 'center'):
        if fx.get(k + '_ll'):
            fx[k] = ll_to_m(doc, fx.pop(k + '_ll'))
        fx.pop(k + '_ll', None)
    return fx


def visible_ids(doc, fx, H, first):
    if fx.get('visible') is not None:
        ids = list(fx['visible'])
    else:
        c = fx.get('center') or fx.get('finger') or fx.get('me')
        ids = []
        if c is not None:
            half = float(fx.get('span_m', ops.SP['span_m_default'])) / 2
            near = []
            for oid, o in doc['objects'].items():
                if o['kind'] not in ('lift', 'run', 'place', 'prop') or not alive(o):
                    continue
                q = ops.obj_nearest(o, c)
                if abs(q[0] - c[0]) <= half and abs(q[1] - c[1]) <= half:
                    near.append((math.hypot(q[0] - c[0], q[1] - c[1]), oid))
            ids = [oid for _, oid in sorted(near)]
    seen, out = set(), []
    for i in list(first) + ids:
        if i and i not in seen:
            seen.add(i)
            out.append(i)
    return out[:MAX_VISIBLE]


def turn_line(n, t):
    ops_s = '; '.join(t.get('ops_summary') or []) or 'no ops'
    s = '%d. user: "%s"%s -> %s' % (n, t.get('say', ''), ' + a photo' if t.get('photo') else '', t.get('outcome', ''))
    s += ' | ops: %s' % ops_s
    if t.get('created'):
        s += ' | created: %s' % ', '.join(t['created'])
    if t.get('focus'):
        s += ' | focus: %s' % ', '.join(t['focus'])
    if t.get('ask'):
        s += ' | asked: %s' % t['ask']
    return s


def build(site, doc, fixture, turns=(), H='load'):
    """-> (text for the request tail, ctx dict for ops.Ctx). doc = the effective doc of this turn."""
    H = ops.load_heights(site) if H == 'load' else H
    fx = resolve_points(doc, fixture or {})
    span, heading = float(fx.get('span_m', ops.SP['span_m_default'])), float(fx.get('heading_deg', 0.0))
    fc = candidates(doc, fx['finger'], H) if fx.get('finger') is not None else []
    turns = list(turns)[-MAX_TURNS:]
    focus = (turns[-1].get('focus') or []) if turns else []
    focus_point = None
    if 'focus_point' in fx:                                   # the phone's own focus point (or null) wins: it knows
        fp = fx['focus_point']                                # about its undos, rejects and restarts, the turns do not
        if isinstance(fp, list) and len(fp) >= 2 and all(isinstance(v, (int, float)) and not isinstance(v, bool)
                                                         and math.isfinite(v) for v in fp[:2]):
            focus_point = [ops.rnd(float(v)) for v in fp[:2]]
    else:
        for f in focus:
            o = doc['objects'].get(f)
            if o is not None and alive(o):
                focus_point = [ops.rnd(v) for v in ops.obj_point(o, H)]
                break
    first = [fx.get('selected'), fx.get('riding')] + [c[1] for c in fc]
    vis = visible_ids(doc, fx, H, first)
    L = ['CONTEXT (this turn)',
         'camera: heading_deg %d (compass bearing of screen-up), span_m %d' % (heading, span)
         + (', center %s' % json.dumps(fx['center']) if fx.get('center') else '')]
    L.append('finger: %s' % (json.dumps(fx['finger']) if fx.get('finger') is not None else 'none'))
    L.append('finger candidates (nearest first): ' +
             ('; '.join('%s d=%dm %s' % (oid, d, w) for d, oid, w in fc) if fc else 'none'))
    L.append('selected: %s' % (fx.get('selected') or 'none'))
    L.append('riding: %s' % (fx.get('riding') or 'none'))
    L.append('me: %s' % (json.dumps(fx['me']) if fx.get('me') is not None else 'unknown'))
    L.append('visible (%d): %s' % (len(vis), ', '.join(vis) if vis else 'none'))
    L.append('focus_point: %s' % (json.dumps(focus_point) if focus_point else 'none'))
    L.append('recent turns: ' + ('none' if not turns else ''))
    L += ['  ' + turn_line(i + 1, t) for i, t in enumerate(turns)]
    ctx = {'heading_deg': heading, 'span_m': span, 'finger': fx.get('finger'), 'me': fx.get('me'),
           'focus_point': focus_point, 'finger_candidates': [c[1] for c in fc], 'profile': fx.get('profile', 'phone')}
    return '\n'.join(L) + '\n', ctx


if __name__ == '__main__':
    site = sys.argv[1]
    fx = json.loads(sys.argv[2]) if len(sys.argv) > 2 else {}
    text, ctx = build(site, ops.load_doc(site), fx)
    sys.stdout.write(text)
    print(json.dumps(ctx), file=sys.stderr)
