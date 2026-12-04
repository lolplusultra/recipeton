"""Stage local recipe definitions and quarantine unsupported recipes, without editing sources."""

import argparse
import json
import re
import shutil
from pathlib import Path

from cookbook_audit import recipe_settings
from command_policy import POLICY_VERSION, prepare_recipe
from console_progress import ConsoleProgress, emit_progress


def validate_recipe(recipe, *, check_commands=True):
    if not isinstance(recipe, dict) or not isinstance(recipe.get("name"), str) or not recipe["name"].strip():
        raise ValueError("Rezepttitel fehlt.")
    if not str(recipe.get("locale", "")).lower().startswith("de"):
        raise ValueError("Keine deutsche Rezeptfassung.")
    if "TM5" not in recipe.get("devices", []):
        raise ValueError("TM5-Kompatibilität fehlt.")
    sections = recipe.get("recipeSections")
    if not isinstance(sections, list) or not sections:
        raise ValueError("Zubereitungsabschnitte fehlen.")
    ingredients, instructions = [], []
    for section in sections:
        if not isinstance(section, dict):
            raise ValueError("Ungültiger Zubereitungsabschnitt.")
        for field, collected in (("ingredients", ingredients), ("instructions", instructions)):
            entries = section.get(field)
            if not isinstance(entries, list) or any(not isinstance(item, str) or not item.strip() for item in entries):
                raise ValueError(f"Ungültige Liste: {field}.")
            collected.extend(entries)
    if not ingredients or not instructions:
        raise ValueError("Zutaten oder Zubereitung fehlen.")
    if check_commands:
        recipe_settings(recipe)  # Only fully supported, already prepared commands.


def prepare(source, output, allowed_ids=None, report_progress=None):
    source, output = source.resolve(), output.resolve()
    if source == output or source in output.parents or output in source.parents:
        raise ValueError("Quelle und Ausgabe müssen getrennte Ordner sein.")
    if output.exists() and any(output.iterdir()):
        raise ValueError("Ausgabeordner ist nicht leer. Für jeden Lauf einen neuen Ordner verwenden.")
    ready, review = output / "ready", output / "review"
    ready.mkdir(parents=True, exist_ok=True)
    review.mkdir(parents=True, exist_ok=True)
    paths = sorted(path for path in source.iterdir() if path.suffix.lower() in {".yaml", ".yml"}
                   and (allowed_ids is None or path.stem in allowed_ids))
    report = {"policy_version": POLICY_VERSION, "source_count": len(paths), "accepted": [], "rejected": [], "adjustments": []}
    emit_progress(report_progress, 'Rezept-Vorpruefung', 0, len(paths), unit='Rezepte')
    counts = {}
    for path in paths:
        counts[path.stem.casefold()] = counts.get(path.stem.casefold(), 0) + 1
    for number, path in enumerate(paths, 1):
        identifier = path.stem
        picture = source / (identifier + ".jpg")
        try:
            if not path.is_file() or path.is_symlink() or not re.fullmatch(r"[A-Za-z0-9][A-Za-z0-9_-]*", identifier):
                raise ValueError("Ungültige Rezeptdatei oder symbolischer Link.")
            if counts[identifier.casefold()] != 1:
                raise ValueError("Doppelter Rezept-Dateiname (.yaml/.yml).")
            recipe = json.loads(path.read_text(encoding="utf-8-sig"))
            validate_recipe(recipe, check_commands=False)
            prepared, changes = prepare_recipe(recipe)
            validate_recipe(prepared)
            if not picture.is_file() or picture.is_symlink():
                raise ValueError("Gleichnamiges JPG-Bild fehlt oder ist ein symbolischer Link.")
            from PIL import Image
            with Image.open(picture) as image:
                if image.format != "JPEG":
                    raise ValueError("Rezeptbild ist kein JPEG.")
                image.verify()
            if changes:
                (ready / (identifier + '.yaml')).write_text(json.dumps(prepared, ensure_ascii=False, indent=2), encoding='utf-8')
                report['adjustments'].append(dict(id=identifier, changes=changes))
            else:
                shutil.copy2(path, ready / (identifier + '.yaml'))
            shutil.copy2(picture, ready / picture.name)
            report["accepted"].append(identifier)
        except (ValueError, KeyError, TypeError, OSError) as error:
            # Keep recoverable input copies; never move/delete/edit the originals.
            if path.is_file() and not path.is_symlink():
                shutil.copy2(path, review / path.name)
            if picture.is_file() and not picture.is_symlink():
                shutil.copy2(picture, review / picture.name)
            report["rejected"].append({"id": identifier, "reason": str(error)})
        emit_progress(report_progress, 'Rezept-Vorpruefung', number, len(paths), unit='Rezepte',
                      detail=f'{len(report["rejected"])} zurueckgestellt; {identifier}')
    report_path = output / "prepare-report.json"
    temporary = report_path.with_suffix(".json.part")
    temporary.write_text(json.dumps(report, ensure_ascii=False, indent=2), encoding="utf-8")
    temporary.replace(report_path)
    return report


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--source", type=Path, required=True)
    parser.add_argument("--output", type=Path, required=True)
    args = parser.parse_args()
    try:
        with ConsoleProgress('Vorprüfung startet; lokale Dateien werden gelesen …') as status:
            report = prepare(args.source, args.output, report_progress=status)
    except (ValueError, OSError) as error:
        print(f"Vorprüfung fehlgeschlagen: {error}")
        return 1
    for item in report["rejected"]:
        print(f"Zur Prüfung zurückgestellt: {item['id']}: {item['reason']}")
    print(f"Vorprüfung: {len(report['accepted'])} geeignet, {len(report['rejected'])} zurückgestellt.")
    print("Keine automatischen Zeit- oder Stufenänderungen. Originale unverändert.")
    print(f"Bericht: {(args.output / 'prepare-report.json').resolve()}")
    return 0 if report["accepted"] else 1


if __name__ == "__main__":
    raise SystemExit(main())
