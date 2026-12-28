"""Immutable, content-addressed TM5 conversion pool; never accesses USB.

One database holds all previously compiled recipes with their original IDs.
Selections copy retained rows directly with equivalent foreign-key cascade
semantics, keeping original IDs and all shared references. Unreferenced photos
owned only by discarded recipes are omitted from the final image.
Only missing/changed sources start Java. Cache generations are committed only
after the normal independent audit; interrupted work cannot replace a good pool.
"""

from contextlib import closing, contextmanager
import hashlib
import json
import os
from pathlib import Path
import re
import shutil
import sqlite3
import stat
import time
import uuid

from console_progress import emit_progress

VERSION = 2
PROFILE = 'DE-TM5-categories-min1-v1'
SELECTION_VERSION = 6
IDENTIFIER = re.compile(r'[A-Za-z0-9][A-Za-z0-9_-]{0,127}')
JAVA_TRIM = ''.join(chr(value) for value in range(33))


def file_hash(path):
    digest = hashlib.sha256()
    with path.open('rb') as stream:
        for block in iter(lambda: stream.read(1024 * 1024), b''):
            digest.update(block)
    return digest.hexdigest()


def source_hash_data(data, picture):
    """Hash an already parsed recipe and its JPEG bytes without reading either twice."""
    # Spring's API includes null object fields, while the Java selection stager
    # uses NON_NULL. These are the same typed RecipeDefinition, not edits.
    def without_null_fields(value):
        if isinstance(value, dict):
            return {key: without_null_fields(item) for key, item in value.items() if item is not None}
        if isinstance(value, list):
            return [without_null_fields(item) for item in value]
        return value
    digest = hashlib.sha256(json.dumps(without_null_fields(data), ensure_ascii=False, sort_keys=True,
                                      separators=(',', ':')).encode('utf-8'))
    digest.update(hashlib.sha256(picture).digest())
    return digest.hexdigest()


def source_hash(path):
    # JSON formatting does not change the recipe; picture changes do.
    data = json.loads(path.read_text(encoding='utf-8-sig'))
    return source_hash_data(data, path.with_suffix('.jpg').read_bytes())


def fingerprint(converter):
    return hashlib.sha256(f'{VERSION}:{PROFILE}:{file_hash(converter)}'.encode()).hexdigest()


def cached_fingerprint(converter, root):
    """Avoid rereading a 48-MB JAR for every selection on the Zero.

    Unix ctime + inode detects same-size writes even if mtime is restored.
    Other platforms keep hashing; this receipt never changes compatibility.
    """
    if os.name != 'posix':
        return fingerprint(converter)
    path = converter.resolve()
    info = path.stat()
    identity = [str(path), info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns, VERSION, PROFILE]
    receipt = root / '.converter-fingerprint.json'
    try:
        saved = json.loads(receipt.read_text())
        if saved['identity'] == identity and re.fullmatch(r'[a-f0-9]{64}', saved['fingerprint']):
            return saved['fingerprint']
    except (OSError, ValueError, KeyError, TypeError):
        pass
    result = fingerprint(path)
    # Refuse to record a fingerprint if the binary changed while being read.
    after = path.stat()
    if (after.st_ino, after.st_size, after.st_mtime_ns, after.st_ctime_ns) != (info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns):
        raise ValueError('Konverter wurde waehrend der Pruefung veraendert.')
    atomic_json(receipt, dict(identity=identity, fingerprint=result))
    return result


def weekly_title_changes(cached, staged, wanted, changed, alternates=None):
    """Recognize ONLY adding/removing our display marker, never recipe edits.

    Verify the complete typed source and photo hash after replacing the name.
    The immutable conversion pool remains canonical: no second Java import,
    database/picture pool copy or cache generation is needed for presentation.
    """
    if not cached:
        return {}
    _, previous, _ = cached
    if alternates is None:
        alternates = {}
    result = {}
    for uid in sorted(changed & set(previous)):
        if uid not in alternates:
            requested = json.loads((staged / (uid + '.yaml')).read_text(encoding='utf-8-sig'))
            after = requested.get('name')
            if not isinstance(after, str):
                continue
            before = after[2:] if after.startswith('- ') else '- ' + after
            requested['name'] = before
            photo = (staged / (uid + '.jpg')).read_bytes()
            alternates[uid] = (before, after, source_hash_data(requested, photo))
        before, after, digest = alternates[uid]
        # Cryptographically prove all other source fields AND the JPEG agree.
        if previous[uid] == digest:
            result[uid] = (before, after)
    return result


def apply_weekly_titles(database, changes, summary):
    """Patch display metadata in an UNPUBLISHED selection, never cooking data.

    Reuse the converter's exact localized title and sort-key suffix; '- ' maps
    to 06 46 04 (Localization.SORT_KEY_MAP). Works for SQLite TEXT and BLOB keys
    without reimplementing Unicode normalization, translation or the parser.
    Unknown/missing title metadata fails closed. Sources/pool stay untouched.
    """
    updated = {row['uid']: dict(row) for row in summary}
    with closing(sqlite3.connect(database)) as db, db:
        db.execute('PRAGMA foreign_keys=ON')
        for uid, (before, after) in changes.items():
            add = after == '- ' + before
            row = db.execute('SELECT id,originalTitle FROM recipe WHERE uid=?', (uid,)).fetchone()
            if row is None or row[1] != before.strip(JAVA_TRIM) or uid not in updated:
                raise ValueError('Wochenmarkierung: Rezepttitel im Cache stimmt nicht: ' + uid)
            recipe_id = row[0]
            titles = db.execute('SELECT l.locale_id,l.recipeLangAttribute_id,l.text,l.sortKey '
                                'FROM recipeLang l JOIN recipeLangAttribute a ON a.id=l.recipeLangAttribute_id '
                                'WHERE l.recipe_id=? AND a.type=?', (recipe_id, 'title')).fetchall()
            if not titles:
                raise ValueError('Wochenmarkierung: lokalisierter Titel fehlt: ' + uid)
            for locale, attribute, title, sort_key in titles:
                prefix = b'\x06F\x04' if isinstance(sort_key, bytes) else '\x06F\x04'
                if not add and (not title.startswith('- ') or not sort_key.startswith(prefix)):
                    raise ValueError('Wochenmarkierung: Sortierschluessel stimmt nicht: ' + uid)
                text = '- ' + title if add else title[2:]
                key = prefix + sort_key if add else sort_key[len(prefix):]
                db.execute('UPDATE recipeLang SET text=?,sortKey=? WHERE recipe_id=? '
                           'AND locale_id=? AND recipeLangAttribute_id=?', (text, key, recipe_id, locale, attribute))
            title = updated[uid]['title']
            if not add and not title.startswith('- '):
                raise ValueError('Wochenmarkierung: Rezeptuebersicht stimmt nicht: ' + uid)
            updated[uid]['title'] = '- ' + title if add else title[2:]
            db.execute('UPDATE recipe SET originalTitle=? WHERE id=?', (after.strip(JAVA_TRIM), recipe_id))
        if db.execute('PRAGMA foreign_key_check').fetchall() or db.execute('PRAGMA quick_check').fetchall() != [('ok',)]:
            raise ValueError('Wochenmarkierung: Datenbankpruefung fehlgeschlagen.')
    return list(updated.values())


def atomic_json(path, data):
    temporary = path.with_name(path.name + '.part-' + uuid.uuid4().hex)
    try:
        with temporary.open('w', encoding='utf-8') as stream:
            json.dump(data, stream, ensure_ascii=False, sort_keys=True)
            stream.flush()
            os.fsync(stream.fileno())
        os.replace(temporary, path)
    finally:
        temporary.unlink(missing_ok=True)


@contextmanager
def cache_lock(root):
    root.mkdir(parents=True, exist_ok=True)
    with (root / 'lock').open('a+b') as stream:
        if os.name == 'nt':
            import msvcrt
            if stream.tell() == 0:
                stream.write(b'0')
                stream.flush()
            while True:
                try:
                    stream.seek(0)
                    msvcrt.locking(stream.fileno(), msvcrt.LK_NBLCK, 1)
                    break
                except OSError:
                    time.sleep(0.5)
        else:
            import fcntl
            fcntl.flock(stream, fcntl.LOCK_EX)
        try:
            yield
        finally:
            if os.name == 'nt':
                stream.seek(0)
                msvcrt.locking(stream.fileno(), msvcrt.LK_UNLCK, 1)
            else:
                fcntl.flock(stream, fcntl.LOCK_UN)


@contextmanager
def remove_on_error(path):
    try:
        yield
    except BaseException:
        path.unlink(missing_ok=True)
        raise


def database_copy(source, destination):
    destination.parent.mkdir(parents=True, exist_ok=True)
    with closing(sqlite3.connect(source.resolve().as_uri() + '?mode=ro', uri=True)) as original:
        with closing(sqlite3.connect(destination)) as target:
            original.backup(target)


def apply_ingredient_unit_display(db):
    """Hide the German count label in an unpublished TM5 export only.

    The TM5 combines amount, localized unit name and ingredient name. An empty
    count label renders '2 Eier', without changing quantities, unit identities,
    preparation/instruction text or the immutable conversion pool. Updating the
    localized name covers both the ingredient overview and guided additions.
    """
    rows = db.execute('SELECT n.unitNotation_id,n.unitNotationLangAttribute_id,n.locale_id,n.text,n.sortKey '
                      'FROM main.unitNotationLang n '
                      'JOIN main.unitNotationLangAttribute a ON a.id=n.unitNotationLangAttribute_id '
                      'JOIN main.locale l ON l.id=n.locale_id '
                      'JOIN main.language lang ON lang.id=l.language_id '
                      "WHERE lower(lang.code)='de' AND lower(a.name)='name'").fetchall()
    changes = [('', b'' if isinstance(key, bytes) else '', unit, attribute, locale)
               for unit, attribute, locale, text, key in rows
               if text.strip().casefold() in {'stück', 'stücke', 'stücken'}]
    db.executemany('UPDATE main.unitNotationLang SET text=?,sortKey=? '
                   'WHERE unitNotation_id=? AND unitNotationLangAttribute_id=? AND locale_id=?', changes)
    return len(changes)


def prune_unused_recipe_materials(db):
    """Remove only recipe-owned resources left unreferenced by the selection.

    Any surviving reference from outside resource metadata preserves a shared
    object/material. Unrelated theme, ingredient, utensil and category assets
    are never candidates. Return filenames now absent from storage metadata.
    """
    def q(name):
        return '"' + name.replace('"', '""') + '"'
    tables = [row[0] for row in db.execute("SELECT name FROM main.sqlite_master WHERE type='table'")]
    def protect(parent, metadata, candidate):
        for table in tables:
            if table in metadata:
                continue
            for row in db.execute(f'PRAGMA main.foreign_key_list({q(table)})'):
                if row[2] == parent:
                    if row[1] != 0 or row[4] not in (None, 'id'):
                        raise ValueError('Unbekannte Materialreferenz: ' + table)
                    db.execute(f'DELETE FROM {candidate} WHERE id IN (SELECT {q(row[3])} FROM main.{q(table)})')
    db.execute('CREATE TEMP TABLE removed_objects(id INTEGER PRIMARY KEY)')
    db.execute('INSERT INTO removed_objects SELECT DISTINCT materialObject_id FROM pool.recipe_materialObject')
    object_metadata = {'materialValue', 'materialObjectLang', 'materialObject_materialObjectFlag'}
    protect('materialObject', object_metadata, 'removed_objects')
    db.execute('CREATE TEMP TABLE removed_materials(id INTEGER PRIMARY KEY)')
    db.execute('INSERT INTO removed_materials SELECT DISTINCT material_id FROM materialObject WHERE id IN (SELECT id FROM removed_objects)')
    for table in object_metadata:
        db.execute(f'DELETE FROM {q(table)} WHERE materialObject_id IN (SELECT id FROM removed_objects)')
    db.execute('DELETE FROM materialObject WHERE id IN (SELECT id FROM removed_objects)')
    material_metadata = {'material_materialStorageLocation', 'material_materialFlag', 'material_company'}
    protect('material', material_metadata, 'removed_materials')
    db.execute('CREATE TEMP TABLE removed_locations(id INTEGER PRIMARY KEY)')
    db.execute('INSERT INTO removed_locations SELECT DISTINCT materialStorageLocation_id FROM material_materialStorageLocation '
               'WHERE material_id IN (SELECT id FROM removed_materials)')
    for table in material_metadata:
        db.execute(f'DELETE FROM {q(table)} WHERE material_id IN (SELECT id FROM removed_materials)')
    db.execute('DELETE FROM material WHERE id IN (SELECT id FROM removed_materials)')
    protect('materialStorageLocation', set(), 'removed_locations')
    removed = {row[0] for row in db.execute('SELECT source FROM materialStorageLocation WHERE id IN (SELECT id FROM removed_locations)')}
    db.execute('DELETE FROM materialStorageLocation WHERE id IN (SELECT id FROM removed_locations)')
    remaining = {row[0] for row in db.execute('SELECT source FROM materialStorageLocation')}
    return removed - remaining


def selected_database(source, destination, keep, report=None, *, compact_assets=False, check_database=True):
    """Copy retained rows directly, with the same CASCADE semantics as deletion.

    The attached pool is read-only. Shared tables and original IDs/schema are
    preserved. Unsupported schema changes fail closed, rather than silently
    approximating trigger/SET NULL behavior. A partial file is never published.
    """
    def q(name):
        return '"' + name.replace('"', '""') + '"'
    if destination.exists() or destination.resolve() == source.resolve():
        raise ValueError('Ausgabedatenbank muss neu sein.')
    destination.parent.mkdir(parents=True, exist_ok=True)
    temporary = destination.with_name(destination.name + '.part-' + uuid.uuid4().hex)
    with remove_on_error(temporary), closing(sqlite3.connect(temporary, uri=True)) as db:
        db.execute('ATTACH DATABASE ? AS pool', (source.resolve().as_uri() + '?mode=ro',))
        # This file is unpublished and disposable until every check below has
        # passed. Avoid redundant SD-card journal/sync writes on the Pi Zero.
        db.execute('PRAGMA journal_mode=OFF')
        db.execute('PRAGMA synchronous=OFF')
        db.execute('PRAGMA temp_store=MEMORY')
        schema = db.execute("SELECT type,name,sql FROM pool.sqlite_master WHERE sql IS NOT NULL ORDER BY rowid").fetchall()
        schema = [entry for entry in schema
                  if not (entry[0] == 'index' and entry[1].startswith(('rc_select_', 'rc_delete_')))]
        if any(kind not in ('table', 'index') or name.startswith('sqlite_') for kind, name, _ in schema):
            raise ValueError('Nicht unterstuetztes Datenbankschema.')
        tables = {name: sql for kind, name, sql in schema if kind == 'table'}
        table_info = {table: db.execute(f'PRAGMA pool.table_info({q(table)})').fetchall() for table in tables}
        nullable = {table: {row[1] for row in rows if not row[3]} for table, rows in table_info.items()}
        keys = {}
        for table in tables:
            grouped = {}
            for row in db.execute(f'PRAGMA pool.foreign_key_list({q(table)})'):
                grouped.setdefault(row[0], []).append(row)
            keys[table] = []
            for rows in grouped.values():
                rows.sort(key=lambda row: row[1])
                parent = rows[0][2]
                primary = [row[1] for row in sorted(table_info[parent], key=lambda row: row[5]) if row[5]]
                columns = [(row[3], row[4] if row[4] is not None else primary[i]) for i, row in enumerate(rows)]
                keys[table].append((parent, columns, rows[0][6]))
        compact_conditions = {}
        if compact_assets:
            # These are per-recipe entity pools which the legacy cascade left
            # complete. Select their roots up front; their language/range/type
            # children are then limited by the normal FK dependency walk.
            # Resolve textual UIDs only once. Repeating UID joins inside every
            # entity-pool subquery is expensive on ARMv6; integer FK seeks use
            # the prepared pool indexes directly.
            selected_recipe = 'WHERE {recipe_id} IN (SELECT id FROM wanted_recipe_ids)'
            compact_conditions = {
                'recipeGroup': (
                    's.id IN (SELECT x.recipeGroup_id FROM pool.recipe_recipeGroup x ' +
                    selected_recipe.format(recipe_id='x.recipe_id') + ') OR '
                    's.id IN (SELECT x.recipeGroup_id FROM pool.recipeStep x ' +
                    selected_recipe.format(recipe_id='x.recipe_id') + ' AND x.recipeGroup_id IS NOT NULL) OR '
                    's.id IN (SELECT x.recipeGroup_id FROM pool.recipeIngredient x ' +
                    selected_recipe.format(recipe_id='x.recipe_id') + ' AND x.recipeGroup_id IS NOT NULL)'),
                'guidedCreatedIngredientNotation': (
                    's.id IN (SELECT x.guidedCreatedIngredientNotation_id FROM pool.guidedCreatedIngredientStep x '
                    'JOIN pool.guidedStep g ON g.id=x.guidedStep_id '
                    'JOIN pool.recipeStep rs ON rs.id=g.recipeStep_id ' +
                    selected_recipe.format(recipe_id='rs.recipe_id') + ')'),
                'ingredientNotation': (
                    's.id IN (SELECT x.ingredientNotation_id FROM pool.recipeIngredient x ' +
                    selected_recipe.format(recipe_id='x.recipe_id') + ') OR '
                    's.id IN (SELECT x.ingredientNotation_id FROM pool.guidedIngredientStepIngredient x '
                    'JOIN pool.recipeStep rs ON rs.id=x.recipeStep_id ' +
                    selected_recipe.format(recipe_id='rs.recipe_id') + ')'),
                'ingredient': (
                    's.id IN (SELECT n.ingredient_id FROM pool.ingredientNotation n WHERE '
                    'n.id IN (SELECT x.ingredientNotation_id FROM pool.recipeIngredient x ' +
                    selected_recipe.format(recipe_id='x.recipe_id') + ') OR '
                    'n.id IN (SELECT x.ingredientNotation_id FROM pool.guidedIngredientStepIngredient x '
                    'JOIN pool.recipeStep rs ON rs.id=x.recipeStep_id ' +
                    selected_recipe.format(recipe_id='rs.recipe_id') + '))'),
                'tmControl': (
                    's.id IN (SELECT x.tmControl_id FROM pool.recipeStep_tmControl x ' +
                    selected_recipe.format(recipe_id='x.recipe_id') + ')'),
            }
        affected = {'recipe', 'recipeCategory', 'recipeRecentlySynced'} | set(compact_conditions)
        while True:
            expanded = affected | {table for table in tables if any(parent in affected for parent, _, _ in keys[table])}
            if expanded == affected:
                break
            affected = expanded
        dependencies = {}
        for table in tables:
            dependencies[table] = set()
            for parent, _, action in keys[table]:
                if parent in affected:
                    if action != 'CASCADE':
                        raise ValueError('Nicht unterstuetzte Loeschregel: ' + table)
                    dependencies[table].add(parent)
        dependencies['recipeRecentlySynced'].add('recipe')
        order = []
        pending = set(tables)
        while pending:
            ready = sorted(table for table in pending if dependencies[table] <= set(order))
            if not ready:
                raise ValueError('Zyklische Auswahl-Abhaengigkeiten.')
            order.extend(ready)
            pending.difference_update(ready)
        for pragma in ('page_size', 'user_version', 'application_id'):
            value = db.execute(f'PRAGMA pool.{pragma}').fetchone()[0]
            db.execute(f'PRAGMA {pragma}={int(value)}')
        db.execute('BEGIN')
        for sql in tables.values():
            db.execute(sql)
        db.execute('CREATE TEMP TABLE wanted(uid TEXT PRIMARY KEY)')
        db.executemany('INSERT INTO wanted VALUES (?)', [(uid,) for uid in sorted(keep)])
        actual = {row[0] for row in db.execute('SELECT uid FROM pool.recipe WHERE uid IN (SELECT uid FROM wanted)')}
        if actual != set(keep):
            raise ValueError('Ausgewaehltes Rezept fehlt im Cache.')
        db.execute('CREATE TEMP TABLE wanted_recipe_ids(id INTEGER PRIMARY KEY)')
        db.execute('INSERT INTO wanted_recipe_ids SELECT id FROM pool.recipe WHERE uid IN (SELECT uid FROM wanted)')
        for number, table in enumerate(order, 1):
            emit_progress(report, 'Auswahldatenbank schreiben', number, len(order), unit='Tabellen', detail=table)
            conditions = []
            if table == 'recipe':
                conditions.append('s.id IN (SELECT id FROM wanted_recipe_ids)')
            elif table == 'recipeCategory':
                conditions.append('s.id IN (SELECT rc.recipeCategory_id FROM pool.recipe_recipeCategory rc '
                                  'WHERE rc.recipe_id IN (SELECT id FROM wanted_recipe_ids))')
            elif table == 'recipeRecentlySynced':
                conditions.append('s.recipe_id IN (SELECT id FROM main.recipe)')
            if table in compact_conditions:
                conditions.append('(' + compact_conditions[table] + ')')
            for parent, columns, _ in keys[table]:
                if parent in affected:
                    nulls = ' OR '.join('s.' + q(child) + ' IS NULL' for child, _ in columns if child in nullable[table])
                    children = ','.join('s.' + q(child) for child, _ in columns)
                    targets = ','.join(q(target) for _, target in columns)
                    operand = children if len(columns) == 1 else '(' + children + ')'
                    match = f'{operand} IN (SELECT {targets} FROM main.{q(parent)})'
                    # A redundant IS NULL branch on a NOT NULL FK can force
                    # a whole-pool scan instead of a prepared integer-index seek.
                    conditions.append(f'({nulls} OR {match})' if nulls else match)
            where = ' WHERE ' + ' AND '.join(conditions) if conditions else ''
            db.execute(f'INSERT INTO main.{q(table)} SELECT s.* FROM pool.{q(table)} s' + where)
        for kind, _, sql in schema:
            if kind == 'index':
                db.execute(sql)
        ids = db.execute('SELECT id FROM recipeCategory WHERE isPrimary=1 ORDER BY uid').fetchall()
        for position, (category_id,) in enumerate(ids, 1):
            db.execute('UPDATE recipeCategory SET position=?, lft=?, rgt=? WHERE id=?',
                       (position, position * 2 + 1, position * 2 + 2, category_id))
        apply_ingredient_unit_display(db)
        removed_assets = prune_unused_recipe_materials(db) if compact_assets else set()
        if check_database:
            emit_progress(report, 'Auswahldatenbank pruefen')
            if db.execute('PRAGMA main.foreign_key_check').fetchall():
                raise ValueError('Auswahldatenbank enthaelt ungueltige Referenzen.')
            if db.execute('PRAGMA main.integrity_check').fetchall() != [('ok',)]:
                raise ValueError('Auswahldatenbank ist nicht konsistent.')
        db.commit()
        if compact_assets:
            # Reclaim the short-lived material rows removed above. The much
            # smaller file is substantially faster to compress on a Zero W.
            emit_progress(report, 'Auswahldatenbank komprimieren')
            db.execute('DETACH DATABASE pool')
            db.execute('VACUUM')
    try:
        os.replace(temporary, destination)
    except BaseException:
        temporary.unlink(missing_ok=True)
        raise
    return removed_assets


def deletion_indexes(connection, *, prefix=None):
    """Temporary child-key indexes avoid repeated full scans during cascades.

    Keep existing indexes untouched. The additional ones are removed before
    committing/VACUUM, so the TM5 sees its original index layout.
    """
    def quote(name):
        return '"' + name.replace('"', '""') + '"'
    created = []
    prefix = (prefix or 'rc_delete_') + uuid.uuid4().hex + '_'
    tables = connection.execute("SELECT name FROM sqlite_master WHERE type='table'").fetchall()
    for (table,) in tables:
        foreign_keys = {}
        for row in connection.execute(f'PRAGMA foreign_key_list({quote(table)})'):
            foreign_keys.setdefault(row[0], []).append((row[1], row[3]))
        existing = []
        for index in connection.execute(f'PRAGMA index_list({quote(table)})'):
            if not index[4]:  # A partial index cannot cover arbitrary child rows.
                existing.append(tuple(row[2] for row in connection.execute(f'PRAGMA index_info({quote(index[1])})')))
        primary = sorted((row[5], row[1]) for row in connection.execute(f'PRAGMA table_info({quote(table)})') if row[5])
        if primary:
            existing.append(tuple(column for _, column in primary))
        for key in foreign_keys.values():
            columns = tuple(column for _, column in sorted(key))
            if any(index[:len(columns)] == columns for index in existing):
                continue
            name = prefix + str(len(created))
            connection.execute(f'CREATE INDEX {quote(name)} ON {quote(table)} ({", ".join(map(quote, columns))})')
            created.append(name)
            existing.append(columns)
    return created


def restrict_database(path, keep, *, categories=False):
    """Modify only a disposable copy. Preserve every retained recipe's IDs."""
    with closing(sqlite3.connect(path)) as connection, connection:
        connection.execute('PRAGMA foreign_keys=ON')
        assert connection.execute('PRAGMA foreign_keys').fetchone() == (1,)
        connection.execute('BEGIN')
        current = {row[0] for row in connection.execute('SELECT uid FROM recipe')}
        indexes = deletion_indexes(connection) if current - set(keep) else []
        connection.execute('CREATE TEMP TABLE wanted(uid TEXT PRIMARY KEY)')
        connection.executemany('INSERT INTO wanted VALUES (?)', [(uid,) for uid in keep])
        connection.execute('DELETE FROM recipe WHERE uid NOT IN (SELECT uid FROM wanted)')
        # This legacy table has no FK, unlike all guided recipe steps.
        connection.execute('DELETE FROM recipeRecentlySynced WHERE recipe_id NOT IN (SELECT id FROM recipe)')
        if categories:
            connection.execute('DELETE FROM recipeCategory WHERE id NOT IN '
                               '(SELECT recipeCategory_id FROM recipe_recipeCategory)')
            ids = connection.execute('SELECT id FROM recipeCategory WHERE isPrimary=1 ORDER BY uid').fetchall()
            for position, (category_id,) in enumerate(ids, 1):
                connection.execute('UPDATE recipeCategory SET position=?, lft=?, rgt=? WHERE id=?',
                                   (position, position * 2 + 1, position * 2 + 2, category_id))
        if connection.execute('PRAGMA foreign_key_check').fetchall():
            raise ValueError('Cache-Auswahl enthält ungültige Datenbankreferenzen.')
        if connection.execute('PRAGMA integrity_check').fetchall() != [('ok',)]:
            raise ValueError('Cache-Datenbank ist nicht konsistent.')
        for name in indexes:
            connection.execute(f'DROP INDEX "{name}"')
        connection.commit()
        # Removes deleted recipes from free pages and shrinks the transferred image.
        connection.execute('VACUUM')


def copy_tree(source, destination, report=None, phase='Dateien kopieren', **options):
    files = [path for path in source.rglob('*') if path.is_file()]
    count = 0
    emit_progress(report, phase, 0, len(files))
    def copied(src, dst):
        nonlocal count
        result = shutil.copy2(src, dst)
        count += 1
        emit_progress(report, phase, count, len(files))
        return result
    return shutil.copytree(source, destination, copy_function=copied, **options)


def hash_sources(paths, report=None, phase='Rezeptquellen pruefen'):
    paths = list(paths)
    result = {}
    emit_progress(report, phase, 0, len(paths), unit='Rezepte')
    for number, path in enumerate(paths, 1):
        result[path.stem] = source_hash(path)
        emit_progress(report, phase, number, len(paths), unit='Rezepte', detail=path.stem)
    return result


def export_hashes(book, report=None, phase='Cache-Dateien pruefen'):
    paths = sorted((book / 'export').rglob('*'))
    if any(path.is_symlink() for path in paths):
        raise ValueError('Cache enthält unerwartete Dateiverknüpfungen.')
    files = [path for path in paths if path.is_file()]
    result = {}
    emit_progress(report, phase, 0, len(files))
    for number, path in enumerate(files, 1):
        result[path.relative_to(book).as_posix()] = file_hash(path)
        emit_progress(report, phase, number, len(files))
    return result


def cache_snapshot(book, sources):
    """Linux ctime detects writes even when a caller restores mtime/size.

    This is an optimization of previously verified local immutable generations,
    not authentication of an untrusted filesystem. Windows keeps full hashing.
    Enumerate exports as well, so added/deleted files invalidate the receipt.
    """
    result = {}
    def record(relative, info):
        if stat.S_ISLNK(info.st_mode):
            raise ValueError('Cache enthaelt eine Dateiverknuepfung.')
        if stat.S_ISDIR(info.st_mode):
            return False
        if not stat.S_ISREG(info.st_mode):
            raise ValueError('Cache enthaelt eine unerwartete Datei.')
        result[relative] = [info.st_dev, info.st_ino, info.st_size, info.st_mtime_ns, info.st_ctime_ns]
        return True
    for name in ('manifest.json', 'summary.json'):
        record(name, (book / name).lstat())
    expected = {uid + suffix for uid in sources for suffix in ('.yaml', '.jpg')}
    if (book / 'recipe').is_symlink() or (book / 'export').is_symlink():
        raise ValueError('Cache-Verzeichnis ist verknuepft.')
    with os.scandir(book / 'recipe') as entries:
        for entry in entries:
            if entry.name in expected:
                if not record('recipe/' + entry.name, entry.stat(follow_symlinks=False)):
                    raise ValueError('Rezeptquelle ist keine Datei.')
                expected.remove(entry.name)
    if expected:
        raise ValueError('Rezeptquelle fehlt im Cache.')
    pending = ['export']
    while pending:
        folder = pending.pop()
        with os.scandir(book / folder) as entries:
            for entry in entries:
                relative = folder + '/' + entry.name
                if not record(relative, entry.stat(follow_symlinks=False)):
                    pending.append(relative)
    return result


def selection_fingerprint(sources):
    # A finished ISO remains useful even if the converter installation changes.
    # SELECTION_VERSION is bumped whenever the selection format itself changes.
    payload = dict(version=SELECTION_VERSION, sources=sources)
    return hashlib.sha256(json.dumps(payload, sort_keys=True, separators=(',', ':')).encode()).hexdigest()


def read_selection_cache(root, selection_key, report=None):
    try:
        current = json.loads((root / 'current.json').read_text(encoding='utf-8'))['generation']
        indexed = None
        try:
            indexed = json.loads((root / 'index.json').read_text())['selections'].get(selection_key)
            if not isinstance(indexed, str) or not re.fullmatch(r'[a-f0-9]{32}', indexed):
                indexed = None
        except (OSError, ValueError, KeyError, TypeError, AttributeError):
            pass
        candidates = [path for path in root.iterdir()
                      if path.is_dir() and re.fullmatch(r'[a-f0-9]{32}', path.name)]
        candidates.sort(key=lambda path: (path.name != indexed, path.name != current, -path.stat().st_mtime_ns))
        for cached in candidates:
            if cached.is_symlink():
                continue
            manifest = json.loads((cached / 'manifest.json').read_text(encoding='utf-8'))
            if manifest.get('version') != SELECTION_VERSION or manifest.get('key') != selection_key:
                continue
            summary = manifest.get('summary')
            source_ids = manifest.get('sourceIds')
            sources = manifest.get('sources')
            pool_size = manifest.get('poolSize')
            if (not isinstance(summary, list) or not isinstance(source_ids, list) or not isinstance(sources, dict) or
                    not isinstance(pool_size, int) or pool_size < len(source_ids) or
                    set(sources) != set(source_ids) or
                    {item.get('uid') for item in summary if isinstance(item, dict)} != set(source_ids)):
                continue
            # A selection generation is written atomically and never modified.
            # Trust it on repeat builds; the expensive audit was done before it
            # became visible here.
            if not (cached / 'export/ext.sdb').is_file():
                continue
            image = cached / 'selection.iso'
            if manifest.get('imageReady') and (not image.is_file() or image.stat().st_size == 0):
                continue
            return cached, manifest
        return None
    except (OSError, ValueError, KeyError, TypeError):
        return None


def read_selection_superset(root, wanted, converter_key, staged=None, alternates=None):
    """Return the smallest compatible prepared selection containing all wanted sources."""
    candidates = []
    try:
        for cached in sorted(root.iterdir(), key=lambda p: p.stat().st_mtime_ns, reverse=True):
            if not cached.is_dir() or cached.is_symlink() or not re.fullmatch(r'[a-f0-9]{32}', cached.name):
                continue
            manifest = json.loads((cached / 'manifest.json').read_text(encoding='utf-8'))
            sources = manifest.get('sources')
            if (manifest.get('version') != SELECTION_VERSION or
                    manifest.get('converterFingerprint') != converter_key or
                    not isinstance(sources, dict) or not wanted.keys() <= sources.keys() or
                    not (cached / 'export/ext.sdb').is_file()):
                continue
            different = {uid for uid, digest in wanted.items() if sources[uid] != digest}
            if different and (staged is None or
                    set(weekly_title_changes((cached, sources, None), staged, wanted, different, alternates)) != different):
                continue
            candidates.append((len(sources), -cached.stat().st_mtime_ns, cached, manifest))
            if len(sources) == len(wanted):
                break
        if not candidates:
            return None
        _, _, cached, manifest = min(candidates, key=lambda item: (item[0], item[1], item[2].name))
        return cached, manifest
    except (OSError, ValueError, KeyError, TypeError):
        return None


def save_selection_cache(root, selection_key, export, summary, sources, pool_size, converter_key, report=None):
    root.mkdir(parents=True, exist_ok=True)
    generation = uuid.uuid4().hex
    stage = root / (generation + '.part')
    stage.mkdir()
    try:
        def link_or_copy(source, destination):
            try:
                os.link(source, destination)
                return destination
            except OSError:
                return shutil.copy2(source, destination)
        shutil.copytree(export, stage / 'export', copy_function=link_or_copy)
        manifest = dict(version=SELECTION_VERSION, key=selection_key,
                        sourceIds=sorted(item['uid'] for item in summary), sources=sources,
                        summary=summary, poolSize=pool_size,
                        converterFingerprint=converter_key)
        atomic_json(stage / 'manifest.json', manifest)
        destination = root / generation
        stage.rename(destination)
        atomic_json(root / 'current.json', {'generation': generation})
        generations = [path for path in root.iterdir()
                       if path.is_dir() and re.fullmatch(r'[a-f0-9]{32}', path.name)]
        generations.sort(key=lambda path: path.stat().st_mtime_ns, reverse=True)
        limit = max(8, min(512, int(os.environ.get('RECIPETON_SELECTION_CACHE_LIMIT', '128'))))
        retained = set()
        for number, path in enumerate(generations):
            # Keep recent/prewarmed variants, but never fill the SD card just
            # to retain speculative images. Only disposable cache generations.
            if number < 2 or (number < limit and shutil.disk_usage(root).free >= 1024**3):
                retained.add(path.name)
                continue
            if path.is_symlink() or path.resolve().parent != root.resolve():
                raise ValueError('Unsicheres Auswahl-Cache-Ziel; nicht loeschen.')
            shutil.rmtree(path)
        try:
            index = json.loads((root / 'index.json').read_text())['selections']
            index = {key: value for key, value in index.items() if value in retained and re.fullmatch(r'[a-f0-9]{64}', key)}
        except (OSError, ValueError, KeyError, TypeError, AttributeError):
            index = {}
        index[selection_key] = destination.name
        atomic_json(root / 'index.json', dict(version=1, selections=index))
        return destination
    finally:
        if stage.exists():
            shutil.rmtree(stage)


def store_selection_image(data_root, workspace, image):
    marker = workspace / 'selection-cache.json'
    if not marker.is_file():
        return
    generation = json.loads(marker.read_text(encoding='utf-8'))['generation']
    if not re.fullmatch(r'[a-f0-9]{32}', generation):
        raise ValueError('Ungueltige vorbereitete Auswahl-Generation.')
    cached = data_root / '.selection-cache' / generation
    if not cached.is_dir() or cached.is_symlink():
        raise ValueError('Vorbereitete Auswahl fehlt.')
    destination = cached / 'selection.iso'
    temporary = cached / ('selection.iso.part-' + uuid.uuid4().hex)
    try:
        try:
            os.link(image, temporary)
        except OSError:
            shutil.copy2(image, temporary)
        os.replace(temporary, destination)
        manifest = json.loads((cached / 'manifest.json').read_text(encoding='utf-8'))
        manifest['imageReady'] = True
        atomic_json(cached / 'manifest.json', manifest)
    finally:
        temporary.unlink(missing_ok=True)


def read_cache(root, key, report=None, *, trusted=False):
    pointer = root / 'current.json'
    if not pointer.exists():
        return None
    try:
        generation = json.loads(pointer.read_text(encoding='utf-8'))['generation']
        if not re.fullmatch(r'[a-f0-9]{32}', generation):
            raise ValueError('Ungültige Cache-Generation')
        book = root / generation
        if book.is_symlink():
            raise ValueError('Cache-Generation ist verknuepft.')
        manifest = json.loads((book / 'manifest.json').read_text(encoding='utf-8'))
        if manifest['fingerprint'] != key or manifest['version'] != VERSION:
            return None
        sources = manifest['sources']
        if not sources or any(not IDENTIFIER.fullmatch(uid) for uid in sources):
            raise ValueError('Ungültige Rezeptliste im Cache')
        receipt = root / ('.verified-' + generation + '.json')
        snapshot = None
        verified = False
        if os.name == 'posix' and not trusted:
            emit_progress(report, 'Bereits geprueften Cache auf Aenderungen pruefen')
            snapshot = cache_snapshot(book, sources)
            try:
                saved = json.loads(receipt.read_text(encoding='utf-8'))
                verified = saved == dict(version=1, fingerprint=key, files=snapshot)
            except (OSError, ValueError):
                pass
        if not verified and not trusted:
            actual_sources = hash_sources((book / 'recipe' / (uid + '.yaml') for uid in sources), report, 'Cache-Quellen pruefen')
            if actual_sources != sources:
                raise ValueError('Rezeptquellen im Cache wurden verändert')
            if export_hashes(book, report) != manifest['exports']:
                raise ValueError('Konvertierte Cache-Dateien wurden verändert')
        summary = json.loads((book / 'summary.json').read_text(encoding='utf-8'))
        if not trusted and file_hash(book / 'summary.json') != manifest['summaryHash']:
            raise ValueError('Cache-Rezeptübersicht wurde verändert')
        if {item['uid'] for item in summary} != set(sources):
            raise ValueError('Cache-Rezeptübersicht ist unvollständig')
        if snapshot is not None and not verified:
            if snapshot != cache_snapshot(book, sources):
                raise ValueError('Cache wurde waehrend der Pruefung veraendert.')
            atomic_json(receipt, dict(version=1, fingerprint=key, files=snapshot))
        if verified:
            emit_progress(report, 'Cache unveraendert; gespeicherte Pruefung wiederverwendet')
        return book, sources, summary
    except (OSError, ValueError, KeyError, TypeError) as error:
        # Fail closed: retain the old generation and sources for investigation.
        raise ValueError(f'Konvertierungs-Cache beschädigt; keine Veröffentlichung: {error}') from None


def prune_pool_cache(root, key, report=None, *, keep=2):
    """Keep current + one previous pool; retire older copies by atomic rename.

    Only generated cache copies are disposable. Raw library sources, other
    compiler generations, snapshots and published books are never touched.
    """
    root = root.resolve()
    if root.name != '.conversion-cache' or keep < 2:
        raise ValueError('Invalid cache retention target')
    current = json.loads((root / 'current.json').read_text(encoding='utf-8'))['generation']
    candidates = []
    for path in root.iterdir():
        if not re.fullmatch(r'[a-f0-9]{32}', path.name) or path.is_symlink() or not path.is_dir():
            continue
        if path.resolve().parent != root:
            raise ValueError('Cache retention target escaped root')
        try:
            manifest = path / 'manifest.json'
            if json.loads(manifest.read_text(encoding='utf-8'))['fingerprint'] == key:
                candidates.append((manifest.stat().st_mtime_ns, path.name, path))
        except (OSError, ValueError, KeyError):
            continue  # Unknown/incomplete data is not automatically deleted.
    retained = {current}
    for _, name, _ in sorted(candidates, reverse=True):
        if len(retained) < keep:
            retained.add(name)
    for _, name, path in candidates:
        if name not in retained:
            emit_progress(report, 'Alten berechneten Cache-Zwischenstand entfernen', detail=name)
            trash = root.parent / '.conversion-retired'
            trash.mkdir(exist_ok=True)
            if trash.is_symlink() or trash.resolve().parent != root.parent:
                raise ValueError('Invalid retired cache folder')
            path.rename(trash / (name + '-' + uuid.uuid4().hex[:8]))


def clean_retired_pool_cache(root, cancel=None):
    """Remove only disposable retired generations, OUTSIDE the live cache lock."""
    root = root.resolve()
    trash = root.parent / '.conversion-retired'
    if not trash.exists():
        return
    if trash.is_symlink() or trash.resolve().parent != root.parent:
        raise ValueError('Invalid retired cache folder')
    for path in trash.iterdir():
        if cancel:
            cancel()
        if re.fullmatch(r'[a-f0-9]{32}-[a-f0-9]{8}', path.name) and not path.is_symlink() and path.is_dir():
            if path.resolve().parent != trash.resolve():
                raise ValueError('Retired cache target escaped root')
            shutil.rmtree(path)


def save_cache(root, key, book, sources, summary, report=None, *, consume=False):
    generation = uuid.uuid4().hex
    stage = root / (generation + '.part')
    stage.mkdir()
    for folder in ('export', 'recipe'):
        phase = 'Cache speichern: Assets' if folder == 'export' else 'Cache speichern: Quellen'
        emit_progress(report, phase)
        if consume and (book / folder).stat().st_dev == stage.stat().st_dev:
            (book / folder).rename(stage / folder)
        else:
            copy_tree(book / folder, stage / folder, report, phase)
    # Storage-only accelerators in the immutable pool, not in the TM5 image.
    # IN-based projection can seek these FK indexes instead of scanning every
    # guided step in a 15,000-recipe library. Never modify the source database.
    emit_progress(report, 'Vorbereitungs-Index erstellen')
    with closing(sqlite3.connect(stage / 'export/ext.sdb')) as db, db:
        deletion_indexes(db, prefix='rc_select_')
        if db.execute('PRAGMA quick_check').fetchall() != [('ok',)]:
            raise ValueError('Vorbereitungs-Index ist nicht konsistent.')
    atomic_json(stage / 'summary.json', summary)
    manifest = dict(version=VERSION, fingerprint=key, sources=sources,
                    exports=export_hashes(stage, report, 'Gespeicherte Dateien pruefen'), summaryHash=file_hash(stage / 'summary.json'))
    emit_progress(report, 'Cache-Zwischenstand bestaetigen')
    atomic_json(stage / 'manifest.json', manifest)
    stage.rename(root / generation)
    atomic_json(root / 'current.json', {'generation': generation})
    prune_pool_cache(root, key, report)
    return root / generation


def prepare_selection(workspace, book_name, data_root, converter, convert, verify, report, *,
                      pool_only=False, source_hashes=None, seed_root=None):
    """Return cache statistics; convert(root, name, reuse) is called at most once."""
    started = time.monotonic()
    profile = {}
    book = workspace / book_name
    wanted = (dict(source_hashes) if source_hashes is not None else
              hash_sources(sorted((book / 'import').glob('*.yaml')), report, 'Neue Quellen pruefen'))
    cache_root = data_root / '.conversion-cache'
    selection_root = data_root / '.selection-cache'
    selection_key = selection_fingerprint(wanted)
    key = None
    emit_progress(report, 'Auf Cache-Sperre warten')
    with cache_lock(cache_root):
        if not pool_only:
            selection_started = time.monotonic()
            prepared = read_selection_cache(selection_root, selection_key, report)
            if prepared is not None:
                key = cached_fingerprint(converter, cache_root)
                if prepared[1].get('converterFingerprint') != key:
                    prepared = None
            if prepared is not None:
                cached_selection, manifest = prepared
                report('Die fertige Auswahl wird direkt aus dem Schnell-Cache geladen …')
                selected_summary = manifest['summary']
                atomic_json(book / (book_name + '.json'), selected_summary)
                (book / (book_name + '.lst')).write_text(
                    '\n'.join(sorted(item['title'] for item in selected_summary)), encoding='utf-8')
                if manifest.get('imageReady'):
                    shutil.copy2(cached_selection / 'selection.iso', book / (book_name + '.iso'))
                else:
                    copy_tree(cached_selection / 'export', book / 'export', report, 'Vorbereitete Auswahl laden')
                    (book / 'recipe').mkdir()
                    for uid in wanted:
                        for extension in ('.yaml', '.jpg'):
                            shutil.copy2(book / 'import' / (uid + extension), book / 'recipe')
                atomic_json(workspace / 'selection-cache.json', {'generation': cached_selection.name})
                profile.update(cacheReadSeconds=0.0, poolSeconds=0.0,
                               assemblySeconds=round(time.monotonic() - selection_started, 3),
                               auditSeconds=0.0, selectionCacheHit=True, trustedSelectionCache=True)
                stats = dict(reused=len(wanted), converted=0, cached=manifest['poolSize'])
                atomic_json(workspace / 'conversion-profile.json', profile)
                atomic_json(workspace / 'conversion-stats.json', stats)
                return stats
        if key is None:
            key = cached_fingerprint(converter, cache_root)
        alternates = {}
        prepared_superset = None if pool_only else read_selection_superset(selection_root, wanted, key, book / 'import', alternates)
        if prepared_superset is None:
            cached = read_cache(cache_root, key, report, trusted=True)
            if cached is None and seed_root is not None:
                if not pool_only:
                    raise ValueError('Externer Start-Cache ist nur fuer isolierte Vorbereitung erlaubt.')
                cached = read_cache(Path(seed_root), key, report, trusted=True)
            reported_pool_size = None
        else:
            prepared_book, prepared_manifest = prepared_superset
            cached = (prepared_book, prepared_manifest['sources'], prepared_manifest['summary'])
            reported_pool_size = prepared_manifest['poolSize']
        profile['cacheReadSeconds'] = round(time.monotonic() - started, 3)
        previous = cached[1] if cached else {}
        changed = {uid for uid, digest in wanted.items() if previous.get(uid) != digest}
        presentation = {} if pool_only else weekly_title_changes(cached, book / 'import', wanted, changed, alternates)
        changed.difference_update(presentation)
        profile['weeklyTitleChanges'] = len(presentation)
        if presentation:
            report(f'{len(presentation)} Wochenmarkierung(en) direkt aus dem Cache; kein Java dafuer.')
        hits = len(wanted) - len(changed)
        combined = dict(previous, **{uid: digest for uid, digest in wanted.items() if uid not in presentation})
        pool_started = time.monotonic()
        if not changed:
            # A verified immutable cache can be read directly. Do not make an
            # entire throwaway pool copy for a simple subset/publication.
            full, _, summary = cached
        else:
            full_root = workspace / '.conversion-work'
            full = full_root / book_name
            full.mkdir(parents=True, exist_ok=False)
            if cached:
                copy_tree(cached[0] / 'export', full / 'export', report, 'Arbeitskopie: Assets')
                copy_tree(cached[0] / 'recipe', full / 'recipe', report, 'Arbeitskopie: Quellen')
                atomic_json(full / (book_name + '.json'), cached[2])
                emit_progress(report, 'Arbeitsdatenbank vorbereiten')
                restrict_database(full / 'export/ext.sdb', set(previous) - changed)
                for uid in changed & set(previous):
                    for extension in ('.yaml', '.jpg'):
                        (full / 'recipe' / (uid + extension)).unlink()
            staged = full / 'import'
            staged.mkdir()
            emit_progress(report, 'Neue Rezepte bereitstellen', 0, len(changed), unit='Rezepte')
            for number, uid in enumerate(sorted(changed), 1):
                for extension in ('.yaml', '.jpg'):
                    shutil.copy2(book / 'import' / (uid + extension), staged)
                emit_progress(report, 'Neue Rezepte bereitstellen', number, len(changed), unit='Rezepte')
            emit_progress(report, 'Konverter starten')
            convert(full_root, book_name, bool(cached))
            emit_progress(report, 'Datenbank und Geraetewerte pruefen')
            verify(full, set(combined))
            actual = hash_sources((full / 'recipe').glob('*.yaml'), report, 'Konvertierte Quellen pruefen')
            if actual != combined:
                raise ValueError('Konverter-Ergebnis stimmt nicht mit den geprüften Rezeptquellen überein.')
            summary = json.loads((full / (book_name + '.json')).read_text(encoding='utf-8'))
            full = save_cache(cache_root, key, full, combined, summary, report, consume=True)
        profile['poolSeconds'] = round(time.monotonic() - pool_started, 3)
        stats = dict(reused=hits, converted=len(changed),
                     cached=reported_pool_size if reported_pool_size is not None else len(combined))
        if pool_only:
            # Preconversion commits the shared pool, never a separately numbered
            # book database or a disposable subset. The full pool was audited
            # before its immutable generation became current.
            atomic_json(workspace / 'conversion-profile.json', profile)
            atomic_json(workspace / 'conversion-stats.json', stats)
            report(f'Rezept-Cache gesichert: {stats["cached"]} Rezepte insgesamt.')
            return stats
        report('Die Auswahl wird aus vorbereiteten Rezepten zusammengestellt …')
        assembly_started = time.monotonic()
        # Never edit cache files or the currently published generation in place.
        omitted = selected_database(full / 'export/ext.sdb', book / 'export/ext.sdb', set(wanted), report,
                                    compact_assets=True, check_database=False)
        assets = []
        export = full / 'export'
        for folder, _, filenames in os.walk(export):
            relative = Path(folder).relative_to(export)
            photos = relative.as_posix().startswith('material/photo/')
            for name in filenames:
                if name == 'ext.sdb' or name.startswith('ext.sdb-') or (photos and name in omitted):
                    continue
                assets.append(export / relative / name)
        for number, path in enumerate(assets, 1):
            destination = book / 'export' / path.relative_to(full / 'export')
            destination.parent.mkdir(parents=True, exist_ok=True)
            shutil.copy2(path, destination)
            emit_progress(report, 'Bilder der Auswahl kopieren', number, len(assets))
        (book / 'recipe').mkdir()
        for uid in wanted:
            for extension in ('.yaml', '.jpg'):
                shutil.copy2(book / 'import' / (uid + extension), book / 'recipe')
        # Only proven unreferenced recipe-owned photos were omitted above;
        # shared/category/theme assets and their references remain intact.
        selected_summary = [item for item in summary if item['uid'] in wanted]
        if presentation:
            emit_progress(report, 'Wochenmarkierungen und Sortierung setzen')
            selected_summary = apply_weekly_titles(book / 'export/ext.sdb', presentation, selected_summary)
        atomic_json(book / (book_name + '.json'), selected_summary)
        (book / (book_name + '.lst')).write_text('\n'.join(sorted(item['title'] for item in selected_summary)), encoding='utf-8')
        profile['assemblySeconds'] = round(time.monotonic() - assembly_started, 3)
        profile['auditSeconds'] = 0.0
        if presentation:
            audit_started = time.monotonic()
            verify(book, set(wanted))
            profile['auditSeconds'] = round(time.monotonic() - audit_started, 3)
        profile['selectionCacheHit'] = False
        profile['selectionCacheBase'] = prepared_superset is not None
        prepared = save_selection_cache(selection_root, selection_key, book / 'export',
                                        selected_summary, wanted, stats['cached'], key, report)
        atomic_json(workspace / 'selection-cache.json', {'generation': prepared.name})
        atomic_json(workspace / 'conversion-profile.json', profile)
        atomic_json(workspace / 'conversion-stats.json', stats)
        return stats
