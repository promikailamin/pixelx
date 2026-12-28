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

# D8 and R8 stay whole: R8 finds many of its own classes in ways shrinking cannot follow.
-keep class com.android.tools.r8.** { *; }

# Desktop-only classes the compilers mention but never reach on a phone.
-dontwarn **
