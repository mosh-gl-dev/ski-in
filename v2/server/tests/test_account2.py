"""The user's own data over HTTP: the backup of ski days and "מה שמור עליי בשרת" (skiin/mydata.py).

Synthetic bytes only: a backed-up day is opaque to the server.
"""
import gzip
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

from test_server import Base  # noqa: E402


def part_headers(parts, version, site='3e67d6a45d39', rec_ms=3_600_000):
    return {'X-Parts': str(parts), 'X-Version': version, 'X-Site': site, 'X-Rec-Ms': str(rec_ms),
            'Content-Type': 'application/gzip'}


class BackupTest(Base):
    def test_a_day_goes_up_in_parts_and_comes_back(self):
        aid, tok = self.new('Dana')
        day = gzip.compress(b'H,1,,,0,2\nP,,1000,1000000,45.1,7.2,2000,,5,3,4,,90,gps,800,77,0\n')
        a, b = day[:10], day[10:]
        s, r = self.call('PUT', '/v1/backup/2030-01-16/0', a, tok, part_headers(2, 'v1'))
        self.assertEqual((s, r['complete']), (200, False))
        # not complete: not in the list yet
        self.assertEqual(self.call('GET', '/v1/backup', token=tok)[1]['days'], [])
        s, r = self.call('PUT', '/v1/backup/2030-01-16/1', b, tok, part_headers(2, 'v1'))
        self.assertEqual((s, r['complete']), (200, True))
        s, r = self.call('GET', '/v1/backup', token=tok)
        self.assertEqual(len(r['days']), 1)
        d = r['days'][0]
        self.assertEqual((d['date'], d['site'], d['rec_ms'], d['parts'], d['bytes']), ('2030-01-16', '3e67d6a45d39', 3_600_000, 2, len(day)))
        s, body, resp = self.call('GET', '/v1/backup/2030-01-16/0', token=tok, raw=True)
        s2, body2, _ = self.call('GET', '/v1/backup/2030-01-16/1', token=tok, raw=True)
        self.assertEqual(body + body2, day)
        self.assertEqual(resp.getheader('X-Parts'), '2')
        self.assertEqual(resp.getheader('X-Rec-Ms'), '3600000')
        self.assertEqual(self.call('GET', '/v1/backup/2030-01-16/2', token=tok)[0], 404)

    def test_a_new_copy_replaces_the_old_only_when_complete(self):
        aid, tok = self.new()
        self.call('PUT', '/v1/backup/2030-01-17/0', b'old', tok, part_headers(1, 'v1', rec_ms=10))
        self.call('PUT', '/v1/backup/2030-01-17/0', b'new-a', tok, part_headers(2, 'v2', rec_ms=20))
        # half of the new copy is in: the old one is still what comes back
        s, body, _ = self.call('GET', '/v1/backup/2030-01-17/0', token=tok, raw=True)
        self.assertEqual(body, b'old')
        self.call('PUT', '/v1/backup/2030-01-17/1', b'new-b', tok, part_headers(2, 'v2', rec_ms=20))
        s, body, _ = self.call('GET', '/v1/backup/2030-01-17/0', token=tok, raw=True)
        self.assertEqual(body, b'new-a')
        days = self.call('GET', '/v1/backup', token=tok)[1]['days']
        self.assertEqual([(d['date'], d['rec_ms']) for d in days], [('2030-01-17', 20)])
        n = self.app.st.one('SELECT COUNT(*) FROM backup_parts WHERE account=?', aid)[0]
        self.assertEqual(n, 2)

    def test_a_part_may_come_as_a_post(self):
        _, tok = self.new()
        s, r = self.call('POST', '/v1/backup/2030-01-26/0', b'abc', tok, part_headers(1, 'v1'))
        self.assertEqual((s, r['complete']), (200, True))
        s, body, _ = self.call('GET', '/v1/backup/2030-01-26/0', token=tok, raw=True)
        self.assertEqual(body, b'abc')

    def test_the_backup_is_the_accounts_own(self):
        _, a = self.new('A')
        _, b = self.new('B')
        self.call('PUT', '/v1/backup/2030-01-18/0', b'x', a, part_headers(1, 'v1'))
        self.assertEqual(self.call('GET', '/v1/backup', token=b)[1]['days'], [])
        self.assertEqual(self.call('GET', '/v1/backup/2030-01-18/0', token=b)[0], 404)
        self.assertEqual(self.call('GET', '/v1/backup')[0], 401)

    def test_bad_parts_are_refused(self):
        _, tok = self.new()
        for parts, part, version, body in ((0, 0, 'v', b'x'), (2, 2, 'v', b'x'), (65, 0, 'v', b'x'), (1, 0, '', b'x'),
                                           (1, 0, 'bad version!', b'x'), (1, 0, 'v', b'')):
            s, r = self.call('PUT', '/v1/backup/2030-01-19/%d' % part, body, tok, part_headers(parts, version))
            self.assertEqual(s, 400, (parts, part, version))
        self.assertEqual(self.call('PUT', '/v1/backup/2030-1-19/0', b'x', tok, part_headers(1, 'v'))[0], 404)

    def test_delete_one_day_and_all(self):
        _, tok = self.new()
        for d in ('2030-01-20', '2030-01-21', '2030-01-22'):
            self.call('PUT', '/v1/backup/%s/0' % d, b'x', tok, part_headers(1, 'v1'))
        self.assertEqual(self.call('DELETE', '/v1/backup/2030-01-21', token=tok)[0], 200)
        self.assertEqual([d['date'] for d in self.call('GET', '/v1/backup', token=tok)[1]['days']], ['2030-01-20', '2030-01-22'])
        s, r = self.call('DELETE', '/v1/backup', token=tok)
        self.assertEqual((s, r['days']), (200, 2))
        self.assertEqual(self.call('GET', '/v1/me/stored', token=tok)[1]['backup_days'], 0)

    def test_what_is_stored_counts_each_kind(self):
        _, tok = self.new('Dana')
        s, r = self.call('GET', '/v1/me/stored', token=tok)
        self.assertEqual(s, 200)
        self.assertEqual((r['name'], r['avatar'], r['group'], r['backup_days'], r['proposals'], r['points']), (1, 1, 0, 0, 0, 0))
        self.call('POST', '/v1/groups', {'name': 'Family'}, tok)
        self.call('PUT', '/v1/backup/2030-01-23/0', b'abc', tok, part_headers(1, 'v1'))
        r = self.call('GET', '/v1/me/stored', token=tok)[1]
        self.assertEqual((r['group'], r['backup_days'], r['backup_bytes']), (1, 1, 3))
        s, r = self.call('POST', '/v1/account', {'lang': 'he', 'app': '2.0'})
        fresh = self.call('GET', '/v1/me/stored', token=r['token'])[1]
        self.assertEqual((fresh['name'], fresh['avatar']), (0, 0))

    def test_deleting_the_account_deletes_its_backup(self):
        aid, tok = self.new()
        self.call('PUT', '/v1/backup/2030-01-24/0', b'abc', tok, part_headers(2, 'v1'))
        self.call('PUT', '/v1/backup/2030-01-25/0', b'abc', tok, part_headers(1, 'v1'))
        self.assertEqual(self.call('DELETE', '/v1/me', token=tok)[0], 200)
        for table in ('backup_days', 'backup_parts'):
            self.assertEqual(self.app.st.one('SELECT COUNT(*) FROM %s WHERE account=?' % table, aid)[0], 0)
        self.assertEqual(self.call('GET', '/v1/backup', token=tok)[0], 401)


if __name__ == '__main__':
    unittest.main()
