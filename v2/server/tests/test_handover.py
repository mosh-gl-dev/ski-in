"""Moving an account to another phone by a transfer code (skiin/handover.py; spec 11, "החשבון שלי").

Each test calls from a network address of its own (the Fly-Client-IP header), so the wrong-code block of one does
not reach another.
"""
import os
import sys
import time
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

from test_server import Base, Stream, T0  # noqa: E402
from skiin import handover as ho  # noqa: E402


class HandoverTest(Base):
    n = 0

    def setUp(self):
        HandoverTest.n += 1
        self.ip = {'Fly-Client-IP': '10.9.0.%d' % HandoverTest.n}
        self.clock.t = T0
        h = self.app.handover
        with h.lock:
            h.codes.clear(), h.dead.clear(), h.wrong.clear(), h.asked.clear()

    def tearDown(self):
        self.clock.t = T0

    def code(self, tok):
        s, r = self.call('POST', '/v1/move/code', {}, tok)
        self.assertEqual(s, 200)
        return r['code']

    def find(self, code, ip=None):
        return self.call('POST', '/v1/move/find', {'code': code}, headers=ip or self.ip)

    def claim(self, code, ip=None, **more):
        return self.call('POST', '/v1/move/claim', dict({'code': code}, **more), headers=ip or self.ip)

    def wrong_code(self, *live):
        return next(c for c in ('11111111', '22222222', '33333333') if c not in live)

    # ------------------------------------------------------------------ the code

    def test_the_code_is_8_digits_for_10_minutes_with_its_uri(self):
        _, tok = self.new()
        s, r = self.call('POST', '/v1/move/code', {}, tok)
        self.assertEqual(s, 200)
        self.assertRegex(r['code'], r'^\d{8}$')
        self.assertEqual(r['expires'], T0 + 600_000)
        self.assertEqual(r['valid_s'], 600)
        self.assertEqual(r['uri'], 'skiin://move?code=' + r['code'])

    def test_a_code_needs_an_account(self):
        self.assertEqual(self.call('POST', '/v1/move/code', {})[0], 401)

    def test_a_new_code_replaces_the_old_one(self):
        _, tok = self.new()
        a = self.code(tok)
        b = self.code(tok)
        self.assertNotEqual(a, b)
        s, r = self.find(a)
        self.assertEqual((s, r['error'], r['he']), (410, 'expired', 'הקוד פג. צור קוד חדש'))
        self.assertEqual(self.find(b)[0], 200)

    def test_too_many_codes_in_10_minutes(self):
        _, tok = self.new()
        for _ in range(ho.CODES_PER_ACCOUNT):
            self.code(tok)
        s, r = self.call('POST', '/v1/move/code', {}, tok)
        self.assertEqual((s, r['error']), (429, 'too_many'))
        self.clock.t = T0 + 600_001
        self.code(tok)

    # ------------------------------------------------------------------ the move

    def test_find_shows_the_name_and_days_and_keeps_the_code(self):
        _, tok = self.new('Dana')
        hd = {'X-Parts': '1', 'X-Version': 'v1', 'X-Site': '', 'X-Rec-Ms': '5', 'Content-Type': 'application/gzip'}
        for d in ('2030-01-16', '2030-01-17', '2030-01-18'):
            self.call('PUT', '/v1/backup/%s/0' % d, b'x', tok, hd)
        code = self.code(tok)
        for _ in range(2):
            s, r = self.find(code)
            self.assertEqual((s, r), (200, {'name': 'Dana', 'days': 3}))
        self.assertEqual(self.call('GET', '/v1/me', token=tok)[0], 200)      # nothing moved yet

    def test_claim_moves_the_account_and_signs_the_old_phone_out(self):
        aid, old = self.new('Dana')
        self.call('POST', '/v1/push-token', {'token': 'fcm-old', 'kinds': ['group']}, old)
        hd = {'X-Parts': '1', 'X-Version': 'v1', 'X-Site': '', 'X-Rec-Ms': '5', 'Content-Type': 'application/gzip'}
        self.call('PUT', '/v1/backup/2030-01-16/0', b'day', old, hd)
        code = self.code(old)
        s, r = self.claim(code, lang='en', app='2.1')
        self.assertEqual(s, 200)
        self.assertEqual(set(r), {'account', 'token'})                       # the shape of POST /v1/account
        self.assertEqual(r['account'], aid)
        new = r['token']
        self.assertNotEqual(new, old)
        # the old phone is out; the new one has the name, the figure and the backup
        s, e = self.call('GET', '/v1/me', token=old)
        self.assertEqual((s, e['error']), (401, 'no_account'))
        s, me = self.call('GET', '/v1/me', token=new)
        self.assertEqual((s, me['account'], me['name'], me['avatar']), (200, aid, 'Dana', [1, 2, 3, 4, 5, 6, 7, 8, 9]))
        self.assertEqual(len(self.call('GET', '/v1/backup', token=new)[1]['days']), 1)
        row = self.app.st.one('SELECT push, lang, app FROM accounts WHERE id=?', aid)
        self.assertEqual(tuple(row), (None, 'en', '2.1'))
        # the old phone learns why
        self.assertEqual(self.call('GET', '/v1/move/state', token=old)[1], {'moved': True})
        self.assertEqual(self.call('GET', '/v1/move/state', token=new)[1], {'moved': False})
        self.assertEqual(self.call('GET', '/v1/move/state', token='nobody')[1], {'moved': False})
        self.assertEqual(self.call('GET', '/v1/move/state')[1], {'moved': False})

    def test_a_code_works_once(self):
        _, tok = self.new()
        code = self.code(tok)
        self.assertEqual(self.claim(code)[0], 200)
        s, r = self.claim(code)
        self.assertEqual((s, r['error'], r['he']), (410, 'expired', 'הקוד פג. צור קוד חדש'))
        s, r = self.find(code)
        self.assertEqual((s, r['error']), (410, 'expired'))

    def test_a_code_of_11_minutes_is_refused(self):
        aid, tok = self.new()
        code = self.code(tok)
        self.clock.t = T0 + 599_999
        self.assertEqual(self.find(code)[0], 200)
        self.clock.t = T0 + 11 * 60_000
        s, r = self.claim(code)
        self.assertEqual((s, r['error'], r['he']), (410, 'expired', 'הקוד פג. צור קוד חדש'))
        self.assertEqual(self.call('GET', '/v1/me', token=tok)[0], 200)      # the account did not move

    def test_the_code_may_come_with_spaces_and_a_bad_one_is_not_a_guess(self):
        _, tok = self.new()
        code = self.code(tok)
        self.assertEqual(self.find(code[:4] + ' ' + code[4:])[0], 200)
        self.assertEqual(self.find(code[:4] + '-' + code[4:])[0], 200)
        for bad in ('', '1234567', '123456789', 'abcdefgh', None, 12.5, '١٢٣٤٥٦٧٨'):
            s, r = self.find(bad)
            self.assertEqual((s, r['error']), (400, 'bad_code'), bad)
            self.assertEqual(self.claim(bad)[0], 400)
        self.assertEqual(self.find(code)[0], 200)                            # not blocked by them

    def test_the_moved_account_stays_in_its_group_and_the_old_line_ends(self):
        aid, old = self.new('Dana')
        _, friend = self.new('Noa')
        s, g = self.call('POST', '/v1/groups', {'name': 'Family'}, old)
        self.call('POST', '/v1/join', {'code': g['invite']['code']}, friend)
        self.pos(old)
        line_old = Stream(self.port, old)
        line_friend = Stream(self.port, friend)
        self.assertEqual((line_old.status, line_friend.status), (200, 200))
        time.sleep(0.3)
        s, r = self.claim(self.code(old))
        self.assertEqual(s, 200)
        self.assertTrue(line_old.done.wait(5))                               # bye: the old phone's line is closed
        self.assertIn(('bye', {}), line_old.events)
        time.sleep(0.3)
        self.assertIn(('gone', {'member': aid}), line_friend.events)
        self.assertIsNone(self.app.st.one('SELECT 1 FROM live WHERE account=?', aid))
        s, me = self.call('GET', '/v1/me', token=r['token'])
        self.assertEqual(me['group']['id'], g['id'])
        self.assertEqual(self.call('POST', '/v1/live', {}, old)[0], 401)
        line_friend.c.close()

    # ------------------------------------------------------------------ guessing

    def test_5_wrong_codes_block_the_address_for_10_minutes(self):
        _, tok = self.new()
        code = self.code(tok)
        wrong = self.wrong_code(code)
        for i in range(5):
            s, r = self.find(wrong) if i % 2 else self.claim(wrong)
            self.assertEqual((s, r['error']), (404, 'not_found'))
        for call in (self.find, self.claim):
            s, r = call(code)                                                # the right code too
            self.assertEqual((s, r['error']), (429, 'blocked'))
        # another address is not blocked, and the code was not used up by the blocked tries
        other = {'Fly-Client-IP': '10.8.0.1'}
        self.assertEqual(self.find(code, other)[0], 200)
        self.clock.t = T0 + 600_001
        code = self.code(tok)
        self.assertEqual(self.claim(code)[0], 200)

    def test_an_ended_code_counts_as_a_wrong_one(self):
        _, tok = self.new()
        code = self.code(tok)
        self.assertEqual(self.claim(code)[0], 200)
        for _ in range(5):
            self.assertEqual(self.claim(code)[0], 410)
        self.assertEqual(self.claim(code)[0], 429)

    def test_every_live_code_is_compared_in_constant_time(self):
        toks = [self.new()[1] for _ in range(3)]
        codes = [self.code(t) for t in toks]
        seen = []
        real = ho.hmac.compare_digest
        ho.hmac.compare_digest = lambda a, b: seen.append(a) or real(a, b)
        try:
            self.assertEqual(self.find(codes[0])[0], 200)
        finally:
            ho.hmac.compare_digest = real
        self.assertEqual(sorted(seen), sorted(c.encode() for c in codes))    # no early way out

    # ------------------------------------------------------------------ what is kept and logged

    def test_the_code_is_never_logged(self):
        lines = []
        old_log = self.app.log
        self.app.log = lines.append
        try:
            _, tok = self.new()
            code = self.code(tok)
            self.find(code)
            self.claim(self.wrong_code(code))
            s, r = self.claim(code)
            time.sleep(0.2)
        finally:
            self.app.log = old_log
        text = '\n'.join(lines)
        self.assertIn('/v1/move/claim', text)
        for secret in (code, tok, r['token'], r['account'], '10.9.0.'):
            self.assertNotIn(secret, text)

    def test_a_deleted_account_takes_its_code_and_marks_with_it(self):
        aid, old = self.new()
        s, r = self.claim(self.code(old))
        new = r['token']
        code = self.code(new)
        self.assertEqual(self.call('DELETE', '/v1/me', token=new)[0], 200)
        self.assertEqual(self.claim(code)[0], 410)
        self.assertIsNone(self.app.st.one('SELECT 1 FROM moved_tokens WHERE account=?', aid))
        self.assertEqual(self.call('GET', '/v1/move/state', token=old)[1], {'moved': False})

    def test_the_sweep_forgets(self):
        aid, old = self.new()
        self.claim(self.code(old))
        self.find(self.wrong_code())
        h = self.app.handover
        self.clock.t = T0 + 20 * 60_000 + 1
        h.sweep()
        self.assertEqual((h.codes, h.dead, h.wrong, h.asked), ({}, {}, {}, {}))
        self.assertTrue(h.moved(old))
        self.clock.t = T0 + ho.MOVED_KEEP_MS + 1
        h.sweep()
        self.assertFalse(h.moved(old))


if __name__ == '__main__':
    unittest.main()
