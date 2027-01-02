"""Map downloads per country (decision 123: "the download question, its size in MB, 'the countries I downloaded'").

The packs are built by v2/tools/build_map_packs.py into v2/server/data/maps/: <site>.doc.json.gz,
<site>.heights.json.gz (gzip -9, mtime 0) and index.json. They are public, OSM-derived data.

    GET /v1/maps/index              every map, grouped by country, with the size of each and of each country
    GET /v1/maps/<site>/doc         the site doc, gzip as stored (Content-Encoding: gzip)
    GET /v1/maps/<site>/heights     the ground heights, the same way
    GET /v1/maps/<site>/heights-light   the ground heights of the detail level "קלה": every second node of the
                                    same grid (LIGHT_EVERY), so a quarter of the nodes at twice the step

Detail levels (spec 10, rule 11: "לכל חבילה שתי רמות פירוט: קלה ... ומלאה"). The level "מלאה" is the doc and the
heights as packed; the level "קלה" is the same doc with the thinned heights. The thinned file is not stored: it is
made from the packed one on the first request (light_heights, the same function the pack builder sizes it with)
and kept in memory. The index gives three sizes per map and per country: "bytes" (doc + heights, the level "מלאה"),
"bytes_light" (doc + thinned heights, the level "קלה") and "bytes_addon" (the heights file alone: what a phone
that has the level "קלה" downloads to move to "מלאה").

A site with a published map version (decisions 95-97, skiin/mapversions.py) gets its published doc, never the
packed one: the server's map wins over the shipped one. Its version is then the sha1 of the published text and
X-Map-Version says the version number that GET /v1/site/<site>/map?version=N continues from.

All three are public site data: no account is read, and the request is logged like an anonymous one (the hour and
the path only), so nothing says who downloaded which country."""
import gzip
import hashlib
import json
import os
import re
import sys
import threading

from .store import Err

MAPS_DIR = os.path.join(os.path.dirname(os.path.dirname(os.path.abspath(__file__))), 'data', 'maps')
VERSION_HEX = 12             # not in the spec: the same short sha1 as v2/tools/build_map_packs.py
CACHE = 'no-cache'           # not in the spec: the phone keeps the file and asks again with If-None-Match
GZIP_LEVEL = 9               # a published doc is packed like the stored ones
LIGHT_EVERY = 2              # not in the spec: the level "קלה" keeps every second node, east and north (100 m -> 200 m)
LIGHT_PART = 'heights-light'


def light_heights(raw):
    """The `sitedoc-heights/1` text [raw] (bytes) with every LIGHT_EVERY-th node, as bytes of the same form (sorted
    keys, no spaces, a newline). The kept nodes are nodes of the full grid, so a height read at one of them is the
    same at both levels; between them the light grid is straight where the full one has detail. e0 and n0 stay; a
    grid whose last row or column falls between two kept nodes ends up to one full step shorter there (the reader
    repeats the edge). A grid too small to thin (under 2 nodes a side after it) is returned as it is. The phone does
    the same when a country moves from "מלאה" to "קלה" without a download (v2/core PackLevels.thin)."""
    import base64
    from array import array
    h = json.loads(raw)
    nx, ny, k = int(h['nx']), int(h['ny']), LIGHT_EVERY
    mx, my = (nx - 1) // k + 1, (ny - 1) // k + 1
    if mx < 2 or my < 2:
        return raw
    src = base64.b64decode(h['i16le_b64'])
    if len(src) != nx * ny * 2:
        raise ValueError('heights: %d bytes for %d x %d nodes' % (len(src), nx, ny))
    a = array('h')
    a.frombytes(src)
    little = sys.byteorder == 'little'
    if not little:
        a.byteswap()
    out = array('h')
    for j in range(0, (my - 1) * k + 1, k):
        out.extend(a[j * nx:j * nx + (mx - 1) * k + 1:k])
    if not little:
        out.byteswap()
    h.update(nx=mx, ny=my, step_m=int(h['step_m']) * k, i16le_b64=base64.b64encode(out.tobytes()).decode('ascii'))
    return (json.dumps(h, ensure_ascii=False, sort_keys=True, separators=(',', ':')) + '\n').encode('utf-8')


def light_gz(gz_bytes):
    """The packed light heights of the packed full heights [gz_bytes]: gzip -9, mtime 0, like every pack file."""
    return gzip.compress(light_heights(gzip.decompress(gz_bytes)), GZIP_LEVEL, mtime=0)


def _etag(v):
    return '"%s"' % v


def _matches(rq, tag):
    have = rq.headers.get('If-None-Match') or ''
    return have.strip() == '*' or tag in [x.strip() for x in have.split(',')]


class Maps:
    def __init__(self, versions=None, path=MAPS_DIR, log=print):
        self.versions, self.path, self.log = versions, path, log
        self.lock = threading.Lock()
        self.sites = {}                    # site -> index entry of the pack
        self._pub = {}                     # site -> (map version, gz bytes, version)
        self._hv = {}                      # (site, part) -> version of the heights file
        self._light = {}                   # site -> gz bytes of the thinned heights, made on the first request
        self._index = (None, None, None, None)   # (published key, body bytes, gzip of the body, etag)
        try:
            with open(os.path.join(path, 'index.json'), encoding='utf-8') as fh:
                for e in json.load(fh)['sites']:
                    self.sites[e['id']] = e
        except (OSError, ValueError, KeyError) as e:
            log('maps: no packs in %s (%s)' % (path, type(e).__name__))

    def has(self, site):
        return site in self.sites

    def _file(self, site, part):
        """The bytes of a packed file. [site] is a known id, so the name never comes from the request."""
        with open(os.path.join(self.path, '%s.%s.json.gz' % (site, part)), 'rb') as fh:
            return fh.read()

    def _published(self):
        """{site: version number} of the sites with a version after the shipped doc."""
        if self.versions is None:
            return {}
        rows = self.versions.st.q('SELECT site, MAX(v) FROM map_versions GROUP BY site HAVING MAX(v) > 1')
        return {s: int(v) for s, v in rows if s in self.sites}

    def _pub_doc(self, site, v):
        """(map version, gz bytes, version) of the published doc, packed once per version. The map version is the
        one of the text actually packed: a publish between reading [v] and reading the text gives the newer one, and
        X-Map-Version must name what was sent (else the phone replays a change its doc already holds)."""
        with self.lock:
            c = self._pub.get(site)
            if c and c[0] == v:
                return c
        vv, _, text = self.versions.current_text(site)
        raw = text.encode('utf-8')
        out = (vv, gzip.compress(raw, GZIP_LEVEL, mtime=0), hashlib.sha1(raw).hexdigest()[:VERSION_HEX])
        with self.lock:
            self._pub[site] = out
        return out

    def _heights_bytes(self, site):
        e = self.sites[site]
        return e['bytes'] - os.path.getsize(os.path.join(self.path, site + '.doc.json.gz'))

    def _light_file(self, site):
        """The packed thinned heights of [site], made once from the packed full ones."""
        with self.lock:
            data = self._light.get(site)
        if data is None:
            data = light_gz(self._file(site, 'heights'))
            with self.lock:
                self._light[site] = data
        return data

    def _light_heights_bytes(self, site):
        """The size of the thinned heights: the number the pack builder wrote in index.json ("bytes_light" is the
        doc and the thinned heights), or, for an index built before the levels, the size of the file made now."""
        e = self.sites[site]
        if 'bytes_light' in e:
            return int(e['bytes_light']) - (int(e['bytes']) - self._heights_bytes(site))
        return len(self._light_file(site))

    # ------------------------------------------------------------------ GET /v1/maps/index

    def index(self):
        """(body bytes, the body packed, etag). Rebuilt only when a published version changes."""
        pub = self._published()
        key = tuple(sorted(pub.items()))
        with self.lock:
            if self._index[0] == key:
                return self._index[1], self._index[2], self._index[3]
        countries = {}
        for sid in sorted(self.sites):
            e = dict(self.sites[sid])
            cc = e.pop('country', '') or ''
            e.pop('id')
            e = {'id': sid, **e, 'map_version': 1}
            hb, lb = self._heights_bytes(sid), self._light_heights_bytes(sid)
            doc = e['bytes'] - hb
            if sid in pub:
                mv, gz, ver = self._pub_doc(sid, pub[sid])
                doc = len(gz)
                e.update(version=ver, bytes=doc + hb, map_version=mv)
            e.update(bytes_light=doc + lb, bytes_addon=hb)
            c = countries.setdefault(cc, {'country': cc, 'sites': 0, 'bytes': 0, 'bytes_light': 0, 'bytes_addon': 0,
                                          'maps': []})
            c['sites'] += 1
            for k in ('bytes', 'bytes_light', 'bytes_addon'):
                c[k] += e[k]
            c['maps'].append(e)
        out = {'maps': 'skiin-maps/1', 'countries': [countries[k] for k in sorted(countries)],
               'sites': len(self.sites), 'bytes': sum(c['bytes'] for c in countries.values()),
               'bytes_light': sum(c['bytes_light'] for c in countries.values())}
        body = json.dumps(out, ensure_ascii=False, separators=(',', ':')).encode('utf-8')
        tag = _etag(hashlib.sha1(body).hexdigest()[:16])
        packed = gzip.compress(body, GZIP_LEVEL, mtime=0)
        with self.lock:
            self._index = (key, body, packed, tag)
        return body, packed, tag

    # ------------------------------------------------------------------ HTTP

    def install(self, app):
        r = app.route
        r('GET', r'/v1/maps/index', self.h_index, auth='quiet')
        r('GET', r'/v1/maps/(?P<site>[0-9a-f]{12})/(?P<part>doc|heights|heights-light)', self.h_file, auth='quiet')

    def h_index(self, rq):
        body, packed, tag = self.index()
        headers = {'ETag': tag, 'Cache-Control': CACHE, 'Vary': 'Accept-Encoding'}
        if _matches(rq, tag):
            return 304, b'', headers
        headers['Content-Type'] = 'application/json; charset=utf-8'
        if 'gzip' in (rq.headers.get('Accept-Encoding') or ''):     # ~50 KB of JSON, ~8 KB packed
            headers['Content-Encoding'] = 'gzip'
            return 200, packed, headers
        return 200, body, headers

    def h_file(self, rq, site, part):
        if site not in self.sites:
            raise Err(404, 'no_map')
        mv = 1
        if part == 'doc':
            pub = self._published().get(site)
            if pub:
                mv, data, ver = self._pub_doc(site, pub)
            else:
                data, ver = self._file(site, 'doc'), self.sites[site]['version']
        else:
            data = self._light_file(site) if part == LIGHT_PART else self._file(site, 'heights')
            ver = self._hv.get((site, part))
            if ver is None:                                                           # gz mtime 0: stable bytes
                ver = self._hv[(site, part)] = hashlib.sha1(data).hexdigest()[:VERSION_HEX]
        tag = _etag(ver)
        headers = {'ETag': tag, 'Cache-Control': CACHE, 'Accept-Ranges': 'bytes'}
        if part == 'doc':
            headers['X-Map-Version'] = str(mv)
        if _matches(rq, tag):
            return 304, b'', headers
        headers.update({'Content-Type': 'application/json; charset=utf-8', 'Content-Encoding': 'gzip'})
        return _ranged(rq, tag, data, headers)


RANGE = re.compile(r'^bytes=(\d{1,10})-(\d{0,10})$')


def _ranged(rq, tag, data, headers):
    """Spec 12: "an interrupted download continues from where it stopped". A Range of the stored gzip bytes (one
    range, "bytes=N-" or "bytes=N-M") answers 206; with If-Range it does so only while the ETag is the same, else
    the whole file again (the map changed meanwhile). A range past the end is 416."""
    rng = (rq.headers.get('Range') or '').strip()
    if not rng:
        return 200, data, headers
    if_range = (rq.headers.get('If-Range') or '').strip()
    m = RANGE.match(rng)
    if (if_range and if_range != tag) or not m:      # another version, or a range form not served: the whole file
        return 200, data, headers
    a = int(m.group(1))
    b = min(int(m.group(2)), len(data) - 1) if m.group(2) else len(data) - 1
    if a >= len(data) or b < a:
        return 416, b'', {'Content-Range': 'bytes */%d' % len(data), 'ETag': tag}
    return 206, data[a:b + 1], dict(headers, **{'Content-Range': 'bytes %d-%d/%d' % (a, b, len(data))})
