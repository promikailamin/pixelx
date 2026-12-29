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
# the same with the Java type written out
adb shell "cp $D/src/Helper.java $D/Helper.orig; sed -i 's/(String text)/(java.lang.String text)/' $D/src/Helper.java"
run qualified
adb shell "cp $D/Helper.orig $D/src/Helper.java"
# android.jar presented as the class library of an old JDK
adb shell "mkdir -p $D/jdk/jre/lib && cp $D/android.jar $D/jdk/jre/lib/rt.jar && echo 'JAVA_VERSION=\"1.8.0\"' > $D/jdk/release"
adb shell "cd $D && CLASSPATH=$D/plugin.apk app_process -Xmx1024m -Xss16m -Djava.io.tmpdir=$D/tmp -Didea.home.path=$D/home \
    /system/bin org.jetbrains.kotlin.cli.jvm.K2JVMCompiler -kotlin-home $D/home -jdk-home $D/jdk -no-stdlib -no-reflect \
    -Xuse-fast-jar-file-system=false -jvm-target 17 -d $D/out -classpath $CP $D/src; echo EXIT \$?" 2>&1 | sed "s/^/[jdkhome] /"
adb logcat -d -t 100 AndroidRuntime:E '*:F' | tail -20
grep -q '^EXIT 0' "$work/plain.log"
