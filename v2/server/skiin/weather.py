"""Weather per site (spec 12, "מזג אוויר": the state now and a 7-day forecast for each site, and a daily history).

The phone never asks a weather service itself: it asks this server by site id (`GET /v1/sites/<site>/weather`, no
account), and the server asks Open-Meteo (free, no key, CC BY 4.0: the app names it as the source) for the site's
centre from the catalogue. So no third party ever sees a phone, its address or its position, and our log has the
hour and the path only, as for every public call.

All sites together make a bounded number of outbound calls a minute, an hour and a day (`BUDGET`): the call is public,
so a loop over the site ids must not spend the weather service's allowance for everyone.

A site's answer is kept and served for 30 minutes (spec 12: "ולכל היותר פעם ב-30 דקות"); a fetch that fails serves
the last copy with its time and `stale: true`, so the phone shows its age. The daily summaries of every fetch are
kept as the site's history (spec 12: "היסטוריה: בלי הגבלה").

The fetcher is injected (`Weather(fetch=...)`): the tests never touch the network."""
import json
import threading
import urllib.parse
import urllib.request

from .store import Err

FRESH_MS = 30 * 60_000            # spec 12: "לכל היותר פעם ב-30 דקות"
FORECAST_DAYS = 7                 # spec 12: "תחזית ל-7 ימים"
TIMEOUT_S = 10                    # not in the spec
HISTORY_MAX_DAYS = 120            # not in the spec: one history answer covers a long holiday and more
FAIL_WAIT_MS = 60_000             # not in the spec: after a failed fetch the service is asked again only this much later
# Not in the spec. The call is public and has no account, and every site id is one outbound call: without a cap for
# the whole server, a loop over the catalogue's ids would spend the weather service's free allowance (it is counted by
# our one address) and every real page would lose its weather. (window in ms, calls out in it), well under that
# allowance; over any of them the last copy is served, and the service is not asked.
BUDGET = ((60_000, 60), (3_600_000, 600), (86_400_000, 5_000))
SOURCE = 'open-meteo'
URL = 'https://api.open-meteo.com/v1/forecast'
HE_NONE = 'אין נתוני מזג אוויר כרגע'   # not in the spec

SCHEMA = """
CREATE TABLE IF NOT EXISTS weather_cache(site TEXT PRIMARY KEY, t INTEGER NOT NULL, body TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS weather_day(site TEXT NOT NULL, day TEXT NOT NULL, code INTEGER, tmin REAL, tmax REAL,
  snow_cm REAL, wind_kmh REAL, t INTEGER NOT NULL, PRIMARY KEY(site, day));
"""


def fetch_url(url):
    """The real fetcher: a plain GET that names only the server program."""
    req = urllib.request.Request(url, headers={'User-Agent': 'SkiIn-server'})
    with urllib.request.urlopen(req, timeout=TIMEOUT_S) as r:
        return r.read()


def request_url(lat, lon):
    q = {
        'latitude': '%.4f' % lat, 'longitude': '%.4f' % lon,
        'current': 'temperature_2m,weather_code,wind_speed_10m',
        'hourly': 'snowfall,snow_depth',
        'daily': 'weather_code,temperature_2m_max,temperature_2m_min,snowfall_sum,wind_speed_10m_max',
        'timezone': 'auto', 'past_days': '1', 'forecast_days': str(FORECAST_DAYS),
    }
    return URL + '?' + urllib.parse.urlencode(q)


def _num(v, nd=0):
    if isinstance(v, bool) or not isinstance(v, (int, float)):
        return None
    return int(round(v)) if nd == 0 else round(float(v), nd)


def _at(arr, i):
    return arr[i] if isinstance(arr, list) and 0 <= i < len(arr) else None


def parse(raw):
    """Open-Meteo's answer -> (the phone's answer without site and time, the daily rows up to today)."""
    d = json.loads(raw.decode('utf-8') if isinstance(raw, bytes) else raw)
    cur = d.get('current') or {}
    hourly = d.get('hourly') or {}
    daily = d.get('daily') or {}
    now_time = str(cur.get('time') or '')
    today = now_time[:10]
    hours = hourly.get('time') or []
    hi = hours.index(now_time[:13] + ':00') if now_time[:13] + ':00' in hours else -1
    depth = _at(hourly.get('snow_depth'), hi)
    new24 = None
    if hi >= 0:
        falls = [x for x in (hourly.get('snowfall') or [])[max(0, hi - 23):hi + 1] if isinstance(x, (int, float))]
        new24 = round(sum(falls), 1) if falls else None
    now = {'temp_c': _num(cur.get('temperature_2m')), 'code': _num(cur.get('weather_code')),
           'wind_kmh': _num(cur.get('wind_speed_10m')),
           'snow_depth_cm': _num(depth * 100) if isinstance(depth, (int, float)) else None}
    days, history = [], []
    for i, day in enumerate(daily.get('time') or []):
        row = {'date': day, 'code': _num(_at(daily.get('weather_code'), i)),
               'tmin_c': _num(_at(daily.get('temperature_2m_min'), i)),
               'tmax_c': _num(_at(daily.get('temperature_2m_max'), i)),
               'snow_cm': _num(_at(daily.get('snowfall_sum'), i), 1),
               'wind_kmh': _num(_at(daily.get('wind_speed_10m_max'), i))}
        if day <= today:
            history.append(row)
        if day >= today and len(days) < FORECAST_DAYS:
            days.append(row)
    if now['code'] is None and not days:
        raise ValueError('no weather in the answer')
    return {'now': now, 'new_snow_24h_cm': new24, 'days': days, 'today': today}, history


class Weather:
    def __init__(self, store, fetch=None, log=print):
        self.st, self.log = store, log
        self.fetch = fetch or fetch_url
        store.db.executescript(SCHEMA)
        self.locks = {}
        self.guard = threading.Lock()
        self.failed = {}                                   # site -> when its last fetch failed (ms)
        self.budget = BUDGET
        self.spent = {}                                    # window (ms) -> [which window, calls out in it]

    def _may_fetch(self, now):
        """Takes one outbound call from the budget of every window; False, and nothing taken, when one is used up."""
        with self.guard:
            for win, most in self.budget:
                k = self.spent.get(win)
                if k is not None and k[0] == now // win and k[1] >= most:
                    return False
            for win, most in self.budget:
                k = self.spent.get(win)
                if k is None or k[0] != now // win:
                    k = self.spent[win] = [now // win, 0]
                k[1] += 1
            return True

    def _lock(self, site):
        with self.guard:
            return self.locks.setdefault(site, threading.Lock())

    def site(self, site_id):
        s = self.st.cat.by_id.get(str(site_id or ''))
        if s is None:
            raise Err(404, 'no_site')
        return s

    def get(self, site_id):
        s = self.site(site_id)
        with self._lock(s.id):                             # two phones opening the page fetch once
            row = self.st.one('SELECT t, body FROM weather_cache WHERE site=?', s.id)
            now = self.st.clock()
            if row and now - row[0] < FRESH_MS:
                return self._answer(s.id, row[0], row[1], False)
            # the service is down: every phone opening a page must not wait for it again (nor hammer it) for a minute
            if now - self.failed.get(s.id, -FAIL_WAIT_MS) < FAIL_WAIT_MS:
                if row:
                    return self._answer(s.id, row[0], row[1], True)
                raise Err(503, 'weather_unavailable', HE_NONE)
            # the whole server's budget of outbound calls is used up: the last copy with its age, and no call out.
            # Not marked as a failure of the site: the next window lets it through at once.
            if not self._may_fetch(now):
                if row:
                    return self._answer(s.id, row[0], row[1], True)
                raise Err(503, 'weather_unavailable', HE_NONE)
            try:
                body, history = parse(self.fetch(request_url(s.lat, s.lon)))
            except Exception as e:                         # noqa: BLE001 - the service is outside: any failure
                self.failed[s.id] = now
                self.log('weather %s: %s' % (s.id, type(e).__name__))
                if row:
                    return self._answer(s.id, row[0], row[1], True)
                raise Err(503, 'weather_unavailable', HE_NONE)
            self.failed.pop(s.id, None)
            text = json.dumps(body, ensure_ascii=False, separators=(',', ':'))
            with self.st.tx() as db:
                db.execute('INSERT OR REPLACE INTO weather_cache VALUES(?,?,?)', (s.id, now, text))
                for h in history:
                    db.execute('INSERT OR REPLACE INTO weather_day VALUES(?,?,?,?,?,?,?,?)',
                               (s.id, h['date'], h['code'], h['tmin_c'], h['tmax_c'], h['snow_cm'], h['wind_kmh'],
                                now))
            return self._answer(s.id, now, text, False)

    @staticmethod
    def _answer(site, t, text, stale):
        out = json.loads(text)
        out.update({'site': site, 't': t, 'source': SOURCE, 'stale': stale})
        return out

    def history(self, site_id, start, end):
        s = self.site(site_id)
        if not (_is_day(start) and _is_day(end)) or end < start:
            raise Err(400, 'bad_range')
        rows = self.st.q('SELECT day, code, tmin, tmax, snow_cm, wind_kmh FROM weather_day WHERE site=? AND day>=? '
                         'AND day<=? ORDER BY day LIMIT ?', s.id, start, end, HISTORY_MAX_DAYS)
        return {'site': s.id, 'source': SOURCE,
                'days': [{'date': r[0], 'code': r[1], 'tmin_c': _num(r[2]), 'tmax_c': _num(r[3]),
                          'snow_cm': r[4], 'wind_kmh': _num(r[5])} for r in rows]}

    # ------------------------------------------------------------------ HTTP: public site data, logged like anonymous

    def install(self, app):
        r = app.route
        r('GET', r'/v1/sites/(?P<site>[0-9a-f]{12})/weather', self.h_get, auth='quiet')
        r('GET', r'/v1/sites/(?P<site>[0-9a-f]{12})/weather/history', self.h_history, auth='quiet')

    def h_get(self, rq, site):
        return 200, self.get(site)

    def h_history(self, rq, site):
        return 200, self.history(site, rq.query.get('from') or '', rq.query.get('to') or '')


def _is_day(s):
    return len(s) == 10 and s[4] == '-' and s[7] == '-' and s.replace('-', '').isdigit()
