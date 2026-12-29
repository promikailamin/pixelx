#!/bin/sh
# Runs the PixelX Kotlin plugin's compiler on a device the way PixelX does: only the plugin APK
# on the class path, above the boot classes. Usage: device.sh <plugin.apk> <android.jar>
set -e
HERE=$(dirname "$0")
D=/data/local/tmp/kt
work=$(mktemp -d)
unzip -q -j "$1" 'assets/stdlib/*' -d "$work/stdlib"
adb shell "rm -rf $D && mkdir -p $D/src $D/out $D/home $D/tmp"
adb push "$1" $D/plugin.apk >/dev/null
adb push "$2" $D/android.jar >/dev/null
adb push "$work/stdlib" $D/ >/dev/null
adb push "$HERE/Main.kt" "$HERE/Helper.java" $D/src/ >/dev/null
CP=$D/android.jar
for jar in "$work"/stdlib/*.jar; do CP=$CP:$D/stdlib/$(basename "$jar"); done
run() {     # run <name> <extra compiler arguments>
    name=$1; shift
    adb shell "rm -rf $D/out; mkdir -p $D/out; cd $D && CLASSPATH=$D/plugin.apk app_process -Xmx1024m -Xss16m \
        -Djava.io.tmpdir=$D/tmp -Didea.home.path=$D/home /system/bin org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
        -kotlin-home $D/home -no-jdk -no-stdlib -no-reflect -Xuse-fast-jar-file-system=false -jvm-target 17 \
        -d $D/out -classpath $CP $* $D/src; echo EXIT \$?" 2>&1 | tee "$work/$name.log" | sed "s/^/[$name] /"
}
run plain
run javaroots -Xjava-source-roots=$D/src
run k1 -language-version 1.9
run fastjar -Xuse-fast-jar-file-system=true
run jdkrel -Xjdk-release=17
adb logcat -d -t 100 AndroidRuntime:E '*:F' | tail -20
grep -q '^EXIT 0' "$work/plain.log"
