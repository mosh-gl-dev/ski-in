"""A site's lifts and runs drawn over the aerial photo, square by square: to check the map against the real earth.

  python -I -X utf8 v2/tools/site_vs_air.py <site id> <out dir> [--km 1.6] [--src auto|esri|at|ch|fr] [--only lifts]

For each square of the site that holds a lift or a run it writes <site>_<n>.jpg: the photo alone on the left, the same
photo with the map on the right (lifts yellow with their ends ringed and numbered, runs in their colour), and
<site>_index.json with the middle of each square and the lifts in it (number, id, name, OSM source).

Photos: Austria basemap.at (CC BY 4.0), Switzerland swisstopo SWISSIMAGE (open), France IGN (Licence Ouverte), elsewhere
the Esri World Imagery mosaic, which is for looking only: nothing of it goes into the app. The tiles are kept in
SKIIN_AIR_CACHE (default ~/SkiIn-data/air), outside the repo.
"""
import argparse, io, json, math, os, sys, time, urllib.request

from PIL import Image, ImageDraw, ImageFont

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__))))
SRC = os.path.join(ROOT, 'data-sources', 'sitedocs', 'src')
CACHE = os.environ.get('SKIIN_AIR_CACHE') or os.path.join(os.path.expanduser('~'), 'SkiIn-data', 'air')
TILES = {
    'esri': 'https://services.arcgisonline.com/ArcGIS/rest/services/World_Imagery/MapServer/tile/{z}/{y}/{x}',
    'at': 'https://mapsneu.wien.gv.at/basemap/bmaporthofoto30cm/normal/google3857/{z}/{y}/{x}.jpeg',
    'ch': 'https://wmts.geo.admin.ch/1.0.0/ch.swisstopo.swissimage/default/current/3857/{z}/{x}/{y}.jpeg',
    'fr': 'https://data.geopf.fr/wmts?SERVICE=WMTS&REQUEST=GetTile&VERSION=1.0.0&LAYER=ORTHOIMAGERY.ORTHOPHOTOS&STYLE=normal'
          '&FORMAT=image/jpeg&TILEMATRIXSET=PM&TILEMATRIX={z}&TILEROW={y}&TILECOL={x}',
}
RUN = {'novice': (60, 220, 90), 'easy': (70, 150, 255), 'intermediate': (255, 70, 70), 'advanced': (20, 20, 20),
       'expert': (20, 20, 20), 'freeride': (255, 150, 0), 'extreme': (255, 150, 0)}
Z = 17


def tile_xy(lat, lon, z=None):
    n = 2 ** (Z if z is None else z)          # (Z is read now: a caller may ask for a closer zoom)
    return (lon + 180) / 360 * n, (1 - math.asinh(math.tan(math.radians(lat))) / math.pi) / 2 * n


def tile(src, z, x, y):
    p = os.path.join(CACHE, src, str(z), str(x), '%d.jpg' % y)
    if not os.path.exists(p):
        os.makedirs(os.path.dirname(p), exist_ok=True)
        url = TILES[src].format(z=z, x=x, y=y)
        for n in range(3):
            try:
                raw = urllib.request.urlopen(urllib.request.Request(url, headers={'User-Agent': 'map-research-script/0.1'}), timeout=40).read()
                break
            except Exception as e:
                if n == 2:
                    return None
                time.sleep(1 + n)
        with open(p, 'wb') as f:
            f.write(raw)
    try:
        return Image.open(p).convert('RGB')
    except Exception:
        os.remove(p)
        return None


def photo(src, lat, lon, km, size):
    """The square of km by km around the point, size pixels wide, and the function from (lat, lon) to its pixels."""
    half = km * 500.0
    dlat = half / 111200.0
    dlon = half / (111320.0 * math.cos(math.radians(lat)))
    x0, y0 = tile_xy(lat + dlat, lon - dlon)
    x1, y1 = tile_xy(lat - dlat, lon + dlon)
    im = Image.new('RGB', (int((int(x1) - int(x0) + 1) * 256), int((int(y1) - int(y0) + 1) * 256)), (40, 40, 40))
    missing = 0
    for tx in range(int(x0), int(x1) + 1):
        for ty in range(int(y0), int(y1) + 1):
            t = tile(src, Z, tx, ty)
            if t is None:
                missing += 1
                continue
            im.paste(t.resize((256, 256)), ((tx - int(x0)) * 256, (ty - int(y0)) * 256))
    box = ((x0 - int(x0)) * 256, (y0 - int(y0)) * 256, (x1 - int(x0)) * 256, (y1 - int(y0)) * 256)
    im = im.crop(tuple(int(round(v)) for v in box)).resize((size, size), Image.LANCZOS)

    def px(q):                                   # (q is [lat, lon], as in the site's source)
        x, y = tile_xy(q[0], q[1])
        return (x - x0) / (x1 - x0) * size, (y - y0) / (y1 - y0) * size
    return im, px, missing


def blank(im):
    """A photo that is not there: one flat colour (outside the country of a national source)."""
    s = im.resize((24, 24)).getdata()
    lo = [min(p[i] for p in s) for i in range(3)]; hi = [max(p[i] for p in s) for i in range(3)]
    return max(h - l for h, l in zip(hi, lo)) < 12


def main():
    ap = argparse.ArgumentParser()
    ap.add_argument('site'); ap.add_argument('out')
    ap.add_argument('--km', type=float, default=1.6); ap.add_argument('--src', default='auto')
    ap.add_argument('--size', type=int, default=1000); ap.add_argument('--only', default='')
    ap.add_argument('--max', type=int, default=0, help='at most this many squares (the ones with most lifts)')
    a = ap.parse_args()
    d = json.load(open(os.path.join(SRC, a.site + '.skimap.json'), encoding='utf-8'))
    lifts, runs = d['lifts'], ([] if a.only == 'lifts' else d['runs'])
    lines = lambda o: [o['ll'] + o['ll'][:1]] if o['geom'] == 'Polygon' else [o['ll']]      # (a polygon is one ring)
    lat0, lon0, lat1, lon1 = d['bbox']
    country = a.src
    if country == 'auto':
        country = 'esri'
        try:
            idx = json.load(open(os.path.join(ROOT, 'v2', 'server', 'data', 'maps', 'index.json'), encoding='utf-8'))
            cc = {s['id']: s.get('country', '') for s in idx['sites']}.get(a.site, '')
            country = {'AT': 'at', 'CH': 'ch', 'FR': 'fr'}.get(cc, 'esri')
        except Exception:
            pass
    stepy = a.km * 0.85 / 111.2
    stepx = a.km * 0.85 / (111.32 * math.cos(math.radians((lat0 + lat1) / 2)))
    cells = {}
    for n, l in enumerate(lifts):
        for ln in lines(l):
            for q in ln:
                cells.setdefault((int((q[1] - lon0) / stepx), int((q[0] - lat0) / stepy)), [set(), 0])[0].add(n)
    for r in runs:
        for ln in lines(r):
            for q in ln:
                cells.setdefault((int((q[1] - lon0) / stepx), int((q[0] - lat0) / stepy)), [set(), 0])[1] += 1
    order = sorted(cells, key=lambda c: (-len(cells[c][0]), -cells[c][1]))
    if a.max:
        order = order[:a.max]
    os.makedirs(a.out, exist_ok=True)
    f = ImageFont.truetype('arial.ttf', 15)
    index = {'site': a.site, 'km': a.km, 'squares': []}
    for k, c in enumerate(sorted(order)):
        lon = lon0 + (c[0] + 0.5) * stepx; lat = lat0 + (c[1] + 0.5) * stepy
        src = country
        im, px, missing = photo(src, lat, lon, a.km, a.size)
        if src != 'esri' and (blank(im) or missing):           # (a border site: the neighbour's land is not in the national photo)
            src = 'esri'; im, px, missing = photo(src, lat, lon, a.km, a.size)
        over = im.copy(); dr = ImageDraw.Draw(over)
        for r in runs:
            col = RUN.get(r.get('difficulty'), (200, 200, 200))
            for ln in lines(r):
                p = [px(q) for q in ln]
                if any(-50 < x < a.size + 50 and -50 < y < a.size + 50 for x, y in p):
                    dr.line(p, fill=col, width=2)
        here = []
        for n, l in enumerate(lifts):
            for ln in lines(l):
                p = [px(q) for q in ln]
                if not any(0 < x < a.size and 0 < y < a.size for x, y in p):
                    continue
                dr.line(p, fill=(255, 235, 0), width=2)
                for q in (p[0], p[-1]):
                    dr.ellipse([q[0] - 7, q[1] - 7, q[0] + 7, q[1] + 7], outline=(255, 0, 255), width=2)
                m = p[len(p) // 2] if len(p) > 2 else ((p[0][0] + p[-1][0]) / 2, (p[0][1] + p[-1][1]) / 2)
                dr.text((m[0] + 6, m[1] - 8), str(n), fill=(255, 255, 0), font=f, stroke_width=2, stroke_fill=(0, 0, 0))
                if n not in [h['n'] for h in here]:
                    here.append({'n': n, 'id': l['id'], 'name': l.get('name') or l.get('ref') or '', 'type': l.get('liftType', ''),
                                 'src': l.get('src', []), 'status': l.get('status', '')})
        both = Image.new('RGB', (a.size * 2 + 10, a.size), 'white'); both.paste(im, (0, 0)); both.paste(over, (a.size + 10, 0))
        dd = ImageDraw.Draw(both)
        dd.text((6, 4), '%s #%d  %.5f, %.5f  %.1f km wide  photo: %s' % (a.site, k, lat, lon, a.km, src), fill=(255, 255, 255), font=f, stroke_width=2, stroke_fill=(0, 0, 0))
        bar = 100.0 / (a.km * 1000) * a.size
        dd.line([(20, a.size - 20), (20 + bar, a.size - 20)], fill=(255, 255, 255), width=4)
        dd.text((24, a.size - 42), '100 m', fill=(255, 255, 255), font=f, stroke_width=2, stroke_fill=(0, 0, 0))
        name = '%s_%d.jpg' % (a.site, k)
        both.save(os.path.join(a.out, name), quality=86)
        index['squares'].append({'n': k, 'file': name, 'lat': round(lat, 5), 'lon': round(lon, 5), 'photo': src, 'missing_tiles': missing, 'lifts': here})
    json.dump(index, open(os.path.join(a.out, a.site + '_index.json'), 'w', encoding='utf-8'), ensure_ascii=False, indent=1)
    print(a.site, len(index['squares']), 'squares,', len(lifts), 'lifts,', len(runs), 'runs ->', a.out)


if __name__ == '__main__':
    main()
