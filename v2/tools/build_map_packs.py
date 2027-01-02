"""Builds the map packs the server hands out per country: v2/server/data/maps/.

    python -I -X utf8 v2/tools/build_map_packs.py                (from the repo root)
    python -I -X utf8 v2/tools/build_map_packs.py --heights      first writes the missing heights (needs numpy:
                                                                  data-sources/pyenv/Scripts/python.exe)
    python -I -X utf8 v2/tools/build_map_packs.py --scan-hours   prints lift closing times found in the OSM extracts
    python -I -X utf8 v2/tools/build_map_packs.py --asset        writes only the app's bundled catalogue, from the
                                                                  index.json already in v2/server/data/maps/
    python -I -X utf8 v2/tools/build_map_packs.py --levels       adds the size of the detail level "קלה" to the
                                                                  index.json already built, from the packed heights
                                                                  (no pack is written again; a few seconds), then
                                                                  writes the app's catalogue
    python -I -X utf8 v2/tools/build_map_packs.py --light-files DIR   writes the thinned heights of every site into
                                                                  DIR, to look at them (the server never reads them)

Inputs (public, OSM-derived; none of them is changed):
  app/src/main/assets/sitedoc/<site>.doc.json             the site documents (sitedoc/1) of tools/sitedoc. A site
                                                            baked into two planets also has <site>.<planet>.doc.json:
                                                            a duplicate, only the home-planet doc is packed
  data-sources/sitedocs/heights/<site>.heights.json        the ground heights (tools/sitedoc/make_heights.py)
  v2/app/src/main/assets/maps/<site>.(doc|heights).json    when the v2 app ships a site's map, its files win (the
                                                            server's map version 1 is read from there first)
  v2/app/src/main/assets/sites/sites.bin                   the site catalogue: country and names

Outputs, for every site that has a doc and heights:
  <site>.doc.json.gz       the doc file as it is, gzip -9, mtime 0 (the same input gives the same bytes)
  <site>.heights.json.gz   the heights file as it is, the same way
  index.json               {"maps": "skiin-maps/1", "sites": [{id, country, name_en, name_he, version, bytes,
                           bytes_light}]}
                           sorted by id; version = the first 12 hex digits of the sha1 of the doc file, bytes = the
                           size of both .gz files (the detail level "מלאה"), bytes_light = the doc .gz and the
                           thinned heights (the level "קלה": every second node, skiin/maps.light_heights; that file
                           is not stored, the server makes it from the packed heights). name_he is left out when
                           the catalogue has none.


And for the app, v2/app/src/main/assets/packs/index.json (spec 11: the first-run country list shows without reception
"from the catalogue in the installation, with the sizes saved in it"):
  {"catalog": "skiin-pack-catalog/1", "countries": [{country, sites, bytes, bytes_light}]}
                           sorted by country; sites = every site of the country's pack, bytes = what a download of
                           the country takes at the level "מלאה" and bytes_light at the level "קלה", so a site whose map ships inside the v2 app (V2_MAPS) is counted in
                           sites and not in bytes: the phone never fetches it. Countries only, a few hundred bytes:
                           no site ids or versions, a download always reads the server's index first.

The server (v2/server/skiin/maps.py) serves these files under /v1/maps. Nothing is written when the total is over
MAX_TOTAL_MB."""
import argparse
import gzip
import hashlib
import json
import os
import re
import subprocess
import sys

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
DOCS = os.path.join(ROOT, 'app', 'src', 'main', 'assets', 'sitedoc')
HEIGHTS = os.path.join(ROOT, 'data-sources', 'sitedocs', 'heights')
SITES_BIN = os.path.join(ROOT, 'v2', 'app', 'src', 'main', 'assets', 'sites', 'sites.bin')
V2_MAPS = os.path.join(ROOT, 'v2', 'app', 'src', 'main', 'assets', 'maps')
OUT = os.path.join(ROOT, 'v2', 'server', 'data', 'maps')
APP_CATALOG = os.path.join(ROOT, 'v2', 'app', 'src', 'main', 'assets', 'packs', 'index.json')
CATALOG_FORMAT = 'skiin-pack-catalog/1'    # read by v2/core PackCatalog.parse (PackRules.CATALOG_FORMAT)
MAKE_HEIGHTS = os.path.join(ROOT, 'tools', 'sitedoc', 'make_heights.py')
PYENV = os.path.join(ROOT, 'data-sources', 'pyenv', 'Scripts', 'python.exe')
OSM = os.path.join(ROOT, 'data-sources', 'osm')

MAX_TOTAL_MB = 40          # not in the spec: the packs are committed to the public repo and baked into the image
VERSION_HEX = 12           # not in the spec: a short sha1, the same length as a site id
HOME_DOC = re.compile(r'^([0-9a-f]{12})\.doc\.json$')     # <site>.<planet>.doc.json does not match: a duplicate

sys.path.insert(0, os.path.join(ROOT, 'v2', 'server'))
from skiin.maps import light_gz  # noqa: E402
from skiin.sites import Catalog  # noqa: E402


def home_docs():
    """{site: path} of the home-planet docs. A site the v2 app ships a map for is packed from that file: the server
    reads it first as map version 1 (skiin/mapversions.load_base), and X-Map-Version 1 must name the same doc."""
    out = {}
    for f in sorted(os.listdir(DOCS)):
        m = HOME_DOC.match(f)
        if m:
            v2 = os.path.join(V2_MAPS, f)
            out[m.group(1)] = v2 if os.path.exists(v2) else os.path.join(DOCS, f)
    return out


def heights_path(site):
    v2 = os.path.join(V2_MAPS, site + '.heights.json')        # read first by the server too (load_heights)
    return v2 if os.path.exists(v2) else os.path.join(HEIGHTS, site + '.heights.json')


def gz(data):
    return gzip.compress(data, compresslevel=9, mtime=0)


def make_heights(docs, force=False):
    """Runs tools/sitedoc/make_heights.py for every doc without heights, on the planet the doc was made from."""
    py = PYENV if os.path.exists(PYENV) else sys.executable
    made, failed = 0, []
    for site, path in docs.items():
        if os.path.exists(heights_path(site)) and not force:
            continue
        with open(path, encoding='utf-8') as fh:
            planet = (json.load(fh).get('base') or {}).get('planet')
        cmd = [py, '-I', '-X', 'utf8', MAKE_HEIGHTS, site] + (['--planet', planet] if planet else [])
        r = subprocess.run(cmd, cwd=ROOT, capture_output=True, text=True, encoding='utf-8')
        if r.returncode:
            failed.append(site)
            print('%s: make_heights failed: %s' % (site, (r.stderr or r.stdout).strip().splitlines()[-1:]))
        else:
            made += 1
    print('heights: %d made, %d failed' % (made, len(failed)))
    return failed


def build(docs, cat, write=True):
    entries, files, missing = [], {}, []
    for site, path in docs.items():
        hp = heights_path(site)
        if not os.path.exists(hp):
            missing.append(site)
            continue
        with open(path, 'rb') as fh:
            doc = fh.read()
        with open(hp, 'rb') as fh:
            heights = fh.read()
        gd, gh = gz(doc), gz(heights)
        s = cat.by_id.get(site)
        e = {'id': site, 'country': (s.cc[0] if s and s.cc else ''),
             'name_en': s.en if s else '', 'version': hashlib.sha1(doc).hexdigest()[:VERSION_HEX],
             'bytes': len(gd) + len(gh), 'bytes_light': len(gd) + len(light_gz(gh))}
        if s and s.he:
            e['name_he'] = s.he
        if s is None:
            print('%s: not in the site catalogue (no country)' % site)
        entries.append(e)
        files[site + '.doc.json.gz'] = gd
        files[site + '.heights.json.gz'] = gh
    total = sum(e['bytes'] for e in entries)
    countries = {}
    for e in entries:
        countries[e['country']] = countries.get(e['country'], 0) + 1
    print('%d sites in %d countries, %.1f MB packed, %.1f MB at the light level (%d without heights)' % (
        len(entries), len(countries), total / 1e6, sum(e['bytes_light'] for e in entries) / 1e6, len(missing)))
    if total > MAX_TOTAL_MB * 1e6:
        print('over %d MB: nothing written' % MAX_TOTAL_MB)
        return False
    if not write:
        return True
    os.makedirs(OUT, exist_ok=True)
    keep = set(files) | {'index.json'}
    for f in os.listdir(OUT):                      # a site that lost its doc or heights loses its pack
        if f.endswith('.json.gz') and f not in keep:
            os.remove(os.path.join(OUT, f))
    for name, data in sorted(files.items()):
        p = os.path.join(OUT, name)
        if not os.path.exists(p) or open(p, 'rb').read() != data:
            with open(p, 'wb') as fh:
                fh.write(data)
    write_index(sorted(entries, key=lambda e: e['id']))
    write_catalog(entries)
    return True


def write_index(sites):
    index = {'maps': 'skiin-maps/1', 'sites': sites}
    with open(os.path.join(OUT, 'index.json'), 'w', encoding='utf-8', newline='\n') as fh:
        fh.write(json.dumps(index, ensure_ascii=False, sort_keys=True, indent=0) + '\n')


def light_bytes(entry, out=None):
    """bytes_light of an index entry from the files already packed in [out]: the doc's share of "bytes" and the
    thinned heights."""
    out = out or OUT
    with open(os.path.join(out, entry['id'] + '.heights.json.gz'), 'rb') as fh:
        gh = fh.read()
    return int(entry['bytes']) - len(gh) + len(light_gz(gh))


def levels_only():
    """Adds bytes_light to every entry of the index.json already built, and writes the app's catalogue. No pack
    file is read from its sources or written again, so the versions and the sizes of the level "מלאה" stay."""
    with open(os.path.join(OUT, 'index.json'), encoding='utf-8') as fh:
        index = json.load(fh)
    if index.get('maps') != 'skiin-maps/1':
        print('index.json: another format, nothing written')
        return False
    sites = index.get('sites') or []
    for e in sites:
        e['bytes_light'] = light_bytes(e)
    write_index(sites)
    print('%d sites, %.1f MB packed, %.1f MB at the light level' % (
        len(sites), sum(e['bytes'] for e in sites) / 1e6, sum(e['bytes_light'] for e in sites) / 1e6))
    write_catalog(sites)
    return True


def light_files(to):
    """Writes <site>.heights-light.json.gz of every packed site into [to]: what GET /v1/maps/<site>/heights-light
    answers, to look at outside the server."""
    os.makedirs(to, exist_ok=True)
    n = 0
    for f in sorted(os.listdir(OUT)):
        if f.endswith('.heights.json.gz'):
            with open(os.path.join(OUT, f), 'rb') as fh:
                data = light_gz(fh.read())
            with open(os.path.join(to, f.replace('.heights.', '.heights-light.')), 'wb') as fh:
                fh.write(data)
            n += 1
    print('%d light height files in %s' % (n, to))


def shipped_sites():
    """The sites whose map ships inside the v2 app: on the phone with the app, never downloaded."""
    if not os.path.isdir(V2_MAPS):
        return set()
    return {m.group(1) for m in (HOME_DOC.match(f) for f in os.listdir(V2_MAPS)) if m}


def catalog(sites, shipped):
    """The bundled catalogue of the app from the entries of index.json: per country, its number of sites and the
    bytes a download of it takes. The same grouping the server does for GET /v1/maps/index (skiin/maps.py), and the
    same filter the app applies (two capital letters), so the list offline names the countries the list online
    does."""
    by, light = {}, {}
    for e in sites:
        cc = e.get('country') or ''
        if not re.match(r'^[A-Z]{2}$', cc):
            continue
        c = by.setdefault(cc, {'country': cc, 'sites': 0, 'bytes': 0})
        c['sites'] += 1
        if e['id'] not in shipped:
            c['bytes'] += int(e['bytes'])
        light.setdefault(cc, []).append(int(e.get('bytes_light', -1)) if e['id'] not in shipped else 0)
    for cc, sizes in light.items():
        # the level "קלה" is named only when every site of the country has its size: an index built before the
        # levels gives none, and the app then shows the one size it has for both levels
        if all(x >= 0 for x in sizes):
            by[cc]['bytes_light'] = sum(sizes)
    return {'catalog': CATALOG_FORMAT, 'countries': [by[k] for k in sorted(by)]}


def write_catalog(sites):
    out = catalog(sites, shipped_sites())
    os.makedirs(os.path.dirname(APP_CATALOG), exist_ok=True)
    with open(APP_CATALOG, 'w', encoding='utf-8', newline='\n') as fh:
        fh.write(json.dumps(out, ensure_ascii=False, sort_keys=True, separators=(',', ':')) + '\n')
    print('app catalogue: %d countries, %d sites, %.1f MB to download' % (
        len(out['countries']), sum(c['sites'] for c in out['countries']),
        sum(c['bytes'] for c in out['countries']) / 1e6))


def asset_only():
    """Writes the app's catalogue from the index.json already built, without packing the maps again."""
    with open(os.path.join(OUT, 'index.json'), encoding='utf-8') as fh:
        index = json.load(fh)
    if index.get('maps') != 'skiin-maps/1':
        print('index.json: another format, nothing written')
        return False
    write_catalog(index.get('sites') or [])
    return True


# ------------------------------------------------------------------ lift closing times in OSM (spec 04, decision 113)

HOURS_RX = re.compile(r'^(?:Mo-Su\s+)?(\d\d):(\d\d)-(\d\d):(\d\d)$')


def scan_hours():
    """Prints the aerialway stations of the OSM extracts that carry a plain daily opening_hours ("Mo-Su 08:30-16:00"
    or "08:30-16:00"). Hours that the description marks as summer hours are skipped: they say nothing about the
    winter. What is found is checked by hand and written into SEED in v2/server/skiin/hours.py."""
    for f in sorted(os.listdir(OSM)):
        if not f.endswith('.json'):
            continue
        try:
            with open(os.path.join(OSM, f), encoding='utf-8') as fh:
                els = json.load(fh).get('elements') or []
        except (OSError, ValueError, AttributeError):
            continue
        for e in els:
            t = e.get('tags') or {}
            oh = t.get('opening_hours')
            if not oh or 'aerialway' not in t:
                continue
            summer = 'summer' in (t.get('description') or '').lower()
            m = HOURS_RX.match(oh.strip())
            print('%s %s/%s %r %r station=%s %s%s' % (
                f, e.get('type'), e.get('id'), t.get('name'), oh, t.get('aerialway:station', '?'),
                'close=%s:%s' % (m.group(3), m.group(4)) if m else 'not a plain daily time',
                ' SKIPPED (summer)' if summer else ''))


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('--heights', action='store_true', help='write the missing heights first')
    ap.add_argument('--force-heights', action='store_true', help='write all heights again')
    ap.add_argument('--dry', action='store_true', help='count only, write nothing')
    ap.add_argument('--scan-hours', action='store_true')
    ap.add_argument('--asset', action='store_true', help="write only the app's bundled catalogue from index.json")
    ap.add_argument('--levels', action='store_true', help='add the light level sizes to index.json, then the catalogue')
    ap.add_argument('--light-files', metavar='DIR', help='write the thinned heights of every site into DIR')
    a = ap.parse_args()
    if a.scan_hours:
        return scan_hours()
    if a.light_files:
        return light_files(a.light_files)
    if a.levels:
        if not levels_only():
            sys.exit(1)
        return
    if a.asset:
        if not asset_only():
            sys.exit(1)
        return
    docs = home_docs()
    if a.heights or a.force_heights:
        make_heights(docs, a.force_heights)
    if not build(docs, Catalog.read(SITES_BIN), write=not a.dry):
        sys.exit(1)


if __name__ == '__main__':
    sys.stdout.reconfigure(encoding='utf-8')
    main()
