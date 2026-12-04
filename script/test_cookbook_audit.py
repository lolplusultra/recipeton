from contextlib import closing
import json
from pathlib import Path
import sqlite3
import tempfile
import unittest

from cookbook_audit import audit, command_settings, recipe_settings


class CookbookAuditTest(unittest.TestCase):
    def test_combined_duration_and_reverse_are_not_lost(self):
        self.assertEqual(command_settings("3 Min. 30 Sek./120°C/\ue003/Stufe 0,5"),
                         (210, 120, 0.5, True, None))

    def test_dough_and_spoon_are_distinct(self):
        self.assertEqual(command_settings("2 Min./Teig \ue001"), (120, None, None, False, "dough"))
        self.assertEqual(command_settings("5 Min./Varoma/Stufe \ue002"), (300, 121, 0.3, False, None))

    def test_english_seconds_and_turbo_from_german_catalog_are_supported(self):
        self.assertEqual(command_settings("30 sec/Turbo"), (30, None, None, False, "turbo"))

    def test_time_ranges_or_unknown_settings_require_review(self):
        for text in ("12-14 Min./100°C/Stufe 1", "10 Sek./Stufe 4-5", "0,5 Sek./Stufe 5", "3 Min./unbekannt"):
            with self.assertRaises(ValueError):
                command_settings(text)

    def test_repeated_commands_are_counted_not_deduplicated(self):
        commands = recipe_settings({"recipeSections": [{"instructions": ["[2 Sek./Stufe 7] dann [2 Sek./Stufe 7]"]}]})
        self.assertEqual(sum(commands.values()), 2)

    def test_explicit_zero_temperature_is_heater_off_not_a_different_setting(self):
        self.assertEqual(command_settings('10 Sek./0°C/Stufe 2'),
                         command_settings('10 Sek./Stufe 2'))
        self.assertEqual(command_settings('0 Sek./0 °C/Stufe 0'),
                         (0, None, 0.0, False, None))
        for temperature in (37, 100, 120):
            self.assertEqual(command_settings(f'10 Sek./{temperature}°C/Stufe 2')[1], temperature)


class CookbookTemperatureAuditTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.recipes = self.root / 'recipe'
        self.recipes.mkdir()
        self.database = self.root / 'ext.sdb'
        with closing(sqlite3.connect(self.database)) as db, db:
            db.executescript('''
                CREATE TABLE recipe (id INTEGER PRIMARY KEY, uid TEXT);
                CREATE TABLE recipeStep (id INTEGER PRIMARY KEY, recipe_id INTEGER);
                CREATE TABLE guidedTmSettingStep (recipeStep_id INTEGER, tmControl_id INTEGER);
                CREATE TABLE tmControl (id INTEGER PRIMARY KEY, tmControlTemperatureType_id INTEGER);
                CREATE TABLE tmControlTemperatureType (id INTEGER PRIMARY KEY, value INTEGER);
                CREATE TABLE tmControlTimeRange (tmControl_id INTEGER, rangeType_id INTEGER, time INTEGER);
                CREATE TABLE tmControlSpeed (id INTEGER PRIMARY KEY, tmControlRotationDirectionType_id INTEGER);
                CREATE TABLE tmControlRotationDirectionType (id INTEGER PRIMARY KEY, value TEXT);
                CREATE TABLE tmControlSpeedRange (tmControlSpeed_id INTEGER, rangeType_id INTEGER, tmControlSpeedType_id INTEGER);
                CREATE TABLE tmControlSpeedType (id INTEGER PRIMARY KEY, value REAL);
                CREATE TABLE tmControlProgram (id INTEGER PRIMARY KEY, tmControlProgramType_id INTEGER);
                CREATE TABLE tmControlProgramType (id INTEGER PRIMARY KEY, program TEXT);
                INSERT INTO recipe VALUES (1, 'r123');
                INSERT INTO recipeStep VALUES (1, 1);
                INSERT INTO guidedTmSettingStep VALUES (1, 1);
                INSERT INTO tmControl VALUES (1, 0);
                INSERT INTO tmControlTemperatureType VALUES (0, 0);
                INSERT INTO tmControlTimeRange VALUES (1, 1, 10);
                INSERT INTO tmControlSpeed VALUES (1, 1);
                INSERT INTO tmControlRotationDirectionType VALUES (1, 'clockwise');
                INSERT INTO tmControlSpeedRange VALUES (1, 1, 1);
                INSERT INTO tmControlSpeedType VALUES (1, 2);
            ''')

    def source(self, setting):
        (self.recipes / 'r123.yaml').write_text(json.dumps(dict(recipeSections=[dict(
            instructions=['Test [' + setting + ']'])])), encoding='utf-8')

    def temperature(self, value):
        with closing(sqlite3.connect(self.database)) as db, db:
            db.execute('UPDATE tmControlTemperatureType SET value=?', (value,))

    def test_both_explicit_zero_and_omitted_temperature_pass_for_real_db_off_value(self):
        for command in ('10 Sek./0°C/Stufe 2', '10 Sek./Stufe 2'):
            self.source(command)
            self.assertEqual(audit(self.database, self.recipes)[1], [])

    def test_heating_mismatch_still_fails_in_both_directions(self):
        for expected, actual in ((37, 0), (0, 37), (100, 120)):
            self.source(f'10 Sek./{expected}°C/Stufe 2')
            self.temperature(actual)
            self.assertTrue(any('Geräteeinstellungen weichen ab' in issue
                                for issue in audit(self.database, self.recipes)[1]))

    def test_real_nonzero_temperature_is_still_compared_exactly(self):
        self.source('10 Sek./37°C/Stufe 2')
        self.temperature(37)
        self.assertEqual(audit(self.database, self.recipes)[1], [])

    def turbo(self, duration='1000', count=1):
        with closing(sqlite3.connect(self.database)) as db, db:
            db.executescript('''
                CREATE TABLE tmControlTurboType (id INTEGER PRIMARY KEY, value TEXT);
                CREATE TABLE tmControlProgramTurbo (tmControl_id INTEGER, tmControlTurboType_id INTEGER, impulseCount INTEGER);
                INSERT INTO tmControlProgramType VALUES (1, 'turbo');
                INSERT INTO tmControlProgram VALUES (1, 1);
                DELETE FROM tmControlTimeRange;
                DELETE FROM tmControlSpeed;
            ''')
            db.execute('INSERT INTO tmControlTurboType VALUES (1, ?)', (duration,))
            db.execute('INSERT INTO tmControlProgramTurbo VALUES (1, 1, ?)', (count,))

    def test_turbo_uses_its_dedicated_pulse_duration_not_regular_time_range(self):
        self.source('1 Sek./Turbo')
        self.turbo()
        self.assertEqual(audit(self.database, self.recipes)[1], [])

    def test_turbo_duration_mismatch_still_fails(self):
        self.source('1 Sek./Turbo')
        self.turbo('2000')
        self.assertTrue(any('Geräteeinstellungen weichen ab' in issue
                            for issue in audit(self.database, self.recipes)[1]))

    def test_extra_turbo_pulses_cannot_be_ignored(self):
        self.source('1 Sek./Turbo')
        self.turbo(count=2)
        self.assertTrue(any('Turboimpuls' in issue for issue in audit(self.database, self.recipes)[1]))

    def test_missing_turbo_pulse_is_rejected(self):
        self.source('1 Sek./Turbo')
        self.turbo()
        with closing(sqlite3.connect(self.database)) as db, db:
            db.execute('DELETE FROM tmControlProgramTurbo')
        self.assertTrue(audit(self.database, self.recipes)[1])


if __name__ == "__main__":
    unittest.main()
