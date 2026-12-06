#!/bin/sh
# Fresh installation only. No keys/media download and no USB publication.
set -eu
[ "$(id -u)" = 0 ] || { echo 'Run with sudo.' >&2; exit 2; }
repo=$(CDPATH= cd -- "$(dirname -- "$0")/.." && pwd)
case "$(tr -d '\000' </proc/device-tree/model)" in *'Raspberry Pi Zero'*) ;; *) echo 'Only Pi Zero-family setup is covered.' >&2; exit 2 ;; esac
[ ! -e /opt/recipeton/recipeton.jar ] || { echo 'Already installed; back up and review a manual upgrade instead.' >&2; exit 2; }
id recipeton >/dev/null 2>&1 || { echo 'Create the recipeton user with home /home/recipeton first.' >&2; exit 2; }
for tool in java python3 mksquashfs curl; do command -v "$tool" >/dev/null || { echo "Missing prerequisite: $tool" >&2; exit 2; }; done
java -version 2>&1 | grep -q 'version "17\.' || { echo 'Java 17 is required.' >&2; exit 2; }
python3 -c 'import sys; assert sys.version_info >= (3,10)'
web="$repo/recipeton-cookbook-service/target/recipeton-cookbook-service-0.4.0-SNAPSHOT-exec.jar"
converter="$repo/recipeton-tmdata-service/target/recipeton-tmdata-service-0.4.0-SNAPSHOT-exec.jar"
builder="$repo/recipeton-cookstick-image/target/recipeton-cookstick-image-0.4.0-SNAPSHOT.jar"
for file in "$web" "$converter" "$builder"; do [ -s "$file" ] || { echo "Build artifact missing: $file" >&2; exit 2; }; done
[ -s /etc/recipeton/recipeton.env ] || { echo 'Create /etc/recipeton/recipeton.env with a unique RECIPETON_PASSWORD first (see README).' >&2; exit 2; }
install -d -m 755 /opt/recipeton /opt/recipeton/tools /opt/recipeton/bin
install -o recipeton -g recipeton -d -m 700 /home/recipeton/recipeton /home/recipeton/recipeton/tmdata /home/recipeton/recipeton/tmdata/shared /home/recipeton/recipeton/selection-jobs
install -m 644 "$web" /opt/recipeton/recipeton.jar
install -m 644 "$converter" /opt/recipeton/tools/recipeton-tmdata-service.jar
install -m 644 "$builder" /opt/recipeton/tools/recipeton-cookstick-image.jar
for file in build_selection.py export_recipe_summary.py conversion_cache.py prewarm_selection.py preconvert_background.py benchmark_cached_selection.py console_progress.py cookbook_audit.py prepare_cookbook.py command_policy.py tm5_usb.py; do install -m 644 "$repo/script/$file" "/opt/recipeton/tools/$file"; done
install -m 755 "$repo/script/build_cookstick_images.sh" /opt/recipeton/tools/build_cookstick_images.sh
install -m 755 "$repo/etc/raspberry_zero/script/gadget.sh" /opt/recipeton/bin/gadget.sh
install -m 644 "$repo/etc/raspberry_zero/systemd/recipeton.service" /etc/systemd/system/recipeton.service
install -m 644 "$repo/etc/raspberry_zero/systemd/recipeton-gadget.service" /etc/systemd/system/recipeton-gadget.service
install -m 644 "$repo/etc/raspberry_zero/systemd/recipeton-preconvert.service" /etc/systemd/system/recipeton-preconvert.service
install -m 644 "$repo/etc/raspberry_zero/systemd/recipeton-preconvert.timer" /etc/systemd/system/recipeton-preconvert.timer
visudo -cf "$repo/etc/raspberry_zero/recipeton-usb.sudoers"
install -m 440 "$repo/etc/raspberry_zero/recipeton-usb.sudoers" /etc/sudoers.d/recipeton-usb
sh "$repo/etc/raspberry_zero/configure-otg.sh"
systemctl daemon-reload
systemctl enable recipeton.service recipeton-gadget.service
echo 'Installed, but not started. Reboot with the puck disconnected, then use an SSH tunnel. No USB cookbook has been published.'
