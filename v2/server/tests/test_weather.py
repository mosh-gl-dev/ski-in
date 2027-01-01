"""Weather through our server (spec 12, "מזג אוויר"): the site's centre goes to the weather service, never a phone;
an answer is kept 30 minutes; a failure serves the last copy with its age. The fetcher is a fake: no network.

    python -I -X utf8 -m unittest discover -s v2/server/tests -v
"""
import json
import unittest
import urllib.parse

import test_server as ts
from skiin import weather as wx

ISCHGL = ts.ISCHGL


def answer(today='2026-12-26', hour='10:00'):
    """A made-up Open-Meteo answer: yesterday and 7 days, 48 hours of snow (1 cm an hour up to now), depth 0.85 m."""
    days = ['2026-12-25', today] + ['2026-12-%02d' % d for d in range(27, 32)] + ['2027-01-01']
    hours = ['%sT%02d:00' % (d, h) for d in days[:2] for h in range(24)]
    now_i = hours.index('%sT%s' % (today, hour))
    return json.dumps({
        'utc_offset_seconds': 3600, 'timezone': 'Europe/Vienna',
        'current': {'time': '%sT%s' % (today, hour[:2] + ':15'), 'temperature_2m': -6.4, 'weather_code': 73,
                    'wind_speed_10m': 18.6},
        'hourly': {'time': hours, 'snowfall': [1.0 if i <= now_i else 0.0 for i in range(len(hours))],
                   'snow_depth': [0.85] * len(hours)},
        'daily': {'time': days, 'weather_code': [3, 73, 71, 0, 1, 2, 3, 45],
                  'temperature_2m_min': [-9.0, -8.2, -10, -12, -7, -5, -4, -3],
                  'temperature_2m_max': [-2.0, -3.6, -4, -6, -1, 0, 1, 2],
                  'snowfall_sum': [4.2, 12.6, 3, 0, 0, 0, 0.4, 0],
                  'wind_speed_10m_max': [20, 31.4, 25, 10, 8, 12, 15, 9]},
    }).encode('utf-8')


class Fake:
    def __init__(self):
        self.urls, self.fail, self.body = [], False, answer()

    def __call__(self, url):
        self.urls.append(url)
        if self.fail:
            raise OSError('down')
        return self.body


class Weather(ts.Base):
    def setUp(self):
        self.fake = Fake()
        self.app.weather.fetch = self.fake
        self.app.st.q('DELETE FROM weather_cache')
        self.app.weather.failed.clear()
        self.app.weather.spent.clear()
        self.app.weather.budget = wx.BUDGET

    def get(self, site=ISCHGL):
        return self.call('GET', '/v1/sites/%s/weather' % site)

    def test_1_answer(self):
        s, b = self.get()
        self.assertEqual(s, 200, b)
        self.assertEqual(b['now'], {'temp_c': -6, 'code': 73, 'wind_kmh': 19, 'snow_depth_cm': 85})
        self.assertEqual(b['new_snow_24h_cm'], 24.0)                   # the 24 hours up to now
        self.assertEqual([d['date'] for d in b['days']][:2], ['2026-12-26', '2026-12-27'])
        self.assertEqual(len(b['days']), wx.FORECAST_DAYS)
        self.assertEqual(b['days'][0], {'date': '2026-12-26', 'code': 73, 'tmin_c': -8, 'tmax_c': -4, 'snow_cm': 12.6,
                                        'wind_kmh': 31})
        self.assertEqual((b['site'], b['t'], b['source'], b['stale']), (ISCHGL, self.clock.t, 'open-meteo', False))

    def test_2_only_the_site_centre_leaves(self):
        self.get()
        q = urllib.parse.parse_qs(urllib.parse.urlsplit(self.fake.urls[0]).query)
        s = self.app.st.cat.by_id[ISCHGL]
        self.assertEqual((float(q['latitude'][0]), float(q['longitude'][0])), (round(s.lat, 4), round(s.lon, 4)))
        self.assertTrue(self.fake.urls[0].startswith(wx.URL + '?'))
        self.assertEqual(set(q), {'latitude', 'longitude', 'current', 'hourly', 'daily', 'timezone', 'past_days',
                                  'forecast_days'})

    def test_3_kept_30_minutes(self):
        t0 = self.clock.t
        try:
            self.get()
            self.clock.t += wx.FRESH_MS - 60_000
            self.get()
            self.assertEqual(len(self.fake.urls), 1)
            self.clock.t += 120_000
            s, b = self.get()
            self.assertEqual((len(self.fake.urls), b['t']), (2, self.clock.t))
        finally:
            self.clock.t = t0

    def test_4_failure(self):
        self.fake.fail = True
        t0 = self.clock.t
        try:
            s, b = self.get()
            self.assertEqual((s, b['error']), (503, 'weather_unavailable'))
            # the service is not asked again for a minute: no phone waits for it, and it is not hammered
            self.fake.fail = False
            n = len(self.fake.urls)
            self.assertEqual(self.get()[0], 503)
            self.assertEqual(len(self.fake.urls), n)
            self.clock.t += wx.FAIL_WAIT_MS
            t1 = self.clock.t
            self.assertEqual(self.get()[0], 200)
            self.clock.t += wx.FRESH_MS + 1
            self.fake.fail = True
            s, b = self.get()
            self.assertEqual((s, b['stale'], b['t']), (200, True, t1))   # the last copy, with its age
            self.clock.t += wx.FAIL_WAIT_MS
            self.fake.body = b'{"not": "weather"}'
            self.fake.fail = False
            s, b = self.get()
            self.assertEqual((s, b['stale']), (200, True))
        finally:
            self.clock.t = t0
            self.app.weather.failed.clear()
        self.assertEqual(self.get('ffffffffffff')[0], 404)

    def test_5_history(self):
        self.get()
        s, b = self.call('GET', '/v1/sites/%s/weather/history?from=2026-12-01&to=2026-12-31' % ISCHGL)
        self.assertEqual(s, 200, b)
        self.assertEqual([d['date'] for d in b['days']], ['2026-12-25', '2026-12-26'])   # past and today only
        self.assertEqual(b['days'][0]['snow_cm'], 4.2)
        self.assertEqual(self.call('GET', '/v1/sites/%s/weather/history?from=x&to=y' % ISCHGL)[0], 400)

    def test_6_logged_without_address(self):
        lines = []
        self.app.log = lines.append
        try:
            self.get()
        finally:
            self.app.log = lambda s: None
        self.assertTrue(lines and all(' anon /v1/sites/' in x for x in lines), lines)

    def test_7_one_budget_for_all_sites(self):
        """A loop over the site ids (the call is public) makes a bounded number of outbound calls."""
        w = self.app.weather
        w.budget = ((60_000, 2), (3_600_000, 3))
        sites = [x for x in self.app.st.cat.by_id if x != ISCHGL][:4]
        t0 = self.clock.t
        hour = 3_600_000
        t1 = self.clock.t = (t0 // hour + 1) * hour                           # the start of an hour: the windows are the clock's
        try:
            self.assertEqual(self.get()[0], 200)                              # Ischgl has a copy
            self.assertEqual(self.get(sites[0])[0], 200)
            s, b = self.get(sites[1])
            self.assertEqual((s, b['error'], len(self.fake.urls)), (503, 'weather_unavailable', 2))
            # a site with a copy that went old gets that copy, marked stale, and nothing goes out
            self.clock.t += wx.FRESH_MS + 1
            self.assertEqual(self.get(sites[1])[0], 200)                      # a new minute: the third of the hour
            s, b = self.get()
            self.assertEqual((s, b['stale'], b['t'], len(self.fake.urls)), (200, True, t1, 3))
            self.assertEqual(self.get(sites[2])[0], 503)                      # the hour is used up
            self.assertEqual(len(self.fake.urls), 3)
            # the refusal is not kept against the site: the next hour lets it through at once
            self.clock.t = t1 + hour
            self.assertEqual(self.get(sites[2])[0], 200)
            self.assertEqual(len(self.fake.urls), 4)
        finally:
            self.clock.t = t0
            w.budget = wx.BUDGET
            w.spent.clear()


if __name__ == '__main__':
    unittest.main()
