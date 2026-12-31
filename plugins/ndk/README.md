# PixelX NDK

A plugin for [PixelX](https://github.com/promikailamin/pixelx) that lets projects build C and C++
(`jni/`) on the phone. It has no screen and no code: it is the compiler.

- Android 9 or newer, arm64.
- Signed with the same key as PixelX. Add the repository secrets `PIXELX_KEYSTORE_BASE64` and
  `PIXELX_KEYSTORE_PASSWORD`, then run the workflow.
- `jniLibs/`: clang, lld, llvm-ar, llvm-objcopy, CMake and Ninja, renamed to `lib*.so` so Android
  installs them as runnable files. `assets/toolchain.zip`: headers and the libraries to link with, for arm64-v8a, armeabi-v7a, x86 and x86_64.
  `assets/cmake.zip`: the scripts CMake reads.

## The files

They are in the repository as `prebuilt/toolchain.tar.xz.part-*`. The workflow only joins and
unpacks them. To build on your own machine, do the same first:

```sh
cat prebuilt/toolchain.tar.xz.part-* | tar -xJm -C app/src/main
```

Only when changing tool versions: run `tools/prepare.py`, then `tools/build_cmake.py`, then
`tools/pack.sh`, and commit `prebuilt/`. The sources they download are checked by SHA-256.

The toolchain is [lzhiyong/termux-ndk](https://github.com/lzhiyong/termux-ndk) r30, a community
build of LLVM. CMake and Ninja are built from their release sources. Licence notices are in the APK (`assets/NOTICE`).
