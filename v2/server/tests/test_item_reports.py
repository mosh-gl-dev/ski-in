"""A wrong item of a site's page is reported (spec 07, open question: "דרך לדווח על פריט שגוי או לא מעודכן"):
`POST /v1/sites/<site>/items/<item>/report`. One report per account per item, a daily number per account, only an
item that is on the page, and the admin sees how many reported it and why, without any account.

    python -I -X utf8 -m unittest discover -s v2/server/tests -p test_item_reports.py
"""
import unittest

import test_server as ts
from skiin import admin as admin_mod
from skiin import community as cm

ISCHGL = ts.ISCHGL


class ItemReports(ts.Base):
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

    def tip(self, token, name='Go early', approve=True):
        s, b = self.call('POST', '/v1/sites/%s/items' % ISCHGL,
                         {'kind': 'tip', 'name': name, 'detail': 'The gondola line is short before nine'}, token)
        self.assertEqual(s, 200, b)
        if approve:
            self.assertEqual(self.adm('POST', '/admin/api/content/%s/approve' % b['item'], {})[0], 200)
        return b['item']

    def report(self, token, item, reason='wrong', site=ISCHGL, body=None):
        return self.call('POST', '/v1/sites/%s/items/%s/report' % (site, item),
                         {'reason': reason} if body is None else body, token)

    def rows(self, item):
        return self.app.st.q('SELECT account, reason FROM community_reports WHERE item=? ORDER BY reason', item)

    def listed(self, item, tab='approved'):
        s, lst = self.adm('GET', '/admin/api/content?tab=%s' % tab)
        self.assertEqual(s, 200)
        return lst, [x for x in lst['items'] if x['id'] == item]

    # ----

    def test_1_one_report_per_account(self):
        _, owner = self.new('Dana')
        a1, t1 = self.new('Avi')
        a2, t2 = self.new('Noa')
        item = self.tip(owner)
        self.assertEqual(self.report(t1, item, 'old'), (200, {'ok': True}))
        self.assertEqual(self.rows(item), [(a1, 'old')])
        # again, also with another reason: nothing changes
        self.assertEqual(self.report(t1, item, 'old'), (200, {'ok': True, 'again': True}))
        self.assertEqual(self.report(t1, item, 'closed'), (200, {'ok': True, 'again': True}))
        self.assertEqual(self.rows(item), [(a1, 'old')])
        self.assertEqual(self.report(t2, item, 'closed'), (200, {'ok': True}))
        self.assertEqual(self.rows(item), [(a2, 'closed'), (a1, 'old')])
        # the item stays on the page, and the page says nothing of the reports
        s, page = self.call('GET', '/v1/sites/%s/items' % ISCHGL)
        shown = [x for x in page['items'] if x['id'] == item]
        self.assertEqual(len(shown), 1)
        self.assertNotIn('report', str(page))
        # every reason the phone sends is taken (sitepage/SitePageModel.kt, ReportReason)
        self.assertEqual(sorted(cm.REPORT_REASONS), ['closed', 'offensive', 'old', 'wrong'])
        for reason in cm.REPORT_REASONS:
            _, t = self.new('R ' + reason)
            self.assertEqual(self.report(t, item, reason), (200, {'ok': True}))

    def test_2_refusals(self):
        _, owner = self.new('Gil')
        _, tok = self.new('Tal')
        item = self.tip(owner)
        for body in ({}, {'reason': ''}, {'reason': 'other'}, {'reason': 'WRONG'}, {'reason': 7}, {'reason': None},
                     {'reason': ['wrong']}, {'reason': 'wrong '}):
            s, b = self.report(tok, item, body=body)
            self.assertEqual((s, b['error']), (400, 'bad_reason'), body)
        s, b = self.call('POST', '/v1/sites/%s/items/%s/report' % (ISCHGL, item), {'reason': 'wrong'})
        self.assertEqual(s, 401)                                               # the account is needed
        self.assertEqual(self.report(tok, item, site='0' * 12)[1]['error'], 'no_site')
        self.assertEqual(self.report(tok, 'f' * 16)[1]['error'], 'no_item')
        # an item of another site is not an item of this one
        other = next(x for x in self.app.st.cat.by_id if x != ISCHGL)
        s, b = self.report(tok, item, site=other)
        self.assertEqual((s, b['error']), (404, 'no_item'))
        # an item that is not on the page: in review, rejected, taken back, removed
        waiting = self.tip(owner, 'Still in review', approve=False)
        self.assertEqual(self.report(tok, waiting)[1]['error'], 'no_item')
        self.assertEqual(self.report(owner, waiting)[1]['error'], 'no_item')
        self.assertEqual(self.adm('POST', '/admin/api/content/%s/reject' % waiting, {'reason': 'wrong'})[0], 200)
        self.assertEqual(self.report(tok, waiting)[1]['error'], 'no_item')
        # a map correction is never on a page
        s, fix = self.call('POST', '/v1/sites/%s/items' % ISCHGL,
                           {'kind': 'fix', 'name': 'A lift is missing', 'detail': 'The new chair is not on the map',
                            'lat': self.lat, 'lon': self.lon}, owner)
        self.assertEqual(s, 200, fix)
        self.assertEqual(self.adm('POST', '/admin/api/content/%s/approve' % fix['item'], {})[0], 200)
        self.assertEqual(self.report(tok, fix['item'])[1]['error'], 'no_item')
        self.assertEqual(self.app.st.q('SELECT * FROM community_reports WHERE account=?',
                                       self.app.st.account_of(tok)), [])
        # a path that is no item id is no route
        self.assertEqual(self.call('POST', '/v1/sites/%s/items/%s/report' % (ISCHGL, 'q:abc'),
                                   {'reason': 'wrong'}, tok)[0], 404)

    def test_3_daily_limit(self):
        _, owner = self.new('Lee')
        aid, tok = self.new('Ron')
        items = [self.tip(owner, 'Tip number %d' % k, approve=False) for k in range(cm.ITEMS_PER_DAY - 1)]
        _, owner2 = self.new('Lee 2')
        items += [self.tip(owner2, 'More %d' % k, approve=False) for k in range(3)]
        for i in items:
            self.assertEqual(self.adm('POST', '/admin/api/content/%s/approve' % i, {})[0], 200)
        self.assertGreater(len(items), cm.REPORTS_PER_DAY)
        for i in items[:cm.REPORTS_PER_DAY]:
            self.assertEqual(self.report(tok, i), (200, {'ok': True}))
        s, b = self.report(tok, items[cm.REPORTS_PER_DAY])
        self.assertEqual((s, b['error'], b['he']), (429, 'reports_full', cm.HE_REPORTS_FULL))
        # one already reported is still answered, and is not counted again
        self.assertEqual(self.report(tok, items[0]), (200, {'ok': True, 'again': True}))
        self.assertEqual(self.app.st.one('SELECT COUNT(*) FROM community_reports WHERE account=?', aid)[0],
                         cm.REPORTS_PER_DAY)
        # somebody else is not held by it
        _, t2 = self.new('Ziv')
        self.assertEqual(self.report(t2, items[cm.REPORTS_PER_DAY]), (200, {'ok': True}))
        # a day later there is room again
        self.clock.t += 86_400_000 + 1
        try:
            self.assertEqual(self.report(tok, items[cm.REPORTS_PER_DAY]), (200, {'ok': True}))
        finally:
            self.clock.t -= 86_400_000 + 1

    def test_4_admin_sees_the_count_and_the_reasons(self):
        aid, owner = self.new('Ora')
        quiet = self.tip(owner, 'Nobody reports this')
        item = self.tip(owner, 'Closed for years')
        accounts = []
        for k, reason in enumerate(('closed', 'closed', 'old')):
            a, t = self.new('Reporter %d' % k)
            accounts.append(a)
            self.assertEqual(self.report(t, item, reason), (200, {'ok': True}))
        lst, row = self.listed(item)
        self.assertEqual(row[0]['reports'], 3)
        self.assertEqual(row[0]['report_reasons'], [{'key': 'closed', 'he': 'המקום נסגר', 'n': 2},
                                                    {'key': 'old', 'he': 'לא מעודכן', 'n': 1}])
        self.assertEqual(row[0]['reports_he'], 'המקום נסגר (2), לא מעודכן (1)')
        self.assertEqual(self.listed(quiet)[1][0]['reports'], 0)
        self.assertEqual(self.listed(quiet)[1][0]['report_reasons'], [])
        # the reported ones come first, the most reported at the top
        ids = [x['id'] for x in lst['items']]
        self.assertLess(ids.index(item), ids.index(quiet))
        counts = [x['reports'] for x in lst['items']]
        self.assertEqual(counts, sorted(counts, reverse=True))
        self.assertGreaterEqual(lst['counts']['reported'], 1)
        # no account of a reporter, and none of the sender
        for a in accounts + [aid]:
            self.assertNotIn(a, str(lst))
        # the page draws both lines, each once
        s, html = self.adm('GET', '/admin/content')
        html = html.decode('utf-8')
        for js in (cm.ADMIN_REPORT_JS, cm.ADMIN_REPORT_ROW_JS, cm.ADMIN_PHOTO_JS):
            self.assertEqual(html.count(js), 1)
        self.assertIn(cm.ADMIN_REPORT_ROW_AT, admin_mod.CONTENT_HTML)
        self.assertEqual(cm.content_html(html), html)
        # the admin takes it off the page: the reports have done their work and go
        self.assertEqual(self.adm('POST', '/admin/api/content/%s/remove' % item, {})[0], 200)
        self.assertEqual(self.rows(item), [])
        _, t = self.new('Late')
        self.assertEqual(self.report(t, item)[1]['error'], 'no_item')

    def test_5_rows_go_with_the_account_and_with_the_item(self):
        owner_id, owner = self.new('Sender')
        a1, t1 = self.new('One')
        a2, t2 = self.new('Two')
        tip = self.tip(owner, 'A tip that stays')
        old = self.tip(owner, 'A tip to be replaced')
        for t in (t1, t2):
            self.assertEqual(self.report(t, tip), (200, {'ok': True}))
            self.assertEqual(self.report(t, old, 'old'), (200, {'ok': True}))
        # the reporter's account is deleted: its rows go, the others stay
        self.assertEqual(self.call('DELETE', '/v1/me', token=t1)[0], 200)
        self.assertEqual(self.rows(tip), [(a2, 'wrong')])
        self.assertIsNone(self.app.st.one('SELECT 1 FROM community_reports WHERE account=?', a1))
        # the sender's account is deleted: an approved tip stays on the page and keeps its reports
        s, food = self.call('POST', '/v1/sites/%s/items' % ISCHGL,
                            {'kind': 'food', 'name': 'Alpenhaus', 'detail': '', 'rating': 4, 'lat': self.lat,
                             'lon': self.lon}, owner)
        self.assertEqual(s, 200, food)
        self.assertEqual(self.adm('POST', '/admin/api/content/%s/approve' % food['item'], {})[0], 200)
        self.assertEqual(self.report(t2, food['item'], 'closed'), (200, {'ok': True}))
        # an approved update takes the place of the old item: the reports of the old one go
        s, upd = self.call('POST', '/v1/sites/%s/items' % ISCHGL,
                           {'kind': 'food', 'name': 'Alpenhaus', 'detail': 'Open again', 'rating': 5,
                            'lat': self.lat, 'lon': self.lon, 'updates': food['item']}, owner)
        self.assertEqual(s, 200, upd)
        self.assertEqual(self.adm('POST', '/admin/api/content/%s/approve' % upd['item'], {})[0], 200)
        self.assertEqual(self.rows(food['item']), [])
        self.assertEqual(self.rows(tip), [(a2, 'wrong')])
        self.assertEqual(self.call('DELETE', '/v1/me', token=owner)[0], 200)
        self.assertEqual(self.app.st.one('SELECT account, status FROM community_items WHERE id=?', tip),
                         (None, 'approved'))
        self.assertEqual(self.rows(tip), [(a2, 'wrong')])
        # a row whose item is gone altogether is cleaned by the minute sweep
        self.app.st.q('DELETE FROM community_items WHERE id=?', tip)
        self.app.st.sweep()
        self.assertEqual(self.rows(tip), [])
        self.assertEqual(self.rows(old), [(a2, 'old')])                        # an item still on its page keeps its own

    def test_6_a_photo_deleted_with_its_account_takes_its_reports(self):
        import base64
        import test_photos as tp
        _, owner = self.new('Photographer')
        a1, t1 = self.new('Viewer')
        s, b = self.call('POST', '/v1/sites/%s/items' % ISCHGL,
                         {'kind': 'photo', 'photo': base64.b64encode(tp.jpeg()).decode('ascii')}, owner)
        self.assertEqual(s, 200, b)
        self.assertEqual(self.adm('POST', '/admin/api/content/%s/approve' % b['item'], {})[0], 200)
        self.assertEqual(self.report(t1, b['item'], 'offensive'), (200, {'ok': True}))
        self.assertEqual(self.rows(b['item']), [(a1, 'offensive')])
        self.assertEqual(self.call('DELETE', '/v1/me', token=owner)[0], 200)
        self.assertEqual(self.rows(b['item']), [])


if __name__ == '__main__':
    unittest.main()
