"""Lift closing times (spec 04: "מצב ושעות פעילות של רכבלים" come from the server; "רכבל D1 נסגר ב-16:00";
decision 113: the core's "arrival later than the closing" had no data until now).

Per site the admin sets a default last ride ("*") and overrides per lift, on the hours page (/admin/hours). They go
into the site state (GET /v1/site/<site>/state and the site channel, skiin/mapfacts.py) as

    "hours": {"*": "16:30", "lift:lift:a1": "16:00"}

refs spelled as decision 94 ("lift:" + the doc id), times "HH:MM" on the site's clock (decision 71: the same day and
zone as the rest of the site state, skiin/sites.py). A lift without its own time closes at "*". "hours" is left out
when nothing is known, and a lift is left out when neither it nor "*" has a time: the phone then shows no closing
warning. A change is sent on the site channel at once, so it arrives "with the site state" (spec 04).

One time per lift for every day of the season: not in the spec (OSM's opening_hours can say more; the admin sets
what the lifts post today)."""
import json
import re

from . import sitegeo
from .store import Err

HHMM = re.compile(r'^([01]\d|2[0-3]):[0-5]\d$')
MAX_REFS = 400               # not in the spec: more than any site has lifts (the biggest docs have ~200)
DEFAULT = '*'

# Times found in the OSM extracts (v2/tools/build_map_packs.py --scan-hours), checked by hand. Written once per site
# (site_hours_seeded): the admin may change or delete them afterwards and they do not come back. Only Ischgl's
# extract has aerialway opening_hours; its Fimbabahn, Flimjochbahn and Flimsattelbahn hours are marked as summer 2018
# hours and are left out. Silvrettabahn A1: bottom station, OSM node 247908090, "Mo-Su 08:30-16:00".
SEED = {
    '3e67d6a45d39': {'lift:lift:a1': '16:00'},
}

SCHEMA = """
CREATE TABLE IF NOT EXISTS site_hours(site TEXT NOT NULL, ref TEXT NOT NULL, hhmm TEXT NOT NULL, by TEXT NOT NULL,
  t INTEGER NOT NULL, PRIMARY KEY(site, ref));
CREATE TABLE IF NOT EXISTS site_hours_seeded(site TEXT PRIMARY KEY, t INTEGER NOT NULL);
CREATE TABLE IF NOT EXISTS site_hours_log(site TEXT NOT NULL, t INTEGER NOT NULL, by TEXT NOT NULL, hours TEXT NOT NULL);
"""
# by: admin or osm (the seed). site_hours_log holds the whole set after every change, kept like the state history.


def _js(v):
    return json.dumps(v, ensure_ascii=False, separators=(',', ':'), sort_keys=True)


class Hours:
    def __init__(self, store, mf, maps=None, admin=None, log=print):
        self.st, self.mf, self.maps, self.admin, self.log = store, mf, maps, admin, log
        store.db.executescript(SCHEMA)
        self._seed()
        mf.hours_of = self.of                    # the site state carries the hours

    def _seed(self):
        now = self.st.clock()
        for site, hours in SEED.items():
            with self.st.tx() as db:
                if db.execute('SELECT 1 FROM site_hours_seeded WHERE site=?', (site,)).fetchone():
                    continue
                for ref, hhmm in hours.items():
                    db.execute('INSERT OR IGNORE INTO site_hours VALUES(?,?,?,?,?)', (site, ref, hhmm, 'osm', now))
                db.execute('INSERT INTO site_hours_seeded VALUES(?,?)', (site, now))

    def stored(self, site):
        return {ref: hhmm for ref, hhmm in self.st.q('SELECT ref, hhmm FROM site_hours WHERE site=?', site)}

    def of(self, site):
        """The "hours" of the site state: "*" and the lifts of the current (published) map, or {} when unknown."""
        h = self.stored(site)
        if not h:
            return {}
        geo = self.mf.geo(site)
        lifts = geo.lifts if geo is not None else {}
        return {k: v for k, v in sorted(h.items()) if k == DEFAULT or k in lifts}

    def set(self, site_id, hours, ip=None):
        """Replaces the whole set of a site. A ref with "" or null is removed."""
        s = self.mf.site(site_id)
        if not isinstance(hours, dict) or len(hours) > MAX_REFS:
            raise Err(400, 'bad_hours')
        geo = self.mf.geo(s.id)
        out = {}
        for raw, v in hours.items():
            if v is None or (isinstance(v, str) and not v.strip()):
                continue
            ref = DEFAULT if raw == DEFAULT else sitegeo.canon_ref(raw)
            if ref is None or (ref != DEFAULT and (geo is None or ref not in geo.lifts)):
                raise Err(400, 'bad_ref', 'אין רכבל כזה במפה')
            if not isinstance(v, str) or not HHMM.match(v.strip()):
                raise Err(400, 'bad_time', 'השעה צריכה להיות בצורה 16:30')
            out[ref] = v.strip()
        now = self.st.clock()
        with self.st.tx() as db:
            db.execute('DELETE FROM site_hours WHERE site=?', (s.id,))
            for ref, hhmm in out.items():
                db.execute('INSERT INTO site_hours VALUES(?,?,?,?,?)', (s.id, ref, hhmm, 'admin', now))
            db.execute('INSERT OR IGNORE INTO site_hours_seeded VALUES(?,?)', (s.id, now))
            db.execute('INSERT INTO site_hours_log VALUES(?,?,?,?)', (s.id, now, 'admin', _js(out)))
        self.st.admin_log(ip, 'hours %s' % s.id)
        self.mf.changed(s.id)                     # on the site channel at once
        return {'ok': True, 'hours': self.of(s.id)}

    # ------------------------------------------------------------------ what the hours page reads

    def site_list(self):
        """The sites the page offers: those with a map pack, and any other that has hours already."""
        ids = set(self.maps.sites) if self.maps is not None else set()
        ids |= {r[0] for r in self.st.q('SELECT DISTINCT site FROM site_hours')}
        out = []
        for sid in ids:
            s = self.st.cat.by_id.get(sid)
            if s is not None:
                out.append({'id': sid, 'he': s.he or s.en, 'en': s.en, 'country': s.cc[0] if s.cc else ''})
        n = dict(self.st.q('SELECT site, COUNT(*) FROM site_hours GROUP BY site'))
        for x in out:
            x['n'] = n.get(x['id'], 0)
        return {'sites': sorted(out, key=lambda x: (x['country'], x['he']))}

    def site_detail(self, site_id):
        s = self.mf.site(site_id)
        geo = self.mf.geo(s.id)
        lifts = []
        if geo is not None:
            for ref, li in geo.lifts.items():
                lifts.append({'ref': ref, 'name': str(li['name'])})
        lifts.sort(key=lambda x: (len(x['name']), x['name']))
        return {'site': s.id, 'he': s.he or s.en, 'hours': self.stored(s.id), 'lifts': lifts}

    # ------------------------------------------------------------------ HTTP

    def install(self, app):
        r = app.route
        r('GET', r'/admin/hours', self.h_page, auth=None)
        r('GET', r'/admin/api/hours', self.h_sites, auth='admin')
        r('GET', r'/admin/api/hours/(?P<site>[0-9a-f]{12})', self.h_site, auth='admin')
        r('POST', r'/admin/api/hours/(?P<site>[0-9a-f]{12})', self.h_set, auth='admin')

    def h_page(self, rq):
        from . import admin as admin_html
        ok = self.admin is not None and self.admin.check(rq.cookie('adm'))
        html = admin_html.HOURS_HTML if ok else admin_html.LOGIN_HTML.replace('%ERR%', '')
        return 200, html.encode('utf-8'), {'Content-Type': 'text/html; charset=utf-8'}

    def h_sites(self, rq):
        return 200, self.site_list()

    def h_site(self, rq, site):
        return 200, self.site_detail(site)

    def h_set(self, rq, site):
        return 200, self.set(site, rq.json().get('hours'), rq.ip)
