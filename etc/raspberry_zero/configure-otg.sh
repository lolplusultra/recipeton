#!/bin/sh

# Enable the Pi Zero's USB controller in peripheral mode for Receipton.
# The edit is idempotent and preserves the original Raspberry Pi boot config.

set -eu

config=/boot/firmware/config.txt
backup=/boot/firmware/config.txt.pre-recipeton
setting='dtoverlay=dwc2,dr_mode=peripheral'

if [ "$(id -u)" -ne 0 ]; then
  printf 'Run this script as root.\n' >&2
  exit 1
fi

if [ ! -f "$config" ]; then
  printf 'Boot configuration not found at %s\n' "$config" >&2
  exit 1
fi

model="$(tr -d '\000' </proc/device-tree/model 2>/dev/null || true)"
case "$model" in
  *'Raspberry Pi Zero'*) ;;
  *)
    printf 'Refusing to configure an unexpected board: %s\n' "$model" >&2
    exit 1
    ;;
esac

if [ ! -e "$backup" ]; then
  cp -p "$config" "$backup"
  printf 'Saved original boot configuration to %s\n' "$backup"
fi

if grep -Fqx "$setting" "$config"; then
  printf 'USB peripheral overlay is already configured.\n'
else
  {
    printf '\n'
    printf '# Receipton: expose the Pi Zero USB port as a device.\n'
    printf '%s\n' "$setting"
  } >>"$config"
  printf 'Enabled USB peripheral mode in %s\n' "$config"
fi

printf 'Reboot required.\n'
