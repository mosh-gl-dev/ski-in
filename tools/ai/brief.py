"""Step 3: the site brief, one line per named object, built by code from the doc (never by hand).

    python -I -X utf8 tools/ai/brief.py 3e67d6a45d39 [--doc path] [--out file]

It is the cached part of every request (a stable prefix per doc rev). Positions are site metres [e, n]
(the doc frame), never GPS. Prints a token estimate on stderr.
"""
import argparse
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(os.path.dirname(HERE))
sys.path.insert(0, os.path.join(ROOT, 'tools', 'sitedoc'))
import ops  # noqa: E402

DIRS = ['N', 'NNE', 'NE', 'ENE', 'E', 'ESE', 'SE', 'SSE', 'S', 'SSW', 'SW', 'WSW', 'W', 'WNW', 'NW', 'NNW']
NEAR_M = 250


def bearing(a, b):
    ang = math.degrees(math.atan2(b[0] - a[0], b[1] - a[1])) % 360
    return DIRS[int((ang + 11.25) // 22.5) % 16]


def pt(p):
    return '[%d,%d]' % (ops.rnd(p[0]), ops.rnd(p[1]))


def est_tokens(s):
    """Rough: ~4 ASCII chars per token, ~1.6 per Hebrew char."""
    heb = sum(1 for ch in s if '\u0590' <= ch <= '\u05ff')
    return int((len(s) - heb) / 4 + heb / 1.6) + 1


def alive(o):
    return not o.get('deleted') and not o.get('gone')


def near_place(places, p, skip=None):
    best = None
    for pid, q in places:
        if pid == skip:
            continue
        d = math.hypot(q[0] - p[0], q[1] - p[1])
        if d <= NEAR_M and (best is None or d < best[0]):
            best = (d, pid)
    return ('at ' if best[0] <= 60 else 'near ') + best[1] if best else ''


def ends(o, H):
    """(bottom, top, length_m) of a lift or a run."""
    if o['kind'] == 'lift':
        P = ops.lift_oriented(o, H)
        return P[0], P[-1], ops._plen(P)
    L = sum(ops._plen(P) for P in ops.run_polys(o))
    if H is None:
        P = ops.run_polys(o)
        return P[0][0], P[-1][-1], L
    return ops.run_point(o, 0.0, H), ops.run_point(o, 1.0, H), L


def label(o):
    return ' '.join(x for x in (o.get('ref') or '', o.get('name') or '') if x) or '-'


def lines(doc, site):
    H = ops.load_heights(site)
    objs = doc['objects']
    places = [(k, o['at']) for k, o in sorted(objs.items()) if o['kind'] == 'place' and alive(o)]
    out = []
    for kind in ('lift', 'run', 'place', 'prop', 'crowd', 'note'):
        for oid in sorted(k for k, o in objs.items() if o['kind'] == kind and alive(o)):
            o, p = objs[oid], objs[oid].get('props') or {}
            f = [oid, label(o), o.get('he') or '-']
            if kind in ('lift', 'run'):
                b, t, L = ends(o, H)
                if kind == 'lift':
                    f += ['%s %s' % (p.get('lift_kind', '?'), p.get('seats', '?')), p.get('colour', '-')]
                else:
                    f.append(p.get('grade', '?'))
                f += [p.get('state', 'open'), 'len %d m %s' % (L, bearing(b, t)),
                      ('bottom %s %s' % (pt(b), near_place(places, b))).strip(),
                      ('top %s %s' % (pt(t), near_place(places, t))).strip()]
                if len(o.get('sections', [])) > 1:
                    f.append('%d sections (%s)' % (len(o['sections']), ', '.join(x['id'] for x in o['sections'])))
            elif kind == 'place':
                f += [p.get('place_kind', '?'), 'at %s' % pt(o['at'])]
            else:
                f += [' '.join('%s %s' % (k, v) for k, v in sorted(p.items()) if not isinstance(v, dict)) or '-',
                      ('at %s %s' % (pt(o['at']), near_place(places, o['at'], oid))).strip()]
            out.append(' | '.join(str(x) for x in f))
    return out


def build_brief(site, doc=None):
    doc = doc or ops.load_doc(site)
    t = doc.get('title') or {}
    nseg = sum(1 for o in doc['objects'].values() if o['kind'] == 'seg')
    head = [
        'SITE %s | %s | %s | doc rev %s' % (doc['site'], t.get('en', ''), t.get('he', ''), doc.get('rev', 1)),
        'Positions are site metres [east, north] from the site centre. Lifts and runs: bottom/top by ground height; '
        'len and compass direction go bottom to top.',
        'Refs as written also work as ids (lift:B3 = lift:b3). %d unnamed run pieces (seg:...) appear only as '
        'finger candidates. Rivers, roads and buildings are baked and read-only: they cannot be edited.' % nseg,
        'Fields: id | ref name | Hebrew name | kind | colour | state | length direction | bottom | top  (lifts)',
        '        id | ref name | Hebrew name | grade | state | length direction | bottom | top  (runs)',
        '        id | name | Hebrew name | place_kind | at  (places);  id | label | - | props | at  (props, crowds)',
        '',
    ]
    return '\n'.join(head + lines(doc, site)) + '\n'


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('site')
    ap.add_argument('--doc')
    ap.add_argument('--out')
    a = ap.parse_args()
    s = build_brief(a.site, ops.load_doc(a.site, a.doc) if a.doc else None)
    if a.out:
        open(a.out, 'w', encoding='utf-8', newline='\n').write(s)
    else:
        sys.stdout.write(s)
    print('brief: %d lines, %d chars, ~%d tokens (estimate)' % (s.count('\n'), len(s), est_tokens(s)), file=sys.stderr)


if __name__ == '__main__':
    main()
