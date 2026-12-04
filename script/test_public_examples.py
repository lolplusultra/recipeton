"""Keep the original public examples aligned with independent command checks."""
from collections import Counter
import json
from pathlib import Path
import unittest

from cookbook_audit import recipe_settings
from prepare_cookbook import validate_recipe
from audit_public_tree import is_approved_photo


class PublicExamplesTest(unittest.TestCase):
    def test_only_the_reviewed_example_photo_is_allowed_by_the_source_guard(self):
        photo = Path(__file__).resolve().parents[1] / 'examples/de/warmwasser.jpg'
        content = photo.read_bytes()
        self.assertTrue(content.startswith(b'\xff\xd8\xff'))
        self.assertTrue(is_approved_photo('examples/de/warmwasser.jpg', content))
        self.assertFalse(is_approved_photo('examples/de/another-recipe.jpg', content))
        self.assertFalse(is_approved_photo('examples/de/warmwasser.jpg', content + b'changed'))

    def example(self, name):
        path = Path(__file__).resolve().parents[1] / 'examples/de' / (name + '.yaml')
        recipe = json.loads(path.read_text(encoding='utf-8'))
        validate_recipe(recipe)
        self.assertEqual(recipe['source'], 'local')
        return recipe

    def test_water_demo_uses_only_water_and_four_explicit_commands(self):
        recipe = self.example('warmwasser')
        self.assertEqual([ingredient for section in recipe['recipeSections']
                          for ingredient in section['ingredients']],
                         ['700 ml Wasser', '300 g H2O'])
        self.assertEqual(recipe_settings(recipe), Counter({
            (10, None, 1, False, None): 1,
            (10, None, .5, True, None): 1,
            (300, 37, 1, False, None): 1,
            (10, None, .3, False, None): 1,
        }))

    def test_lab_is_labelled_and_covers_all_supported_basic_command_kinds(self):
        recipe = self.example('parserlabor')
        self.assertIn('NICHT KOCHEN', recipe['name'])
        self.assertIn('Nicht veröffentlichen', recipe['keywords'])
        self.assertEqual(recipe_settings(recipe), Counter({
            (10, None, 1, False, None): 1,
            (10, None, .5, True, None): 1,
            (10, None, .3, False, None): 1,
            (2, None, None, False, 'dough'): 1,
            (1, None, None, False, 'turbo'): 1,
            (62, 37, 1, False, None): 1,
            (3723, None, 1, False, None): 1,
            (1, 121, 1, False, None): 1,
        }))


if __name__ == '__main__':
    unittest.main()
