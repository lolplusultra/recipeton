"""Build/audit one immutable selection generation on the Pi; never switch USB.

The web service stages a fixed snapshot of JSON-formatted YAML/JPEG pairs.
All files and logs are retained on failure. No account, agent or PC is needed.
"""

import argparse
import json
import os
import re
import subprocess
import time
from pathlib import Path

from cookbook_audit import audit
from prepare_cookbook import validate_recipe
from conversion_cache import atomic_json, prepare_selection, source_hash_data, store_selection_image
from console_progress import emit_progress
from export_recipe_summary import recipe_summary


def recover_display_export(book, log_path, report=None):
    """Recover ONLY proven display-summary OOM after all recipe imports.

    Native SQLite replaces Hibernate graph hydration, not recipe conversion.
    Normal source/hash/command/FK audits still run before committing the pool.
    Never retry/accept an import, settings, initialization or unknown failure.
    """
    log = log_path.read_text(encoding='utf-8', errors='replace')
    marker = 'Caused by: java.lang.OutOfMemoryError: Java heap space'
    if marker not in log:
        return False
    frames = log.rsplit(marker, 1)[1].splitlines()[1:9]
    if not any(re.search(r'RecipeExportService\.write(FileNames|RecipeSummaries)\(', line) for line in frames):
        return False
    if any(list((book / folder).glob('*.yaml')) for folder in ('import', '000_error', '000_skip')):
        return False
    recipes = {p.stem for p in (book / 'recipe').glob('*.yaml')}
    if not recipes or not (book / 'export/ext.sdb').is_file():
        return False
    from conversion_cache import file_hash
    before = file_hash(book / 'export/ext.sdb')
    summary = recipe_summary(book / 'export/ext.sdb')
    if {r['uid'] for r in summary} != recipes or file_hash(book / 'export/ext.sdb') != before:
        raise ValueError('SQL-Uebersicht stimmt nicht mit den fertigen Rezepten ueberein.')
    atomic_json(book / (book.name + '.json'), summary)
    (book / (book.name + '.lst')).write_text('\n'.join(sorted(r['title'] for r in summary)), encoding='utf-8')
    emit_progress(report, 'Rezeptuebersicht per SQLite exportiert; Geraetepruefung folgt')
    return True


def progress(workspace, status, message):
    path = workspace / "progress.json"
    temporary = path.with_suffix(".json.part")
    temporary.write_text(json.dumps({"status": status, "message": message}, ensure_ascii=False), encoding="utf-8")
    temporary.replace(path)


def check_sources(book, include_hashes=False, *, check_commands=True, report=None):
    source = book / "import"
    paths = sorted(source.glob("*.yaml"))
    if not paths:
        raise ValueError("Die Auswahl enthält keine Rezeptquellen.")
    hashes = {}
    emit_progress(report, 'Rezeptquellen und Geraetebefehle pruefen', 0, len(paths), unit='Rezepte')
    for number, path in enumerate(paths, 1):
        if path.is_symlink() or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]*", path.stem):
            raise ValueError("Ungültige Rezeptdatei.")
        try:
            recipe = json.loads(path.read_text(encoding="utf-8-sig"))
            validate_recipe(recipe, check_commands=check_commands)
            picture = path.with_suffix(".jpg")
            if picture.is_symlink() or not picture.is_file():
                raise ValueError("Rezeptbild fehlt.")
            image = picture.read_bytes()
            if image[:3] != b"\xff\xd8\xff":
                raise ValueError("Rezeptbild ist kein JPEG.")
            hashes[path.stem] = source_hash_data(recipe, image)
            emit_progress(report, 'Rezeptquellen und Geraetebefehle pruefen', number, len(paths), unit='Rezepte')
        except (ValueError, KeyError, TypeError, OSError) as error:
            raise ValueError(f"{path.stem}: {error}") from None
    expected = {path.stem for path in paths}
    return (expected, hashes) if include_hashes else expected


def verify_export(book, expected, report=None, *, check_commands=True):
    imported = {path.stem for path in (book / "recipe").glob("*.yaml")}
    if imported != expected:
        raise ValueError("Nicht alle ausgewählten Rezepte wurden konvertiert. Das aktive Kochbuch bleibt unverändert.")
    for folder in ("000_error", "000_skip"):
        if list((book / folder).glob("*.yaml")):
            raise ValueError("Der Konverter hat Rezepte zurückgestellt. Das aktive Kochbuch bleibt unverändert.")
    summaries = json.loads((book / (book.name + ".json")).read_text(encoding="utf-8"))
    if {row["uid"] for row in summaries} != expected:
        raise ValueError("Die Rezeptliste stimmt nicht mit der Auswahl überein.")
    _, issues = audit(book / "export/ext.sdb", book / "recipe", report, check_commands=check_commands)
    if issues:
        raise ValueError("Einstellungsvergleich fehlgeschlagen: " + "; ".join(issues))
    return sum("Zzz problems" in row.get("keywords", []) for row in summaries)


def run_converter(workspace, book_name, converter, reuse=False, java='java', *, heap_mb=160, log_path=None, report=None, cancel=None):
    command = [java, "-Dfile.encoding=UTF-8", "-Xms24m", f"-Xmx{heap_mb}m", "-XX:MaxMetaspaceSize=112m", "-XX:+UseSerialGC",
               "-jar", str(converter.resolve()), f"--recipeton.rootPath={workspace}", f"--recipeton.bookName={book_name}",
               "--recipeton.bookCountry=DE", "--recipeton.bookLanguage=DE", "--recipeton.importRecipeCategoriesRecipeCountMin=1",
               "--logging.level.root=WARN", "--logging.level.com.recipeton=INFO", "--debug=false"]
    if reuse:
        command += ['--recipeton.reuseInitializedDatabase=true', '--spring.sql.init.mode=never']
    if log_path is None:
        subprocess.run(command, check=True)
    else:
        # Recipe files move to recipe/ only after Java reports SUCCESS. This
        # counts actual successful imports, not lines printed before work starts.
        book = workspace / book_name
        pending = {path.name for path in (book / 'import').glob('*.yaml')}
        def completed_recipes():
            try:
                # One native directory scan, not 15,000 separate stat calls on
                # every half-second tick during a whole-library preparation.
                with os.scandir(book / 'recipe') as entries:
                    return sum(entry.name in pending and entry.is_file(follow_symlinks=False) for entry in entries)
            except FileNotFoundError:
                return 0
        with log_path.open('w', encoding='utf-8') as log:
            process = subprocess.Popen(command, stdout=log, stderr=subprocess.STDOUT)
            last_progress = None
            try:
                while True:
                    if cancel is not None:
                        cancel()
                    completed = completed_recipes()
                    if not completed:
                        current_progress = ('Konverter initialisieren (Java-Start)', None, None)
                    elif completed == len(pending):
                        current_progress = ('Konverter: Export abschliessen', None, None)
                    else:
                        current_progress = ('Rezepte konvertieren', completed, len(pending))
                    # Do not rewrite progress.json twice per second for minutes
                    # during Spring startup. Only real phase/count changes write.
                    if current_progress != last_progress:
                        emit_progress(report, *current_progress, unit='Rezepte')
                        last_progress = current_progress
                    try:
                        code = process.wait(timeout=0.5)
                        break
                    except subprocess.TimeoutExpired:
                        pass
                if code and not recover_display_export(book, log_path, report):
                    raise subprocess.CalledProcessError(code, command)
                completed = completed_recipes()
                emit_progress(report, 'Rezepte konvertieren', completed, len(pending), unit='Rezepte')
            except BaseException:
                if process.poll() is None:
                    process.terminate()
                    try:
                        process.wait(timeout=10)
                    except subprocess.TimeoutExpired:
                        process.kill()
                        process.wait()
                raise


def build(workspace, book_name, data_root, converter, image_builder, *, preconvert_only=False, java='java', cache_only=False):
    started = time.monotonic()
    if not re.fullmatch(r"Auswahl_[0-9]{8}_[0-9]{6}_[a-f0-9]{8}", book_name):
        raise ValueError("Ungültiger Name für das Auswahl-Image.")
    book = workspace / book_name
    progress(workspace, "running", "Rezeptquellen und Gerätebefehle werden geprüft …")
    # A complete library preconversion must not stop because a catalog recipe
    # contains a manual or newly spelled command. Normal publication remains strict.
    expected, source_hashes = check_sources(book, include_hashes=True, check_commands=not preconvert_only)
    def convert_missing(root, name, reuse):
        if cache_only:
            raise ValueError('Rezept nicht vorbereitet; Cache-only startet niemals Java.')
        return run_converter(root, name, converter, reuse, java, log_path=workspace / 'converter.log',
                             report=lambda message: progress(workspace, 'running', message))
    stats = prepare_selection(workspace, book_name, data_root, converter, convert_missing,
                              lambda book, ids: verify_export(book, ids, lambda message: progress(workspace, 'running', message),
                                                              check_commands=not preconvert_only),
                              lambda message: progress(workspace, 'running', message), source_hashes=source_hashes)
    stats['conversionSeconds'] = round(time.monotonic() - started, 3)
    print(f'Rezept-Cache: {stats["reused"]} wiederverwendet, {stats["converted"]} konvertiert '
          f'({stats["conversionSeconds"]:.1f} s bis zur fertigen Auswahl).', flush=True)
    # Count labels from the immutable prepared summary without reopening the database.
    warnings = sum('Zzz problems' in row.get('keywords', []) for row in
                   json.loads((book / (book_name + '.json')).read_text(encoding='utf-8')))
    if preconvert_only:
        stats['totalSeconds'] = round(time.monotonic() - started, 3)
        atomic_json(workspace / 'conversion-stats.json', stats)
        progress(workspace, 'preconverted', f'{len(expected)} Rezepte vorbereitet; {stats["reused"]} wiederverwendet, '
                 f'{stats["converted"]} konvertiert. Keine Veröffentlichung, USB unverändert.')
        return stats
    image = book / (book_name + ".iso")
    prepared_image = image.is_file() and image.stat().st_size > 0
    if not prepared_image:
        progress(workspace, "running", "Das USB-Kochbuch-Image wird erstellt …")
        environment = dict(os.environ, RECIPETON_TMDATA_ROOT=str(workspace),
                           RECIPETON_TM5_KEY_FILE=str(data_root / "shared/key.hex"),
                           RECIPETON_TM5_BASE_IMAGE=str(data_root / "shared/empty.iso"))
        subprocess.run(["sh", str(image_builder), book_name], env=environment, check=True)
    if not image.is_file() or image.stat().st_size == 0:
        raise ValueError("Image wurde nicht erstellt.")
    if not prepared_image:
        try:
            store_selection_image(data_root, workspace, image)
        except (OSError, ValueError, KeyError, TypeError) as error:
            print(f"Schnell-Cache konnte nicht gespeichert werden: {error}", flush=True)
    stats['totalSeconds'] = round(time.monotonic() - started, 3)
    stats['imageSeconds'] = round(stats['totalSeconds'] - stats['conversionSeconds'], 3)
    atomic_json(workspace / 'conversion-stats.json', stats)
    progress(workspace, "built", f"Image erstellt: {len(expected)} Rezepte, {warnings} mit Zutaten-Prüfhinweis. Bereit zur Übertragung.")
    return stats


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--workspace", type=Path, required=True)
    parser.add_argument("--book-name", required=True)
    parser.add_argument("--data-root", type=Path, required=True)
    parser.add_argument("--converter", type=Path, default=Path("/opt/recipeton/tools/recipeton-tmdata-service.jar"))
    parser.add_argument("--image-builder", type=Path, default=Path("/opt/recipeton/tools/build_cookstick_images.sh"))
    parser.add_argument('--preconvert-only', action='store_true', help='Cache vorbereiten; kein Image bauen und nie USB verändern')
    parser.add_argument('--cache-only', action='store_true', help='Bei Cache-Luecken abbrechen, niemals Java starten')
    parser.add_argument('--java', default='java')
    args = parser.parse_args()
    workspace, data_root = args.workspace.resolve(), args.data_root.resolve()
    if workspace.parent != data_root.parent / "selection-jobs" or not workspace.is_dir():
        parser.error("Arbeitsverzeichnis liegt nicht im vorgesehenen selection-jobs-Ordner.")
    try:
        build(workspace, args.book_name, data_root, args.converter, args.image_builder,
              preconvert_only=args.preconvert_only, java=args.java, cache_only=args.cache_only)
        return 0
    except Exception as error:
        message = str(error) if isinstance(error, ValueError) else "Kochbuchaufbau fehlgeschlagen; build.log und converter.log des Auftrags prüfen."
        progress(workspace, "failed", message)
        print(message, flush=True)
        return 1


if __name__ == "__main__":
    raise SystemExit(main())
