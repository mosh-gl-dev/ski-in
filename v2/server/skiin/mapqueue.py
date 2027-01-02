"""The map changes queue and publishing (spec 12: "שלוש רמות של שינוי", "עריכה של גולש", "מתי שינוי מתפרסם לכל
המשתמשים", "איך המנהל מאשר או גובר" and "תצוגת המנהל: תור שינויי מפה"). Part 2 of the map rules; part 1
(skiin/mapfacts.py) writes the evidence, the temporary states and the candidates in map_queue.

What this module adds:

- proposals from the edit flow (proposals table, POST /v1/edit/submit) become queue items, one per "same change"
  (spec 12, "אותו שינוי"): a name compared after dropping spaces, case and punctuation; a move within 15 m of the
  first proposal of the item; a lift end moved within 15 m; the same value of a prop. Colours stay with part 1.
- small changes (a name, moving a point, moving a lift end up to 30 m) get "enough evidence" from 3 different
  accounts in 30 days, or from one account moving a line plus 10 matching lift segments of the last 14 days. Then a
  48-hour clock runs; at its end the item is approved by the rules and published at the next 03:00 site time.
  Large changes (removals, new runs, colours, a line moved more than 30 m, anything else) are "ready" with 3
  accounts (part 1 makes its own ready) and are published only after the admin approves.
- an account with 3 rejected proposals within 30 days is not counted for the next 30 days. After a rejection the
  same change stays out for 90 days unless 6 accounts (twice the threshold) propose it after the rejection; such an
  item is tagged "returns" and never publishes by itself. An element the admin locked gets items but no clock.
- the admin's decisions: approve (published at the next 03:00, or now), approve with a fix (name, colour, line),
  cancel an approval, reject with a reason, reopen, ask the skiers, lock 90 days, a manual state with an end time,
  undo a published change (now or at 03:00). Every decision and every automatic step is written to queue_log with
  the evidence of that moment; nothing deletes from queue_log.
- partner points: no partner programme exists yet, so a publish writes a row per proposer into partner_points with
  status 'todo' (30 points, spec 12). TODO(partner programme): turn the rows into points and send the push.

The admin's screens never get an account id or a display name: proposals are shown as "גולש א׳", "גולש ב׳",
lettered anew in every item, segments as lines with their date only, answers as counts."""
import datetime
import gzip
import json
import math
import unicodedata

from . import admin as admin_html
from . import mapfacts
from . import sitegeo
from .mapversions import PubGeos, Versions, dumps
from .sites import M_PER_DEG
from .store import Err

# ---------------------------------------------------------------- constants (spec 12, each with its line)
SMALL_WAIT_MS = 48 * 3_600_000   # "שינוי קבוע קטן": publishes by itself at the first 03:00 after 48 hours
NIGHTLY_MIN = 3 * 60             # "שינויים קבועים ... מתפרסם פעם ביום בשעה 03:00 לפי שעון האתר"
SAME_POINT_M = 15.0              # "אותו שינוי": a move within 15 m of the other proposals
SMALL_LINE_M = 30.0              # a line moved up to 30 m is a small change, more is large
PROPOSERS = 3                    # "3 חשבונות שונים הציעו את אותו שינוי בתוך 30 ימים"
PROPOSAL_DAYS = 30
LINE_SEGMENTS = 10               # "חשבון אחד הציע הזזת קו, ולפחות 10 מקטעים מ-14 הימים האחרונים מתאימים"
LINE_SEGMENT_DAYS = 14
BAD_REJECTED = 3                 # "חשבון ששלוש מהצעותיו נדחו בתוך 30 ימים ... אינן נספרות ... 30 הימים הבאים"
BAD_DAYS = 30
LOCK_DAYS = 90                   # the lock rule after a rejection, and "נעל ל-90 ימים"
RETURN_FACTOR = 2                # ... unless twice the threshold came after it (6 accounts)
STATE_MAX_DAYS = 30              # "קבע מצב": the end time from now up to 30 days ahead
FIX_NAME_MAX = 40                # "אשר עם תיקון": a name of 1 to 40 characters
REASON_TEXT_MIN, REASON_TEXT_MAX = 3, 200   # "אחר" needs 3 to 200 characters
PARTNER_POINTS = 30              # "המציע מקבל 30 נקודות שותף כשהשינוי שהציע מתפרסם"
PROPOSAL_KEEP_DAYS = 730         # "הצעת עריכת מפה ... 24 חודשים אחרי ההכרעה"
SCAN_EVERY_MIN = 15              # proposals are grouped again at least this often (segments keep arriving)
SCAN_PROPOSALS_DAYS = PROPOSAL_DAYS + LOCK_DAYS   # how far back a proposal can still matter (the returns rule)
SEGMENTS_SHOWN_MAX = 300         # lines drawn in an item's map
COLOURS = mapfacts.COLOURS
GZIP_FROM = 4096                 # the map call is packed above this size when the phone accepts gzip

DAY_MS, HOUR_MS, MIN_MS = 86_400_000, 3_600_000, 60_000

REASONS = {'not_marked': 'לא מסלול מסומן', 'not_enough': 'ראיות לא מספיקות', 'duplicate': 'כפילות',
           'wrong': 'שגוי', 'other': 'אחר'}
KIND_HE = {'new_run': 'מסלול חדש', 'remove_run': 'הסרת מסלול', 'remove_lift': 'הסרת רכבל', 'color': 'צבע',
           'unresolved': 'מצב זמני', 'name': 'שם', 'line': 'קו', 'move': 'הזזת נקודה', 'add': 'הוספת נקודה',
           'remove': 'הסרת נקודה', 'restore': 'החזרה למפה', 'state': 'הצעת שינוי מצב', 'props': 'מאפיינים'}
# 'state': decision 114 - open / closed on a run or lift of the map is a report (an answer, never an item); what is
# left is a proposal to change the state of a piece without a number (seg:), or of another object. It is not a
# permanent state ("מצב קבוע" named it wrongly): spec 12 has open and closed as temporary states only
# the type filter of the queue screen
FILTERS = {'new_run': ('מסלול חדש', ('new_run',)), 'remove_run': ('הסרת מסלול', ('remove_run',)),
           'color': ('צבע', ('color',)), 'line': ('קו', ('line',)), 'name': ('שם', ('name',)),
           'lift': ('רכבל', ('remove_lift',)), 'state': ('מצב זמני', ('unresolved', 'state')),
           'other': ('נקודות ומאפיינים', ('move', 'add', 'remove', 'restore', 'props'))}
TABS = {'pending': ('waiting', 'ready', 'approved', 'unresolved'), 'published': ('published',),
        'rejected': ('rejected', 'offpiste')}
SMALL_KINDS = ('name', 'move')                       # 'line' is small up to 30 m
PUBLISHABLE = ('new_run', 'remove_run', 'remove_lift', 'color', 'name', 'line', 'move', 'add', 'remove', 'restore',
               'state', 'props')
LETTERS = 'אבגדהוזחטיכלמנסעפצקרשת'
COLOUR_HE = {'blue': 'כחול', 'red': 'אדום', 'black': 'שחור'}
STATE_HE = {'open': 'פתוח', 'closed_today': 'סגור היום', 'closed': 'סגור'}
MY_PROPOSALS_DAYS = 90           # GET /v1/me/proposals: the proposer's own list goes this far back
MY_PROPOSALS_MAX = 200           # and holds this many at most (the newest)
HE_UNDONE = 'השינוי בוטל אחרי הפרסום'   # the proposer's reason when a published change was undone
HE_GONE = 'האובייקט כבר לא במפה'          # ... when the object of the proposal left the published map
MY_REMOVALS = ('remove_run', 'remove_lift', 'remove')
MY_DONE = ('published', 'rejected', 'offpiste')   # the decided statuses of a queue item, as the proposer reads them

SCHEMA = """
CREATE TABLE IF NOT EXISTS queue_extra(
  item TEXT PRIMARY KEY, ckey TEXT, size TEXT, op TEXT, res TEXT, ready_at INTEGER, no_clock INTEGER NOT NULL DEFAULT 0,
  prev_status TEXT, by TEXT, reason TEXT, fix TEXT, version INTEGER, undo_at INTEGER, undone INTEGER NOT NULL DEFAULT 0);
CREATE TABLE IF NOT EXISTS queue_log(t INTEGER NOT NULL, site TEXT NOT NULL, item TEXT, action TEXT NOT NULL,
  by TEXT NOT NULL, detail TEXT, evidence TEXT);
CREATE INDEX IF NOT EXISTS queue_log_item ON queue_log(item, t);
CREATE TABLE IF NOT EXISTS prop_decisions(proposal TEXT PRIMARY KEY, status TEXT NOT NULL, t INTEGER NOT NULL);
"""


def _js(v):
    return json.dumps(v, ensure_ascii=False, separators=(',', ':'))


def norm_name(s):
    """Spec 12, "אותו שינוי" for a name: the same after ignoring spaces, capitals and punctuation."""
    return ''.join(c for c in unicodedata.normalize('NFKC', str(s or '')).casefold() if c.isalnum())


def reason_he(stored, status='rejected'):
    """The rejection reason as the proposer reads it, the way skiin/community.py words it for an item: the words of
    the reason the admin chose; "אחר" gives the written words alone. Stored in queue_extra.reason as `key`,
    `other: text`, or `undo` (a published change taken back). None when nothing is stored."""
    if status == 'offpiste':
        return REASONS['not_marked']
    if not stored:
        return None
    key, _, text = str(stored).partition(':')
    if key == 'undo':
        return HE_UNDONE
    if key == 'other':
        return text.strip() or None
    return REASONS.get(key)


def doc_id(ref):
    """The site doc id of an API ref ('piste:run:7' -> 'run:7', 'lift:lift:b3' -> 'lift:b3'); other refs as they are."""
    if ref.startswith('piste:') or ref.startswith('lift:'):
        return ref.split(':', 1)[1]
    return ref


def _dist(a, b):
    return math.hypot(a[0] - b[0], a[1] - b[1])


def to_doc(doc, lat, lon):
    lat0, lon0 = (float(x) for x in doc['frame']['origin_ll'])
    kx = 111320.0 * math.cos(math.radians(lat0))
    return [int(math.floor((lon - lon0) * kx + 0.5)), int(math.floor((lat - lat0) * 111200.0 + 0.5))]


def to_ll(doc, e, n):
    lat0, lon0 = (float(x) for x in doc['frame']['origin_ll'])
    kx = 111320.0 * math.cos(math.radians(lat0))
    return [round(lat0 + n / 111200.0, 6), round(lon0 + e / kx, 6)]


class MapQueue:
    def __init__(self, store, mf, admin=None, log=print):
        self.st, self.mf, self.admin, self.log = store, mf, admin, log
        store.db.executescript(SCHEMA)
        self.v = Versions(store, log)
        mf.versions = self.v                          # the version in /state is the published one
        mf.geos = PubGeos(self.v)                     # the rules read the published map
        self.on_map_change = []                       # more callbacks, site -> None (the edit service's doc cache)
        self.dirty = True
        self._geom_cache = {}
        hooks = getattr(store, 'sweep_hooks', None)
        if hooks is not None:
            hooks.append(self.tick)

    def now(self):
        return self.st.clock()

    def site(self, site_id):
        return self.mf.site(site_id)

    # ------------------------------------------------------------------ rows

    def item(self, iid):
        r = self.st.one('SELECT id, site, kind, ref, status, tag, created, updated, decided, ask_until, note, line, '
                        'color, evidence FROM map_queue WHERE id=?', iid)
        if not r:
            raise Err(404, 'no_item')
        keys = ('id', 'site', 'kind', 'ref', 'status', 'tag', 'created', 'updated', 'decided', 'ask_until', 'note',
                'line', 'color', 'evidence')
        d = dict(zip(keys, r))
        d['evidence'] = json.loads(d['evidence'] or '{}')
        d['line'] = json.loads(d['line']) if d['line'] else None
        return d

    def extra(self, iid):
        r = self.st.one('SELECT ckey, size, op, res, ready_at, no_clock, prev_status, by, reason, fix, version, undo_at, '
                        'undone FROM queue_extra WHERE item=?', iid)
        keys = ('ckey', 'size', 'op', 'res', 'ready_at', 'no_clock', 'prev_status', 'by', 'reason', 'fix', 'version',
                'undo_at', 'undone')
        if not r:
            return dict.fromkeys(keys)
        d = dict(zip(keys, r))
        for k in ('ckey', 'op', 'res', 'fix'):
            d[k] = json.loads(d[k]) if d[k] else None
        return d

    def set_extra(self, iid, **cols):
        if not self.st.one('SELECT 1 FROM queue_extra WHERE item=?', iid):
            self.st.q('INSERT INTO queue_extra(item) VALUES(?)', iid)
        sets, args = [], []
        for k, v in cols.items():
            sets.append('%s=?' % k)
            args.append(_js(v) if k in ('ckey', 'op', 'res', 'fix') and v is not None else v)
        if sets:
            self.st.q('UPDATE queue_extra SET %s WHERE item=?' % ', '.join(sets), *args, iid)

    def set_item(self, iid, evidence=None, touch=True, **cols):
        sets, args = [], []
        if touch:
            sets.append('updated=?')
            args.append(self.now())
        for k, v in cols.items():
            sets.append('%s=?' % k)
            args.append(v)
        if evidence is not None:
            sets.append('evidence=?')
            args.append(_js(evidence))
        if sets:
            self.st.q('UPDATE map_queue SET %s WHERE id=?' % ', '.join(sets), *args, iid)

    def log_step(self, site, item, action, by, detail=None, evidence=None):
        """Spec 12: every decision, automatic or by the admin, with the evidence of that moment. Never deleted."""
        self.st.q('INSERT INTO queue_log VALUES(?,?,?,?,?,?,?)', self.now(), site, item, action, by,
                  _js(detail) if detail is not None else None, _js(evidence) if evidence is not None else None)

    def snapshot(self, it):
        return {'status': it['status'], 'tag': it['tag'], 'note': it['note'], 'color': it['color'],
                'evidence': it['evidence']}

    def locked_until(self, site, ref):
        r = self.st.one('SELECT until FROM map_locks WHERE site=? AND ref=?', site, ref)
        return r[0] if r and r[0] > self.now() else None

    # ------------------------------------------------------------------ the sweep (once a minute)

    def tick(self):
        with self.mf.lock:
            now = self.now()
            slot = str(now // (SCAN_EVERY_MIN * MIN_MS))
            top = self.st.one('SELECT MAX(rowid) FROM proposals')[0] or 0
            if self.dirty or self.mf.mark('pub_proposals') != str(top) or self.mf.mark('pub_slot') != slot:
                self.dirty = False
                self.mf.set_mark('pub_proposals', top)
                self.mf.set_mark('pub_slot', slot)
                self.mf._guard('queue proposals', self._scan)
            self.mf._guard('queue clock', self._clock)
            self.mf._guard('queue nightly', self._nightly)
            self.mf._guard('queue retention', self._retention)

    def _retention(self):
        """Once a day: spec 12, "הצעת עריכת מפה": a proposal is kept 24 months after the decision on it."""
        now = self.now()
        day = str(now // DAY_MS)
        if self.mf.mark('pub_retention') == day:
            return
        self.mf.set_mark('pub_retention', day)
        self.st.q('DELETE FROM proposals WHERE id IN (SELECT proposal FROM prop_decisions WHERE t<?)',
                  now - PROPOSAL_KEEP_DAYS * DAY_MS)
        self.st.q('DELETE FROM prop_decisions WHERE proposal NOT IN (SELECT id FROM proposals)')

    def _clock(self):
        """Small changes whose 48 hours ended: approved by the rules, published at the next 03:00."""
        now = self.now()
        for iid, site, ref, tag, ready_at, no_clock in self.st.q(
                "SELECT q.id, q.site, q.ref, q.tag, x.ready_at, x.no_clock FROM map_queue q JOIN queue_extra x "
                "ON x.item=q.id WHERE q.status='ready' AND x.size='small' AND x.ready_at IS NOT NULL"):
            if no_clock or tag == 'returns' or self.locked_until(site, ref) or now < ready_at + SMALL_WAIT_MS:
                continue
            it = self.item(iid)
            self.set_extra(iid, prev_status='ready', by='rules')
            # approved when the 48 hours ended, not when the sweep saw it: a late sweep must not miss "the first
            # 03:00 after 48 hours"
            self.set_item(iid, status='approved', decided=min(now, ready_at + SMALL_WAIT_MS))
            self.log_step(site, iid, 'approve', 'rules', {'after_ms': SMALL_WAIT_MS}, self.snapshot(it))

    @staticmethod
    def next_nightly(s, t):
        """The first 03:00 site time after t. The offset is the one in force at that 03:00, not at t: the EU summer
        time changes at 01:00 UTC, the night the clocks go forward 03:00 comes an hour earlier in UTC, the night they
        go back an hour later."""
        loc = t + s.utc_offset_min(t) * MIN_MS
        day0 = loc - loc % DAY_MS
        for k in range(3):
            wall = day0 + k * DAY_MS + NIGHTLY_MIN * MIN_MS          # 03:00 of that day as if the site were UTC
            u = wall - s.utc_offset_min(wall - s.utc_offset_min(wall) * MIN_MS) * MIN_MS
            if u > t:
                return u
        return t + DAY_MS                                            # not reached

    def _nightly(self):
        """Spec 12: approved changes go out in the 03:00 update of the site; so do undos without "פרסם עכשיו"."""
        now = self.now()
        due = []
        for iid, site, ref, decided, by in self.st.q(
                "SELECT q.id, q.site, q.ref, q.decided, x.by FROM map_queue q LEFT JOIN queue_extra x ON x.item=q.id "
                "WHERE q.status='approved' ORDER BY q.decided, q.id"):
            s = self.st.cat.by_id.get(site)
            if s is None or decided is None or now < self.next_nightly(s, decided):
                continue
            if by == 'rules' and ref != 'off' and self.locked_until(site, ref):
                continue            # spec 12: a locked element is not changed by itself (the admin's approval is)
            due.append(('publish', iid, site))
        for iid, site, undo_at in self.st.q("SELECT q.id, q.site, x.undo_at FROM map_queue q JOIN queue_extra x ON "
                                            "x.item=q.id WHERE q.status='published' AND x.undo_at IS NOT NULL "
                                            'ORDER BY x.undo_at'):
            s = self.st.cat.by_id.get(site)
            if s is not None and now >= self.next_nightly(s, undo_at):
                due.append(('undo', iid, site))
        for what, iid, site in due:
            try:
                if what == 'publish':
                    x = self.extra(iid)
                    self._publish(iid, x.get('by') or 'admin')
                else:
                    self._undo(iid, 'admin')
            except Exception as e:                            # noqa: BLE001 - any failure: one item, not the night
                if not isinstance(e, Err):
                    e = Err(500, '%s: %s' % (type(e).__name__, e))
                # not tried again every minute (that would write a log row a minute for ever): a publish goes back
                # to the admin's queue in its state before the approval, with no clock and the note; an undo stays
                # published and can be asked for again
                it = self.item(iid)
                if what == 'publish':
                    x = self.extra(iid)
                    back = x.get('prev_status') if x.get('prev_status') in ('waiting', 'ready') else 'ready'
                    self.set_extra(iid, no_clock=1, by=None)
                    self.set_item(iid, status=back, decided=None, note='publish_failed')
                else:
                    self.set_extra(iid, undo_at=None)
                    self.set_item(iid, note='publish_failed')
                self.log_step(site, iid, 'publish_failed', 'rules', {'what': what, 'error': e.code,
                                                                     'errors': getattr(e, 'errors', None)},
                              self.snapshot(it))
                self.log('queue %s %s: %s' % (what, iid, e.code))

    # ------------------------------------------------------------------ proposals -> items

    def _changes(self, site, raw_batch, doc, H, ops):
        """The changes of one stored proposal batch, one per op (and per prop of a set): kind, ref, sub, norm,
        pt (site metres, for moves), value, op and res to publish."""
        try:
            b = json.loads(raw_batch)
        except ValueError:
            return []
        if not isinstance(b, dict):
            return []
        objs = doc.get('objects') or {}
        out = []
        opl, resl = b.get('ops') or [], b.get('res') or []
        for i, raw in enumerate(opl):
            if not isinstance(raw, dict):
                continue
            try:
                op = ops.norm_op(raw)
            except Exception:                                 # noqa: BLE001 - a broken stored op is skipped
                continue
            r = resl[i] if i < len(resl) and isinstance(resl[i], dict) else {}
            name = op.get('op')
            oid = r.get('id') or op.get('id')
            if isinstance(oid, str) and oid not in objs and oid.lower() in objs:
                oid = oid.lower()
            o = objs.get(oid) if isinstance(oid, str) else None
            if o is not None and o.get('deleted') and name != 'restore':
                continue                                      # gone from the published map: nothing to change
            okind = (o or {}).get('kind')
            ref = sitegeo.doc_ref(okind, oid) if okind in ('run', 'seg', 'lift') else oid
            if name == 'set' and o is not None:
                props = ops.norm_props(op.get('props')) or {}
                if not isinstance(props, dict):
                    continue
                for k, v in sorted(props.items()):
                    if k == 'grade':
                        continue                              # colours: part 1 (skiin/mapfacts.py) and its question
                    now_v = o.get(k, (o.get('props') or {}).get(k))
                    if v == now_v or isinstance(v, str) and isinstance(now_v, str) and v.strip() == now_v.strip():
                        continue                              # the map has this value already (published, or never
                                                              # different): no change, no item
                    if k in ('name', 'he', 'ref'):
                        kind, size, norm = 'name', 'small', norm_name(v)
                    elif k == 'state' and okind == 'lift' and str(v).lower() == 'removed':
                        out.append(self._ch('remove_lift', ref, '', '', None, v, 'large',
                                            {'op': 'delete', 'id': oid}, {'id': oid}))
                        continue
                    elif k == 'state':
                        kind, size, norm = 'state', 'large', str(v).lower()
                    else:
                        kind, size, norm = 'props', 'large', _js(v).lower()
                    if not norm:
                        continue
                    out.append(self._ch(kind, ref, k, norm, None, v, size, {'op': 'set', 'id': oid, 'props': {k: v}},
                                        {'id': oid}))
            elif name in ('move', 'nudge') and o is not None and r.get('at_m'):
                pt = [float(r['at_m'][0]), float(r['at_m'][1])]
                out.append(self._ch('move', ref, '', '', pt, pt, 'small',
                                    {'op': 'move', 'id': oid, 'to': {'ref': oid, 'where': 'point'}},
                                    {'id': oid, 'at_m': pt}))
            elif name == 'reshape_lift' and okind == 'lift' and r.get('at_m'):
                end = op.get('end')
                pt = [float(r['at_m'][0]), float(r['at_m'][1])]
                moved = self._end_moved(o, end, pt, H, ops)
                out.append(self._ch('line', ref, end, '', pt, pt, 'small' if moved <= SMALL_LINE_M else 'large',
                                    {'op': 'reshape_lift', 'id': oid, 'end': end, 'to': {'ref': oid, 'where': end}},
                                    {'id': oid, 'at_m': pt}))
            elif name == 'delete' and o is not None:
                kind = 'remove_run' if okind in ('run', 'seg') else 'remove_lift' if okind == 'lift' else 'remove'
                out.append(self._ch(kind, ref, '', '', None, None, 'large', {'op': 'delete', 'id': oid}, {'id': oid}))
            elif name == 'restore' and o is not None:
                out.append(self._ch('restore', ref, '', '', None, None, 'large', {'op': 'restore', 'id': oid},
                                    {'id': oid}))
            elif name == 'add' and r.get('at_m') and r.get('u'):
                pt = [float(r['at_m'][0]), float(r['at_m'][1])]
                sub = str(op.get('kind') or '')
                norm = _js(ops.norm_props(op.get('props') or {}) or {}).lower()
                out.append(self._ch('add', 'off', sub, norm, pt, pt, 'large', op, {'u': r['u'], 'at_m': pt}))
            # notes are personal; terrain and clear_trees are not applied on the phone yet; revert is the
            # proposer's own undo: none of them is a change of the map for everyone
        return out

    @staticmethod
    def _ch(kind, ref, sub, norm, pt, value, size, op, res):
        return {'kind': kind, 'ref': ref, 'sub': sub, 'norm': norm, 'pt': pt, 'value': value, 'size': size,
                'op': op, 'res': res}

    @staticmethod
    def _end_moved(o, end, pt, H, ops):
        try:
            P = ops.lift_chain(o)
            rev = ops.lift_reversed(o, H)
            first = (end == 'bottom') != rev
            A = P[0] if first else P[-1]
            return _dist(A, pt)
        except Exception:                                     # noqa: BLE001
            return float('inf')

    @staticmethod
    def same(a, b):
        """Spec 12, "אותו שינוי": the same element and kind of change; a name or value after normalising, a point
        within 15 m."""
        if (a['kind'], a['ref'], a['sub']) != (b['kind'], b['ref'], b['sub']):
            return False
        if a['kind'] in ('move', 'line', 'add'):
            return a.get('pt') is not None and b.get('pt') is not None and _dist(a['pt'], b['pt']) <= SAME_POINT_M \
                and a['norm'] == b['norm']
        return a['norm'] == b['norm']

    def bad_accounts(self, now):
        """Accounts with 3 rejected proposals within 30 days, for the 30 days after the third."""
        times = {}
        # one rejection writes all the proposals of the item at the same t: an account that proposed the same change
        # three times was rejected once (spec 12: an account counts once per change), hence a set
        for acc, t in self.st.q("SELECT p.account, d.t FROM prop_decisions d JOIN proposals p ON p.id=d.proposal "
                                "WHERE d.status='rejected' AND d.t>?", now - 2 * BAD_DAYS * DAY_MS):
            times.setdefault(acc, set()).add(t)
        # a proposal rejected without a decision row here (written by hand, or by an older server) counts at its time
        for acc, t in self.st.q("SELECT account, t FROM proposals WHERE status='rejected' AND t>? AND id NOT IN "
                                '(SELECT proposal FROM prop_decisions)', now - 2 * BAD_DAYS * DAY_MS):
            times.setdefault(acc, set()).add(t)
        bad = set()
        for acc, ts in times.items():
            ts = sorted(ts)
            for i in range(len(ts) - BAD_REJECTED + 1):
                last = ts[i + BAD_REJECTED - 1]
                if last - ts[i] <= BAD_DAYS * DAY_MS and now - last < BAD_DAYS * DAY_MS:
                    bad.add(acc)
                    break
        return bad

    def _scan(self):
        now = self.now()
        ops = self.v.ops()
        bad = self.bad_accounts(now)
        sites = [r[0] for r in self.st.q('SELECT DISTINCT site FROM proposals WHERE t>?',
                                         now - SCAN_PROPOSALS_DAYS * DAY_MS)]
        sites += [r[0] for r in self.st.q("SELECT DISTINCT q.site FROM map_queue q JOIN queue_extra x ON x.item=q.id "
                                          "WHERE q.status IN ('waiting','ready') AND x.ckey IS NOT NULL")]
        for site in sorted(set(sites)):
            if site in self.st.cat.by_id:
                self.mf._guard('queue site %s' % site, self._scan_site, site, now, ops, bad)

    def _scan_site(self, site, now, ops, bad):
        _, doc = self.v.current(site)
        if doc is None:
            return
        H = self.v.heights(site)
        groups = []
        for pid, acc, batch, t in self.st.q('SELECT id, account, batch, t FROM proposals WHERE site=? AND t>? '
                                            'ORDER BY t, rowid', site, now - SCAN_PROPOSALS_DAYS * DAY_MS):
            for ch in self._changes(site, batch, doc, H, ops):
                ch.update(pid=pid, acc=acc, t=t)
                for g in groups:
                    if self.same(g['key'], ch):
                        g['members'].append(ch)
                        break
                else:
                    groups.append({'key': ch, 'members': [ch]})
        items = []
        for iid, kind, ref, status, tag, decided, created, ckey in self.st.q(
                'SELECT q.id, q.kind, q.ref, q.status, q.tag, q.decided, q.created, x.ckey FROM map_queue q '
                'LEFT JOIN queue_extra x ON x.item=q.id WHERE q.site=?', site):
            items.append({'id': iid, 'kind': kind, 'ref': ref, 'status': status, 'tag': tag, 'decided': decided,
                          'created': created, 'ckey': json.loads(ckey) if ckey else None})
        for g in groups:
            key = g['key']
            match = [x for x in items if (x['ckey'] is not None and self.same(x['ckey'], key))
                     or (x['ckey'] is None and x['kind'] in ('remove_run', 'remove_lift') and x['kind'] == key['kind']
                         and x['ref'] == key['ref'])]
            members = g['members']
            # a proposal belongs to one decision: after an item of the same change was published, rejected or undone,
            # only later proposals count, and only they are named on the next item (so a rejected proposal never
            # earns the partner points of a later "returns" item, spec 12)
            last = max((x['decided'] for x in match if x['status'] in ('published', 'rejected', 'offpiste')
                        and x['decided']), default=None)
            if last is not None:
                members = [m for m in members if m['t'] > last]
            live = [x for x in match if x['status'] in ('waiting', 'ready', 'approved')]
            if live:
                self._evaluate(site, live[0]['id'], members, bad, now, doc, ops)
                continue
            if not members or max(m['t'] for m in members) <= now - PROPOSAL_DAYS * DAY_MS:
                continue
            rej = max((x['decided'] for x in match if x['status'] in ('rejected', 'offpiste')
                       and x['decided'] and now - x['decided'] < LOCK_DAYS * DAY_MS), default=None)
            tag = None
            if rej is not None and rej >= last:                   # the latest decision was a rejection
                accs = {m['acc'] for m in members if m['acc'] not in bad}
                if len(accs) < RETURN_FACTOR * PROPOSERS:
                    continue                                      # the lock rule: 90 days
                tag = 'returns'
            iid = self._create(site, key, members, tag, doc)
            items.append({'id': iid, 'kind': key['kind'], 'ref': key['ref'], 'status': 'waiting', 'tag': tag,
                          'decided': None, 'created': now, 'ckey': self._ckey(key)})
            self._evaluate(site, iid, members, bad, now, doc, ops)

    @staticmethod
    def _ckey(ch):
        return {k: ch[k] for k in ('kind', 'ref', 'sub', 'norm', 'pt')}

    def _create(self, site, key, members, tag, doc):
        line = [to_ll(doc, *key['pt'])] if key.get('pt') else None
        iid = self.mf._queue_add(site, key['kind'], key['ref'], 'waiting', {'proposals': []}, tag=tag, line=line)
        self.set_extra(iid, ckey=self._ckey(key), size=key['size'], op=key['op'], res=key['res'])
        self.log_step(site, iid, 'create', 'rules', {'kind': key['kind'], 'ref': key['ref'], 'tag': tag})
        return iid

    def _evaluate(self, site, iid, members, bad, now, doc, ops):
        it = self.item(iid)
        x = self.extra(iid)
        counted = [m for m in members if m['t'] > now - PROPOSAL_DAYS * DAY_MS and m['acc'] not in bad]
        accs = sorted({m['acc'] for m in counted})
        ev = dict(it['evidence'])
        pids = []
        for m in members:
            if m['pid'] not in pids:
                pids.append(m['pid'])
        ev['proposals'] = pids if it['kind'] != 'color' else ev.get('proposals', pids)
        ev['accounts'] = len(accs)
        ev['need_accounts'] = PROPOSERS
        frozen = it['status'] not in ('waiting', 'ready')
        op, res = x['op'], x['res']
        if members and x['ckey'] is not None and not frozen:
            op, res, shown = self._representative(it['kind'], members, x)
            ev['proposed'] = shown
        enough = len(accs) >= PROPOSERS
        if it['kind'] == 'line' and op and res:
            n = self._line_segments(site, it['ref'], op, res, doc, ops, now)
            ev['segments'] = n
            ev['need_segments'] = LINE_SEGMENTS
            enough = enough or (len(accs) >= 1 and n >= LINE_SEGMENTS)
        if it['tag'] == 'returns':
            enough = True                    # made with twice the threshold after the rejection
        cols = {}
        if not frozen and x['ckey'] is not None:
            size = x['size']
            if it['kind'] == 'line' and res:
                o = (doc.get('objects') or {}).get(doc_id(it['ref']))
                if o is not None:
                    size = 'small' if self._end_moved(o, op.get('end'), res['at_m'], self.v.heights(site), ops) \
                        <= SMALL_LINE_M else 'large'
            self.set_extra(iid, op=op, res=res, size=size)
            x['size'] = size
        if it['status'] == 'waiting' and enough:
            cols['status'] = 'ready'
            self.log_step(site, iid, 'ready', 'rules', {'accounts': len(accs), 'segments': ev.get('segments')}, ev)
        status = cols.get('status', it['status'])
        if (status == 'ready' and x['size'] == 'small' and x['ready_at'] is None and it['tag'] != 'returns'
                and not x['no_clock'] and not self.locked_until(site, it['ref'])):
            self.set_extra(iid, ready_at=now)                 # the 48-hour clock starts
        if ev != it['evidence'] or cols:
            self.set_item(iid, ev, **cols)

    def _representative(self, kind, members, x):
        """The value to publish for a group: the most common spelling of a name (the first on a tie), the middle of
        the proposed points."""
        op, res = json.loads(_js(members[0]['op'])), json.loads(_js(members[0]['res']))
        if kind in ('move', 'line', 'add'):
            pts = [m['pt'] for m in members]
            c = [int(math.floor(sum(p[0] for p in pts) / len(pts) + 0.5)),
                 int(math.floor(sum(p[1] for p in pts) / len(pts) + 0.5))]
            res['at_m'] = c
            return op, res, c
        if kind == 'name':
            count = {}
            for m in members:
                count.setdefault(m['value'], [0, m['t']])[0] += 1
            best = sorted(count.items(), key=lambda kv: (-kv[1][0], kv[1][1]))[0][0]
            op['props'] = {x['ckey']['sub']: best}
            return op, res, best
        return op, res, members[0]['value']

    def _line_segments(self, site, ref, op, res, doc, ops, now):
        """Lift segments of the last 14 days that are "the same way" as the lift after the proposed move."""
        s = self.st.cat.by_id[site]
        try:
            new = ops.apply_batch(doc, {'batch': 'check', 'ops': [op], 'res': [res]}, self.v.ctx(site), [],
                                  live=False)[0]
            P = ops.lift_chain(new['objects'][doc_id(ref)])
            P0 = ops.lift_chain(doc['objects'][doc_id(ref)])
        except Exception:                                     # noqa: BLE001
            return 0
        lat0, lon0 = (float(v) for v in doc['frame']['origin_ll'])
        kx = 111320.0 * math.cos(math.radians(lat0))
        since = mapfacts._day_add(self.mf.local(s, now)[0], -(LINE_SEGMENT_DAYS - 1))   # today and the 13 before
        n = 0
        for (line,) in self.st.q("SELECT line FROM segments WHERE site=? AND ref=? AND kind='lift' AND day>=?",
                                 site, ref, since):
            pts = [((p[1] - lon0) * kx, (p[0] - lat0) * 111200.0) for p in json.loads(line)]
            if len(pts) >= 2 and sitegeo.same_way(pts, P) and _mean_dist(pts, P) < _mean_dist(pts, P0):
                n += 1
        return n

    # ------------------------------------------------------------------ publishing

    def build_change(self, it, x, fix):
        """(kind, change) of the map version an item makes, with the admin's fix."""
        fix = fix or {}
        kind, ref, site = it['kind'], it['ref'], it['site']
        _, doc = self.v.current(site)
        if doc is None:
            raise Err(404, 'no_map')
        if kind == 'new_run':
            colour = fix.get('color')
            if colour not in COLOURS:
                raise Err(400, 'need_color', 'בחרו צבע לפני האישור')
            line = fix.get('line') or it['line'] or []
            pts = [to_doc(doc, p[0], p[1]) for p in line]
            uid = self.v.ops().mint('queue-' + it['id'], 'run')
            obj = {'kind': 'run', 'r': 1, 'props': {'grade': colour, 'state': 'open'},
                   'segs': [{'id': uid + '/s01', 'line': pts, 'src': ['queue:' + it['id']]}],
                   'src': ['queue:' + it['id']]}
            if fix.get('name'):
                obj['name'] = fix['name']
            return 'insert', {'id': uid, 'object': obj}
        if kind in ('remove_run', 'remove_lift') and not x.get('op'):
            oid = doc_id(ref)
            return 'ops', {'ops': [{'op': 'delete', 'id': oid}], 'res': [{'id': oid}]}
        if kind == 'color':
            oid = doc_id(ref)
            colour = fix.get('color') or it['color']
            if colour not in COLOURS:
                raise Err(400, 'need_color', 'בחרו צבע לפני האישור')
            return 'ops', {'ops': [{'op': 'set', 'id': oid, 'props': {'grade': colour}}], 'res': [{'id': oid}]}
        if kind in PUBLISHABLE and x.get('op'):
            op, res = json.loads(_js(x['op'])), json.loads(_js(x['res'] or {}))
            if fix.get('name') and kind == 'name':
                op['props'] = {x['ckey']['sub']: fix['name']}
            if fix.get('line') and kind in ('line', 'move'):
                res['at_m'] = to_doc(doc, fix['line'][0][0], fix['line'][0][1])
            return 'ops', {'ops': [op], 'res': [res]}
        raise Err(409, 'not_publishable')

    def _publish(self, iid, by):
        it = self.item(iid)
        x = self.extra(iid)
        kind, change = self.build_change(it, x, x.get('fix'))
        site = it['site']
        ev = self.snapshot(it)
        v = self.v.publish(site, kind, change, iid, by, ev, self.now())
        now = self.now()
        self.set_extra(iid, version=v, by=by)
        self.set_item(iid, status='published', decided=now, note=None)
        pids = [p for p in it['evidence'].get('proposals') or [] if isinstance(p, str)]
        for pid in pids:
            self.st.q("UPDATE proposals SET status='published' WHERE id=?", pid)
            self.st.q('INSERT OR REPLACE INTO prop_decisions VALUES(?,?,?)', pid, 'published', now)
        # TODO(partner programme): 30 points to every proposer when the change reaches the phones, and the push
        accs = self.st.q('SELECT DISTINCT account FROM proposals WHERE id IN (%s)' % ','.join('?' * len(pids)),
                         *pids) if pids else []
        for (acc,) in accs:
            self.st.q("INSERT OR IGNORE INTO partner_points VALUES(?,?,?,?,'todo',?)", acc, iid, site, PARTNER_POINTS,
                      now)
        if it['kind'] in ('remove_run', 'remove_lift') and it['ref'] != 'off':
            # the element is gone from the map: its state ("סגור" has no end) and the questions about it go too
            self.st.q('DELETE FROM ref_state WHERE site=? AND ref=?', site, it['ref'])
            self.st.q("UPDATE questions SET status='dropped' WHERE site=? AND ref=? AND status IN ('open','waiting')",
                      site, it['ref'])
        self.log_step(site, iid, 'publish', by, {'version': v, 'change': kind}, ev)
        self.after_map_change(site)
        return v

    def _undo(self, iid, by):
        it = self.item(iid)
        x = self.extra(iid)
        if it['status'] != 'published' or not x.get('version'):
            raise Err(409, 'not_undoable')
        ev = self.snapshot(it)
        v = self.v.undo(it['site'], x['version'], iid, by, ev, self.now())
        self.set_extra(iid, undo_at=None, undone=1, reason='undo')
        self.set_item(iid, status='rejected', decided=self.now())
        self.log_step(it['site'], iid, 'undo', by, {'version': v, 'undid': x['version']}, ev)
        # later changes that no longer applied without this one left the map with it: their items say so
        skipped = (self.st.one('SELECT evidence FROM map_versions WHERE site=? AND v=?', it['site'], v) or [None])[0]
        for sv in (json.loads(skipped).get('skipped') or []) if skipped else []:
            r = self.st.one("SELECT item FROM map_versions WHERE site=? AND v=?", it['site'], sv)
            if not r or not r[0] or r[0] == iid:
                continue
            o = self.item(r[0])
            if o['status'] == 'published':
                self.set_extra(o['id'], undo_at=None, undone=1, reason='undo')
                self.set_item(o['id'], status='rejected', decided=self.now())
                self.log_step(it['site'], o['id'], 'undo', by, {'version': v, 'with': iid}, self.snapshot(o))
        self.after_map_change(it['site'])
        return v

    def after_map_change(self, site):
        """The rules read the new map, and the phones at the site see the new version on the site channel."""
        self.mf.geos.drop(site)
        self._geom_cache.pop(site, None)
        self.mf.changed(site)
        for f in self.on_map_change:
            f(site)

    # ------------------------------------------------------------------ the proposer's own list

    def my_proposals(self, aid):
        """GET /v1/me/proposals: what happened to the caller's proposals of the last 90 days, newest first.

        The answer is made per change of the proposal (its stored batch read again: `_changes`, the colour changes of
        part 1, and the changes the scan drops), never per item alone, so a proposal is final only when every change
        of it is decided. For each change, the first that holds:

        1. a queue item of that change names the proposal in its evidence: open (waiting, ready, approved,
           unresolved) -> in review; published -> approved; rejected, undone or "גלישת שטח" -> rejected. `approved`
           of the queue is still review here: the change is on the map only after the night's publish;
        2. the map has the value already (a `set` of what is there, a removal of what is gone): approved, at the time
           of the published item of that change if there is one, else at the proposal's own time;
        3. the object left the published map: rejected with HE_GONE, at the time of the published removal if it
           came after the proposal, else at the proposal's own time;
        4. an open item of the same change exists (the next scan names the proposal; a colour item names only the
           first proposal of each account): in review;
        5. an item of the same change was decided after the proposal was made and never named it (the proposal came
           in between two scans, or it is a later colour proposal): that item's decision;
        6. the lock rule holds it (the latest decision on the same change was a rejection before the proposal, less
           than 90 days ago, and the lock outlives the 30 days the proposal counts): rejected with that reason. Six
           accounts can still bring it back ("returns"): then an item names it and it is in review again;
        7. else in review (no item yet: fewer than 3 accounts, or not grouped yet).

        All approved -> `approved`; all rejected -> `rejected`; both -> `partial`; any in review -> `review`. A
        proposal no item names whose own row was decided (by hand, or by an older server) is read from the row.
        Nothing of the admin or of the other proposers leaves: only the reason, in the words of REASONS.

        The rows are read under the rules' lock (one indexed read of the caller's proposals, and per site the items
        touched since 90 days before the caller's oldest proposal there); the JSON and the matching are done after
        the lock is released."""
        now = self.now()
        with self.mf.lock:
            rows = self.st.proposals_of(aid, now - MY_PROPOSALS_DAYS * DAY_MS, MY_PROPOSALS_MAX)
            oldest = {}
            for r in rows:
                oldest[r[1]] = min(oldest.get(r[1], r[3]), r[3])
            raw, maps = {}, {}
            for site, t0 in oldest.items():
                cut = t0 - LOCK_DAYS * DAY_MS
                raw[site] = self.st.q(
                    'SELECT q.id, q.kind, q.ref, q.status, q.decided, q.created, q.color, q.evidence, x.ckey, '
                    'x.reason FROM map_queue q LEFT JOIN queue_extra x ON x.item=q.id WHERE q.site=? AND '
                    '(q.updated>=? OR q.created>=? OR q.decided>=?)', site, cut, cut, cut)
                maps[site] = self._my_map(site)
            own_t = {}
            for r in rows:
                if r[4] in ('published', 'rejected'):
                    d = self.st.one('SELECT t FROM prop_decisions WHERE proposal=?', r[0])
                    own_t[r[0]] = d[0] if d else None
        mine = {r[0] for r in rows}
        items = {}
        for site, rs in raw.items():
            items[site] = []
            for iid, kind, ref, status, decided, created, colour, ev, ckey, reason in rs:
                pids = ()
                if ev and '"proposals"' in ev:
                    try:
                        pids = [p for p in json.loads(ev).get('proposals') or [] if isinstance(p, str) and p in mine]
                    except (ValueError, AttributeError):
                        pids = ()
                try:
                    ckey = json.loads(ckey) if ckey else None
                except ValueError:
                    ckey = None
                items[site].append({'id': iid, 'kind': kind, 'ref': ref, 'status': status, 'decided': decided,
                                    'created': created, 'color': colour, 'pids': pids,
                                    'ckey': ckey if isinstance(ckey, dict) else None, 'reason': reason})
        out = []
        for pid, site, say, t, own, batch in rows:
            status, decided, reason = self._my_status(pid, t, own, own_t.get(pid), batch, items[site], maps[site], now)
            out.append({'id': pid, 'site': site, 'say': say, 'created': t, 'status': status, 'decided': decided,
                        'reason': reason})
        return {'proposals': out}

    def _my_map(self, site):
        """(doc, heights, ops, geo) of the published map of a site, or None when the site has no map to read the
        changes of a proposal against."""
        try:
            _, doc = self.v.current(site)
            if doc is None:
                return None
            return doc, self.v.heights(site), self.v.ops(), self.mf.geo(site)
        except Exception:                                     # noqa: BLE001 - no tools, no map: items alone decide
            return None

    def _my_changes(self, site, batch, doc, H, ops, geo):
        """Every change of one stored proposal batch as [(state, change)]: 'open' for the changes the scan groups
        (`_changes`) and for a colour the map does not have; 'on_map' for what `_changes` drops because the map has
        it already; 'gone' (the change is the ref alone) for an op on an object that left the published map. A colour change is
        {'kind': 'color', 'ref', 'norm': the colour}."""
        out = [('open', ch) for ch in self._changes(site, batch, doc, H, ops)]
        try:
            b = json.loads(batch)
        except ValueError:
            return out
        if not isinstance(b, dict):
            return out
        objs = doc.get('objects') or {}
        opl, resl = b.get('ops') or [], b.get('res') or []
        for i, raw in enumerate(opl):                         # the same reading as _changes, for what it skips
            if not isinstance(raw, dict):
                continue
            try:
                op = ops.norm_op(raw)
            except Exception:                                 # noqa: BLE001 - a broken stored op is skipped
                continue
            r = resl[i] if i < len(resl) and isinstance(resl[i], dict) else {}
            name = op.get('op')
            oid = r.get('id') or op.get('id')
            if isinstance(oid, str) and oid not in objs and oid.lower() in objs:
                oid = oid.lower()
            o = objs.get(oid) if isinstance(oid, str) else None
            if o is None:
                continue
            okind = o.get('kind')
            ref = sitegeo.doc_ref(okind, oid) if okind in ('run', 'seg', 'lift') else oid
            if o.get('deleted') and name != 'restore':
                if name == 'delete':                          # what was proposed is what the map shows
                    kind = 'remove_run' if okind in ('run', 'seg') else 'remove_lift' if okind == 'lift' else 'remove'
                    out.append(('on_map', self._ch(kind, ref, '', '', None, None, 'large', None, None)))
                elif name in ('set', 'move', 'nudge', 'reshape_lift'):
                    out.append(('gone', {'ref': ref}))
                continue
            if name != 'set':
                continue
            props = ops.norm_props(op.get('props')) or {}
            if not isinstance(props, dict):
                continue
            for k, v in sorted(props.items()):
                if k == 'grade':
                    continue                                  # below, the way part 1 reads it
                now_v = o.get(k, (o.get('props') or {}).get(k))
                if not (v == now_v or isinstance(v, str) and isinstance(now_v, str) and v.strip() == now_v.strip()):
                    continue
                if k in ('name', 'he', 'ref'):
                    kind, norm = 'name', norm_name(v)
                elif k == 'state':
                    kind, norm = 'state', str(v).lower()
                else:
                    kind, norm = 'props', _js(v).lower()
                if norm:
                    out.append(('on_map', self._ch(kind, ref, k, norm, None, v, None, None, None)))
        if geo is not None:
            for ref, colour in mapfacts._colour_changes(batch, geo):
                o = objs.get(doc_id(ref))
                if o is None or o.get('deleted'):
                    continue                                  # counted as 'gone' above
                cur = str((o.get('props') or {}).get('grade', o.get('grade')) or '').lower()
                out.append(('on_map' if cur == colour else 'open',
                            self._ch('color', ref, '', colour, None, colour, 'large', None, None)))
        return out

    def _covers(self, it, ch):
        """True when the queue item is an item of this change (the scan's own matching; a colour item by its run
        and colour)."""
        if ch['kind'] == 'color' or it['kind'] == 'color':
            return it['kind'] == ch['kind'] and it['ref'] == ch['ref'] and it['color'] == ch['norm']
        if it['ckey'] is not None:
            try:
                return self.same(it['ckey'], ch)
            except (KeyError, TypeError):
                return False
        return it['kind'] in ('remove_run', 'remove_lift') and it['kind'] == ch['kind'] and it['ref'] == ch['ref']

    @staticmethod
    def _my_verdict(it, t=None):
        """(status, decided, reason) of one change from the item that decided it; `t` replaces the item's time (the
        lock rule: the proposal was put aside when it was made)."""
        if it['status'] == 'published':
            return 'published', it['decided'], None
        return 'rejected', it['decided'] if t is None else t, reason_he(it['reason'], it['status'])

    def _my_status(self, pid, t, own, own_t, batch, items, mp, now):
        """(status, decided, reason) of one proposal of the caller: see my_proposals."""
        named = [it for it in items if pid in it['pids']]
        if not named and own in ('published', 'rejected'):
            return 'approved' if own == 'published' else 'rejected', own_t, None
        changes = self._my_changes(None, batch, *mp) if mp is not None else []
        used, gone, verdicts = set(), {}, []
        for state, ch in changes:
            if state == 'gone':
                # at the removal that was published after the proposal, else at the proposal's own time
                gone[ch['ref']] = max((it['decided'] for it in items if it['ref'] == ch['ref']
                                       and it['kind'] in MY_REMOVALS and it['status'] == 'published'
                                       and (it['decided'] or 0) >= t), default=t)
                continue
            match = [it for it in items if self._covers(it, ch)]
            mine = [it for it in match if pid in it['pids']]
            if mine:                                              # 1
                used.update(it['id'] for it in mine)
                if any(it['status'] not in MY_DONE for it in mine):
                    verdicts.append(('review', None, None))
                else:
                    verdicts.append(self._my_verdict(max(mine, key=lambda it: it['decided'] or 0)))
                continue
            colour = ch['kind'] == 'color'
            # a colour item holds the proposals of the 30 days before it was made; other items name every proposal
            # the scan still reads, so nothing older is left unnamed
            near = [it for it in match if not colour or it['created'] - PROPOSAL_DAYS * DAY_MS < t]
            after = sorted((it for it in near if it['status'] in MY_DONE and (it['decided'] or 0) >= t),
                           key=lambda it: it['decided'])
            if state == 'on_map':                                 # 2
                pub = [it for it in after if it['status'] == 'published']
                verdicts.append(('published', pub[0]['decided'] if pub else t, None))
            elif any(it['status'] not in MY_DONE for it in near):  # 4
                verdicts.append(('review', None, None))
            elif after:                                           # 5
                verdicts.append(self._my_verdict(after[0]))
            else:                                                 # 6, 7
                before = [it for it in match if it['status'] in MY_DONE and it['decided']]
                last = max(before, key=lambda it: it['decided'], default=None)
                if (last is not None and last['status'] != 'published'
                        and now - last['decided'] < LOCK_DAYS * DAY_MS
                        and t + PROPOSAL_DAYS * DAY_MS <= last['decided'] + LOCK_DAYS * DAY_MS):
                    verdicts.append(self._my_verdict(last, t))
                else:
                    verdicts.append(('review', None, None))
        # an item that names the proposal and matched no change read today (the map moved on) is a change of its
        # own. An open one on an object that is gone will never be published: 3
        rest = [it for it in named if it['id'] not in used]
        for it in rest:
            if it['status'] in MY_DONE:
                verdicts.append(self._my_verdict(it))
            elif it['ref'] in gone:
                verdicts.append(('rejected', gone[it['ref']], HE_GONE))
            else:
                verdicts.append(('review', None, None))
        for ref, when in gone.items():                            # 3, with no item at all
            if not any(it['ref'] == ref for it in rest):
                verdicts.append(('rejected', when, HE_GONE))
        if not verdicts or any(v[0] == 'review' for v in verdicts):
            return 'review', None, None
        pub = [v for v in verdicts if v[0] == 'published']
        rej = sorted((v for v in verdicts if v[0] != 'published'), key=lambda v: v[1] or 0)
        return ('partial' if pub and rej else 'approved' if pub else 'rejected',
                max((v[1] for v in verdicts if v[1]), default=None), rej[-1][2] if rej else None)

    # ------------------------------------------------------------------ the admin's decisions

    def act(self, iid, action, b, ip=None):
        with self.mf.lock:
            it = self.item(iid)
            site, st = it['site'], it['status']
            shown = b.get('shown')
            ev = dict(self.snapshot(it), shown=shown) if shown is not None else self.snapshot(it)
            out = {'ok': True}
            if action == 'approve':
                if it['kind'] not in PUBLISHABLE or st not in ('waiting', 'ready', 'approved'):
                    raise Err(409, 'bad_state')
                fix = self._fix(it, b.get('fix') or {})
                x = self.extra(iid)
                kind, change = self.build_change(it, x, fix)   # checks the colour and the line
                _, doc = self.v.current(site)
                self.v.apply(site, doc, kind, change)          # and that the change still applies to the map
                self.set_extra(iid, fix=fix or None, prev_status=st if st != 'approved' else x.get('prev_status'),
                               by='admin')
                if b.get('now'):
                    try:
                        out['version'] = self._publish(iid, 'admin')
                    except Err:                               # "the item stays as it was"
                        self.set_extra(iid, fix=x.get('fix'), prev_status=x.get('prev_status'), by=x.get('by'))
                        raise
                elif st != 'approved':
                    note = {'note': None} if it['note'] == 'publish_failed' else {}
                    self.set_item(iid, status='approved', decided=self.now(), **note)
                self.log_step(site, iid, 'approve', 'admin', {'now': bool(b.get('now')), 'fix': fix}, ev)
            elif action == 'unapprove':
                if st != 'approved':
                    raise Err(409, 'bad_state')
                x = self.extra(iid)
                back = x.get('prev_status') if x.get('prev_status') in ('waiting', 'ready') else 'ready'
                self.set_extra(iid, no_clock=1, by=None)     # the admin touched it: no more automatic approval
                self.set_item(iid, status=back, decided=None)
                self.log_step(site, iid, 'unapprove', 'admin', {'back_to': back}, ev)
            elif action == 'reject':
                if st not in ('waiting', 'ready', 'approved', 'unresolved'):
                    raise Err(409, 'bad_state')
                reason, text = b.get('reason'), ' '.join(str(b.get('text') or '').split())
                if reason not in REASONS:
                    raise Err(400, 'need_reason', 'בחרו סיבה')
                if reason == 'other' and not REASON_TEXT_MIN <= len(text) <= REASON_TEXT_MAX:
                    raise Err(400, 'need_reason_text', 'כתבו סיבה של 3 עד 200 תווים')
                now = self.now()
                self.set_extra(iid, reason=reason if reason != 'other' else 'other: ' + text, prev_status=st)
                self.set_item(iid, status='rejected', decided=now)
                for pid in it['evidence'].get('proposals') or []:
                    if isinstance(pid, str):
                        self.st.q("UPDATE proposals SET status='rejected' WHERE id=?", pid)
                        self.st.q('INSERT OR REPLACE INTO prop_decisions VALUES(?,?,?)', pid, 'rejected', now)
                self.log_step(site, iid, 'reject', 'admin', {'reason': reason, 'text': text or None}, ev)
            elif action == 'reopen':
                if st not in ('rejected', 'offpiste'):
                    raise Err(409, 'bad_state')
                for pid in it['evidence'].get('proposals') or []:
                    if isinstance(pid, str):
                        self.st.q("UPDATE proposals SET status='review' WHERE id=? AND status='rejected'", pid)
                        self.st.q("DELETE FROM prop_decisions WHERE proposal=? AND status='rejected'", pid)
                self.set_extra(iid, reason=None, undone=0, no_clock=1)
                self.set_item(iid, status='waiting', decided=None, ask_until=None)
                self.log_step(site, iid, 'reopen', 'admin', None, ev)
            elif action == 'undo':
                if st != 'published':
                    raise Err(409, 'bad_state')
                if b.get('now'):
                    out['version'] = self._undo(iid, 'admin')
                else:
                    if not self.extra(iid).get('version'):
                        raise Err(409, 'not_undoable')
                    self.set_extra(iid, undo_at=self.now())
                    self.log_step(site, iid, 'undo_at_night', 'admin', None, ev)
            elif action == 'ask':
                if not self._askable(it):
                    # spec 10, rule 18 has four texts only: a name, a point or a lift end has no question ("is it
                    # closed?" would be the wrong one), and a decided item asks nothing
                    raise Err(409, 'no_question', 'אין שאלה לסוג הזה')
                out['question'] = self._ask(it)
                self.log_step(site, iid, 'ask', 'admin', {'question': out['question']}, ev)
            else:
                raise Err(404, 'no_action')
            self.dirty = True
            self.st.admin_log(ip, 'queue %s %s' % (action, iid))
            return out

    def _fix(self, it, fix):
        """Spec 12, "אשר עם תיקון": a name of 1 to 40 characters, one of the three colours, a line inside the site."""
        out = {}
        if not isinstance(fix, dict):
            raise Err(400, 'bad_fix')
        if fix.get('name') not in (None, ''):
            name = ' '.join(str(fix['name']).split())
            if not 1 <= len(name) <= FIX_NAME_MAX or any(ord(c) < 32 for c in name):
                raise Err(400, 'bad_name', 'שם של 1 עד 40 תווים')
            out['name'] = name
        if fix.get('color') not in (None, ''):
            if fix['color'] not in COLOURS:
                raise Err(400, 'bad_color')
            out['color'] = fix['color']
        if fix.get('line') not in (None, '', []):
            line = fix['line']
            if isinstance(line, str):
                line = _parse_line(line)
            s = self.st.cat.by_id[it['site']]
            need = 2 if it['kind'] == 'new_run' else 1
            if (not isinstance(line, list) or len(line) < need or len(line) > 2000
                    or not all(isinstance(p, list) and len(p) >= 2 and all(mapfacts._num(v) for v in p[:2]) for p in line)):
                raise Err(400, 'bad_line', 'הקו לא תקין')
            line = [[round(float(p[0]), 6), round(float(p[1]), 6)] for p in line]
            if not all(s.at(p[0], p[1]) for p in line):
                raise Err(400, 'line_outside', 'הקו יוצא מגבול האתר')
            out['line'] = line
        if it['kind'] == 'new_run' and 'color' not in out:
            raise Err(400, 'need_color', 'בחרו צבע לפני האישור')
        return out

    def _ask(self, it):
        """"שאל גולשים": the question of the item's kind, opened now for the site (spec 10, rule 18 texts only)."""
        mf, site, ref, kind = self.mf, it['site'], it['ref'], it['kind']
        geo = mf.geo(site)
        if mf.st.one("SELECT 1 FROM questions WHERE site=? AND ref=? AND status IN ('open','waiting') AND "
                     '(ref!=? OR cand=?)', site, ref, 'off', it['id']):
            raise Err(409, 'asked', 'יש כבר שאלה פתוחה על הרכיב הזה')
        cond = {'window_min': mapfacts.WINDOW_MIN, 'ran_on': True, 'near_m': mapfacts.NEAR_M,
                'entry_m': mapfacts.ENTRY_M, 'lift_leads': [], 'weight2': 'ran_on', 'weight1': None}
        if kind == 'new_run':
            qid = mf._new_question(site, 'new_run', 'off', mapfacts.TEXT_NEW_RUN, cond, cand=it['id'], line=it['line'])
        elif kind == 'color' and geo is not None and ref in geo.runs:
            num = geo.runs[ref]['number']
            qid = mf._new_question(site, 'color', ref, mapfacts._rtl(mapfacts.TEXT_COLOUR % num, num), cond,
                                   cand=it['id'])
        elif geo is not None and (ref in geo.runs or ref in geo.lifts):
            text, cond = mf._question_payload_closed(geo, ref)
            qid = mf._new_question(site, 'closed', ref, text, cond)
        else:
            raise Err(409, 'no_question', 'אין שאלה לסוג הזה')
        n = mf.st.one("SELECT COUNT(*) FROM questions WHERE site=? AND status='open'", site)[0]
        if n >= mapfacts.OPEN_MAX:
            return qid                                      # waits for a free place, like every question (spec 12)
        now = self.now()
        mf.st.q("UPDATE questions SET status='open', opened=?, closes=? WHERE id=?", now,
                now + mapfacts.QUESTION_MIN * MIN_MS, qid)
        mf.changed(site)
        return qid

    def toggle_lock(self, b, ip=None):
        """"נעל ל-90 ימים", and the second press frees it."""
        with self.mf.lock:
            site = self.site(b.get('site')).id
            ref = str(b.get('ref') or '')[:80]
            if not ref or ref == 'off':
                raise Err(400, 'bad_ref')
            ref = sitegeo.canon_ref(ref) if ref.split(':')[0] in ('piste', 'lift', 'run', 'seg') else ref
            if not ref:
                raise Err(400, 'bad_ref')                    # 'piste:' and the like (map_locks.ref is NOT NULL)
            now = self.now()
            if self.locked_until(site, ref):
                self.st.q('DELETE FROM map_locks WHERE site=? AND ref=?', site, ref)
                until = None
            else:
                until = now + LOCK_DAYS * DAY_MS
                self.st.q('INSERT OR REPLACE INTO map_locks VALUES(?,?,?)', site, ref, until)
            self.log_step(site, b.get('item'), 'lock' if until else 'unlock', 'admin', {'ref': ref, 'until': until})
            self.st.admin_log(ip, 'lock %s %s' % (site, ref))
            self.dirty = True
            return {'ok': True, 'ref': ref, 'locked_until': until}

    def set_state(self, b, ip=None):
        """"קבע מצב": open, closed today or closed, with an end time from now up to 30 days ahead (closed today: up to
        the site's midnight). Until then it wins over the rules; then the rules decide again."""
        with self.mf.lock:
            s = self.site(b.get('site'))
            ref = sitegeo.canon_ref(b.get('ref'))
            geo = self.mf.geo(s.id)
            if ref is None or ref == 'off' or geo is None or (ref not in geo.runs and ref not in geo.lifts):
                raise Err(400, 'bad_ref')
            state = b.get('state')
            if state not in STATE_HE:
                raise Err(400, 'bad_state')
            now = self.now()
            until = b.get('until')
            if b.get('until_local'):
                until = self.local_to_ms(s, b['until_local'])
            if not isinstance(until, int) or isinstance(until, bool):
                raise Err(400, 'need_until', 'בחרו שעת סיום')
            midnight = self.mf.next_midnight(s, now)
            if not now < until <= now + STATE_MAX_DAYS * DAY_MS or (state == 'closed_today' and until > midnight):
                raise Err(400, 'bad_until', 'שעת הסיום מחוץ לטווח')
            ev = {'state': state, 'until': until}
            iid = b.get('item')
            it = self.item(str(iid)) if iid else None         # checked before anything is written
            if it is not None and it['site'] != s.id:
                raise Err(400, 'bad_item')
            with self.st.tx() as db:
                db.execute('INSERT OR REPLACE INTO ref_state VALUES(?,?,?,?,?,?,0,NULL)',
                           (s.id, ref, state, until, 'admin', now))
                db.execute('INSERT INTO ref_state_log VALUES(?,?,?,?,?,?,?)',
                           (s.id, ref, state, 'admin', now, 'admin', _js(ev)))
            if it is not None:
                if it['kind'] == 'unresolved' and it['status'] == 'unresolved' and it['ref'] == ref:
                    self.set_extra(iid, by='admin')
                    self.set_item(iid, status='published', decided=now)
                ev['item_evidence'] = it['evidence']
            self.log_step(s.id, iid, 'state', 'admin', {'ref': ref, 'state': state, 'until': until}, ev)
            self.st.admin_log(ip, 'state %s %s %s' % (s.id, ref, state))
            self.mf.changed(s.id)
            return {'ok': True}

    @staticmethod
    def local_to_ms(s, text):
        try:
            d = datetime.datetime.strptime(str(text)[:16], '%Y-%m-%dT%H:%M').replace(tzinfo=datetime.timezone.utc)
        except ValueError:
            raise Err(400, 'bad_until')
        t = int(d.timestamp() * 1000)
        # the offset in force at that moment (one more step for the days the summer time starts or ends)
        return t - s.utc_offset_min(t - s.utc_offset_min(t) * MIN_MS) * MIN_MS

    @staticmethod
    def ms_to_local(s, t):
        d = datetime.datetime.fromtimestamp(t / 1000 + s.utc_offset_min(t) * 60, datetime.timezone.utc)
        return d.strftime('%Y-%m-%dT%H:%M')

    # ------------------------------------------------------------------ what the admin screen reads

    def element_he(self, site, ref, doc=None):
        if ref == 'off':
            return 'דרך חדשה'
        geo = self.mf.geo(site)
        if geo is not None and ref in geo.runs:
            n = geo.runs[ref]['number']
            return mapfacts._rtl('מסלול %s' % n, n)
        if geo is not None and ref in geo.lifts:
            n = geo.lifts[ref]['name']
            return mapfacts._rtl('רכבל %s' % n, n)
        if doc is None:
            doc = self.v.current(site)[1] or {}
        o = (doc.get('objects') or {}).get(doc_id(ref)) or {}
        n = o.get('he') or o.get('name') or o.get('ref') or doc_id(ref)
        if n == doc_id(ref) and str(n).startswith('seg:'):
            return 'חלק מסלול בלי מספר'                  # decision 114: the piece has no number to show
        prefix = 'מסלול ' if ref.startswith('piste:') else 'רכבל ' if ref.startswith('lift:') else ''
        return mapfacts._rtl(prefix + str(n), n)

    def tag(self, it, x, now):
        """(text, css class) of the status tag of spec 12."""
        st = it['status']
        if st == 'published':
            if x.get('undo_at'):
                return 'יבוטל ב-03:00', 'warn'
            return ('פורסם לבד', 'pub') if x.get('by') == 'rules' else ('פורסם באישור', 'pub')
        if st == 'rejected':
            return ('בוטל אחרי פרסום', 'rej') if x.get('undone') else ('נדחה', 'rej')
        if st == 'offpiste':
            return 'גלישת שטח', 'rej'
        if st == 'approved':
            return 'אושר, יתפרסם ב-03:00', 'ok'
        if st == 'unresolved':
            return 'חשד שלא הוכרע', 'warn'
        if it['tag'] == 'returns':
            return 'חוזר אחרי דחייה', 'warn'
        if st == 'ready':
            if self.clock_runs(it, x):
                left = x['ready_at'] + SMALL_WAIT_MS - now
                h = max(1, int(math.ceil(left / HOUR_MS)))
                return 'יתפרסם לבד בעוד %d שעות' % h, 'warn' if left < HOUR_MS else 'ok'
            return 'מוכן לאישור', 'ok'
        return 'ממתין', 'wait'

    def clock_runs(self, it, x):
        return (it['status'] == 'ready' and x.get('size') == 'small' and x.get('ready_at') is not None
                and not x.get('no_clock') and it['tag'] != 'returns' and not self.locked_until(it['site'], it['ref']))

    def summary(self, it):
        """One line of evidence (spec 12: "סיכום ראיות בשורה אחת")."""
        k, ev = it['kind'], it['evidence']
        if k == 'new_run':
            s = '%d מקטעים ב-%d ימים' % (ev.get('segments', 0), ev.get('days', 0))
            if ev.get('weight'):
                s += ', משקל תשובות %d' % ev['weight']
            return s
        if k in ('remove_run', 'remove_lift') and 'active_days_without' in ev:
            return '%d ימים פעילים בלי מקטע' % ev['active_days_without']
        if k == 'color':
            s = '%d חשבונות הציעו %s' % (ev.get('accounts', 0), COLOUR_HE.get(ev.get('proposed'), ev.get('proposed')))
            if ev.get('weight'):
                s += ', משקל תשובות %d' % ev['weight']
            return s
        if k == 'unresolved':
            return '%d שאלות בלי הכרעה' % len(ev.get('questions') or [])
        s = '%d גולשים הציעו' % ev.get('accounts', 0)
        if k == 'name' and ev.get('proposed'):
            s = mapfacts._rtl('%s "%s"' % (s, ev['proposed']), ev['proposed'])
        if k == 'state' and ev.get('proposed'):
            st = str(ev['proposed']).lower()
            s += ' "%s"' % STATE_HE.get(st, st)
        if k == 'line':
            s += ', %d מקטעים מתאימים' % ev.get('segments', 0)
        return s

    def why(self, it, x):
        """"למה זה כאן": the rule and the numbers against the threshold."""
        k, ev = it['kind'], it['evidence']
        if it['note'] == 'not_enough_answers':
            return 'אין מספיק תשובות'
        if it['note'] == 'publish_failed':
            return 'הפרסום נכשל: השינוי כבר לא מתאים למפה'
        if k == 'new_run':
            r = '%d מקטעים מתוך %d, %d ימים עם 4 מקטעים ומעלה מתוך %d' % (
                ev.get('segments', 0), mapfacts.NEW_RUN_SEGMENTS, ev.get('busy_days', 0), mapfacts.NEW_RUN_BUSY_DAYS)
            if 'weight' in ev:
                r += '; משקל תשובות %d מתוך %d' % (ev.get('weight') or 0, mapfacts.DECIDE_WEIGHT)
            return r
        if k in ('remove_run', 'remove_lift') and 'active_days_without' in ev:
            return '%d ימים פעילים רצופים בלי מקטע מתוך %d' % (ev['active_days_without'], mapfacts.REMOVE_AFTER_DAYS)
        if k == 'color':
            r = '%d חשבונות מתוך %d' % (ev.get('accounts', 0), mapfacts.COLOUR_ACCOUNTS)
            if 'weight' in ev:
                r += '; משקל תשובות %d מתוך %d' % (ev.get('weight') or 0, mapfacts.DECIDE_WEIGHT)
            return r
        if k == 'unresolved':
            return 'שאלת סגירה נשלחה פעמיים ולא הוכרעה'
        r = '%d חשבונות מתוך %d' % (ev.get('accounts', 0), PROPOSERS)
        if k == 'line':
            r += ', או חשבון אחד ו-%d מקטעים מתאימים מתוך %d' % (ev.get('segments', 0), LINE_SEGMENTS)
        if it['tag'] == 'returns':
            r += '; חזר אחרי דחייה עם 6 חשבונות'
        if x.get('size') == 'small':
            r += '; שינוי קטן: מתפרסם לבד 48 שעות אחרי שהראיות הושלמו'
        elif x.get('size') == 'large':
            r += '; שינוי גדול: מתפרסם רק באישור'
        return r

    def row(self, it, now, doc=None):
        x = self.extra(it['id'])
        s = self.st.cat.by_id.get(it['site'])
        text, cls = self.tag(it, x, now)
        lk = self.locked_until(it['site'], it['ref']) if it['ref'] != 'off' else None
        return {'id': it['id'], 'kind': it['kind'], 'kind_he': KIND_HE.get(it['kind'], it['kind']),
                'site': it['site'], 'site_he': (s.he or s.en) if s else it['site'],
                'element': self.element_he(it['site'], it['ref'], doc), 'summary': self.summary(it),
                'age_h': max(0, (now - it['created']) // HOUR_MS), 'status': it['status'], 'tag': text,
                'tag_class': cls, 'locked_until': lk, 'updated': it['updated'], 'created': it['created']}

    def list(self, tab='pending', site=None, kind=None):
        now = self.now()
        tab = tab if tab in TABS else 'pending'
        kinds = FILTERS[kind][1] if kind in FILTERS else None
        counts = {}
        for t, sts in TABS.items():
            sql = 'SELECT COUNT(*) FROM map_queue WHERE status IN (%s)' % ','.join('?' * len(sts))
            args = list(sts)
            if site:
                sql += ' AND site=?'
                args.append(site)
            if kinds:
                sql += ' AND kind IN (%s)' % ','.join('?' * len(kinds))
                args += list(kinds)
            counts[t] = self.st.one(sql, *args)[0]
        sts = TABS[tab]
        sql = 'SELECT id FROM map_queue WHERE status IN (%s)' % ','.join('?' * len(sts))
        args = list(sts)
        if site:
            sql += ' AND site=?'
            args.append(site)
        if kinds:
            sql += ' AND kind IN (%s)' % ','.join('?' * len(kinds))
            args += list(kinds)
        items = [self.item(r[0]) for r in self.st.q(sql, *args)]
        rank = {'ready': 0, 'approved': 0, 'unresolved': 0, 'waiting': 1}
        if tab == 'pending':
            items.sort(key=lambda i: (rank.get(i['status'], 2), i['created'], i['id']))
        else:
            items.sort(key=lambda i: (-(i['decided'] or 0), i['id']))
        sites = sorted({r[0] for r in self.st.q('SELECT DISTINCT site FROM map_queue')})
        return {'t': now, 'tab': tab, 'counts': counts, 'items': [self.row(i, now) for i in items],
                'sites': [{'id': x, 'he': (self.st.cat.by_id[x].he or self.st.cat.by_id[x].en)}
                          for x in sites if x in self.st.cat.by_id],
                'filters': [{'key': k, 'he': v[0]} for k, v in FILTERS.items()],
                'reasons': [{'key': k, 'he': v} for k, v in REASONS.items()]}

    def detail(self, iid):
        with self.mf.lock:
            it = self.item(iid)
            x = self.extra(iid)
            now = self.now()
            site, ref = it['site'], it['ref']
            s = self.st.cat.by_id[site]
            v, doc = self.v.current(site)
            d = self.row(it, now, doc)
            d.update(ref=ref, note=it['note'], why=self.why(it, x), evidence=it['evidence'], color=it['color'],
                     suggested_color=it['evidence'].get('suggested_color') if it['kind'] == 'new_run' else None,
                     size=x.get('size'), fix=x.get('fix'), reason=x.get('reason'), version=x.get('version'),
                     decided=it['decided'], by=x.get('by'), line=it['line'])
            d['decided_local'] = self.ms_to_local(s, it['decided']) if it['decided'] else None
            d['proposals'] = self.proposals_card(it)
            d['answers'] = self.answers_card(it)
            d['segments'], d['per_day'] = self.segments_card(it, doc)
            d['others'] = [{'id': r[0], 'kind_he': KIND_HE.get(r[1], r[1]), 'status': r[2]} for r in self.st.q(
                "SELECT id, kind, status FROM map_queue WHERE site=? AND ref=? AND ref!='off' AND id!=? AND status IN "
                "('waiting','ready','approved','unresolved')", site, ref, iid)]
            st = self.st.one('SELECT state, until, by FROM ref_state WHERE site=? AND ref=?', site, ref)
            d['state'] = {'state': st[0], 'until': st[1], 'by': st[2]} if st else None
            d['geo'] = self.geometry(it, x, doc)
            d['can'] = self.actions(it, x)
            d['state_default_local'] = self.ms_to_local(s, self.mf.next_midnight(s, now))
            d['now_local'] = self.ms_to_local(s, now)
            d['log'] = [{'t_local': self.ms_to_local(s, r[0]), 'action': r[1], 'by': r[2]}
                        for r in self.st.q('SELECT t, action, by FROM queue_log WHERE item=? ORDER BY t, rowid', iid)]
            d['map_version'] = v
            return d

    def _askable(self, it):
        """"שאל גולשים": an item of a kind that has a question (spec 10, rule 18), still in "ממתינים"."""
        geo = self.mf.geo(it['site'])
        element = geo is not None and (it['ref'] in geo.runs or it['ref'] in geo.lifts)
        return it['status'] in ('waiting', 'ready', 'unresolved') and (
            it['kind'] in ('new_run', 'color')
            or element and it['kind'] in ('remove_run', 'remove_lift', 'unresolved', 'state'))

    def actions(self, it, x):
        st, k = it['status'], it['kind']
        geo = self.mf.geo(it['site'])
        element = geo is not None and (it['ref'] in geo.runs or it['ref'] in geo.lifts)
        has_q = bool(self.st.one("SELECT 1 FROM questions WHERE site=? AND ref=? AND status IN ('open','waiting') "
                                 'AND (ref!=? OR cand=?)', it['site'], it['ref'], 'off', it['id']))
        askable = self._askable(it)
        can = []
        if st in ('waiting', 'ready') and k in PUBLISHABLE:
            can += ['approve', 'reject']
            if k in ('new_run', 'color', 'name', 'line', 'move'):
                can.append('fix')
        if st == 'approved':
            can += ['unapprove', 'reject', 'approve']
        if st == 'unresolved':
            can += ['reject']
        if st in ('waiting', 'ready', 'unresolved') and askable and not has_q:
            can.append('ask')
        if st in ('waiting', 'ready', 'approved', 'unresolved') and element:
            can.append('state')
        if it['ref'] != 'off' and st in ('waiting', 'ready', 'approved', 'unresolved'):
            can.append('lock')
        if st == 'published' and x.get('version') and not x.get('undo_at'):
            can.append('undo')
        if st in ('rejected', 'offpiste') and not x.get('undone'):
            can.append('reopen')
        return can

    def proposals_card(self, it):
        """"הצעות של גולשים": the words of each proposal, "גולש א׳", "גולש ב׳" (lettered anew in every item), the date.
        No account id or display name leaves the server."""
        pids = [p for p in it['evidence'].get('proposals') or [] if isinstance(p, str)]
        if not pids:
            return []
        rows = self.st.q('SELECT id, account, say, t, site FROM proposals WHERE id IN (%s) ORDER BY t, rowid'
                         % ','.join('?' * len(pids)), *pids)
        s = self.st.cat.by_id.get(it['site'])
        letters, out = {}, []
        for _, acc, say, t, _ in rows:
            if acc not in letters:
                n = len(letters)
                letters[acc] = ('גולש %s׳' % LETTERS[n]) if n < len(LETTERS) else 'גולש %d' % (n + 1)
            out.append({'who': letters[acc], 'say': say, 'date': self.ms_to_local(s, t)[:10] if s else ''})
        return out

    def answers_card(self, it):
        """"תשובות": the question's words, how many answered each answer, the total weight and the share. No identity."""
        if it['kind'] in ('new_run', 'color'):
            qs = self.st.q('SELECT id, kind, text_he, day, status FROM questions WHERE cand=? ORDER BY created',
                           it['id'])
        elif it['ref'] != 'off':
            qs = self.st.q("SELECT id, kind, text_he, day, status FROM questions WHERE site=? AND ref=? AND "
                           "kind='closed' AND created>=? ORDER BY created", it['site'], it['ref'],
                           it['created'] - 2 * DAY_MS)
        else:
            qs = []
        out = []
        for qid, kind, text, day, status in qs:
            he = dict(mapfacts.ANSWERS[kind])
            per = {}
            for a, w in self.st.q('SELECT answer, weight FROM answers WHERE question=?', qid):
                c = per.setdefault(a, {'key': a, 'he': he.get(a, a), 'count': 0, 'weight': 0})
                c['count'] += 1
                c['weight'] += 0 if a == 'unknown' else int(w)
            best, w, total = mapfacts.tally(self.st.q('SELECT answer, weight FROM answers WHERE question=?', qid))
            top = max(w.values()) if w else 0
            out.append({'text': text, 'day': day, 'status': status, 'answers': list(per.values()), 'total': total,
                        'pct': int(round(100.0 * top / total)) if total else 0, 'decided': best})
        return out

    def segments_card(self, it, doc):
        """Segment lines (date only, in a new random order, site metres) and the count per day."""
        import secrets as _secrets
        if doc is None:
            return [], {}
        site, ref, k = it['site'], it['ref'], it['kind']
        s = self.st.cat.by_id[site]
        today = self.mf.local(s, self.now())[0]
        lat0, lon0 = (float(v) for v in doc['frame']['origin_ll'])
        kx = 111320.0 * math.cos(math.radians(lat0))

        def flat(line):
            return [[int(round((p[1] - lon0) * kx)), int(round((p[0] - lat0) * 111200.0))] for p in line]
        out, per = [], {}
        if k == 'new_run' and it['line']:
            rep = [((p[1] - lon0) * kx, (p[0] - lat0) * 111200.0) for p in it['line']]
            since = mapfacts._day_add(today, -mapfacts.NEW_RUN_DAYS - 1)
            for day, line in self.st.q("SELECT day, line FROM segments WHERE site=? AND ref='off' AND kind='run' AND "
                                       'day>=?', site, since):
                P = flat(json.loads(line))
                if sitegeo.same_way(P, rep):
                    out.append({'d': day, 'p': P})
                    per[day] = per.get(day, 0) + 1
        elif ref.startswith('piste:') or ref.startswith('lift:'):
            since = mapfacts._day_add(today, -max(LINE_SEGMENT_DAYS, 30))
            for day, line in self.st.q('SELECT day, line FROM segments WHERE site=? AND ref=? AND day>=?', site, ref,
                                       since):
                out.append({'d': day, 'p': flat(json.loads(line))})
            for day, n in self.st.q('SELECT day, n FROM seg_day WHERE site=? AND ref=? AND day>=?', site, ref, since):
                per[day] = n
        _secrets.SystemRandom().shuffle(out)
        return out[:SEGMENTS_SHOWN_MAX], dict(sorted(per.items()))

    def base_geometry(self, site, v, doc):
        c = self._geom_cache.get(site)
        if c and c[0] == v:
            return c[1]
        s = self.st.cat.by_id[site]
        outline = []
        for P in s.polys:
            outline.append([to_doc(doc, s.lat + y / M_PER_DEG, s.lon + x / s.kx) for x, y in P])
        runs, lifts = [], []
        for oid, o in (doc.get('objects') or {}).items():
            if not isinstance(o, dict) or o.get('deleted') or o.get('gone'):
                continue
            if o.get('kind') == 'run':
                runs += [sg['line'] for sg in o.get('segs') or [] if len(sg.get('line') or []) >= 2]
            elif o.get('kind') == 'seg' and len(o.get('line') or []) >= 2:
                runs.append(o['line'])
            elif o.get('kind') == 'lift' and (o.get('props') or {}).get('state') != 'removed':
                lifts += [sc['line'] for sc in o.get('sections') or [] if len(sc.get('line') or []) >= 2]
        g = {'outline': outline, 'runs': runs, 'lifts': lifts}
        self._geom_cache[site] = (v, g)
        return g

    @staticmethod
    def element_geom(doc, oid):
        o = (doc.get('objects') or {}).get(oid) if doc else None
        if not o or o.get('deleted') or o.get('gone'):
            return {'lines': [], 'points': []}
        if o.get('kind') == 'run':
            return {'lines': [sg['line'] for sg in o.get('segs') or []], 'points': []}
        if o.get('kind') == 'seg':
            return {'lines': [o.get('line') or []], 'points': []}
        if o.get('kind') == 'lift':
            return {'lines': [sc['line'] for sc in o.get('sections') or []], 'points': []}
        if o.get('at'):
            return {'lines': [], 'points': [o['at']]}
        return {'lines': [], 'points': []}

    def geometry(self, it, x, doc):
        """The map of the item: the site, and the element before and after the change ("לפני ואחרי")."""
        if doc is None:
            return None
        v = self.v.version(it['site'])
        g = dict(self.base_geometry(it['site'], v, doc))
        oid = doc_id(it['ref']) if it['ref'] != 'off' else None
        before = self.element_geom(doc, oid) if oid else {'lines': [], 'points': []}
        after = before
        try:
            fix = x.get('fix') or ({'color': it['evidence'].get('suggested_color') or 'red'}
                                   if it['kind'] == 'new_run' else {})
            kind, change = self.build_change(it, x, fix)
            new = self.v.apply(it['site'], doc, kind, change)
            nid = change['id'] if kind == 'insert' else oid or (change.get('res') or [{}])[0].get('u')
            after = self.element_geom(new, nid)
        except Exception:                                     # noqa: BLE001 - no "after" for this item
            after = before
        g.update(before=before, after=after)
        return g

    # ------------------------------------------------------------------ HTTP

    def install(self, app):
        r = app.route
        r('GET', r'/v1/site/(?P<site>[0-9a-f]{12})/map', self.h_map, auth='quiet')
        r('GET', r'/v1/me/proposals', self.h_mine)
        r('GET', r'/admin/queue', self.h_page, auth=None)
        r('GET', r'/admin/api/queue', self.h_list, auth='admin')
        r('GET', r'/admin/api/queue/(?P<iid>[0-9a-f]{16})', self.h_detail, auth='admin')
        r('POST', r'/admin/api/queue/(?P<iid>[0-9a-f]{16})/(?P<action>[a-z]{2,12})', self.h_act, auth='admin')
        r('POST', r'/admin/api/lock', self.h_lock, auth='admin')
        r('POST', r'/admin/api/state', self.h_state, auth='admin')

    def h_map(self, rq, site):
        self.site(site)
        body = dumps(self.v.answer(site, rq.query.get('version'))).encode('utf-8')
        headers = {'Content-Type': 'application/json; charset=utf-8'}
        if len(body) > GZIP_FROM and 'gzip' in (rq.headers.get('Accept-Encoding') or ''):
            body = gzip.compress(body, 6)          # a whole doc is ~150 KB, ~40 KB packed (phones on cellular)
            headers.update({'Content-Encoding': 'gzip', 'Vary': 'Accept-Encoding'})
        return 200, body, headers

    def h_mine(self, rq):
        return 200, self.my_proposals(rq.aid)

    def h_page(self, rq):
        html = admin_html.QUEUE_HTML if self.admin is not None and self.admin.check(rq.cookie('adm')) else \
            admin_html.LOGIN_HTML.replace('%ERR%', '')
        return 200, html.encode('utf-8'), {'Content-Type': 'text/html; charset=utf-8'}

    def h_list(self, rq):
        site = rq.query.get('site') or None
        if site and site not in self.st.cat.by_id:
            site = None
        with self.mf.lock:
            return 200, self.list(rq.query.get('tab') or 'pending', site, rq.query.get('kind') or None)

    def h_detail(self, rq, iid):
        return 200, self.detail(iid)

    def h_act(self, rq, iid, action):
        return 200, self.act(iid, action, rq.json(), rq.ip)

    def h_lock(self, rq):
        return 200, self.toggle_lock(rq.json(), rq.ip)

    def h_state(self, rq):
        return 200, self.set_state(rq.json(), rq.ip)


def _mean_dist(line, to):
    """The mean distance of a line's points every 10 m from another line. A lift end moved by less than the 25 m of
    "the same way" leaves the old line "the same way" too, so a segment counts for the move only when it is nearer
    the proposed line than the line on the map."""
    pts = sitegeo.samples(line)
    return sum(sitegeo.dist_to_line(p, to) for p in pts) / len(pts) if pts else float('inf')


def _parse_line(text):
    """A line typed in the admin screen: JSON [[lat, lon], ...] or one "lat, lon" pair per line."""
    text = str(text).strip()
    if text.startswith('['):
        try:
            return json.loads(text)
        except ValueError:
            raise Err(400, 'bad_line', 'הקו לא תקין')
    out = []
    for ln in text.splitlines():
        ln = ln.strip()
        if not ln:
            continue
        try:
            a, b = ln.replace(';', ',').split(',')[:2]
            out.append([float(a), float(b)])
        except ValueError:
            raise Err(400, 'bad_line', 'הקו לא תקין')
    return out
