"""The evidence for map changes and the temporary-state rules of spec 12 ("איך השרת מחליט על שינוי במפה"):
anonymous segments, questions to skiers and their answers, the state of runs and lifts (open / closed today /
closed), and the candidates the admin queue reads (new run, removal, colour, undecided suspicion).

Privacy (spec 12, "הנתונים שהשרת שומר"): a segment row holds its random id, the site, the ref, the kind, the map
version, the date, the part of the day and the line with heights. Nothing else: no account, no device, no time
per point, no duration, and no time of arrival. The table has no rowid (WITHOUT ROWID, keyed by the random id), so
not even the storage order tells which segments came one after the other. An answer row holds the question, the
answer, the weight and the hour. No table links either of them to an account, a device or an address. A state
report of the edit flow ("סגור עכשיו", take_reports) comes with an account, but its answer row is the same anonymous
row; only an HMAC of the question and the account (its key in memory only) is kept, to count one report per
account, and only while the question is open or waiting (report_marks).

Time: every rule reads the store's clock (build(..., clock=...)), so the tests move it. The sweeper of web.serve
calls Store.sweep once a minute, and Store.sweep calls tick() here: question windows, state expiry, the 15-minute
suspicion check (11:00 to 15:00 site time), the daily step after the site's midnight, and colour proposals.
Every step is idempotent: a mark per site and day says it was done.

The daily anonymous token (skiin/token.py) is checked and counted by the HTTP side before a segment or an answer
reaches this module (200 segments a token); nothing of it is kept here. While the token is not required
(SKIIN_TOKEN_REQUIRED off, for older builds) a per-site daily cap still stops a flood (SITE_DAY_CAP)."""
import datetime
import hashlib
import hmac
import json
import re
import secrets
import statistics
import threading

from . import sitegeo
from .hub import Hub
from .store import Err

# ---------------------------------------------------------------- constants (spec 12 and the table of spec 10)
SEG_MAX_BYTES = 20 * 1024        # spec 10, "משקל מרבי של מקטע אנונימי": 20 KB
SEG_MAX_POINTS = 4000            # a 20 KB body holds fewer; a bound for the parser
SEG_MAX_AGE_DAYS = 15            # spec 10 / rule 9: the phone drops a segment after 14 days; one day of slack
SITE_DAY_CAP = 100_000           # not in the spec: a backstop while the daily token is optional (skiin/token.py)
ANSWERS_PER_QUESTION_MAX = 1000  # not in the spec: bounds the answers table while the daily token is optional (spec 12
                                 # has 5 open questions a site, 60 minutes each; real answers are far fewer)
SEG_KEEP_DAYS = 730              # spec 12, "מקטע אנונימי": 24 months, then only the daily count per ref
ANSWER_KEEP_DAYS = 365           # spec 12, "תשובה לשאלה": 12 months
STATE_LOG_KEEP_DAYS = 730        # spec 12, "מצב מסלולים ורכבלים": history kept 24 months
PARTS = ('am', 'mid', 'pm')      # spec 10, "חלק היום": before 11:00, 11:00-14:00, after 14:00

ACTIVE_DAY_MIN = 50              # spec 12, "יום פעיל באתר": at least 50 different skiers
ACTIVE_REF_MEDIAN = 10           # spec 12, "מסלול פעיל" / "רכבל פעיל": median >= 10 a day
MEDIAN_DAYS = 14                 # ... over the last 14 active days
SITE_MIN_TODAY = 30              # spec 12, "חשד לסגירה היום": the site counted at least 30 different skiers today
LEADS_MIN_TODAY = 10             # ... and the lifts that lead to the run got at least 10 segments today
CHECK_FROM_MIN = 11 * 60         # ... checked every 15 minutes from 11:00 to 15:00 site time
CHECK_TO_MIN = 15 * 60
CHECK_EVERY_MIN = 15
REOPEN_SEGMENTS = 3              # spec 12: three segments on a closed run or lift open it again within 5 minutes
CLOSE_AFTER_DAYS = 7             # spec 12: 7 consecutive active days without a segment -> closed
CLOSE_NEIGHBOURS = 30            # ... with at least 30 segments on the other runs of the same lift
REMOVE_AFTER_DAYS = 21           # spec 12: 21 consecutive active days -> a removal candidate
REMOVE_NEIGHBOURS = 100          # ... with at least 100 segments on the other runs of the same lift

DECIDE_WEIGHT = 5                # spec 12, "איך שוקלים תשובות": total weight 5 ...
DECIDE_SHARE_PCT = 70            # ... and 70% of it for one answer
QUESTION_MIN = 60                # spec 10, "משך שאלה פתוחה": 60 minutes, or until decided
REASK_AFTER_MIN = 60             # spec 12: an undecided closure question is asked once more 60 minutes later
OPEN_MAX = 5                     # spec 12: at most 5 open questions per site
WINDOW_MIN = 30                  # spec 10, "חלון השאלה מהשרת"
NEAR_M = 300                     # spec 10, "מרחק 'עבר קרוב'"
ENTRY_M = 50                     # spec 10, "מרחק למשקל 2 בתשובה"

NEW_RUN_DAYS = 30                # spec 12, "הוספת מסלול": within 30 days ...
NEW_RUN_SEGMENTS = 20            # ... at least 20 segments ...
NEW_RUN_BUSY_DAYS = 3            # ... and at least 3 days ...
NEW_RUN_BUSY_DAY_MIN = 4         # ... with 4 segments or more each
ASK_DAYS = 14                    # spec 12: new-run and colour questions open once per active day, for up to 14 days
LOCK_DAYS = 90                   # spec 12, the lock rule after a negative decision
RETURN_FACTOR = 2                # ... unless twice the threshold of new evidence came after it (40 segments)
COLOUR_ACCOUNTS = 3              # spec 12, "שינוי צבע": after 3 proposals from different accounts
PROPOSAL_DAYS = 30               # spec 12: proposals count within 30 days
BAD_PROPOSER_REJECTED = 3        # spec 12: an account with 3 rejected proposals in 30 days is not counted
SLOPE_BLUE_PCT, SLOPE_RED_PCT = 25, 40   # spec 12: up to 25% blue, up to 40% red, above black
COLOURS = ('blue', 'red', 'black')
# spec 12, "דיווח 'סגור עכשיו' או 'פתוח עכשיו'": a confirmed state report of the edit flow is an answer to the
# closure question, "כן" (closed) or "לא" (open) as the question's own rule reads them
REPORT_ANSWER = {'closed': 'yes', 'open': 'no'}

DAY_MS = 86_400_000
MIN_MS = 60_000
HOUR_MS = 3_600_000

# ---------------------------------------------------------------- the texts (spec 10, rule 18: the only four)
RLM = '‏'
TEXT_CLOSED_RUN = 'היית במסלול %s. הוא סגור?'
TEXT_CLOSED_LIFT = 'היית ליד רכבל %s. הוא סגור?'
TEXT_NEW_RUN = 'גלשת עכשיו בדרך שלא מופיעה במפה. זה מסלול מסומן ומטופח?'
TEXT_COLOUR = 'באיזה צבע מסומן מסלול %s בשילוט?'
ANSWERS = {
    'closed': [('yes', 'כן'), ('no', 'לא'), ('unknown', 'לא יודע')],
    'new_run': [('yes', 'כן, מסלול מסומן'), ('no', 'לא, מחוץ למסלולים'), ('unknown', 'לא יודע')],
    'color': [('blue', 'כחול'), ('red', 'אדום'), ('black', 'שחור'), ('unknown', 'לא יודע')],
}
HE_CLOSED = 'השאלה נסגרה'
HE_QUOTA = 'המכסה היומית מלאה'

SCHEMA = """
CREATE TABLE IF NOT EXISTS segments(
  id TEXT PRIMARY KEY, site TEXT NOT NULL, ref TEXT NOT NULL, kind TEXT NOT NULL, map_version INTEGER NOT NULL,
  day TEXT NOT NULL, part TEXT NOT NULL, line TEXT NOT NULL) WITHOUT ROWID;
CREATE INDEX IF NOT EXISTS segments_site_ref_day ON segments(site, ref, day);
CREATE TABLE IF NOT EXISTS seg_day(site TEXT NOT NULL, ref TEXT NOT NULL, day TEXT NOT NULL, n INTEGER NOT NULL,
  PRIMARY KEY(site, ref, day)) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS seg_quota(site TEXT NOT NULL, day TEXT NOT NULL, n INTEGER NOT NULL,
  PRIMARY KEY(site, day)) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS ref_state(site TEXT NOT NULL, ref TEXT NOT NULL, state TEXT NOT NULL, until INTEGER,
  by TEXT NOT NULL, since INTEGER NOT NULL, seen INTEGER NOT NULL DEFAULT 0, seen_day TEXT,
  PRIMARY KEY(site, ref));
CREATE TABLE IF NOT EXISTS ref_state_log(site TEXT NOT NULL, ref TEXT NOT NULL, state TEXT NOT NULL, by TEXT NOT NULL,
  t INTEGER NOT NULL, why TEXT NOT NULL, evidence TEXT);
CREATE INDEX IF NOT EXISTS ref_state_log_site ON ref_state_log(site, t);
CREATE TABLE IF NOT EXISTS questions(
  id TEXT PRIMARY KEY, site TEXT NOT NULL, kind TEXT NOT NULL, ref TEXT NOT NULL, cand TEXT, day TEXT NOT NULL,
  round INTEGER NOT NULL, prio INTEGER NOT NULL, created INTEGER NOT NULL, not_before INTEGER NOT NULL,
  opened INTEGER, closes INTEGER, status TEXT NOT NULL, outcome TEXT, text_he TEXT NOT NULL, cond TEXT NOT NULL,
  line TEXT);
CREATE INDEX IF NOT EXISTS questions_site ON questions(site, status);
CREATE INDEX IF NOT EXISTS questions_cand ON questions(cand);
CREATE TABLE IF NOT EXISTS answers(question TEXT NOT NULL, rid TEXT NOT NULL, answer TEXT NOT NULL,
  weight INTEGER NOT NULL, t INTEGER NOT NULL, PRIMARY KEY(question, rid)) WITHOUT ROWID;
CREATE TABLE IF NOT EXISTS map_queue(
  id TEXT PRIMARY KEY, site TEXT NOT NULL, kind TEXT NOT NULL, ref TEXT NOT NULL, status TEXT NOT NULL, tag TEXT,
  created INTEGER NOT NULL, updated INTEGER NOT NULL, decided INTEGER, ask_until TEXT, note TEXT, line TEXT,
  color TEXT, evidence TEXT NOT NULL);
CREATE INDEX IF NOT EXISTS map_queue_site ON map_queue(site, kind, status);
CREATE INDEX IF NOT EXISTS map_queue_site_updated ON map_queue(site, updated);
CREATE TABLE IF NOT EXISTS map_locks(site TEXT NOT NULL, ref TEXT NOT NULL, until INTEGER NOT NULL,
  PRIMARY KEY(site, ref));
CREATE TABLE IF NOT EXISTS mf_marks(k TEXT PRIMARY KEY, v TEXT NOT NULL);
CREATE TABLE IF NOT EXISTS report_marks(question TEXT NOT NULL, k TEXT NOT NULL, PRIMARY KEY(question, k))
  WITHOUT ROWID;
"""
# report_marks: one row per state report while its question is open or waiting, so an account reports once per
# question. k is an HMAC of the question and the account (MapFacts.mark_key), never the account; no answer, weight or time is in the row,
# and the row goes as soon as the question is no longer open or waiting (the sweeper, every minute).

_ID = re.compile(r'^[0-9a-f]{16}$')
_DAY = re.compile(r'^\d{4}-\d{2}-\d{2}$')


def _day_add(day, n):
    return (datetime.date.fromisoformat(day) + datetime.timedelta(days=n)).isoformat()


def _num(v):
    return isinstance(v, (int, float)) and not isinstance(v, bool) and v == v and abs(v) != float('inf')


def _js(v):
    return json.dumps(v, ensure_ascii=False, separators=(',', ':'))


def tally(rows):
    """[(answer, weight)] -> (decision or None, {answer: weight}, total). "unknown" does not count."""
    w = {}
    for a, wt in rows:
        if a != 'unknown':
            w[a] = w.get(a, 0) + int(wt)
    total = sum(w.values())
    if total >= DECIDE_WEIGHT:
        best = max(sorted(w), key=lambda k: w[k])
        if w[best] * 100 >= DECIDE_SHARE_PCT * total:
            return best, w, total
    return None, w, total


class MapFacts:
    def __init__(self, store, log=print):
        self.st, self.log = store, log
        store.db.executescript(SCHEMA)
        self.hub = Hub()                               # the site channels: site id -> listeners (no account)
        self.geos = sitegeo.Geos()
        self.versions = None                           # skiin/mapversions.Versions, set by skiin/mapqueue.py
        self.hours_of = None                           # site -> lift closing times, set by skiin/hours.py
        self.lock = threading.RLock()                  # one decision at a time: answers, segments, the sweeper
        # the key of the report_marks hash lives only in this process: the database alone cannot test an account
        # against a mark (a restart forgets it, so an account may report once more on a question open across it)
        self.mark_key = secrets.token_bytes(32)
        hooks = getattr(store, 'sweep_hooks', None)
        if hooks is not None:
            hooks.append(self.tick)
        hooks = getattr(store, 'proposal_hooks', None)
        if hooks is not None:
            hooks.append(self.take_reports)          # "סגור עכשיו" / "פתוח עכשיו" of the edit flow are answers

    # ------------------------------------------------------------------ small helpers

    def now(self):
        return self.st.clock()

    def site(self, site_id):
        s = self.st.cat.by_id.get(str(site_id or ''))
        if s is None:
            raise Err(404, 'no_site')
        return s

    def geo(self, site_id):
        return self.geos.get(site_id)

    @staticmethod
    def local(s, t):
        """(site day 'YYYY-MM-DD', minute of the day) on the site's clock."""
        d = datetime.datetime.fromtimestamp(t / 1000 + s.utc_offset_min(t) * 60, datetime.timezone.utc)
        return d.strftime('%Y-%m-%d'), d.hour * 60 + d.minute

    @staticmethod
    def next_midnight(s, t):
        off = s.utc_offset_min(t) * MIN_MS
        loc = t + off
        return loc - loc % DAY_MS + DAY_MS - off

    def mark(self, k):
        r = self.st.one('SELECT v FROM mf_marks WHERE k=?', k)
        return r[0] if r else None

    def set_mark(self, k, v):
        self.st.q('INSERT OR REPLACE INTO mf_marks VALUES(?,?)', k, str(v))

    def locked(self, site, ref):
        r = self.st.one('SELECT until FROM map_locks WHERE site=? AND ref=?', site, ref)
        return bool(r and r[0] > self.now())

    def version(self, site):
        """The published map version: part 2's (skiin/mapversions.py) when it is connected, else the doc's rev."""
        if self.versions is not None:
            return self.versions.version(site)
        if self.st.one("SELECT 1 FROM sqlite_master WHERE type='table' AND name='map_versions'"):
            r = self.st.one('SELECT MAX(v) FROM map_versions WHERE site=?', site)
            if r and r[0] is not None:
                return int(r[0])
        g = self.geo(site)
        return g.rev if g else 0

    def presence_today(self, site, day):
        return self.st.one('SELECT COUNT(DISTINCT pid) FROM presence WHERE site=? AND day=?', site, day)[0]

    def active_days(self, site, before, limit=400):
        """Active days of the site before [before], newest first (spec 12: 50 different skiers or more)."""
        return [r[0] for r in self.st.q('SELECT day FROM presence_day WHERE site=? AND hour=-1 AND n>=? AND day<? '
                                        'ORDER BY day DESC LIMIT ?', site, ACTIVE_DAY_MIN, before, limit)]

    def counts(self, site, days):
        """{(ref, day): segments} for the given days."""
        if not days:
            return {}
        out = {}
        for i in range(0, len(days), 400):
            part = days[i:i + 400]
            for ref, day, n in self.st.q('SELECT ref, day, n FROM seg_day WHERE site=? AND day IN (%s)'
                                         % ','.join('?' * len(part)), site, *part):
                out[(ref, day)] = n
        return out

    @staticmethod
    def median(cnt, ref, days):
        return statistics.median([cnt.get((ref, d), 0) for d in days]) if days else 0

    # ------------------------------------------------------------------ (1) POST /v1/segments

    def add_segment(self, b, size):
        if size > SEG_MAX_BYTES:
            raise Err(400, 'bad_segment')
        sid = str(b.get('id') or '')
        s = self.st.cat.by_id.get(str(b.get('site') or ''))
        kind, part = b.get('kind'), b.get('part')
        ref = sitegeo.canon_ref(b.get('ref'))
        v = b.get('map_version')
        day = str(b.get('date') or '')
        line = b.get('line')
        if (not _ID.match(sid) or s is None or kind not in ('run', 'lift') or part not in PARTS or ref is None
                or (kind == 'lift') != ref.startswith('lift:')
                or not (isinstance(v, int) and not isinstance(v, bool) and 0 <= v < 1_000_000_000)
                or not _DAY.match(day)):
            raise Err(400, 'bad_segment')
        try:
            datetime.date.fromisoformat(day)
        except ValueError:
            raise Err(400, 'bad_segment')
        now = self.now()
        today, _ = self.local(s, now)
        if not _day_add(today, -SEG_MAX_AGE_DAYS) <= day <= _day_add(today, 1):
            raise Err(400, 'bad_segment')
        if not (isinstance(line, list) and 2 <= len(line) <= SEG_MAX_POINTS):
            raise Err(400, 'bad_segment')
        pts = []
        for p in line:
            if not (isinstance(p, list) and len(p) == 3 and all(_num(x) for x in p)
                    and -90 <= p[0] <= 90 and -180 <= p[1] <= 180 and -500 <= p[2] <= 9000):
                raise Err(400, 'bad_segment')
            pts.append([round(p[0], 6), round(p[1], 6), round(p[2], 1)])
        if not all(s.at(p[0], p[1]) for p in pts):
            raise Err(400, 'outside_site')
        with self.st.tx() as db:
            if db.execute('SELECT 1 FROM segments WHERE id=?', (sid,)).fetchone():
                return {'ok': True, 'dup': True}       # a re-send is never refused by the cap
            q = db.execute('SELECT n FROM seg_quota WHERE site=? AND day=?', (s.id, today)).fetchone()
            if q and q[0] >= SITE_DAY_CAP:
                raise Err(429, 'quota_full', HE_QUOTA)
            n = db.execute('INSERT OR IGNORE INTO segments VALUES(?,?,?,?,?,?,?,?)',
                           (sid, s.id, ref, kind, v, day, part, _js(pts))).rowcount
            if n:
                db.execute('INSERT INTO seg_day VALUES(?,?,?,1) ON CONFLICT(site, ref, day) DO UPDATE SET n=n+1',
                           (s.id, ref, day))
                db.execute('INSERT INTO seg_quota VALUES(?,?,1) ON CONFLICT(site, day) DO UPDATE SET n=n+1',
                           (s.id, today))
        if not n:
            return {'ok': True, 'dup': True}             # spec 12: an item sent twice is recorded once
        if day == today and ref != 'off':
            with self.lock:
                self._seen(s, ref, today)
        return {'ok': True}

    def _seen(self, s, ref, today):
        """Spec 12: three segments today on a run or lift the rules closed open it again (at once, so well within
        the 5 minutes). A state the admin set is not touched by segments."""
        r = self.st.one('SELECT state, by, seen, seen_day FROM ref_state WHERE site=? AND ref=?', s.id, ref)
        if not r or r[1] != 'rules' or r[0] == 'open':
            return
        seen = (r[2] if r[3] == today else 0) + 1
        if seen >= REOPEN_SEGMENTS and not self.locked(s.id, ref):
            self._set_state(s.id, ref, 'open', None, 'segments', {'segments_today': seen})
            self.changed(s.id)
        else:
            self.st.q('UPDATE ref_state SET seen=?, seen_day=? WHERE site=? AND ref=?', seen, today, s.id, ref)

    # ------------------------------------------------------------------ state of runs and lifts

    def _set_state(self, site, ref, state, until, why, evidence):
        """The rules' change of a state. An admin's state that has not ended wins (spec 12: the rules never undo the
        admin), and so does a lock. Every change is written to ref_state_log with its evidence."""
        now = self.now()
        with self.st.tx() as db:
            r = db.execute('SELECT by, until FROM ref_state WHERE site=? AND ref=?', (site, ref)).fetchone()
            if r and r[0] == 'admin' and (r[1] is None or r[1] > now):
                return False
            if state == 'open':
                db.execute('DELETE FROM ref_state WHERE site=? AND ref=?', (site, ref))
            else:
                db.execute('INSERT OR REPLACE INTO ref_state VALUES(?,?,?,?,?,?,0,NULL)',
                           (site, ref, state, until, 'rules', now))
            db.execute('INSERT INTO ref_state_log VALUES(?,?,?,?,?,?,?)',
                       (site, ref, state, 'rules', now, why, _js(evidence)))
        return True

    def state(self, site_id):
        """(2) GET /v1/site/<site>/state."""
        s = self.site(site_id)
        now = self.now()
        status = {}
        for ref, state, until, by in self.st.q('SELECT ref, state, until, by FROM ref_state WHERE site=?', s.id):
            if state != 'open' and (until is None or until > now):
                status[ref] = {'state': state, 'until': until, 'by': by}
        qs = []
        for r in self.st.q('SELECT id, kind, ref, text_he, closes, cond, line FROM questions '
                           "WHERE site=? AND status='open' AND closes>? ORDER BY prio, opened", s.id, now):
            q = {'id': r[0], 'kind': r[1], 'ref': r[2], 'text_he': r[3],
                 'answers': [{'key': k, 'he': he} for k, he in ANSWERS[r[1]]], 'closes': r[4],
                 'condition': json.loads(r[5])}
            if r[1] == 'new_run':
                q['line'] = json.loads(r[6] or '[]')
            qs.append(q)
        out = {'site': s.id, 'version': self.version(s.id), 'status': status, 'questions': qs, 't': now}
        hours = self.hours_of(s.id) if self.hours_of is not None else None
        if hours:                                       # left out when unknown: the phone warns of no closing
            out['hours'] = hours
        return out

    def changed(self, site):
        """(3) the site channel: the whole state again after every change of a state or of the open questions."""
        try:
            self.hub.send(site, 'state', self.state(site))
        except Err:
            pass

    # ------------------------------------------------------------------ (4) POST /v1/answers

    def answer(self, b):
        qid = str(b.get('question') or '')[:32]
        key, w = b.get('answer'), b.get('weight')
        q = self.st.one('SELECT site, kind, status, closes FROM questions WHERE id=?', qid)
        if not q or not isinstance(key, str) or key not in dict(ANSWERS[q[1]]) \
                or isinstance(w, bool) or w not in (1, 2):
            raise Err(400, 'bad_answer')
        now = self.now()
        if q[2] != 'open' or q[3] is None or q[3] <= now:
            raise Err(409, 'closed', HE_CLOSED)            # spec 12: an answer after the closing is not counted
        if q[1] in ('new_run', 'color'):
            w = 2              # spec 12: shown only to who skied the way or run itself, so every answer weighs 2
        with self.lock:
            if self.st.one('SELECT status FROM questions WHERE id=?', qid)[0] != 'open':
                raise Err(409, 'closed', HE_CLOSED)
            if self.st.one('SELECT COUNT(*) FROM answers WHERE question=?', qid)[0] >= ANSWERS_PER_QUESTION_MAX:
                return {'ok': True}       # a flood while the daily token is optional: accepted, not kept
            self.st.q('INSERT INTO answers VALUES(?,?,?,?,?)', qid, secrets.token_hex(8), key, w, now - now % HOUR_MS)
            if self._decide(qid):
                self._open_waiting(q[0])
                self.changed(q[0])
        return {'ok': True}

    def _decide(self, qid):
        """Applies a decision when the answers reach one. True when the question closed. A waiting question has
        answers only from state reports (take_reports), and reports alone can decide it."""
        site, kind, ref, cand, status = self.st.one('SELECT site, kind, ref, cand, status FROM questions WHERE id=?',
                                                    qid)
        if status not in ('open', 'waiting'):
            return False
        if cand:                                             # new run and colour: the weight adds up over the days
            rows = self.st.q('SELECT a.answer, a.weight FROM answers a JOIN questions q ON q.id=a.question '
                             'WHERE q.cand=?', cand)
        else:
            rows = self.st.q('SELECT answer, weight FROM answers WHERE question=?', qid)
        best, w, total = tally(rows)
        if cand:
            self._cand_answers(cand, w, total)
        if best is None:
            return False
        now = self.now()
        self.st.q("UPDATE questions SET status='decided', outcome=?, closes=? WHERE id=?", best, now, qid)
        ev = {'question': qid, 'weights': w, 'total': total}
        if kind == 'closed':
            st = self.st.one('SELECT state, by FROM ref_state WHERE site=? AND ref=?', site, ref)
            if best == 'yes':                                # "כן" counts as closed: closed today, until midnight
                s = self.st.cat.by_id[site]
                # "closed" (no end, the 7-day rule) is not shortened to today by a closure answer
                if not self.locked(site, ref) and not (st and st[0] == 'closed'):
                    self._set_state(site, ref, 'closed_today', self.next_midnight(s, now), 'answers', ev)
            elif best == 'no' and st and st[1] == 'rules' and not self.locked(site, ref):
                # "לא" counts as open: on an element the rules closed (asked because of a "פתוח עכשיו" report, or
                # by the admin) it opens it again, as three segments would
                self._set_state(site, ref, 'open', None, 'answers', ev)
            # otherwise "לא" changes nothing, and the run is not asked about again today
        elif kind == 'new_run':
            if best == 'yes':
                self._queue_update(cand, status='ready', ask_until=None)
            elif best == 'no':                               # "גלישת שטח": locked 90 days by the lock rule
                self._queue_update(cand, status='offpiste', ask_until=None, decided=now)
        elif kind == 'color':
            self._queue_update(cand, status='ready', ask_until=None, color=best)
        return True

    # ------------------------------------------------------------------ (5) state reports of the edit flow

    def take_reports(self, aid, site, batch, weight, ctx=None):
        """Store.proposal_hooks, run by POST /v1/edit/submit before a proposal is stored. Spec 12 ("שלוש רמות של
        שינוי"): open and closed are temporary states, never a permanent change, so a `set` of state open / closed on
        a run or lift of the map is a state report: it is counted as an answer (report()) and taken out of the batch.
        Returns the rest of the batch to store as a proposal, or None when nothing is left (no proposal row: the
        report earns no partner points and never becomes a queue item). A state on anything else (a run piece, a
        place) and a lift's "removed" stay in the proposal. Never raises: the proposal must not be lost.
        [ctx]: in, ctx['reports'] = {doc id: weight} as the phone checked each report on its own (rule 18: 2, 1, or
        0 for someone who was not near, whose report is not counted); a report without its own weight takes the
        batch's [weight]. Out, ctx['counted'] = how many reports were counted as an answer."""
        try:
            rest, reports = self._split_reports(site, batch)
        except Exception as e:                                # noqa: BLE001
            self.log('mapfacts reports: %s: %s' % (type(e).__name__, e))
            return batch
        own = {}
        for k, v in ((ctx or {}).get('reports') or {}).items() if isinstance((ctx or {}).get('reports'), dict) else ():
            ref = sitegeo.canon_ref(str(k).lower())
            if ref is not None:
                own[ref] = v
        counted = 0
        for ref, state in reports.items():
            got = own.get(ref, weight)
            if isinstance(got, bool) or not isinstance(got, (int, float)) or got <= 0:
                if ref in own:
                    continue                                 # 0 (or nonsense) for this report: far away, not counted
                got = 1
            w = 2 if got == 2 else 1                         # spec 10, rule 18, as the phone checked it
            if self._guard('report %s' % ref, self.report, site, ref, state, w, aid) == 'answer':
                counted += 1
        if ctx is not None:
            ctx['counted'] = counted
        return rest

    def only_reports(self, site, batch):
        """True when the batch holds state reports only: answers, not proposals, so the edit flow's 20 proposals a
        day (spec 10, rule 21) neither count nor stop it. A batch that cannot be read is treated as a proposal."""
        try:
            rest, reports = self._split_reports(site, batch)
        except Exception:                                     # noqa: BLE001 - counted, as the hook keeps it whole
            return False
        return rest is None and bool(reports)

    def _split_reports(self, site, batch):
        """(the batch without its state reports or None when nothing is left, {ref: 'closed' | 'open'})."""
        geo = self.geo(site) if site in self.st.cat.by_id else None
        ops = batch.get('ops') if isinstance(batch, dict) else None
        if geo is None or not isinstance(ops, list):
            return batch, {}
        res = batch.get('res') if isinstance(batch.get('res'), list) else []
        keep_ops, keep_res, reports = [], [], {}
        for i, op in enumerate(ops):
            left, rep = _without_report(op, res[i] if i < len(res) else None, geo)
            if rep:
                reports[rep[0]] = rep[1]                     # the same element twice in one batch: the last one
            if left is not None:
                keep_ops.append(left)
                if i < len(res):
                    keep_res.append(res[i])
        if not reports:
            return batch, {}
        if not keep_ops:
            return None, reports
        rest = dict(batch, ops=keep_ops)
        if 'res' in batch:
            rest['res'] = keep_res
        return rest, reports

    def report(self, site, ref, state, w, aid):
        """Spec 12, "דיווח 'סגור עכשיו' או 'פתוח עכשיו'": one answer of weight [w] to the closure question of the
        element today; with none open or waiting, a new one is made with the report as its first answer and opened at
        once (not waiting for 11:00; the 5-open rule still holds). One report per account per question. The answer row
        is like any anonymous answer (random rid, the hour only); [aid] only makes the dedupe HMAC. Returns what
        happened: 'answer', 'dup', 'moot' (nothing to ask: the element is in that state already), 'unresolved' (asked
        twice today without a decision: no third question), 'locked', 'admin'."""
        s = self.st.cat.by_id[site]
        key = REPORT_ANSWER[state]
        with self.lock:
            now = self.now()
            if self.locked(site, ref):
                return 'locked'                              # spec 12: a locked element is not changed by the rules
            st = self.st.one('SELECT state, until, by FROM ref_state WHERE site=? AND ref=?', site, ref)
            closed = bool(st and st[0] != 'open' and (st[1] is None or st[1] > now))
            if st and st[2] == 'admin' and (st[1] is None or st[1] > now):
                return 'admin'                               # the rules never undo the admin
            today = self.local(s, now)[0]
            # a question whose 60 minutes ended takes no answer: finish it as the sweeper would (its second round,
            # if one comes, is the waiting question found below)
            for (old,) in self.st.q("SELECT id FROM questions WHERE site=? AND kind='closed' AND ref=? AND "
                                    "status='open' AND closes<=?", site, ref, now):
                self._finish(old)
            q = self.st.one("SELECT id, status FROM questions WHERE site=? AND kind='closed' AND ref=? AND day=? AND "
                            "status IN ('open','waiting') ORDER BY status='open' DESC, created LIMIT 1",
                            site, ref, today)
            if q is None:
                if (key == 'yes') == closed:
                    return 'moot'                            # "closed" on a closed element, "open" on an open one
                last = self.st.one("SELECT status, round FROM questions WHERE site=? AND kind='closed' AND ref=? AND "
                                   'day=? ORDER BY created DESC, rowid DESC LIMIT 1', site, ref, today)
                if last and last[0] == 'expired' and last[1] >= 2:
                    # spec 12: asked twice without a decision, it is "חשד שלא הוכרע" in the admin queue, and no
                    # third question is sent that day
                    return 'unresolved'
                # a second question on the same day is round 2: undecided, it goes to the admin queue, not round 3
                rnd = 2 if last else 1
                text, cond = self._question_payload_closed(self.geo(site), ref)
                qid = self._new_question(site, 'closed', ref, text, cond, rnd=rnd)
            else:
                qid = q[0]
                # a waiting question (a second round later today, or no free place) is asked now
                self.st.q("UPDATE questions SET not_before=? WHERE id=? AND status='waiting' AND not_before>?",
                          now, qid, now)
            mark = hmac.new(self.mark_key, ('%s/%s' % (qid, aid)).encode('utf-8'), hashlib.sha256).hexdigest()[:32]
            if self.st.one('SELECT 1 FROM report_marks WHERE question=? AND k=?', qid, mark):
                return 'dup'                                 # every report write holds self.lock: no race here
            self.st.q('INSERT INTO report_marks VALUES(?,?)', qid, mark)
            if self.st.one('SELECT COUNT(*) FROM answers WHERE question=?', qid)[0] < ANSWERS_PER_QUESTION_MAX:
                self.st.q('INSERT INTO answers VALUES(?,?,?,?,?)', qid, secrets.token_hex(8), key, w,
                          now - now % HOUR_MS)
            decided = self._decide(qid)
            opened = self._open_waiting(site)                # the report's question too, when a place is free
            if decided or opened:
                self.changed(site)
            return 'answer'

    # ------------------------------------------------------------------ questions

    def _new_question(self, site, kind, ref, text, cond, cand=None, rnd=1, not_before=None, line=None):
        s = self.st.cat.by_id[site]
        now = self.now()
        nb = now if not_before is None else not_before
        qid = secrets.token_hex(6)
        self.st.q('INSERT INTO questions VALUES(?,?,?,?,?,?,?,?,?,?,NULL,NULL,?,NULL,?,?,?)',
                  qid, site, kind, ref, cand, self.local(s, nb)[0], rnd, 0 if kind == 'closed' else 1, now, nb,
                  'waiting', text, _js(cond), None if line is None else _js(line))
        return qid

    def _open_waiting(self, site):
        """Spec 12: at most 5 open at a site; a closure question goes before a new-run or colour question."""
        now = self.now()
        n = self.st.one("SELECT COUNT(*) FROM questions WHERE site=? AND status='open'", site)[0]
        opened = False
        for qid, kind, ref in self.st.q("SELECT id, kind, ref FROM questions WHERE site=? AND status='waiting' "
                                        'AND not_before<=? ORDER BY prio, created, id', site, now):
            if n >= OPEN_MAX:
                break
            if kind == 'closed' and self._moot(site, ref, qid):
                self.st.q("UPDATE questions SET status='dropped' WHERE id=?", qid)   # no longer open, or locked
                continue
            self.st.q("UPDATE questions SET status='open', opened=?, closes=? WHERE id=?", now,
                      now + QUESTION_MIN * MIN_MS, qid)
            n += 1
            opened = True
        return opened

    def _moot(self, site, ref, qid):
        """A closure question with nothing left to ask: the element is locked, has an admin's state, or the rules
        closed it and no "פתוח עכשיו" report (an answer "no" already on the question) says it opened again."""
        if self.locked(site, ref):
            return True
        st = self.st.one('SELECT by, until FROM ref_state WHERE site=? AND ref=?', site, ref)
        if not st or st[1] is not None and st[1] <= self.now():
            return False                                     # no state, or one that ended (the sweeper removes it)
        if st[0] != 'rules':
            return True
        # a "no" on this question or an earlier closure question of the element that day: the second round of an
        # undecided "פתוח עכשיו" question is asked too, so it can end as "חשד שלא הוכרע"
        return not self.st.one("SELECT 1 FROM answers a JOIN questions q ON q.id=a.question JOIN questions q0 "
                               "ON q0.id=? WHERE q.site=q0.site AND q.kind='closed' AND q.ref=q0.ref AND "
                               "q.day=q0.day AND a.answer='no'", qid)

    def _finish(self, qid):
        """A question whose 60 minutes passed without a decision."""
        site, kind, ref, rnd, cand, text, cond, closes = self.st.one(
            'SELECT site, kind, ref, round, cand, text_he, cond, closes FROM questions WHERE id=?', qid)
        self.st.q("UPDATE questions SET status='expired' WHERE id=?", qid)
        if kind != 'closed':
            return                                           # new run and colour: asked again on the next active day
        if rnd == 1:                                         # asked once more, 60 minutes after the closing
            s = self.st.cat.by_id[site]
            nb = closes + REASK_AFTER_MIN * MIN_MS
            if self.local(s, nb)[0] == self.local(s, closes)[0]:
                self._new_question(site, kind, ref, text, json.loads(cond), rnd=2, not_before=nb)
            # else the second round would fall after the site's midnight, when "closed today" means nothing
            return
        # twice without a decision: "חשד שלא הוכרע" in the admin queue, and no third question
        qs = self.st.q("SELECT id FROM questions WHERE site=? AND kind='closed' AND ref=? AND day=? "
                       'ORDER BY round', site, ref, self.local(self.st.cat.by_id[site], closes)[0])
        ev = {'questions': []}
        for (q2,) in qs:
            _, w, total = tally(self.st.q('SELECT answer, weight FROM answers WHERE question=?', q2))
            ev['questions'].append({'id': q2, 'weights': w, 'total': total})
        self._queue_add(site, 'unresolved', ref, 'unresolved', ev)

    def _question_payload_closed(self, geo, ref):
        if ref.startswith('lift:'):
            name = geo.lifts[ref]['name']
            text = TEXT_CLOSED_LIFT % name
            cond = {'window_min': WINDOW_MIN, 'ran_on': False, 'near_m': NEAR_M, 'entry_m': ENTRY_M,
                    'lift_leads': [], 'weight2': 'station_50', 'weight1': 'near_300'}
        else:
            name = geo.runs[ref]['number']
            text = TEXT_CLOSED_RUN % name
            # nobody skied a run suspected closed, so weight 2 comes from the entry point (spec 12)
            cond = {'window_min': WINDOW_MIN, 'ran_on': False, 'near_m': NEAR_M, 'entry_m': ENTRY_M,
                    'lift_leads': list(geo.leads.get(ref, [])), 'weight2': 'entry_50', 'weight1': 'near_300'}
        return _rtl(text, name), cond

    # ------------------------------------------------------------------ the admin queue (read by part 2)

    def _queue_add(self, site, kind, ref, status, evidence, tag=None, line=None, color=None, ask_until=None):
        now = self.now()
        qid = secrets.token_hex(8)
        self.st.q('INSERT INTO map_queue VALUES(?,?,?,?,?,?,?,?,NULL,?,NULL,?,?,?)', qid, site, kind, ref, status,
                  tag if tag else ('unresolved' if kind == 'unresolved' else None), now, now, ask_until,
                  None if line is None else _js(line), color, _js(evidence))
        return qid

    def _queue_update(self, qid, evidence=None, **cols):
        sets, args = ['updated=?'], [self.now()]
        for k, v in cols.items():
            sets.append('%s=?' % k)
            args.append(v)
        if evidence is not None:
            sets.append('evidence=?')
            args.append(_js(evidence))
        self.st.q('UPDATE map_queue SET %s WHERE id=?' % ', '.join(sets), *args, qid)

    def _cand_answers(self, cand, w, total):
        r = self.st.one('SELECT evidence FROM map_queue WHERE id=?', cand)
        if r:
            ev = json.loads(r[0])
            ev['answers'], ev['weight'] = w, total
            self._queue_update(cand, ev)

    # ------------------------------------------------------------------ the sweeper's steps

    def tick(self):
        """Once a minute from Store.sweep. Idempotent."""
        with self.lock:
            self._tick()

    def _tick(self):
        now = self.now()
        changed = set()
        for site, ref, state in self.st.q('SELECT site, ref, state FROM ref_state WHERE until IS NOT NULL AND until<=?',
                                          now):
            # "סגור היום" ends at the site's midnight; an admin's state ends at its own time and the rules take over
            self.st.q('DELETE FROM ref_state WHERE site=? AND ref=? AND until<=?', site, ref, now)
            self.st.q('INSERT INTO ref_state_log VALUES(?,?,?,?,?,?,?)', site, ref, 'open', 'rules', now, 'expired',
                      _js({'was': state}))
            changed.add(site)
        for qid, site in self.st.q("SELECT id, site FROM questions WHERE status='open' AND closes<=?", now):
            self._guard('finish %s' % qid, self._finish, qid)
            changed.add(site)
        for s in self._daily_sites(now):
            day, _ = self.local(s, now)
            if self.mark('daily:' + s.id) != day:
                # marked done even when it fails: a broken site must not run the daily step every minute
                self.set_mark('daily:' + s.id, day)
                self._guard('daily %s' % s.id, self._daily, s, day)
                changed.add(s.id)
        for s in self._busy_sites(now):
            day, minute = self.local(s, now)
            if CHECK_FROM_MIN <= minute <= CHECK_TO_MIN:
                slot = '%s/%d' % (day, minute // CHECK_EVERY_MIN)
                if self.mark('slot:' + s.id) != slot:
                    self.set_mark('slot:' + s.id, slot)
                    self._guard('slot %s' % s.id, self._slot, s, day)
        self._guard('proposals', self._scan_proposals)
        self._guard('retention', self._retention, now)
        for (site,) in self.st.q("SELECT DISTINCT site FROM questions WHERE status='waiting' AND not_before<=?", now):
            if self._guard('open %s' % site, self._open_waiting, site):
                changed.add(site)
        # the dedupe marks of state reports live only while their question can still take an answer
        self.st.q("DELETE FROM report_marks WHERE question NOT IN (SELECT id FROM questions WHERE status IN "
                  "('open','waiting'))")
        for site in changed:
            self.changed(site)

    def _guard(self, what, fn, *args):
        """One step of the sweep: a failure is logged and the other steps and sites go on."""
        try:
            return fn(*args)
        except Exception as e:                                # noqa: BLE001
            self.log('mapfacts %s: %s: %s' % (what, type(e).__name__, e))
            return None

    def _daily_sites(self, now):
        cut = datetime.datetime.fromtimestamp(now / 1000 - 32 * 86400, datetime.timezone.utc).strftime('%Y-%m-%d')
        ids = {r[0] for r in self.st.q('SELECT DISTINCT site FROM seg_day WHERE day>=?', cut)}
        ids |= {r[0] for r in self.st.q('SELECT DISTINCT site FROM ref_state')}
        ids |= {r[0] for r in self.st.q("SELECT DISTINCT site FROM map_queue WHERE status IN ('waiting','ready')")}
        ids |= {r[0] for r in self.st.q("SELECT DISTINCT site FROM questions WHERE status='waiting'")}
        return [self.st.cat.by_id[i] for i in sorted(ids) if i in self.st.cat.by_id]

    def _busy_sites(self, now):
        """Sites with at least 30 different skiers today: only there can a check find anything."""
        out = []
        for site, day, n in self.st.q('SELECT site, day, COUNT(DISTINCT pid) FROM presence GROUP BY site, day'):
            s = self.st.cat.by_id.get(site)
            if s is not None and n >= SITE_MIN_TODAY and self.local(s, now)[0] == day:
                out.append(s)
        return out

    # ---- every 15 minutes, 11:00 to 15:00 site time

    def _slot(self, s, today):
        geo = self.geo(s.id)
        n_today = self.presence_today(s.id, today)
        if geo is not None and n_today >= SITE_MIN_TODAY:
            self._suspicions(s, geo, today)
        if n_today >= ACTIVE_DAY_MIN:
            self._daily_questions(s, geo, today)

    def _suspicions(self, s, geo, today):
        """Spec 12, "חשד לסגירה היום", for runs and lifts. Asked the first time it holds on a day."""
        act = self.active_days(s.id, today, MEDIAN_DAYS)
        if not act:
            return
        cnt = self.counts(s.id, act + [today])
        stated = {r[0] for r in self.st.q('SELECT ref FROM ref_state WHERE site=?', s.id)}
        asked = {r[0] for r in self.st.q("SELECT DISTINCT ref FROM questions WHERE site=? AND kind='closed' AND day=?",
                                         s.id, today)}
        for ref in sorted(geo.runs) + sorted(geo.lifts):
            if ref in stated or ref in asked or cnt.get((ref, today), 0) or self.locked(s.id, ref):
                continue
            if self.median(cnt, ref, act) < ACTIVE_REF_MEDIAN:
                continue
            if ref.startswith('piste:'):
                leads = geo.leads.get(ref, [])
                if sum(cnt.get((lf, today), 0) for lf in leads) < LEADS_MIN_TODAY:
                    continue
            text, cond = self._question_payload_closed(geo, ref)
            self._new_question(s.id, 'closed', ref, text, cond)

    def _daily_questions(self, s, geo, today):
        """New-run and colour candidates still being asked: one question per active day."""
        for cid, kind, ref, line, ask_until in self.st.q(
                "SELECT id, kind, ref, line, ask_until FROM map_queue WHERE site=? AND kind IN ('new_run','color') "
                "AND status='waiting' AND ask_until IS NOT NULL", s.id):
            if not ask_until or today >= ask_until or self.locked(s.id, ref):
                continue
            if self.st.one('SELECT 1 FROM questions WHERE cand=? AND day=?', cid, today):
                continue
            cond = {'window_min': WINDOW_MIN, 'ran_on': True, 'near_m': NEAR_M, 'entry_m': ENTRY_M,
                    'lift_leads': [], 'weight2': 'ran_on', 'weight1': None}
            if kind == 'new_run':
                self._new_question(s.id, 'new_run', 'off', TEXT_NEW_RUN, cond, cand=cid, line=json.loads(line))
            elif geo is not None and ref in geo.runs:
                num = geo.runs[ref]['number']
                self._new_question(s.id, 'color', ref, _rtl(TEXT_COLOUR % num, num), cond, cand=cid)

    # ---- once a day, after the site's midnight

    def _daily(self, s, today):
        self.st.q("UPDATE questions SET status='dropped' WHERE site=? AND status='waiting' AND day<?", s.id, today)
        for (cid,) in self.st.q("SELECT id FROM map_queue WHERE site=? AND kind IN ('new_run','color') "
                                "AND status='waiting' AND ask_until IS NOT NULL AND ask_until<=?", s.id, today):
            # 14 days without a decision: no more questions, "ממתין" with "אין מספיק תשובות"
            self._queue_update(cid, ask_until=None, note='not_enough_answers')
        geo = self.geo(s.id)
        if geo is not None:
            self._long_rules(s, geo, today)
        self._cluster(s, today)

    def _long_rules(self, s, geo, today):
        """Spec 12: 7 consecutive active days without a segment -> closed; 21 -> a removal candidate."""
        act = self.active_days(s.id, today)
        if len(act) < CLOSE_AFTER_DAYS:
            return
        cnt = self.counts(s.id, act)
        states = {r[0]: (r[1], r[2], r[3]) for r in self.st.q('SELECT ref, state, by, until FROM ref_state WHERE site=?',
                                                              s.id)}
        now = self.now()
        lasts = {r[0]: r[1] for r in self.st.q('SELECT ref, MAX(day) FROM seg_day WHERE site=? AND day<? AND n>0 '
                                               'GROUP BY ref', s.id, today)}
        for ref in sorted(geo.runs) + sorted(geo.lifts):
            if self.locked(s.id, ref):
                continue
            last = lasts.get(ref)
            if last is None:
                continue                                     # never skied: it was not an active run
            # the active days since the last segment. A segment on a day that was not active (fewer than 50
            # skiers) still ends the run of days without one: the run was skied
            k = 0
            while k < len(act) and k < REMOVE_AFTER_DAYS and act[k] > last:
                k += 1
            if k < CLOSE_AFTER_DAYS:
                continue
            # "active" on the last day it got a segment: the 14 active days up to that day
            before = [d for d in act if d <= last][:MEDIAN_DAYS]
            med = self.median(cnt, ref, before)
            if med < ACTIVE_REF_MEDIAN:
                continue                                     # a run few skiers reach does not close by itself
            is_run = ref.startswith('piste:')
            near = geo.neighbours(ref) if is_run else []
            win7 = act[:CLOSE_AFTER_DAYS]
            other7 = sum(cnt.get((r, d), 0) for r in near for d in win7)
            ev = {'active_days_without': k, 'last_segment_day': last, 'median_before': med}
            st = states.get(ref)
            admin = st and st[1] == 'admin' and (st[2] is None or st[2] > now)
            if is_run:
                ev['other_runs_7'] = other7
                said_open = self.st.one(
                    "SELECT 1 FROM answers a JOIN questions q ON q.id=a.question WHERE q.site=? AND q.ref=? "
                    "AND q.kind='closed' AND a.answer='no' AND q.day>=?", s.id, ref, win7[-1])
            else:
                said_open = None
            if (not admin and not said_open and (not st or st[0] != 'closed')
                    and (not is_run or other7 >= CLOSE_NEIGHBOURS)):
                self._set_state(s.id, ref, 'closed', None, 'no_segments_%d' % CLOSE_AFTER_DAYS, ev)
            if k >= REMOVE_AFTER_DAYS:
                win21 = act[:REMOVE_AFTER_DAYS]
                other21 = sum(cnt.get((r, d), 0) for r in near for d in win21)
                if is_run and other21 < REMOVE_NEIGHBOURS:
                    continue
                kind = 'remove_run' if is_run else 'remove_lift'
                # one item at a time; after a rejection the lock rule keeps it out for 90 days, and a published
                # removal is not proposed again
                if self.st.one("SELECT 1 FROM map_queue WHERE site=? AND kind=? AND ref=? AND (status IN "
                               "('waiting','ready','approved','published') OR (status='rejected' AND decided>?))",
                               s.id, kind, ref, now - LOCK_DAYS * DAY_MS):
                    continue
                ev = dict(ev, other_runs_21=other21) if is_run else ev
                self._queue_add(s.id, kind, ref, 'ready', ev)

    # ---- new runs from off-map segments

    def _cluster(self, s, today):
        """Spec 12, "הוספת מסלול שגולשים בו": off-map segments of the same way, within 30 days."""
        since = _day_add(today, -NEW_RUN_DAYS)
        rows = self.st.q("SELECT id, day, line FROM segments WHERE site=? AND ref='off' AND kind='run' AND day>=? "
                         'AND day<? ORDER BY day, id', s.id, since, today)
        if not rows:
            return
        clusters = []                                       # [rep flat line, rep ll line, [(day, flat, alts)]]
        for _, day, line in rows:
            pts = json.loads(line)
            flat = [s.flat(p[0], p[1]) for p in pts]
            for c in clusters:
                if sitegeo.same_way(c[0], flat):
                    c[2].append((day, flat, [p[2] for p in pts]))
                    break
            else:
                clusters.append([flat, [[p[0], p[1]] for p in pts], [(day, flat, [p[2] for p in pts])]])
        cands = []
        for cid, status, decided, line, tag in self.st.q(
                "SELECT id, status, decided, line, tag FROM map_queue WHERE site=? AND kind='new_run'", s.id):
            cands.append((cid, status, decided, [s.flat(p[0], p[1]) for p in json.loads(line or '[]')], tag))
        now = self.now()
        for rep, rep_ll, members in clusters:
            per_day = {}
            for d, _, _ in members:
                per_day[d] = per_day.get(d, 0) + 1
            n = len(members)
            busy = sum(1 for v in per_day.values() if v >= NEW_RUN_BUSY_DAY_MIN)
            ev = {'segments': n, 'days': len(per_day), 'busy_days': busy, 'per_day': dict(sorted(per_day.items())),
                  'suggested_color': _slope_colour(members)}
            match = [c for c in cands if len(c[3]) >= 2 and sitegeo.same_way(c[3], rep)]
            if any(c[1] == 'published' for c in match):
                continue        # already a run on the map; its old off-map segments stay in the window a while
            live = [c for c in match if c[1] in ('waiting', 'ready', 'approved')]
            if live:
                c = live[0]
                old = json.loads(self.st.one('SELECT evidence FROM map_queue WHERE id=?', c[0])[0])
                old.update({k: ev[k] for k in ('segments', 'days', 'busy_days', 'per_day')})
                self._queue_update(c[0], old)
                continue
            locked = [c for c in match if c[1] in ('offpiste', 'rejected') and c[2] and now - c[2] < LOCK_DAYS * DAY_MS]
            if locked:
                # the lock rule: back only with twice the threshold of new evidence after the decision
                dday = self.local(s, max(c[2] for c in locked))[0]
                after = [m for m in members if m[0] > dday]
                if len(after) >= RETURN_FACTOR * NEW_RUN_SEGMENTS:
                    ev2 = dict(ev, segments_after_decision=len(after))
                    cid = self._queue_add(s.id, 'new_run', 'off', 'waiting', ev2, tag='returns', line=rep_ll,
                                          color=ev['suggested_color'], ask_until=_day_add(today, ASK_DAYS))
                    cands.append((cid, 'waiting', None, rep, 'returns'))
                continue
            if n >= NEW_RUN_SEGMENTS and busy >= NEW_RUN_BUSY_DAYS:
                cid = self._queue_add(s.id, 'new_run', 'off', 'waiting', ev, line=rep_ll,
                                      color=ev['suggested_color'], ask_until=_day_add(today, ASK_DAYS))
                cands.append((cid, 'waiting', None, rep, None))

    # ---- colour proposals

    def _scan_proposals(self):
        last = int(self.mark('proposals') or 0)
        top = self.st.one('SELECT MAX(rowid) FROM proposals')[0] or 0
        if top <= last:
            return
        sites = {r[0] for r in self.st.q('SELECT DISTINCT site FROM proposals WHERE rowid>?', last)}
        self.set_mark('proposals', top)
        now = self.now()
        for site in sites:
            s = self.st.cat.by_id.get(site)
            geo = self.geo(site)
            if s is None or geo is None:
                continue
            since = now - PROPOSAL_DAYS * DAY_MS
            bad = {r[0] for r in self.st.q("SELECT account FROM proposals WHERE site=? AND status='rejected' AND t>? "
                                           'GROUP BY account HAVING COUNT(*)>=?', site, since, BAD_PROPOSER_REJECTED)}
            votes = {}
            for pid, acc, batch, t in self.st.q('SELECT id, account, batch, t FROM proposals WHERE site=? AND t>? '
                                                "AND status!='rejected' ORDER BY t", site, since):
                if acc in bad:
                    continue
                for ref, colour in _colour_changes(batch, geo):
                    votes.setdefault((ref, colour), {}).setdefault(acc, (pid, t))
            for (ref, colour), accs in sorted(votes.items()):
                if len(accs) < COLOUR_ACCOUNTS:
                    continue
                if self.st.one("SELECT 1 FROM map_queue WHERE site=? AND kind='color' AND ref=? AND "
                               "status IN ('waiting','ready','approved')", site, ref):
                    continue
                # a published colour: the proposals that led to it do not count again
                pub = self.st.one("SELECT MAX(decided) FROM map_queue WHERE site=? AND kind='color' AND ref=? AND "
                                  "status='published'", site, ref)[0]
                if pub is not None:
                    accs = {a: v for a, v in accs.items() if v[1] > pub}
                    if len(accs) < COLOUR_ACCOUNTS:
                        continue
                # the lock rule: 90 days after a rejection, back only with twice the threshold (6 accounts) after it
                rej = self.st.one("SELECT MAX(decided) FROM map_queue WHERE site=? AND kind='color' AND ref=? AND "
                                  "status='rejected' AND decided>?", site, ref, now - LOCK_DAYS * DAY_MS)[0]
                tag, ev = None, {}
                if rej is not None:
                    after = {a: v for a, v in accs.items() if v[1] > rej}
                    if len(after) < RETURN_FACTOR * COLOUR_ACCOUNTS:
                        continue
                    accs, tag, ev = after, 'returns', {'accounts_after_decision': len(after)}
                today = self.local(s, now)[0]
                ev.update({'proposals': sorted(v[0] for v in accs.values()), 'accounts': len(accs),
                           'proposed': colour})
                self._queue_add(site, 'color', ref, 'waiting', ev, tag=tag, color=colour,
                                ask_until=_day_add(today, ASK_DAYS))

    # ---- retention (once a day)

    def _retention(self, now):
        day = datetime.datetime.fromtimestamp(now / 1000, datetime.timezone.utc).strftime('%Y-%m-%d')
        if self.mark('retention') == day:
            return
        self.set_mark('retention', day)
        # spec 12: segments 24 months, then only the daily count per ref (seg_day stays)
        self.st.q('DELETE FROM segments WHERE day<?', _day_add(day, -SEG_KEEP_DAYS - 1))
        self.st.q('DELETE FROM answers WHERE t<?', now - ANSWER_KEEP_DAYS * DAY_MS)
        self.st.q('DELETE FROM ref_state_log WHERE t<?', now - STATE_LOG_KEEP_DAYS * DAY_MS)
        self.st.q("DELETE FROM questions WHERE created<? AND status NOT IN ('open','waiting')",
                  now - ANSWER_KEEP_DAYS * DAY_MS)
        self.st.q('DELETE FROM seg_quota WHERE day<?', _day_add(day, -3))
        self.st.q('DELETE FROM map_locks WHERE until<?', now)


def _rtl(text, inserted):
    """Spec rule for mixed text: a Hebrew sentence with a Latin name starts with U+200F so it reads right to left."""
    return RLM + text if re.search('[A-Za-z]', str(inserted)) else text


def _slope_colour(members):
    """Spec 12: the colour the server suggests from the mean slope of the way: up to 25% blue, up to 40% red."""
    slopes = []
    for _, flat, alts in members:
        L = sitegeo.length(flat)
        if L > 0 and alts:
            slopes.append((max(alts) - min(alts)) / L * 100.0)
    if not slopes:
        return None
    m = sum(slopes) / len(slopes)
    return 'blue' if m <= SLOPE_BLUE_PCT else 'red' if m <= SLOPE_RED_PCT else 'black'


def _without_report(op, res, geo):
    """(the op without a state report or None when nothing is left of it, (ref, 'closed' | 'open') or None).
    A report is a `set` of state open / closed (any case) on a run or lift the site's map has; the object is the
    one the phone resolved (res.id) or the op's id. The other props of the same op stay, in the shape they came in
    (a dict or a list of {k, v})."""
    if not isinstance(op, dict) or str(op.get('op', '')).lower() != 'set':
        return op, None
    props = op.get('props')
    if isinstance(props, list):
        flat = {str(kv.get('k', '')).lower(): kv.get('v') for kv in props if isinstance(kv, dict)}
    elif isinstance(props, dict):
        flat = {str(k).lower(): v for k, v in props.items()}
    else:
        return op, None
    state = str(flat.get('state') or '').strip().lower()
    if state not in REPORT_ANSWER:
        return op, None
    rid = res.get('id') if isinstance(res, dict) else None
    ref = sitegeo.canon_ref(rid or op.get('id'))
    if ref not in geo.runs and ref not in geo.lifts:
        return op, None
    if isinstance(props, list):
        left = [kv for kv in props if not (isinstance(kv, dict) and str(kv.get('k', '')).lower() == 'state')]
    else:
        left = {k: v for k, v in props.items() if str(k).lower() != 'state'}
    return (dict(op, props=left) if left else None), (ref, state)


def _colour_changes(batch, geo):
    """The colour changes of a stored proposal batch: [(ref, colour)] for 'set' ops with props.grade on a run."""
    try:
        b = json.loads(batch)
    except ValueError:
        return []
    ops, res = b.get('ops') or [], b.get('res') or []
    out = []
    for i, op in enumerate(ops):
        if not isinstance(op, dict) or str(op.get('op', '')).lower() != 'set':
            continue
        props = op.get('props')
        if isinstance(props, list):
            props = {kv.get('k'): kv.get('v') for kv in props if isinstance(kv, dict)}
        colour = str((props or {}).get('grade') or '').lower() if isinstance(props, dict) else ''
        if colour not in COLOURS:
            continue
        rid = (res[i] or {}).get('id') if i < len(res) and isinstance(res[i], dict) else None
        ref = sitegeo.canon_ref(rid or op.get('id'))
        if ref in geo.runs:
            out.append((ref, colour))
    return out
