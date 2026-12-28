import json
import os
from contextlib import closing
from pathlib import Path
import shutil
import sqlite3
import tempfile
import unittest

from build_selection import check_sources, verify_export, run_converter
from conversion_cache import prepare_selection, read_cache, fingerprint, source_hash
from conversion_cache import selected_database, restrict_database, database_copy, file_hash, store_selection_image
from unittest.mock import Mock, patch


class ConversionCacheTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.data = self.root / 'tmdata'
        self.data.mkdir()
        self.converter = self.root / 'converter.jar'
        self.converter.write_bytes(b'compiler-v1')
        self.calls = []
        self.job = 0

    def stage(self, recipes):
        self.job += 1
        name = f'Auswahl_20261116_100000_{self.job:08x}'
        workspace = self.root / 'selection-jobs' / name
        staged = workspace / name / 'import'
        staged.mkdir(parents=True)
        for uid, value in recipes.items():
            (staged / (uid + '.yaml')).write_text(json.dumps({
                'name': value, 'locale': 'de-DE', 'devices': ['TM5'],
                'recipeSections': [{'ingredients': ['1 TL Salz'], 'instructions': ['Salz bereitstellen.']}]
            }), encoding='utf-8')
            (staged / (uid + '.jpg')).write_bytes(b'\xff\xd8\xffphoto')
        check_sources(workspace / name)
        return workspace, name

    def convert(self, root, name, reuse):
        book = root / name
        imports = sorted((book / 'import').glob('*.yaml'))
        self.calls.append((reuse, [p.stem for p in imports]))
        db = book / 'export/ext.sdb'
        db.parent.mkdir(exist_ok=True)
        with closing(sqlite3.connect(db)) as connection, connection:
            connection.execute('PRAGMA foreign_keys=ON')
            if not reuse:
                schema = Path(__file__).parents[1] / 'recipeton-tmdata-service/src/main/resources/schema.sql'
                connection.executescript(schema.read_text(encoding='utf-8'))
                connection.execute("INSERT INTO recipeDifficulty VALUES (0, 'test')")
                connection.execute("INSERT INTO recipePrice VALUES (0, 'test')")
                connection.execute("INSERT INTO recipeCategory VALUES (1, 'category', 1, 1, 3, 4)")
                connection.execute("INSERT INTO country VALUES (1,'DE')")
                connection.execute("INSERT INTO language VALUES (1,'de')")
                connection.execute("INSERT INTO locale VALUES (1,1,1,1,2)")
                connection.execute("INSERT INTO recipeLangAttribute VALUES (1,'title')")
                connection.execute("INSERT INTO recipeLangAttribute VALUES (4,'background')")
            recipes = book / 'recipe'
            recipes.mkdir(exist_ok=True)
            photos = book / 'export/material/photo/150x150'
            photos.mkdir(parents=True, exist_ok=True)
            (photos / 'shared.png').write_bytes(b'shared asset')
            for path in imports:
                recipe = json.loads(path.read_text(encoding='utf-8'))
                connection.execute('INSERT INTO recipe(uid, originalTitle, year, servingQuantity, '
                                   'version, createdts, lastchangedts, isDeleted) VALUES (?, ?, 2026, 1, 0, 1, 1, 0)',
                                   (path.stem, recipe['name']))
                recipe_id = connection.execute('SELECT id FROM recipe WHERE uid=?', (path.stem,)).fetchone()[0]
                title = recipe['name']
                sort_key = '\x06F\x04' + title[2:] if title.startswith('- ') else title
                connection.execute('INSERT INTO recipeLang VALUES (?,1,1,?,?)', (recipe_id, title, sort_key))
                connection.execute('INSERT INTO recipeLang VALUES (?,4,1,?,?)', (recipe_id, 'Original background', 'background'))
                connection.execute('INSERT INTO recipe_recipeCategory VALUES (?, 1)', (recipe_id,))
                shutil.copy2(path.with_suffix('.jpg'), photos)
                shutil.move(str(path.with_suffix('.jpg')), recipes)
                shutil.move(str(path), recipes)
            summary = [dict(uid=uid, title=title, keywords=[]) for uid, title in
                       connection.execute('SELECT uid, originalTitle FROM recipe ORDER BY uid')]
        (book / (name + '.json')).write_text(json.dumps(summary), encoding='utf-8')

    def prepare(self, recipes, convert=None):
        workspace, name = self.stage(recipes)
        stats = prepare_selection(workspace, name, self.data, self.converter, convert or self.convert,
                                  verify_export, lambda message: None)
        return workspace / name, stats

    def test_cold_build_then_subset_and_readdition_do_not_start_java(self):
        original, stats = self.prepare({'r1': 'Suppe', 'r2': 'Kuchen'})
        original_db = (original / 'export/ext.sdb').read_bytes()
        self.assertEqual(stats, dict(reused=0, converted=2, cached=2))
        with patch('conversion_cache.read_cache', side_effect=AssertionError('prepared superset should avoid the pool')):
            subset, stats = self.prepare({'r2': 'Kuchen'})
        self.assertEqual(stats, dict(reused=1, converted=0, cached=2))
        self.assertEqual(verify_export(subset, {'r2'}), 0)
        with closing(sqlite3.connect(subset / 'export/ext.sdb')) as connection:
            self.assertEqual(connection.execute('SELECT uid FROM recipe').fetchall(), [('r2',)])
            self.assertEqual(connection.execute('PRAGMA foreign_key_check').fetchall(), [])
            self.assertEqual(connection.execute("SELECT name FROM sqlite_master WHERE name LIKE 'rc_delete_%'").fetchall(), [])
            with closing(sqlite3.connect(original / 'export/ext.sdb')) as before:
                self.assertEqual(connection.execute("SELECT name, sql FROM sqlite_master WHERE type='index' ORDER BY name").fetchall(),
                                 before.execute("SELECT name, sql FROM sqlite_master WHERE type='index' ORDER BY name").fetchall())
        with patch('conversion_cache.selected_database', side_effect=AssertionError('recent selection should be prepared')):
            self.prepare({'r1': 'Suppe', 'r2': 'Kuchen'})
        self.assertEqual(self.calls, [(False, ['r1', 'r2'])])
        self.assertEqual((original / 'export/ext.sdb').read_bytes(), original_db)
        self.assertTrue((subset / 'export/material/photo/150x150/shared.png').is_file())

    def test_completed_image_is_not_reused_with_a_different_converter(self):
        book, _ = self.prepare({'r1': 'Suppe'})
        image = book / (book.name + '.iso')
        image.write_bytes(b'fake verified ISO fixture')
        store_selection_image(self.data, book.parent, image)
        self.converter.write_bytes(b'compiler-v2')
        _, stats = self.prepare({'r1': 'Suppe'})
        self.assertEqual(stats['converted'], 1)
        self.assertEqual(len(self.calls), 2)

    def test_old_piece_label_images_are_reassembled_without_reconverting_the_pool(self):
        def convert_with_count_unit(root, name, reuse):
            self.convert(root, name, reuse)
            with closing(sqlite3.connect(root / name / 'export/ext.sdb')) as db, db:
                db.execute("INSERT INTO unitNotationPriority VALUES (1,'recipe')")
                db.execute("INSERT INTO unitNotationLangAttribute VALUES (1,'name')")
                db.execute('INSERT INTO unit VALUES (1,1,0)')
                db.execute('INSERT INTO unitNotation VALUES (1,1,1)')
                db.execute("INSERT INTO unitNotationLang VALUES (1,1,1,'Stück','count-key')")

        with patch('conversion_cache.SELECTION_VERSION', 5), patch('conversion_cache.apply_ingredient_unit_display'):
            old, _ = self.prepare({'r1': 'Test'}, convert_with_count_unit)
            image = old / (old.name + '.iso')
            image.write_bytes(b'old selection image with piece labels')
            store_selection_image(self.data, old.parent, image)
        cached, _, _ = read_cache(self.data / '.conversion-cache', fingerprint(self.converter))
        old_db = (old / 'export/ext.sdb').read_bytes()
        pool_hash = file_hash(cached / 'export/ext.sdb')
        new, stats = self.prepare({'r1': 'Test'}, Mock(side_effect=AssertionError('must reuse converted recipes')))
        self.assertEqual(stats['converted'], 0)
        self.assertEqual(len(self.calls), 1)
        self.assertFalse((new / (new.name + '.iso')).exists())
        self.assertEqual((old / 'export/ext.sdb').read_bytes(), old_db)
        self.assertEqual(file_hash(cached / 'export/ext.sdb'), pool_hash)
        with closing(sqlite3.connect(new / 'export/ext.sdb')) as db:
            self.assertEqual(db.execute('SELECT text FROM unitNotationLang').fetchall(), [('',)])
        with closing(sqlite3.connect(cached / 'export/ext.sdb')) as db:
            self.assertEqual(db.execute('SELECT text FROM unitNotationLang').fetchall(), [('Stück',)])
        # The corrected ready-made selection can still take the normal fast path.
        with patch('conversion_cache.selected_database', side_effect=AssertionError('ready selection should be reused')):
            _, again = self.prepare({'r1': 'Test'})
        self.assertEqual(again['converted'], 0)

    def test_old_pool_copies_are_retired_without_deleting_library_or_published_books(self):
        first, _ = self.prepare({'r1': 'Suppe'})
        for recipes in ({'r1':'Suppe','r2':'Brot'}, {'r1':'Suppe','r2':'Brot','r3':'Kuchen'}):
            self.prepare(recipes)
        root = self.data / '.conversion-cache'
        pools = [p for p in root.iterdir() if p.is_dir() and len(p.name) == 32]
        self.assertEqual(len(pools), 2)
        self.assertTrue(first.exists())
        retired = list((self.data / '.conversion-retired').iterdir())
        self.assertEqual(len(retired), 1)
        self.assertTrue((retired[0] / 'recipe/r1.yaml').is_file())

    def test_new_and_changed_recipes_only_are_converted_and_preserve_other_ids(self):
        original, _ = self.prepare({'r1': 'Suppe', 'r2': 'Kuchen'})
        changed, stats = self.prepare({'r1': 'Andere Suppe', 'r2': 'Kuchen', 'r3': 'Brot'})
        self.assertEqual(stats, dict(reused=1, converted=2, cached=3))
        self.assertEqual(self.calls[-1], (True, ['r1', 'r3']))
        with closing(sqlite3.connect(original / 'export/ext.sdb')) as before, closing(sqlite3.connect(changed / 'export/ext.sdb')) as after:
            self.assertEqual(before.execute("SELECT * FROM recipe WHERE uid='r2'").fetchall(),
                             after.execute("SELECT * FROM recipe WHERE uid='r2'").fetchall())
            self.assertEqual(after.execute("SELECT originalTitle FROM recipe WHERE uid='r1'").fetchone(), ('Andere Suppe',))

    def test_picture_change_invalidates_only_its_recipe(self):
        self.prepare({'r1': 'Suppe', 'r2': 'Kuchen'})
        workspace, name = self.stage({'r1': 'Suppe', 'r2': 'Kuchen'})
        (workspace / name / 'import/r1.jpg').write_bytes(b'\xff\xd8\xffnew photo')
        stats = prepare_selection(workspace, name, self.data, self.converter, self.convert, verify_export, lambda _: None)
        self.assertEqual(stats['converted'], 1)
        self.assertEqual(self.calls[-1], (True, ['r1']))

    def test_week_marker_uses_cached_rows_without_java_or_copying_the_pool(self):
        original, _ = self.prepare({'r1': 'Äpfel & Öl', 'r2': 'Kuchen'})
        pointer = (self.data / '.conversion-cache/current.json').read_bytes()
        cached, _, _ = read_cache(self.data / '.conversion-cache', fingerprint(self.converter))
        before_db = file_hash(cached / 'export/ext.sdb')
        before_source = (cached / 'recipe/r1.yaml').read_bytes()
        with patch('conversion_cache.copy_tree', side_effect=AssertionError('must not copy entire pool')):
            marked, stats = self.prepare({'r1': '- Äpfel & Öl', 'r2': 'Kuchen'})
        self.assertEqual(stats, dict(reused=2, converted=0, cached=2))
        self.assertEqual(len(self.calls), 1)
        self.assertEqual((self.data / '.conversion-cache/current.json').read_bytes(), pointer)
        self.assertEqual(file_hash(cached / 'export/ext.sdb'), before_db)
        self.assertEqual((cached / 'recipe/r1.yaml').read_bytes(), before_source)
        self.assertEqual(json.loads((marked.parent / 'conversion-profile.json').read_text())['weeklyTitleChanges'], 1)
        with closing(sqlite3.connect(original / 'export/ext.sdb')) as a, closing(sqlite3.connect(marked / 'export/ext.sdb')) as b:
            title = b.execute('SELECT text,sortKey FROM recipeLang WHERE recipe_id=1 AND recipeLangAttribute_id=1').fetchone()
            self.assertEqual(title, ('- Äpfel & Öl', '\x06F\x04Äpfel & Öl'))
            for table, condition in [('recipeLang', 'WHERE recipeLangAttribute_id=4'), ('recipe_recipeCategory', ''),
                                     ('recipeStep', ''), ('recipeIngredient', ''), ('tmControl', '')]:
                self.assertEqual(a.execute(f'SELECT * FROM {table} {condition}').fetchall(),
                                 b.execute(f'SELECT * FROM {table} {condition}').fetchall(), table)
        self.assertEqual(verify_export(marked, {'r1', 'r2'}), 0)
        again, stats = self.prepare({'r1': '- Äpfel & Öl', 'r2': 'Kuchen'})
        self.assertEqual(stats['converted'], 0)
        self.assertEqual(len(self.calls), 1)

    def test_marker_removal_from_a_legacy_marked_pool_is_fast_and_preserves_binary_sort_keys(self):
        self.prepare({'r1': '- Suppe'})
        cached, _, _ = read_cache(self.data / '.conversion-cache', fingerprint(self.converter))
        with closing(sqlite3.connect(cached / 'export/ext.sdb')) as db, db:
            db.execute('UPDATE recipeLang SET sortKey=? WHERE recipeLangAttribute_id=1', (b'\x06F\x04\xffsuffix',))
        with patch('conversion_cache.read_selection_superset', return_value=None):
            restored, stats = self.prepare({'r1': 'Suppe'})
        self.assertEqual(stats['converted'], 0)
        self.assertEqual(len(self.calls), 1)
        with closing(sqlite3.connect(restored / 'export/ext.sdb')) as db:
            self.assertEqual(db.execute('SELECT text,sortKey FROM recipeLang WHERE recipeLangAttribute_id=1').fetchone(),
                             ('Suppe', b'\xffsuffix'))

    def test_marker_plus_new_recipe_only_converts_the_new_recipe(self):
        self.prepare({'r1': 'Suppe', 'r2': 'Kuchen'})
        result, stats = self.prepare({'r1': '- Suppe', 'r2': 'Kuchen', 'r3': 'Brot'})
        self.assertEqual(stats, dict(reused=2, converted=1, cached=3))
        self.assertEqual(self.calls[-1], (True, ['r3']))
        self.assertEqual(verify_export(result, {'r1', 'r2', 'r3'}), 0)
        cached, _, _ = read_cache(self.data / '.conversion-cache', fingerprint(self.converter))
        self.assertEqual(json.loads((cached / 'recipe/r1.yaml').read_text())['name'], 'Suppe')

    def test_marker_does_not_hide_photo_or_instruction_changes(self):
        self.prepare({'r1': 'Suppe'})
        workspace, name = self.stage({'r1': '- Suppe'})
        path = workspace / name / 'import/r1.yaml'
        recipe = json.loads(path.read_text())
        recipe['recipeSections'][0]['instructions'] = ['Salz und Wasser bereitstellen.']
        path.write_text(json.dumps(recipe))
        stats = prepare_selection(workspace, name, self.data, self.converter, self.convert, verify_export, lambda _: None)
        self.assertEqual(stats['converted'], 1)
        workspace, name = self.stage({'r1': 'Suppe'})
        (workspace / name / 'import/r1.jpg').write_bytes(b'\xff\xd8\xffdifferent')
        stats = prepare_selection(workspace, name, self.data, self.converter, self.convert, verify_export, lambda _: None)
        self.assertEqual(stats['converted'], 1)

    def test_bad_marker_sort_metadata_fails_without_committing_selection_cache(self):
        self.prepare({'r1': '- Suppe'})
        pointer = (self.data / '.selection-cache/current.json').read_bytes()
        cached, _, _ = read_cache(self.data / '.conversion-cache', fingerprint(self.converter))
        with closing(sqlite3.connect(cached / 'export/ext.sdb')) as db, db:
            db.execute("UPDATE recipeLang SET sortKey='wrong' WHERE recipeLangAttribute_id=1")
        with patch('conversion_cache.read_selection_superset', return_value=None):
            with self.assertRaisesRegex(ValueError, 'Sortierschluessel'):
                self.prepare({'r1': 'Suppe'})
        self.assertEqual((self.data / '.selection-cache/current.json').read_bytes(), pointer)
        self.assertEqual(len(self.calls), 1)

    def test_isolated_benchmark_never_calls_java_or_changes_original_cache(self):
        from benchmark_cached_selection import benchmark
        from contextlib import redirect_stdout
        from io import StringIO
        self.prepare({'r1': 'Suppe', 'r2': 'Kuchen'})
        pointer = (self.data / '.conversion-cache/current.json').read_bytes()
        with redirect_stdout(StringIO()):
            results = benchmark(self.data, self.root / 'benchmark', self.converter)
        self.assertEqual([row['case'] for row in results], ['baseline', 'weekly-toggle', 'repeat-weekly', 'remove-one'])
        self.assertTrue(all(row['converted'] == 0 for row in results))
        self.assertEqual((self.data / '.conversion-cache/current.json').read_bytes(), pointer)
        self.assertEqual(len(self.calls), 1)
        with self.assertRaisesRegex(ValueError, 'NEW output'):
            benchmark(self.data, self.data / 'nested', self.converter)

    def test_week_marker_reuses_small_prepared_selection_without_reading_full_pool(self):
        self.prepare({'r1': 'Suppe', 'r2': 'Kuchen'})
        with patch('conversion_cache.read_cache', side_effect=AssertionError('must use prepared selection')):
            _, stats = self.prepare({'r1': '- Suppe', 'r2': 'Kuchen'})
        self.assertEqual(stats['converted'], 0)
        self.assertEqual(len(self.calls), 1)

    def test_week_marker_preserves_unicode_whitespace_like_java_trim(self):
        self.prepare({'r1': '\u00a0Suppe\u00a0'})
        result, stats = self.prepare({'r1': '- \u00a0Suppe\u00a0'})
        self.assertEqual(stats['converted'], 0)
        with closing(sqlite3.connect(result / 'export/ext.sdb')) as db:
            self.assertEqual(db.execute('SELECT originalTitle FROM recipe').fetchone()[0], '- \u00a0Suppe\u00a0')

    def test_prewarmed_selections_are_indexed_and_more_than_eight_are_retained(self):
        recipes = {f'r{i}': f'Suppe {i}' for i in range(4)}
        # Fixtures may live on a small RAM disk; capacity is a separate policy.
        with patch('conversion_cache.shutil.disk_usage', return_value=Mock(free=8*1024**3)):
            self.prepare(recipes)
            for mask in range(1, 10):
                self.prepare({uid: ('- ' if mask & (1 << i) else '') + title
                              for i, (uid, title) in enumerate(recipes.items())})
        cache = self.data / '.selection-cache'
        index = json.loads((cache / 'index.json').read_text())['selections']
        self.assertEqual(len(index), 10)
        self.assertEqual(len(self.calls), 1)
        with patch('conversion_cache.selected_database', side_effect=AssertionError('indexed selection should be reused')):
            self.prepare(recipes)

    def test_configured_selection_limit_bounds_prewarming(self):
        recipes = {f'r{i}': f'Suppe {i}' for i in range(4)}
        self.prepare(recipes)
        with patch.dict(os.environ, {'RECIPETON_SELECTION_CACHE_LIMIT': '8'}), \
                patch('conversion_cache.shutil.disk_usage', return_value=Mock(free=8*1024**3)):
            for mask in range(1, 10):
                self.prepare({uid: ('- ' if mask & (1 << i) else '') + title
                              for i, (uid, title) in enumerate(recipes.items())})
        self.assertEqual(len(json.loads((self.data / '.selection-cache/index.json').read_text())['selections']), 8)

    @unittest.skipUnless(os.name == 'posix', 'Fingerprint receipts use Unix ctime')
    def test_converter_receipt_detects_same_size_write_with_restored_mtime(self):
        from conversion_cache import cached_fingerprint
        root = self.data / '.conversion-cache'
        root.mkdir()
        original = cached_fingerprint(self.converter, root)
        with patch('conversion_cache.file_hash', side_effect=AssertionError('unchanged binary must not be rehashed')):
            self.assertEqual(cached_fingerprint(self.converter, root), original)
        info = self.converter.stat()
        self.converter.write_bytes(b'compiler-v2')
        os.utime(self.converter, ns=(info.st_atime_ns, info.st_mtime_ns))
        self.assertNotEqual(cached_fingerprint(self.converter, root), original)

    def test_api_null_fields_and_non_null_java_staging_have_the_same_hash(self):
        workspace, name = self.stage({'r1': 'Suppe'})
        path = workspace / name / 'import/r1.yaml'
        original = source_hash(path)
        recipe = json.loads(path.read_text(encoding='utf-8'))
        recipe['rating'] = None
        recipe['recipeSections'][0]['name'] = None
        path.write_text(json.dumps(recipe, indent=4), encoding='utf-8')
        self.assertEqual(source_hash(path), original)
        recipe['recipeSections'][0]['ingredients'][0] = '2 TL Salz'
        path.write_text(json.dumps(recipe), encoding='utf-8')
        self.assertNotEqual(source_hash(path), original)

    def test_converter_change_does_not_reuse_an_incompatible_database(self):
        self.prepare({'r1': 'Suppe'})
        self.converter.write_bytes(b'compiler-v2')
        self.prepare({'r1': 'Suppe'})
        self.assertEqual(self.calls, [(False, ['r1']), (False, ['r1'])])

    def test_full_pool_hit_does_not_build_unnecessary_deletion_indexes(self):
        self.prepare({'r1': 'Suppe', 'r2': 'Kuchen'})
        with patch('conversion_cache.deletion_indexes') as indexes, \
                patch('conversion_cache.selected_database', side_effect=AssertionError('selection should be prepared')):
            _, stats = self.prepare({'r1': 'Suppe', 'r2': 'Kuchen'})
            indexes.assert_not_called()
            self.assertEqual(stats['converted'], 0)

    def test_exact_selection_trusts_cached_export_and_image_without_reading_pool(self):
        original, _ = self.prepare({'r1': 'Suppe', 'r2': 'Kuchen'})
        image = original / (original.name + '.iso')
        image.write_bytes(b'finished cookstick image')
        store_selection_image(self.data, original.parent, image)
        workspace, name = self.stage({'r1': 'Suppe', 'r2': 'Kuchen'})
        with patch('conversion_cache.read_cache', side_effect=AssertionError('pool must not be read')), \
                patch('conversion_cache.selected_database', side_effect=AssertionError('database must not be rebuilt')):
            stats = prepare_selection(workspace, name, self.data, self.converter, self.convert,
                                      lambda *_: (_ for _ in ()).throw(AssertionError('must not audit')),
                                      lambda _: None)
        self.assertEqual(stats, dict(reused=2, converted=0, cached=2))
        self.assertEqual((workspace / name / (name + '.iso')).read_bytes(), b'finished cookstick image')

    def test_direct_selection_matches_cascades_for_every_table_and_preserves_source(self):
        original, _ = self.prepare({'r1': 'Suppe', 'r2': 'Kuchen'})
        pool, _, _ = read_cache(self.data / '.conversion-cache', fingerprint(self.converter))
        source = pool / 'export/ext.sdb'
        with closing(sqlite3.connect(source)) as db, db:
            ids = dict(db.execute('SELECT uid,id FROM recipe'))
            db.execute("INSERT INTO recipePathType VALUES (1,'test')")
            db.execute("INSERT INTO recipeLinkType VALUES (1,'test')")
            db.execute("INSERT INTO recipeRecentlySyncedType VALUES (1,'test')")
            for number, uid in enumerate(('r1', 'r2'), 1):
                db.execute('INSERT INTO recipeStep VALUES (?,?,NULL,1,1)', (number, ids[uid]))
                db.execute('INSERT INTO recipePath VALUES (?,?,1)', (number, ids[uid]))
                db.execute('INSERT INTO recipePathEntry VALUES (?,?,?,1,1,0)', (number, number, number))
            db.execute('INSERT INTO recipeLink VALUES (?,?,1)', (ids['r1'], ids['r2']))
        before = file_hash(source)
        for number, keep in enumerate(({'r1'}, {'r2'}, {'r1', 'r2'}, set())):
            legacy, direct = self.root / f'old{number}.db', self.root / f'new{number}.db'
            database_copy(source, legacy)
            restrict_database(legacy, keep, categories=True)
            selected_database(source, direct, keep)
            with closing(sqlite3.connect(legacy)) as a, closing(sqlite3.connect(direct)) as b:
                schema = "SELECT type,name,sql FROM sqlite_master WHERE name NOT LIKE 'rc_select_%' ORDER BY type,name"
                self.assertEqual(a.execute(schema).fetchall(), b.execute(schema).fetchall())
                for (table,) in a.execute("SELECT name FROM sqlite_master WHERE type='table'"):
                    query = f'SELECT * FROM "{table}"'
                    self.assertCountEqual(a.execute(query).fetchall(), b.execute(query).fetchall(), table)
                self.assertEqual(b.execute('PRAGMA foreign_key_check').fetchall(), [])
        self.assertEqual(file_hash(source), before)

    def test_direct_selection_rejects_missing_recipe_without_committing_output(self):
        original, _ = self.prepare({'r1': 'Suppe'})
        target = self.root / 'missing.db'
        with self.assertRaisesRegex(ValueError, 'fehlt'):
            selected_database(original / 'export/ext.sdb', target, {'absent'})
        self.assertFalse(target.exists())
        self.assertEqual(list(self.root.glob('missing.db.part-*')), [])

    def test_direct_selection_rejects_trigger_semantics_it_cannot_preserve(self):
        original, _ = self.prepare({'r1': 'Suppe'})
        source = original / 'export/ext.sdb'
        with closing(sqlite3.connect(source)) as db:
            db.execute('CREATE TRIGGER custom_delete AFTER DELETE ON recipe BEGIN DELETE FROM recipeImport; END')
        with self.assertRaisesRegex(ValueError, 'Datenbankschema'):
            selected_database(source, self.root / 'trigger.db', {'r1'})

    def test_compact_assets_preserves_shared_and_unrelated_materials(self):
        original, _ = self.prepare({'r1': 'Suppe', 'r2': 'Kuchen'})
        source = original / 'export/ext.sdb'
        with closing(sqlite3.connect(source)) as db, db:
            ids = dict(db.execute('SELECT uid,id FROM recipe'))
            db.executemany('INSERT INTO recipeGroup VALUES (?)', [(1,), (2,)])
            db.executemany('INSERT INTO recipe_recipeGroup VALUES (?,?)',
                           [(ids['r1'], 1), (ids['r2'], 2)])
            db.execute("INSERT INTO materialType VALUES (1,'photo')")
            db.execute("INSERT INTO materialStorageLocationType VALUES (1,'filename')")
            for number, filename in enumerate(('r1.jpg', 'r2.jpg', 'shared.jpg', 'theme.png'), 1):
                db.execute('INSERT INTO material VALUES (?,1,NULL)', (number,))
                db.execute('INSERT INTO materialObject VALUES (?,?)', (number, number))
                db.execute('INSERT INTO materialStorageLocation VALUES (?,1,?)', (number, filename))
                db.execute('INSERT INTO material_materialStorageLocation VALUES (?,?)', (number, number))
            for uid, material in [('r1', 1), ('r2', 2), ('r1', 3), ('r2', 3)]:
                db.execute('INSERT INTO recipe_materialObject VALUES (?,?,1,1)', (ids[uid], material))
        output = self.root / 'compact.db'
        omitted = selected_database(source, output, {'r2'}, compact_assets=True)
        self.assertEqual(omitted, {'r1.jpg'})
        with closing(sqlite3.connect(output)) as db:
            self.assertEqual({r[0] for r in db.execute('SELECT source FROM materialStorageLocation')},
                             {'r2.jpg', 'shared.jpg', 'theme.png'})
            self.assertEqual(db.execute('SELECT id FROM recipeGroup').fetchall(), [(2,)])
            self.assertEqual(db.execute('PRAGMA foreign_key_check').fetchall(), [])

    @unittest.skipUnless(os.name == 'posix', 'Receipt optimization uses Unix change timestamps')
    def test_verified_cache_receipt_reused_but_same_size_restored_mtime_tampering_fails(self):
        self.prepare({'r1': 'Suppe'})
        root = self.data / '.conversion-cache'
        key = fingerprint(self.converter)
        book, _, _ = read_cache(root, key)
        with patch('conversion_cache.hash_sources', side_effect=AssertionError('Unexpected rehash')):
            read_cache(root, key)
        photo = book / 'export/material/photo/150x150/r1.jpg'
        before = photo.stat()
        photo.write_bytes(b'x' * before.st_size)
        os.utime(photo, ns=(before.st_atime_ns, before.st_mtime_ns))
        with self.assertRaisesRegex(ValueError, 'Cache beschädigt'):
            read_cache(root, key)

    @unittest.skipUnless(os.name == 'posix', 'Receipt optimization uses Unix change timestamps')
    def test_added_export_file_invalidates_verified_cache_receipt(self):
        self.prepare({'r1': 'Suppe'})
        root = self.data / '.conversion-cache'
        key = fingerprint(self.converter)
        book, _, _ = read_cache(root, key)
        (book / 'export/unexpected.txt').write_text('added')
        with self.assertRaisesRegex(ValueError, 'Cache beschädigt'):
            read_cache(root, key)

    def test_failed_conversion_retains_previous_cache_and_releases_lock(self):
        self.prepare({'r1': 'Suppe'})
        pointer = self.data / '.conversion-cache/current.json'
        before = pointer.read_bytes()
        def fail(*args):
            raise RuntimeError('converter failed')
        with self.assertRaisesRegex(RuntimeError, 'converter failed'):
            self.prepare({'r1': 'Suppe', 'r2': 'Kuchen'}, fail)
        self.assertEqual(pointer.read_bytes(), before)
        self.prepare({'r1': 'Suppe'})
        self.assertEqual(len(self.calls), 1)

    def test_tampered_cache_fails_closed_without_running_java(self):
        self.prepare({'r1': 'Suppe'})
        shutil.rmtree(self.data / '.selection-cache')
        cached, _, _ = read_cache(self.data / '.conversion-cache', fingerprint(self.converter))
        (cached / 'export/material/photo/150x150/r1.jpg').write_bytes(b'corrupt')
        with self.assertRaisesRegex(ValueError, 'Cache beschädigt'):
            read_cache(self.data / '.conversion-cache', fingerprint(self.converter))
        self.assertEqual(len(self.calls), 1)

    def test_initialized_database_flags_only_used_for_a_validated_cache(self):
        with patch('build_selection.subprocess.run') as run:
            run_converter(self.root, 'Book', self.converter, reuse=True)
            self.assertIn('-Dfile.encoding=UTF-8', run.call_args.args[0])
            self.assertIn('--spring.sql.init.mode=never', run.call_args.args[0])
            self.assertIn('--recipeton.reuseInitializedDatabase=true', run.call_args.args[0])
            run_converter(self.root, 'Book', self.converter, reuse=False)
            self.assertNotIn('--spring.sql.init.mode=never', run.call_args.args[0])

    def test_interrupted_progress_terminates_only_its_owned_converter_child(self):
        workspace, name = self.stage({'r1': 'Suppe'})
        child = Mock()
        child.poll.return_value = None
        child.wait.return_value = 0
        def interrupted(*args):
            raise RuntimeError('progress interrupted')
        with patch('build_selection.subprocess.Popen', return_value=child):
            with self.assertRaisesRegex(RuntimeError, 'progress interrupted'):
                run_converter(workspace, name, self.converter, log_path=workspace / 'converter.log', report=interrupted)
        child.terminate.assert_called_once_with()
        child.kill.assert_not_called()


if __name__ == '__main__':
    unittest.main()
