"""Check installable source assets without optional browsers or network access."""
import json
from pathlib import Path
import struct
import unittest


WEB = Path(__file__).resolve().parents[1] / 'recipeton-cookbook-service-fe/src/main/web'


class PwaAssetsTest(unittest.TestCase):
    def test_manifest_is_strict_json_with_stable_identity_and_local_start_url(self):
        manifest = json.loads((WEB / 'src/manifest.webmanifest').read_text(encoding='utf-8'))
        self.assertEqual(manifest['id'], '/')
        self.assertEqual(manifest['scope'], '/')
        self.assertEqual(manifest['start_url'], '/recipeton')
        self.assertEqual(manifest['display'], 'standalone')
        self.assertEqual(manifest['lang'], 'de')
        self.assertFalse(manifest['prefer_related_applications'])
        self.assertIn('TM5', manifest['name'])
        sizes = set()
        for icon in manifest['icons']:
            path = (WEB / 'src' / icon['src']).resolve()
            self.assertTrue(path.is_relative_to((WEB / 'src/assets/icons').resolve()))
            content = path.read_bytes()
            self.assertEqual(content[:8], b'\x89PNG\r\n\x1a\n')
            width, height = struct.unpack('>II', content[16:24])
            self.assertEqual(icon['sizes'], f'{width}x{height}')
            self.assertEqual(icon['type'], 'image/png')
            self.assertEqual(icon['purpose'], 'any')
            sizes.add(icon['sizes'])
        self.assertTrue({'192x192', '512x512'} <= sizes)

    def test_service_worker_has_no_private_data_cache_or_api_navigation_fallback(self):
        config = json.loads((WEB / 'ngsw-config.json').read_text(encoding='utf-8'))
        self.assertEqual(config['dataGroups'], [])
        for excluded in ('!/api/**', '!/user', '!/actuator/**'):
            self.assertIn(excluded, config['navigationUrls'])
        for group in config['assetGroups']:
            self.assertFalse(group['resources'].get('urls'))
            for path in group['resources']['files']:
                self.assertFalse(path.startswith(('/api', '/user', '/actuator')))
        assets = json.loads((WEB / 'angular.json').read_text(encoding='utf-8'))
        build = assets['projects']['recipeton-cookbook-service-fe']['architect']['build']
        self.assertTrue(build['configurations']['production']['serviceWorker'])
        self.assertIn('src/manifest.webmanifest', build['options']['assets'])


if __name__ == '__main__':
    unittest.main()
