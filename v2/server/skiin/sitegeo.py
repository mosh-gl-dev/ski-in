"""The site map as the map rules of spec 12 need it: runs with their number and entry point, lifts with their bottom
and top station, which lifts lead to which run, and the "same way" test between two lines.

The map is the site doc (sitedoc/1), read where the app has it (v2/app/src/main/assets/maps/<site>.doc.json) or,
on the server host, where tools/sitedoc reads it (app/src/main/assets/sitedoc, as skiin/edit.py does). Ground
heights tell the top of a run and the bottom of a lift; without them the line order is used.

Refs: the API names a run "piste:<id>" and a lift "lift:<id>", where <id> is the site doc's own id, as the contract
says and as the app sends it (core SegRef): the run "run:12a" is "piste:run:12a", the lift "lift:b3" is
"lift:lift:b3", an element an edit added ("u:<uuid>") is "piste:u:<uuid>" or "lift:u:<uuid>". The short spelling
without the kind word ("piste:12a", "lift:b3") and the bare doc id ("run:12a") are read as the same element; the
server always answers in the full spelling. Unnamed run pieces ("seg:...") are "piste:seg:...": they are stored, but
no rule asks about them (they have no number to ask with)."""
import gzip
import json
import math
import os
import re
import sys
import threading

ROOT = os.environ.get('SKIIN_ROOT') or os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(
    os.path.abspath(__file__)))))
MAPS = os.path.join(ROOT, 'v2', 'app', 'src', 'main', 'assets', 'maps')
SITEDOC_TOOLS = os.path.join(ROOT, 'tools', 'sitedoc')
PACKS = os.path.join(ROOT, 'v2', 'server', 'data', 'maps')

LEADS_M = 300.0         # spec 12, "רכבל שמוביל אל מסלול": the top station within 300 m of the run's entry point
SAME_WAY_M = 25.0       # spec 12, "אותה דרך": 80% of the length within 25 m
SAME_WAY_SHARE = 0.8
SAMPLE_M = 10.0         # lines are compared at points every 10 m

_REF = re.compile(r'^(piste|lift|run|seg):([a-z0-9:/._-]{1,64})$')
_RUN_IDS = ('run:', 'seg:', 'u:')          # doc ids a run piece can have
_LIFT_IDS = ('lift:', 'u:')


def _sdops():
    try:
        if SITEDOC_TOOLS not in sys.path:
            sys.path.insert(0, SITEDOC_TOOLS)
        import ops                                    # tools/sitedoc/ops.py (already loaded by the edit service)
        return ops
    except Exception:                                 # noqa: BLE001 - no tools on this host: v2 maps only
        return None


def canon_ref(raw):
    """The API's ref in its one spelling, or None when it is not a ref. 'off' stays 'off'."""
    r = str(raw or '').strip()
    if r == 'off':
        return 'off'
    m = _REF.match(r.lower())
    if not m:
        return None
    kind, rest = m.group(1), m.group(2)
    if kind in ('run', 'seg'):                       # a bare doc id
        return 'piste:%s:%s' % (kind, rest)
    if kind == 'piste':
        return 'piste:' + (rest if rest.startswith(_RUN_IDS) else 'run:' + rest)
    return 'lift:' + (rest if rest.startswith(_LIFT_IDS) else 'lift:' + rest)


def doc_ref(kind, oid):
    """The API ref of a doc object of kind 'run' / 'seg' / 'lift' with the doc id [oid]."""
    return ('lift:' if kind == 'lift' else 'piste:') + str(oid).lower()


def _chain(o):
    out = []
    for sec in o.get('sections') or []:
        for p in sec.get('line') or []:
            if not out or out[-1] != p:
                out.append(p)
    return out


def samples(line, step=SAMPLE_M):
    """Points every ~step metres along a polyline of (x, y)."""
    out = []
    for i in range(len(line) - 1):
        (ax, ay), (bx, by) = line[i][:2], line[i + 1][:2]
        k = max(1, int(math.ceil(math.hypot(bx - ax, by - ay) / step)))
        for j in range(k):
            f = j / k
            out.append((ax + f * (bx - ax), ay + f * (by - ay)))
    if line:
        out.append((float(line[-1][0]), float(line[-1][1])))
    return out


def length(line):
    return sum(math.hypot(line[i + 1][0] - line[i][0], line[i + 1][1] - line[i][1]) for i in range(len(line) - 1))


def _seg_dist(px, py, ax, ay, bx, by):
    dx, dy = bx - ax, by - ay
    L = dx * dx + dy * dy
    t = 0.0 if L == 0 else max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / L))
    return math.hypot(px - ax - t * dx, py - ay - t * dy)


def dist_to_line(p, line):
    if len(line) == 1:
        return math.hypot(p[0] - line[0][0], p[1] - line[0][1])
    return min(_seg_dist(p[0], p[1], line[i][0], line[i][1], line[i + 1][0], line[i + 1][1])
               for i in range(len(line) - 1))


def bbox(line, pad=0.0):
    xs, ys = [p[0] for p in line], [p[1] for p in line]
    return min(xs) - pad, min(ys) - pad, max(xs) + pad, max(ys) + pad


def _overlap(a, b):
    return a[0] <= b[2] and b[0] <= a[2] and a[1] <= b[3] and b[1] <= a[3]


def share_near(a, b, tol=SAME_WAY_M):
    """The share of line a's length that lies within tol of line b (by points every 10 m)."""
    pts = samples(a)
    if not pts:
        return 0.0
    bb = bbox(b, tol)
    near = sum(1 for p in pts if bb[0] <= p[0] <= bb[2] and bb[1] <= p[1] <= bb[3] and dist_to_line(p, b) <= tol)
    return near / len(pts)


def same_way(a, b):
    """Spec 12, "אותה דרך": at least 80% of each line within 25 m of the other."""
    if not _overlap(bbox(a, SAME_WAY_M), bbox(b, SAME_WAY_M)):
        return False
    return share_near(a, b) >= SAME_WAY_SHARE and share_near(b, a) >= SAME_WAY_SHARE


class Geo:
    """One site doc, reduced to what the rules read. Positions are doc metres [e, n]."""

    def __init__(self, site, doc, heights=None):
        self.site = site
        self.rev = int(doc.get('rev') or 0)
        lat0, lon0 = doc['frame']['origin_ll']
        self.lat0, self.lon0 = float(lat0), float(lon0)
        self.kx = 111320.0 * math.cos(math.radians(self.lat0))      # the doc frame: eqr:111320:111200
        self.runs, self.lifts, self.known = {}, {}, set()
        H = heights
        for oid, o in (doc.get('objects') or {}).items():
            if not isinstance(o, dict) or o.get('gone') or o.get('deleted'):
                continue
            kind = o.get('kind')
            if kind == 'run':
                polys = [s['line'] for s in o.get('segs') or [] if len(s.get('line') or []) >= 2]
                if not polys:
                    continue
                pts = [p for P in polys for p in samples(P)]
                entry = max(pts, key=lambda p: H.at(*p)) if H is not None else tuple(polys[0][0])
                ref = doc_ref('run', oid)
                self.runs[ref] = {'id': oid, 'number': str(o.get('ref') or o.get('name') or oid.split(':', 1)[-1]),
                                  'polys': polys, 'entry': entry}
                self.known.add(ref)
            elif kind == 'seg':
                self.known.add(doc_ref('seg', oid))
            elif kind == 'lift':
                if (o.get('props') or {}).get('state') == 'removed':
                    continue
                P = _chain(o)
                if len(P) < 2:
                    continue
                if H is not None and H.at(*P[-1]) < H.at(*P[0]):
                    P = P[::-1]
                ref = doc_ref('lift', oid)
                self.lifts[ref] = {'id': oid, 'name': o.get('he') or o.get('name') or o.get('ref') or oid.split(':', 1)[-1],
                                   'bottom': tuple(P[0]), 'top': tuple(P[-1]), 'line': P}
                self.known.add(ref)
        # spec 12: a lift leads to a run when its top station is within 300 m of the run's entry point
        self.leads = {r: sorted(l for l, li in self.lifts.items()
                                if math.hypot(li['top'][0] - ri['entry'][0], li['top'][1] - ri['entry'][1]) <= LEADS_M)
                      for r, ri in self.runs.items()}
        self.fed = {}                                   # lift -> runs it leads to
        for r, ls in self.leads.items():
            for lf in ls:
                self.fed.setdefault(lf, []).append(r)

    def flat(self, lat, lon):
        return (lon - self.lon0) * self.kx, (lat - self.lat0) * 111200.0

    def ll(self, e, n):
        return self.lat0 + n / 111200.0, self.lon0 + e / self.kx

    def neighbours(self, run):
        """The other runs that leave the lifts leading to this run (spec 12, the 7 and 21 day rules)."""
        out = set()
        for lf in self.leads.get(run, ()):
            out.update(self.fed.get(lf, ()))
        out.discard(run)
        return sorted(out)


class Geos:
    """Site docs, loaded once per site and kept."""

    def __init__(self):
        self.lock = threading.Lock()
        self.cache = {}

    def get(self, site):
        with self.lock:
            if site not in self.cache:
                try:
                    self.cache[site] = _load(site)
                except Exception as e:                # noqa: BLE001 - a broken doc: the rules skip the site
                    print('sitegeo: %s: %s: %s' % (site, type(e).__name__, e), file=sys.stderr)
                    self.cache[site] = None
            return self.cache[site]

    def drop(self, site):
        """Forget a site's map, so the next read loads it again (part 2 calls it after publishing a version)."""
        with self.lock:
            self.cache.pop(site, None)


def _load(site):
    if not re.match(r'^[0-9a-f]{12}$', site or ''):
        return None
    doc = heights = None
    p = os.path.join(MAPS, site + '.doc.json')
    ops = None
    if os.path.exists(p):
        with open(p, encoding='utf-8') as fh:
            doc = json.load(fh)
    else:
        ops = _sdops()
        if ops is not None:
            try:
                doc = ops.load_doc(site)
            except (OSError, ValueError):
                doc = None
    if doc is None:
        return None
    hp = os.path.join(MAPS, site + '.heights.json')
    ops = ops or _sdops()
    if ops is not None:
        try:
            if os.path.exists(hp):
                with open(hp, encoding='utf-8') as fh:
                    heights = ops.Heights(json.load(fh))
            else:
                heights = ops.load_heights(site)
            if heights is None:
                # the country packs carry every site's heights (v2/tools/build_map_packs.py), so the generated
                # data-sources/sitedocs/heights files need not be in git or in the image
                gp = os.path.join(PACKS, site + '.heights.json.gz')
                if os.path.exists(gp):
                    with gzip.open(gp, 'rt', encoding='utf-8') as fh:
                        heights = ops.Heights(json.load(fh))
        except (OSError, ValueError, KeyError):
            heights = None
    return Geo(site, doc, heights)
