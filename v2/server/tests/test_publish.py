"""Map versions, publishing and the admin's map changes queue (spec 12, part 2), over real HTTP with a clock the tests
move. Synthetic lines and proposals only, on the Ischgl site doc (the real recordings never enter the repo).

Proposals are written with Store.add_proposal, the way POST /v1/edit/submit writes them (the spec's test tool
"injects" them); everything the admin does goes through the admin API with a signed-in cookie.

    python -I -X utf8 -m unittest discover -s v2/server/tests -v
"""
import gzip
import json
import secrets
import unittest

import test_mapfacts as tm
import test_server as ts
from skiin import admin as admin_mod
from skiin import mapqueue, mapversions

ISCHGL = ts.ISCHGL
HOUR, MIN, DAY = tm.HOUR, tm.MIN, tm.DAY
at, D = tm.at, tm.D
LIFT, LIFT_REF = 'lift:b3', 'lift:lift:b3'


def name_batch(oid, value, prop='name'):
    return {'batch': secrets.token_hex(4), 'ops': [{'op': 'set', 'id': oid, 'props': {prop: value}}], 'res': [{'id': oid}]}


def delete_batch(oid):
    return {'batch': secrets.token_hex(4), 'ops': [{'op': 'delete', 'id': oid}], 'res': [{'id': oid}]}


class PQ(tm.MF):
    @classmethod
    def setUpClass(cls):
        super().setUpClass()
        cls.mq = cls.app.mq
        cls.cookie = None
        cls.errors = []
        cls.app.mf.log = cls.errors.append

    def sweep(self, t=None):
        """The minute sweep: Store.sweep, then the map rules (part 1) and the queue (part 2). A failing step fails."""
        super().sweep(t)
        self.mq.tick()
        self.assertEqual(self.errors, [])

    # ---- the admin

    def login(self):
        body = ('pw=correct+horse+1&code=%s' % admin_mod.totp(self.secret, self.clock.t / 1000)).encode()
        s, _, r = self.call('POST', '/admin/login', body,
                            headers={'Content-Type': 'application/x-www-form-urlencoded'}, raw=True)
        self.assertEqual(s, 303)
        type(self).cookie = r.getheader('Set-Cookie').split(';')[0]

    def adm(self, method, path, body=None):
        if self.cookie is None:
            self.login()
        s, b = self.call(method, path, body, headers={'Cookie': self.cookie})
        if s == 401:                                        # 12 hours idle (the tests move the clock by days)
            self.login()
            s, b = self.call(method, path, body, headers={'Cookie': self.cookie})
        return s, b

    def tab(self, tab='pending', **q):
        qs = '&'.join('%s=%s' % kv for kv in q.items())
        s, b = self.adm('GET', '/admin/api/queue?tab=%s&%s' % (tab, qs))
        self.assertEqual(s, 200)
        return b

    def rows(self, tab='pending', kind=None):
        return [r for r in self.tab(tab)['items'] if kind is None or r['kind'] == kind]

    def detail(self, iid):
        s, b = self.adm('GET', '/admin/api/queue/' + iid)
        self.assertEqual(s, 200, b)
        return b

    def act(self, iid, action, **body):
        return self.adm('POST', '/admin/api/queue/%s/%s' % (iid, action), body)

    # ---- proposals and the map

    def accounts(self, n, tag='A'):
        return [self.new('%s%d' % (tag, i))[0] for i in range(n)]

    def propose(self, acc, batch, say='תיקון'):
        return self.app.st.add_proposal(acc, ISCHGL, say, batch, 2)

    def map(self, n):
        s, b = self.call('GET', '/v1/site/%s/map?version=%s' % (ISCHGL, n))
        self.assertEqual(s, 200, b)
        return b

    def doc_obj(self, oid):
        return self.mq.v.current(ISCHGL)[1]['objects'][oid]

    def name_item(self, value='Idalp Bahn', n=3, oid=LIFT):
        accs = self.accounts(n, 'N%s' % secrets.token_hex(2))
        for a in accs:
            self.propose(a, name_batch(oid, value))
        self.sweep()
        items = [r for r in self.rows(kind='name') if r['status'] in ('waiting', 'ready')]
        return items[-1], accs


# ====================================================================== small change: a name

class NameByItself(PQ):
    def test_three_spellings_clock_then_the_night(self):
        accs = self.accounts(4)
        self.propose(accs[0], name_batch(LIFT, 'Idalp Bahn'), 'הרכבל נקרא Idalp Bahn')
        self.propose(accs[1], name_batch(LIFT, 'idalp-bahn'))
        self.propose(accs[2], name_batch(LIFT, 'IDALP BAHN'))
        self.propose(accs[3], name_batch(LIFT, 'Idalpbahn 2'))
        self.sweep()
        rows = self.rows(kind='name')
        self.assertEqual(len(rows), 2, rows)
        clock = [r for r in rows if r['status'] == 'ready']
        other = [r for r in rows if r['status'] == 'waiting']
        self.assertEqual(len(clock), 1)
        self.assertEqual(clock[0]['tag'], 'יתפרסם לבד בעוד 48 שעות')
        self.assertEqual(other[0]['tag'], 'ממתין')
        iid = clock[0]['id']
        d = self.detail(iid)
        self.assertEqual((d['evidence']['accounts'], d['evidence']['proposed']), (3, 'Idalp Bahn'))
        self.assertEqual(d['size'], 'small')
        self.assertIn('approve', d['can'])
        self.sweep(ts.T0 + 47 * HOUR + 30 * MIN)
        self.assertEqual(self.detail(iid)['tag'], 'יתפרסם לבד בעוד 1 שעות')
        self.assertEqual(self.detail(iid)['tag_class'], 'warn')        # less than an hour: the warning colour
        self.sweep(ts.T0 + 48 * HOUR)
        d = self.detail(iid)
        self.assertEqual((d['status'], d['tag']), ('approved', 'אושר, יתפרסם ב-03:00'))
        self.assertIn(iid, [r['id'] for r in self.rows()])               # still in "ממתינים"
        self.sweep(at(3, 2, 59))                                         # 29.12 02:59: the night has not come
        self.assertEqual(self.state()['version'], 1)
        self.sweep(at(3, 3, 0))
        self.assertEqual(self.state()['version'], 2)
        pub = self.rows('published')
        self.assertEqual([(r['id'], r['tag']) for r in pub], [(iid, 'פורסם לבד')])
        self.assertNotIn(iid, [r['id'] for r in self.rows()])
        # the map call: the change since version 1, as ops of the edit flow
        m = self.map(1)
        self.assertEqual((m['version'], m['count']), (2, 1))
        c = m['changes'][0]
        self.assertEqual(c['v'], 2)
        self.assertEqual(c['ops'], [{'op': 'set', 'id': LIFT, 'props': {'name': 'Idalp Bahn'}}])
        self.assertEqual(c['res'], [{'id': LIFT}])
        self.assertEqual(self.map(2), {'site': ISCHGL, 'version': 2, 'same': True})
        full = self.map(0)
        self.assertEqual(full['full']['objects'][LIFT]['name'], 'Idalp Bahn')
        # the phone's fold of the change on version 1 gives the server's version 2 (tools/sitedoc, the reference
        # the Kotlin DocOps follows)
        ops = self.mq.v.ops()
        base = mapversions.load_base(ISCHGL)
        folded, rep = ops.fold(base, [c], [], self.mq.v.ctx(ISCHGL))
        self.assertEqual(rep['rejected'], [])
        self.assertEqual(folded['objects'][LIFT], full['full']['objects'][LIFT])
        # partner points: a TODO row for each of the three proposers, and none for the fourth
        pts = self.app.st.q('SELECT account, points, status FROM partner_points WHERE item=? ORDER BY account', iid)
        self.assertEqual(sorted(pts), sorted((a, 30, 'todo') for a in accs[:3]))
        self.assertEqual(self.app.st.one('SELECT status FROM proposals WHERE account=?', accs[0])[0], 'published')
        # every step is in the log, automatic ones by the rules
        log = [r[0] for r in self.app.st.q('SELECT action FROM queue_log WHERE item=? ORDER BY t, rowid', iid)]
        self.assertEqual(log, ['create', 'ready', 'approve', 'publish'])
        self.assertEqual(self.app.st.one("SELECT by FROM queue_log WHERE item=? AND action='publish'", iid)[0], 'rules')


# ====================================================================== who counts

class OneAccountThrice(PQ):
    def test_counts_once(self):
        a = self.accounts(1)[0]
        for _ in range(3):
            self.propose(a, name_batch(LIFT, 'Idalp Bahn'))
        self.sweep()
        rows = self.rows(kind='name')
        self.assertEqual([(r['status'], r['tag']) for r in rows], [('waiting', 'ממתין')])
        self.sweep(ts.T0 + 3 * DAY)
        self.assertEqual(self.rows(kind='name')[0]['status'], 'waiting')


class RejectedProposer(PQ):
    def test_three_rejections_in_30_days_do_not_count(self):
        bad, a, b, c = self.accounts(4)
        st = self.app.st
        for k in range(3):                                   # three of his proposals rejected in the last 30 days
            pid = self.propose(bad, name_batch('lift:a1', 'X%d' % k))
            st.q("INSERT INTO prop_decisions VALUES(?,'rejected',?)", pid, ts.T0 - (20 - k) * DAY)
        for acc in (bad, a, b):
            self.propose(acc, name_batch(LIFT, 'Idalp Bahn'))
        self.sweep()
        r = [x for x in self.rows(kind='name') if self.detail(x['id'])['evidence'].get('proposed') == 'Idalp Bahn'][0]
        d = self.detail(r['id'])
        self.assertEqual((d['status'], d['evidence']['accounts']), ('waiting', 2))
        self.propose(c, name_batch(LIFT, 'idalp bahn'))
        self.sweep()
        self.assertEqual(self.detail(r['id'])['status'], 'ready')


class LockedElement(PQ):
    def test_items_but_no_clock(self):
        s, b = self.adm('POST', '/admin/api/lock', {'site': ISCHGL, 'ref': LIFT_REF})
        self.assertEqual(s, 200)
        self.assertEqual(b['locked_until'], ts.T0 + 90 * DAY)
        r, _ = self.name_item()
        self.assertEqual(r['status'], 'ready')
        self.assertEqual(r['tag'], 'מוכן לאישור')                     # no 48-hour clock
        self.assertEqual(r['locked_until'], ts.T0 + 90 * DAY)
        self.sweep(ts.T0 + 49 * HOUR)
        self.sweep(at(5, 3, 30))
        self.assertEqual(self.detail(r['id'])['status'], 'ready')
        self.assertEqual(self.state()['version'], 1)
        # a second press frees the element
        self.assertIsNone(self.adm('POST', '/admin/api/lock', {'site': ISCHGL, 'ref': LIFT_REF})[1]['locked_until'])


# ====================================================================== a line: one account and the segments

class LineWithSegments(PQ):
    def reshape(self, metres):
        """A batch that moves the top of lift B3 [metres] sideways, and the new line of the lift."""
        ops = self.mq.v.ops()
        _, doc = self.mq.v.current(ISCHGL)
        o = doc['objects'][LIFT]
        P = ops.lift_chain(o)
        rev = ops.lift_reversed(o, self.mq.v.heights(ISCHGL))
        A, Q = (P[0], P[-1]) if rev else (P[-1], P[0])          # the top end, and the bottom end that stays
        dx, dy = A[0] - Q[0], A[1] - Q[1]
        L = (dx * dx + dy * dy) ** 0.5
        to = [round(A[0] - dy / L * metres), round(A[1] + dx / L * metres)]
        batch = {'batch': secrets.token_hex(4), 'ops': [{'op': 'reshape_lift', 'id': LIFT, 'end': 'top',
                                                        'to': {'ref': LIFT, 'where': 'top'}}],
                 'res': [{'id': LIFT, 'at_m': to}]}
        new = ops.apply_batch(doc, batch, self.mq.v.ctx(ISCHGL), [], live=False)[0]
        return batch, ops.lift_chain(new['objects'][LIFT])

    def lift_seg(self, chain, day):
        line = []
        for i, (e, n) in enumerate(chain):
            lat, lon = self.geo.ll(e, n)
            line.append([round(lat, 6), round(lon, 6), 1400 + 20 * i])
        s, b = self.seg(LIFT_REF, day, kind='lift', line=line)
        self.assertEqual((s, b), (200, {'ok': True}))

    def test_ten_matching_segments_start_the_clock(self):
        batch, chain = self.reshape(20)
        a = self.accounts(1)[0]
        self.propose(a, batch, 'התחנה העליונה זזה')
        for k in range(9):
            self.lift_seg(chain, D(-1 - k))
        self.lift_seg(self.geo.lifts[LIFT_REF]['line'], D(-1))      # the old line does not match
        self.sweep()
        r = self.rows(kind='line')
        self.assertEqual(len(r), 1)
        d = self.detail(r[0]['id'])
        self.assertEqual((d['status'], d['evidence']['segments'], d['size']), ('waiting', 9, 'small'))
        self.assertIn('9 מקטעים', d['why'])
        self.assertGreaterEqual(len(d['segments']), 10)
        self.assertNotEqual(d['geo']['before']['lines'], d['geo']['after']['lines'])
        self.lift_seg(chain, D(-12))
        self.sweep(ts.T0 + 20 * MIN)
        d = self.detail(r[0]['id'])
        self.assertEqual((d['status'], d['evidence']['segments']), ('ready', 10))
        self.assertEqual(d['tag'], 'יתפרסם לבד בעוד 48 שעות')



class LineLarge(LineWithSegments):
    test_ten_matching_segments_start_the_clock = None

    def test_more_than_30_m_is_large(self):
        batch, _ = self.reshape(60)
        for acc in self.accounts(3, 'L'):
            self.propose(acc, dict(batch, batch=secrets.token_hex(4)))
        self.sweep()
        d = self.detail([r for r in self.rows(kind='line') if self.detail(r['id'])['size'] == 'large'][0]['id'])
        self.assertEqual((d['status'], d['tag']), ('ready', 'מוכן לאישור'))
        self.sweep(ts.T0 + 3 * DAY)
        self.assertEqual(self.detail(d['id'])['status'], 'ready')


# ====================================================================== a new run: the admin and the colour

class NewRunApproved(PQ):
    def test_colour_first_then_the_night(self):
        for d in range(-5, 0):
            for _ in range(4):
                self.assertEqual(self.seg('off', D(d), line=self.way(0, 0))[0], 200)
        self.sweep()
        r = self.rows(kind='new_run')
        self.assertEqual(len(r), 1)
        self.assertEqual(r[0]['summary'], '20 מקטעים ב-5 ימים')
        iid = r[0]['id']
        d = self.detail(iid)
        self.assertEqual((d['suggested_color'], len(d['segments']), len(d['per_day'])), ('red', 20, 5))
        self.assertEqual(d['proposals'], [])
        self.assertIn('ask', d['can'])
        s, b = self.act(iid, 'approve')
        self.assertEqual((s, b['error']), (400, 'need_color'))
        self.to(at(0, 14, 0))
        s, b = self.act(iid, 'approve', fix={'color': 'red'})
        self.assertEqual(s, 200, b)
        d = self.detail(iid)
        self.assertEqual((d['status'], d['tag']), ('approved', 'אושר, יתפרסם ב-03:00'))
        self.assertIn(iid, [x['id'] for x in self.rows()])
        self.assertIn('unapprove', d['can'])
        self.sweep(at(0, 23, 0))
        self.assertEqual(self.state()['version'], 1)                     # not the same day
        self.sweep(at(1, 3, 0))
        self.assertEqual(self.state()['version'], 2)
        self.assertEqual([(x['id'], x['tag']) for x in self.rows('published')], [(iid, 'פורסם באישור')])
        m = self.map(1)
        self.assertNotIn('changes', m)                                   # a new run is not an edit op: the doc
        runs = [(k, o) for k, o in m['full']['objects'].items() if 'queue:' + iid in (o.get('src') or [])]
        self.assertEqual(len(runs), 1)
        uid, o = runs[0]
        self.assertTrue(uid.startswith('u:'))
        self.assertEqual((o['kind'], o['props']['grade']), ('run', 'red'))
        self.assertGreaterEqual(len(o['segs'][0]['line']), 2)
        # the rules read the published map: the run is there, and its way is not proposed again
        self.assertIn('piste:' + uid, self.mf.geo(ISCHGL).runs)
        self.sweep(at(2, 0, 30))
        self.assertEqual(len(self.queue('new_run')), 1)


# ====================================================================== publish now, undo

class PublishNowAndUndo(PQ):
    def test_now_and_undo(self):
        old = self.doc_obj(LIFT)['name']
        r, accs = self.name_item('Idalp Bahn')
        ch = tm.SiteStream(self.port)
        ch.wait(lambda st: st['version'] == 1)
        s, b = self.act(r['id'], 'approve', now=True)
        self.assertEqual((s, b['version']), (200, 2))
        ch.wait(lambda st: st['version'] == 2)                           # the phones at the site see it at once
        self.assertEqual(self.map(1)['count'], 1)
        self.assertEqual(self.rows('published')[0]['tag'], 'פורסם באישור')
        self.assertEqual(self.app.st.one('SELECT COUNT(*) FROM partner_points WHERE item=?', r['id'])[0], 3)
        # undo at night
        self.assertEqual(self.act(r['id'], 'undo', now=False)[0], 200)
        self.assertEqual(self.rows('published')[0]['tag'], 'יבוטל ב-03:00')
        self.sweep(at(0, 23, 0))
        self.assertEqual(self.state()['version'], 2)
        self.sweep(at(1, 3, 1))
        self.assertEqual(self.state()['version'], 3)
        m = self.map(2)
        self.assertEqual(m['full']['objects'][LIFT]['name'], old)        # an undo is answered with the whole doc
        self.assertEqual(self.map(1)['full']['objects'][LIFT]['name'], old)
        rej = self.rows('rejected')
        self.assertEqual([(x['id'], x['tag']) for x in rej], [(r['id'], 'בוטל אחרי פרסום')])
        # publish now, then undo now
        r2, _ = self.name_item('Silvretta Idjoch')
        self.assertEqual(self.act(r2['id'], 'approve', now=True)[1]['version'], 4)
        self.assertEqual(self.doc_obj(LIFT)['name'], 'Silvretta Idjoch')
        s, b = self.act(r2['id'], 'undo', now=True)
        self.assertEqual((s, b['version']), (200, 5))
        self.assertEqual(self.doc_obj(LIFT)['name'], old)
        rows = self.app.st.q('SELECT v, kind, undoes, undone_by FROM map_versions WHERE site=? ORDER BY v', ISCHGL)
        self.assertEqual(rows, [(1, 'base', None, None), (2, 'ops', None, 3), (3, 'undo', 2, None),
                                (4, 'ops', None, 5), (5, 'undo', 4, None)])
        ch.close()


class UnapproveAndReject(PQ):
    def test_unapprove_reject_and_return(self):
        r, accs = self.name_item('Idalp Bahn')
        iid = r['id']
        self.assertEqual(self.act(iid, 'approve')[0], 200)
        self.assertEqual(self.act(iid, 'unapprove')[0], 200)
        d = self.detail(iid)
        self.assertEqual((d['status'], d['tag']), ('ready', 'מוכן לאישור'))   # the admin touched it: no clock
        self.sweep(ts.T0 + 49 * HOUR)
        self.sweep(at(3, 3, 30))
        self.assertEqual((self.detail(iid)['status'], self.state()['version']), ('ready', 1))
        # a reason is required
        s, b = self.act(iid, 'reject')
        self.assertEqual((s, b['error'], b['he']), (400, 'need_reason', 'בחרו סיבה'))
        self.assertEqual(self.act(iid, 'reject', reason='other', text='ab')[1]['error'], 'need_reason_text')
        self.assertEqual(self.act(iid, 'reject', reason='wrong', shown={'accounts': 3})[0], 200)
        self.assertEqual([(x['id'], x['tag']) for x in self.rows('rejected')], [(iid, 'נדחה')])
        self.sweep(at(6, 3, 30))
        self.assertEqual(self.state()['version'], 1)
        self.assertEqual(self.app.st.one("SELECT COUNT(*) FROM proposals WHERE status='rejected'")[0], 3)
        ev = json.loads(self.app.st.one("SELECT evidence FROM queue_log WHERE item=? AND action='reject'", iid)[0])
        self.assertEqual(ev['shown'], {'accounts': 3})                   # logged with the evidence that was shown
        # the lock rule: 5 new accounts after the rejection are not enough, the 6th makes a "returns" item
        new = self.accounts(6, 'R')
        for a in new[:5]:
            self.propose(a, name_batch(LIFT, 'Idalp Bahn'))
        self.sweep(at(6, 4, 0))
        self.assertEqual(self.rows(kind='name'), [])
        self.propose(new[5], name_batch(LIFT, 'Idalp Bahn'))
        self.sweep(at(6, 4, 30))
        rows = self.rows(kind='name')
        self.assertEqual([(x['status'], x['tag']) for x in rows], [('ready', 'חוזר אחרי דחייה')])
        self.sweep(at(9, 4, 0))
        self.assertEqual(self.detail(rows[0]['id'])['status'], 'ready')      # never publishes by itself
        # reopen takes the old item back to "ממתינים"
        self.assertEqual(self.act(iid, 'reopen')[0], 200)
        self.assertEqual(self.detail(iid)['status'], 'waiting')


class RemovalOnlyByAdmin(PQ):
    def test_not_by_itself_after_30_days(self):
        for a in self.accounts(3):
            self.propose(a, delete_batch('run:23'))
        self.sweep()
        r = self.rows(kind='remove_run')
        self.assertEqual([(x['status'], x['tag']) for x in r], [('ready', 'מוכן לאישור')])
        for day in (2, 10, 31):
            self.sweep(at(day, 3, 30))
        self.assertEqual(self.detail(r[0]['id'])['status'], 'ready')
        self.assertEqual(self.state()['version'], 1)
        # ask the skiers: the closure question of the run, once
        s, b = self.act(r[0]['id'], 'ask')
        self.assertEqual(s, 200, b)
        q = [x for x in self.questions('closed') if x['ref'] == 'piste:run:23']
        self.assertEqual(len(q), 1)
        self.assertEqual(self.act(r[0]['id'], 'ask')[1]['error'], 'asked')
        # the admin approves it with "פרסם עכשיו": the run is deleted in version 2
        self.assertEqual(self.act(r[0]['id'], 'approve', now=True)[1]['version'], 2)
        self.assertEqual(self.map(1)['changes'][0]['ops'], [{'op': 'delete', 'id': 'run:23'}])
        self.assertNotIn('piste:run:23', self.mf.geo(ISCHGL).runs)


# ====================================================================== manual state

class ManualState(PQ):
    def test_closed_until_16(self):
        R = 'piste:run:7'
        s, b = self.adm('POST', '/admin/api/state', {'site': ISCHGL, 'ref': R, 'state': 'closed',
                                                     'until_local': '2026-12-26T16:00'})
        self.assertEqual(s, 200, b)
        until = at(0, 16, 0)
        self.assertEqual(self.state()['status'], {R: {'state': 'closed', 'until': until, 'by': 'admin'}})
        self.segs(R, 3)                                       # segments do not open an admin's state
        self.sweep(at(0, 15, 59))
        self.assertIn(R, self.state()['status'])
        self.sweep(at(0, 16, 0))
        self.assertEqual(self.state()['status'], {})
        log = self.app.st.q("SELECT state, by FROM ref_state_log WHERE site=? AND ref=? ORDER BY t, rowid", ISCHGL, R)
        self.assertEqual(log[0], ('closed', 'admin'))


class ManualStateLimits(PQ):
    def test_end_time_rules(self):
        R = 'piste:run:7'
        bad = [{'state': 'closed_today', 'until_local': '2026-12-27T10:00'},     # after the site's midnight
               {'state': 'closed', 'until_local': '2026-12-26T09:00'},           # in the past
               {'state': 'closed', 'until': ts.T0 + 31 * DAY},                    # more than 30 days
               {'state': 'closed'},                                              # no end time
               {'state': 'gone', 'until': ts.T0 + HOUR}]
        for b in bad:
            s, out = self.adm('POST', '/admin/api/state', dict(b, site=ISCHGL, ref=R))
            self.assertEqual(s, 400, (b, out))
        s, _ = self.adm('POST', '/admin/api/state', {'site': ISCHGL, 'ref': R, 'state': 'closed_today',
                                                     'until_local': '2026-12-27T00:00'})
        self.assertEqual(s, 200)


# ====================================================================== the screens and the map call

class Screens(PQ):
    def test_no_identity_auth_and_empty(self):
        self.assertEqual(self.call('GET', '/admin/api/queue')[0], 401)
        self.assertEqual(self.call('POST', '/admin/api/lock', {'site': ISCHGL, 'ref': LIFT_REF})[0], 401)
        s, page = self.call('GET', '/admin/queue')
        self.assertIn('כניסה', page.decode('utf-8'))                    # the sign-in page without a cookie
        self.assertEqual(self.tab()['items'], [])
        s, page = self.call('GET', '/admin/queue', headers={'Cookie': self.cookie})
        self.assertIn('אין שינויים שממתינים', page.decode('utf-8'))
        self.assertEqual(self.tab()['counts'], {'pending': 0, 'published': 0, 'rejected': 0})
        a, ta = self.new('Secret Display')
        b, tb = self.new('Other Secret')
        self.propose(a, name_batch(LIFT, 'Idalp Bahn'), 'שם חדש לרכבל')
        self.propose(b, name_batch(LIFT, 'Idalp Bahn'), 'שם חדש לרכבל')
        self.propose(a, name_batch(LIFT, 'Idalp Bahn'), 'שוב')
        self.sweep()
        r = self.rows(kind='name')[0]
        d = self.detail(r['id'])
        self.assertEqual([p['who'] for p in d['proposals']], ['גולש א׳', 'גולש ב׳', 'גולש א׳'])
        text = json.dumps(self.tab()) + json.dumps(d)
        for secret in (a, b, ta, tb, 'Secret Display', 'Other Secret', 'speed'):
            self.assertNotIn(secret, text)
        self.assertEqual(self.tab(kind='name')['counts']['pending'], 1)
        self.assertEqual(self.tab(kind='new_run')['counts']['pending'], 0)
        self.assertEqual(self.tab(site=ISCHGL)['counts']['pending'], 1)


class MapCall(PQ):
    def test_map_call(self):
        self.assertEqual(self.map(1), {'site': ISCHGL, 'version': 1, 'same': True})
        for n in ('0', 'abc', '7', ''):
            m = self.map(n)
            self.assertEqual((m['version'], m['full']['site']), (1, ISCHGL))
        self.assertEqual(self.call('GET', '/v1/site/ffffffffffff/map?version=1')[0], 404)
        # packed for a phone that accepts gzip (OkHttp asks for it and unpacks by itself)
        s, raw, r = self.call('GET', '/v1/site/%s/map?version=0' % ISCHGL, headers={'Accept-Encoding': 'gzip'},
                              raw=True)
        self.assertEqual((s, r.getheader('Content-Encoding')), (200, 'gzip'))
        self.assertEqual(json.loads(gzip.decompress(raw))['full']['site'], ISCHGL)
        # no account needed, none read
        self.assertEqual(self.call('GET', '/v1/site/%s/map?version=1' % ISCHGL,
                                   headers={'Authorization': 'Bearer x'})[0], 200)


class LongList(PQ):
    def test_long_list_is_the_whole_doc(self):
        for v in ('One', 'Two'):
            r, _ = self.name_item('Idalp %s' % v)
            self.act(r['id'], 'approve', now=True)
        self.assertEqual(self.map(1)['count'], 2)
        keep = mapversions.MAP_CHANGES_MAX
        mapversions.MAP_CHANGES_MAX = 1
        try:
            m = self.map(1)
            self.assertEqual((m['version'], m['full']['objects'][LIFT]['name']), (3, 'Idalp Two'))
            self.assertEqual(self.map(2)['count'], 1)
        finally:
            mapversions.MAP_CHANGES_MAX = keep
        # version 1 is kept as it was; when the app later ships another doc, "version 1" is no base for the changes
        st = self.app.st
        self.assertIsNotNone(st.one("SELECT doc FROM map_versions WHERE site=? AND v=1", ISCHGL)[0])
        st.q("UPDATE map_versions SET sha1='other' WHERE site=? AND v=1", ISCHGL)
        m = self.map(1)
        self.assertEqual((m['version'], 'full' in m), (3, True))
        self.assertEqual(self.map(2)['count'], 1)


class ApproveWithFix(PQ):
    def test_fix_rules(self):
        r, _ = self.name_item('Idalp Bahn')
        s, b = self.act(r['id'], 'approve', fix={'name': 'x' * 41})
        self.assertEqual((s, b['error']), (400, 'bad_name'))
        s, b = self.act(r['id'], 'approve', now=True, fix={'name': 'Idalpbahn'})
        self.assertEqual((s, b['version']), (200, 2))
        self.assertEqual(self.doc_obj(LIFT)['name'], 'Idalpbahn')
        # a new run whose fixed line leaves the site is not saved
        for d in range(-5, 0):
            for _ in range(4):
                self.seg('off', D(d), line=self.way(0, 0))
        self.sweep()
        iid = self.rows(kind='new_run')[0]['id']
        s, b = self.act(iid, 'approve', fix={'color': 'blue', 'line': '47.5, 11.0\n47.51, 11.01'})
        self.assertEqual((s, b['error'], b['he']), (400, 'line_outside', 'הקו יוצא מגבול האתר'))
        self.assertEqual(self.detail(iid)['status'], 'waiting')               # the item stays as it was
        line = [[p[0], p[1]] for p in self.way(0, 0)]
        s, b = self.act(iid, 'approve', now=True, fix={'color': 'blue', 'name': 'Skiroute 99', 'line': line})
        self.assertEqual((s, b['version']), (200, 3))
        o = [o for o in self.mq.v.current(ISCHGL)[1]['objects'].values() if 'queue:' + iid in (o.get('src') or [])][0]
        self.assertEqual((o['name'], o['props']['grade'], len(o['segs'][0]['line'])), ('Skiroute 99', 'blue', 13))


# ====================================================================== found in review

def utc(y, mo, d, h=0, mi=0):
    import datetime
    return int(datetime.datetime(y, mo, d, h, mi, tzinfo=datetime.timezone.utc).timestamp() * 1000)


class NightlyAcrossSummerTime(PQ):
    def test_03_00_site_time_on_the_change_nights(self):
        s = self.app.st.cat.by_id[ISCHGL]
        nn = mapqueue.MapQueue.next_nightly
        self.assertEqual(nn(s, utc(2026, 12, 26, 12)), utc(2026, 12, 27, 2))        # winter: 03:00 CET
        self.assertEqual(nn(s, utc(2026, 12, 27, 2)), utc(2026, 12, 28, 2))         # exactly 03:00: the next night
        self.assertEqual(nn(s, utc(2027, 3, 27, 12)), utc(2027, 3, 28, 1))          # clocks go forward: 03:00 CEST
        self.assertEqual(nn(s, utc(2026, 10, 24, 12)), utc(2026, 10, 25, 2))        # clocks go back: 03:00 CET
        self.assertEqual(nn(s, utc(2026, 7, 1, 12)), utc(2026, 7, 2, 1))            # summer: 03:00 CEST
        # the admin's end time typed in site time, on the night the clocks go forward
        self.assertEqual(mapqueue.MapQueue.local_to_ms(s, '2027-03-28T10:00'), utc(2027, 3, 28, 8))


class ReturnsPaysOnlyTheNewProposers(PQ):
    def test_rejected_proposals_earn_nothing(self):
        r, old = self.name_item('Idalp Bahn')
        self.assertEqual(self.act(r['id'], 'reject', reason='wrong')[0], 200)
        self.to(ts.T0 + 10 * MIN)
        new = self.accounts(6, 'R')
        for a in new:
            self.propose(a, name_batch(LIFT, 'Idalp Bahn'))
        self.sweep(ts.T0 + HOUR)
        ret = [x for x in self.rows(kind='name') if x['status'] == 'ready']
        self.assertEqual([x['tag'] for x in ret], ['חוזר אחרי דחייה'])
        self.assertEqual(len(self.detail(ret[0]['id'])['proposals']), 6)   # only the proposals after the rejection
        self.assertEqual(self.act(ret[0]['id'], 'approve', now=True)[0], 200)
        paid = {a for (a,) in self.app.st.q('SELECT account FROM partner_points WHERE item=?', ret[0]['id'])}
        self.assertEqual(paid, set(new))
        for a in old:
            self.assertEqual(self.app.st.one('SELECT status FROM proposals WHERE account=?', a)[0], 'rejected')
        # the name is on the map now: the same name proposed again makes no item
        for a in self.accounts(3, 'S'):
            self.propose(a, name_batch(LIFT, 'Idalp Bahn'))
        self.sweep(ts.T0 + 2 * HOUR)
        self.assertEqual([x for x in self.rows(kind='name')], [])


class FailedPublishIsNotRetriedEveryMinute(PQ):
    def test_back_to_the_admin_once(self):
        r, _ = self.name_item('Idalp Bahn')
        self.assertEqual(self.act(r['id'], 'approve')[0], 200)              # tonight at 03:00
        # the rules had closed the lift; then the admin removes it at once
        self.app.st.q("INSERT INTO ref_state VALUES(?,?,'closed',NULL,'rules',?,0,NULL)", ISCHGL, LIFT_REF, ts.T0)
        for a in self.accounts(3, 'D'):
            self.propose(a, delete_batch(LIFT))
        self.sweep()
        rem = self.rows(kind='remove_lift')
        self.assertEqual(len(rem), 1)
        self.assertEqual(self.act(rem[0]['id'], 'approve', now=True)[1]['version'], 2)
        self.assertNotIn(LIFT_REF, self.state()['status'])                   # no state left on a removed lift
        self.sweep(at(1, 3, 0))                                              # the name of a removed lift fails
        self.sweep(at(1, 3, 1))
        self.sweep(at(1, 3, 2))
        d = self.detail(r['id'])
        self.assertEqual((d['status'], d['note'], self.state()['version']), ('ready', 'publish_failed', 2))
        self.assertIn('הפרסום נכשל', d['why'])
        n = self.app.st.one("SELECT COUNT(*) FROM queue_log WHERE item=? AND action='publish_failed'", r['id'])[0]
        self.assertEqual(n, 1)
        self.sweep(at(4, 3, 30))                                             # no clock any more: not approved again
        self.assertEqual(self.detail(r['id'])['status'], 'ready')


class RefusedAdminCalls(PQ):
    def test_bad_lock_and_wrong_question(self):
        s, b = self.adm('POST', '/admin/api/lock', {'site': ISCHGL, 'ref': 'piste:'})
        self.assertEqual((s, b['error']), (400, 'bad_ref'))
        r, _ = self.name_item('Idalp Bahn')
        self.assertNotIn('ask', self.detail(r['id'])['can'])
        s, b = self.act(r['id'], 'ask')                                     # a name has no question of rule 18
        self.assertEqual((s, b['error']), (409, 'no_question'))
        self.assertEqual(self.questions(), [])
        s, b = self.adm('POST', '/admin/api/state', {'site': ISCHGL, 'ref': 'piste:run:7', 'state': 'closed',
                                                     'until': ts.T0 + HOUR, 'item': 'ffffffffffffffff'})
        self.assertEqual(s, 404)
        self.assertEqual(self.state()['status'], {})                         # nothing written


class NamesNormalised(unittest.TestCase):
    def test_same_change(self):
        n = mapqueue.norm_name
        self.assertEqual({n('Idalp Bahn'), n('idalp-bahn'), n('IDALP BAHN')}, {'idalpbahn'})
        self.assertNotEqual(n('Idalpbahn 2'), n('Idalp Bahn'))
        self.assertEqual(n('אידיוך.'), n('אידיוך'))


if __name__ == '__main__':
    unittest.main()
