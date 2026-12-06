import json
from pathlib import Path
import tempfile
import unittest
from unittest.mock import Mock, patch

from prewarm_selection import prewarm, variants


class PrewarmSelectionTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name) / 'tmdata'
        self.book = 'Auswahl_20261206_120000_12345678'
        source = self.root / self.book / 'import'
        source.mkdir(parents=True)
        self.recipes = {'r1': {'name': 'Suppe'}, 'r2': {'name': '- Brot'}}
        for uid, recipe in self.recipes.items():
            (source / (uid + '.yaml')).write_text(json.dumps(recipe))
            (source / (uid + '.jpg')).write_bytes(b'photo')
        self.state = dict(selected=[dict(recipeId='r1')], week=[dict(recipeId='r2')],
                          publishedWeekIds=['r2'], publishedBookId=self.book, job=dict(running=False))
        self.path = self.root / '.selection.json'
        self.path.write_text(json.dumps(self.state))

    def test_variants_keep_current_lists_independent_and_remove_week_only_recipe(self):
        rows = list(variants(self.recipes, {'r1'}, {'r2'}))
        self.assertEqual([name for name, _ in rows], ['current', 'week-r1', 'week-r2', 'remove-r1'])
        self.assertEqual(rows[1][1]['r1']['name'], '- Suppe')
        self.assertNotIn('r2', rows[2][1])
        self.assertEqual(self.recipes['r1']['name'], 'Suppe')

    def test_removing_marker_keeps_recipe_if_also_in_current(self):
        rows = dict(variants(self.recipes, {'r1', 'r2'}, {'r2'}))
        self.assertEqual(rows['week-r2']['r2']['name'], 'Brot')
        self.assertNotIn('remove-r2', rows)

    def test_builds_cache_only_and_never_changes_saved_lists(self):
        before = self.path.read_bytes()
        with patch('prewarm_selection.shutil.disk_usage', return_value=Mock(free=8*1024**3)), \
                patch('prewarm_selection.build', return_value=dict(reused=2, converted=0, cached=2)) as build:
            result = prewarm(self.root, Path('converter.jar'), Path('image.sh'), report=Mock())
        self.assertEqual(result['prepared'], 4)
        self.assertTrue(all(call.kwargs['cache_only'] for call in build.call_args_list))
        self.assertEqual(self.path.read_bytes(), before)
        self.assertEqual(list((self.root.parent / 'prewarm').glob('*/jobs/*')), [])

    def test_yields_to_user_update_instead_of_filling_queue(self):
        def starts_update(*args, **kwargs):
            self.state['job']['running'] = True
            self.path.write_text(json.dumps(self.state))
            return dict(reused=2, converted=0, cached=2)
        with patch('prewarm_selection.shutil.disk_usage', return_value=Mock(free=8*1024**3)), \
                patch('prewarm_selection.build', side_effect=starts_update) as build:
            result = prewarm(self.root, Path('converter.jar'), Path('image.sh'), report=Mock())
        self.assertEqual(result['status'], 'yielded-to-user-update')
        self.assertEqual(build.call_count, 1)

    def test_rejects_pending_plan_and_stops_before_low_disk_space(self):
        self.state['week'] = []
        self.path.write_text(json.dumps(self.state))
        with patch('prewarm_selection.build') as build:
            with self.assertRaisesRegex(ValueError, 'differs'):
                prewarm(self.root, Path('converter.jar'), Path('image.sh'))
            build.assert_not_called()
        self.state['week'] = [dict(recipeId='r2')]
        self.path.write_text(json.dumps(self.state))
        with patch('prewarm_selection.shutil.disk_usage', return_value=Mock(free=0)), patch('prewarm_selection.build') as build:
            result = prewarm(self.root, Path('converter.jar'), Path('image.sh'), report=Mock())
            self.assertEqual(result['status'], 'stopped-low-space')
            build.assert_not_called()


if __name__ == '__main__':
    unittest.main()
