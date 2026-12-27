"""Lift closing times (spec 04, decision 113): set by the admin, carried in the site state and on the site channel.

    python -I -X utf8 -m unittest discover -s v2/server/tests -v
"""
import unittest

import test_mapfacts as tm
import test_server as ts
from skiin import admin as admin_mod
from skiin import hours as hours_mod

ISCHGL = ts.ISCHGL


class Hours(ts.Base):
    cookie = None

    def login(self):
        body = ('pw=correct+horse+1&code=%s' % admin_mod.totp(self.secret, self.clock.t / 1000)).encode()
        s, _, r = self.call('POST', '/admin/login', body,
                            headers={'Content-Type': 'application/x-www-form-urlencoded'}, raw=True)
        self.assertEqual(s, 303)
        type(self).cookie = r.getheader('Set-Cookie').split(';')[0]

    def adm(self, method, path, body=None):
        if self.cookie is None:
            self.login()
        return self.call(method, path, body, headers={'Cookie': self.cookie})

    def put(self, hours, site=ISCHGL):
        return self.adm('POST', '/admin/api/hours/' + site, {'hours': hours})

    def state(self, site=ISCHGL):
        s, b = self.call('GET', '/v1/site/%s/state' % site)
        self.assertEqual(s, 200)
        return b

    # ----

    def test_1_seed_from_osm(self):
        """Ischgl's OSM extract gives Silvrettabahn A1 a closing time; nothing else is known."""
        self.assertEqual(self.state()['hours'], {'lift:lift:a1': '16:00'})

    def test_2_admin_sets_and_the_channel_hears_it(self):
        ch = tm.SiteStream(self.port)
        try:
            ch.wait(lambda d: True)                                       # the first state
            s, b = self.put({'*': '16:30', 'lift:b3': '15:45', 'lift:lift:a1': ' 16:15 ', 'lift:c1': ''})
            self.assertEqual(s, 200, b)
            want = {'*': '16:30', 'lift:lift:b3': '15:45', 'lift:lift:a1': '16:15'}   # the short spelling is read
            self.assertEqual(b['hours'], want)
            self.assertEqual(self.state()['hours'], want)
            ch.wait(lambda d: d.get('hours') == want)                     # with the site state, at once
        finally:
            ch.c.close()
        s, b = self.adm('GET', '/admin/api/hours/' + ISCHGL)
        self.assertEqual(s, 200)
        self.assertEqual(b['hours'], want)
        self.assertIn('lift:lift:b3', [x['ref'] for x in b['lifts']])

    def test_3_seed_does_not_come_back(self):
        self.assertEqual(self.put({'*': '16:00'})[0], 200)
        hours_mod.Hours(self.app.st, self.app.mf, self.app.maps, self.app.admin, lambda s: None)   # a restart
        self.assertEqual(self.state()['hours'], {'*': '16:00'})

    def test_4_cleared_is_unknown(self):
        self.assertEqual(self.put({})[0], 200)
        self.assertNotIn('hours', self.state())                           # absent: no closing warning

    def test_5_refused(self):
        for hours, code in (({'*': '25:00'}, 'bad_time'), ({'*': '9:30'}, 'bad_time'), ({'*': 1630}, 'bad_time'),
                            ({'lift:nope': '16:00'}, 'bad_ref'), ({'piste:run:1': '16:00'}, 'bad_ref'),
                            ({'run:1': '16:00'}, 'bad_ref'), ({'x': '16:00'}, 'bad_ref'),
                            ('16:00', 'bad_hours'), (None, 'bad_hours')):
            s, b = self.put(hours)
            self.assertEqual((s, b['error']), (400, code), hours)
        s, b = self.call('POST', '/admin/api/hours/' + ISCHGL, {'hours': {'*': '16:00'}})
        self.assertEqual((s, b['error']), (401, 'no_admin'))
        self.assertEqual(self.put({'*': '16:00'}, site='ffffffffffff')[0], 404)
        s, b = self.call('GET', '/admin/hours', raw=True)[:2]
        self.assertIn('/admin/login', b.decode('utf-8'))                  # the login form without a cookie

    def test_6_site_without_map(self):
        """A site without a map takes only the default; its state carries it."""
        cat, geo = self.app.st.cat, self.app.mf.geo
        sid = next(s.id for s in cat.sites if not self.app.maps.has(s.id) and geo(s.id) is None)
        self.assertEqual(self.put({'lift:lift:a1': '16:00'}, site=sid)[1]['error'], 'bad_ref')
        self.assertEqual(self.put({'*': '17:00'}, site=sid)[0], 200)
        self.assertEqual(self.state(sid)['hours'], {'*': '17:00'})
        s, b = self.adm('GET', '/admin/api/hours')
        self.assertEqual(s, 200)
        ids = {x['id']: x for x in b['sites']}
        self.assertIn(ISCHGL, ids)
        self.assertEqual(ids[sid]['n'], 1)                                # listed once it has hours

    def test_7_page(self):
        s, b = self.adm('GET', '/admin/hours')
        self.assertEqual(s, 200)
        self.assertIn('שעות סגירה', b.decode('utf-8'))


if __name__ == '__main__':
    unittest.main()
