#!/bin/bash
# Compila libmensaarchive.a (libarchive ridotta ai RAR + mensa_archive.c) per
# un target Apple, con il clang di Xcode: niente CMake, niente dipendenze.
#
#   build-apple.sh <sdk> <triple> <cartella di uscita>
#   es. build-apple.sh iphoneos arm64-apple-ios17.0 build/mensaarchive/iosArm64
set -euo pipefail

SDK="$1"
TRIPLE="$2"
OUT="$3"
HERE="$(cd "$(dirname "$0")" && pwd)"

SOURCES=(
  archive_acl archive_blake2s_ref archive_blake2sp_ref archive_check_magic
  archive_crc32 archive_entry archive_entry_sparse archive_entry_xattr
  archive_options archive_ppmd7 archive_random archive_rb archive_read
  archive_read_add_passphrase archive_read_open_filename
  archive_read_set_options archive_read_support_format_rar
  archive_read_support_format_rar5 archive_string archive_string_sprintf
  archive_time archive_util archive_virtual
)

CLANG="$(xcrun --sdk "$SDK" --find clang)"
SYSROOT="$(xcrun --sdk "$SDK" --show-sdk-path)"
OBJ="$OUT/obj"
rm -rf "$OBJ"
mkdir -p "$OBJ"

compile() {
  "$CLANG" -target "$TRIPLE" -isysroot "$SYSROOT" -O2 -w -fPIC \
    -DPLATFORM_CONFIG_H='"mensa_config.h"' -DLIBARCHIVE_STATIC \
    -I"$HERE" -I"$HERE/libarchive" -c "$1" -o "$2"
}

compile "$HERE/mensa_archive.c" "$OBJ/mensa_archive.o"
for name in "${SOURCES[@]}"; do
  compile "$HERE/libarchive/$name.c" "$OBJ/$name.o"
done

rm -f "$OUT/libmensaarchive.a"
xcrun --sdk "$SDK" libtool -static -o "$OUT/libmensaarchive.a" "$OBJ"/*.o
