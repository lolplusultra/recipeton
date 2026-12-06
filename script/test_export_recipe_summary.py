from contextlib import closing
from pathlib import Path
import sqlite3
import tempfile
import unittest

from export_recipe_summary import recipe_summary


class SummaryTest(unittest.TestCase):
    def setUp(self):
        self.temp = tempfile.TemporaryDirectory()
        self.addCleanup(self.temp.cleanup)
        self.path = Path(self.temp.name) / 'ext.sdb'
        with closing(sqlite3.connect(self.path)) as connection, connection:
            connection.executescript('''
                CREATE TABLE language(id INTEGER, code TEXT);
                CREATE TABLE country(id INTEGER, code TEXT);
                CREATE TABLE locale(id INTEGER, language_id INTEGER, country_id INTEGER);
                CREATE TABLE recipe(id INTEGER, uid TEXT);
                CREATE TABLE recipeLang(recipe_id INTEGER, recipeLangAttribute_id INTEGER, locale_id INTEGER, text TEXT);
                CREATE TABLE recipeCategoryLang(recipeCategory_id INTEGER, recipeCategoryLangAttribute_id INTEGER, locale_id INTEGER, text TEXT);
                CREATE TABLE recipe_recipeCategory(recipe_id INTEGER, recipeCategory_id INTEGER);
                INSERT INTO language VALUES(1,'en'),(2,'de');
                INSERT INTO country VALUES(1,'GB'),(2,'DE');
                INSERT INTO locale VALUES(1,1,1),(2,2,2),(3,1,1);
                INSERT INTO recipe VALUES(1,'r1'),(2,'r2');
                INSERT INTO recipeLang VALUES(1,1,1,'Apple'),(1,1,2,'Äpfel'),(1,2,2,'Not a title'),(2,1,3,'Later'),(2,1,1,'Fallback');
                INSERT INTO recipeCategoryLang VALUES(1,1,1,'English'),(1,1,2,'Süß'),(2,1,2,'#A');
                INSERT INTO recipe_recipeCategory VALUES(1,1),(1,2);
            ''')

    def test_locale_fallback_filter_and_read_only(self):
        before = self.path.read_bytes()
        self.assertEqual(recipe_summary(self.path), [
            dict(uid='r1', title='Äpfel', keywords=['Süß']),
            dict(uid='r2', title='Fallback', keywords=[])])
        self.assertEqual(self.path.read_bytes(), before)

    def test_missing_locale_refused(self):
        with self.assertRaises(ValueError):
            recipe_summary(self.path, country='XX')

    def test_missing_title_refused(self):
        with closing(sqlite3.connect(self.path)) as connection, connection:
            connection.execute('DELETE FROM recipeLang WHERE recipe_id=2')
        with self.assertRaises(ValueError):
            recipe_summary(self.path)

    def test_dangling_category_refused(self):
        with closing(sqlite3.connect(self.path)) as connection, connection:
            connection.execute('INSERT INTO recipe_recipeCategory VALUES(1,99)')
        with self.assertRaises(ValueError):
            recipe_summary(self.path)

    def test_duplicate_uid_refused(self):
        with closing(sqlite3.connect(self.path)) as connection, connection:
            connection.execute("UPDATE recipe SET uid='r1'")
        with self.assertRaises(ValueError):
            recipe_summary(self.path)


if __name__ == '__main__':
    unittest.main()
