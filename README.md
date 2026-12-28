# PixelX

The smallest possible version of the AndroidX / Sketchware-style **on-device build system**:
an Android app that turns a folder (manifest + res + java) into a signed, installable APK,
with no JDK, no Gradle and no SDK on the phone.

## Build and run it
Needs JDK 17 and Android SDK platform 37. First put an `android.jar` at `app/src/main/assets/android.jar`.

    ./gradlew assembleDebug        # app/build/outputs/apk/debug/app-debug.apk

GitHub Actions builds a release APK signed with your own key, taken from the repository secrets
`PIXELX_KEYSTORE_BASE64` (the keystore file in base64, key alias `pixelx`) and
`PIXELX_KEYSTORE_PASSWORD`. Never commit the keystore.

Install it, tap **+** to create a project (app name + package name), edit it, tap the run
button, then **Install** (allow "install unknown apps" for PixelX when asked).

## The app
* **Projects**: create and delete. Each lives in `files/projects/<name>/`.
* **Files**: a two-sided file manager; new, rename, delete, copy and move between sides.
* **Editor**: `pro.pixelx.editor` (syntax colours, completion including classes and members from `android.jar`, recent files as tabs, undo and redo) with the Java/Kotlin/XML
  formatter from `codeformatter`. Its self-test is in `tools/test/codeformatter/`.
* **Build**: a dialog that starts building, with the log, cancel and install.

The UI is plain Android views with no UI library: layouts, drawables and animations are XML in `res/`, wired up by `pro.pixelx.ui`.

## The pipeline (`app/src/main/java/pro/pixelx/pipeline/`)
| Step | Class | Tool | In -> Out |
|---|---|---|---|
| 1 | `Aapt2` | native `aapt2` (`jniLibs/*/libaapt2.so`) | `res/` + manifest -> `res.apk` + `R.java` |
| 2 | `JavaCompiler` | ECJ (library) | `.java` + `R.java` -> `.class` |
| 3 | `Dexer` | D8 from the R8 jar (library) | `.class` -> `classes.dex` |
| 4 | `ApkAssembler` | plain `java.util.zip` | `res.apk` + dex -> aligned unsigned APK |
| 5 | `Signer` | apksig (library) | -> v1+v2+v3 signed APK |

`Pipeline.java` runs them in order. It has no Android imports, so it also works on a desktop JVM.
`Builder` copies assets to disk, finds aapt2 and calls `Pipeline`; `MainActivity` fires the install intent.

## Where the "missing binaries" come from
* **aapt2**: copied from the AndroidX repo into `jniLibs/` (renamed `libaapt2.so`). Android extracts it to
  `nativeLibraryDir`, the one app-owned place that may execute files on Android 10+. (The original app
  instead extracts it to the cache dir and targets SDK 28 to get around the same rule.)
* **core-lambda-stubs.jar** (`assets/`, from the AndroidX repo): compile-time stubs for `java.lang.invoke.LambdaMetafactory`, needed by ECJ for any lambda.
* **android.jar**: not included. Copy one from your SDK (e.g. `$ANDROID_HOME/platforms/android-37/android.jar`)
  to `app/src/main/assets/android.jar` before building. The app extracts it to its private storage on first build.

  It is a public test key: fine for sideloading, never for publishing.

* **javax.lang.model etc.**: `app/libs/java-compiler-api.jar` holds the JDK's `java.compiler` module classes. Android
  lacks them and ECJ needs `javax.lang.model.SourceVersion` just to start.

## What was left out vs. AndroidX
Visual editor and code generator (`yq`), ViewBinding, Kotlin compiler, ProGuard/R8 shrinking, StringFog,
built-in/local library handling and DEX merging, AAB export, project manager UI.

## New projects
`pro.pixelx.project.Projects` writes a Java template: `AndroidManifest.xml`, `config.json`,
`java/<package>/MainActivity.java`, `res/layout/activity_main.xml`, `res/values/strings.xml`.

## Libraries
Downloads are shared by all projects. Tap **Libraries** on the home screen, enter
`group:name:version` (or paste a Gradle line) and tap **Download**. In a project, tap
**Libraries** on the Build page, tick the ones it should use and tap **Apply**. The choice is
stored in the project's `config.json`:

    "dependencies": ["com.google.code.gson:gson:2.11.0"]

Libraries and what they need come from Google Maven, Maven Central and JitPack; the highest
version wins. After one download, builds work offline. Not supported: merging a library's
AndroidManifest.xml (add its permissions and components yourself), Java resources inside jars,
`+` and SNAPSHOT versions.

## C and C++
With `jni/CMakeLists.txt`, CMake and Ninja (from the plugin) build what it describes, incrementally; every
shared library it makes goes into the APK. Prebuilt libraries go in `jniLibs/arm64-v8a/`. `Android.mk`
(ndk-build) is not supported. Without a CMakeLists.txt:

Install the **PixelX NDK** plugin ([pixelx_ndk](https://github.com/promikailamin/pixelx_ndk)). Every
`.c`/`.cpp` file in a project's `jni/` folder is then built into `libapp.so` (arm64, Android 7+;
building needs Android 9+). The **C++** switch in New project creates a working example.
CMake and `Android.mk` are not supported.

## APK size
The release build is shrunk (`app/proguard-rules.pro`) and arm64 only. `assets/android.jar` has its
`res/` folder removed (`zip -d android.jar "res/*"`): aapt2 only needs `resources.arsc`. Do the same
when replacing it.

## Project config (`config.json`)
The APK's `package`, `versionCode` and `versionName` are read from a JSON file in the
project folder, not from `AndroidManifest.xml`. Put one of these in the project dir:

    config.json        (preferred)
    build.json
    pixelx.json

Example `config.json`:

    {
      "package": "com.example.myapp",
      "versionCode": 42,
      "versionName": "2.1.0-beta"
    }

Every field is optional. PixelX applies them onto a copy of `AndroidManifest.xml`
before aapt2 links it, so the produced APK uses those values. Projects without a config
file build exactly as before (the manifest's own values are used).

## Caches
Each project gets its own build+cache folder under `files/work/<project>/` (the
`BuildCache` lives at `files/work/<project>/cache`), so projects never share or invalidate
each other's cached resources, linked manifest, or dex.

## Tests
`tools/test/.../ApkAssemblerCheck.java` verifies the zip copy + 4-byte / 4096-byte alignment with only a JDK.
