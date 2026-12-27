# Release shrinking. Only unused code is removed: nothing is renamed or rewritten, so stack
# traces and build error messages stay readable.
-dontobfuscate
-dontoptimize
-keepattributes *Annotation*,Signature,InnerClasses,EnclosingMethod,SourceFile,LineNumberTable
-keepclassmembers enum * { *; }

-keep class pro.pixelx.** { *; }
-keep class codeformatter.** { *; }

# ECJ and apksig stay whole: ECJ loads classes and message files by name.
-keep class org.eclipse.jdt.** { *; }
-keep class javax.** { *; }
-keep class com.android.apksig.** { *; }

# Of the R8 jar only D8 is used; the shrinker half can go.
-keep class com.android.tools.r8.D8 { *; }
-keep class com.android.tools.r8.D8Command { *; }
-keep class com.android.tools.r8.D8Command$Builder { *; }
-keep class com.android.tools.r8.CompilationMode { *; }
-keep class com.android.tools.r8.OutputMode { *; }

# D8 finds its thread pool implementation by name (ServiceLoader).
-keep class com.android.tools.r8.threading.** { *; }

# Desktop-only classes the compilers mention but never reach on a phone.
-dontwarn **
