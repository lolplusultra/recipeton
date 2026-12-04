import json
import tempfile
import unittest
from pathlib import Path
from unittest.mock import patch

from build_selection import build, check_sources, progress, verify_export


class BuildSelectionTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.name = 'Auswahl_20261115_210000_abcdef12'
        self.book = self.root / self.name
        (self.book / 'import').mkdir(parents=True)
        self.recipe = {'name': 'Suppe', 'locale': 'de-DE', 'devices': ['TM5'],
                       'recipeSections': [{'ingredients': ['1 TL Salz'], 'instructions': ['[2 Sek./Stufe 5]']} ]}
        self.write_recipe()

    def write_recipe(self):
        (self.book / 'import/r1.yaml').write_text(json.dumps(self.recipe), encoding='utf-8')
        (self.book / 'import/r1.jpg').write_bytes(b'\xff\xd8\xff\x00')

    def test_sources_are_checked_without_modification(self):
        before = (self.book / 'import/r1.yaml').read_bytes()
        self.assertEqual(check_sources(self.book), {'r1'})
        self.assertEqual((self.book / 'import/r1.yaml').read_bytes(), before)

    def test_unsupported_commands_fail_before_running_java(self):
        self.recipe['recipeSections'][0]['instructions'] = ['[12-14 Min./100°C/Stufe 1]']
        self.write_recipe()
        with patch('build_selection.subprocess.run') as run:
            with self.assertRaisesRegex(ValueError, 'r1.*manuelle Prüfung'):
                build(self.root, self.name, self.root / 'tmdata', Path('converter.jar'), Path('builder.sh'))
            run.assert_not_called()

    def test_missing_picture_and_incomplete_import_are_rejected(self):
        (self.book / 'import/r1.jpg').unlink()
        with self.assertRaisesRegex(ValueError, 'Rezeptbild fehlt'):
            check_sources(self.book)
        with self.assertRaisesRegex(ValueError, 'Nicht alle'):
            verify_export(self.book, {'r1'})

    def test_preconversion_accepts_manual_commands(self):
        self.recipe['recipeSections'][0]['instructions'] = ['[30 sec/speed 10]']
        self.write_recipe()
        self.assertEqual(check_sources(self.book, check_commands=False), {'r1'})

    def test_different_database_commands_fail_independent_audit(self):
        (self.book / 'recipe').mkdir()
        (self.book / 'recipe/r1.yaml').write_text('{}', encoding='utf-8')
        (self.book / (self.name + '.json')).write_text('[{"uid":"r1"}]', encoding='utf-8')
        with patch('build_selection.audit', return_value=({}, ['r1: controls differ'])):
            with self.assertRaisesRegex(ValueError, 'Einstellungsvergleich'):
                verify_export(self.book, {'r1'})

    def test_progress_is_atomic_and_retained(self):
        progress(self.root, 'running', 'Prüfe …')
        self.assertEqual(json.loads((self.root / 'progress.json').read_text(encoding='utf-8'))['message'], 'Prüfe …')
        self.assertFalse((self.root / 'progress.json.part').exists())

    def test_prepared_image_skips_image_builder(self):
        def prepared(workspace, name, *_args, **_kwargs):
            book = workspace / name
            (book / (name + '.json')).write_text('[{"uid":"r1","keywords":[]}]', encoding='utf-8')
            (book / (name + '.iso')).write_bytes(b'cached image')
            return {'reused': 1, 'converted': 0, 'cached': 100}

        with patch('build_selection.prepare_selection', side_effect=prepared), \
                patch('build_selection.subprocess.run') as run, \
                patch('build_selection.store_selection_image') as store:
            stats = build(self.root, self.name, self.root / 'tmdata', Path('converter.jar'), Path('builder.sh'))
        run.assert_not_called()
        store.assert_not_called()
        self.assertEqual(stats['converted'], 0)

    def test_new_image_is_saved_for_the_next_exact_selection(self):
        def prepared(workspace, name, *_args, **_kwargs):
            (workspace / name / (name + '.json')).write_text('[{"uid":"r1","keywords":[]}]', encoding='utf-8')
            return {'reused': 1, 'converted': 0, 'cached': 100}

        def build_image(_command, **_kwargs):
            (self.book / (self.name + '.iso')).write_bytes(b'new image')

        with patch('build_selection.prepare_selection', side_effect=prepared), \
                patch('build_selection.subprocess.run', side_effect=build_image) as run, \
                patch('build_selection.store_selection_image') as store:
            build(self.root, self.name, self.root / 'tmdata', Path('converter.jar'), Path('builder.sh'))
        run.assert_called_once()
        store.assert_called_once_with(self.root / 'tmdata', self.root, self.book / (self.name + '.iso'))


if __name__ == '__main__':
    unittest.main()
