"""The ops core of the map document (docs/MAPDOC-PLAN.md, ops_language and layers_and_composition).

Python reference; the Kotlin DocOps follows it and both run tools/sitedoc/golden/*.json.

    effective, report = fold(base, crowd_batches, personal_batches, ctx)   # pure
    out = propose(base, crowd, personal, new_batch, ctx)                    # resolve + validate + fold + diff
    changes = diff(prev_effective, new_effective)                           # ids by change class

Ops come in two shapes, both accepted everywhere:
- dense: what the model returns under ops_schema.json (every field present, 'none' / '' for not given,
  props as [{k, v}] with string values);
- sparse: the hand form of the plan ({"op": "set", "id": "lift:b3", "props": {"colour": "red"}}).
norm_op() turns both into one canonical form. A stored batch keeps its ops as received and adds
res[i] (canonical id, minted u: id, resolved point at_m, revert target), so replay never re-resolves.

Frame: integer site metres [e, n] (the doc frame). Heights come from Planet.heightKm on the phone and from
data-sources/sitedocs/heights/<site>.heights.json here (tools/sitedoc/make_heights.py), used only for
uphill/downhill, the bottom/top of runs and which end of a lift is the bottom.
Points are rounded half up (floor(x + 0.5)) so Kotlin's Math.round gives the same integers.
"""
import base64
import copy
import hashlib
import json
import math
import os
import struct
import sys
import uuid

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from sitedoc_common import ROOT, doc_path  # noqa: E402

RULES = json.load(open(os.path.join(HERE, 'rules.json'), encoding='utf-8'))
SCHEMA = json.load(open(os.path.join(HERE, 'ops_schema.json'), encoding='utf-8'))
BATCH_SCHEMA = json.load(open(os.path.join(HERE, 'batch_schema.json'), encoding='utf-8'))
HEIGHTS_DIR = os.path.join(ROOT, 'data-sources', 'sitedocs', 'heights')
CLASSES = ('PROPS_LIVE', 'PROPS_REBUILD', 'HIDE', 'GEOM', 'NEW', 'TERRAIN')
SP = RULES['spatial']


class OpError(Exception):
    def __init__(self, code, msg):
        super().__init__('%s: %s' % (code, msg))
        self.code, self.msg = code, msg


def err(code, msg):
    raise OpError(code, msg)


def rnd(x):
    return int(math.floor(x + 0.5))


# ---------------------------------------------------------------- loading

def load_doc(site, path=None):
    return json.load(open(path or doc_path(site), encoding='utf-8'))


_MODELS = None


def models():
    """Model names of models.bin (prop/place 'model'), lower-case -> spelling."""
    global _MODELS
    if _MODELS is None:
        raw = open(os.path.join(ROOT, RULES['models_file']), 'rb').read()
        n = struct.unpack('<I', raw[4:8])[0]
        _MODELS = {k.lower(): k for k in json.loads(raw[8:8 + n])}
    return _MODELS


class Heights:
    """Bilinear ground heights on the fixture grid (metres)."""

    def __init__(self, d):
        self.step, self.e0, self.n0 = float(d['step_m']), float(d['e0']), float(d['n0'])
        self.nx, self.ny = int(d['nx']), int(d['ny'])
        raw = base64.b64decode(d['i16le_b64'])
        self.h = struct.unpack('<%dh' % (self.nx * self.ny), raw)
        self.header_sha1 = d.get('header_sha1')

    def at(self, e, n):
        x = min(max((e - self.e0) / self.step, 0.0), self.nx - 1.000001)
        y = min(max((n - self.n0) / self.step, 0.0), self.ny - 1.000001)
        i, j = int(math.floor(x)), int(math.floor(y))
        fx, fy = x - i, y - j
        h = self.h
        k = j * self.nx + i
        a = h[k] + fx * (h[k + 1] - h[k])
        b = h[k + self.nx] + fx * (h[k + self.nx + 1] - h[k + self.nx])
        return a + fy * (b - a)

    def grad(self, e, n, s):
        return ((self.at(e + s, n) - self.at(e - s, n)) / (2 * s), (self.at(e, n + s) - self.at(e, n - s)) / (2 * s))


_HEIGHTS = {}


def load_heights(site):
    if site not in _HEIGHTS:
        p = os.path.join(HEIGHTS_DIR, site + '.heights.json')
        _HEIGHTS[site] = Heights(json.load(open(p, encoding='utf-8'))) if os.path.exists(p) else None
    return _HEIGHTS[site]


class Ctx:
    """Per-turn context: camera, finger, GPS, profile. Positions are site metres."""

    def __init__(self, d=None, site=None, heights=True):
        d = d or {}
        self.span_m = float(d.get('span_m', SP['span_m_default']))
        self.heading_deg = float(d.get('heading_deg', 0.0))
        self.finger = d.get('finger')
        self.me = d.get('me')
        self.focus_point = d.get('focus_point')
        self.finger_candidates = list(d.get('finger_candidates', []))
        self.profile = d.get('profile', 'phone')
        self.heights = load_heights(site) if (heights and d.get('heights', True) and site) else None


# ---------------------------------------------------------------- schema (the subset the schema file uses)

def model_schema():
    """ops_schema.json as sent in output_config.format (without the $schema / $id annotations)."""
    return {k: v for k, v in SCHEMA.items() if k not in ('$schema', '$id')}


def _ieq(a, b):
    return isinstance(a, str) and isinstance(b, str) and a.lower() == b.lower()


def schema_errors(value, node=None, path='$', root=None):
    """Errors of value against ops_schema.json (enum/const compare case-insensitively, as the 5.5 models may
    change capitals)."""
    root = root or SCHEMA
    node = root if node is None else node
    if '$ref' in node:
        cur = root
        for part in node['$ref'].lstrip('#/').split('/'):
            cur = cur[part]
        return schema_errors(value, cur, path, root)
    if 'anyOf' in node:
        alts = node['anyOf']
        if isinstance(value, dict) and 'op' in value:      # ops: report against the variant the op names
            for a in alts:
                tgt = a
                if '$ref' in a:
                    tgt = root
                    for part in a['$ref'].lstrip('#/').split('/'):
                        tgt = tgt[part]
                c = tgt.get('properties', {}).get('op', {}).get('const')
                if c is not None and _ieq(c, value.get('op')):
                    return schema_errors(value, a, path, root)
        for a in alts:
            if not schema_errors(value, a, path, root):
                return []
        return ['%s: matches none of the alternatives' % path]
    out = []
    if 'const' in node:
        c = node['const']
        if not (value == c or _ieq(value, c)):
            return ['%s: must be %r' % (path, c)]
    if 'enum' in node:
        if not any(value == e or _ieq(value, e) for e in node['enum']):
            return ['%s: %r not in enum' % (path, value)]
    t = node.get('type')
    if t:
        types = t if isinstance(t, list) else [t]
        ok = False
        for ty in types:
            if ty == 'null' and value is None or ty == 'string' and isinstance(value, str) \
                    or ty == 'boolean' and isinstance(value, bool) \
                    or ty == 'integer' and isinstance(value, int) and not isinstance(value, bool) \
                    or ty == 'number' and isinstance(value, (int, float)) and not isinstance(value, bool) \
                    or ty == 'object' and isinstance(value, dict) or ty == 'array' and isinstance(value, list):
                ok = True
        if not ok:
            return ['%s: not %s' % (path, '/'.join(types))]
    if isinstance(value, dict):
        props = node.get('properties', {})
        for k in node.get('required', []):
            if k not in value:
                out.append('%s: missing %s' % (path, k))
        for k, v in value.items():
            if k in props:
                out += schema_errors(v, props[k], path + '.' + k, root)
            elif node.get('additionalProperties') is False:
                out.append('%s: unknown field %s' % (path, k))
    if isinstance(value, list) and 'items' in node:
        for i, v in enumerate(value):
            out += schema_errors(v, node['items'], '%s[%d]' % (path, i), root)
    return out


# ---------------------------------------------------------------- canonical ops

def _lower(v):
    return v.lower() if isinstance(v, str) else v


def norm_amount(amount, m=None):
    if isinstance(amount, dict):
        return {'m': amount.get('m')}
    a = _lower(amount)
    if a in (None, '', 'none'):
        return None
    if a == 'm':
        return {'m': m}
    return a


def norm_dir(d):
    """Lower-case a direction; for toward:/away: only the prefix (ids keep their spelling)."""
    if not isinstance(d, str):
        return d
    if ':' in d:
        pre, rest = d.split(':', 1)
        return pre.lower() + ':' + rest
    return d.lower()


def norm_anchor(a):
    if not isinstance(a, dict):
        return a
    out = {'ref': a.get('ref'), 'where': _lower(a.get('where') or 'point')}
    if out['where'] in ('along', 'between', 'beside') and a.get('t') is not None:
        out['t'] = a['t']                                     # t only means something for these
    side = _lower(a.get('side'))
    if side in ('left', 'right'):
        out['side'] = side
    if a.get('to'):
        out['to'] = a['to']
    off = a.get('offset')
    if isinstance(off, dict):
        d = off.get('dir')
        amt = norm_amount(off.get('amount'), off.get('m'))
        if d and _lower(d) != 'none' and amt is not None:
            out['offset'] = {'dir': norm_dir(d), 'amount': amt}
    return out


def norm_props(p):
    if isinstance(p, list):
        out = {}
        for kv in p:
            out[kv.get('k')] = kv.get('v')
        return out
    if isinstance(p, dict):                                   # nested station {} -> station.model / station.colour
        out = {}
        for k, v in p.items():
            if k == 'station' and isinstance(v, dict):
                for kk, vv in v.items():
                    out['station.' + kk] = vv
            else:
                out[k] = v
        return out
    return p


def norm_op(op):
    """Dense (schema) or sparse (hand) op -> canonical."""
    o = {'op': _lower(op.get('op'))}
    for k in ('id', 'tmp', 'batch', 'text', 'because', 'radius_m', 'delta_m'):
        if k in op and op[k] is not None and op[k] != '' or k == 'text' and k in op:
            o[k] = op[k]
    for k in ('kind', 'end', 'mode'):
        if op.get(k) is not None:
            o[k] = _lower(op[k])
    if 'props' in op:
        o['props'] = norm_props(op['props'])
    for k in ('at', 'to'):
        if isinstance(op.get(k), dict):
            o[k] = norm_anchor(op[k])
    if o['op'] == 'nudge':
        o['dir'] = norm_dir(op.get('dir'))
        o['amount'] = norm_amount(op.get('amount'), op.get('m'))
    return o


# ---------------------------------------------------------------- ids, uuid

def mint(batch_id, tmp):
    """u:<uuid v3 of 'skiin:<batch>:<tmp>'>, the same as java.util.UUID.nameUUIDFromBytes."""
    h = hashlib.md5(('skiin:%s:%s' % (batch_id, tmp)).encode('utf-8')).digest()
    return 'u:' + str(uuid.UUID(bytes=h, version=3))


def resolve_id(st, raw, tmps):
    if not isinstance(raw, str) or not raw:
        err('UNKNOWN_ID', 'no id')
    if raw in tmps:
        return tmps[raw]
    objs, aliases = st['objects'], st.get('aliases', {})
    x = raw
    for _ in range(5):
        if x in objs and not objs[x].get('gone'):
            return x
        if x in aliases:
            x = aliases[x]
            continue
        break
    low = raw.lower()
    if low in objs and not objs[low].get('gone'):
        return low
    if raw.split(':')[0].lower() in RULES['read_only_kinds']:
        err('KIND_OP', '%s: %ss are read-only' % (raw, raw.split(':')[0].lower()))
    err('UNKNOWN_ID', raw)


# ---------------------------------------------------------------- geometry

def _plen(P):
    return sum(math.hypot(P[i + 1][0] - P[i][0], P[i + 1][1] - P[i][1]) for i in range(len(P) - 1))


def point_at(P, t):
    """Point and unit tangent at fraction t of the length of polyline P."""
    if len(P) == 1:
        return (float(P[0][0]), float(P[0][1])), (1.0, 0.0)
    L = _plen(P)
    goal, acc = t * L, 0.0
    for i in range(len(P) - 1):
        a, b = P[i], P[i + 1]
        s = math.hypot(b[0] - a[0], b[1] - a[1])
        if s <= 0:
            continue
        if acc + s >= goal or i == len(P) - 2:
            f = min(max((goal - acc) / s, 0.0), 1.0)
            return (a[0] + f * (b[0] - a[0]), a[1] + f * (b[1] - a[1])), ((b[0] - a[0]) / s, (b[1] - a[1]) / s)
        acc += s
    return (float(P[-1][0]), float(P[-1][1])), (1.0, 0.0)


def nearest_on(P, p):
    best, bq = None, None
    if len(P) == 1:
        return (float(P[0][0]), float(P[0][1]))
    for i in range(len(P) - 1):
        a, b = P[i], P[i + 1]
        dx, dy = b[0] - a[0], b[1] - a[1]
        L2 = dx * dx + dy * dy
        f = 0.0 if L2 <= 0 else min(max(((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / L2, 0.0), 1.0)
        q = (a[0] + f * dx, a[1] + f * dy)
        d = math.hypot(q[0] - p[0], q[1] - p[1])
        if best is None or d < best:
            best, bq = d, q
    return bq


def lift_chain(o):
    """The lift as one polyline in line order (sections joined, a repeated joint point dropped)."""
    out = []
    for sec in o.get('sections', []):
        for p in sec['line']:
            if not out or out[-1] != p:
                out.append(p)
    return out


def lift_reversed(o, H):
    """True when the lift's line runs from top to bottom (zip lines, a few reversed ways)."""
    P = lift_chain(o)
    if H is None or len(P) < 2:
        return False
    return H.at(*P[-1]) < H.at(*P[0])


def lift_oriented(o, H):
    P = lift_chain(o)
    return P[::-1] if lift_reversed(o, H) else P


def run_polys(o):
    if o['kind'] == 'run':
        return [s['line'] for s in o.get('segs', [])]
    return [o['line']]


def _samples(polys, step=10.0):
    """Points every ~step metres along every polyline, in order (deterministic)."""
    out = []
    for P in polys:
        for i in range(len(P) - 1):
            a, b = P[i], P[i + 1]
            s = math.hypot(b[0] - a[0], b[1] - a[1])
            k = max(1, int(math.ceil(s / step)))
            for j in range(k):
                f = j / k
                out.append((a[0] + f * (b[0] - a[0]), a[1] + f * (b[1] - a[1])))
        out.append((float(P[-1][0]), float(P[-1][1])))
    return out


def run_point(o, t, H):
    """A run (or piece) at height fraction t (0 = its lowest point, 1 = its highest)."""
    if H is None:
        if o['kind'] == 'seg':
            return point_at(o['line'], t)[0]
        err('AMBIGUOUS', 'no ground heights for a point on run %s' % o.get('ref', ''))
    S = _samples(run_polys(o))
    hs = [H.at(*p) for p in S]
    lo, hi = min(hs), max(hs)
    goal = lo + t * (hi - lo)
    k = min(range(len(S)), key=lambda i: (abs(hs[i] - goal), i))
    return S[k]


def obj_point(o, H, t=0.5):
    """The representative point of an object: at for points, the middle (or t) of a line."""
    if o['kind'] in RULES['point_kinds']:
        return (float(o['at'][0]), float(o['at'][1]))
    if o['kind'] == 'lift':
        return point_at(lift_oriented(o, H), t)[0]
    return run_point(o, t, H)


def obj_nearest(o, p):
    if o['kind'] in RULES['point_kinds']:
        return (float(o['at'][0]), float(o['at'][1]))
    polys = [lift_chain(o)] if o['kind'] == 'lift' else run_polys(o)
    best = None
    for P in polys:
        q = nearest_on(P, p)
        d = math.hypot(q[0] - p[0], q[1] - p[1])
        if best is None or d < best[0]:
            best = (d, q)
    return best[1]


def amount_m(ctx, amount):
    bit = min(max(SP['amount_bit']['k'] * ctx.span_m, SP['amount_bit']['min_m']), SP['amount_bit']['max_m'])
    if isinstance(amount, dict):
        m = amount.get('m')
        if not isinstance(m, (int, float)) or isinstance(m, bool):
            err('PROP', 'amount m must be a number')
        lo, hi = RULES['ranges']['offset_m']
        if not lo < m <= hi:
            err('RANGE', 'offset %s m (allowed up to %d m)' % (m, hi))
        return float(m)
    k = {'bit': 1, 'some': SP['amount_some'], 'lot': SP['amount_lot']}.get(amount)
    if k is None:
        err('PROP', 'amount %r' % (amount,))
    return min(k * bit, SP['amount_max_m'])              # 'a lot' never exceeds the move limit


def dir_vector(st, ctx, d, base, tmps):
    fixed = {'north': (0.0, 1.0), 'south': (0.0, -1.0), 'east': (1.0, 0.0), 'west': (-1.0, 0.0)}
    if d in fixed:
        return fixed[d]
    if d in ('screen_left', 'screen_right'):
        h = math.radians(ctx.heading_deg)                       # heading: the compass bearing of screen-up
        right = (math.cos(h), -math.sin(h))
        return right if d == 'screen_right' else (-right[0], -right[1])
    if d in ('uphill', 'downhill'):
        H = ctx.heights
        if H is None:
            err('AMBIGUOUS', 'no ground heights for %s' % d)
        gx, gy = H.grad(base[0], base[1], SP['slope_step_m'])
        g = math.hypot(gx, gy)
        if g < SP['slope_min']:
            err('AMBIGUOUS', 'the ground is flat here, %s is not clear' % d)
        s = 1.0 if d == 'uphill' else -1.0
        return (s * gx / g, s * gy / g)
    if isinstance(d, str) and (d.startswith('toward:') or d.startswith('away:')):
        kind, ref = d.split(':', 1)
        tid = resolve_id(st, ref, tmps)
        if st['objects'][tid].get('deleted'):
            err('STATE', '%s is deleted' % tid)
        q = obj_nearest(st['objects'][tid], base)
        v = (q[0] - base[0], q[1] - base[1])
        L = math.hypot(*v)
        if L < 1.0:
            err('AMBIGUOUS', 'already at %s' % tid)
        s = 1.0 if kind == 'toward' else -1.0
        return (s * v[0] / L, s * v[1] / L)
    err('PROP', 'direction %r' % (d,))


def anchor_point(st, ctx, a, tmps):
    """Anchor intent -> site metres (floats)."""
    if not isinstance(a, dict) or not a.get('ref'):
        err('PROP', 'anchor without ref')
    where = a.get('where', 'point')
    if where not in RULES['enums']['where']:
        err('PROP', 'where %r' % (where,))
    t = a.get('t', 0.5)
    if not isinstance(t, (int, float)) or isinstance(t, bool):
        err('PROP', 't must be a number')
    lo, hi = RULES['ranges']['t']
    if not lo <= t <= hi:
        err('RANGE', 't %s' % t)
    ref, H = a['ref'], ctx.heights
    o = None
    if ref in ('finger', 'me', 'focus_point'):
        p = getattr(ctx, ref)
        if not p:
            err('UNKNOWN_ID', 'the context has no %s' % ref)
        base = (float(p[0]), float(p[1]))
        tangent = None
        if where not in ('point', 'beside'):
            err('KIND_OP', '%s is a point; where %s needs an object' % (ref, where))
    else:
        oid = resolve_id(st, ref, tmps)
        o = st['objects'][oid]
        if o.get('deleted'):
            err('STATE', '%s is deleted' % oid)
        line = o['kind'] in RULES['line_kinds']
        tangent = None
        if where in ('bottom', 'top', 'along') and not line:
            err('KIND_OP', '%s is a point; where %s needs a lift or a run' % (oid, where))
        if where == 'between':
            if not a.get('to'):
                err('PROP', 'between needs to')
            tid = resolve_id(st, a['to'], tmps)
            o2 = st['objects'][tid]
            if o2.get('deleted'):
                err('STATE', '%s is deleted' % tid)
            p1, p2 = obj_point(o, H), obj_point(o2, H)
            base = (p1[0] + t * (p2[0] - p1[0]), p1[1] + t * (p2[1] - p1[1]))
        elif o['kind'] == 'lift':
            tt = {'bottom': 0.0, 'top': 1.0, 'point': 0.5}.get(where, t)
            base, tangent = point_at(lift_oriented(o, H), tt)
        elif line:
            tt = {'bottom': 0.0, 'top': 1.0, 'point': 0.5}.get(where, t)
            base = run_point(o, tt, H)
            S = _samples(run_polys(o))
            k = min(range(len(S)), key=lambda i: (math.hypot(S[i][0] - base[0], S[i][1] - base[1]), i))
            a0, b0 = S[max(0, k - 1)], S[min(len(S) - 1, k + 1)]
            L = math.hypot(b0[0] - a0[0], b0[1] - a0[1]) or 1.0
            tangent = ((b0[0] - a0[0]) / L, (b0[1] - a0[1]) / L)
        else:
            base = obj_point(o, H)
    if where == 'beside':
        dist = amount_m(ctx, SP['beside_default'])
        side = a.get('side', 'right')
        if tangent is not None:                               # left/right of the line, looking from bottom to top
            n = (-tangent[1], tangent[0]) if side == 'left' else (tangent[1], -tangent[0])
        else:
            n = dir_vector(st, ctx, 'screen_left' if side == 'left' else 'screen_right', base, tmps)
        base = (base[0] + n[0] * dist, base[1] + n[1] * dist)
    off = a.get('offset')
    if off:
        v = dir_vector(st, ctx, off.get('dir'), base, tmps)
        m = amount_m(ctx, off.get('amount'))
        base = (base[0] + v[0] * m, base[1] + v[1] * m)
    return base


def check_site(st, p):
    lim = (float(st['frame'].get('r_km', 10.0)) + SP['site_edge_km']) * 1000.0
    d = math.hypot(p[0], p[1])
    if d > lim:
        err('OUTSIDE_SITE', 'point %d m from the site centre (limit %d m)' % (d, lim))


# ---------------------------------------------------------------- props

def _ctrl(s):
    """C0/C1 controls, line/paragraph separators, bidi embeddings/overrides/isolates (label spoofing) and lone
    surrogates. LRM/RLM (U+200E/F) stay allowed for mixed Hebrew text."""
    for c in s:
        o = ord(c)
        if o < 32 or 0x7f <= o < 0xa0 or o in (0x2028, 0x2029) or 0x202a <= o <= 0x202e \
                or 0x2066 <= o <= 0x2069 or 0xd800 <= o <= 0xdfff:
            return True
    return False


def check_props(kind, props, allow_empty=False):
    if not isinstance(props, dict) or not (props or allow_empty):
        err('PROP', 'no props')
    allowed = RULES['props_by_kind'].get(kind, [])
    out = {}
    for k in sorted(props):
        v = props[k]
        if k not in allowed:
            err('PROP', '%s has no prop %s' % (kind, k))
        ty = RULES['prop_types'][k]
        if ty == 'text':
            if not isinstance(v, str):
                err('PROP', '%s must be text' % k)
            if _ctrl(v):                                      # checked before strip: strip eats some controls
                err('PROP', '%s has control characters' % k)
            v = v.strip(' ')
            if not v.strip():
                err('PROP', '%s is empty' % k)
            if len(v) > RULES['text_max'][k]:                 # code points (Kotlin: codePointCount, not length)
                err('RANGE', '%s longer than %d' % (k, RULES['text_max'][k]))
        elif ty in ('int', 'number'):
            if isinstance(v, str):
                try:
                    v = float(v.strip())
                except ValueError:
                    err('PROP', '%s must be a number' % k)
            if isinstance(v, bool) or not isinstance(v, (int, float)) or isinstance(v, float) and not math.isfinite(v):
                err('PROP', '%s must be a number' % k)
            if ty == 'int':
                if v != int(v):
                    err('PROP', '%s must be a whole number' % k)
                v = int(v)
            elif v == int(v):
                v = int(v)
            lo, hi = RULES['ranges'][k]
            if not lo <= v <= hi:
                err('RANGE', '%s %s not in %s..%s' % (k, v, lo, hi))
        elif ty == 'bool':
            if isinstance(v, str) and v.strip().lower() in ('true', 'false'):
                v = v.strip().lower() == 'true'
            if not isinstance(v, bool):
                err('PROP', '%s must be true or false' % k)
        elif ty == 'enum':
            if k == 'model':
                opts = models()
                if not isinstance(v, str) or v.lower() not in opts:
                    err('PROP', 'model %r is not in models.bin' % (v,))
                v = opts[v.lower()]
            else:
                opts = RULES['enums'].get('%s.%s' % (k, kind)) or RULES['enums'][k]
                hit = [e for e in opts if isinstance(v, str) and e.lower() == v.strip().lower()]
                if not hit:
                    err('PROP', '%s %r not in %s' % (k, v, opts))
                v = hit[0]
        elif ty == 'colour':
            if not isinstance(v, str):
                err('PROP', '%s must be a colour' % k)
            s = v.strip().lower()
            if s in RULES['palette']:
                v = RULES['palette'][s]
            elif len(s) == 7 and s[0] == '#' and all(c in '0123456789abcdef' for c in s[1:]):
                v = s
            else:
                err('PROP', '%s %r: a palette name or #rrggbb' % (k, v))
        out[k] = v
    return out


def put_props(o, props):
    for k, v in props.items():
        if k in RULES['top_level_props']:
            o[k] = v
        elif k.startswith('station.'):
            o.setdefault('props', {}).setdefault('station', {})[k[8:]] = v
        else:
            o.setdefault('props', {})[k] = v
    if o['kind'] == 'run' and 'grade' in props:              # the run's grade is the grade of all its segments
        for s in o.get('segs', []):
            s.pop('grade', None)


# ---------------------------------------------------------------- apply

REF_WORDS = ('finger', 'me', 'focus_point', 'prev')


def check_tmp(st, tmp, tmps):
    """A tmp name must not shadow an id, an alias or a context word, and is used once per batch."""
    if not isinstance(tmp, str) or ':' in tmp or tmp.lower() in REF_WORDS or tmp in st['objects'] \
            or tmp in st.get('aliases', {}) or _ctrl(tmp):
        err('BATCH', 'tmp name %r is not allowed (it looks like an id or a context word)' % (tmp,))
    if tmp in tmps:
        err('BATCH', 'tmp %s used twice' % tmp)
    return tmp


def _base_point(rin, key='at_m'):
    if rin and rin.get(key):
        return (float(rin[key][0]), float(rin[key][1]))
    return None


def apply_op(st, op, i, ctx, tmps, bid, rin, live, deleted_now, layer):
    """Apply one canonical op to st in place; returns its res entry."""
    name = op.get('op')
    objs = st['objects']

    def target(need_ops=True):
        oid = resolve_id(st, op.get('id'), tmps)
        o = objs[oid]
        if need_ops and name not in RULES['ops_by_kind'].get(o['kind'], []):
            err('KIND_OP', '%s does not take %s' % (o['kind'], name))
        if o.get('unstable') and oid not in ctx.finger_candidates:
            err('AMBIGUOUS', '%s has no stable id; point at it' % oid)
        if oid in deleted_now:
            err('BATCH', '%s was deleted earlier in this batch' % oid)
        return oid, o

    def where_to(anchor):
        p = _base_point(rin) if not live else None
        if p is None:
            p = anchor_point(st, ctx, anchor, tmps)
        p = (rnd(p[0]), rnd(p[1]))
        check_site(st, p)
        return p

    if name == 'set':
        oid, o = target()
        if o.get('deleted'):
            err('STATE', '%s is deleted' % oid)
        props = check_props(o['kind'], norm_props(op.get('props')))
        put_props(o, props)
        return {'id': oid}

    if name == 'add':
        kind = op.get('kind')
        if kind in RULES['add_not_yet']:
            err('NOT_YET', 'adding a %s comes with lift geometry (step 9)' % kind)
        if kind not in RULES['add_kinds']:
            err('KIND_OP', 'cannot add a %s' % kind)
        tmp = check_tmp(st, op.get('tmp') or 'add%d' % i, tmps)
        props = check_props(kind, norm_props(op.get('props') or {}), allow_empty=True)
        p = where_to(op.get('at'))
        u = (rin or {}).get('u') if not live else None
        u = u or mint(bid, tmp)
        if u in objs:
            err('BATCH', '%s exists already' % u)
        o = {'kind': kind, 'r': 0, 'at': [p[0], p[1]], 'props': {}, 'src': ['batch:' + bid], 'anchor': op.get('at')}
        put_props(o, props)
        objs[u] = o
        tmps[tmp] = u
        return {'u': u, 'at_m': [p[0], p[1]]}

    if name == 'note':
        text = op.get('text')
        props = check_props('note', {'text': text})
        tmp = check_tmp(st, op.get('tmp') or 'note%d' % i, tmps)
        p = where_to(op.get('at'))
        u = ((rin or {}).get('u') if not live else None) or mint(bid, tmp)
        if u in objs:
            err('BATCH', '%s exists already' % u)
        objs[u] = {'kind': 'note', 'r': 0, 'at': [p[0], p[1]], 'text': props['text'], 'src': ['batch:' + bid],
                   'anchor': op.get('at')}
        tmps[tmp] = u
        return {'u': u, 'at_m': [p[0], p[1]]}

    if name in ('move', 'nudge'):
        oid, o = target()
        if o.get('deleted'):
            err('STATE', '%s is deleted' % oid)
        if name == 'move':
            p = where_to(op.get('to'))
        else:
            p = _base_point(rin) if not live else None
            if p is None:
                v = dir_vector(st, ctx, op.get('dir'), o['at'], tmps)
                m = amount_m(ctx, op.get('amount'))
                p = (o['at'][0] + v[0] * m, o['at'][1] + v[1] * m)
            p = (rnd(p[0]), rnd(p[1]))
            check_site(st, p)
        d = math.hypot(p[0] - o['at'][0], p[1] - o['at'][1])
        if live and d > SP['move_max_m']:
            err('TOO_FAR', 'a move of %d m (more than %d m needs a confirmation)' % (d, SP['move_max_m']))
        o['at'] = [p[0], p[1]]
        return {'id': oid, 'at_m': [p[0], p[1]]}

    if name == 'reshape_lift':
        oid, o = target()
        if o.get('deleted'):
            err('STATE', '%s is deleted' % oid)
        end = op.get('end')
        if end not in RULES['enums']['end']:
            err('PROP', 'end %r' % (end,))
        p = where_to(op.get('to'))
        P = lift_chain(o)
        rev = lift_reversed(o, ctx.heights)
        first = (end == 'bottom') != rev                         # which end of the line order moves
        A = P[0] if first else P[-1]
        Q = P[-1] if first else P[0]
        moved = math.hypot(p[0] - A[0], p[1] - A[1])
        if live and moved > SP['lift_end_move_max_m']:
            err('TOO_FAR', 'a lift end moved %d m (more than %d m needs a confirmation)' % (moved, SP['lift_end_move_max_m']))
        old_len = math.hypot(A[0] - Q[0], A[1] - Q[1])
        new_len = math.hypot(p[0] - Q[0], p[1] - Q[1])
        if new_len < SP['lift_ends_min_m']:
            err('RANGE', 'lift ends %d m apart (at least %d m)' % (new_len, SP['lift_ends_min_m']))
        if old_len > 0 and abs(new_len / old_len - 1.0) > SP['lift_len_change_max']:
            err('RANGE', 'lift length changes by %d%% (at most %d%%)' % (
                round(abs(new_len / old_len - 1) * 100), round(SP['lift_len_change_max'] * 100)))
        # a similarity around the fixed end Q that takes the old end A to p (mid-stations follow)
        za, zp, zq = complex(*A), complex(*p), complex(*Q)
        k = (zp - zq) / (za - zq)
        for sec in o['sections']:
            line = []
            for x in sec['line']:
                z = zq + (complex(*x) - zq) * k
                line.append([rnd(z.real), rnd(z.imag)])
            sec['line'] = line
            sec['pylons'] = SP['pylons_after_reshape']
        return {'id': oid, 'at_m': [p[0], p[1]]}

    if name == 'delete':
        oid, o = target()
        if o.get('deleted'):
            err('STATE', '%s is deleted already' % oid)
        o['deleted'] = True
        deleted_now.add(oid)
        return {'id': oid}

    if name == 'restore':
        oid, o = target()
        if not o.get('deleted'):
            err('STATE', '%s is not deleted' % oid)
        del o['deleted']
        return {'id': oid}

    if name in ('terrain', 'clear_trees'):
        rr = RULES['ranges']
        r = op.get('radius_m')
        lo, hi = rr['terrain_radius_m' if name == 'terrain' else 'clear_trees_radius_m']
        if not isinstance(r, (int, float)) or isinstance(r, bool) or not lo <= r <= hi:
            err('RANGE', 'radius_m %s not in %s..%s' % (r, lo, hi))
        entry = {'batch': bid, 'op': i, 'kind': name, 'radius_m': r}
        if name == 'terrain':
            mode, dm = op.get('mode'), op.get('delta_m')
            if mode not in RULES['enums']['terrain_mode']:
                err('PROP', 'mode %r' % (mode,))
            lo, hi = rr['terrain_delta_m']
            if not isinstance(dm, (int, float)) or isinstance(dm, bool) or not lo <= dm <= hi:
                err('RANGE', 'delta_m %s not in %s..%s' % (dm, lo, hi))
            entry.update(mode=mode, delta_m=dm)
        p = where_to(op.get('at'))
        entry['at_m'] = [p[0], p[1]]
        if RULES['not_yet_ops'].get(name) == ctx.profile:
            err('NOT_YET', '%s is not applied on the %s yet' % (name, ctx.profile))
        st.setdefault('terrain', []).append(entry)
        return {'at_m': [p[0], p[1]]}

    if name == 'revert':
        tid = (rin or {}).get('target') if not live else None
        if not tid:
            tid = revert_target(op.get('batch'), layer)
        if tid is None:
            err('UNKNOWN_ID', 'nothing to revert')
        b = next((x for x in layer if x.get('batch') == tid), None)
        if b is None:
            err('UNKNOWN_ID', 'batch %s is not in this layer' % tid)
        if is_revert_only(b):
            err('KIND_OP', 'a revert cannot be reverted')
        if tid in reverted_set(layer):
            err('STATE', 'batch %s is reverted already' % tid)
        return {'target': tid}

    err('KIND_OP', 'unknown op %r' % (name,))


def is_revert_only(b):
    ops = b.get('ops', [])
    return bool(ops) and all(_lower(o.get('op')) == 'revert' for o in ops)


def revert_target(ref, layer, reverted=None):
    """'prev' = the latest earlier batch of the layer that is not reverted and not itself a revert."""
    if ref and ref != 'prev':
        return ref
    reverted = reverted if reverted is not None else reverted_set(layer)
    for b in reversed(layer):
        if b.get('batch') not in reverted and not is_revert_only(b):
            return b.get('batch')
    return None


def reverted_set(layer):
    out = set()
    for n, b in enumerate(layer):
        for k, o in enumerate(b.get('ops', [])):
            if _lower(o.get('op')) != 'revert':
                continue
            res = (b.get('res') or [None] * (k + 1))
            t = res[k].get('target') if k < len(res) and res[k] else None
            out.add(t or revert_target(o.get('batch'), layer[:n], out))
    out.discard(None)
    return out


def apply_batch(st, batch, ctx, layer=(), live=True):
    """Validate and apply one batch on a copy of st (all or nothing).
    live: a new batch (resolve everything, enforce move limits); else a stored batch being replayed, which
    uses its res and turns ops on missing targets into orphans.
    Returns (state, resolved_batch, errors, orphans); on errors the state is st unchanged."""
    ops = batch.get('ops') or []
    errors, orphans = [], []
    if len(ops) > RULES['batch']['max_ops']:
        return st, None, [{'code': 'BATCH', 'op': None, 'msg': '%d ops (at most %d)' % (len(ops), RULES['batch']['max_ops'])}], []
    nrev = sum(1 for o in ops if isinstance(o, dict) and _lower(o.get('op')) == 'revert')
    if nrev > RULES['batch']['max_revert']:
        return st, None, [{'code': 'BATCH', 'op': None, 'msg': 'more than one revert'}], []
    if nrev and len(ops) > 1 and RULES['batch']['revert_alone']:   # so undoing an undo never needs a redo rule
        return st, None, [{'code': 'BATCH', 'op': None, 'msg': 'a revert goes alone in its batch'}], []
    if any(not isinstance(o, dict) for o in ops):
        return st, None, [{'code': 'SCHEMA', 'op': None, 'msg': 'an op is not an object'}], []
    rebase = int(batch.get('base_rev', st.get('rev', 1))) < int(st.get('rev', 1))
    work = copy.deepcopy(st)
    tmps, res, deleted_now = {}, [], set()
    rins = batch.get('res') or []
    bid = batch.get('batch') or 'nobatch'
    for i, raw in enumerate(ops):
        op = norm_op(raw)
        rin = rins[i] if i < len(rins) else None
        try:
            res.append(apply_op(work, op, i, ctx, tmps, bid, rin, live, deleted_now, list(layer)))
        except OpError as e:
            # a stored batch whose target went away or changed state under it (a rebase, a crowd delete):
            # that op is an orphan, the rest of the batch still applies
            replay_orphan = not live and e.code in RULES['batch']['replay_orphan_codes']
            if (replay_orphan or e.code == 'UNKNOWN_ID' and rebase) and op.get('op') != 'revert':
                orphans.append({'batch': bid, 'op': i, 'code': e.code, 'msg': e.msg})
                res.append(None)
            else:
                errors.append({'code': e.code, 'op': i, 'msg': e.msg})
    if errors:
        return st, None, errors, []
    out = dict(batch)
    out['res'] = res
    return work, out, [], orphans


def fold(base, crowd=(), personal=(), ctx=None):
    """effective = fold(L1, L2 accepted crowd batches in server order, L3 personal batches in device seq).
    Pure: base is not changed. Reverted batches are skipped; a stored batch that fails validation is skipped
    and reported; ops whose targets are gone are orphans."""
    ctx = ctx or Ctx()
    st = copy.deepcopy(base)
    st.setdefault('terrain', [])
    rep = {'applied': [], 'rejected': [], 'orphans': [], 'reverted': []}
    seen = set()
    for name, layer in (('crowd', list(crowd)), ('personal', list(personal))):
        rv = reverted_set(layer)
        for n, b in enumerate(layer):
            if b.get('batch') in seen:                        # ids mint u: ids and name revert targets
                rep['rejected'].append({'batch': b.get('batch'), 'layer': name,
                                        'errors': [{'code': 'BATCH', 'op': None, 'msg': 'duplicate batch id'}]})
                continue
            seen.add(b.get('batch'))
            if b.get('batch') in rv:
                rep['reverted'].append(b.get('batch'))
                continue
            st2, _, errs, orph = apply_batch(st, b, ctx, layer[:n], live=False)
            if errs:
                rep['rejected'].append({'batch': b.get('batch'), 'layer': name, 'errors': errs})
                continue
            st = st2
            rep['applied'].append(b.get('batch'))
            for o in orph:
                o['layer'] = name
            rep['orphans'] += orph
    return st, rep


# ---------------------------------------------------------------- diff

def flat_props(o):
    out = {}
    for k in RULES['top_level_props']:
        if k in o:
            out[k] = o[k]
    for k, v in (o.get('props') or {}).items():
        if k == 'station' and isinstance(v, dict):
            for kk, vv in v.items():
                out['station.' + kk] = vv
        else:
            out[k] = v
    for s in o.get('segs', []):                               # per-segment grade overrides belong to grade
        if 'grade' in s:
            out['grade@' + s['id']] = s['grade']
    return out


def geom_sig(o):
    return json.dumps([o.get('at'), [s.get('line') for s in o.get('sections', [])],
                       [s.get('line') for s in o.get('segs', [])], o.get('line')], sort_keys=True)


def obj_hash(o):
    return hashlib.sha1(json.dumps(o, sort_keys=True, ensure_ascii=False, separators=(',', ':')).encode()).hexdigest()


def diff(prev, new):
    """Changed ids by class (an id can be in several)."""
    out = {c: set() for c in CLASSES}
    live_k, rebuild_k = set(RULES['diff_class']['PROPS_LIVE']), set(RULES['diff_class']['PROPS_REBUILD'])
    po, no = prev['objects'], new['objects']

    def alive(o):
        return o is not None and not o.get('deleted') and not o.get('gone')

    for oid in sorted(set(po) | set(no)):
        a, b = po.get(oid), no.get(oid)
        if a is not None and b is not None and obj_hash(a) == obj_hash(b):
            continue
        A, B = alive(a), alive(b)
        if a is None or b is None:                            # an overlay object that appears or goes away
            if B:
                out['NEW'].add(oid)
            if A:
                out['HIDE'].add(oid)
            continue
        if A != B:                                            # delete / restore (a u: object is rebuilt)
            out['NEW' if (B and oid.startswith('u:')) else 'HIDE'].add(oid)
        if geom_sig(a) != geom_sig(b):
            out['GEOM'].add(oid)
        fa, fb = flat_props(a), flat_props(b)
        for k in set(fa) | set(fb):
            if fa.get(k) != fb.get(k):
                kk = 'grade' if k.startswith('grade@') else k
                out['PROPS_LIVE' if kk in live_k else 'PROPS_REBUILD'].add(oid)
    ta = {'terrain:%s/%d' % (t['batch'], t['op']) for t in prev.get('terrain', [])}
    tb = {'terrain:%s/%d' % (t['batch'], t['op']) for t in new.get('terrain', [])}
    out['TERRAIN'] = ta ^ tb
    return {c: sorted(v) for c, v in out.items()}


# ---------------------------------------------------------------- batches from the model, propose

def text_errors(value):
    """JSON text that cannot be written as UTF-8 (lone surrogates from \\ud800 escapes)."""
    try:
        json.dumps(value, ensure_ascii=False).encode('utf-8')
        return []
    except UnicodeEncodeError:
        return ['$: text with a lone surrogate']


def batch_from_response(resp, site, base_rev, batch_id, **meta):
    """The model's response -> (batch envelope or None, errors)."""
    errs = schema_errors(resp) + text_errors(resp)
    if errs:
        return None, [{'code': 'SCHEMA', 'op': None, 'msg': e} for e in errs]
    if resp.get('ask') is not None:
        if resp.get('ops'):
            return None, [{'code': 'BATCH', 'op': None, 'msg': 'ask with ops'}]
        return None, []
    b = {'v': 1, 'batch': batch_id, 'site': site, 'base_rev': base_rev, 'ops': resp['ops']}
    for k in ('device', 'seq', 't', 'via', 'req', 'because'):
        if meta.get(k) is not None:
            b[k] = meta[k]
    return b, []


def propose(base, crowd, personal, batch, ctx):
    """A new personal batch: resolve and validate it on the current effective doc, then fold again with it.
    Returns {ok, errors, batch (resolved), prev, effective, diff, orphans, report, incremental_equal}."""
    prev, rep0 = fold(base, crowd, personal, ctx)
    berr = schema_errors(batch, root=BATCH_SCHEMA) + text_errors(batch)
    if not berr and any(b.get('batch') == batch.get('batch') for b in list(crowd) + list(personal)):
        return {'ok': False, 'errors': [{'code': 'BATCH', 'op': None, 'msg': 'batch id %s is used already' % batch.get('batch')}],
                'prev': prev, 'report0': rep0}
    if berr:
        return {'ok': False, 'errors': [{'code': 'SCHEMA', 'op': None, 'msg': e} for e in berr], 'prev': prev, 'report0': rep0}
    st, resolved, errs, orph = apply_batch(prev, batch, ctx, list(personal), live=True)
    if errs:
        return {'ok': False, 'errors': errs, 'prev': prev, 'report0': rep0}
    eff, rep = fold(base, crowd, list(personal) + [resolved], ctx)
    has_revert = any(_lower(o.get('op')) == 'revert' for o in batch.get('ops', []))
    return {'ok': True, 'errors': [], 'batch': resolved, 'prev': prev, 'effective': eff, 'diff': diff(prev, eff),
            'orphans': orph, 'report': rep, 'report0': rep0,
            'incremental_equal': None if has_revert else (obj_hash(st) == obj_hash(eff))}
