"""The terms acceptance, the saved trip plans and the shared plan page (skiin/plans.py).

    cd v2/server && python -I -X utf8 -m unittest discover -s tests -p test_plans.py
"""
import json
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

from test_server import Base, ISCHGL, T0  # noqa: E402
from skiin import plans as pl  # noqa: E402
from skiin import store as store_mod  # noqa: E402

DAY = 86_400_000
PID = ISCHGL + '_2026-12-15'

PLAN = {
    'site': ISCHGL, 'country': 'אוסטריה', 'from': '2026-12-15', 'to': '2026-12-17', 'days': 3, 'adults': 2,
    'children': 1, 'level': 'intermediate', 'saved': T0, 'rev': '4be1c0de99aa',
    'cards': [
        {'date': '2026-12-15', 'morning': 'Idalp', 'lunch': 'Pardorama', 'afternoon': 'Palinkopf'},
        {'date': '2026-12-16', 'morning': 'Palinkopf', 'lunch': None, 'afternoon': 'Idalp'},
        {'date': '2026-12-17', 'morning': None, 'lunch': 'Alpenhaus', 'afternoon': None},
    ],
    'gear': {'shop': 'Sport Adler', 'price': 25},
    'budget': {'pass': 1020, 'rent': 225, 'food': None, 'total': 1245, 'partial': True, 'currency': 'EUR'},
}


class PlansBase(Base):
    n = 0

    def setUp(self):
        self.clock.t = T0
        PlansBase.n += 1
        self.ip = {'Fly-Client-IP': '10.77.%d.%d' % (PlansBase.n // 256, PlansBase.n % 256)}

    def tearDown(self):
        self.clock.t = T0

    def put(self, tok, pid=PID, plan=None):
        return self.call('PUT', '/v1/me/plans/' + pid, PLAN if plan is None else plan, tok)

    def share(self, tok, pid=PID):
        s, b = self.call('POST', '/v1/me/plans/%s/share' % pid, {}, tok)
        self.assertEqual(s, 200)
        return b['link']

    def page(self, link):
        s, b, r = self.call('GET', '/p/' + link, raw=True)
        return s, b.decode('utf-8'), r

    def rows(self, aid):
        st = self.app.st
        return tuple(st.one('SELECT COUNT(*) FROM %s WHERE account=?' % t, aid)[0]
                     for t in ('terms', 'plans', 'plan_links'))


class Terms(PlansBase):
    def test_nothing_accepted_yet(self):
        _, tok = self.new()
        self.assertEqual(self.call('GET', '/v1/me/terms', token=tok), (200, {'version': None, 't': None, 'accepted': []}))
        self.assertEqual(self.call('GET', '/v1/me/stored', token=tok)[1]['terms'], 0)

    def test_needs_an_account(self):
        self.assertEqual(self.call('GET', '/v1/me/terms')[0], 401)
        self.assertEqual(self.call('PUT', '/v1/me/terms', {'version': '1'})[0], 401)

    def test_the_version_and_the_time_of_the_acceptance_are_kept(self):
        _, tok = self.new()
        s, b = self.call('PUT', '/v1/me/terms', {'version': '2026-12', 't': T0 - 5 * DAY}, tok)
        self.assertEqual((s, b['ok'], b['version'], b['t']), (200, True, '2026-12', T0 - 5 * DAY))
        s, b = self.call('GET', '/v1/me/terms', token=tok)
        self.assertEqual(b, {'version': '2026-12', 't': T0 - 5 * DAY, 'accepted': [{'version': '2026-12', 't': T0 - 5 * DAY}]})
        self.assertEqual(self.call('GET', '/v1/me/stored', token=tok)[1]['terms'], 1)

    def test_the_first_acceptance_of_a_version_stays(self):
        _, tok = self.new()
        self.call('PUT', '/v1/me/terms', {'version': '1.0', 't': T0 - DAY}, tok)
        self.clock.t = T0 + DAY
        s, b = self.call('PUT', '/v1/me/terms', {'version': '1.0', 't': T0 + DAY}, tok)      # sent again
        self.assertEqual((s, b['t']), (200, T0 - DAY))

    def test_without_a_time_it_is_now_and_never_later_than_now(self):
        _, tok = self.new()
        self.assertEqual(self.call('PUT', '/v1/me/terms', {'version': 'a'}, tok)[1]['t'], T0)
        self.assertEqual(self.call('PUT', '/v1/me/terms', {'version': 'b', 't': T0 + 365 * DAY}, tok)[1]['t'], T0)

    def test_a_newer_version_is_the_one_shown_and_the_older_stays_in_the_list(self):
        _, tok = self.new()
        self.call('PUT', '/v1/me/terms', {'version': '1', 't': T0 - 30 * DAY}, tok)
        self.clock.t = T0 + DAY
        b = self.call('PUT', '/v1/me/terms', {'version': '2', 't': T0 + DAY}, tok)[1]
        self.assertEqual((b['version'], b['t']), ('2', T0 + DAY))
        self.assertEqual([a['version'] for a in b['accepted']], ['2', '1'])

    def test_a_phone_clock_that_is_behind_does_not_hide_the_newer_acceptance(self):
        aid, tok = self.new()
        self.call('PUT', '/v1/me/terms', {'version': '1', 't': T0}, tok)
        self.clock.t = T0 + 40 * DAY
        b = self.call('PUT', '/v1/me/terms', {'version': '2', 't': T0 - 30 * DAY}, tok)[1]
        self.assertEqual((b['version'], b['t']), ('2', T0 - 30 * DAY))  # the last heard; the phone's time is shown
        self.assertEqual([a['version'] for a in b['accepted']], ['2', '1'])
        self.assertEqual(self.call('GET', '/v1/me/terms', token=tok)[1]['version'], '2')

    def test_the_twenty_first_version_with_an_old_phone_time_is_the_one_kept(self):
        aid, tok = self.new()
        for i in range(pl.TERMS_MAX):
            self.clock.t = T0 + i * DAY
            self.call('PUT', '/v1/me/terms', {'version': 'v%d' % i}, tok)
        self.clock.t = T0 + 100 * DAY
        s, b = self.call('PUT', '/v1/me/terms', {'version': 'new', 't': T0 - 300 * DAY}, tok)
        self.assertEqual((s, b['version'], len(b['accepted'])), (200, 'new', pl.TERMS_MAX))
        self.assertEqual(b['accepted'][-1]['version'], 'v1')            # the first heard went, not the new one
        self.assertEqual(self.rows(aid)[0], pl.TERMS_MAX)

    def test_bad_input_keeps_nothing(self):
        aid, tok = self.new()
        for body in ({}, {'version': ''}, {'version': 7}, {'version': 'x' * 33}, {'version': '<b>'}, {'version': 'a b'}):
            self.assertEqual(self.call('PUT', '/v1/me/terms', body, tok), (400, {'ok': False, 'error': 'bad_version', 'he': ''}))
        for t in (0, -5, '12', 1.5, True):
            self.assertEqual(self.call('PUT', '/v1/me/terms', {'version': '1', 't': t}, tok)[1]['error'], 'bad_time')
        self.assertEqual(self.rows(aid)[0], 0)

    def test_the_versions_of_one_account_are_bounded(self):
        aid, tok = self.new()
        for i in range(pl.TERMS_MAX + 5):
            self.clock.t = T0 + i * DAY
            self.assertEqual(self.call('PUT', '/v1/me/terms', {'version': 'v%d' % i}, tok)[0], 200)
        b = self.call('GET', '/v1/me/terms', token=tok)[1]
        self.assertEqual(len(b['accepted']), pl.TERMS_MAX)
        self.assertEqual(b['version'], 'v%d' % (pl.TERMS_MAX + 4))
        self.assertEqual(b['accepted'][-1]['version'], 'v5')           # the oldest five went


class SavedPlans(PlansBase):
    def test_no_plans_yet(self):
        _, tok = self.new()
        self.assertEqual(self.call('GET', '/v1/me/plans', token=tok), (200, {'plans': [], 'max': 10}))
        self.assertEqual(self.call('GET', '/v1/me/plans/' + PID, token=tok), (404, {'ok': False, 'error': 'no_plan', 'he': ''}))
        st = self.call('GET', '/v1/me/stored', token=tok)[1]
        self.assertEqual((st['plans'], st['plan_links']), (0, 0))

    def test_needs_an_account(self):
        for m, p in (('GET', '/v1/me/plans'), ('GET', '/v1/me/plans/x'), ('PUT', '/v1/me/plans/x'),
                     ('DELETE', '/v1/me/plans/x'), ('POST', '/v1/me/plans/x/share'), ('DELETE', '/v1/me/plans/x/share')):
            self.assertEqual(self.call(m, p, {} if m in ('PUT', 'POST') else None)[0], 401, (m, p))

    def test_a_plan_comes_back_as_it_was_sent(self):
        _, tok = self.new()
        self.assertEqual(self.put(tok), (200, {'ok': True, 'id': PID, 't': T0}))
        self.assertEqual(self.call('GET', '/v1/me/plans/' + PID, token=tok),
                         (200, {'id': PID, 't': T0, 'plan': PLAN, 'share': None}))
        self.assertEqual(self.call('GET', '/v1/me/plans', token=tok)[1]['plans'],
                         [{'id': PID, 't': T0, 'plan': PLAN, 'share': None}])
        self.assertEqual(self.call('GET', '/v1/me/stored', token=tok)[1]['plans'], 1)

    def test_any_text_comes_back(self):
        _, tok = self.new()
        raw = b'{"a":"\\ud83c\\udfbf \\u05e9\\u05dc\\u05d2 <b>&amp; \\u202e","n":[1,2.5,null,true,-0.0,1e3]}'
        self.assertEqual(self.call('PUT', '/v1/me/plans/odd', raw, tok)[0], 200)
        self.assertEqual(self.call('GET', '/v1/me/plans/odd', token=tok)[1]['plan'], json.loads(raw))

    def test_the_same_key_replaces_and_the_last_saved_is_first(self):
        _, tok = self.new()
        self.put(tok, 'a', {'n': 1})
        self.clock.t = T0 + 1000
        self.put(tok, 'b', {'n': 2})
        self.clock.t = T0 + 2000
        self.put(tok, 'a', {'n': 3})
        got = self.call('GET', '/v1/me/plans', token=tok)[1]['plans']
        self.assertEqual([(p['id'], p['plan']['n'], p['t']) for p in got], [('a', 3, T0 + 2000), ('b', 2, T0 + 1000)])

    def test_the_eleventh_plan_is_refused_until_one_is_deleted(self):
        _, tok = self.new()
        for i in range(10):
            self.assertEqual(self.put(tok, 'p%d' % i)[0], 200)
        self.assertEqual(self.put(tok, 'p10'), (409, {'ok': False, 'error': 'plans_full', 'he': pl.HE_FULL}))
        self.assertIn('10', pl.HE_FULL)
        self.assertEqual(self.put(tok, 'p3', {'again': True})[0], 200)         # saving one of the ten again is fine
        self.assertEqual(self.call('DELETE', '/v1/me/plans/p0', token=tok), (200, {'ok': True}))
        self.assertEqual(self.put(tok, 'p10')[0], 200)
        self.assertEqual(len(self.call('GET', '/v1/me/plans', token=tok)[1]['plans']), 10)

    def test_the_size_of_a_plan(self):
        aid, tok = self.new()
        fits = json.dumps({'x': 'a' * (pl.PLAN_MAX_BYTES - len('{"x": ""}'))}).encode()
        self.assertEqual(len(fits), pl.PLAN_MAX_BYTES)
        self.assertEqual(self.call('PUT', '/v1/me/plans/big', fits, tok)[0], 200)
        over = fits[:-2] + b'a"}'
        self.assertEqual(self.call('PUT', '/v1/me/plans/big2', over, tok),
                         (413, {'ok': False, 'error': 'plan_too_big', 'he': pl.HE_BIG}))
        self.assertEqual(self.rows(aid)[1], 1)

    def test_what_is_not_a_plan(self):
        aid, tok = self.new()
        deep = b'{"a":' * 9 + b'1' + b'}' * 9
        for raw in (b'', b'[]', b'"x"', b'7', b'{', b'\xff\xfe', b'{"a":NaN}', b'{"a":Infinity}', deep, b'{"a":"\\ud800"}',
                    b'[' * 10_000 + b']' * 10_000, b'{"a":' + b'[' * 5_000 + b']' * 5_000 + b'}'):
            self.assertEqual(self.call('PUT', '/v1/me/plans/x', raw, tok), (400, {'ok': False, 'error': 'bad_plan', 'he': ''}),
                             raw[:20])
        ok = b'{"a":' * 8 + b'1' + b'}' * 8
        self.assertEqual(self.call('PUT', '/v1/me/plans/x', ok, tok)[0], 200)
        self.assertEqual(self.rows(aid)[1], 1)

    def test_a_number_too_large_to_be_a_number_is_refused(self):
        aid, tok = self.new()
        for raw in (b'{"days":1e999}', b'{"days":-1e999}', b'{"a":[{"b":[1,2,1e400]}]}', b'{"days":Infinity}',
                    b'{"days":-Infinity}', b'{"days":NaN}'):
            self.assertEqual(self.call('PUT', '/v1/me/plans/' + PID, raw, tok),
                             (400, {'ok': False, 'error': 'bad_plan', 'he': ''}), raw)
            self.assertRaises(pl.Err, pl.parse_plan, raw)
        self.assertEqual(self.rows(aid)[1], 0)
        self.assertEqual(pl.parse_plan(b'{"a":1e-999,"b":1.5e300,"c":' + b'9' * 400 + b'}')[:9], '{"a":0.0,')
        self.assertEqual(self.put(tok, plan={'days': 3})[0], 200)       # and the list is JSON that any parser reads
        s, b, r = self.call('GET', '/v1/me/plans', token=tok, raw=True)

        def strict(x):
            raise ValueError(x)
        self.assertEqual(json.loads(b.decode('utf-8'), parse_constant=strict)['plans'][0]['plan'], {'days': 3})

    def test_the_key_of_a_plan(self):
        _, tok = self.new()
        self.assertEqual(self.put(tok, 'A-b_9')[0], 200)
        self.assertEqual(self.put(tok, 'x' * 64)[0], 200)
        for bad in ('x' * 65, 'a.b', 'a%20b', '%D7%90'):
            self.assertEqual(self.put(tok, bad)[0], 404, bad)

    def test_a_plan_is_its_owners_only(self):
        a, tok_a = self.new('Anna')
        b, tok_b = self.new('Boaz')
        self.put(tok_a)
        self.assertEqual(self.call('GET', '/v1/me/plans/' + PID, token=tok_b)[0], 404)
        self.assertEqual(self.call('GET', '/v1/me/plans', token=tok_b)[1]['plans'], [])
        self.assertEqual(self.call('POST', '/v1/me/plans/%s/share' % PID, {}, tok_b)[0], 404)
        self.call('DELETE', '/v1/me/plans/' + PID, token=tok_b)
        self.put(tok_b, PID, {'mine': True})                               # the same key, another account
        self.assertEqual(self.call('GET', '/v1/me/plans/' + PID, token=tok_a)[1]['plan'], PLAN)

    def test_deleting_a_plan_that_is_not_there_is_fine(self):
        _, tok = self.new()
        self.assertEqual(self.call('DELETE', '/v1/me/plans/none', token=tok), (200, {'ok': True}))
        self.assertEqual(self.call('DELETE', '/v1/me/plans/none/share', token=tok), (200, {'ok': True}))


class SharedPage(PlansBase):
    def test_a_link_nobody_can_guess_and_the_same_one_twice(self):
        _, tok = self.new()
        self.put(tok)
        s, b = self.call('POST', '/v1/me/plans/%s/share' % PID, {}, tok)
        self.assertEqual(s, 200)
        self.assertRegex(b['link'], r'^[A-Za-z0-9_-]{22}$')                 # 16 random bytes
        self.assertEqual((b['path'], b['t'], b['expires']), ('/p/' + b['link'], T0, store_mod.months_back(T0, -12)))
        self.assertEqual(self.share(tok), b['link'])
        self.assertEqual(self.call('GET', '/v1/me/plans/' + PID, token=tok)[1]['share'], b['link'])
        st = self.call('GET', '/v1/me/stored', token=tok)[1]
        self.assertEqual((st['plans'], st['plan_links']), (1, 1))
        self.put(tok, 'other')
        self.assertNotEqual(self.share(tok, 'other'), b['link'])

    def test_no_plan_no_link(self):
        _, tok = self.new()
        self.assertEqual(self.call('POST', '/v1/me/plans/%s/share' % PID, {}, tok), (404, {'ok': False, 'error': 'no_plan', 'he': ''}))

    def test_the_page_shows_the_plan_in_hebrew_without_a_token(self):
        aid, tok = self.new('Moshe')
        self.put(tok)
        s, text, r = self.page(self.share(tok))
        self.assertEqual(s, 200)
        self.assertEqual(r.getheader('Content-Type'), 'text/html; charset=utf-8')
        self.assertIn('noindex', r.getheader('X-Robots-Tag'))
        self.assertEqual(r.getheader('Cache-Control'), 'no-store')
        self.assertIn("default-src 'none'", r.getheader('Content-Security-Policy'))
        self.assertIn('<html lang="he" dir="rtl">', text)
        site = self.app.st.cat.by_id[ISCHGL]
        self.assertIn('<h1>%s, אוסטריה</h1>' % (site.he or site.en), text)
        for part in ('15.12.2026', '17.12.2026', 'ימי גלישה', 'מבוגרים', 'ילדים', 'בינוני', 'Idalp', 'Pardorama',
                     'Palinkopf', 'Alpenhaus', 'כל ההר', 'עוד אין המלצה מגולשים', 'Sport Adler', '25 EUR',
                     'תקציב משוער', '1,020 EUR', '225 EUR', 'אין מחיר עדיין', 'סך הכול (חלקי)', '1,245 EUR',
                     'הערכה בלבד', 'דף לקריאה בלבד'):
            self.assertIn(part, text, part)
        self.assertEqual(text.count('<h2>יום '), 3)
        # nothing of the account, and nothing that runs or calls out
        for part in (aid, 'Moshe', tok, PID, '4be1c0de99aa', str(T0), '<script', '<img', '<a ', 'href=', 'src=',
                     'http', '<form', 'onclick'):
            self.assertNotIn(part, text, part)

    def test_everything_of_the_plan_is_escaped(self):
        _, tok = self.new()
        bad = '<script>alert(1)</script>"\'&'
        plan = {'site': bad, 'site_name': bad, 'country': bad, 'from': bad, 'to': bad, 'days': bad, 'adults': bad,
                'children': bad, 'level': bad, 'cards': [{'date': bad, 'morning': bad, 'lunch': bad, 'afternoon': bad}],
                'gear': {'shop': bad, 'price': bad},
                'budget': {'pass': bad, 'rent': bad, 'food': bad, 'total': bad, 'partial': bad, 'currency': bad}}
        self.put(tok, 'x', plan)
        s, text, _ = self.page(self.share(tok, 'x'))
        self.assertEqual(s, 200)
        self.assertNotIn('<script', text)
        self.assertNotIn('alert(1)</', text)
        self.assertIn('&lt;script&gt;alert(1)&lt;/script&gt;&quot;&#x27;&amp;', text)

    def test_a_plan_of_any_shape_makes_a_page(self):
        _, tok = self.new()
        shapes = ({}, {'site': 7, 'cards': 'x', 'gear': [], 'budget': 3}, {'cards': [1, None, [], {}], 'budget': {'total': -1}},
                  {'from': '2026-02-30', 'to': '2026-13-01', 'days': 10 ** 30, 'adults': True, 'level': ['x']},
                  {'site_name': 'a' * 5000, 'cards': [{'morning': 'b' * 200}] * 100},
                  {'site_name': 'אתר\u202e\u2066\x00\x1b[0m\nשורה', 'budget': {'total': 5, 'currency': '\u20aa'}})
        for i, plan in enumerate(shapes):
            self.put(tok, 's%d' % i, plan)
            s, text, _ = self.page(self.share(tok, 's%d' % i))
            self.assertEqual(s, 200, plan)
            self.assertIn('</html>', text)
            self.assertLess(len(text), 20_000)
            self.assertLessEqual(text.count('<h2>יום '), pl.PAGE_DAYS_MAX)
            self.assertNotIn('a' * (pl.TEXT_MAX + 1), text)
        self.assertNotIn('30.02', text)
        for c in '\u202e\u2066\x00\x1b':
            self.assertNotIn(c, text)
        self.assertIn('<h1>אתר [0m שורה</h1>', text)          # controls become a space, direction marks go
        self.assertIn('5 \u20aa', text)

    def test_the_page_shows_the_plan_as_saved_last(self):
        _, tok = self.new()
        self.put(tok)
        link = self.share(tok)
        self.put(tok, PID, dict(PLAN, adults=7, gear={'shop': 'Intersport Bründl', 'price': 31}))
        text = self.page(link)[1]
        self.assertIn('Intersport Bründl', text)
        self.assertNotIn('Sport Adler', text)
        self.assertEqual(self.share(tok), link)

    def test_the_page_is_removed_when_sharing_stops(self):
        _, tok = self.new()
        self.put(tok)
        link = self.share(tok)
        self.assertEqual(self.call('DELETE', '/v1/me/plans/%s/share' % PID, token=tok), (200, {'ok': True}))
        s, text, r = self.page(link)
        self.assertEqual(s, 404)
        self.assertIn('<h1>הדף הוסר</h1>', text)
        self.assertIn('noindex', r.getheader('X-Robots-Tag'))
        self.assertNotIn('Idalp', text)
        self.assertEqual(self.call('GET', '/v1/me/plans/' + PID, token=tok)[1]['share'], None)     # the plan stays
        new = self.share(tok)                                               # sharing again is a new address
        self.assertNotEqual(new, link)
        self.assertEqual(self.page(link)[0], 404)
        self.assertEqual(self.page(new)[0], 200)

    def test_an_unknown_link_and_a_bad_one(self):
        self.assertEqual(self.page('A' * 22)[0], 404)
        self.assertIn('הדף הוסר', self.page('A' * 22)[1])
        self.assertEqual(self.call('GET', '/p/short')[0], 404)
        self.assertEqual(self.call('GET', '/p/' + 'A' * 23)[0], 404)
        self.assertEqual(self.call('POST', '/p/' + 'A' * 22, {})[0], 404)

    def test_the_link_dies_with_the_plan(self):
        aid, tok = self.new()
        self.put(tok)
        link = self.share(tok)
        self.call('DELETE', '/v1/me/plans/' + PID, token=tok)
        self.assertEqual(self.page(link)[0], 404)
        self.assertEqual(self.rows(aid), (0, 0, 0))
        self.put(tok)                                                       # the same key saved again: no old link
        self.assertEqual(self.page(link)[0], 404)
        self.assertIsNone(self.call('GET', '/v1/me/plans/' + PID, token=tok)[1]['share'])

    def test_the_link_ends_after_12_months(self):
        aid, tok = self.new()
        self.put(tok)
        link = self.share(tok)
        end = store_mod.months_back(T0, -12)
        self.clock.t = end - 1
        self.assertEqual(self.page(link)[0], 200)
        self.clock.t = end
        self.assertEqual(self.page(link)[0], 404)
        self.call('GET', '/v1/me', token=tok)
        self.assertIsNone(self.call('GET', '/v1/me/plans/' + PID, token=tok)[1]['share'])
        self.assertEqual(self.call('GET', '/v1/me/stored', token=tok)[1]['plan_links'], 0)
        self.assertEqual(self.rows(aid)[2], 1)
        self.app.plans.sweep()                                              # the minute sweep drops the row
        self.assertEqual(self.rows(aid)[2], 0)
        new = self.share(tok)                                               # shared again: a new address, 12 months more
        self.assertNotEqual(new, link)
        self.assertEqual(self.page(new)[0], 200)

    def test_the_link_is_not_written_to_the_log(self):
        _, tok = self.new()
        self.put(tok)
        link = self.share(tok)
        lines, keep = [], self.app.log
        self.app.log = lines.append
        try:
            self.assertEqual(self.page(link)[0], 200)
            self.call('DELETE', '/v1/me/plans/%s/share' % PID, token=tok)
            self.assertEqual(self.page(link)[0], 404)
        finally:
            self.app.log = keep
        self.assertEqual(len(lines), 3)
        self.assertTrue(lines[0].endswith(' anon /p') and lines[2].endswith(' anon /p'), lines)
        self.assertFalse(any(link in line for line in lines))

    def test_the_link_is_not_logged_by_a_call_that_does_not_reach_the_page(self):
        _, tok = self.new()
        self.put(tok)
        link = self.share(tok)
        path = '/p/' + link
        lines, keep = [], self.app.log
        self.app.log = lines.append
        try:
            self.assertEqual(self.call('HEAD', path)[0], 200)                       # a link previewer
            for tail in ('.', ')', '/x', 'A', '%29'):                               # pasted with a character after it
                s, b, r = self.call('GET', path + tail, raw=True)
                self.assertEqual(s, 404, tail)
                self.assertIn('הדף הוסר', b.decode('utf-8'))
            self.assertEqual(self.call('GET', path + '?a=1')[0], 200)
            self.assertEqual(self.call('GET', '/P/' + link)[0], 404)
            self.assertEqual(self.call('GET', '/%70/' + link)[0], 404)
            for method in ('POST', 'PUT', 'DELETE'):
                self.assertEqual(self.call(method, path, {})[0], 404, method)
            for method in ('OPTIONS', 'PATCH'):                                     # http.server's own 501
                self.assertEqual(self.call(method, path)[0], 501, method)
            self.assertEqual(self.head(path, {'Content-Length': '2000000'}), 413)   # refused before the page
            self.assertEqual(self.head(path, {'Content-Length': 'many'}), 500)
            self.assertEqual(self.call('GET', path, token=tok)[0], 200)
        finally:
            self.app.log = keep
        self.assertGreaterEqual(len(lines), 17)
        self.assertEqual([line for line in lines if link in line], [])
        calls = [line for line in lines if ' server: ' not in line]                 # without http.server's own notes
        self.assertEqual([line for line in calls if not line.endswith((' anon /p', ' /p 404', ' /p 501', ' error GET /p: ValueError'))], [])
        self.assertTrue(lines[0].endswith(' anon /p'), lines[0])

    def head(self, path, headers):
        """A GET whose headers are sent as they are (a length that is not the body's); the status."""
        import socket
        c = socket.create_connection(('127.0.0.1', self.port), timeout=10)
        try:
            c.sendall(('GET %s HTTP/1.1\r\nHost: x\r\nConnection: close\r\n%s\r\n' % (
                path, ''.join('%s: %s\r\n' % kv for kv in headers.items()))).encode('ascii'))
            return int(c.makefile('rb').readline().split()[1])
        finally:
            c.close()

    def test_the_head_of_a_page_is_the_page_without_its_body(self):
        _, tok = self.new()
        self.put(tok)
        link = self.share(tok)
        s, b, r = self.call('HEAD', '/p/' + link, raw=True)
        self.assertEqual((s, b), (200, b''))
        self.assertEqual(r.getheader('Content-Type'), 'text/html; charset=utf-8')
        self.assertEqual(int(r.getheader('Content-Length')), len(self.call('GET', '/p/' + link, raw=True)[1]))
        self.assertEqual(r.getheader('X-Robots-Tag'), 'noindex, nofollow, noarchive')
        self.assertEqual(self.call('HEAD', '/p/' + 'A' * 22)[0], 404)
        # HEAD is for the page only: the app's calls never use it, and some of them stream
        s, b, r = self.call('HEAD', '/v1/me', token=tok, raw=True)
        self.assertEqual((s, b, r.getheader('Allow')), (405, b'', 'GET, POST, PUT, DELETE'))
        self.assertEqual(self.call('HEAD', '/v1/health')[0], 405)

    def test_what_the_log_has_of_a_path(self):
        from skiin.web import log_path
        for raw in ('/p/abc', '/p', '/p/', '/p/abc?x=1', '//p/abc', '/P/abc', '/%70/abc', '/p/abc/def',
                    'http://host/p/abc', '/p/abc#f'):
            self.assertEqual(log_path(raw), '/p', raw)
        for raw, path in (('/v1/me?x=/p/abc', '/v1/me'), ('/pp/abc', '/pp/abc'), ('/v1/p/abc', '/v1/p/abc'),
                          ('', '-'), (None, '-'), ('/', '/'), ('/v1/sites/x/items', '/v1/sites/x/items')):
            self.assertEqual(log_path(raw), path, raw)


class WithTheAccount(PlansBase):
    def fill(self, name='Dana'):
        aid, tok = self.new(name)
        self.assertEqual(self.call('PUT', '/v1/me/terms', {'version': '1', 't': T0 - DAY}, tok)[0], 200)
        self.put(tok)
        self.put(tok, 'second', {'n': 2})
        return aid, tok, self.share(tok)

    def test_deleting_the_account_deletes_all_of_it(self):
        aid, tok, link = self.fill()
        other, tok_o, link_o = self.fill('Other')
        self.assertEqual(self.rows(aid), (1, 2, 1))
        self.assertEqual(self.call('DELETE', '/v1/me', token=tok)[0], 200)
        self.assertEqual(self.rows(aid), (0, 0, 0))
        self.assertEqual(self.page(link)[0], 404)
        self.assertEqual(self.call('GET', '/v1/me/plans', token=tok)[0], 401)
        self.assertEqual(self.rows(other), (1, 2, 1))                       # nobody else's
        self.assertEqual(self.page(link_o)[0], 200)

    def test_nothing_is_kept_for_an_account_that_is_gone(self):
        aid, tok, _ = self.fill()
        self.app.delete_account(aid)
        p = self.app.plans
        for call in (lambda: p.put(aid, 'late', b'{}'), lambda: p.accept(aid, '2'), lambda: p.share(aid, PID)):
            with self.assertRaises(store_mod.Err) as c:
                call()
            self.assertEqual((c.exception.status, c.exception.code), (401, 'no_account'))
        self.assertEqual(self.rows(aid), (0, 0, 0))

    def test_the_dormant_pass_deletes_them_and_they_do_not_keep_the_account(self):
        aid, tok, link = self.fill()
        try:
            self.clock.t = store_mod.months_back(T0, -24) - DAY
            self.app.daily_day = None
            self.app.daily()
            self.assertIsNotNone(self.app.st.one('SELECT 1 FROM accounts WHERE id=?', aid))
            self.assertEqual(self.page(link)[0], 404)                       # the link ended after 12 months by itself
            self.app.plans.sweep()
            self.assertEqual(self.rows(aid), (1, 2, 0))
            self.clock.t = store_mod.months_back(T0, -24) + DAY
            self.app.daily_day = None
            self.app.daily()
            self.assertIsNone(self.app.st.one('SELECT 1 FROM accounts WHERE id=?', aid))
            self.assertEqual(self.rows(aid), (0, 0, 0))
        finally:
            self.clock.t = T0
            self.app.daily_day = None

    def test_a_move_to_another_phone_takes_them_along(self):
        aid, tok, link = self.fill()
        code = self.call('POST', '/v1/move/code', {}, tok)[1]['code']
        s, b = self.call('POST', '/v1/move/claim', {'code': code, 'secret': 'x' * 32}, headers=self.ip)
        self.assertEqual((s, b['account']), (200, aid))
        new = b['token']
        self.assertEqual(self.call('GET', '/v1/me/plans', token=tok)[0], 401)          # the old phone is out
        self.assertEqual(self.call('GET', '/v1/me/terms', token=tok)[0], 401)
        self.assertEqual(self.put(tok, 'from-old')[0], 401)
        t = self.call('GET', '/v1/me/terms', token=new)[1]
        self.assertEqual((t['version'], t['t']), ('1', T0 - DAY))
        got = self.call('GET', '/v1/me/plans', token=new)[1]['plans']
        self.assertEqual(sorted(p['id'] for p in got), sorted([PID, 'second']))
        self.assertEqual(self.call('GET', '/v1/me/plans/' + PID, token=new)[1], {'id': PID, 't': T0, 'plan': PLAN, 'share': link})
        self.assertEqual(self.page(link)[0], 200)                           # the shared page stays where it was
        st = self.call('GET', '/v1/me/stored', token=new)[1]
        self.assertEqual((st['terms'], st['plans'], st['plan_links']), (1, 2, 1))
        self.assertEqual(self.call('DELETE', '/v1/me/plans/%s/share' % PID, token=new)[0], 200)   # and is the new phone's
        self.assertEqual(self.page(link)[0], 404)


class PageText(unittest.TestCase):
    def test_the_catalogue_name_wins_and_is_escaped(self):
        text = pl.plan_page({'site_name': 'from the phone'}, 'A & B')
        self.assertIn('<h1>A &amp; B</h1>', text)
        self.assertIn('<title>תוכנית טיול: A &amp; B</title>', text)
        self.assertNotIn('from the phone', text)

    def test_the_name_of_the_phone_when_the_site_is_unknown(self):
        self.assertIn('<h1>Zermatt, שווייץ</h1>', pl.plan_page({'site_name': 'Zermatt', 'country': 'שווייץ'}))
        self.assertIn('<h1>תוכנית טיול</h1>', pl.plan_page({}))

    def test_a_whole_total_is_not_partial(self):
        text = pl.plan_page({'budget': {'pass': 1, 'rent': 2, 'food': 3, 'total': 6, 'partial': False}})
        self.assertIn('<dt class="total">סך הכול</dt>', text)
        self.assertNotIn('חלקי', text)
        self.assertNotIn('אין מחיר עדיין', text)

    def test_no_budget_no_budget_card(self):
        self.assertNotIn('תקציב משוער', pl.plan_page({'days': 2}))
        self.assertNotIn('סך הכול', pl.plan_page({'budget': {'pass': 5}}))       # no total sent: none is made up

    def test_the_levels_are_those_of_the_app(self):
        self.assertEqual(sorted(pl.LEVELS), ['advanced', 'beginner', 'intermediate'])

    def test_the_gone_page(self):
        text = pl.gone_page()
        self.assertIn('הדף הוסר', text)
        self.assertIn('dir="rtl"', text)


if __name__ == '__main__':
    unittest.main()
