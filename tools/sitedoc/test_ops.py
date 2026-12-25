"""Runs every tools/sitedoc/golden/*.json case through ops.py; exit 1 on any failure.

    python -I -X utf8 tools/sitedoc/test_ops.py [-v] [name-substring ...]

A golden case (plain JSON, shared with the Kotlin JVM test):
    site, ctx (ops.Ctx fields; "heights": false runs without ground heights),
    doc_patch {rev, gone[], unstable[]} applied to the base doc, crowd[] and history[] (stored batches),
    then one input: batch (an envelope, dense or sparse ops) or response (+ batch_meta), or neither (fold only);
    expect {ok, errors[codes in op order], diff{class: ids} (absent classes empty), objects{id: {path: value}},
            at_m{id: [e, n]} + tol_m, res[subset per op], orphans[{batch, op}], reverted[], ask,
            py{...} extra python-only checks}.
Ids in expect may be 'tmp:<name>' (the u: id minted for that tmp in the input batch). Paths are dotted
(props.colour, sections.0.line.-1); '#absent' means missing.
Every ok case also checks: the base is not modified, fold is deterministic, applying the batch on the
previous effective doc equals folding the whole log, and resolving the batch twice gives the same result.
"""
import copy
import glob
import json
import math
import os
import sys

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import ops  # noqa: E402

GOLDEN = os.path.join(HERE, 'golden')
_DOCS = {}


def base_doc(site):
    if site not in _DOCS:
        _DOCS[site] = ops.load_doc(site)
    return _DOCS[site]


def expand_mint(c):
    """'MINT:<batch>:<tmp>' anywhere in a case -> the u: id ops.mint gives (used when writing goldens)."""
    s = json.dumps(c, ensure_ascii=False)
    while 'MINT:' in s:
        i = s.index('MINT:')
        j = s.index('"', i)
        _, b, t = s[i:j].split(':', 2)
        s = s[:i] + ops.mint(b, t) + s[j:]
    return json.loads(s)


def make_base(c):
    base = copy.deepcopy(base_doc(c['site']))
    p = c.get('doc_patch') or {}
    if 'rev' in p:
        base['rev'] = p['rev']
    for i in p.get('gone', []):
        base['objects'][i]['gone'] = True
    for i in p.get('unstable', []):
        base['objects'][i]['unstable'] = True
    return base


def run_case(c):
    base = make_base(c)
    ctx = ops.Ctx(c.get('ctx'), c['site'])
    crowd, hist = c.get('crowd', []), c.get('history', [])
    h0 = ops.obj_hash(base)
    batch = c.get('batch')
    if 'response' in c:
        m = dict(c.get('batch_meta') or {})
        batch, errs = ops.batch_from_response(c['response'], c['site'], m.pop('base_rev', 1), m.pop('batch', 'resp'), **m)
        if errs:
            return {'ok': False, 'errors': errs}
        if batch is None:                                      # an ask
            prev, rep = ops.fold(base, crowd, hist, ctx)
            return {'ok': True, 'errors': [], 'ask': True, 'prev': prev, 'effective': prev, 'diff': ops.diff(prev, prev),
                    'report': rep, 'base_hash': (h0, ops.obj_hash(base))}
    if batch is None:                                          # fold only
        empty, _ = ops.fold(base, crowd, [], ctx)
        eff, rep = ops.fold(base, crowd, hist, ctx)
        return {'ok': True, 'errors': [], 'prev': empty, 'effective': eff, 'diff': ops.diff(empty, eff), 'report': rep,
                'base_hash': (h0, ops.obj_hash(base)), 'fold_only': True}
    out = ops.propose(base, crowd, hist, batch, ctx)
    out['base_hash'] = (h0, ops.obj_hash(base))
    out['ctx'] = ctx
    out['input'] = batch
    out['base'] = base
    return out


def tmp_ids(out):
    b = out.get('batch') or {}
    m = {}
    for i, op in enumerate(b.get('ops', [])):
        r = (b.get('res') or [None] * (i + 1))[i]
        if r and r.get('u'):
            o = ops.norm_op(op)
            m[o.get('tmp') or '%s%d' % (o.get('op'), i)] = r['u']
    return m


def real_id(out, k):
    if k.startswith('tmp:'):
        return tmp_ids(out).get(k[4:], k)
    return k


def lookup_obj(c, out, k):
    return out['effective']['objects'].get(real_id(out, k))


def get_path(o, path):
    cur = o
    for part in path.split('.'):
        if isinstance(cur, list):
            try:
                cur = cur[int(part)]
            except (ValueError, IndexError):
                return '#absent'
        elif isinstance(cur, dict):
            if part not in cur:
                return '#absent'
            cur = cur[part]
        else:
            return '#absent'
    return cur


def check(c, out):
    e = c['expect']
    bad = []
    if out['ok'] != e['ok']:
        bad.append('ok %s, expected %s; errors %s' % (out['ok'], e['ok'], out.get('errors')))
        return bad
    if not out['ok']:
        codes = [x['code'] for x in out['errors']]
        if codes != e.get('errors'):
            bad.append('errors %s, expected %s (%s)' % (codes, e.get('errors'), out['errors']))
        return bad
    if bool(out.get('ask')) != bool(e.get('ask')):
        bad.append('ask %s, expected %s' % (out.get('ask'), e.get('ask')))
    want = {k: sorted(real_id(out, i) for i in v) for k, v in (e.get('diff') or {}).items()}
    for k in ops.CLASSES:
        if out['diff'].get(k, []) != want.get(k, []):
            bad.append('diff %s %s, expected %s' % (k, out['diff'].get(k), want.get(k, [])))
    for k, paths in (e.get('objects') or {}).items():
        o = lookup_obj(c, out, k)
        if paths == '#absent':
            if o is not None:
                bad.append('%s should be absent' % k)
            continue
        if o is None:
            bad.append('%s missing' % k)
            continue
        for p, v in paths.items():
            got = get_path(o, p)
            if got != v:
                bad.append('%s.%s = %r, expected %r' % (k, p, got, v))
    tol = e.get('tol_m', 0)
    for k, v in (e.get('at_m') or {}).items():
        o = lookup_obj(c, out, k)
        if o is None or 'at' not in o:
            bad.append('%s has no at' % k)
        elif math.hypot(o['at'][0] - v[0], o['at'][1] - v[1]) > tol + 1e-9:
            bad.append('%s at %s, expected %s (tol %s)' % (k, o['at'], v, tol))
    if 'res' in e:
        res = (out.get('batch') or {}).get('res') or []
        for i, want_r in enumerate(e['res']):
            got = res[i] if i < len(res) else None
            if want_r is None:
                if got is not None:
                    bad.append('res[%d] %s, expected null' % (i, got))
                continue
            for kk, vv in want_r.items():
                if (got or {}).get(kk) != vv:
                    bad.append('res[%d].%s = %r, expected %r' % (i, kk, (got or {}).get(kk), vv))
    rep = out.get('report') or {}
    if 'orphans' in e or rep.get('orphans'):
        got = sorted((o['batch'], o['op']) for o in rep.get('orphans', []))
        exp = sorted((o['batch'], o['op']) for o in e.get('orphans', []))
        if got != exp:
            bad.append('orphans %s, expected %s' % (got, exp))
    if 'reverted' in e and sorted(rep.get('reverted', [])) != sorted(e['reverted']):
        bad.append('reverted %s, expected %s' % (rep.get('reverted'), e['reverted']))
    if rep.get('rejected'):
        bad.append('stored batches rejected: %s' % rep['rejected'])
    # invariants
    h0, h1 = out['base_hash']
    if h0 != h1:
        bad.append('the base doc was modified')
    if out.get('incremental_equal') is False:
        bad.append('applying the batch on the previous state differs from folding the whole log')
    if out.get('batch') is not None:
        if ops.schema_errors(out['batch'], root=ops.BATCH_SCHEMA):
            bad.append('resolved batch breaks the envelope schema: %s' % ops.schema_errors(out['batch'], root=ops.BATCH_SCHEMA))
        again = ops.propose(out['base'], c.get('crowd', []), c.get('history', []), out['input'], out['ctx'])
        if ops.obj_hash(again['effective']) != ops.obj_hash(out['effective']) or again['batch'] != out['batch']:
            bad.append('resolving the batch twice gives different results')
    if 'effective' in out:
        eff2, _ = ops.fold(make_base(c), c.get('crowd', []), c.get('history', []) + ([out['batch']] if out.get('batch') else []),
                           ops.Ctx(c.get('ctx'), c['site']))
        if ops.obj_hash(eff2) != ops.obj_hash(out['effective']):
            bad.append('fold is not deterministic')
    bad += py_checks(c, out)
    return bad


def py_checks(c, out):
    bad = []
    py = c['expect'].get('py') or {}
    H = ops.load_heights(c['site'])
    if 'near_line' in py:
        q = py['near_line']
        o = lookup_obj(c, out, q['obj'])
        line = out['effective']['objects'][q['line']]
        P = ops.lift_oriented(line, H)
        p = o['at']
        d = math.hypot(*(a - b for a, b in zip(ops.nearest_on(P, p), p)))
        # fraction of the length up to the nearest point, from the bottom
        best, acc, frac = None, 0.0, None
        L = ops._plen(P)
        for i in range(len(P) - 1):
            a, b = P[i], P[i + 1]
            s = math.hypot(b[0] - a[0], b[1] - a[1])
            f = 0.0 if s == 0 else min(max(((p[0] - a[0]) * (b[0] - a[0]) + (p[1] - a[1]) * (b[1] - a[1])) / (s * s), 0), 1)
            qd = math.hypot(a[0] + f * (b[0] - a[0]) - p[0], a[1] + f * (b[1] - a[1]) - p[1])
            if best is None or qd < best:
                best, frac = qd, (acc + f * s) / L
            acc += s
        if d > q['tol_m'] or abs(frac - q['t']) > 0.01:
            bad.append('py near_line: %.2f m from %s at fraction %.3f, expected %.2f' % (d, q['line'], frac, q['t']))
        if H.at(*P[0]) >= H.at(*P[-1]):
            bad.append('py near_line: %s is not oriented bottom to top' % q['line'])
    if 'uphill' in py:
        q = py['uphill']
        a = lookup_obj(c, {'effective': out['prev'], 'batch': out.get('batch')}, q['obj'])
        b = lookup_obj(c, out, q['obj'])
        gain = H.at(*b['at']) - H.at(*a['at'])
        if gain < q['min_gain_m']:
            bad.append('py uphill: height gain %.2f m' % gain)
    if 'downhill' in py:
        q = py['downhill']
        a = lookup_obj(c, {'effective': out['prev'], 'batch': out.get('batch')}, q['obj'])
        b = lookup_obj(c, out, q['obj'])
        drop = H.at(*a['at']) - H.at(*b['at'])
        if drop < q['min_drop_m']:
            bad.append('py downhill: height drop %.2f m' % drop)
    return bad


def main():
    args = [a for a in sys.argv[1:] if not a.startswith('-')]
    verbose = '-v' in sys.argv
    files = sorted(glob.glob(os.path.join(GOLDEN, '*.json')))
    if args:
        files = [f for f in files if any(a in os.path.basename(f) for a in args)]
    if not files:
        print('no golden cases')
        return 1
    fails = 0
    for f in files:
        c = json.load(open(f, encoding='utf-8'))
        try:
            out = run_case(c)
            bad = check(c, out)
        except Exception as ex:                                # a crash is a failure, not a stop
            import traceback
            bad = ['crash: %r' % ex] + (traceback.format_exc().splitlines() if verbose else [])
            out = {}
        name = os.path.basename(f)
        if bad:
            fails += 1
            print('FAIL', name)
            for b in bad:
                print('    ', b)
        elif verbose:
            d = {k: v for k, v in out.get('diff', {}).items() if v}
            print('ok  ', name, d if out.get('ok') else [x['code'] for x in out.get('errors', [])])
    print('%d/%d golden cases pass' % (len(files) - fails, len(files)))
    return 1 if fails else 0


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    sys.exit(main())
