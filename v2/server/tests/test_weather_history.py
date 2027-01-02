"""The weather history closes its own holes (spec 12, "היסטוריה יומית ... מצב השמיים לפי שעה מ-07:00 עד 18:00"): a
fetch asks for up to 7 days back when the site's history lacks one of them, in the same one call, and the history
answer says which days it has no row for and which rows are final. The fetcher is a fake: no network. The sample
answers are made in the shape Open-Meteo documents for /v1/forecast (past_days + forecast_days, hourly and daily
arrays by local time); they are not copies of a real answer.

    python -I -X utf8 -m unittest discover -s v2/server/tests -p test_weather_history.py
"""
import datetime
import json
import os
import sys
import unittest
import urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import test_server as ts  # noqa: E402
from skiin import weather as wx  # noqa: E402

ISCHGL = ts.ISCHGL
HOUR, DAY = 3_600_000, 86_400_000
TODAY = datetime.date(2026, 12, 26)                    # the site's date at the tests' clock (10:00 there)


def day(k):
    """The site's date k days from the tests' today."""
    return (TODAY + datetime.timedelta(days=k)).isoformat()


def sample(today=0, past=wx.PAST_DAYS, hour=10):
    """An answer for `past` days back and 7 ahead: every hour's weather code is the hour itself, the day's code is
    the day of the month, the snow of a day is its day of the month in mm."""
    days = [day(today + k) for k in range(-past, wx.FORECAST_DAYS)]
    hours = ['%sT%02d:00' % (d, h) for d in days for h in range(24)]
    dom = [int(d[8:]) for d in days]
    return json.dumps({
        'utc_offset_seconds': 3600, 'timezone': 'Europe/Vienna',
        'current': {'time': '%sT%02d:15' % (day(today), hour), 'temperature_2m': -6.4, 'weather_code': 73,
                    'wind_speed_10m': 18.6},
        'hourly': {'time': hours, 'snowfall': [0.0] * len(hours), 'snow_depth': [0.85] * len(hours),
                   'weather_code': [int(t[11:13]) for t in hours]},
        'daily': {'time': days, 'weather_code': dom, 'temperature_2m_min': [-9.0] * len(days),
                  'temperature_2m_max': [-2.0] * len(days), 'snowfall_sum': [x / 10.0 for x in dom],
                  'wind_speed_10m_max': [20] * len(days)},
    }).encode('utf-8')


class Service:
    """The fake weather service: answers what the URL asks for (its past_days), at the tests' clock."""

    def __init__(self, clock, t0):
        self.clock, self.t0, self.urls = clock, t0, []

    def __call__(self, url):
        self.urls.append(url)
        q = urllib.parse.parse_qs(urllib.parse.urlsplit(url).query)
        gone = self.clock.t - self.t0 + 10 * HOUR          # ms since the site's midnight of TODAY
        return sample(today=gone // DAY, past=int(q['past_days'][0]), hour=gone % DAY // HOUR)

    def past(self):
        return [int(urllib.parse.parse_qs(urllib.parse.urlsplit(u).query)['past_days'][0]) for u in self.urls]


class History(ts.Base):
    def setUp(self):
        w = self.app.weather
        self.t0 = self.clock.t
        self.fake = Service(self.clock, self.t0)
        w.fetch = self.fake
        for t in ('weather_cache', 'weather_day'):
            self.app.st.q('DELETE FROM ' + t)
        w.failed.clear()
        w.spent.clear()
        w.budget = wx.BUDGET
        self.addCleanup(self.restore)

    def restore(self):
        self.clock.t = self.t0

    def fetch(self):
        s, b = self.call('GET', '/v1/sites/%s/weather' % ISCHGL)
        self.assertEqual(s, 200, b)
        return b

    def history(self, a, b):
        s, out = self.call('GET', '/v1/sites/%s/weather/history?from=%s&to=%s' % (ISCHGL, a, b))
        self.assertEqual(s, 200, out)
        return out

    def test_1_one_call_of_two_weeks_at_most(self):
        for past in (wx.PAST_DAYS, wx.PAST_MAX):
            q = urllib.parse.parse_qs(urllib.parse.urlsplit(wx.request_url(47.0, 10.3, past)).query)
            # Open-Meteo counts a request of more than 2 weeks as more than one call
            self.assertLessEqual(int(q['past_days'][0]) + int(q['forecast_days'][0]), 14)
        self.assertIn('past_days=%d&' % wx.PAST_DAYS, wx.request_url(47.0, 10.3) + '&')

    def test_2_a_new_site_gets_its_last_week(self):
        b = self.fetch()
        self.assertEqual(self.fake.past(), [wx.PAST_MAX])              # one call, 7 days back
        self.assertEqual(len(b['days']), wx.FORECAST_DAYS)             # the phone's answer is the same
        self.assertEqual(b['days'][0]['date'], day(0))
        h = self.history(day(-10), day(3))
        self.assertEqual([d['date'] for d in h['days']], [day(k) for k in range(-7, 1)])
        self.assertEqual([d['sky'] for d in h['days']], [list(range(7, 19))] * 8)
        self.assertEqual([d['final'] for d in h['days']], [True] * 7 + [False])   # today is still a forecast
        self.assertEqual(h['missing'], [day(-10), day(-9), day(-8)])   # before the week, and nothing after today
        self.assertEqual((h['sky_from'], h['sky_to']), (7, 18))

    def test_3_no_hole_asks_for_the_usual_days(self):
        self.fetch()
        self.clock.t += wx.FRESH_MS + 1
        self.fetch()
        self.assertEqual(self.fake.past(), [wx.PAST_MAX, wx.PAST_DAYS])

    def test_4_a_hole_is_closed_by_the_next_call(self):
        self.fetch()
        self.app.st.q('DELETE FROM weather_day WHERE site=? AND day=?', ISCHGL, day(-4))
        self.assertEqual(self.history(day(-5), day(-3))['missing'], [day(-4)])
        self.clock.t += wx.FRESH_MS + 1
        self.fetch()
        self.assertEqual(self.fake.past(), [wx.PAST_MAX, 4])           # as far back as the hole, not further
        h = self.history(day(-5), day(-3))
        self.assertEqual((h['missing'], [d['date'] for d in h['days']]), ([], [day(-5), day(-4), day(-3)]))
        self.assertEqual(len(self.fake.urls), 2)                       # no call beyond the two fetches

    def test_5_days_without_a_fetch(self):
        """The server was down (or the budget short) for 4 days: the row of the last day it saw is a forecast of
        that day, and 3 days have no row. The first fetch after it closes them all."""
        self.fetch()
        self.clock.t += 4 * DAY
        self.assertEqual(self.history(day(0), day(4))['missing'], [day(1), day(2), day(3), day(4)])
        self.assertFalse(self.history(day(0), day(0))['days'][0]['final'])
        self.fetch()
        self.assertEqual(self.fake.past()[-1], 4)                      # back to the day whose row was a forecast
        h = self.history(day(0), day(4))
        self.assertEqual(h['missing'], [])
        self.assertEqual([d['final'] for d in h['days']], [True] * 4 + [False])
        self.assertEqual([d['snow_cm'] for d in h['days']], [2.6, 2.7, 2.8, 2.9, 3.0])

    def test_6_a_hole_older_than_a_week_stays(self):
        self.fetch()
        self.clock.t += 10 * DAY
        self.fetch()
        self.assertEqual(self.fake.past()[-1], wx.PAST_MAX)
        self.assertEqual(self.history(day(0), day(10))['missing'], [day(1), day(2)])

    def test_7_the_answer_keeps_its_old_shape(self):
        self.fetch()
        h = self.history(day(0), day(0))
        self.assertEqual((h['site'], h['source']), (ISCHGL, 'open-meteo'))
        d = h['days'][0]
        self.assertEqual({k: d[k] for k in ('date', 'code', 'tmin_c', 'tmax_c', 'snow_cm', 'wind_kmh')},
                         {'date': day(0), 'code': 26, 'tmin_c': -9, 'tmax_c': -2, 'snow_cm': 2.6, 'wind_kmh': 20})
        for bad in ('from=2026-02-30&to=2026-03-01', 'from=2026-12-27&to=2026-12-26', 'from=x&to=y'):
            self.assertEqual(self.call('GET', '/v1/sites/%s/weather/history?%s' % (ISCHGL, bad))[0], 400, bad)
        # a long range: the rows and the missing days of the first 120 days only
        far = self.history('2026-01-01', day(0))
        self.assertEqual(len(far['missing']) + len(far['days']), wx.HISTORY_MAX_DAYS)

    def test_8_a_history_that_cannot_be_read_asks_as_usual(self):
        class Broken:
            id, lat, lon = ISCHGL, 47.0, 10.3

            def local_day(self, t):
                raise ValueError('no clock')
        self.assertEqual(self.app.weather.past_days(Broken(), self.clock.t), wx.PAST_DAYS)


if __name__ == '__main__':
    unittest.main()
