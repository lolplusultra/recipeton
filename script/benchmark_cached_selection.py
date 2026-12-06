"""Benchmark real cached TM5 builds without Java or USB publication.

Creates a NEW isolated output directory. Immutable cache files are hard-linked
where possible (copied otherwise); only newly assembled databases are modified.
With --image-builder, uses the owner's existing private shared image inputs on
the same machine, never prints/copies the media key and never switches USB.
"""
import argparse
from contextlib import closing
import json
import os
from pathlib import Path
import shutil
import sqlite3
import time

from build_selection import build, verify_export
from conversion_cache import atomic_json, cache_lock, fingerprint, read_cache


def benchmark(data_root, output, converter, *, recipe_ids=None, image_builder=None):
    data_root, output, converter = map(Path.resolve, (data_root, output, converter))
    if output.exists() or output == data_root or output.is_relative_to(data_root):
        raise ValueError('Choose a NEW output folder outside the source data root.')
    data = output / 'tmdata'
    def immutable_copy(source, destination):
        try:
            os.link(source, destination)
        except OSError:
            shutil.copy2(source, destination)
    with cache_lock(data_root / '.conversion-cache'):
        cached = read_cache(data_root / '.conversion-cache', fingerprint(converter), trusted=True)
        if not cached:
            raise ValueError('No compatible prepared recipe pool.')
        source, sources, _ = cached
        ids = recipe_ids or sorted(sources)[:min(59, len(sources))]
        if not ids or not set(ids) <= sources.keys():
            raise ValueError('Requested recipes are not in the prepared pool.')
        print(f'Isolating immutable pool ({len(sources)} prepared recipes), no conversion/publication ...', flush=True)
        target = data / '.conversion-cache' / source.name
        shutil.copytree(source, target, copy_function=immutable_copy)
        atomic_json(target.parent / 'current.json', {'generation': source.name})
    if image_builder:
        # A local symlink, not a second copy of the owner's private media key.
        (data / 'shared').symlink_to(data_root / 'shared', target_is_directory=True)
    definitions = {uid: json.loads((target / 'recipe' / (uid + '.yaml')).read_text(encoding='utf-8-sig')) for uid in ids}
    sample = ids[0]
    base = {uid: dict(recipe) for uid, recipe in definitions.items()}
    toggled = {uid: dict(recipe) for uid, recipe in definitions.items()}
    name = toggled[sample]['name']
    toggled[sample]['name'] = name[2:] if name.startswith('- ') else '- ' + name
    cases = [('baseline', base), ('weekly-toggle', toggled), ('repeat-weekly', toggled)]
    if len(ids) > 1:
        cases.append(('remove-one', {uid: recipe for uid, recipe in toggled.items() if uid != ids[-1]}))
    results = []
    for number, (label, recipes) in enumerate(cases, 1):
        book = f'Auswahl_20000101_000000_{number:08x}'
        workspace = output / 'selection-jobs' / book
        staged = workspace / book / 'import'
        staged.mkdir(parents=True)
        for uid, recipe in recipes.items():
            atomic_json(staged / (uid + '.yaml'), recipe)
            immutable_copy(target / 'recipe' / (uid + '.jpg'), staged / (uid + '.jpg'))
        started = time.monotonic()
        # An accidental miss fails loudly; the benchmark NEVER launches Java.
        stats = build(workspace, book, data, converter, image_builder or Path('/unused'),
                      preconvert_only=image_builder is None, cache_only=True)
        profile = json.loads((workspace / 'conversion-profile.json').read_text())
        result = dict(case=label, elapsedSeconds=round(time.monotonic()-started, 3), **stats, profile=profile)
        # Exact-image hits deliberately omit a redundant export/source copy.
        if not profile.get('trustedSelectionCache'):
            verify_export(workspace / book, set(recipes))
            with closing(sqlite3.connect(workspace / book / 'export/ext.sdb')) as db:
                original = db.execute('SELECT originalTitle FROM recipe WHERE uid=?', (sample,)).fetchone()
                assert original and original[0] == recipes[sample]['name'].strip()
        assert stats['converted'] == 0
        results.append(result)
        print(json.dumps(result, ensure_ascii=False), flush=True)
        atomic_json(output / 'benchmark-results.json', results)
    print('PASS: cached baseline/weekly/repeat/subset; no Java and no USB publication.', flush=True)
    return results


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--data-root', required=True, type=Path)
    parser.add_argument('--output', required=True, type=Path)
    parser.add_argument('--converter', required=True, type=Path)
    parser.add_argument('--recipe-ids', nargs='+')
    parser.add_argument('--image-builder', type=Path)
    args = parser.parse_args()
    benchmark(args.data_root, args.output, args.converter, recipe_ids=args.recipe_ids, image_builder=args.image_builder)


if __name__ == '__main__':
    main()
