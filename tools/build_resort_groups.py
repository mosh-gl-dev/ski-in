"""Pass 3 of the resort grouping: sites -> geographic groups (one universe each).

Input : groups_cache.pkl + sites.pkl (tools/groups_extract.py, tools/groups_sites.py)
        tools/resort_groups.json            the groups (countries / regions)
        tools/resort_groups_overrides.json  hand corrections: rename, merge, split, hebrew names
Output: data-sources/openskimap/out/resort_groups.json   everything, for the app packer and for people
        data-sources/openskimap/out/review/<group>.tsv    one readable list per group

A site belongs to every group that holds at least SHARE of its lifts and runs (a resort across a
border shows in both); its home group is the biggest share.

Run:  python -I tools/groups_extract.py; python -I tools/groups_sites.py; python -I tools/build_resort_groups.py
"""
import collections, gzip, hashlib, json, math, os, sys

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
from groups_lib import load_sites, split_names, grow, OUTD, ROOT   # noqa: E402

SHARE = 0.15
TOOLS = os.path.join(ROOT, 'tools')


def norm(s):
    return ' '.join((s or '').lower().replace('–', '-').split())


def apply_overrides(sites, stubs, areas, feats, ov):
    by_title = collections.defaultdict(list)
    by_id = {}
    for s in sites + stubs:
        by_title[norm(s['title'])].append(s)
        by_id[site_id(s)] = s

    def find(name):
        if name in by_id:
            return by_id[name]
        if len(name) == 12 and all(ch in '0123456789abcdef' for ch in name):
            print('  override: unknown site id', name)
            return None
        c = by_title.get(norm(name)) or []
        if not c:           # an alias / member area name
            c = [s for s in sites + stubs if any(norm(a) == norm(name) for a in s['alias'])]
        if not c:
            print('  override: no site called', repr(name))
            return None
        return max(c, key=lambda s: s['km'])

    aname = {a: split_names(A['n'])[0] for a, A in areas.items()}
    was_split = set()
    for o in ov.get('split', []):
        s = find(o['site'])
        if not s or s.get('stub'):
            continue
        parts = []
        for p in o['parts']:
            ids = {a for a in s['areas'] if any(norm(aname[a]) == norm(q) for q in p['areas'])}
            if not ids:      # the list showed joined names: accept a part of a name
                ids = {a for a in s['areas'] if aname[a] and any(norm(q) in norm(aname[a]) or norm(aname[a]) in norm(q) for q in p['areas'])}
            if not ids:
                print('  split: no areas', p['areas'], 'in', s['title'])
            parts.append((p, ids))
        buckets = [[] for _ in parts]
        for i in s['_feats']:
            f = feats[i]
            best, bk = -1, 0
            for k, (p, ids) in enumerate(parts):
                n = sum(1 for a in f[1] if a in ids)
                if n > best:
                    best, bk = n, k
            buckets[bk].append(i)
        sites.remove(s)
        was_split.add(o['site'])
        for (p, ids), b in zip(parts, buckets):
            if not b:
                continue
            ns = rebuild(b, [a for a in s['areas'] if a in ids] or s['areas'][:1], areas, feats)
            ns['title'] = p.get('title') or ' – '.join(p['areas'][:3])
            ns['alias'] = [aname[a] for a in ns['areas'] if aname[a] and norm(aname[a]) != norm(ns['title'])]
            ns['passes'] = s['passes']
            if p.get('he'):
                ns['he'] = p['he']
            sites.append(ns)
            by_title[norm(ns['title'])].append(ns)
            by_id.setdefault(site_id(ns), ns)      # (the id of the part itself, as the output lists it)
            if o['site'] in by_id and (by_id[o['site']] is s or ns['km'] > by_id[o['site']]['km']):
                by_id[o['site']] = ns          # the old id now means the biggest part
    merged = {}                          # old id -> the space it became a part of
    for o in ov.get('merge', []):
        ss = [x for x in (find(n) for n in o['sites']) if x]
        ss = list({id(x): x for x in ss}.values())
        if len(ss) < 2:
            continue
        old_ids = [k for k, v in by_id.items() if any(v is x for x in ss)]
        idx = [i for x in ss for i in x.get('_feats', [])]
        ar = [a for x in ss for a in x['areas']]
        ns = rebuild(idx, ar, areas, feats) if idx else dict(ss[0])
        ns['title'] = o['title']
        if o.get('space'):
            ns['parts'] = [q for x in ss for q in (x.get('parts') or [part_of(x)])]
        ns['space'] = bool(o.get('space'))    # a space of several resorts: every one of them keeps its names
        al = []
        for x in ss:
            al += [x['title']] + x['alias']
        ns['alias'] = [a for a in dict.fromkeys(al) if a and norm(a) != norm(o['title'])]
        ns['passes'] = list(dict.fromkeys(p for x in ss for p in x['passes']))
        ns['locs'] = list(dict.fromkeys(l for x in ss for l in x['locs']))[:12]
        ns['web'] = next((x['web'] for x in ss if x.get('web')), None)
        if o.get('he'):
            ns['he'] = o['he']
        for x in ss:
            (stubs if x.get('stub') else sites).remove(x)
        sites.append(ns)
        by_title[norm(ns['title'])].append(ns)
        by_id.setdefault(site_id(ns), ns)
        for k in old_ids:
            by_id[k] = ns
            if o.get('space'):
                merged[k] = ns
    for o in ov.get('rename', []):
        if o['site'] in was_split:
            continue                 # the parts were named by the split
        if o['site'] in merged:      # a part of a space: its names stay searchable, the space keeps its own
            ns = merged[o['site']]
            for q in ns.get('parts') or []:
                if q['id'] == o['site']:
                    q['title'], q['he'] = o.get('title') or q['title'], o.get('he') or q['he']
            for a in [o.get('title'), o.get('he')] + o.get('alias', []):
                if a and norm(a) != norm(ns['title']) and a not in ns['alias']:
                    ns['alias'].append(a)
            continue
        s = find(o['site'])
        if not s:
            continue
        if o.get('title') and norm(o['title']) != norm(s['title']):
            old = s['title']
            s['title'] = o['title']
            s['alias'] = [a for a in dict.fromkeys([old] + s['alias']) if a and norm(a) != norm(o['title'])]
            by_title[norm(s['title'])].append(s)
        if o.get('he'):
            s['he'] = o['he']
        for a in o.get('alias', []):
            if a not in s['alias']:
                s['alias'].append(a)
    for o in ov.get('pass_only', []):       # an area name that is a ticket region, never a site title
        for s in sites:
            if norm(o) in [norm(a) for a in s['alias']]:
                s['alias'] = [a for a in s['alias'] if norm(a) != norm(o)]
                s['passes'].append(o)
    # destinations: an anchor site and the sites that go with it (same valley / town / ski pass)
    dests = []
    taken = set()
    for o in ov.get('destinations', []):
        mem = []
        for m in o['members']:
            x = find(m)
            if x and id(x) not in taken and all(x is not y for y in mem):
                mem.append(x)
        if len(mem) < 2:
            continue
        for x in mem:
            taken.add(id(x))
        dests.append({'title': o['title'], 'he': o.get('he'), 'members': mem})
    return dests


def auto_satellites(sites, stubs, dests):
    """A village tow inside the extent of a big site goes with it, without anybody having to say so."""
    of = {}
    for d in dests:
        for x in d['members']:
            of[id(x)] = d
    big = [s for s in sites if s['km'] >= 15]
    n = 0
    for s in list(sites) + list(stubs):
        if id(s) in of or s['km'] >= 3:
            continue
        best = None
        for b in big:
            if b is s:
                continue
            if b['km'] < 8 * max(s['km'], 0.5):
                continue
            m = 0.012                                   # about 1.3 km around the big site's box
            mx = m / max(0.2, math.cos(math.radians(b['lat'])))
            if b['bb'][0] - mx <= s['lon'] <= b['bb'][2] + mx and b['bb'][1] - m <= s['lat'] <= b['bb'][3] + m:
                if best is None or b['km'] < best['km']:
                    best = b                            # the smallest big site that contains it
        if best is None:
            continue
        if s['km'] < 1 and s['lifts'] < 3:
            # a beginners' tow, a snow park, a second record of the same place: just another name of the big site
            if s['title'] and norm(s['title']) != norm(best['title']) and s['title'] not in best['alias']:
                best['alias'].append(s['title'])
            (stubs if s.get('stub') else sites).remove(s)
            n += 1
            continue
        d = of.get(id(best))
        if d is None:
            d = {'title': best['title'], 'he': best.get('he'), 'members': [best], 'auto': True}
            dests.append(d)
            of[id(best)] = d
        d['members'].append(s)
        of[id(s)] = d
        n += 1
    return n


PART_NAMES = {}          # (the Hebrew names of the ski areas inside merged spaces: "part_names" of the overrides)


def part_of(s):
    """A ski area inside a space: what it is called, and where to look to see it (km = how wide it is)."""
    w = (s['bb'][2] - s['bb'][0]) * 111.3 * math.cos(math.radians(s['lat'])); h = (s['bb'][3] - s['bb'][1]) * 111.2
    return {'id': site_id(s), 'title': s['title'], 'he': s.get('he') or PART_NAMES.get(s['title'], ''), 'lat': round(s['lat'], 5), 'lon': round(s['lon'], 5), 'km': round(min(14.0, max(2.5, max(w, h))), 1),
            'runs': s['km'], 'also': [a for a in s['alias'] if a][:8]}


def site_id(s):
    return hashlib.sha1('|'.join(sorted(s['areas'])).encode()).hexdigest()[:12]


def rebuild(idx, area_ids, areas, feats):
    km = 0.0; lifts = 0; pl = collections.Counter(); sx = sy = sw = 0.0; lo = hi = None
    bb = [180.0, 90.0, -180.0, -90.0]
    for i in idx:
        f = feats[i]
        grow(bb, f[4])
        if f[0] == 'r':
            if f[8] & 2 and not f[8] & 1:
                km += f[2]
        else:
            lifts += 1
        w = f[2] + 0.05
        for p in f[3]:
            pl[p] += w / max(1, len(f[3]))
        sx += sum(q[0] for q in f[4]) / len(f[4]) * w; sy += sum(q[1] for q in f[4]) / len(f[4]) * w; sw += w
        if f[5] is not None:
            lo = f[5] if lo is None else min(lo, f[5]); hi = f[6] if hi is None else max(hi, f[6])
    ptot = sum(pl.values()) or 1e-9
    cc = collections.Counter()
    for (c, r), v in pl.items():
        cc[c] += v
    locs = []
    for a in area_ids:
        for p in areas[a]['places']:
            if p[3] and p[3] not in locs:
                locs.append(p[3])
    return {'key': idx[0], 'title': '', 'alias': [], 'passes': [], 'locs': locs[:12], 'areas': list(dict.fromkeys(area_ids)),
            'km': round(km, 1), 'lifts': lifts, 'minEl': lo, 'maxEl': hi, 'lon': sx / sw, 'lat': sy / sw,
            'cc': [(c, v / ptot) for c, v in cc.most_common() if c],
            'reg': [(c, r, v / ptot) for (c, r), v in pl.most_common() if c],
            'web': next((areas[a]['web'] for a in area_ids if areas[a]['web']), None), 'multi': False, '_feats': idx, 'bb': bb}


def main():
    sys.stdout.reconfigure(encoding='utf-8')
    cfg = json.load(open(os.path.join(TOOLS, 'resort_groups.json'), encoding='utf-8'))['groups']
    ovp = os.path.join(TOOLS, 'resort_groups_overrides.json')
    ov = json.load(open(ovp, encoding='utf-8')) if os.path.exists(ovp) else {}
    PART_NAMES.update(ov.get('part_names') or {})
    areas, feats, sites, stubs = load_sites(keep_feats=True)
    dests = apply_overrides(sites, stubs, areas, feats, ov)
    n_auto = auto_satellites(sites, stubs, dests)
    dest_of = {}
    for k, d in enumerate(dests):
        for x in d['members']:
            dest_of[id(x)] = k

    by_reg, by_cc = {}, {}
    for g in cfg:
        for r in g.get('reg', []):
            by_reg[r] = g['id']
        for c in g.get('cc', []):
            by_cc[c] = g['id']

    def groups_of(s):
        sh = collections.Counter()
        for c, r, v in s['reg']:
            g = by_reg.get(r) or by_cc.get(c)
            if g:
                sh[g] += v
        return sh

    out = []
    nogroup = []
    for s in sites + stubs:
        sh = groups_of(s)
        if not sh:
            nogroup.append(s)
            continue
        home = sh.most_common(1)[0][0]
        gs = [home] + [g for g, v in sh.most_common() if g != home and v >= SHARE]
        out.append((s, gs))
    # no country in the data: the group of the nearest placed site
    for s in nogroup:
        best = min(out, key=lambda o: (o[0]['lat'] - s['lat']) ** 2 + ((o[0]['lon'] - s['lon']) * math.cos(math.radians(s['lat']))) ** 2)
        out.append((s, [best[1][0]]))

    recs = []
    for s, gs in out:
        if not s['title']:
            s['title'] = (s['locs'] or [''])[0]
        if not any('a' <= ch.lower() <= 'z' for ch in s['title']):
            lat = next((a for a in s['alias'] if sum(1 for ch in a if 'a' <= ch.lower() <= 'z') >= 3), None)
            if lat:                                   # a name people can read first, the local script stays searchable
                s['alias'] = [s['title']] + [a for a in s['alias'] if a != lat]
                s['title'] = lat
        if not s['title']:
            continue                                  # a nameless tow in a nameless place
        sid = site_id(s)
        s['_id'] = sid
        tier = 0 if s['km'] >= 20 else 1 if s['km'] >= 5 else 2 if s['km'] >= 1 or s['lifts'] >= 2 else 3
        recs.append({'id': sid, 'title': s['title'], 'he': s.get('he'), 'alias': s['alias'], 'passes': s['passes'],
                     'locs': s['locs'], 'groups': gs, 'cc': [c for c, v in s['cc'] if v >= SHARE] or [c for c, v in s['cc'][:1]],
                     'km': s['km'], 'lifts': s['lifts'], 'minEl': s['minEl'], 'maxEl': s['maxEl'],
                     'lat': round(s['lat'], 5), 'lon': round(s['lon'], 5), 'tier': tier, 'areas': s['areas'], 'web': s.get('web'), 'dest': dest_of.get(id(s)), 'space': bool(s.get('space')),
                     **({'parts': sorted(s['parts'], key=lambda q: -q['runs'])} if len(s.get('parts') or []) > 1 else {})})
    # which lifts and runs make each site (for tools/build_planet.py)
    import pickle
    pickle.dump({s['_id']: s['_feats'] for s, gs in out if s.get('_feats') and s.get('_id')},
                open(os.path.join(OUTD, 'site_feats.pkl'), 'wb'), protocol=pickle.HIGHEST_PROTOCOL)
    recs.sort(key=lambda r: (-r['km'], r['title']))
    by_dest = collections.defaultdict(list)
    for r in recs:
        if r['dest'] is not None:
            by_dest[r['dest']].append(r)
    drecs = {}
    for k, mem in by_dest.items():
        if len(mem) < 2:
            mem[0]['dest'] = None
            continue
        d = dests[k]
        anchor = next((r for r in mem if r['id'] == d['members'][0].get('_id')), mem[0])
        gs = list(dict.fromkeys(anchor['groups'] + [g for r in mem for g in r['groups'][:1]]))
        did = 'd' + anchor['id'][:11]
        drecs[k] = {'id': did, 'title': d['title'], 'he': d.get('he') or anchor.get('he'), 'anchor': anchor['id'],
                    'members': [anchor['id']] + [r['id'] for r in mem if r is not anchor],
                    'km': round(sum(r['km'] for r in mem), 1), 'lifts': sum(r['lifts'] for r in mem), 'groups': gs,
                    'auto': bool(d.get('auto'))}
    for r in recs:
        r['dest'] = drecs[r['dest']]['id'] if r['dest'] in drecs else None
    dlist = sorted(drecs.values(), key=lambda d: -d['km'])

    # what a group lists: destinations and the sites that stand alone
    summary = []
    review = '--review' in sys.argv
    os.makedirs(os.path.join(OUTD, 'review'), exist_ok=True)
    for g in cfg:
        mine = [r for r in recs if g['id'] in r['groups']]
        entries = [(d['km'], d['title']) for d in dlist if g['id'] in d['groups']] + \
                  [(r['km'], r['title']) for r in mine if not r['dest']]
        entries.sort(key=lambda e: -e[0])
        summary.append({'id': g['id'], 'he': g['he'], 'en': g['en'], 'sites': len(mine),
                        'entries': len(entries), 'e20': sum(1 for e in entries if e[0] >= 20),
                        'e5': sum(1 for e in entries if 5 <= e[0] < 20), 'e1': sum(1 for e in entries if 1 <= e[0] < 5),
                        'e0': sum(1 for e in entries if e[0] < 1),
                        'dests': sum(1 for d in dlist if g['id'] in d['groups']),
                        'shared': sum(1 for r in mine if len(r['groups']) > 1), 'top': [e[1] for e in entries[:6]]})
        if review:
            with open(os.path.join(OUTD, 'review', g['id'] + '.tsv'), 'w', encoding='utf-8') as fh:
                fh.write('# %s / %s\n# id\tkm\tlifts\tlat\tlon\ttitle\talso-known-as (merged areas)\tpasses\tvillages\tgroups\n' % (g['en'], g['he']))
                for r in mine:
                    if r['km'] < 2:
                        continue
                    fh.write('%s\t%.0f\t%d\t%.3f\t%.3f\t%s\t%s\t%s\t%s\t%s\n' % (
                        r['id'], r['km'], r['lifts'], r['lat'], r['lon'], r['title'], '; '.join(r['alias'][:14]),
                        '; '.join(r['passes']), '; '.join(r['locs'][:5]), ','.join(r['groups'])))
    json.dump({'v': 1, 'source': 'OpenSkiMap.org / OpenStreetMap contributors (ODbL)', 'groups': summary, 'dests': dlist, 'sites': recs},
              open(os.path.join(OUTD, 'resort_groups.json'), 'w', encoding='utf-8'), ensure_ascii=False, separators=(',', ':'))
    # the app asset (read by resorts/SiteCatalog.kt): short keys, nothing the list does not show
    def slim(d):
        return {k: v for k, v in d.items() if v not in (None, '', [], {})}
    asset = {'v': 1, 'groups': [{'id': g['id'], 'he': g['he'], 'en': g['en']} for g in cfg],
             'sites': [slim({'i': r['id'], 't': r['title'], 'h': r['he'], 'a': r['alias'][:60 if r['space'] else 16], 'p': r['passes'], 'l': r['locs'][:6],
                             'g': r['groups'], 'c': r['cc'], 'k': r['km'], 'n': r['lifts'],
                             'lo': None if r['minEl'] is None else int(r['minEl']), 'hi': None if r['maxEl'] is None else int(r['maxEl']),
                             'la': r['lat'], 'ln': r['lon'], 'r': r['areas'], 'd': r['dest']}) for r in recs],
             'dests': [slim({'i': d['id'], 't': d['title'], 'h': d['he'], 'm': d['members'], 'g': d['groups']}) for d in dlist]}
    raw = json.dumps(asset, ensure_ascii=False, separators=(',', ':')).encode('utf-8')
    ap = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'resort_sites.json.gz')
    with open(ap, 'wb') as fh:
        fh.write(gzip.compress(raw, 9, mtime=0))
    print('asset', os.path.getsize(ap), 'bytes')
    print('sites', len(recs), 'destinations', len(dlist), '(%d automatic, %d village tows attached)' % (sum(1 for d in dlist if d['auto']), n_auto),
          '; in two groups:', sum(1 for r in recs if len(r['groups']) > 1))
    print('%-14s %5s %5s | %4s %4s %4s %4s | %s' % ('group', 'sites', 'rows', '20+', '5-20', '1-5', '<1', 'name'))
    for g in summary:
        print('%-14s %5d %5d | %4d %4d %4d %4d | %s' % (g['id'], g['sites'], g['entries'], g['e20'], g['e5'], g['e1'], g['e0'], g['en']))
    print('rows total', sum(g['entries'] for g in summary), ' rows >=5 km', sum(g['e20'] + g['e5'] for g in summary))


if __name__ == '__main__':
    main()
