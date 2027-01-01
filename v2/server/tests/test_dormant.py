"""An account nobody used for 24 months goes by itself, with all that "מחק הכול" deletes (spec 11 "החשבון שלי",
spec 12 the account row and "מחיקה"), and what is deleted does not stay readable in the database's files.

The clock is the tests' own; the daily pass is called directly (in the running server it is a step of the sweep).

    python -I -X utf8 -m unittest discover -s v2/server/tests -v
"""
import os
import sys
import tomllib
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

import test_server as ts  # noqa: E402
from skiin import store as store_mod  # noqa: E402

DAY = 86_400_000
BACKUP_COPY_MAX_DAYS = 30        # spec 10: "השלמת מחיקת חשבון בשרת: 30 ימים", copies of the server included


def ms(y, m, d, h=0):
    import datetime
    return int(datetime.datetime(y, m, d, h, tzinfo=datetime.timezone.utc).timestamp() * 1000)


class MonthsBack(unittest.TestCase):
    def test_by_the_calendar(self):
        f = store_mod.months_back
        self.assertEqual(f(ms(2028, 12, 26, 9), 24), ms(2026, 12, 26, 9))
        self.assertEqual(f(ms(2027, 1, 15), 1), ms(2026, 12, 15))          # over the year's end
        self.assertEqual(f(ms(2028, 2, 29), 24), ms(2026, 2, 28))          # no 29 February two years earlier
        self.assertEqual(f(ms(2027, 1, 31), 2), ms(2026, 11, 30))          # no 31 November
        self.assertEqual(f(ms(2027, 12, 31), 12), ms(2026, 12, 31))


class Dormant(ts.Base):
    def daily(self):
        self.app.daily_day = None                          # today's pass again
        self.app.daily()

    def exists(self, aid):
        return self.app.st.one('SELECT 1 FROM accounts WHERE id=?', aid) is not None

    def test_1_deleted_after_24_months_and_a_day(self):
        st = self.app.st
        t0 = self.clock.t
        plain, tok_plain = self.new('Plain')
        backup, tok_backup = self.new('Backup')
        grouped, tok_grouped = self.new('Grouped')
        points, _ = self.new('Points')
        used, tok_used = self.new('Used')
        h = {'X-Parts': '1', 'X-Version': 'v1', 'X-Site': ts.ISCHGL, 'X-Rec-Ms': '1000',
             'Content-Type': 'application/gzip'}
        self.assertEqual(self.call('PUT', '/v1/backup/2026-12-20/0', b'a day', tok_backup, h)[0], 200)
        self.assertEqual(self.call('POST', '/v1/groups', {'name': 'Family'}, tok_grouped)[0], 200)
        st.q("INSERT INTO partner_points VALUES(?,?,?,?,'todo',?)", points, 'item-1', ts.ISCHGL, 30, t0)
        # what the dormant account still has on the server: a proposal waiting, a day token counted
        st.q("INSERT INTO proposals VALUES('p-dormant',?,?,'say','[]',1,?,'review')", plain, ts.ISCHGL, t0)
        st.q("INSERT INTO token_issued VALUES(?,?,1)", plain, '2026-12-26')
        try:
            # a day before the 24 months: nobody goes
            self.clock.t = store_mod.months_back(t0, -24) - DAY
            self.daily()
            self.assertTrue(all(self.exists(a) for a in (plain, backup, grouped, points, used)))
            # this one opens the app now: it is active again
            self.assertEqual(self.call('GET', '/v1/me', token=tok_used)[0], 200)
            # spec 12's check: "בהזזת שעון של 24 חודשים ויום"
            self.clock.t = store_mod.months_back(t0, -24) + DAY
            self.daily()
            self.assertFalse(self.exists(plain))
            self.assertEqual(self.call('GET', '/v1/me', token=tok_plain)[0], 401)
            self.assertIsNone(st.one("SELECT 1 FROM proposals WHERE id='p-dormant'"))
            self.assertIsNone(st.one('SELECT 1 FROM token_issued WHERE account=?', plain))
            # "חשבון עם אמצעי שחזור, גיבוי, חברות בקבוצה, נקודות או רישום שותף אינו נמחק לבד", with all its data
            self.assertTrue(all(self.exists(a) for a in (backup, grouped, points, used)))
            self.assertEqual(st.one('SELECT COUNT(*) FROM backup_days WHERE account=?', backup)[0], 1)
            self.assertEqual(st.one('SELECT COUNT(*) FROM partner_points WHERE account=?', points)[0], 1)
            self.assertIsNotNone(st.group_of(grouped))
        finally:
            self.clock.t = t0

    def test_2_once_a_utc_day_on_the_sweep(self):
        st = self.app.st
        t0 = self.clock.t
        aid, _ = self.new('Sleeper')
        try:
            self.app.daily_day = None
            self.assertEqual(self.app.daily(), 0)
            self.clock.t = store_mod.months_back(t0, -24) + DAY
            self.app.daily_day = None
            st.sweep()                                     # the pass is a step of the minute sweep
            self.assertFalse(self.exists(aid))
            self.assertIsNone(self.app.daily())            # done for this day
            self.clock.t += DAY
            self.assertEqual(self.app.daily(), 0)          # the next day: again, and nobody is left to delete
        finally:
            self.clock.t = t0

    def test_3_what_is_deleted_is_not_left_in_the_files(self):
        st = self.app.st
        name, blob = 'Qzxwvkjhgfdsa', b'MARK-7c1e9a44-day-of-skiing-' * 40
        aid, tok = self.new(name)
        h = {'X-Parts': '1', 'X-Version': 'v1', 'X-Site': ts.ISCHGL, 'X-Rec-Ms': '1000',
             'Content-Type': 'application/gzip'}
        self.assertEqual(self.call('PUT', '/v1/backup/2026-12-21/0', blob, tok, h)[0], 200)
        path = os.path.join(self.tmp, 'skiin2.db')

        def files():
            out = b''
            for p in (path, path + '-wal'):
                if os.path.exists(p):
                    with open(p, 'rb') as f:
                        out += f.read()
            return out

        before = files()
        self.assertIn(name.encode(), before)
        self.assertIn(b'MARK-7c1e9a44', before)
        self.assertEqual(self.call('DELETE', '/v1/me', token=tok)[0], 200)
        self.daily()                                       # empties the write-ahead file
        after = files()
        self.assertNotIn(name.encode(), after)
        self.assertNotIn(b'MARK-7c1e9a44', after)
        self.assertNotIn(aid.encode(), after)

    def test_4_copies_of_the_volume_are_kept_under_30_days(self):
        with open(os.path.join(ts.SERVER, 'fly.toml'), 'rb') as f:
            cfg = tomllib.load(f)
        self.assertLessEqual(cfg['mounts']['snapshot_retention'], BACKUP_COPY_MAX_DAYS)


if __name__ == '__main__':
    unittest.main()
