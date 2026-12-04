"""Compare every explicit recipe command with its generated TM5 database.

Conservative check: unsupported/ranged commands stop publication. This checks
settings, not ingredient assignment, food safety, or the validity of a recipe.
Input recipes are local JSON-formatted .yaml recipe definitions.
"""

import argparse
from contextlib import closing
import json
import re
import sqlite3
from collections import Counter
from pathlib import Path


DURATION = re.compile(r"(?i)^(?:([0-9]+)\s*Std\.?\s*)?(?:([0-9]+)\s*Min\.?\s*)?(?:([0-9]+)\s*(?:Sek|Sec)\.?\s*)?$")


def command_settings(text):
    seconds = temperature = speed = program = None
    reverse = False
    for raw in text.split("/"):
        part = raw.strip()
        duration = DURATION.fullmatch(part)
        temp = re.fullmatch(r"([0-9]+)\s*°\s*C", part, re.I)
        motor = re.fullmatch(r"(?:stufe|stuffe)\s+([0-9]+(?:[.,][0-9]+)?|\ue002)", part, re.I)
        if part and duration:
            hours, minutes, secs = (int(value or 0) for value in duration.groups())
            seconds = hours * 3600 + minutes * 60 + secs
        elif temp:
            # TM5 T0 is the explicit heater-off state (value 0, text "none").
            # The DB side already canonicalizes it to None; do the same for
            # source commands, without normalizing duration/speed zero values.
            temperature = int(temp[1]) or None
        elif part.lower() == "varoma":
            temperature = 121
        elif motor:
            speed = 0.3 if motor[1] == "\ue002" else float(motor[1].replace(",", "."))
        elif part.lower() == "sanftrührstufe":
            speed = 0.3
        elif part.lower() in {"linkslauf", "reverse", "\ue003"}:
            reverse = True
        elif part in {"\ue001", "Teig \ue001"} or part.lower() == "dough":
            program = "dough"
        elif part.lower() == "turbo":
            program = "turbo"
        else:
            raise ValueError(f"Befehl braucht manuelle Prüfung: {part!r}")
    return seconds, temperature, speed, reverse, program


def recipe_settings(recipe):
    return Counter(command_settings(command)
                   for section in recipe["recipeSections"]
                   for step in section["instructions"]
                   for command in re.findall(r"\[([^\]]+)\]", step))


QUERY = """
SELECT r.uid, tr.time, temp.value, speed.value, direction.value, program.program, t.id
FROM guidedTmSettingStep g
JOIN recipeStep rs ON rs.id=g.recipeStep_id
JOIN recipe r ON r.id=rs.recipe_id
JOIN tmControl t ON t.id=g.tmControl_id
JOIN tmControlTemperatureType temp ON temp.id=t.tmControlTemperatureType_id
LEFT JOIN tmControlTimeRange tr ON tr.tmControl_id=t.id AND tr.rangeType_id=1
LEFT JOIN tmControlSpeed ts ON ts.id=t.id
LEFT JOIN tmControlRotationDirectionType direction ON direction.id=ts.tmControlRotationDirectionType_id
LEFT JOIN tmControlSpeedRange sr ON sr.tmControlSpeed_id=ts.id AND sr.rangeType_id=1
LEFT JOIN tmControlSpeedType speed ON speed.id=sr.tmControlSpeedType_id
LEFT JOIN tmControlProgram tp ON tp.id=t.id
LEFT JOIN tmControlProgramType program ON program.id=tp.tmControlProgramType_id
"""


def audit(database, recipes, report=None, *, check_commands=True):
    from console_progress import emit_progress
    expected, issues, source_ids = {}, [], set()
    paths = [path for path in sorted(recipes.iterdir()) if path.suffix.lower() in {'.yaml', '.yml'}]
    emit_progress(report, 'Geraetebefehle lesen', 0, len(paths), unit='Rezepte')
    for number, path in enumerate(paths, 1):
        source_ids.add(path.stem)
        if not check_commands:
            emit_progress(report, 'Geraetebefehle lesen', number, len(paths), unit='Rezepte')
            continue
        try:
            expected[path.stem] = recipe_settings(json.loads(path.read_text(encoding="utf-8-sig")))
        except (ValueError, KeyError, TypeError) as error:
            issues.append(f"{path.stem}: {error}")
        emit_progress(report, 'Geraetebefehle lesen', number, len(paths), unit='Rezepte')
    with closing(sqlite3.connect(database.resolve().as_uri() + "?mode=ro", uri=True)) as connection:
        emit_progress(report, 'SQLite-Integritaet pruefen')
        if connection.execute("PRAGMA integrity_check").fetchall() != [("ok",)]:
            issues.append("SQLite-Integritätsprüfung fehlgeschlagen")
        emit_progress(report, 'Fremdschluessel pruefen')
        if connection.execute("PRAGMA foreign_key_check").fetchall():
            issues.append("Ungültige Datenbankreferenzen")
        uids = {row[0] for row in connection.execute("SELECT uid FROM recipe")}
        if uids != source_ids:
            issues.append("Rezeptliste der Datenbank stimmt nicht mit den geprüften Quellen überein")
        if not check_commands:
            return expected, issues
        actual = {uid: Counter() for uid in uids}
        emit_progress(report, 'Datenbankbefehle lesen', 0, unit='Befehle')
        for number, (uid, seconds, temperature, speed, direction, program, control_id) in enumerate(connection.execute(QUERY), 1):
            if program == 'turbo':
                # Turbo has no tmControlTimeRange: its pulse duration (ms) and
                # count are stored separately. Never silently ignore either.
                pulse = connection.execute('''
                    SELECT kind.value, turbo.impulseCount
                    FROM tmControlProgramTurbo turbo
                    JOIN tmControlTurboType kind ON kind.id=turbo.tmControlTurboType_id
                    WHERE turbo.tmControl_id=?
                ''', (control_id,)).fetchone()
                if pulse is None or str(pulse[0]) not in {'500', '1000', '2000'} or pulse[1] != 1 or seconds is not None:
                    issues.append(f'{uid}: Turboimpuls fehlt oder braucht manuelle Prüfung')
                else:
                    seconds = int(pulse[0]) / 1000
            actual[uid][(seconds, temperature or None, speed, direction == "counterclockwise", program)] += 1
            emit_progress(report, 'Datenbankbefehle lesen', number, unit='Befehle')
        emit_progress(report, 'Geraetewerte vergleichen', 0, len(expected), unit='Rezepte')
        for number, (uid, commands) in enumerate(expected.items(), 1):
            if commands != actual.get(uid):
                issues.append(f"{uid}: Geräteeinstellungen weichen ab; fehlt={dict(commands - actual.get(uid, Counter()))}, "
                              f"zusätzlich={dict(actual.get(uid, Counter()) - commands)}")
            emit_progress(report, 'Geraetewerte vergleichen', number, len(expected), unit='Rezepte')
    if check_commands and not expected:
        issues.append("Keine prüfbaren Rezeptquellen gefunden")
    return expected, issues


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("book", type=Path)
    args = parser.parse_args()
    expected, issues = audit(args.book / "export/ext.sdb", args.book / "recipe")
    for issue in issues:
        print(issue)
    if issues:
        print("Nicht veröffentlichen: Einstellungen zuerst prüfen.")
        return 1
    print(f"Einstellungen geprüft: {len(expected)} Rezepte, {sum(sum(c.values()) for c in expected.values())} Befehle; Datenbank konsistent.")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
