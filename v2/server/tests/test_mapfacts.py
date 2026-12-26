"""Segments, questions, answers and the run and lift states of spec 12, over real HTTP with a clock the tests move.

Synthetic lines only, on the Ischgl site doc (the real recordings never enter the repo). History that a test
cannot send through the API (presence counts and segment counts of past days) is written into the tables the way
the sweeper leaves them, like the spec's test tool that "injects segments, presence beacons and answers".

    python -I -X utf8 -m unittest discover -s v2/server/tests -v
"""
import datetime
import http.client
import json
import random
import secrets
import threading
import time
import unittest

import test_server as ts
from skiin import mapfacts

ISCHGL = ts.ISCHGL
HOUR, MIN, DAY = 3_600_000, 60_000, 86_400_000
MIDNIGHT = ts.T0 - 10 * HOUR                     # 26.12.2026 00:00 in Ischgl


def at(days, hh=0, mm=0):
    return MIDNIGHT + days * DAY + hh * HOUR + mm * MIN


def D(days):
    return (datetime.date(2026, 12, 26) + datetime.timedelta(days=days)).isoformat()


class SiteStream:
    """Reads the site channel in a thread."""

    def __init__(self, port, site=ISCHGL):
        self.events, self.c = [], http.client.HTTPConnection('127.0.0.1', port, timeout=30)
        self.c.request('GET', '/v1/site/%s/stream' % site)
        self.r = self.c.getresponse()
        self.status = self.r.status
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
        except (OSError, ValueError):
            pass

    def wait(self, pred, timeout=5):
        end = time.time() + timeout
        while time.time() < end:
            for e, d in list(self.events):
                if e == 'state' and pred(d):
                    return d
            time.sleep(0.02)
        raise AssertionError('no matching state: %s' % self.events[-1:])

    def close(self):
        self.c.close()


class MF(ts.Base):
    @classmethod
    def setUpClass(cls):
        super().setUpClass()
        cls.mf = cls.app.mf
        cls.geo = cls.mf.geo(ISCHGL)
        cls.site = cls.app.st.cat.by_id[ISCHGL]
        cls.rnd = random.Random(7)

    def setUp(self):
        self.clock.t = ts.T0

    # ---- the clock and the sweeper

    def to(self, t):
        self.clock.t = t

    def sweep(self, t=None):
        """Store.sweep as the server runs it, but with the map step called directly so a failure fails the test."""
        if t is not None:
            self.clock.t = t
        st = self.app.st
        hooks, st.sweep_hooks = st.sweep_hooks, []
        try:
            st.sweep()
        finally:
            st.sweep_hooks = hooks
        self.mf.tick()

    # ---- the API

    def seg(self, ref, day=None, kind=None, line=None, sid=None, part='mid', headers=None):
        kind = kind or ('lift' if ref.startswith('lift:') else 'run')
        body = {'id': sid or secrets.token_hex(8), 'site': ISCHGL, 'ref': ref, 'kind': kind, 'map_version': 1,
                'date': day or D(0), 'part': part, 'line': line or self.line_of(ref)}
        return self.call('POST', '/v1/segments', body, headers=headers)

    def segs(self, ref, n, day=None):
        for _ in range(n):
            s, b = self.seg(ref, day)
            self.assertEqual((s, b), (200, {'ok': True}))

    def line_of(self, ref):
        g = self.geo
        ref = mapfacts.sitegeo.canon_ref(ref) or ''
        P = g.lifts[ref]['line'] if ref in g.lifts else g.runs[ref]['polys'][0] if ref in g.runs \
            else g.runs['piste:run:1']['polys'][0]
        out = []
        for i, (e, n) in enumerate(P):
            lat, lon = g.ll(e, n)
            out.append([round(lat, 6), round(lon, 6), 2400 - 5 * i])
        return out

    def way(self, e0, n0):
        """A synthetic off-map way: 600 m, falling 30%, a few metres of scatter per segment."""
        dx, dy = self.rnd.uniform(-6, 6), self.rnd.uniform(-6, 6)
        out = []
        for i in range(13):
            lat, lon = self.geo.ll(e0 + i * 50 + dx, n0 - i * 10 + dy)
            out.append([round(lat, 6), round(lon, 6), 2400 - i * 15])
        return out

    def pids(self, n, tag):
        for i in range(n):
            self.assertEqual(self.call('POST', '/v1/presence', {'site': ISCHGL, 'pid': '%s-%06d' % (tag, i)})[0], 200)

    def answer(self, qid, a, w=2):
        return self.call('POST', '/v1/answers', {'question': qid, 'answer': a, 'weight': w})

    def state(self):
        s, b = self.call('GET', '/v1/site/%s/state' % ISCHGL)
        self.assertEqual(s, 200)
        return b

    def questions(self, kind=None):
        return [q for q in self.state()['questions'] if kind is None or q['kind'] == kind]

    # ---- history, written the way the sweeper leaves it

    def history(self, days, presence=60, refs=None):
        """Past days: presence_day (the day's different skiers) and seg_day (segments per ref)."""
        st = self.app.st
        for d in days:
            st.q('INSERT OR REPLACE INTO presence_day VALUES(?,?,?,?)', ISCHGL, D(d), -1, presence)
            for ref, n in (refs or {}).items():
                st.q('INSERT OR REPLACE INTO seg_day VALUES(?,?,?,?)', ISCHGL, ref, D(d), n)

    def queue(self, kind=None):
        rows = self.app.st.q('SELECT id, kind, ref, status, tag, ask_until, note, color, evidence, line '
                             'FROM map_queue WHERE site=? ORDER BY created, id', ISCHGL)
        keys = ('id', 'kind', 'ref', 'status', 'tag', 'ask_until', 'note', 'color', 'evidence', 'line')
        out = [dict(zip(keys, r)) for r in rows]
        for x in out:
            x['evidence'] = json.loads(x['evidence'])
        return [x for x in out if kind is None or x['kind'] == kind]


# ====================================================================== segments

class Segments(MF):
    def test_stored_as_the_spec_says_and_once(self):
        sid = secrets.token_hex(8)
        s, b = self.seg('piste:1', sid=sid)
        self.assertEqual((s, b), (200, {'ok': True}))
        self.assertEqual(self.seg('piste:1', sid=sid), (200, {'ok': True, 'dup': True}))
        cols = [r[1] for r in self.app.st.q('PRAGMA table_info(segments)')]
        self.assertEqual(cols, ['id', 'site', 'ref', 'kind', 'map_version', 'day', 'part', 'line'])
        row = self.app.st.one('SELECT ref, kind, map_version, day, part, line FROM segments WHERE id=?', sid)
        self.assertEqual(row[:5], ('piste:run:1', 'run', 1, D(0), 'mid'))
        self.assertTrue(all(len(p) == 3 for p in json.loads(row[5])))      # lat, lon, height; no time per point
        self.assertEqual(self.app.st.one('SELECT n FROM seg_day WHERE site=? AND ref=? AND day=?',
                                         ISCHGL, 'piste:run:1', D(0))[0], 1)
        # no rowid: not even the storage order says which segments came one after the other
        sql = self.app.st.one("SELECT sql FROM sqlite_master WHERE name='segments'")[0]
        self.assertIn('WITHOUT ROWID', sql)
        # the contract's spelling (the doc's own id after the kind) is kept; the short one and the bare doc id are
        # read as the same element
        self.assertEqual(self.seg('piste:run:1')[0], 200)
        self.assertEqual(self.seg('run:1')[0], 200)
        self.assertEqual(self.seg('lift:lift:b3', kind='lift')[0], 200)
        self.assertEqual(self.seg('lift:b3', kind='lift')[0], 200)
        self.assertEqual(self.app.st.one('SELECT n FROM seg_day WHERE site=? AND ref=? AND day=?',
                                         ISCHGL, 'piste:run:1', D(0))[0], 3)
        self.assertEqual(self.app.st.one('SELECT n FROM seg_day WHERE site=? AND ref=? AND day=?',
                                         ISCHGL, 'lift:lift:b3', D(0))[0], 2)

    def test_anonymous_only(self):
        for h in ({'Authorization': 'Bearer abc'}, {'Authorization': 'Basic abc'}, {'Cookie': 'x=1'}):
            s, b = self.seg('piste:1', headers=h)
            self.assertEqual((s, b['error']), (400, 'not_anonymous'))

    def test_refusals(self):
        good = self.line_of('piste:1')
        bad = [dict(sid='xyz'), dict(part='noon'), dict(line=good[:1]), dict(kind='lift'),
               dict(day='2026-13-01'), dict(day=D(-16)), dict(day=D(2)), dict(line=[[1, 2]] * 3)]
        for kw in bad:
            s, b = self.seg('piste:1', **kw)
            self.assertEqual((s, b['error']), (400, 'bad_segment'), kw)
        self.assertEqual(self.seg('lift:b3', kind='run')[1]['error'], 'bad_segment')
        self.assertEqual(self.seg('nothing:1')[1]['error'], 'bad_segment')
        s, b = self.call('POST', '/v1/segments', {'id': secrets.token_hex(8), 'site': 'ffffffffffff', 'ref': 'off',
                                                  'kind': 'run', 'map_version': 1, 'date': D(0), 'part': 'am',
                                                  'line': good})
        self.assertEqual((s, b['error']), (400, 'bad_segment'))
        big = [[good[0][0], good[0][1], 2000.0 + i / 1000] for i in range(900)]
        self.assertEqual(self.seg('off', line=big)[1]['error'], 'bad_segment')            # over 20 KB
        far = [list(p) for p in good]
        far[-1] = [far[-1][0] + 0.2, far[-1][1], far[-1][2]]                                # 22 km north
        self.assertEqual(self.seg('piste:1', line=far), (400, {'ok': False, 'error': 'outside_site', 'he': ''}))
        self.assertEqual(self.seg('off', line=good)[0], 200)

    def test_quota(self):
        n = self.app.st.one('SELECT n FROM seg_quota WHERE site=? AND day=?', ISCHGL, D(0))
        old = mapfacts.SITE_DAY_CAP
        mapfacts.SITE_DAY_CAP = (n[0] if n else 0) + 1
        try:
            self.assertEqual(self.seg('off')[0], 200)
            s, b = self.seg('off')
            self.assertEqual((s, b['error'], b['he']), (429, 'quota_full', 'המכסה היומית מלאה'))
        finally:
            mapfacts.SITE_DAY_CAP = old

    def test_log_has_no_address_and_the_hour_only(self):
        lines = []
        old, self.app.log = self.app.log, lines.append
        try:
            self.seg('off')
            self.call('GET', '/v1/site/%s/state' % ISCHGL)
            self.call('POST', '/v1/answers', {'question': 'nope', 'answer': 'yes', 'weight': 2})
        finally:
            self.app.log = old
        self.assertEqual(len(lines), 3, lines)
        for ln in lines:
            self.assertNotIn('127.0.0.1', ln)
            self.assertRegex(ln, r'^\d{4}-\d\d-\d\d \d\d:00 anon /v1/')

    def test_z_kept_24_months_then_counts_only(self):
        sid = secrets.token_hex(8)
        self.assertEqual(self.seg('piste:run:2', day=D(-3), sid=sid)[0], 200)
        self.sweep(at(729))
        self.assertIsNotNone(self.app.st.one('SELECT 1 FROM segments WHERE id=?', sid))
        self.sweep(at(735))
        self.assertIsNone(self.app.st.one('SELECT 1 FROM segments WHERE id=?', sid))
        self.assertEqual(self.app.st.one('SELECT n FROM seg_day WHERE site=? AND ref=? AND day=?',
                                         ISCHGL, 'piste:run:2', D(-3))[0], 1)


# ====================================================================== the closure question of a run

class RunClosure(MF):
    """Run 23: lift C2 leads to it. Active (12 a day) on the last 14 active days."""
    R, L = 'piste:run:23', 'lift:lift:c2'

    def test_question_answers_closed_today_and_reopen(self):
        self.assertEqual(self.geo.leads[self.R], [self.L])
        self.history(range(-14, 0), refs={self.R: 12, self.L: 4})
        self.pids(30, 'a')
        self.segs(self.L, 10)
        self.sweep(at(0, 10, 59))
        self.assertEqual(self.questions(), [])                           # not before 11:00
        self.sweep(at(0, 11, 0))
        qs = self.questions()
        self.assertEqual(len(qs), 1, qs)
        q = qs[0]
        self.assertEqual((q['kind'], q['ref'], q['text_he']), ('closed', self.R, 'היית במסלול 23. הוא סגור?'))
        self.assertEqual(q['answers'], [{'key': 'yes', 'he': 'כן'}, {'key': 'no', 'he': 'לא'},
                                        {'key': 'unknown', 'he': 'לא יודע'}])
        self.assertEqual(q['closes'], at(0, 12, 0))
        self.assertEqual(q['condition'], {'window_min': 30, 'ran_on': False, 'near_m': 300, 'entry_m': 50,
                                          'lift_leads': [self.L], 'weight2': 'entry_50', 'weight1': 'near_300'})
        self.assertNotIn('line', q)
        ch = SiteStream(self.port)
        try:
            self.assertEqual(ch.status, 200)
            first = ch.wait(lambda d: True)
            self.assertEqual([x['id'] for x in first['questions']], [q['id']])
            # two answers of weight 2 from the entry point and one of weight 1: 5, all "closed"
            self.assertEqual(self.answer(q['id'], 'yes', 2), (200, {'ok': True}))
            self.assertEqual(self.answer(q['id'], 'yes', 2), (200, {'ok': True}))
            self.assertEqual(self.state()['status'], {})
            self.assertEqual(self.answer(q['id'], 'yes', 1), (200, {'ok': True}))
            st = self.state()
            self.assertEqual(st['status'], {self.R: {'state': 'closed_today', 'until': at(1), 'by': 'rules'}})
            self.assertEqual(st['questions'], [])                         # decided: closed early
            got = ch.wait(lambda d: self.R in d['status'])
            self.assertEqual(got['status'][self.R]['state'], 'closed_today')
            s, b = self.answer(q['id'], 'yes', 2)
            self.assertEqual((s, b['error'], b['he']), (409, 'closed', 'השאלה נסגרה'))
            # two segments keep it closed, the third opens it again
            self.segs(self.R, 2)
            self.assertIn(self.R, self.state()['status'])
            self.segs(self.R, 1)
            self.assertEqual(self.state()['status'], {})
            ch.wait(lambda d: d['status'] == {} and d['questions'] == [])
        finally:
            ch.close()
        log = self.app.st.q('SELECT state, why, evidence FROM ref_state_log WHERE ref=? ORDER BY t, rowid', self.R)
        self.assertEqual([r[:2] for r in log], [('closed_today', 'answers'), ('open', 'segments')])
        self.assertEqual(json.loads(log[0][2])['weights'], {'yes': 5})
        # answers keep no account: question, a random row id, the answer, the weight, the hour
        self.assertEqual([r[1] for r in self.app.st.q('PRAGMA table_info(answers)')],
                         ['question', 'rid', 'answer', 'weight', 't'])
        self.assertTrue(all(r[0] % HOUR == 0 for r in self.app.st.q('SELECT t FROM answers')))


class Thresholds(MF):
    """Run 12: lifts B3 and O4 both lead to it (spec 12: their segments add up)."""
    R = 'piste:run:12'

    def test_site_count_late_tenth_segment_and_two_lifts(self):
        b3, o4 = self.geo.leads[self.R]
        self.history(range(-14, 0), refs={self.R: 12, b3: 3, o4: 3})
        # 29 different skiers: no question
        self.pids(29, 'd0')
        self.segs(b3, 6)
        self.segs(o4, 4)
        for hh, mm in ((11, 0), (11, 30), (14, 0)):
            self.sweep(at(0, hh, mm))
            self.assertEqual(self.questions(), [])
        # 30 skiers, 9 segments at 11:00 and the tenth at 11:40: asked by 11:45 (6 on one lift and 4 on the other)
        self.to(at(1, 9, 0))
        self.pids(30, 'd1')
        self.segs(b3, 5, D(1))
        self.segs(o4, 4, D(1))
        self.sweep(at(1, 11, 0))
        self.sweep(at(1, 11, 30))
        self.assertEqual(self.questions(), [])
        self.to(at(1, 11, 40))
        self.segs(b3, 1, D(1))
        self.sweep(at(1, 11, 44))
        self.assertEqual(self.questions(), [])
        self.sweep(at(1, 11, 45))
        self.assertEqual([q['ref'] for q in self.questions()], [self.R])
        # the next day the tenth segment comes at 15:10: no question
        self.to(at(2, 9, 0))
        self.pids(30, 'd2')
        self.segs(b3, 5, D(2))
        self.segs(o4, 4, D(2))
        for m in range(11 * 60, 15 * 60 + 1, 15):
            self.sweep(at(2, 0, m))
        self.to(at(2, 15, 10))
        self.segs(b3, 1, D(2))
        self.sweep(at(2, 15, 15))
        self.sweep(at(2, 16, 0))
        self.assertEqual(self.questions(), [])
        self.assertIsNone(self.app.st.one("SELECT 1 FROM questions WHERE day=?", D(2)))


class Weights(MF):
    R, L = 'piste:run:24', 'lift:lift:c2'

    def test_five_and_seventy_percent(self):
        self.history(range(-14, 0), refs={self.R: 15, self.L: 2})
        self.pids(30, 'w')
        self.segs(self.L, 10)
        self.sweep(at(0, 11, 0))
        q = self.questions()[0]['id']
        self.assertEqual(self.answer(q, 'yes', 3)[1]['error'], 'bad_answer')
        self.assertEqual(self.answer(q, 'maybe', 2)[1]['error'], 'bad_answer')
        self.assertEqual(self.answer('nope', 'yes', 2)[1]['error'], 'bad_answer')
        s, b = self.call('POST', '/v1/answers', {'question': q, 'answer': 'yes', 'weight': 2},
                         headers={'Authorization': 'Bearer x'})
        self.assertEqual((s, b['error']), (400, 'not_anonymous'))
        self.answer(q, 'yes', 2)
        self.answer(q, 'yes', 2)                                          # weight 4: nothing changes
        self.assertEqual(self.state()['status'], {})
        for _ in range(3):
            self.assertEqual(self.answer(q, 'unknown', 2), (200, {'ok': True}))   # "לא יודע" does not count
        self.assertEqual(self.state()['status'], {})
        self.answer(q, 'no', 2)                                           # 4 against 2: 67%
        self.assertEqual(self.state()['status'], {})
        self.assertEqual(len(self.questions()), 1)
        self.answer(q, 'yes', 1)                                          # 5 of 7: 71%
        self.assertEqual(self.state()['status'][self.R]['state'], 'closed_today')


class AskAgain(MF):
    R, L = 'piste:run:23', 'lift:lift:c2'

    def test_once_more_then_undecided(self):
        self.history(range(-14, 0), refs={self.R: 12})
        self.pids(30, 'r')
        self.segs(self.L, 10)
        self.sweep(at(0, 11, 0))
        q1 = self.questions()[0]['id']
        self.answer(q1, 'yes', 2)
        self.sweep(at(0, 12, 0))
        self.assertEqual(self.questions(), [])
        self.sweep(at(0, 12, 59))
        self.assertEqual(self.questions(), [])
        self.sweep(at(0, 13, 0))
        qs = self.questions()
        self.assertEqual([q['ref'] for q in qs], [self.R])
        self.assertNotEqual(qs[0]['id'], q1)
        self.answer(qs[0]['id'], 'no', 2)
        self.sweep(at(0, 14, 0))
        self.assertEqual(self.questions(), [])
        items = self.queue('unresolved')
        self.assertEqual(len(items), 1)
        self.assertEqual((items[0]['ref'], items[0]['status'], items[0]['tag']), (self.R, 'unresolved', 'unresolved'))
        self.assertEqual([x['weights'] for x in items[0]['evidence']['questions']], [{'yes': 2}, {'no': 2}])
        for hh, mm in ((14, 15), (14, 30), (15, 0)):
            self.sweep(at(0, hh, mm))
        self.assertEqual(self.questions(), [])                            # no third question
        self.assertEqual(self.app.st.one("SELECT COUNT(*) FROM questions WHERE ref=?", self.R)[0], 2)


class FiveAtATime(MF):
    def test_five_open_and_closure_first(self):
        mf = self.mf
        runs = ['piste:run:%d' % i for i in range(1, 7)]
        cond = {'window_min': 30}
        first = [mf._new_question(ISCHGL, 'closed', r, 'q', cond) for r in runs[:5]]
        self.sweep()
        self.assertEqual(sorted(q['id'] for q in self.questions()), sorted(first))
        self.to(ts.T0 + MIN)
        colour = mf._new_question(ISCHGL, 'color', 'piste:run:7', 'c', cond)
        self.to(ts.T0 + 2 * MIN)
        sixth = mf._new_question(ISCHGL, 'closed', runs[5], 'q', cond)
        self.sweep()
        self.assertEqual(len(self.questions()), 5)
        for _ in range(3):
            self.answer(first[0], 'no', 2)                                # decided "open": one place frees
        ids = {q['id'] for q in self.questions()}
        self.assertIn(sixth, ids)
        self.assertNotIn(colour, ids)
        self.assertEqual(len(ids), 5)


# ====================================================================== lifts

class Lifts(MF):
    A, B = 'lift:lift:c3', 'lift:lift:e1'

    def test_lift_question_closed_today_reopen_and_midnight(self):
        self.history(range(-14, 0), refs={self.A: 12, self.B: 11})
        self.pids(30, 'l')
        self.sweep(at(0, 11, 0))
        qs = {q['ref']: q for q in self.questions()}
        self.assertEqual(sorted(qs), [self.A, self.B])
        for ref, q in qs.items():
            name = self.geo.lifts[ref]['name']
            want = 'היית ליד רכבל %s. הוא סגור?' % name
            self.assertEqual(q['text_he'].lstrip('‏'), want)
            self.assertEqual(q['condition']['weight2'], 'station_50')
            self.assertEqual(q['condition']['lift_leads'], [])
            for _ in range(3):
                self.answer(q['id'], 'yes', 2)
        st = self.state()['status']
        self.assertEqual({k: v['state'] for k, v in st.items()}, {self.A: 'closed_today', self.B: 'closed_today'})
        self.segs(self.A, 3)
        self.assertEqual(sorted(self.state()['status']), [self.B])
        self.sweep(at(0, 23, 59))
        self.assertEqual(sorted(self.state()['status']), [self.B])
        self.sweep(at(1, 0, 1))                                           # "סגור היום" ends at the site's midnight
        self.assertEqual(self.state()['status'], {})


# ====================================================================== 7 and 21 active days

class LongRules(MF):
    """Run 23 (active, then silent), run 32 (median 2: a run few reach) and lift C3 (active, then silent)."""
    R, N = 'piste:run:23', 'piste:run:24'
    R2, N2 = 'piste:run:32', ('piste:run:35', 'piste:run:38')
    LIFT = 'lift:lift:c3'

    def test_closed_after_7_and_removal_after_21(self):
        self.assertEqual(self.geo.neighbours(self.R), [self.N])
        self.assertEqual(self.geo.neighbours(self.R2), sorted(self.N2))
        busy = {self.R: 12, self.R2: 2, self.LIFT: 12, self.N: 5, self.N2[0]: 5, self.N2[1]: 5}
        quiet = {self.N: 5, self.N2[0]: 5, self.N2[1]: 5}
        self.history(range(-40, -7), refs=busy)
        self.history(range(-7, 0), refs=quiet)
        self.history([-3], presence=40)                     # a day of 40 different skiers is not an active day
        self.sweep(at(0, 0, 30))
        self.assertEqual(self.state()['status'], {})         # 6 active days without a segment
        self.to(at(0, 10, 0))
        self.pids(50, 'g')
        self.history([0], presence=0, refs=quiet)
        self.app.st.q('DELETE FROM presence_day WHERE day=?', D(0))      # the sweeper writes today's count itself
        self.sweep(at(1, 0, 30))
        st = self.state()['status']
        self.assertEqual(st, {self.R: {'state': 'closed', 'until': None, 'by': 'rules'},
                              self.LIFT: {'state': 'closed', 'until': None, 'by': 'rules'}})
        self.assertEqual(self.queue(), [])
        # 21 active days: removal candidates; the run stays on the map, closed
        self.history(range(1, 15), refs=quiet)
        self.sweep(at(15, 0, 30))
        items = {x['ref']: x for x in self.queue()}
        self.assertEqual(sorted(items), sorted([self.R, self.LIFT]))
        self.assertEqual((items[self.R]['kind'], items[self.R]['status']), ('remove_run', 'ready'))
        self.assertEqual(items[self.R]['evidence']['active_days_without'], 21)
        self.assertGreaterEqual(items[self.R]['evidence']['other_runs_21'], 100)
        self.assertEqual(items[self.LIFT]['kind'], 'remove_lift')
        self.assertEqual(self.state()['status'][self.R]['state'], 'closed')
        self.sweep(at(16, 0, 30))
        self.assertEqual(len(self.queue()), 2)               # not twice


# ====================================================================== new runs from off-map segments

class NewRunYes(MF):
    def test_candidate_then_three_days_of_yes(self):
        for d in range(-5, 0):
            for _ in range(4):
                self.assertEqual(self.seg('off', D(d), line=self.way(0, 0))[0], 200)        # way A: 20 in 5 days
        for d, n in zip(range(-5, 0), (4, 4, 4, 4, 3)):
            for _ in range(n):
                self.assertEqual(self.seg('off', D(d), line=self.way(0, -1500))[0], 200)    # way B: 19
        for d in range(-20, 0):                                       # way C: one a day for 20 days (older than
            line = self.way(1500, 0)                                  # the API takes, so written directly)
            self.app.st.q('INSERT INTO segments VALUES(?,?,?,?,?,?,?,?)', secrets.token_hex(8), ISCHGL, 'off',
                          'run', 1, D(d), 'pm', json.dumps(line))
        self.sweep()
        items = self.queue('new_run')
        self.assertEqual(len(items), 1, items)
        c = items[0]
        self.assertEqual((c['status'], c['evidence']['segments'], c['evidence']['days']), ('waiting', 20, 5))
        self.assertEqual(c['color'], 'red')                           # 30% slope: suggested red
        self.assertEqual(c['ask_until'], D(14))
        for day in range(3):
            self.to(at(day, 10, 0))
            self.pids(50, 'n%d' % day)
            self.sweep(at(day, 11, 0))
            qs = self.questions('new_run')
            self.assertEqual(len(qs), 1, (day, qs))
            q = qs[0]
            self.assertEqual(q['text_he'], 'גלשת עכשיו בדרך שלא מופיעה במפה. זה מסלול מסומן ומטופח?')
            self.assertEqual([a['key'] for a in q['answers']], ['yes', 'no', 'unknown'])
            self.assertEqual((q['ref'], q['condition']['ran_on'], q['condition']['weight2']), ('off', True, 'ran_on'))
            self.assertGreaterEqual(len(q['line']), 2)
            self.assertEqual(self.answer(q['id'], 'yes', 2), (200, {'ok': True}))
            self.sweep(at(day, 12, 0))
            self.assertEqual(self.questions(), [])
        c = self.queue('new_run')[0]
        self.assertEqual((c['status'], c['evidence']['weight'], c['ask_until']), ('ready', 6, None))
        self.sweep(at(3, 11, 0))
        self.assertEqual(self.questions(), [])


class NewRunNo(MF):
    def test_offpiste_locks_then_returns_with_40(self):
        for d in range(-5, 0):
            for _ in range(4):
                self.seg('off', D(d), line=self.way(0, 0))
        self.sweep()
        self.pids(50, 'x')
        self.sweep(at(0, 11, 0))
        q = self.questions('new_run')[0]
        for _ in range(3):
            self.answer(q['id'], 'no', 2)
        c = self.queue('new_run')[0]
        self.assertEqual(c['status'], 'offpiste')
        self.assertEqual(self.questions(), [])
        for k in range(1, 11):                                        # 4 more of the same way every day
            self.to(at(k, 10, 0))
            for _ in range(4):
                self.assertEqual(self.seg('off', D(k), line=self.way(0, 0))[0], 200)
            self.sweep(at(k + 1, 0, 30))
            items = self.queue('new_run')
            if k < 10:
                self.assertEqual(len(items), 1, k)                    # 20, then up to 36 after the decision: locked
        self.assertEqual(len(items), 2)
        self.assertEqual((items[1]['tag'], items[1]['evidence']['segments_after_decision']), ('returns', 40))


class NewRunNotEnough(MF):
    def test_stops_after_14_days(self):
        for d in range(-5, 0):
            for _ in range(4):
                self.seg('off', D(d), line=self.way(0, 0))
        self.sweep()
        self.pids(50, 'y')
        self.sweep(at(0, 11, 0))
        self.answer(self.questions('new_run')[0]['id'], 'yes', 2)
        self.sweep(at(13, 0, 30))
        self.assertEqual(self.queue('new_run')[0]['note'], None)
        self.sweep(at(14, 0, 30))
        c = self.queue('new_run')[0]
        self.assertEqual((c['status'], c['note'], c['ask_until']), ('waiting', 'not_enough_answers', None))
        self.to(at(14, 10, 0))
        self.pids(50, 'y14')
        self.sweep(at(14, 11, 0))
        self.assertEqual(self.questions(), [])


# ====================================================================== colour

class Colour(MF):
    @staticmethod
    def batch(run, colour):
        return {'batch': secrets.token_hex(4), 'ops': [{'op': 'set', 'id': run, 'props': {'grade': colour}}],
                'res': [{'id': run}]}

    def test_three_accounts_then_the_question(self):
        st = self.app.st
        accs = [self.new('Acc%d' % i)[0] for i in range(4)]
        st.add_proposal(accs[0], ISCHGL, 'מסלול 7 אדום', self.batch('run:7', 'red'), 2)
        st.add_proposal(accs[0], ISCHGL, 'מסלול 7 אדום', self.batch('run:7', 'red'), 2)   # one account counts once
        st.add_proposal(accs[1], ISCHGL, 'מסלול 7 אדום', self.batch('run:7', 'red'), 1)
        self.sweep()
        self.assertEqual(self.queue('color'), [])
        st.add_proposal(accs[2], ISCHGL, 'מסלול 7 אדום', self.batch('RUN:7', 'red'), 2)
        # an account with 3 rejected proposals in 30 days is not counted
        for _ in range(3):
            pid = st.add_proposal(accs[3], ISCHGL, 'x', self.batch('run:2', 'black'), 2)
            st.q("UPDATE proposals SET status='rejected' WHERE id=?", pid)
        st.add_proposal(accs[3], ISCHGL, 'x', self.batch('run:4', 'black'), 2)
        st.add_proposal(accs[0], ISCHGL, 'x', self.batch('run:4', 'black'), 2)
        st.add_proposal(accs[1], ISCHGL, 'x', self.batch('run:4', 'black'), 2)
        self.sweep()
        items = self.queue('color')
        self.assertEqual([(x['ref'], x['color'], x['status']) for x in items], [('piste:run:7', 'red', 'waiting')])
        self.assertEqual(items[0]['evidence']['accounts'], 3)
        self.pids(50, 'c')
        self.sweep(at(0, 11, 0))
        q = self.questions('color')[0]
        self.assertEqual((q['ref'], q['text_he']), ('piste:run:7', 'באיזה צבע מסומן מסלול 7 בשילוט?'))
        self.assertEqual([a['he'] for a in q['answers']], ['כחול', 'אדום', 'שחור', 'לא יודע'])
        for _ in range(3):
            self.answer(q['id'], 'red', 2)
        c = self.queue('color')[0]
        self.assertEqual((c['status'], c['color']), ('ready', 'red'))
        st_ = self.state()
        self.assertEqual((st_['version'], st_['status']), (1, {}))      # the map does not change until the admin


# ====================================================================== the site's state and channel

class SiteState(MF):
    def test_state_shape(self):
        b = self.state()
        self.assertEqual((b['site'], b['version'], b['status'], b['questions'], b['t']), (ISCHGL, 1, {}, [], ts.T0))
        self.assertEqual(self.call('GET', '/v1/site/ffffffffffff/state')[0], 404)
        self.assertEqual(self.call('GET', '/v1/site/%s/state' % ISCHGL, headers={'Authorization': 'Bearer x'})[0], 200)
        ch = SiteStream(self.port, 'ffffffffffff')
        self.assertEqual(ch.status, 404)
        ch.close()
        self.assertNotIn('speed', json.dumps(b))

    def test_admin_state_wins_over_segments_until_its_end(self):
        # part 2 writes the admin's states; the rules leave them alone until their end time
        self.app.st.q("INSERT INTO ref_state VALUES(?,?,?,?,?,?,0,NULL)", ISCHGL, 'piste:run:7', 'closed', at(0, 16),
                      'admin', ts.T0)
        self.assertEqual(self.state()['status'], {'piste:run:7': {'state': 'closed', 'until': at(0, 16), 'by': 'admin'}})
        self.segs('piste:run:7', 3)
        self.assertIn('piste:run:7', self.state()['status'])
        self.sweep(at(0, 15, 59))
        self.assertIn('piste:run:7', self.state()['status'])
        self.sweep(at(0, 16, 0))
        self.assertEqual(self.state()['status'], {})


# ====================================================================== review fixes

class Refs(unittest.TestCase):
    def test_spellings(self):
        c = mapfacts.sitegeo.canon_ref
        for raw, want in (('piste:run:12a', 'piste:run:12a'), ('piste:12a', 'piste:run:12a'), ('run:12a', 'piste:run:12a'),
                          ('lift:lift:b3', 'lift:lift:b3'), ('lift:b3', 'lift:lift:b3'), ('seg:x1', 'piste:seg:x1'),
                          ('piste:seg:x1', 'piste:seg:x1'), ('piste:u:ab-12', 'piste:u:ab-12'),
                          ('lift:u:ab-12', 'lift:u:ab-12'), ('off', 'off'), ('place:x', None), ('', None)):
            self.assertEqual(c(raw), want, raw)
        self.assertEqual(mapfacts.sitegeo.doc_ref('run', 'u:ab-12'), 'piste:u:ab-12')
        self.assertEqual(mapfacts.sitegeo.doc_ref('lift', 'lift:b3'), 'lift:lift:b3')

    def test_a_broken_doc_is_no_map(self):
        g = mapfacts.sitegeo.Geos()
        old = mapfacts.sitegeo._load
        mapfacts.sitegeo._load = lambda site: {}['frame']           # a doc without its frame
        try:
            self.assertIsNone(g.get('aaaaaaaaaaaa'))
        finally:
            mapfacts.sitegeo._load = old


class QuietDaySegments(MF):
    """A segment on a day that was not active still ends the days without one (spec 12: the run was skied)."""
    R, N, LIFT = 'piste:run:23', 'piste:run:24', 'lift:lift:c3'

    def test_not_closed(self):
        self.history(range(-40, -8), refs={self.R: 12, self.LIFT: 12, self.N: 5})
        self.history(range(-8, 0), refs={self.N: 5})
        self.history([-3], presence=40, refs={self.N: 5, self.R: 3})   # 40 skiers: not an active day, yet skied
        self.sweep(at(0, 0, 30))
        self.assertEqual(sorted(self.state()['status']), [self.LIFT])  # the lift: 7 active days without


class RemovalLock(MF):
    R, N = 'piste:run:23', 'piste:run:24'

    def test_rejected_removal_not_again_for_90_days(self):
        self.history(range(-60, -21), refs={self.R: 12, self.N: 5})
        self.history(range(-21, 0), refs={self.N: 5})
        self.sweep(at(0, 0, 30))
        items = self.queue('remove_run')
        self.assertEqual([x['ref'] for x in items], [self.R])
        self.app.st.q("UPDATE map_queue SET status='rejected', decided=? WHERE id=?", at(0, 9), items[0]['id'])
        self.history([0], refs={self.N: 5})
        self.sweep(at(1, 0, 30))
        self.assertEqual(len(self.queue('remove_run')), 1)


class ColourLock(MF):
    def test_rejected_colour_returns_with_six_accounts(self):
        st = self.app.st
        accs = [self.new('Col%d' % i)[0] for i in range(9)]
        batch = Colour.batch
        for a in accs[:3]:
            st.add_proposal(a, ISCHGL, 'x', batch('run:7', 'red'), 2)
        self.sweep()
        items = self.queue('color')
        self.assertEqual(len(items), 1)
        st.q("UPDATE map_queue SET status='rejected', decided=? WHERE id=?", ts.T0, items[0]['id'])
        self.to(ts.T0 + MIN)
        for a in accs[3:6]:
            st.add_proposal(a, ISCHGL, 'x', batch('run:7', 'red'), 2)
        self.sweep()
        self.assertEqual(len(self.queue('color')), 1)                  # 3 after the rejection: locked
        for a in accs[6:9]:
            st.add_proposal(a, ISCHGL, 'x', batch('run:7', 'red'), 2)
        self.sweep()
        items = self.queue('color')
        self.assertEqual([(x['tag'], x['evidence']['accounts']) for x in items], [(None, 3), ('returns', 6)])


class AnswerCap(MF):
    def test_flood_is_not_kept(self):
        q = self.mf._new_question(ISCHGL, 'closed', 'piste:run:1', 'q', {'window_min': 30})
        self.sweep()
        old = mapfacts.ANSWERS_PER_QUESTION_MAX
        mapfacts.ANSWERS_PER_QUESTION_MAX = 2
        try:
            for _ in range(4):
                self.assertEqual(self.answer(q, 'unknown', 2), (200, {'ok': True}))
        finally:
            mapfacts.ANSWERS_PER_QUESTION_MAX = old
        self.assertEqual(self.app.st.one('SELECT COUNT(*) FROM answers WHERE question=?', q)[0], 2)


class RefusedAnonLog(MF):
    def test_too_big_is_logged_without_address(self):
        lines = []
        old, self.app.log = self.app.log, lines.append
        try:
            try:
                s, _ = self.call('POST', '/v1/segments', b'{}', headers={'Content-Length': '2000000'})
            except (ConnectionError, OSError):
                s = 413                  # Windows: the server answered 413 and closed before the client finished
        finally:
            self.app.log = old
        self.assertEqual(s, 413)
        self.assertEqual(len(lines), 1, lines)
        self.assertNotIn('127.0.0.1', lines[0])
        self.assertRegex(lines[0], r'^\d{4}-\d\d-\d\d \d\d:00 anon /v1/segments$')


if __name__ == '__main__':
    unittest.main()
