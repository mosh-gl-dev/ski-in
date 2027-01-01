"""What skiers add to a site (spec 07, "הוספת מידע" and "מידע על אתר"; spec 12, "תרומות של גולשים", "תוכן שגולשים
הוסיפו", "אישור תוכן"): a restaurant, a rental shop, a tip, parking and arrival, and a map correction in words.

An item is sent by an account and waits as "בבדיקה" (status `review`) until the admin approves or rejects it on
/admin/content. Approved items are public: anyone may read them by site, with the display name of the one who added
it as the credit and nothing else of the account. The sender sees its own items, in every state, through its account
(`GET /v1/me/items`); nobody else sees a pending or rejected item. The admin sees the items without the name or the
account of the sender (spec 12, "מסכי מנהל": "מה המנהל אינו רואה בו").

Kept (spec 12, "הנתונים שהשרת שומר"): an approved item until it is replaced or removed; a rejected one 12 months.
When the account is deleted its pending and rejected items go, and its approved ones stay with the credit
"גולש סקי-אין" (spec 12: "תוכן שאושר נשאר אחרי מחיקת חשבון").

Ski-pass prices per site (spec 12, "מחירי סקי-פס"; spec 07, the planner's budget) are set by the admin on the same
page and are sent with the items."""
import hashlib
import math
import re
import secrets

from .store import Err

KINDS = ('food', 'rent', 'tip', 'parking', 'fix')
SHOWN = ('food', 'rent', 'tip', 'parking')     # a map correction is a report to the admin, never shown on the page
KIND_HE = {'food': 'מסעדה', 'rent': 'השכרת ציוד', 'tip': 'טיפ', 'parking': 'חניה והגעה', 'fix': 'תיקון במפה'}

NAME_MIN, NAME_MAX = 2, 60       # spec 07: "שם המסעדה": 2 עד 60 תווים, לא רק ספרות או סימנים
TITLE_MIN, TITLE_MAX = 3, 80     # spec 07 / spec 10: "כותרת קצרה" 3 עד 80
DETAIL_MIN, DETAIL_MAX = 10, 500 # spec 07 / spec 10: "פירוט" 10 עד 500
ORDER_MAX = 500                  # spec 07: "מה כדאי להזמין": רשות, עד 500 תווים
PRICE_MIN, PRICE_MAX = 1, 999    # spec 07: "מספר שלם בין 1 ל-999"
ITEMS_PER_DAY = 20               # spec 07: "עד 20 פריטים למשתמש ביום, לפי ההגדרה 'היום'" (the site's day)
DUP_M = 150                      # spec 10: "מרחק לבדיקת כפילות תוכן" 150 מ׳
POINTS = 20                      # not in the spec (spec 12 names no value per kind; spec 08's example is 20)
KEEP_REJECTED_MS = 365 * 86_400_000   # spec 12: "תוכן שנדחה: 12 חודשים"
WITHDRAWN_KEEP_MS = 2 * 86_400_000    # not in the spec: an empty withdrawn row counts in its day's limit, then goes
REASON_TEXT_MAX = 200            # not in the spec: as the map queue's "other" reason
CREDIT_GONE = 'גולש סקי-אין'      # spec 12: the credit after the account was deleted
PASS_MAX = 100_000               # not in the spec: a day pass above this is a typo (yen included)
SHOWN_MAX = 500                  # not in the spec: items of one site in one answer

HE_FULL = 'הגעת למספר ההוספות להיום'                        # spec 07, "מגבלת שליחה"
HE_OUTSIDE = 'הנקודה מחוץ לשטח האתר'                         # spec 07: "נדחית עם הסבר"
HE_NO_NAME = 'צריך שם תצוגה לפני שליחת התרומה הראשונה'       # spec 10, rule 2

REASONS = {'wrong': 'מידע שגוי', 'duplicate': 'כפילות', 'offensive': 'תוכן פוגעני', 'ad': 'פרסומת',
           'other': 'אחר'}

# The local currency of a site by its main country (spec 07: "במטבע המקומי של האתר"); a country not listed has no
# currency and the phone shows the number alone. Not in the spec.
CURRENCY = {
    'CH': 'CHF', 'LI': 'CHF', 'US': 'USD', 'CA': 'CAD', 'JP': 'JPY', 'NO': 'NOK', 'SE': 'SEK', 'CZ': 'CZK',
    'PL': 'PLN', 'GB': 'GBP', 'AU': 'AUD', 'NZ': 'NZD', 'CL': 'CLP', 'AR': 'ARS', 'KR': 'KRW', 'CN': 'CNY',
    'GE': 'GEL', 'TR': 'TRY', 'RO': 'RON', 'HU': 'HUF', 'BA': 'BAM', 'RS': 'RSD', 'MK': 'MKD', 'AM': 'AMD',
    'KZ': 'KZT', 'IL': 'ILS', 'IN': 'INR', 'MA': 'MAD', 'ZA': 'ZAR', 'UA': 'UAH', 'BY': 'BYN', 'IS': 'ISK',
    'DK': 'DKK', 'AL': 'ALL', 'LB': 'LBP', 'IR': 'IRR', 'KG': 'KGS', 'UZ': 'UZS', 'AZ': 'AZN', 'PK': 'PKR',
    'LS': 'LSL', 'TW': 'TWD', 'KP': 'KPW',
}
EURO = {'AT', 'DE', 'FR', 'IT', 'ES', 'AD', 'SI', 'SK', 'FI', 'GR', 'BE', 'NL', 'LU', 'IE', 'PT', 'EE', 'LV', 'LT',
        'HR', 'BG', 'ME', 'XK', 'MC', 'SM', 'CY'}

SCHEMA = """
CREATE TABLE IF NOT EXISTS community_items(
  id TEXT PRIMARY KEY, site TEXT NOT NULL, kind TEXT NOT NULL, account TEXT, cid TEXT NOT NULL, name TEXT NOT NULL,
  detail TEXT NOT NULL, price INTEGER, rating INTEGER, lat REAL, lon REAL, status TEXT NOT NULL, updates TEXT,
  dup_of TEXT, day TEXT NOT NULL, created INTEGER NOT NULL, decided INTEGER, reason TEXT, points INTEGER NOT NULL);
CREATE UNIQUE INDEX IF NOT EXISTS community_cid ON community_items(account, cid);
CREATE INDEX IF NOT EXISTS community_site ON community_items(site, status);
CREATE TABLE IF NOT EXISTS community_log(t INTEGER NOT NULL, item TEXT NOT NULL, action TEXT NOT NULL, detail TEXT);
CREATE TABLE IF NOT EXISTS site_prices(site TEXT PRIMARY KEY, adult INTEGER, child INTEGER, season TEXT,
  t INTEGER NOT NULL);
"""
# status: review (בבדיקה), approved, rejected, replaced (an approved item an approved update took the place of),
# removed (the admin took an approved item down), withdrawn (the sender deleted it while pending: content emptied). `day` is the site's day of the sending (the daily limit).
# community_log: the admin's decisions, without any account.


def _clean(s):
    return ' '.join(str(s or '').split())


def _text(s):
    """Free text keeps its line breaks, not runs of blank lines or spaces at the ends."""
    lines = [' '.join(x.split()) for x in str(s or '').replace('\r', '').split('\n')]
    out, blank = [], 0
    for x in lines:
        blank = blank + 1 if not x else 0
        if blank <= 1:
            out.append(x)
    return '\n'.join(out).strip()


def same_name(a, b):
    """Spec 07, "כפילות": the same after dropping spaces, capitals and punctuation ("Pardorama" = "pardo-rama")."""
    return fold(a) == fold(b) and fold(a) != ''


def fold(s):
    return ''.join(ch for ch in str(s or '').casefold() if ch.isalnum())


def _dist_m(lat1, lon1, lat2, lon2):
    k = math.cos(math.radians((lat1 + lat2) / 2)) * 111_320.0
    return math.hypot((lon2 - lon1) * k, (lat2 - lat1) * 111_200.0)


def currency_of(site):
    cc = site.cc[0] if site.cc else ''
    return 'EUR' if cc in EURO else CURRENCY.get(cc)


def reason_he(stored):
    """The rejection reason as the sender reads it, one sentence (spec 08, "סיבת הדחייה, משפט אחד"): the words of
    the reason the admin chose, and what the admin wrote after them; "אחר" gives the written words alone. Stored as
    `key` or `key:text` (decide). None when nothing is stored."""
    if not stored:
        return None
    key, _, text = str(stored).partition(':')
    he = REASONS.get(key)
    if he is None:
        return str(stored)
    if not text:
        return he
    return text if key == 'other' else '%s: %s' % (he, text)


class Community:
    def __init__(self, store, log=print):
        self.st, self.log = store, log
        store.db.executescript(SCHEMA)
        store.sweep_hooks.append(self.sweep)
        store.delete_hooks.append(self.forget_account)
        self.tok = None                           # the edit flow's daily count of proposals (a map correction counts)

    # ------------------------------------------------------------------ checks

    def site(self, site_id):
        s = self.st.cat.by_id.get(str(site_id or ''))
        if s is None:
            raise Err(404, 'no_site')
        return s

    def _fields(self, s, b):
        """The fields of a body, checked by the rules of its kind (spec 07, "כללים ובדיקות קלט")."""
        kind = b.get('kind')
        if kind not in KINDS:
            raise Err(400, 'bad_kind')
        name = _clean(b.get('name'))
        detail = _text(b.get('detail'))
        if kind == 'food':
            if not NAME_MIN <= len(name) <= NAME_MAX or not any(ch.isalpha() for ch in name):
                raise Err(400, 'bad_name', 'שם המסעדה: 2 עד 60 תווים')
            if len(detail) > ORDER_MAX:
                raise Err(400, 'bad_order')
        else:
            if not TITLE_MIN <= len(name) <= TITLE_MAX:
                raise Err(400, 'bad_title', 'כותרת קצרה: 3 עד 80 תווים')
            need = kind in ('tip', 'parking', 'fix')
            if (need or detail) and not DETAIL_MIN <= len(detail) <= DETAIL_MAX:
                raise Err(400, 'bad_detail', 'פירוט: 10 עד 500 תווים')
        price = b.get('price')
        if kind in ('food', 'rent') and price not in (None, ''):
            if isinstance(price, bool) or not isinstance(price, int) or not PRICE_MIN <= price <= PRICE_MAX:
                raise Err(400, 'bad_price', 'מחיר: מספר שלם בין 1 ל-999')
        else:
            price = None
        rating = b.get('rating') if kind == 'food' else None
        if kind == 'food' and (isinstance(rating, bool) or not isinstance(rating, int) or not 1 <= rating <= 5):
            raise Err(400, 'bad_rating')
        lat, lon = b.get('lat'), b.get('lon')
        if lat is None or lon is None:
            if kind in ('food', 'rent', 'fix'):           # spec 07: "איפה על ההר": חובה במסעדה, השכרה ותיקון
                raise Err(400, 'need_point')
            lat = lon = None
        else:
            try:
                lat, lon = float(lat), float(lon)
            except (TypeError, ValueError):
                raise Err(400, 'bad_point')
            if not s.at(lat, lon):                        # "בשטח האתר": the outline and 2 km, so the village counts
                raise Err(400, 'outside_site', HE_OUTSIDE)
        return kind, name, detail, price, rating, lat, lon

    def duplicate(self, s, kind, name, lat, lon, skip=None):
        """Spec 07: an approved restaurant or shop with the same name within 150 m. (id, name) or None."""
        if kind not in ('food', 'rent') or lat is None:
            return None
        for iid, n, la, lo in self.st.q("SELECT id, name, lat, lon FROM community_items WHERE site=? AND kind=? "
                                        "AND status='approved' AND lat IS NOT NULL", s.id, kind):
            if iid != skip and same_name(n, name) and _dist_m(lat, lon, la, lo) <= DUP_M:
                return iid, n
        return None

    # ------------------------------------------------------------------ the phone's calls

    def add(self, aid, site_id, b):
        s = self.site(site_id)
        name_row = self.st.one('SELECT name FROM accounts WHERE id=?', aid)
        if not name_row or not name_row[0]:
            raise Err(409, 'no_name', HE_NO_NAME)
        cid = str(b.get('cid') or '')[:32] or secrets.token_hex(8)
        old = self.st.one('SELECT id, status, points FROM community_items WHERE account=? AND cid=?', aid, cid)
        if old:                                            # a queued item sent again is kept once (spec 12)
            return {'ok': True, 'item': old[0], 'status': old[1], 'points': old[2]}
        kind, name, detail, price, rating, lat, lon = self._fields(s, b)
        updates = str(b.get('updates') or '') or None
        if updates and not self.st.one("SELECT 1 FROM community_items WHERE id=? AND site=? AND kind=? "
                                       "AND status='approved'", updates, s.id, kind):
            raise Err(404, 'no_item')
        now = self.st.clock()
        day = s.local_day(now)[0]
        n = self.st.one('SELECT COUNT(*) FROM community_items WHERE account=? AND day=?', aid, day)[0]
        if n >= ITEMS_PER_DAY:
            raise Err(429, 'items_full', HE_FULL)
        if kind == 'fix' and self.tok is not None and self.tok.submit_full(aid, day):
            # spec 07: a map correction is a proposal, so it counts in the 20 proposals of spec 10, rule 21 too
            from .token import HE_PROPOSALS_FULL
            raise Err(429, 'proposals_full', HE_PROPOSALS_FULL)
        dup = None if updates else self.duplicate(s, kind, name, lat, lon)
        iid = secrets.token_hex(8)
        self.st.q('INSERT INTO community_items VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)', iid, s.id, kind, aid,
                  cid, name, detail, price, rating, lat, lon, 'review', updates, dup[0] if dup else None, day, now,
                  None, None, POINTS)
        if kind == 'fix' and self.tok is not None:
            self.tok.count_submit(aid, day)
        return {'ok': True, 'item': iid, 'status': 'review', 'points': POINTS}

    def check(self, site_id, b):
        s = self.site(site_id)
        lat, lon = b.get('lat'), b.get('lon')
        try:
            lat, lon = (None, None) if lat is None or lon is None else (float(lat), float(lon))
        except (TypeError, ValueError):
            raise Err(400, 'bad_point')
        d = self.duplicate(s, b.get('kind'), _clean(b.get('name')), lat, lon)
        return {'dup': {'id': d[0], 'name': d[1]} if d else None}

    def public(self, site_id):
        """The approved items of a site, each kind in the page's order, with the credit and the site's prices."""
        s = self.site(site_id)
        rows = self.st.q("SELECT c.id, c.kind, c.name, c.detail, c.price, c.rating, c.lat, c.lon, c.decided, "
                         "a.name, a.avatar FROM community_items c LEFT JOIN accounts a ON a.id=c.account "
                         "WHERE c.site=? AND c.status='approved' AND c.kind IN ('food','rent','tip','parking')", s.id)
        items = [self._view(r) for r in rows]
        items.sort(key=_order)
        items = items[:SHOWN_MAX]
        rev = hashlib.sha1(','.join('%s:%s' % (x['id'], x['t']) for x in items).encode()).hexdigest()[:12]
        for x in items:
            del x['t']                                     # the order is given; no exact time leaves the server
        p = self.st.one('SELECT adult, child, season FROM site_prices WHERE site=?', s.id)
        cur = currency_of(s)
        return {'site': s.id, 'currency': cur, 'items': items, 'rev': rev, 'points': POINTS,
                'pass': {'adult': p[0], 'child': p[1], 'season': p[2], 'currency': cur} if p else None}

    @staticmethod
    def _view(r):
        iid, kind, name, detail, price, rating, lat, lon, decided, by, avatar = r
        female = False
        if avatar:                                         # spec 05: the first of the nine choices is "מי אני"
            try:
                female = int(str(avatar).strip('[]').split(',')[0]) % 2 == 1
            except ValueError:
                female = False
        return {'id': iid, 'kind': kind, 'name': name, 'detail': detail, 'price': price, 'rating': rating,
                'lat': lat, 'lon': lon, 'by': by or CREDIT_GONE, 'female': female, 't': decided or 0}

    def mine(self, aid, site_id=None):
        """My items in every state (spec 08, "התרומות שלי": "מהשרת: רשימת התרומות, המצב של כל אחת, הנקודות וסיבת
        הדחייה"). `points` are the approved ones only, so their sum is the total; `expect` is what an item in review
        will bring ("תוכן בבדיקה מוצג עם הנקודות הצפויות"); `reason` is the admin's, for a rejected item only."""
        sql = ('SELECT id, site, kind, name, detail, price, rating, lat, lon, status, points, day, reason '
               'FROM community_items WHERE account=? AND status IN (\'review\', \'approved\', \'rejected\')')
        args = [aid]
        if site_id:
            sql += ' AND site=?'
            args.append(str(site_id))
        rows = self.st.q(sql + ' ORDER BY created DESC', *args)
        return {'items': [{'id': r[0], 'site': r[1], 'kind': r[2], 'name': r[3], 'detail': r[4], 'price': r[5],
                           'rating': r[6], 'lat': r[7], 'lon': r[8], 'status': r[9],
                           'points': r[10] if r[9] == 'approved' else 0,
                           'expect': r[10] if r[9] == 'review' else 0, 'date': r[11],
                           'reason': reason_he(r[12]) if r[9] == 'rejected' else None} for r in rows]}

    def withdraw(self, aid, iid):
        """Spec 07 (open question, the recommendation): an item may be deleted while it is still "בבדיקה". Its
        content goes at once; an empty row stays until the day is over, so that sending and withdrawing does not get
        round the 20 items a day."""
        with self.st.tx() as db:
            n = db.execute("UPDATE community_items SET status='withdrawn', name='', detail='', price=NULL, "
                           "rating=NULL, lat=NULL, lon=NULL, updates=NULL, dup_of=NULL, decided=? "
                           "WHERE id=? AND account=? AND status='review'", (self.st.clock(), iid, aid)).rowcount
        if not n:
            raise Err(404, 'no_item')
        return {'ok': True}

    # ------------------------------------------------------------------ the admin

    def admin_list(self, tab='review', site=''):
        status = {'review': ('review',), 'approved': ('approved',), 'rejected': ('rejected', 'removed')}.get(tab)
        if status is None:
            raise Err(400, 'bad_tab')
        counts = {t: self.st.one('SELECT COUNT(*) FROM community_items WHERE status IN (%s)' %
                                 ','.join('?' * len(v)), *v)[0]
                  for t, v in (('review', ('review',)), ('approved', ('approved',)),
                               ('rejected', ('rejected', 'removed')))}
        sql = ('SELECT id, site, kind, name, detail, price, rating, lat, lon, status, updates, dup_of, created, '
               'reason FROM community_items WHERE status IN (%s)' % ','.join('?' * len(status)))
        args = list(status)
        if site:
            sql += ' AND site=?'
            args.append(site)
        sql += ' ORDER BY created' + ('' if tab == 'review' else ' DESC') + ' LIMIT 300'
        now = self.st.clock()
        out = []
        for r in self.st.q(sql, *args):
            s = self.st.cat.by_id.get(r[1])
            out.append({'id': r[0], 'site': r[1], 'site_he': (s.he or s.en) if s else r[1], 'kind': r[2],
                        'kind_he': KIND_HE.get(r[2], r[2]), 'name': r[3], 'detail': r[4], 'price': r[5],
                        'rating': r[6], 'lat': r[7], 'lon': r[8], 'status': r[9], 'updates': self._ref(r[10]),
                        'dup_of': self._ref(r[11]), 'age_h': max(0, (now - r[12]) // 3_600_000),
                        'reason': REASONS.get((r[13] or '').split(':')[0], r[13]) if r[13] else None,
                        'currency': currency_of(s) if s else None})
        sites = sorted({r[0] for r in self.st.q('SELECT DISTINCT site FROM community_items')})
        return {'counts': counts, 'items': out, 'reasons': [{'key': k, 'he': v} for k, v in REASONS.items()],
                'sites': [{'id': x, 'he': (self.st.cat.by_id[x].he or self.st.cat.by_id[x].en)}
                          for x in sites if x in self.st.cat.by_id]}

    def _ref(self, iid):
        if not iid:
            return None
        r = self.st.one('SELECT name FROM community_items WHERE id=?', iid)
        return {'id': iid, 'name': r[0]} if r else None

    def decide(self, iid, action, b):
        r = self.st.one('SELECT status, account, site, updates, points FROM community_items WHERE id=?', iid)
        if not r:
            raise Err(404, 'no_item')
        status, acc, site, updates, points = r
        now = self.st.clock()
        if action == 'approve':
            if status != 'review':
                raise Err(409, 'decided')
            with self.st.tx() as db:
                db.execute("UPDATE community_items SET status='approved', decided=? WHERE id=?", (now, iid))
                if updates:                                # "לעדכן אותו במקום להוסיף": the update takes its place
                    db.execute("UPDATE community_items SET status='replaced', decided=? WHERE id=? "
                               "AND status='approved'", (now, updates))
                if acc:                                    # the points of spec 07, once approved; paid out later
                    db.execute("INSERT OR IGNORE INTO partner_points VALUES(?,?,?,?,'todo',?)",
                               (acc, 'c:' + iid, site, points, now))
                db.execute('INSERT INTO community_log VALUES(?,?,?,?)', (now, iid, 'approve', None))
        elif action == 'reject':
            if status != 'review':
                raise Err(409, 'decided')
            reason = str(b.get('reason') or '')
            if reason not in REASONS:
                raise Err(400, 'need_reason', 'בחרו סיבה')
            text = _clean(b.get('text'))[:REASON_TEXT_MAX]
            if reason == 'other' and len(text) < 3:
                raise Err(400, 'need_reason', 'כתבו סיבה')
            full = reason + (':' + text if text else '')
            with self.st.tx() as db:
                db.execute("UPDATE community_items SET status='rejected', decided=?, reason=? WHERE id=?",
                           (now, full, iid))
                db.execute('INSERT INTO community_log VALUES(?,?,?,?)', (now, iid, 'reject', full))
        elif action == 'remove':
            if status != 'approved':
                raise Err(409, 'not_approved')
            with self.st.tx() as db:
                db.execute("UPDATE community_items SET status='removed', decided=? WHERE id=?", (now, iid))
                db.execute('INSERT INTO community_log VALUES(?,?,?,?)', (now, iid, 'remove', None))
        else:
            raise Err(404, 'no_route')
        return {'ok': True}

    def prices(self, site_id):
        s = self.site(site_id)
        p = self.st.one('SELECT adult, child, season FROM site_prices WHERE site=?', s.id)
        return {'site': s.id, 'he': s.he or s.en, 'currency': currency_of(s),
                'adult': p[0] if p else None, 'child': p[1] if p else None, 'season': p[2] if p else ''}

    def set_prices(self, site_id, b, ip=None):
        s = self.site(site_id)
        vals = []
        for k in ('adult', 'child'):
            v = b.get(k)
            if v in (None, ''):
                vals.append(None)
            elif isinstance(v, bool) or not isinstance(v, int) or not 1 <= v <= PASS_MAX:
                raise Err(400, 'bad_price', 'מחיר: מספר שלם')
            else:
                vals.append(v)
        season = _clean(b.get('season'))[:20]
        if vals == [None, None]:
            self.st.q('DELETE FROM site_prices WHERE site=?', s.id)
        else:
            self.st.q('INSERT OR REPLACE INTO site_prices VALUES(?,?,?,?,?)', s.id, vals[0], vals[1], season,
                      self.st.clock())
        self.st.admin_log(ip, 'prices %s' % s.id)
        return dict(self.prices(s.id), ok=True)

    # ------------------------------------------------------------------ keeping

    def forget_account(self, aid):
        """Pending and rejected items go with the account; approved ones stay without it ("גולש סקי-אין")."""
        self.st.db.execute("DELETE FROM community_items WHERE account=? AND status NOT IN ('approved', 'replaced', "
                           "'removed')", (aid,))
        self.st.db.execute('UPDATE community_items SET account=NULL WHERE account=?', (aid,))

    def sweep(self):
        cut = self.st.clock() - KEEP_REJECTED_MS
        self.st.q("DELETE FROM community_items WHERE status IN ('rejected', 'replaced', 'removed') AND decided<?", cut)
        self.st.q("DELETE FROM community_items WHERE status='withdrawn' AND created<?",
                  self.st.clock() - WITHDRAWN_KEEP_MS)
        self.st.q('DELETE FROM community_log WHERE t<?', cut)

    # ------------------------------------------------------------------ HTTP

    def install(self, app):
        self.tok = app.tok
        self.admin = app.admin
        r = app.route
        r('GET', r'/v1/sites/(?P<site>[0-9a-f]{12})/items', self.h_public, auth='quiet')
        r('POST', r'/v1/sites/(?P<site>[0-9a-f]{12})/items', self.h_add)
        r('POST', r'/v1/sites/(?P<site>[0-9a-f]{12})/items/check', self.h_check)
        r('GET', r'/v1/me/items', self.h_mine)
        r('DELETE', r'/v1/me/items/(?P<iid>[0-9a-f]{16})', self.h_withdraw)
        r('GET', r'/admin/content', self.h_page, auth=None)
        r('GET', r'/admin/api/content', self.h_list, auth='admin')
        r('POST', r'/admin/api/content/(?P<iid>[0-9a-f]{16})/(?P<action>approve|reject|remove)', self.h_decide,
          auth='admin')
        r('GET', r'/admin/api/prices/(?P<site>[0-9a-f]{12})', self.h_prices, auth='admin')
        r('POST', r'/admin/api/prices/(?P<site>[0-9a-f]{12})', self.h_set_prices, auth='admin')

    def h_public(self, rq, site):
        return 200, self.public(site)

    def h_add(self, rq, site):
        return 200, self.add(rq.aid, site, rq.json())

    def h_check(self, rq, site):
        return 200, self.check(site, rq.json())

    def h_mine(self, rq):
        return 200, self.mine(rq.aid, rq.query.get('site'))

    def h_withdraw(self, rq, iid):
        return 200, self.withdraw(rq.aid, iid)

    def h_page(self, rq):
        from . import admin as admin_html
        ok = self.admin is not None and self.admin.check(rq.cookie('adm'))
        html = admin_html.CONTENT_HTML if ok else admin_html.LOGIN_HTML.replace('%ERR%', '')
        return 200, html.encode('utf-8'), {'Content-Type': 'text/html; charset=utf-8'}

    def h_list(self, rq):
        site = rq.query.get('site') or ''
        return 200, self.admin_list(rq.query.get('tab') or 'review', site if re.fullmatch('[0-9a-f]{12}', site) else '')

    def h_decide(self, rq, iid, action):
        return 200, self.decide(iid, action, rq.json())

    def h_prices(self, rq, site):
        return 200, self.prices(site)

    def h_set_prices(self, rq, site):
        return 200, self.set_prices(site, rq.json(), rq.ip)


def _order(x):
    """Spec 07: "דירוג גבוה קודם, ובשוויון החדש קודם. טיפים לפי החדש קודם"; the kinds in the page's order."""
    k = SHOWN.index(x['kind'])
    if x['kind'] in ('food', 'rent'):
        return k, -(x['rating'] or 0), -x['t']
    return k, 0, -x['t']
