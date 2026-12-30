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
# Known gap: a Java method with a class type in its signature (for example String) is not yet
# understood by Kotlin code in the same project, so Helper only takes an int here.
adb shell "cd $D && CLASSPATH=$D/plugin.apk app_process -Xmx1024m -Xss16m -Djava.io.tmpdir=$D/tmp \
    -Didea.home.path=$D/home /system/bin org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
    -kotlin-home $D/home -no-jdk -no-stdlib -no-reflect -Xuse-fast-jar-file-system=false -jvm-target 17 \
    -d $D/out -classpath $CP $D/src; echo EXIT \$?" 2>&1 | tee "$work/log"
adb shell "ls -R $D/out"
adb logcat -d -t 100 AndroidRuntime:E '*:F' | tail -20
grep -q '^EXIT 0' "$work/log"
adb shell "test -f $D/out/demo/MainActivity.class"

# Probe: the String case with what desktop Java would report about itself.
adb shell "sed -i 's/(int length)/(String text)/' $D/src/Helper.java; sed -i 's/view.text.length)/view.text.toString())/' $D/src/Main.kt"
probe() {   # probe <name> <vm options>
    name=$1; shift
    adb shell "rm -rf $D/out; mkdir -p $D/out; cd $D && CLASSPATH=$D/plugin.apk app_process -Xmx1024m -Xss16m $* \
        -Djava.io.tmpdir=$D/tmp -Didea.home.path=$D/home /system/bin org.jetbrains.kotlin.cli.jvm.K2JVMCompiler \
        -kotlin-home $D/home -no-jdk -no-stdlib -no-reflect -Xuse-fast-jar-file-system=false -jvm-target 17 -verbose \
        -d $D/out -classpath $CP $D/src; echo EXIT \$?" 2>&1 | grep -E 'EXIT|error:|Exception|xception:|^\s+at ' | head -60 | sed "s/^/[$name] /"
}
probe plain
probe version -Djava.version=17 -Djava.specification.version=17 -Djava.class.version=61.0
probe assert -Didea.is.internal=true -Didea.disposer.debug=on
