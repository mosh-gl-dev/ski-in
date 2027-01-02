"""The plan as the phone sends it (v2/core, app.skiin.core.planner.PlanWire) and the page the server makes of it.

The two bodies below are, character for character, what PlanWire builds in v2/core/src/test/.../PlanWireTest.kt
(theBodyHoldsEveryFieldThePageShows, whatNobodyKnowsIsLeftOutAndNoPositionIsSent): a change of a field's name on
either side breaks one of the two tests.

    cd v2/server && python -I -X utf8 -m unittest discover -s tests -p test_plan_wire.py
"""
import json
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, os.path.dirname(HERE))

from skiin import plans as pl  # noqa: E402

FULL = ('{"v":1,"site":"3e67d6a45d39","from":"2026-12-15","to":"2026-12-16","days":2,"adults":2,"children":1,'
        '"level":"beginner","saved":1798275600000,"rev":"rev7","site_name":"Testberg","country":"Austria",'
        '"cards":[{"date":"2026-12-15","lunch":"Hut \\"A\\""},{"date":"2026-12-16","lunch":"Hut \\"A\\""}],'
        '"gear":{"shop":"Ski Shop","price":25},'
        '"budget":{"pass":300,"rent":150,"food":120,"total":570,"partial":false,"currency":"EUR"}}')

EMPTY = ('{"v":1,"site":"3e67d6a45d39","from":"2026-12-15","to":"2026-12-16","days":2,"adults":2,"children":1,'
         '"level":"beginner","saved":5,"cards":[{"date":"2026-12-15"},{"date":"2026-12-16"}],'
         '"budget":{"partial":false}}')


class PlanWire(unittest.TestCase):
    def test_the_server_keeps_the_phones_body(self):
        for body in (FULL, EMPTY):
            kept = pl.parse_plan(body.encode('utf-8'))
            self.assertEqual(json.loads(kept), json.loads(body))
            self.assertLess(len(body.encode('utf-8')), pl.PLAN_MAX_BYTES)

    def test_the_page_shows_every_field_the_phone_sends(self):
        page = pl.plan_page(json.loads(FULL))
        for text in ('<h1>Testberg, Austria</h1>', '15.12.2026', '16.12.2026', 'ימי גלישה', 'מתחיל',
                     'Hut &quot;A&quot;', 'כל ההר', 'Ski Shop', '25 EUR', '300 EUR', '150 EUR', '120 EUR', '570 EUR'):
            self.assertIn(text, page)
        self.assertEqual(page.count('<h2>יום '), 2)
        self.assertNotIn('(חלקי)', page)
        self.assertNotIn('אין מחיר עדיין', page)
        # what is for the phone only is not on the page
        self.assertNotIn('rev7', page)
        self.assertNotIn('1798275600000', page)
        # the site's name comes from the server's catalogue when it knows the id
        self.assertIn('<h1>שם האתר, Austria</h1>', pl.plan_page(json.loads(FULL), 'שם האתר'))

    def test_a_plan_without_prices_says_so(self):
        page = pl.plan_page(json.loads(EMPTY))
        self.assertEqual(page.count('אין מחיר עדיין'), 3)
        self.assertEqual(page.count('עוד אין המלצה מגולשים'), 2)
        self.assertNotIn('<h2>ציוד</h2>', page)
        self.assertNotIn('סך הכול', page)


if __name__ == '__main__':
    unittest.main()
