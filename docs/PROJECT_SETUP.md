# Setting up a PixelX project

This guide is for people who build apps **with** PixelX. You do not need Gradle, a JDK or the
Android SDK: a project is a folder, and `config.json` does the job of `build.gradle`.

- [Create a project](#create-a-project)
- [Folder layout](#folder-layout)
- [config.json](#configjson)
- [Libraries](#libraries)
- [C and C++](#c-and-c)
- [Release builds: your key and shrinking](#release-builds-your-key-and-shrinking)
- [Extra build features](#extra-build-features)
- [Kotlin](#kotlin-experimental)
- [Plugins](#plugins)
- [When a build fails](#when-a-build-fails)
- [Not supported](#not-supported)

## Create a project

Tap **+**, enter the app name and package name (such as `com.example.app`), and choose AndroidX
and C++ if you want them. Then open a file, edit it, tap **Run** and **Install**.

## Folder layout

    MyApp/
      config.json              build settings
      AndroidManifest.xml      app name, activities, permissions
      java/com/example/app/    Java (and Kotlin) code
      res/                     layouts, drawables, values, xml ...
      assets/                  files read as they are
      libs/                    local .jar and .aar files
      jni/                     C and C++ code
      jniLibs/arm64-v8a/       ready-made .so files

Only `AndroidManifest.xml` and your code and resources are needed. Every folder name can be changed
in `config.json`.

## config.json

Every key is optional. `config.json` wins over `AndroidManifest.xml` and never changes the manifest
file itself. It may also be named `build.json` or `pixelx.json`. It must be plain JSON: no comments
and no trailing commas. Paths start at the project folder.

A typical file:

```json
{
  "package": "com.example.app",
  "versionCode": 1,
  "versionName": "1.0",
  "minSdk": 23,
  "targetSdk": 34,
  "androidx": false
}
```

### App identity and versions

| Key | Meaning | Default |
|---|---|---|
| `package` | package of your code and of `R` | from the manifest |
| `applicationId` | installed package name, if it differs from `package` | `package` |
| `versionCode` | whole number; raise it for every update | from the manifest |
| `versionName` | version shown to users | from the manifest |
| `minSdk` | oldest Android API level | manifest, else 21 (23 with libraries) |
| `targetSdk` | API level the app is made for | manifest, else 34 |
| `maxSdk` | newest API level | none |
| `debuggable` | sets `android:debuggable` | manifest |

### Folders and Java

| Key | Meaning | Default |
|---|---|---|
| `sourceDirs` | code folders | `["java", "kotlin"]` |
| `resDirs` | resource folders | `["res"]` |
| `assetsDirs` | asset folders | `["assets"]` |
| `libDirs` | folders with `.jar` / `.aar` | `["libs"]` |
| `jniLibsDirs` | folders with ready-made `.so` | `["jniLibs"]` |
| `aidlDirs` | folders with `.aidl` files | `["aidl", "java"]` |
| `javaVersion` | Java language level | `"14"` |
| `androidJar` | your own `android.jar` for the build | the bundled one |

`androidJar` changes only the build. Code completion keeps using the bundled one.

## Libraries

`androidx: true` (or `isUsingAndroidX`) adds the bundled AndroidX libraries, such as AppCompat.

Other libraries come from Google Maven, Maven Central and JitPack:

1. On the home screen tap **Libraries**, enter `group:name:version` and tap **Download**.
2. In your project, open the Build page, tap **Libraries**, tick them and tap **Apply**.

This writes:

```json
"dependencies": ["com.google.code.gson:gson:2.11.0"]
```

What a library itself needs is downloaded too, and the highest version wins. After one download you
can build offline. Version `+` and `-SNAPSHOT` are not supported. A library's manifest is merged
into yours; yours wins, and `tools:node="remove"` / `"replace"` work.

To use a file you already have, put the `.jar` or `.aar` in `libs/`.

## C and C++

Install the **PixelX NDK** plugin first. Building needs Android 9 or newer. An app with native code
runs on Android 7 (API 24) or newer, and PixelX raises `minSdk` to 24 if it is lower.

### The simple way (no build file)

Put `.c`, `.cpp`, `.cc` or `.cxx` files in `jni/`. They are all built into one library. Its name is:

1. `libraryName` in `config.json`, if set;
2. otherwise what your code passes to `System.loadLibrary("...")`, if there is one such name;
3. otherwise the name of your only source file (`chess.cpp` gives `libchess.so`);
4. otherwise `app` (`libapp.so`).

Java:

```java
static {
    System.loadLibrary("chess");
}

private native String hello();
```

`jni/chess.cpp`, for the class `com.example.app.MainActivity`:

```cpp
#include <jni.h>

extern "C" JNIEXPORT jstring JNICALL
Java_com_example_app_MainActivity_hello(JNIEnv *env, jobject) {
    return env->NewStringUTF("Hello from C++");
}
```

### Several libraries

```json
"nativeLibraries": {
  "engine": ["engine.cpp", "search/"],
  "audio": ["audio.c"]
}
```

Paths start at `jni/`; a folder means every source file in it. Files you do not list are not built.
All libraries get the same flags. If one library needs another, use CMake.

### Compiler settings

| Key | Meaning | Example |
|---|---|---|
| `jniDir` | native code folder | `"cpp"` |
| `cStandard` | C version (default `17`) | `"11"` |
| `cppStandard` | C++ version (default `17`) | `"20"` |
| `cFlags` | options for C files | `["-O3"]` |
| `cppFlags` | options for C++ files | `["-O3", "-DDEBUG_LOG"]` |
| `ldFlags` | linker options | `["-lvulkan"]` |
| `abiFilters` | CPU types to build for (default `arm64-v8a`) | `["arm64-v8a", "armeabi-v7a"]` |
| `ndk` | `false` skips C/C++; `true` requires it | `false` |

Useful flags:

| Flag | What it does |
|---|---|
| `-O3` | optimizes harder for speed (the default is `-O2`) |
| `-Os` | optimizes for a smaller library |
| `-ffast-math` | faster decimal math; results can differ a little, so test them |
| `-DNAME` or `-DNAME=1` | defines `NAME`, to test with `#ifdef` or `#if` |
| `-Wextra` | more warnings |

`abiFilters` can list `arm64-v8a`, `armeabi-v7a`, `x86` and `x86_64`. Most phones need only
`arm64-v8a`; every extra one makes the build slower and the APK larger.

Without CMake these system libraries are already linked when your code uses them: `log`, `android`,
`jnigraphics`, `EGL`, `GLESv2`, `GLESv3`, `OpenSLES`, `z`, `m`. The C++ standard library is built
into your library.

### CMake

Add `jni/CMakeLists.txt` when you need include folders, per-library settings or libraries that use
each other. CMake then decides the names and files: `libraryName` and `nativeLibraries` are ignored.

```cmake
cmake_minimum_required(VERSION 3.18)
project(chess CXX)

add_library(chess SHARED chess.cpp)
target_include_directories(chess PRIVATE include)
target_link_libraries(chess log)
```

`cFlags`, `cppFlags`, `ldFlags`, `cStandard`, `cppStandard` and `abiFilters` still apply. Pass your
own options with `"cmakeArgs": ["-DUSE_X=ON"]`. `Android.mk` (ndk-build) is not supported.

### Ready-made libraries

Put them in `jniLibs/<abi>/`, for example `jniLibs/arm64-v8a/libfoo.so`. They are packaged as they are.

## Release builds: your key and shrinking

Without `signing`, PixelX uses a **public test key**. That is fine for your own phone, never for
publishing. To use your own key (PKCS12, BKS or `.jks`):

```json
"signing": {
  "storeFile": "my.jks",
  "storePassword": "your password",
  "keyAlias": "key0",
  "keyPassword": "your password"
}
```

Keep the key and these passwords private. Do not upload them to a public repository, and keep a
backup: without the key you cannot update a published app. Changing the key means uninstalling the
old app before installing the new one.

Shrinking:

```json
"minify": true,
"proguardFiles": ["proguard-rules.pro"]
```

R8 removes unused code and shortens names, and writes `mapping.txt` next to the APK. A
`proguard-rules.pro` in the project folder is used automatically. If the app crashes only when
minified, keep the classes it reaches by reflection, for example:

    -keep class com.example.app.model.** { *; }

Resource shrinking is not supported.

## Extra build features

**BuildConfig**

```json
"buildConfig": true,
"buildConfigFields": { "API_URL": "https://example.com", "MAX_ITEMS": 50 }
```

```java
String url = BuildConfig.API_URL;
```

**View binding**

```json
"viewBinding": true
```

`res/layout/activity_main.xml` becomes `ActivityMainBinding` in `<package>.databinding`:

```java
ActivityMainBinding binding = ActivityMainBinding.inflate(getLayoutInflater());
setContentView(binding.getRoot());
```

**Manifest placeholders**

```json
"manifestPlaceholders": { "appName": "My App" }
```

Use `${appName}` in the manifest. `${applicationId}` is always available.

**Annotation processors**

| Key | Meaning |
|---|---|
| `annotationProcessors` | coordinates or `.jar` paths |
| `processorClasses` | processor class names, when not all of a jar's should run |
| `annotationProcessorOptions` | `{"name": "value"}`, passed as `-Aname=value`; `${projectDir}` works |

**Other**

| Key | Meaning |
|---|---|
| `excludeResources` | files in library jars to leave out, e.g. `["META-INF/*.txt"]` |
| `aapt2Args`, `ecjArgs` | extra options for the resource and Java compilers |
| `kotlincArgs` | extra options for the Kotlin compiler |

## Kotlin (experimental)

Install the **PixelX Kotlin** plugin. `.kt` files in `java/` or `kotlin/` are then compiled. Jetpack
Compose is not supported.

## Plugins

| Plugin | What it adds |
|---|---|
| PixelX NDK | builds C and C++ |
| PixelX Kotlin | compiles Kotlin |
| PixelX AI | code completion and line fixes in the editor |

## When a build fails

| Message or problem | What to do |
|---|---|
| `warning: config.json: unknown key` | check the spelling of that key |
| `config.json is not valid JSON` | look for a missing quote or a trailing comma |
| `This project has C/C++: PixelX NDK is needed` | install PixelX NDK |
| `UnsatisfiedLinkError` when the app starts | the name in `System.loadLibrary` must match the library, without `lib` and `.so` |
| `UnsatisfiedLinkError` when a native method is called | the C++ function name must match package, class and method, with `extern "C"` |
| `CMake made no shared library` | use `add_library(... SHARED ...)` |
| App will not install over the old one | the signing key changed; uninstall the old app |

## Not supported

`compileSdk` (use `androidJar`), build types and flavors, resource shrinking, `Android.mk`,
Jetpack Compose, and Gradle build files or Gradle plugins.
