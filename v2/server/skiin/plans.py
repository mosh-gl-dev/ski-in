"""What the account keeps on the server beside its ski days: the acceptance of the terms, the saved trip plans, and
the read-only page of a plan that its owner shared.

The terms (spec 12, the table of what is kept: "אישור תנאים: שעת האישור וגרסת המסמך. עד מחיקת החשבון. השרת בלבד",
and the call "בפעם הראשונה שיש חשבון אחרי האישור במסך הפרטיות"). One row per version of the document an account
accepted; the first time it accepted a version is the one kept.

The plans (spec 07, "תכנון טיול": "בשמירה, התוכנית עצמה לגיבוי"; "עד 10 תוכניות שמורות"; spec 12: "שמירת תוכנית
טיול אחת-עשרה באותו חשבון נדחית עם הודעה שאפשר לשמור עד 10 תוכניות"). A plan is a JSON object that the server does
not read: the phone names it (its own key, the site and the first day) and gets it back as it sent it.

The page (spec 07: "'שתף את התוכנית' יוצר קישור לדף התוכנית, לקריאה בלבד: אתר, תאריכים, הרכב, ימים ותקציב. הדף
לא כולל מיקום, והשיתוף אינו תלוי בקבוצה"; spec 12, the share pages: a link nobody can guess, at most 12 months, not
listed by search engines, "הדף הוסר" once the link is ended). The page shows the plan as it is kept now, so a plan
saved again is what the link shows. It is built from the fields named in `page` only, every value escaped; it has
no script, no picture, no link out, and nothing of the account (no name, no id, no time of saving).

A link is 128 random bits. It is not written to the log: web.py logs every path under "/p/" as "/p" (web.log_path),
whatever the method, the result or the failure, so a link that did not reach the page's handler (a HEAD of a
previewer, a link pasted with a ")" after it, a refused body) is not logged either.

All of it is keyed by the account, so a move to another phone (skiin/handover.py) keeps it, and the deletion of the
account, by its user or for being dormant, deletes it (a step of Store.delete_account). Plans and the terms do not
keep a dormant account alive: spec 12 lists what does, and they are not in the list.
"""
import datetime
import html
import json
import re
import secrets
import unicodedata

from .store import Err, months_back

PLANS_MAX = 10                  # spec 07: "עד 10 תוכניות שמורות"
PLAN_MAX_BYTES = 32_768         # not in the spec: a plan of 21 days with its cards and budget is under 8 KB
PLAN_MAX_DEPTH = 8              # not in the spec: lists and objects inside each other
LINK_MONTHS = 12                # spec 12, a share page: "עד ביטול הקישור, ולכל היותר 12 חודשים"
TERMS_MAX = 20                  # not in the spec: versions of the terms kept per account; the oldest goes
PAGE_DAYS_MAX = 21              # PlannerRules.MAX_RANGE_DAYS: the page shows no more day cards than a plan can have
TEXT_MAX = 80                   # the longest text of the plan that the page shows (a name)

PID = r'(?P<pid>[A-Za-z0-9_-]{1,64})'           # the phone's key of a plan: "<site>_<first day>"
LINK = r'(?P<link>[A-Za-z0-9_-]{22})'
VERSION_RE = re.compile(r'^[A-Za-z0-9._-]{1,32}$')
DATE_RE = re.compile(r'^(\d{4})-(\d{2})-(\d{2})$')

HE_FULL = 'אפשר לשמור עד 10 תוכניות. מחק תוכנית ונסה שוב'       # spec 12, the check of the eleventh plan
HE_BIG = 'התוכנית גדולה מדי לשמירה'                              # not in the spec
TERMS_ORDER = 'ORDER BY recv DESC, t DESC, version DESC'       # the last heard by the server first
HE_GONE = 'הדף הוסר'                                            # spec 12

SCHEMA = """
CREATE TABLE IF NOT EXISTS terms(account TEXT NOT NULL, version TEXT NOT NULL, t INTEGER NOT NULL,
  recv INTEGER NOT NULL, PRIMARY KEY(account, version));
CREATE TABLE IF NOT EXISTS plans(account TEXT NOT NULL, id TEXT NOT NULL, body TEXT NOT NULL, t INTEGER NOT NULL,
  PRIMARY KEY(account, id));
CREATE TABLE IF NOT EXISTS plan_links(link TEXT PRIMARY KEY, account TEXT NOT NULL, plan TEXT NOT NULL,
  t INTEGER NOT NULL, UNIQUE(account, plan));
"""
# terms: t is when the phone says the user accepted (never later than the server's now), recv when the server heard;
# the order of the versions is by recv.
# plans: body is the plan as JSON text. plan_links: one live link a plan at most.

LEVELS = {'beginner': 'מתחיל', 'intermediate': 'בינוני', 'advanced': 'מתקדם'}     # core/planner/Trip.kt, Level.key


def parse_plan(raw):
    """The plan of a PUT body as the JSON text that is kept: a JSON object, not too deep, without numbers that are
    not JSON (NaN, or one too large to be a number: 1e999) and without half a character (a lone surrogate), so it can always be sent back. 400 bad_plan."""
    def no(_):
        raise ValueError('not a JSON number')
    try:
        v = json.loads(raw.decode('utf-8'), parse_constant=no)
    except (UnicodeDecodeError, ValueError, RecursionError):
        raise Err(400, 'bad_plan')
    if not isinstance(v, dict):
        raise Err(400, 'bad_plan')
    level = [v]
    for _ in range(PLAN_MAX_DEPTH):
        level = [x for c in level for x in (c.values() if isinstance(c, dict) else c) if isinstance(x, (dict, list))]
        if not level:
            break
    else:
        raise Err(400, 'bad_plan')
    try:
        # allow_nan: a number that overflowed to infinity while it was read is refused, not kept as "Infinity"
        text = json.dumps(v, ensure_ascii=False, separators=(',', ':'), allow_nan=False)
        text.encode('utf-8')
    except (ValueError, RecursionError):                       # UnicodeEncodeError is a ValueError
        raise Err(400, 'bad_plan')
    return text


class Plans:
    def __init__(self, store, mydata=None):
        self.st = store
        with store.lock:
            store.db.executescript(SCHEMA)
        store.delete_hooks.append(self._forget)
        store.sweep_hooks.append(self.sweep)
        if mydata is not None:
            mydata.stored_more.append(self.counts)     # "מה שמור עליי בשרת" lists the terms and the plans too

    def install(self, app):
        r = app.route
        r('GET', r'/v1/me/terms', self.h_terms)
        r('PUT', r'/v1/me/terms', self.h_put_terms)
        r('GET', r'/v1/me/plans', self.h_list)
        r('GET', r'/v1/me/plans/%s' % PID, self.h_get)
        r('PUT', r'/v1/me/plans/%s' % PID, self.h_put)
        r('DELETE', r'/v1/me/plans/%s' % PID, self.h_delete)
        r('POST', r'/v1/me/plans/%s/share' % PID, self.h_share)
        r('DELETE', r'/v1/me/plans/%s/share' % PID, self.h_unshare)
        # public, and logged like the other public site data: without the failure's text (web.py, 'quiet')
        r('GET', r'/p/%s' % LINK, self.h_page, auth='quiet')
        # a link that lost or gained a character on its way (a "." or ")" after it) gets the page too, not JSON
        r('GET', r'/p(?:/.*)?', self.h_gone, auth='quiet')

    def _need_account(self, aid):
        """Inside a transaction: a call that got its account id just before the account was deleted must not leave a
        row under an id that no token opens any more (the same rule as MyData.put)."""
        if self.st.db.execute('SELECT 1 FROM accounts WHERE id=?', (aid,)).fetchone() is None:
            raise Err(401, 'no_account')

    def counts(self, aid):
        """For GET /v1/me/stored: `terms` 1 or 0, and the numbers of plans and of plans that have a live link."""
        one = self.st.one
        return {
            'terms': 1 if one('SELECT 1 FROM terms WHERE account=? LIMIT 1', aid) else 0,
            'plans': one('SELECT COUNT(*) FROM plans WHERE account=?', aid)[0],
            'plan_links': one('SELECT COUNT(*) FROM plan_links WHERE account=? AND t>?', aid, self._link_cut())[0],
        }

    # ------------------------------------------------------------------ the terms

    def terms(self, aid):
        # the last is the one the server heard last (recv): the phone's clock (t) may be behind, and is only shown
        rows = self.st.q('SELECT version, t FROM terms WHERE account=? ' + TERMS_ORDER, aid)
        last = rows[0] if rows else (None, None)
        return {'version': last[0], 't': last[1], 'accepted': [{'version': r[0], 't': r[1]} for r in rows]}

    def accept(self, aid, version, t=None):
        """The account accepted `version` of the terms at `t` (the phone's time, ms; without it, now). A version it
        accepted before keeps its first time. Returns what `terms` gives."""
        if not isinstance(version, str) or not VERSION_RE.match(version):
            raise Err(400, 'bad_version')
        if t is not None and (not isinstance(t, int) or isinstance(t, bool) or t <= 0):
            raise Err(400, 'bad_time')
        st = self.st
        with st.tx():
            self._need_account(aid)
            now = st.clock()
            # a phone clock ahead of the server's: nothing was accepted later than now
            st.db.execute('INSERT OR IGNORE INTO terms VALUES(?,?,?,?)', (aid, version, min(t or now, now), now))
            st.db.execute('DELETE FROM terms WHERE account=? AND version NOT IN (SELECT version FROM terms '
                          'WHERE account=? ' + TERMS_ORDER + ' LIMIT ?)', (aid, aid, TERMS_MAX))
            return self.terms(aid)

    def h_terms(self, rq):
        return 200, self.terms(rq.aid)

    def h_put_terms(self, rq):
        b = rq.json()
        return 200, dict({'ok': True}, **self.accept(rq.aid, b.get('version'), b.get('t')))

    # ------------------------------------------------------------------ the plans

    def _link_cut(self):
        """A link made before this moment is over."""
        return months_back(self.st.clock(), LINK_MONTHS)

    def _link(self, aid, pid):
        """The live link of the plan and when it was made, or (None, None)."""
        r = self.st.one('SELECT link, t FROM plan_links WHERE account=? AND plan=? AND t>?', aid, pid, self._link_cut())
        return (r[0], r[1]) if r else (None, None)

    def _view(self, aid, pid, body, t):
        return {'id': pid, 't': t, 'plan': json.loads(body), 'share': self._link(aid, pid)[0]}

    def list(self, aid):
        """The plans of the account, the last saved first."""
        with self.st.lock:
            rows = self.st.q('SELECT id, body, t FROM plans WHERE account=? ORDER BY t DESC, id', aid)
            return [self._view(aid, r[0], r[1], r[2]) for r in rows]

    def get(self, aid, pid):
        with self.st.lock:
            r = self.st.one('SELECT body, t FROM plans WHERE account=? AND id=?', aid, pid)
            if not r:
                raise Err(404, 'no_plan')
            return self._view(aid, pid, r[0], r[1])

    def put(self, aid, pid, raw):
        """Saves the plan under the phone's key; the same key again replaces it (and its link then shows the new
        one). Returns the server's time of the save."""
        if len(raw) > PLAN_MAX_BYTES:
            raise Err(413, 'plan_too_big', HE_BIG)
        body = parse_plan(raw)
        st = self.st
        with st.tx():
            self._need_account(aid)
            if st.db.execute('SELECT 1 FROM plans WHERE account=? AND id=?', (aid, pid)).fetchone() is None:
                if st.db.execute('SELECT COUNT(*) FROM plans WHERE account=?', (aid,)).fetchone()[0] >= PLANS_MAX:
                    raise Err(409, 'plans_full', HE_FULL)
            now = st.clock()
            st.db.execute('INSERT OR REPLACE INTO plans VALUES(?,?,?,?)', (aid, pid, body, now))
            return now

    def delete(self, aid, pid):
        """The plan goes, and its page with it. Returns whether there was one."""
        st = self.st
        with st.tx():
            st.db.execute('DELETE FROM plan_links WHERE account=? AND plan=?', (aid, pid))
            return st.db.execute('DELETE FROM plans WHERE account=? AND id=?', (aid, pid)).rowcount > 0

    def h_list(self, rq):
        return 200, {'plans': self.list(rq.aid), 'max': PLANS_MAX}

    def h_get(self, rq, pid):
        return 200, self.get(rq.aid, pid)

    def h_put(self, rq, pid):
        return 200, {'ok': True, 'id': pid, 't': self.put(rq.aid, pid, rq.body)}

    def h_delete(self, rq, pid):
        self.delete(rq.aid, pid)
        return 200, {'ok': True}

    # ------------------------------------------------------------------ sharing

    def share(self, aid, pid):
        """The link of the plan's page; the one it has when it has one, so sharing twice gives one address.
        Returns (link, made at)."""
        st = self.st
        with st.tx():
            self._need_account(aid)
            if st.db.execute('SELECT 1 FROM plans WHERE account=? AND id=?', (aid, pid)).fetchone() is None:
                raise Err(404, 'no_plan')
            link, t = self._link(aid, pid)
            if link is None:
                link, t = secrets.token_urlsafe(16), st.clock()
                st.db.execute('INSERT OR REPLACE INTO plan_links VALUES(?,?,?,?)', (link, aid, pid, t))
            return link, t

    def unshare(self, aid, pid):
        self.st.q('DELETE FROM plan_links WHERE account=? AND plan=?', aid, pid)

    def h_share(self, rq, pid):
        link, t = self.share(rq.aid, pid)
        return 200, {'ok': True, 'link': link, 'path': '/p/' + link, 't': t,
                     'expires': months_back(t, -LINK_MONTHS)}

    def h_unshare(self, rq, pid):
        self.unshare(rq.aid, pid)
        return 200, {'ok': True}

    def shared(self, link):
        """The plan behind a live link, or None."""
        r = self.st.one('SELECT p.body FROM plan_links l JOIN plans p ON p.account=l.account AND p.id=l.plan '
                        'WHERE l.link=? AND l.t>?', link, self._link_cut())
        return json.loads(r[0]) if r else None

    def h_page(self, rq, link):
        plan = self.shared(link)                       # the log line is "anon /p" (web.log_path), never the link
        text = self.page(plan) if plan is not None else gone_page()
        return (200 if plan is not None else 404), text.encode('utf-8'), dict(PAGE_HEADERS)

    def h_gone(self, rq):
        return 404, gone_page().encode('utf-8'), dict(PAGE_HEADERS)

    def page(self, plan):
        s = self.st.cat.by_id.get(plan.get('site')) if isinstance(plan.get('site'), str) else None
        return plan_page(plan, (s.he or s.en) if s is not None else None)

    # ------------------------------------------------------------------ keeping

    def _forget(self, aid):
        """The account is deleted (inside the store's transaction): its terms, plans and pages go too."""
        for table in ('plan_links', 'plans', 'terms'):
            self.st.db.execute('DELETE FROM %s WHERE account=?' % table, (aid,))

    def sweep(self):
        """A step of the minute sweep: links older than 12 months leave the table (they opened nothing already)."""
        self.st.q('DELETE FROM plan_links WHERE t<=?', self._link_cut())


# ---------------------------------------------------------------------- the page

PAGE_HEADERS = {
    'Content-Type': 'text/html; charset=utf-8',
    'Cache-Control': 'no-store',                               # an ended link shows "הדף הוסר" at once
    'X-Robots-Tag': 'noindex, nofollow, noarchive',            # spec 12: "הדף אינו נרשם במנועי חיפוש"
    'Referrer-Policy': 'no-referrer',
    'X-Content-Type-Options': 'nosniff',
    'X-Frame-Options': 'DENY',
    'Content-Security-Policy': "default-src 'none'; style-src 'unsafe-inline'; base-uri 'none'; form-action 'none'; "
                               "frame-ancestors 'none'",
}

_HEAD = """<!DOCTYPE html>
<html lang="he" dir="rtl">
<head>
<meta charset="utf-8">
<meta name="viewport" content="width=device-width, initial-scale=1">
<meta name="robots" content="noindex, nofollow, noarchive">
<meta name="referrer" content="no-referrer">
<title>%s</title>
<style>
:root{color-scheme:light dark}
body{margin:0;font-family:system-ui,-apple-system,"Segoe UI",Arial,sans-serif;line-height:1.5;background:#f3f5f8;color:#16202b}
main{max-width:34rem;margin:0 auto;padding:1rem}
h1{font-size:1.5rem;margin:.5rem 0 .25rem}
h2{font-size:1.05rem;margin:0 0 .5rem}
.sub{color:#5a6775;margin:0 0 1rem}
section{background:#fff;border-radius:.75rem;padding:.9rem 1rem;margin:0 0 .75rem}
dl{margin:0;display:grid;grid-template-columns:auto 1fr;gap:.25rem 1rem}
dt{color:#5a6775}
dd{margin:0}
.sum dd{text-align:left}
.total{font-weight:700;border-top:1px solid #d5dbe2;padding-top:.35rem}
.note,footer{color:#5a6775;font-size:.85rem}
.note{margin:.6rem 0 0}
footer{text-align:center;padding:.5rem 0 1.5rem}
@media (prefers-color-scheme:dark){
body{background:#10161d;color:#e8edf2}
section{background:#1a232d}
.sub,dt,.note,footer{color:#9aa7b5}
.total{border-color:#33404d}
}
</style>
</head>
<body>
<main>
"""
_TAIL = """<footer>דף לקריאה בלבד · סקי-אין</footer>
</main>
</body>
</html>
"""


def _text(v, limit=TEXT_MAX):
    """A text of the plan for the page: a string only, without control and direction characters, one line, cut to
    `limit`, escaped. '' for anything else."""
    if not isinstance(v, str):
        return ''
    kinds = ((c, unicodedata.category(c)) for c in v[:limit * 8])
    s = ' '.join(''.join(' ' if k == 'Cc' else c for c, k in kinds if k not in ('Cf', 'Cs', 'Co', 'Cn')).split())
    return html.escape(s[:limit], quote=True)


def _int(v, lo, hi):
    """A whole number of the plan inside [lo, hi], or None."""
    return v if isinstance(v, int) and not isinstance(v, bool) and lo <= v <= hi else None


def _date(v):
    """'2026-12-15' as '15.12.2026' when it is a real date, else ''."""
    m = DATE_RE.match(v) if isinstance(v, str) else None
    if not m:
        return ''
    try:
        d = datetime.date(int(m.group(1)), int(m.group(2)), int(m.group(3)))
    except ValueError:
        return ''
    return '%02d.%02d.%04d' % (d.day, d.month, d.year)


def _ltr(s):
    """Numbers and dates keep their order inside the Hebrew line."""
    return '<bdi dir="ltr">%s</bdi>' % s


def _money(v, currency):
    n = _int(v, 0, 99_999_999)
    if n is None:
        return None
    return _ltr(('%s %s' % (format(n, ','), currency)) if currency else format(n, ','))


def _rows(pairs, cls=''):
    """A list of (label, value) or (label, value, class) as a definition list; the texts are escaped already."""
    body = []
    for p in pairs:
        c = ' class="%s"' % p[2] if len(p) > 2 else ''
        body.append('<dt%s>%s</dt><dd%s>%s</dd>\n' % (c, p[0], c, p[1]))
    return '<dl%s>\n%s</dl>\n' % (' class="%s"' % cls if cls else '', ''.join(body))


def plan_page(plan, site_name=None):
    """The read-only page of a plan (spec 07: "אתר, תאריכים, הרכב, ימים ותקציב"). Only the fields below are read,
    each by its kind; whatever else the plan holds is not shown. The fields, all optional:

        site (the site id; its name comes from the server's catalogue), site_name (used when the id is unknown),
        country, from, to (YYYY-MM-DD), days (ski days), adults, children, level (beginner, intermediate, advanced),
        cards: [{date, morning, lunch, afternoon}]  the day cards: names of areas and of the restaurant,
        gear: {shop, price}                         the shop and its price a day,
        budget: {pass, rent, food, total, partial, currency}   whole numbers; a missing one is "אין מחיר עדיין"
    """
    g = plan.get
    name = html.escape(site_name, quote=True) if site_name else _text(g('site_name'))
    country = _text(g('country'), 40)
    title = 'תוכנית טיול' + (': ' + name if name else '')
    out = [_HEAD % title]
    out.append('<h1>%s</h1>\n' % (', '.join(x for x in (name, country) if x) or 'תוכנית טיול'))
    d0, d1 = _date(g('from')), _date(g('to'))
    out.append('<p class="sub">תוכנית טיול%s</p>\n' % (
        ' · %s עד %s' % (_ltr(d0), _ltr(d1)) if d0 and d1 else ' · %s' % _ltr(d0) if d0 else ''))

    who = []
    for key, label, lo, hi in (('days', 'ימי גלישה', 1, 366), ('adults', 'מבוגרים', 0, 99), ('children', 'ילדים', 0, 99)):
        n = _int(g(key), lo, hi)
        if n is not None:
            who.append((label, _ltr(str(n))))
    if isinstance(g('level'), str) and g('level') in LEVELS:
        who.append(('רמת הגלישה', LEVELS[g('level')]))
    if who:
        out.append('<section>\n' + _rows(who) + '</section>\n')

    cards = g('cards') if isinstance(g('cards'), list) else []
    for i, c in enumerate([c for c in cards if isinstance(c, dict)][:PAGE_DAYS_MAX]):
        date = _date(c.get('date'))
        head = 'יום %s' % _ltr(str(i + 1)) + (' · ' + _ltr(date) if date else '')
        rows = [('בוקר', _text(c.get('morning')) or 'כל ההר'),
                ('צהריים', _text(c.get('lunch')) or 'עוד אין המלצה מגולשים'),
                ('אחר הצהריים', _text(c.get('afternoon')) or 'כל ההר')]
        out.append('<section>\n<h2>%s</h2>\n%s</section>\n' % (head, _rows(rows)))

    b = g('budget') if isinstance(g('budget'), dict) else {}
    currency = _text(b.get('currency'), 8)
    gear = g('gear') if isinstance(g('gear'), dict) else {}
    shop = _text(gear.get('shop'))
    if shop:
        price = _money(gear.get('price'), currency)
        out.append('<section>\n<h2>ציוד</h2>\n%s</section>\n' % _rows(
            [('השכרת ציוד', shop)] + ([('מחיר', '%s ליום' % price)] if price else [])))

    if b:
        rows = [(label, _money(b.get(key), currency) or 'אין מחיר עדיין')
                for key, label in (('pass', 'סקי-פס'), ('rent', 'השכרת ציוד'), ('food', 'אוכל על ההר'))]
        total = _money(b.get('total'), currency)
        if total:
            rows.append(('סך הכול' + (' (חלקי)' if b.get('partial') is True else ''), total, 'total'))
        out.append('<section>\n<h2>תקציב משוער</h2>\n%s<p class="note">הערכה בלבד. לא כולל טיסות, לינה והעברות. '
                   'במטבע המקומי של האתר, בלי המרה.</p>\n</section>\n' % _rows(rows, 'sum'))
    out.append(_TAIL)
    return ''.join(out)


def gone_page():
    """What an ended or unknown link shows (spec 12: "הכתובת מחזירה 'הדף הוסר'")."""
    return (_HEAD % HE_GONE) + '<h1>%s</h1>\n<p class="sub">הקישור בוטל או שתוקפו פג.</p>\n' % HE_GONE + _TAIL
