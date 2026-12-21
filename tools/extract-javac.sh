#!/bin/sh
# Rebuilds app/libs/javac.jar from a JDK 17 tarball.
#
# javac lives in the jdk.compiler module; it also needs the small jdk.internal.opt module
# (Main.compile calls CommandLine.parse to read JDK_JAVAC_OPTIONS). The java.compiler API
# (javax.tools etc.) is packaged separately in app/libs/java-compiler-api.jar.
#
# Usage: tools/extract-javac.sh [path/to/jdk-17*.tar.gz]
set -eu

cd "$(dirname "$0")/.."
TARBALL="${1:-jdk-17.0.12_linux-aarch64_bin.tar.gz}"
TMP="$(mktemp -d)"
trap 'rm -rf "$TMP"' EXIT

TOP="$(tar tzf "$TARBALL" | head -n 1 | cut -d/ -f1)"
tar xzf "$TARBALL" -C "$TMP" \
    "$TOP/jmods/jdk.compiler.jmod" \
    "$TOP/jmods/jdk.internal.opt.jmod"

mkdir -p "$TMP/classes"
for mod in jdk.compiler jdk.internal.opt; do
    mkdir -p "$TMP/$mod"
    (cd "$TMP/$mod" && unzip -q -o "$TMP/$TOP/jmods/$mod.jmod" 'classes/*' 2>/dev/null) || true
    cp -r "$TMP/$mod/classes/." "$TMP/classes/"
done
rm -f "$TMP/classes/module-info.class"

mkdir -p app/libs
jar --create --file app/libs/javac.jar -C "$TMP/classes" .
ls -l app/libs/javac.jar
