"""The real place behind a site of a planet: what OpenStreetMap and hand research know about it.

tools/build_planet.py bakes every site from its lifts and runs alone. For the sites listed in REAL it
asks this module for more: which lift is which (name, kind, seats, bubble, colour), where its pylons
really stand, the houses of the village, the roads, the river, the forest, the huts and peaks.

Input : data-sources/osm/<key>.json     an Overpass dump of the area ("out tags geom")
        tools/reality/<key>.json        what was found by hand, with sources (docs/SOURCES.md)

Everything is in the site's own plane: x east, y north, kilometres from (lon0, lat0) of the site.
"""
import json, math, os, pickle, re, unicodedata, zlib

import numpy as np
from scipy.spatial import cKDTree

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OSM = os.path.join(ROOT, 'data-sources', 'osm')
HAND = os.path.join(ROOT, 'tools', 'reality')

# site id (tools/build_resort_groups.py) -> key of its files. A site that is not here but was cut out of the
# map of its country (tools/fetch_osm.py) is as real, only without what was found by hand
REAL = {'3e67d6a45d39': 'ischgl', 'fd890b34b239': 'gudauri'}
# the sites that have something found by hand: tools/reality/<key>.json, and <key>_houses.json for the houses seen on photos
KEYS = {**REAL, '28e352089780': 'arlberg', '3b68524de56d': 'saalbach', 'f32b955b3989': 'skiwelt', '0cb2176aa11a': 'kitzbuehel', 'db94e2ef9692': 'serfaus',
        'bddd3464182b': 'schladming', 'fb28cceb5d36': 'flachau', 'e75a1419f52c': 'zillertalarena', '7d9ba2b16a52': 'mayrhofen', '755e4f68ef6c': 'montafon',
        'b4f23bdd8dfc': 'soelden', 'bd0f3cf3f37c': 'obertauern', '1f18ea1b3f71': 'gastein', 'b59e914ca9aa': 'nassfeld', 'c2fdcfa3044d': 'gurgl',
        'be634d6ae3ea': 'zell', 'ce55efbb2775': 'stubai', 'c1d4c47673b0': 'hintertux', '583f2dfaf5ac': 'kaprun', '994ed4fe38e6': 'pitztal',
        'e51553fe16e9': 'nordkette', 'cdc1633e4554': 'krippenstein', '8fed9aa07bf5': 'hochzillertal'}


def _json(name):
    p = os.path.join(HAND, name)
    return json.load(open(p, encoding='utf-8')) if os.path.exists(p) else {}


def pieces(key, end='.json'):
    """The files of a space: <key>.json, and <key>~<piece>.json of one that was too big to be studied in one go."""
    rest = sorted(f for f in os.listdir(HAND) if f.startswith(key + '~') and f.endswith(end) and (end != '.json' or not f.endswith('_houses.json')))
    return [f for f in [key + end] + rest if os.path.exists(os.path.join(HAND, f))]


def joined(*keys):
    """What was found by hand of a space, its pieces put together: lists one after the other, tables into one."""
    out = {}
    for f in [f for k in keys for f in pieces(k)]:
        d = _json(f)
        if ('~' in f or len(keys) > 1) and (d.get('walls') or d.get('roofs')):
            # (the colours of one piece are the colours of its own villages, not of the whole space)
            at = [(q['lat'], q['lon']) for q in (d.get('parts') or []) + (d.get('places') or []) if q.get('lat') is not None]
            out.setdefault('looks', []).append({'at': at, 'walls': d.pop('walls', None), 'roofs': d.pop('roofs', None)})
        for k, v in d.items():
            if isinstance(v, list) and isinstance(out.get(k), list):
                out[k] = out[k] + v
            elif isinstance(v, dict) and isinstance(out.get(k), dict):
                out[k] = {**v, **out[k]}
            else:
                out.setdefault(k, v)
    return out


KEYS.update(_json('keys.json'))         # (the spaces of France)
TOWNS = _json('towns.json')
MODELS = _json('models.json')
NEW_LIFTS = _json('new_lifts.json')
JOINS = _json('joins.json')              # (a space studied on its own that became a part of another one)
IGN = os.path.join(ROOT, 'data-sources', 'ign')       # tools/fetch_ign.py: the height of every building of France


def known(site_id, parts=()):
    return site_id in REAL or os.path.exists(os.path.join(OSM, 'sites', site_id + '.pkl')) or KEYS.get(site_id, site_id) in TOWNS or any(known(q['id']) for q in parts)


def keys_of(site_id, parts=()):
    """The names of the files of a site. A space merged after its resorts were studied has the files of all of them."""
    own = [KEYS[site_id]] + JOINS.get(KEYS[site_id], []) if site_id in KEYS else []
    return own or list(dict.fromkeys(KEYS[q['id']] for q in parts if q['id'] in KEYS)) or [site_id]

# kinds of lift, as the app draws them (PlanetRenderer.LIFT_*)
CHAIR, BUBBLE, GONDOLA, BIG, TRAM, DOUBLE, DRAG, CARPET, ZIP, CLOSED, RAIL, TUBE, TRAIN = 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13      # (RAIL: a funicular on the ground, TUBE: one inside the mountain, TRAIN: a railway)
KIND_OF_TYPE = {'chair_lift': CHAIR, 'gondola': GONDOLA, 'mixed_lift': GONDOLA, 'funicular': GONDOLA, 'cable_car': TRAM,
                't-bar': DRAG, 'j-bar': DRAG, 'platter': DRAG, 'drag_lift': DRAG, 'rope_tow': DRAG, 'magic_carpet': CARPET,
                'zip_line': ZIP}
KIND_NAMES = {'chair': CHAIR, 'bubble': BUBBLE, 'gondola': GONDOLA, 'big': BIG, 'tram': TRAM, 'double': DOUBLE, 'drag': DRAG,
              'carpet': CARPET, 'zip': ZIP, 'rail': RAIL, 'tube': TUBE}
# how high above the ground the cable of each kind hangs at a pylon, metres (the planet is a toy: a
# real chair lift hangs at 10 m, but a skier of the planet is 30 m tall)
CABLE_M = {0: 46.0, CHAIR: 40.0, BUBBLE: 40.0, GONDOLA: 48.0, BIG: 58.0, TRAM: 66.0, DOUBLE: 72.0, DRAG: 17.0, CARPET: 3.0, ZIP: 30.0, CLOSED: 40.0}


def kind_of(typ, seats=0, bubble=False):
    k = KIND_OF_TYPE.get(typ, CHAIR)
    if k == CHAIR and bubble:
        k = BUBBLE
    if k == GONDOLA and seats >= 16:
        k = BIG
    if k == TRAM and seats >= 170:
        k = DOUBLE
    return k


def bare(he):
    """The Hebrew name of a lift without the words for its kind: the app draws those."""
    return re.sub(r'^(ה?רכבל|רכבל) ((ה?(כיסאות|כסאות|גונדולות|גונדולה|קרוניות|קרון))( של)? )?|^(מעלית|הפוניקולר|פוניקולר|גרר|מעלית הגרר) (?=\S)', '', he or '').strip()


def rgba(hexs, a=255):
    """'#rrggbb' -> the uint32 the app takes as a tint (bytes r, g, b, a in memory)."""
    if not hexs:
        return 0
    v = int(hexs.lstrip('#'), 16)
    return ((v >> 16) & 255) | (((v >> 8) & 255) << 8) | ((v & 255) << 16) | (a << 24)


def _area_m2(xy):
    x, y = xy[:, 0], xy[:, 1]
    return abs(float(np.dot(x, np.roll(y, -1)) - np.dot(y, np.roll(x, -1)))) * 0.5 * 1e6


def _along(poly, p):
    """Nearest point of the polyline to p: (distance km, arc position km)."""
    a, b = poly[:-1], poly[1:]
    d = b - a
    L = np.maximum(np.einsum('ij,ij->i', d, d), 1e-12)
    t = np.clip(np.einsum('ij,ij->i', p[None, :] - a, d) / L, 0, 1)
    q = a + d * t[:, None]
    dist = np.hypot(q[:, 0] - p[0], q[:, 1] - p[1])
    k = int(np.argmin(dist))
    cum = np.concatenate([[0.0], np.cumsum(np.sqrt(L))])
    return float(dist[k]), float(cum[k] + t[k] * math.sqrt(L[k]))


_RUNS = {}
TOURS = re.compile(r'sella ?ronda|gebirgsj|grande guerra|first world war|giro della|skitour|ski tour|collegamento|the challenge|-runde\b|tauernrunde|berg zu tal|\bCC?W\b', re.I)


def run_name(name):
    """The name of the piste itself: OpenStreetMap lists with it every round tour that passes there, in four languages."""
    return ', '.join(dict.fromkeys(q for q in (q.strip() for q in name.split(',')) if q and not TOURS.search(q)))


def all_runs():
    """The numbers of the pistes of whole countries (tools/fetch_runs.py), by the two ends of a piste."""
    if not _RUNS:
        for f in os.listdir(OSM):
            if f.startswith('runs_') and f.endswith('.json'):
                for a, b, c, d, ref, name in json.load(open(os.path.join(OSM, f), encoding='utf-8')):
                    _RUNS[((a, b), (c, d))] = {'ref': ref, 'name': run_name(name)}
    return _RUNS


class Reality:
    def __init__(self, site):
        parts = getattr(site, 'parts', None) or []
        self.keys = keys_of(site.id, parts)
        self.key = self.keys[0]
        self.site = site
        self.kx = math.cos(math.radians(site.lat0)) * 111.32
        dump = os.path.join(OSM, self.key + '.json')
        cut = os.path.join(OSM, 'sites', site.id + '.pkl')         # (not there before tools/fetch_osm.py ran)
        if os.path.exists(dump):
            self.el = json.load(open(dump, encoding='utf-8'))['elements']
            for e in self.el:
                if e['type'] == 'way':
                    g = e.pop('geometry', None) or []
                    e['lon'] = np.array([q['lon'] for q in g]); e['lat'] = np.array([q['lat'] for q in g])
            if site.group == 'caucasus' and os.path.exists(cut):
                # what lies past the edge of that older map: the valley of the Kazbek
                B = [(float(np.mean(e['lon'])), float(np.mean(e['lat']))) for e in self.el if 'building' in (e.get('tags') or {}) and np.size(e.get('lon', ()))]
                lo, hi = np.min(B, axis=0) - 0.002, np.max(B, axis=0) + 0.002
                self.el += [e for e in pickle.load(open(cut, 'rb')) if not (lo[0] < np.mean(e['lon']) < hi[0] and lo[1] < np.mean(e['lat']) < hi[1])]
        else:
            self.el = pickle.load(open(cut, 'rb')) if os.path.exists(cut) else []
        if not os.path.exists(dump) and (site.group == 'at' or not self.el):
            # a space merged after its parts were cut out of the map: their cuts too (the other side of a border is in them), what two of them hold taken once
            have = {(e['type'], e['id']) for e in self.el if 'id' in e}
            for q in parts:
                f = os.path.join(OSM, 'sites', q['id'] + '.pkl')
                for e in pickle.load(open(f, 'rb')) if os.path.exists(f) else []:
                    if (e['type'], e['id']) not in have:
                        have.add((e['type'], e['id']))
                        self.el.append(e)
        self.hand = joined(*self.keys)
        # models put in their places by whoever made them, away from the files of the research (tools/reality/models.json)
        self.hand['props'] = (self.hand.get('props') or []) + [m for k in self.keys for m in MODELS.get(k, [])]
        self.hand['new_lifts'] = (self.hand.get('new_lifts') or []) + [m for k in self.keys for m in NEW_LIFTS.get(k, [])]
        self.faces = [q for k in self.keys for f in pieces(k, '_houses.json') for q in _json(f)['houses']]     # (the houses whose front was seen on a photo)
        if site.id not in REAL:
            self.hand.setdefault('true_scale', True)
        he = os.path.join(HAND, 'he.json')          # (the Hebrew names of villages, for all the sites)
        if os.path.exists(he):
            self.hand['he'] = {**json.load(open(he, encoding='utf-8')), **(self.hand.get('he') or {})}
        self.name = self.key if site.id in REAL else site.title
        # drawn the way France and Italy are: funiculars and trains on their rails, flowing pistes, houses in the look of their mountains
        self.fine = os.path.exists(os.path.join(IGN, site.id + '.pkl')) or getattr(site, 'group', '') in ('it', 'caucasus')
        self.seed = zlib.crc32(self.key.encode())
        self.paint = []                         # (x, y, colour) of the lift stations whose look is known
        self.halls = []                         # (x, y) of the ends of gondolas that stand inside a building of the map
        self.kept = []                          # (where a lift station has a model: no house of the map there)

    # ------------------------------------------------------------------------------------- basics
    def xy(self, lon, lat):
        return ((lon - self.site.lon0) * self.kx, (lat - self.site.lat0) * 111.2)

    def geom(self, e):
        if 'xy' not in e:
            e['xy'] = np.stack(self.xy(e['lon'], e['lat']), axis=-1).reshape(-1, 2)
        return e['xy']

    def ways(self, pred):
        for e in self.el:
            if e['type'] == 'way' and pred(e.get('tags') or {}):
                g = self.geom(e)
                if len(g) >= 2:
                    yield e, g

    def nodes(self, pred):
        for e in self.el:
            if e['type'] == 'node' and pred(e.get('tags') or {}):
                yield e, np.array(self.xy(e['lon'], e['lat']))

    def places_known(self):
        return [t for k in self.keys for t in TOWNS.get(k, [])]

    def towns(self):
        """The towns and hamlets round the resort that are part of the site: (x, y, radius km)."""
        return [self.xy(t['lon'], t['lat']) + (float(t['km']),) for t in (self.hand.get('towns') or []) + self.places_known()]

    def colours_at(self, x, y):
        """The walls and roofs somebody saw where (x, y) is, when the space was studied in pieces: (walls or None, roofs or None)."""
        L = self.hand.get('looks')
        if not L:
            return self.hand.get('walls'), self.hand.get('roofs')
        if not hasattr(self, '_looks'):
            P = [(self.xy(lo, la), k) for k, q in enumerate(L) for la, lo in q['at']]
            self._looks = cKDTree([p for p, _ in P]), [k for _, k in P]
        d, k = self._looks[0].query([x, y])
        if d > 6:       # (nobody looked here yet: the look of the region)
            return None, None
        q = L[self._looks[1][int(k)]]
        return q['walls'], q['roofs']

    def modelled(self, at):
        """Whether a model put there by hand (tools/reality/models.json) stands at (x, y) for the buildings of the map."""
        return any(q.get('instead') and math.hypot(at[0] - x, at[1] - y) < q['instead'] + 0.04 for q in self.hand['props'] for x, y in [self.xy(q['lon'], q['lat'])])

    def peaks(self):
        """The summits of the map with their height: (x, y, metres, is it one of the famous ones of towns.json)."""
        out = [self.xy(t['lon'], t['lat']) + (float(t['peak']), True) for t in self.places_known() if 'peak' in t]
        for e, p in self.nodes(lambda t: t.get('natural') == 'peak' and t.get('ele')):
            m = re.match(r'\s*(\d{3,4})([.,]\d+)?\s*(m|$)', str(e['tags']['ele']))
            if m:
                out.append((float(p[0]), float(p[1]), float(m.group(1)), False))
        return out

    # -------------------------------------------------------------------------------------- lifts
    def lift_ways(self):
        out = []
        for e, g in self.ways(lambda t: t.get('aerialway') in KIND_OF_TYPE):
            out.append((e['tags'], g))
        return out

    def match_lifts(self, lines):
        """lines: [(xy, typ)] of the site's lifts. Returns one dict per line (or None):
        name, ref, kind, seats, tint, pylons (arc positions, km)."""
        ways = self.lift_ways()
        hand = {str(k).lower(): v for k, v in (self.hand.get('lifts') or {}).items()}
        for k, v in (self.hand.get('lifts') or {}).items():      # (a dossier joins the names a lift has in its languages, the map keeps one of them)
            for part in str(k).split(', '):
                hand.setdefault(part.strip().lower(), v)
        pyl = [p for _, p in self.nodes(lambda t: t.get('aerialway') == 'pylon')]
        rails = [(e['tags'], g) for e, g in self.ways(lambda t: t.get('railway') == 'funicular')] if self.fine else []
        out = []
        for xy, typ in lines:
            best, bd = None, 0.09
            for tags, g in ways:
                d = min(np.hypot(*(g[0] - xy[0])) + np.hypot(*(g[-1] - xy[-1])), np.hypot(*(g[0] - xy[-1])) + np.hypot(*(g[-1] - xy[0])))
                if d < bd:
                    best, bd = tags, d
            t = best or {}
            if rails and typ == 'funicular':
                t = self.rail(xy, rails)
            name, ref = t.get('name') or '', t.get('ref') or ''
            h = hand.get(name.lower()) or hand.get(ref.lower()) or {}
            try:
                seats = int(h.get('seats') or t.get('aerialway:occupancy') or 0)
            except ValueError:
                seats = 0
            bubble = h.get('bubble', t.get('aerialway:bubble') == 'yes')
            kind = KIND_NAMES.get(h.get('kind')) or kind_of(t.get('aerialway') or typ, seats, bool(bubble))
            if self.fine and typ == 'funicular' and kind not in (RAIL, TUBE):
                kind = TUBE if t.get('tunnel') == 'yes' else RAIL
            if h.get('state') == 'closed':             # it still stands, but nothing rides it
                kind = CLOSED
            cum = float(np.hypot(*np.diff(xy, axis=0).T).sum())
            pos = []
            for p in pyl:
                d, s = _along(xy, p)
                if d < 0.035 and 0.03 < s < cum - 0.03:
                    pos.append(s)
            out.append({'name': h.get('name') or name, 'he': bare(h.get('he')) if self.fine else h.get('he') or '', 'ref': ref, 'kind': kind, 'seats': seats,
                        'tint': rgba(h.get('colour')), 'pylons': sorted(pos), 'matched': best is not None,
                        'removed': h.get('state') == 'removed', 'station': h.get('station'), 'mast': rgba(h.get('pylon'))})
        return out

    def rail(self, xy, rails):
        """The tags of the track under a funicular (the map draws it in pieces): its name, and whether most of it is in a tunnel."""
        arc = np.concatenate([[0.0], np.cumsum(np.hypot(*np.diff(xy, axis=0).T))])
        seen = []
        for a in np.linspace(0.0, arc[-1], 21):
            p = np.array([np.interp(a, arc, xy[:, 0]), np.interp(a, arc, xy[:, 1])])
            d, t = min(((_along(g, p)[0], k) for k, (_, g) in enumerate(rails)), default=(9.0, 0))
            if d < 0.05:
                seen.append(rails[t][0])
        if not seen:
            return {}
        name = next((t['name'] for t in seen if t.get('name')), '')
        return {'name': name, 'tunnel': 'yes' if 2 * sum(t.get('tunnel') == 'yes' for t in seen) > len(seen) else 'no'}

    def trains(self):
        """The railways under the open sky (the Montenvers, the Tramway du Mont-Blanc, the line of the valley)."""
        return [g for e, g in self.ways(lambda t: t.get('railway') in ('rail', 'narrow_gauge') and t.get('tunnel') not in ('yes', 'avalanche_protector') and t.get('service') is None)
                if np.hypot(*np.diff(g, axis=0).T).sum() > 0.03]

    def near_building(self, p, km, m2):
        """Is there a building of at least this size (m2) within [km] of the point?"""
        if not hasattr(self, '_big'):
            self._big = np.array([(b[0], b[1], b[2]) for b in self.buildings()])
        b = self._big
        return len(b) > 0 and bool(((np.hypot(b[:, 0] - p[0], b[:, 1] - p[1]) < km) & (b[:, 2] >= m2)).any())

    def station(self, p):
        """What was decided by hand for the end of a lift at p (km): {'model', 'scale', 'colour'}, a model
        of None when that end has no building of its own, or None when nothing was decided."""
        for q in self.hand.get('stations') or []:
            x, y = self.xy(q['lon'], q['lat'])
            if math.hypot(x - p[0], y - p[1]) < q.get('km', 0.012):
                return q
        return None

    def match_runs(self, ends):
        """ends: [((lon, lat), (lon, lat))] of the site's runs. Returns the number (or short name) of each."""
        path = os.path.join(OSM, self.key + '_runs.json')
        by = {}
        if os.path.exists(path):
            for r in json.load(open(path, encoding='utf-8')):
                by[(tuple(r['a']), tuple(r['b']))] = r
        else:
            by = all_runs()
        out = []
        for a, b in ends:
            r = by.get((a, b)) or by.get((b, a)) or {}
            ref, name = (r.get('ref') or '').strip(), (r.get('name') or '').strip()
            # (the pistes of France go by their names, not by numbers)
            txt = ref or (name if len(name) <= (22 if self.fine else 14) else '')
            # (people ski through some villages on the street itself: a street or a road number is no name of a piste)
            if re.search(r'(stra(ß|ss)e|gasse|platz)$|^[BL] ?\d{3}$', txt, re.I):
                txt = ''
            out.append(txt)
        return out

    def recolour(self, lines):
        """The pistes whose colour is another one on the official map ("pistes" of the hand file): [(line, 'green'...)]."""
        want = self.hand.get('pistes') or []
        if not want:
            return []
        def plain(t):
            t = ''.join(ch for ch in unicodedata.normalize('NFD', t.lower()) if ch.isalnum())
            return re.sub(r'^(les?|las?|l|piste)(?=.{4})', '', t)
        by = all_runs(); out = []; hit = set()
        for k, ln in enumerate(lines):
            if ln[0] == 4 or not ln[5]:
                continue
            a, b = ln[5]
            name = (by.get((a, b)) or by.get((b, a)) or {}).get('name') or ''
            names = [plain(q) for q in name.split(',')]
            for j, q in enumerate(want):
                if q.get('lat') is not None:
                    x, y = self.xy(q['lon'], q['lat'])
                    d = float(np.min(np.hypot(ln[2][:, 0] - x, ln[2][:, 1] - y)))
                    if d > (0.25 if name else 0.03):
                        continue
                    if name and plain(q['name']) not in names:
                        continue
                elif not name or plain(q['name']) not in names:
                    continue
                out.append((k, q['colour'])); hit.add(j)
                break
        self.unpainted = [q['name'] for j, q in enumerate(want) if j not in hit]
        return out

    def extra_lifts(self):
        """Lines the OpenSkiMap extract leaves out but the place is known for (zip lines)."""
        out = []
        for e, g in self.ways(lambda t: t.get('aerialway') == 'zip_line'):
            out.append({'name': e['tags'].get('name') or '', 'xy': g, 'kind': ZIP})
        return out

    def _along_ab(self, q):
        """Where the supports of a lift found by hand stand, in km from its first end."""
        a, b = np.array(self.xy(q['a'][1], q['a'][0])), np.array(self.xy(q['b'][1], q['b'][0]))
        L = float(np.hypot(*(b - a)))
        return sorted(float(np.clip((np.array(self.xy(p[1], p[0])) - a) @ (b - a) / L, 0.01, L - 0.01)) for p in q.get('pylons') or [])

    def new_lifts(self):
        """Lifts found by hand that the map does not have yet: (what match_lifts would say of it, its line)."""
        out = []
        for q in self.hand.get('new_lifts') or []:
            kind = KIND_NAMES[q['kind']]
            if q.get('state') == 'closed':
                kind = CLOSED
            out.append(({'name': q['name'], 'he': bare(q.get('he')), 'ref': '', 'kind': kind, 'seats': q.get('seats') or 0, 'tint': rgba(q.get('colour')),
                         'pylons': self._along_ab(q), 'matched': False, 'removed': False, 'station': q.get('station')},
                        np.array([self.xy(q['a'][1], q['a'][0]), self.xy(q['b'][1], q['b'][0])], float)))
        return out

    # ---------------------------------------------------------------------------------- buildings
    def measured(self, ways):
        """The buildings of the map with what the IGN measured of them (tools/fetch_ign.py) among their tags:
        'ign:h' the height of the walls in m, 'ign:rise' of the roof, 'ign:wall' and 'ign:roof' their material;
        and the buildings the map does not have."""
        path = os.path.join(IGN, self.site.id + '.pkl')
        if not os.path.exists(path):
            return ways
        import shapely
        B = pickle.load(open(path, 'rb'))
        G = [np.stack(self.xy(q[0], q[1]), axis=1) for q in B]
        polys = np.array([shapely.Polygon(g) if len(g) > 3 else shapely.Point(0, 0).buffer(0) for g in G], object)
        bad = ~shapely.is_valid(polys); polys[bad] = shapely.buffer(polys[bad], 0)
        tree = shapely.STRtree(polys)
        mine = []
        for e, g in ways:
            q = shapely.Polygon(g) if len(g) > 3 else None
            mine.append(q if q is None or q.is_valid else q.buffer(0))
        taken = np.zeros(len(B), bool)
        out = []
        for (e, g), q in zip(ways, mine):
            if q is None or q.is_empty:
                out.append((e, g)); continue
            hit = tree.query(q, predicate='intersects')
            if len(hit):
                a = shapely.area(shapely.intersection(polys[hit], q))
                taken[hit[a > 0.25 * shapely.area(polys[hit])]] = True
                k = int(hit[np.argmax(a)])
                if a.max() > 0.2 * q.area:
                    e['tags'] = {**e['tags'], **self._ign_tags(B[k])}
            out.append((e, g))
        n = 0
        for k, q in enumerate(B):
            if not taken[k] and len(G[k]) > 3 and not polys[k].is_empty:
                out.append(({'type': 'way', 'tags': {'building': 'shed' if q[9] else 'yes', **self._ign_tags(q)}}, G[k])); n += 1
        self.n_ign = (sum(1 for e, _ in out if 'ign:h' in e['tags']), n)
        return out

    @staticmethod
    def _ign_tags(q):
        t = {}
        if q[2] > 1.5:
            t['ign:h'] = q[2]
            if q[3] is not None and q[3] >= 0:
                t['ign:rise'] = q[3]
        if q[5]:
            t['ign:wall'] = {'1': 'stone', '2': 'stone', '3': 'concrete', '4': 'brick', '5': 'render', '6': 'wood'}.get(q[5][0], '')
        if q[6]:
            t['ign:roof'] = {'1': 'tile', '2': 'slate', '3': 'zinc', '4': 'concrete'}.get(q[6][0], '')
        if q[7] in ('Eglise', 'Chapelle') :
            t['amenity'] = 'place_of_worship'
        return t

    def buildings(self):
        """Every building as (x, y, area m2, heading rad, kind, name, levels)."""
        if hasattr(self, '_b'):
            return self._b
        lists = []
        for kd, pred in (('hotel', lambda t: t.get('tourism') in ('hotel', 'guest_house', 'apartment', 'hostel', 'chalet')),
                         ('food', lambda t: t.get('amenity') in ('restaurant', 'cafe', 'bar', 'pub', 'fast_food', 'nightclub')), ('shop', lambda t: 'shop' in t)):
            got = [(p, e['tags']) for e, p in self.nodes(pred)]
            if got:
                lists.append((kd, cKDTree(np.array([p for p, _ in got])), [t for _, t in got]))
        out = []
        self.outlines = []                      # (the same order: the corners of each, km)
        self.btags = []
        instead = [self.xy(q['lon'], q['lat']) + (q['instead'],) for q in self.hand['props'] if q.get('instead')]   # (a model stands there for the house of the map)
        for e, g in self.measured(list(self.ways(lambda t: 'building' in t))):
            t = e['tags']
            if len(g) < 4:
                continue
            c = g[:-1].mean(0)
            area = _area_m2(g[:-1])
            if area < 25 or any(math.hypot(c[0] - x, c[1] - y) < r for x, y, r in instead):
                continue
            # the long side of the house decides which way it looks
            d = np.diff(g, axis=0)
            L = np.hypot(d[:, 0], d[:, 1])
            ang = np.arctan2(d[:, 0], d[:, 1]) % math.pi
            hist = np.zeros(36)
            np.add.at(hist, (ang / math.pi * 36).astype(int) % 36, L)
            heading = (int(np.argmax(hist)) + 0.5) / 36 * math.pi
            ext = float(np.hypot(*(g.max(0) - g.min(0)))) * 1000.0
            b = t.get('building')
            name = t.get('name') or ''
            kind = 'house'
            if t.get('amenity') == 'place_of_worship' or b in ('church', 'chapel', 'cathedral', 'monastery'):
                kind = 'church' if area > 110 else 'chapel'
            elif t.get('aerialway') == 'station' or b in ('aerialway_station',):
                kind = 'station'
            elif t.get('tourism') in ('hotel', 'guest_house', 'apartment', 'hostel') or b == 'hotel':
                kind = 'hotel'
            elif b in ('garage', 'garages', 'shed', 'roof', 'hut', 'carport', 'transformer_tower', 'service') and area < 120:
                kind = 'shed'
            elif t.get('amenity') in ('restaurant', 'cafe', 'bar', 'pub') or t.get('tourism') == 'alpine_hut':
                kind = 'food'
            elif 'shop' in t:
                kind = 'shop'
            if kind == 'house':
                r = max(0.012, ext / 2000.0)
                for kd, tree, tags in lists:
                    d, j = tree.query(c)
                    if d < r:
                        kind = kd
                        name = name or tags[j].get('name') or ''
                        break
            try:
                levels = int(float(t.get('building:levels') or 0))
            except ValueError:
                levels = 0
            out.append((float(c[0]), float(c[1]), area, heading, kind, name, levels))
            self.outlines.append(g); self.btags.append(t)
        self._b = out
        return out

    # -------------------------------------------------------------------------------------- roads
    def roads(self, classes=('trunk', 'primary', 'secondary', 'tertiary')):
        """Main roads as polylines; tunnels are left out (the road goes into the mountain). Ways
        that follow each other are joined, so that traffic has somewhere to go."""
        extra = set(self.hand.get('streets') or [])
        segs = []
        for e, g in self.ways(lambda t: (t.get('highway') in classes or (t.get('name') in extra and 'highway' in t))
                              and t.get('tunnel') not in ('yes', 'building_passage', 'avalanche_protector') and t.get('covered') != 'yes'):
            segs.append((g, e['tags'].get('highway'), e['tags'].get('name') or e['tags'].get('ref') or ''))
        # join end to end
        joined = True
        while joined:
            joined = False
            for i in range(len(segs)):
                for j in range(len(segs)):
                    if i == j or segs[i] is None or segs[j] is None or segs[i][1] != segs[j][1]:
                        continue
                    a, b = segs[i][0], segs[j][0]
                    if np.hypot(*(a[-1] - b[0])) < 0.004:
                        segs[i] = (np.concatenate([a, b[1:]]), segs[i][1], segs[i][2] or segs[j][2]); segs[j] = None; joined = True
                    elif np.hypot(*(a[-1] - b[-1])) < 0.004:
                        segs[i] = (np.concatenate([a, b[::-1][1:]]), segs[i][1], segs[i][2] or segs[j][2]); segs[j] = None; joined = True
                    elif np.hypot(*(a[0] - b[0])) < 0.004:
                        segs[i] = (np.concatenate([b[::-1], a[1:]]), segs[i][1], segs[i][2] or segs[j][2]); segs[j] = None; joined = True
            segs = [s for s in segs if s is not None]
        return segs

    def streets(self):
        """Every street and alley of the villages, with the share of a planet road's width it has here."""
        W = {'trunk': 0.2, 'primary': 0.2, 'secondary': 0.17, 'tertiary': 0.14, 'unclassified': 0.11, 'residential': 0.11,
             'living_street': 0.12, 'pedestrian': 0.12, 'service': 0.08}
        out = []
        for e, g in self.ways(lambda t: t.get('highway') in W and t.get('tunnel') not in ('yes', 'building_passage', 'avalanche_protector') and t.get('covered') != 'yes'):
            if np.hypot(*np.diff(g, axis=0).T).sum() > 0.025:
                out.append((g, W[e['tags']['highway']], e['tags'].get('name') or ''))
        return out

    def rivers(self):
        """[(line, name, 0 a river / 1 a stream)]: the rivers, and the streams somebody gave a name to."""
        out = []
        names = set(self.hand.get('streams') or [])
        for e, g in self.ways(lambda t: t.get('waterway') == 'river' or (t.get('waterway') == 'stream' and t.get('name') and (not names or t['name'] in names))):
            if e['tags'].get('tunnel') in ('yes', 'culvert'):
                continue
            out.append((g, e['tags'].get('name') or '', 0 if e['tags']['waterway'] == 'river' else 1))
        return out

    # ------------------------------------------------------------------------------------- forest
    def forest_mask(self, x0, y0, nx, ny, cell):
        """Raster (ny, nx) of the site: 1 where the real mountain is wooded."""
        from PIL import Image, ImageDraw
        k = 2                                   # drawn twice as fine, then averaged
        img = Image.new('L', (nx * k, ny * k), 0)
        dr = ImageDraw.Draw(img)
        n = 0
        for e, g in self.ways(lambda t: t.get('landuse') == 'forest' or t.get('natural') == 'wood'):
            if len(g) < 4 or np.hypot(*(g[0] - g[-1])) > 0.02:
                continue
            dr.polygon([((px - x0) / cell * k, (py - y0) / cell * k) for px, py in g], fill=255)
            n += 1
        a = np.asarray(img, dtype=np.float64).reshape(ny, k, nx, k).mean((1, 3)) / 255.0
        return a, n

    # ------------------------------------------------------------------------------------- places
    def osm_places(self):
        """Named things worth a label or a model: (kind, name, x, y, tags)."""
        out = []
        for e, p in self.nodes(lambda t: t.get('natural') in ('peak', 'saddle') and t.get('name')):
            out.append((e['tags']['natural'], e['tags'].get('name:en') or e['tags']['name'], float(p[0]), float(p[1]), e['tags']))
        for e, p in self.nodes(lambda t: (t.get('amenity') in ('restaurant', 'cafe', 'bar', 'pub') or t.get('tourism') == 'alpine_hut') and t.get('name')):
            out.append(('food', e['tags'].get('name:en') or e['tags']['name'], float(p[0]), float(p[1]), e['tags']))
        for e, g in self.ways(lambda t: (t.get('amenity') in ('restaurant', 'cafe', 'bar', 'pub') or t.get('tourism') == 'alpine_hut') and t.get('name')):
            c = g.mean(0)
            out.append(('food', e['tags'].get('name:en') or e['tags']['name'], float(c[0]), float(c[1]), e['tags']))
        for e, p in self.nodes(lambda t: t.get('place') in ('village', 'hamlet', 'town') and t.get('name')):
            out.append(('village', e['tags'].get('name:en') or e['tags']['name'], float(p[0]), float(p[1]), e['tags']))
        return out

    def points(self, pred):
        """Positions of nodes, and of the middles of ways, that match."""
        out = [p for _, p in self.nodes(pred)]
        out += [g.mean(0) for _, g in self.ways(pred)]
        return np.array(out).reshape(-1, 2)

    def lines(self, pred):
        return [g for _, g in self.ways(pred)]
