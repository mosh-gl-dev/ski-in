#!/usr/bin/env python3
"""Strict check of a site's map document and bind against the current baked planet.

- the bind's header sha1 matches the planet file (else: re-baked, re-run make_doc);
- every line of the site range is bound exactly once or listed baked_only; every baked place and crowd is bound;
- the doc reproduces the bake: geometry within 5 m of line_pts (both ways), lift kind/seats/colour and run grade
  equal to the line sections, places/props/crowds within 5 m of their baked positions;
- ids unique and well formed; every id is in the ids map; aliases point at existing ids;
- the frame equals Planet.place (hand lat/lon -> baked place directions);
- lists hand entries that did not match, prints counts and sizes. Exit 1 on failure, 2 when the planet was re-baked.

    python -I -X utf8 tools/sitedoc/check_doc.py 3e67d6a45d39 [--planet it_22k]   (default: the site's home planet)
"""
import gzip
import json
import os
import sys
from collections import Counter

import numpy as np

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
from planet_io import CLS_NAME, LIFT_KIND, PLACE_KIND, Frame, Planet, point_seg_dist, sha1  # noqa: E402
from sitedoc_common import ID_RE, bind_path, doc_path, ids_path, key_of  # noqa: E402
from make_doc import grade_of, hexcol, load_hand  # noqa: E402

TOL_M = 5.0
LAST = {}            # the figures of the last main() run (tools/sitedoc/make_all.py)


def main(site_id, planet=None, planet_name=None):
    fails, warns = [], []
    LAST.clear()
    LAST.update(site=site_id, fails=fails, warns=warns)

    def fail(msg):
        fails.append(msg)

    pn = planet_name or (planet.name if planet is not None else None)
    dp, bp = doc_path(site_id, pn), bind_path(site_id, pn)
    doc = json.load(open(dp, encoding='utf-8'))
    bind = json.load(open(bp, encoding='utf-8'))
    if pn and bind['planet'] != pn:
        fail('the bind %s is for planet %s, not %s' % (os.path.basename(bp), bind['planet'], pn))
    idmap = json.load(open(ids_path(site_id), encoding='utf-8'))['ids']
    if planet is None or planet.name != bind['planet']:
        planet = Planet(bind['planet'])
    if planet.header_sha1 != bind['header_sha1']:
        print('FAIL: planet re-baked, re-run make_doc (%s header %s, bind has %s)' % (planet.name, planet.header_sha1[:12], bind['header_sha1'][:12]))
        return 2
    if planet.file_sha1 != bind['file_sha1']:
        warns.append('planet file sha1 differs from the bind (header equal): the ground or another section changed')
    site = planet.site(site_id)
    l0, ln = site['l0'], site['ln']
    if (l0, ln) != (bind['l0'], bind['ln']):
        fail('l0/ln %d/%d in the planet, %d/%d in the bind' % (l0, ln, bind['l0'], bind['ln']))
    if sha1(planet.line_bytes(l0, ln)) != bind['lines_sha1']:
        fail('the baked lines of the site changed since make_doc (lines_sha1)')
    F = Frame(site, planet.R)
    lines = planet.site_lines(site)
    objs = doc['objects']

    # ---- ids
    all_ids = set(objs)
    for oid, o in objs.items():
        for ch in o.get('sections', []) + o.get('segs', []):
            if ch['id'] in all_ids:
                fail('duplicate id %s' % ch['id'])
            if not ch['id'].startswith(oid + '/'):
                fail('child %s outside its parent %s' % (ch['id'], oid))
            all_ids.add(ch['id'])
    for i in sorted(all_ids):
        if not ID_RE.match(i):
            fail('bad id %r' % i)
        if i not in idmap:
            fail('id %s is not in the ids map' % i)
    for a, i in doc['aliases'].items():
        if i not in all_ids:
            fail('alias %s -> unknown id %s' % (a, i))
        if a in all_ids:
            fail('alias %s shadows an id' % a)

    # ---- line coverage
    seen = Counter()
    for oid, rels in bind['lines'].items():
        if oid not in objs:
            fail('bind line owner %s not in the doc' % oid)
        for r in rels:
            seen[r] += 1
    for kind, rels in bind['baked_only'].items():
        for r in rels:
            seen[r] += 1
            # only rivers and rails stay baked-only (not in the doc v1); anything else must be a doc object
            want = {'river': (8, None), 'train': (7, 13)}.get(kind)
            if want is None:
                fail('baked_only kind %r is not allowed (line %d)' % (kind, r))
            elif 0 <= r < ln and (lines[r]['cls'] != want[0] or (want[1] is not None and lines[r]['kind'] != want[1])):
                fail('baked_only %s line %d has cls %d kind %d' % (kind, r, lines[r]['cls'], lines[r]['kind']))
    for r in range(ln):
        if seen[r] != 1:
            fail('line %d bound %d times' % (r, seen[r]))
    for r in seen:
        if not 0 <= r < ln:
            fail('bound line %d outside the site range' % r)

    # ---- geometry and props per line
    worst = 0.0
    for oid, rels in sorted(bind['lines'].items()):
        o = objs.get(oid)
        if o is None:
            continue
        kids = o.get('sections') or o.get('segs') or [{'id': oid, 'line': o.get('line')}]
        if len(kids) != len(rels):
            fail('%s: %d children, %d bound lines' % (oid, len(kids), len(rels)))
            continue
        for ch, r in zip(kids, rels):
            if not 0 <= r < ln:
                continue
            l = lines[r]
            baked = F.dir_to_m(l['pts'])
            mine = np.array(ch['line'], float)
            # re-project the doc line as the phone would, back to the baked metric
            back = F.dir_to_m(F.m_to_dir(mine[:, 0], mine[:, 1]))
            d = max(float(point_seg_dist(baked, back).max()), float(point_seg_dist(back, baked).max()))
            worst = max(worst, d)
            if d > TOL_M:
                fail('%s (line %d): %.1f m from the baked line' % (ch['id'], r, d))
            ends = F.ang_m(F.m_to_dir(mine[[0, -1], 0], mine[[0, -1], 1]), l['pts'][[0, -1]])
            if ends.max() > TOL_M:
                fail('%s: ends %.1f m from the baked ends' % (ch['id'], ends.max()))
            if o['kind'] == 'lift':
                p = dict(o['props']); p.update({k: v for k, v in (ch.get('props') or {}).items()})
                if l['cls'] not in (4, 7):
                    fail('%s bound to a non-lift line %d' % (ch['id'], r))
                want_kind = 'closed' if l['kind'] == 10 else LIFT_KIND.get(l['kind'])
                got_kind = 'closed' if p.get('state') == 'closed' else p.get('lift_kind')
                if want_kind != got_kind or (p.get('seats') or 0) != l['seats'] or p.get('colour') != hexcol(l['tint']):
                    fail('%s: props %s differ from line %d (kind %s seats %d tint %s)' % (ch['id'], p, r, want_kind, l['seats'], hexcol(l['tint'])))
            else:
                if l['cls'] in (4, 7, 8):
                    fail('%s bound to line %d of class %d' % (ch['id'], r, l['cls']))
                g = ch.get('grade') or o['props']['grade']
                if g != grade_of(l['cls'], l['kind']):
                    fail('%s: grade %s, line %d is %s' % (ch['id'], g, r, grade_of(l['cls'], l['kind'])))
    # every liftn / runn entry belongs to an object with that ref or name
    owner = {r: oid for oid, rels in bind['lines'].items() for r in rels}
    for q in site['liftn']:
        o = objs.get(owner.get(q[0]), {})
        if o.get('kind') != 'lift' or (q[2] and o.get('ref') != q[2]) or (q[1] and o.get('name') != q[1]):
            fail('liftn %s does not match its object %s' % (q, owner.get(q[0])))
    for q in site['runn']:
        o = objs.get(owner.get(q[0]), {})
        if o.get('kind') != 'run' or q[1] not in (o.get('ref'), o.get('name'), *(o.get('aliases') or [])):
            fail('runn %s does not match its object %s' % (q, owner.get(q[0])))

    # ---- places
    pidx = Counter(bind['places'].values())
    for k in range(len(site['places'])):
        if pidx[k] != 1:
            fail('baked place %d (%s) bound %d times' % (k, site['places'][k][0], pidx[k]))
    for oid, k in bind['places'].items():
        if oid not in objs or not 0 <= k < len(site['places']):
            fail('bind place %s -> %d: no such object or baked place' % (oid, k)); continue
        o = objs[oid]; q = site['places'][k]
        d = float(F.ang_m(F.m_to_dir(*o['at']), np.array(q[3:6]))[0])
        if d > TOL_M or o['name'] != q[0] or o['props']['place_kind'] != PLACE_KIND.get(q[2]) or (o.get('he') or '') != q[1]:
            fail('%s differs from baked place %d %s (%.1f m)' % (oid, k, q[:3], d))
    # ---- crowds and instance rows
    cidx = Counter(bind['crowds'].values())
    for k in range(len(site.get('crowds') or [])):
        if cidx[k] != 1:
            fail('baked crowd %d bound %d times' % (k, cidx[k]))
    for oid, k in bind['crowds'].items():
        if oid not in objs or not 0 <= k < len(site.get('crowds') or []):
            fail('bind crowd %s -> %d: no such object or baked crowd' % (oid, k)); continue
        c = site['crowds'][k]
        d = float(F.ang_m(F.m_to_dir(*objs[oid]['at']), np.array(c[:3]))[0])
        if d > TOL_M or objs[oid]['props']['n'] != c[8]:
            fail('%s: %.1f m from baked crowd %d' % (oid, d, k))
    inst = planet.instances()
    used = Counter()
    for oid, rows in bind['inst'].items():
        if oid not in objs:
            fail('bind inst owner %s not in the doc' % oid); continue
        for model, k in rows:
            used[(model, k)] += 1
            if model not in inst or k >= len(inst[model]):
                fail('%s: no row %s[%d]' % (oid, model, k)); continue
            if objs[oid]['kind'] == 'prop':
                d = float(F.ang_m(F.m_to_dir(*objs[oid]['at']), inst[model][k][:3].astype(float))[0])
                if d > TOL_M:
                    fail('%s: %.1f m from its row %s[%d]' % (oid, d, model, k))
    for key, n in used.items():
        if n > 1:
            fail('instance row %s[%d] has %d owners' % (key[0], key[1], n))
    for oid, o in objs.items():
        if o['kind'] in ('lift', 'run', 'seg') and not o.get('gone') and oid not in bind['lines']:
            fail('%s has no baked lines' % oid)
        if o['kind'] == 'place' and not o.get('gone') and oid not in bind['places']:
            fail('%s has no baked place' % oid)
        if o['kind'] == 'prop' and oid not in bind['inst']:
            fail('%s has no baked row' % oid)
        if o['kind'] == 'crowd' and oid not in bind['crowds']:
            fail('%s has no baked crowd' % oid)

    # ---- frame = Planet.place, and hand entries that did not match
    hand = load_hand(site_id, key_of(site_id))[0]
    by_name = {}
    for q in site['places']:
        by_name.setdefault(q[0], []).append(q)
    frame_err = 0.0
    for h in hand.get('places') or []:
        if h['name'] in by_name and h.get('lat') is not None:     # (a name baked twice: a model's label too)
            e, n = F.ll_to_m(h['lat'], h['lon'])
            frame_err = max(frame_err, min(float(F.ang_m(F.m_to_dir(e, n), np.array(q[3:6]))[0]) for q in by_name[h['name']]))
    if frame_err > 1.0:
        fail('frame: hand places land %.2f m from the baked places' % frame_err)
    refs = ({(o.get('ref') or '').lower() for o in objs.values() if o['kind'] == 'lift'} | {(o.get('name') or '').lower() for o in objs.values() if o['kind'] == 'lift'}) - {''}
    un_lifts = sorted(k for k in (hand.get('lifts') or {}) if not (({p.strip().lower() for p in k.split(', ')} | {(hand['lifts'][k].get('name') or '').lower()}) - {''}) & refs)
    names = {o.get('name') for o in objs.values() if o['kind'] == 'place'}
    un_places = sorted(h['name'] for h in hand.get('places') or [] if h['name'] not in names)

    # ---- report
    cls = Counter(CLS_NAME.get(l['cls'], str(l['cls'])) for l in lines)
    kinds = Counter(o['kind'] for o in objs.values())
    print('site %s, planet %s (header %s), l0 %d, ln %d' % (site_id, planet.name, planet.header_sha1[:12], l0, ln))
    print('lines by class:', ', '.join('%s %d' % kv for kv in sorted(cls.items())))
    print('lift lines %d, run/link lines %d, rivers %d' % (sum(1 for l in lines if l['cls'] in (4, 7)), sum(1 for l in lines if l['cls'] not in (4, 7, 8)),
                                                         sum(1 for l in lines if l['cls'] == 8)))
    print('objects by kind:', ', '.join('%s %d' % kv for kv in sorted(kinds.items())),
          '| children %d | aliases %d | unstable %d' % (len(all_ids) - len(objs), len(doc['aliases']), sum(1 for o in objs.values() if o.get('unstable'))))
    print('runn lines %d in %d runs, unnamed pieces %d' % (sum(len(bind['lines'][i]) for i in objs if objs[i]['kind'] == 'run'), kinds['run'], kinds['seg']))
    print('places %d, props %d, crowds %d, instance rows bound %d' % (len(bind['places']), kinds['prop'], len(bind['crowds']), len(used)))
    print('worst line distance %.2f m, frame error %.2f m' % (worst, frame_err))
    print('hand lifts not matched:', ', '.join(un_lifts) or 'none')
    print('hand places not baked:', ', '.join(un_places) or 'none')
    LAST.update(ln=ln, unbound=sum(1 for r in range(ln) if seen[r] == 0), multi=sum(1 for r in range(ln) if seen[r] > 1),
                objects=dict(sorted(kinds.items())), worst_m=round(worst, 2), frame_m=round(frame_err, 2),
                hand_lifts_unmatched=un_lifts, hand_places_unbaked=un_places, sizes={})
    for p in (dp, bp, ids_path(site_id)):
        b = open(p, 'rb').read()
        LAST['sizes'][os.path.basename(p).split('.')[-2] + '.json'] = [len(b), len(gzip.compress(b, 9, mtime=0))]
        print('%-22s %7d bytes raw, %6d gzip' % (os.path.basename(p), len(b), len(gzip.compress(b, 9, mtime=0))))
    for w in warns:
        print('WARN:', w)
    for f in fails[:60]:
        print('FAIL:', f)
    if len(fails) > 60:
        print('... %d more' % (len(fails) - 60))
    print('OK' if not fails else '%d failures' % len(fails))
    return 1 if fails else 0


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    a = sys.argv[1:]
    sys.exit(main(a[0], planet_name=a[a.index('--planet') + 1] if '--planet' in a else None))
