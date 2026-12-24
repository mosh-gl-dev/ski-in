"""A place from above, to check a site against the real one: the aerial photo of the French IGN (20 cm, Licence Ouverte;
outside France the Esri mosaic, for looking only), with a grid in metres and the lifts of the map drawn on it.

  python -I -X utf8 tools/look_air.py out.jpg 45.2980,6.5805 0.8 [key]      (middle, width in km, dossier of data-sources/research/<group>/in)
"""
import io, json, math, os, sys, urllib.request

from PIL import Image, ImageDraw, ImageFont

IGN = 'https://data.geopf.fr/wms-r?SERVICE=WMS&VERSION=1.3.0&REQUEST=GetMap&LAYERS=%s&STYLES=&CRS=EPSG:4326&BBOX=%f,%f,%f,%f&WIDTH=%d&HEIGHT=%d&FORMAT=image/jpeg'
ESRI = 'https://services.arcgisonline.com/arcgis/rest/services/World_Imagery/MapServer/export?bbox=%f,%f,%f,%f&bboxSR=3857&imageSR=3857&size=%d,%d&format=jpg&f=image'
ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))


def get(url):
    return Image.open(io.BytesIO(urllib.request.urlopen(urllib.request.Request(url, headers={'User-Agent': 'map-research-script/0.1'}), timeout=60).read())).convert('RGB')


def mercator(lon, lat):
    return lon * 111319.49079, 6378137.0 * math.log(math.tan(math.pi / 4 + math.radians(lat) / 2))


def main():
    out, mid, km = sys.argv[1], sys.argv[2], float(sys.argv[3])
    lat, lon = (float(v) for v in mid.split(','))
    S = 1000
    dy = km / 2 / 111.2; dx = km / 2 / (111.32 * math.cos(math.radians(lat)))
    im = get(IGN % ('ORTHOIMAGERY.ORTHOPHOTOS', lat - dy, lon - dx, lat + dy, lon + dx, S, S))
    if sum(1 for p in im.resize((40, 40)).get_flattened_data() if min(p) > 250) > 500:      # (white: not in France)
        # (in metres: a square asked for in degrees comes back squeezed)
        im = get(ESRI % (*mercator(lon - dx, lat - dy), *mercator(lon + dx, lat + dy), S, S))
    dr = ImageDraw.Draw(im); f = ImageFont.truetype('arial.ttf', 15)
    if len(sys.argv) > 4:
        d = next(json.load(open(p, encoding='utf-8')) for p in (os.path.join(ROOT, 'data-sources', 'research', g, 'in', sys.argv[4] + '.json') for g in ('it', 'fr')) if os.path.exists(p))
        px = lambda q: ((q[1] - lon + dx) / (2 * dx) * S, (lat + dy - q[0]) / (2 * dy) * S)
        for l in d['lifts']:
            a, b = px(l['a']), px(l['b'])
            dr.line([a, b], fill=(255, 40, 40), width=2)
            for q in (a, b):
                if 0 < q[0] < S and 0 < q[1] < S:
                    dr.ellipse([q[0] - 5, q[1] - 5, q[0] + 5, q[1] + 5], outline=(255, 240, 0), width=2)
                    dr.text((q[0] + 7, q[1] - 8), '%s' % (l['name'] or l['ref'] or l['type']), fill=(255, 255, 0), font=f, stroke_width=2, stroke_fill=(0, 0, 0))
    # the four corners in degrees, and a scale of a tenth of the width
    for x, y, la, lo in ((4, 4, lat + dy, lon - dx), (S - 170, S - 22, lat - dy, lon + dx)):
        dr.text((x, y), '%.5f, %.5f' % (la, lo), fill=(255, 255, 255), font=f, stroke_width=2, stroke_fill=(0, 0, 0))
    dr.line([(20, S - 20), (120, S - 20)], fill=(255, 255, 255), width=4); dr.text((24, S - 42), '%d m' % round(km * 100), fill=(255, 255, 255), font=f, stroke_width=2, stroke_fill=(0, 0, 0))
    im.save(out, quality=88)
    print(out)


if __name__ == '__main__':
    main()
