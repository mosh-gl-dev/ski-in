#!/usr/bin/env python3
"""Ready-made map content for Silvretta Arena Ischgl / Samnaun, as an import file of the app.

Reads the lifts of the resort from the bundled OpenSkiMap data and the places (restaurants, huts, toilets,
first aid, parking, ski schools, rentals, viewpoints, peaks, snow parks) from an Overpass dump of
OpenStreetMap (data-sources/ischgl/pois.json), and writes 'M' records in the app's CSV format
(app/src/main/java/app/skiin/data/CsvFormat.kt): one LIFT per lift (type + name, base .. top) and one POI per
place. The author is a fixed pseudo device, the ids are stable (derived from the OSM / OpenSkiMap ids), so
importing the file twice changes nothing.

    python tools/build_ischgl_edits.py   ->   data-sources/ischgl/ischgl_map.csv

Data: (c) OpenStreetMap contributors, ODbL; OpenSkiMap.org.
"""
import collections, gzip, hashlib, json, os, sys, zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
SRC = os.path.join(ROOT, 'data-sources', 'openskimap', 'out')
DIR = os.path.join(ROOT, 'data-sources', 'ischgl')
RESORT_ID = '7c2f2690d339d9df6f820e7c6e596a9b0ba3dce5'           # Silvretta Arena Ischgl/Samnaun
DEVICE = 'osm-ischgl-0001'
NICK = 'OpenStreetMap'
TIME_MS = 1797120000000                                          # fixed (2026-12-13), so the file is reproducible
BBOX = (46.93, 10.22, 47.03, 10.42)                              # south, west, north, east

LIFT_SUB = {'chair_lift': 'chair', 'gondola': 'gondola', 'cable_car': 'gondola', 'funicular': 'gondola',
            'mixed_lift': 'gondola', 'drag_lift': 'tbar', 't-bar': 'tbar', 'j-bar': 'tbar', 'platter': 'tbar',
            'rope_tow': 'tbar', 'magic_carpet': 'carpet'}


def text(s):
    """A CSV text field: quoted when it has a comma or a quote; never a line break."""
    s = (s or '').replace('\r', ' ').replace('\n', ' ')
    return '"' + s.replace('"', '""') + '"' if (',' in s or '"' in s) else s


def meta(sub='', name=''):
    """EditMeta.encode(): ~t=sub~n=name with %XX for the reserved characters."""
    def esc(v):
        return ''.join('%%%02X' % ord(c) if c in '~%=,"\n\r' else c for c in v)
    return ''.join('~%s=%s' % (k, esc(v)) for k, v in (('t', sub), ('n', name)) if v)


def record(key, kind, lat, lon, geometry, note, deleted=False):
    edit_id = 'osm-' + hashlib.sha1(key.encode()).hexdigest()[:20]
    # (a withdrawn record is newer than the one a phone may already have, so it wins there)
    return 'M,%s,%s,%d,%s,%.7f,%.7f,,,%s,%s,%d' % (edit_id, DEVICE, TIME_MS + (60000 if deleted else 0), kind, lat, lon,
                                                    text(geometry), text(note), 1 if deleted else 0)


# How far from the nearest lift a place may be to stay on the map, metres. The first pack had every peak of the
# valley in it: 72 pins far outside the pistes, and the snow surface grew a spike towards each of them.
REACH_M = {'view': 350.0, 'restaurant': 700.0, 'wc': 700.0, 'aid': 1500.0, 'parking': 500.0, 'park': 1500.0,
           'school': 700.0, 'rental': 700.0}


def metres_to_lifts(lat, lon, lift_pts):
    """Distance to the nearest lift line (its points and the points between them, every ~50 m)."""
    import math
    k = math.cos(math.radians(lat))
    return min(math.hypot((la - lat) * 111200.0, (lo - lon) * 111200.0 * k) for la, lo in lift_pts)


def place_of(tags):
    """The app's place type of an OSM object, or None."""
    a, t, n = tags.get('amenity'), tags.get('tourism'), tags.get('natural')
    if a in ('restaurant', 'cafe', 'bar', 'pub', 'fast_food') or t == 'alpine_hut':
        return 'restaurant'
    if a == 'toilets':
        return 'wc'
    if a == 'first_aid' or tags.get('emergency') in ('ski_patrol', 'mountain_rescue', 'ambulance_station'):
        return 'aid'
    if a == 'parking':
        return 'parking'
    if a == 'ski_school':
        return 'school'
    if a == 'ski_rental' or tags.get('shop') == 'ski':
        return 'rental'
    if t == 'viewpoint' or n in ('peak', 'saddle'):
        return 'view'
    if tags.get('leisure') == 'snow_park' or tags.get('piste:type') == 'snow_park':
        return 'park'
    return None


def main():
    out, counts = [], collections.Counter()
    out.append('H,1,%s,%s,%d,ischgl-pack' % (DEVICE, NICK, TIME_MS))

    # ---- lifts
    with zipfile.ZipFile(os.path.join(SRC, 'europe_resorts.zip')) as z:
        resort = json.loads(z.read(RESORT_ID + '.json'))
    lift_pts = []
    for i, l in enumerate(resort['lifts']):
        if l.get('st') not in (None, 'operating'):
            counts['lift skipped: ' + str(l.get('st'))] += 1
            continue
        sub = LIFT_SUB.get(l.get('t'))
        if sub is None:
            counts['lift skipped: type ' + str(l.get('t'))] += 1
            continue
        for j, g in enumerate(l['geo']):
            c = g['c']
            pts = [(c[k + 1], c[k]) for k in range(0, len(c) - 2, 3)]          # (lat, lon); the file has lon, lat, ele
            if len(pts) < 2:
                continue
            eles = [c[k + 2] for k in range(0, len(c) - 2, 3)]
            if eles[0] > eles[-1]:
                pts.reverse()                                                  # base first
            name = ' '.join(x for x in (l.get('ref'), l.get('n')) if x)
            geometry = ';'.join('%.6f,%.6f' % p for p in pts)
            out.append(record('lift/%s/%d/%d/%s' % (RESORT_ID, i, j, l.get('n')), 'LIFT', pts[0][0], pts[0][1], geometry, meta(sub, name)))
            for (la0, lo0), (la1, lo1) in zip(pts, pts[1:]):
                steps = max(1, int((abs(la1 - la0) + abs(lo1 - lo0)) * 111200.0 / 50.0))
                lift_pts.extend((la0 + (la1 - la0) * t / steps, lo0 + (lo1 - lo0) * t / steps) for t in range(steps + 1))
            counts['lift ' + sub] += 1

    # ---- places
    pois = json.load(open(os.path.join(DIR, 'pois.json'), encoding='utf-8'))['elements']
    seen = set()
    for e in sorted(pois, key=lambda e: (e['type'], e['id'])):
        tags = e.get('tags') or {}
        sub = place_of(tags)
        if sub is None:
            continue
        lat = e.get('lat', (e.get('center') or {}).get('lat'))
        lon = e.get('lon', (e.get('center') or {}).get('lon'))
        if lat is None or not (BBOX[0] <= lat <= BBOX[2] and BBOX[1] <= lon <= BBOX[3]):
            continue
        name = tags.get('name') or ''
        if sub in ('view', 'restaurant', 'school', 'rental') and not name:
            counts['place skipped: no name (%s)' % sub] += 1
            continue
        if sub == 'view' and tags.get('ele'):
            name = '%s %s m' % (name, tags['ele'].split('.')[0])
        dup = (sub, name.lower(), round(lat, 3), round(lon, 3))                # the same place as node and as building
        if dup in seen:
            continue
        seen.add(dup)
        far = metres_to_lifts(lat, lon, lift_pts) > REACH_M[sub]
        out.append(record('%s/%d' % (e['type'], e['id']), 'POI', lat, lon, '', meta(sub, name), deleted=far))
        counts[('place withdrawn (far from the lifts): ' if far else 'place ') + sub] += 1

    path = os.path.join(DIR, 'ischgl_map.csv')
    with open(path, 'w', encoding='utf-8', newline='\n') as fh:
        fh.write('# Silvretta Arena Ischgl / Samnaun: lifts and places. (c) OpenStreetMap contributors (ODbL), OpenSkiMap.org\n')
        fh.write('\n'.join(out) + '\n')
    for k in sorted(counts):
        print('%4d  %s' % (counts[k], k))
    print('records', len(out) - 1, '->', path, os.path.getsize(path), 'bytes')


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    main()
