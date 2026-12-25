#!/usr/bin/env python3
"""Generate a site's map document (sitedoc/1), its bind sidecar and its persisted ids map from the baked
planet and the sources the bake used. Never edits the planet; re-run after every re-bake.

Input : app/src/main/assets/planets/<planet>.planet       (header: liftn, runn, places, crowds; line and instance sections)
        data-sources/sitedocs/src/<site>.skimap.json       (tools/sitedoc/extract_skimap.py: OpenSkiMap ids and tags)
        data-sources/osm/<key>.json                        (Overpass dump: zip lines, OSM places)
        tools/reality/<key>.json                           (hand file: lift looks, places, props, crowds)
        app/src/main/assets/packs/<key>_map.csv            (viewer pack: its editIds become aliases)
        data-sources/sitedocs/ids/<site>.ids.json          (ids already given; reused, never recomputed)
Output: app/src/main/assets/sitedoc/<site>.doc.json, <site>.bind.json, data-sources/sitedocs/ids/<site>.ids.json
        (a site in two planets: <site>.<planet>.doc.json / .bind.json for the planet that is not its home, see
        sitedoc_common.file_stem; the ids map is shared)

    python -I -X utf8 tools/sitedoc/make_doc.py 3e67d6a45d39 [--planet at_20k]
"""
import argparse
import csv
import hashlib
import json
import os
import re
import sys
from collections import Counter, defaultdict

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from planet_io import LIFT_KIND, PLACE_KIND, Frame, Planet, hausdorff, point_seg_dist, sha1  # noqa: E402
from sitedoc_common import (OSM_DIR, PACKS, SRC_DIR, IdMap, bind_path, doc_path,  # noqa: E402
                            dumps, joined_hand, key_of, mint_free, override, planet_of, slug, write)

END_TOL_M = 6.0          # sum of both end distances for a baked line to be the drawing of a source feature
SIG_TOL_LINE = 40.0      # ids map: reuse an id by geometry when the ends moved less than this (sum of |de|+|dn|)
SIG_TOL_POINT = 20.0
TEXT_PEN_M = 1.0         # matching score penalty when the feature's ref/name is not the label the bake gave the line
PACK_TOL_M = 30.0        # viewer pack lifts (another OpenSkiMap snapshot) to doc lifts, per end
INST_TOL_M = 15.0        # a hand model to its baked instance row
CHAIN_TOL_M = 30.0       # lift lines with one name: the top of one this near the bottom of the next = one lift (sections)
RUN_GAP_M = 1000.0       # run lines with one label farther apart than this (single linkage) are different runs
ROAD_RE = re.compile(r'^[DNC] ?\d+[A-Za-z]?$')                 # a road ref the bake took as a run label ('D 228')
ROAD_TAIL_RE = re.compile(r',\s*[DNC] ?\d+[A-Za-z]?$')        # '3, D 228'
# French lift type prefixes ('TSD6 de Pertuis', 'TKD1 du Torraz', 'TS Fontaine'): the plain name becomes an alias
TYPE_RE = re.compile(r"^(?:T[SCKPF][A-Z]{0,3}\d*|FUNI|(?i:funiculaire|t[ée]l[ée](?:si[èe]ge|cabine|ski|corde|baby)))\s+"
                     r"(?i:de la |de l'|de l’|du |des |de |d'|d’)?(.+)$")


def hexcol(tint):
    """uint32 tint (bytes r, g, b, a; site_reality.rgba) -> '#rrggbb', None for 0."""
    if not tint:
        return None
    return '#%02x%02x%02x' % (tint & 255, (tint >> 8) & 255, (tint >> 16) & 255)


def grade_of(cls, kind):
    if cls == 0:
        return 'green' if kind == 1 else 'blue'
    return {1: 'red', 2: 'black', 3: 'other', 5: 'link'}.get(cls, 'other')


def ints(m):
    """Metres -> integer points without repeats."""
    out = []
    for e, n in np.round(m).astype(int).tolist():
        if not out or out[-1] != [e, n]:
            out.append([e, n])
    if len(out) == 1:
        out.append(list(out[0]))
    return out


def load_hand(site_id, key):
    """What the bake read by hand (sitedoc_common.joined_hand: tools/reality/<key>.json, its ~pieces, the joined
    spaces, models.json and new_lifts.json), or {}, with the override's 'hand' entries on top. (hand, files)"""
    hand, files = joined_hand(site_id)
    hand.update(override(site_id).get('hand') or {})
    return hand, files


def hand_src(key, q, what, i=None):
    """The source string of a hand list entry: its own file (q['_f']), models.json#<key>[n] for a model."""
    f = q.get('_f') or key + '.json'
    if '_model' in q:
        return 'hand:reality/models.json#%s[%d]' % (f.split('#', 1)[1], q['_model'])
    return 'hand:reality/%s#%s%s' % (f, what, '.' + slug(q['name']) if i is None else '[%d]' % i)


def lift_family(l):
    """Lines of one lift share this: aerial ropeways, drags, carpets, rails (and the line class)."""
    return (l['cls'], {7: 'drag', 8: 'carpet', 11: 'rail', 12: 'rail', 10: 'closed'}.get(l['kind'], 'aerial'))


def load_osm(site_id, key):
    """The Overpass dump data-sources/osm/<key>.json, else the bake's cut data-sources/osm/sites/<site>.pkl in the
    same shape (nodes lat/lon, ways geometry). (elements, path relative to the repo or None)."""
    p = os.path.join(OSM_DIR, key + '.json')
    if os.path.exists(p):
        return json.load(open(p, encoding='utf-8'))['elements'], 'data-sources/osm/%s.json' % key
    p = os.path.join(OSM_DIR, 'sites', site_id + '.pkl')
    if not os.path.exists(p):
        return [], None
    import pickle
    out = []
    for e in pickle.load(open(p, 'rb')):
        if 'id' not in e:
            continue
        if e['type'] == 'node':
            out.append({'type': 'node', 'id': int(e['id']), 'tags': e.get('tags') or {}, 'lat': float(e['lat']), 'lon': float(e['lon'])})
        elif e['type'] == 'way':
            lat, lon = np.atleast_1d(e['lat']), np.atleast_1d(e['lon'])
            out.append({'type': 'way', 'id': int(e['id']), 'tags': e.get('tags') or {},
                        'geometry': [{'lat': float(a), 'lon': float(b)} for a, b in zip(lat, lon)]})
    return out, 'data-sources/osm/sites/%s.pkl' % site_id


def way_ids(src):
    return sorted((int(s.split('/')[1]) for s in src if s.startswith('osm:way/')))


class Gen:
    def __init__(self, site_id, planet_name=None, planet=None):
        self.site_id = site_id
        self.key = key_of(site_id)
        self.planet = planet if planet is not None else Planet(planet_name or planet_of(site_id))
        self.site = self.planet.site(site_id)
        self.F = Frame(self.site, self.planet.R)
        self.hand, hand_files = load_hand(site_id, self.key)
        sk_path = os.path.join(SRC_DIR, site_id + '.skimap.json')
        self.report = defaultdict(list)
        if os.path.exists(sk_path):
            self.skimap = json.load(open(sk_path, encoding='utf-8'))
        else:                # no OpenSkiMap extract: ids then come from the bake's labels and the geometry only
            self.skimap = {'lifts': [], 'runs': []}
            self.report['no OpenSkiMap extract'].append(sk_path)
        self.osm, osm_rel = load_osm(site_id, self.key)
        self.ids = IdMap(site_id, keep_sig=self.planet.name != planet_of(site_id))
        self.src_files = ['planet:%s' % self.planet.name] + \
            (['openskimap:data-sources/sitedocs/src/%s.skimap.json' % site_id] if os.path.exists(sk_path) else []) + \
            (['osm:' + osm_rel] if osm_rel else []) + ['hand:tools/reality/' + f for f in hand_files] + \
            (['hand:tools/reality/models.json'] if any('_model' in q for q in self.hand.get('props') or []) else [])

    # ------------------------------------------------------------------ geometry helpers
    def m_of_ll(self, ll):
        ll = np.asarray(ll, float).reshape(-1, 2)
        e, n = self.F.ll_to_m(ll[:, 0], ll[:, 1])
        return np.stack([e, n], axis=1)

    # ------------------------------------------------------------------ lines -> sources
    def match_lines(self):
        L = self.planet.site_lines(self.site)
        self.lines = L
        for l in L:
            l['m'] = self.F.dir_to_m(l['pts'])
            l['src'] = []
            l['feat'] = None
        cands = []           # (score, rel, feature)
        feats = []
        for kind in ('lifts', 'runs'):
            for f in self.skimap[kind]:
                if f['geom'] == 'LineString':
                    feats.append((kind, f, self.m_of_ll(f['ll'])))
        for e in self.osm:   # zip lines: not in OpenSkiMap, the bake takes them from the Overpass dump
            if e['type'] == 'way' and (e.get('tags') or {}).get('aerialway') == 'zip_line' and e.get('geometry'):
                f = {'id': 'osm:way/%d' % e['id'], 'src': ['osm:way/%d' % e['id']], 'zip': True, 'tags': e['tags']}
                feats.append(('zip', f, self.m_of_ll([[q['lat'], q['lon']] for q in e['geometry']])))
        runn = {q[0]: q[1] for q in self.site['runn']}
        liftn = {q[0]: q for q in self.site['liftn']}
        A = np.array([g[0] for _, _, g in feats]).reshape(-1, 2)
        B = np.array([g[-1] for _, _, g in feats]).reshape(-1, 2)
        for l in L:
            if l['cls'] == 8 or (l['cls'] == 7 and l['kind'] == 13):
                continue
            lift = l['cls'] in (4, 7)
            m = l['m']
            # the label the bake gave the line: breaks ties between duplicate features (a route relation drawn
            # over a numbered piste way has the same ends)
            q = liftn.get(l['rel'])
            texts = {t for t in ((q[1], q[2]) if q else (runn.get(l['rel']),)) if t}
            near = np.nonzero(np.hypot(*(A - m[0]).T) + np.hypot(*(B - m[-1]).T) < END_TOL_M + 0.01)[0]
            for kind, f, g in (feats[j] for j in near):
                if (kind == 'runs') == lift or (kind == 'zip') != (lift and l['kind'] == 9):
                    continue
                d = float(np.hypot(*(g[0] - m[0])) + np.hypot(*(g[-1] - m[-1])))
                if d < END_TOL_M:
                    agree = not texts or bool(texts & {(f.get('ref') or '').strip(), (f.get('name') or '').strip()})
                    cands.append((round(d + 0.1 * hausdorff(m, g) + (0.0 if agree else TEXT_PEN_M), 6), l['rel'], f['id'], f))
        used = set()
        for score, rel, fid, f in sorted(cands, key=lambda q: (q[0], q[1], q[2])):
            l = L[rel]
            if l['feat'] is not None or fid in used:
                continue
            used.add(fid)
            l['feat'] = f
            l['src'] = sorted(set(f.get('src') or []) | ({'skimap:' + fid} if not f.get('zip') else set()))

    # ------------------------------------------------------------------ lifts
    def hand_lifts(self):
        hand = {}
        for k, v in (self.hand.get('lifts') or {}).items():
            hand[str(k).lower()] = (k, v)
        for k, v in (self.hand.get('lifts') or {}).items():
            for part in str(k).split(', '):
                hand.setdefault(part.strip().lower(), (k, v))
        return hand

    def build_lifts(self):
        liftn = {q[0]: q for q in self.site['liftn']}
        hand = self.hand_lifts()
        groups = defaultdict(list)
        zips = []
        for l in self.lines:
            if l['cls'] not in (4, 7) or (l['cls'] == 7 and l['kind'] == 13):
                continue
            q = liftn.get(l['rel'])
            if q:
                _, name, ref, he = q
                groups[('ref', ref.lower(), name) if ref else ('name', name)].append(l)
            elif l['kind'] == 9:
                zips.append(l)
            else:
                groups[('line', l['rel'])].append(l)
        # unnamed zip lines that run on from one another are one ride (sections)
        chains = []
        for l in sorted(zips, key=lambda q: q['rel']):
            for ch in chains:
                if np.hypot(*(ch[-1]['m'][-1] - l['m'][0])) < 30.0:
                    ch.append(l); break
                if np.hypot(*(l['m'][-1] - ch[0]['m'][0])) < 30.0:
                    ch.insert(0, l); break
            else:
                chains.append([l])
        objs = []
        for gk in sorted(groups, key=lambda g: min(l['rel'] for l in groups[g])):
            if gk[0] == 'line' or len(groups[gk]) == 1 or self.ids.gen < 2:
                objs.append(('named', gk, self.order_sections(groups[gk]), 0))
                continue
            # one name, several lifts (no ref, or a ref used twice): each chain of one kind family is a lift
            q = liftn.get(groups[gk][0]['rel'])
            hk = hand.get(q[1].lower()) or hand.get((q[2] or '\0').lower())
            for j, ch in enumerate(self.lift_chains(groups[gk], hk[1] if hk else None)):
                objs.append(('named', gk, self.order_sections(ch), j))
        for ch in chains:
            objs.append(('zip', None, ch, 0))
        reqs = []
        for typ, gk, secs, part in objs:
            first = liftn.get(secs[0]['rel'])
            name, ref, he = (first[1], first[2], first[3]) if first else ('', '', '')
            sfx = ''
            if part:             # (not the main lift of its name: no name/ref key, an id with the village at its bottom)
                lo = min((secs[0]['m'][0], secs[-1]['m'][-1]), key=lambda p: float(np.linalg.norm(self.F.m_to_dir(p[0], p[1])[0])))
                sfx = self.village_near(lo)
                if not sfx or sfx == slug(ref or name):     # (Pré la Joux at Pré la Joux: the kind instead)
                    sfx = LIFT_KIND.get(secs[0]['kind'], 'lift')
                keys = ['name:%s@%s' % ((ref or name).lower(), sfx)]
            else:
                keys = (['ref:' + ref.lower()] if ref else []) + (['name:' + name.lower()] if name else [])
            keys += sorted({s for l in secs for s in l['src'] if s.startswith('osm:')})
            if typ == 'zip':
                mint = (lambda taken: next('lift:zip-%d' % j for j in range(1, 999) if 'lift:zip-%d' % j not in taken))
            else:
                ways = way_ids([s for l in secs for s in l['src']])
                base = 'lift:' + (slug(ref) if ref else slug(name) or ('osm-w%d' % ways[0] if ways else 'line-%d' % secs[0]['rel']))
                if sfx:
                    base += '-' + sfx
                mint = (lambda taken, b=base: mint_free(b, taken))
            sig = [int(round(v)) for v in list(secs[0]['m'][0]) + list(secs[-1]['m'][-1])]
            reqs.append({'kind': 'lift', 'keys': keys, 'sig': sig, 'tol': SIG_TOL_LINE, 'mint': mint, 'secs': secs,
                         'name': name, 'ref': ref, 'he': he, 'typ': typ, 'part': part})
        self.ids.resolve(reqs)
        self.lift_objs = {}
        for r in reqs:
            oid, secs = r['id'], r['secs']
            sreqs = []
            for k, l in enumerate(secs):
                skeys = [s for s in l['src'] if s.startswith('osm:')] or ['rel-geom:%d,%d,%d,%d' % tuple(int(round(v)) for v in list(l['m'][0]) + list(l['m'][-1]))]
                sreqs.append({'kind': 'sec', 'keys': skeys, 'sig': [int(round(v)) for v in list(l['m'][0]) + list(l['m'][-1])],
                              'tol': SIG_TOL_LINE, 'l': l,
                              'mint': (lambda taken, o=oid: next('%s/sec.%d' % (o, j) for j in range(1, 999) if '%s/sec.%d' % (o, j) not in taken))})
            self.ids.resolve(sreqs, scope=oid)
            h = None
            hk = None
            if r['part']:
                pass                                 # (the hand entry is the main lift's)
            elif r['name'] and r['name'].lower() in hand:
                hk, h = hand[r['name'].lower()]
            elif r['ref'] and r['ref'].lower() in hand:
                hk, h = hand[r['ref'].lower()]
            l0 = secs[0]
            base_props = self.lift_props(l0)
            sections = []
            for sr in sreqs:
                l = sr['l']
                sec = {'id': sr['id'], 'line': ints(l['m']), 'pylons': 'baked'}
                if l['src']:
                    sec['src'] = l['src']
                p = self.lift_props(l)
                diff = {k: v for k, v in p.items() if base_props.get(k) != v}
                diff.update({k: None for k in base_props if k not in p})
                if diff:
                    sec['props'] = diff
                sections.append(sec)
            props = dict(base_props)
            prov = {}
            if h:
                if h.get('station'):
                    st = {'model': h['station'][0]}
                    if h['station'][1]:
                        st['colour'] = h['station'][1]
                    props['station'] = st
                    prov['station'] = 'hand'
                if h.get('colour'):
                    prov['colour'] = 'hand'
                if h.get('seats'):
                    prov['seats'] = 'hand'
                if h.get('kind') or 'bubble' in h:
                    prov['lift_kind'] = 'hand'
                if h.get('name'):
                    prov['name'] = 'hand'
            if 'seats' in props and 'seats' not in prov:
                occ = {(l['feat'] or {}).get('occupancy') for l in secs}
                prov['seats'] = 'openskimap.occupancy' if props['seats'] in occ else 'osm.aerialway:occupancy'
            obj = {'kind': 'lift', 'r': 1, 'props': props, 'sections': sections}
            if r['ref']:
                obj['ref'] = r['ref']
            if r['name']:
                obj['name'] = r['name']
            if r['he']:
                obj['he'] = r['he']
            src = sorted({s for l in secs for s in l['src']} | ({'hand:reality/%s.json#lifts.%s' % (self.key, hk)} if hk else set()))
            if src:
                obj['src'] = src
            if prov:
                obj['prov'] = prov
            if r['typ'] == 'zip':
                near = self.nearest_hand_place(np.array(secs[0]['m'][0]), 150.0)
                if near:
                    obj['aliases'] = [near['name']]
                    prov['aliases'] = 'hand place at its start: ' + near['name']
                    obj['prov'] = prov
            self.lift_objs[oid] = (obj, [sr['l']['rel'] for sr in sreqs])
            if hk:
                self.matched_hand_lifts.add(hk)
                self.lift_hand[oid] = hk

    def lift_chains(self, ls, h=None):
        """Lines of one name -> lifts: lines of one family join when the top of one is at the bottom of the other
        (drawn or by height), or when one lies on the other (a passing loop, a station passage). The main lift
        first: the hand entry's kind family, else aerial, else the longest."""
        def ht(p):
            return float(np.linalg.norm(p)) - self.planet.R
        L = sorted(ls, key=lambda l: l['rel'])
        up = [(l['m'][0], l['m'][-1]) if ht(l['pts'][0]) <= ht(l['pts'][-1]) else (l['m'][-1], l['m'][0]) for l in L]
        length = [float(np.hypot(*np.diff(l['m'], axis=0).T).sum()) for l in L]
        par = list(range(len(L)))

        def find(x):
            while par[x] != x:
                par[x] = par[par[x]]; x = par[x]
            return x
        for i in range(len(L)):
            for j in range(i + 1, len(L)):
                if lift_family(L[i]) != lift_family(L[j]):
                    continue
                a, b = L[i]['m'], L[j]['m']
                ok = min(np.hypot(*(a[-1] - b[0])), np.hypot(*(b[-1] - a[0])), np.hypot(*(up[i][1] - up[j][0])), np.hypot(*(up[j][1] - up[i][0]))) < CHAIN_TOL_M
                if not ok:
                    s, g = (a, b) if length[i] <= length[j] else (b, a)
                    ok = float(point_seg_dist(s, g).max()) < 40.0
                if ok:
                    par[find(i)] = find(j)
        comps = defaultdict(list)
        for i in range(len(L)):
            comps[find(i)].append(i)
        want = {'drag': 'drag', 'carpet': 'carpet'}.get((h or {}).get('kind'), 'aerial') if h else None

        def rank(c):
            fam = lift_family(L[c[0]])[1]
            return (fam != want if want else False, fam != 'aerial', -sum(length[i] for i in c), min(L[i]['rel'] for i in c))
        return [[L[i] for i in c] for c in sorted(comps.values(), key=rank)]

    def village_near(self, at, within=8000.0):
        """Slug of the nearest baked village place, None when none is that near."""
        if not hasattr(self, '_villages'):
            vs = [q for q in self.site['places'] if PLACE_KIND.get(q[2]) == 'village']
            self._villages = (vs, self.F.dir_to_m(np.array([q[3:6] for q in vs], float)) if vs else np.zeros((0, 2)))
        vs, m = self._villages
        if not vs:
            return None
        d = np.hypot(*(m - np.asarray(at, float)).T)
        k = int(np.argmin(d))
        return (slug(vs[k][0]) or None) if d[k] < within else None

    def order_sections(self, secs):
        """Sections of one lift in riding order: the chain from the end nobody arrives at, else the lowest start."""
        secs = sorted(secs, key=lambda l: l['rel'])
        if len(secs) == 1:
            return secs
        def h(p):
            return float(np.linalg.norm(p)) - self.planet.R
        starts = [l for l in secs if not any(o is not l and np.hypot(*(o['m'][-1] - l['m'][0])) < 30.0 for o in secs)]
        first = min(starts or secs, key=lambda l: (h(l['pts'][0]), l['rel']))
        out, rest = [first], [l for l in secs if l is not first]
        while rest:
            nxt = [l for l in rest if np.hypot(*(out[-1]['m'][-1] - l['m'][0])) < 30.0]
            l = nxt[0] if nxt else min(rest, key=lambda q: (h(q['pts'][0]), q['rel']))
            out.append(l); rest.remove(l)
        return out

    def lift_props(self, l):
        if l['kind'] == 10:
            p = {'state': 'closed'}             # (LIFT_CLOSED: the bake keeps no other kind for it)
        else:
            p = {'lift_kind': LIFT_KIND.get(l['kind'], 'chair'), 'state': 'open'}
        if l['seats']:
            p['seats'] = l['seats']
        c = hexcol(l['tint'])
        if c:
            p['colour'] = c
        return p

    # ------------------------------------------------------------------ runs and unnamed pieces
    def build_runs(self):
        runn = {q[0]: q[1] for q in self.site['runn']}
        groups = defaultdict(list)
        loose = []
        for l in self.lines:
            if l['cls'] in (4, 7, 8):
                continue
            t = runn.get(l['rel'])
            if t and self.ids.gen < 2:
                groups[t].append((t, t, l))
            elif t:
                c = self.run_text(t, l)
                k = re.sub(r'(^|-)st(?=-|$)', r'\1saint', slug(c)) or c      # (case, accents, 'St.' variants of one name)
                groups[k].append((t, c, l))
            else:
                loose.append(l)
        reqs = []
        for gk in sorted(groups, key=lambda g: min(l['rel'] for _, _, l in groups[g])):
            items = groups[gk]
            for part, comp in enumerate(self.run_parts(items) if self.ids.gen >= 2 else [items]):
                w = Counter()
                for t, c, l in comp:
                    w[c] += float(np.hypot(*np.diff(l['m'], axis=0).T).sum()) + 1e-3
                text = sorted(w.items(), key=lambda q: (-q[1], q[0]))[0][0]
                secs = [l for _, _, l in comp]
                if part:
                    mid = secs[0]['m'][len(secs[0]['m']) // 2]
                    sfx = self.village_near(mid)
                    if not sfx or sfx == slug(text):
                        sfx = str(part + 1)
                    keys = ['runn:%s@%s' % (text.lower(), sfx)]
                else:
                    sfx = ''
                    keys = ['runn:' + text.lower()]
                keys += sorted({s for l in secs for s in l['src'] if s.startswith('osm:')})
                ways = way_ids([s for l in secs for s in l['src']])
                base = 'run:' + (slug(text) or ('osm-w%d' % ways[0] if ways else hashlib.sha1(text.encode()).hexdigest()[:8])) + ('-' + sfx if sfx else '')
                reqs.append({'kind': 'run', 'keys': keys, 'sig': None, 'tol': 0, 'text': text, 'secs': secs,
                             'labels': sorted({t for t, _, _ in comp}), 'mint': (lambda taken, b=base: mint_free(b, taken))})
        self.ids.resolve(reqs)
        self.run_objs = {}
        for r in reqs:
            oid, secs = r['id'], r['secs']
            sreqs = []
            for l in secs:
                skeys = [s for s in l['src'] if s.startswith('osm:')] or ['rel-geom:%d,%d,%d,%d' % tuple(int(round(v)) for v in list(l['m'][0]) + list(l['m'][-1]))]
                sreqs.append({'kind': 'runseg', 'keys': skeys, 'sig': [int(round(v)) for v in list(l['m'][0]) + list(l['m'][-1])],
                              'tol': SIG_TOL_LINE, 'l': l,
                              'mint': (lambda taken, o=oid: next('%s/s%02d' % (o, j) for j in range(1, 9999) if '%s/s%02d' % (o, j) not in taken))})
            self.ids.resolve(sreqs, scope=oid)
            grades = Counter()
            for sr in sreqs:
                l = sr['l']
                grades[grade_of(l['cls'], l['kind'])] += float(np.hypot(*np.diff(l['m'], axis=0).T).sum())
            grade = sorted(grades.items(), key=lambda q: (-q[1], q[0]))[0][0]
            segs = []
            for sr in sorted(sreqs, key=lambda q: q['id']):
                l = sr['l']
                sg = {'id': sr['id'], 'line': ints(l['m'])}
                if l['src']:
                    sg['src'] = l['src']
                g = grade_of(l['cls'], l['kind'])
                if g != grade:
                    sg['grade'] = g
                segs.append(sg)
            refs = {(l['feat'] or {}).get('ref') for l in secs} - {None}
            names = Counter((l['feat'] or {}).get('name') for l in secs if (l['feat'] or {}).get('name'))
            obj = {'kind': 'run', 'r': 1, 'props': {'grade': grade, 'state': 'open'}, 'segs': segs}
            text = r['text']
            if text in refs or not names or text not in names:
                obj['ref'] = text
                nm = sorted(names.items(), key=lambda q: (-q[1], q[0]))[0][0] if names else None
                if nm and nm != text:
                    obj['name'] = nm
            else:
                obj['name'] = text
            al = [t for t in r['labels'] if t not in (obj.get('ref'), obj.get('name'))]
            if al:
                obj['aliases'] = al              # (the other labels the bake gave its lines)
            src = sorted({s for l in secs for s in l['src']})
            if src:
                obj['src'] = src
            obj['prov'] = {'grade': 'bake.line_cls', 'ref' if 'ref' in obj else 'name': 'bake.runn'}
            self.run_objs[oid] = (obj, [self.seg_rel(oid, s['id'], sreqs) for s in segs])
        # pieces without a run number: one object each
        reqs = []
        for l in loose:
            ways = way_ids(l['src'])
            if ways:
                keys = ['osm:way/%d' % w for w in ways]
                base = 'seg:osm-w%d' % ways[0]
                unstable = False
            else:
                e = [int(round(v)) for v in list(l['m'][0]) + list(l['m'][-1])]
                h = hashlib.sha1(('%d,%d,%d,%d' % tuple(e)).encode()).hexdigest()[:8]
                keys = ['geom:' + h]
                base = 'seg:' + h
                unstable = True
            reqs.append({'kind': 'seg', 'keys': keys, 'sig': [int(round(v)) for v in list(l['m'][0]) + list(l['m'][-1])],
                         'tol': SIG_TOL_LINE, 'l': l, 'unstable': unstable, 'mint': (lambda taken, b=base: mint_free(b, taken))})
        self.ids.resolve(reqs)
        self.seg_objs = {}
        for r in reqs:
            l = r['l']
            obj = {'kind': 'seg', 'r': 1, 'props': {'grade': grade_of(l['cls'], l['kind']), 'state': 'open'}, 'line': ints(l['m'])}
            f = l['feat'] or {}
            if f.get('name'):
                obj['name'] = f['name']
            if f.get('ref'):
                obj['ref'] = f['ref']
            if l['src']:
                obj['src'] = l['src']
            if r['unstable']:
                obj['unstable'] = True
            self.seg_objs[r['id']] = (obj, [l['rel']])

    @staticmethod
    def run_text(t, l):
        """The name a run label stands for: a road ref ('D 120', from a route relation over the piste) gives way to
        the piste's own name, a road ref tail ('3, D 228') is dropped."""
        if ROAD_RE.match(t):
            nm = ((l['feat'] or {}).get('name') or '').strip()
            return nm if nm and not ROAD_RE.match(nm) else t
        return ROAD_TAIL_RE.sub('', t).strip() or t

    @staticmethod
    def run_parts(items):
        """Lines of one label -> runs: single linkage on their points, RUN_GAP_M; the longest run first."""
        if len(items) == 1:
            return [items]
        ms = [it[2]['m'] for it in items]
        lo = np.array([m.min(0) for m in ms]); hi = np.array([m.max(0) for m in ms])
        par = list(range(len(items)))

        def find(x):
            while par[x] != x:
                par[x] = par[par[x]]; x = par[x]
            return x
        for i in range(len(items)):
            for j in range(i + 1, len(items)):
                if find(i) == find(j) or (np.maximum(lo[i] - hi[j], lo[j] - hi[i]) > RUN_GAP_M).any():
                    continue
                d = np.hypot(ms[i][:, None, 0] - ms[j][None, :, 0], ms[i][:, None, 1] - ms[j][None, :, 1]).min()
                if d < RUN_GAP_M:
                    par[find(i)] = find(j)
        comps = defaultdict(list)
        for i in range(len(items)):
            comps[find(i)].append(items[i])
        def length(c):
            return sum(float(np.hypot(*np.diff(it[2]['m'], axis=0).T).sum()) for it in c)
        return sorted(comps.values(), key=lambda c: (-length(c), min(it[2]['rel'] for it in c)))

    @staticmethod
    def seg_rel(oid, sid, sreqs):
        return next(sr['l']['rel'] for sr in sreqs if sr['id'] == sid)

    # ------------------------------------------------------------------ places, props, crowds
    def osm_places(self):
        """Named OSM things the bake labels (site_reality.osm_places): (kind, label name, metres, element key)."""
        out = []
        for e in self.osm:
            t = e.get('tags') or {}
            if not t.get('name'):
                continue
            nm = t.get('name:en') or t['name']
            if e['type'] == 'node':
                at = self.m_of_ll([[e['lat'], e['lon']]])[0]
                if t.get('natural') in ('peak', 'saddle'):
                    ele = (t.get('ele') or '').split('.')[0]
                    out.append(('peak', nm, nm + (' ' + ele if ele.isdigit() else ''), at, 'n%d' % e['id']))
                elif t.get('amenity') in ('restaurant', 'cafe', 'bar', 'pub') or t.get('tourism') == 'alpine_hut':
                    out.append(('food', nm, nm, at, 'n%d' % e['id']))
                elif t.get('place') in ('village', 'hamlet', 'town'):
                    out.append(('village', nm, nm, at, 'n%d' % e['id']))
            elif e['type'] == 'way' and (t.get('amenity') in ('restaurant', 'cafe', 'bar', 'pub') or t.get('tourism') == 'alpine_hut') and e.get('geometry'):
                g = self.m_of_ll([[q['lat'], q['lon']] for q in e['geometry']])
                out.append(('food', nm, nm, g.mean(0), 'w%d' % e['id']))
        return out

    def nearest_hand_place(self, at, within):
        best, bd = None, within
        for h in self.hand.get('places') or []:
            if h.get('lat') is None:
                continue
            d = float(np.hypot(*(self.m_of_ll([[h['lat'], h['lon']]])[0] - at)))
            if d < bd:
                best, bd = h, d
        return best

    def build_places(self):
        hp = {h['name']: (i, h) for i, h in enumerate(self.hand.get('places') or []) if h.get('lat') is not None}
        osm = self.osm_places()
        P = self.site['places']
        Pm = [self.F.dir_to_m(np.array([q[3:6]]))[0] for q in P]
        # the labels of hand models (models.json label 1) are baked places of their own; then each hand place goes
        # to the nearest baked place of its name (one to one)
        by_model, by_hand = {}, {}
        for q in self.hand.get('props') or []:
            if q.get('label') and q.get('name') and q.get('lat') is not None:
                at = self.m_of_ll([[q['lat'], q['lon']]])[0]
                c = [k for k in range(len(P)) if P[k][0] == q['name'] and k not in by_model and np.hypot(*(Pm[k] - at)) < 5.0]
                if c:
                    by_model[min(c, key=lambda k: float(np.hypot(*(Pm[k] - at))))] = q
        for nm, (i, h) in hp.items():
            at = self.m_of_ll([[h['lat'], h['lon']]])[0]
            c = [k for k in range(len(P)) if P[k][0] == nm and k not in by_model]
            if c:
                by_hand[min(c, key=lambda k: (float(np.hypot(*(Pm[k] - at))), k))] = (i, h)
        reqs = []
        for idx, q in enumerate(P):
            name, he, kind = q[0], q[1], q[2]
            at = Pm[idx]
            r = {'kind': 'place', 'idx': idx, 'name': name, 'he': he, 'pkind': kind, 'at': at, 'sig': [int(round(at[0])), int(round(at[1]))],
                 'tol': SIG_TOL_POINT}
            if idx in by_model:
                m = by_model[idx]
                base = 'place:' + (slug(m['model']) if name in hp else slug(name))
                r.update(keys=['model:%s@%.6f,%.6f' % (m['model'], m['lat'], m['lon'])], model=m, mint=(lambda taken, b=base: mint_free(b, taken)))
            elif idx in by_hand:
                i, h = by_hand[idx]
                r.update(keys=['hand:' + name.lower()], hand=(i, h), mint=(lambda taken, b='place:' + slug(name): mint_free(b, taken)))
            else:
                c = [o for o in osm if name.startswith(o[1]) and np.hypot(*(o[3] - at)) < 3.0]
                if c:
                    o = min(c, key=lambda o: (float(np.hypot(*(o[3] - at))), o[4]))
                    r.update(keys=['osm:%s/%s' % ({'n': 'node', 'w': 'way'}[o[4][0]], o[4][1:]), 'name:' + name.lower()], osm=o,
                             mint=(lambda taken, b='place:osm-' + o[4]: mint_free(b, taken)))
                else:
                    r.update(keys=['name:' + name.lower()], unstable=True, mint=(lambda taken, b='place:' + slug(name): mint_free(b, taken)))
                    self.report['places without a source'].append(name)
            reqs.append(r)
        self.ids.resolve(reqs)
        self.place_objs = {}
        for r in reqs:
            obj = {'kind': 'place', 'r': 1, 'name': r['name'], 'props': {'place_kind': PLACE_KIND.get(r['pkind'], 'landmark')},
                   'at': [int(round(r['at'][0])), int(round(r['at'][1]))]}
            if r['he']:
                obj['he'] = r['he']
            if 'model' in r:
                obj['src'] = [hand_src(self.key, r['model'], 'props')]
            elif 'hand' in r:
                i, h = r['hand']
                obj['src'] = [hand_src(self.key, h, 'places')]
                if h.get('model'):
                    obj['props']['model'] = h['model']
                    obj['props']['scale_m'] = round(1000.0 * h.get('scale', 0.08), 1)
                    if 'heading' in h:
                        obj['props']['heading'] = h['heading']
            elif 'osm' in r:
                o = r['osm']
                obj['src'] = ['osm:%s/%s' % ({'n': 'node', 'w': 'way'}[o[4][0]], o[4][1:])]
            if r.get('unstable'):
                obj['unstable'] = True
            self.place_objs[r['id']] = (obj, r['idx'])

    def near_label(self, at, within=400.0):
        best, bd = None, within
        for oid in sorted(self.place_objs):
            obj = self.place_objs[oid][0]
            if not oid.startswith('place:') or 'hand' not in ' '.join(obj.get('src', [])):
                continue
            d = float(np.hypot(at[0] - obj['at'][0], at[1] - obj['at'][1]))
            if d < bd:
                best, bd = oid, d
        return best.split(':', 1)[1] if best else None

    def build_props_crowds(self):
        inst = self.planet.instances()
        self.inst_bind = {}

        def assign(wants):
            """wants: [(owner id, model, metres)] -> {owner: row}. Nearest pairs first, one row per owner; the bake
            may nudge a model a few metres off its hand position (INST_TOL_M)."""
            pairs = []
            for oid, model, at in wants:
                rows = inst.get(model)
                if rows is None or not len(rows):
                    continue
                u = self.F.m_to_dir(at[0], at[1])[0]
                d = self.F.ang_m(rows[:, :3], np.repeat(u[None, :], len(rows), 0))
                for k in np.nonzero(d < INST_TOL_M)[0]:
                    pairs.append((round(float(d[k]), 4), oid, model, int(k)))
            out, used = {}, set()
            for d, oid, model, k in sorted(pairs):
                if oid not in out and (model, k) not in used:
                    out[oid] = k; used.add((model, k))
            return out

        # the models of hand places
        wants = []
        for oid in sorted(self.place_objs):
            obj = self.place_objs[oid][0]
            mdl = obj['props'].get('model')
            if mdl:
                h = next(h for h in self.hand['places'] if h['name'] == obj['name'] and h.get('lat') is not None)
                wants.append((oid, mdl, self.m_of_ll([[h['lat'], h['lon']]])[0]))
        got = assign(wants)
        for oid, mdl, _ in wants:
            if oid in got:
                self.inst_bind[oid] = [[mdl, got[oid]]]
            else:
                self.report['place models without a baked row'].append(oid)
        # hand props
        reqs = []
        nth = Counter()
        for q in self.hand.get('props') or []:
            q['_i'] = nth[q.get('_f')]; nth[q.get('_f')] += 1
        for q in self.hand.get('crowds') or []:
            q['_i'] = nth[('c', q.get('_f'))]; nth[('c', q.get('_f'))] += 1
        for i, q in enumerate(self.hand.get('props') or []):
            at = self.m_of_ll([[q['lat'], q['lon']]])[0]
            near = self.near_label(at)
            base = 'prop:' + slug(q['model']) + ('-' + near if near else '')
            reqs.append({'kind': 'prop', 'keys': ['hand-prop:%s@%.6f,%.6f' % (q['model'], q['lat'], q['lon'])], 'sig': [int(round(at[0])), int(round(at[1]))],
                         'tol': SIG_TOL_POINT, 'q': q, 'i': i, 'at': at, 'mint': (lambda taken, b=base: mint_free(b, taken))})
        self.ids.resolve(reqs)
        self.prop_objs = {}
        got = assign([(r['id'], r['q']['model'], r['at']) for r in reqs])
        for r in reqs:
            q = r['q']
            if r['id'] in got:
                # where the bake put it (it may be nudged off the hand position): L1 reproduces L0
                row = inst[q['model']][got[r['id']]]
                r['at'] = self.F.dir_to_m(row[None, :3].astype(float))[0]
            props = {'model': q['model'], 'scale_m': round(1000.0 * q['scale'], 1)}
            if 'heading' in q:
                props['heading'] = q['heading']
            if q.get('colour'):
                props['colour'] = q['colour']
            obj = {'kind': 'prop', 'r': 1, 'props': props, 'at': [int(round(r['at'][0])), int(round(r['at'][1]))],
                   'src': [hand_src(self.key, q, 'props', q['_i'])]}
            if q.get('name'):
                obj['name'] = q['name']
            if r['id'] in got:
                self.inst_bind[r['id']] = [[q['model'], got[r['id']]]]
                moved = float(np.hypot(*(r['at'] - self.m_of_ll([[q['lat'], q['lon']]])[0])))
                if moved > 1.0:
                    obj['prov'] = {'at': 'bake (%.0f m from the hand position)' % moved}
            else:
                self.report['props without a baked row'].append(r['id'])
            self.prop_objs[r['id']] = obj
        # crowds
        baked = [np.array(c[:3]) for c in self.site.get('crowds') or []]
        reqs = []
        for i, q in enumerate(self.hand.get('crowds') or []):
            at = self.m_of_ll([[q['lat'], q['lon']]])[0]
            near = self.near_label(at)
            base = 'crowd:' + (near or 'crowd') + ('-party' if q.get('party') else '')
            reqs.append({'kind': 'crowd', 'keys': ['hand-crowd:%.6f,%.6f' % (q['lat'], q['lon'])], 'sig': [int(round(at[0])), int(round(at[1]))],
                         'tol': SIG_TOL_POINT, 'q': q, 'i': i, 'at': at, 'mint': (lambda taken, b=base: mint_free(b, taken))})
        self.ids.resolve(reqs)
        self.crowd_objs = {}
        self.crowd_bind = {}
        taken = set()
        for r in reqs:
            q = r['q']
            props = {'n': q['n'], 'w_m': round(1000.0 * q['w'], 1), 'd_m': round(1000.0 * q['d'], 1), 'heading': q.get('heading', 0)}
            if q.get('party'):
                props['party'] = True
            obj = {'kind': 'crowd', 'r': 1, 'props': props, 'at': [int(round(r['at'][0])), int(round(r['at'][1]))],
                   'src': [hand_src(self.key, q, 'crowds', q['_i'])]}
            self.crowd_objs[r['id']] = obj
            if baked:
                u = self.F.m_to_dir(r['at'][0], r['at'][1])[0]
                d = [float(self.F.ang_m(b, u)[0]) if k not in taken else 1e9 for k, b in enumerate(baked)]
                k = int(np.argmin(d))
                if d[k] < 3.0:
                    taken.add(k)
                    self.crowd_bind[r['id']] = k
                    continue
            self.report['crowds without a baked crowd'].append(r['id'])
        # baked crowds no hand entry here owns (the bake read them from a hand file this generator does not see):
        # an object from the header itself, [u(3), forward(3), w, d (km), n, party]
        reqs = []
        for k, c in enumerate(self.site.get('crowds') or []):
            if k in taken:
                continue
            u = np.array(c[:3], float)
            at = self.F.dir_to_m(u[None, :])[0]
            ahead = self.F.dir_to_m((u + 0.001 * np.array(c[3:6], float))[None, :])[0]
            heading = int(round(float(np.degrees(np.arctan2(ahead[0] - at[0], ahead[1] - at[1]))))) % 360
            near = self.near_label(at) or self.near_place(at)
            base = 'crowd:' + (near or 'crowd') + ('-party' if len(c) > 9 and c[9] else '')
            sig = [int(round(at[0])), int(round(at[1]))]
            reqs.append({'kind': 'crowd', 'keys': ['baked-crowd:%d,%d' % (10 * round(sig[0] / 10), 10 * round(sig[1] / 10))], 'sig': sig,
                         'tol': SIG_TOL_POINT, 'k': k, 'c': c, 'at': at, 'heading': heading,
                         'mint': (lambda taken_, b=base: mint_free(b, taken_))})
        self.ids.resolve(reqs)
        for r in reqs:
            c = r['c']
            props = {'n': int(c[8]), 'w_m': round(1000.0 * c[6], 1), 'd_m': round(1000.0 * c[7], 1), 'heading': r['heading']}
            if len(c) > 9 and c[9]:
                props['party'] = True
            self.crowd_objs[r['id']] = {'kind': 'crowd', 'r': 1, 'props': props, 'at': r['sig'],
                                        'src': ['planet:%s#crowds[%d]' % (self.planet.name, r['k'])], 'prov': {'all': 'bake (no hand entry)'}}
            self.crowd_bind[r['id']] = r['k']
            self.report['crowds from the bake only'].append(r['id'])

    def near_place(self, at, within=2000.0):
        """Slug of the id of the nearest place of any kind (a crowd without a hand place near it)."""
        best, bd = None, within
        for oid in sorted(self.place_objs):
            obj = self.place_objs[oid][0]
            d = float(np.hypot(at[0] - obj['at'][0], at[1] - obj['at'][1]))
            if d < bd:
                best, bd = oid, d
        return best.split(':', 1)[1] if best else None

    # ------------------------------------------------------------------ aliases
    def build_aliases(self):
        al = {}
        amb = set()

        def put(a, i):
            if a == i:
                return
            if a in al and al[a] != i:
                amb.add(a)
            al[a] = i

        for oid, (obj, _) in sorted(self.lift_objs.items()):
            if obj.get('ref'):
                put('lift:' + obj['ref'], oid)
            if obj.get('name') and slug(obj['name']):
                put('lift:' + slug(obj['name']), oid)
            if self.ids.gen < 2:
                continue
            if obj.get('name') and slug(obj['name']):
                m = TYPE_RE.match(obj['name'])                     # 'TSD6 de Pertuis' -> lift:pertuis
                if m and slug(m.group(1)):
                    put('lift:' + slug(m.group(1)), oid)
                m = re.match(r'^(.*\S)\s+(?:1|I)$', obj['name'])  # 'Vanoise Express 1' -> lift:vanoise-express
                if m and slug(m.group(1)):
                    put('lift:' + slug(m.group(1)), oid)
            for part in (self.lift_hand.get(oid) or '').split(', '):   # the other names of its hand entry
                if slug(part):
                    put('lift:' + slug(part), oid)
        for oid, (obj, _) in sorted(self.run_objs.items()):
            if obj.get('ref'):
                put('run:' + (slug(obj['ref']) if self.ids.gen >= 2 else obj['ref']), oid)
            for a in obj.get('aliases') or []:
                if slug(a):
                    put('run:' + slug(a), oid)
        for oid, (obj, _) in sorted(self.place_objs.items()):
            if oid.startswith('place:osm-'):
                put('place:' + slug(obj['name']), oid)
            m = re.match(r'^(.*\D)\s+\d{3,4}$', obj['name']) if obj['props']['place_kind'] == 'peak' and self.ids.gen >= 2 else None
            if m and slug(m.group(1)):
                put('place:' + slug(m.group(1)), oid)           # 'Grande Rochette 2508' -> place:grande-rochette
        # the viewer pack's editIds ('osm-' + sha1(key)[:20], tools/build_ischgl_edits.py)
        pack = os.path.join(PACKS, self.key + '_map.csv')
        n_pack = Counter()
        if os.path.exists(pack):
            self.src_files.append('pack:app/src/main/assets/packs/%s_map.csv' % self.key)
            rows = [r for r in csv.reader(l for l in open(pack, encoding='utf-8') if l.startswith('M,'))]
            ids = {r[1] for r in rows}
            for oid, (obj, _) in sorted(self.place_objs.items()):
                for s in obj.get('src', []):
                    if s.startswith('osm:'):
                        eid = 'osm-' + hashlib.sha1(s[4:].encode()).hexdigest()[:20]
                        if eid in ids:
                            put(eid, oid); n_pack['poi'] += 1
            for r in rows:
                if r[4] == 'POI' and r[1] not in al:
                    nm = next((v.split('=', 1)[1] for v in r[10].split('~') if v.startswith('n=')), '')
                    at = self.m_of_ll([[float(r[5]), float(r[6])]])[0]
                    for oid, (obj, _) in sorted(self.place_objs.items()):
                        if obj['name'].lower() == nm.lower() and np.hypot(at[0] - obj['at'][0], at[1] - obj['at'][1]) < 60.0:
                            put(r[1], oid); n_pack['poi by name'] += 1
                            break
                elif r[4] == 'LIFT':
                    pts = [tuple(map(float, p.split(','))) for p in r[9].split(';')]
                    a, b = self.m_of_ll([pts[0]])[0], self.m_of_ll([pts[-1]])[0]
                    best, bd = None, 2 * PACK_TOL_M
                    for oid, (obj, _) in sorted(self.lift_objs.items()):
                        for sec in obj['sections']:
                            s0, s1 = np.array(sec['line'][0], float), np.array(sec['line'][-1], float)
                            d = min(np.hypot(*(a - s0)) + np.hypot(*(b - s1)), np.hypot(*(a - s1)) + np.hypot(*(b - s0)))
                            if d < bd:
                                best, bd = oid, d
                    if best:
                        put(r[1], best); n_pack['lift'] += 1
                    else:
                        self.report['pack lifts without a doc lift'].append(r[10])
        ids = set(self.lift_objs) | set(self.run_objs) | set(self.seg_objs) | set(self.place_objs)
        for a in sorted(amb | (set(al) & ids)):          # (a name slug that is another object's id is no alias)
            del al[a]
        kids = {ch['id'] for o, _ in list(self.lift_objs.values()) + list(self.run_objs.values()) for ch in o.get('sections', []) + o.get('segs', [])}
        for a, i in sorted((override(self.site_id).get('aliases') or {}).items()):   # aliases given by hand
            if i in ids or i in kids:
                if a not in ids:
                    al[a] = i
            else:
                self.report['override aliases to unknown ids'].append('%s -> %s' % (a, i))
        self.aliases = al
        self.n_pack = n_pack

    # ------------------------------------------------------------------ output
    def run(self):
        self.matched_hand_lifts = set()
        self.lift_hand = {}
        self.match_lines()
        self.build_lifts()
        self.build_runs()
        self.build_places()
        self.build_props_crowds()
        self.build_aliases()
        objects, lines = {}, {}
        for oid, (obj, rels) in self.lift_objs.items():
            objects[oid] = obj; lines[oid] = rels
        for oid, (obj, rels) in self.run_objs.items():
            objects[oid] = obj; lines[oid] = rels
        for oid, (obj, rels) in self.seg_objs.items():
            objects[oid] = obj; lines[oid] = rels
        places = {}
        for oid, (obj, idx) in self.place_objs.items():
            objects[oid] = obj; places[oid] = idx
        objects.update(self.prop_objs)
        objects.update(self.crowd_objs)
        river = [l['rel'] for l in self.lines if l['cls'] == 8]
        train = [l['rel'] for l in self.lines if l['cls'] == 7 and l['kind'] == 13]
        s = self.site
        doc = {'doc': 'sitedoc/1', 'site': self.site_id, 'key': self.key, 'rev': 1, 'site_aliases': [],
               'title': {'en': s.get('t') or '', 'he': s.get('h') or ''},
               'frame': {'origin_ll': s['ll'], 'unit': 'm', 'proj': 'eqr:111320:111200 (=Planet.place)', 'r_km': s['r']},
               'base': {'planet': self.planet.name, 'src': self.src_files},
               'objects': objects, 'aliases': self.aliases}
        bind = {'bind': 'sitedoc-bind/1', 'site': self.site_id, 'planet': self.planet.name,
                'header_sha1': self.planet.header_sha1, 'file_sha1': self.planet.file_sha1,
                'lines_sha1': sha1(self.planet.line_bytes(s['l0'], s['ln'])),
                'l0': s['l0'], 'ln': s['ln'], 'lines': lines,
                'baked_only': {k: v for k, v in (('river', river), ('train', train)) if v},
                'places': places, 'crowds': self.crowd_bind, 'inst': self.inst_bind, 'inst_method': 'nearest'}
        write(doc_path(self.site_id, self.planet.name), dumps(doc, expand=('objects', 'aliases')))
        write(bind_path(self.site_id, self.planet.name), dumps(bind, expand=('lines', 'places', 'inst', 'crowds')))
        self.ids.save()
        hand_lifts = sorted(set(k for k, _ in self.hand_lifts().values()) - self.matched_hand_lifts)
        print('%s in %s (header %s): %d lines, l0 %d' % (self.site_id, self.planet.name, self.planet.header_sha1[:12], s['ln'], s['l0']))
        print('objects', dict(sorted(Counter(o['kind'] for o in objects.values()).items())), 'aliases', len(self.aliases), 'pack', dict(self.n_pack))
        print('ids minted %d, reused by geometry %d' % (len(self.ids.minted), len(self.ids.reused_geom)))
        if hand_lifts:
            print('hand lifts not in the bake:', ', '.join(hand_lifts))
        for k in sorted(self.report):
            print('%s: %s' % (k, ', '.join(map(str, self.report[k]))))
        return {'key': self.key, 'ln': s['ln'], 'bound': sum(len(v) for v in lines.values()), 'baked_only': len(river) + len(train),
                'objects': dict(sorted(Counter(o['kind'] for o in objects.values()).items())), 'aliases': len(self.aliases),
                'minted': len(self.ids.minted), 'hand_lifts_unmatched': hand_lifts,
                'report': {k: len(v) for k, v in sorted(self.report.items())}, 'src': self.src_files}


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('site')
    ap.add_argument('--planet')
    a = ap.parse_args()
    Gen(a.site, a.planet).run()


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    main()
