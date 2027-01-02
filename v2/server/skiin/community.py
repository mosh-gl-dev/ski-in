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
page and are sent with the items.

A photo (kind `photo`; spec 07: "כל תמונה מוקטנת בטלפון לצלע ארוכה של 1,600 פיקסלים ... נתוני המיקום והמכשיר שבקובץ
נמחקים") is one JPEG per item, sent in the item's body. The file is kept under the data folder with a random name and
is given only once the item is approved (and to its sender while it waits, and to the admin who decides). It goes
with the item: on a rejection, a removal, a withdrawal and when the account is deleted. A file that still carries a
position (an Exif GPS part) is refused, and every other note in the file (camera, time, comments) is cut off before
it is stored, so only the picture is kept.

The photos share the data volume with the database, so they are bounded before a file is written: a daily and a
waiting number per account, a waiting number per site and for the whole server, a total of stored bytes, and free
room that is always left on the volume for the database.

A wrong or outdated item is reported from the site's page (spec 07, open question: "דרך לדווח על פריט שגוי או לא
מעודכן"): `POST /v1/sites/<site>/items/<item>/report` with one of four reasons and no text. One report per account
per item; the item stays on the page and the admin sees the number of reports and their reasons in "אישור תוכן"."""
import base64
import binascii
import hashlib
import math
import os
import re
import secrets
import shutil
import tempfile

from .store import Err

KINDS = ('food', 'rent', 'tip', 'parking', 'fix', 'photo')
SHOWN = ('food', 'rent', 'tip', 'parking', 'photo')   # a map correction is a report to the admin, never on the page
KIND_HE = {'food': 'מסעדה', 'rent': 'השכרת ציוד', 'tip': 'טיפ', 'parking': 'חניה והגעה', 'fix': 'תיקון במפה',
           'photo': 'תמונה'}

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
PHOTO_MAX_BYTES = 600_000        # not in the spec: the JPEG of one photo (the phone sends 525 KB at most)
PHOTO_MAX_EDGE = 1600            # spec 07 / spec 10: "צלע ארוכה של תמונה שנשלחת" 1,600 פיקסלים
PHOTO_MIN_EDGE = 32              # not in the spec: smaller than this is not a photo of a place
PHOTO_ORPHAN_MS = 3_600_000      # not in the spec: a file without an item is deleted once it is an hour old
BATCH_MAX = 32                   # the phone's id of photos sent together (spec 08: "קבוצת תמונות ... שורה אחת")
ICC_MAX_BYTES = 65_536           # not in the spec: a colour profile above this is cut off (a usual one is 0.5-4 KB)
# Not in the spec: how much room the photos may take. They sit on the volume of the database (1 GB), and a photo in
# review stays until the admin decides, so each number is a bound on files nobody looked at yet.
PHOTOS_PER_DAY = 10              # photos of one account in one site day (two full sends of 5)
PHOTOS_WAITING_ACCOUNT = 20      # photos of one account in review, over all days and sites
PHOTOS_WAITING_SITE = 200        # photos in review of one site (120 MB at the most)
PHOTOS_WAITING_ALL = 500         # photos in review on the whole server (300 MB at the most)
PHOTO_STORE_MAX_BYTES = 500_000_000   # all stored photos together, approved ones included
PHOTO_DISK_RESERVE = 200_000_000      # free bytes always left on the volume for the database
REPORTS_PER_DAY = 20             # not in the spec: reports of wrong items one account may send in 24 hours

HE_FULL = 'הגעת למספר ההוספות להיום'                        # spec 07, "מגבלת שליחה"
HE_OUTSIDE = 'הנקודה מחוץ לשטח האתר'                         # spec 07: "נדחית עם הסבר"
HE_NO_NAME = 'צריך שם תצוגה לפני שליחת התרומה הראשונה'       # spec 10, rule 2
HE_PHOTO_BAD = 'הקובץ אינו תמונה שאפשר לשלוח'
HE_PHOTO_BIG = 'התמונה גדולה מדי'
HE_PHOTO_GPS = 'בתמונה נשאר מיקום הצילום, ולכן היא לא נשמרה'
HE_PHOTOS_FULL = 'הגעת למספר התמונות להיום'
HE_PHOTOS_WAITING = 'יש לך כבר הרבה תמונות בבדיקה. אפשר להוסיף עוד אחרי שייבדקו'
HE_PHOTOS_BUSY = 'הרבה תמונות ממתינות עכשיו לבדיקה. נסו שוב מאוחר יותר'
HE_REPORTS_FULL = 'הגעת למספר הדיווחים להיום'

REASONS = {'wrong': 'מידע שגוי', 'duplicate': 'כפילות', 'offensive': 'תוכן פוגעני', 'ad': 'פרסומת',
           'other': 'אחר'}
# What the phone sends with "דווח על פריט שגוי" (v2/app sitepage/SitePageModel.kt, ReportReason), in the page's order.
REPORT_REASONS = {'wrong': 'מידע שגוי', 'old': 'לא מעודכן', 'closed': 'המקום נסגר', 'offensive': 'תוכן פוגעני'}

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
CREATE TABLE IF NOT EXISTS community_reports(item TEXT NOT NULL, account TEXT NOT NULL, reason TEXT NOT NULL,
  t INTEGER NOT NULL, PRIMARY KEY(item, account));
CREATE INDEX IF NOT EXISTS community_reports_account ON community_reports(account, t);
"""
# community_reports: who reported which approved item as wrong, and why (one row per account per item). A row goes
# with its account, and with its item once the item is no longer on the page.
# Added after the first release (Store._add_column): photo (the random name of the file under photos/, NULL once the
# file is gone), photo_w, photo_h (pixels), batch (the phone's id of photos sent together), photo_bytes (the size of
# the stored file; NULL on a row older than the column, counted as the largest a photo can be).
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


def _bad_photo():
    return Err(400, 'bad_photo', HE_PHOTO_BAD)


def _exif_gps(tiff):
    """Does the TIFF block of an Exif part point at a GPS folder (tag 0x8825). A block that cannot be read counts
    as one that does: nothing proves it carries no position."""
    try:
        order = {b'II': 'little', b'MM': 'big'}[bytes(tiff[:2])]
        num = lambda at, n: int.from_bytes(tiff[at:at + n], order)           # noqa: E731
        if len(tiff) < 8 or num(2, 2) != 42:
            return True
        todo, seen = [num(4, 4)], set()
        while todo:
            at = todo.pop()
            if at == 0 or at in seen:
                continue
            seen.add(at)
            if len(seen) > 16 or at + 2 > len(tiff):
                return True
            count = num(at, 2)
            if at + 2 + count * 12 + 4 > len(tiff) + 4:
                return True
            for k in range(count):
                e = at + 2 + k * 12
                tag = num(e, 2)
                if tag == 0x8825:
                    return True
                if tag == 0x8769:                          # the Exif folder: looked into as well
                    todo.append(num(e + 8, 4))
            todo.append(num(at + 2 + count * 12, 4))       # the next folder (the small picture)
        return False
    except (KeyError, IndexError, ValueError):
        return True


def read_jpeg(data):
    """Checks that `data` is one whole JPEG picture within the limits and returns (the file without its notes,
    width, height). Read by its parts, no image library: the start and end marks, every part by its length, the
    size from the frame header (SOF), the picture data up to the next mark.

    Refused: anything that is not such a file, a file with bytes after its end, a picture over 600 KB or with a side
    over 1,600 px, a file whose Exif or XMP part carries a position (`photo_gps`), a kind of JPEG phones and
    browsers do not show (only the usual three are taken: baseline, extended and progressive Huffman, 8 bits, grey
    or three colours), and a file with less picture data than its size needs (`_min_data`: an empty or cut scan).
    Cut off and not stored: every Exif / XMP / IPTC part and every comment, so the camera, the time and the small
    inner picture are not kept. Of the colour parts only what is known by its shape stays: the 16-byte JFIF header
    (never a JFXX part or a header with a small picture in it), Adobe's 12-byte colour mark, and an ICC profile
    whose chunks are whole, in order and within 64 KB (`_icc_ok`; any other profile is cut off).

    The picture data itself is not decoded (no image library on the server): what is stored is shown to the admin
    before anyone else sees it."""
    if not isinstance(data, (bytes, bytearray)) or len(data) < 64:
        raise _bad_photo()
    if len(data) > PHOTO_MAX_BYTES:
        raise Err(413, 'photo_big', HE_PHOTO_BIG)
    data = bytes(data)
    if data[:3] != b'\xff\xd8\xff':
        raise _bad_photo()
    n, i, out, size, scans = len(data), 2, [b'\xff\xd8'], None, 0
    icc, coded = [], 0                                     # the places of the ICC chunks in `out`; picture data bytes
    while True:
        if i >= n or data[i] != 0xFF:
            raise _bad_photo()
        while i < n and data[i] == 0xFF:                   # a mark may be led by fill bytes
            i += 1
        if i >= n:
            raise _bad_photo()
        m = data[i]
        i += 1
        if m == 0xD9:                                      # the end: nothing may follow it
            if i != n:
                raise _bad_photo()
            out.append(b'\xff\xd9')
            break
        if m in (0x00, 0x01, 0xD8) or 0xD0 <= m <= 0xD7 or i + 2 > n:
            raise _bad_photo()
        ln = int.from_bytes(data[i:i + 2], 'big')
        if ln < 2 or i + ln > n:
            raise _bad_photo()
        seg = data[i + 2:i + ln]
        whole = b'\xff' + bytes([m]) + data[i:i + ln]
        i += ln
        if m == 0xE1:                                      # Exif or XMP: never kept
            if seg[:6] == b'Exif\x00\x00':
                if _exif_gps(seg[6:]):
                    raise Err(400, 'photo_gps', HE_PHOTO_GPS)
            elif b'GPS' in seg:
                raise Err(400, 'photo_gps', HE_PHOTO_GPS)
        elif m == 0xE0:                                    # JFIF: the plain header only, no small picture in it
            if len(seg) == 14 and seg[:5] == b'JFIF\x00' and seg[12:14] == b'\x00\x00':
                out.append(whole)
        elif m == 0xEE:                                    # Adobe's colour mark, by its fixed size
            if len(seg) == 12 and seg[:5] == b'Adobe':
                out.append(whole)
        elif m == 0xE2 and seg[:12] == b'ICC_PROFILE\x00':
            icc.append(len(out))
            out.append(whole)
        elif 0xE0 <= m <= 0xEF or m == 0xFE:               # other notes of the camera or an editor, and comments
            pass
        elif m in (0xC0, 0xC1, 0xC2):                      # lossless and arithmetic coding are shown by nobody
            if size is not None or len(seg) < 6 or seg[0] != 8 or seg[5] not in (1, 3) or len(seg) != 6 + 3 * seg[5]:
                raise _bad_photo()
            size = (int.from_bytes(seg[3:5], 'big'), int.from_bytes(seg[1:3], 'big'))
            out.append(whole)
        elif m == 0xDA:                                    # a scan: its header, then picture data to the next mark
            if size is None:
                raise _bad_photo()
            scans += 1
            j = i
            while True:
                j = data.find(b'\xff', j)
                if j < 0 or j + 1 >= n:
                    raise _bad_photo()
                nxt = data[j + 1]
                if nxt == 0x00 or 0xD0 <= nxt <= 0xD7:
                    j += 2
                elif nxt == 0xFF:
                    j += 1
                else:
                    break
            out.append(whole)
            out.append(data[i:j])
            coded += j - i
            i = j
        elif m in (0xDB, 0xC4, 0xDD, 0xCC):                # the tables and the restart interval
            out.append(whole)
        else:
            raise _bad_photo()
    if size is None or not scans:
        raise _bad_photo()
    w, h = size
    if min(w, h) < PHOTO_MIN_EDGE:
        raise _bad_photo()
    if max(w, h) > PHOTO_MAX_EDGE:
        raise Err(413, 'photo_big', HE_PHOTO_BIG)
    if coded < _min_data(w, h):
        raise _bad_photo()
    if icc and not _icc_ok([out[k][4:] for k in icc]):
        for k in icc:
            out[k] = b''
    return b''.join(out), w, h


def _min_data(w, h):
    """The fewest bytes of picture data a Huffman JPEG of this size can have: every 8x8 block of the full-size
    colour part is written with one bit at least. Less than this is an empty or a cut picture."""
    return (((w + 7) // 8) * ((h + 7) // 8) + 7) // 8


def _icc_ok(chunks):
    """Are the ICC parts one whole colour profile: each `ICC_PROFILE\\0`, its number and the count, every number
    once, and together a profile that states its own length and carries the profile mark, within ICC_MAX_BYTES."""
    try:
        count = chunks[0][13]
        if count < 1 or len(chunks) != count:
            return False
        parts = {}
        for c in chunks:
            if len(c) < 14 or c[13] != count or not 1 <= c[12] <= count or c[12] in parts:
                return False
            parts[c[12]] = c[14:]
        profile = b''.join(parts[k] for k in range(1, count + 1))
        return (128 <= len(profile) <= ICC_MAX_BYTES and int.from_bytes(profile[:4], 'big') == len(profile)
                and profile[36:40] == b'acsp')
    except IndexError:
        return False


def photo_of(b):
    """The checked picture of a `photo` item's body (`photo`: the JPEG in base64): (bytes, width, height)."""
    raw = b.get('photo')
    if not isinstance(raw, str) or not raw:
        raise Err(400, 'need_photo', HE_PHOTO_BAD)
    if len(raw) > PHOTO_MAX_BYTES * 4 // 3 + 8:
        raise Err(413, 'photo_big', HE_PHOTO_BIG)
    try:
        data = base64.b64decode(raw, validate=True)
    except (binascii.Error, ValueError):
        raise _bad_photo()
    return read_jpeg(data)


def _photo_dir(store):
    """photos/ beside the database file (the data folder); a database in memory gets a folder of its own."""
    for row in store.db.execute('PRAGMA database_list'):
        if row[1] == 'main' and row[2]:
            return os.path.join(os.path.dirname(row[2]), 'photos')
    return tempfile.mkdtemp(prefix='skiin-photos-')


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
    def __init__(self, store, log=print, photo_dir=None):
        self.st, self.log = store, log
        store.db.executescript(SCHEMA)
        for column, kind in (('photo', 'TEXT'), ('photo_w', 'INTEGER'), ('photo_h', 'INTEGER'), ('batch', 'TEXT'),
                             ('photo_bytes', 'INTEGER')):
            store._add_column('community_items', column, kind)
        store.db.execute('CREATE INDEX IF NOT EXISTS community_photo ON community_items(photo)')
        self.photo_dir = photo_dir or _photo_dir(store)
        os.makedirs(self.photo_dir, exist_ok=True)
        self.disk_free = lambda: shutil.disk_usage(self.photo_dir).free    # the tests put their own number here
        self.orphans_at = 0                       # when files without an item were last looked for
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
            # spec 07: "כותרת קצרה ... בסוג 'תמונה' רשות"
            if not (kind == 'photo' and not name) and not TITLE_MIN <= len(name) <= TITLE_MAX:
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

    # ------------------------------------------------------------------ the photo files

    def _photo_path(self, name):
        return os.path.join(self.photo_dir, name + '.jpg')

    def _photo_room(self, aid, s, day):
        """Is there room for one more photo, asked before the file is read or written. The photos sit on the volume
        of the database and one in review stays until the admin decides, so a full volume would stop every write of
        the server. Each account has a small number a day and in review; a site and the whole server have a number
        in review; the stored photos have a total; and free room is always left on the volume."""
        one = self.st.one
        if one("SELECT COUNT(*) FROM community_items WHERE account=? AND day=? AND kind='photo'",
               aid, day)[0] >= PHOTOS_PER_DAY:
            raise Err(429, 'photos_full', HE_PHOTOS_FULL)
        waiting = "SELECT COUNT(*) FROM community_items WHERE status='review' AND photo IS NOT NULL"
        if one(waiting + ' AND account=?', aid)[0] >= PHOTOS_WAITING_ACCOUNT:
            raise Err(429, 'photos_waiting', HE_PHOTOS_WAITING)
        if one(waiting + ' AND site=?', s.id)[0] >= PHOTOS_WAITING_SITE or one(waiting)[0] >= PHOTOS_WAITING_ALL:
            raise Err(429, 'photos_busy', HE_PHOTOS_BUSY)
        stored = one('SELECT COALESCE(SUM(COALESCE(photo_bytes, ?)), 0) FROM community_items '
                     'WHERE photo IS NOT NULL', PHOTO_MAX_BYTES)[0]
        if stored + PHOTO_MAX_BYTES > PHOTO_STORE_MAX_BYTES:
            raise Err(429, 'photos_busy', HE_PHOTOS_BUSY)
        try:
            free = self.disk_free()
        except OSError:
            free = 0                                       # a volume that cannot be asked is not written to
        if free < PHOTO_DISK_RESERVE + PHOTO_MAX_BYTES:
            self.log('photos: the volume is nearly full (%d MB free), a photo was refused' % (free // 1_000_000))
            raise Err(507, 'photo_store')

    def _photo_write(self, data):
        """Stores the picture under a new random name and returns the name."""
        name = secrets.token_hex(16)
        tmp = os.path.join(self.photo_dir, name + '.part')
        try:
            with open(tmp, 'wb') as f:
                f.write(data)
            os.replace(tmp, self._photo_path(name))
        except OSError:
            self._photo_drop_file(tmp)
            raise Err(507, 'photo_store')
        return name

    @staticmethod
    def _photo_drop_file(path):
        """Deleted like the rows of the database (secure_delete): overwritten, then unlinked. Never fails."""
        try:
            size = os.path.getsize(path)
            with open(path, 'r+b') as f:
                f.write(b'\0' * size)
                f.flush()
                os.fsync(f.fileno())
        except OSError:
            pass
        try:
            os.remove(path)
        except OSError:
            pass

    def _photo_drop(self, names):
        for name in names:
            if name and re.fullmatch('[0-9a-f]{32}', str(name)):
                self._photo_drop_file(self._photo_path(name))

    def _photo_read(self, name):
        try:
            with open(self._photo_path(name), 'rb') as f:
                return f.read()
        except OSError:
            raise Err(404, 'no_photo')

    def photo(self, name, aid=None):
        """The picture `name` for anyone once its item is approved, and for its sender while it waits. Every other
        case is the same 404, so a name tells nothing about an item that is not public."""
        r = self.st.one('SELECT status, account FROM community_items WHERE photo=?', name)
        if not r or not (r[0] == 'approved' or (r[0] == 'review' and aid and r[1] == aid)):
            raise Err(404, 'no_photo')
        return self._photo_read(name), r[0] == 'approved'

    def admin_photo(self, iid):
        r = self.st.one('SELECT photo FROM community_items WHERE id=?', iid)
        if not r or not r[0]:
            raise Err(404, 'no_photo')
        return self._photo_read(r[0])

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
        updates = (str(b.get('updates') or '') or None) if kind != 'photo' else None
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
        photo = pw = ph = batch = size = None
        if kind == 'photo':                                # checked last: a full day is told before the file is read
            self._photo_room(aid, s, day)
            data, pw, ph = photo_of(b)
            size = len(data)
            batch = ''.join(ch for ch in str(b.get('batch') or '') if ch.isalnum())[:BATCH_MAX] or None
            photo = self._photo_write(data)
        try:
            self.st.q('INSERT INTO community_items(id, site, kind, account, cid, name, detail, price, rating, lat, '
                      'lon, status, updates, dup_of, day, created, decided, reason, points, photo, photo_w, photo_h, '
                      'batch, photo_bytes) VALUES(?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?,?)', iid, s.id, kind,
                      aid, cid, name, detail, price, rating, lat, lon, 'review', updates, dup[0] if dup else None,
                      day, now, None, None, POINTS, photo, pw, ph, batch, size)
        except Exception:
            self._photo_drop([photo])                      # no item: the file is not left behind
            raise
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
                         "a.name, a.avatar, c.photo, c.photo_w, c.photo_h "
                         "FROM community_items c LEFT JOIN accounts a ON a.id=c.account "
                         "WHERE c.site=? AND c.status='approved' AND (c.kind IN ('food','rent','tip','parking') "
                         "OR (c.kind='photo' AND c.photo IS NOT NULL))", s.id)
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
        iid, kind, name, detail, price, rating, lat, lon, decided, by, avatar, photo, pw, ph = r
        female = False
        if avatar:                                         # spec 05: the first of the nine choices is "מי אני"
            try:
                female = int(str(avatar).strip('[]').split(',')[0]) % 2 == 1
            except ValueError:
                female = False
        out = {'id': iid, 'kind': kind, 'name': name, 'detail': detail, 'price': price, 'rating': rating,
               'lat': lat, 'lon': lon, 'by': by or CREDIT_GONE, 'female': female, 't': decided or 0}
        if kind == 'photo':
            out.update(photo=photo_url(photo), w=pw, h=ph)
        return out

    def mine(self, aid, site_id=None):
        """My items in every state (spec 08, "התרומות שלי": "מהשרת: רשימת התרומות, המצב של כל אחת, הנקודות וסיבת
        הדחייה"). `points` are the approved ones only, so their sum is the total; `expect` is what an item in review
        will bring ("תוכן בבדיקה מוצג עם הנקודות הצפויות"); `reason` is the admin's, for a rejected item only."""
        sql = ('SELECT id, site, kind, name, detail, price, rating, lat, lon, status, points, day, reason, photo, '
               'photo_w, photo_h, batch '
               'FROM community_items WHERE account=? AND status IN (\'review\', \'approved\', \'rejected\')')
        args = [aid]
        if site_id:
            sql += ' AND site=?'
            args.append(str(site_id))
        rows = self.st.q(sql + ' ORDER BY created DESC', *args)
        out = []
        for r in rows:
            x = {'id': r[0], 'site': r[1], 'kind': r[2], 'name': r[3], 'detail': r[4], 'price': r[5],
                 'rating': r[6], 'lat': r[7], 'lon': r[8], 'status': r[9],
                 'points': r[10] if r[9] == 'approved' else 0,
                 'expect': r[10] if r[9] == 'review' else 0, 'date': r[11],
                 'reason': reason_he(r[12]) if r[9] == 'rejected' else None}
            if r[2] == 'photo':                            # the file of a rejected photo is gone: no address
                x.update(photo=photo_url(r[13]), w=r[14], h=r[15], batch=r[16])
            out.append(x)
        return {'items': out}

    def withdraw(self, aid, iid):
        """Spec 07 (open question, the recommendation): an item may be deleted while it is still "בבדיקה". Its
        content goes at once; an empty row stays until the day is over, so that sending and withdrawing does not get
        round the 20 items a day."""
        with self.st.tx() as db:
            photos = [r[0] for r in db.execute("SELECT photo FROM community_items WHERE id=? AND account=? "
                                               "AND status='review'", (iid, aid))]
            n = db.execute("UPDATE community_items SET status='withdrawn', name='', detail='', price=NULL, "
                           "rating=NULL, lat=NULL, lon=NULL, updates=NULL, dup_of=NULL, decided=?, photo=NULL, "
                           "photo_w=NULL, photo_h=NULL, batch=NULL, photo_bytes=NULL "
                           "WHERE id=? AND account=? AND status='review'", (self.st.clock(), iid, aid)).rowcount
        if not n:
            raise Err(404, 'no_item')
        self._photo_drop(photos)
        return {'ok': True}

    def report(self, aid, site_id, iid, b):
        """Spec 07 (open question): "דווח על פריט שגוי". Only an item that is on the site's page now can be
        reported; the reason is one of four words and nothing else is taken. One report per account per item: a
        second one changes nothing and is answered `again`. The item stays until the admin decides."""
        s = self.site(site_id)
        reason = b.get('reason')
        if not isinstance(reason, str) or reason not in REPORT_REASONS:
            raise Err(400, 'bad_reason')
        if not self.st.one("SELECT 1 FROM community_items WHERE id=? AND site=? AND status='approved' "
                           "AND kind IN ('food','rent','tip','parking','photo')", iid, s.id):
            raise Err(404, 'no_item')
        if self.st.one('SELECT 1 FROM community_reports WHERE item=? AND account=?', iid, aid):
            return {'ok': True, 'again': True}
        now = self.st.clock()
        if self.st.one('SELECT COUNT(*) FROM community_reports WHERE account=? AND t>?', aid,
                       now - 86_400_000)[0] >= REPORTS_PER_DAY:
            raise Err(429, 'reports_full', HE_REPORTS_FULL)
        with self.st.tx() as db:
            n = db.execute('INSERT OR IGNORE INTO community_reports(item, account, reason, t) VALUES(?,?,?,?)',
                           (iid, aid, reason, now)).rowcount
        return {'ok': True} if n else {'ok': True, 'again': True}     # two of the same at one moment: kept once

    @staticmethod
    def _reports_clean(db):
        """The reports of an item that is no longer on a page go (removed, replaced, deleted with its account)."""
        db.execute("DELETE FROM community_reports WHERE item NOT IN "
                   "(SELECT id FROM community_items WHERE status='approved')")

    def _reports(self):
        """item -> (the number of reports, [{key, he, n}] by reason, the most named first). No account."""
        out = {}
        for item, reason, n in self.st.q('SELECT item, reason, COUNT(*) FROM community_reports '
                                         'GROUP BY item, reason'):
            out.setdefault(item, []).append({'key': reason, 'he': REPORT_REASONS.get(reason, reason), 'n': n})
        order = list(REPORT_REASONS)
        for rows in out.values():
            rows.sort(key=lambda x: (-x['n'], order.index(x['key']) if x['key'] in order else len(order)))
        return {item: (sum(x['n'] for x in rows), rows) for item, rows in out.items()}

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
               'reason, photo, photo_w, photo_h FROM community_items WHERE status IN (%s)'
               % ','.join('?' * len(status)))
        args = list(status)
        if site:
            sql += ' AND site=?'
            args.append(site)
        # the approved items somebody reported as wrong come first, the most reported at the top
        sql += ' ORDER BY ' + ('(SELECT COUNT(*) FROM community_reports r WHERE r.item=community_items.id) DESC, '
                               if tab == 'approved' else '')
        sql += 'created' + ('' if tab == 'review' else ' DESC') + ' LIMIT 300'
        now = self.st.clock()
        reports = self._reports() if tab == 'approved' else {}
        counts['reported'] = self.st.one('SELECT COUNT(DISTINCT item) FROM community_reports')[0]
        out = []
        for r in self.st.q(sql, *args):
            s = self.st.cat.by_id.get(r[1])
            rep_n, rep_rows = reports.get(r[0], (0, []))
            out.append({'id': r[0], 'site': r[1], 'site_he': (s.he or s.en) if s else r[1], 'kind': r[2],
                        'kind_he': KIND_HE.get(r[2], r[2]), 'name': r[3], 'detail': r[4], 'price': r[5],
                        'rating': r[6], 'lat': r[7], 'lon': r[8], 'status': r[9], 'updates': self._ref(r[10]),
                        'dup_of': self._ref(r[11]), 'age_h': max(0, (now - r[12]) // 3_600_000),
                        'reason': REASONS.get((r[13] or '').split(':')[0], r[13]) if r[13] else None,
                        'currency': currency_of(s) if s else None,
                        # the picture itself: GET /admin/api/content/<id>/photo (never the file's name)
                        'photo': bool(r[14]), 'w': r[15], 'h': r[16],
                        # "דווח על פריט שגוי": how many accounts reported it, and why (no account, no time)
                        'reports': rep_n, 'report_reasons': rep_rows,
                        'reports_he': ', '.join('%s (%d)' % (x['he'], x['n']) for x in rep_rows)})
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
        r = self.st.one('SELECT status, account, site, updates, points, photo FROM community_items WHERE id=?', iid)
        if not r:
            raise Err(404, 'no_item')
        status, acc, site, updates, points, photo = r
        now = self.st.clock()
        if action == 'approve':
            if status != 'review':
                raise Err(409, 'decided')
            with self.st.tx() as db:
                db.execute("UPDATE community_items SET status='approved', decided=? WHERE id=?", (now, iid))
                if updates:                                # "לעדכן אותו במקום להוסיף": the update takes its place
                    db.execute("UPDATE community_items SET status='replaced', decided=? WHERE id=? "
                               "AND status='approved'", (now, updates))
                    self._reports_clean(db)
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
                db.execute("UPDATE community_items SET status='rejected', decided=?, reason=?, photo=NULL, "
                           "photo_bytes=NULL WHERE id=?", (now, full, iid))
                db.execute('INSERT INTO community_log VALUES(?,?,?,?)', (now, iid, 'reject', full))
            self._photo_drop([photo])                      # a rejected picture is not kept
        elif action == 'remove':
            if status != 'approved':
                raise Err(409, 'not_approved')
            with self.st.tx() as db:
                db.execute("UPDATE community_items SET status='removed', decided=?, photo=NULL, photo_bytes=NULL "
                           "WHERE id=?", (now, iid))
                db.execute('INSERT INTO community_log VALUES(?,?,?,?)', (now, iid, 'remove', None))
                self._reports_clean(db)
            self._photo_drop([photo])                      # taken off the page: the picture goes too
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
        """Pending and rejected items go with the account; approved ones stay without it ("גולש סקי-אין"). Its
        photos all go, the approved ones too: a picture somebody took is theirs more than a tip is. The reports it
        sent go too, and the reports of its items that are deleted here."""
        photos = [r[0] for r in self.st.db.execute('SELECT photo FROM community_items WHERE account=? '
                                                   'AND photo IS NOT NULL', (aid,))]
        self.st.db.execute("DELETE FROM community_items WHERE account=? AND (kind='photo' OR status NOT IN "
                           "('approved', 'replaced', 'removed'))", (aid,))
        self.st.db.execute('UPDATE community_items SET account=NULL WHERE account=?', (aid,))
        self.st.db.execute('DELETE FROM community_reports WHERE account=?', (aid,))
        self._reports_clean(self.st.db)
        self._photo_drop(photos)

    def sweep(self):
        now = self.st.clock()
        cut = now - KEEP_REJECTED_MS
        with self.st.tx() as db:
            old = ("(status IN ('rejected', 'replaced', 'removed') AND decided<?) OR "
                   "(status='withdrawn' AND created<?)")
            args = (cut, now - WITHDRAWN_KEEP_MS)
            photos = [r[0] for r in db.execute('SELECT photo FROM community_items WHERE photo IS NOT NULL AND (%s)'
                                               % old, args)]
            db.execute('DELETE FROM community_items WHERE ' + old, args)
            db.execute('DELETE FROM community_log WHERE t<?', (cut,))
            self._reports_clean(db)
        self._photo_drop(photos)
        if now - self.orphans_at >= PHOTO_ORPHAN_MS or now < self.orphans_at:
            self.orphans_at = now
            self.sweep_orphans()

    def sweep_orphans(self, wall_s=None):
        """Files no item names (a crash between the file and its row, a row deleted by hand) are deleted once they
        are an hour old by the file's own time: a picture being stored right now has no row yet."""
        import time
        wall_s = time.time() if wall_s is None else wall_s
        try:
            names = os.listdir(self.photo_dir)
        except OSError:
            return 0
        known = {r[0] for r in self.st.q('SELECT photo FROM community_items WHERE photo IS NOT NULL')}
        gone = 0
        for fn in names:
            path = os.path.join(self.photo_dir, fn)
            if fn.endswith('.jpg') and fn[:-4] in known:
                continue
            try:
                if wall_s - os.path.getmtime(path) < PHOTO_ORPHAN_MS / 1000 or not os.path.isfile(path):
                    continue
            except OSError:
                continue
            self._photo_drop_file(path)
            gone += 1
        return gone

    # ------------------------------------------------------------------ HTTP

    def install(self, app):
        self.tok = app.tok
        self.admin = app.admin
        r = app.route
        r('GET', r'/v1/sites/(?P<site>[0-9a-f]{12})/items', self.h_public, auth='quiet')
        r('POST', r'/v1/sites/(?P<site>[0-9a-f]{12})/items', self.h_add)
        r('POST', r'/v1/sites/(?P<site>[0-9a-f]{12})/items/check', self.h_check)
        r('POST', r'/v1/sites/(?P<site>[0-9a-f]{12})/items/(?P<iid>[0-9a-f]{16})/report', self.h_report)
        r('GET', r'/v1/me/items', self.h_mine)
        r('DELETE', r'/v1/me/items/(?P<iid>[0-9a-f]{16})', self.h_withdraw)
        r('GET', r'/v1/photos/(?P<name>[0-9a-f]{32})\.jpg', self.h_photo, auth='quiet')
        r('GET', r'/admin/api/content/(?P<iid>[0-9a-f]{16})/photo', self.h_admin_photo, auth='admin')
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

    def h_report(self, rq, site, iid):
        return 200, self.report(rq.aid, site, iid, rq.json())

    def h_mine(self, rq):
        return 200, self.mine(rq.aid, rq.query.get('site'))

    def h_withdraw(self, rq, iid):
        return 200, self.withdraw(rq.aid, iid)

    def h_photo(self, rq, name):
        # public once approved; while it waits only its sender, known by the account key when one was sent
        token = rq.bearer()
        data, public = self.photo(name, self.st.account_of(token) if token else None)
        return 200, data, _photo_headers('private, max-age=3600' if public else 'no-store')

    def h_admin_photo(self, rq, iid):
        return 200, self.admin_photo(iid), _photo_headers('no-store')

    def h_page(self, rq):
        from . import admin as admin_html
        ok = self.admin is not None and self.admin.check(rq.cookie('adm'))
        html = content_html(admin_html.CONTENT_HTML) if ok else admin_html.LOGIN_HTML.replace('%ERR%', '')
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


def photo_url(name):
    """The address of a stored picture on this server, or None when the file is gone."""
    return '/v1/photos/%s.jpg' % name if name else None


def _photo_headers(cache):
    return {'Content-Type': 'image/jpeg', 'Cache-Control': cache, 'X-Content-Type-Options': 'nosniff'}


# The picture of a photo item in the admin's "אישור תוכן" (spec 12): one line put into the page of skiin/admin.py
# where an item's details are drawn, so the one who decides sees what is to be published.
ADMIN_PHOTO_AT = "if(d.detail)h+="
ADMIN_PHOTO_JS = ("if(d.photo)h+=`<div class=\"card\"><img alt=\"\" src=\"/admin/api/content/${d.id}/photo\" "
                  "style=\"max-width:100%;max-height:70vh;border-radius:8px;display:block\"></div>`;")


# The reports of an approved item ("דווח על פריט שגוי"), put into the same page: a tag on its row of the list, and
# the number with the reasons over its details, beside "הסר מהדף".
ADMIN_REPORT_ROW_AT = "${r.dup_of?"
ADMIN_REPORT_ROW_JS = "${r.reports?`<span class=\"tag warn\">דיווחים: ${r.reports}</span>`:''}"
ADMIN_REPORT_JS = ("if(d.reports)h+=`<p class=\"tag warn\">גולשים דיווחו על הפריט (${d.reports}): "
                   "${esc(d.reports_he)}</p>`;")
ADMIN_HOOKS = ((ADMIN_PHOTO_AT, ADMIN_REPORT_JS), (ADMIN_PHOTO_AT, ADMIN_PHOTO_JS),
               (ADMIN_REPORT_ROW_AT, ADMIN_REPORT_ROW_JS))


def content_html(html):
    """The page of skiin/admin.py with this module's lines put in, each once and only where its place is found."""
    for at, js in ADMIN_HOOKS:
        if js not in html and at in html:
            html = html.replace(at, js + at, 1)
    return html


def _order(x):
    """Spec 07: "דירוג גבוה קודם, ובשוויון החדש קודם. טיפים לפי החדש קודם"; the kinds in the page's order."""
    k = SHOWN.index(x['kind'])
    if x['kind'] in ('food', 'rent'):
        return k, -(x['rating'] or 0), -x['t']
    return k, 0, -x['t']
