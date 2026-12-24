"""The same as tools/fetch_osm.py for a group spread over many countries (Turkey to Iran): instead of cutting whole
countries, the surroundings of every site are asked from an Overpass server, one after the other.

Output: data-sources/osm/sites/<site id>.pkl, a site that is there already is left alone.

Run:  PYTHONUTF8=1 data-sources/pyenv/Scripts/python tools/fetch_osm_sites.py caucasus [site ids ...]
"""
import json, os, pickle, sys, time, urllib.parse, urllib.request

import numpy as np

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
import build_planet as bp  # noqa: E402
import fetch_osm as fo  # noqa: E402

API = ['https://overpass.private.coffee/api/interpreter', 'https://overpass.kumi.systems/api/interpreter', 'https://maps.mail.ru/osm/tools/overpass/api/interpreter']


def ask(box):
    b = '(%.5f,%.5f,%.5f,%.5f)' % box
    q = '[out:json][timeout:170];(' + ''.join('way["%s"]%s;' % (k, b) for k in fo.KEYS if k not in ('amenity', 'shop', 'place')) + \
        ''.join('node["%s"]%s;' % (k, b) for k in ('aerialway', 'natural', 'amenity', 'tourism', 'shop', 'place', 'man_made')) + ');out tags geom;'
    for k in range(6):
        try:
            r = urllib.request.Request(API[k % 3], data=urllib.parse.urlencode({'data': q}).encode(), headers={'User-Agent': 'map-research-script/0.1'})
            return json.load(urllib.request.urlopen(r, timeout=240))['elements']
        except Exception as e:
            print('   again:', str(e)[:100], flush=True)
            time.sleep(8 * (k + 1))
    raise SystemExit('the server does not answer')


def main():
    sys.stdout.reconfigure(encoding='utf-8')
    _, _, sites = bp.load_sites(sys.argv[1])
    only = set(sys.argv[2:])
    for s in sites:
        out = os.path.join(fo.OUT, s.id + '.pkl')
        if only and s.id not in only or not only and os.path.exists(out):
            continue
        lo0, la0, cells = fo.mask_of([s])
        k = np.array(list(cells)); cy, cx = k // 100000, k % 100000
        box = (la0 + cy.min() * fo.CELL, lo0 + cx.min() * 2 * fo.CELL, la0 + (cy.max() + 1) * fo.CELL, lo0 + (cx.max() + 1) * 2 * fo.CELL)
        inside = lambda lon, lat: int((lat - la0) / fo.CELL) * 100000 + int((lon - lo0) / (2 * fo.CELL)) in cells
        el = []
        for e in ask(box):
            t = {a: b for a, b in (e.get('tags') or {}).items() if a in fo.KEEP}
            if e['type'] == 'node':
                if fo.wanted_node(t) and inside(e['lon'], e['lat']):
                    el.append({'type': 'node', 'id': e['id'], 'tags': t, 'lon': e['lon'], 'lat': e['lat']})
            elif fo.wanted_way(t):
                g = [q for q in e.get('geometry') or [] if q]
                if len(g) >= 2 and any(inside(q['lon'], q['lat']) for q in g):
                    el.append({'type': 'way', 'id': e['id'], 'tags': t, 'lon': np.array([q['lon'] for q in g]), 'lat': np.array([q['lat'] for q in g])})
        pickle.dump(el, open(out, 'wb'), protocol=4)
        print('%-50s %6d things, %5d buildings, %3d lifts, %4d pylons, %3d peaks' % (
            s.title[:50], len(el), sum('building' in e['tags'] for e in el), sum(e['type'] == 'way' and 'aerialway' in e['tags'] for e in el),
            sum(e['tags'].get('aerialway') == 'pylon' for e in el), sum(e['tags'].get('natural') == 'peak' for e in el)), flush=True)
        time.sleep(4)


if __name__ == '__main__':
    main()
