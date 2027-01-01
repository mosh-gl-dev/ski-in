"""Our lifts against a country's official survey of its cable lifts: how far each one is from the surveyed line, which
of ours the survey does not know, and which surveyed lifts our map lacks.

  python -I -X utf8 v2/tools/lifts_vs_official.py <out dir> [--country FR] [--site <id> ...]

Austria: BEV DLM Verkehr (CC BY 4.0, +-3 m). Italy: South Tyrol's lift register only (CC0). Neither says whether a
lift is in service, so they measure place and completeness, not state.
France: IGN BD TOPO `transport_par_cable` (Licence Ouverte 2.0; source STRMTG, the state's cable transport registry;
planimetric precision 2.5 m, with altitudes). Read through the public WFS of data.geopf.fr and kept in
SKIIN_AIR_CACHE/official (default ~/SkiIn-data/air/official), outside the repo.

Writes <out>/<site>.json per site and <out>/summary.json + summary.md. Nothing of the map is changed: this only
measures. A lift is "matched" when both its ends are within MATCH_M of the ends of one surveyed line.
"""
import argparse, json, math, os, statistics, sys, time, urllib.parse, urllib.request

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SRC = os.path.join(ROOT, 'data-sources', 'sitedocs', 'src')
CACHE = os.path.join(os.environ.get('SKIIN_AIR_CACHE') or os.path.join(os.path.expanduser('~'), 'SkiIn-data', 'air'), 'official')
MATCH_M = 150.0          # both ends of ours within this of the ends of a surveyed line: the same lift
NEAR_M = 400.0           # a surveyed lift nobody matched counts as "missing from our map" only this near to our lines
FAR_M = 25.0             # an end farther than this from the surveyed end is listed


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


def official(cc, site, bbox):
    p = os.path.join(CACHE, cc, site + '.json')
    if os.path.exists(p):
        return json.load(open(p, encoding='utf-8'))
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


def check(site, cc):
    d = json.load(open(os.path.join(SRC, site + '.skimap.json'), encoding='utf-8'))
    off = official(cc, site, d['bbox'])
    if not off:
        return None              # no open survey covers this site
    m = metres((d['bbox'][0] + d['bbox'][2]) / 2)
    ours = []
    for l in d['lifts']:
        if l['geom'] != 'LineString' or len(l['ll']) < 2:
            continue
        ours.append({'l': l, 'xy': [m(q) for q in l['ll']]})
    offs = [{'o': o, 'xy': [m(q) for q in o['pts']]} for o in off if len(o['pts']) > 1]
    # A station of ours against the nearest surveyed station, whichever line it ends: the survey often cuts one lift
    # into sections (a middle station) or keeps two lines where we have one, so lines are not compared one to one.
    stations = [(p, k) for k, o in enumerate(offs) for p in (o['xy'][0], o['xy'][-1])]
    rows = []
    for u in ours:
        a, b = u['xy'][0], u['xy'][-1]
        l = u['l']
        row = {'id': l['id'], 'name': l.get('name') or l.get('ref') or '', 'type': l.get('liftType', ''), 'status': l.get('status', ''), 'src': l.get('src', []),
               'length_m': round(sum(dist(u['xy'][i], u['xy'][i + 1]) for i in range(len(u['xy']) - 1))),
               'ends': [list(l['ll'][0]), list(l['ll'][-1])]}
        na = min(stations, key=lambda s: dist(a, s[0]), default=None)
        nb = min(stations, key=lambda s: dist(b, s[0]), default=None)
        # a short lift (a carpet, a rope tow) beside a big one must not borrow its station: the limit follows the length
        lim = min(MATCH_M, max(30.0, 0.3 * row['length_m']))
        if na is not None and dist(a, na[0]) <= lim and dist(b, nb[0]) <= lim:
            oa, ob = offs[na[1]]['o'], offs[nb[1]]['o']
            # how far our line strays from the surveyed lines it was matched to
            mid = [min(line_dist(p, offs[na[1]]['xy']), line_dist(p, offs[nb[1]]['xy'])) for p in u['xy']]
            row.update({'match': oa['id'] if oa is ob else [oa['id'], ob['id']], 'official_name': oa['name'] or ob['name'], 'official_kind': oa['kind'],
                        'official_state': oa['state'], 'official_confirmed': oa['confirmed'],
                        'end_a_m': round(dist(a, na[0]), 1), 'end_b_m': round(dist(b, nb[0]), 1), 'line_max_m': round(max(mid), 1)})
        else:
            row.update({'match': None, 'nearest_m': round(max(dist(a, na[0]), dist(b, nb[0])), 1) if na else None})
        rows.append(row)
    all_xy = [u['xy'] for u in ours]
    our_ends = [p for x in all_xy for p in (x[0], x[-1])]
    missing = []
    for k, o in enumerate(offs):
        c, e = o['xy'][0], o['xy'][-1]
        midp = o['xy'][len(o['xy']) // 2] if len(o['xy']) > 2 else ((c[0] + e[0]) / 2, (c[1] + e[1]) / 2)
        # known to our map: one of its stations is one of ours, or it runs along one of our lift lines
        if min((min(dist(c, p), dist(e, p)) for p in our_ends), default=1e9) <= MATCH_M and min((line_dist(midp, x) for x in all_xy), default=1e9) <= 60:
            continue
        near = min((min(line_dist(c, x), line_dist(e, x)) for x in all_xy), default=1e9)
        if near <= NEAR_M:
            missing.append({'id': o['o']['id'], 'name': o['o']['name'], 'kind': o['o']['kind'], 'state': o['o']['state'], 'confirmed': o['o']['confirmed'],
                            'length_m': round(sum(dist(o['xy'][i], o['xy'][i + 1]) for i in range(len(o['xy']) - 1))),
                            'ends': [list(o['o']['pts'][0]), list(o['o']['pts'][-1])], 'from_our_lines_m': round(near)})
    ends = [v for r in rows if r['match'] for v in (r['end_a_m'], r['end_b_m'])]
    res = {'site': site, 'country': cc, 'lifts': len(rows), 'matched': sum(1 for r in rows if r['match']),
           'end_median_m': round(statistics.median(ends), 1) if ends else None,
           'end_p90_m': round(sorted(ends)[int(len(ends) * 0.9) - 1], 1) if len(ends) >= 10 else (round(max(ends), 1) if ends else None),
           'far': [r for r in rows if r['match'] and max(r['end_a_m'], r['end_b_m']) > FAR_M],
           'ours_unknown_to_survey': [r for r in rows if not r['match']],
           'survey_missing_from_ours': missing, 'rows': rows}
    return res


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('out'); ap.add_argument('--country', default='FR'); ap.add_argument('--site', nargs='*')
    a = ap.parse_args()
    idx = json.load(open(os.path.join(ROOT, 'v2', 'server', 'data', 'maps', 'index.json'), encoding='utf-8'))
    names = {s['id']: s for s in idx['sites']}
    sites = a.site or [s['id'] for s in idx['sites'] if s['country'] == a.country]
    os.makedirs(a.out, exist_ok=True)
    summ = []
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
        print('%s %-44s lifts %3d matched %3d  median %5s m  p90 %5s m  far %2d  unknown %2d  missing(in service) %2d' % (
            s, row['name'][:44], row['lifts'], row['matched'], row['end_median_m'], row['end_p90_m'], row['far'], row['unknown'], row['missing_in_service']))
    json.dump(summ, open(os.path.join(a.out, 'summary.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    # the cases worth a person's look, most important first: each needs a third source (the photo, today's OSM, the
    # resort's own lift list) before the map is changed
    work = []
    BIG = ('chair_lift', 'gondola', 'cable_car', 'funicular', 'mixed_lift')
    for s in sites:
        p = os.path.join(a.out, s + '.json')
        if not os.path.exists(p):
            continue
        r = json.load(open(p, encoding='utf-8'))
        nm = names.get(s, {}).get('name_en', '')
        for x in r['rows']:
            base = {'site': s, 'site_name': nm, 'lift': x['id'], 'name': x['name'], 'type': x['type'], 'ours': x['status'], 'src': x['src'], 'ends': x['ends']}
            if x['match']:
                known = x['official_state'] != ''
                closed_there = known and x['official_state'] not in IN_SERVICE
                if x['status'] == 'operating' and closed_there:
                    work.append(dict(base, case='we show it working, the survey says: ' + x['official_state'], rank=1, survey=x['official_name']))
                elif x['status'] in ('disused', 'abandoned') and known and not closed_there:
                    work.append(dict(base, case='we show it closed, the survey says in service', rank=2, survey=x['official_name']))
                worst = max(x['end_a_m'], x['end_b_m'])
                if worst > 50:
                    work.append(dict(base, case='a station %d m from the surveyed one' % worst, rank=4, survey=x['official_name'], end_a_m=x['end_a_m'], end_b_m=x['end_b_m']))
            elif x['status'] == 'operating' and x['type'] in BIG:
                work.append(dict(base, case='a big lift of ours the survey does not have (new, or across the border)', rank=5, nearest_m=x.get('nearest_m')))
        for x in r['survey_missing_from_ours']:
            if x['state'] in IN_SERVICE + ('',) and x['kind'] in BIG_KINDS + DRAG:
                work.append({'site': s, 'site_name': nm, 'case': 'in the survey, missing from our map', 'rank': 3 if x['kind'] not in DRAG else 6,
                             'survey': x['name'], 'kind': x['kind'], 'length_m': x['length_m'], 'ends': x['ends'], 'confirmed': x['confirmed']})
    work.sort(key=lambda w: (w['rank'], w['site_name']))
    json.dump(work, open(os.path.join(a.out, 'worklist.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    import collections
    print('work list:', len(work), dict(collections.Counter(w['rank'] for w in work)))
    ok = [x for x in summ if 'error' not in x]
    tot = lambda k: sum(x[k] for x in ok)
    print('TOTAL sites %d  lifts %d  matched %d  far %d  unknown %d (operating %d)  missing in service %d' % (
        len(ok), tot('lifts'), tot('matched'), tot('far'), tot('unknown'), tot('unknown_operating'), tot('missing_in_service')))


if __name__ == '__main__':
    main()
