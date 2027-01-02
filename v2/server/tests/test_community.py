"""What skiers add to a site (spec 07, "הוספת מידע"; spec 12, "אישור תוכן"): sent by an account, pending until the
admin decides, public once approved, private while pending. Synthetic data only.

    python -I -X utf8 -m unittest discover -s v2/server/tests -v
"""
import unittest

import test_server as ts
from skiin import admin as admin_mod
from skiin import community as cm

ISCHGL = ts.ISCHGL


class Community(ts.Base):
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

    def food(self, token, name='Pardorama', dlat=0.0, **kw):
        b = {'kind': 'food', 'name': name, 'rating': 4, 'lat': self.lat + dlat, 'lon': self.lon}
        b.update(kw)
        return self.call('POST', '/v1/sites/%s/items' % ISCHGL, b, token)

    def public(self):
        s, b = self.call('GET', '/v1/sites/%s/items' % ISCHGL)
        self.assertEqual(s, 200)
        return b

    def approve(self, iid):
        s, b = self.adm('POST', '/admin/api/content/%s/approve' % iid, {})
        self.assertEqual(s, 200, b)

    # ----

    def test_1_pending_is_mine_only_then_public(self):
        aid, tok = self.new('Dana')
        _, other = self.new('Avi')
        s, b = self.food(tok, price=25, detail='Kaiserschmarrn')
        self.assertEqual(s, 200, b)
        self.assertEqual((b['status'], b['points']), ('review', cm.POINTS))
        iid = b['item']
        self.assertNotIn(iid, [x['id'] for x in self.public()['items']])       # nobody sees it yet
        s, mine = self.call('GET', '/v1/me/items?site=' + ISCHGL, token=tok)
        self.assertEqual([(x['id'], x['status'], x['points']) for x in mine['items']], [(iid, 'review', 0)])
        s, theirs = self.call('GET', '/v1/me/items?site=' + ISCHGL, token=other)
        self.assertEqual(theirs['items'], [])
        # the admin sees it without the name or the account of the sender
        s, lst = self.adm('GET', '/admin/api/content?tab=review')
        self.assertEqual(s, 200)
        row = next(x for x in lst['items'] if x['id'] == iid)
        self.assertNotIn('Dana', str(row))
        self.assertNotIn(aid, str(lst))
        self.approve(iid)
        pub = self.public()
        x = next(x for x in pub['items'] if x['id'] == iid)
        self.assertEqual((x['by'], x['price'], x['rating'], x['kind']), ('Dana', 25, 4, 'food'))
        self.assertEqual(pub['currency'], 'EUR')
        self.assertNotIn('t', x)                                                # no exact time leaves the server
        self.assertEqual(self.app.st.one("SELECT points, status FROM partner_points WHERE account=? AND item=?",
                                         aid, 'c:' + iid), (cm.POINTS, 'todo'))
        s, mine = self.call('GET', '/v1/me/items', token=tok)
        self.assertEqual(mine['items'][0]['points'], cm.POINTS)

    def test_2_checks(self):
        _, tok = self.new('Noa')
        far = 0.5                                                                # ~55 km north: outside the area
        for body, code in ((dict(name='P'), 'bad_name'), (dict(name='1234'), 'bad_name'), (dict(rating=0), 'bad_rating'),
                           (dict(rating=None), 'bad_rating'), (dict(price=0), 'bad_price'), (dict(price=1000), 'bad_price'),
                           (dict(price='25'), 'bad_price'), (dict(lat=None), 'need_point'), (dict(dlat=far), 'outside_site'),
                           (dict(detail='x' * 501), 'bad_order')):
            s, b = self.food(tok, **body)
            self.assertEqual((s, b['error']), (400, code), body)
        base = {'lat': self.lat, 'lon': self.lon}
        for body, code in (({'kind': 'tip', 'name': 'ab', 'detail': 'long enough text'}, 'bad_title'),
                           ({'kind': 'tip', 'name': 'Go early', 'detail': 'short'}, 'bad_detail'),
                           ({'kind': 'parking', 'name': 'Park', 'detail': ''}, 'bad_detail'),
                           ({'kind': 'rent', 'name': 'Shop'}, 'need_point'),
                           ({'kind': 'video', 'name': 'x'}, 'bad_kind')):
            s, b = self.call('POST', '/v1/sites/%s/items' % ISCHGL, dict(base if body['kind'] != 'rent' else {}, **body), tok)
            self.assertEqual((s, b['error']), (400, code), body)
        # a tip needs no point; a rental shop's detail is optional; a price of 25 is taken
        s, b = self.call('POST', '/v1/sites/%s/items' % ISCHGL, {'kind': 'tip', 'name': 'Go early', 'detail':
                         'The first gondola has no queue before 8:30.'}, tok)
        self.assertEqual(s, 200, b)
        s, b = self.call('POST', '/v1/sites/%s/items' % ISCHGL, dict(base, kind='rent', name='Cheap skis', price=25), tok)
        self.assertEqual(s, 200, b)
        s, b = self.call('POST', '/v1/sites/ffffffffffff/items', dict(base, kind='rent', name='x shop'), tok)
        self.assertEqual(s, 404)
        s, b = self.call('POST', '/v1/sites/%s/items' % ISCHGL, dict(base, kind='tip', name='abc'))
        self.assertEqual(s, 401)                                                  # an account is needed

    def test_3_no_display_name(self):
        s, b = self.call('POST', '/v1/account', {'lang': 'he'})
        s, r = self.call('POST', '/v1/sites/%s/items' % ISCHGL, {'kind': 'tip', 'name': 'abc', 'detail': '1234567890'},
                         b['token'])
        self.assertEqual((s, r['error']), (409, 'no_name'))

    def test_4_duplicate_and_update(self):
        _, tok = self.new('Lior')
        s, b = self.food(tok, name='Pardorama Hut')
        self.approve(b['item'])
        first = b['item']
        # spec 07's test: "pardo-rama" 100 m away is the same; 200 m away is not
        near, away = 100 / 111_200.0, 200 / 111_200.0
        s, c = self.call('POST', '/v1/sites/%s/items/check' % ISCHGL,
                         {'kind': 'food', 'name': 'pardo-rama  HUT', 'lat': self.lat + near, 'lon': self.lon}, tok)
        self.assertEqual(c['dup'], {'id': first, 'name': 'Pardorama Hut'})
        s, c = self.call('POST', '/v1/sites/%s/items/check' % ISCHGL,
                         {'kind': 'food', 'name': 'pardo-rama hut', 'lat': self.lat + away, 'lon': self.lon}, tok)
        self.assertIsNone(c['dup'])
        # sent anyway (from the queue): stored, and the admin is told
        s, b = self.food(tok, name='pardorama hut', dlat=near)
        s, lst = self.adm('GET', '/admin/api/content?tab=review')
        self.assertEqual(next(x for x in lst['items'] if x['id'] == b['item'])['dup_of']['id'], first)
        # "לעדכן אותו במקום להוסיף": an update takes the old one's place once approved
        s, u = self.food(tok, name='Pardorama Hut', rating=5, updates=first)
        self.assertEqual(s, 200, u)
        self.approve(u['item'])
        ids = [x['id'] for x in self.public()['items']]
        self.assertIn(u['item'], ids)
        self.assertNotIn(first, ids)
        s, b = self.food(tok, updates='0123456789abcdef')
        self.assertEqual((s, b['error']), (404, 'no_item'))

    def test_5_order_reject_remove(self):
        _, tok = self.new('Yael')
        ids = []
        for name, rating in (('Alpha Hut', 3), ('Bravo Hut', 5), ('Charlie Hut', 5)):
            s, b = self.food(tok, name=name, rating=rating, dlat=0.01 * len(ids))
            self.approve(b['item'])
            ids.append(b['item'])
            self.clock.t += 60_000
        foods = [x['name'] for x in self.public()['items'] if x['kind'] == 'food' and x['id'] in ids]
        self.assertEqual(foods, ['Charlie Hut', 'Bravo Hut', 'Alpha Hut'])      # rating first, then the newer
        s, b = self.call('POST', '/v1/sites/%s/items' % ISCHGL, {'kind': 'tip', 'name': 'Rude', 'detail': 'something rude'},
                         tok)
        s, r = self.adm('POST', '/admin/api/content/%s/reject' % b['item'], {})
        self.assertEqual((s, r['error']), (400, 'need_reason'))
        s, r = self.adm('POST', '/admin/api/content/%s/reject' % b['item'], {'reason': 'offensive'})
        self.assertEqual(s, 200)
        self.assertNotIn(b['item'], [x['id'] for x in self.public()['items']])
        s, r = self.adm('POST', '/admin/api/content/%s/approve' % b['item'], {})
        self.assertEqual((s, r['error']), (409, 'decided'))
        s, r = self.adm('POST', '/admin/api/content/%s/remove' % ids[0], {})
        self.assertEqual(s, 200)
        self.assertNotIn(ids[0], [x['id'] for x in self.public()['items']])
        s, lst = self.adm('GET', '/admin/api/content?tab=rejected')
        self.assertTrue({b['item'], ids[0]} <= {x['id'] for x in lst['items']})
        s, page = self.adm('GET', '/admin/content')
        self.assertIn('תוכן מגולשים', page.decode('utf-8'))
        s, r = self.call('GET', '/admin/api/content')
        self.assertEqual(s, 401)

    def test_5b_my_items_carry_the_reason_and_the_points(self):
        """Spec 08, "התרומות שלי": the state of each item, the points, and the rejection reason for the sender."""
        _, tok = self.new('Noa')
        _, other = self.new('Ido')
        tip = {'kind': 'tip', 'detail': 'A tip that is long enough'}
        ids = []
        for name in ('Wrong tip', 'Other tip', 'Good tip', 'Waiting tip'):
            s, b = self.call('POST', '/v1/sites/%s/items' % ISCHGL, dict(tip, name=name), tok)
            self.assertEqual(s, 200, b)
            ids.append(b['item'])
            self.clock.t += 60_000
        s, r = self.adm('POST', '/admin/api/content/%s/reject' % ids[0], {'reason': 'wrong', 'text': 'the lift  moved'})
        self.assertEqual(s, 200, r)
        s, r = self.adm('POST', '/admin/api/content/%s/reject' % ids[1], {'reason': 'other', 'text': 'not about skiing'})
        self.assertEqual(s, 200, r)
        self.approve(ids[2])
        s, mine = self.call('GET', '/v1/me/items', token=tok)
        self.assertEqual(s, 200)
        by = {x['id']: x for x in mine['items']}
        self.assertEqual([x['id'] for x in mine['items']], ids[::-1])           # the newest first
        # rejected: the admin's reason in words, no points
        self.assertEqual((by[ids[0]]['status'], by[ids[0]]['reason'], by[ids[0]]['points'], by[ids[0]]['expect']),
                         ('rejected', 'מידע שגוי: the lift moved', 0, 0))
        self.assertEqual(by[ids[1]]['reason'], 'not about skiing')               # "אחר": the written words alone
        # approved: its points, and they are the whole total; in review: only what is expected
        self.assertEqual((by[ids[2]]['status'], by[ids[2]]['points'], by[ids[2]]['reason']), ('approved', cm.POINTS, None))
        self.assertEqual((by[ids[3]]['status'], by[ids[3]]['points'], by[ids[3]]['expect'], by[ids[3]]['reason']),
                         ('review', 0, cm.POINTS, None))
        self.assertEqual(sum(x['points'] for x in mine['items']), cm.POINTS)
        # nobody else reads them, and the public page gives no reason and no rejected item
        s, theirs = self.call('GET', '/v1/me/items', token=other)
        self.assertEqual(theirs['items'], [])
        pub = self.public()['items']
        self.assertNotIn(ids[0], [x['id'] for x in pub])
        self.assertFalse(any('reason' in x for x in pub))
        # a reason chosen without words is the reason's own words
        s, b = self.call('POST', '/v1/sites/%s/items' % ISCHGL, dict(tip, name='An advert'), tok)
        s, r = self.adm('POST', '/admin/api/content/%s/reject' % b['item'], {'reason': 'ad'})
        s, mine = self.call('GET', '/v1/me/items?site=' + ISCHGL, token=tok)
        self.assertEqual(mine['items'][0]['reason'], 'פרסומת')
        self.assertEqual(cm.reason_he(None), None)
        self.assertEqual(cm.reason_he('gone_key:words'), 'gone_key:words')

    def test_6_daily_limit_resend_withdraw(self):
        _, tok = self.new('Omer')
        body = {'kind': 'tip', 'name': 'Same tip', 'detail': 'A tip that is long enough', 'cid': 'q1'}
        s, a = self.call('POST', '/v1/sites/%s/items' % ISCHGL, body, tok)
        s, b = self.call('POST', '/v1/sites/%s/items' % ISCHGL, body, tok)        # the queue sent it twice
        self.assertEqual(a['item'], b['item'])
        for k in range(cm.ITEMS_PER_DAY - 1):
            s, r = self.call('POST', '/v1/sites/%s/items' % ISCHGL, dict(body, cid='n%d' % k), tok)
            self.assertEqual(s, 200, r)
        s, r = self.call('POST', '/v1/sites/%s/items' % ISCHGL, dict(body, cid='over'), tok)
        self.assertEqual((s, r['error'], r['he']), (429, 'items_full', cm.HE_FULL))
        s, r = self.call('DELETE', '/v1/me/items/' + a['item'], token=tok)
        self.assertEqual(s, 200)
        s, r = self.call('DELETE', '/v1/me/items/' + a['item'], token=tok)
        self.assertEqual(s, 404)
        # withdrawing does not give the day's place back, and nothing of the item is kept
        s, r = self.call('POST', '/v1/sites/%s/items' % ISCHGL, dict(body, cid='again'), tok)
        self.assertEqual((s, r['error']), (429, 'items_full'))
        self.assertEqual(self.app.st.one('SELECT name, detail FROM community_items WHERE id=?', a['item']), ('', ''))
        s, mine = self.call('GET', '/v1/me/items', token=tok)
        self.assertNotIn(a['item'], [x['id'] for x in mine['items']])

    def test_7_map_fix_counts_as_a_proposal(self):
        aid, tok = self.new('Gal')
        day = self.app.st.cat.by_id[ISCHGL].local_day(self.clock.t)[0]
        for _ in range(20):
            self.app.tok.count_submit(aid, day)
        s, r = self.call('POST', '/v1/sites/%s/items' % ISCHGL, {'kind': 'fix', 'name': 'Lift moved', 'detail':
                         'The bottom station is 50 m further east.', 'lat': self.lat, 'lon': self.lon}, tok)
        self.assertEqual((s, r['error']), (429, 'proposals_full'))
        fix = {'kind': 'fix', 'name': 'Lift moved', 'detail': 'The bottom station is 50 m east.', 'lat': self.lat,
               'lon': self.lon}
        _, tok2 = self.new('Tal')
        s, r = self.call('POST', '/v1/sites/%s/items' % ISCHGL, fix, tok2)
        self.assertEqual(s, 200, r)
        self.approve(r['item'])
        self.assertNotIn(r['item'], [x['id'] for x in self.public()['items']])  # a report, never on the page

    def test_8_account_deleted(self):
        aid, tok = self.new('Shira')
        s, a = self.food(tok, name='Kept Hut')
        self.approve(a['item'])
        s, p = self.food(tok, name='Pending Hut', dlat=0.01)
        self.assertEqual(self.call('DELETE', '/v1/me', token=tok)[0], 200)
        x = next(x for x in self.public()['items'] if x['id'] == a['item'])
        self.assertEqual(x['by'], cm.CREDIT_GONE)
        self.assertIsNone(self.app.st.one('SELECT 1 FROM community_items WHERE id=?', p['item']))
        self.assertIsNone(self.app.st.one('SELECT 1 FROM community_items WHERE account=?', aid))

    def test_9_pass_prices_and_logs(self):
        s, r = self.adm('POST', '/admin/api/prices/' + ISCHGL, {'adult': 72, 'child': 36, 'season': '2026/27'})
        self.assertEqual(s, 200, r)
        self.assertEqual(self.public()['pass'], {'adult': 72, 'child': 36, 'season': '2026/27', 'currency': 'EUR'})
        s, r = self.adm('POST', '/admin/api/prices/' + ISCHGL, {'adult': -1})
        self.assertEqual(s, 400)
        self.adm('POST', '/admin/api/prices/' + ISCHGL, {})
        self.assertIsNone(self.public()['pass'])
        # the public read is logged like an anonymous call: the hour and the path, no method or address
        lines = []
        self.app.log = lines.append
        try:
            self.public()
        finally:
            self.app.log = lambda s: None
        self.assertTrue(lines and all(' anon /v1/sites/' in x and '127.0.0.1' not in x for x in lines), lines)


if __name__ == '__main__':
    unittest.main()
