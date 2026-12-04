"""Switch immutable TM5 images without unloading g_mass_storage.

Root-owned helper. The web service still requires the owner's idle confirmation.
No shell, no image modification, no firmware/kernel changes, no module removal.
"""

import argparse
from contextlib import contextmanager
import json
import os
from pathlib import Path
import re
import stat
import subprocess
import sys
import time

DATA_ROOT = Path('/home/recipeton/recipeton/tmdata')


class UsbGadget:
    def __init__(self, data_root=DATA_ROOT, sys_root=Path('/sys'), run=subprocess.run, pause=time.sleep):
        self.data_root = data_root.resolve()
        self.sys = sys_root
        self.run = run
        self.pause = pause

    def image(self, value):
        path = Path(value)
        if not path.is_absolute() or not path.is_file():
            raise ValueError('Kochbuch-Image fehlt oder ist kein absoluter Dateipfad.')
        path = path.resolve()
        if (path.parent.parent != self.data_root or
                not re.fullmatch(r'[A-Za-z0-9][A-Za-z0-9_-]{0,127}', path.parent.name) or
                path.name != path.parent.name + '.iso' or path.stat().st_size == 0):
            raise ValueError('Image liegt nicht im vorgesehenen Kochbuchordner.')
        return path

    def device(self):
        module = self.sys / 'module/g_mass_storage'
        if not module.exists():
            return None
        state = module / 'initstate'
        if state.exists() and state.read_text().strip() != 'live':
            raise RuntimeError('USB-Modul ist nicht betriebsbereit. Pi neu starten; nicht erneut entladen.')
        udcs = list((self.sys / 'class/udc').glob('*'))
        if len(udcs) != 1:
            raise RuntimeError('Es wird genau ein USB-Gerätecontroller erwartet.')
        udc = udcs[0]
        candidates = list((udc / 'gadget').glob('**/lun0/file'))
        if len(candidates) != 1 or not (udc / 'soft_connect').exists():
            raise RuntimeError('Sichere USB-Umschaltung nicht verfügbar; kein Fallback auf rmmod.')
        lun = candidates[0].parent
        cdrom_path = lun / 'cdrom'
        cdrom = (cdrom_path if cdrom_path.exists() else module / 'parameters/cdrom').read_text().strip()
        if (lun / 'ro').read_text().strip() != '1' or cdrom not in ('1', 'Y', 'y'):
            raise RuntimeError('USB-Laufwerk ist nicht als schreibgeschützte CD-ROM eingerichtet.')
        if not (lun / 'forced_eject').exists():
            raise RuntimeError('USB-Medienwechsel wird von diesem Treiber nicht unterstützt.')
        return udc, lun

    def write(self, path, value):
        # Existing kernel attribute only: never create arbitrary files.
        if not path.exists():
            raise RuntimeError('USB-Steuerdatei fehlt: ' + str(path))
        with path.open('w', encoding='utf-8') as stream:
            stream.write(value + '\n')

    def disconnect(self):
        device = self.device()
        if device:
            self.write(device[0] / 'soft_connect', 'disconnect')
            self.pause(1)

    @contextmanager
    def writable_medium_control(self, lun):
        # The legacy gadget exposes a non-removable LUN's path attribute as
        # 0444. Enable only this kernel control attribute, not the backing ISO
        # and not the LUN's read-only flag; restore permissions afterwards.
        control = lun / 'file'
        mode = stat.S_IMODE(control.stat().st_mode)
        changed = not mode & stat.S_IWUSR
        try:
            if changed:
                control.chmod(mode | stat.S_IWUSR)
            yield
        finally:
            if changed:
                control.chmod(mode)

    def publish(self, value):
        image = self.image(value)  # Validate BEFORE disconnecting anything.
        device = self.device()
        if device is None:
            self.run(['/sbin/modprobe', 'g_mass_storage', 'file=' + str(image),
                      'stall=0', 'idVendor=0x090c', 'idProduct=0x1000',
                      'iManufacturer=General', 'iProduct=USB Flash Disk',
                      'iSerialNumber=0 0;exit 0', 'bcdDevice=0x1100', 'cdrom=y', 'ro=y'],
                     check=True, timeout=20)
            device = self.device()
            if device is None or device[1].joinpath('file').read_text().strip() != str(image):
                raise RuntimeError('Geladenes USB-Image konnte nicht bestätigt werden.')
            return
        udc, lun = device
        previous = (lun / 'file').read_text().strip()
        with self.writable_medium_control(lun):
            self.write(udc / 'soft_connect', 'disconnect')
            self.pause(1)
            try:
                self.write(lun / 'forced_eject', '1')
                self.write(lun / 'file', str(image))
                if (lun / 'file').read_text().strip() != str(image):
                    raise RuntimeError('USB-Treiber bestätigt nicht das neue Image.')
                self.write(udc / 'soft_connect', 'connect')
            except (OSError, RuntimeError) as error:
                try:
                    if previous:
                        self.image(previous)
                        self.write(lun / 'forced_eject', '1')
                        self.write(lun / 'file', previous)
                    self.write(udc / 'soft_connect', 'connect')
                except (OSError, RuntimeError, ValueError) as rollback:
                    raise RuntimeError(f'USB-Umschaltung fehlgeschlagen; Rückkehr ebenfalls fehlgeschlagen: {rollback}') from error
                raise RuntimeError('USB-Umschaltung fehlgeschlagen; vorheriges Medium wieder verbunden.') from error

    def status(self):
        device = self.device()
        if not device:
            return dict(loaded=False, image=None, state=None)
        udc, lun = device
        return dict(loaded=True, image=(lun / 'file').read_text().strip() or None,
                    state=(udc / 'state').read_text().strip())


@contextmanager
def locked():
    import fcntl
    descriptor = os.open('/run/recipeton-tm5-usb.lock', os.O_CREAT | os.O_RDWR | os.O_NOFOLLOW, 0o600)
    try:
        fcntl.flock(descriptor, fcntl.LOCK_EX)
        yield
    finally:
        os.close(descriptor)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument('command', choices=('publish', 'disconnect', 'status'))
    parser.add_argument('image', nargs='?')
    args = parser.parse_args()
    if args.command == 'publish' and not args.image:
        parser.error('publish benötigt einen Image-Pfad')
    if args.command != 'status' and os.geteuid() != 0:
        parser.error('USB-Umschaltung benötigt root; sudo verwenden')
    gadget = UsbGadget()
    if args.command == 'status':
        print(json.dumps(gadget.status()))
        return
    with locked():
        if args.command == 'publish':
            gadget.publish(args.image)
        else:
            gadget.disconnect()
        print(json.dumps(gadget.status()))


if __name__ == '__main__':
    try:
        main()
    except (OSError, ValueError, RuntimeError, subprocess.SubprocessError) as error:
        print(str(error), file=sys.stderr)
        raise SystemExit(1)
