"""Prepare missing LOCAL recipes at low priority; never publish or touch USB.

Runs against an isolated copy, yields to user jobs, and promotes an audited
generation only if the live cache has not changed. Optional systemd timer.
"""
import argparse
from contextlib import closing
from datetime import datetime
import json
from pathlib import Path
import re
import shutil
import stat
import time
import urllib.error
import urllib.request
import uuid

from build_selection import check_sources, run_converter, verify_export
from cookbook_audit import recipe_settings
from console_progress import ConsoleProgress, emit_progress
from conversion_cache import (atomic_json, cache_lock, cached_fingerprint, clean_retired_pool_cache, fingerprint,
                              prepare_selection, prune_pool_cache, read_cache, source_hash_data)

ID = re.compile(r'[A-Za-z0-9][A-Za-z0-9_-]{0,127}')
MANAGED = re.compile(r'Auswahl_[0-9]{8}_[0-9]{6}_[a-f0-9]{8}')


class YieldToUser(RuntimeError):
    pass


def stamp(paths):
    result = []
    for path in paths:
        try:
            s = path.lstat()
        except FileNotFoundError:
            result.append(None)
            continue
        if stat.S_ISLNK(s.st_mode):
            raise ValueError('Symbolic recipe files are not allowed')
        result.append([s.st_dev, s.st_ino, s.st_size, s.st_mtime_ns, s.st_ctime_ns])
    return result


def inventory(root):
    """Same source-book ordering as SelectionService, excluding managed images."""
    found = {}
    if (root / '.recipe-edits').is_symlink():
        raise ValueError('Linked draft folder is not allowed')
    for book in sorted(root.iterdir()):
        if not ID.fullmatch(book.name) or MANAGED.fullmatch(book.name) or book.is_symlink():
            continue
        summary, recipes = book / (book.name + '.json'), book / 'recipe'
        if not summary.is_file() or summary.is_symlink() or not recipes.is_dir() or recipes.is_symlink():
            continue
        for row in json.loads(summary.read_text(encoding='utf-8-sig')):
            uid = row.get('uid', '')
            if not isinstance(uid, str) or not ID.fullmatch(uid) or uid in found:
                continue
            paths = [recipes / (uid + '.yaml'), recipes / (uid + '.jpg'),
                     root / '.recipe-edits' / (uid + '.json')]
            if paths[0].is_file() and paths[1].is_file():
                if any(p.is_symlink() for p in paths):
                    raise ValueError('Linked recipe source is not allowed')
                found[uid] = (book.name, paths)
    return found


class Guard:
    def __init__(self, root, report):
        self.root, self.report, self.last = root, report, 0
    def check(self, force=False):
        if force or time.monotonic() - self.last >= .5:
            self.last = time.monotonic()
            state = json.loads((self.root / '.selection.json').read_text(encoding='utf-8'))
            if state.get('job', {}).get('running'):
                raise YieldToUser('Foreground cookbook update has priority')
    def __call__(self, message):
        self.check()
        self.report(message)
    def progress(self, *args, **kwargs):
        self.check()
        emit_progress(self.report, *args, **kwargs)


def effective(uid, book, paths, base_url):
    original = json.loads(paths[0].read_text(encoding='utf-8-sig'))
    devices = original.get('devices') or []
    eligible = (original.get('locale') or '').lower().startswith('de') and (
        bool(devices) and all(d in ('TM31', 'TM5') for d in devices)
        if book == 'Rezeptwelt_Import' else 'TM5' in devices)
    if not eligible:
        raise ValueError('Not a German TM5-compatible source')
    if book == 'Rezeptwelt_Import':
        url = base_url.rstrip('/') + '/api/selection/recipes/' + uid + '/editor'
        with urllib.request.urlopen(url, timeout=90) as response:
            recipe = json.load(response)['preview']
    elif paths[2].is_file():
        recipe = json.loads(paths[2].read_text(encoding='utf-8'))['recipe']
    else:
        recipe = original
    return recipe, paths[1].read_bytes()


def remove_worker_directory(home, work):
    """Only marked, generated worker paths; originals and live caches excluded."""
    if (not re.fullmatch(r'run-[a-f0-9]{32}', work.name) or work.is_symlink()
            or work.resolve().parent != home.resolve()
            or not (work / '.background-work-v1').is_file()):
        raise ValueError('Refusing to remove an unowned worker directory')
    logs = home / 'logs'
    logs.mkdir(exist_ok=True)
    if (work / 'converter.log').is_file():
        shutil.copy2(work / 'converter.log', logs / (work.name + '.log'))
    shutil.rmtree(work)


def prepare_background(root, converter, *, base_url='http://127.0.0.1:8080', batch_size=16,
                       java='java', report=print, convert=None):
    root, converter = root.resolve(), converter.resolve()
    if not 1 <= batch_size <= 1000:
        raise ValueError('Batch size must be 1..1000')
    home = root.parent / 'background-preconversion'
    home.mkdir(exist_ok=True)
    guard = Guard(root, report)
    result = dict(status='scanning', scanned=0, prepared=0, pending=0, skipped={})
    status_file, memo_file = home / 'status.json', home / 'sources.json'
    memo, work, memo_dirty = {}, None, False
    try:
        # A separate worker lock: never retain the foreground cache lock during
        # staging, Java startup, copying, audits, or background progress waits.
        with cache_lock(home / 'worker'):
            guard.check(True)
            # systemd kills the entire worker control group on shutdown/OOM.
            # A subsequent timer run can discard only its marked orphan copies.
            for orphan in home.glob('run-*'):
                guard.check()
                if (orphan / '.background-work-v1').is_file():
                    remove_worker_directory(home, orphan)
            clean_retired_pool_cache(root / '.conversion-cache', guard.check)
            key = cached_fingerprint(converter, root / '.conversion-cache')
            if memo_file.is_file():
                saved = json.loads(memo_file.read_text(encoding='utf-8'))
                if saved.get('fingerprint') == key:
                    memo = saved.get('sources', {})
            with cache_lock(root / '.conversion-cache'):
                cached = read_cache(root / '.conversion-cache', key, trusted=True)
                previous = dict(cached[1]) if cached else {}
                baseline = cached[0].name if cached else None
            wanted, recipes, versions = {}, {}, {}
            entries = inventory(root)
            for number, (uid, (book, paths)) in enumerate(entries.items(), 1):
                guard.check()
                version = stamp(paths)
                known = memo.get(uid, {})
                if known.get('stamp') == version and known.get('digest') == previous.get(uid) and known.get('digest'):
                    result['scanned'] += 1
                    continue
                if known.get('stamp') == version and known.get('error'):
                    result['skipped'][uid] = known['error']
                    continue
                if known.get('stamp') == version and known.get('digest') and len(wanted) >= batch_size:
                    result['pending'] += 1
                    result['scanned'] += 1
                    continue
                try:
                    recipe, image = effective(uid, book, paths, base_url)
                    if not image.startswith(b'\xff\xd8\xff'):
                        raise ValueError('Recipe image is not JPEG')
                    recipe_settings(recipe)
                    if stamp(paths) != version:
                        raise YieldToUser('Recipe changed while being read; retry later')
                    digest = source_hash_data(recipe, image)
                    memo[uid] = dict(stamp=version, digest=digest)
                    memo_dirty = True
                    if previous.get(uid) != digest:
                        result['pending'] += 1
                        if len(wanted) < batch_size:
                            wanted[uid], recipes[uid], versions[uid] = digest, (recipe, image), (paths, version)
                except urllib.error.HTTPError as error:
                    if error.code not in (400, 404):
                        raise  # Transient server/auth errors must not blacklist sources.
                    memo[uid] = dict(stamp=version, error=str(error))
                    memo_dirty = True
                    result['skipped'][uid] = str(error)
                except (ValueError, KeyError) as error:
                    memo[uid] = dict(stamp=version, error=str(error))
                    memo_dirty = True
                    result['skipped'][uid] = str(error)
                result['scanned'] += 1
                if number % 250 == 0:
                    atomic_json(status_file, result)
                    emit_progress(report, 'Bibliothek im Hintergrund pruefen', number, len(entries), unit='Rezepte')
            if memo_dirty:
                atomic_json(memo_file, dict(fingerprint=key, sources=memo))
                memo_dirty = False
            if not wanted:
                result['status'] = 'ready'
                return result
            # One disposable full working copy, plus a 2 GiB free-space reserve.
            pool_bytes = sum(p.stat().st_size for p in cached[0].rglob('*') if p.is_file()) if cached else 0
            if shutil.disk_usage(root).free < pool_bytes + 2 * 1024**3:
                result['status'] = 'paused-low-space'
                return result
            guard.check(True)
            work = home / ('run-' + uuid.uuid4().hex)
            name = 'Auswahl_' + datetime.now().strftime('%Y%m%d_%H%M%S') + '_' + uuid.uuid4().hex[:8]
            staged = work / name / 'import'
            staged.mkdir(parents=True)
            (work / '.background-work-v1').write_text('v1', encoding='ascii')
            for uid, (recipe, image) in recipes.items():
                atomic_json(staged / (uid + '.yaml'), recipe)
                (staged / (uid + '.jpg')).write_bytes(image)
            isolated = work / 'prepared'
            isolated.mkdir()
            check_sources(work / name)
            def run(folder, book_name, reuse):
                guard.check(True)
                if convert:
                    return convert(folder, book_name, reuse)
                return run_converter(folder, book_name, converter, reuse, java,
                                     log_path=work / 'converter.log', report=guard, cancel=guard.check)
            stats = prepare_selection(work, name, isolated, converter, run,
                                      lambda book, ids: verify_export(book, ids, guard), guard,
                                      pool_only=True, source_hashes=wanted, seed_root=root / '.conversion-cache')
            guard.check(True)
            current = read_cache(isolated / '.conversion-cache', key, trusted=True)
            if not current:
                raise ValueError('Background result missing its audited cache')
            for paths, version in versions.values():
                if stamp(paths) != version:
                    raise YieldToUser('Recipe changed during preparation')
            with cache_lock(root / '.conversion-cache'):
                guard.check(True)
                live = read_cache(root / '.conversion-cache', key, trusted=True)
                if (live[0].name if live else None) != baseline or fingerprint(converter) != key:
                    result['status'] = 'retry-live-cache-changed'
                    return result
                target = root / '.conversion-cache' / current[0].name
                current[0].rename(target)
                atomic_json(target.parent / 'current.json', dict(generation=target.name))
                prune_pool_cache(target.parent, key, guard)
            result.update(status='prepared', prepared=stats['converted'])
            clean_retired_pool_cache(root / '.conversion-cache', guard.check)
            return result
    except YieldToUser as error:
        result.update(status='yielded', message=str(error))
        return result
    except Exception as error:
        # A bad new source must not repeatedly block other missing recipes.
        # Keep its failure until its input or the converter changes; never
        # install a partially converted batch or relax the independent audit.
        if work:
            for failed in work.glob('.conversion-work/*/000_error/*.yaml'):
                if failed.stem in memo:
                    memo[failed.stem]['error'] = 'Converter rejected this source; inspect retained log'
                    memo_dirty = True
        result.update(status='failed', message=str(error))
        return result
    finally:
        if memo_dirty:
            atomic_json(memo_file, dict(fingerprint=locals().get('key'), sources=memo))
        if work and (work / '.background-work-v1').is_file():
            remove_worker_directory(home, work)
        atomic_json(status_file, result)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('--data-root', required=True, type=Path)
    parser.add_argument('--converter', type=Path, default=Path('/opt/recipeton/tools/recipeton-tmdata-service.jar'))
    parser.add_argument('--base-url', default='http://127.0.0.1:8080')
    parser.add_argument('--batch-size', type=int, default=16)
    args = parser.parse_args()
    with ConsoleProgress('Lokale Rezepte im Hintergrund vorbereiten; kein USB-Zugriff') as report:
        result = prepare_background(args.data_root, args.converter, base_url=args.base_url,
                                    batch_size=args.batch_size, report=report)
    print(json.dumps(result, ensure_ascii=False), flush=True)
    if result['status'] == 'failed':
        raise SystemExit(1)


if __name__ == '__main__':
    main()
