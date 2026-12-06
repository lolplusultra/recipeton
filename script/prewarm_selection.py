"""Prebuild likely next selections into the image cache; NEVER publish to USB.

Uses the last published immutable source snapshot and local saved lists. Cooks
still explicitly choose 'TM5 aktualisieren'. No agent, network API or Java is
needed: cache misses are skipped. Stops for a user-started publication or low
disk space. Keeps at most --max-variants images; normal bounded cache eviction
also applies (RECIPETON_SELECTION_CACHE_LIMIT, default 128; 1 GiB disk reserve).
"""
import argparse
from datetime import datetime
import json
from pathlib import Path
import re
import shutil
import time
import uuid

from build_selection import build
from conversion_cache import atomic_json


def variants(recipes, selected, week):
    yield 'current', recipes
    for uid in sorted(recipes):
        candidate = {key: dict(recipe) for key, recipe in recipes.items()}
        if uid in week:
            if uid in selected:
                if not candidate[uid]['name'].startswith('- '):
                    raise ValueError('Snapshot does not match weekly markers')
                candidate[uid]['name'] = candidate[uid]['name'][2:]
            else:
                del candidate[uid]
        else:
            candidate[uid]['name'] = '- ' + candidate[uid]['name']
        if candidate:
            yield 'week-' + uid, candidate
    for uid in sorted(selected - week):
        candidate = {key: recipe for key, recipe in recipes.items() if key != uid}
        if candidate:
            yield 'remove-' + uid, candidate


def prewarm(root, converter, image_builder, *, max_variants=64, report=print):
    root = root.resolve()
    if not 1 <= max_variants <= 128:
        raise ValueError('Choose between 1 and 128 variants')
    state_file = root / '.selection.json'
    state = json.loads(state_file.read_text(encoding='utf-8'))
    if state['job']['running']:
        raise ValueError('Cookbook update is running; retry when idle')
    book_id = state.get('publishedBookId', '')
    if not isinstance(book_id, str) or not re.fullmatch(r'Auswahl_[0-9]{8}_[0-9]{6}_[a-f0-9]{8}', book_id):
        raise ValueError('No published selection snapshot')
    snapshot = root / book_id / 'import'
    if snapshot.is_symlink() or not snapshot.resolve().is_relative_to(root):
        raise ValueError('Invalid source snapshot')
    recipes = {p.stem: json.loads(p.read_text(encoding='utf-8-sig')) for p in snapshot.glob('*.yaml')}
    selected = {ref['recipeId'] for ref in state['selected']}
    week = {ref['recipeId'] for ref in state.get('week', [])}
    if set(recipes) != selected | week or week != set(state.get('publishedWeekIds', [])):
        raise ValueError('Saved plan differs from published snapshot; publish it first or prewarm later')
    output = root.parent / 'prewarm' / ('run-' + uuid.uuid4().hex)
    output.mkdir(parents=True)
    jobs = output / 'jobs'
    jobs.mkdir()
    result = dict(status='running', prepared=0, skipped=0, results=[])
    for number, (label, candidate) in enumerate(variants(recipes, selected, week)):
        if number >= max_variants:
            break
        current = json.loads(state_file.read_text(encoding='utf-8'))
        if current['job']['running']:
            result['status'] = 'yielded-to-user-update'
            break
        if current['selected'] != state['selected'] or current.get('week', []) != state.get('week', []):
            result['status'] = 'stopped-plan-changed'
            break
        if shutil.disk_usage(root).free < 2*1024**3:
            result['status'] = 'stopped-low-space'
            break
        name = 'Auswahl_' + datetime.now().strftime('%Y%m%d_%H%M%S') + '_' + uuid.uuid4().hex[:8]
        workspace = jobs / name
        staged = workspace / name / 'import'
        staged.mkdir(parents=True)
        for uid, recipe in candidate.items():
            if not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_-]*', uid):
                raise ValueError('Invalid recipe ID')
            atomic_json(staged / (uid + '.yaml'), recipe)
            shutil.copy2(snapshot / (uid + '.jpg'), staged / (uid + '.jpg'))
        started = time.monotonic()
        try:
            stats = build(workspace, name, root, converter, image_builder, cache_only=True)
            result['prepared'] += 1
            result['results'].append(dict(variant=label, seconds=round(time.monotonic()-started, 3), **stats))
            report(f'Prewarm {number+1}/{max_variants}: {label}, {time.monotonic()-started:.1f} s; no Java/USB.', flush=True)
            # Only our NEW disposable workspace, never tmdata/the active book.
            if workspace.resolve().parent != jobs.resolve() or workspace.is_symlink():
                raise ValueError('Unsafe prewarm cleanup target')
            shutil.rmtree(workspace)
        except ValueError as error:
            result['skipped'] += 1
            result['results'].append(dict(variant=label, error=str(error)))
            report(f'Prewarm skipped {label}: {error}', flush=True)
        atomic_json(output / 'prewarm-report.json', result)
    else:
        result['status'] = 'complete'
    if result['status'] == 'running':
        result['status'] = 'complete'
    atomic_json(output / 'prewarm-report.json', result)
    report(f'Prewarm done: {result["prepared"]} prepared, {result["skipped"]} skipped; lists and USB unchanged. {output}', flush=True)
    return result


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--data-root', required=True, type=Path)
    parser.add_argument('--converter', type=Path, default=Path('/opt/recipeton/tools/recipeton-tmdata-service.jar'))
    parser.add_argument('--image-builder', type=Path, default=Path('/opt/recipeton/tools/build_cookstick_images.sh'))
    parser.add_argument('--max-variants', type=int, default=64)
    args = parser.parse_args()
    prewarm(args.data_root, args.converter, args.image_builder, max_variants=args.max_variants)


if __name__ == '__main__':
    main()
