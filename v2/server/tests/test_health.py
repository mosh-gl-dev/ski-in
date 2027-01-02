"""The admin's health panel (spec 12, "מדדי בריאות"): a line for each metric with its thresholds, "אין תעבורה", the
24 hours of a line, one alert after 5 minutes of "תקלה" and not more than one an hour, and the live list's columns
of open questions and waiting map changes. No network, no mail: the disk and the mail are fakes.

    python -I -X utf8 -m unittest discover -s v2/server/tests -p test_health.py
"""
import collections
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import test_server as ts  # noqa: E402
from test_weather import Fake  # noqa: E402
from skiin import admin as admin_mod  # noqa: E402

ISCHGL = ts.ISCHGL
MIN, HOUR, DAY = 60_000, 3_600_000, 86_400_000
Usage = collections.namedtuple('Usage', 'total used free')


class Pure(unittest.TestCase):
    def test_median_and_grade(self):
        self.assertIsNone(admin_mod.median([]))
        self.assertEqual(admin_mod.median([5, 1, 3]), 3)
        self.assertEqual(admin_mod.median([4, 1, 3, 2]), 2.5)
        self.assertEqual([admin_mod.grade(v, 500, 2000) for v in (500, 501, 2000, 2001)],
                         ['ok', 'slow', 'slow', 'fault'])

    def test_the_spec_table_has_a_line_each(self):
        self.assertEqual([k for k, _ in admin_mod.METRICS],
                         ['up', 'latency', 'live', 'voice', 'weather', 'nightly', 'errors', 'disk'])


class Panel(ts.Base):
    def setUp(self):
        self.h = h = self.app.weather.system
        self.app.weather.fetch = Fake()
        self.t0 = self.clock.t
        st = self.app.st
        for t in ('live', 'presence', 'weather_cache', 'queue_log', 'map_queue', 'queue_extra', 'questions'):
            st.q('DELETE FROM ' + t)
        h.times.clear()
        h.voices.clear()
        h.samples.clear()
        h.fault.clear()
        h.alerted.clear()
        h.counts.clear()
        h.sampled = None
        h.disk = lambda path: Usage(100, 50, 50)
        self.sent = []
        h.notify = lambda subject, text: self.sent.append((subject, text))
        self.app.weather.notify = None
        self.app.weather.fault_seen = self.app.weather.alerted = None
        self.app.weather.started = self.clock.t            # the weather line: nothing to say for an hour
        self.addCleanup(self.restore)

    def restore(self):
        self.clock.t = self.t0
        self.h.disk = lambda path: Usage(100, 50, 50)

    def line(self, key):
        return [m for m in self.h.lines() if m['key'] == key][0]

    def state(self, key):
        m = self.line(key)
        return m['state'], m['note']

    # ------------------------------------------------------------------ the lines

    def test_1_not_measured_is_never_ok(self):
        self.assertEqual([m['key'] for m in self.h.lines()], [k for k, _ in admin_mod.METRICS])
        self.assertEqual(self.state('up'), ('none', 'נבדק משירות חיצוני'))
        self.assertEqual((self.line('latency')['state'], self.line('latency')['label']), ('none', 'לא נמדד'))
        self.assertEqual(self.state('voice')[0], 'none')

    def test_2_response_time(self):
        for ms, want in ((500, 'ok'), (2000, 'slow'), (2001, 'fault')):
            self.h.times.clear()
            for _ in range(3):
                self.h.took(ms)
            self.assertEqual(self.line('latency')['state'], want, ms)
        self.assertEqual(self.line('latency')['value'], 2001)
        self.clock.t += 5 * MIN                            # nothing in the last 5 minutes
        self.assertEqual(self.state('latency'), ('ok', 'אין תעבורה'))

    def test_3_location_delay(self):
        self.assertEqual(self.state('live'), ('ok', 'אין תעבורה'))
        now = self.clock.t
        for i, late in enumerate((2_000, 12_000, 40_000)):
            self.app.st.q('INSERT INTO live VALUES(?,?,?,?,?,?,?,?,?,?)', 'acc%d' % i, 'g', 47.0, 10.3, None,
                          now - late, 'ski', ISCHGL, '2026-12-26', now)
        m = self.line('live')
        self.assertEqual((m['state'], m['value'], m['unit']), ('slow', 12.0, 's'))   # the median of the three
        self.assertEqual(sorted(m), ['key', 'label', 'last', 'name', 'note', 'since', 'state', 'text', 'unit',
                                     'value'])            # a median only: no account, group or site
        self.app.st.q("DELETE FROM live WHERE account='acc0'")
        self.assertEqual(self.line('live')['state'], 'fault')           # 26 seconds
        self.app.st.q("UPDATE live SET t=recv+5000")                    # a phone's clock ahead of ours: no delay
        self.assertEqual(self.line('live')['state'], 'ok')
        self.clock.t += 5 * MIN
        self.assertEqual(self.state('live'), ('ok', 'אין תעבורה'))

    def test_4_voice(self):
        for ms, want in ((1000, 'ok'), (10_000, 'slow'), (10_001, 'fault')):
            self.h.voices.clear()
            self.h.voice_sent(ms)
            self.assertEqual(self.line('voice')['state'], want, ms)
        self.h.voices.clear()
        for i in range(20):                                # 1 of 20 failed: 5%, not more
            self.h.voice_sent(300, ok=i != 0)
        self.assertEqual(self.line('voice')['state'], 'ok')
        self.h.voice_sent(0, ok=False)                     # 2 of 21
        self.assertEqual(self.line('voice')['state'], 'fault')
        self.clock.t += 6 * MIN                            # the failures count for half an hour
        self.assertEqual(self.line('voice')['state'], 'fault')
        self.clock.t += 30 * MIN
        self.assertEqual(self.state('voice'), ('ok', 'אין תעבורה'))

    def test_5_error_rate(self):
        stats = self.app.stats
        self.assertEqual(self.state('errors'), ('ok', 'אין תעבורה'))
        for errors, want in ((1, 'ok'), (5, 'slow'), (6, 'fault')):
            self.h.counts.clear()
            self.h._count(self.clock.t)
            stats['req'] += 100
            stats['err'] += errors
            self.assertEqual(self.line('errors')['state'], want, errors)
        # only the last 5 minutes count
        for _ in range(6):
            self.clock.t += MIN
            self.h.tick()
        self.assertEqual(self.state('errors'), ('ok', 'אין תעבורה'))

    def test_6_free_storage(self):
        for free, want in ((31, 'ok'), (30, 'slow'), (10, 'slow'), (9, 'fault')):
            self.h.disk = lambda path, free=free: Usage(100, 100 - free, free)
            self.assertEqual(self.line('disk')['state'], want, free)
        self.assertEqual(self.line('disk')['text'], '9% פנוי')

        def broken(path):
            raise OSError('no volume')
        self.h.disk = broken                               # one line cannot be read: the others go on
        self.assertEqual(self.state('disk'), ('none', 'OSError'))
        self.assertEqual(len(self.h.lines()), len(admin_mod.METRICS))

    def test_7_nightly_map_update(self):
        st, now = self.app.st, self.clock.t
        self.assertEqual(self.line('nightly')['state'], 'ok')
        # approved an hour ago: its 03:00 has not come yet
        st.q('INSERT INTO map_queue VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)', 'it1', ISCHGL, 'name', 'r1', 'approved',
             None, now - HOUR, now - HOUR, now - HOUR, None, None, None, None, '{}')
        self.assertEqual(self.line('nightly')['state'], 'ok')
        # approved two days ago and still not published: the night's update is late
        st.q("UPDATE map_queue SET decided=? WHERE id='it1'", now - 2 * DAY)
        m = self.line('nightly')
        self.assertEqual((m['state'], m['value']), ('slow', 1))
        # a publish of the night failed at a site: "נכשל באתר אחד לפחות", for the 24 hours after it
        st.q('INSERT INTO queue_log VALUES(?,?,?,?,?,?,?)', now - HOUR, ISCHGL, 'it1', 'publish_failed', 'rules',
             None, None)
        self.assertEqual(self.line('nightly')['state'], 'fault')
        st.q('DELETE FROM map_queue')
        self.clock.t += DAY
        self.assertEqual(self.line('nightly')['state'], 'ok')

    def test_8_weather_line_is_the_weathers_own(self):
        m = self.line('weather')
        self.assertEqual((m['state'], m['name'], m['unit'], m['value']), ('ok', 'מזג אוויר', 'min', 0))
        self.clock.t += 3 * HOUR + MIN
        m = self.line('weather')
        self.assertEqual((m['state'], m['value'], m['since']), ('fault', 181, self.t0 + 3 * HOUR))

    # ------------------------------------------------------------------ the minute: graph and alert

    def test_9_alert_once_after_5_minutes_and_once_an_hour(self):
        """As spec 12's check of the weather line: one message after 5 minutes of "תקלה", still one at 30."""
        self.h.disk = lambda path: Usage(100, 95, 5)
        w = self.app.weather
        for minute in range(0, 66):
            w.watch()                                      # the minute of the weather thread runs the panel's too
            want = 0 if minute < 5 else 1 if minute < 65 else 2
            self.assertEqual(len(self.sent), want, minute)
            self.clock.t += MIN
        self.assertIn('נפח אחסון פנוי', self.sent[0][0])
        self.assertIn('5% פנוי', self.sent[0][1])
        self.assertEqual(self.line('disk')['since'], self.t0)
        # a break ends the count: 4 minutes of fault after it send nothing
        self.h.alerted.clear()
        self.h.disk = lambda path: Usage(100, 50, 50)
        self.h.tick()
        self.h.disk = lambda path: Usage(100, 95, 5)
        n = len(self.sent)
        for _ in range(5):
            self.h.tick()
            self.clock.t += MIN
        self.assertEqual(len(self.sent), n)
        self.assertEqual(self.h.tick(), ['disk'])

    def test_a_weather_fault_is_not_mailed_twice(self):
        self.clock.t += 4 * HOUR
        for _ in range(8):
            self.h.tick()
            self.clock.t += MIN
        self.assertEqual(self.sent, [])                    # the weather's own `watch` sends that one

    def test_b_24_hours_of_a_line(self):
        self.assertEqual(self.h.graph('disk')['samples'], [])
        self.assertIsNone(self.h.graph('nothing'))
        for minute in range(3):
            self.h.disk = lambda path, m=minute: Usage(100, 0, 40 - 15 * m)
            self.h.tick()
            self.h.tick()                                  # twice in a minute: one point
            self.clock.t += MIN
        g = self.h.graph('disk')
        self.assertEqual((g['unit'], g['to'] - g['from']), ('%', DAY))
        self.assertEqual(g['samples'], [[self.t0, 'ok', 40.0], [self.t0 + MIN, 'slow', 25.0],
                                        [self.t0 + 2 * MIN, 'slow', 10.0]])
        self.clock.t += DAY - MIN                          # the first two points are now older than 24 hours
        self.assertEqual(len(self.h.graph('disk')['samples']), 1)
        self.h.tick()
        self.assertEqual(len(self.h.samples['disk']), 2)   # ...and are dropped at the next point

    # ------------------------------------------------------------------ the admin's view over HTTP

    def cookie(self):
        code = admin_mod.totp(self.secret, self.clock.t / 1000)
        s, _, r = self.call('POST', '/admin/login', ('pw=correct+horse+1&code=' + code).encode(),
                            headers={'Content-Type': 'application/x-www-form-urlencoded'}, raw=True)
        self.assertEqual(s, 303)
        return {'Cookie': r.getheader('Set-Cookie').split(';')[0]}

    def test_c_live_view(self):
        st, now = self.app.st, self.clock.t
        st.presence(ISCHGL, 'health-test-pid')
        st.q('INSERT INTO questions VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)', 'q1', ISCHGL, 'closed', 'r1', None,
             '2026-12-26', 1, 1, now, now, now, now + HOUR, 'open', None, 'סגור?', '{}', None)
        st.q('INSERT INTO questions VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)', 'q2', ISCHGL, 'closed', 'r2', None,
             '2026-12-26', 1, 1, now, now, now, now - 1, 'open', None, 'סגור?', '{}', None)     # its time is over
        for i, status in enumerate(('waiting', 'ready', 'approved', 'published', 'rejected')):
            st.q('INSERT INTO map_queue VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?)', 'it%d' % i, ISCHGL, 'name', 'r%d' % i,
                 status, None, now, now, now, None, None, None, None, '{}')
        self.assertEqual(self.call('GET', '/admin/api/live')[0], 401)
        cookie = self.cookie()
        s, live = self.call('GET', '/admin/api/live', headers=cookie)
        self.assertEqual(s, 200, live)
        row = [x for x in live['sites'] if x['id'] == ISCHGL][0]
        self.assertEqual((row['questions'], row['pending'], row['weather']), (1, 3, None))
        self.assertEqual(live['summary']['questions'], 1)
        self.assertEqual([m['key'] for m in live['health']], [k for k, _ in admin_mod.METRICS])
        self.assertEqual({m['label'] for m in live['health']} - {'תקין', 'איטי', 'תקלה', 'לא נמדד'}, set())
        # the 24 hours of a line
        self.h.tick()
        s, g = self.call('GET', '/admin/api/health/disk', headers=cookie)
        self.assertEqual((s, g['key'], g['name'], len(g['samples'])), (200, 'disk', 'נפח אחסון פנוי', 1))
        self.assertEqual(self.call('GET', '/admin/api/health/disk')[0], 401)
        self.assertEqual(self.call('GET', '/admin/api/health/nothing', headers=cookie)[0], 404)
        for part in ('שאלות פתוחות', '<th>ממתינים</th>', 'id="hbars"', '/admin/api/health/', 'tag.none'):
            self.assertIn(part, admin_mod.LIVE_HTML)


if __name__ == '__main__':
    unittest.main()
