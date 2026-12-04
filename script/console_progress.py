"""Honest phase counters: one ASCII progress line in terminals, sparse logs otherwise."""

from datetime import datetime
import os
import shutil
import sys
import threading
import time


def emit_progress(report, phase, current=None, total=None, *, unit='Dateien', detail=''):
    """Structured console events, compatible with existing web status callbacks."""
    if report is None:
        return
    if callable(getattr(report, 'progress', None)):
        report.progress(phase, current, total, unit=unit, detail=detail)
    elif current is None or current in (0, total) or current % 100 == 0:
        counter = f': {current}/{total}' if total is not None else (f': {current}' if current is not None else '')
        report(phase + counter + (f' ({detail})' if detail else ''))


class ConsoleProgress:
    def __init__(self, message, interval=0.2, *, stream=None, interactive=None):
        self.stream = stream if stream is not None else sys.stdout
        mode = os.environ.get('RECIPETON_PROGRESS', 'auto')
        self.interactive = (mode == 'terminal' or (mode != 'plain' and self.stream.isatty())) if interactive is None else interactive
        self.message = message
        self.interval = interval
        self.started = time.monotonic()
        self.stopped = threading.Event()
        self.guard = threading.Lock()
        self.current = self.total = None
        self.unit = self.detail = ''
        self.confirmed = None
        self.width = 0
        self.last_render = 0
        self.logged_bucket = None
        self.tick = 0
        self.active = False
        self.last_logged_line = None

    def _write(self, text):
        self.stream.write(text)
        self.stream.flush()

    def _finish_line(self):
        if self.width:
            self._write('\n')
            self.width = 0
        elif self.active and not self.interactive:
            line = self._line()
            if line != self.last_logged_line:
                self._write(f'[{datetime.now():%H:%M:%S}] {line}\n')
                self.last_logged_line = line

    def __call__(self, message):
        with self.guard:
            self._finish_line()
            self.message = message
            self.started = time.monotonic()
            self.current = self.total = None
            self.active = False
            self.logged_bucket = None
            self._write(f'[{datetime.now():%H:%M:%S}] {message}\n')

    def overall(self, confirmed, total):
        """Advance ONLY after a verified checkpoint, never when Java merely exits."""
        with self.guard:
            self.confirmed = (confirmed, total)

    def progress(self, phase, current=None, total=None, *, unit='Dateien', detail=''):
        if current is not None and (current < 0 or (total is not None and current > total)):
            raise ValueError('Ungültiger Fortschrittszähler')
        with self.guard:
            changed = (phase != self.message or total != self.total or
                       (current is not None and self.current is not None and current < self.current))
            if changed:
                self._finish_line()
                self.started = time.monotonic()
                self.logged_bucket = None
            self.message, self.current, self.total, self.unit, self.detail = phase, current, total, unit, detail
            self.active = True
            self._render(force=changed or (total is not None and current == total))

    def _line(self):
        elapsed = int(time.monotonic() - self.started)
        duration = f'{elapsed // 60:02d}:{elapsed % 60:02d}'
        prefix = f'{self.confirmed[0]}/{self.confirmed[1]} OK | ' if self.confirmed else ''
        width = max(20, shutil.get_terminal_size((120, 24)).columns - 1)
        if self.total is not None and self.current is not None:
            ratio = self.current / self.total if self.total else 1
            percent = self.current * 100 // self.total if self.total else 100
            counter = f'{self.current}/{self.total} {self.unit} {percent}%'
        else:
            ratio = None
            counter = f'{self.current} {self.unit}' if self.current is not None else 'laeuft'
        bar_width = max(6, min(20, width - len(prefix + counter + duration) - 27))
        title_width = max(8, width - len(prefix + counter + duration) - bar_width - 9)
        title = self.message[:min(32, title_width)]
        if ratio is not None:
            complete = self.current * bar_width // self.total if self.total else bar_width
            bar = '#' * complete + '-' * (bar_width - complete)
        else:
            # Unknown amount of work: animated marker, never an invented %.
            position = self.tick % (2 * bar_width - 2) if self.interactive else 0
            position = min(position, 2 * bar_width - 2 - position)
            bar = '-' * position + '>' + '-' * (bar_width - position - 1)
        return f'{prefix}{title} [{bar}] {counter} | {duration}'[:width]

    def _render(self, force=False):
        now = time.monotonic()
        if self.interactive:
            if not force and now - self.last_render < self.interval:
                return
            line = self._line()
            self._write('\r' + line + ' ' * max(0, self.width - len(line)))
            self.width = len(line)
            self.last_render = now
        else:
            # Redirected logs retain phase transitions and 25% milestones, not
            # carriage returns or hundreds of identical liveness messages.
            bucket = min(4, int(4 * self.current / self.total)) if self.total and self.current is not None else 0
            if bucket != self.logged_bucket:
                self.last_logged_line = self._line()
                self._write(f'[{datetime.now():%H:%M:%S}] {self.last_logged_line}\n')
                self.logged_bucket = bucket

    def _heartbeat(self):
        while not self.stopped.wait(self.interval):
            with self.guard:
                self.tick += 1
                if self.interactive and self.active:
                    self._render()

    def __enter__(self):
        self(self.message)
        self.thread = threading.Thread(target=self._heartbeat, daemon=True)
        self.thread.start()
        return self

    def __exit__(self, *error):
        self.stopped.set()
        self.thread.join(timeout=1)
        with self.guard:
            if self.interactive and self.active:
                self._render(force=True)
            self._finish_line()
