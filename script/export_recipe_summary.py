"""Read display-only recipe metadata without loading the Hibernate entity graph.

Matches RecipeExportService: prefer the configured locale, then lowest locale
ID, TITLE/NAME attribute 1, and omit category names beginning with '#'. No SQL
data or cooking settings are modified.
"""
from contextlib import closing
import sqlite3


def recipe_summary(database, language='de', country='DE'):
    with closing(sqlite3.connect(database.resolve().as_uri() + '?mode=ro', uri=True)) as connection:
        locales = connection.execute(
            'SELECT l.id FROM locale l JOIN language a ON a.id=l.language_id '
            'JOIN country c ON c.id=l.country_id WHERE a.code=? AND c.code=?',
            (language, country)).fetchall()
        if len(locales) != 1:
            raise ValueError('Eindeutige Standard-Lokalisierung fehlt.')
        locale = locales[0][0]

        def labels(table, owner, attribute):
            result = {}
            for key, text in connection.execute(
                    f'SELECT {owner}, text FROM {table} WHERE {attribute}=1 '
                    'ORDER BY CASE WHEN locale_id=? THEN -1 ELSE locale_id END', (locale,)):
                result.setdefault(key, text)
            return result

        titles = labels('recipeLang', 'recipe_id', 'recipeLangAttribute_id')
        categories = labels('recipeCategoryLang', 'recipeCategory_id', 'recipeCategoryLangAttribute_id')
        summary, by_id, seen = [], {}, set()
        for key, uid in connection.execute('SELECT id, uid FROM recipe ORDER BY id'):
            if uid in seen or key not in titles or not titles[key]:
                raise ValueError('Doppelte Rezept-ID oder fehlender Rezepttitel.')
            seen.add(uid)
            row = dict(uid=uid, title=titles[key], keywords=[])
            summary.append(row)
            by_id[key] = row
        for key, category in connection.execute(
                'SELECT recipe_id, recipeCategory_id FROM recipe_recipeCategory '
                'ORDER BY recipe_id, recipeCategory_id'):
            if key not in by_id or category not in categories:
                raise ValueError('Ungültige Kategorie-/Rezeptreferenz.')
            text = categories[category]
            if not text.startswith('#'):
                by_id[key]['keywords'].append(text)
        return summary
