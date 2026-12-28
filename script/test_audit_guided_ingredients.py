import hashlib
from contextlib import redirect_stderr
import io
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest
from unittest.mock import patch

from audit_guided_ingredients import audit, main


class GuidedIngredientAuditTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.database = self.root / 'ext.sdb'
        self.db = sqlite3.connect(self.database)
        self.addCleanup(self.db.close)
        # Minimal diagnostic fixture; production-shaped tables exercise the real
        # SQL reader without importing a cookbook or creating a media image.
        self.db.executescript('''
            CREATE TABLE recipe (id INTEGER PRIMARY KEY, uid TEXT, originalTitle TEXT);
            CREATE TABLE recipeStep (id INTEGER PRIMARY KEY, recipe_id INTEGER, position INTEGER);
            CREATE TABLE recipeStepLang (recipeStep_id INTEGER, recipeStepLangAttribute_id INTEGER, locale_id INTEGER, text TEXT);
            CREATE TABLE guidedStep (id INTEGER PRIMARY KEY, recipeStep_id INTEGER);
            CREATE TABLE guidedIngredientStepText (id INTEGER PRIMARY KEY, guidedIngredientStepTextAttribute_id INTEGER, isPredefined INTEGER);
            CREATE TABLE ingredientNotationLang (ingredientNotation_id INTEGER, ingredientNotationLangAttribute_id INTEGER, locale_id INTEGER, text TEXT);
            CREATE TABLE unitNotationLang (unitNotation_id INTEGER, unitNotationLangAttribute_id INTEGER, locale_id INTEGER, text TEXT);
            CREATE TABLE guidedIngredientStepIngredient (guidedIngredientStep_id INTEGER, recipeStep_id INTEGER, recipeIngredient_id INTEGER,
                ingredientNotation_id INTEGER, guidedIngredientStepWeighingAttribute_id INTEGER, guidedIngredientStepText_id INTEGER, unitNotation_id INTEGER);
            CREATE TABLE guidedIngredientStepIngredientAmountRange (guidedIngredientStep_id INTEGER, recipeStep_id INTEGER, recipeIngredient_id INTEGER,
                rangeType_id INTEGER, amount NUMERIC);
            CREATE TABLE guidedCreatedIngredientStep (guidedStep_id INTEGER, guidedCreatedIngredientNotation_id INTEGER, guidedIngredientStepWeighingAttribute_id INTEGER);
            CREATE TABLE guidedCreatedIngredientNotationLang (guidedCreatedIngredientNotation_id INTEGER, locale_id INTEGER, text TEXT);
            CREATE TABLE guidedCreatedIngredientAmountRange (guidedCreatedIngredientStep_id INTEGER, rangeType_id INTEGER, amount NUMERIC);
            INSERT INTO recipe VALUES (1,'test1','Synthetische Probe');
            INSERT INTO recipeStep VALUES (1,1,1);
            INSERT INTO recipeStepLang VALUES (1,1,1,'Öl in den Mixtopf geben');
            INSERT INTO unitNotationLang VALUES (1,1,1,'g');
        ''')
        self.next_id = 0

    def instruction(self, text):
        self.db.execute('UPDATE recipeStepLang SET text=?', (text,))

    def regular(self, name='Olivenöl', scale=1, text_type=1, predefined=1, amount=20):
        self.next_id += 1
        id = self.next_id
        self.db.execute('INSERT INTO guidedStep VALUES (?,1)', (id,))
        self.db.execute('INSERT INTO guidedIngredientStepText VALUES (?,?,?)', (id, text_type, predefined))
        self.db.execute('INSERT INTO ingredientNotationLang VALUES (?,1,1,?)', (id, name))
        self.db.execute('INSERT INTO guidedIngredientStepIngredient VALUES (?,1,?,?,?,?,1)', (id, id, id, scale, id))
        if amount is not None:
            self.db.execute('INSERT INTO guidedIngredientStepIngredientAmountRange VALUES (?,1,?,1,?)', (id, id, amount))

    def created(self, name='Öl', amount=None):
        self.next_id += 1
        id = self.next_id
        self.db.execute('INSERT INTO guidedStep VALUES (?,1)', (id,))
        self.db.execute('INSERT INTO guidedCreatedIngredientStep VALUES (?,?,3)', (id, id))
        self.db.execute('INSERT INTO guidedCreatedIngredientNotationLang VALUES (?,1,?)', (id, name))
        if amount is not None:
            self.db.execute('INSERT INTO guidedCreatedIngredientAmountRange VALUES (?,1,?)', (id, amount))

    def scan(self, recipes=None):
        self.db.commit()
        before = hashlib.sha256(self.database.read_bytes()).digest()
        result = audit(self.database, recipes)
        self.assertEqual(hashlib.sha256(self.database.read_bytes()).digest(), before)
        return result

    def test_exact_short_egg_duplicate_is_found(self):
        self.instruction('Ei in den Mixtopf geben')
        self.regular('Ei')
        self.created('Ei')
        result = self.scan()
        self.assertEqual(result['counts'], {'duplicate_unquantified_ingredient': 1})
        self.assertEqual(result['findings'][0]['ingredient'], 'Ei')

    def test_multiple_possible_matches_count_one_extra_screen_not_multiple_occurrences(self):
        self.regular('Olivenöl')
        self.regular('Rapsöl')
        self.created()
        result = self.scan()
        self.assertEqual(result['counts'], {'duplicate_unquantified_ingredient': 1})
        self.assertEqual(result['findings'][0]['matchedIngredients'], ['Olivenöl', 'Rapsöl'])

    def test_single_oil_reference_is_not_lost_by_short_match_or_trailing_space(self):
        self.instruction('Wasser, Salz und Öl in den Mixtopf geben ')
        self.regular()
        self.created()
        result = self.scan()
        self.assertEqual(result['counts'], {'duplicate_unquantified_ingredient': 1})
        self.assertEqual(result['affectedRecipes'], 1)

    def test_different_oils_unknown_ingredients_and_explicit_repetition_are_preserved(self):
        self.regular()
        self.created()
        for text in ['Olivenöl und Öl in den Mixtopf geben', 'Öl zugeben und restliches Öl verwenden']:
            self.instruction(text)
            self.assertEqual(self.scan()['findings'], [])
        self.instruction('Reis und Ei zugeben')
        self.regular('Reis')
        self.created('Ei')
        self.assertEqual(self.scan()['findings'], [])

    def test_created_ingredient_with_its_own_amount_is_not_the_unquantified_duplicate(self):
        self.regular()
        self.created(amount=5)
        self.assertEqual(self.scan()['findings'], [])

    def test_plain_weighing_instruction_is_reported_for_review(self):
        self.instruction('Reis einwiegen')
        result = self.scan()
        self.assertEqual(result['counts'], {'missing_weighing_scale': 1})
        self.assertTrue(result['findings'][0]['review'])

    def test_standard_ingredient_screen_and_on_top_weighing_are_accepted(self):
        self.instruction('Reis einwiegen')
        self.regular('Langkornreis', amount=60)
        self.assertEqual(self.scan()['findings'], [])
        self.db.execute('UPDATE guidedIngredientStepText SET guidedIngredientStepTextAttribute_id=3,isPredefined=0')
        self.db.execute('UPDATE guidedIngredientStepIngredient SET guidedIngredientStepWeighingAttribute_id=2')
        self.assertEqual(self.scan()['findings'], [])

    def test_custom_explanation_instead_of_native_main_ingredient_display_is_found(self):
        self.instruction('Reis einwiegen')
        self.regular('Langkornreis', text_type=3, predefined=0)
        self.assertEqual(self.scan()['counts'], {'nonstandard_main_weighing_display': 1})

    def test_scale_without_quantity_and_gram_ingredient_without_scale_are_found(self):
        self.instruction('Reis einwiegen')
        self.regular('Reis', amount=None)
        self.assertEqual(self.scan()['counts'], {'missing_weighing_amount': 1})
        self.db.execute('UPDATE guidedIngredientStepIngredient SET guidedIngredientStepWeighingAttribute_id=3')
        self.assertEqual(self.scan()['counts'], {'inactive_weighing_ingredient': 1, 'missing_weighing_scale': 1})

    def test_source_coverage_and_unicode_are_checked(self):
        source = self.root / 'recipes'
        source.mkdir()
        for uid in ('test1', 'missing'):
            (source / (uid + '.yaml')).write_text(json.dumps(dict(recipeSections=[dict(
                instructions=['Öl einwiegen.'])])), encoding='utf-8')
        (source / 'broken.yaml').write_text('not json', encoding='utf-8')
        self.regular()
        self.created('O\u0308l')
        result = self.scan(source)
        self.assertEqual(result['counts'], {'duplicate_unquantified_ingredient': 1})
        self.assertEqual(result['sources']['recipes'], 3)
        self.assertEqual(result['sources']['weighingMentions'], 2)
        self.assertEqual(result['sources']['missingDatabaseIds'], ['broken', 'missing'])
        self.assertEqual(result['sources']['weighingRecipesWithoutExportedWeighingText'], ['missing', 'test1'])
        self.assertEqual(len(result['sources']['sourceErrors']), 1)

    def test_missing_database_is_never_created(self):
        missing = self.root / 'missing.sdb'
        with self.assertRaises(sqlite3.OperationalError):
            audit(missing)
        self.assertFalse(missing.exists())

    def test_cli_report_cannot_overwrite_the_input_database_or_a_recipe_source(self):
        self.db.commit()
        before = self.database.read_bytes()
        recipes = self.root / 'recipe'
        recipes.mkdir()
        for output in (self.database, recipes / 'test1.json'):
            with self.subTest(output=output), redirect_stderr(io.StringIO()), patch('sys.argv',
                    ['audit', str(self.database), '--recipes', str(recipes), '--output', str(output)]):
                with self.assertRaises(SystemExit) as error:
                    main()
                self.assertEqual(error.exception.code, 2)
        self.assertEqual(self.database.read_bytes(), before)
        self.assertEqual(list(recipes.iterdir()), [])


if __name__ == '__main__':
    unittest.main()
