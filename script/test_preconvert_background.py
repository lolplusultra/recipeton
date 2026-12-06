import json
from contextlib import contextmanager, closing
from pathlib import Path
import sqlite3
import unittest
from unittest.mock import Mock, patch
import test_conversion_cache as fixtures
from preconvert_background import prepare_background, inventory, remove_worker_directory, YieldToUser
from conversion_cache import read_cache, fingerprint, cache_lock
from build_selection import run_converter


class BackgroundPreconversionTest(unittest.TestCase):
    def setUp(self):
        self.fixture = fixtures.ConversionCacheTest()
        self.fixture.setUp()
        self.addCleanup(self.fixture.doCleanups)
        self.root, self.converter = self.fixture.data, self.fixture.converter
        self.fixture.prepare({'r1': 'Suppe'})
        self.state = self.root / '.selection.json'
        self.state.write_text(json.dumps(dict(job=dict(running=False))))
        self.before_state = self.state.read_bytes()
        self.book = self.root / 'Library'
        (self.book / 'recipe').mkdir(parents=True)
        self.add('r1', 'Suppe')
        self.add('r2', 'Kuchen')
        self.space = patch('preconvert_background.shutil.disk_usage', return_value=Mock(free=100*1024**3))
        self.space.start()
        self.addCleanup(self.space.stop)

    def add(self, uid, name):
        recipe = dict(name=name, locale='de-DE', devices=['TM5'],
                      recipeSections=[dict(ingredients=['1 TL Salz'], instructions=['Salz bereitstellen.'])])
        (self.book / 'recipe' / (uid+'.yaml')).write_text(json.dumps(recipe), encoding='utf-8')
        (self.book / 'recipe' / (uid+'.jpg')).write_bytes(b'\xff\xd8\xffphoto')
        rows = [dict(uid=p.stem, title=p.stem) for p in (self.book/'recipe').glob('*.yaml')]
        (self.book/'Library.json').write_text(json.dumps(rows))

    def run_worker(self, convert=None):
        return prepare_background(self.root, self.converter, report=Mock(), convert=convert or self.fixture.convert)

    def live(self):
        return read_cache(self.root/'.conversion-cache', fingerprint(self.converter))

    def test_prepares_only_missing_sources_and_keeps_saved_state_and_originals(self):
        source = (self.book/'recipe/r2.yaml').read_bytes()
        result = self.run_worker()
        self.assertEqual(result['status'], 'prepared')
        self.assertEqual(result['prepared'], 1)
        self.assertEqual(set(self.live()[1]), {'r1','r2'})
        self.assertEqual(self.state.read_bytes(), self.before_state)
        self.assertEqual((self.book/'recipe/r2.yaml').read_bytes(), source)
        self.assertEqual(self.run_worker()['status'], 'ready')
        self.assertEqual(len(self.fixture.calls), 2)
        self.assertFalse(list(self.root.rglob('*.iso')))

    def test_never_holds_foreground_cache_lock_while_running_converter(self):
        active = set()
        @contextmanager
        def tracked(path):
            with cache_lock(path):
                active.add(path.resolve())
                try: yield
                finally: active.remove(path.resolve())
        def convert(*args):
            self.assertNotIn((self.root/'.conversion-cache').resolve(), active)
            self.fixture.convert(*args)
        with patch('preconvert_background.cache_lock', tracked):
            self.assertEqual(self.run_worker(convert)['status'], 'prepared')

    def test_foreground_job_stops_background_work_without_cache_change(self):
        baseline = self.live()[0]
        def convert(*args):
            self.fixture.convert(*args)
            self.state.write_text(json.dumps(dict(job=dict(running=True))))
        result = self.run_worker(convert)
        self.assertEqual(result['status'], 'yielded')
        self.assertEqual(self.live()[0], baseline)

    def test_concurrent_foreground_cache_commit_is_never_overwritten(self):
        def convert(*args):
            self.fixture.convert(*args)
            self.fixture.prepare({'r1':'Suppe','r3':'Brot'})
        self.assertEqual(self.run_worker(convert)['status'], 'retry-live-cache-changed')
        self.assertEqual(set(self.live()[1]), {'r1','r3'})

    def test_changed_source_during_conversion_is_not_committed(self):
        baseline = self.live()[0]
        def convert(*args):
            self.fixture.convert(*args)
            self.add('r2','Changed')
        self.assertEqual(self.run_worker(convert)['status'], 'yielded')
        self.assertEqual(self.live()[0], baseline)

    def test_running_job_never_starts_java(self):
        self.state.write_text(json.dumps(dict(job=dict(running=True))))
        convert = Mock()
        self.assertEqual(self.run_worker(convert)['status'], 'yielded')
        convert.assert_not_called()

    def test_unchanged_sources_do_not_rewrite_the_large_receipt(self):
        self.run_worker()
        receipt=self.root.parent/'background-preconversion/sources.json'
        before=receipt.stat().st_mtime_ns
        self.assertEqual(self.run_worker()['status'],'ready')
        self.assertEqual(receipt.stat().st_mtime_ns,before)

    def test_cleanup_refuses_unmarked_or_external_directories(self):
        home=self.root.parent/'background-preconversion'
        home.mkdir()
        outside=self.root.parent/('run-'+'a'*32)
        outside.mkdir()
        (outside/'.background-work-v1').write_text('v1')
        with self.assertRaises(ValueError):
            remove_worker_directory(home,outside)
        unmarked=home/('run-'+'b'*32)
        unmarked.mkdir()
        with self.assertRaises(ValueError):
            remove_worker_directory(home,unmarked)
        self.assertTrue(outside.is_dir())
        self.assertTrue(unmarked.is_dir())

    def test_bad_source_is_reported_without_poisoning_good_recipes(self):
        self.add('r3','Invalid')
        p=self.book/'recipe/r3.yaml'
        r=json.loads(p.read_bytes())
        r['recipeSections'][0]['instructions']=['[18-20 Min./Stufe 2]']
        p.write_text(json.dumps(r))
        result=self.run_worker()
        self.assertEqual(result['status'], 'prepared')
        self.assertIn('r3', result['skipped'])
        self.assertEqual(set(self.live()[1]), {'r1','r2'})

    def test_low_disk_space_never_starts_converter(self):
        with patch('preconvert_background.shutil.disk_usage', return_value=Mock(free=1)):
            convert=Mock()
            self.assertEqual(self.run_worker(convert)['status'],'paused-low-space')
            convert.assert_not_called()

    def test_symlink_source_is_rejected(self):
        managed=self.root/'Auswahl_20261206_180409_be682ebb'
        managed.mkdir()
        (managed/'recipe').mkdir()
        (managed/(managed.name+'.json')).write_text('[{"uid":"injected"}]')
        self.assertNotIn('injected',inventory(self.root))

    def test_cancel_callback_terminates_only_the_owned_java_child(self):
        workspace,name=self.fixture.stage({'r3':'Brot'})
        child=Mock()
        child.poll.return_value=None
        def cancel(): raise YieldToUser('User started cooking update')
        with patch('build_selection.subprocess.Popen', return_value=child):
            with self.assertRaises(YieldToUser):
                run_converter(workspace,name,self.converter,log_path=workspace/'converter.log',cancel=cancel)
        child.terminate.assert_called_once()
        child.wait.assert_called_with(timeout=10)


if __name__ == '__main__':
    unittest.main()
