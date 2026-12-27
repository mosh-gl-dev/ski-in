"""Map downloads per country (/v1/maps), over real HTTP, on the packs in v2/server/data/maps (public OSM-derived
data, built by v2/tools/build_map_packs.py).

    python -I -X utf8 -m unittest discover -s v2/server/tests -v
"""
import gzip
import hashlib
import json
import os
import secrets
import unittest

import test_server as ts
from skiin import maps as maps_mod

ISCHGL = ts.ISCHGL
ROOT = os.path.dirname(os.path.dirname(ts.SERVER))
SHIPPED_DOC = os.path.join(ROOT, 'v2', 'app', 'src', 'main', 'assets', 'maps', ISCHGL + '.doc.json')


def packs():
    with open(os.path.join(maps_mod.MAPS_DIR, 'index.json'), encoding='utf-8') as fh:
        return {e['id']: e for e in json.load(fh)['sites']}


@unittest.skipUnless(os.path.exists(os.path.join(maps_mod.MAPS_DIR, 'index.json')), 'no map packs built')
class Maps(ts.Base):
    def get(self, path, **headers):
        return self.call('GET', path, headers=headers, raw=True)

    def test_index_grouped_by_country(self):
        s, b, r = self.get('/v1/maps/index')
        self.assertEqual(s, 200)
        self.assertTrue(r.getheader('ETag').startswith('"'))
        d = json.loads(b)
        self.assertEqual(d['maps'], 'skiin-maps/1')
        want = packs()
        self.assertEqual(d['sites'], len(want))
        self.assertEqual([c['country'] for c in d['countries']], sorted(c['country'] for c in d['countries']))
        seen = {}
        for c in d['countries']:
            self.assertEqual(c['sites'], len(c['maps']))
            self.assertEqual(c['bytes'], sum(m['bytes'] for m in c['maps']))
            for m in c['maps']:
                seen[m['id']] = (c['country'], m)
        self.assertEqual(set(seen), set(want))
        self.assertEqual(d['bytes'], sum(e['bytes'] for e in want.values()))
        cc, m = seen[ISCHGL]
        self.assertEqual(cc, 'AT')
        self.assertEqual((m['version'], m['bytes'], m['map_version']), (want[ISCHGL]['version'], want[ISCHGL]['bytes'], 1))
        self.assertIn('name_en', m)
        self.assertNotIn('hours', m)                         # closing times live in the site state only

    def test_index_not_modified(self):
        _, _, r = self.get('/v1/maps/index')
        tag = r.getheader('ETag')
        s, b, r2 = self.get('/v1/maps/index', **{'If-None-Match': tag})
        self.assertEqual((s, b, r2.getheader('ETag')), (304, b'', tag))
        self.assertEqual(self.get('/v1/maps/index', **{'If-None-Match': '"other"'})[0], 200)

    def test_index_packed_on_request(self):
        s, plain, _ = self.get('/v1/maps/index')
        s2, packed, r = self.get('/v1/maps/index', **{'Accept-Encoding': 'gzip'})
        self.assertEqual((s, s2, r.getheader('Content-Encoding')), (200, 200, 'gzip'))
        self.assertEqual(gzip.decompress(packed), plain)

    def test_doc_is_the_pack_gzip(self):
        s, b, r = self.get('/v1/maps/%s/doc' % ISCHGL)
        self.assertEqual(s, 200)
        self.assertEqual(r.getheader('Content-Encoding'), 'gzip')
        doc = gzip.decompress(b)
        with open(SHIPPED_DOC, 'rb') as fh:
            self.assertEqual(doc, fh.read())                 # the same doc the app ships for Ischgl
        ver = hashlib.sha1(doc).hexdigest()[:12]
        self.assertEqual(r.getheader('ETag'), '"%s"' % ver)
        self.assertEqual(r.getheader('X-Map-Version'), '1')
        s, b, _ = self.get('/v1/maps/%s/doc' % ISCHGL, **{'If-None-Match': '"%s"' % ver})
        self.assertEqual((s, b), (304, b''))

    def test_heights(self):
        s, b, r = self.get('/v1/maps/%s/heights' % ISCHGL)
        self.assertEqual(s, 200)
        self.assertEqual(r.getheader('Content-Encoding'), 'gzip')
        h = json.loads(gzip.decompress(b))
        self.assertEqual((h['heights'], h['site']), ('sitedoc-heights/1', ISCHGL))
        tag = r.getheader('ETag')
        self.assertEqual(self.get('/v1/maps/%s/heights' % ISCHGL, **{'If-None-Match': tag})[0], 304)

    def test_resume_with_range(self):
        """Spec 12: an interrupted download continues where it stopped (a Range of the stored gzip bytes)."""
        s, whole, r = self.get('/v1/maps/%s/heights' % ISCHGL)
        tag, n = r.getheader('ETag'), len(whole)
        self.assertEqual(r.getheader('Accept-Ranges'), 'bytes')
        s, part, r = self.get('/v1/maps/%s/heights' % ISCHGL, Range='bytes=1000-', **{'If-Range': tag})
        self.assertEqual((s, r.getheader('Content-Range'), r.getheader('Content-Encoding')),
                         (206, 'bytes 1000-%d/%d' % (n - 1, n), 'gzip'))
        self.assertEqual(whole[:1000] + part, whole)
        s, part, _ = self.get('/v1/maps/%s/heights' % ISCHGL, Range='bytes=10-19')
        self.assertEqual((s, part), (206, whole[10:20]))
        # the file changed since the first part (another ETag): the whole file again, never a mixed one
        s, b, _ = self.get('/v1/maps/%s/heights' % ISCHGL, Range='bytes=1000-', **{'If-Range': '"old"'})
        self.assertEqual((s, b), (200, whole))
        s, _, r = self.get('/v1/maps/%s/heights' % ISCHGL, Range='bytes=%d-' % n)
        self.assertEqual((s, r.getheader('Content-Range')), (416, 'bytes */%d' % n))
        self.assertEqual(self.get('/v1/maps/%s/heights' % ISCHGL, Range='bytes=0-1,5-9')[:2], (200, whole))

    def test_every_pack_is_served(self):
        for sid, e in packs().items():                       # every index entry has both files, of its size
            sizes = [os.path.getsize(os.path.join(maps_mod.MAPS_DIR, '%s.%s.json.gz' % (sid, p)))
                     for p in ('doc', 'heights')]
            self.assertEqual(sum(sizes), e['bytes'], sid)
            self.assertTrue(e['country'], sid)               # every site is in one country's pack (spec 12)
        for sid in sorted(packs())[:5]:
            s, b, _ = self.get('/v1/maps/%s/doc' % sid)
            self.assertEqual(s, 200)
            self.assertEqual(json.loads(gzip.decompress(b))['doc'], 'sitedoc/1')

    def test_unknown_and_bad_ids(self):
        s, b = self.call('GET', '/v1/maps/ffffffffffff/doc')
        self.assertEqual((s, b['error']), (404, 'no_map'))
        for p in ('/v1/maps/../index.json/doc', '/v1/maps/3E67D6A45D39/doc', '/v1/maps/3e67d6a45d39x/doc',
                  '/v1/maps/3e67d6a45d39/bind', '/v1/maps/%2e%2e%2fdata/doc', '/v1/maps/3e67d6a45d3/heights',
                  '/v1/maps/3e67d6a45d39/doc.json'):
            self.assertEqual(self.call('GET', p)[0], 404, p)

    def test_anonymous(self):
        """Works with or without an account, and the log line has no address (spec 12, "יומני מערכת")."""
        lines = []
        old, self.app.log = self.app.log, lines.append
        try:
            self.assertEqual(self.get('/v1/maps/%s/doc' % ISCHGL, Authorization='Bearer x')[0], 200)
            self.assertEqual(self.get('/v1/maps/index')[0], 200)
        finally:
            self.app.log = old
        mine = [x for x in lines if '/v1/maps' in x]
        self.assertEqual(len(mine), 2)
        for x in mine:
            self.assertNotIn('127.0.0.1', x)
            self.assertRegex(x, r'^\d{4}-\d\d-\d\d \d\d:00 anon \S*\s?/v1/maps')


@unittest.skipUnless(os.path.exists(os.path.join(maps_mod.MAPS_DIR, 'index.json')), 'no map packs built')
class PublishedMaps(ts.Base):
    """A site with a published version gets its published doc (decision 97: the server's map wins)."""

    def test_published_doc_wins(self):
        _, b0, r0 = self.call('GET', '/v1/maps/index', raw=True)
        v = self.app.mq.v
        batch = {'batch': secrets.token_hex(4), 'ops': [{'op': 'set', 'id': 'lift:b3', 'props': {'name': 'Pardatschgrat X'}}],
                 'res': [{'id': 'lift:b3'}]}
        self.assertEqual(v.publish(ISCHGL, 'ops', batch, None, 'admin', {}, self.clock.t), 2)
        s, b, r = self.call('GET', '/v1/maps/%s/doc' % ISCHGL, raw=True)
        self.assertEqual(s, 200)
        doc = json.loads(gzip.decompress(b))
        self.assertEqual(doc['objects']['lift:b3']['name'], 'Pardatschgrat X')
        self.assertEqual(doc, v.current(ISCHGL)[1])
        self.assertEqual(r.getheader('X-Map-Version'), '2')
        ver = r.getheader('ETag').strip('"')
        self.assertNotEqual(ver, packs()[ISCHGL]['version'])
        # the index follows: a new ETag, and the site's entry names the published version and its size
        _, b1, r1 = self.call('GET', '/v1/maps/index', raw=True)
        self.assertNotEqual(r1.getheader('ETag'), r0.getheader('ETag'))
        m = [m for c in json.loads(b1)['countries'] for m in c['maps'] if m['id'] == ISCHGL][0]
        self.assertEqual((m['version'], m['map_version']), (ver, 2))
        hz = os.path.getsize(os.path.join(maps_mod.MAPS_DIR, ISCHGL + '.heights.json.gz'))
        self.assertEqual(m['bytes'], len(b) + hz)
        self.assertEqual(self.call('GET', '/v1/maps/%s/doc' % ISCHGL, headers={'If-None-Match': '"%s"' % ver},
                                   raw=True)[0], 304)


if __name__ == '__main__':
    unittest.main()
