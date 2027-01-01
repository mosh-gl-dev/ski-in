"""The catalogue v2/tools/build_map_packs.py writes into the app (spec 11: the first-run country list shows offline
from the catalogue in the installation, with the sizes saved in it)."""
import importlib.util
import json
import os
import sys
import unittest

ROOT = os.path.dirname(os.path.dirname(os.path.dirname(os.path.dirname(os.path.abspath(__file__)))))
sys.path.insert(0, os.path.join(ROOT, 'v2', 'server'))


def tool():
    spec = importlib.util.spec_from_file_location('build_map_packs', os.path.join(ROOT, 'v2', 'tools', 'build_map_packs.py'))
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    return mod


class PackCatalogTest(unittest.TestCase):
    @classmethod
    def setUpClass(cls):
        cls.t = tool()

    def test_counts_sites_and_bytes_per_country(self):
        sites = [
            {'id': 'aaaaaaaaaaa1', 'country': 'AT', 'bytes': 100},
            {'id': 'aaaaaaaaaaa2', 'country': 'AT', 'bytes': 50},
            {'id': 'bbbbbbbbbbb1', 'country': 'FR', 'bytes': 7},
        ]
        out = self.t.catalog(sites, set())
        self.assertEqual(out['catalog'], 'skiin-pack-catalog/1')
        self.assertEqual(out['countries'], [
            {'country': 'AT', 'sites': 2, 'bytes': 150},
            {'country': 'FR', 'sites': 1, 'bytes': 7},
        ])

    def test_a_map_shipped_in_the_app_counts_as_a_site_but_not_as_bytes(self):
        sites = [
            {'id': 'aaaaaaaaaaa1', 'country': 'AT', 'bytes': 100},
            {'id': 'aaaaaaaaaaa2', 'country': 'AT', 'bytes': 50},
        ]
        out = self.t.catalog(sites, {'aaaaaaaaaaa2'})
        self.assertEqual(out['countries'], [{'country': 'AT', 'sites': 2, 'bytes': 100}])

    def test_a_site_without_a_country_is_left_out(self):
        # the app drops a country that is not two capital letters (PackIndex.CC): the offline list must not name it
        sites = [{'id': 'aaaaaaaaaaa1', 'country': '', 'bytes': 100}, {'id': 'aaaaaaaaaaa2', 'country': 'at', 'bytes': 1}]
        self.assertEqual(self.t.catalog(sites, set())['countries'], [])

    def test_the_bundled_asset_is_the_catalogue_of_the_built_index(self):
        # a rebuilt index with a stale asset would show other sizes offline than online
        index = os.path.join(self.t.OUT, 'index.json')
        if not os.path.exists(index) or not os.path.exists(self.t.APP_CATALOG):
            self.skipTest('packs not built here')
        with open(index, encoding='utf-8') as fh:
            want = self.t.catalog(json.load(fh)['sites'], self.t.shipped_sites())
        with open(self.t.APP_CATALOG, encoding='utf-8') as fh:
            self.assertEqual(json.load(fh), want)


if __name__ == '__main__':
    unittest.main()
