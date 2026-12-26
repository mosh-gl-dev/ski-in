"""The site catalogue the app ships (v2/app/src/main/assets/sites/sites.bin), read the way core/sites/SiteCatalog.kt
reads it, so the server and the phone agree on what "at a site" means (spec 10: the outline and 2 km)."""
import datetime
import math
import struct

EARTH_R_M = 6_371_000.0
M_PER_DEG = EARTH_R_M * math.pi / 180.0
MARGIN_M = 2_000.0          # Rules.SITE_MARGIN_KM
FLAT_SLACK_M = 500.0        # SiteCatalog.FLAT_SLACK_M


class Site:
    __slots__ = ('id', 'en', 'he', 'cc', 'lat', 'lon', 'polys', 'reach', 'kx')

    def __init__(self, sid, en, he, cc, lat, lon, polys):
        self.id, self.en, self.he, self.cc, self.lat, self.lon, self.polys = sid, en, he, cc, lat, lon, polys
        self.kx = math.cos(math.radians(lat)) * M_PER_DEG
        self.reach = max((math.hypot(x, y) for p in polys for x, y in p), default=0.0)

    def flat(self, lat, lon):
        dl = (lon - self.lon + 540.0) % 360.0 - 180.0
        return dl * self.kx, (lat - self.lat) * M_PER_DEG

    def centre_dist(self, lat, lon):
        x, y = self.flat(lat, lon)
        return math.hypot(x, y)

    def border_dist(self, lat, lon):
        """0 inside the outline, else metres to the nearest outline edge."""
        x, y = self.flat(lat, lon)
        best = float('inf')
        for p in self.polys:
            if len(p) >= 3 and _inside(p, x, y):
                return 0.0
            n = len(p)
            for i in range(n):
                ax, ay = p[i]
                bx, by = p[(i + 1) % n] if n > 1 else p[i]
                best = min(best, _seg_dist(x, y, ax, ay, bx, by))
        return best

    def at(self, lat, lon, margin=MARGIN_M):
        if self.centre_dist(lat, lon) > self.reach + margin + FLAT_SLACK_M:
            return False
        return self.border_dist(lat, lon) <= margin

    def utc_offset_min(self, t_ms):
        return utc_offset_min(self.cc[0] if self.cc else '', self.lon, t_ms)

    def local_day(self, t_ms):
        t = datetime.datetime.fromtimestamp(t_ms / 1000 + self.utc_offset_min(t_ms) * 60, datetime.timezone.utc)
        return t.strftime('%Y-%m-%d'), t.hour


def _inside(p, x, y):
    c, n = False, len(p)
    j = n - 1
    for i in range(n):
        xi, yi = p[i]
        xj, yj = p[j]
        if (yi > y) != (yj > y) and x < (xj - xi) * (y - yi) / (yj - yi) + xi:
            c = not c
        j = i
    return c


def _seg_dist(px, py, ax, ay, bx, by):
    dx, dy = bx - ax, by - ay
    L = dx * dx + dy * dy
    t = 0.0 if L == 0 else max(0.0, min(1.0, ((px - ax) * dx + (py - ay) * dy) / L))
    return math.hypot(px - ax - t * dx, py - ay - t * dy)


class Catalog:
    def __init__(self, sites):
        self.sites = sites
        self.by_id = {s.id: s for s in sites}

    @staticmethod
    def read(path):
        with open(path, 'rb') as fh:
            d = fh.read()
        if d[:4] != b'SKSC':
            raise ValueError('not a site catalogue: %s' % path)
        ver, n, unit = struct.unpack_from('>BiH', d, 4)
        # version 2 adds 8 bytes per site after the outline (km, lifts, low, top), which the server does not need
        if ver not in (1, 2):
            raise ValueError('unknown catalogue version %d' % ver)
        o, sites = 11, []
        for _ in range(n):
            sid = d[o:o + 6].hex()
            o += 6
            ln, = struct.unpack_from('>H', d, o)
            en = d[o + 2:o + 2 + ln].decode('utf-8')
            o += 2 + ln
            ln, = struct.unpack_from('>H', d, o)
            he = d[o + 2:o + 2 + ln].decode('utf-8')
            o += 2 + ln
            nc = d[o]
            cc = [d[o + 1 + 2 * k:o + 3 + 2 * k].decode('ascii') for k in range(nc)]
            o += 1 + 2 * nc
            la, lo, npoly = struct.unpack_from('>iiB', d, o)
            o += 9
            polys = []
            for _ in range(npoly):
                m = d[o]
                o += 1
                pts = struct.unpack_from('>%dh' % (2 * m), d, o)
                o += 4 * m
                polys.append([(pts[2 * k] * unit, pts[2 * k + 1] * unit) for k in range(m)])
            if ver >= 2:
                o += 8
            sites.append(Site(sid, en, he, cc, la / 1e5, lo / 1e5, polys))
        return Catalog(sites)

    def site_at(self, lat, lon):
        """Spec 10, rule 5: the site whose area holds the place; nearer outline, then nearer centre."""
        best, bb, bc = None, float('inf'), float('inf')
        for s in self.sites:
            c = s.centre_dist(lat, lon)
            if c > s.reach + MARGIN_M + FLAT_SLACK_M:
                continue
            b = s.border_dist(lat, lon)
            if b > MARGIN_M:
                continue
            if b < bb or (b == bb and c < bc):
                best, bb, bc = s, b, c
        return best


# ------------------------------------------------------------------ the site's clock
# "A day" of a site is a calendar day in its time zone (spec 12). The catalogue has countries, not zones, and the
# server stays free of a zone database: a table of standard offsets with the EU and North American summer rules.
# Countries with several zones (US, CA, RU, ...) use the longitude.

_EU = {'AD', 'AT', 'BA', 'BE', 'CH', 'CZ', 'DE', 'DK', 'ES', 'FR', 'HR', 'HU', 'IT', 'LI', 'LU', 'ME', 'MK', 'NL',
       'NO', 'PL', 'RS', 'SE', 'SI', 'SK', 'AL', 'XK', 'MC', 'SM'}
_EU2 = {'BG', 'FI', 'GR', 'RO', 'UA', 'LT', 'LV', 'EE', 'CY'}
_EU0 = {'GB', 'IE', 'PT', 'IS'}
_FIXED = {'JP': 540, 'KR': 540, 'KP': 540, 'CN': 480, 'TW': 480, 'AU': 600, 'NZ': 720, 'CL': -240, 'AR': -180,
          'GE': 240, 'AM': 240, 'AZ': 240, 'TR': 180, 'IR': 210, 'IL': 120, 'LB': 120, 'KZ': 300, 'KG': 360,
          'UZ': 300, 'IN': 330, 'PK': 300, 'MA': 60, 'ZA': 120, 'LS': 120, 'BY': 180}
_NA = {'US', 'CA'}


def _last_sunday(y, m):
    d = datetime.date(y, m + 1, 1) - datetime.timedelta(days=1) if m < 12 else datetime.date(y, 12, 31)
    return d - datetime.timedelta(days=(d.weekday() + 1) % 7)


def _nth_sunday(y, m, n):
    d = datetime.date(y, m, 1)
    d += datetime.timedelta(days=(6 - d.weekday()) % 7)
    return d + datetime.timedelta(weeks=n - 1)


def _utc(d, hour):
    return datetime.datetime(d.year, d.month, d.day, hour, tzinfo=datetime.timezone.utc).timestamp() * 1000


def utc_offset_min(cc, lon, t_ms):
    y = datetime.datetime.fromtimestamp(t_ms / 1000, datetime.timezone.utc).year
    if cc in _EU or cc in _EU2 or cc in _EU0:
        base = 60 if cc in _EU else 120 if cc in _EU2 else 0
        summer = _utc(_last_sunday(y, 3), 1) <= t_ms < _utc(_last_sunday(y, 10), 1)
        return base + (60 if summer else 0)
    if cc in _FIXED:
        return _FIXED[cc]
    base = int(round(lon / 15.0)) * 60
    if cc in _NA:
        start = _utc(_nth_sunday(y, 3, 2), 2) - base * 60_000
        end = _utc(_nth_sunday(y, 11, 1), 2) - (base + 60) * 60_000
        return base + (60 if start <= t_ms < end else 0)
    return base
