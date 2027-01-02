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

The server also refreshes by itself (spec 12: "מתעדכן כל 30 דקות לאתר שיש בו גולשים וכל 3 שעות לשאר"), so the history
has a row for every day, also of a site nobody opened: `refresh()` is one pass, called once a minute from its own
thread (web.serve) when `auto` is on. It takes its calls from the same budget, so it can never go over it. All the
catalogue's sites every 3 hours are far more calls than the budget has in a day, so the slow interval is stretched to
what fits (`slow_ms`); each fetch asks for the 2 days before today too, and for up to 7 when one of the site's last
7 days has no row in the history or only a forecast of it (`Weather.past_days`: a new site, a server that was down,
days the budget was short). Open-Meteo counts a request of up to 2 weeks as one call, and 7 days back with the 7
ahead are exactly 2 weeks, so closing a hole costs no call. A hole older than 7 days stays: closing it would take
calls to another service (the archive), which the budget does not have.

`health()` is the weather line of the admin's health panel and `watch()` its alert (spec 12, "מדדי בריאות"). The other
lines of the panel are in skiin/admin.py (`Health`), which this module installs: the admin's live view and the
minute's tick already pass through here (`admin`, `watch`).

The fetcher is injected (`Weather(fetch=...)`): the tests never touch the network."""
import datetime
import json
import threading
import urllib.parse
import urllib.request

from .admin import Health
from .store import Err

FRESH_MS = 30 * 60_000            # spec 12: "לכל היותר פעם ב-30 דקות"
# Not in the spec. The server's own refresh takes a site with skiers this much before its copy is 30 minutes old. The
# passes are a minute apart, so a copy that is 29:59 old at one pass would otherwise wait for the next one, behind a
# slow pass and the other sites in it, and be older than the 31 minutes spec 12's check allows. A phone's own call
# (`get`) still fetches at 30 minutes only.
ACTIVE_EARLY_MS = 2 * 60_000
ACTIVE_DUE_MS = FRESH_MS - ACTIVE_EARLY_MS
FORECAST_DAYS = 7                 # spec 12: "תחזית ל-7 ימים"
TIMEOUT_S = 10                    # not in the spec
HISTORY_MAX_DAYS = 120            # not in the spec: one history answer covers a long holiday and more
FAIL_WAIT_MS = 60_000             # not in the spec: after a failed fetch the service is asked again only this much later
# Not in the spec. The call is public and has no account, and every site id is one outbound call: without a cap for
# the whole server, a loop over the catalogue's ids would spend the weather service's free allowance (it is counted by
# our one address) and every real page would lose its weather. (window in ms, calls out in it), well under that
# allowance; over any of them the last copy is served, and the service is not asked.
BUDGET = ((60_000, 60), (3_600_000, 600), (86_400_000, 5_000))
DAY_MS = 86_400_000
SLOW_MS = 3 * 3_600_000           # spec 12: "וכל 3 שעות לשאר" (a site without skiers), when the budget has room for it
# Not in the spec. The part of the day's budget (the last window of BUDGET) the server's own refresh of sites without
# skiers may use; the rest is for the sites with skiers (52 calls a day each when busy all day) and for phones
# opening a page. It is a ceiling, not a promise: the sites without skiers stop earlier when what is left of the day
# is needed by the sites that have skiers now (`Weather.reserve`).
IDLE_DAY_CALLS = 3_500
PASS_MAX = 30                     # not in the spec: calls out in one pass (a minute), half of the minute's budget
PASS_FAILS = 3                    # not in the spec: a pass stops after this many failures (the service is down)
IDLE_FAIL_WAIT_MS = 30 * 60_000   # not in the spec: a site without skiers whose fetch failed is tried again after this
PAST_DAYS = 2                     # not in the spec: days before today in each fetch, which close the history's rows
# Not in the spec: the most days before today in one fetch, asked only when the history has a hole in them. With the 7
# days of forecast it is 2 weeks, the longest request Open-Meteo counts as one call (more is counted as more).
PAST_MAX = 7
SKY_FROM, SKY_TO = 7, 18          # spec 12: "מצב השמיים לפי שעה מ-07:00 עד 18:00" (both hours included: 12 values)
HEALTH_OK_MS = 3_600_000          # spec 12, "מדדי בריאות", the weather line: "תקין" under an hour
HEALTH_FAULT_MS = 3 * 3_600_000   # "תקלה" over 3 hours
ALERT_AFTER_MS = 5 * 60_000       # spec 12: "מדד במצב תקלה במשך 5 דקות רצופות שולח למנהל הודעת דואר אחת"
ALERT_GAP_MS = 3_600_000          # "ולא יותר מהודעה אחת בשעה לאותו מדד"
HE_STATE = {'ok': 'תקין', 'slow': 'איטי', 'fault': 'תקלה'}
HE_METRIC = 'מזג אוויר'
HE_NO_ACTIVE = 'אין אתר פעיל'     # not in the spec: the line is then measured on the last fetch of any site
# Not in the spec: the line is not "תקין" and our own budget of calls out is used up, so the cause is on our side and
# not the weather service's. The state and the alert stay (the weather did stop); the note and the mail name the cause.
HE_BUDGET = 'מכסת הקריאות היוצאות נוצלה'
HE_BUDGET_MAIL = ' מכסת הקריאות היוצאות של השרת נוצלה: שירות מזג האוויר לא נשאל עד שהמכסה מתחדשת.'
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


def request_url(lat, lon, past_days=PAST_DAYS):
    q = {
        'latitude': '%.4f' % lat, 'longitude': '%.4f' % lon,
        'current': 'temperature_2m,weather_code,wind_speed_10m',
        'hourly': 'snowfall,snow_depth,weather_code',
        'daily': 'weather_code,temperature_2m_max,temperature_2m_min,snowfall_sum,wind_speed_10m_max',
        'timezone': 'auto', 'past_days': str(past_days), 'forecast_days': str(FORECAST_DAYS),
    }
    return URL + '?' + urllib.parse.urlencode(q)


def _num(v, nd=0):
    if isinstance(v, bool) or not isinstance(v, (int, float)):
        return None
    return int(round(v)) if nd == 0 else round(float(v), nd)


def _at(arr, i):
    return arr[i] if isinstance(arr, list) and 0 <= i < len(arr) else None


def parse(raw):
    """Open-Meteo's answer -> (the phone's answer without site and time, the daily rows up to today). A daily row of
    the history has `sky` too: the weather code of each hour from 07:00 to 18:00, or None when no hour has one."""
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
    at_hour = {h: i for i, h in enumerate(hours)}
    codes = hourly.get('weather_code')
    for i, day in enumerate(daily.get('time') or []):
        row = {'date': day, 'code': _num(_at(daily.get('weather_code'), i)),
               'tmin_c': _num(_at(daily.get('temperature_2m_min'), i)),
               'tmax_c': _num(_at(daily.get('temperature_2m_max'), i)),
               'snow_cm': _num(_at(daily.get('snowfall_sum'), i), 1),
               'wind_kmh': _num(_at(daily.get('wind_speed_10m_max'), i))}
        if day <= today:
            sky = [_num(_at(codes, at_hour.get('%sT%02d:00' % (day, h), -1))) for h in range(SKY_FROM, SKY_TO + 1)]
            history.append(dict(row, sky=sky if any(v is not None for v in sky) else None))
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
        store._add_column('weather_day', 'sky', 'TEXT')    # the hourly sky 07:00-18:00: JSON, 12 weather codes
        self.auto = False                                  # the server's own refresh: on in server.py, off in tests
        self.idle_day_calls = IDLE_DAY_CALLS
        self.idle_spent = [0, 0]                           # [which UTC day, calls out for sites without skiers]
        self.slow_said = None                              # the stretched interval already logged
        self.started = store.clock()
        self.notify = None                                 # (subject, text) -> None: the alert (skiin/alert.py)
        self.fault_seen = None                             # since when watch() sees "תקלה" without a break
        self.alerted = None                                # when the last alert went out
        self.locks = {}
        self.guard = threading.Lock()
        self.failed = {}                                   # site -> when its last fetch failed (ms)
        self.budget = BUDGET
        self.spent = {}                                    # window (ms) -> [which window, calls out in it]
        self.system = None                                 # the whole health panel (skiin/admin.py), set by install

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

    def _left(self, now, win):
        """The calls out still free in one window of the budget at `now`; None when the budget has no such window."""
        with self.guard:
            most = dict(self.budget).get(win)
            if most is None:
                return None
            k = self.spent.get(win)
            return most - (k[1] if k is not None and k[0] == now // win else 0)

    def budget_out(self, now):
        """True when a window of the budget is used up at `now`: no call goes out, whoever asks."""
        return any(self._left(now, win) <= 0 for win, _ in self.budget)

    def reserve(self, now, active_sites):
        """The calls the sites with skiers still need until the UTC day's window is over, if they keep their skiers
        all that time. The sites without skiers may not take the day's window below this, so they are the ones that
        give way when the day is short of calls. The day's total is not changed by it: every call still goes through
        `_may_fetch`. Not in the spec."""
        return -(-active_sites * (DAY_MS - now % DAY_MS) // ACTIVE_DUE_MS)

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
            text = self._pull(s, now)
            if text is None:
                if row:
                    return self._answer(s.id, row[0], row[1], True)
                raise Err(503, 'weather_unavailable', HE_NONE)
            return self._answer(s.id, now, text, False)

    def past_days(self, s, now):
        """How many days before today the next fetch of the site asks for: PAST_DAYS, and up to PAST_MAX when one of
        those days has no row in the history, or a row written before the day was over (a forecast of it). The same
        one call either way."""
        try:
            today = datetime.date.fromisoformat(s.local_day(now)[0])
            back = [(today - datetime.timedelta(days=k)).isoformat() for k in range(1, PAST_MAX + 1)]
            done = {day for day, t in self.st.q('SELECT day, t FROM weather_day WHERE site=? AND day>=? AND day<=?',
                                                s.id, back[-1], back[0]) if s.local_day(t)[0] > day}
            return max([PAST_DAYS] + [k for k, day in enumerate(back, 1) if day not in done])
        except Exception:                                  # noqa: BLE001 - the history cannot be read: the usual call
            return PAST_DAYS

    def _pull(self, s, now):
        """One call out for a site, and its answer stored: the copy and the history's rows. The text of the copy, or
        None when the call or its answer failed. The caller holds the site's lock and took the call from the budget."""
        try:
            body, history = parse(self.fetch(request_url(s.lat, s.lon, self.past_days(s, now))))
        except Exception as e:                             # noqa: BLE001 - the service is outside: any failure
            self.failed[s.id] = now
            self.log('weather %s: %s' % (s.id, type(e).__name__))
            return None
        text = json.dumps(body, ensure_ascii=False, separators=(',', ':'))
        try:
            with self.st.tx() as db:
                db.execute('INSERT OR REPLACE INTO weather_cache VALUES(?,?,?)', (s.id, now, text))
                for h in history:
                    # a later fetch replaces the day's numbers (today's are a forecast until the day is over); an
                    # answer without the day's hours leaves the sky it already has
                    db.execute('INSERT INTO weather_day(site, day, code, tmin, tmax, snow_cm, wind_kmh, t, sky) '
                               'VALUES(?,?,?,?,?,?,?,?,?) ON CONFLICT(site, day) DO UPDATE SET code=excluded.code, '
                               'tmin=excluded.tmin, tmax=excluded.tmax, snow_cm=excluded.snow_cm, '
                               'wind_kmh=excluded.wind_kmh, t=excluded.t, '
                               'sky=COALESCE(excluded.sky, weather_day.sky)',
                               (s.id, h['date'], h['code'], h['tmin_c'], h['tmax_c'], h['snow_cm'], h['wind_kmh'],
                                now, json.dumps(h['sky']) if h.get('sky') else None))
        except Exception as e:                             # noqa: BLE001 - a full volume, a locked file
            # The copy could not be kept, so for the server this fetch failed like one the service refused: the
            # site waits like after any failure (not asked again every minute), the pass counts it and goes on or
            # stops after PASS_FAILS, and nothing is raised into the refresh loop, whose alert must still run.
            self.failed[s.id] = now
            self.log('weather %s: store %s' % (s.id, type(e).__name__))
            return None
        self.failed.pop(s.id, None)
        return text

    # ------------------------------------------------------------------ the server's own refresh (spec 12)

    def active_sites(self):
        """Spec 12: "אתר שיש בו גולשים": a presence beacon in the last 10 minutes, the counter everyone sees."""
        return {sid for sid, n in self.st.counts_all().items() if n > 0 and sid in self.st.cat.by_id}

    def slow_ms(self, idle_sites):
        """The interval of a site without skiers: the spec's 3 hours, stretched until all of them fit the part of
        the day's budget that is theirs."""
        return max(SLOW_MS, -(-idle_sites * DAY_MS // max(1, self.idle_day_calls)))

    def _auto(self, s, fresh_ms, fail_wait_ms):
        """The refresh of one site: 'ok', 'fail', 'fresh' (a phone fetched it meanwhile), 'wait' (it failed a short
        while ago) or 'budget' (no call is left: nothing went out)."""
        with self._lock(s.id):
            now = self.st.clock()
            row = self.st.one('SELECT t FROM weather_cache WHERE site=?', s.id)
            if row and now - row[0] < fresh_ms:
                return 'fresh'
            if now - self.failed.get(s.id, -fail_wait_ms) < fail_wait_ms:
                return 'wait'
            if not self._may_fetch(now):
                return 'budget'
            return 'ok' if self._pull(s, now) is not None else 'fail'

    def refresh(self):
        """One pass, once a minute: the sites with skiers whose copy is nearly 30 minutes old (ACTIVE_DUE_MS), then
        the sites without, the oldest copy first, as many as their part of the budget gives this minute and only
        while the day's window keeps what the sites with skiers still need (`reserve`). Every call goes through the
        budget of `_may_fetch`, which phones share, so a pass can only use what is left. Returns {'active': calls
        that brought a copy, 'idle': the same, 'failed', 'slow_ms', 'reserve'}."""
        now = self.st.clock()
        by_id = self.st.cat.by_id
        active = self.active_sites()
        age = {r[0]: r[1] for r in self.st.q('SELECT site, t FROM weather_cache')}
        # from the whole catalogue, not from the sites without skiers at this minute: one steady interval
        out = {'active': 0, 'idle': 0, 'failed': 0, 'slow_ms': self.slow_ms(len(by_id)),
               'reserve': self.reserve(now, len(active))}
        if out['slow_ms'] != SLOW_MS and out['slow_ms'] != self.slow_said:
            self.slow_said = out['slow_ms']
            self.log('weather: %d sites every 3 hours do not fit %d calls a day: every %.1f hours instead'
                     % (len(by_id), self.idle_day_calls, out['slow_ms'] / 3_600_000))
        left = PASS_MAX

        def go(sid, kind, fresh_ms, fail_wait_ms):
            """False when the pass is over."""
            nonlocal left
            r = self._auto(by_id[sid], fresh_ms, fail_wait_ms)
            if r == 'budget':
                return False
            if r in ('ok', 'fail'):
                left -= 1
                if kind == 'idle':
                    self.idle_spent[1] += 1
                out[kind if r == 'ok' else 'failed'] += 1
            return left > 0 and out['failed'] < PASS_FAILS

        for sid in sorted(active, key=lambda x: (age.get(x, 0), x)):
            if sid in age and now - age[sid] < ACTIVE_DUE_MS:
                continue
            if not go(sid, 'active', ACTIVE_DUE_MS, FAIL_WAIT_MS):
                return out
        if self.idle_spent[0] != now // DAY_MS:
            self.idle_spent = [now // DAY_MS, 0]
        # twice the even pace, so a day's part is used also after a start with no copies, and never more than it
        per_pass = max(1, -(-2 * self.idle_day_calls // 1440))
        due = sorted((age.get(sid, 0), sid) for sid in by_id
                     if sid not in active and (sid not in age or now - age[sid] >= out['slow_ms']))
        n0 = self.idle_spent[1]
        for _, sid in due:
            if self.idle_spent[1] - n0 >= per_pass or self.idle_spent[1] >= self.idle_day_calls:
                break
            # the sites without skiers give way first: they start at 00:00 UTC, before anybody skis, and without
            # this they could leave the day's window too short for the sites with skiers and for phones, which
            # would then get no weather until the next UTC day
            day_left = self._left(now, DAY_MS)
            if day_left is not None and day_left <= out['reserve']:
                break
            if not go(sid, 'idle', out['slow_ms'], IDLE_FAIL_WAIT_MS):
                break
        return out

    # ------------------------------------------------------------------ the admin view: the column, the health line

    def health(self):
        """Spec 12, "מדדי בריאות": "מזג אוויר: ההבאה המוצלחת האחרונה לאתר פעיל": under an hour "תקין", under 3 hours
        "איטי", over them "תקלה". The last fetch that worked among the sites with skiers; with no such site (or none
        of them fetched yet) among all sites, since the server refreshes those too; with no copy at all, the start."""
        now = self.st.clock()
        age = {r[0]: r[1] for r in self.st.q('SELECT site, t FROM weather_cache')}
        with_skiers = self.active_sites()
        active = [age[sid] for sid in with_skiers if sid in age]
        last = max(active) if active else max(age.values()) if age else self.started
        gone = now - last
        state = 'ok' if gone < HEALTH_OK_MS else 'slow' if gone < HEALTH_FAULT_MS else 'fault'
        notes = [] if with_skiers else [HE_NO_ACTIVE]
        budget = state != 'ok' and self.budget_out(now)
        if budget:
            notes.append(HE_BUDGET)
        return {'key': 'weather', 'name': HE_METRIC, 'state': state, 'label': HE_STATE[state], 'last': last,
                'since': last + HEALTH_FAULT_MS if state == 'fault' else None,
                'note': ' · '.join(notes), 'budget': budget}

    def watch(self):
        """The alert, once a minute after `refresh`: "תקלה" for 5 minutes without a break sends one message, and
        not more than one an hour. True when one went out."""
        self.tick()
        now = self.st.clock()
        h = self.health()
        if h['state'] != 'fault':
            self.fault_seen = None
            return False
        if self.fault_seen is None:
            self.fault_seen = now
        if now - self.fault_seen < ALERT_AFTER_MS or (self.alerted is not None and now - self.alerted < ALERT_GAP_MS):
            return False
        self.alerted = now
        hours = (now - h['last']) / 3_600_000
        self.log('weather alert: no fetch for %.1f hours%s' % (hours, ' (budget used up)' if h['budget'] else ''))
        if self.notify:
            self.notify('Ski-In: תקלה במזג האוויר', 'ההבאה המוצלחת האחרונה של מזג האוויר הייתה לפני %.1f שעות.' % hours
                        + (HE_BUDGET_MAIL if h['budget'] else ''))
        return True

    def tick(self):
        """The minute's look of the whole health panel (skiin/admin.py: a sample of every line for its 24-hour graph,
        and the alert of the lines other than this one). Never raises: the weather loop must go on."""
        if self.system is None:
            return
        try:
            self.system.tick()
        except Exception as e:                             # noqa: BLE001 - keep the loop alive
            self.log('health tick: %s' % type(e).__name__)

    def admin(self, live):
        """Adds to the admin's live view (Store.admin_live) the "מזג האוויר עכשיו" column, from the kept copy only
        (the view never makes a call out), and the health line."""
        for row in live.get('sites') or []:
            r = self.st.one('SELECT t, body FROM weather_cache WHERE site=?', row['id'])
            now = (json.loads(r[1]).get('now') or {}) if r else {}
            row['weather'] = {'t': r[0], 'temp_c': now.get('temp_c'), 'code': now.get('code')} if r else None
        if self.system is None:
            live['health'] = [self.health()]
            return live
        return self.system.view(live)                      # every line of the panel, and the list's other columns

    @staticmethod
    def _answer(site, t, text, stale):
        out = json.loads(text)
        out.update({'site': site, 't': t, 'source': SOURCE, 'stale': stale})
        return out

    def history(self, site_id, start, end):
        s = self.site(site_id)
        if not (_is_day(start) and _is_day(end)) or end < start:
            raise Err(400, 'bad_range')
        try:
            d0, d1 = datetime.date.fromisoformat(start), datetime.date.fromisoformat(end)
        except ValueError:                                 # 2026-02-30
            raise Err(400, 'bad_range')
        # one answer holds the first HISTORY_MAX_DAYS days of the range, and the history has no day after the
        # site's today: the rows of those days, and the days among them that no fetch saw
        last = min(d1, datetime.date.fromisoformat(s.local_day(self.st.clock())[0]),
                   d0 + datetime.timedelta(days=HISTORY_MAX_DAYS - 1))
        rows = self.st.q('SELECT day, code, tmin, tmax, snow_cm, wind_kmh, sky, t FROM weather_day WHERE site=? '
                         'AND day>=? AND day<=? ORDER BY day LIMIT ?', s.id, start, last.isoformat(),
                         HISTORY_MAX_DAYS)
        have = {r[0] for r in rows}
        missing = [d for d in ((d0 + datetime.timedelta(days=k)).isoformat() for k in range((last - d0).days + 1))
                   if d not in have]
        # `final`: the row was written after the day was over at the site, so its numbers are what was measured
        # and not a forecast of the rest of the day
        return {'site': s.id, 'source': SOURCE, 'sky_from': SKY_FROM, 'sky_to': SKY_TO, 'missing': missing,
                'days': [{'date': r[0], 'code': r[1], 'tmin_c': _num(r[2]), 'tmax_c': _num(r[3]),
                          'snow_cm': r[4], 'wind_kmh': _num(r[5]),
                          'sky': json.loads(r[6]) if r[6] else None,
                          'final': s.local_day(r[7])[0] > r[0]} for r in rows]}

    # ------------------------------------------------------------------ HTTP: public site data, logged like anonymous

    def install(self, app):
        r = app.route
        r('GET', r'/v1/sites/(?P<site>[0-9a-f]{12})/weather', self.h_get, auth='quiet')
        r('GET', r'/v1/sites/(?P<site>[0-9a-f]{12})/weather/history', self.h_history, auth='quiet')
        # the whole health panel of the admin's live view: its lines come out through `admin`, its minute through
        # `watch`, and the 24 hours of one line through this call
        self.system = Health(app, self)
        r('GET', r'/admin/api/health/(?P<key>[a-z]{2,12})', self.h_health, auth='admin')

    def h_get(self, rq, site):
        return 200, self.get(site)

    def h_history(self, rq, site):
        return 200, self.history(site, rq.query.get('from') or '', rq.query.get('to') or '')

    def h_health(self, rq, key):
        out = self.system.graph(key)
        if out is None:
            raise Err(404, 'no_metric')
        return 200, out


def _is_day(s):
    return len(s) == 10 and s[4] == '-' and s[7] == '-' and s.replace('-', '').isdigit()
