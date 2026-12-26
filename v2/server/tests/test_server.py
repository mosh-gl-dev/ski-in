"""The server end to end over HTTP, on a free port, with a clock the tests move.

    python -I -X utf8 -m unittest discover -s v2/server/tests -v
"""
import http.client
import json
import os
import shutil
import sys
import tempfile
import threading
import time
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
SERVER = os.path.dirname(HERE)
sys.path.insert(0, SERVER)

import server as server_mod  # noqa: E402
from skiin import admin as admin_mod  # noqa: E402
from skiin.web import serve  # noqa: E402

SITES = os.path.join(os.path.dirname(SERVER), 'app', 'src', 'main', 'assets', 'sites', 'sites.bin')
ISCHGL = '3e67d6a45d39'
# 26.12.2026 10:00 in Ischgl (UTC+1)
T0 = 1_798_275_600_000


class Clock:
    def __init__(self, t):
        self.t = t

    def __call__(self):
        return self.t


class Base(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.tmp = tempfile.mkdtemp()
        cls.clock = Clock(T0)
        cls.secret = 'JBSWY3DPEHPK3PXP'
        adm = admin_mod.Admin(admin_mod.hash_password('correct horse 1'), cls.secret, clock=cls.clock)
        cls.app = server_mod.build(cls.tmp, SITES, 'dry', adm, cls.clock, log=lambda s: None)
        cls.srv = serve(cls.app, '127.0.0.1', 0)
        cls.port = cls.srv.server_address[1]
        threading.Thread(target=cls.srv.serve_forever, daemon=True).start()
        s = cls.app.st.cat.by_id[ISCHGL]
        cls.lat, cls.lon = s.lat, s.lon

    @classmethod
    def tearDownClass(cls):
        cls.srv.shutdown()
        cls.srv.server_close()
        cls.app.st.db.close()
        shutil.rmtree(cls.tmp, ignore_errors=True)

    def call(self, method, path, body=None, token=None, headers=None, raw=False):
        c = http.client.HTTPConnection('127.0.0.1', self.port, timeout=10)
        h = dict(headers or {})
        if token:
            h['Authorization'] = 'Bearer ' + token
        data = body if isinstance(body, bytes) else None if body is None else json.dumps(body).encode('utf-8')
        if data is not None and 'Content-Type' not in h:
            h['Content-Type'] = 'application/json'
        c.request(method, path, body=data, headers=h)
        r = c.getresponse()
        b = r.read()
        c.close()
        if raw:
            return r.status, b, r
        return r.status, (json.loads(b) if b and r.getheader('Content-Type', '').startswith('application/json') else b)

    def new(self, name='Moshe'):
        s, b = self.call('POST', '/v1/account', {'lang': 'he', 'app': '2.0'})
        self.assertEqual(s, 200)
        self.call('PUT', '/v1/me', {'name': name, 'avatar': [1, 2, 3, 4, 5, 6, 7, 8, 9]}, b['token'])
        return b['account'], b['token']

    def pos(self, token, dlat=0.0, **kw):
        body = {'lat': self.lat + dlat, 'lon': self.lon, 'alt': 2300, 't': self.clock.t, 'doing': 'ski', 'site': ISCHGL}
        body.update(kw)
        return self.call('POST', '/v1/live', body, token)


class Stream:
    """Reads the event line of one account in a thread."""

    def __init__(self, port, token):
        self.events, self.c = [], http.client.HTTPConnection('127.0.0.1', port, timeout=30)
        self.c.request('GET', '/v1/group/stream', headers={'Authorization': 'Bearer ' + token})
        self.r = self.c.getresponse()
        self.status = self.r.status
        self.done = threading.Event()
        threading.Thread(target=self._read, daemon=True).start()

    def _read(self):
        ev = None
        try:
            while True:
                line = self.r.fp.readline()
                if not line:
                    break
                line = line.decode('utf-8').rstrip('\n')
                if line.startswith('event: '):
                    ev = line[7:]
                elif line.startswith('data: '):
                    self.events.append((ev, json.loads(line[6:])))
        except OSError:
            pass
        self.done.set()

    def wait(self, ev, n=1, timeout=5):
        end = time.time() + timeout
        while time.time() < end:
            if sum(1 for e, _ in self.events if e == ev) >= n:
                return [d for e, d in self.events if e == ev]
            time.sleep(0.02)
        raise AssertionError('no %s event: %s' % (ev, self.events))

    def close(self):
        self.c.close()


class AccountsAndGroups(Base):
    def test_account_needs_token(self):
        self.assertEqual(self.call('GET', '/v1/me')[0], 401)
        self.assertEqual(self.call('GET', '/v1/me', token='nope')[0], 401)
        aid, tok = self.new()
        s, me = self.call('GET', '/v1/me', token=tok)
        self.assertEqual((s, me['account'], me['name'], me['hidden'], me['group']), (200, aid, 'Moshe', False, None))

    def test_name_and_avatar_rules(self):
        _, tok = self.new()
        self.assertEqual(self.call('PUT', '/v1/me', {'name': 'x'}, tok)[1]['error'], 'bad_name')
        self.assertEqual(self.call('PUT', '/v1/me', {'name': 'x' * 17}, tok)[1]['error'], 'bad_name')
        self.assertEqual(self.call('PUT', '/v1/me', {'avatar': [1, 2]}, tok)[1]['error'], 'bad_avatar')

    def test_create_invite_join_leave(self):
        a, ta = self.new('Anna')
        b, tb = self.new('Ben')
        s, g = self.call('POST', '/v1/groups', {'name': 'Ischgl 26'}, ta)
        self.assertEqual((s, g['admin'], len(g['members'])), (200, a, 1))
        code = g['invite']['code']
        self.assertEqual(len(code), 6)
        s, pv = self.call('GET', '/v1/invite/' + code, token=tb)
        self.assertEqual((pv['name'], pv['full'], pv['leaves']), ('Ischgl 26', False, None))
        self.assertNotIn('invite', pv)
        s, g2 = self.call('POST', '/v1/join', {'code': 'https://ski-in.app/j/' + code}, tb)
        self.assertEqual((s, [m['name'] for m in g2['members']]), (200, ['Anna', 'Ben']))
        # a second group: joining it takes Ben out of the first one
        c, tc = self.new('Cara')
        _, gc = self.call('POST', '/v1/groups', {'name': 'Other'}, tc)
        s, pv = self.call('GET', '/v1/invite/' + gc['invite']['code'], token=tb)
        self.assertEqual(pv['leaves'], 'Ischgl 26')
        self.call('POST', '/v1/join', {'code': gc['invite']['code']}, tb)
        self.assertEqual(len(self.call('GET', '/v1/group', token=ta)[1]['group']['members']), 1)
        # the admin leaves: the group goes with its last member
        self.call('POST', '/v1/group/leave', token=ta)
        self.assertIsNone(self.call('GET', '/v1/group', token=ta)[1]['group'])
        self.assertEqual(self.call('POST', '/v1/join', {'code': code}, tc)[1]['error'], 'not_found')

    def test_admin_passes_to_oldest(self):
        a, ta = self.new()
        _, g = self.call('POST', '/v1/groups', {'name': 'GG'}, ta)
        b, tb = self.new()
        self.clock.t += 1000
        self.call('POST', '/v1/join', {'code': g['invite']['code']}, tb)
        c, tc = self.new()
        self.clock.t += 1000
        self.call('POST', '/v1/join', {'code': g['invite']['code']}, tc)
        self.call('POST', '/v1/group/leave', token=ta)
        self.assertEqual(self.call('GET', '/v1/group', token=tb)[1]['group']['admin'], b)

    def test_full_group(self):
        _, ta = self.new()
        _, g = self.call('POST', '/v1/groups', {'name': 'Big'}, ta)
        for _ in range(11):
            self.assertEqual(self.call('POST', '/v1/join', {'code': g['invite']['code']}, self.new()[1])[0], 200)
        s, b = self.call('POST', '/v1/join', {'code': g['invite']['code']}, self.new()[1])
        self.assertEqual((s, b['error'], b['he']), (409, 'full', 'הקבוצה מלאה'))

    def test_invite_expires_and_is_replaced(self):
        _, ta = self.new()
        _, g = self.call('POST', '/v1/groups', {'name': 'GG'}, ta)
        old = g['invite']['code']
        new = self.call('POST', '/v1/group/invite', token=ta)[1]['code']
        self.assertEqual(self.call('POST', '/v1/join', {'code': old}, self.new()[1])[1]['error'], 'not_found')
        self.clock.t += 7 * 86_400_000 + 1
        try:
            s, b = self.call('POST', '/v1/join', {'code': new}, self.new()[1])
            self.assertEqual((s, b['error']), (410, 'expired'))
        finally:
            self.clock.t -= 7 * 86_400_000 + 1

    def test_five_wrong_codes_block(self):
        _, ta = self.new()
        _, g = self.call('POST', '/v1/groups', {'name': 'GG'}, ta)
        _, tb = self.new()
        for _ in range(5):
            self.call('POST', '/v1/join', {'code': 'ZZZZZZ'}, tb)
        s, b = self.call('POST', '/v1/join', {'code': g['invite']['code']}, tb)
        self.assertEqual((s, b['error']), (429, 'blocked'))
        self.clock.t += 15 * 60_000 + 1
        self.assertEqual(self.call('POST', '/v1/join', {'code': g['invite']['code']}, tb)[0], 200)

    def test_remove_member(self):
        a, ta = self.new()
        _, g = self.call('POST', '/v1/groups', {'name': 'Team'}, ta)
        b, tb = self.new()
        self.call('POST', '/v1/join', {'code': g['invite']['code']}, tb)
        self.assertEqual(self.call('POST', '/v1/group/remove', {'account': a}, tb)[1]['error'], 'not_admin')
        self.assertEqual(self.call('POST', '/v1/group/remove', {'account': b}, ta)[0], 200)
        s, gg = self.call('GET', '/v1/group', token=tb)
        self.assertEqual((gg['group'], gg['removed_from']), (None, 'Team'))
        self.assertIsNone(self.call('GET', '/v1/group', token=tb)[1]['removed_from'])      # shown once
        self.assertNotEqual(self.call('GET', '/v1/group', token=ta)[1]['group']['invite']['code'], g['invite']['code'])


class Live(Base):
    def group_of_two(self):
        a, ta = self.new('Anna')
        b, tb = self.new('Ben')
        _, g = self.call('POST', '/v1/groups', {'name': 'GG'}, ta)
        self.call('POST', '/v1/join', {'code': g['invite']['code']}, tb)
        return a, ta, b, tb

    def test_position_reaches_the_group(self):
        a, ta, b, tb = self.group_of_two()
        st = Stream(self.port, tb)
        try:
            snap = st.wait('snapshot')[0]
            self.assertEqual(len(snap['group']['members']), 2)
            s, r = self.pos(ta)
            self.assertEqual((s, r['site']), (200, ISCHGL))
            p = st.wait('pos')[0]
            self.assertEqual((p['member'], p['doing'], p['site']), (a, 'ski', ISCHGL))
            self.assertNotIn('speed', p)
        finally:
            st.close()

    def test_outside_site_refused(self):
        _, ta, _, _ = self.group_of_two()
        s, b = self.call('POST', '/v1/live', {'lat': 32.08, 'lon': 34.78, 't': self.clock.t, 'doing': 'walk'}, ta)
        self.assertEqual((s, b['error']), (422, 'outside_site'))

    def test_no_group_no_live(self):
        _, t = self.new()
        self.assertEqual(self.pos(t)[1]['error'], 'no_group')

    def test_old_point_not_sent_late(self):
        _, ta, _, _ = self.group_of_two()
        self.assertEqual(self.pos(ta, t=self.clock.t - 11 * 60_000)[1]['error'], 'old_point')

    def test_hide_deletes_point(self):
        a, ta, b, tb = self.group_of_two()
        self.pos(ta)
        st = Stream(self.port, tb)
        try:
            self.assertEqual(len(st.wait('snapshot')[0]['points']), 1)
            self.call('POST', '/v1/hide', {'on': True}, ta)
            self.assertEqual(st.wait('gone')[0]['member'], a)
            self.assertEqual(self.app.st.group_points(self.app.st.group_of(a)), [])
            self.assertEqual(self.pos(ta)[1]['error'], 'hidden')
            m = st.wait('members')[-1]
            self.assertTrue([x for x in m['members'] if x['id'] == a][0]['hidden'])
        finally:
            st.close()

    def test_leaving_ends_the_line_and_the_point(self):
        a, ta, b, tb = self.group_of_two()
        self.pos(tb)
        st = Stream(self.port, tb)
        try:
            st.wait('snapshot')
            self.call('POST', '/v1/group/leave', token=tb)
            self.assertTrue(st.done.wait(5))
            self.assertIn('bye', [e for e, _ in st.events])
            self.assertEqual(self.app.st.group_points(self.app.st.group_of(a)), [])
        finally:
            st.close()

    def test_points_end_at_site_midnight(self):
        a, ta, b, tb = self.group_of_two()
        self.pos(ta)
        gid = self.app.st.group_of(a)
        self.app.st.sweep()
        self.assertEqual(len(self.app.st.group_points(gid)), 1)
        save = self.clock.t
        self.clock.t += 14 * 3600_000              # 10:00 -> 00:00 the next day in Ischgl
        try:
            self.assertEqual(self.app.st.sweep(), {gid: [a]})
            self.assertEqual(self.app.st.group_points(gid), [])
        finally:
            self.clock.t = save

    def test_delete_account(self):
        a, ta, b, tb = self.group_of_two()
        self.pos(ta)
        self.assertEqual(self.call('DELETE', '/v1/me', token=ta)[0], 200)
        self.assertEqual(self.call('GET', '/v1/me', token=ta)[0], 401)
        g = self.call('GET', '/v1/group', token=tb)[1]['group']
        self.assertEqual(([m['id'] for m in g['members']], g['admin']), ([b], b))
        self.assertEqual(self.app.st.group_points(g['id']), [])


class Walkie(Base):
    def test_floor_and_message(self):
        a, ta = self.new('Anna')
        b, tb = self.new('Ben')
        _, g = self.call('POST', '/v1/groups', {'name': 'GG'}, ta)
        self.call('POST', '/v1/join', {'code': g['invite']['code']}, tb)
        st = Stream(self.port, tb)
        try:
            st.wait('snapshot')
            self.assertTrue(self.call('POST', '/v1/group/floor', token=ta)[1]['granted'])
            s, f = self.call('POST', '/v1/group/floor', token=tb)
            self.assertEqual((f['granted'], f['speaker_name']), (False, 'Anna'))
            self.assertEqual(self.call('POST', '/v1/group/voice', b'abc', tb,
                                       {'Content-Type': 'audio/ogg', 'X-Duration-Ms': '2000'})[1]['error'], 'no_floor')
            s, r = self.call('POST', '/v1/group/voice', b'OggS-audio', ta, {'Content-Type': 'audio/ogg',
                                                                            'X-Duration-Ms': '2500'})
            self.assertEqual(s, 200)
            v = st.wait('voice')[0]
            self.assertEqual((v['from'], v['ms']), (a, 2500))
            s, body, resp = self.call('GET', '/v1/group/voice', token=tb, raw=True)
            self.assertEqual((s, body, resp.getheader('X-From')), (200, b'OggS-audio', a))
            self.assertTrue(self.call('POST', '/v1/group/floor', token=tb)[1]['granted'])   # the floor ended
            self.clock.t += 24 * 3600_000 + 1
            try:
                self.assertEqual(self.call('GET', '/v1/group/voice', token=tb, raw=True)[0], 204)
            finally:
                self.clock.t -= 24 * 3600_000 + 1
        finally:
            st.close()

    def test_release_and_switched_off(self):
        a, ta = self.new('Anna')
        b, tb = self.new('Ben')
        _, g = self.call('POST', '/v1/groups', {'name': 'GG'}, ta)
        self.call('POST', '/v1/join', {'code': g['invite']['code']}, tb)
        st = Stream(self.port, tb)
        try:
            st.wait('snapshot')
            self.assertTrue(self.call('POST', '/v1/group/floor', token=ta)[1]['granted'])
            self.assertFalse(self.call('POST', '/v1/group/floor', token=tb)[1]['granted'])
            self.assertEqual(self.call('DELETE', '/v1/group/floor', token=tb)[0], 200)   # not his: nothing changes
            self.assertFalse(self.call('POST', '/v1/group/floor', token=tb)[1]['granted'])
            self.call('DELETE', '/v1/group/floor', token=ta)                         # a cancelled message
            f = st.wait('floor', 2)[1]
            self.assertEqual(f, {'speaker': None, 'until': 0})
            self.assertTrue(self.call('POST', '/v1/group/floor', token=tb)[1]['granted'])
            self.call('DELETE', '/v1/group/floor', token=tb)
            # Ben switched the walkie-talkie off: Anna's message is not sent to him
            self.call('PUT', '/v1/me', {'walkie': False}, tb)
            self.call('POST', '/v1/group/floor', token=ta)
            self.assertEqual(self.call('POST', '/v1/group/voice', b'OggS', ta, {'Content-Type': 'audio/ogg',
                                                                                'X-Duration-Ms': '1500'})[0], 200)
            self.call('POST', '/v1/group/floor', token=ta)
            self.call('DELETE', '/v1/group/floor', token=ta)
            st.wait('floor', 4)                                   # later events arrived, the voice did not
            self.assertEqual([e for e, _ in st.events if e == 'voice'], [])
        finally:
            st.close()

    def test_too_long(self):
        _, ta = self.new()
        self.call('POST', '/v1/groups', {'name': 'GG'}, ta)
        self.call('POST', '/v1/group/floor', token=ta)
        self.assertEqual(self.call('POST', '/v1/group/voice', b'x', ta, {'X-Duration-Ms': '45000'})[1]['error'],
                         'bad_length')


class Presence(Base):
    def test_count_without_identity(self):
        self.assertEqual(self.call('POST', '/v1/presence', {'site': ISCHGL, 'pid': 'p' * 16}, token='x')[1]['error'],
                         'not_anonymous')
        for i in range(3):
            self.assertEqual(self.call('POST', '/v1/presence', {'site': ISCHGL, 'pid': 'pid-%08d' % i})[0], 200)
        self.call('POST', '/v1/presence', {'site': ISCHGL, 'pid': 'pid-%08d' % 0})
        self.assertEqual(self.call('GET', '/v1/counts?site=' + ISCHGL)[1]['counts'][ISCHGL], 3)
        self.assertEqual(self.call('GET', '/v1/counts?country=CH')[1]['counts'][ISCHGL], 3)
        save = self.clock.t
        self.clock.t += 11 * 60_000
        try:
            self.assertEqual(self.call('GET', '/v1/counts?site=' + ISCHGL)[1]['counts'][ISCHGL], 0)
            self.clock.t += 14 * 3600_000
            self.app.st.sweep()
            self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM presence WHERE site=?', ISCHGL)[0][0], 0)
            day = self.app.st.q('SELECT n FROM presence_day WHERE site=? AND hour=-1', ISCHGL)
            self.assertEqual(day, [(3,)])
        finally:
            self.clock.t = save

    def test_no_table_links_presence_to_accounts(self):
        cols = [r[1] for r in self.app.st.q('PRAGMA table_info(presence)')]
        self.assertEqual(sorted(cols), ['day', 'hour', 'pid', 'site', 't'])


class Edit(Base):
    def test_dry_edit_and_submit(self):
        a, ta = self.new()
        req = {'site': ISCHGL, 'say': 'תשנה את השם של B3 ל-Idjoch Express',
               'context': {'heading_deg': 0, 'span_m': 1200, 'center': [-1200, 1200]}}
        s, r = self.call('POST', '/v1/edit', req, ta)
        self.assertEqual((s, r['kind']), (200, 'applied'), r)
        self.assertNotIn('usage', r)
        bid = r['batch']['batch']
        _, tb = self.new()
        self.assertEqual(self.call('POST', '/v1/edit/submit', {'batch': bid}, tb)[0], 410)     # not Ben's
        s, p = self.call('POST', '/v1/edit/submit', {'batch': bid, 'weight': 2}, ta)
        self.assertEqual((s, p['status']), (200, 'review'))
        self.assertEqual(self.call('POST', '/v1/edit/submit', {'batch': bid}, ta)[0], 410)     # once
        row = self.app.st.q('SELECT account, site, weight, status FROM proposals WHERE id=?', p['proposal'])
        self.assertEqual(row, [(a, ISCHGL, 2, 'review')])

    def test_edit_limits(self):
        _, ta = self.new()
        self.assertEqual(self.call('POST', '/v1/edit', {'site': ISCHGL, 'say': 'x' * 301}, ta)[1]['error'], 'bad_say')
        self.assertEqual(self.call('POST', '/v1/edit', {'site': '000000000000', 'say': 'שלום לכם'}, ta)[1]['error'],
                         'no_map')

    def test_photo_rules(self):
        _, ta = self.new()
        bad = {'site': ISCHGL, 'say': '', 'photo': {'media_type': 'image/gif', 'data': 'AAAA'}}
        self.assertEqual(self.call('POST', '/v1/edit', bad, ta)[1]['error'], 'bad_photo')
        bad['photo'] = {'media_type': 'image/jpeg', 'data': 'A' * 700_001}
        self.assertEqual(self.call('POST', '/v1/edit', bad, ta)[1]['error'], 'bad_photo')
        self.assertEqual(self.call('POST', '/v1/edit', {'site': ISCHGL, 'say': ''}, ta)[1]['error'], 'bad_say')
        # a photo alone is a request; it reaches the session and is kept nowhere
        seen = {}
        svc = self.app.edit
        real = svc._session
        def spy(aid):
            sess = real(aid)
            class Wrap:
                lock = sess.lock
                def edit(self_, body):
                    seen.update(body)
                    return sess.edit(body)
            return Wrap()
        svc._session = spy
        try:
            s, r = self.call('POST', '/v1/edit', {'site': ISCHGL, 'say': '',
                                                  'photo': {'media_type': 'image/jpeg', 'data': '/9j/AAAA'}}, ta)
        finally:
            svc._session = real
        self.assertEqual((seen.get('say'), seen.get('photo', {}).get('data')), ('(תמונה)', '/9j/AAAA'))
        self.assertNotIn('/9j/AAAA', repr(svc.pending))

    def test_pending_expires(self):
        _, ta = self.new()
        req = {'site': ISCHGL, 'say': 'תשנה את השם של B3 ל-Idjoch Express',
               'context': {'heading_deg': 0, 'span_m': 1200, 'center': [-1200, 1200]}}
        bid = self.call('POST', '/v1/edit', req, ta)[1]['batch']['batch']
        self.clock.t += 10 * 60_000 + 1
        try:
            self.assertEqual(self.call('POST', '/v1/edit/submit', {'batch': bid}, ta)[0], 410)
        finally:
            self.clock.t -= 10 * 60_000 + 1


class AdminView(Base):
    def login(self, pw='correct horse 1', code=None):
        code = code or admin_mod.totp(self.secret, self.clock.t / 1000)
        body = ('pw=%s&code=%s' % (pw.replace(' ', '+'), code)).encode()
        return self.call('POST', '/admin/login', body, headers={'Content-Type': 'application/x-www-form-urlencoded'},
                         raw=True)

    def test_needs_code(self):
        s, _, _ = self.login(code='000000')
        self.assertEqual(s, 401)
        self.assertEqual(self.call('GET', '/admin/api/live')[0], 401)

    def test_live_view_has_no_identity(self):
        a, ta = self.new('Secret Name')
        self.call('POST', '/v1/groups', {'name': 'Secret Group'}, ta)
        self.pos(ta)
        self.call('POST', '/v1/presence', {'site': ISCHGL, 'pid': 'admin-test-pid'})
        s, _, r = self.login()
        self.assertEqual(s, 303)
        cookie = r.getheader('Set-Cookie').split(';')[0]
        s, live = self.call('GET', '/admin/api/live', headers={'Cookie': cookie})
        self.assertEqual(s, 200)
        row = [x for x in live['sites'] if x['id'] == ISCHGL][0]
        self.assertGreaterEqual(row['points'], 1)
        s, pts = self.call('GET', '/admin/api/site/' + ISCHGL, headers={'Cookie': cookie})
        text = json.dumps(live) + json.dumps(pts)
        for secret in (a, ta, 'Secret Name', 'Secret Group', 'speed'):
            self.assertNotIn(secret, text)
        p = pts['points'][0]
        self.assertEqual(sorted(p), ['age_s', 'doing', 'e', 'n'])
        self.assertEqual((p['e'] % 10, p['n'] % 10), (0, 0))

    def test_block_after_five(self):
        for _ in range(5):
            self.login(pw='wrong password')
        s, b, _ = self.login()
        self.assertEqual(s, 401)
        self.assertIn('יותר מדי ניסיונות'.encode('utf-8'), b)
        self.clock.t += 15 * 60_000 + 1
        self.assertEqual(self.login()[0], 303)


class Clocks(unittest.TestCase):
    def test_site_days(self):
        from skiin.sites import utc_offset_min
        winter, summer = 1_798_243_200_000, 1_785_000_000_000           # 26.12.2026, 25.7.2026
        self.assertEqual(utc_offset_min('AT', 10.3, winter), 60)
        self.assertEqual(utc_offset_min('AT', 10.3, summer), 120)
        self.assertEqual(utc_offset_min('JP', 138, winter), 540)
        self.assertEqual(utc_offset_min('US', -106.8, winter), -420)    # Aspen
        self.assertEqual(utc_offset_min('US', -106.8, summer), -360)


if __name__ == '__main__':
    unittest.main()
