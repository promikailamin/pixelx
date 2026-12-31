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
version wins. After one download, builds work offline. Library manifests are merged into yours (yours wins; `tools:node="remove"` and
`"replace"` work), and files inside their jars are packaged. Not supported: `+` and SNAPSHOT versions.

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
The project's replacement for `build.gradle` (also read as `build.json` or `pixelx.json`). Every key
is optional, and it wins over `AndroidManifest.xml`, which is never changed on disk. Paths start at
the project folder.

    {
      "package": "com.example.myapp",
      "versionCode": 1,
      "versionName": "1.0",
      "minSdk": 23,
      "targetSdk": 34,
      "androidx": true,
      "buildConfigFields": { "API_URL": "https://example.com" }
    }

| Key | Meaning (default) |
|---|---|
| `package` | package of the code and `R` |
| `applicationId` | installed package name, if different |
| `versionCode`, `versionName` | app version |
| `minSdk`, `targetSdk`, `maxSdk` | SDK levels (manifest, else 21 or 23, and 34) |
| `debuggable` | `android:debuggable` |
| `androidx` / `isUsingAndroidX` | bundled AndroidX libraries |
| `ndk` / `isUsingNdk` | `false` skips C/C++; `true` requires it (build it if present) |
| `javaVersion` | Java level (`14`) |
| `sourceDirs`, `resDirs`, `assetsDirs`, `jniLibsDirs` | folders (`java`, `res`, `assets`, `jniLibs`) |
| `libDirs` | local `.jar` / `.aar` (`libs`) |
| `dependencies` | Maven `group:name:version` |
| `viewBinding` | `true` generates `XxxBinding` classes from the layouts |
| `aidlDirs` | where `.aidl` files are (`aidl`, `java`) |
| `kotlincArgs` | extra Kotlin compiler arguments (Kotlin needs the PixelX Kotlin app) |
| `annotationProcessors` | Java annotation processors: coordinates or `.jar` paths |
| `processorClasses` | processor class names, when not all of a jar's should run |
| `annotationProcessorOptions` | `{"name": "value"}` passed as `-Aname=value`; `${projectDir}` works |
| `minify` | `true` shrinks and renames with R8; `mapping.txt` lands next to the APK |
| `proguardFiles` | R8 rule files (`proguard-rules.pro` if it exists) |
| `signing` | your own key, see below (else the public testkey) |
| `excludeResources` | files in library jars to leave out, e.g. `["META-INF/*.txt"]` |
| `androidJar` | your own `android.jar` for the build (completion keeps the bundled one) |
| `abiFilters` | ABIs to package, e.g. `["arm64-v8a"]` |
| `jniDir`, `libraryName` | native sources (`jni`); library name without CMake (what `System.loadLibrary` asks for, else the only source file's name, else `app`) |
| `nativeLibraries` | several libraries without CMake: `{"engine": ["engine.cpp"], "audio": ["audio/"]}` |
| `cFlags`, `cppFlags`, `ldFlags`, `cStandard`, `cppStandard` | compiler settings (`c17`, `c++17`) |
| `cmakeArgs` | extra CMake arguments, e.g. `["-DUSE_X=ON"]` |
| `aapt2Args`, `ecjArgs` | extra tool arguments |
| `manifestPlaceholders` | fills `${name}` in the manifest (`applicationId` is built in) |
| `buildConfig`, `buildConfigFields` | generate `BuildConfig.java` |

`abiFilters` also picks what the NDK builds: `arm64-v8a` (default), `armeabi-v7a`, `x86`, `x86_64`.

Your own key (PKCS12, BKS or `.jks`); keep this file out of public repositories:

    "signing": { "storeFile": "my.jks", "storePassword": "...", "keyAlias": "key0", "keyPassword": "..." }

Not supported: `compileSdk` (use `androidJar`), resource shrinking, build types and flavors, Kotlin.

## Caches
Each project gets its own build+cache folder under `files/work/<project>/` (the
`BuildCache` lives at `files/work/<project>/cache`), so projects never share or invalidate
each other's cached resources, linked manifest, or dex.

## Tests
`tools/test/.../ApkAssemblerCheck.java` verifies the zip copy + 4-byte / 4096-byte alignment with only a JDK.

## Kotlin (experimental)

`.kt` files in `java/` or `kotlin/` are compiled by the separate **PixelX Kotlin** app, built from
`kotlin-plugin/`. Install its APK next to PixelX. Compose is not supported yet.

## Problems in the editor

While you type, PixelX marks errors and warnings before any build: Java (compiler errors, null use,
unclosed resources, unused code and common mistakes), C/C++ (clang and its static analyzer, needs
PixelX NDK), XML, JSON and, with a few simple rules only, Kotlin. The editor menu can check the whole
project. These are rules, not an AI model.

## Line completion and settings

Pause while typing a Java line and PixelX shows the rest of it in grey. Accept it with Tab, the
indent key on the symbol bar, or by tapping the grey text. It is not a language model: it uses rules,
lines already in the project and resource names. Turn it off, or change the delay and other editor
options, in **Settings** (home screen or editor menu). Test: `tools/test/CompletionCheck.java`.
