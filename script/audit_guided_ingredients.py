"""Read-only scan for duplicate ingredient prompts and German weighing screens.

This diagnostic reports candidates for review; it does not change sources,
databases, caches or USB, and does not certify ingredient assignment or recipes.
It accepts a plain exported ext.sdb, without any media key or image.
"""

import argparse
from collections import Counter
from contextlib import closing
import html
import json
from pathlib import Path
import re
import sqlite3
import unicodedata

from console_progress import ConsoleProgress, emit_progress


WEIGH = re.compile(r'\beinwiegen\b', re.IGNORECASE)
OILS = {'öl', 'olivenöl', 'rapsöl', 'sonnenblumenöl', 'sesamöl', 'kokosöl',
        'erdnussöl', 'pflanzenöl'}


def plain(text):
    return ' '.join(unicodedata.normalize('NFC', html.unescape(re.sub(r'<[^>]+>', ' ', text))).split())


def occurrences(name, text):
    return len(re.findall(r'(?<!\w)' + re.escape(name) + r'(?!\w)', text, re.IGNORECASE))


def duplicate_reference(created, regular, instruction):
    """Require one source reference represented twice, rather than a substring guess."""
    extra = plain(created).casefold()
    known = plain(regular).casefold()
    if not extra or occurrences(extra, instruction) != 1:
        return False
    if extra == known:
        return True
    # Distinct explicitly named oils are legitimate: 'Olivenöl und Öl' is not
    # evidence of a duplicate. Never infer Ei from words such as Reis or Eiweiß.
    return extra == 'öl' and known in OILS and occurrences(known, instruction) == 0


def audit(database, recipes=None, report=None):
    findings = []
    emit_progress(report, 'Rezeptschritte lesen')
    with closing(sqlite3.connect(database.resolve().as_uri() + '?mode=ro', uri=True)) as db:
        db.row_factory = sqlite3.Row
        db.execute('PRAGMA query_only=ON')
        titles = dict(db.execute('SELECT uid,originalTitle FROM recipe'))
        steps = {}
        for row in db.execute('''
                SELECT r.uid,s.id,s.position,l.locale_id,l.text FROM recipeStep s
                JOIN recipe r ON r.id=s.recipe_id
                JOIN recipeStepLang l ON l.recipeStep_id=s.id AND l.recipeStepLangAttribute_id=1
                ORDER BY r.uid,s.position,l.locale_id'''):
            steps[(row['id'], row['locale_id'])] = dict(uid=row['uid'], stepId=row['id'],
                position=row['position'], text=plain(row['text']), regular=[], created=[])

        emit_progress(report, 'Zutatenbildschirme lesen')
        for row in db.execute('''
                SELECT i.recipeStep_id,n.locale_id,i.guidedIngredientStep_id AS guidedId,n.text AS name,
                       i.guidedIngredientStepWeighingAttribute_id AS scale,
                       t.guidedIngredientStepTextAttribute_id AS textType,t.isPredefined AS predefined,
                       u.text AS unit,
                       EXISTS (SELECT 1 FROM guidedIngredientStepIngredientAmountRange a
                         WHERE a.guidedIngredientStep_id=i.guidedIngredientStep_id
                           AND a.recipeStep_id=i.recipeStep_id AND a.recipeIngredient_id=i.recipeIngredient_id) AS hasAmount
                FROM guidedIngredientStepIngredient i
                JOIN ingredientNotationLang n ON n.ingredientNotation_id=i.ingredientNotation_id
                  AND n.ingredientNotationLangAttribute_id=1
                JOIN guidedIngredientStepText t ON t.id=i.guidedIngredientStepText_id
                LEFT JOIN unitNotationLang u ON u.unitNotation_id=i.unitNotation_id
                  AND u.unitNotationLangAttribute_id=1 AND u.locale_id=n.locale_id'''):
            step = steps.get((row['recipeStep_id'], row['locale_id']))
            if step is not None:
                step['regular'].append(dict(row))
        for row in db.execute('''
                SELECT g.recipeStep_id,n.locale_id,g.id AS guidedId,n.text AS name,
                       c.guidedIngredientStepWeighingAttribute_id AS scale,
                       EXISTS (SELECT 1 FROM guidedCreatedIngredientAmountRange a
                         WHERE a.guidedCreatedIngredientStep_id=g.id) AS hasAmount
                FROM guidedCreatedIngredientStep c JOIN guidedStep g ON g.id=c.guidedStep_id
                JOIN guidedCreatedIngredientNotationLang n
                  ON n.guidedCreatedIngredientNotation_id=c.guidedCreatedIngredientNotation_id'''):
            step = steps.get((row['recipeStep_id'], row['locale_id']))
            if step is not None:
                step['created'].append(dict(row))

    counts = Counter()
    seen = set()

    def finding(step, code, **detail):
        # A multilingual display must not count the same exported step twice.
        key = (step['stepId'], code, detail.get('guidedId'))
        if key in seen:
            return
        seen.add(key)
        findings.append(dict(uid=step['uid'], title=titles[step['uid']],
            stepId=step['stepId'], position=step['position'], instruction=step['text'], code=code, **detail))

    weighing_steps = set()
    weighing_recipes = set()
    for number, step in enumerate(steps.values(), 1):
        emit_progress(report, 'Zutatenschritte pruefen', number, len(steps), unit='Schritte')
        for extra in step['created']:
            if extra['hasAmount']:
                continue
            matches = [regular for regular in step['regular'] if regular['hasAmount']
                       and duplicate_reference(extra['name'], regular['name'], step['text'])]
            if matches:
                finding(step, 'duplicate_unquantified_ingredient', ingredient=extra['name'],
                    matchedIngredients=sorted({regular['name'] for regular in matches}),
                    matchedGuidedIds=sorted({regular['guidedId'] for regular in matches}),
                    guidedId=extra['guidedId'])

        if not WEIGH.search(step['text']):
            continue
        weighing_steps.add(step['stepId'])
        weighing_recipes.add(step['uid'])
        screens = step['regular'] + step['created']
        active = [screen for screen in screens if screen['scale'] in (1, 2)]
        if not active:
            finding(step, 'missing_weighing_scale', review=True)
        for screen in active:
            if not screen['hasAmount']:
                finding(step, 'missing_weighing_amount', ingredient=screen['name'], guidedId=screen['guidedId'], review=True)
        for screen in step['regular']:
            if screen['scale'] == 1 and (screen['textType'] not in (1, 2) or not screen['predefined']):
                finding(step, 'nonstandard_main_weighing_display', ingredient=screen['name'], guidedId=screen['guidedId'])
            if screen['scale'] == 3 and plain(screen['unit'] or '').casefold() in {'g', 'kg'}:
                finding(step, 'inactive_weighing_ingredient', ingredient=screen['name'], guidedId=screen['guidedId'], review=True)

    source_stats = None
    if recipes is not None:
        paths = sorted(path for path in recipes.iterdir() if path.suffix.lower() in {'.yaml', '.yml'})
        source_ids, weighing_ids, mentions, errors = set(), set(), 0, []
        for number, path in enumerate(paths, 1):
            source_ids.add(path.stem)
            try:
                source = json.loads(path.read_text(encoding='utf-8-sig'))
                found = sum(len(WEIGH.findall(plain(text))) for section in source['recipeSections']
                            for text in section['instructions'])
                mentions += found
                if found:
                    weighing_ids.add(path.stem)
            except (OSError, ValueError, KeyError, TypeError) as error:
                errors.append(dict(uid=path.stem, error=str(error)))
            emit_progress(report, 'Lokale Quellen pruefen', number, len(paths), unit='Rezepte')
        source_stats = dict(recipes=len(source_ids), weighingRecipes=len(weighing_ids),
            weighingMentions=mentions, sourceErrors=errors, missingDatabaseIds=sorted(source_ids - titles.keys()),
            missingSourceIds=sorted(titles.keys() - source_ids),
            weighingRecipesWithoutExportedWeighingText=sorted(weighing_ids - weighing_recipes))
    findings.sort(key=lambda row: (row['uid'], row['position'], row['code'], row.get('guidedId', 0)))
    counts.update(row['code'] for row in findings)
    return dict(databaseRecipes=len(titles), databaseSteps=len({key[0] for key in steps}),
        weighingRecipes=len(weighing_recipes), weighingSteps=len(weighing_steps),
        affectedRecipes=len({row['uid'] for row in findings}), counts=dict(sorted(counts.items())),
        sources=source_stats, findings=findings)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('database', type=Path, help='Plain exported ext.sdb; opened read-only')
    parser.add_argument('--recipes', type=Path, help='Also verify coverage of local JSON-formatted recipe sources')
    parser.add_argument('--output', type=Path, required=True, help='Private JSON report destination')
    args = parser.parse_args()
    destination = args.output.resolve()
    if destination == args.database.resolve() or (args.recipes is not None
            and destination.is_relative_to(args.recipes.resolve())):
        parser.error('Report destination must be separate from the input database and recipe sources.')
    with ConsoleProgress('Zutaten- und Waagenpruefung starten') as progress:
        result = audit(args.database, args.recipes, progress)
    args.output.parent.mkdir(parents=True, exist_ok=True)
    args.output.write_text(json.dumps(result, indent=2, ensure_ascii=False), encoding='utf-8')
    print(f"{result['databaseRecipes']} Rezepte; {result['affectedRecipes']} mit Pruefkandidaten.")
    print(json.dumps(result['counts'], ensure_ascii=True))
    print(f'Bericht: {args.output}')
    return 1 if result['findings'] or (result['sources'] and (
        result['sources']['sourceErrors'] or result['sources']['missingDatabaseIds'] or
        result['sources']['missingSourceIds'] or result['sources']['weighingRecipesWithoutExportedWeighingText'])) else 0


if __name__ == '__main__':
    raise SystemExit(main())
