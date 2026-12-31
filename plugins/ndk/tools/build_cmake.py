#!/usr/bin/env python3
"""Cross-compiles CMake and Ninja for arm64 Android into jniLibs/ and assets/cmake.zip.

Needs cmake, ninja, llvm-strip, patchelf and an NDK (ANDROID_NDK_LATEST_HOME or ANDROID_NDK_ROOT).
CMAKE_TOOLCHAIN overrides the NDK's toolchain file. Run after prepare.py.
"""
import hashlib, os, subprocess, tarfile, tempfile, urllib.request, zipfile

from prepare import assets, jni, run, tool

CMAKE = "3.31.6"
NINJA = "1.12.1"
SOURCES = {
    "cmake": ("https://github.com/Kitware/CMake/releases/download/v%s/cmake-%s.tar.gz" % (CMAKE, CMAKE),
              "653427f0f5014750aafff22727fb2aa60c6c732ca91808cfb78ce22ddd9e55f0", "cmake-" + CMAKE),
    "ninja": ("https://github.com/ninja-build/ninja/archive/refs/tags/v%s.tar.gz" % NINJA,
              "821bdff48a3f683bc4bb3b6f0b5fe7b2d647cf65d52aeb63328c91a6c6df285a", "ninja-" + NINJA),
}


def fetch(name, into):
    url, expected, folder = SOURCES[name]
    archive = os.path.join(into, name + ".tar.gz")
    print("downloading", url)
    urllib.request.urlretrieve(url, archive)
    with open(archive, "rb") as f:
        digest = hashlib.sha256(f.read()).hexdigest()
    if digest != expected:
        raise SystemExit("checksum mismatch for " + name + ": " + digest)
    with tarfile.open(archive) as tar:
        tar.extractall(into, filter="tar")
    return os.path.join(into, folder)


def toolchain():
    if os.environ.get("CMAKE_TOOLCHAIN"):
        return ["-DCMAKE_TOOLCHAIN_FILE=" + os.environ["CMAKE_TOOLCHAIN"]]
    ndk = os.environ.get("ANDROID_NDK_LATEST_HOME") or os.environ.get("ANDROID_NDK_ROOT")
    if not ndk:
        raise SystemExit("set ANDROID_NDK_ROOT")
    return ["-DCMAKE_TOOLCHAIN_FILE=" + os.path.join(ndk, "build/cmake/android.toolchain.cmake"),
            "-DANDROID_ABI=arm64-v8a", "-DANDROID_PLATFORM=android-28", "-DANDROID_STL=c++_static",
            "-DANDROID_SUPPORT_FLEXIBLE_PAGE_SIZES=ON"]


def build(source, out, target, *options):
    run("cmake", "-G", "Ninja", "-S", source, "-B", out, "-DCMAKE_BUILD_TYPE=Release",
        "-DBUILD_TESTING=OFF", *toolchain(), *options)
    run("cmake", "--build", out, "--target", target, "--", "-k", "0")


def install(binary, name):
    out = os.path.join(jni, name)
    run(tool("llvm-strip"), "--strip-unneeded", "-o", out, binary)
    os.chmod(out, 0o755)
    needed = subprocess.run([tool("patchelf"), "--print-needed", out], check=True, capture_output=True,
                            text=True).stdout.split()
    extra = set(needed) - {"libc.so", "libm.so", "libdl.so", "liblog.so", "libz.so"}
    if extra:
        raise SystemExit(name + " needs " + ", ".join(extra))
    print(name, os.path.getsize(out) >> 20, "MB")


def main():
    # CMAKE_WORK keeps the build between runs; sources are unpacked again each time.
    with tempfile.TemporaryDirectory() as scratch:
        tmp = os.environ.get("CMAKE_WORK") or scratch
        os.makedirs(tmp, exist_ok=True)
        ninja = fetch("ninja", tmp)
        # Android's shell is /system/bin/sh; not every phone has the /bin link.
        spawn = os.path.join(ninja, "src/subprocess-posix.cc")
        with open(spawn) as f:
            code = f.read()
        if '"/bin/sh"' not in code:
            raise SystemExit("ninja: the shell path moved")
        with open(spawn, "w") as f:
            f.write(code.replace('"/bin/sh"', '"/system/bin/sh"'))
        build(ninja, os.path.join(tmp, "ninja-build"), "ninja")
        install(os.path.join(tmp, "ninja-build/ninja"), "libpx_ninja.so")

        cmake = fetch("cmake", tmp)
        # The bundled libarchive asks for this header on Android but does not ship it.
        # 64-bit Android needs nothing from it.
        open(os.path.join(cmake, "Utilities/cmlibarchive/libarchive/android_lf.h"), "w").close()
        # Android has no pthread_setaffinity_np below API 36; after fork, pid 0 is this thread.
        process = os.path.join(cmake, "Utilities/cmlibuv/src/unix/process.c")
        with open(process) as f:
            code = f.read()
        call = "-pthread_setaffinity_np(pthread_self(), sizeof(cpuset), &cpuset);"
        if call not in code:
            raise SystemExit("cmake: the affinity call moved")
        with open(process, "w") as f:
            f.write(code.replace(call, "sched_setaffinity(0, sizeof(cpuset), &cpuset) ? errno : 0;"))

        affinity = os.path.join(cmake, "Source/cmAffinity.cxx")
        with open(affinity) as f:
            code = f.read()
        call = "pthread_getaffinity_np(pthread_self(), sizeof(cpuset), &cpuset)"
        if call not in code:
            raise SystemExit("cmake: the affinity query moved")
        with open(affinity, "w") as f:
            f.write(code.replace(call, "sched_getaffinity(0, sizeof(cpuset), &cpuset)"))

        # Android keeps librt inside libc.
        uv = os.path.join(cmake, "Utilities/cmlibuv/CMakeLists.txt")
        with open(uv) as f:
            code = f.read()
        if "list(APPEND uv_libraries dl rt)" not in code:
            raise SystemExit("cmake: the librt line moved")
        with open(uv, "w") as f:
            f.write(code.replace("list(APPEND uv_libraries dl rt)",
                                 "list(APPEND uv_libraries dl)\n  list(APPEND uv_sources src/unix/pthread-fixes.c)"))

        build(cmake, os.path.join(tmp, "cmake-build"), "cmake", "-DCMAKE_USE_OPENSSL=OFF",
              "-DBUILD_CursesDialog=OFF",
              # answers to checks that would have to run a program on the phone
              "-DKWSYS_LFS_WORKS=1", "-DKWSYS_LFS_WORKS__TRYRUN_OUTPUT=")
        install(os.path.join(tmp, "cmake-build/bin/cmake"), "libpx_cmake.so")

        # the scripts CMake reads at run time (CMAKE_ROOT)
        with zipfile.ZipFile(os.path.join(assets, "cmake.zip"), "w", zipfile.ZIP_DEFLATED) as out:
            for entry in ("Modules", "Templates"):
                for folder, _, names in os.walk(os.path.join(cmake, entry)):
                    for n in sorted(names):
                        path = os.path.join(folder, n)
                        out.write(path, os.path.relpath(path, cmake))
        print("cmake.zip", os.path.getsize(os.path.join(assets, "cmake.zip")) >> 20, "MB")


main()
