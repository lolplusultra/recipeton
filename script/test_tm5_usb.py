from pathlib import Path
import stat
import tempfile
import unittest
from unittest.mock import Mock

from tm5_usb import UsbGadget


class UsbGadgetTest(unittest.TestCase):
    def setUp(self):
        temporary = tempfile.TemporaryDirectory()
        self.addCleanup(temporary.cleanup)
        self.root = Path(temporary.name)
        self.data = self.root / 'tmdata'
        self.sys = self.root / 'sys'
        self.old = self.make_image('Old')
        self.new = self.make_image('New')
        self.udc = self.sys / 'class/udc/controller'
        self.lun = self.udc / 'gadget/lun0'
        self.module = self.sys / 'module/g_mass_storage'
        self.create_device(self.old)
        self.writes = []
        self.run = Mock()
        self.pause = Mock()
        parent = self
        class RecordingGadget(UsbGadget):
            fail_new = False
            def write(self, path, value):
                parent.writes.append((path.name, value))
                if self.fail_new and path == parent.lun / 'file' and value == str(parent.new):
                    raise OSError('simulated media-open failure')
                super().write(path, value)
                if path.name == 'forced_eject':
                    (parent.lun / 'file').write_text('')
                if path.name == 'soft_connect':
                    (parent.udc / 'state').write_text('configured' if value == 'connect' else 'not attached')
        self.gadget = RecordingGadget(self.data, self.sys, self.run, self.pause)

    def make_image(self, name):
        path = self.data / name / (name + '.iso')
        path.parent.mkdir(parents=True)
        path.write_bytes(b'immutable test cookbook')
        return path.resolve()

    def create_device(self, image):
        self.module.mkdir(parents=True, exist_ok=True)
        (self.module / 'initstate').write_text('live')
        self.lun.mkdir(parents=True, exist_ok=True)
        for name, value in dict(file=str(image), ro='1', cdrom='1', forced_eject='').items():
            (self.lun / name).write_text(value)
        (self.udc / 'soft_connect').write_text('')
        (self.udc / 'state').write_text('suspended')

    def test_live_switch_never_unloads_or_reloads_module_and_preserves_images(self):
        old_bytes, new_bytes = self.old.read_bytes(), self.new.read_bytes()
        self.gadget.publish(str(self.new))
        self.assertEqual(self.writes, [('soft_connect', 'disconnect'), ('forced_eject', '1'),
                                      ('file', str(self.new)), ('soft_connect', 'connect')])
        self.run.assert_not_called()
        self.assertEqual(self.gadget.status(), dict(loaded=True, image=str(self.new), state='configured'))
        self.assertEqual(self.old.read_bytes(), old_bytes)
        self.assertEqual(self.new.read_bytes(), new_bytes)

    def test_only_path_control_permissions_are_temporarily_changed(self):
        (self.lun / 'file').chmod(0o444)
        before_iso_mode = stat.S_IMODE(self.new.stat().st_mode)
        self.gadget.publish(str(self.new))
        self.assertEqual(stat.S_IMODE((self.lun / 'file').stat().st_mode), 0o444)
        self.assertEqual(stat.S_IMODE(self.new.stat().st_mode), before_iso_mode)
        self.assertEqual((self.lun / 'ro').read_text(), '1')
        (self.lun / 'file').chmod(0o644)  # Windows fixture cleanup.

    def test_disconnect_is_reversible_and_keeps_backing_image_open(self):
        self.gadget.disconnect()
        self.assertEqual(self.gadget.status()['state'], 'not attached')
        self.assertEqual(self.gadget.status()['image'], str(self.old))
        self.assertEqual(self.writes, [('soft_connect', 'disconnect')])
        self.run.assert_not_called()

    def test_failed_new_medium_restores_previous_image_and_reconnects(self):
        self.gadget.fail_new = True
        with self.assertRaisesRegex(RuntimeError, 'vorheriges Medium wieder verbunden'):
            self.gadget.publish(str(self.new))
        self.assertEqual(self.gadget.status()['image'], str(self.old))
        self.assertEqual(self.gadget.status()['state'], 'configured')
        self.run.assert_not_called()

    def test_invalid_path_is_rejected_before_any_disconnect(self):
        outside = self.root / 'outside.iso'
        outside.write_bytes(b'not a cookbook')
        for value in (str(outside), '../relative.iso', str(self.data / 'Missing/Missing.iso')):
            with self.assertRaises(ValueError):
                self.gadget.publish(value)
        self.assertEqual(self.writes, [])
        self.run.assert_not_called()

    def test_half_unloaded_module_fails_closed_without_any_retry(self):
        (self.module / 'initstate').write_text('going')
        with self.assertRaisesRegex(RuntimeError, 'Pi neu starten'):
            self.gadget.publish(str(self.new))
        self.assertEqual(self.writes, [])
        self.run.assert_not_called()

    def test_missing_soft_connect_does_not_fall_back_to_rmmod(self):
        (self.udc / 'soft_connect').unlink()
        with self.assertRaisesRegex(RuntimeError, 'kein Fallback auf rmmod'):
            self.gadget.publish(str(self.new))
        self.assertEqual(self.writes, [])
        self.run.assert_not_called()

    def test_writable_or_non_cdrom_gadget_is_not_touched(self):
        (self.lun / 'ro').write_text('0')
        with self.assertRaisesRegex(RuntimeError, 'schreibgeschützte CD-ROM'):
            self.gadget.disconnect()
        self.assertEqual(self.writes, [])

    def test_legacy_driver_reads_cdrom_from_module_parameters(self):
        (self.lun / 'cdrom').unlink()
        parameters = self.module / 'parameters'
        parameters.mkdir()
        (parameters / 'cdrom').write_text('Y\n')
        self.assertEqual(self.gadget.status()['image'], str(self.old))
        (parameters / 'cdrom').write_text('N\n')
        with self.assertRaisesRegex(RuntimeError, 'schreibgeschützte CD-ROM'):
            self.gadget.disconnect()
        self.assertEqual(self.writes, [])

    def test_cold_start_loads_original_descriptors_and_serial_without_a_shell(self):
        (self.module / 'initstate').unlink()
        self.module.rmdir()
        self.run.side_effect = lambda *args, **kwargs: self.create_device(self.new)
        self.gadget.publish(str(self.new))
        arguments = self.run.call_args.args[0]
        self.assertEqual(arguments[:2], ['/sbin/modprobe', 'g_mass_storage'])
        self.assertIn('iSerialNumber=0 0;exit 0', arguments)
        self.assertIn('cdrom=y', arguments)
        self.assertIn('ro=y', arguments)
        self.assertNotIn('shell', self.run.call_args.kwargs)
        self.assertEqual(self.writes, [])


if __name__ == '__main__':
    unittest.main()
