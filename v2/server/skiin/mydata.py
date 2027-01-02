"""The user's own data: the backup of ski days and the summary "מה שמור עליי בשרת" (spec 11, "החשבון שלי" and
"ייצוא, ייבוא, גיבוי ושחזור"; spec 12, "גיבוי ימי גלישה").

A backed-up day is the phone's recording file of that day, gzip, exactly as the phone sends it. It belongs to the
account, is shown to nobody else and is never in the admin view (spec 12). The request body limit of the server is
1.1 MB, so a day goes up in parts; it replaces the earlier copy of the same date only when all its parts are in, and
until then the earlier copy is what the phone gets back. Nothing here is logged but the hour and the path (web.py).
"""
import re

from .store import Err

DATE = r'(?P<date>\d{4}-\d{2}-\d{2})'
PARTS_MAX = 64                         # not in the spec: 64 parts of 900 KB is far more than a day at 1 Hz
ACCOUNT_MAX_BYTES = 1024 ** 3          # not in the spec: the whole backup of one account, packed
SITE_MAX = 64
VERSION_RE = re.compile(r'^[A-Za-z0-9._:|-]{1,64}$')

SCHEMA = """
CREATE TABLE IF NOT EXISTS backup_days(
  account TEXT NOT NULL, date TEXT NOT NULL, version TEXT NOT NULL, site TEXT NOT NULL, rec_ms INTEGER NOT NULL,
  parts INTEGER NOT NULL, bytes INTEGER NOT NULL, t INTEGER NOT NULL, PRIMARY KEY(account, date));
CREATE TABLE IF NOT EXISTS backup_parts(
  account TEXT NOT NULL, date TEXT NOT NULL, version TEXT NOT NULL, part INTEGER NOT NULL, parts INTEGER NOT NULL,
  site TEXT NOT NULL, rec_ms INTEGER NOT NULL, data BLOB NOT NULL, PRIMARY KEY(account, date, version, part));
"""
# backup_days holds the complete copy of each day; backup_parts the parts of that copy and of one coming up.


class MyData:
    def __init__(self, store):
        self.st = store
        # more of what is kept for an account, by other modules: (account) -> {kind: count} (skiin/plans.py)
        self.stored_more = []
        with store.lock:
            store.db.executescript(SCHEMA)

    def install(self, app):
        r = app.route
        r('GET', r'/v1/me/stored', self.h_stored)
        r('GET', r'/v1/backup', self.h_list)
        r('DELETE', r'/v1/backup', self.h_delete_all)
        r('PUT', r'/v1/backup/%s/(?P<part>\d{1,2})' % DATE, self.h_put)
        # the phone's raw upload (net/Api.kt, Api.upload) is a POST: the same call
        r('POST', r'/v1/backup/%s/(?P<part>\d{1,2})' % DATE, self.h_put)
        r('GET', r'/v1/backup/%s/(?P<part>\d{1,2})' % DATE, self.h_get)
        r('DELETE', r'/v1/backup/%s' % DATE, self.h_delete)

    # ------------------------------------------------------------------ what is kept

    def stored(self, aid):
        """Spec 11: "רשימה של סוגי הנתונים השמורים, עם כמות לכל סוג". Counts only."""
        q, one = self.st.q, self.st.one
        a = one('SELECT name, avatar, push FROM accounts WHERE id=?', aid)
        days = one('SELECT COUNT(*), COALESCE(SUM(bytes), 0) FROM backup_days WHERE account=?', aid)
        out = {
            'name': 1 if a and a[0] else 0,
            'avatar': 1 if a and a[1] else 0,
            'group': 1 if self.st.group_of(aid) else 0,
            'backup_days': days[0],
            'backup_bytes': days[1],
            'proposals': q('SELECT COUNT(*) FROM proposals WHERE account=?', aid)[0][0],
            'points': q('SELECT COUNT(*) FROM partner_points WHERE account=?', aid)[0][0],
            'push': 1 if a and a[2] else 0,
        }
        for more in self.stored_more:
            out.update(more(aid))
        return out

    def h_stored(self, rq):
        return 200, self.stored(rq.aid)

    # ------------------------------------------------------------------ the backup

    def days(self, aid):
        rows = self.st.q('SELECT date, site, rec_ms, bytes, parts, t FROM backup_days WHERE account=? ORDER BY date', aid)
        return [{'date': r[0], 'site': r[1], 'rec_ms': r[2], 'bytes': r[3], 'parts': r[4], 't': r[5]} for r in rows]

    def h_list(self, rq):
        days = self.days(rq.aid)
        return 200, {'days': days, 'bytes': sum(d['bytes'] for d in days)}

    def put(self, aid, date, part, parts, version, site, rec_ms, data):
        """One part of a day's copy; returns True when the copy is complete and has replaced the earlier one."""
        if not (1 <= parts <= PARTS_MAX and 0 <= part < parts):
            raise Err(400, 'bad_part')
        if not VERSION_RE.match(version or ''):
            raise Err(400, 'bad_version')
        if not data:
            raise Err(400, 'empty')
        if rec_ms < 0 or len(site) > SITE_MAX:
            raise Err(400, 'bad_day')
        used = self.st.one('SELECT COALESCE(SUM(LENGTH(data)), 0) FROM backup_parts WHERE account=?', aid)[0]
        if used + len(data) > ACCOUNT_MAX_BYTES:
            raise Err(413, 'backup_full')
        st = self.st
        with st.tx():
            # In the same transaction as the write: a call that got its account id just before the account was
            # deleted (by its user, or for being dormant) must not leave a day of recordings under an id that no
            # token opens any more, which nobody could ever read or delete.
            if st.db.execute('SELECT 1 FROM accounts WHERE id=?', (aid,)).fetchone() is None:
                raise Err(401, 'no_account')
            st.db.execute('INSERT OR REPLACE INTO backup_parts VALUES(?,?,?,?,?,?,?,?)',
                          (aid, date, version, part, parts, site, rec_ms, bytes(data)))
            n, size = st.db.execute('SELECT COUNT(*), SUM(LENGTH(data)) FROM backup_parts WHERE account=? AND date=? '
                                    'AND version=? AND parts=?', (aid, date, version, parts)).fetchone()
            if n < parts:
                return False
            # complete: this copy becomes the day, and every other copy of the date goes
            st.db.execute('DELETE FROM backup_parts WHERE account=? AND date=? AND (version<>? OR parts<>?)',
                          (aid, date, version, parts))
            st.db.execute('INSERT OR REPLACE INTO backup_days VALUES(?,?,?,?,?,?,?,?)',
                          (aid, date, version, site, rec_ms, parts, size, st.clock()))
            return True

    def h_put(self, rq, date, part):
        h = rq.headers
        try:
            parts = int(h.get('X-Parts') or 0)
            rec_ms = int(h.get('X-Rec-Ms') or -1)
        except ValueError:
            raise Err(400, 'bad_part')
        done = self.put(rq.aid, date, int(part), parts, h.get('X-Version') or '', (h.get('X-Site') or '').strip(),
                        rec_ms, rq.body)
        return 200, {'ok': True, 'complete': done}

    def h_get(self, rq, date, part):
        r = self.st.one('SELECT p.data, d.parts, d.site, d.rec_ms, d.version FROM backup_days d JOIN backup_parts p '
                        'ON p.account=d.account AND p.date=d.date AND p.version=d.version AND p.parts=d.parts '
                        'WHERE d.account=? AND d.date=? AND p.part=?', rq.aid, date, int(part))
        if not r:
            raise Err(404, 'no_day')
        return 200, bytes(r[0]), {'Content-Type': 'application/gzip', 'X-Parts': str(r[1]), 'X-Site': r[2],
                                  'X-Rec-Ms': str(r[3]), 'X-Version': r[4]}

    def delete(self, aid, date=None):
        """Spec 11, "מחק מהשרת" and a day deleted on the phone: gone from the backup at once. Returns the days deleted."""
        st = self.st
        where, args = ('account=?', (aid,)) if date is None else ('account=? AND date=?', (aid, date))
        with st.tx():
            n = st.db.execute('SELECT COUNT(*) FROM backup_days WHERE ' + where, args).fetchone()[0]
            st.db.execute('DELETE FROM backup_days WHERE ' + where, args)
            st.db.execute('DELETE FROM backup_parts WHERE ' + where, args)
        return n

    def h_delete(self, rq, date):
        self.delete(rq.aid, date)
        return 200, {'ok': True}

    def h_delete_all(self, rq):
        return 200, {'ok': True, 'days': self.delete(rq.aid)}

    def has_backup(self, aid):
        """A day kept, or one coming up: an account with a backup is never deleted for being dormant (spec 12)."""
        return bool(self.st.one('SELECT 1 FROM backup_days WHERE account=? LIMIT 1', aid)
                    or self.st.one('SELECT 1 FROM backup_parts WHERE account=? LIMIT 1', aid))

    def forget(self, aid):
        """The account is deleted (spec 12): its backup goes with it."""
        self.delete(aid)
