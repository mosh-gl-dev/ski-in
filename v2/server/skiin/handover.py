"""Moving an account to another phone by a transfer code (spec 11, "החשבון שלי": "העברה לטלפון חדש" and "העברה
מטלפון ישן"; spec 10, rules 1 and 4 and the constants "אורך קוד העברה" 8, "תוקף קוד העברה" 10 minutes, one use).

The old phone asks for a code and shows it, as digits and as a QR of `skiin://move?code=<8 digits>` (the QR is the
same code, so the server knows nothing about it). The new phone sends the code twice: first to see whose account it
is ("נמצא החשבון של [שם]. N ימי גלישה"), then, after "העבר לטלפון הזה", to take it. Taking it ends the code.

The server keeps only the hash of an account's token (skiin/store.py), so the token itself cannot be handed over:
the new phone gets a fresh one and the old one stops working at once. That is also what rule 1 asks ("חשבון פעיל
בטלפון אחד בכל רגע, והעברה לטלפון אחר מנתקת את הקודם"). The old phone then gets 401 on every call; it asks
`/v1/move/state` with its dead token to tell "החשבון עבר לטלפון אחר" from an account that was deleted.

A lost answer (not in the spec). The new token is only in the answer of the claim, and the server keeps its hash
only. So the new phone sends a random `secret` of its own with the claim, and a claim repeated with the same code and
the same secret, in the 10 minutes after the first, gets the same token again instead of "הקוד פג". That is not a
second use: only the phone that took the account knows the secret. The token of such a claim is derived from the
code, the secret and a key made at start, so nothing more than hashes is kept for it.

Codes live in memory only (10 minutes; a restart ends them, and the phone asks for a new one). They are held by a
keyed hash of the code, so a code is looked up in one step whatever the number of codes, and the time taken says
nothing about the digits. A code is never logged: it travels in the body, and the log has the hour, the path and the
result only (web.py). The network of a wrong guess is held in memory for 10 minutes and written nowhere.

Guessing (not in the spec): 5 wrong codes from one network in 10 minutes block it (an IPv6 network is its /64, which
is what one line or one server gets), and 60 wrong codes a minute from all networks together close `find` and `claim`
for everybody until the minute passes. The memory is bounded: 10,000 new codes in 10 minutes over all accounts.

Locks: the handover's own lock is held for a few dictionary steps only. It may be taken inside the store's lock
(never the other way round); a guess, right or wrong, is checked without the store's lock.

Not here: identifying the account by the recovery phone number (an SMS code). It needs an outside SMS provider.
"""
import base64
import collections
import hashlib
import heapq
import hmac
import ipaddress
import secrets
import sqlite3
import threading

from . import store as store_mod
from .store import Err

CODE_DIGITS = 8                     # spec 10, "אורך קוד העברה"
CODE_MS = 10 * 60_000               # spec 10, "תוקף קוד העברה"
DEAD_MS = 10 * 60_000               # not in the spec: a code that ended is remembered this long, to answer "הקוד פג"
#                                     and to give a claim that is repeated with its secret the same token again
WRONG_TRIES = 5                     # not in the spec: wrong codes from one network...
WRONG_MS = 10 * 60_000              # ...in this long; then 429 until the oldest of them is this old
WRONG_ALL = 60                      # not in the spec: wrong codes from all networks together...
WRONG_ALL_MS = 60_000               # ...in this long; then find and claim answer 429 busy to everybody
CODES_PER_ACCOUNT = 10              # not in the spec: new codes one account may ask for in 10 minutes
CODES_ALL = 10_000                  # not in the spec: new codes of all accounts in 10 minutes; bounds the memory
MOVED_KEEP_MS = 90 * 86_400_000     # not in the spec: how long the old phone can still learn that the account moved
IPS_MAX = 50_000                    # the wrong-guess memory never grows past this many networks
SECRET_MIN, SECRET_MAX = 16, 128    # the length of the new phone's `secret`
URI = 'skiin://move?code=%s'        # what the QR on the old phone holds

HE_EXPIRED = 'הקוד פג. צור קוד חדש'                       # spec 11 and rule 4: ended, or used once
HE_WRONG = 'הקוד לא נמצא. בדוק את הספרות ונסה שוב'          # not in the spec
HE_BLOCKED = 'יותר מדי ניסיונות. נסה שוב בעוד 10 דקות'       # not in the spec
HE_MANY = 'יותר מדי קודים. נסה שוב בעוד 10 דקות'            # not in the spec
HE_BUSY = 'השרת עמוס כרגע. נסה שוב בעוד כמה דקות'           # not in the spec

SCHEMA = """
CREATE TABLE IF NOT EXISTS moved_tokens(token_hash TEXT PRIMARY KEY, account TEXT NOT NULL, t INTEGER NOT NULL);
"""
# moved_tokens: the hash of a token that a move ended. It only answers /v1/move/state; it opens nothing.


def clean_code(v):
    """The 8 digits of what the phone sent (spaces and hyphens between them are fine), or 400 bad_code."""
    s = ''.join(c for c in str(v if v is not None else '') if c not in ' -\u00a0\u200f\u200e')
    if len(s) != CODE_DIGITS or not all(c in '0123456789' for c in s):
        raise Err(400, 'bad_code')
    return s


def clean_secret(v):
    """The new phone's secret of a claim: None when it sent none, else 16 to 128 printable ASCII characters, or 400
    bad_secret."""
    if v is None:
        return None
    if not isinstance(v, str) or not SECRET_MIN <= len(v) <= SECRET_MAX or not all(33 <= ord(c) <= 126 for c in v):
        raise Err(400, 'bad_secret')
    return v


def net_of(ip):
    """What wrong guesses are counted by: an IPv4 address as it is, and the /64 of an IPv6 address (one home line or
    one rented server has the whole /64, so its addresses are one guesser)."""
    s = str(ip if ip is not None else '').strip()
    try:
        a = ipaddress.ip_address(s.partition('%')[0])
    except ValueError:
        return s[:64]
    if a.version == 6:
        if a.ipv4_mapped is not None:
            return str(a.ipv4_mapped)
        return '%s/64' % ipaddress.ip_address(int(a) >> 64 << 64)
    return str(a)


class Handover:
    def __init__(self, store, hub=None, log=print):
        self.st, self.hub, self.log = store, hub, log
        # The memory below. Held for a few dictionary steps only; may be taken inside the store's lock, and the
        # store's lock is never taken inside it.
        self.lock = threading.Lock()
        self.key = secrets.token_bytes(32)  # of this run: codes are held by their keyed hash, and tokens derived
        self.live = {}                      # keyed hash of a code -> (account, expires)
        self.of = {}                        # account -> keyed hash of its live code
        # keyed hash of an ended code -> [forgotten at, account or None, hash of the claim's secret or None,
        # the claim is written in the database]. The last field is read and set under the store's lock.
        self.dead = {}
        self.heap = []                      # (time, n, 'l' or 'd', keyed hash): what runs out when
        self.n = 0
        self.wrong = collections.OrderedDict()  # network -> [times of wrong codes], the oldest network first
        self.wrong_all = collections.deque()    # times of the wrong codes of the last minute, of all networks
        self.asked = {}                     # account -> [times a code was made]
        self.made = collections.deque()     # times of the codes made in the last 10 minutes, of all accounts
        with store.lock:
            store.db.executescript(SCHEMA)
        store.delete_hooks.append(self._forget)
        store.sweep_hooks.append(self.sweep)

    def install(self, app):
        r = app.route
        r('POST', r'/v1/move/code', self.h_code)
        r('POST', r'/v1/move/find', self.h_find, auth=None)
        r('POST', r'/v1/move/claim', self.h_claim, auth=None)
        r('GET', r'/v1/move/state', self.h_state, auth=None)

    # ------------------------------------------------------------------ the memory (all under self.lock)

    def _k(self, code):
        return hmac.new(self.key, code.encode('ascii'), hashlib.sha256).digest()

    def _push(self, t, kind, k):
        self.n += 1
        heapq.heappush(self.heap, (t, self.n, kind, k))

    def _bury(self, k, now, aid=None, secret_hash=None):
        """The code ends: remembered for DEAD_MS as an ended one. Returns its entry."""
        e = self.dead[k] = [now + DEAD_MS, aid, secret_hash, False]
        self._push(e[0], 'd', k)
        return e

    def _end(self, aid, now):
        """The live code of the account, if it has one, ends."""
        k = self.of.pop(aid, None)
        if k is not None:
            del self.live[k]
            self._bury(k, now)

    def _expire(self, now):
        """Codes whose time is up become ended ones, and what is too old is forgotten. Only what ran out is
        touched: the heap has the earliest first."""
        h = self.heap
        while h and h[0][0] <= now:
            t, _, kind, k = heapq.heappop(h)
            if kind == 'l':
                e = self.live.get(k)
                if e is not None and e[1] == t:
                    del self.live[k]
                    if self.of.get(e[0]) == k:
                        del self.of[e[0]]
                    self._bury(k, now)
            else:
                e = self.dead.get(k)
                if e is not None and e[0] == t:
                    del self.dead[k]
        while self.made and self.made[0] <= now - CODE_MS:
            self.made.popleft()
        while self.wrong_all and self.wrong_all[0] <= now - WRONG_ALL_MS:
            self.wrong_all.popleft()

    # ------------------------------------------------------------------ the old phone

    def current(self, aid, token):
        """Is `token` the account's token of now. For a call that checked its token before a move and acts after it
        (web.py: the event line, the live point): asked under the store's lock, it is true until the move and false
        from it on."""
        if not token:
            return False
        r = self.st.one('SELECT token_hash FROM accounts WHERE id=?', aid)
        return r is not None and hmac.compare_digest(str(r[0]), _hash(token))

    def new_code(self, aid, token=None):
        """A new code of the account; the one it had ends. Returns (code, expires in ms).
        `token`: the token the call came with. The code is made only while it is still the account's, in one step
        with the look: a call of the old phone that finishes after the move gets 401, not a code."""
        st = self.st
        with st.lock:                              # a move changes the token under this lock
            if token is not None and not self.current(aid, token):
                raise Err(401, 'no_account')
            now = st.clock()
            with self.lock:
                self._expire(now)
                made = [t for t in self.asked.get(aid, ()) if t > now - CODE_MS]
                if len(made) >= CODES_PER_ACCOUNT:
                    raise Err(429, 'too_many', HE_MANY)
                if len(self.made) >= CODES_ALL:
                    raise Err(429, 'busy', HE_BUSY)
                self.asked[aid] = made + [now]
                self.made.append(now)
                self._end(aid, now)
                while True:
                    code = ''.join(secrets.choice('0123456789') for _ in range(CODE_DIGITS))
                    k = self._k(code)
                    if k not in self.live and k not in self.dead:
                        break
                self.live[k] = (aid, now + CODE_MS)
                self.of[aid] = k
                self._push(now + CODE_MS, 'l', k)
                return code, now + CODE_MS

    def h_code(self, rq):
        code, exp = self.new_code(rq.aid, rq.bearer())
        return 200, {'code': code, 'expires': exp, 'valid_s': CODE_MS // 1000, 'uri': URI % code}

    # ------------------------------------------------------------------ the new phone

    def _match(self, code, ip, take=False, secret_hash=None):
        """The account of a live code, and with `take` its entry as an ended code too: (account, entry or None).
        One look by the keyed hash of the code, so neither the number of codes nor the digits change the time taken.
        A wrong or ended code counts against the network (5 in 10 minutes block it) and against everybody (60 a
        minute close find and claim). `take`: the code ends here (its one use); a code that ended by a claim with
        this same secret is given again, which is that claim repeated and not a guess."""
        now = self.st.clock()
        k = self._k(code)
        net = net_of(ip)
        with self.lock:
            self._expire(now)
            tries = [t for t in self.wrong.get(net, ()) if t > now - WRONG_MS]
            if len(tries) >= WRONG_TRIES:
                self.wrong[net] = tries
                raise Err(429, 'blocked', HE_BLOCKED)
            if len(self.wrong_all) >= WRONG_ALL:
                raise Err(429, 'busy', HE_BUSY)
            e = self.live.get(k)
            if e is not None:
                if not take:
                    return e[0], None
                del self.live[k]
                self.of.pop(e[0], None)
                return e[0], self._bury(k, now, e[0], secret_hash)
            d = self.dead.get(k)
            if (take and d is not None and d[2] is not None and secret_hash is not None
                    and hmac.compare_digest(d[2], secret_hash)):
                return d[1], d
            # a wrong guess. A full memory drops its oldest network, never the blocks of all of them
            self.wrong.pop(net, None)
            while len(self.wrong) >= IPS_MAX:
                self.wrong.popitem(last=False)
            self.wrong[net] = tries + [now]
            self.wrong_all.append(now)
            if d is not None:
                raise Err(410, 'expired', HE_EXPIRED)
            raise Err(404, 'not_found', HE_WRONG)

    def _days(self, aid):
        try:
            return self.st.one('SELECT COUNT(*) FROM backup_days WHERE account=?', aid)[0]
        except sqlite3.OperationalError:           # no backup table in this store
            return 0

    def h_find(self, rq):
        """Whose account the code is of, for the confirmation on the new phone. The code stays live."""
        aid, _ = self._match(clean_code(rq.json().get('code')), rq.ip)
        r = self.st.one('SELECT name FROM accounts WHERE id=?', aid)
        if not r:
            raise Err(410, 'expired', HE_EXPIRED)
        return 200, {'name': r[0], 'days': self._days(aid)}

    def _token(self, aid, code, secret):
        """The token of a claim that came with a secret: the same for the same claim, so its repeat gets it again;
        nobody without this run's key can work it out."""
        m = hmac.new(self.key, b'token\0' + '\0'.join((aid, code, secret)).encode('utf-8'), hashlib.sha256)
        return base64.urlsafe_b64encode(m.digest()).rstrip(b'=').decode('ascii')

    def claim(self, code, ip, lang=None, app_version=None, secret=None):
        """The move itself. Returns (account, new token, its group or None)."""
        return self.claim_once(code, ip, lang, app_version, secret)[:3]

    def claim_once(self, code, ip, lang=None, app_version=None, secret=None):
        """As claim, with a fourth value: true when this call moved the account, false when it is the repeat of a
        claim that already did (same code, same secret), which changes nothing and gets that claim's token."""
        st = self.st
        sh = None if secret is None else hashlib.sha256(secret.encode('utf-8')).digest()
        aid, entry = self._match(code, ip, take=True, secret_hash=sh)     # the code ends here, whatever comes next
        token = secrets.token_urlsafe(32) if secret is None else self._token(aid, code, secret)
        with st.lock:
            if entry[3]:
                # the repeat of a finished claim: its token again, unless the account has moved on or is gone
                r = st.db.execute('SELECT token_hash FROM accounts WHERE id=?', (aid,)).fetchone()
                if not r or not hmac.compare_digest(str(r[0]), store_mod._hash(token)):
                    raise Err(410, 'expired', HE_EXPIRED)
                return aid, token, st.group_of(aid), False
            with st.tx():
                r = st.db.execute('SELECT token_hash FROM accounts WHERE id=?', (aid,)).fetchone()
                if not r:                          # deleted since the code was made
                    raise Err(410, 'expired', HE_EXPIRED)
                now = st.clock()
                # the old phone is out: its token opens nothing, no push goes to it, its last point leaves the map
                st.db.execute('UPDATE accounts SET token_hash=?, push=NULL, last_seen=? WHERE id=?',
                              (store_mod._hash(token), now, aid))
                st.db.execute('INSERT OR REPLACE INTO moved_tokens VALUES(?,?,?)', (r[0], aid, now))
                st.db.execute('DELETE FROM live WHERE account=?', (aid,))
                st.db.execute('DELETE FROM floor WHERE account=?', (aid,))
                if lang is not None:
                    st.db.execute('UPDATE accounts SET lang=? WHERE id=?', (str(lang)[:8], aid))
                if app_version is not None:
                    st.db.execute('UPDATE accounts SET app=? WHERE id=?', (str(app_version)[:32], aid))
            entry[3] = True
            with self.lock:                        # a code the old phone asked for in between ends with its token
                self._end(aid, st.clock())
            gid = st.group_of(aid)
        return aid, token, gid, True

    def h_claim(self, rq):
        b = rq.json()
        aid, token, gid, moved = self.claim_once(clean_code(b.get('code')), rq.ip, b.get('lang'), b.get('app'),
                                                 clean_secret(b.get('secret')))
        if moved and gid and self.hub is not None:
            self.hub.kick(gid, aid)                # the old phone's open event line ends
            self.hub.send(gid, 'gone', {'member': aid})    # its point leaves the others' maps (still a member)
        return 200, {'account': aid, 'token': token}       # the shape of POST /v1/account

    # ------------------------------------------------------------------ the old phone, afterwards

    def moved(self, token):
        return bool(token) and self.st.one('SELECT 1 FROM moved_tokens WHERE token_hash=?', _hash(token)) is not None

    def h_state(self, rq):
        """For a phone whose calls get 401: `moved` true when its token was ended by a move to another phone."""
        return 200, {'moved': self.moved(rq.bearer())}

    # ------------------------------------------------------------------ keeping

    def _forget(self, aid):
        """The account is deleted (inside the store's transaction): its code and the marks of its moves go too."""
        self.st.db.execute('DELETE FROM moved_tokens WHERE account=?', (aid,))
        with self.lock:
            self._end(aid, self.st.clock())
            self.asked.pop(aid, None)

    def sweep(self):
        """A step of the minute sweep: what ran out leaves the memory, and old marks of moves leave the table."""
        now = self.st.clock()
        with self.lock:
            self._expire(now)
            for d in (self.wrong, self.asked):
                for k in [k for k, ts in d.items() if not any(t > now - WRONG_MS for t in ts)]:
                    del d[k]
        self.st.q('DELETE FROM moved_tokens WHERE t<?', now - MOVED_KEEP_MS)


def _hash(token):
    """The store's hash of a token; a token that is not ASCII is nobody's."""
    try:
        return store_mod._hash(token)
    except UnicodeEncodeError:
        return ''
