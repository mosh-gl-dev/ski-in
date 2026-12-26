"""State reports of the map edit flow ("סגור עכשיו" / "פתוח עכשיו", spec 12 "עריכה של גולש", spec 10 rules 18 and
21, spec 11 "דבר אל המפה"): after "אשר" a report is one answer of weight 2 or 1 to the closure question of the
element, opens that question at once (not at 11:00), earns no partner points and never becomes a proposal or a
queue item.

Synthetic batches on the Ischgl site doc, written the way POST /v1/edit/submit hands them to Store.add_proposal,
plus one run through the real edit and submit calls (dry edit answers).

    python -I -X utf8 -m unittest discover -s v2/server/tests -v
"""
import json
import secrets

import test_mapfacts as tm
import test_server as ts

ISCHGL = ts.ISCHGL
LIFT, LIFT_REF = 'lift:a1', 'lift:lift:a1'        # A1 Silvrettabahn: the dry answer "תסמן שהסילברטה-באן סגורה"
LIFT2, LIFT2_REF = 'lift:b3', 'lift:lift:b3'
RUN, RUN_REF = 'run:14', 'piste:run:14'
MIN, HOUR = tm.MIN, tm.HOUR


def state_batch(oid, value, **more):
    """A batch as the edit flow stores it: one `set`, props as the model writes them (a list of {k, v})."""
    props = [{'k': 'state', 'v': value}] + [{'k': k, 'v': v} for k, v in more.items()]
    return {'batch': secrets.token_hex(4), 'ops': [{'op': 'set', 'id': oid, 'props': props}], 'res': [{'id': oid}]}


class Reports(tm.MF):
    def setUp(self):
        super().setUp()
        for t in ('questions', 'answers', 'report_marks', 'ref_state', 'ref_state_log', 'map_queue', 'map_locks',
                  'proposals', 'partner_points'):
            self.app.st.q('DELETE FROM %s' % t)
        self.accs = [self.app.st.create_account()[0] for _ in range(6)]

    # ---- helpers

    def submit(self, acc, batch, weight=2, say='דיווח'):
        """What POST /v1/edit/submit does after "אשר"."""
        return self.app.st.add_proposal(acc, ISCHGL, say, batch, weight)

    def questions(self, ref):
        return self.app.st.q("SELECT id, status, round FROM questions WHERE site=? AND kind='closed' AND ref=? "
                             'ORDER BY created, id', ISCHGL, ref)

    def answers(self, qid):
        return sorted(self.app.st.q('SELECT answer, weight FROM answers WHERE question=?', qid))

    def open_qs(self):
        return {q['ref']: q for q in self.mf.state(ISCHGL)['questions']}

    # ---- the tests

    def test_refs_exist(self):
        for ref in (LIFT_REF, LIFT2_REF):
            self.assertIn(ref, self.geo.lifts)
        self.assertIn(RUN_REF, self.geo.runs)

    def test_through_edit_and_submit(self):
        """The real flow: the dry answer closes A1, "אשר" submits it with weight 2. No proposal, one answer, and the
        question is open at 10:00, before the 11:00 checks."""
        _, tok = self.new()
        req = {'site': ISCHGL, 'say': 'תסמן שהסילברטה-באן סגורה',
               'context': {'heading_deg': 0, 'span_m': 1200, 'center': [-1200, 1200]}}
        s, r = self.call('POST', '/v1/edit', req, tok)
        self.assertEqual((s, r['kind']), (200, 'applied'), r)
        s, p = self.call('POST', '/v1/edit/submit', {'batch': r['batch']['batch'], 'weight': 2}, tok)
        self.assertEqual((s, p['proposal'], p['status']), (200, None, 'counted'))
        self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM proposals')[0][0], 0)
        (qid, status, rnd), = self.questions(LIFT_REF)
        self.assertEqual((status, rnd), ('open', 1))
        self.assertEqual(self.answers(qid), [('yes', 2)])
        q = self.open_qs()[LIFT_REF]
        self.assertEqual((q['id'], q['closes']), (qid, ts.T0 + 60 * MIN))
        self.assertEqual(self.mf.state(ISCHGL)['status'], {})          # one report does not close the lift

    def test_three_reports_close_today_no_points_no_queue_item(self):
        stream = tm.SiteStream(self.port)
        try:
            for a in self.accs[:3]:
                self.assertIsNone(self.submit(a, state_batch(LIFT, 'Closed')))
            d = stream.wait(lambda d: LIFT_REF in d['status'])
        finally:
            stream.close()
        self.assertEqual(d['status'][LIFT_REF]['state'], 'closed_today')     # weight 6, all "closed"
        (qid, status, _), = self.questions(LIFT_REF)
        self.assertEqual(status, 'decided')
        self.assertEqual(self.answers(qid), [('yes', 2)] * 3)
        self.assertEqual(self.app.st.q('SELECT why FROM ref_state_log WHERE ref=?', LIFT_REF), [('answers',)])
        self.app.mq.tick()                                                   # part 2 reads the proposals
        self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM map_queue')[0][0], 0)
        self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM partner_points')[0][0], 0)

    def test_weight_from_the_phone(self):
        self.submit(self.accs[0], state_batch(RUN, 'closed'), weight=1)
        self.submit(self.accs[1], state_batch(RUN, 'closed'), weight=True)  # not a number: 1
        self.submit(self.accs[2], state_batch(RUN, 'closed'), weight='2')   # not a number: 1
        (qid, _, _), = self.questions(RUN_REF)
        self.assertEqual(self.answers(qid), [('yes', 1)] * 3)

    def test_once_per_account_and_question(self):
        a, b = self.accs[:2]
        self.submit(a, state_batch(LIFT, 'closed'))
        self.submit(a, state_batch(LIFT, 'closed'))
        self.submit(a, state_batch(LIFT, 'open'))                     # changing one's mind is a second report too
        (qid, _, _), = self.questions(LIFT_REF)
        self.assertEqual(self.answers(qid), [('yes', 2)])
        self.submit(b, state_batch(LIFT, 'closed'))
        self.assertEqual(self.answers(qid), [('yes', 2), ('yes', 2)])

    def test_joins_the_open_suspicion_question(self):
        text, cond = self.mf._question_payload_closed(self.geo, RUN_REF)
        qid = self.mf._new_question(ISCHGL, 'closed', RUN_REF, text, cond)
        self.mf._open_waiting(ISCHGL)
        self.assertEqual(self.answer(qid, 'yes', 2)[0], 200)            # a skier answered the question
        self.submit(self.accs[0], state_batch(RUN, 'closed'), weight=1)
        self.assertEqual([q[0] for q in self.questions(RUN_REF)], [qid])   # no second question
        self.assertEqual(self.answers(qid), [('yes', 1), ('yes', 2)])

    def test_after_the_60_minutes_a_second_round(self):
        self.submit(self.accs[0], state_batch(RUN, 'closed'))
        self.to(ts.T0 + 61 * MIN)                                       # the sweeper has not run yet
        self.submit(self.accs[1], state_batch(RUN, 'closed'))
        qs = self.questions(RUN_REF)
        self.assertEqual([(s, r) for _, s, r in qs], [('expired', 1), ('open', 2)])
        self.assertEqual(self.answers(qs[1][0]), [('yes', 2)])
        self.sweep(ts.T0 + 62 * MIN)
        self.assertEqual(len(self.questions(RUN_REF)), 2)               # no third question from the first one

    def test_five_open_at_most_then_it_waits_with_its_answer(self):
        others = sorted(self.geo.lifts)[:6]
        others = [r for r in others if r != LIFT_REF][:5]
        for ref in others:
            text, cond = self.mf._question_payload_closed(self.geo, ref)
            self.mf._new_question(ISCHGL, 'closed', ref, text, cond)
        self.mf._open_waiting(ISCHGL)
        self.assertEqual(len(self.open_qs()), 5)
        self.submit(self.accs[0], state_batch(LIFT, 'closed'))
        (qid, status, _), = self.questions(LIFT_REF)
        self.assertEqual((status, self.answers(qid)), ('waiting', [('yes', 2)]))
        self.assertNotIn(LIFT_REF, self.open_qs())
        self.submit(self.accs[1], state_batch(LIFT, 'closed'))         # a waiting question takes reports too
        self.assertEqual(self.answers(qid), [('yes', 2), ('yes', 2)])
        self.sweep(ts.T0 + 61 * MIN)                                    # the five close undecided: a place is free
        self.assertIn(LIFT_REF, self.open_qs())

    def test_reports_alone_decide_a_waiting_question(self):
        for ref in [r for r in sorted(self.geo.lifts) if r != LIFT_REF][:5]:
            text, cond = self.mf._question_payload_closed(self.geo, ref)
            self.mf._new_question(ISCHGL, 'closed', ref, text, cond)
        self.mf._open_waiting(ISCHGL)
        for a in self.accs[:3]:
            self.submit(a, state_batch(LIFT, 'closed'))
        self.assertEqual(self.questions(LIFT_REF)[0][1], 'decided')
        self.assertEqual(self.mf.state(ISCHGL)['status'][LIFT_REF]['state'], 'closed_today')

    def test_open_now_on_a_closed_lift_opens_it_again(self):
        s = self.site
        self.mf._set_state(ISCHGL, LIFT_REF, 'closed_today', self.mf.next_midnight(s, ts.T0), 'answers', {})
        for ref in [r for r in sorted(self.geo.lifts) if r != LIFT_REF][:5]:   # no free place: it must wait
            text, cond = self.mf._question_payload_closed(self.geo, ref)
            self.mf._new_question(ISCHGL, 'closed', ref, text, cond)
        self.mf._open_waiting(ISCHGL)
        self.submit(self.accs[0], state_batch(LIFT, 'open'))
        (qid, status, _), = self.questions(LIFT_REF)
        self.assertEqual((status, self.answers(qid)), ('waiting', [('no', 2)]))
        self.sweep(ts.T0 + 61 * MIN)
        self.assertIn(LIFT_REF, self.open_qs())                         # not dropped although the lift is closed
        for a in self.accs[1:3]:
            self.submit(a, state_batch(LIFT, 'open'))
        self.assertNotIn(LIFT_REF, self.mf.state(ISCHGL)['status'])
        self.assertEqual(self.app.st.q('SELECT state, why FROM ref_state_log WHERE ref=? ORDER BY t, rowid',
                                       LIFT_REF)[-1], ('open', 'answers'))

    def test_a_suspicion_question_on_a_closed_lift_is_still_dropped(self):
        self.mf._set_state(ISCHGL, LIFT_REF, 'closed', None, 'no_segments_7', {})
        text, cond = self.mf._question_payload_closed(self.geo, LIFT_REF)
        qid = self.mf._new_question(ISCHGL, 'closed', LIFT_REF, text, cond)
        self.mf._open_waiting(ISCHGL)
        self.assertEqual(self.questions(LIFT_REF)[0][1], 'dropped')
        self.submit(self.accs[0], state_batch(LIFT, 'closed'))          # closed already: nothing to ask
        self.assertEqual([q[0] for q in self.questions(LIFT_REF)], [qid])

    def test_open_now_on_an_open_element_asks_nothing(self):
        self.assertIsNone(self.submit(self.accs[0], state_batch(RUN, 'open')))
        self.assertEqual(self.questions(RUN_REF), [])
        self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM proposals')[0][0], 0)

    def test_closed_answers_do_not_shorten_closed(self):
        self.mf._set_state(ISCHGL, RUN_REF, 'closed', None, 'no_segments_7', {})
        for a in self.accs[:3]:
            self.submit(a, state_batch(RUN, 'open'))                    # a question with "no" answers ...
        self.assertNotIn(RUN_REF, self.mf.state(ISCHGL)['status'])      # ... decides "open"
        self.mf._set_state(ISCHGL, RUN_REF, 'closed', None, 'no_segments_7', {})
        text, cond = self.mf._question_payload_closed(self.geo, RUN_REF)
        qid = self.mf._new_question(ISCHGL, 'closed', RUN_REF, text, cond)
        self.app.st.q("UPDATE questions SET status='open', opened=?, closes=? WHERE id=?", ts.T0, ts.T0 + HOUR, qid)
        for _ in range(3):
            self.answer(qid, 'yes', 2)
        st = self.mf.state(ISCHGL)['status'][RUN_REF]
        self.assertEqual((st['state'], st['until']), ('closed', None))

    def test_the_rest_of_the_batch_stays_a_proposal(self):
        b = state_batch(LIFT, 'closed', name='Silvretta Express')
        b['ops'].append({'op': 'set', 'id': RUN, 'props': {'state': 'closed'}})        # a dict of props
        b['res'].append({'id': RUN})
        b['ops'].append({'op': 'set', 'id': LIFT2, 'props': {'seats': '10'}})
        b['res'].append({'id': LIFT2})
        pid = self.submit(self.accs[0], b)
        self.assertIsNotNone(pid)
        stored = json.loads(self.app.st.one('SELECT batch FROM proposals WHERE id=?', pid)[0])
        self.assertEqual(stored['ops'], [{'op': 'set', 'id': LIFT, 'props': [{'k': 'name', 'v': 'Silvretta Express'}]},
                                         {'op': 'set', 'id': LIFT2, 'props': {'seats': '10'}}])
        self.assertEqual(stored['res'], [{'id': LIFT}, {'id': LIFT2}])
        self.assertEqual(stored['batch'], b['batch'])
        for ref in (LIFT_REF, RUN_REF):
            (qid, _, _), = self.questions(ref)
            self.assertEqual(self.answers(qid), [('yes', 2)])
        self.app.mq.tick()
        kinds = {r[0] for r in self.app.st.q('SELECT kind FROM map_queue')}
        self.assertEqual(kinds & {'name', 'props'}, {'name', 'props'})
        self.assertNotIn('state', kinds)                                 # the reports made no "state" item

    def test_removed_and_other_objects_stay_proposals(self):
        b = state_batch(LIFT, 'removed')
        self.assertIsNotNone(self.submit(self.accs[0], b))
        seg = next((oid for oid, o in self.app.mq.v.current(ISCHGL)[1]['objects'].items()
                    if o.get('kind') == 'seg' and not o.get('deleted')), None)
        if seg is not None:
            self.assertIsNotNone(self.submit(self.accs[0], state_batch(seg, 'closed')))
        self.assertEqual(self.app.st.q("SELECT COUNT(*) FROM questions")[0][0], 0)

    def test_locked_or_admin_is_not_asked(self):
        self.app.st.q('INSERT INTO map_locks VALUES(?,?,?)', ISCHGL, LIFT_REF, ts.T0 + 90 * tm.DAY)
        self.assertIsNone(self.submit(self.accs[0], state_batch(LIFT, 'closed')))
        self.app.st.q("INSERT INTO ref_state VALUES(?,?,'closed',?,'admin',?,0,NULL)", ISCHGL, RUN_REF,
                      ts.T0 + HOUR, ts.T0)
        self.assertIsNone(self.submit(self.accs[0], state_batch(RUN, 'open')))
        self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM questions')[0][0], 0)
        self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM proposals')[0][0], 0)

    def test_anonymous_storage(self):
        a = self.accs[0]
        self.submit(a, state_batch(LIFT, 'closed'))
        (qid, _, _), = self.questions(LIFT_REF)
        row = self.app.st.q('SELECT * FROM answers WHERE question=?', qid)[0]
        self.assertNotIn(a, [str(x) for x in row])
        self.assertEqual(row[4] % HOUR, 0)                               # the hour only
        cols = [r[1] for r in self.app.st.q('PRAGMA table_info(report_marks)')]
        self.assertEqual(cols, ['question', 'k'])
        (k,), = self.app.st.q('SELECT k FROM report_marks WHERE question=?', qid)
        self.assertNotIn(a, k)
        self.sweep(ts.T0 + 61 * MIN)                                     # the question closed: the mark goes
        self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM report_marks WHERE question=?', qid)[0][0], 0)

    def test_no_third_question_after_two_undecided_rounds(self):
        """Spec 12: asked twice without a decision it is "חשד שלא הוכרע", and no third question is sent that day,
        also not by a later report."""
        self.submit(self.accs[0], state_batch(RUN, 'closed'))
        self.sweep(ts.T0 + 61 * MIN)                                    # round 1 ends undecided
        self.submit(self.accs[1], state_batch(RUN, 'closed'))           # asks round 2 at once
        self.sweep(ts.T0 + 123 * MIN)                                   # round 2 ends undecided
        self.assertEqual([(s, r) for _, s, r in self.questions(RUN_REF)], [('expired', 1), ('expired', 2)])
        self.assertEqual(self.app.st.q("SELECT COUNT(*) FROM map_queue WHERE kind='unresolved'")[0][0], 1)
        self.assertEqual(self.mf.report(ISCHGL, RUN_REF, 'closed', 2, self.accs[2]), 'unresolved')
        self.assertIsNone(self.submit(self.accs[3], state_batch(RUN, 'closed')))
        self.assertEqual(len(self.questions(RUN_REF)), 2)
        self.sweep(ts.T0 + 300 * MIN)
        self.assertEqual(self.app.st.q("SELECT COUNT(*) FROM map_queue WHERE kind='unresolved'")[0][0], 1)

    def test_open_now_undecided_twice_reaches_the_admin(self):
        """The second round of an undecided "פתוח עכשיו" question on a closed lift is asked (the "no" of round 1
        keeps it), and ends as "חשד שלא הוכרע"."""
        self.mf._set_state(ISCHGL, LIFT_REF, 'closed_today', self.mf.next_midnight(self.site, ts.T0), 'answers', {})
        self.submit(self.accs[0], state_batch(LIFT, 'open'))
        self.sweep(ts.T0 + 61 * MIN)
        self.sweep(ts.T0 + 122 * MIN)                                   # 60 minutes after the closing
        self.assertIn(LIFT_REF, self.open_qs())
        self.sweep(ts.T0 + 183 * MIN)
        self.assertEqual([(s, r) for _, s, r in self.questions(LIFT_REF)], [('expired', 1), ('expired', 2)])
        self.assertEqual(self.app.st.q("SELECT ref FROM map_queue WHERE kind='unresolved'"), [(LIFT_REF,)])
        self.assertEqual(self.mf.state(ISCHGL)['status'][LIFT_REF]['state'], 'closed_today')

    def test_the_mark_cannot_be_tested_from_the_database(self):
        """The dedupe hash is keyed by a secret of the process: a known account id and the question id alone do not
        give the stored mark."""
        import hashlib
        a = self.accs[0]
        self.submit(a, state_batch(LIFT, 'closed'))
        (qid, _, _), = self.questions(LIFT_REF)
        (k,), = self.app.st.q('SELECT k FROM report_marks WHERE question=?', qid)
        self.assertNotEqual(k, hashlib.sha256(('%s/%s' % (qid, a)).encode('utf-8')).hexdigest()[:32])
        self.assertEqual(self.mf.report(ISCHGL, LIFT_REF, 'closed', 2, a), 'dup')

    def test_a_broken_batch_is_stored_as_it_came(self):
        for b in ({'batch': 'x', 'ops': 'nope'}, {'batch': 'y'}, {'batch': 'z', 'ops': [None, 7, {'op': 'set'}]}):
            self.assertIsNotNone(self.submit(self.accs[0], b))
        self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM questions')[0][0], 0)

    # ---- each report with its own weight (the phone's "reports": {doc id: 0, 1 or 2})

    def test_each_report_has_its_own_weight_and_zero_is_not_counted(self):
        """A near report (2) and a far one (0) in one batch: the far one is not counted, and does not borrow the
        near one's weight; the batch's weight (the lowest, at least 1) does not count for a report with its own."""
        batch = {'batch': secrets.token_hex(4),
                 'ops': [{'op': 'set', 'id': LIFT, 'props': [{'k': 'state', 'v': 'closed'}]},
                         {'op': 'set', 'id': RUN, 'props': [{'k': 'state', 'v': 'closed'}]}],
                 'res': [{'id': LIFT}, {'id': RUN}]}
        ctx = {'reports': {'LIFT:A1': 2, RUN: 0}}
        self.assertIsNone(self.app.st.add_proposal(self.accs[0], ISCHGL, 'x', batch, 1, ctx))
        self.assertEqual(ctx['counted'], 1)
        (qid, _, _), = self.questions(LIFT_REF)
        self.assertEqual(self.answers(qid), [('yes', 2)])
        self.assertEqual(self.questions(RUN_REF), [])

    def test_a_far_report_beside_a_change_is_not_counted(self):
        """"Run 14 is closed and it is black", said 3 km away: the colour is a proposal, the state is not counted."""
        ctx = {'reports': {RUN: 0}}
        pid = self.app.st.add_proposal(self.accs[0], ISCHGL, 'x', state_batch(RUN, 'closed', grade='black'), 1, ctx)
        self.assertIsNotNone(pid)
        self.assertEqual((ctx['counted'], self.questions(RUN_REF)), (0, []))

    def test_status_counted_or_noted(self):
        _, tok = self.new()
        req = {'site': ISCHGL, 'say': 'תסמן שהסילברטה-באן סגורה',
               'context': {'heading_deg': 0, 'span_m': 1200, 'center': [-1200, 1200]}}
        s, r = self.call('POST', '/v1/edit', req, tok)
        s, p = self.call('POST', '/v1/edit/submit', {'batch': r['batch']['batch'], 'weight': 1, 'reports': {LIFT: 1}}, tok)
        self.assertEqual((s, p['proposal'], p['status']), (200, None, 'counted'))
        # the same account again on the same question: not counted, and the phone is not told it was
        s, r = self.call('POST', '/v1/edit', req, tok)
        s, p = self.call('POST', '/v1/edit/submit', {'batch': r['batch']['batch'], 'weight': 1, 'reports': {LIFT: 1}}, tok)
        self.assertEqual((s, p['proposal'], p['status']), (200, None, 'noted'))


class PushKinds(tm.MF):
    def test_kinds_alone_keep_the_address(self):
        """The notification switches are sent without the push address: the stored address stays."""
        aid, tok = self.new()
        self.assertEqual(self.call('POST', '/v1/push-token', {'token': 'fcm-abc', 'kinds': ['rec', 'group']}, tok)[0], 200)
        self.assertEqual(self.call('POST', '/v1/push-token', {'kinds': ['rec']}, tok)[0], 200)
        push, kinds = self.app.st.one('SELECT push, push_kinds FROM accounts WHERE id=?', aid)
        self.assertEqual((push, json.loads(kinds)), ('fcm-abc', ['rec']))
