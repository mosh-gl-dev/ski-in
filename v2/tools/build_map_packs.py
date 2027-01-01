"""Builds the map packs the server hands out per country: v2/server/data/maps/.

    python -I -X utf8 v2/tools/build_map_packs.py                (from the repo root)
    python -I -X utf8 v2/tools/build_map_packs.py --heights      first writes the missing heights (needs numpy:
                                                                  data-sources/pyenv/Scripts/python.exe)
    python -I -X utf8 v2/tools/build_map_packs.py --scan-hours   prints lift closing times found in the OSM extracts
    python -I -X utf8 v2/tools/build_map_packs.py --asset        writes only the app's bundled catalogue, from the
                                                                  index.json already in v2/server/data/maps/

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
  index.json               {"maps": "skiin-maps/1", "sites": [{id, country, name_en, name_he, version, bytes}]}
                           sorted by id; version = the first 12 hex digits of the sha1 of the doc file, bytes = the
                           size of both .gz files. name_he is left out when the catalogue has none.


And for the app, v2/app/src/main/assets/packs/index.json (spec 11: the first-run country list shows without reception
"from the catalogue in the installation, with the sizes saved in it"):
  {"catalog": "skiin-pack-catalog/1", "countries": [{country, sites, bytes}]}
                           sorted by country; sites = every site of the country's pack, bytes = what a download of
                           the country takes, so a site whose map ships inside the v2 app (V2_MAPS) is counted in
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
             'bytes': len(gd) + len(gh)}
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
    print('%d sites in %d countries, %.1f MB packed (%d without heights)' % (
        len(entries), len(countries), total / 1e6, len(missing)))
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
    index = {'maps': 'skiin-maps/1', 'sites': sorted(entries, key=lambda e: e['id'])}
    with open(os.path.join(OUT, 'index.json'), 'w', encoding='utf-8', newline='\n') as fh:
        fh.write(json.dumps(index, ensure_ascii=False, sort_keys=True, indent=0) + '\n')
    write_catalog(index['sites'])
    return True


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
    by = {}
    for e in sites:
        cc = e.get('country') or ''
        if not re.match(r'^[A-Z]{2}$', cc):
            continue
        c = by.setdefault(cc, {'country': cc, 'sites': 0, 'bytes': 0})
        c['sites'] += 1
        if e['id'] not in shipped:
            c['bytes'] += int(e['bytes'])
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
    a = ap.parse_args()
    if a.scan_hours:
        return scan_hours()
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
