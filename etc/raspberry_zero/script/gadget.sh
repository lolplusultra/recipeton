#!/bin/sh
# Publish the last selected TM5 cookbook before the Java service has started.

set -eu

state_file=${RECIPETON_GADGET_STATE_FILE:-/home/recipeton/recipeton/tmdata/.published-image}
data_root=${RECIPETON_GADGET_DATA_ROOT:-/home/recipeton/recipeton/tmdata}
helper=/opt/recipeton/tools/tm5_usb.py

stop_gadget() {
    /usr/bin/python3 "$helper" disconnect
}

case "${1:-start}" in
    stop)
        stop_gadget
        exit 0
        ;;
    start) ;;
    *)
        printf 'Usage: %s [start|stop]\n' "$0" >&2
        exit 2
        ;;
esac

if [ ! -r "$state_file" ]; then
    printf 'No published-image state at %s; leaving the gadget disabled.\n' "$state_file"
    exit 0
fi

IFS= read -r image_path <"$state_file"
if [ -z "$image_path" ]; then
    stop_gadget
    printf 'No cookbook selected; leaving the gadget disabled.\n'
    exit 0
fi
resolved_root=$(readlink -f -- "$data_root")
resolved_image=$(readlink -f -- "$image_path")

case "$resolved_image" in
    "$resolved_root"/*) ;;
    *)
        printf 'Refusing image outside %s: %s\n' "$resolved_root" "$resolved_image" >&2
        exit 1
        ;;
esac

if [ ! -f "$resolved_image" ]; then
    printf 'Published image does not exist: %s\n' "$resolved_image" >&2
    exit 1
fi

/usr/bin/python3 "$helper" publish "$resolved_image"

printf 'Published TM5 image: %s\n' "$resolved_image"
