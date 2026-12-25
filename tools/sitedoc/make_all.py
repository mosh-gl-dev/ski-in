#!/usr/bin/env python3
"""make_doc + check_doc for every site of a planet. Goes on past failures and writes a summary table.

Input : the planet, plus whatever make_doc.py reads per site (all of it optional but the planet). Sites without an
        OpenSkiMap extract get one first (extract_skimap.main_many: one pass over the dumps), unless --no-extract.
Output: the docs, binds and ids maps of the sites, and data-sources/sitedocs/summary_<planet>.md / .json

    python -I -X utf8 tools/sitedoc/make_all.py fr_22k [--only id,id] [--no-extract]
"""
import argparse
import contextlib
import io
import json
import os
import sys
import time
import traceback

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)
import check_doc  # noqa: E402
import extract_skimap  # noqa: E402
from make_doc import Gen  # noqa: E402
from planet_io import ROOT, Planet  # noqa: E402
from sitedoc_common import file_stem, key_of, write  # noqa: E402

OUT = os.path.join(ROOT, 'data-sources', 'sitedocs')
LOGS = os.path.join(OUT, 'logs')


def one(planet, site):
    row = {'site': site, 'key': key_of(site), 'title': planet.site(site).get('t') or ''}
    log = io.StringIO()
    t0 = time.time()
    try:
        with contextlib.redirect_stdout(log):
            g = Gen(site, planet=planet).run()
        row.update(ln=g['ln'], bound=g['bound'], baked_only=g['baked_only'], objects=g['objects'], aliases=g['aliases'],
                   make_report=g['report'], src=[s.split(':', 1)[0] for s in g['src']])
    except Exception as e:                               # noqa: BLE001 (go on with the next site)
        log.write(traceback.format_exc())
        row.update(stage='make_doc', error='%s: %s' % (type(e).__name__, str(e).splitlines()[0] if str(e) else ''), ok=False)
    if 'error' not in row:
        try:
            with contextlib.redirect_stdout(log):
                code = check_doc.main(site, planet=planet)
            L = check_doc.LAST
            row.update(ok=code == 0, check_code=code, unbound=L.get('unbound'), multi=L.get('multi'), worst_m=L.get('worst_m'),
                       frame_m=L.get('frame_m'), unmatched_lifts=L.get('hand_lifts_unmatched', []),
                       unmatched_places=L.get('hand_places_unbaked', []), sizes=L.get('sizes', {}),
                       n_fail=len(L.get('fails', [])), fails=L.get('fails', [])[:12])
        except Exception as e:                           # noqa: BLE001
            log.write(traceback.format_exc())
            row.update(stage='check_doc', error='%s: %s' % (type(e).__name__, str(e).splitlines()[0] if str(e) else ''), ok=False)
    row['secs'] = round(time.time() - t0, 1)
    write(os.path.join(LOGS, file_stem(site, planet.name) + '.log'), log.getvalue())
    return row


def kinds(o):
    return ' '.join('%s %d' % kv for kv in sorted((o or {}).items()))


def table(planet, rows):
    ok = sum(1 for r in rows if r.get('ok'))
    out = ['# sitedocs of %s' % planet.name, '',
           '%d sites: %d pass, %d fail (make_doc errors %d, check_doc errors %d). Logs: data-sources/sitedocs/logs/<site>.log' % (
               len(rows), ok, len(rows) - ok, sum(1 for r in rows if r.get('stage') == 'make_doc'), sum(1 for r in rows if r.get('stage') == 'check_doc')), '',
           '| site | key / name | lines | bound | baked_only | unbound | objects | unmatched hand lifts / places | doc gz | bind gz | result | error / first failure |',
           '|---|---|---|---|---|---|---|---|---|---|---|---|']
    for r in rows:
        sz = r.get('sizes') or {}
        err = r.get('error') or ((r.get('fails') or [''])[0] + (' (+%d)' % (r['n_fail'] - 1) if r.get('n_fail', 0) > 1 else ''))
        out.append('| %s | %s / %s | %s | %s | %s | %s | %s | %d / %d | %s | %s | %s | %s |' % (
            r['site'], r['key'], r['title'].replace('|', '/'), r.get('ln', ''), r.get('bound', ''), r.get('baked_only', ''), r.get('unbound', ''),
            kinds(r.get('objects')), len(r.get('unmatched_lifts') or []), len(r.get('unmatched_places') or []),
            sz.get('doc.json', ['', ''])[1], sz.get('bind.json', ['', ''])[1], 'PASS' if r.get('ok') else 'FAIL', err.replace('|', '/')[:160]))
    return '\n'.join(out) + '\n'


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('planet')
    ap.add_argument('--only')
    ap.add_argument('--no-extract', action='store_true')
    a = ap.parse_args()
    planet = Planet(a.planet)
    sites = [q['id'] for q in planet.sites]
    if a.only:
        want = a.only.split(',')
        sites = [s for s in sites if s in want]
    if not a.no_extract:
        extract_skimap.main_many(sites)
    rows = []
    for k, s in enumerate(sites):
        r = one(planet, s)
        rows.append(r)
        print('%3d/%d %s %-24s %s %s' % (k + 1, len(sites), s, r['key'][:24], 'PASS' if r.get('ok') else 'FAIL',
                                        r.get('error') or ('%d failures' % r['n_fail'] if r.get('n_fail') else '')), flush=True)
    tag = a.planet + ('_only' if a.only else '')
    write(os.path.join(OUT, 'summary_%s.json' % tag), json.dumps({'planet': a.planet, 'header_sha1': planet.header_sha1, 'sites': rows},
                                                               ensure_ascii=False, indent=1, sort_keys=True) + '\n')
    write(os.path.join(OUT, 'summary_%s.md' % tag), table(planet, rows))
    print('pass %d / %d' % (sum(1 for r in rows if r.get('ok')), len(rows)))


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    main()
