"""GET /v1/me/proposals: the proposer learns what happened to their map-edit proposals (spec 11, "ההצעות שלי"; the
gap "הסימון לא יורד באישור או בדחייה"). Over real HTTP, with the admin's decisions made through the admin API.

    cd v2/server && SKIIN_WEATHER_REFRESH=off python -I -X utf8 -m unittest discover -s tests -p test_my_proposals.py
"""
import os
import secrets
import sys
import unittest

sys.path.insert(0, os.path.dirname(os.path.abspath(__file__)))
sys.path.insert(0, os.path.dirname(os.path.dirname(os.path.abspath(__file__))))

import test_publish as tp                                    # noqa: E402
import test_server as ts                                     # noqa: E402
from skiin import mapqueue                                   # noqa: E402

ISCHGL, LIFT, DAY = tp.ISCHGL, tp.LIFT, tp.DAY
KEYS = ['created', 'decided', 'id', 'reason', 'say', 'site', 'status']


class Mine(tp.PQ):
    def people(self, n, tag):
        """[(account, token)]"""
        return [self.new('%s%d' % (tag, i)) for i in range(n)]

    def mine(self, token):
        s, b = self.call('GET', '/v1/me/proposals', token=token)
        self.assertEqual(s, 200, b)
        return b['proposals']

    def one(self, token, pid):
        return [p for p in self.mine(token) if p['id'] == pid][0]

    def item_of(self, kind, ref_part):
        return [r for r in self.rows(kind=kind) if ref_part in r['ref']][-1]


class ReviewRejectReopen(Mine):
    def test_review_then_rejected_with_the_reason(self):
        ppl = self.people(3, 'A')
        pids = [self.propose(a, tp.name_batch(LIFT, 'Idalp Bahn'), 'הרכבל נקרא Idalp Bahn') for a, _ in ppl]
        tok = ppl[0][1]
        # before the sweep made an item, and after: in review
        self.assertEqual(self.one(tok, pids[0])['status'], 'review')
        self.sweep()
        got = self.mine(tok)
        self.assertEqual(len(got), 1)                                    # my own only
        self.assertEqual(sorted(got[0]), KEYS)                           # no account, no admin, no other proposer
        self.assertEqual(got[0], {'id': pids[0], 'site': ISCHGL, 'say': 'הרכבל נקרא Idalp Bahn', 'created': ts.T0,
                                  'status': 'review', 'decided': None, 'reason': None})
        iid = [r for r in self.rows(kind='name')][-1]['id']
        # approved by the admin, not yet on the map: still in review
        self.assertEqual(self.act(iid, 'approve')[0], 200)
        self.assertEqual(self.one(tok, pids[0])['status'], 'review')
        self.clock.t = ts.T0 + 5 * tp.MIN
        self.assertEqual(self.act(iid, 'reject', reason='wrong')[0], 200)
        for (_, t), pid in zip(ppl, pids):
            p = self.one(t, pid)
            self.assertEqual((p['status'], p['decided'], p['reason']), ('rejected', ts.T0 + 5 * tp.MIN, 'שגוי'))
        # reopened: in review again
        self.assertEqual(self.act(iid, 'reopen')[0], 200)
        p = self.one(tok, pids[0])
        self.assertEqual((p['status'], p['decided'], p['reason']), ('review', None, None))
        # "אחר": the written words alone
        self.assertEqual(self.act(iid, 'reject', reason='other', text='השם כבר נכון במפה')[0], 200)
        self.assertEqual(self.one(tok, pids[0])['reason'], 'השם כבר נכון במפה')

    def test_needs_an_account(self):
        s, b = self.call('GET', '/v1/me/proposals')
        self.assertEqual(s, 401, b)
        self.assertEqual(self.mine(self.new('Empty')[1]), [])


class PublishedAndUndone(Mine):
    def test_approved_then_undone(self):
        ppl = self.people(3, 'B')
        pids = [self.propose(a, tp.name_batch(LIFT, 'Idalp Bahn')) for a, _ in ppl]
        self.sweep()
        iid = self.rows(kind='name')[-1]['id']
        self.clock.t = ts.T0 + tp.HOUR
        self.assertEqual(self.act(iid, 'approve', now=True)[0], 200)
        p = self.one(ppl[1][1], pids[1])
        self.assertEqual((p['status'], p['decided'], p['reason']), ('approved', ts.T0 + tp.HOUR, None))
        self.clock.t = ts.T0 + 2 * tp.HOUR
        self.assertEqual(self.act(iid, 'undo', now=True)[0], 200)
        p = self.one(ppl[1][1], pids[1])
        self.assertEqual((p['status'], p['decided'], p['reason']),
                         ('rejected', ts.T0 + 2 * tp.HOUR, mapqueue.HE_UNDONE))


class TwoChangesInOneProposal(Mine):
    def test_partial(self):
        other = sorted(k for k, o in self.mq.v.current(ISCHGL)[1]['objects'].items()
                       if k.startswith('lift:') and k != LIFT)[0]
        ppl = self.people(3, 'C')
        pids = []
        for a, _ in ppl:
            batch = {'batch': secrets.token_hex(4),
                     'ops': [{'op': 'set', 'id': LIFT, 'props': {'name': 'Idalp Bahn'}},
                             {'op': 'set', 'id': other, 'props': {'name': 'Neuer Name'}}],
                     'res': [{'id': LIFT}, {'id': other}]}
            pids.append(self.propose(a, batch, 'שני שמות'))
        self.sweep()
        rows = self.rows(kind='name')
        self.assertEqual(len(rows), 2, rows)
        tok = ppl[2][1]
        self.clock.t = ts.T0 + tp.HOUR
        self.assertEqual(self.act(rows[0]['id'], 'approve', now=True)[0], 200)
        self.assertEqual(self.one(tok, pids[2])['status'], 'review')          # the other change is still open
        self.clock.t = ts.T0 + 2 * tp.HOUR
        self.assertEqual(self.act(rows[1]['id'], 'reject', reason='not_enough')[0], 200)
        p = self.one(tok, pids[2])
        self.assertEqual((p['status'], p['decided'], p['reason']),
                         ('partial', ts.T0 + 2 * tp.HOUR, 'ראיות לא מספיקות'))
        # both published: approved
        self.assertEqual(self.act(rows[1]['id'], 'reopen')[0], 200)
        self.clock.t = ts.T0 + 3 * tp.HOUR
        self.assertEqual(self.act(rows[1]['id'], 'approve', now=True)[0], 200)
        p = self.one(tok, pids[2])
        self.assertEqual((p['status'], p['decided'], p['reason']), ('approved', ts.T0 + 3 * tp.HOUR, None))


class WindowAndCap(Mine):
    def test_90_days_newest_first_and_the_cap(self):
        acc, tok = self.new('Old')
        old = self.propose(acc, tp.name_batch(LIFT, 'Alt'), 'ישן')
        self.clock.t = ts.T0 + 30 * DAY
        mid = self.propose(acc, tp.name_batch(LIFT, 'Mitte'), 'אמצע')
        self.clock.t = ts.T0 + 89 * DAY
        new = self.propose(acc, tp.name_batch(LIFT, 'Neu'), 'חדש')
        self.assertEqual([p['id'] for p in self.mine(tok)], [new, mid, old])
        self.clock.t = ts.T0 + 90 * DAY
        self.assertEqual([p['id'] for p in self.mine(tok)], [new, mid])
        # a row decided without an item (by hand, or by an older server) is read from the row itself
        st = self.app.st
        st.q("UPDATE proposals SET status='rejected' WHERE id=?", mid)
        st.q("INSERT OR REPLACE INTO prop_decisions VALUES(?,'rejected',?)", mid, ts.T0 + 40 * DAY)
        p = self.one(tok, mid)
        self.assertEqual((p['status'], p['decided'], p['reason']), ('rejected', ts.T0 + 40 * DAY, None))
        st.q("UPDATE proposals SET status='published' WHERE id=?", new)
        self.assertEqual(self.one(tok, new)['status'], 'approved')
        # the cap: the newest 200
        for i in range(mapqueue.MY_PROPOSALS_MAX + 5):
            st.q('INSERT INTO proposals VALUES(?,?,?,?,?,?,?,?)', 'cap%013d' % i, acc, ISCHGL, 'עוד', '{}', 1,
                 ts.T0 + 90 * DAY - 1000 + i, 'review')
        got = self.mine(tok)
        self.assertEqual(len(got), mapqueue.MY_PROPOSALS_MAX)
        self.assertEqual(got[0]['id'], 'cap%013d' % (mapqueue.MY_PROPOSALS_MAX + 4))


class Deletion(Mine):
    def test_deleted_account_leaves_no_list(self):
        ppl = self.people(3, 'D')
        pids = [self.propose(a, tp.name_batch(LIFT, 'Pardatschgrat')) for a, _ in ppl]
        self.sweep()
        iid = [r for r in self.rows(kind='name') if r['status'] in ('waiting', 'ready')][-1]['id']
        self.assertEqual(self.act(iid, 'reject', reason='duplicate')[0], 200)
        self.assertEqual(self.one(ppl[0][1], pids[0])['reason'], 'כפילות')
        s, b = self.call('DELETE', '/v1/me', token=ppl[0][1])
        self.assertEqual(s, 200, b)
        self.assertEqual(self.call('GET', '/v1/me/proposals', token=ppl[0][1])[0], 401)
        self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM proposals WHERE id=?', pids[0])[0][0], 0)
        # the others still read theirs
        self.assertEqual(self.one(ppl[1][1], pids[1])['status'], 'rejected')


RUN = 'run:7'


def colour_batch(colour, run=RUN):
    return {'batch': secrets.token_hex(4), 'ops': [{'op': 'set', 'id': run, 'props': {'grade': colour}}],
            'res': [{'id': run}]}


def other_colours(case):
    """Two colours the run does not have, so each is a change of the map."""
    o = case.mq.v.current(ISCHGL)[1]['objects'][RUN]
    cur = (o.get('props') or {}).get('grade', o.get('grade'))
    return [c for c in ('black', 'red', 'blue') if c != cur][:2]


class ColourItemNamesOnlyTheFirst(Mine):
    """A colour item holds the first proposal of each account of the moment it was made: the later proposals of
    the same colour are decided with it."""

    def later(self, tag):
        col = other_colours(self)[0]
        ppl = self.people(4, tag)
        pids = [self.propose(a, colour_batch(col)) for a, _ in ppl[:3]]
        self.sweep()
        self.clock.t = ts.T0 + tp.MIN
        pids.append(self.propose(ppl[3][0], colour_batch(col)))           # a fourth account
        again = self.propose(ppl[0][0], colour_batch(col))                # and the first account once more
        self.sweep()
        iid = self.rows(kind='color')[-1]['id']
        for (_, tok), pid in zip(ppl, pids):
            self.assertEqual(self.one(tok, pid)['status'], 'review')
        self.assertEqual(self.one(ppl[0][1], again)['status'], 'review')
        self.clock.t = ts.T0 + tp.HOUR
        return ppl, pids, again, iid

    def test_rejected_for_all(self):
        ppl, pids, again, iid = self.later('K')
        self.assertEqual(self.act(iid, 'reject', reason='wrong')[0], 200)
        want = ('rejected', ts.T0 + tp.HOUR, 'שגוי')
        for (_, tok), pid in zip(ppl, pids):
            p = self.one(tok, pid)
            self.assertEqual((p['status'], p['decided'], p['reason']), want)
        p = self.one(ppl[0][1], again)
        self.assertEqual((p['status'], p['decided'], p['reason']), want)
        # reopened: all in review again
        self.assertEqual(self.act(iid, 'reopen')[0], 200)
        self.assertEqual(self.one(ppl[3][1], pids[3])['status'], 'review')
        self.assertEqual(self.one(ppl[0][1], again)['status'], 'review')


class ColourPublishedForAll(ColourItemNamesOnlyTheFirst):
    def test_rejected_for_all(self):
        pass

    def test_published_for_all(self):
        ppl, pids, again, iid = self.later('P')
        self.assertEqual(self.act(iid, 'approve', now=True)[0], 200)
        for (_, tok), pid in list(zip(ppl, pids)) + [(ppl[0], again)]:
            p = self.one(tok, pid)
            self.assertEqual((p['status'], p['decided'], p['reason']), ('approved', ts.T0 + tp.HOUR, None))


class DecidedBeforeTheScanSawIt(Mine):
    """A proposal that came in after the last scan and before the decision is decided with the item."""

    def late(self, tag):
        ppl = self.people(4, tag)
        pids = [self.propose(a, tp.name_batch(LIFT, 'Idalp Bahn')) for a, _ in ppl[:3]]
        self.sweep()
        iid = self.rows(kind='name')[-1]['id']
        self.clock.t = ts.T0 + 10_000
        pids.append(self.propose(ppl[3][0], tp.name_batch(LIFT, 'idalp-bahn')))    # the same change, no sweep yet
        self.assertEqual(self.one(ppl[3][1], pids[3])['status'], 'review')
        self.clock.t = ts.T0 + 20_000
        return ppl, pids, iid

    def test_rejected(self):
        ppl, pids, iid = self.late('L')
        self.assertEqual(self.act(iid, 'reject', reason='wrong')[0], 200)
        want = ('rejected', ts.T0 + 20_000, 'שגוי')
        p = self.one(ppl[3][1], pids[3])
        self.assertEqual((p['status'], p['decided'], p['reason']), want)
        for t in (ts.T0 + 2 * tp.MIN, ts.T0 + 60 * DAY):
            self.clock.t = t
            self.sweep()
            p = self.one(ppl[3][1], pids[3])
            self.assertEqual((p['status'], p['decided'], p['reason']), want)


class PublishedBeforeTheScanSawIt(DecidedBeforeTheScanSawIt):
    def test_rejected(self):
        pass

    def test_published_then_undone(self):
        ppl, pids, iid = self.late('M')
        self.assertEqual(self.act(iid, 'approve', now=True)[0], 200)
        p = self.one(ppl[3][1], pids[3])
        self.assertEqual((p['status'], p['decided'], p['reason']), ('approved', ts.T0 + 20_000, None))
        self.clock.t = ts.T0 + 2 * tp.MIN
        self.sweep()
        self.assertEqual(self.one(ppl[3][1], pids[3])['status'], 'approved')
        # the same name proposed once it is on the map: nothing to change, approved at its own time
        acc, tok = self.new('Mlate')
        same = self.propose(acc, tp.name_batch(LIFT, 'Idalp Bahn'))
        p = self.one(tok, same)
        self.assertEqual((p['status'], p['decided'], p['reason']), ('approved', ts.T0 + 2 * tp.MIN, None))
        # undone: the late proposal is rejected with the item, like the ones it names
        self.clock.t = ts.T0 + tp.HOUR
        self.assertEqual(self.act(iid, 'undo', now=True)[0], 200)
        for (_, t), pid in ((ppl[0], pids[0]), (ppl[3], pids[3])):
            p = self.one(t, pid)
            self.assertEqual((p['status'], p['decided'], p['reason']),
                             ('rejected', ts.T0 + tp.HOUR, mapqueue.HE_UNDONE))


class HeldByTheLockRule(Mine):
    def test_rejected_with_the_earlier_reason_until_six_return(self):
        ppl = self.people(3, 'H')
        for a, _ in ppl:
            self.propose(a, tp.name_batch(LIFT, 'Idalp Bahn'))
        self.sweep()
        iid = self.rows(kind='name')[-1]['id']
        self.clock.t = ts.T0 + 20_000
        self.assertEqual(self.act(iid, 'reject', reason='duplicate')[0], 200)
        self.clock.t = t1 = ts.T0 + tp.HOUR
        acc, tok = self.new('H4')
        pid = self.propose(acc, tp.name_batch(LIFT, 'Idalp Bahn'))
        want = ('rejected', t1, 'כפילות')
        p = self.one(tok, pid)
        self.assertEqual((p['status'], p['decided'], p['reason']), want)
        for t in (t1 + 2 * tp.MIN, ts.T0 + 60 * DAY):
            self.clock.t = t
            self.sweep()
            p = self.one(tok, pid)
            self.assertEqual((p['status'], p['decided'], p['reason']), want)
        # another change of the same lift is not held
        other = self.propose(acc, tp.name_batch(LIFT, 'Ganz Anders'))
        self.assertEqual(self.one(tok, other)['status'], 'review')
        # five more accounts: the item returns, it names the proposals made after the rejection: in review again
        self.clock.t = t1 + 2 * DAY
        more = self.people(5, 'R')
        for a, _ in more:
            self.propose(a, tp.name_batch(LIFT, 'Idalp Bahn'))
        self.sweep()
        p = self.one(tok, pid)
        self.assertEqual((p['status'], p['decided'], p['reason']), ('review', None, None))

    def test_a_proposal_that_outlives_the_lock_waits(self):
        ppl = self.people(3, 'W')
        for a, _ in ppl:
            self.propose(a, tp.name_batch(LIFT, 'Pardatschgrat'))
        self.sweep()
        iid = [r for r in self.rows(kind='name') if r['status'] in ('waiting', 'ready')][-1]['id']
        self.assertEqual(self.act(iid, 'reject', reason='wrong')[0], 200)
        t0 = self.clock.t
        self.clock.t = t0 + 70 * DAY                          # counts until day 100, the lock ends on day 90
        acc, tok = self.new('W4')
        pid = self.propose(acc, tp.name_batch(LIFT, 'Pardatschgrat'))
        self.assertEqual(self.one(tok, pid)['status'], 'review')


class ObjectGone(Mine):
    def test_a_change_of_a_removed_lift(self):
        acc, tok = self.new('G0')
        pid = self.propose(acc, tp.name_batch(LIFT, 'Idalp Bahn'))
        ppl = self.people(3, 'G')
        dels = [self.propose(a, tp.delete_batch(LIFT)) for a, _ in ppl]
        self.sweep()
        iid = self.rows(kind='remove_lift')[-1]['id']
        self.clock.t = ts.T0 + tp.HOUR
        self.assertEqual(self.act(iid, 'approve', now=True)[0], 200)
        p = self.one(ppl[0][1], dels[0])
        self.assertEqual((p['status'], p['decided'], p['reason']), ('approved', ts.T0 + tp.HOUR, None))
        p = self.one(tok, pid)
        self.assertEqual((p['status'], p['decided'], p['reason']), ('rejected', ts.T0 + tp.HOUR, mapqueue.HE_GONE))
        # the same with no item at all: a change of the lift proposed after it was removed
        self.clock.t = ts.T0 + 3 * tp.HOUR
        after = self.propose(acc, tp.name_batch(LIFT, 'Noch Einer'))
        p = self.one(tok, after)
        self.assertEqual((p['status'], p['decided'], p['reason']),
                         ('rejected', ts.T0 + 3 * tp.HOUR, mapqueue.HE_GONE))
        # a removal proposed after it is gone: the map shows it already
        self.clock.t = ts.T0 + 2 * tp.HOUR
        late = self.propose(acc, tp.delete_batch(LIFT))
        p = self.one(tok, late)
        self.assertEqual((p['status'], p['decided'], p['reason']), ('approved', ts.T0 + 2 * tp.HOUR, None))


class EveryChangeCounts(Mine):
    """A proposal is final only when every change of it is decided, also the change that has no item yet."""

    def test_one_item_published_the_other_change_without_an_item(self):
        red = other_colours(self)[0]
        ppl = self.people(3, 'E')
        both = {'batch': secrets.token_hex(4),
                'ops': [{'op': 'set', 'id': LIFT, 'props': {'name': 'Idalp Bahn'}},
                        {'op': 'set', 'id': RUN, 'props': {'grade': red}}],
                'res': [{'id': LIFT}, {'id': RUN}]}
        pids = [self.propose(ppl[0][0], both, 'שם וצבע')]
        pids += [self.propose(a, tp.name_batch(LIFT, 'Idalp Bahn')) for a, _ in ppl[1:]]
        self.sweep()
        self.assertEqual(self.rows(kind='color'), [])
        iid = self.rows(kind='name')[-1]['id']
        self.clock.t = ts.T0 + tp.HOUR
        self.assertEqual(self.act(iid, 'approve', now=True)[0], 200)
        self.assertEqual(self.one(ppl[1][1], pids[1])['status'], 'approved')
        p = self.one(ppl[0][1], pids[0])                      # the colour is not decided: not final
        self.assertEqual((p['status'], p['decided'], p['reason']), ('review', None, None))
        # a week later two more accounts propose the colour: the item, and its rejection
        self.clock.t = ts.T0 + 7 * DAY
        for a, _ in self.people(2, 'F'):
            self.propose(a, colour_batch(red))
        self.sweep()
        cid = self.rows(kind='color')[-1]['id']
        self.assertEqual(self.one(ppl[0][1], pids[0])['status'], 'review')
        self.clock.t = ts.T0 + 8 * DAY
        self.assertEqual(self.act(cid, 'reject', reason='not_enough')[0], 200)
        p = self.one(ppl[0][1], pids[0])
        self.assertEqual((p['status'], p['decided'], p['reason']), ('partial', ts.T0 + 8 * DAY, 'ראיות לא מספיקות'))


class CostIsBounded(Mine):
    def test_index_and_the_items_read(self):
        st = self.app.st
        plan = ' '.join(r[3] for r in st.q('EXPLAIN QUERY PLAN SELECT id, site, say, t, status, batch FROM proposals '
                                           'WHERE account=? AND t>? ORDER BY t DESC, rowid DESC LIMIT ?', 'a', 0, 200))
        self.assertIn('proposals_account', plan)
        # an item last touched more than 90 days before the caller's oldest proposal is not read: with a broken
        # evidence and the caller's id in it, it changes nothing and breaks nothing
        self.clock.t = ts.T0 + 200 * DAY
        acc, tok = self.new('Cost')
        pid = self.propose(acc, tp.name_batch(LIFT, 'Idalp Bahn'))
        old = ts.T0
        st.q('INSERT INTO map_queue VALUES(?,?,?,?,?,?,?,?,?,NULL,NULL,NULL,NULL,?)', 'olditem', ISCHGL, 'name',
             tp.LIFT_REF, 'rejected', None, old, old, old, '{"proposals":["%s"]}' % pid)
        st.q('INSERT INTO queue_extra(item, ckey) VALUES(?,?)', 'olditem',
             '{"kind":"name","ref":"%s","sub":"name","norm":"idalpbahn","pt":null}' % tp.LIFT_REF)
        self.assertEqual(self.one(tok, pid)['status'], 'review')
        st.q('UPDATE map_queue SET updated=? WHERE id=?', self.clock.t, 'olditem')
        self.assertEqual(self.one(tok, pid)['status'], 'rejected')


class ReasonWords(unittest.TestCase):
    def test_reason_he(self):
        self.assertEqual(mapqueue.reason_he('wrong'), 'שגוי')
        self.assertEqual(mapqueue.reason_he('other: לא ברור'), 'לא ברור')
        self.assertEqual(mapqueue.reason_he('undo'), mapqueue.HE_UNDONE)
        self.assertEqual(mapqueue.reason_he(None, 'offpiste'), 'לא מסלול מסומן')
        self.assertIsNone(mapqueue.reason_he(None))
        self.assertIsNone(mapqueue.reason_he('admin_note_unknown'))       # nothing unknown leaves the server


if __name__ == '__main__':
    unittest.main()
