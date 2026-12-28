"""Presentation-only count units: no source edits or recipe reconversion."""
from pathlib import Path
import sqlite3
import unittest

from conversion_cache import apply_ingredient_unit_display


class Tm5UnitDisplayTest(unittest.TestCase):
    def setUp(self):
        self.db = sqlite3.connect(':memory:')
        self.addCleanup(self.db.close)
        schema = Path(__file__).parents[1] / 'recipeton-tmdata-service/src/main/resources/schema.sql'
        self.db.executescript(schema.read_text(encoding='utf-8'))
        self.db.execute('PRAGMA foreign_keys=ON')
        self.db.execute("INSERT INTO country VALUES (1,'DE')")
        self.db.executemany('INSERT INTO language VALUES (?,?)', [(1, 'de'), (2, 'en')])
        self.db.executemany('INSERT INTO locale VALUES (?,1,?,1,2)', [(1, 1), (2, 2)])
        self.db.execute("INSERT INTO unitNotationPriority VALUES (1,'recipe')")
        self.db.executemany('INSERT INTO unitNotationLangAttribute VALUES (?,?)', [(1, 'name'), (2, 'description')])
        for id, text in enumerate(['Stück', 'Stücke', 'STÜCKEN', 'g', 'TL', 'Prisen', 'Stängel', 'Pck.'], 1):
            self.db.execute('INSERT INTO unit VALUES (?,1,0)', (id,))
            self.db.execute('INSERT INTO unitNotation VALUES (?,?,1)', (id, id))
            self.db.execute('INSERT INTO unitNotationLang VALUES (?,1,1,?,?)', (id, text, text.encode()))
        # A description is not an ingredient unit label, even with identical text.
        self.db.execute("INSERT INTO unitNotationLang VALUES (1,2,1,'Stück','original-description-key')")
        self.db.execute("INSERT INTO unitNotationLang VALUES (1,1,2,'piece','original-english-key')")
        # Language scoping must hold even for an identical foreign-locale name.
        self.db.execute("INSERT INTO unitNotationLang VALUES (2,1,2,'Stück','foreign-name-key')")

    def test_hides_only_german_count_names_and_preserves_every_other_row(self):
        before = self.db.execute('SELECT * FROM unitNotationLang ORDER BY 1,2,3').fetchall()
        other_tables = {table: self.db.execute(f'SELECT * FROM "{table}"').fetchall()
                        for (table,) in self.db.execute("SELECT name FROM sqlite_master WHERE type='table'")
                        if table != 'unitNotationLang'}
        self.assertEqual(apply_ingredient_unit_display(self.db), 3)
        after = self.db.execute('SELECT * FROM unitNotationLang ORDER BY 1,2,3').fetchall()
        for old, new in zip(before, after):
            if old[0] <= 3 and old[1:3] == (1, 1):
                self.assertEqual(new, (*old[:3], '', b''))
            else:
                self.assertEqual(new, old)
        for table, rows in other_tables.items():
            self.assertEqual(self.db.execute(f'SELECT * FROM "{table}"').fetchall(), rows, table)
        unit = self.db.execute('SELECT text FROM unitNotationLang WHERE unitNotation_id=1 '
                               'AND unitNotationLangAttribute_id=1 AND locale_id=1').fetchone()[0]
        self.assertEqual(' '.join(part for part in ('2', unit, 'Eier') if part), '2 Eier')
        self.assertEqual(self.db.execute('PRAGMA foreign_key_check').fetchall(), [])
        self.assertEqual(self.db.execute('PRAGMA integrity_check').fetchall(), [('ok',)])

    def test_is_idempotent_and_preserves_sqlite_sort_key_storage_type(self):
        self.db.execute("UPDATE unitNotationLang SET sortKey='text-key' WHERE unitNotation_id=1 AND locale_id=1 AND unitNotationLangAttribute_id=1")
        self.assertEqual(apply_ingredient_unit_display(self.db), 3)
        self.assertEqual(apply_ingredient_unit_display(self.db), 0)
        self.assertEqual(self.db.execute('SELECT sortKey,typeof(sortKey) FROM unitNotationLang '
                                        'WHERE unitNotation_id=1 AND locale_id=1 AND unitNotationLangAttribute_id=1').fetchone(), ('', 'text'))


if __name__ == '__main__':
    unittest.main()
