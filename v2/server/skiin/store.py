"""Everything the server keeps, in one SQLite file, and the rules of spec 12 that decide what is kept and for how long.

Three kinds of location data never meet: the live point for a group (one row per member, the last one only), the
anonymous presence beacons (site + a daily id, no account) and nothing else yet. No table links them.
"""
import datetime
import hashlib
import json
import secrets
import sqlite3
import threading
import time
import traceback

GROUP_MAX = 12                   # spec 10, rule 3
INVITE_DAYS = 7
INVITE_ALPHABET = 'ABCDEFGHJKLMNPQRSTUVWXYZ23456789'   # 6 characters, nothing that reads as another
NAME_MIN, NAME_MAX = 2, 16
GROUP_NAME_MIN, GROUP_NAME_MAX = 2, 24
AVATAR_VALUES = 9
AVATAR_VALUES_MAX = 16          # room for rows added later (a snowboard, spec 05): older phones read the first 9
VOICE_MAX_MS = 30_000
VOICE_KEEP_MS = 24 * 3600_000
FLOOR_MS = 35_000
WRONG_CODE_TRIES = 5
WRONG_CODE_BLOCK_MS = 15 * 60_000
PRESENCE_NOW_MS = 10 * 60_000    # "גולשים עכשיו": a beacon in the last 10 minutes
PRESENCE_MIN_GAP_MS = 4 * 60_000 # the phone sends every 5 minutes; faster is not counted again
DOINGS = ('lift', 'ski', 'stand', 'walk', 'eat', 'unknown')
DORMANT_MONTHS = 24              # spec 10, "מחיקת חשבון לא פעיל": 24 months, by the calendar

SCHEMA = """
CREATE TABLE IF NOT EXISTS accounts(
  id TEXT PRIMARY KEY, token_hash TEXT UNIQUE NOT NULL, created INTEGER NOT NULL, lang TEXT, app TEXT,
  name TEXT, avatar TEXT, hidden INTEGER NOT NULL DEFAULT 0, walkie INTEGER NOT NULL DEFAULT 1,
  push TEXT, push_kinds TEXT, last_seen INTEGER, removed_from TEXT);
CREATE TABLE IF NOT EXISTS groups(
  id TEXT PRIMARY KEY, name TEXT NOT NULL, admin TEXT NOT NULL, created INTEGER NOT NULL,
  invite TEXT UNIQUE, invite_exp INTEGER);
CREATE TABLE IF NOT EXISTS members(account TEXT PRIMARY KEY, grp TEXT NOT NULL, joined INTEGER NOT NULL);
CREATE INDEX IF NOT EXISTS members_grp ON members(grp);
CREATE TABLE IF NOT EXISTS live(
  account TEXT PRIMARY KEY, grp TEXT NOT NULL, lat REAL NOT NULL, lon REAL NOT NULL, alt REAL, t INTEGER NOT NULL,
  doing TEXT NOT NULL, site TEXT NOT NULL, day TEXT NOT NULL, recv INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS voice(
  grp TEXT PRIMARY KEY, id TEXT NOT NULL, sender TEXT NOT NULL, t INTEGER NOT NULL, ms INTEGER NOT NULL,
  mime TEXT NOT NULL, data BLOB NOT NULL);
CREATE TABLE IF NOT EXISTS floor(grp TEXT PRIMARY KEY, account TEXT NOT NULL, until INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS presence(site TEXT NOT NULL, pid TEXT NOT NULL, day TEXT NOT NULL, hour INTEGER NOT NULL,
  t INTEGER NOT NULL, PRIMARY KEY(site, day, pid, hour));
CREATE TABLE IF NOT EXISTS presence_day(site TEXT NOT NULL, day TEXT NOT NULL, hour INTEGER NOT NULL, n INTEGER NOT NULL,
  PRIMARY KEY(site, day, hour));
CREATE TABLE IF NOT EXISTS proposals(
  id TEXT PRIMARY KEY, account TEXT NOT NULL, site TEXT NOT NULL, say TEXT NOT NULL, batch TEXT NOT NULL,
  weight INTEGER NOT NULL, t INTEGER NOT NULL, status TEXT NOT NULL);
CREATE INDEX IF NOT EXISTS proposals_account ON proposals(account, t);
CREATE TABLE IF NOT EXISTS seen_items(id TEXT PRIMARY KEY, t INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS wrong_codes(account TEXT PRIMARY KEY, n INTEGER NOT NULL, until INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS admin_log(t INTEGER NOT NULL, ip TEXT, what TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS partner_points(account TEXT NOT NULL, item TEXT NOT NULL, site TEXT NOT NULL,
  points INTEGER NOT NULL, status TEXT NOT NULL, t INTEGER NOT NULL, PRIMARY KEY(account, item));
"""
# hour = -1 in presence_day holds the number of different skiers of the whole day.
# partner_points: 30 per published change to each proposer (spec 12), written by skiin/mapqueue.py with status
# 'todo' until the partner programme exists (TODO: points, the push). Deleted with the account.


class Err(Exception):
    """A refusal the app shows or acts on: HTTP status, a stable code, and the Hebrew text of the spec if any."""

    def __init__(self, status, code, he=''):
        super().__init__(code)
        self.status, self.code, self.he = status, code, he


def now_ms():
    return int(time.time() * 1000)


def months_back(t_ms, months):
    """The same day and hour of the month `months` earlier (UTC); the month's last day when it has no such day."""
    d = datetime.datetime.fromtimestamp(t_ms / 1000, datetime.timezone.utc)
    m = d.year * 12 + d.month - 1 - months
    y, mo = m // 12, m % 12 + 1
    last = (datetime.date(y + mo // 12, mo % 12 + 1, 1) - datetime.timedelta(days=1)).day
    return int(d.replace(year=y, month=mo, day=min(d.day, last)).timestamp() * 1000)


def _hash(token):
    return hashlib.sha256(token.encode('ascii')).hexdigest()


def clean_name(s, lo, hi, plain=False):
    """`plain`: a display name (spec 05, "שם תצוגה"): letters, digits, space and hyphen only. It is shown to the
    group and beside public contributions, so nothing else (markup, control characters, symbols) is stored."""
    s = ' '.join(str(s or '').split())
    if not lo <= len(s) <= hi:
        raise Err(400, 'bad_name')
    # the apostrophe and the Hebrew geresh too (ג'ו, צ׳רלי): the same three marks as AvatarRules.NAME_MARKS on the phone
    if plain and not all(c.isalpha() or c.isdecimal() or c in " -'\u2019\u05f3" for c in s):
        raise Err(400, 'bad_name')
    return s


class Store:
    def __init__(self, path, catalog, clock=now_ms):
        self.db = sqlite3.connect(path, check_same_thread=False, isolation_level=None)
        self.db.execute('PRAGMA journal_mode=WAL')
        # what is deleted is overwritten in the file, not only unlinked: a deleted account, backup or live point must
        # not stay readable in the file or in a copy of it (spec 12, "מחיקה"; see `compact`)
        self.db.execute('PRAGMA secure_delete=ON')
        self.db.executescript(SCHEMA)
        self._add_column('accounts', 'avatar_t', 'INTEGER')   # when the phone saved the avatar (spec 05: later wins)
        self.lock = threading.RLock()
        self.cat = catalog
        self.clock = clock
        self.sweep_hooks = []          # more steps of the minute sweep (skiin/mapfacts.py: the map rules)
        # steps before a proposal is stored: (account, site, batch, weight) -> the batch left to store, or None for
        # nothing (skiin/mapfacts.py takes out "סגור עכשיו" / "פתוח עכשיו": they are answers, not proposals)
        self.proposal_hooks = []
        # steps of an account's deletion, inside its transaction: (account) -> None (skiin/community.py: the items)
        self.delete_hooks = []

    def _add_column(self, table, column, kind):
        """A column added after the first release: older files get it on start, new ones too."""
        if column not in [r[1] for r in self.db.execute(f'PRAGMA table_info({table})')]:
            self.db.execute(f'ALTER TABLE {table} ADD COLUMN {column} {kind}')

    def q(self, sql, *a):
        with self.lock:
            return self.db.execute(sql, a).fetchall()

    def one(self, sql, *a):
        r = self.q(sql, *a)
        return r[0] if r else None

    def tx(self):
        return _Tx(self)

    # ------------------------------------------------------------------ accounts

    def create_account(self, lang='he', app=''):
        aid, token = secrets.token_hex(8), secrets.token_urlsafe(32)
        self.q('INSERT INTO accounts(id, token_hash, created, lang, app, last_seen) VALUES(?,?,?,?,?,?)',
               aid, _hash(token), self.clock(), str(lang)[:8], str(app)[:32], self.clock())
        return aid, token

    def account_of(self, token):
        if not token:
            return None
        # One step under the lock: a deletion (the dormant pass holds the lock over its recheck and the delete, see
        # App.daily) is either before it, and the token is unknown, or after it, and the recheck saw this call.
        # An id is returned only when its row took the call's time, never for an account deleted in between.
        with self.lock:
            r = self.db.execute('SELECT id FROM accounts WHERE token_hash=?', (_hash(token),)).fetchone()
            if not r:
                return None
            n = self.db.execute('UPDATE accounts SET last_seen=? WHERE id=?', (self.clock(), r[0])).rowcount
            return r[0] if n else None

    def me(self, aid):
        r = self.one('SELECT name, avatar, hidden, walkie, removed_from, avatar_t FROM accounts WHERE id=?', aid)
        g = self.group_of(aid)
        return {'account': aid, 'name': r[0], 'avatar': json.loads(r[1]) if r[1] else None, 'hidden': bool(r[2]),
                'walkie': bool(r[3]), 'group': g, 'removed_from': r[4], 'avatar_t': r[5]}

    def set_profile(self, aid, name=None, avatar=None, walkie=None, avatar_t=None):
        """Returns None, or {avatar, avatar_t} when the avatar sent is older than the one kept (spec 05: the later
        save wins), which is then left as it is and given back for the phone to take."""
        if avatar is not None:
            if not (isinstance(avatar, list) and AVATAR_VALUES <= len(avatar) <= AVATAR_VALUES_MAX
                    and all(isinstance(v, int) and not isinstance(v, bool) and 0 <= v < 64 for v in avatar)):
                raise Err(400, 'bad_avatar')
            if avatar_t is not None and (not isinstance(avatar_t, int) or isinstance(avatar_t, bool) or avatar_t < 0):
                raise Err(400, 'bad_avatar')
        if name is not None:
            self.q('UPDATE accounts SET name=? WHERE id=?', clean_name(name, NAME_MIN, NAME_MAX, plain=True), aid)
        newer = None
        if avatar is not None:
            # a phone clock ahead of the server's must not win for ever: no save is later than now
            t = min(avatar_t, self.clock()) if avatar_t is not None else self.clock()
            with self.lock:
                kept = self.one('SELECT avatar, avatar_t FROM accounts WHERE id=?', aid)
                if kept and kept[0] and kept[1] is not None and kept[1] > t:
                    newer = {'avatar': json.loads(kept[0]), 'avatar_t': kept[1]}
                else:
                    self.q('UPDATE accounts SET avatar=?, avatar_t=? WHERE id=?', json.dumps(avatar), t, aid)
        if walkie is not None:
            self.q('UPDATE accounts SET walkie=? WHERE id=?', 1 if walkie else 0, aid)
        return newer

    def set_push(self, aid, token, kinds):
        """token None: only the kinds change, the stored push address stays."""
        k = json.dumps([str(x)[:24] for x in (kinds or [])][:16])
        if token is None:
            self.q('UPDATE accounts SET push_kinds=? WHERE id=?', k, aid)
        else:
            self.q('UPDATE accounts SET push=?, push_kinds=? WHERE id=?', str(token)[:4096], k, aid)

    def delete_account(self, aid):
        """Spec 12, "מחיקה": the live point and the voice message at once, and everything linked to the account.
        Returns the group it left, so the caller can tell the others."""
        with self.lock:                                    # leaving the group and the rows: nothing in between
            g = self.group_of(aid)
            if g:
                self.leave(aid)
            with self.tx():
                for sql in ('DELETE FROM proposals WHERE account=?', 'DELETE FROM wrong_codes WHERE account=?',
                            'DELETE FROM partner_points WHERE account=?',
                            'DELETE FROM accounts WHERE id=?'):
                    self.db.execute(sql, (aid,))
                for hook in self.delete_hooks:
                    hook(aid)
        return g

    def dormant_accounts(self, only=None):
        """Spec 12, the account row: "חשבון בלי אמצעי שחזור, בלי גיבוי, בלי חברות בקבוצה, בלי נקודות ובלי רישום
        שותף, שלא היה פעיל 24 חודשים, נמחק". The ids without a call for 24 months, outside every group and without
        points. Activity is any account call (`account_of`). The backup is checked by the caller (skiin/mydata.py);
        the recovery phone number and the partner registration are not built yet: when they are, an account that
        has one must be left out here. `only`: the check of one account."""
        sql = ('SELECT id FROM accounts a WHERE COALESCE(a.last_seen, a.created) < ? '
               'AND NOT EXISTS(SELECT 1 FROM members m WHERE m.account = a.id) '
               'AND NOT EXISTS(SELECT 1 FROM partner_points p WHERE p.account = a.id)')
        cut = months_back(self.clock(), DORMANT_MONTHS)
        rows = self.q(sql, cut) if only is None else self.q(sql + ' AND a.id = ?', cut, only)
        return [r[0] for r in rows]

    def compact(self):
        """The pages of the write-ahead file go into the database file and the file is emptied, so what was deleted
        (and overwritten: secure_delete) is not left readable beside the database either. Once a day."""
        with self.lock:
            try:
                self.db.execute('PRAGMA wal_checkpoint(TRUNCATE)').fetchall()
            except sqlite3.OperationalError:               # busy: the next day's pass does it
                pass

    # ------------------------------------------------------------------ groups

    def group_of(self, aid):
        r = self.one('SELECT grp FROM members WHERE account=?', aid)
        return r[0] if r else None

    def _new_invite(self, gid):
        while True:
            code = ''.join(secrets.choice(INVITE_ALPHABET) for _ in range(6))
            if not self.one('SELECT 1 FROM groups WHERE invite=?', code):
                break
        exp = self.clock() + INVITE_DAYS * 86_400_000
        self.db.execute('UPDATE groups SET invite=?, invite_exp=? WHERE id=?', (code, exp, gid))
        return {'code': code, 'expires': exp}

    def create_group(self, aid, name):
        name = clean_name(name, GROUP_NAME_MIN, GROUP_NAME_MAX)
        if self.group_of(aid):
            raise Err(409, 'in_group')
        gid = secrets.token_hex(6)
        with self.tx():
            self.db.execute('INSERT INTO groups(id, name, admin, created) VALUES(?,?,?,?)', (gid, name, aid, self.clock()))
            self.db.execute('INSERT INTO members VALUES(?,?,?)', (aid, gid, self.clock()))
            self._new_invite(gid)
            self.db.execute('UPDATE accounts SET removed_from=NULL WHERE id=?', (aid,))
        return gid

    def invite(self, aid):
        gid = self._need_group(aid)
        with self.tx():
            return self._new_invite(gid)

    def _need_group(self, aid):
        g = self.group_of(aid)
        if not g:
            raise Err(409, 'no_group')
        return g

    def _code_group(self, aid, code):
        """The group of an invite code, with the wrong-code block of rule 3 (5 wrong in a row: 15 minutes)."""
        code = str(code or '').strip().upper()[-6:]
        w = self.one('SELECT n, until FROM wrong_codes WHERE account=?', aid)
        if w and w[1] > self.clock():
            raise Err(429, 'blocked', 'יותר מדי ניסיונות. נסה שוב בעוד 15 דקות')
        r = self.one('SELECT id, invite_exp FROM groups WHERE invite=?', code) if len(code) == 6 else None
        if not r:
            n = (w[0] if w and w[1] == 0 else 0) + 1
            self.q('INSERT OR REPLACE INTO wrong_codes VALUES(?,?,?)', aid, n,
                   0 if n < WRONG_CODE_TRIES else self.clock() + WRONG_CODE_BLOCK_MS)
            raise Err(404, 'not_found', 'הקישור לא נמצא. בדוק שהעתקת את כולו')
        self.q('DELETE FROM wrong_codes WHERE account=?', aid)
        if r[1] < self.clock():
            raise Err(410, 'expired', 'הקישור כבר לא בתוקף. בקש קישור חדש')
        return r[0]

    def preview(self, aid, code):
        gid = self._code_group(aid, code)
        v = self.group_view(gid, with_invite=False)
        v['full'] = len(v['members']) >= GROUP_MAX
        cur = self.group_of(aid)
        v['leaves'] = None if cur in (None, gid) else self.one('SELECT name FROM groups WHERE id=?', cur)[0]
        return v

    def join(self, aid, code):
        """Returns (group joined, group left or None)."""
        gid = self._code_group(aid, code)
        cur = self.group_of(aid)
        if cur == gid:
            return gid, None
        n = self.one('SELECT COUNT(*) FROM members WHERE grp=?', gid)[0]
        if n >= GROUP_MAX:
            raise Err(409, 'full', 'הקבוצה מלאה')
        if cur:
            self.leave(aid)
        with self.tx():
            self.db.execute('INSERT INTO members VALUES(?,?,?)', (aid, gid, self.clock()))
            self.db.execute('UPDATE accounts SET removed_from=NULL WHERE id=?', (aid,))
        return gid, cur

    def leave(self, aid, removed_by_admin=False):
        """Leaving deletes the live point and hands the group to the oldest member; the last one out deletes it."""
        gid = self._need_group(aid)
        with self.tx():
            self.db.execute('DELETE FROM members WHERE account=?', (aid,))
            self.db.execute('DELETE FROM live WHERE account=?', (aid,))
            self.db.execute('DELETE FROM floor WHERE grp=? AND account=?', (gid, aid))
            rest = self.db.execute('SELECT account FROM members WHERE grp=? ORDER BY joined, rowid', (gid,)).fetchall()
            if not rest:
                for t in ('groups WHERE id', 'voice WHERE grp', 'floor WHERE grp', 'live WHERE grp'):
                    self.db.execute('DELETE FROM %s=?' % t, (gid,))
                return gid
            adm = self.db.execute('SELECT admin FROM groups WHERE id=?', (gid,)).fetchone()[0]
            if adm == aid:
                self.db.execute('UPDATE groups SET admin=? WHERE id=?', (rest[0][0], gid))
            if removed_by_admin:
                name = self.db.execute('SELECT name FROM groups WHERE id=?', (gid,)).fetchone()[0]
                self.db.execute('UPDATE accounts SET removed_from=? WHERE id=?', (name, aid))
                self._new_invite(gid)                          # "הסרה מחליפה את קישור ההזמנה"
        return gid

    def _need_admin(self, aid):
        gid = self._need_group(aid)
        if self.one('SELECT admin FROM groups WHERE id=?', gid)[0] != aid:
            raise Err(403, 'not_admin')
        return gid

    def rename(self, aid, name):
        gid = self._need_admin(aid)
        self.q('UPDATE groups SET name=? WHERE id=?', clean_name(name, GROUP_NAME_MIN, GROUP_NAME_MAX), gid)
        return gid

    def remove(self, aid, who):
        gid = self._need_admin(aid)
        if who == aid or self.group_of(who) != gid:
            raise Err(404, 'no_member')
        self.leave(who, removed_by_admin=True)
        return gid

    def seen_removed(self, aid):
        self.q('UPDATE accounts SET removed_from=NULL WHERE id=?', aid)

    def group_view(self, gid, with_invite=True):
        g = self.one('SELECT name, admin, invite, invite_exp FROM groups WHERE id=?', gid)
        if not g:
            return None
        rows = self.q('SELECT a.id, a.name, a.avatar, a.hidden FROM members m JOIN accounts a ON a.id=m.account '
                      'WHERE m.grp=? ORDER BY m.joined, m.rowid', gid)
        v = {'id': gid, 'name': g[0], 'admin': g[1],
             'members': [{'id': r[0], 'name': r[1], 'avatar': json.loads(r[2]) if r[2] else None,
                          'hidden': bool(r[3])} for r in rows]}
        if with_invite:
            v['invite'] = {'code': g[2], 'expires': g[3]}
        return v

    # ------------------------------------------------------------------ live position and hiding

    def put_live(self, aid, lat, lon, alt, t, doing, site_id):
        """Spec 12: only at a site, in a group and not hidden; the last point only. Returns the stored point."""
        gid = self._need_group(aid)
        if self.one('SELECT hidden FROM accounts WHERE id=?', aid)[0]:
            raise Err(403, 'hidden')
        try:
            lat, lon, t = float(lat), float(lon), int(t)
            alt = None if alt is None else float(alt)
        except (TypeError, ValueError):
            raise Err(400, 'bad_point')
        if not (-90 <= lat <= 90 and -180 <= lon <= 180):
            raise Err(400, 'bad_point')
        now = self.clock()
        if t > now + 60_000:
            t = now
        if t < now - 10 * 60_000:
            raise Err(400, 'old_point')                         # "מיקומים ישנים לקבוצה אינם נשלחים באיחור"
        s = self.cat.by_id.get(str(site_id or ''))
        if s is None or not s.at(lat, lon):
            s = self.cat.site_at(lat, lon)
        if s is None:
            raise Err(422, 'outside_site')
        doing = doing if doing in DOINGS else 'unknown'
        day, _ = s.local_day(t)
        self.q('INSERT OR REPLACE INTO live VALUES(?,?,?,?,?,?,?,?,?,?)', aid, gid, lat, lon, alt, t, doing, s.id, day,
               now)
        return gid, {'member': aid, 'lat': lat, 'lon': lon, 'alt': alt, 't': t, 'doing': doing, 'site': s.id}

    def set_hidden(self, aid, on):
        with self.tx():
            self.db.execute('UPDATE accounts SET hidden=? WHERE id=?', (1 if on else 0, aid))
            if on:
                self.db.execute('DELETE FROM live WHERE account=?', (aid,))
        return self.group_of(aid)

    def group_points(self, gid):
        return [{'member': r[0], 'lat': r[1], 'lon': r[2], 'alt': r[3], 't': r[4], 'doing': r[5], 'site': r[6]}
                for r in self.q('SELECT account, lat, lon, alt, t, doing, site FROM live WHERE grp=?', gid)]

    # ------------------------------------------------------------------ walkie-talkie

    def take_floor(self, aid):
        gid = self._need_group(aid)
        now = self.clock()
        with self.tx():
            f = self.db.execute('SELECT account, until FROM floor WHERE grp=?', (gid,)).fetchone()
            if f and f[1] > now and f[0] != aid:
                name = self.db.execute('SELECT name FROM accounts WHERE id=?', (f[0],)).fetchone()
                return gid, {'granted': False, 'speaker': f[0], 'speaker_name': name[0] if name else None,
                             'until': f[1]}
            self.db.execute('INSERT OR REPLACE INTO floor VALUES(?,?,?)', (gid, aid, now + FLOOR_MS))
        return gid, {'granted': True, 'until': now + FLOOR_MS}

    def release_floor(self, aid):
        """Gives the floor back (a cancelled or too short message), so the others need not wait the whole 35 s.
        True when this account held it."""
        gid = self._need_group(aid)
        with self.tx():
            n = self.db.execute('DELETE FROM floor WHERE grp=? AND account=?', (gid, aid)).rowcount
        return gid, n > 0

    def walkie_off(self, gid):
        """Members who switched the walkie-talkie off: no voice is sent to them (spec 03)."""
        return {r[0] for r in self.q('SELECT m.account FROM members m JOIN accounts a ON a.id=m.account '
                                     'WHERE m.grp=? AND a.walkie=0', gid)}

    def put_voice(self, aid, data, ms, mime):
        gid = self._need_group(aid)
        if not data or len(data) > 1_000_000:
            raise Err(413, 'too_big')
        ms = int(ms or 0)
        if not 0 < ms <= VOICE_MAX_MS + 1000:
            raise Err(400, 'bad_length')
        f = self.one('SELECT account, until FROM floor WHERE grp=?', gid)
        if not f or f[0] != aid or f[1] < self.clock():
            raise Err(409, 'no_floor')
        vid = secrets.token_hex(6)
        with self.tx():
            self.db.execute('INSERT OR REPLACE INTO voice VALUES(?,?,?,?,?,?,?)',
                            (gid, vid, aid, self.clock(), ms, str(mime or 'audio/ogg')[:40], data))
            self.db.execute('DELETE FROM floor WHERE grp=?', (gid,))   # the floor ends when the message is in
        return gid, {'id': vid, 'from': aid, 't': self.clock(), 'ms': ms}

    def get_voice(self, aid):
        gid = self._need_group(aid)
        r = self.one('SELECT id, sender, t, ms, mime, data FROM voice WHERE grp=? AND t>?', gid,
                     self.clock() - VOICE_KEEP_MS)
        return None if not r else {'id': r[0], 'from': r[1], 't': r[2], 'ms': r[3], 'mime': r[4], 'data': r[5]}

    # ------------------------------------------------------------------ presence (anonymous)

    def presence(self, site_id, pid):
        s = self.cat.by_id.get(str(site_id or ''))
        pid = str(pid or '')
        if s is None:
            raise Err(404, 'no_site')
        if not 8 <= len(pid) <= 64:
            raise Err(400, 'bad_pid')
        now = self.clock()
        day, hour = s.local_day(now)
        last = self.one('SELECT MAX(t) FROM presence WHERE site=? AND day=? AND pid=?', s.id, day, pid)[0]
        if last and now - last < PRESENCE_MIN_GAP_MS:
            return
        self.q('INSERT OR REPLACE INTO presence VALUES(?,?,?,?,?)', s.id, pid, day, hour, now)

    def counts(self, site_ids):
        since = self.clock() - PRESENCE_NOW_MS
        out = {}
        for sid in site_ids:
            if sid in self.cat.by_id:
                out[sid] = self.one('SELECT COUNT(DISTINCT pid) FROM presence WHERE site=? AND t>?', sid, since)[0]
        return out

    def counts_all(self):
        since = self.clock() - PRESENCE_NOW_MS
        return {r[0]: r[1] for r in self.q('SELECT site, COUNT(DISTINCT pid) FROM presence WHERE t>? GROUP BY site',
                                          since)}

    # ------------------------------------------------------------------ edit proposals

    def add_proposal(self, aid, site, say, batch, weight, ctx=None):
        """The proposal id, or None when the hooks left nothing to propose (the batch was only state reports)."""
        for hook in self.proposal_hooks:
            batch = hook(aid, site, batch, weight, ctx)
            if batch is None:
                return None
        pid = secrets.token_hex(8)
        self.q('INSERT INTO proposals VALUES(?,?,?,?,?,?,?,?)', pid, aid, site, say, json.dumps(batch, ensure_ascii=False),
               2 if weight == 2 else 1, self.clock(), 'review')
        return pid

    def proposals_of(self, aid, since, limit):
        """The account's own proposals made after `since`, newest first: [(id, site, say, t, status, batch)].
        Read through the index proposals_account."""
        return self.q('SELECT id, site, say, t, status, batch FROM proposals WHERE account=? AND t>? '
                      'ORDER BY t DESC, rowid DESC LIMIT ?', aid, since, limit)

    def seen_item(self, item_id):
        """Spec 12: a queue item sent twice is recorded once. True when this id is new."""
        if not item_id:
            return True
        with self.lock:
            try:
                self.db.execute('INSERT INTO seen_items VALUES(?,?)', (str(item_id)[:64], self.clock()))
                return True
            except sqlite3.IntegrityError:
                return False

    # ------------------------------------------------------------------ the sweeper (once a minute)

    def sweep(self):
        """Live points end at midnight of the site's clock; presence ids of a finished day become hourly counts;
        voice after 24 hours; seen ids after 30 days. Returns {group: [members whose point went]} to announce."""
        now = self.clock()
        gone = {}
        for aid, gid, site, day in self.q('SELECT account, grp, site, day FROM live'):
            s = self.cat.by_id.get(site)
            if s is None or s.local_day(now)[0] != day:
                self.q('DELETE FROM live WHERE account=?', aid)
                gone.setdefault(gid, []).append(aid)
        for site, day in self.q('SELECT DISTINCT site, day FROM presence'):
            s = self.cat.by_id.get(site)
            if s is not None and s.local_day(now)[0] == day:
                continue
            with self.tx():
                for hour, n in self.db.execute('SELECT hour, COUNT(DISTINCT pid) FROM presence WHERE site=? AND day=? '
                                               'GROUP BY hour', (site, day)).fetchall():
                    self.db.execute('INSERT OR REPLACE INTO presence_day VALUES(?,?,?,?)', (site, day, hour, n))
                n = self.db.execute('SELECT COUNT(DISTINCT pid) FROM presence WHERE site=? AND day=?',
                                    (site, day)).fetchone()[0]
                self.db.execute('INSERT OR REPLACE INTO presence_day VALUES(?,?,?,?)', (site, day, -1, n))
                self.db.execute('DELETE FROM presence WHERE site=? AND day=?', (site, day))
        # spec 12, "אות נוכחות": the beacon itself is kept 10 minutes; after that only its hour stays with the id
        self.q('UPDATE presence SET t=0 WHERE t>0 AND t<=?', now - PRESENCE_NOW_MS)
        self.q('DELETE FROM voice WHERE t<?', now - VOICE_KEEP_MS)
        self.q('DELETE FROM floor WHERE until<?', now)
        self.q('DELETE FROM seen_items WHERE t<?', now - 30 * 86_400_000)
        self.q('DELETE FROM admin_log WHERE t<?', now - 7 * 86_400_000)
        for hook in self.sweep_hooks:
            try:
                hook()
            except Exception:                              # noqa: BLE001 - one failing step must not stop the rest
                traceback.print_exc()
        return gone

    # ------------------------------------------------------------------ the admin's live view (no identifiers)

    def admin_live(self):
        now = self.clock()
        counts = self.counts_all()
        pts = {}
        for site, n in self.q('SELECT site, COUNT(*) FROM live WHERE t>? GROUP BY site', now - 5 * 60_000):
            pts[site] = n
        active_groups = self.one('SELECT COUNT(DISTINCT grp) FROM live WHERE recv>?', now - PRESENCE_NOW_MS)[0]
        sites = []
        for sid in set(counts) | set(pts):
            s = self.cat.by_id.get(sid)
            if s is None:
                continue
            sites.append({'id': sid, 'name': s.en, 'name_he': s.he, 'country': s.cc[0] if s.cc else '',
                          'now': counts.get(sid, 0), 'points': pts.get(sid, 0), 'lat': s.lat, 'lon': s.lon})
        sites.sort(key=lambda x: (-x['now'], x['name']))
        return {'t': now, 'summary': {'sites': sum(1 for x in sites if x['now']), 'skiers': sum(counts.values()),
                                      'groups': active_groups, 'accounts': self.one('SELECT COUNT(*) FROM accounts')[0]},
                'sites': sites}

    def admin_points(self, site_id):
        """Points rounded to 10 m, with what the skier does and the age. Nothing else: no account, no group,
        and the order is shuffled so that rows cannot be followed between refreshes."""
        s = self.cat.by_id.get(site_id)
        if s is None:
            raise Err(404, 'no_site')
        now = self.clock()
        out = []
        for lat, lon, doing, t in self.q('SELECT lat, lon, doing, t FROM live WHERE site=? AND t>?', site_id,
                                         now - 5 * 60_000):
            x, y = s.flat(lat, lon)
            out.append({'e': int(round(x / 10.0)) * 10, 'n': int(round(y / 10.0)) * 10, 'doing': doing,
                        'age_s': (now - t) // 1000})
        secrets.SystemRandom().shuffle(out)
        hours = {r[0]: r[1] for r in self.q('SELECT hour, COUNT(DISTINCT pid) FROM presence WHERE site=? AND day=? '
                                           'GROUP BY hour', site_id, s.local_day(now)[0])}
        return {'site': site_id, 'name': s.en, 'outline': s.polys, 'points': out, 'hours': hours,
                'now': self.counts([site_id]).get(site_id, 0)}

    def admin_log(self, ip, what):
        self.q('INSERT INTO admin_log VALUES(?,?,?)', self.clock(), ip, what)


class _Tx:
    def __init__(self, st):
        self.st = st

    def __enter__(self):
        self.st.lock.acquire()
        try:
            self.st.db.execute('BEGIN IMMEDIATE')
        except BaseException:
            # __exit__ is not called when __enter__ raises: without this the lock would stay taken for ever by a
            # thread that comes back here every minute (the weather refresh on a volume that cannot be written)
            self.st.lock.release()
            raise
        return self.st.db

    def __exit__(self, et, ev, tb):
        try:
            self.st.db.execute('ROLLBACK' if et else 'COMMIT')
        finally:
            self.st.lock.release()
        return False
