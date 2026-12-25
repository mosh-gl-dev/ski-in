"""Shared helpers of the sitedoc tools: paths, slugs, the persisted ids map, deterministic JSON."""
import functools
import json
import os
import re
import unicodedata

from planet_io import ROOT

ASSETS = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'sitedoc')
IDS_DIR = os.path.join(ROOT, 'data-sources', 'sitedocs', 'ids')
SRC_DIR = os.path.join(ROOT, 'data-sources', 'sitedocs', 'src')
HAND_DIR = os.path.join(ROOT, 'tools', 'reality')
OSM_DIR = os.path.join(ROOT, 'data-sources', 'osm')
PACKS = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'packs')

# site id -> key of its hand and OSM files (tools/site_reality.py REAL)
SITE_KEY = {'3e67d6a45d39': 'ischgl', 'fd890b34b239': 'gudauri',
            # (tools/site_reality.py KEYS: the Austrian sites studied by hand; France is in tools/reality/keys.json)
            '28e352089780': 'arlberg', '3b68524de56d': 'saalbach', 'f32b955b3989': 'skiwelt', '0cb2176aa11a': 'kitzbuehel', 'db94e2ef9692': 'serfaus',
            'bddd3464182b': 'schladming', 'fb28cceb5d36': 'flachau', 'e75a1419f52c': 'zillertalarena', '7d9ba2b16a52': 'mayrhofen', '755e4f68ef6c': 'montafon',
            'b4f23bdd8dfc': 'soelden', 'bd0f3cf3f37c': 'obertauern', '1f18ea1b3f71': 'gastein', 'b59e914ca9aa': 'nassfeld', 'c2fdcfa3044d': 'gurgl',
            'be634d6ae3ea': 'zell', 'ce55efbb2775': 'stubai', 'c1d4c47673b0': 'hintertux', '583f2dfaf5ac': 'kaprun', '994ed4fe38e6': 'pitztal',
            'e51553fe16e9': 'nordkette', 'cdc1633e4554': 'krippenstein', '8fed9aa07bf5': 'hochzillertal'}
SITE_PLANET = {'3e67d6a45d39': 'at_20k', 'fd890b34b239': 'caucasus_5k'}

OVERRIDES = os.path.join(ROOT, 'data-sources', 'sitedocs', 'overrides')
PLANET_NAMES = ('at_20k', 'fr_22k', 'it_22k', 'caucasus_5k')


def override(site):
    """data-sources/sitedocs/overrides/<site>.json: optional hand settings of the doc generator
    ({"key": hand/OSM key, "planet": name, "hand": {top-level entries that replace those of the hand file}})."""
    p = os.path.join(OVERRIDES, site + '.json')
    return json.load(open(p, encoding='utf-8')) if os.path.exists(p) else {}


def key_of(site):
    """site id -> key of its hand and OSM files: SITE_KEY, the override, tools/reality/keys.json, else the id."""
    if site in SITE_KEY:
        return SITE_KEY[site]
    o = override(site)
    if o.get('key'):
        return o['key']
    kp = os.path.join(HAND_DIR, 'keys.json')
    keys = json.load(open(kp, encoding='utf-8')) if os.path.exists(kp) else {}
    return keys.get(site) or site


def _hand_json(name):
    p = os.path.join(HAND_DIR, name)
    return json.load(open(p, encoding='utf-8')) if os.path.exists(p) else {}


def hand_keys(site):
    """The keys whose hand files make the site (tools/site_reality.keys_of): its key and the spaces joined into it."""
    k = key_of(site)
    return [k] + list(_hand_json('joins.json').get(k, []))


def hand_pieces(key):
    """<key>.json and its <key>~<piece>.json files (not *_houses.json), as tools/site_reality.pieces."""
    rest = sorted(f for f in os.listdir(HAND_DIR) if f.startswith(key + '~') and f.endswith('.json') and not f.endswith('_houses.json'))
    return [f for f in [key + '.json'] + rest if os.path.exists(os.path.join(HAND_DIR, f))]


def joined_hand(site):
    """What the bake reads by hand for a site (tools/site_reality.joined + MODELS + NEW_LIFTS): lists one after
    the other, tables into one (the first file wins). Every list entry that is a dict gets '_f', its file
    (relative to tools/reality, '#<n>' = the n-th entry of models.json[key]). (hand, files read)"""
    out, files = {}, []
    for f in [f for k in hand_keys(site) for f in hand_pieces(k)]:
        d = _hand_json(f)
        files.append(f)
        for k, v in d.items():
            if isinstance(v, list):
                v = [dict(q, _f=f) if isinstance(q, dict) else q for q in v]
            if isinstance(v, list) and isinstance(out.get(k), list):
                out[k] = out[k] + v
            elif isinstance(v, dict) and isinstance(out.get(k), dict):
                out[k] = {**v, **out[k]}
            else:
                out.setdefault(k, v)
    models, new_lifts = _hand_json('models.json'), _hand_json('new_lifts.json')
    for k in hand_keys(site):
        if models.get(k):
            out['props'] = (out.get('props') or []) + [dict(q, _f='models.json#%s' % k, _model=j) for j, q in enumerate(models[k])]
        if new_lifts.get(k):
            out['new_lifts'] = (out.get('new_lifts') or []) + list(new_lifts[k])
    return out, files


@functools.lru_cache(maxsize=None)
def planet_of(site):
    if site in SITE_PLANET:
        return SITE_PLANET[site]
    if override(site).get('planet'):
        return override(site)['planet']
    from planet_io import PLANETS
    for name in PLANET_NAMES:                    # the header only (the files are large)
        p = os.path.join(PLANETS, name + '.planet')
        if not os.path.exists(p):
            continue
        with open(p, 'rb') as fh:
            n = int.from_bytes(fh.read(8)[4:8], 'little')
            if any(q['id'] == site for q in json.loads(fh.read(n))['sites']):
                return name
    raise SystemExit('site %s is in no planet of %s' % (site, ', '.join(PLANET_NAMES)))


ID_RE = re.compile(r'^(lift|run|seg|place|prop|crowd|u):[a-z0-9-]+(/[a-z0-9.-]+)?$')


def file_stem(site, planet=None):
    """A site baked into two planets (Via Lattea, La Rosiere: fr_22k and it_22k) has one doc and bind per planet.
    Its home planet (planet_of: SITE_PLANET, the override, else the first of PLANET_NAMES that has it) keeps
    <site>.doc.json / <site>.bind.json; any other planet gets <site>.<planet>.doc.json / .bind.json. The ids map
    stays one per site, so an object has the same id in both docs. Each bind records its planet."""
    return site if not planet or planet == planet_of(site) else '%s.%s' % (site, planet)


def doc_path(site, planet=None):
    return os.path.join(ASSETS, file_stem(site, planet) + '.doc.json')


def bind_path(site, planet=None):
    return os.path.join(ASSETS, file_stem(site, planet) + '.bind.json')


def ids_path(site):
    return os.path.join(IDS_DIR, site + '.ids.json')


# Russian Cyrillic, BGN/PCGN-like without diacritics (е/ё = ye at the start of a word and after a vowel, й/ъ/ь),
# plus the Ukrainian/Belarusian letters; Georgian, the national romanization of 2002 without the ejective
# apostrophes (an apostrophe would split the slug). Both cases (Georgian Mtavruli too). Other scripts unchanged.
_CYR = dict(zip('абвгджзийклмнопрстуфхцчшщъыьэюяіїєґў',
                'a b v g d zh z i y k l m n o p r s t u f kh ts ch sh shch _ y _ e yu ya i yi ye g u'.split()))
_KA = dict(zip('აბგდევზთიკლმნოპჟრსტუფქღყშჩცძწჭხჯჰ',
               'a b g d e v z t i k l m n o p zh r s t u p k gh q sh ch ts dz ts ch kh j h'.split()))
_CYR_SOFT = set('аеёиоуыэюяіїєйъь')


def translit(s):
    out = []
    prev = ''
    for ch in s:
        lo = ch.lower()
        if lo in ('е', 'ё'):
            out.append('ye' if not prev or prev in _CYR_SOFT or not prev.isalpha() else 'e')
        elif lo in _CYR:
            out.append(_CYR[lo].strip('_'))
        elif lo in _KA:
            out.append(_KA[lo])
        else:
            out.append(ch)
        prev = lo
    return ''.join(out)


def slug(s):
    s = translit(s or '').replace('ß', 'ss').replace('œ', 'oe').replace('Œ', 'oe').replace('æ', 'ae').replace('Æ', 'ae').replace('·', ' ').replace('|', ' ')
    s = ''.join(ch for ch in unicodedata.normalize('NFKD', s) if not unicodedata.combining(ch)).lower()
    s = re.sub(r'[^a-z0-9]+', '-', s).strip('-')
    return re.sub(r'-{2,}', '-', s)


def dumps(obj, expand=()):
    """Deterministic JSON: sorted keys, compact, and one line per entry of the top-level maps named in
    [expand] (so that git diffs stay readable)."""
    def one(v):
        return json.dumps(v, ensure_ascii=False, sort_keys=True, separators=(',', ':'))
    out = ['{']
    keys = sorted(obj)
    for i, k in enumerate(keys):
        v = obj[k]
        tail = ',' if i < len(keys) - 1 else ''
        if k in expand and isinstance(v, dict) and v:
            out.append(one(k) + ':{')
            sub = sorted(v)
            for j, s in enumerate(sub):
                out.append(one(s) + ':' + one(v[s]) + (',' if j < len(sub) - 1 else ''))
            out.append('}' + tail)
        else:
            out.append(one(k) + ':' + one(v) + tail)
    out.append('}')
    return '\n'.join(out) + '\n'


def write(path, text):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    with open(path, 'w', encoding='utf-8', newline='\n') as fh:
        fh.write(text)


class IdMap:
    """The persisted source-key -> id map (data-sources/sitedocs/ids/<site>.ids.json). An id once given to an
    object is never recomputed: a new run first reuses ids by source key (OSM way, ref, hand entry), then by
    geometry (sig: the ends of a line or a point, metres, within a tolerance), and only then mints a new id.
    Ids are never reused for anything else and entries are never removed.
    gen: the generator rules the site's objects were cut with, kept in the file so a published doc never changes
    shape silently. 1 (a file without 'gen', e.g. Ischgl): one lift per name/ref, one run per exact runn label, the
    first alias rules. 2 (every new file): same-name lifts split into chains, runs split by distance and grouped by
    slug, road-ref labels, more aliases (make_doc.py). Raise a site's gen by hand to migrate it."""
    GEN = 2

    def __init__(self, site, keep_sig=False):
        self.site = site
        # keep_sig: a secondary planet (file_stem) bakes the same lines a metre apart, so it keeps the stored
        # sig of an existing entry; else the shared map would flip with whichever planet ran last.
        self.keep_sig = keep_sig
        self.path = ids_path(site)
        self.ids = {}
        self.gen = self.GEN
        if os.path.exists(self.path):
            d = json.load(open(self.path, encoding='utf-8'))
            # (an id that is not well formed was never valid output, e.g. 'run:Аибга' of an early trial run: dropped)
            self.ids = {i: q for i, q in d.get('ids', {}).items() if ID_RE.match(i)}
            self.gen = d.get('gen', 1)
        self.claimed = set()
        self.minted = []
        self.reused_geom = []

    def _by_key(self):
        out = {}
        for i in sorted(self.ids):
            for k in self.ids[i]['keys']:
                out.setdefault(k, []).append(i)
        return out

    def resolve(self, reqs, scope=None):
        """reqs: list of dicts {kind, keys (strongest first), sig, tol, mint: callable(taken) -> id, ...};
        sets req['id']. Requests are handled in phases (keys, geometry, mint) so the order of objects
        does not decide who keeps an id."""
        by_key = self._by_key()

        def in_scope(i):
            return scope is None or i.startswith(scope + '/')

        def sigd(r, q):
            if r.get('sig') is None or q.get('sig') is None or len(q['sig']) != len(r['sig']):
                return 0
            return sum(abs(a - b) for a, b in zip(q['sig'], r['sig']))

        def tie(n, r):                                       # order-free tie-break between requests
            return (tuple(r['keys']), tuple(r.get('sig') or ()), n)

        for r in reqs:
            r['id'] = None
        # 1) source keys. Some keys are shared (a route relation over several piste ways), so a pair scores by
        # its keys that are unique on both sides first, then by the strongest shared key, the number of shared
        # keys and the geometry. Pairs are taken best first, so processing order never decides who keeps an id.
        held = {}
        for k, ids in by_key.items():
            held[k] = [i for i in ids if i not in self.claimed and in_scope(i)]
        asked = {}
        for r in reqs:
            for k in set(r['keys']):
                asked[(k, r['kind'])] = asked.get((k, r['kind']), 0) + 1
        pairs = []
        for n, r in enumerate(reqs):
            cand = sorted({i for k in r['keys'] for i in held.get(k, []) if self.ids[i]['kind'] == r['kind']})
            for i in cand:
                mine = set(self.ids[i]['keys'])
                shared = [k for k in r['keys'] if k in mine]
                uniq = sum(1 for k in shared if asked[(k, r['kind'])] == 1
                           and sum(1 for j in held[k] if self.ids[j]['kind'] == r['kind']) == 1)
                first = r['keys'].index(shared[0])
                pairs.append(((-uniq, first, -len(shared), sigd(r, self.ids[i]), i, tie(n, r)), n, i))
        for _, n, i in sorted(pairs):
            r = reqs[n]
            if r['id'] is None and i not in self.claimed:
                r['id'] = i; self.claimed.add(i)
        # 2) geometry, nearest pairs first
        pairs = []
        for n, r in enumerate(reqs):
            if r['id'] or r.get('sig') is None:
                continue
            for i in sorted(self.ids):
                q = self.ids[i]
                if i in self.claimed or not in_scope(i) or q['kind'] != r['kind'] or q.get('sig') is None or len(q['sig']) != len(r['sig']):
                    continue
                d = sigd(r, q)
                if d < r['tol']:
                    pairs.append(((d, i, tie(n, r)), n, i))
        for _, n, i in sorted(pairs):
            r = reqs[n]
            if r['id'] is None and i not in self.claimed:
                r['id'] = i; self.claimed.add(i); self.reused_geom.append(i)
        for r in reqs:                                       # 3) mint
            if r['id']:
                continue
            taken = set(self.ids) | self.claimed
            r['id'] = r['mint'](taken)
            self.claimed.add(r['id']); self.minted.append(r['id'])
        for r in reqs:
            q = self.ids.setdefault(r['id'], {'kind': r['kind'], 'keys': []})
            q['keys'] = sorted(set(q['keys']) | set(r['keys']))
            if r.get('sig') is not None and not (self.keep_sig and q.get('sig') is not None):
                q['sig'] = list(r['sig'])
            if r.get('unstable'):
                q['unstable'] = True
            else:
                q.pop('unstable', None)
        return reqs

    def save(self):
        d = {'format': 'sitedoc-ids/1', 'site': self.site, 'ids': self.ids}
        if self.gen > 1:
            d['gen'] = self.gen
        write(self.path, dumps(d, expand=('ids',)))


def mint_free(base, taken, fmt='%s-%d'):
    if base not in taken:
        return base
    k = 2
    while fmt % (base, k) in taken:
        k += 1
    return fmt % (base, k)
