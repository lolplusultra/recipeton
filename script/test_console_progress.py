import io
import os
import unittest
from unittest.mock import patch

from console_progress import ConsoleProgress, emit_progress


class ConsoleProgressTest(unittest.TestCase):
    def test_terminal_uses_one_ascii_line_and_stops_cleanly(self):
        output = io.StringIO()
        with ConsoleProgress('Pruefung startet', stream=output, interactive=True) as report:
            report.overall(6500, 14784)
            report.progress('Cache pruefen', 100, 200, unit='Rezepte')
            report.progress('Cache pruefen', 200, 200, unit='Rezepte')
        self.assertFalse(report.thread.is_alive())
        text = output.getvalue()
        self.assertIn('Pruefung startet', text)
        self.assertIn('\r', text)
        self.assertIn('[##########----------]', text)
        self.assertIn('100/200 Rezepte 50%', text)
        self.assertIn('200/200 Rezepte 100%', text)
        self.assertIn('6500/14784 OK', text)
        self.assertNotIn('arbeitet weiter', text)

    def test_plain_log_is_sparse_and_contains_no_carriage_returns_or_fake_heartbeat(self):
        output = io.StringIO()
        with ConsoleProgress('Start', stream=output, interactive=False) as report:
            for count in range(1001):
                report.progress('Dateien pruefen', count, 1000)
        text = output.getvalue()
        self.assertNotIn('\r', text)
        self.assertNotIn('arbeitet weiter', text)
        self.assertLessEqual(len(text.splitlines()), 7)
        self.assertIn('1000/1000 Dateien 100%', text)

    def test_unknown_work_is_indeterminate_and_never_claims_a_percentage(self):
        output = io.StringIO()
        with ConsoleProgress('Start', interval=0.01, stream=output, interactive=True) as report:
            report.progress('SQLite-Integritaet pruefen')
            report.stopped.wait(0.04)
        text = output.getvalue()
        self.assertIn('>', text)
        self.assertNotIn('%', text)
        self.assertNotIn('100/', text)

    def test_bar_does_not_round_incomplete_work_up_to_100_percent(self):
        output = io.StringIO()
        with ConsoleProgress('Start', stream=output, interactive=True) as report:
            report.progress('Pruefen', 999, 1000)
        self.assertIn('99%', output.getvalue())
        self.assertNotIn('100%', output.getvalue())
        output = io.StringIO()
        with ConsoleProgress('Start', stream=output, interactive=True) as report:
            report.progress('Pruefen', 58, 100)
        self.assertIn('58%', output.getvalue())

    def test_terminal_width_and_confirmed_count_do_not_advance_with_phase_counts(self):
        output = io.StringIO()
        with patch('console_progress.shutil.get_terminal_size', return_value=os.terminal_size((80, 24))):
            with ConsoleProgress('Start', stream=output, interactive=True) as report:
                report.overall(6500, 14784)
                report.progress('Cache speichern: Quellen', 6750, 6750, unit='Rezepte')
                self.assertEqual(report.confirmed, (6500, 14784))
        self.assertTrue(all(len(line) <= 79 for line in output.getvalue().replace('\r', '\n').splitlines()))

    def test_legacy_web_callback_receives_phase_counters(self):
        messages = []
        emit_progress(messages.append, 'Cache-Dateien pruefen', 100, 500)
        self.assertEqual(messages, ['Cache-Dateien pruefen: 100/500'])


if __name__ == '__main__':
    unittest.main()
