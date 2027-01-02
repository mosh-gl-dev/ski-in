"""Moving an account to another phone by a transfer code (spec 11, "החשבון שלי": "העברה לטלפון חדש" and "העברה
מטלפון ישן"; spec 10, rules 1 and 4 and the constants "אורך קוד העברה" 8, "תוקף קוד העברה" 10 minutes, one use).

The old phone asks for a code and shows it, as digits and as a QR of `skiin://move?code=<8 digits>` (the QR is the
same code, so the server knows nothing about it). The new phone sends the code twice: first to see whose account it
is ("נמצא החשבון של [שם]. N ימי גלישה"), then, after "העבר לטלפון הזה", to take it. Taking it ends the code.

The server keeps only the hash of an account's token (skiin/store.py), so the token itself cannot be handed over:
the new phone gets a fresh one and the old one stops working at once. That is also what rule 1 asks ("חשבון פעיל
בטלפון אחד בכל רגע, והעברה לטלפון אחר מנתקת את הקודם"). The old phone then gets 401 on every call; it asks
`/v1/move/state` with its dead token to tell "החשבון עבר לטלפון אחר" from an account that was deleted.

Codes live in memory only (10 minutes; a restart ends them, and the phone asks for a new one). A code is never
logged: it travels in the body, and the log has the hour, the path and the result only (web.py). The network address
of a wrong guess is held in memory for 10 minutes and written nowhere.

Not here: identifying the account by the recovery phone number (an SMS code). It needs an outside SMS provider.
"""
import hmac
import secrets
import sqlite3
import threading

from . import store as store_mod
from .store import Err

CODE_DIGITS = 8                     # spec 10, "אורך קוד העברה"
CODE_MS = 10 * 60_000               # spec 10, "תוקף קוד העברה"
DEAD_MS = 10 * 60_000               # not in the spec: a code that ended is remembered this long, to answer "הקוד פג"
WRONG_TRIES = 5                     # not in the spec: wrong codes from one network address...
WRONG_MS = 10 * 60_000              # ...in this long; then 429 until the oldest of them is this old
CODES_PER_ACCOUNT = 10              # not in the spec: new codes one account may ask for in 10 minutes
MOVED_KEEP_MS = 90 * 86_400_000     # not in the spec: how long the old phone can still learn that the account moved
IPS_MAX = 50_000                    # the wrong-guess memory never grows past this many addresses
URI = 'skiin://move?code=%s'        # what the QR on the old phone holds

HE_EXPIRED = 'הקוד פג. צור קוד חדש'                       # spec 11 and rule 4: ended, or used once
HE_WRONG = 'הקוד לא נמצא. בדוק את הספרות ונסה שוב'          # not in the spec
HE_BLOCKED = 'יותר מדי ניסיונות. נסה שוב בעוד 10 דקות'       # not in the spec
HE_MANY = 'יותר מדי קודים. נסה שוב בעוד 10 דקות'            # not in the spec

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


class Handover:
    def __init__(self, store, hub=None, log=print):
        self.st, self.hub, self.log = store, hub, log
        self.lock = threading.Lock()       # the memory below. Taken after the store's lock when both are, never before
        self.codes = {}                    # account -> (code, expires)
        self.dead = {}                     # code -> forgotten at (used, replaced or run out)
        self.wrong = {}                    # network address -> [times of wrong codes]
        self.asked = {}                    # account -> [times a code was made]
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

    # ------------------------------------------------------------------ the old phone

    def new_code(self, aid):
        """A new code of the account; the one it had ends. Returns (code, expires in ms)."""
        now = self.st.clock()
        with self.lock:
            self._expire(now)
            made = [t for t in self.asked.get(aid, ()) if t > now - CODE_MS]
            if len(made) >= CODES_PER_ACCOUNT:
                raise Err(429, 'too_many', HE_MANY)
            self.asked[aid] = made + [now]
            old = self.codes.pop(aid, None)
            if old:
                self.dead[old[0]] = now + DEAD_MS
            live = {c for c, _ in self.codes.values()}
            while True:
                code = ''.join(secrets.choice('0123456789') for _ in range(CODE_DIGITS))
                if code not in live and code not in self.dead:
                    break
            self.codes[aid] = (code, now + CODE_MS)
            return code, now + CODE_MS

    def h_code(self, rq):
        code, exp = self.new_code(rq.aid)
        return 200, {'code': code, 'expires': exp, 'valid_s': CODE_MS // 1000, 'uri': URI % code}

    # ------------------------------------------------------------------ the new phone

    def _expire(self, now):
        """Under self.lock: codes whose time is up become dead ones, and what is too old is forgotten."""
        for aid in [a for a, (_, exp) in self.codes.items() if exp <= now]:
            self.dead[self.codes.pop(aid)[0]] = now + DEAD_MS
        for c in [c for c, until in self.dead.items() if until <= now]:
            del self.dead[c]

    def _match(self, code, ip, take):
        """The account of a live code. Every live code is compared, each in constant time, so the time taken says
        nothing about the digits. A wrong or ended code counts against the address; 5 in 10 minutes block it.
        `take`: the code ends here (its one use)."""
        now = self.st.clock()
        probe = code.encode('ascii')
        with self.lock:
            self._expire(now)
            tries = [t for t in self.wrong.get(ip, ()) if t > now - WRONG_MS]
            if len(tries) >= WRONG_TRIES:
                self.wrong[ip] = tries
                raise Err(429, 'blocked', HE_BLOCKED)
            found = None
            for aid, (c, _) in self.codes.items():
                if hmac.compare_digest(c.encode('ascii'), probe):
                    found = aid
            if found is None:
                was = False
                for c in self.dead:
                    if hmac.compare_digest(c.encode('ascii'), probe):
                        was = True
                if len(self.wrong) >= IPS_MAX and ip not in self.wrong:
                    self.wrong.clear()             # never reached in real use; memory stays bounded under a flood
                self.wrong[ip] = tries + [now]
                if was:
                    raise Err(410, 'expired', HE_EXPIRED)
                raise Err(404, 'not_found', HE_WRONG)
            if take:
                self.dead[self.codes.pop(found)[0]] = now + DEAD_MS
            return found

    def _days(self, aid):
        try:
            return self.st.one('SELECT COUNT(*) FROM backup_days WHERE account=?', aid)[0]
        except sqlite3.OperationalError:           # no backup table in this store
            return 0

    def h_find(self, rq):
        """Whose account the code is of, for the confirmation on the new phone. The code stays live."""
        aid = self._match(clean_code(rq.json().get('code')), rq.ip, take=False)
        r = self.st.one('SELECT name FROM accounts WHERE id=?', aid)
        if not r:
            raise Err(410, 'expired', HE_EXPIRED)
        return 200, {'name': r[0], 'days': self._days(aid)}

    def claim(self, code, ip, lang=None, app_version=None):
        """The move itself. Returns (account, new token, its group or None)."""
        st = self.st
        with st.lock:                              # the code's end and the token's change: nothing in between
            aid = self._match(code, ip, take=True)
            token = secrets.token_urlsafe(32)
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
            gid = st.group_of(aid)
        return aid, token, gid

    def h_claim(self, rq):
        b = rq.json()
        aid, token, gid = self.claim(clean_code(b.get('code')), rq.ip, b.get('lang'), b.get('app'))
        if gid and self.hub is not None:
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
            old = self.codes.pop(aid, None)
            if old:
                self.dead[old[0]] = self.st.clock() + DEAD_MS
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
