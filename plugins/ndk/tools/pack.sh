#!/bin/sh
# Packs what prepare.py and build_cmake.py made into prebuilt/, in parts GitHub accepts.
set -e
cd "$(dirname "$0")/.."
rm -rf prebuilt
mkdir prebuilt
tar -C app/src/main --sort=name --owner=0 --group=0 --numeric-owner --mtime=@0 -cf - jniLibs assets \
    | xz -9 -T1 | split -b 45m - prebuilt/toolchain.tar.xz.part-
cd prebuilt
sha256sum toolchain.tar.xz.part-* > SHA256SUMS
