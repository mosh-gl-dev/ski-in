"""Our lifts against a country's official survey of its cable lifts: how far each one is from the surveyed line, which
of ours the survey does not know, and which surveyed lifts our map lacks.

  python -I -X utf8 v2/tools/lifts_vs_official.py <out dir> [--country FR] [--site <id> ...]
  python -I -X utf8 v2/tools/lifts_vs_official.py <out dir> --country FR --sheets <sheet dir> [--rank 4 7] [--limit N] [--fetch]
  python -I -X utf8 v2/tools/lifts_vs_official.py <out dir> --country FR --third osm [--decisions <dir>] [--rank 1 2 3 5] [--fetch]

Austria: BEV DLM Verkehr (CC BY 4.0, +-3 m). Italy: South Tyrol's lift register only (CC0). Neither says whether a
lift is in service, so they measure place and completeness, not state. In Salzburg and Vorarlberg the state comes
from the state's own lift register (`add_state`).
France: IGN BD TOPO `transport_par_cable` (Licence Ouverte 2.0; source STRMTG, the state's cable transport registry;
planimetric precision 2.5 m, with altitudes). Read through the public WFS of data.geopf.fr and kept in
SKIIN_AIR_CACHE/official (default ~/SkiIn-data/air/official), outside the repo.

Writes <out>/<site>.json per site and <out>/summary.json, worklist.json and totals.json. Nothing of the map is
changed: this only measures. A lift is "matched" when both its ends are within the match limit of the two ends of one
surveyed line, or of a chain of surveyed sections (and a chain of our sections counts as one lift): the rule is at
`chains`. What is left is matched station by station to surveyed lines that run along it.
The second form draws the cases of the work list over the aerial photo (six squares a sheet; a long lift gets one
square on each station).
The third form settles the cases that are about what exists (ranks 1, 2, 3, 5) with a third source, today's
OpenStreetMap, and writes a decision list per country (default SKIIN_AIR_CACHE/decisions): see `third_osm`. Without
--fetch only the sites whose OSM is already in the cache are decided.
Tests: python -I -X utf8 v2/tools/test_lifts_vs_official.py
"""
import argparse, collections, json, math, os, statistics, sys, time, urllib.error, urllib.parse, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SRC = os.path.join(ROOT, 'data-sources', 'sitedocs', 'src')
CACHE = os.path.join(os.environ.get('SKIIN_AIR_CACHE') or os.path.join(os.path.expanduser('~'), 'SkiIn-data', 'air'), 'official')
MATCH_M = 150.0          # both ends of ours within this of the ends of a surveyed line: the same lift
NEAR_M = 400.0           # a surveyed lift nobody matched counts as "missing from our map" only this near to our lines
FAR_M = 25.0             # an end farther than this from the surveyed end is listed
WORK_M = 50.0            # ... and farther than this it goes to the work list
JOIN_M = 40.0            # two sections are chained when an end of one is this near an end of the other ...
TURN_DEG = 60.0          # ... and the second goes on within this angle of the first
MAX_CHAIN = 6            # sections in one chain, at most
LOOP_M = 20.0            # a line whose two ends are this near is drawn up and back: only the way up is the lift
ON_LINE_M = 15.0         # an end this near the other side's line is on it: the two lines differ in length, not in place
ALONG_M = 60.0           # station-by-station matching takes only surveyed lines whose middle is this near our line (or ours near theirs)
BENT_M = 20.0            # our line strays this far from straight, and from a straight surveyed line: "bent against straight"
RUN_MAX_M = 80.0         # "same line, one drawn longer" (rank 7) holds up to this much difference in length ...
RUN_SHARE = 0.2          # ... and up to this share of our lift's length; beyond either it is a far station (rank 4)
ALONG_SHARE = 0.5        # each section of a chain of ours must run along the surveyed line for this share of its length
SECTION_M = 150.0        # two chains of as many sections, each at least this long, are compared section for section
SHEET_LONG_M = 1200.0    # a lift longer than this gets two squares on its stations in the case sheets ...
SHEET_STATION_KM = 0.6   # ... each this wide


def fr_fetch(lat0, lon0, lat1, lon1):
    """BD TOPO cable transport in the box, as [{name, kind, state, pts: [(lat, lon, z)]}]."""
    out, start = [], 0
    while True:
        p = {'SERVICE': 'WFS', 'VERSION': '2.0.0', 'REQUEST': 'GetFeature', 'TYPENAMES': 'BDTOPO_V3:transport_par_cable',
             'OUTPUTFORMAT': 'application/json', 'SRSNAME': 'EPSG:4326', 'COUNT': '1000', 'STARTINDEX': str(start),
             'BBOX': '%f,%f,%f,%f,urn:ogc:def:crs:EPSG::4326' % (lat0, lon0, lat1, lon1)}
        url = 'https://data.geopf.fr/wfs/ows?' + urllib.parse.urlencode(p)
        for n in range(4):
            try:
                j = json.loads(urllib.request.urlopen(urllib.request.Request(url, headers={'User-Agent': 'map-research-script/0.1'}), timeout=120).read())
                break
            except Exception:
                if n == 3:
                    raise
                time.sleep(3 * (n + 1))
        for f in j['features']:
            g, pr = f['geometry'], f['properties']
            parts = [g['coordinates']] if g['type'] == 'LineString' else (g['coordinates'] if g['type'] == 'MultiLineString' else [])
            for c in parts:
                out.append({'id': pr.get('cleabs'), 'name': pr.get('toponyme') or '', 'kind': pr.get('nature') or '', 'state': pr.get('etat_de_l_objet') or '',
                            'precision_m': pr.get('precision_planimetrique'), 'confirmed': (pr.get('date_de_confirmation') or '')[:10],
                            'pts': [(q[1], q[0], q[2] if len(q) > 2 else None) for q in c]})
        if len(j['features']) < 1000:
            return out
        start += 1000


def get_json(url):
    for n in range(4):
        try:
            return json.loads(urllib.request.urlopen(urllib.request.Request(url, headers={'User-Agent': 'map-research-script/0.1'}), timeout=120).read())
        except Exception:
            if n == 3:
                raise
            time.sleep(3 * (n + 1))


R_MERC = 6378137.0


def to_merc(lat, lon):
    return (math.radians(lon) * R_MERC, math.log(math.tan(math.pi / 4 + math.radians(lat) / 2)) * R_MERC)


def from_merc(x, y):
    return (math.degrees(2 * math.atan(math.exp(y / R_MERC)) - math.pi / 2), math.degrees(x / R_MERC))


def merc_lines(features, row):
    """GeoJSON features in EPSG:3857 as our rows; `row(properties, feature)` gives the fields, or None to skip it."""
    out = []
    for f in features:
        g = f.get('geometry') or {}
        r = row(f.get('properties') or {}, f)
        if r is None:
            continue
        parts = [g['coordinates']] if g.get('type') == 'LineString' else (g['coordinates'] if g.get('type') == 'MultiLineString' else [])
        for c in parts:
            out.append(dict(r, pts=[from_merc(q[0], q[1]) + (None,) for q in c]))
    return out


def at_fetch(lat0, lon0, lat1, lon1):
    """Austria: BEV DLM Verkehr, layer VER_1400_LIFT_L (CC BY 4.0, (c) BEV; +-3 m; no state of service in it).
    The service has no WFS, so the box is asked as one wide "click" of the WMS, square by square."""
    x0, y0 = to_merc(lat0, lon0); x1, y1 = to_merc(lat1, lon1)
    step, seen, feats = 12000.0, set(), []
    y = y0
    while y < y1:
        x = x0
        while x < x1:
            p = {'SERVICE': 'WMS', 'VERSION': '1.1.1', 'REQUEST': 'GetFeatureInfo', 'LAYERS': 'VER_1400_LIFT_L', 'QUERY_LAYERS': 'VER_1400_LIFT_L', 'STYLES': '',
                 'SRS': 'EPSG:3857', 'BBOX': '%.1f,%.1f,%.1f,%.1f' % (x, y, x + step, y + step), 'WIDTH': '1000', 'HEIGHT': '1000', 'X': '500', 'Y': '500',
                 'BUFFER': '710', 'FEATURE_COUNT': '2000', 'INFO_FORMAT': 'application/json'}
            for f in get_json('https://data.bev.gv.at/geoserver/BEVdataDLM/wms?' + urllib.parse.urlencode(p))['features']:
                if f.get('id') not in seen:
                    seen.add(f.get('id')); feats.append(f)
            x += step
        y += step

    def row(pr, f):
        k = pr.get('F_NAME') or ''
        if k.startswith('Seilrutsche') or 'Material' in k or 'Lawinen' in k:
            return None          # zip lines, goods ropeways and avalanche-blasting cables are not lifts of a ski map
        return {'id': f.get('id'), 'name': pr.get('NAME') or '', 'kind': 'drag' if 'Schlepp' in k else 'big', 'kind_name': k, 'state': '',
                'precision_m': 3.0, 'confirmed': (pr.get('BEARB_DAT') or '')[:10]}
    return merc_lines(feats, row)


def it_fetch(lat0, lon0, lat1, lon1):
    """Italy, as far as an open survey goes: South Tyrol's register of lifts (SkiPlan-Ropeways, CC0; straight lines
    between the two stations, no state of service). Elsewhere in Italy this returns nothing and the site is skipped."""
    if lat1 < 46.2 or lat0 > 47.1 or lon1 < 10.3 or lon0 > 12.5:
        return []
    p = {'service': 'WFS', 'version': '2.0.0', 'request': 'GetFeature', 'typeNames': 'p_bz-TerritorialPlans:SkiPlan-Ropeways', 'srsName': 'EPSG:3857',
         'bbox': '%f,%f,%f,%f,urn:ogc:def:crs:OGC:1.3:CRS84' % (lon0, lat0, lon1, lat1), 'outputFormat': 'application/json'}
    j = get_json('https://geoservices1.civis.bz.it/geoserver/ows?' + urllib.parse.urlencode(p))

    def row(pr, f):
        if pr.get('END_DATE'):
            return None
        return {'id': f.get('id'), 'name': pr.get('NAME_DE') or pr.get('NAME') or '', 'kind': 'drag' if pr.get('TYPE') == 'S' else 'big', 'kind_name': pr.get('TYPEKEY') or '',
                'state': '', 'precision_m': None, 'confirmed': (pr.get('BEGIN_DATE') or '')[:10]}
    return merc_lines(j['features'], row)


PROVIDERS = {'FR': fr_fetch, 'AT': at_fetch, 'IT': it_fetch}
IN_SERVICE = ('En service', 'in_service')      # '' = the survey does not say
DRAG = ('Téléski', 'drag')
BIG_KINDS = ('Télésiège', 'Télécabine, téléphérique', 'Funiculaire ou crémaillère', 'big')
OUR_DRAG = ('t-bar', 'platter', 'drag_lift', 'j-bar', 'rope_tow')
OUR_BIG = ('chair_lift', 'gondola', 'cable_car', 'funicular', 'mixed_lift')


def read_json(*path):
    with open(os.path.join(*path), encoding='utf-8') as f:
        return json.load(f)


def official(cc, site, bbox):
    p = os.path.join(CACHE, cc, site + '.json')
    if os.path.exists(p):
        return read_json(p)
    pad = 0.004
    rows = PROVIDERS[cc](bbox[0] - pad, bbox[1] - pad, bbox[2] + pad, bbox[3] + pad)
    os.makedirs(os.path.dirname(p), exist_ok=True)
    json.dump(rows, open(p, 'w', encoding='utf-8'), ensure_ascii=False)
    return rows


def metres(lat_mid):
    kx = 111320.0 * math.cos(math.radians(lat_mid)); ky = 111200.0
    return lambda q: (q[1] * kx, q[0] * ky)


def dist(a, b):
    return math.hypot(a[0] - b[0], a[1] - b[1])


def seg_dist(p, a, b):
    dx, dy = b[0] - a[0], b[1] - a[1]
    L = dx * dx + dy * dy
    t = 0.0 if L == 0 else max(0.0, min(1.0, ((p[0] - a[0]) * dx + (p[1] - a[1]) * dy) / L))
    return math.hypot(p[0] - a[0] - t * dx, p[1] - a[1] - t * dy)


def line_dist(p, line):
    return min(seg_dist(p, line[i], line[i + 1]) for i in range(len(line) - 1)) if len(line) > 1 else dist(p, line[0])


# ---- sections: one lift of ours against two or three surveyed lines, or the reverse -------------------------------
#
# The rule. Two lines are chained at a joint when (1) they are of the same class (drag lift, carpet, everything
# else), (2) an end of one is within JOIN_M of an end of the other, and (3) the second goes on where the first was
# heading: the angle between the two chords (first end to last end of each) is at most TURN_DEG. A chain holds up to
# MAX_CHAIN lines. Chains never replace the single lines: both are candidates, on our side and on the survey's, and
# a lift is matched to the candidate pair whose two outer ends fit best (`pick`). A chain of ours is a candidate only
# when none of its lines is matched alone (within its match limit, to a surveyed line no worse in class and state),
# or when all its lines carry one name (the pieces of one lift):
# so two different lifts that merely follow each other are each matched alone, and a short lift beside the base of a
# long one cannot hide the long one's far station. Each section of a chain of ours must also run along the surveyed
# line.
# A closed line (the survey draws some drag lifts up and back down, and so do a few of ours) is first cut at its
# farthest point, which is its top station (`unloop`). The way up may be either half: `legs` gives both.

def length(xy):
    return sum(dist(xy[i], xy[i + 1]) for i in range(len(xy) - 1))


def unloop(xy):
    """A line that comes back to its start is an up-and-back drawing: its way out, to the farthest point. Other
    lines are returned as they are. Returns (line, index of its last point in the given line)."""
    if len(xy) > 2 and dist(xy[0], xy[-1]) <= LOOP_M and length(xy) > 4 * LOOP_M:
        k = max(range(len(xy)), key=lambda i: dist(xy[0], xy[i]))
        if k >= 1:
            return xy[:k + 1], k
    return xy, len(xy) - 1


def legs(full, last):
    """The two halves of an up-and-back line, both from the bottom to the top (`last` as `unloop` gave it); an open
    line is its own only leg."""
    if last >= len(full) - 1:
        return [full]
    return [full[:last + 1], full[last:][::-1]]


def middle(xy):
    return xy[len(xy) // 2] if len(xy) > 2 else ((xy[0][0] + xy[-1][0]) / 2, (xy[0][1] + xy[-1][1]) / 2)


def sample(xy, n=16):
    """n + 1 points at equal steps of length along the line."""
    total = length(xy)
    if total == 0:
        return [xy[0]]
    out, i, done = [], 0, 0.0
    for s in range(n + 1):
        want = total * s / n
        while i < len(xy) - 2 and done + dist(xy[i], xy[i + 1]) < want:
            done += dist(xy[i], xy[i + 1]); i += 1
        seg = dist(xy[i], xy[i + 1])
        t = 0.0 if seg == 0 else min(1.0, (want - done) / seg)
        out.append((xy[i][0] + t * (xy[i + 1][0] - xy[i][0]), xy[i][1] + t * (xy[i + 1][1] - xy[i][1])))
    return out


def along_share(xy, lines, tol):
    """The share of the line's length that is within tol of any of the lines."""
    pts = sample(xy)
    return sum(1 for p in pts if min(line_dist(p, l) for l in lines) <= tol) / len(pts)


def nearer_leg(o, line):
    """The leg of a surveyed up-and-back line that runs nearer the given line of ours (an open line: itself)."""
    if len(o['legs']) == 1:
        return o['legs'][0]
    return min(o['legs'], key=lambda g: statistics.mean(line_dist(p, line) for p in sample(g)))


def turn_deg(a0, a1, b0, b1):
    """The angle between the way a0->a1 and the way b0->b1, 0 (straight on) to 180 (back)."""
    ux, uy, vx, vy = a1[0] - a0[0], a1[1] - a0[1], b1[0] - b0[0], b1[1] - b0[1]
    n = math.hypot(ux, uy) * math.hypot(vx, vy)
    if n == 0:
        return 180.0
    return math.degrees(math.acos(max(-1.0, min(1.0, (ux * vx + uy * vy) / n))))


def chains(lines, classes):
    """Every chain of 2..MAX_CHAIN of the lines by the rule above, each once, as a tuple of (index, reversed)."""
    def ends(i, rev):
        return (lines[i][-1], lines[i][0]) if rev else (lines[i][0], lines[i][-1])
    out, seen = [], set()

    def grow(path):
        i, rev = path[-1]
        h, t = ends(i, rev)
        for j in range(len(lines)):
            if classes[j] != classes[i] or any(j == p[0] for p in path):
                continue
            for r in (False, True):
                h2, t2 = ends(j, r)
                if dist(t, h2) <= JOIN_M and turn_deg(h, t, h2, t2) <= TURN_DEG:
                    p2 = path + [(j, r)]
                    key = min(tuple(p2), tuple((k, not v) for k, v in reversed(p2)))
                    if key not in seen:
                        seen.add(key); out.append(key)
                    if len(p2) < MAX_CHAIN:
                        grow(p2)
    for i in range(len(lines)):
        if len(lines[i]) > 1:
            grow([(i, False)]); grow([(i, True)])
    return out


def units(lines, classes):
    """The candidates of one side: every line alone and every chain. A unit is {members: ((index, reversed), ...),
    xy: the whole line, parts: the line of each member in the unit's direction, joints: where two members meet, as
    (the end of the one before, the start of the one after): two stations up to JOIN_M apart, not one point, length}."""
    out = [{'members': ((i, False),), 'xy': lines[i], 'parts': [lines[i]], 'joints': [], 'length': length(lines[i]), 'shortest': length(lines[i]),
            'cls': classes[i]} for i in range(len(lines)) if len(lines[i]) > 1]
    for c in chains(lines, classes):
        xy, joints, parts = [], [], []
        for n, (i, rev) in enumerate(c):
            part = lines[i][::-1] if rev else lines[i]
            if n:
                joints.append((xy[-1], part[0]))
            xy = xy + list(part); parts.append(part)
        out.append({'members': c, 'xy': xy, 'parts': parts, 'joints': joints, 'length': length(xy), 'shortest': min(length(lines[i]) for i, _ in c),
                    'cls': classes[c[0][0]]})
    return out


def match_limit(length_m):
    # a short lift (a carpet, a rope tow) beside a big one must not borrow its station: the limit follows the length
    return min(MATCH_M, max(30.0, 0.3 * length_m))


def end_fit(u, v):
    """How well unit u lies on unit v: (the worse of the two end distances, whether v is taken reversed)."""
    a, b, c, e = u['xy'][0], u['xy'][-1], v['xy'][0], v['xy'][-1]
    fwd, back = max(dist(a, c), dist(b, e)), max(dist(a, e), dist(b, c))
    return (fwd, False) if fwd <= back else (back, True)


def one_name(names):
    """Do the lines carry one lift's name: the same name, or the shortest of them followed by more words
    ("Poutran", "Poutran 1")? A line without a name says nothing."""
    n = [' '.join((x or '').lower().split()) for x in names]
    base = min(n, key=len)
    return base != '' and all(x == base or x.startswith(base + ' ') for x in n)


def grade(u, v):
    """How wrong a surveyed unit is for ours before any distance: (another class, out of service)."""
    return (u['cls'] != v['cls'], bool(v.get('out')))


def alone_grades(ours, survey):
    """For each line of ours that some surveyed unit fits alone, within its match limit: the best grade of those."""
    out = {}
    for u in ours:
        if len(u['members']) != 1:
            continue
        lim = match_limit(u['shortest'])
        g = [grade(u, v) for v in survey if end_fit(u, v)[0] <= lim]
        if g:
            out[u['members'][0][0]] = min(g)
    return out


def pick(k, ours, survey, alone=None):
    """The best (our unit, surveyed unit, reversed, worst end distance) for our line number k, or None. Both outer
    ends must fit within the match limit of the shortest of our lines in the unit. A chain of ours is passed over
    when one of its lines fits a surveyed unit alone (`alone`, from `alone_grades`) at a grade no worse than the
    chain's: that line keeps its own match and its measured stations, far or not, and the chain is not a lift
    (unless its lines carry one name, `one_name`: then they are the pieces of one lift). It is also passed over when one of its sections does not run along the surveyed line. Pairs whose ends fit within FAR_M
    come first; then a surveyed line of our lift's class (a drag lift to a drag lift), then one the survey does not
    call out of service (it often keeps the old lift and the planned one on the same line); then, among good fits,
    the fewest lines (a lift alone before a chain); then the nearest ends."""
    best = None
    for u in ours:
        if not any(i == k for i, _ in u['members']):
            continue
        lim = match_limit(u['shortest'])
        for v in survey:
            d, rev = end_fit(u, v)
            if d > lim:
                continue
            if len(u['members']) > 1:
                g = grade(u, v)
                if alone and not u.get('one_name') and any(i in alone and alone[i] <= g for i, _ in u['members']):
                    continue
                if any(along_share(part, v.get('full') or v['parts'], ALONG_M) < ALONG_SHARE for part in u['parts']):
                    continue
            good = d <= FAR_M
            key = (0 if good else 1, u['cls'] != v['cls'], bool(v.get('out')), len(u['members']) + len(v['members']) if good else 0, d)
            if best is None or key < best[0]:
                best = (key, u, v, rev, d)
    return best and best[1:]


def sagitta(xy):
    """How far a line strays from the straight line between its ends."""
    return max((seg_dist(p, xy[0], xy[-1]) for p in xy[1:-1]), default=0.0)


def overrun(p, s, our_xy, survey_xy):
    """An end of ours p against the surveyed station s, more than FAR_M apart: are the two on one line, only of
    different length? 'survey' = the surveyed line runs on past our end, 'ours' = ours runs on past the surveyed end,
    None = the station is truly somewhere else."""
    if dist(p, s) <= FAR_M:
        return None
    if line_dist(p, survey_xy) <= ON_LINE_M:
        return 'survey'
    if line_dist(s, our_xy) <= ON_LINE_M:
        return 'ours'
    return None


def our_class(lift_type):
    return 'drag' if lift_type in OUR_DRAG else ('carpet' if lift_type == 'magic_carpet' else 'big')


def survey_class(kind):
    return 'drag' if kind in DRAG else ('carpet' if kind.startswith('Tapis') else 'big')


def compare(lifts, off, m):
    """Our lifts (rows of a site map) against the surveyed lines (rows of `official`), m = the projection to metres.
    Returns (rows, missing): a row per lift of ours, and the surveyed lines our map does not have."""
    ours = []
    for l in lifts:
        if l['geom'] != 'LineString' or len(l['ll']) < 2:
            continue
        xy, last = unloop([m(q) for q in l['ll']])
        ours.append({'l': l, 'xy': xy, 'last': last})
    offs = []
    for o in off:
        if len(o['pts']) < 2:
            continue
        full = [m(q) for q in o['pts']]
        xy, last = unloop(full)
        offs.append({'o': o, 'xy': xy, 'full': full, 'last': last, 'legs': legs(full, last)})
    our_units = units([u['xy'] for u in ours], [our_class(u['l'].get('liftType', '')) for u in ours])
    off_units = units([o['xy'] for o in offs], [survey_class(o['o']['kind']) for o in offs])
    for v in off_units:
        v['out'] = any(offs[i]['o']['state'] not in IN_SERVICE + ('',) for i, _ in v['members'])
        v['full'] = [offs[i]['full'] for i, _ in v['members']]
    alone = alone_grades(our_units, off_units)
    for u in our_units:
        u['one_name'] = one_name([ours[i]['l'].get('name') for i, _ in u['members']])
    by_lift = {}
    for u in our_units:
        for i, _ in u['members']:
            by_lift.setdefault(i, []).append(u)
    # the fallback of a lift no line or chain fits: each station of ours against the nearest surveyed station,
    # whichever line it ends, as long as that line runs along ours (a drag lift beside the bottom of a chair is not it)
    stations = [(p, k) for k, o in enumerate(offs) for p in (o['xy'][0], o['xy'][-1])]
    rows, taken = [], set()             # taken: the surveyed lines a lift of ours is matched to
    for k, u in enumerate(ours):
        a, b = u['xy'][0], u['xy'][-1]
        l = u['l']
        row = {'id': l['id'], 'name': l.get('name') or l.get('ref') or '', 'type': l.get('liftType', ''), 'status': l.get('status', ''), 'src': l.get('src', []),
               'length_m': round(length(u['xy'])), 'ends': [list(l['ll'][0]), list(l['ll'][u['last']])]}
        got = pick(k, by_lift.get(k, []), off_units, alone)
        if got:
            U, V, rev, _ = got
            taken.update(i for i, _ in V['members'])
            c, e = (V['xy'][-1], V['xy'][0]) if rev else (V['xy'][0], V['xy'][-1])
            vfull = [p for i, _ in V['members'] for p in offs[i]['full']]
            # the surveyed line as it runs beside ours: of an up-and-back drawing, the leg nearer our lift
            vlegs = [nearer_leg(offs[i], U['xy']) for i, _ in V['members']]
            vxy = [p for g in vlegs for p in g]
            # the surveyed joints in the direction of our unit: (the station that ends the section before, the one that starts the section after)
            vj = [(q, p) for p, q in reversed(V['joints'])] if rev else V['joints']
            n, r = next((n, r) for n, (i, r) in enumerate(U['members']) if i == k)
            ends, run = [], []
            for p, head in ((a, not r), (b, r)):          # head: p is where our line starts, in the direction of the unit
                if head and n == 0:
                    s = c
                elif not head and n == len(U['members']) - 1:
                    s = e
                else:
                    # a middle station of ours, against the surveyed station of the section on its own side of the
                    # joint (two lifts that meet have two stations there, up to JOIN_M apart)
                    j, side = (n - 1, 1) if head else (n, 0)
                    if len(U['members']) == len(V['members']) and min(length(g) for g in U['parts'] + V['parts']) >= SECTION_M:
                        s = vj[j][side]          # section for section: its own joint, however far (a far one is a case)
                    else:                        # another number of sections, or short pieces: only where the survey has a station too
                        s = min((q[side] for q in vj), key=lambda q: dist(p, q), default=None)
                        if s is not None and dist(p, s) > match_limit(length(u['xy'])):
                            s = None
                ends.append(None if s is None else round(dist(p, s), 1))
                run.append(None if s is None else overrun(p, s, U['xy'], vxy))
            o0 = offs[V['members'][0][0]]['o']
            ids = [offs[i]['o']['id'] for i, _ in V['members']]
            mid = [line_dist(p, vfull) for p in u['xy']]
            if o0.get('state_source'):
                row['official_state_source'] = o0['state_source']
            row.update({'match': ids[0] if len(ids) == 1 else ids, 'match_kind': 'line' if len(U['members']) + len(V['members']) == 2 else 'chain',
                        'official_name': next((offs[i]['o']['name'] for i, _ in V['members'] if offs[i]['o']['name']), ''), 'official_kind': o0['kind'],
                        'official_state': o0['state'], 'official_confirmed': o0['confirmed'],
                        'end_a_m': ends[0], 'end_b_m': ends[1], 'line_max_m': round(max(mid), 1)})
            if len(U['members']) > 1:
                row['our_chain'] = [ours[i]['l']['id'] for i, _ in U['members']]
            if any(run):
                row['overrun'] = run
            sa, sv = sagitta(u['xy']), max(sagitta(g) for g in vlegs)
            if row['match_kind'] == 'line' and sa >= BENT_M and sv <= max(5.0, sa / 4) and max(mid) >= BENT_M:
                row['bent'] = {'ours_m': round(sa, 1), 'survey_m': round(sv, 1)}
        else:
            mp = middle(u['xy'])
            along = set(i for i, o in enumerate(offs) if min([line_dist(mp, o['full'])] + [line_dist(middle(g), u['xy']) for g in o['legs']]) <= ALONG_M)
            near = [s for s in stations if s[1] in along]
            na = min(near, key=lambda s: dist(a, s[0]), default=None)
            nb = min(near, key=lambda s: dist(b, s[0]), default=None)
            lim = match_limit(row['length_m'])
            # (two stations of the survey, as far apart as ours: not one station near both ends of a carpet)
            if na is not None and dist(a, na[0]) <= lim and dist(b, nb[0]) <= lim and dist(na[0], nb[0]) >= 0.5 * dist(a, b):
                oa, ob = offs[na[1]]['o'], offs[nb[1]]['o']
                mid = [min(line_dist(p, offs[na[1]]['full']), line_dist(p, offs[nb[1]]['full'])) for p in u['xy']]
                run = [overrun(a, na[0], u['xy'], nearer_leg(offs[na[1]], u['xy'])), overrun(b, nb[0], u['xy'], nearer_leg(offs[nb[1]], u['xy']))]
                taken.update((na[1], nb[1]))
                row.update({'match': oa['id'] if oa is ob else [oa['id'], ob['id']], 'match_kind': 'stations', 'official_name': oa['name'] or ob['name'],
                            'official_kind': oa['kind'], 'official_state': oa['state'], 'official_confirmed': oa['confirmed'],
                            'end_a_m': round(dist(a, na[0]), 1), 'end_b_m': round(dist(b, nb[0]), 1), 'line_max_m': round(max(mid), 1)})
                if any(run):
                    row['overrun'] = run
            else:
                every = min((max(dist(a, s[0]), dist(b, s[0])) for s in stations), default=None)
                far = max(min((dist(a, s[0]) for s in stations), default=0.0), min((dist(b, s[0]) for s in stations), default=0.0))
                row.update({'match': None, 'nearest_m': round(far, 1) if every is not None else None})
        rows.append(row)
    all_xy = [u['xy'] for u in ours]
    our_ends = [p for x in all_xy for p in (x[0], x[-1])]
    missing = []
    for k, o in enumerate(offs):
        if k in taken:           # a lift of ours is matched to it (alone, as a section of a chain, or by its stations)
            continue
        c, e = o['xy'][0], o['xy'][-1]
        # known to our map: one of its stations is one of ours, and it runs along one of our lift lines (an
        # up-and-back drawing: either of its legs does)
        if min((min(dist(c, p), dist(e, p)) for p in our_ends), default=1e9) <= MATCH_M and \
                min((line_dist(middle(g), x) for g in o['legs'] for x in all_xy), default=1e9) <= 60:
            continue
        near = min((min(line_dist(c, x), line_dist(e, x)) for x in all_xy), default=1e9)
        if near <= NEAR_M:
            missing.append({'id': o['o']['id'], 'name': o['o']['name'], 'kind': o['o']['kind'], 'state': o['o']['state'], 'confirmed': o['o']['confirmed'],
                            'length_m': round(length(o['xy'])),
                            'ends': [list(o['o']['pts'][0])[:2], list(o['o']['pts'][o['last']])[:2]], 'from_our_lines_m': round(near)})
    return rows, missing


def p90(v):
    return round(sorted(v)[int(len(v) * 0.9) - 1], 1) if len(v) >= 10 else (round(max(v), 1) if v else None)


def row_ends(r):
    """The measured end distances of a matched row (a middle station the survey does not have is not measured)."""
    return [v for v in (r['end_a_m'], r['end_b_m']) if v is not None] if r['match'] else []


def check(site, cc):
    d = json.load(open(os.path.join(SRC, site + '.skimap.json'), encoding='utf-8'))
    off = official(cc, site, d['bbox'])
    if not off:
        return None              # no open survey covers this site
    m = metres((d['bbox'][0] + d['bbox'][2]) / 2)
    add_state(off, registers(cc), m)
    rows, missing = compare(d['lifts'], off, m)
    ends = [v for r in rows for v in row_ends(r)]
    return {'site': site, 'country': cc, 'lifts': len(rows), 'matched': sum(1 for r in rows if r['match']),
            'end_median_m': round(statistics.median(ends), 1) if ends else None, 'end_p90_m': p90(ends),
            'far': [r for r in rows if max(row_ends(r), default=0) > FAR_M],
            'ours_unknown_to_survey': [r for r in rows if not r['match']],
            'survey_missing_from_ours': missing, 'rows': rows}


RANKS = {1: 'we show it working, the survey says it is not', 2: 'we show it closed, the survey says in service',
         3: 'a big lift of the survey missing from our map', 4: 'a station far from the surveyed one',
         5: 'a big lift of ours the survey does not have', 6: 'a drag lift of the survey missing from our map',
         7: 'a drag lift, same line, one of the two drawn longer', 8: 'our line bends, the surveyed one is straight'}


def work_of(r, site, site_name):
    """The cases of one site's report worth a person's look. Each needs a third source (the photo, today's OSM, the
    resort's own lift list) before the map is changed. Ranks 7 and 8 are seldom a fault of the map."""
    work = []
    for x in r['rows']:
        base = {'site': site, 'site_name': site_name, 'lift': x['id'], 'name': x['name'], 'type': x['type'], 'ours': x['status'], 'src': x['src'],
                'ends': x['ends'], 'length_m': x['length_m']}
        if x['match']:
            known = x['official_state'] != ''
            closed_there = known and x['official_state'] not in IN_SERVICE
            said = dict({'state_source': x['official_state_source']} if x.get('official_state_source') else {}, confirmed=x['official_confirmed'])
            if x['status'] == 'operating' and closed_there:
                work.append(dict(base, case='we show it working, the survey says: ' + x['official_state'], rank=1, survey=x['official_name'], **said))
            elif x['status'] in ('disused', 'abandoned') and known and not closed_there:
                work.append(dict(base, case='we show it closed, the survey says in service', rank=2, survey=x['official_name'], **said))
            ends = [x['end_a_m'], x['end_b_m']]
            far = [i for i in (0, 1) if ends[i] is not None and ends[i] > WORK_M]
            if far:
                worst = max(ends[i] for i in far)
                run = x.get('overrun') or [None, None]
                more = dict(survey=x['official_name'], end_a_m=ends[0], end_b_m=ends[1], match_kind=x.get('match_kind'))
                # (a return wheel against a dismount point: a drag lift of ours, and a difference that size, not a third of the lift)
                if all(run[i] for i in far) and x['type'] in OUR_DRAG and worst <= min(RUN_MAX_M, RUN_SHARE * x['length_m']):
                    who = 'the surveyed line runs %d m past our end' if run[far[0]] == 'survey' else 'our line runs %d m past the surveyed end'
                    work.append(dict(base, case='a drag lift on the same line: ' + who % worst, rank=7, **more))
                elif all(run[i] for i in far):
                    work.append(dict(base, case='a station %d m from the surveyed one, along the same line' % worst, rank=4, **more))
                else:
                    work.append(dict(base, case='a station %d m from the surveyed one' % worst, rank=4, **more))
            if x.get('bent'):
                work.append(dict(base, case='our line bends %d m off straight and strays %d m from the surveyed one, which is straight' % (
                    x['bent']['ours_m'], x['line_max_m']), rank=8, survey=x['official_name'], line_max_m=x['line_max_m']))
        elif x['status'] == 'operating' and x['type'] in OUR_BIG:
            work.append(dict(base, case='a big lift of ours the survey does not have (new, or across the border)', rank=5, nearest_m=x.get('nearest_m')))
    for x in r['survey_missing_from_ours']:
        if x['state'] in IN_SERVICE + ('',) and x['kind'] in BIG_KINDS + DRAG:
            work.append({'site': site, 'site_name': site_name, 'case': 'in the survey, missing from our map', 'rank': 3 if x['kind'] not in DRAG else 6,
                         'survey': x['name'], 'survey_id': x['id'], 'state': x['state'], 'kind': x['kind'], 'length_m': x['length_m'], 'ends': x['ends'],
                         'confirmed': x['confirmed']})
    return work


# ---- a state of service for Austria: the lift registers of two of its states --------------------------------------
#
# BEV does not say whether a lift runs. Salzburg and Vorarlberg publish their registers of lifts with a state (both
# CC BY 4.0, straight lines between the stations), so a BEV line gets the state of the register line whose two ends
# fit its own (`add_state`). Only the state is taken: the place stays BEV's. A register is read whole, once, and
# kept in the cache; when its server does not answer, the sites go on without a state.

SALZBURG = 'https://service.salzburg.gv.at/arcgis/rest/services/OGD/OGD_FreizeitundKultur_Land_Salzburg/MapServer/22/query'
VORARLBERG = 'https://vogis.cnv.at/geoserver/vogis/ows'
STATE_WORDS = {'laufend': 'in_service', 'in Betrieb': 'in_service', '2009 in Betrieb': ''}     # ('2009 ...': seen running in 2009 and not since: says nothing of today)
NOT_A_LIFT = ('Material', 'Lawinen', 'Wasser', 'Aufzug', 'Einschienen')


def register_rows(features, source, name, kinds, state):
    """GeoJSON features of a state's register (EPSG:4326) as [{name, kind: drag|big, state, state_word, source, pts}].
    `name` and `state` are property keys, `kinds` the keys whose words say what the lift is. The state is
    'in_service', the register's own word for a lift that does not run, or '' when the register does not say."""
    out = []
    for f in features:
        pr, g = f.get('properties') or {}, f.get('geometry') or {}
        k = ' '.join(pr.get(x) or '' for x in kinds)
        if any(w in k for w in NOT_A_LIFT):
            continue
        word = (pr.get(state) or '').strip()
        parts = [g['coordinates']] if g.get('type') == 'LineString' else (g['coordinates'] if g.get('type') == 'MultiLineString' else [])
        for c in parts:
            if len(c) > 1:
                out.append({'name': pr.get(name) or '', 'kind': 'drag' if 'Schlepp' in k else 'big', 'state': STATE_WORDS.get(word, word), 'state_word': word,
                            'source': source, 'pts': [(q[1], q[0]) for q in c]})
    return out


def salzburg_fetch():
    """Liftanlagen Land Salzburg (ArcGIS REST, CC BY 4.0): Status laufend / ruhend / ad Acta."""
    feats, start = [], 0
    while True:
        p = {'where': '1=1', 'outFields': 'Name,Anlagenart,Status', 'outSR': '4326', 'f': 'geojson', 'orderByFields': 'OBJECTID',
             'resultOffset': str(start), 'resultRecordCount': '1000'}
        got = get_json(SALZBURG + '?' + urllib.parse.urlencode(p))['features']
        feats += got
        if len(got) < 1000:
            return register_rows(feats, 'salzburg', 'Name', ('Anlagenart',), 'Status')
        start += 1000


def vorarlberg_fetch():
    """vogis:seilbahn (WFS, CC BY 4.0): zustand in Betrieb / außer Betrieb."""
    p = {'service': 'WFS', 'version': '2.0.0', 'request': 'GetFeature', 'typeNames': 'vogis:seilbahn', 'srsName': 'EPSG:4326', 'outputFormat': 'application/json'}
    return register_rows(get_json(VORARLBERG + '?' + urllib.parse.urlencode(p))['features'], 'vorarlberg', 'name', ('typ', 'subtyp'), 'zustand')


REGISTERS = {'AT': (('salzburg', salzburg_fetch), ('vorarlberg', vorarlberg_fetch))}
_registers = {}


def registers(cc):
    """The state registers of a country, each read once (cache: official/<CC>_state/<name>.json). One that does not
    answer is said so and skipped."""
    if cc not in _registers:
        rows = []
        for name, fetch in REGISTERS.get(cc, ()):
            p = os.path.join(CACHE, cc + '_state', name + '.json')
            if os.path.exists(p):
                rows += json.load(open(p, encoding='utf-8'))
                continue
            try:
                got = fetch()
            except Exception as e:
                print('state register %s did not answer (%s): its sites go on without a state of service' % (name, repr(e)[:120]))
                continue
            os.makedirs(os.path.dirname(p), exist_ok=True)
            json.dump(got, open(p, 'w', encoding='utf-8'), ensure_ascii=False)
            rows += got
        _registers[cc] = rows
    return _registers[cc]


def add_state(off, reg, m):
    """Gives each surveyed line that has no state the state of the register line on it: both ends within the match
    limit of the surveyed line, a line of the same class before another, then the nearest. A register line that
    does not say ('') gives nothing. Returns how many lines got a state."""
    reg = [dict(r, xy=[m(q) for q in r['pts']]) for r in reg if r['state']]
    n = 0
    for o in off:
        if o.get('state') or len(o['pts']) < 2:
            continue
        u = {'xy': unloop([m(q) for q in o['pts']])[0]}
        lim, best = match_limit(length(u['xy'])), None
        for r in reg:
            d = end_fit(u, r)[0]
            if d <= lim:
                key = (survey_class(o['kind']) != r['kind'], d)
                if best is None or key < best[0]:
                    best = (key, r)
        if best:
            o['state'], o['state_source'], o['state_name'] = best[1]['state'], best[1]['source'], best[1]['name']
            n += 1
    return n


# ---- a third source: today's OpenStreetMap ------------------------------------------------------------------------
#
# The cases that say a lift is missing from our map (rank 3), is not in service (1, 2) or is unknown to the survey
# (5) are a question of what exists, and today's OSM answers it a third time. One Overpass query per site box (the
# lift ways with their tags), kept in SKIIN_AIR_CACHE/osm/<CC>/<site>.json; OSM_GAP_S between calls; after two
# refusals the run stops asking and works from what is cached. Each case then gets one of:
#   fix    the survey and OSM agree against our map: a correction to propose (never applied here)
#   drop   OSM agrees with our map against the survey: an oddity of the survey, off the list (also a lift the survey
#          drew twice, and a lift that is on our map of the neighbouring site)
#   human  the three differ, or OSM is unclear: a person has to look
#   no_osm the site's OSM was not fetched: undecided
# Our maps were built from OSM, so "OSM agrees with us" means the mappers have not changed the lift since, not a
# second survey. The date of the way's last edit is kept with the decision, and where the survey says a lift of ours
# is not in service (rank 1) an OSM way that still shows it working drops the case only if it was edited within
# OSM_FRESH_YEARS and not before the survey confirmed its line: otherwise a person has to look (`stale`).

OVERPASS = 'https://overpass-api.de/api/interpreter'
OSM_UA = 'ski-map-accuracy-check/0.1 (one cached query per ski area, 5 s apart)'
OSM_GAP_S = 5.0
OSM_STOP_AFTER = 2       # refusals (429, 504, or no answer) before the run works from the cache only
OSM_LIFECYCLE = {'disused': 'disused', 'abandoned': 'abandoned', 'razed': 'removed', 'removed': 'removed', 'demolished': 'removed', 'was': 'removed',
                 'construction': 'construction', 'proposed': 'proposed', 'planned': 'proposed'}
OSM_NOT_LIFTS = ('station', 'pylon', 'goods', 'zip_line', 'explosive', 'canopy', 'loading_point', 'no')
OSM_SAME_M = 30.0        # our line within this of today's OSM lift lines for OSM_SAME_SHARE of its length: still there, under other ways
OSM_SAME_SHARE = 0.8
OSM_FRESH_YEARS = 2      # a way nobody has edited for longer (or since the survey confirmed its line) cannot overrule a survey that says "not in service"
THIRD_RANKS = (1, 2, 3, 5)
AIR = os.path.dirname(CACHE)


def overpass_query(lat0, lon0, lat1, lon1):
    box = '(%.5f,%.5f,%.5f,%.5f)' % (lat0, lon0, lat1, lon1)
    pre = '|'.join(OSM_LIFECYCLE)
    return ('[out:json][timeout:120];(way["aerialway"]%s;way[~"^(%s):aerialway$"~"."]%s;way["railway"="funicular"]%s;'
            'way[~"^(%s):railway$"~"^funicular$"]%s;);out meta geom;' % (box, pre, box, box, pre, box))


def overpass_post(query):
    """(HTTP status, body); 0 when the server did not answer at all."""
    req = urllib.request.Request(OVERPASS, data=urllib.parse.urlencode({'data': query}).encode(), headers={'User-Agent': OSM_UA})
    try:
        with urllib.request.urlopen(req, timeout=180) as r:
            return r.status, r.read()
    except urllib.error.HTTPError as e:
        return e.code, b''
    except Exception:
        return 0, b''


def osm_ways(body):
    """An Overpass answer as [{id, tags, pts: [[lat, lon]], edited: date, version}], or None when the answer is not a
    whole one (the server ran out of time). Who edited the way is not kept."""
    j = json.loads(body)
    if j.get('remark') or 'elements' not in j:
        return None
    return [{'id': e['id'], 'tags': e.get('tags') or {}, 'pts': [[q['lat'], q['lon']] for q in e.get('geometry') or [] if q], 'edited': (e.get('timestamp') or '')[:10],
             'version': e.get('version')} for e in j['elements'] if e.get('type') == 'way']


class Overpass:
    """Asks Overpass politely: never sooner than OSM_GAP_S after the call before, and not at all once it has refused
    OSM_STOP_AFTER times (429, 504 or no answer). `post`, `sleep` and `clock` can be replaced in tests."""

    def __init__(self, fetch=True, post=None, sleep=None, clock=None, gap=OSM_GAP_S):
        self.fetch, self.post, self.sleep, self.clock = fetch, post or overpass_post, sleep or time.sleep, clock or time.monotonic
        self.gap = max(OSM_GAP_S, gap)
        self.last, self.refused, self.calls = None, 0, 0

    def ask(self, lat0, lon0, lat1, lon1):
        """The ways of the box, or None: not allowed to fetch, stopped, refused or an answer cut short."""
        if not self.fetch or self.refused >= OSM_STOP_AFTER:
            return None
        if self.last is not None:
            wait = self.gap - (self.clock() - self.last)
            if wait > 0:
                self.sleep(wait)
        status, body = self.post(query=overpass_query(lat0, lon0, lat1, lon1))
        self.last = self.clock(); self.calls += 1
        ways = None
        if status == 200:
            try:
                ways = osm_ways(body)
            except ValueError:
                ways = None
        if ways is None:
            self.refused += 1
            print('overpass: status %s, refusal %d of %d%s' % (status, self.refused, OSM_STOP_AFTER, ': no more calls, working from the cache' if self.refused >= OSM_STOP_AFTER else ''))
        return ways


def osm_site(cc, site, bbox, source):
    """Today's OSM lift ways of a site: from the cache, else asked once and kept. None when there is neither."""
    p = os.path.join(AIR, 'osm', cc, site + '.json')
    if os.path.exists(p):
        return read_json(p)
    pad = 0.004
    ways = source.ask(bbox[0] - pad, bbox[1] - pad, bbox[2] + pad, bbox[3] + pad)
    if ways is None:
        return None
    doc = {'fetched': time.strftime('%Y-%m-%d'), 'bbox': bbox, 'ways': ways}
    os.makedirs(os.path.dirname(p), exist_ok=True)
    with open(p, 'w', encoding='utf-8') as f:
        json.dump(doc, f, ensure_ascii=False)
    return doc


def osm_lift(tags):
    """(lift type, status) of an OSM way, or None when it is not a lift. Status: operating, disused, abandoned,
    removed (razed and the like), construction, proposed. The lifecycle is read the three ways OSM writes it:
    `disused:aerialway=gondola`, `aerialway=construction` + `construction=gondola`, `aerialway=gondola` + `disused=yes`."""
    for key in ('aerialway', 'railway'):
        v = tags.get(key)
        known = (lambda t: t == 'funicular') if key == 'railway' else (lambda t: bool(t) and t not in OSM_NOT_LIFTS and t not in OSM_LIFECYCLE)
        if v in OSM_LIFECYCLE and (known(tags.get(v)) or key == 'aerialway'):
            return (tags.get(v) if known(tags.get(v)) else 'yes'), OSM_LIFECYCLE[v]
        if known(v):
            return v, next((s for s in ('abandoned', 'disused') if tags.get(s) == 'yes'), 'operating')
        for pre, status in OSM_LIFECYCLE.items():
            if known(tags.get(pre + ':' + key)):
                return tags[pre + ':' + key], status
    return None


def osm_rows(ways):
    """The lift ways of an OSM answer as rows of a site map (`compare` takes them as "our" lifts)."""
    out = []
    for w in ways:
        k = osm_lift(w.get('tags') or {})
        if k and len(w.get('pts') or []) > 1:
            out.append({'id': 'way/%d' % w['id'], 'name': w['tags'].get('name') or w['tags'].get('ref') or '', 'geom': 'LineString', 'liftType': k[0], 'status': k[1],
                        'src': ['osm:way/%d' % w['id']], 'll': w['pts'], 'edited': w.get('edited') or ''})
    return out


def osm_for_lift(lift, rows, m, matched=None):
    """What today's OSM says of a lift of ours (a row of a site map): {state, how, way, name, type, edited, moved_m}.
    state: the way's status; 'gone' = no lift there any more; 'unclear' = only closed or planned lines run there, or
    the way our lift was made from now lies beyond the match limit of ours.
    how: 'id' = the way our lift was made from, 'place' = another way whose two ends fit ours, 'along' = other ways
    run along our whole line. `matched` = {OSM row id: the surveyed name its line is matched to today}."""
    xy = unloop([m(q) for q in lift['ll']])[0]
    u = {'xy': xy}
    fit = lambda r: end_fit(u, {'xy': unloop([m(q) for q in r['ll']])[0]})[0]

    def told(r, how):
        out = {'state': r['status'], 'how': how, 'way': r['id'], 'name': r['name'], 'type': r['liftType'], 'edited': r['edited'], 'moved_m': round(fit(r), 1)}
        if matched and r['id'] in matched:
            out['survey_today'] = matched[r['id']]
        return out
    by = {r['src'][0]: r for r in rows}
    lim = match_limit(length(xy))
    for s in lift.get('src') or []:
        if s in by:
            got = told(by[s], 'id')
            if got['moved_m'] > lim:         # the way is a lift somewhere else now: not a word about ours
                got.update(state='unclear', now=by[s]['status'])
            return got
    near = [r for r in rows if fit(r) <= lim]
    if near:
        cls = our_class(lift.get('liftType', ''))
        return told(min(near, key=lambda r: (r['status'] != 'operating', our_class(r['liftType']) != cls, fit(r))), 'place')
    for live in (True, False):
        lines = [[m(q) for q in r['ll']] for r in rows if (r['status'] == 'operating') == live]
        if lines and along_share(xy, lines, OSM_SAME_M) >= OSM_SAME_SHARE:
            return {'state': 'operating' if live else 'unclear', 'how': 'along', 'way': None}
    return {'state': 'gone', 'how': None, 'way': None}


def osm_for_survey(o, rows, osm_match, m, our_src=(), elsewhere=None):
    """What today's OSM says of a surveyed line o (a row of `official`): {state, how, ways, name, type, edited,
    on_our_map, on_other_site}. osm_match = the rows `compare(rows, official, m)` gave: OSM's lifts matched to the
    survey. state 'gone' = OSM has no lift on that line either; 'unclear' = OSM lifts run along it but none is
    matched to it; 'double' = the OSM lifts along it are matched to other surveyed lines (the survey drew the lift twice,
    or keeps the lift that stood there before). our_src = the OSM ways of the site's map; elsewhere = {OSM way: another site of ours that has it}."""
    out = _osm_for_survey(o, rows, osm_match, m, our_src)
    other = next((elsewhere['osm:' + w] for w in out['ways'] if 'osm:' + w in elsewhere), None) if elsewhere and not out.get('on_our_map') else None
    if other:
        out['on_other_site'] = other
    return out


def _osm_for_survey(o, rows, osm_match, m, our_src):
    by = {r['id']: r for r in rows}
    hit = [by[x['id']] for x in osm_match if x['match'] and o['id'] in (x['match'] if isinstance(x['match'], list) else [x['match']])]
    if hit:
        hit.sort(key=lambda r: r['status'] != 'operating')
        same = [r for r in hit if r['status'] == hit[0]['status']]
        return {'state': hit[0]['status'], 'how': 'match', 'ways': [r['id'] for r in same], 'name': next((r['name'] for r in same if r['name']), ''),
                'type': hit[0]['liftType'], 'edited': max(r['edited'] for r in same), 'on_our_map': any(r['src'][0] in our_src for r in same)}
    xy = unloop([m(q) for q in o['pts']])[0]
    beside = [r for r in rows if along_share(xy, [[m(q) for q in r['ll']]], ALONG_M) >= ALONG_SHARE or along_share([m(q) for q in r['ll']], [xy], ALONG_M) >= ALONG_SHARE]
    if beside:
        # the survey's second drawing of a lift: the OSM lifts beside it are all matched to other surveyed lines, and cover it
        taken = set(x['id'] for x in osm_match if x['match'])
        double = all(r['id'] in taken for r in beside) and along_share(xy, [[m(q) for q in r['ll']] for r in beside], ALONG_M) >= OSM_SAME_SHARE
        return {'state': 'double' if double else 'unclear', 'how': 'along', 'ways': [r['id'] for r in beside], 'name': next((r['name'] for r in beside if r['name']), ''),
                'on_our_map': any(r['src'][0] in our_src for r in beside)}
    return {'state': 'gone', 'how': None, 'ways': []}


def stale(edited, fetched, confirmed=''):
    """Is an OSM way's last edit (a date, as are the other two) too old to count against the survey: more than
    OSM_FRESH_YEARS before the day OSM was read, or before the day the survey confirmed its line?"""
    if not edited:
        return False
    return (bool(fetched) and edited < '%04d%s' % (int(fetched[:4]) - OSM_FRESH_YEARS, fetched[4:])) or (bool(confirmed) and edited < confirmed)


def decide(rank, osm, survey_in_service=False, old=False):
    """(class, action) of a case from what OSM says (`osm_for_lift` for ranks 1, 2 and 5, `osm_for_survey` for 3
    and 6; None = no OSM for the site). old = the OSM way is `stale`. Actions: add_lift[:status], set_status:<status>,
    remove, redraw_from_osm."""
    if osm is None:
        return 'no_osm', None
    s = osm['state']
    if s == 'unclear':
        return 'human', None
    gone = s in ('gone', 'removed')
    if rank in (1, 5):               # we show a working lift; the survey says it is not in service, or does not have it
        if s == 'operating':
            # (OSM has redrawn the lift since our copy, and the new line is one the survey has: ours is the old drawing)
            if rank == 5 and osm.get('survey_today') is not None and (osm.get('moved_m') or 0) > FAR_M:
                return 'fix', 'redraw_from_osm'
            return ('human', None) if rank == 1 and old else ('drop', None)
        return ('fix', 'remove') if gone else ('fix', 'set_status:' + s)
    if rank == 2:                    # we show it closed; the survey says in service
        if s == 'operating':
            return 'fix', 'set_status:operating'
        return ('drop', None) if s in ('disused', 'abandoned') else ('human', None)
    if gone or s == 'double':        # 3, 6: the survey has a lift our map lacks
        return 'drop', None
    if osm.get('on_our_map'):
        return 'human', None         # the same way is on our map, drawn or matched otherwise
    if osm.get('on_other_site'):
        return 'drop', None          # the lift is on our map of the neighbouring site
    if s == 'operating':
        return 'fix', 'add_lift'
    if s in ('disused', 'abandoned') and not survey_in_service:
        return 'fix', 'add_lift:' + s
    return 'human', None


CLASS_HE = {'fix': 'תיקון מוצע: המדידה ו-OSM מסכימים נגד המפה שלנו', 'drop': 'יורד מהרשימה: OSM מסכים עם המפה שלנו נגד המדידה',
            'human': 'דורש מבט אנושי: שלושת המקורות חלוקים, או ש-OSM לא חד', 'no_osm': 'לא הוכרע: אין נתוני OSM לאתר'}
ACTION_HE = {'add_lift': 'להוסיף רכבל', 'add_lift:disused': 'להוסיף רכבל, מסומן לא פעיל', 'add_lift:abandoned': 'להוסיף רכבל, מסומן נטוש',
             'remove': 'להסיר את הרכבל', 'redraw_from_osm': 'לעדכן את הקו לפי OSM של היום', 'set_status:operating': 'לסמן כפועל',
             'set_status:disused': 'לסמן כלא פעיל', 'set_status:abandoned': 'לסמן כנטוש', 'set_status:construction': 'לסמן כבבנייה',
             'set_status:proposed': 'לסמן כמתוכנן'}
RANK_HE = {1: 'אצלנו פועל, המדידה: לא בשירות', 2: 'אצלנו סגור, המדידה: בשירות', 3: 'רכבל גדול במדידה שחסר אצלנו', 5: 'רכבל גדול שלנו שאין במדידה',
           6: 'משיכה במדידה שחסרה אצלנו'}
STATE_HE = {'operating': 'פועל', 'disused': 'לא פעיל', 'abandoned': 'נטוש', 'removed': 'פורק', 'construction': 'בבנייה', 'proposed': 'מתוכנן',
            'gone': 'אין שם רכבל', 'unclear': 'יש קווים לאורכו, בלי התאמה', 'double': 'הרכבלים שלאורכו מותאמים לקווים נמדדים אחרים'}


def decisions_md(doc):
    """The decision list of a country as a Hebrew page."""
    cell = lambda s: str(s if s is not None else '').replace('|', '/').replace('\n', ' ')
    out = ['# החלטות דיוק מפה: %s' % doc['country'], '',
           'נוצר ב-%s מרשימת העבודה (%d מקרים), עם OSM של היום כמקור שלישי לדרגות %s. שום מפה לא שונתה: זו רשימת הצעות,' % (
               doc['made'], doc['worklist'], ', '.join(str(r) for r in doc['ranks'])),
           'והתיקונים ייכנסו דרך מנגנון העריכה. המפות שלנו נבנו מ-OSM, ולכן "OSM מסכים איתנו" פירושו שהממפים לא שינו את',
           'הרכבל מאז, לא מדידה שנייה. נתוני OSM: © תורמי OpenStreetMap, ODbL.', '',
           '| סיווג | סה״כ | ' + ' | '.join('דרגה %d' % r for r in doc['ranks']) + ' |', '|---|---|' + '---|' * len(doc['ranks'])]
    for c in ('fix', 'drop', 'human', 'no_osm'):
        n = doc['counts'].get(c, {})
        out.append('| %s | %d | %s |' % (CLASS_HE[c], sum(n.values()), ' | '.join(str(n.get(str(r), 0)) for r in doc['ranks'])))
    if doc.get('actions'):
        out += ['', 'התיקונים המוצעים לפי פעולה: ' + ', '.join('%s %d' % (ACTION_HE.get(k, k), v) for k, v in doc['actions'].items()) + '.']
    if doc.get('other_ranks'):
        out += ['', 'דרגות שהמקור השלישי לא נוגע בהן (מיקום, לא קיום) ונשארות לבדיקה על התצלום: ' + ', '.join(
            'דרגה %s: %d' % kv for kv in doc['other_ranks'].items()) + '.']
    for c in ('fix', 'human', 'drop', 'no_osm'):
        rows = [d for d in doc['decisions'] if d['decision'] == c]
        if not rows:
            continue
        out += ['', '## %s (%d)' % (CLASS_HE[c], len(rows)), '', '| אתר | רכבל | סוג | אורך (מ׳) | המקרה | המדידה | OSM היום | הצעה |', '|---|---|---|---|---|---|---|---|']
        for d in rows:
            o = d.get('osm') or {}
            ways = ([o['way']] if o.get('way') else []) + list(o.get('ways') or [])
            osm = (STATE_HE.get(o.get('state'), 'אין נתונים') if not o.get('now') else 'הקו שממנו נבנה הרכבל נמצא היום במקום אחר') + (' (%s)' % ', '.join(ways[:3]) if ways else '') + (', נערך %s' % o['edited'] if o.get('edited') else '') + (
                ', הקו זז %d מ׳' % o['moved_m'] if (o.get('moved_m') or 0) > FAR_M else '') + (', כבר במפה שלנו' if o.get('on_our_map') else '') + (
                ', במפת אתר שכן שלנו' if o.get('on_other_site') else '') + (', עריכה ישנה' if d.get('osm_stale') and d['rank'] == 1 else '')
            survey = d.get('survey') or ''
            if d['rank'] == 5:
                survey = 'אין' + (', התחנה הנמדדת הקרובה %d מ׳' % d['nearest_m'] if d.get('nearest_m') is not None else '')
            elif d['rank'] == 1:
                survey = (survey + ': ' if survey else '') + d['case'].split(': ', 1)[-1]
            name = d.get('name') or d.get('survey') or ''
            if 'lift' not in d and o.get('name') and o['name'] != name:
                name = (name + ' / ' if name.strip(' -') else '') + 'ב-OSM: ' + o['name']
            out.append('| %s | %s | %s | %s | %s | %s | %s | %s |' % (
                cell(d['site_name']), cell(name), cell(d.get('type') or d.get('kind') or ''), cell(d.get('length_m')),
                RANK_HE.get(d['rank'], d['rank']), cell(survey), cell(osm), ACTION_HE.get(d.get('action'), d.get('action') or '')))
    return '\n'.join(out) + '\n'


def third_osm(rep, cc, out, ranks, fetch, source=None, gap=OSM_GAP_S):
    """Classifies the cases of <rep>/worklist.json of the given ranks with today's OSM and writes <out>/<CC>.json and
    <out>/<CC>.md. Only the sites that have such cases are asked for. Returns the document."""
    work = read_json(rep, 'worklist.json')
    cases = [w for w in work if w['rank'] in ranks]
    source = source or Overpass(fetch, gap=gap)
    sites, decisions, every = {}, [], {}
    for f in os.listdir(SRC):            # the OSM ways of all our site maps: a lift "missing" here may be on the neighbour's map
        if f.endswith('.skimap.json'):
            for l in read_json(SRC, f)['lifts']:
                for x in l.get('src') or []:
                    every.setdefault(x, f.split('.')[0])
    for w in cases:
        s = w['site']
        if s not in sites:
            d = read_json(SRC, s + '.skimap.json')
            got = osm_site(cc, s, d['bbox'], source)
            if got is None:
                sites[s] = None
            else:
                m = metres((d['bbox'][0] + d['bbox'][2]) / 2)
                off = official(cc, s, d['bbox'])
                add_state(off, registers(cc), m)
                rows = osm_rows(got['ways'])
                match = compare(rows, off, m)[0]
                sites[s] = {'m': m, 'off': off, 'rows': rows, 'match': match, 'fetched': got.get('fetched'), 'lifts': {l['id']: l for l in d['lifts']},
                            'our_src': set(x for l in d['lifts'] for x in l.get('src') or []),
                            'matched': {x['id']: x.get('official_name') or '' for x in match if x['match']}}
        S = sites[s]
        osm = None
        if S is not None and 'lift' in w:
            osm = osm_for_lift(S['lifts'][w['lift']], S['rows'], S['m'], S['matched'])
        elif S is not None:
            o = next((o for o in S['off'] if o['id'] == w.get('survey_id')), None) if w.get('survey_id') is not None else None
            o = o or next((o for o in S['off'] if max(abs(o['pts'][0][0] - w['ends'][0][0]), abs(o['pts'][0][1] - w['ends'][0][1])) < 1e-7 and o['name'] == w['survey']), None)
            osm = osm_for_survey(o, S['rows'], S['match'], S['m'], S['our_src'], every) if o else {'state': 'unclear', 'how': None, 'ways': []}
        old = bool(osm) and stale(osm.get('edited'), S['fetched'], w.get('confirmed') or '')
        cls, action = decide(w['rank'], osm, survey_in_service=w.get('state') in IN_SERVICE, old=old)
        decisions.append(dict(w, osm=osm, osm_fetched=S and S['fetched'], osm_stale=old, decision=cls, action=action))
    counts = {}
    for d in decisions:
        counts.setdefault(d['decision'], collections.Counter())[str(d['rank'])] += 1
    doc = {'country': cc, 'made': time.strftime('%Y-%m-%d'), 'third': 'osm', 'ranks': sorted(ranks), 'worklist': len(work), 'cases': len(cases),
           'sites': len(sites), 'sites_without_osm': sum(1 for v in sites.values() if v is None),
           'counts': {c: dict(sorted(n.items())) for c, n in counts.items()},
           'actions': dict(collections.Counter(d['action'] for d in decisions if d['action']).most_common()),
           'other_ranks': {str(k): v for k, v in sorted(collections.Counter(w['rank'] for w in work if w['rank'] not in ranks).items())},
           'classes': {'fix': 'the survey and OSM agree against our map', 'drop': 'OSM agrees with our map against the survey',
                       'human': 'the three differ, or OSM is unclear', 'no_osm': 'no OSM for the site: undecided'},
           'decisions': decisions}
    os.makedirs(out, exist_ok=True)
    with open(os.path.join(out, cc + '.json'), 'w', encoding='utf-8') as f:
        json.dump(doc, f, ensure_ascii=False, indent=1)
    with open(os.path.join(out, cc + '.md'), 'w', encoding='utf-8') as f:
        f.write(decisions_md(doc))
    print('%s: %d cases of ranks %s on %d sites (%d without OSM), %d Overpass calls' % (cc, len(cases), sorted(ranks), len(sites), doc['sites_without_osm'], source.calls))
    for c in ('fix', 'drop', 'human', 'no_osm'):
        print('  %-6s %3d  %s' % (c, sum(doc['counts'].get(c, {}).values()), doc['counts'].get(c, {})))
    print('  actions', doc['actions'])
    return doc


# ---- case sheets: the cases of the work list over the aerial photo ------------------------------------------------

def sheet_crops(ends, length_m):
    """The squares to show for a case, as [(lat, lon, km wide, label)]. A lift up to SHEET_LONG_M long is one square
    around its middle that holds all of it; a longer one is two squares of SHEET_STATION_KM, one on each station,
    where the answer is (a square wide enough for the whole line shows no station at all)."""
    a, b = ends[0], ends[1]
    if length_m is None or length_m <= SHEET_LONG_M:
        return [((a[0] + b[0]) / 2, (a[1] + b[1]) / 2, max(0.7, (length_m or 600) / 1000 * 1.3), 'whole')]
    return [(a[0], a[1], SHEET_STATION_KM, 'end A'), (b[0], b[1], SHEET_STATION_KM, 'end B')]


def sheets(rep, cc, out, ranks, fetch, limit):
    """<out>/rank<r>_<n>.jpg: six squares a sheet. Surveyed lines cyan, our lifts yellow, our runs thin white, the
    two ends of the case ringed. The photos are those of site_vs_air.py and its cache; a tile that is not in the
    cache is left grey unless --fetch is given (then it is asked for once, slowly, and kept)."""
    import site_vs_air as A
    from PIL import Image, ImageDraw, ImageFont
    get = A.tile

    def cached(src, z, x, y):
        if os.path.exists(os.path.join(A.CACHE, src, str(z), str(x), '%d.jpg' % y)):
            return get(src, z, x, y)
        if not fetch:
            return None
        time.sleep(0.15)
        return get(src, z, x, y)
    A.tile = cached
    size, f = 700, ImageFont.truetype('arial.ttf', 15)
    work = json.load(open(os.path.join(rep, 'worklist.json'), encoding='utf-8'))
    os.makedirs(out, exist_ok=True)
    index = []
    for rank in ranks:
        tiles = []
        for k, w in enumerate([w for w in work if w['rank'] == rank][:limit or None]):
            off = json.load(open(os.path.join(CACHE, cc, w['site'] + '.json'), encoding='utf-8'))
            src = json.load(open(os.path.join(SRC, w['site'] + '.skimap.json'), encoding='utf-8'))
            for lat, lon, km, label in sheet_crops(w['ends'], w.get('length_m')):
                photo = {'FR': 'fr', 'AT': 'at'}.get(cc, 'esri')
                im, px, miss = A.photo(photo, lat, lon, km, size)
                if photo != 'esri' and A.blank(im) and not miss:          # (across the border of a national photo)
                    photo = 'esri'; im, px, miss = A.photo(photo, lat, lon, km, size)
                dr = ImageDraw.Draw(im)
                inside = lambda p, pad: any(-pad < x < size + pad and -pad < y < size + pad for x, y in p)
                for r in src['runs']:
                    p = [px(q) for q in r['ll']]
                    if len(p) > 1 and inside(p, 0):
                        dr.line(p, fill=(255, 255, 255), width=1)
                for o in off:
                    p = [px(q) for q in o['pts']]
                    if len(p) > 1 and inside(p, 100):
                        dr.line(p, fill=(0, 255, 255), width=2)
                        for q in (p[0], p[-1]):
                            dr.rectangle([q[0] - 4, q[1] - 4, q[0] + 4, q[1] + 4], outline=(0, 255, 255), width=2)
                for l in src['lifts']:
                    p = [px(q) for q in l['ll']]
                    if len(p) > 1 and inside(p, 100):
                        dr.line(p, fill=(255, 235, 0), width=2)
                for q in (px(w['ends'][0]), px(w['ends'][1])):
                    dr.ellipse([q[0] - 9, q[1] - 9, q[0] + 9, q[1] + 9], outline=(255, 0, 255), width=3)
                dr.text((6, 4), '%d %s | %s %s %s m | %s' % (k, w['site_name'][:22], w.get('name') or w.get('survey') or '', w.get('type', w.get('kind', '')),
                                                          w.get('length_m', ''), label), fill=(255, 255, 255), font=f, stroke_width=2, stroke_fill=(0, 0, 0))
                dr.text((6, 24), w['case'][:84] + ('  (%d tiles not in the cache)' % miss if miss else ''), fill=(255, 255, 255), font=f, stroke_width=2, stroke_fill=(0, 0, 0))
                bar = 100.0 / (km * 1000) * size
                dr.line([(20, size - 20), (20 + bar, size - 20)], fill=(255, 255, 255), width=4)
                dr.text((24, size - 42), '100 m', fill=(255, 255, 255), font=f, stroke_width=2, stroke_fill=(0, 0, 0))
                tiles.append(im)
                index.append({'rank': rank, 'n': k, 'sheet': 'rank%d_%d.jpg' % (rank, (len(tiles) - 1) // 6), 'site': w['site'], 'lift': w.get('lift'),
                              'name': w.get('name') or w.get('survey') or '', 'crop': label, 'lat': round(lat, 5), 'lon': round(lon, 5), 'km': round(km, 2),
                              'photo': photo, 'missing_tiles': miss})
        for s in range(0, len(tiles), 6):
            g = tiles[s:s + 6]
            sheet = Image.new('RGB', (size * 3, ((len(g) + 2) // 3) * size))
            for i, t in enumerate(g):
                sheet.paste(t, ((i % 3) * size, (i // 3) * size))
            sheet.save(os.path.join(out, 'rank%d_%d.jpg' % (rank, s // 6)), quality=85)
        print('rank %d: %d squares on %d sheets' % (rank, len(tiles), (len(tiles) + 5) // 6))
    json.dump(index, open(os.path.join(out, 'sheets_index.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    A.tile = get


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('out'); ap.add_argument('--country', default='FR'); ap.add_argument('--site', nargs='*')
    ap.add_argument('--sheets', metavar='DIR', help='do not measure: draw the cases of <out>/worklist.json over the photo, into DIR')
    ap.add_argument('--rank', type=int, nargs='*', help='with --sheets: the ranks to draw (default 4); with --third: the ranks to decide (default 1 2 3 5)')
    ap.add_argument('--limit', type=int, default=0, help='with --sheets: at most this many cases of a rank')
    ap.add_argument('--fetch', action='store_true', help='with --sheets: ask the photo service for tiles that are not in the cache; '
                    'with --third: ask Overpass for the sites that are not in the cache')
    ap.add_argument('--third', choices=['osm'], help='do not measure: decide the cases of <out>/worklist.json with a third source')
    ap.add_argument('--decisions', metavar='DIR', help='with --third: where the decision lists go (default SKIIN_AIR_CACHE/decisions)')
    ap.add_argument('--gap', type=float, default=OSM_GAP_S, help='with --third --fetch: seconds between two Overpass calls (at least %d)' % OSM_GAP_S)
    a = ap.parse_args()
    if a.third:
        return third_osm(a.out, a.country, a.decisions or os.path.join(AIR, 'decisions'), a.rank or list(THIRD_RANKS), a.fetch, gap=a.gap) and None
    if a.sheets:
        sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
        return sheets(a.out, a.country, a.sheets, a.rank or [4], a.fetch, a.limit)
    idx = json.load(open(os.path.join(ROOT, 'v2', 'server', 'data', 'maps', 'index.json'), encoding='utf-8'))
    names = {s['id']: s for s in idx['sites']}
    sites = a.site or [s['id'] for s in idx['sites'] if s['country'] == a.country]
    os.makedirs(a.out, exist_ok=True)
    summ, work, ends, kinds = [], [], [], collections.Counter()
    for s in sites:
        try:
            r = check(s, a.country)
            if r is None:
                print(s, names.get(s, {}).get('name_en', ''), 'no survey here'); continue
        except Exception as e:
            print(s, 'FAILED', repr(e)[:200]); summ.append({'site': s, 'error': repr(e)[:200]}); continue
        json.dump(r, open(os.path.join(a.out, s + '.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
        row = {k: r[k] for k in ('site', 'lifts', 'matched', 'end_median_m', 'end_p90_m')}
        row.update({'name': names.get(s, {}).get('name_en', ''), 'far': len(r['far']), 'unknown': len(r['ours_unknown_to_survey']),
                    'unknown_operating': sum(1 for x in r['ours_unknown_to_survey'] if x['status'] == 'operating'),
                    'missing': len(r['survey_missing_from_ours']), 'missing_in_service': sum(1 for x in r['survey_missing_from_ours'] if x['state'] in IN_SERVICE + ('',))})
        summ.append(row)
        ends += [v for x in r['rows'] for v in row_ends(x)]
        kinds.update(x['match_kind'] for x in r['rows'] if x['match'])
        work += work_of(r, s, row['name'])
        print('%s %-44s lifts %3d matched %3d  median %5s m  p90 %5s m  far %2d  unknown %2d  missing(in service) %2d' % (
            s, row['name'][:44], row['lifts'], row['matched'], row['end_median_m'], row['end_p90_m'], row['far'], row['unknown'], row['missing_in_service']))
    json.dump(summ, open(os.path.join(a.out, 'summary.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    work.sort(key=lambda w: (w['rank'], w['site_name']))
    json.dump(work, open(os.path.join(a.out, 'worklist.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    ranks = dict(sorted(collections.Counter(w['rank'] for w in work).items()))
    print('work list:', len(work), ranks)
    ok = [x for x in summ if 'error' not in x]
    tot = lambda k: sum(x[k] for x in ok)
    total = {'country': a.country, 'sites': len(ok), 'lifts': tot('lifts'), 'matched': tot('matched'), 'matched_by': dict(kinds),
             'end_median_m': round(statistics.median(ends), 1) if ends else None, 'end_p90_m': p90(ends), 'ends_measured': len(ends),
             'far': tot('far'), 'unknown': tot('unknown'), 'unknown_operating': tot('unknown_operating'), 'missing_in_service': tot('missing_in_service'),
             'worklist': len(work), 'worklist_by_rank': {str(k): v for k, v in ranks.items()}, 'ranks': {str(k): v for k, v in RANKS.items()}}
    json.dump(total, open(os.path.join(a.out, 'totals.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    print('TOTAL sites %d  lifts %d  matched %d %s  median %s m  p90 %s m  far %d  unknown %d (operating %d)  missing in service %d' % (
        len(ok), tot('lifts'), tot('matched'), dict(kinds), total['end_median_m'], total['end_p90_m'], tot('far'), tot('unknown'), tot('unknown_operating'),
        tot('missing_in_service')))


if __name__ == '__main__':
    main()
