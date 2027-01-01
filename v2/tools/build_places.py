"""Builds the airports and big cities of Ski-In 2: v2/app/src/main/assets/places/places.bin.

    python -I -X utf8 v2/tools/build_places.py              (from the repo root)
    python -I -X utf8 v2/tools/build_places.py --refresh    (download the two sources again)

What it is for: the summary of a holiday tells the flights and the city nights around the ski days
("טסת מתל אביב (TLV) לאינסברוק (INN) · לילה באינסברוק"). core/trips/travel/Places.kt reads the file and
core/trips/travel/Travel.kt uses it. Nothing here is ever sent anywhere; the file is read on the phone only.

Sources, downloaded once into data-sources/places/ (big public downloads, not for git):
  airports.csv       OurAirports, public domain        https://davidmegginson.github.io/ourairports-data/airports.csv
  cities15000.zip    GeoNames, CC-BY 4.0               https://download.geonames.org/export/dump/cities15000.zip
GeoNames asks for credit. The About screen must show: "Cities: GeoNames (geonames.org), CC BY 4.0".

What is kept:
  airports   type large_airport or medium_airport, scheduled_service = yes, a three-letter IATA code.
             One per IATA code (a large one wins over a medium one, then the first in the file).
  cities     population >= MIN_CITY_POP.

The city an airport serves ("Tel Aviv" for TLV, "Milan" for MXP) is its OurAirports municipality matched to a
GeoNames city of the same country within MATCH_KM (any population of cities15000); when none matches, the big
city that weighs most within NEAR_KM (population / (km + 10)^2); when there is none, the municipality as it is.

The Hebrew name of a city: cities15000 has every alternate name in one column, without languages. Names in
Hebrew letters are taken, except those with vowel points or Yiddish ligatures (mostly old or Yiddish forms).
Of several, the one whose consonants sound most like the English name wins (skeleton()), then the one with
fewer alefs (זלצבורג over זאלצבורג, ליון over ליאן), then the longer one (ירושלים over ירושלם). A guess, never
checked by hand; a city without one shows its English name.

The file, all numbers big-endian (java.io.DataInputStream), read by core/trips/travel/Places.kt:

    "SKPL"  u8 version (1)  i32 number of airports  i32 number of cities
    per airport (sorted by IATA code):
      3 bytes        IATA code, ASCII
      i32 i32        latitude and longitude in 1e-5 degrees
      2 bytes        country, ISO 3166 alpha-2 ("XK" for Kosovo; "ZZ" when unknown)
      u8             flags: bit 0 = large_airport
      u8 + UTF-8     airport name (OurAirports), at most 255 bytes
      u8 + UTF-8     the city it serves, Latin letters
      u8 + UTF-8     the city it serves in Hebrew, empty when there is none
    per city (largest population first):
      i32 i32        latitude and longitude in 1e-5 degrees
      u32            population
      2 bytes        country, ISO 3166 alpha-2
      u8 + UTF-8     name (the GeoNames name when it is in Latin letters, else its ASCII name)
      u8 + UTF-8     name in Hebrew, empty when there is none
"""
import argparse
import csv
import difflib
import io
import math
import os
import re
import struct
import sys
import unicodedata
import urllib.request
import zipfile

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SRC = os.path.join(ROOT, 'data-sources', 'places')
OUT = os.path.join(ROOT, 'v2', 'app', 'src', 'main', 'assets', 'places', 'places.bin')
AIRPORTS_URL = 'https://davidmegginson.github.io/ourairports-data/airports.csv'
CITIES_URL = 'https://download.geonames.org/export/dump/cities15000.zip'

VERSION = 1
# A city is "big" from this many people. Smaller ones are only used to name the city of an airport.
MIN_CITY_POP = 100_000
# The municipality of an airport is looked for this far from it, km.
MATCH_KM = 60.0
# With no match, a big city this near names the airport, km.
NEAR_KM = 60.0
# The file must stay small: the app reads it whole.
MAX_BYTES = 1_500_000
EARTH_R_KM = 6371.0

HEBREW = re.compile('[\u05d0-\u05ea]')
POINTS = re.compile('[\u0591-\u05c7\u05f0-\u05f2]')
LATIN = re.compile('[A-Za-z]')


def download(url, path, refresh):
    if os.path.exists(path) and not refresh:
        return
    os.makedirs(os.path.dirname(path), exist_ok=True)
    print('downloading', url)
    req = urllib.request.Request(url, headers={'User-Agent': 'places-builder/1'})
    with urllib.request.urlopen(req, timeout=120) as r:
        data = r.read()
    tmp = path + '.part'
    with open(tmp, 'wb') as f:
        f.write(data)
    os.replace(tmp, path)


def km(lat1, lon1, lat2, lon2):
    p1, p2 = math.radians(lat1), math.radians(lat2)
    dp, dl = p2 - p1, math.radians(lon2 - lon1)
    h = math.sin(dp / 2) ** 2 + math.cos(p1) * math.cos(p2) * math.sin(dl / 2) ** 2
    return 2 * EARTH_R_KM * math.asin(min(1.0, math.sqrt(h)))


def fold(s):
    """Lower case, no accents, no punctuation: how two spellings of one name are compared."""
    s = unicodedata.normalize('NFKD', s)
    s = ''.join(c for c in s if not unicodedata.combining(c)).lower()
    return re.sub('[^a-z0-9]+', ' ', s).strip()


HE_SOUND = {
    'ב': 'b', 'ג': 'g', 'ד': 'd', 'ז': 'z', 'ט': 't', 'כ': 'k', 'ך': 'k', 'ל': 'l', 'מ': 'm', 'ם': 'm',
    'נ': 'n', 'ן': 'n', 'ס': 's', 'פ': 'p', 'ף': 'p', 'צ': 's', 'ץ': 's', 'ק': 'k', 'ר': 'r', 'ש': 's', 'ת': 't',
}
LATIN_PAIRS = [('sch', 's'), ('sh', 's'), ('ch', 'k'), ('kh', 'k'), ('ph', 'p'), ('th', 't'), ('ts', 's'), ('tz', 's'),
               ('ck', 'k'), ('qu', 'k'), ('ce', 'se'), ('ci', 'si'), ('x', 'ks')]
LATIN_SOUND = {'c': 'k', 'q': 'k', 'f': 'p', 'v': 'b', 'w': '', 'j': '', 'y': '', 'h': '',
               'a': '', 'e': '', 'i': '', 'o': '', 'u': ''}


def collapse(s):
    return re.sub(r'(.)\1+', r'\1', s)


def skeleton_he(s):
    return collapse(''.join(HE_SOUND.get(c, '') for c in s))


def skeleton_latin(s):
    s = fold(s).replace(' ', '')
    for a, b in LATIN_PAIRS:
        s = s.replace(a, b)
    return collapse(''.join(LATIN_SOUND.get(c, c) for c in s if c.isalpha()))


def hebrew_name(english, alternates):
    """The Hebrew name of a city among its alternate names, or '' (see the top of the file)."""
    cands = []
    for a in alternates:
        a = a.strip()
        if not a or not HEBREW.search(a) or POINTS.search(a) or LATIN.search(a):
            continue
        if a not in cands:
            cands.append(a)
    if not cands:
        return ''
    if len(cands) == 1:
        return cands[0]
    en = skeleton_latin(english)

    def score(a):
        return (difflib.SequenceMatcher(None, en, skeleton_he(a)).ratio(), -a.count('א'), len(a))

    return max(cands, key=score)


def utf8(s):
    """u8 length + UTF-8, cut at 255 bytes on a whole character."""
    b = s.encode('utf-8')
    if len(b) > 255:
        b = b[:255]
        while b:
            try:
                b.decode('utf-8')
                break
            except UnicodeDecodeError:
                b = b[:-1]
    return struct.pack('>B', len(b)) + b


def country(s):
    s = (s or '').strip().upper()
    return (s if re.fullmatch('[A-Z]{2}', s) else 'ZZ').encode('ascii')


def e5(v):
    return int(round(v * 1e5))


def read_cities(path):
    out = []
    with zipfile.ZipFile(path) as z:
        with io.TextIOWrapper(z.open('cities15000.txt'), encoding='utf-8') as f:
            for line in f:
                c = line.rstrip('\n').split('\t')
                if len(c) < 15:
                    continue
                try:
                    lat, lon, pop = float(c[4]), float(c[5]), int(c[14] or 0)
                except ValueError:
                    continue
                alts = [a for a in c[3].split(',') if a]
                # the GeoNames name keeps its accents ("Zürich"; the ASCII column says "Zuerich"); the ASCII
                # name only when the name is not in Latin letters
                latin = c[1] and all(not ch.isalpha() or 'LATIN' in unicodedata.name(ch, '') for ch in c[1])
                out.append({
                    'name': c[1] if latin else (c[2] or c[1]), 'utf8': c[1], 'alts': alts, 'lat': lat, 'lon': lon, 'pop': pop,
                    'cc': c[8], 'he': None,
                })
    return out


def he_of(city):
    if city['he'] is None:
        city['he'] = hebrew_name(city['name'], city['alts'])
    return city['he']


class Grid:
    """Cities by whole degree, for the searches around each airport."""

    def __init__(self, cities):
        self.cells = {}
        for c in cities:
            self.cells.setdefault((math.floor(c['lat']), math.floor(c['lon'])), []).append(c)

    def near(self, lat, lon, r_km):
        dlat = r_km / 111.0
        dlon = min(180.0, r_km / (111.0 * max(0.01, math.cos(math.radians(lat)))))
        out = []
        for a in range(math.floor(lat - dlat), math.floor(lat + dlat) + 1):
            for b in range(math.floor(lon - dlon), math.floor(lon + dlon) + 1):
                b = (b + 180) % 360 - 180
                for c in self.cells.get((a, b), ()):
                    d = km(lat, lon, c['lat'], c['lon'])
                    if d <= r_km:
                        out.append((d, c))
        return out


def read_airports(path):
    by_code = {}
    with open(path, encoding='utf-8', newline='') as f:
        for r in csv.DictReader(f):
            if r['type'] not in ('large_airport', 'medium_airport') or r['scheduled_service'] != 'yes':
                continue
            code = (r['iata_code'] or '').strip().upper()
            if not re.fullmatch('[A-Z]{3}', code):
                continue
            try:
                lat, lon = float(r['latitude_deg']), float(r['longitude_deg'])
            except ValueError:
                continue
            a = {'iata': code, 'name': r['name'].strip(), 'muni': (r['municipality'] or '').strip(), 'cc': r['iso_country'],
                 'lat': lat, 'lon': lon, 'large': r['type'] == 'large_airport'}
            old = by_code.get(code)
            if old is None or (a['large'] and not old['large']):
                by_code[code] = a
    return [by_code[k] for k in sorted(by_code)]


def city_of(a, grid):
    """(Latin, Hebrew) of the city an airport serves (see the top of the file)."""
    muni = fold(re.split(r'[,(/]', a['muni'])[0]) if a['muni'] else ''
    near = grid.near(a['lat'], a['lon'], max(MATCH_KM, NEAR_KM))
    if muni:
        hits = [c for d, c in near if d <= MATCH_KM and c['cc'] == a['cc']
                and (fold(c['name']) == muni or fold(c['utf8']) == muni or any(fold(x) == muni for x in c['alts'] if not HEBREW.search(x)))]
        if hits:
            c = max(hits, key=lambda c: c['pop'])
            return c['name'], he_of(c)
    big = [(c['pop'] / (d + 10.0) ** 2, c) for d, c in near if d <= NEAR_KM and c['pop'] >= MIN_CITY_POP]
    if big:
        c = max(big, key=lambda t: t[0])[1]
        return c['name'], he_of(c)
    return re.split(r'[,(]', a['muni'])[0].strip() if a['muni'] else '', ''


def main():
    ap = argparse.ArgumentParser(description=__doc__.split('\n')[0])
    ap.add_argument('--refresh', action='store_true', help='download the sources again')
    args = ap.parse_args()
    apath = os.path.join(SRC, 'airports.csv')
    cpath = os.path.join(SRC, 'cities15000.zip')
    download(AIRPORTS_URL, apath, args.refresh)
    download(CITIES_URL, cpath, args.refresh)

    cities = read_cities(cpath)
    grid = Grid(cities)
    airports = read_airports(apath)
    big = sorted((c for c in cities if c['pop'] >= MIN_CITY_POP), key=lambda c: (-c['pop'], c['name']))

    out = bytearray(b'SKPL')
    out += struct.pack('>Bii', VERSION, len(airports), len(big))
    he_airports = 0
    for a in airports:
        city, he = city_of(a, grid)
        he_airports += 1 if he else 0
        out += a['iata'].encode('ascii')
        out += struct.pack('>ii', e5(a['lat']), e5(a['lon']))
        out += country(a['cc'])
        out += struct.pack('>B', 1 if a['large'] else 0)
        out += utf8(a['name']) + utf8(city) + utf8(he)
    he_cities = 0
    for c in big:
        he = he_of(c)
        he_cities += 1 if he else 0
        out += struct.pack('>iiI', e5(c['lat']), e5(c['lon']), min(c['pop'], 0xFFFFFFFF))
        out += country(c['cc'])
        out += utf8(c['name']) + utf8(he)
    if len(out) > MAX_BYTES:
        raise SystemExit('places.bin would be %d bytes, more than %d' % (len(out), MAX_BYTES))
    os.makedirs(os.path.dirname(OUT), exist_ok=True)
    with open(OUT, 'wb') as f:
        f.write(out)
    print('airports %d (large %d, with a Hebrew city %d)' % (len(airports), sum(a['large'] for a in airports), he_airports))
    print('cities %d (with a Hebrew name %d)' % (len(big), he_cities))
    print('wrote %s: %d bytes' % (os.path.relpath(OUT, ROOT), len(out)))
    for code in ('TLV', 'INN', 'MUC', 'ZRH', 'MXP', 'BGY', 'LYS', 'VCE', 'GVA', 'SZG', 'FDH'):
        a = next((x for x in airports if x['iata'] == code), None)
        if a:
            print('  %s  %s -> %s' % (code, a['name'], ' / '.join(city_of(a, grid))))


if __name__ == '__main__':
    sys.exit(main())
