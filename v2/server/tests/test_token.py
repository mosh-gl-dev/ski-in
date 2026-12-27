"""The anonymous daily token (spec 12, "כללים כלליים", the calls table and its tests; skiin/token.py): an RSA blind
signature the server cannot link to the account that asked, a counter per token, the quota of 200 segments and 300
presence beacons, and the switches for enforcement and Play Integrity.

The vectors below are shared with core/src/test/kotlin/app/skiin/core/token/BlindRsaTest.kt: the phone and the
server must compute the very same numbers.

    python -I -X utf8 -m unittest discover -s v2/server/tests -v
"""
import hashlib
import os
import secrets
import shutil
import tempfile
import unittest

import test_mapfacts as tm
import test_server as ts
from skiin import token as T
from skiin.store import Err

ISCHGL = ts.ISCHGL
HOUR, DAY = 3_600_000, 86_400_000
R = 'piste:run:12'                                 # a run of the Ischgl doc (as test_mapfacts)

# a 512-bit test key (never a real one: the server makes 2048 bits)
P = 0xddc40c559ed445f4c269159d2af7c699a8fce28bb9563953484b30357678fbd7
Q = 0xdfbf6abdff4d877a22c6dfe29768d63c7edbd41ca2d64682bc85407d3fc88b49
N = 0xc1d3987b8d3e69e7bdab24bc87d773e901a4efc936e4476f8f9698aacb2433d6add6e3be63395a60b3ccddb3df2d918fad6b5ab62c23874f1545d30c22358d4f
KID = '80ae4f1232b8b9c3'
V_DAY = '2026-12-27'
V_E = 0x3643c2a34b3034bd
V_E_NEXT = 0x3cb7a874bda0ea95                     # 2026-12-28
V_TOKEN = bytes(range(32))
V_R = 0x1234567890abcdef1234567890abcdef
V_M = 0x688e658b6f13e63e4977e10a57acd6d84efbacc9287b0ee695de140d09b51e7b2267addbac6f75d5c21360aa9997d896f783654142f2bc6d5ffa8fc2531ce23a
V_B = 0xa3cc3eff13454b00ef9117b6695699eb1ae114ac8a90ddcc8f90da3bf3d623ad32961c39bcb594d0f66bbd34f3135890cce966d5de03f79cd2c425e757a194d0
V_S1 = 0x8970a1f030ba070c6f1756b914947da7ed0361d9424eb53a3ca2077fccaf0102e629d82d2d2d8accf1c385ae6a69865c0e605d3bfcedb9f4b8793038815309dc
V_SIG = 0x566eee0c54b2b78b1a720f36d46d1285193f03bfa603ed3f1a83c4d677fb9e21ee619fa84399ade676281c0c9e68abeacf1c2da9ca3fe6e12d6b8f965dd9573a


class Vectors(unittest.TestCase):
    def test_the_shared_vectors(self):
        k = T.Key(P, Q)
        self.assertEqual((k.n, k.kid), (N, KID))
        self.assertEqual(T.day_exponent(V_DAY), V_E)
        self.assertEqual(T.day_exponent('2026-12-28'), V_E_NEXT)
        self.assertEqual(T.fdh(V_TOKEN, N), V_M)
        self.assertEqual(T.blind(V_TOKEN, V_R, N, V_E), V_B)
        self.assertEqual(k.sign(V_B, V_DAY), V_S1)
        self.assertEqual(T.unblind(V_S1, V_R, N), V_SIG)
        self.assertTrue(T.verify(V_TOKEN, V_SIG, N, V_E))
        self.assertFalse(T.verify(V_TOKEN, V_SIG, N, V_E_NEXT))       # bound to its day
        self.assertFalse(T.verify(bytes(32), V_SIG, N, V_E))

    def test_primes(self):
        self.assertTrue(T.is_prime64(V_E))
        self.assertFalse(T.is_prime64(V_E + 2 * 3))
        self.assertFalse(T.is_prime64(3215031751))                     # a strong pseudoprime to 2, 3, 5 and 7
        self.assertTrue(T.is_prime64((1 << 61) - 1))

    def test_a_made_key_is_kept_and_read_again(self):
        d = tempfile.mkdtemp()
        try:
            path = os.path.join(d, 'token_key.txt')

            class St:
                def __init__(self):
                    import sqlite3
                    self.db = sqlite3.connect(':memory:')
                    self.clock = lambda: ts.T0

            a = T.DayToken(St(), key_path=path, bits=512).key()
            self.assertEqual(a.n.bit_length(), 512)
            self.assertTrue(os.path.exists(path))
            b = T.DayToken(St(), key_path=path, bits=512).key()
            self.assertEqual((a.kid, a.n), (b.kid, b.n))
        finally:
            shutil.rmtree(d, ignore_errors=True)


class Phone:
    """What the phone does (core/token/BlindRsa.kt), with the server's math."""

    def __init__(self, base, acc_token):
        self.base, self.acc = base, acc_token

    def get(self, integrity=''):
        s, key = self.base.call('GET', '/v1/token/key')
        assert s == 200, key
        n, day = int(key['n'], 16), key['day']
        e = T.day_exponent(day)
        assert int(key['e'], 16) == e
        tok = secrets.token_bytes(32)
        r = secrets.randbelow(n - 2) + 2
        s, out = self.base.call('POST', '/v1/token', {'kid': key['kid'], 'day': day,
                                                      'blinded': '%x' % T.blind(tok, r, n, e),
                                                      'integrity': integrity}, self.acc)
        if s != 200:
            return s, out
        sig = T.unblind(int(out['sig'], 16), r, n)
        assert T.verify(tok, sig, n, e)
        return s, '%s.%s.%x' % (day, tok.hex(), sig)


class Rq:
    def __init__(self, header=None):
        self.headers = {T.HEADER: header} if header else {}


class Tokens(tm.MF):
    def setUp(self):
        super().setUp()
        self.tok = self.app.tok
        self.tok.set_key(T.Key(P, Q))
        self.tok.required = False
        self.tok.integrity = T.Integrity('off')
        for t in ('token_use', 'token_issued', 'segments', 'seg_day', 'seg_quota', 'presence'):
            self.app.st.q('DELETE FROM %s' % t)
        self.acc, self.acc_tok = self.new()
        self.phone = Phone(self, self.acc_tok)

    def header(self):
        s, h = self.phone.get()
        self.assertEqual(s, 200, h)
        return h

    def test_the_key_call_is_public_and_says_the_day(self):
        s, k = self.call('GET', '/v1/token/key')
        self.assertEqual(s, 200)
        self.assertEqual((k['kid'], int(k['n'], 16), k['day'], k['alg']), (KID, N, T.utc_day(ts.T0), T.ALG))
        s, b = self.call('GET', '/v1/token/key', token=self.acc_tok)
        self.assertEqual((s, b['error']), (400, 'not_anonymous'))       # fetched without the account: no tagging

    def test_sign_needs_an_account_and_keeps_only_the_pair(self):
        self.assertEqual(self.call('POST', '/v1/token', {})[0], 401)
        h = self.header()
        rows = self.app.st.q('SELECT * FROM token_issued')
        self.assertEqual(rows, [(self.acc, T.utc_day(ts.T0), 1)])       # account, day, count: no token, no time
        self.assertNotIn(h.split('.')[1], repr(self.app.st.q('SELECT * FROM token_use')))

    def test_two_tokens_a_day_per_account(self):
        self.header()
        self.header()
        s, b = self.phone.get()
        self.assertEqual((s, b['error']), (429, 'token_taken'))
        self.to(ts.T0 + DAY)
        self.header()

    def test_wrong_key_or_day(self):
        s, b = self.call('POST', '/v1/token', {'kid': 'x', 'day': T.utc_day(ts.T0), 'blinded': '1234'}, self.acc_tok)
        self.assertEqual((s, b['error']), (409, 'new_key'))
        s, b = self.call('POST', '/v1/token', {'kid': KID, 'day': '2026-01-01', 'blinded': '1234'}, self.acc_tok)
        self.assertEqual((s, b['error']), (409, 'wrong_day'))
        for bad in ('zz', '0', '%x' % N, '%x' % P):               # not a number, out of range, shares a factor
            s, b = self.call('POST', '/v1/token', {'kid': KID, 'day': T.utc_day(ts.T0), 'blinded': bad},
                             self.acc_tok)
            self.assertEqual((s, b['error']), (400, 'bad_token'), bad)
        self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM token_issued')[0][0], 0)

    def test_integrity_is_pluggable(self):
        class No:
            def check(self, verdict, request_hash):
                return False
        self.tok.integrity = No()
        s, b = self.phone.get()
        self.assertEqual((s, b['error']), (403, 'integrity_failed'))
        self.tok.integrity = T.Integrity('google')                    # not built: refuses rather than accepts
        s, b = self.phone.get()
        self.assertEqual((s, b['error']), (503, 'integrity_unavailable'))
        self.assertEqual(T.Integrity().mode, os.environ.get('SKIIN_INTEGRITY', 'off').lower())

    def test_segments_are_counted_and_the_201st_is_refused(self):
        h = self.header()
        s, b = self.seg(R, headers={T.HEADER: h})
        self.assertEqual((s, b), (200, {'ok': True}))
        th = hashlib.sha256(bytes.fromhex(h.split('.')[1])).hexdigest()
        self.assertEqual(self.app.st.one('SELECT seg, ping FROM token_use WHERE h=?', th), (1, 0))
        # a re-send of the same segment is not counted again
        sid = secrets.token_hex(8)
        self.seg(R, sid=sid, headers={T.HEADER: h})
        s, b = self.seg(R, sid=sid, headers={T.HEADER: h})
        self.assertEqual(b, {'ok': True, 'dup': True})
        self.assertEqual(self.app.st.one('SELECT seg FROM token_use WHERE h=?', th), (2,))
        # nor a refused one
        s, _ = self.call('POST', '/v1/segments', {'id': 'x'}, headers={T.HEADER: h})
        self.assertEqual(s, 400)
        self.assertEqual(self.app.st.one('SELECT seg FROM token_use WHERE h=?', th), (2,))
        self.app.st.q('UPDATE token_use SET seg=? WHERE h=?', T.SEGMENTS_PER_TOKEN - 1, th)
        s, b = self.seg(R, headers={T.HEADER: h})                  # the 200th
        self.assertEqual((s, b), (200, {'ok': True}))
        s, b = self.seg(R, headers={T.HEADER: h})                  # the 201st
        self.assertEqual((s, b['error'], b['he']), (429, 'quota_full', 'המכסה היומית מלאה'))
        s, b = self.seg(R, headers={T.HEADER: self.header()})      # the next token
        self.assertEqual((s, b), (200, {'ok': True}))

    def test_presence_300_a_token(self):
        h = self.header()
        th = hashlib.sha256(bytes.fromhex(h.split('.')[1])).hexdigest()
        body = {'site': ISCHGL, 'pid': secrets.token_hex(8)}
        self.assertEqual(self.call('POST', '/v1/presence', body, headers={T.HEADER: h})[0], 200)
        self.app.st.q('UPDATE token_use SET ping=? WHERE h=?', T.PINGS_PER_TOKEN, th)
        s, b = self.call('POST', '/v1/presence', body, headers={T.HEADER: h})
        self.assertEqual((s, b['error']), (429, 'quota_full'))
        s, _ = self.call('POST', '/v1/presence', {'site': 'nope', 'pid': 'x'}, headers={T.HEADER: self.header()})
        self.assertEqual(s, 404)

    def test_without_enforcement_old_builds_still_work(self):
        self.assertEqual(self.seg(R)[0], 200)                              # no token
        self.assertEqual(self.seg(R, headers={T.HEADER: 'junk'})[0], 200)  # a bad one: uncounted
        self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM token_use')[0][0], 0)

    def test_with_enforcement(self):
        self.tok.required = True
        s, b = self.seg(R)
        self.assertEqual((s, b['error']), (403, 'no_token'))
        s, b = self.call('POST', '/v1/presence', {'site': ISCHGL, 'pid': secrets.token_hex(8)})
        self.assertEqual((s, b['error']), (403, 'no_token'))
        s, b = self.call('POST', '/v1/answers', {'question': 'q', 'answer': 'yes', 'weight': 1})
        self.assertEqual((s, b['error']), (403, 'no_token'))
        h = self.header()
        day, t, sig = h.split('.')
        forged = '%s.%s.%x' % (day, t, int(sig, 16) ^ 1)
        self.assertEqual(self.seg(R, headers={T.HEADER: forged})[1]['error'], 'bad_token')
        other_day = '%s.%s.%s' % (T._day_add(day, -1), t, sig)                # yesterday's exponent: no match
        self.assertEqual(self.seg(R, headers={T.HEADER: other_day})[1]['error'], 'bad_token')
        self.assertEqual(self.seg(R, headers={T.HEADER: h})[0], 200)
        s, b = self.call('POST', '/v1/answers', {'question': 'q', 'answer': 'yes', 'weight': 1},
                         headers={T.HEADER: h})
        self.assertEqual((s, b['error']), (400, 'bad_answer'))            # past the token: the answer's own check

    def test_a_token_of_25_hours_is_refused(self):
        self.tok.required = True
        h = self.header()
        self.assertEqual(self.seg(R, headers={T.HEADER: h})[0], 200)     # first use at T0
        self.to(ts.T0 + 23 * HOUR)
        self.assertEqual(self.seg(R, day=tm.D(1), headers={T.HEADER: h})[0], 200)
        self.to(ts.T0 + 25 * HOUR)
        s, b = self.seg(R, day=tm.D(1), headers={T.HEADER: h})
        self.assertEqual((s, b['error']), (403, 'token_expired'))
        self.to(ts.T0 + 3 * DAY)                                             # a day older than yesterday
        s, b = self.seg(R, day=tm.D(3), headers={T.HEADER: h})
        self.assertEqual((s, b['error']), (403, 'token_expired'))

    def test_a_future_day_is_refused(self):
        self.tok.required = True
        k = T.Key(P, Q)
        day = T._day_add(T.utc_day(ts.T0), 1)
        tok = secrets.token_bytes(32)
        sig = pow(T.fdh(tok, N), k.d(day), N)
        with self.assertRaises(Err) as e:
            self.tok.take(Rq('%s.%s.%x' % (day, tok.hex(), sig)), 'seg')
        self.assertEqual(e.exception.code, 'bad_token')

    def test_counters_go_after_two_days_and_with_the_account(self):
        h = self.header()
        self.seg(R, headers={T.HEADER: h})
        self.tok.sweep()
        self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM token_use')[0][0], 1)
        self.to(ts.T0 + 3 * DAY)
        self.tok.sweep()
        self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM token_use')[0][0], 0)
        self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM token_issued')[0][0], 0)
        self.to(ts.T0)
        self.header()
        self.assertEqual(self.call('DELETE', '/v1/me', token=self.acc_tok)[0], 200)
        self.assertEqual(self.app.st.q('SELECT COUNT(*) FROM token_issued')[0][0], 0)

    def test_nothing_links_a_token_to_an_account_or_to_anonymous_data(self):
        """Spec 12: no field links a daily token to an account, and no token is in a segment, beacon or answer row."""
        self.seg(R, headers={T.HEADER: self.header()})
        cols = {}
        for (name,) in self.app.st.q("SELECT name FROM sqlite_master WHERE type='table'"):
            cols[name] = {r[1] for r in self.app.st.q('PRAGMA table_info(%s)' % name)}
        self.assertEqual(cols['token_use'], {'h', 'day', 'first', 'seg', 'ping'})
        self.assertEqual(cols['token_issued'], {'account', 'day', 'n'})
        for t in ('segments', 'presence', 'answers', 'seg_day', 'seg_quota'):
            self.assertFalse(cols[t] & {'h', 'token', 'sig', 'account'}, t)
        first = self.app.st.q('SELECT first FROM token_use')[0][0]
        self.assertEqual(first % HOUR, 0)                                    # the hour only


if __name__ == '__main__':
    unittest.main()
