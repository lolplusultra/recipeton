#!/bin/sh
# Build TM5 Cook-Stick images without the obsolete cryptoloop kernel module.
set -eu

SCRIPT_DIR=$(CDPATH= cd -- "$(dirname -- "$0")" && pwd)
DATA_ROOT=${RECIPETON_TMDATA_ROOT:-"$HOME/recipeton/tmdata"}
KEY_FILE=${RECIPETON_TM5_KEY_FILE:-"$DATA_ROOT/shared/key.hex"}
BASE_IMAGE=${RECIPETON_TM5_BASE_IMAGE:-"$DATA_ROOT/shared/empty.iso"}
IMAGE_BUILDER_JAR=${RECIPETON_IMAGE_BUILDER_JAR:-/opt/recipeton/tools/recipeton-cookstick-image.jar}

fail() {
    echo "ERROR: $*" >&2
    exit 1
}

for command_name in java mksquashfs sha256sum; do
    command -v "$command_name" >/dev/null 2>&1 || fail "Required command not found: $command_name"
done

[ -f "$KEY_FILE" ] || fail "TM5 key file not found: $KEY_FILE"

[ -s "$BASE_IMAGE" ] || fail "Supply a lawfully obtained, compatible base image locally: $BASE_IMAGE"
[ -s "$BASE_IMAGE.sha256" ] || fail "Create a SHA256 checksum sidecar for your independently verified base image."
expected_base_hash=$(awk 'NR == 1 {print $1}' "$BASE_IMAGE.sha256")
actual_base_hash=$(sha256sum "$BASE_IMAGE" | awk '{print $1}')
[ "$actual_base_hash" = "$expected_base_hash" ] || fail "Base image checksum mismatch"
[ -s "$IMAGE_BUILDER_JAR" ] || fail "Image builder missing: $IMAGE_BUILDER_JAR"

requested_book=${1:-}
built_count=0
for book_dir in "$DATA_ROOT"/*; do
    [ -d "$book_dir" ] || continue
    book_name=${book_dir##*/}
    [ "$book_name" != shared ] || continue
    if [ -n "$requested_book" ] && [ "$book_name" != "$requested_book" ]; then
        continue
    fi
    [ -f "$book_dir/export/ext.sdb" ] || continue

    squashfs_path="$book_dir/.recipes.squashfs.$$"
    output_part="$book_dir/$book_name.iso.part.$$"
    trap 'rm -f "$squashfs_path" "$output_part"' EXIT HUP INT TERM

    echo "Building cookbook image: $book_name"
    # The TM5 may read this filesystem under a separate service account.
    # Generated directories can otherwise retain 0700 permissions and hide
    # ext.sdb even though the encrypted image and SquashFS are both valid.
    chmod -R a+rX "$book_dir/export"
    mksquashfs "$book_dir/export" "$squashfs_path" -comp lzo -noappend -quiet
    java -Xms8m -Xmx48m -jar "$IMAGE_BUILDER_JAR" \
        --key-file "$KEY_FILE" "$squashfs_path" "$BASE_IMAGE" "$output_part"
    mv "$output_part" "$book_dir/$book_name.iso"
    rm -f "$squashfs_path"
    trap - EXIT HUP INT TERM

    md5sum "$book_dir/export/ext.sdb" | awk '{print $1}' >"$book_dir/db.md5"
    find "$book_dir/export/material/photo/150x150" -maxdepth 1 -type f -printf '%f\n' \
        | sort | md5sum | awk '{print $1}' >"$book_dir/photos.md5"
    built_count=$((built_count + 1))
done

if [ -n "$requested_book" ] && [ "$built_count" -eq 0 ]; then
    fail "No generated export found for cookbook: $requested_book"
fi

echo "Built $built_count cookbook image(s)."
