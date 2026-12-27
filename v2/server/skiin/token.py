"""The anonymous daily token (spec 12, "כללים כלליים" and the calls table; architecture decision 73) and the
account limits of the edit flow (spec 10, rule 21).

The token is an RSA blind signature, so the server signs a token without ever seeing it and cannot link it to the
account that asked:

1. The phone fetches the public key (GET /v1/token/key, no account) and makes 32 random bytes, the token t.
2. It hashes t to a number m below n (full-domain hash, `fdh`), picks a random r and sends b = m * r^e mod n with
   its Play Integrity verdict (POST /v1/token, with the account: at most TOKENS_PER_ACCOUNT_DAY a day). The server
   keeps the pair (account, day) only, never b, and answers b^d mod n.
3. The phone divides by r and gets sig = m^d mod n, a signature the server never saw. Anonymous calls carry
   `X-Day-Token: <day>.<t hex>.<sig hex>`; the server checks sig^e == fdh(t) and keeps one counter row per
   sha256(t) (segments, presence beacons), never next to a segment, a beacon or an answer.

The day is bound to the signature by the public exponent: e of a day is a 62-bit prime hashed from the day
(`day_exponent`), on one modulus, so a token signed for one day does not verify on another (the construction of
the IETF partially blind RSA draft, with a prime exponent instead of safe primes). A phone cannot stock tokens for
later days, and the phone derives e itself (and refuses a day not its own), so the server cannot vary the exponent
to tag a phone. A modulus of its own per phone is not ruled out yet: the phone does not pin n.

The key is made at the first need (a few seconds of pure Python) and kept in `token_key.txt` next to the database.
Enforcement and Play Integrity are switches (environment): SKIIN_TOKEN_REQUIRED (default off: old builds send no
token) and SKIIN_INTEGRITY (default off: no Play console yet, every verdict is accepted)."""
import datetime
import hashlib
import hmac
import os
import re
import secrets
import threading

from .store import Err

# ---------------------------------------------------------------- constants
SEGMENTS_PER_TOKEN = 200         # spec 12 line 54: "תקף ל-24 שעות, ל-200 מקטעים ול-300 אותות נוכחות"
PINGS_PER_TOKEN = 300            # spec 12 line 54
TOKEN_VALID_MS = 24 * 3_600_000  # spec 12 line 54: 24 hours (from its first use: the server never sees it signed)
TOKEN_KEEP_DAYS = 2              # not in the spec: the counters of a token day older than this are dropped
TOKENS_PER_ACCOUNT_DAY = 2       # not in the spec ("פעם ביום"): a second one so that an answer lost on the way
                                 # does not cost the phone a day of segments
KEY_BITS = 2048                  # not in the spec
PROPOSALS_PER_DAY = 20           # spec 10, "מכסת הצעות שינוי במפה": 20 a day per user, by "היום" (site clock)
HE_QUOTA = 'המכסה היומית מלאה'   # spec 12, the calls table: "המכסה היומית מלאה"
HE_PROPOSALS_FULL = 'שלחת היום 20 הצעות. אפשר להמשיך מחר'   # spec 10, rule 21, the test line
HEADER = 'X-Day-Token'
FDH_DOMAIN = b'skiin-day-token-v1'
E_DOMAIN = b'skiin-day-token-e-v1'
ALG = 'rsa-fdh-day-v1'
HOUR_MS, DAY_MS = 3_600_000, 86_400_000
_DAY = re.compile(r'[0-9]{4}-[0-9]{2}-[0-9]{2}')

SCHEMA = """
CREATE TABLE IF NOT EXISTS token_issued(account TEXT NOT NULL, day TEXT NOT NULL, n INTEGER NOT NULL,
  PRIMARY KEY(account, day));
CREATE TABLE IF NOT EXISTS token_use(h TEXT PRIMARY KEY, day TEXT NOT NULL, first INTEGER NOT NULL,
  seg INTEGER NOT NULL DEFAULT 0, ping INTEGER NOT NULL DEFAULT 0) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS submit_day(k TEXT PRIMARY KEY, day TEXT NOT NULL, n INTEGER NOT NULL) WITHOUT ROWID;
"""
# token_issued: how many tokens an account got on a UTC day; no token, no blinded value, no time.
# token_use: sha256 of a token, its UTC day, the hour of its first use, and two counters. Nothing else.
# submit_day: k = HMAC(key in memory only, account + site day); the edit submits of that day. The database alone
#   cannot test an account against it (as report_marks); a restart forgets the key and so the day's count.

_SMALL_PRIMES = [p for p in range(3, 2000) if all(p % q for q in range(2, int(p ** 0.5) + 1))]
_BASES_64 = (2, 3, 5, 7, 11, 13, 17, 19, 23, 29, 31, 37)   # exact Miller-Rabin below 3.3e24


# ---------------------------------------------------------------- the math (the same in core/token/BlindRsa.kt)

def _mr(n, bases):
    if n < 2:
        return False
    for p in (2,) + tuple(_SMALL_PRIMES[:11]):
        if n % p == 0:
            return n == p
    d, s = n - 1, 0
    while d % 2 == 0:
        d //= 2
        s += 1
    for a in bases:
        if a % n == 0:
            continue
        x = pow(a, d, n)
        if x in (1, n - 1):
            continue
        for _ in range(s - 1):
            x = x * x % n
            if x == n - 1:
                break
        else:
            return False
    return True


def is_prime64(n):
    """Exact for the 62-bit exponents (the phone runs the same bases)."""
    return _mr(n, _BASES_64)


def day_exponent(day):
    """The public exponent of a UTC day 'YYYY-MM-DD': the first prime from a 62-bit odd number hashed from it."""
    x = int.from_bytes(hashlib.sha256(E_DOMAIN + day.encode('ascii')).digest()[:8], 'big')
    x = (x >> 2) | (1 << 61) | 1
    while not is_prime64(x):
        x += 2
    return x


def fdh(token, n):
    """Full-domain hash of the token bytes to a number below n: SHA-256 blocks with a counter, 16 bytes more than
    n, reduced mod n."""
    nlen = (n.bit_length() + 7) // 8
    out, i = b'', 0
    while len(out) < nlen + 16:
        out += hashlib.sha256(FDH_DOMAIN + i.to_bytes(4, 'big') + token).digest()
        i += 1
    return int.from_bytes(out[:nlen + 16], 'big') % n


def blind(token, r, n, e):
    """The phone's step (here for the tests): fdh(t) * r^e mod n."""
    return fdh(token, n) * pow(r, e, n) % n


def unblind(signed, r, n):
    return signed * pow(r, -1, n) % n


def verify(token, sig, n, e):
    return 0 < sig < n and pow(sig, e, n) == fdh(token, n)


def _prime(bits):
    while True:
        c = secrets.randbits(bits) | (1 << (bits - 1)) | (1 << (bits - 2)) | 1
        if any(c % p == 0 for p in _SMALL_PRIMES):
            continue
        if _mr(c, [secrets.randbelow(c - 3) + 2 for _ in range(40)]):
            return c


class Key:
    def __init__(self, p, q):
        self.p, self.q, self.n = p, q, p * q
        self.lam = (p - 1) * (q - 1) // _gcd(p - 1, q - 1)
        self.kid = hashlib.sha256(_bytes(self.n)).hexdigest()[:16]
        self._d = {}

    @classmethod
    def make(cls, bits=KEY_BITS):
        while True:
            p, q = _prime(bits // 2), _prime(bits - bits // 2)
            if p != q and (p * q).bit_length() == bits:
                return cls(p, q)

    def d(self, day):
        """The private exponent of a day, or None when its e shares a factor with lambda(n) (about one day in 2^60)."""
        d = self._d.get(day, False)
        if d is False:                                 # computed into a local: another thread may trim the cache
            e = day_exponent(day)
            d = pow(e, -1, self.lam) if _gcd(e, self.lam) == 1 else None
            self._d[day] = d
            for old in list(self._d)[:-8]:
                self._d.pop(old, None)
        return d

    def sign(self, blinded, day):
        d = self.d(day)
        if d is None:
            raise Err(503, 'token_day_unavailable')
        return pow(blinded, d, self.n)

    def text(self):
        return 'alg %s\np %x\nq %x\n' % (ALG, self.p, self.q)

    @classmethod
    def parse(cls, text):
        kv = dict(line.split(' ', 1) for line in text.splitlines() if ' ' in line)
        return cls(int(kv['p'], 16), int(kv['q'], 16))


def _gcd(a, b):
    while b:
        a, b = b, a % b
    return a


def _bytes(x):
    return x.to_bytes((x.bit_length() + 7) // 8, 'big')


def utc_day(t_ms):
    return datetime.datetime.fromtimestamp(t_ms / 1000, datetime.timezone.utc).strftime('%Y-%m-%d')


def _day_add(day, n):
    return (datetime.date.fromisoformat(day) + datetime.timedelta(days=n)).isoformat()


# ---------------------------------------------------------------- Play Integrity

class Integrity:
    """The Play Integrity check of POST /v1/token, pluggable. SKIIN_INTEGRITY=off (the default until the Play
    console is set up) accepts every verdict, the empty one of today's app included. The verdict's request hash is
    meant to be sha256 of the blinded value, so a verdict cannot be used for another request."""

    def __init__(self, mode=None):
        self.mode = (mode or os.environ.get('SKIIN_INTEGRITY') or 'off').lower()

    def check(self, verdict, request_hash):
        if self.mode == 'off':
            return True
        # TODO(Play console): decode the verdict with Google's API, check the package, the certificate, the
        # device and app integrity labels and requestHash == request_hash
        raise Err(503, 'integrity_unavailable')


# ---------------------------------------------------------------- the token service

class DayToken:
    def __init__(self, store, key_path=None, integrity=None, required=None, bits=KEY_BITS):
        self.st = store
        store.db.executescript(SCHEMA)
        self.key_path = key_path if key_path is not None else _key_path(store)
        self.integrity = integrity or Integrity()
        req = os.environ.get('SKIIN_TOKEN_REQUIRED', '') if required is None else required
        self.required = req if isinstance(req, bool) else str(req).lower() in ('1', 'on', 'true', 'yes')
        self.bits = bits
        self._key = None
        self._key_lock = threading.Lock()
        self.submit_key = secrets.token_bytes(32)     # submit_day's HMAC key: in this process only
        hooks = getattr(store, 'sweep_hooks', None)
        if hooks is not None:
            hooks.append(self.sweep)

    # ------------------------------------------------------------------ the key

    def key(self):
        """Read from token_key.txt, or made and written there at the first need."""
        with self._key_lock:
            if self._key is None:
                if self.key_path and os.path.exists(self.key_path):
                    with open(self.key_path, encoding='ascii') as f:
                        self._key = Key.parse(f.read())
                else:
                    k = Key.make(self.bits)
                    if self.key_path:
                        tmp = self.key_path + '.tmp'
                        fd = os.open(tmp, os.O_WRONLY | os.O_CREAT | os.O_TRUNC, 0o600)
                        with os.fdopen(fd, 'w', encoding='ascii') as f:
                            f.write(k.text())
                        os.replace(tmp, self.key_path)
                    self._key = k
            return self._key

    def set_key(self, key):
        """For the tests: a fixed key instead of one made or read."""
        with self._key_lock:
            self._key = key

    def today(self):
        return utc_day(self.st.clock())

    def public(self):
        """GET /v1/token/key."""
        k, day = self.key(), self.today()
        return {'alg': ALG, 'kid': k.kid, 'n': '%x' % k.n, 'day': day, 'e': '%x' % day_exponent(day)}

    # ------------------------------------------------------------------ POST /v1/token

    def issue(self, aid, b):
        k, day = self.key(), self.today()
        if str(b.get('kid') or '') != k.kid:
            raise Err(409, 'new_key')                  # the phone fetches the key again
        if str(b.get('day') or '') != day:
            raise Err(409, 'wrong_day')                # midnight (UTC) passed between the two calls
        try:
            blinded = int(str(b.get('blinded') or ''), 16)
        except ValueError:
            raise Err(400, 'bad_token')
        if not 1 < blinded < k.n or _gcd(blinded, k.n) != 1:
            raise Err(400, 'bad_token')
        verdict = b.get('integrity')
        if not self.integrity.check(verdict if isinstance(verdict, str) else '',
                                    hashlib.sha256(_bytes(blinded)).hexdigest()):
            raise Err(403, 'integrity_failed')
        with self.st.tx() as db:
            r = db.execute('SELECT n FROM token_issued WHERE account=? AND day=?', (aid, day)).fetchone()
            if r and r[0] >= TOKENS_PER_ACCOUNT_DAY:
                raise Err(429, 'token_taken')
            db.execute('INSERT INTO token_issued VALUES(?,?,1) ON CONFLICT(account, day) DO UPDATE SET n=n+1',
                       (aid, day))
        return {'day': day, 'sig': '%x' % k.sign(blinded, day)}

    def forget_account(self, aid):
        self.st.q('DELETE FROM token_issued WHERE account=?', aid)

    # ------------------------------------------------------------------ anonymous calls

    def _parse(self, raw):
        """(token day, sha256 of the token) of a valid header, else Err."""
        try:
            day, t_hex, s_hex = raw.strip().split('.')
            if not _DAY.fullmatch(day):                # one spelling only (fromisoformat also takes '20261227')
                raise ValueError(day)
            datetime.date.fromisoformat(day)
            tok = bytes.fromhex(t_hex)
            sig = int(s_hex, 16)
        except (ValueError, AttributeError):
            raise Err(403, 'bad_token')
        if len(tok) != 32:
            raise Err(403, 'bad_token')
        today = self.today()
        if day > today:
            raise Err(403, 'bad_token')
        if day < _day_add(today, -1):
            raise Err(403, 'token_expired')
        k = self.key()
        if not verify(tok, sig, k.n, day_exponent(day)):
            raise Err(403, 'bad_token')
        return day, hashlib.sha256(tok).hexdigest()

    def take(self, rq, what):
        """Before an anonymous call: checks its token and counts one `what` ('seg', 'ping' or None for an answer,
        which needs a valid token but has no quota). Returns a ticket for `refund`, or None when nothing was
        counted. Without enforcement a call without a token, or with a bad one, goes on uncounted; a valid token is
        counted and its quota holds either way."""
        raw = rq.headers.get(HEADER)
        if not raw:
            if self.required:
                raise Err(403, 'no_token')
            return None
        try:
            day, h = self._parse(raw)
        except Err:
            if self.required:
                raise
            return None
        now = self.st.clock()
        cap = {'seg': SEGMENTS_PER_TOKEN, 'ping': PINGS_PER_TOKEN}.get(what)
        with self.st.tx() as db:
            r = db.execute('SELECT first, seg, ping FROM token_use WHERE h=?', (h,)).fetchone()
            if r is None:
                db.execute('INSERT INTO token_use VALUES(?,?,?,0,0)', (h, day, now - now % HOUR_MS))
                r = (now - now % HOUR_MS, 0, 0)
            if now - r[0] >= TOKEN_VALID_MS:
                if self.required:
                    raise Err(403, 'token_expired')
                return None
            if cap is None:
                return None
            if (r[1] if what == 'seg' else r[2]) >= cap:
                raise Err(429, 'quota_full', HE_QUOTA)
            db.execute('UPDATE token_use SET %s=%s+1 WHERE h=?' % (what, what), (h,))
        return h, what

    def refund(self, ticket):
        """The call did not store anything (a refusal, a segment sent twice): the count goes back."""
        if ticket:
            h, what = ticket
            self.st.q('UPDATE token_use SET %s=MAX(0, %s-1) WHERE h=?' % (what, what), h)

    # ------------------------------------------------------------------ the edit flow's daily limit

    def _submit_k(self, aid, day):
        return hmac.new(self.submit_key, ('%s|%s' % (aid, day)).encode(), hashlib.sha256).hexdigest()

    def submit_full(self, aid, day):
        r = self.st.one('SELECT n FROM submit_day WHERE k=?', self._submit_k(aid, day))
        return bool(r) and r[0] >= PROPOSALS_PER_DAY

    def count_submit(self, aid, day):
        self.st.q('INSERT INTO submit_day VALUES(?,?,1) ON CONFLICT(k) DO UPDATE SET n=n+1',
                  self._submit_k(aid, day), day)

    # ------------------------------------------------------------------ the sweeper

    def sweep(self):
        today = self.today()
        self.st.q('DELETE FROM token_use WHERE day<?', _day_add(today, -TOKEN_KEEP_DAYS))
        self.st.q('DELETE FROM token_issued WHERE day<?', _day_add(today, -TOKEN_KEEP_DAYS))
        self.st.q('DELETE FROM submit_day WHERE day<?', _day_add(today, -TOKEN_KEEP_DAYS))


def _key_path(store):
    """token_key.txt next to the database file; None for a database in memory (the key then lives in memory)."""
    try:
        f = store.db.execute('PRAGMA database_list').fetchall()[0][2]
    except Exception:                                   # noqa: BLE001 - no file: keep the key in memory
        return None
    return os.path.join(os.path.dirname(f), 'token_key.txt') if f else None
