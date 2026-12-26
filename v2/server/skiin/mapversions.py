"""Map versions per site (spec 12, "מתי שינוי מתפרסם לכל המשתמשים", and "גרסאות מפה ושינויים שפורסמו" in "הנתונים
שהשרת שומר": every version, every change, its evidence and who decided, kept without a time limit).

Version 1 is the site doc the app ships: v2/app/src/main/assets/maps/<site>.doc.json, else the doc tools/sitedoc
reads (app/src/main/assets/sitedoc), the same files skiin/sitegeo.py reads. Every published change makes the next
version. A change is one of:

- "ops": a stored batch in the format of the map-edit flow ({batch, base_rev, ops, res}, tools/sitedoc/batch_schema)
  that tools/sitedoc/ops.py applies as a crowd batch (fold with live=False: res holds the resolved points and the
  minted u: ids, so the phone's core DocOps replays it to the same document);
- "insert": an object the edit ops cannot make yet (a new run from the queue: ops rules.json has add_not_yet
  lift/run), written into the doc directly;
- "undo": a published change taken back. The doc is rebuilt from version 1 without it.

GET /v1/site/<site>/map?version=N answers {same: true}, the "ops" changes since N, or the whole doc when the list
is too long, when N is unknown, or when an "insert" or "undo" lies after N (neither can be replayed as ops).

Every version keeps the whole doc it makes (zlib), so the whole doc of any version is at hand and "בטל שינוי" is
always possible (spec 12: previous versions are kept without a time limit)."""
import copy
import hashlib
import json
import os
import threading
import zlib

from . import sitegeo
from .store import Err

MAP_CHANGES_MAX = 50        # contract (5): more changes since the phone's version than this -> the whole doc
                            # (a nightly update has a few; a phone that skipped a season takes the doc)

SCHEMA = """
CREATE TABLE IF NOT EXISTS map_versions(
  site TEXT NOT NULL, v INTEGER NOT NULL, t INTEGER NOT NULL, kind TEXT NOT NULL, item TEXT, by TEXT NOT NULL,
  change TEXT, doc BLOB, sha1 TEXT, undoes INTEGER, undone_by INTEGER, evidence TEXT, PRIMARY KEY(site, v));
"""
# kind: base (v 1: no doc stored, sha1 of the shipped doc), ops, insert, undo. by: base, rules, admin.


def _js(v):
    return json.dumps(v, ensure_ascii=False, separators=(',', ':'))


def _pack(doc):
    return zlib.compress(_js(doc).encode('utf-8'), 6)


def _unpack(b):
    return json.loads(zlib.decompress(b).decode('utf-8'))


def load_base(site):
    """The doc of version 1, or None (no map for this site). Read where skiin/sitegeo.py reads it."""
    if not isinstance(site, str) or len(site) != 12 or any(c not in '0123456789abcdef' for c in site):
        return None
    p = os.path.join(sitegeo.MAPS, site + '.doc.json')
    if os.path.exists(p):
        with open(p, encoding='utf-8') as fh:
            return json.load(fh)
    ops = sitegeo._sdops()
    if ops is None:
        return None
    try:
        return ops.load_doc(site)
    except (OSError, ValueError):
        return None


def load_heights(site):
    ops = sitegeo._sdops()
    if ops is None:
        return None
    hp = os.path.join(sitegeo.MAPS, site + '.heights.json')
    try:
        if os.path.exists(hp):
            with open(hp, encoding='utf-8') as fh:
                return ops.Heights(json.load(fh))
        return ops.load_heights(site)
    except (OSError, ValueError, KeyError):
        return None


class Versions:
    def __init__(self, store, log=print):
        self.st, self.log = store, log
        store.db.executescript(SCHEMA)
        self.lock = threading.RLock()
        self._base, self._heights, self._cur = {}, {}, {}     # site -> base doc / heights / (v, doc, json text)

    # ------------------------------------------------------------------ reading

    def ops(self):
        o = sitegeo._sdops()
        if o is None:
            raise Err(503, 'no_tools')                    # tools/sitedoc is missing on this host
        return o

    def base(self, site):
        with self.lock:
            if site not in self._base:
                self._base[site] = load_base(site)
            return self._base[site]

    def heights(self, site):
        with self.lock:
            if site not in self._heights:
                self._heights[site] = load_heights(site)
            return self._heights[site]

    def ctx(self, site):
        """The context a published batch is replayed in: the phone's profile and the ground heights."""
        ops = self.ops()
        c = ops.Ctx({'profile': 'phone'}, heights=False)
        c.heights = self.heights(site)
        return c

    def version(self, site):
        """The published version: the highest v, else 1 for a site that has a map (the shipped doc), else 0."""
        r = self.st.one('SELECT MAX(v) FROM map_versions WHERE site=?', site)
        if r and r[0] is not None:
            return int(r[0])
        return 1 if self.base(site) is not None else 0

    def published(self, site):
        """True when the site has a version after the shipped doc."""
        return self.version(site) > 1

    def current(self, site):
        """(version, doc) of the published map. The doc is shared: copy it before changing it."""
        with self.lock:
            v = self.version(site)
            c = self._cur.get(site)
            if c and c[0] == v:
                return c[0], c[1]
            if v <= 1:
                doc = self.base(site)
                if doc is None:
                    return 0, None
            else:
                doc = _unpack(self.st.one('SELECT doc FROM map_versions WHERE site=? AND v=?', site, v)[0])
            self._cur[site] = (v, doc, None)
            return v, doc

    def current_text(self, site):
        with self.lock:
            v, doc = self.current(site)
            c = self._cur.get(site)
            if c and c[2] is None and doc is not None:
                c = self._cur[site] = (v, doc, _js(doc))
            return v, doc, (c[2] if c else None)

    def rows(self, site):
        keys = ('v', 't', 'kind', 'item', 'by', 'change', 'undoes', 'undone_by', 'evidence')
        out = []
        for r in self.st.q('SELECT v, t, kind, item, by, change, undoes, undone_by, evidence FROM map_versions '
                           'WHERE site=? ORDER BY v', site):
            d = dict(zip(keys, r))
            d['change'] = json.loads(d['change']) if d['change'] else None
            d['evidence'] = json.loads(d['evidence']) if d['evidence'] else None
            out.append(d)
        return out

    # ------------------------------------------------------------------ changing

    def apply(self, site, doc, kind, change):
        """The doc after one change (a new object; doc is not changed). Err 409 publish_failed when it does not apply."""
        if kind == 'ops':
            ops = self.ops()
            st2, _, errs, orph = ops.apply_batch(doc, change, self.ctx(site), [], live=False)
            if errs or orph:
                raise _Fail('publish_failed', errs or orph)
            return st2
        if kind == 'insert':
            oid, obj = change['id'], change['object']
            if oid in (doc.get('objects') or {}):
                raise _Fail('publish_failed', [{'code': 'BATCH', 'msg': '%s exists already' % oid}])
            out = copy.deepcopy(doc)
            out['objects'][oid] = copy.deepcopy(obj)
            return out
        raise _Fail('publish_failed', [{'code': 'KIND', 'msg': kind}])

    def base_sha(self, site):
        """The sha1 of the doc the app ships now (None without a map)."""
        with self.lock:
            key = ('sha', site)
            if key not in self._base:
                b = self.base(site)
                self._base[key] = hashlib.sha1(_js(b).encode('utf-8')).hexdigest() if b is not None else None
            return self._base[key]

    def stored_base(self, site):
        """Version 1 as it was when the first change was published: an app release that ships a new doc must not
        change what an undo rebuilds from. Falls back to the shipped doc (a row written before the doc was kept)."""
        r = self.st.one("SELECT doc FROM map_versions WHERE site=? AND v=1 AND kind='base'", site)
        if r and r[0]:
            return _unpack(r[0])
        return self.base(site)

    def _ensure_base(self, site, now):
        if not self.st.one('SELECT 1 FROM map_versions WHERE site=?', site):
            base = self.base(site)
            if base is None:
                raise Err(404, 'no_map')
            self.st.q('INSERT INTO map_versions VALUES(?,?,?,?,NULL,?,NULL,?,?,NULL,NULL,NULL)',
                      site, 1, now, 'base', 'base', _pack(base), self.base_sha(site))

    def publish(self, site, kind, change, item, by, evidence, now):
        """A new version with one change. Returns the new version number."""
        with self.lock:
            self._ensure_base(site, now)
            v0, doc = self.current(site)
            v = v0 + 1
            if kind == 'ops':
                change = dict(change, v=1, batch='pub-%s-%d' % (site, v), site=site, base_rev=int(doc.get('rev') or 1))
            new = self.apply(site, doc, kind, change)
            self.st.q('INSERT INTO map_versions VALUES(?,?,?,?,?,?,?,?,NULL,NULL,NULL,?)', site, v, now, kind, item, by,
                      _js(change), _pack(new), _js(evidence))
            self._cur[site] = (v, new, None)
            return v

    def undo(self, site, target, item, by, evidence, now):
        """A new version without the change of version [target]: the doc is rebuilt from version 1. A later change
        that no longer applies without it is left out too, and named in the version's evidence."""
        with self.lock:
            r = self.st.one('SELECT kind, undone_by FROM map_versions WHERE site=? AND v=?', site, target)
            if not r or r[0] not in ('ops', 'insert') or r[1] is not None:
                raise Err(409, 'not_undoable')
            doc = self.stored_base(site)
            if doc is None:
                raise Err(404, 'no_map')
            skipped = []
            for x in self.rows(site):
                if x['kind'] not in ('ops', 'insert') or x['undone_by'] is not None or x['v'] == target:
                    continue
                try:
                    doc = self.apply(site, doc, x['kind'], x['change'])
                except _Fail:
                    skipped.append(x['v'])
            v = self.version(site) + 1
            ev = dict(evidence or {}, skipped=skipped)
            self.st.q('INSERT INTO map_versions VALUES(?,?,?,?,?,?,NULL,?,NULL,?,NULL,?)', site, v, now, 'undo', item, by,
                      _pack(doc), target, _js(ev))
            # a later change that no longer applies is gone from the map as well: marked undone by this version too,
            # so a later rebuild does not bring it back half-way (its item is closed by the caller)
            for sv in [target] + skipped:
                self.st.q('UPDATE map_versions SET undone_by=? WHERE site=? AND v=?', v, site, sv)
            self._cur[site] = (v, doc, None)
            return v

    # ------------------------------------------------------------------ (5) GET /v1/site/<site>/map?version=N

    def answer(self, site, raw_n):
        v, doc, text = self.current_text(site)
        if doc is None:
            raise Err(404, 'no_map')
        try:
            n = int(str(raw_n).strip())
        except (TypeError, ValueError):
            n = None
        if n == v:
            return {'site': site, 'version': v, 'same': True}
        full = {'site': site, 'version': v, 'full': _Raw(text)}
        if n is None or n < 1 or n > v:
            return full
        if n == 1:
            # "version 1" is the doc the phone's app shipped. When this server's version 1 was another shipped doc
            # (an app release changed it after the first publish) the changes were made on that one: the whole doc
            r = self.st.one("SELECT sha1 FROM map_versions WHERE site=? AND v=1 AND kind='base'", site)
            if r and r[0] and r[0] != self.base_sha(site):
                return full
        rows = self.st.q('SELECT v, kind, change FROM map_versions WHERE site=? AND v>? AND v<=? ORDER BY v',
                         site, n, v)
        if len(rows) != v - n or len(rows) > MAP_CHANGES_MAX or any(k != 'ops' for _, k, _ in rows):
            return full
        changes = []
        for vv, _, ch in rows:
            c = json.loads(ch)
            changes.append({'v': vv, 'batch': c.get('batch'), 'base_rev': c.get('base_rev'), 'ops': c.get('ops', []),
                            'res': c.get('res', [])})
        return {'site': site, 'version': v, 'changes': changes, 'count': len(changes)}


class _Fail(Err):
    def __init__(self, code, errors):
        super().__init__(409, code, 'ההכרעה לא נשמרה. נסה שוב')
        self.errors = errors


class _Raw:
    """JSON text put into an answer as it is (the whole doc is not parsed and written again on every request)."""

    def __init__(self, text):
        self.text = text


def dumps(body):
    """json.dumps that writes a _Raw as its text."""
    if isinstance(body, dict) and any(isinstance(v, _Raw) for v in body.values()):
        parts = []
        for k, v in body.items():
            parts.append('%s:%s' % (_js(k), v.text if isinstance(v, _Raw) else _js(v)))
        return '{' + ','.join(parts) + '}'
    return _js(body)


class PubGeos(sitegeo.Geos):
    """skiin/sitegeo.py's Geos, but a site with published versions is read from its current published doc, so the
    map rules of skiin/mapfacts.py see a new run, a removal or a new colour once it is published."""

    def __init__(self, versions):
        super().__init__()
        self.versions = versions

    def get(self, site):
        with self.lock:
            if site not in self.cache:
                try:
                    if self.versions.published(site):
                        _, doc = self.versions.current(site)
                        self.cache[site] = sitegeo.Geo(site, doc, self.versions.heights(site))
                    else:
                        self.cache[site] = sitegeo._load(site)
                except Exception as e:                # noqa: BLE001 - a broken doc: the rules skip the site
                    self.versions.log('sitegeo: %s: %s: %s' % (site, type(e).__name__, e))
                    self.cache[site] = None
            return self.cache[site]
