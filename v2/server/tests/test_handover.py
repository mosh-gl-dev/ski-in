"""Moving an account to another phone by a transfer code (skiin/handover.py; spec 11, "החשבון שלי").

Each test calls from a network address of its own (the Fly-Client-IP header), so the wrong-code block of one does
not reach another.
"""
import os
import sys
import threading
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
            for m in (h.live, h.of, h.dead, h.wrong, h.wrong_all, h.asked, h.made):
                m.clear()
            del h.heap[:]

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

    def ip_n(self, i):
        return {'Fly-Client-IP': '10.%d.%d.%d' % (20 + i // 65536, i // 256 % 256, i % 256)}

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

    def test_an_ipv6_line_is_one_guesser(self):
        self.assertEqual(ho.net_of('2001:db8:1:2:aaaa::1'), ho.net_of('2001:db8:1:2:ffff:ffff:ffff:ffff'))
        self.assertEqual(ho.net_of('2001:db8:1:2::1'), '2001:db8:1:2::/64')
        self.assertNotEqual(ho.net_of('2001:db8:1:3::1'), ho.net_of('2001:db8:1:2::1'))
        self.assertEqual(ho.net_of('::ffff:10.1.2.3'), '10.1.2.3')
        self.assertEqual(ho.net_of('10.1.2.3'), '10.1.2.3')
        self.assertNotEqual(ho.net_of('10.1.2.4'), ho.net_of('10.1.2.3'))       # decision 160: the address itself
        self.assertEqual(ho.net_of('fe80::1%eth0'), 'fe80::/64')
        self.assertEqual(ho.net_of('not an address'), 'not an address')
        self.assertEqual(ho.net_of(None), '')
        _, tok = self.new()
        code = self.code(tok)
        wrong = self.wrong_code(code)
        for i in range(5):                                                   # a fresh address of one /64 each time
            s, r = self.find(wrong, {'Fly-Client-IP': '2001:db8:7:7:%x::%x' % (i + 1, i + 9)})
            self.assertEqual((s, r['error']), (404, 'not_found'))
        s, r = self.find(code, {'Fly-Client-IP': '2001:db8:7:7:abcd::1'})
        self.assertEqual((s, r['error']), (429, 'blocked'))
        self.assertEqual(self.find(code, {'Fly-Client-IP': '2001:db8:7:8::1'})[0], 200)      # the line next door

    def test_60_wrong_codes_a_minute_from_everywhere_close_the_door(self):
        _, tok = self.new()
        code = self.code(tok)
        wrong = self.wrong_code(code)
        for i in range(ho.WRONG_ALL):                                        # each from an address of its own
            self.assertEqual(self.find(wrong, self.ip_n(i))[0], 404)
        for call in (self.find, self.claim):
            s, r = call(code, self.ip_n(9999))                               # a guess that would be right, too
            self.assertEqual((s, r['error'], r['he']), (429, 'busy', 'השרת עמוס כרגע. נסה שוב בעוד כמה דקות'))
        h = self.app.handover
        self.assertEqual(len(h.wrong_all), ho.WRONG_ALL)                     # a refused call is not counted
        self.assertNotIn('10.20.39.15', h.wrong)
        self.clock.t = T0 + 60_001
        self.assertEqual(self.find(code, self.ip_n(9999))[0], 200)
        self.assertEqual(self.claim(code, self.ip_n(9999))[0], 200)

    def test_a_full_memory_drops_its_oldest_network_and_keeps_the_blocks(self):
        h = self.app.handover
        _, tok = self.new()
        code = self.code(tok)
        wrong = self.wrong_code(code)
        old_max, old_all = ho.IPS_MAX, ho.WRONG_ALL
        ho.IPS_MAX, ho.WRONG_ALL = 3, 1000
        try:
            self.find(wrong, self.ip_n(1))                                   # the oldest network: one wrong code
            for _ in range(5):
                self.find(wrong, self.ip_n(2))                               # a blocked one
            self.find(wrong, self.ip_n(3))
            self.find(wrong, self.ip_n(4))                                   # the memory is full: the oldest goes
            self.assertEqual(list(h.wrong), ['10.20.0.2', '10.20.0.3', '10.20.0.4'])
            self.assertEqual(self.find(code, self.ip_n(2))[0], 429)          # the block is still there
            self.assertEqual(self.find(code, self.ip_n(1))[0], 200)
        finally:
            ho.IPS_MAX, ho.WRONG_ALL = old_max, old_all

    # ------------------------------------------------------------------ many codes

    def test_a_code_is_found_in_one_step_and_is_not_kept_as_digits(self):
        h = self.app.handover
        _, tok = self.new()
        self.addCleanup(setattr, ho, 'CODES_ALL', ho.CODES_ALL)
        ho.CODES_ALL = 50_000                                                # more than the ceiling lets in
        for i in range(30_000):                                              # other accounts' live and ended codes
            h.new_code('acc%d' % (i // 3))
        self.assertEqual((len(h.live), len(h.dead)), (10_000, 20_000))
        code = self.code(tok)
        wrong = next(c for c in ('11111111', '22222222', '33333333') if h._k(c) not in h.live and h._k(c) not in h.dead)
        seen = []
        real = ho.hmac.compare_digest
        ho.hmac.compare_digest = lambda a, b: seen.append(a) or real(a, b)
        try:
            t = time.perf_counter()
            for _ in range(300):
                self.assertEqual(h._match(code, '10.7.0.1')[0], h.live[h._k(code)][0])
            with self.assertRaises(ho.Err):
                h._match(wrong, '10.7.0.1')
            h.new_code('one more')
            took = time.perf_counter() - t
        finally:
            ho.hmac.compare_digest = real
        self.assertEqual(seen, [])                                           # no walk over the codes
        self.assertLess(took, 1.0)                                           # the walk took 17-54 ms a call
        for table in (h.live, h.dead):                                       # the time of a look says nothing of
            self.assertTrue(all(isinstance(k, bytes) and len(k) == 32 for k in table))      # the digits
        self.assertNotIn(code.encode(), h.live)

    def test_the_codes_of_all_accounts_have_a_ceiling(self):
        h = self.app.handover
        _, tok = self.new()
        old = ho.CODES_ALL
        ho.CODES_ALL = 7
        try:
            for i in range(7):
                h.new_code('acc%d' % i)
            s, r = self.call('POST', '/v1/move/code', {}, tok)
            self.assertEqual((s, r['error'], r['he']), (429, 'busy', 'השרת עמוס כרגע. נסה שוב בעוד כמה דקות'))
            self.assertEqual(len(h.live), 7)
            self.clock.t = T0 + 600_001
            self.code(tok)
            self.assertEqual((len(h.live), len(h.made)), (1, 1))
        finally:
            ho.CODES_ALL = old

    def test_a_guess_never_waits_for_the_stores_lock(self):
        _, tok = self.new()
        code = self.code(tok)
        out = []
        with self.app.st.lock:                                               # the store is busy
            th = threading.Thread(target=lambda: out.append(self.app.handover._match(code, '10.7.0.2')[0]))
            th.start()
            th.join(5)
            self.assertFalse(th.is_alive())
        self.assertEqual(len(out), 1)

    # ------------------------------------------------------------------ the answer of the claim is lost

    SECRET = 'n3wPhone-secret-0123456789'

    def test_a_claim_repeated_with_its_secret_gets_the_same_token(self):
        aid, old = self.new('Dana')
        _, friend = self.new('Noa')
        s, g = self.call('POST', '/v1/groups', {'name': 'Family'}, old)
        self.call('POST', '/v1/join', {'code': g['invite']['code']}, friend)
        code = self.code(old)
        s, first = self.claim(code, secret=self.SECRET, lang='en')           # this answer never reached the phone
        self.assertEqual(s, 200)
        line_new = Stream(self.port, first['token'])
        time.sleep(0.3)
        self.clock.t = T0 + 5 * 60_000
        for _ in range(7):                                                   # more than 5: a repeat is not a guess
            s, again = self.claim(code, secret=self.SECRET, lang='en')
            self.assertEqual((s, again), (200, first))
        self.assertEqual(self.call('GET', '/v1/me', token=again['token'])[1]['account'], aid)
        self.assertEqual(self.call('GET', '/v1/me', token=old)[0], 401)
        self.assertEqual(self.call('GET', '/v1/move/state', token=old)[1], {'moved': True})
        self.assertEqual(self.call('GET', '/v1/move/state', token=again['token'])[1], {'moved': False})
        self.assertEqual(self.app.st.one('SELECT COUNT(*) FROM moved_tokens WHERE account=?', aid)[0], 1)
        time.sleep(0.3)
        self.assertNotIn(('bye', {}), line_new.events)                       # the repeat ends nobody's line
        line_new.c.close()
        # find still says the code ended, and the window is 10 minutes from the first claim
        self.assertEqual(self.find(code)[0], 410)
        self.clock.t = T0 + 10 * 60_000 + 1
        self.assertEqual(self.claim(code, secret=self.SECRET)[0], 404)

    def test_a_repeat_needs_the_same_secret(self):
        aid, old = self.new()
        code = self.code(old)
        s, first = self.claim(code, secret=self.SECRET)
        self.assertEqual(s, 200)
        for more in ({}, {'secret': self.SECRET + 'x'}, {'secret': 'another-secret-0123456789'}):
            s, r = self.claim(code, **more)
            self.assertEqual((s, r['error']), (410, 'expired'), more)
        self.assertEqual(self.call('GET', '/v1/me', token=first['token'])[0], 200)
        self.assertEqual(len(self.app.handover.wrong['10.9.0.%d' % HandoverTest.n]), 3)      # each was a guess
        # a claim without a secret cannot be repeated by someone who brings one afterwards
        code = self.code(first['token'])
        s, plain = self.claim(code)
        self.assertEqual(s, 200)
        self.assertEqual(self.claim(code, secret=self.SECRET)[0], 410)
        self.assertEqual(self.call('GET', '/v1/me', token=plain['token'])[0], 200)

    def test_a_repeat_does_not_take_the_account_back_after_another_move(self):
        aid, old = self.new()
        code = self.code(old)
        s, second = self.claim(code, secret=self.SECRET)
        s, third = self.claim(self.code(second['token']), secret='third-phone-secret-000000')
        self.assertEqual(s, 200)
        s, r = self.claim(code, secret=self.SECRET)                          # the second phone, late
        self.assertEqual((s, r['error']), (410, 'expired'))
        self.assertEqual(self.call('GET', '/v1/me', token=third['token'])[0], 200)
        self.assertEqual(self.call('GET', '/v1/me', token=second['token'])[0], 401)

    def test_a_repeat_finishes_a_claim_that_stopped_half_way(self):
        aid, old = self.new()
        code = self.code(old)
        h = self.app.handover
        real = self.app.st.tx
        self.app.st.tx = lambda: (_ for _ in ()).throw(RuntimeError('disk'))  # the code ended, the token did not change
        try:
            self.assertEqual(self.claim(code, secret=self.SECRET)[0], 500)
        finally:
            self.app.st.tx = real
        self.assertEqual(self.call('GET', '/v1/me', token=old)[0], 200)
        s, r = self.claim(code, secret=self.SECRET)
        self.assertEqual(s, 200)
        self.assertEqual(self.call('GET', '/v1/me', token=r['token'])[1]['account'], aid)
        self.assertEqual(self.call('GET', '/v1/me', token=old)[0], 401)
        self.assertTrue(h.moved(old))

    def test_a_bad_secret_is_refused_and_the_code_stays(self):
        _, tok = self.new()
        code = self.code(tok)
        for bad in ('short', 'x' * 129, 'with space 0123456789', 12345678901234567, ['a' * 20], 'סוד' * 8):
            s, r = self.claim(code, secret=bad)
            self.assertEqual((s, r['error']), (400, 'bad_secret'), bad)
        self.assertEqual(self.claim(code, secret='x' * 16)[0], 200)

    def test_two_secrets_give_two_tokens(self):
        h = self.app.handover
        self.assertNotEqual(h._token('a', '12345678', 'x' * 16), h._token('a', '12345678', 'y' * 16))
        self.assertNotEqual(h._token('a', '12345678', 'x' * 16), h._token('b', '12345678', 'x' * 16))
        self.assertEqual(h._token('a', '12345678', 'x' * 16), h._token('a', '12345678', 'x' * 16))
        self.assertGreaterEqual(len(h._token('a', '12345678', 'x' * 16)), 43)

    # ------------------------------------------------------------------ the old phone's calls in flight

    def test_a_code_asked_with_the_ended_token_is_refused(self):
        aid, old = self.new()
        h = self.app.handover
        s, r = self.claim(self.code(old))
        # the old phone's call passed the token check just before the move and gets here after it
        with self.assertRaises(ho.Err) as e:
            h.new_code(aid, old)
        self.assertEqual((e.exception.status, e.exception.code), (401, 'no_account'))
        self.assertEqual((h.live, h.of), ({}, {}))
        self.assertRegex(h.new_code(aid, r['token'])[0], r'^\d{8}$')

    def test_a_code_the_old_phone_got_during_the_move_ends_with_it(self):
        aid, old = self.new()
        h = self.app.handover
        code = self.code(old)
        real = h._token
        got = []
        h._token = lambda *a: got.append(self.code(old)) or real(*a)         # between the code's end and the token's
        try:
            s, r = self.claim(code, secret=self.SECRET)
        finally:
            h._token = real
        self.assertEqual((s, len(got)), (200, 1))
        self.assertEqual(self.find(got[0])[0], 410)
        self.assertEqual(self.claim(got[0])[0], 410)
        self.assertEqual(self.call('GET', '/v1/me', token=r['token'])[0], 200)

    def test_current_tells_the_token_of_now(self):
        aid, old = self.new()
        h = self.app.handover
        self.assertTrue(h.current(aid, old))
        s, r = self.claim(self.code(old))
        self.assertFalse(h.current(aid, old))
        self.assertTrue(h.current(aid, r['token']))
        for t in (None, '', 'nobody', '\u05d0'):
            self.assertFalse(h.current(aid, t))
        self.assertFalse(h.current('nobody', old))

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
        self.assertEqual((h.live, h.of, h.dead, h.heap, dict(h.wrong), list(h.wrong_all), h.asked, list(h.made)),
                         ({}, {}, {}, [], {}, [], {}, []))
        self.assertTrue(h.moved(old))
        self.clock.t = T0 + ho.MOVED_KEEP_MS + 1
        h.sweep()
        self.assertFalse(h.moved(old))


if __name__ == '__main__':
    unittest.main()
