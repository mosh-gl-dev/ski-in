"""The server refreshes the weather by itself (spec 12: every 30 minutes a site with skiers, every 3 hours the rest,
as far as the budget of calls out allows), keeps the hourly sky in the history, shows the weather now in the admin's
live view and raises the alert after 3 hours without a fetch. The fetcher and the mail service are fakes: no network.

    python -I -X utf8 -m unittest discover -s v2/server/tests -v
"""
import json
import os
import sqlite3
import sys
import unittest
import urllib.parse

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import test_server as ts  # noqa: E402
from test_weather import Fake, answer  # noqa: E402
from skiin import admin as admin_mod  # noqa: E402
from skiin import alert as alert_mod  # noqa: E402
from skiin import weather as wx  # noqa: E402
from skiin import web as web_mod  # noqa: E402

ISCHGL = ts.ISCHGL
MIN, HOUR = 60_000, 3_600_000


def answer_with_sky():
    """The made-up answer with a weather code for every hour: the hour of the day itself."""
    d = json.loads(answer())
    d['hourly']['weather_code'] = [int(t[11:13]) for t in d['hourly']['time']]
    return json.dumps(d).encode('utf-8')


class Auto(ts.Base):
    def setUp(self):
        w = self.app.weather
        self.fake = Fake()
        w.fetch = self.fake
        for t in ('weather_cache', 'weather_day', 'presence'):
            self.app.st.q('DELETE FROM ' + t)
        w.failed.clear()
        w.spent.clear()
        w.budget = wx.BUDGET
        w.idle_day_calls = wx.IDLE_DAY_CALLS
        w.idle_spent = [0, 0]
        w.fault_seen = w.alerted = None
        self.sent = []
        w.notify = lambda subject, text: self.sent.append((subject, text))
        self.t0 = self.clock.t
        self.addCleanup(self.restore)

    def restore(self):
        self.clock.t = self.t0
        self.app.weather.idle_day_calls = wx.IDLE_DAY_CALLS
        self.app.weather.budget = wx.BUDGET

    def skier(self, site=ISCHGL):
        """A presence beacon now: the site has skiers for the next 10 minutes."""
        self.app.st.q('DELETE FROM presence')
        self.app.st.presence(site, 'auto-test-pid')

    def copy_t(self, site=ISCHGL):
        r = self.app.st.one('SELECT t FROM weather_cache WHERE site=?', site)
        return r[0] if r else None

    # ------------------------------------------------------------------ the refresh

    def test_1_a_site_with_skiers_every_30_minutes(self):
        """Spec 12's check: "שעת העדכון של מזג האוויר אינה ישנה מ-31 דקות בשום בדיקה במשך 3 שעות"."""
        w = self.app.weather
        w.idle_day_calls = 0                               # only the sites with skiers in this test
        for minute in range(181):
            if minute % 5 == 0:
                self.skier()
            w.refresh()
            self.assertLessEqual(self.clock.t - self.copy_t(), 31 * MIN, minute)
            self.clock.t += MIN
        self.assertEqual(len(self.fake.urls), 7)           # at 0, 28, ... 168 minutes: never more often
        self.assertEqual({urllib.parse.parse_qs(urllib.parse.urlsplit(u).query)['latitude'][0]
                          for u in self.fake.urls}, {'%.4f' % self.lat})

    def test_2_no_skiers_no_30_minute_refresh(self):
        w = self.app.weather
        self.skier()
        w.refresh()
        n = len([u for u in self.fake.urls if '%.4f' % self.lat in u])
        self.clock.t += 45 * MIN                           # the beacon is older than 10 minutes: no skiers now
        w.idle_day_calls = 0
        w.refresh()
        self.assertEqual(len([u for u in self.fake.urls if '%.4f' % self.lat in u]), n)

    def test_3_the_slow_interval_fits_the_budget(self):
        w = self.app.weather
        sites = len(self.app.st.cat.by_id)
        self.assertEqual(w.slow_ms(10), wx.SLOW_MS)        # a small catalogue: the spec's 3 hours
        slow = w.slow_ms(sites)
        # all the catalogue every 3 hours is more than the day's budget, so the interval is stretched...
        self.assertGreater(sites * (wx.DAY_MS // wx.SLOW_MS), wx.BUDGET[-1][1])
        self.assertGreater(slow, wx.SLOW_MS)
        self.assertLessEqual(sites * wx.DAY_MS / slow, wx.IDLE_DAY_CALLS)
        self.assertLess(wx.IDLE_DAY_CALLS, wx.BUDGET[-1][1])               # room left for skiers' sites and phones
        # ...and stays under the days each fetch looks back, so the daily history has no holes
        self.assertLess(slow, wx.PAST_DAYS * wx.DAY_MS)
        self.assertLessEqual(wx.PASS_MAX, wx.BUDGET[0][1])

    def test_4_a_day_of_passes_stays_in_the_budget_and_reaches_every_site(self):
        w = self.app.weather
        sites = len(self.app.st.cat.by_id)
        slow = w.slow_ms(sites)
        self.clock.t = (self.t0 // wx.DAY_MS + 1) * wx.DAY_MS              # the start of a UTC day
        start = self.clock.t
        per_day, per_hour, most_minute = {}, {}, 0
        for minute in range(26 * 60):
            n0 = len(self.fake.urls)
            w.refresh()
            n = len(self.fake.urls) - n0
            most_minute = max(most_minute, n)
            per_day[self.clock.t // wx.DAY_MS] = per_day.get(self.clock.t // wx.DAY_MS, 0) + n
            per_hour[self.clock.t // HOUR] = per_hour.get(self.clock.t // HOUR, 0) + n
            self.clock.t += MIN
        self.assertLessEqual(most_minute, wx.BUDGET[0][1])
        self.assertLessEqual(max(per_hour.values()), wx.BUDGET[1][1])
        self.assertLessEqual(max(per_day.values()), wx.IDLE_DAY_CALLS)
        rows = self.app.st.q('SELECT site, t FROM weather_cache')
        self.assertEqual(len(rows), sites)                                 # every site of the catalogue has a copy
        self.assertGreater(min(r[1] for r in rows), start)
        # no copy is older than the interval (and a few minutes of queue): the history gets every day
        self.assertLessEqual(self.clock.t - min(r[1] for r in rows), slow + 30 * MIN)
        days = self.app.st.one('SELECT COUNT(DISTINCT site) FROM weather_day')[0]
        self.assertEqual(days, sites)

    def test_5_never_over_the_budget(self):
        """The refresh takes its calls from the budget phones use: a used-up window stops it, and nothing goes out."""
        w = self.app.weather
        w.budget = ((MIN, 2), (HOUR, 5))
        self.clock.t = (self.t0 // HOUR + 1) * HOUR
        self.skier()
        for minute in range(20):
            n0 = len(self.fake.urls)
            w.refresh()
            self.assertLessEqual(len(self.fake.urls) - n0, 2)
            self.clock.t += MIN
        self.assertEqual(len(self.fake.urls), 5)
        self.assertIsNotNone(self.copy_t())                # the site with skiers went first

    def test_6_a_service_that_is_down_is_not_hammered(self):
        w = self.app.weather
        self.fake.fail = True
        self.skier()
        out = w.refresh()
        # the site with skiers first, then the others; the pass stops at the third failure
        self.assertEqual((out['active'], out['idle'], out['failed']), (0, 0, wx.PASS_FAILS))
        self.assertEqual(len(self.fake.urls), wx.PASS_FAILS)
        self.assertIn('%.4f' % self.lat, self.fake.urls[0])
        first = set(w.failed) - {ISCHGL}
        self.assertEqual(len(first), wx.PASS_FAILS - 1)
        self.app.st.q('DELETE FROM presence')
        self.clock.t += MIN
        w.refresh()
        # a site without skiers that failed waits 30 minutes: the next pass tried other sites
        self.assertEqual(len(self.fake.urls), 2 * wx.PASS_FAILS)
        self.assertEqual(len(w.failed), 2 * wx.PASS_FAILS)
        self.fake.fail = False
        self.clock.t += wx.IDLE_FAIL_WAIT_MS
        out = w.refresh()
        self.assertGreater(out['idle'], 0)
        self.assertEqual(out['failed'], 0)
        for sid in first:                                  # never fetched, so the first in line once the wait is over
            self.assertIsNotNone(self.copy_t(sid))

    # ------------------------------------------------------------------ the hourly sky in the history

    def test_7_hourly_sky_in_the_history(self):
        self.fake.body = answer_with_sky()
        self.assertEqual(self.call('GET', '/v1/sites/%s/weather' % ISCHGL)[0], 200)
        q = urllib.parse.parse_qs(urllib.parse.urlsplit(self.fake.urls[0]).query)
        self.assertIn('weather_code', q['hourly'][0].split(','))
        self.assertEqual(q['past_days'], [str(wx.PAST_MAX)])    # a site without history: as far back as one call goes
        s, b = self.call('GET', '/v1/sites/%s/weather/history?from=2026-12-25&to=2026-12-26' % ISCHGL)
        self.assertEqual(s, 200, b)
        # spec 12: "מצב השמיים לפי שעה מ-07:00 עד 18:00"
        self.assertEqual([d['sky'] for d in b['days']], [list(range(7, 19)), list(range(7, 19))])
        # the answer to the phone's weather call has no new field
        s, now = self.call('GET', '/v1/sites/%s/weather' % ISCHGL)
        self.assertEqual(sorted(now['days'][0]), ['code', 'date', 'snow_cm', 'tmax_c', 'tmin_c', 'wind_kmh'])
        # a later answer without the hours leaves the sky that is kept
        self.fake.body = answer()
        self.clock.t += wx.FRESH_MS + 1
        self.call('GET', '/v1/sites/%s/weather' % ISCHGL)
        self.assertEqual(len(self.fake.urls), 2)
        s, b = self.call('GET', '/v1/sites/%s/weather/history?from=2026-12-26&to=2026-12-26' % ISCHGL)
        self.assertEqual(b['days'][0]['sky'], list(range(7, 19)))

    def test_8_no_hours_no_sky(self):
        body, history = wx.parse(answer())
        self.assertEqual([h['sky'] for h in history], [None, None])
        self.assertNotIn('sky', body['days'][0])

    # ------------------------------------------------------------------ the admin view and the alert

    def test_9_health_and_alert(self):
        """Spec 12's check: "אחרי 3 שעות ודקה שורת מזג האוויר מציגה "תקלה"...; אחרי 3 שעות ו-6 דקות התקבלה הודעת דואר
        אחת, ואחרי 3 שעות ו-30 דקות עדיין רק אחת"."""
        w = self.app.weather
        w.idle_day_calls = 0
        self.skier()
        w.refresh()
        t_ok = self.clock.t
        h = w.health()
        self.assertEqual((h['state'], h['label'], h['last'], h['since'], h['note']), ('ok', 'תקין', t_ok, None, ''))
        self.fake.fail = True                              # the weather service is cut off

        def at(minutes):
            self.clock.t = t_ok + minutes * MIN
            self.skier()
            w.refresh()
            return w.watch()

        self.assertFalse(at(59))
        self.assertEqual(w.health()['state'], 'ok')
        self.assertFalse(at(61))
        self.assertEqual(w.health()['label'], 'איטי')
        self.assertFalse(at(179))
        self.assertEqual(w.health()['state'], 'slow')
        self.assertFalse(at(181))                          # a fault, but not for 5 minutes yet
        h = w.health()
        self.assertEqual((h['state'], h['label'], h['since']), ('fault', 'תקלה', t_ok + wx.HEALTH_FAULT_MS))
        self.assertFalse(at(185))
        self.assertTrue(at(186))
        self.assertEqual(len(self.sent), 1)
        for m in range(187, 211):
            self.assertFalse(at(m))
        self.assertEqual(len(self.sent), 1)                # not more than one an hour
        self.assertTrue(at(246))
        self.assertEqual(len(self.sent), 2)
        text = ' '.join(self.sent[0])
        self.assertNotIn(ISCHGL, text)                     # the metric only: no site in the message
        self.fake.fail = False                             # the service is back
        self.assertFalse(at(248))
        self.assertEqual((w.health()['state'], w.fault_seen), ('ok', None))

    def test_a_health_without_skiers(self):
        w = self.app.weather
        w.started = self.clock.t
        h = w.health()                                     # nothing fetched yet: counted from the start
        self.assertEqual((h['state'], h['last'], h['note']), ('ok', self.clock.t, wx.HE_NO_ACTIVE))
        w.refresh()                                        # the server refreshes sites without skiers too
        t1 = self.clock.t
        self.clock.t += 4 * HOUR
        h = w.health()
        self.assertEqual((h['state'], h['last']), ('fault', t1))

    def test_b_weather_now_in_the_live_view(self):
        self.skier()
        self.app.weather.idle_day_calls = 0
        code = admin_mod.totp(self.secret, self.clock.t / 1000)
        s, _, r = self.call('POST', '/admin/login', ('pw=correct+horse+1&code=' + code).encode(),
                            headers={'Content-Type': 'application/x-www-form-urlencoded'}, raw=True)
        self.assertEqual(s, 303)
        cookie = {'Cookie': r.getheader('Set-Cookie').split(';')[0]}
        s, live = self.call('GET', '/admin/api/live', headers=cookie)
        row = [x for x in live['sites'] if x['id'] == ISCHGL][0]
        self.assertIsNone(row['weather'])                  # no copy yet, and the view itself never calls out
        self.assertEqual(len(self.fake.urls), 0)
        self.app.weather.refresh()
        s, live = self.call('GET', '/admin/api/live', headers=cookie)
        row = [x for x in live['sites'] if x['id'] == ISCHGL][0]
        self.assertEqual(row['weather'], {'t': self.clock.t, 'temp_c': -6, 'code': 73})
        self.assertEqual([(m['key'], m['name'], m['state']) for m in live['health'] if m['key'] == 'weather'],
                         [('weather', 'מזג אוויר', 'ok')])
        for part in ('מזג האוויר עכשיו', 'בריאות המערכת', 'id="bar"'):
            self.assertIn(part, admin_mod.LIVE_HTML)

    def test_c_off_unless_the_server_turns_it_on(self):
        self.assertFalse(self.app.weather.auto)            # build() alone never refreshes: no test calls out

    # ------------------------------------------------------------------ review wave 45

    def skiers(self, sites):
        self.app.st.q('DELETE FROM presence')
        for sid in sites:
            self.app.st.presence(sid, 'auto-test-pid')

    def test_d_passes_that_are_not_a_minute_apart(self):
        """Spec 12's 31 minutes also when a pass is slow and the passes are 110 s apart: a copy that is just under
        30 minutes old at one pass must not wait for the next one."""
        w = self.app.weather
        w.idle_day_calls = 0
        step, t_end = 110_000, self.clock.t + 3 * HOUR
        while self.clock.t <= t_end:
            self.skier()
            if self.copy_t() is not None:                  # what a check sees just before the pass
                self.assertLessEqual(self.clock.t - self.copy_t(), 31 * MIN)
            w.refresh()
            self.assertLessEqual(self.clock.t - self.copy_t(), 31 * MIN)
            self.clock.t += step
        self.assertLess(wx.ACTIVE_DUE_MS, wx.FRESH_MS)
        self.assertLessEqual(len(self.fake.urls), 3 * HOUR // wx.ACTIVE_DUE_MS + 1)    # and not more often than that

    def test_e_the_tick_does_not_add_the_pass_to_the_minute(self):
        self.assertEqual(web_mod.tick_wait(0.0), 60)
        self.assertEqual(web_mod.tick_wait(12.5), 47.5)
        self.assertEqual(web_mod.tick_wait(300.0), 1.0)    # a pass longer than the minute: the next one at once

    def test_f_the_alert_runs_when_the_refresh_raises(self):
        app, w = self.app, self.app.weather
        lines, seen = [], []
        keep = (app.log, w.refresh, w.watch)

        def back():
            app.log = keep[0]
            del w.refresh, w.watch                         # the instance's fakes go: the class's methods are back

        def boom():
            raise sqlite3.OperationalError('database or disk is full')

        self.addCleanup(back)
        app.log = lines.append
        w.refresh = boom
        w.watch = lambda: seen.append('watch')
        web_mod.weather_pass(app)
        self.assertEqual(seen, ['watch'])
        self.assertEqual(lines, ['weather refresh: OperationalError'])

    def test_g_a_copy_that_cannot_be_stored(self):
        """The volume is full: every write of a copy raises. The pass does not raise, the site waits like after a
        failed fetch, and after 3 hours the mail goes out (spec 12: a fault for 5 minutes sends one message)."""
        app, w, st = self.app, self.app.weather, self.app.st
        w.idle_day_calls = 0
        self.skier()
        w.refresh()
        t_ok = self.clock.t
        lines = []
        keep = (app.log, w.log)

        def full():
            raise sqlite3.OperationalError('database or disk is full')

        def back():
            app.log, w.log = keep
            st.__dict__.pop('tx', None)

        self.addCleanup(back)
        app.log = w.log = lines.append
        st.tx = full
        self.clock.t = t_ok + 30 * MIN
        self.skier()
        n0 = len(self.fake.urls)
        out = w.refresh()                                  # not raised
        self.assertEqual((out['active'], out['failed']), (0, 1))
        self.assertEqual(w.failed.get(ISCHGL), self.clock.t)
        self.assertEqual(self.copy_t(), t_ok)              # the copy that was kept stays
        self.assertEqual(lines, ['weather %s: store OperationalError' % ISCHGL])
        w.refresh()                                        # the same minute: the site waits, no second call out
        self.assertEqual(len(self.fake.urls), n0 + 1)
        s, b = self.call('GET', '/v1/sites/%s/weather' % ISCHGL)
        self.assertEqual((s, b['stale'], b['t']), (200, True, t_ok))
        for minutes in range(181, 188):
            self.clock.t = t_ok + minutes * MIN
            self.skier()
            web_mod.weather_pass(app)
        self.assertEqual(len(self.sent), 1)
        self.assertFalse([x for x in lines if x.startswith('weather refresh')])
        # the lock of the store is free again after each failed write
        del st.tx
        self.clock.t += MIN
        self.skier()
        self.assertEqual(w.refresh()['active'], 1)

    def test_h_a_failed_begin_frees_the_lock(self):
        st = self.app.st
        st.db.execute('BEGIN')
        try:
            with self.assertRaises(sqlite3.OperationalError):
                with st.tx():                              # a transaction inside a transaction: BEGIN fails
                    pass
        finally:
            st.db.execute('ROLLBACK')
        self.assertFalse(st.lock._is_owned())

    def test_i_sites_without_skiers_give_way(self):
        """A day short of calls: the sites with skiers keep their 31 minutes to the end of the UTC day, the total
        stays inside the day's budget, and the sites without skiers get only what is over."""
        w = self.app.weather
        day_calls = 100
        w.budget = ((wx.DAY_MS, day_calls),)
        three = sorted(self.app.st.cat.by_id)[:3]
        self.clock.t = (self.t0 // wx.DAY_MS + 1) * wx.DAY_MS + 12 * HOUR      # noon of a UTC day
        start = self.clock.t
        idle = 0
        for minute in range(12 * 60):
            if minute % 5 == 0:
                self.skiers(three)
            out = w.refresh()
            idle += out['idle']
            for sid in three:
                self.assertLessEqual(self.clock.t - self.copy_t(sid), 31 * MIN, (minute, sid))
            self.clock.t += MIN
        self.assertLessEqual(len(self.fake.urls), day_calls)                   # never over the day's budget
        need = 3 * (12 * HOUR // wx.ACTIVE_DUE_MS + 1)                         # what the 3 sites took
        self.assertEqual(len(self.fake.urls) - idle, need)
        self.assertGreater(idle, 0)                                            # what is over is used
        self.assertLessEqual(idle, day_calls - need)
        self.assertEqual(self.clock.t, start + 12 * HOUR)
        # the reserve is what the sites with skiers need to the day's end, and nothing when nobody skis
        self.assertEqual(w.reserve(start, 0), 0)
        self.assertEqual(w.reserve(start, 3), -(-3 * 12 * HOUR // wx.ACTIVE_DUE_MS))
        self.assertGreaterEqual(w.reserve(start, 3), need)

    def test_j_no_day_window_no_reserve(self):
        w = self.app.weather
        w.budget = ((MIN, 50), (HOUR, 500))                # a budget without a day's window: nothing is held back
        self.skier()
        out = w.refresh()
        self.assertEqual(out['active'], 1)
        self.assertGreater(out['idle'], 0)

    def test_k_the_alert_names_a_used_up_budget(self):
        """The server's own budget is used up: the line is still "תקלה" and the mail still goes out (the weather did
        stop), and both say that the cause is the budget."""
        w = self.app.weather
        w.idle_day_calls = 0
        w.budget = ((wx.DAY_MS, 1),)
        self.clock.t = (self.t0 // wx.DAY_MS + 1) * wx.DAY_MS + HOUR
        self.skier()
        w.refresh()
        t_ok = self.clock.t
        h = w.health()
        self.assertEqual((h['state'], h['note'], h['budget']), ('ok', '', False))     # used up, but nothing is wrong yet
        for minutes in range(181, 187):
            self.clock.t = t_ok + minutes * MIN
            self.skier()
            self.assertEqual(w.refresh()['active'], 0)
            w.watch()
        h = w.health()
        self.assertEqual((h['state'], h['note'], h['budget']), ('fault', wx.HE_BUDGET, True))
        self.assertEqual(len(self.fake.urls), 1)
        self.assertEqual(len(self.sent), 1)
        self.assertIn(wx.HE_BUDGET_MAIL.strip(), self.sent[0][1])
        # a service that is down, with calls left: no word about the budget
        w.budget = wx.BUDGET
        w.spent.clear()
        self.fake.fail = True
        w.alerted = None
        self.clock.t += MIN
        self.skier()
        w.refresh()
        self.assertTrue(w.watch())
        h = w.health()
        self.assertEqual((h['state'], h['note'], h['budget']), ('fault', '', False))
        self.assertNotIn(wx.HE_BUDGET_MAIL.strip(), self.sent[1][1])


class FakeSmtp:
    made = []

    def __init__(self, host, port, timeout=None):
        self.host, self.port, self.steps = host, port, []
        FakeSmtp.made.append(self)

    def __enter__(self):
        return self

    def __exit__(self, *a):
        return False

    def starttls(self):
        self.steps.append('tls')

    def login(self, user, password):
        self.steps.append(('login', user, password))

    def send_message(self, msg):
        self.steps.append(('send', msg['To'], msg['From'], msg['Subject'], msg.get_content().strip()))


class DownSmtp(FakeSmtp):
    def starttls(self):
        raise OSError('no tls')


class Mail(unittest.TestCase):
    ENV = {'ALERT_MAIL_TO': 'owner@example.org', 'ALERT_SMTP_HOST': 'mail.example.org', 'ALERT_SMTP_USER': 'u',
           'ALERT_SMTP_PASSWORD': 'p'}

    def setUp(self):
        FakeSmtp.made = []

    def test_not_set_up_sends_nothing(self):
        m = alert_mod.Mail(env={}, smtp=FakeSmtp, log=lambda s: None)
        self.assertFalse(m.configured)
        self.assertFalse(m.send('s', 't'))
        self.assertEqual(FakeSmtp.made, [])

    def test_sends_over_tls(self):
        m = alert_mod.Mail(env=self.ENV, smtp=FakeSmtp, log=lambda s: None)
        self.assertTrue(m.send('תקלה', 'מזג אוויר'))
        s = FakeSmtp.made[0]
        self.assertEqual((s.host, s.port), ('mail.example.org', 587))
        self.assertEqual(s.steps, ['tls', ('login', 'u', 'p'),
                                   ('send', 'owner@example.org', 'owner@example.org', 'תקלה', 'מזג אוויר')])

    def test_a_failure_is_logged_not_raised(self):
        lines = []
        m = alert_mod.Mail(env=self.ENV, smtp=DownSmtp, log=lines.append)
        self.assertFalse(m.send('s', 't'))
        self.assertEqual(lines, ['alert mail: OSError'])


if __name__ == '__main__':
    unittest.main()
