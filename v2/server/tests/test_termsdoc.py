"""The terms document served to the phones (skiin/termsdoc.py).

    cd v2/server && python -I -X utf8 -m unittest discover -s tests -p test_termsdoc.py
"""
import json
import os
import sys
import unittest

HERE = os.path.dirname(os.path.abspath(__file__))
sys.path.insert(0, HERE)

from test_server import Base  # noqa: E402
from skiin import termsdoc as td  # noqa: E402

DOC = {'version': 3, 'updated': '2027-02-01', 'material': 2,
       'sections': [{'h': 'מה נשמר', 'p': 'ההקלטה נעצרת במרחק {km} מאתר.'}, {'h': ' קשר ', 'p': 'כתבו לנו.\n'}]}


class Check(unittest.TestCase):
    def bad(self, **kw):
        doc = dict(DOC, **kw)
        with self.assertRaises(ValueError):
            td.check(doc)

    def test_a_good_document_is_served_trimmed(self):
        out = td.check(DOC)
        self.assertEqual((out['version'], out['material'], out['updated']), (3, 2, '2027-02-01'))
        self.assertEqual(out['sections'][1], {'h': 'קשר', 'p': 'כתבו לנו.'})

    def test_without_material_the_version_itself_is_material(self):
        doc = {k: v for k, v in DOC.items() if k != 'material'}
        self.assertEqual(td.check(doc)['material'], 3)

    def test_what_is_refused(self):
        self.bad(version=0)
        self.bad(version='3')
        self.bad(version=True)
        self.bad(version=td.MAX_VERSION + 1)
        self.bad(material=4)                   # later than the version itself
        self.bad(material=0)
        self.bad(updated='1.2.2027')
        self.bad(updated=None)
        self.bad(sections=[])
        self.bad(sections='text')
        self.bad(sections=[{'h': 'a', 'p': 'b'}] * (td.MAX_SECTIONS + 1))
        self.bad(sections=[{'h': ' ', 'p': 'b'}])
        self.bad(sections=[{'h': 'a'}])
        self.bad(sections=['a'])
        self.bad(sections=[{'h': 'a', 'p': 'x' * (td.MAX_PARAGRAPH + 1)}])
        with self.assertRaises(ValueError):
            td.check([DOC])


class Served(Base):
    @classmethod
    def setUpClass(cls):
        super().setUpClass()
        cls.file = os.path.join(cls.tmp, 'terms.json')
        cls.logged = []
        cls.terms = td.TermsDoc(cls.file, log=cls.logged.append)
        if not any(rx.pattern == r'/v1/terms$' for _, rx, _, _ in cls.app.routes):
            cls.terms.install(cls.app)         # until web.py installs it
        else:
            cls.app.termsdoc.path = cls.file
            cls.terms = cls.app.termsdoc
            cls.terms.log = cls.logged.append

    def setUp(self):
        if os.path.exists(self.file):
            os.remove(self.file)

    def write(self, doc, text=None):
        Served.stamp = getattr(Served, 'stamp', 1_800_000_000) + 10
        with open(self.file, 'w', encoding='utf-8') as fh:
            fh.write(json.dumps(doc, ensure_ascii=False) if text is None else text)
        os.utime(self.file, (Served.stamp, Served.stamp))      # a rewrite within the clock's step is still seen

    def get(self, q=''):
        s, b = self.call('GET', '/v1/terms' + q)
        self.assertEqual(s, 200)
        return b

    def test_without_a_file_nothing_is_newer_than_the_app(self):
        self.assertEqual(self.get(), {'terms': 'skiin-terms/1', 'version': 0, 'material': 0, 'updated': None})

    def test_the_document_is_public(self):
        self.write(DOC)
        b = self.get()
        self.assertEqual((b['terms'], b['version'], b['material'], b['updated']), ('skiin-terms/1', 3, 2, '2027-02-01'))
        self.assertEqual([s['h'] for s in b['sections']], ['מה נשמר', 'קשר'])
        self.assertIn('{km}', b['sections'][0]['p'])
        # an account may ask too, and none is made or needed
        _, tok = self.new()
        self.assertEqual(self.call('GET', '/v1/terms', token=tok)[1], b)

    def test_the_text_goes_only_to_a_phone_that_holds_an_older_one(self):
        self.write(DOC)
        self.assertIn('sections', self.get('?have=2'))
        for q in ('?have=3', '?have=4'):
            b = self.get(q)
            self.assertNotIn('sections', b)
            self.assertEqual((b['version'], b['material']), (3, 2))
        for q in ('?have=x', '?have=-1', '?have=99999999', '?have='):
            self.assertIn('sections', self.get(q))

    def test_a_new_file_is_served_without_a_restart(self):
        self.write(DOC)
        self.assertEqual(self.get()['version'], 3)
        self.write(dict(DOC, version=4, material=4))
        b = self.get('?have=3')
        self.assertEqual((b['version'], b['material'], len(b['sections'])), (4, 4, 2))

    def test_a_broken_file_serves_nothing(self):
        for text in ('{not json', json.dumps(dict(DOC, version=0)), json.dumps(dict(DOC, sections=[]))):
            self.write(None, text)
            self.assertEqual(self.get()['version'], 0)
        self.assertTrue(any('is not served' in line for line in self.logged))
        self.write(DOC)
        self.assertEqual(self.get()['version'], 3)

    def test_only_get(self):
        self.assertEqual(self.call('PUT', '/v1/terms', {'version': 9})[0], 404)
        self.assertEqual(self.call('POST', '/v1/terms', {})[0], 404)


if __name__ == '__main__':
    unittest.main()
