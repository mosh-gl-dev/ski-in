"""The detail levels of the map packs (spec 10, rule 11: "קלה" and "מלאה"): the thinned heights, their sizes in the
index, and the file GET /v1/maps/<site>/heights-light answers.

    python -I -X utf8 -m unittest discover -s v2/server/tests -p test_map_levels.py -v
"""
import base64
import gzip
import importlib.util
import json
import os
import shutil
import struct
import tempfile
import unittest

import test_server as ts
from skiin import maps as maps_mod

ISCHGL = ts.ISCHGL
ROOT = os.path.dirname(os.path.dirname(ts.SERVER))


def grid(nx, ny, f, step=100, e0=-500, n0=700):
    vals = [f(i, j) for j in range(ny) for i in range(nx)]
    h = {'heights': 'sitedoc-heights/1', 'site': 'aaaaaaaaaaa1', 'planet': 'p', 'unit': 'm', 'header_sha1': 'x',
         'step_m': step, 'e0': e0, 'n0': n0, 'nx': nx, 'ny': ny,
         'i16le_b64': base64.b64encode(struct.pack('<%dh' % len(vals), *vals)).decode('ascii')}
    return (json.dumps(h, sort_keys=True, separators=(',', ':')) + '\n').encode('utf-8')


def nodes(raw):
    h = json.loads(raw)
    b = base64.b64decode(h['i16le_b64'])
    return h, list(struct.unpack('<%dh' % (len(b) // 2), b))


class LightHeights(unittest.TestCase):
    def test_every_second_node_of_the_same_grid(self):
        full = grid(5, 7, lambda i, j: i * 10 + j * 1000 - 3000)
        h, v = nodes(maps_mod.light_heights(full))
        self.assertEqual((h['nx'], h['ny'], h['step_m'], h['e0'], h['n0']), (3, 4, 200, -500, 700))
        self.assertEqual(v, [i * 10 + j * 1000 - 3000 for j in (0, 2, 4, 6) for i in (0, 2, 4)])
        # everything that is not the grid stays as it was
        self.assertEqual({k: h[k] for k in ('heights', 'site', 'planet', 'unit', 'header_sha1')},
                         {'heights': 'sitedoc-heights/1', 'site': 'aaaaaaaaaaa1', 'planet': 'p', 'unit': 'm',
                          'header_sha1': 'x'})

    def test_an_even_side_loses_its_last_row(self):
        h, v = nodes(maps_mod.light_heights(grid(6, 4, lambda i, j: i + j * 100)))
        self.assertEqual((h['nx'], h['ny']), (3, 2))
        self.assertEqual(v, [0, 2, 4, 200, 202, 204])

    def test_a_grid_too_small_to_thin_stays(self):
        small = grid(2, 2, lambda i, j: i + j)
        self.assertEqual(maps_mod.light_heights(small), small)
        three = grid(3, 3, lambda i, j: i + j)
        self.assertEqual(json.loads(maps_mod.light_heights(three))['nx'], 2)

    def test_the_same_text_form_and_the_same_bytes_each_time(self):
        full = grid(9, 9, lambda i, j: i * j)
        a = maps_mod.light_heights(full)
        self.assertTrue(a.endswith(b'}\n') and b' ' not in a)
        self.assertEqual(maps_mod.light_gz(gzip.compress(full)), maps_mod.light_gz(gzip.compress(full, 1)))

    def test_a_grid_that_lies_about_its_size_is_refused(self):
        bad = json.loads(grid(5, 5, lambda i, j: 0))
        bad['nx'] = 7
        with self.assertRaises(ValueError):
            maps_mod.light_heights(json.dumps(bad).encode())


class OldIndex(unittest.TestCase):
    """An index.json built before the levels has no bytes_light: the server sizes the thinned file itself."""

    def test_sizes_without_bytes_light(self):
        d = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, d, True)
        doc = gzip.compress(b'{"doc":"sitedoc/1"}', 9, mtime=0)
        hz = gzip.compress(grid(41, 41, lambda i, j: (i * 37 + j * 91) % 500), 9, mtime=0)
        for name, data in (('aaaaaaaaaaa1.doc.json.gz', doc), ('aaaaaaaaaaa1.heights.json.gz', hz)):
            with open(os.path.join(d, name), 'wb') as fh:
                fh.write(data)
        with open(os.path.join(d, 'index.json'), 'w', encoding='utf-8') as fh:
            json.dump({'maps': 'skiin-maps/1', 'sites': [
                {'id': 'aaaaaaaaaaa1', 'country': 'AT', 'name_en': 'A', 'version': '111111111111',
                 'bytes': len(doc) + len(hz)}]}, fh)
        m = maps_mod.Maps(path=d, log=lambda *_: None)
        body, _, _ = m.index()
        e = json.loads(body)['countries'][0]['maps'][0]
        light = maps_mod.light_gz(hz)
        self.assertLess(len(light), len(hz))
        self.assertEqual((e['bytes'], e['bytes_light'], e['bytes_addon']),
                         (len(doc) + len(hz), len(doc) + len(light), len(hz)))


@unittest.skipUnless(os.path.exists(os.path.join(maps_mod.MAPS_DIR, 'index.json')), 'no map packs built')
class Levels(ts.Base):
    def get(self, path, **headers):
        return self.call('GET', path, headers=headers, raw=True)

    def test_light_heights_file(self):
        _, full, _ = self.get('/v1/maps/%s/heights' % ISCHGL)
        s, b, r = self.get('/v1/maps/%s/heights-light' % ISCHGL)
        self.assertEqual((s, r.getheader('Content-Encoding'), r.getheader('Accept-Ranges')), (200, 'gzip', 'bytes'))
        self.assertIsNone(r.getheader('X-Map-Version'))
        self.assertEqual(b, maps_mod.light_gz(full))
        hf, vf = nodes(gzip.decompress(full))
        hl, vl = nodes(gzip.decompress(b))
        self.assertEqual((hl['site'], hl['step_m'], hl['e0'], hl['n0']), (ISCHGL, hf['step_m'] * 2, hf['e0'], hf['n0']))
        self.assertEqual((hl['nx'], hl['ny']), ((hf['nx'] - 1) // 2 + 1, (hf['ny'] - 1) // 2 + 1))
        # a node of the light grid is the node of the full grid at the same place
        for (i, j) in ((0, 0), (3, 5), (hl['nx'] - 1, hl['ny'] - 1)):
            self.assertEqual(vl[j * hl['nx'] + i], vf[2 * j * hf['nx'] + 2 * i])
        # its own ETag, not the one of the full file: the phone never takes one for the other
        tag = r.getheader('ETag')
        self.assertNotEqual(tag, self.get('/v1/maps/%s/heights' % ISCHGL)[2].getheader('ETag'))
        self.assertEqual(self.get('/v1/maps/%s/heights-light' % ISCHGL, **{'If-None-Match': tag})[0], 304)
        n = len(b)
        s, part, r = self.get('/v1/maps/%s/heights-light' % ISCHGL, Range='bytes=100-', **{'If-Range': tag})
        self.assertEqual((s, r.getheader('Content-Range')), (206, 'bytes 100-%d/%d' % (n - 1, n)))
        self.assertEqual(b[:100] + part, b)
        self.assertEqual(self.call('GET', '/v1/maps/ffffffffffff/heights-light')[0], 404)
        self.assertEqual(self.call('GET', '/v1/maps/%s/heights-lightx' % ISCHGL)[0], 404)

    def test_index_gives_the_three_sizes(self):
        _, b, _ = self.get('/v1/maps/index')
        d = json.loads(b)
        for c in d['countries']:
            for k in ('bytes', 'bytes_light', 'bytes_addon'):
                self.assertEqual(c[k], sum(m[k] for m in c['maps']), (c['country'], k))
            self.assertLess(c['bytes_light'], c['bytes'], c['country'])
        self.assertEqual(d['bytes_light'], sum(c['bytes_light'] for c in d['countries']))
        m = [m for c in d['countries'] for m in c['maps'] if m['id'] == ISCHGL][0]
        doc = len(self.get('/v1/maps/%s/doc' % ISCHGL)[1])
        full = len(self.get('/v1/maps/%s/heights' % ISCHGL)[1])
        light = len(self.get('/v1/maps/%s/heights-light' % ISCHGL)[1])
        self.assertEqual((m['bytes'], m['bytes_light'], m['bytes_addon']), (doc + full, doc + light, full))

    def test_the_built_index_sizes_are_the_served_ones(self):
        with open(os.path.join(maps_mod.MAPS_DIR, 'index.json'), encoding='utf-8') as fh:
            sites = json.load(fh)['sites']
        if not all('bytes_light' in e for e in sites):
            self.skipTest('index.json built before the levels (run build_map_packs.py --levels)')
        for e in sorted(sites, key=lambda e: e['id'])[:8]:
            doc = len(self.get('/v1/maps/%s/doc' % e['id'])[1])
            light = len(self.get('/v1/maps/%s/heights-light' % e['id'])[1])
            self.assertEqual(e['bytes_light'], doc + light, e['id'])

    def test_a_published_doc_changes_both_sizes(self):
        import secrets
        v = self.app.mq.v
        batch = {'batch': secrets.token_hex(4), 'ops': [{'op': 'set', 'id': 'lift:b3', 'props': {'name': 'Pardatschgrat Y'}}],
                 'res': [{'id': 'lift:b3'}]}
        self.assertEqual(v.publish(ISCHGL, 'ops', batch, None, 'admin', {}, self.clock.t), 2)
        doc = len(self.get('/v1/maps/%s/doc' % ISCHGL)[1])
        full = len(self.get('/v1/maps/%s/heights' % ISCHGL)[1])
        light = len(self.get('/v1/maps/%s/heights-light' % ISCHGL)[1])
        m = [m for c in json.loads(self.get('/v1/maps/index')[1])['countries'] for m in c['maps'] if m['id'] == ISCHGL][0]
        self.assertEqual((m['map_version'], m['bytes'], m['bytes_light'], m['bytes_addon']),
                         (2, doc + full, doc + light, full))


class Catalogue(unittest.TestCase):
    """The app's bundled catalogue names the light size of a country only when every site of it has one."""

    @classmethod
    def setUpClass(cls):
        spec = importlib.util.spec_from_file_location('build_map_packs_levels',
                                                      os.path.join(ROOT, 'v2', 'tools', 'build_map_packs.py'))
        cls.t = importlib.util.module_from_spec(spec)
        spec.loader.exec_module(cls.t)

    def test_light_size_per_country(self):
        sites = [
            {'id': 'aaaaaaaaaaa1', 'country': 'AT', 'bytes': 100, 'bytes_light': 40},
            {'id': 'aaaaaaaaaaa2', 'country': 'AT', 'bytes': 50, 'bytes_light': 20},
            {'id': 'bbbbbbbbbbb1', 'country': 'FR', 'bytes': 7, 'bytes_light': 3},
            {'id': 'bbbbbbbbbbb2', 'country': 'FR', 'bytes': 9},
        ]
        out = self.t.catalog(sites, {'aaaaaaaaaaa2'})
        self.assertEqual(out['countries'], [
            {'country': 'AT', 'sites': 2, 'bytes': 100, 'bytes_light': 40},     # the shipped map is never fetched
            {'country': 'FR', 'sites': 2, 'bytes': 16},                         # one site without a light size
        ])

    def test_light_bytes_of_an_entry_from_the_packed_files(self):
        d = tempfile.mkdtemp()
        self.addCleanup(shutil.rmtree, d, True)
        hz = gzip.compress(grid(21, 21, lambda i, j: i * j), 9, mtime=0)
        with open(os.path.join(d, 'aaaaaaaaaaa1.heights.json.gz'), 'wb') as fh:
            fh.write(hz)
        e = {'id': 'aaaaaaaaaaa1', 'bytes': 1000 + len(hz)}
        self.assertEqual(self.t.light_bytes(e, d), 1000 + len(maps_mod.light_gz(hz)))


if __name__ == '__main__':
    unittest.main()
