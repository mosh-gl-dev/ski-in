"""Contact sheets of what places really look like, from Wikimedia Commons: to read the colour of a cabin or the
shape of a station off a photo. The pictures are looked at and thrown away; nothing of them goes into the app.

  python -I -X utf8 tools/look.py out.png "Galzigbahn" "Hahnenkammbahn Kitzbühel" "@47.1290,10.2680"   (@ = round a place)
"""
import io, json, os, sys, tempfile, time, urllib.parse, urllib.request

from PIL import Image, ImageDraw, ImageFont

API = 'https://commons.wikimedia.org/w/api.php?'
UA = {'User-Agent': 'map-research-script/0.1'}
N = 4; W, H = 330, 240


def get(url):
    for k in range(4):
        try:
            return urllib.request.urlopen(urllib.request.Request(url, headers=UA), timeout=30).read()
        except Exception as e:
            if k == 3:
                return b''
            time.sleep(3 * (k + 1))


def find(q):
    """'@lat,lon[,m]' = what was photographed near a place; '=Name' = files whose name begins so; else the search."""
    p = {'action': 'query', 'format': 'json', 'prop': 'imageinfo', 'iiprop': 'url|mime', 'iiurlwidth': '330'}
    if q[0] == '@':
        c = q[1:].split(',')
        p.update(generator='geosearch', ggscoord=c[0] + '|' + c[1], ggsradius=c[2] if len(c) > 2 else '300', ggsnamespace='6', ggslimit='40')
    elif q[0] == '=':
        p.update(generator='allimages', gaiprefix=q[1:].replace(' ', '_'), gailimit='12')
    else:
        p.update(generator='search', gsrsearch=q + ' filetype:bitmap', gsrnamespace='6', gsrlimit='8')
    for k in range(4):
        d = json.loads(get(API + urllib.parse.urlencode(p)) or b'{"error": 1}')
        if 'error' not in d:
            break
        time.sleep(15 + 15 * k)             # (their search says it is busy: wait, do not push)
    out = sorted((d.get('query') or {}).get('pages', {}).values(), key=lambda x: (x['title'].startswith('File:Mapillary'), x.get('index', 0)))
    if q[0] == '@' and len(q.split(',')) > 3:
        out = [x for x in out if x['title'].startswith('File:Mapillary')]
    out = [(x['title'][5:], x['imageinfo'][0]['thumburl']) for x in out if x.get('imageinfo') and x['imageinfo'][0].get('thumburl') and 'svg' not in x['imageinfo'][0].get('mime', '')]
    if q[0] == '@' and len(out) > N:
        out = out[::max(1, len(out) // N)]  # (spread: the street photos come in long rows)
    return out[:N]


def main():
    sys.stdout.reconfigure(encoding='utf-8')
    out, qs = sys.argv[1], sys.argv[2:]
    rows = [(q, find(q), time.sleep(1.5)) for q in qs]
    rows = [(q, g) for q, g, _ in rows if g or print('nothing:', q)]
    f = ImageFont.truetype('arial.ttf', 14)
    sheet = Image.new('RGB', (N * W, max(1, len(rows)) * (H + 20)), (30, 30, 34)); dr = ImageDraw.Draw(sheet)
    for r, (q, got) in enumerate(rows):
        dr.text((4, r * (H + 20) + 2), '%s  |  %s' % (q, '  ;  '.join(t[:38] for t, _ in got) or 'NOTHING'), fill=(255, 230, 120), font=f)
        for c, (_t, u) in enumerate(got):
            b = get(u)
            try:
                im = Image.open(io.BytesIO(b)).convert('RGB')
            except Exception:
                continue
            im.thumbnail((W - 4, H)); sheet.paste(im, (c * W, r * (H + 20) + 20))
    sheet.save(out)


if __name__ == '__main__':
    main()
