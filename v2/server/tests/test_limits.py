"""Privacy and abuse limits: the 20 edit submits a day of spec 10 (rule 21), logs without network addresses and with
the hour only (spec 12, "יומני מערכת"), the presence beacon's time kept 10 minutes (spec 12, "אות נוכחות"), and the
queue's name for a proposed state on a piece without a number (architecture decision 114).

    python -I -X utf8 -m unittest discover -s v2/server/tests -v
"""
import re
import secrets

import test_mapfacts as tm
import test_reports as tr
import test_server as ts
from skiin import token as T

ISCHGL = ts.ISCHGL
MIN, HOUR, DAY = 60_000, 3_600_000, 86_400_000


class SubmitLimit(tm.MF):
    def setUp(self):
        super().setUp()
        self.app.st.q('DELETE FROM submit_day')
        self.acc, self.tok = self.new()

    def pending(self, batch=None):
        """A batch waiting for "אשר", as POST /v1/edit leaves it (the dry model is not needed for the limit)."""
        b = batch or {'batch': secrets.token_hex(4), 'ops': [{'op': 'note', 'text': 'x'}], 'res': [{}]}
        self.app.edit.pending[b['batch']] = (self.acc, ISCHGL, 'בדיקה', b, self.clock.t)
        return b['batch']

    def submit(self):
        return self.call('POST', '/v1/edit/submit', {'batch': self.pending(), 'weight': 1}, self.tok)

    def test_the_21st_submit_of_the_day_is_refused(self):
        for i in range(T.PROPOSALS_PER_DAY):
            s, b = self.submit()
            self.assertEqual(s, 200, (i, b))
        bid = self.pending()
        s, b = self.call('POST', '/v1/edit/submit', {'batch': bid, 'weight': 1}, self.tok)
        self.assertEqual((s, b['error'], b['he']), (429, 'proposals_full', 'שלחת היום 20 הצעות. אפשר להמשיך מחר'))
        self.assertIn(bid, self.app.edit.pending)                          # refused, not taken
        _, other = self.new('Dana')                                         # another account is not limited
        self.app.edit.pending['o1'] = (self.app.st.account_of(other), ISCHGL, 'x', {'batch': 'o1', 'ops': []},
                                       self.clock.t)
        self.assertEqual(self.call('POST', '/v1/edit/submit', {'batch': 'o1'}, other)[0], 200)
        self.to(ts.T0 + 14 * HOUR)                                          # 00:00 in Ischgl: a new site day
        self.assertEqual(self.submit()[0], 200)

    def test_state_reports_are_answers_not_proposals(self):
        """Rule 21: a report "נספר כתשובה": it does not count toward the 20 and is not stopped by them."""
        for t in ('questions', 'answers', 'report_marks', 'ref_state', 'proposals'):
            self.app.st.q('DELETE FROM %s' % t)
        s, b = self.call('POST', '/v1/edit/submit', {'batch': self.pending(tr.state_batch(tr.RUN, 'closed'))},
                         self.tok)
        self.assertEqual((s, b['proposal']), (200, None), b)
        self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM submit_day')[0][0], 0)
        for i in range(T.PROPOSALS_PER_DAY):
            self.assertEqual(self.submit()[0], 200, i)
        s, b = self.call('POST', '/v1/edit/submit', {'batch': self.pending(tr.state_batch(tr.LIFT, 'closed'))},
                         self.tok)
        self.assertEqual((s, b['proposal']), (200, None), b)                # a report still goes when full
        mixed = tr.state_batch(tr.LIFT2, 'closed')
        mixed['ops'].append({'op': 'note', 'text': 'x'})
        mixed['res'].append({})
        s, b = self.call('POST', '/v1/edit/submit', {'batch': self.pending(mixed)}, self.tok)
        self.assertEqual((s, b['error']), (429, 'proposals_full'))         # with a proposal in it: refused whole

    def test_the_count_cannot_be_tested_from_the_database(self):
        self.submit()
        (k, day, n), = self.app.st.q('SELECT k, day, n FROM submit_day')
        self.assertEqual((day, n), ('2026-12-26', 1))
        self.assertNotIn(self.acc, k)
        self.assertNotEqual(k, T.hashlib.sha256(('%s|%s' % (self.acc, day)).encode()).hexdigest())

    def test_an_expired_batch_is_still_410(self):
        s, b = self.call('POST', '/v1/edit/submit', {'batch': 'nope'}, self.tok)
        self.assertEqual((s, b['error']), (410, 'expired'))


class Logs(tm.MF):
    def test_no_address_and_the_hour_only(self):
        lines = []
        was, self.app.log = self.app.log, lines.append
        try:
            _, tok = self.new()
            self.call('GET', '/v1/me', token=tok)
            self.call('POST', '/v1/presence', {'site': ISCHGL, 'pid': secrets.token_hex(8)})
            self.call('POST', '/v1/segments', {'id': 'bad'})
            self.call('GET', '/v1/counts?site=%s' % ISCHGL)
        finally:
            self.app.log = was
        self.assertTrue(lines)
        for line in lines:
            self.assertNotIn('127.0.0.1', line)
            self.assertNotIn('?', line)                                     # no query string
            self.assertRegex(line, r'^\d{4}-\d\d-\d\d \d\d:00 ')           # the whole hour
            self.assertFalse(re.search(r'\d\d:\d\d:\d\d', line), line)
        self.assertTrue(any(l.endswith(' anon /v1/presence') for l in lines), lines)
        self.assertTrue(any(l.endswith(' anon /v1/segments') for l in lines), lines)
        self.assertTrue(any(l.endswith(' GET /v1/me 200') and 'anon' not in l for l in lines), lines)

    def test_a_refused_request_line_is_logged_without_the_address(self):
        """http.server answers a malformed or too long request line before it sets the path: that answer must not
        fail in the log line (socketserver would print the client's address and a traceback to stderr)."""
        import contextlib
        import io
        import socket
        import time
        lines, err = [], io.StringIO()
        was, self.app.log = self.app.log, lines.append
        try:
            with contextlib.redirect_stderr(err):
                for req in (b'GARBAGE\r\n\r\n', b'GET /' + b'a' * 70_000 + b' HTTP/1.1\r\n\r\n'):
                    with socket.create_connection(('127.0.0.1', self.port), timeout=10) as s:
                        s.sendall(req)
                        self.assertTrue(s.recv(64))                     # answered (HTTP/0.9 for garbage)
                time.sleep(0.2)
        finally:
            self.app.log = was
        self.assertEqual(err.getvalue(), '')
        self.assertTrue(any(l.endswith(' 414') for l in lines), lines)
        for line in lines:
            self.assertNotIn('127.0.0.1', line)


class PresenceTime(tm.MF):
    def test_the_beacon_time_goes_after_10_minutes(self):
        self.app.st.q('DELETE FROM presence')
        pid = secrets.token_hex(8)
        self.assertEqual(self.call('POST', '/v1/presence', {'site': ISCHGL, 'pid': pid})[0], 200)
        self.assertEqual(self.app.st.q('SELECT t FROM presence WHERE pid=?', pid), [(ts.T0,)])
        self.assertEqual(self.app.st.counts([ISCHGL])[ISCHGL], 1)
        self.sweep(ts.T0 + 9 * MIN)
        self.assertEqual(self.app.st.q('SELECT t FROM presence WHERE pid=?', pid), [(ts.T0,)])
        self.sweep(ts.T0 + 10 * MIN)
        self.assertEqual(self.app.st.q('SELECT t, hour FROM presence WHERE pid=?', pid), [(0, 10)])
        self.assertEqual(self.app.st.counts([ISCHGL])[ISCHGL], 0)
        self.assertEqual(self.mf.presence_today(ISCHGL, '2026-12-26'), 1)  # the day's different ids still count
        self.assertEqual(self.call('POST', '/v1/presence', {'site': ISCHGL, 'pid': pid})[0], 200)
        self.assertEqual(self.app.st.counts([ISCHGL])[ISCHGL], 1)


class StateProposalName(tm.MF):
    def setUp(self):
        super().setUp()
        for t in ('questions', 'answers', 'report_marks', 'map_queue', 'proposals'):
            self.app.st.q('DELETE FROM %s' % t)
        self.accs = [self.app.st.create_account()[0] for _ in range(3)]

    def submit(self, acc, batch):
        return self.app.st.add_proposal(acc, ISCHGL, 'דיווח', batch, 2)

    def test_a_state_on_a_piece_without_a_number_is_a_proposal(self):
        doc = self.app.mq.v.current(ISCHGL)[1]
        seg = next((oid for oid, o in doc['objects'].items() if o.get('kind') == 'seg' and not o.get('deleted')),
                   None)
        if seg is None:
            self.skipTest('the Ischgl doc has no unnamed run piece')
        for acc in self.accs[:3]:
            self.assertIsNotNone(self.submit(acc, tr.state_batch(seg, 'closed')))
        self.app.mq.tick()
        rows = self.app.st.q("SELECT id FROM map_queue WHERE kind='state'")
        self.assertEqual(len(rows), 1)
        row = self.app.mq.row(self.app.mq.item(rows[0][0]), self.clock.t, doc)
        self.assertEqual(row['kind_he'], 'הצעת שינוי מצב')
        self.assertNotIn('קבוע', row['kind_he'])
        self.assertEqual(row['element'], 'חלק מסלול בלי מספר')
        self.assertIn('"סגור"', row['summary'])
