"""Shared by the grouping tools: the site table built from groups_cache.pkl + sites.pkl."""
import collections, os, pickle, re

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
OUTD = os.path.join(ROOT, 'data-sources', 'openskimap', 'out')


def split_names(n):
    """'Seiser Alm - Alpe di Siusi, Seiser Alm, Alpe di Siusi' -> title + the other spellings."""
    parts = [p.strip() for p in re.split(r',\s+', n or '') if p.strip()]
    return (parts[0], parts[1:]) if parts else ('', [])


def load_sites(keep_feats=False):
    d = pickle.load(open(os.path.join(OUTD, 'groups_cache.pkl'), 'rb'))
    s = pickle.load(open(os.path.join(OUTD, 'sites.pkl'), 'rb'))
    areas, feats, site_of, alliance = d['areas'], d['feats'], s['site_of'], s['alliance']
    S = {}
    akm = collections.Counter()
    for i, f in enumerate(feats):
        st = S.setdefault(site_of[i], {'km': 0.0, 'lifts': 0, 'areas': collections.Counter(), 'pl': collections.Counter(),
                                       'minEl': None, 'maxEl': None, 'sx': 0.0, 'sy': 0.0, 'sw': 0.0, 'feats': [],
                                       'bb': [180.0, 90.0, -180.0, -90.0]})
        st['feats'].append(i)
        if f[0] == 'r':
            if f[8] & 2 and not f[8] & 1:
                st['km'] += f[2]
        else:
            st['lifts'] += 1
        for a in f[1]:
            if a in areas:
                st['areas'][a] += f[2]
                akm[a] += f[2]
        w = f[2] + 0.05
        for p in f[3]:
            st['pl'][p] += w / max(1, len(f[3]))
        mx = sum(q[0] for q in f[4]) / len(f[4])
        my = sum(q[1] for q in f[4]) / len(f[4])
        st['sx'] += mx * w; st['sy'] += my * w; st['sw'] += w
        grow(st['bb'], f[4])
        if f[5] is not None:
            st['minEl'] = f[5] if st['minEl'] is None else min(st['minEl'], f[5])
            st['maxEl'] = f[6] if st['maxEl'] is None else max(st['maxEl'], f[6])
    used = set()
    out = []
    for key, st in S.items():
        tot = sum(f[2] for f in (feats[i] for i in st['feats'])) or 1e-9
        mem, passes = [], []
        for a, k in st['areas'].most_common():
            A = areas[a]
            if A['st'] not in (None, 'operating'):
                continue
            if alliance.get(a) and k < 0.8 * akm[a]:
                if A['n']:
                    passes.append(a)
                continue
            if k >= 0.5 * akm[a]:
                mem.append((a, k))
        if not mem:
            continue
        for a, _ in mem:
            used.add(a)
        named = [(a, k) for a, k in mem if areas[a]['n']]
        # title: the area that covers the site; else the biggest neighbours side by side
        tops = []
        for a, k in named:
            if not tops or all(not _inside(a, b, st, feats) for b in tops):
                tops.append(a)
            if len(tops) >= 3:
                break
        cover = named[0][1] / tot if named else 0
        title_areas = tops[:1] if cover >= 0.7 else tops
        titles, alias = [], []
        for a in title_areas:
            t, al = split_names(areas[a]['n'])
            titles.append(t); alias += al
        for a, _ in named:
            if a in title_areas:
                continue
            t, al = split_names(areas[a]['n'])
            alias += [t] + al
        locs = []
        for a, _ in mem:
            for pl in areas[a]['places']:
                if pl[3] and pl[3] not in locs:
                    locs.append(pl[3])
        pl = st['pl']
        ptot = sum(pl.values()) or 1e-9
        cc = collections.Counter()
        for (c, r), v in pl.items():
            cc[c] += v
        out.append({
            'key': key, 'title': ' – '.join(titles), 'alias': _uniq(alias, titles), 'passes': [split_names(areas[a]['n'])[0] for a in passes],
            'locs': locs[:12], 'areas': [a for a, _ in mem], 'km': round(st['km'], 1), 'lifts': st['lifts'],
            'minEl': st['minEl'], 'maxEl': st['maxEl'], 'lon': st['sx'] / st['sw'], 'lat': st['sy'] / st['sw'],
            'cc': [(c, v / ptot) for c, v in cc.most_common() if c], 'reg': [(c, r, v / ptot) for (c, r), v in pl.most_common() if c],
            'regkm': {(c, r): v for (c, r), v in pl.items() if c},
            'web': next((areas[a]['web'] for a, _ in mem if areas[a]['web']), None),
            'multi': len(title_areas) > 1, 'bb': st['bb'],
        })
        if keep_feats:
            out[-1]['_feats'] = st['feats']
    # operating downhill areas that have no lift or run drawn at all
    stubs = []
    for a, A in areas.items():
        # (an area that has lifts or runs but is no site of its own - a ticket alliance, a duplicate - is no stub)
        if a in used or akm[a] > 0 or A['st'] not in (None, 'operating') or 'downhill' not in A['act'] or not A['pt']:
            continue
        t, al = split_names(A['n'])
        pls = [p for p in A['places'] if p[0]]
        stubs.append({'key': a, 'title': t, 'alias': al, 'passes': [], 'locs': [p[3] for p in pls if p[3]][:3], 'areas': [a],
                      'km': round(A['km'], 1), 'lifts': A['lifts'], 'minEl': A['minEl'], 'maxEl': A['maxEl'],
                      'lon': A['pt'][0], 'lat': A['pt'][1], 'cc': [(pls[0][0], 1.0)] if pls else [],
                      'reg': [(pls[0][0], pls[0][1], 1.0)] if pls else [], 'regkm': {}, 'web': A['web'], 'multi': False, 'stub': True,
                      'bb': [A['pt'][0], A['pt'][1], A['pt'][0], A['pt'][1]]})
    return areas, feats, out, stubs


def grow(bb, pts):
    for x, y in (pts[0], pts[len(pts) // 2], pts[-1]):
        if x < bb[0]: bb[0] = x
        if y < bb[1]: bb[1] = y
        if x > bb[2]: bb[2] = x
        if y > bb[3]: bb[3] = y


def _inside(a, b, st, feats):
    """Is area a (mostly) part of area b within this site?"""
    fa = fb = both = 0.0
    for i in st['feats']:
        f = feats[i]
        ia, ib = a in f[1], b in f[1]
        if ia:
            fa += f[2]
            if ib:
                both += f[2]
    return fa > 0 and both / fa >= 0.5


def _uniq(names, skip):
    out = []
    low = {s.lower() for s in skip}
    for n in names:
        if n and n.lower() not in low:
            low.add(n.lower()); out.append(n)
    return out
