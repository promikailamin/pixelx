#!/usr/bin/env python3
"""Turns the pinned arm64 NDK into the plugin's jniLibs/ and assets/toolchain.zip.

Needs patchelf and llvm-strip. Usage: python3 tools/prepare.py [downloaded.tar.xz]
"""
import glob, hashlib, os, shutil, subprocess, sys, tarfile, tempfile, urllib.request, zipfile

URL = "https://github.com/lzhiyong/termux-ndk/releases/download/android-ndk/android-ndk-r30-aarch64.tar.xz"
SHA256 = "b72c72f94583c5b4e717c82b383fe9daae60fd9fa76f50cc4e51ccc1c2d4c336"
CLANG = "21"
API = "24"      # the oldest Android that C++ built by PixelX runs on
# What PixelX can build for: sysroot folder, compiler-rt name, compiler-rt folder.
ABIS = [("aarch64-linux-android", "aarch64", "aarch64"),       # arm64-v8a
        ("arm-linux-androideabi", "arm", "arm"),               # armeabi-v7a
        ("i686-linux-android", "i686", "i386"),                # x86
        ("x86_64-linux-android", "x86_64", "x86_64")]          # x86_64

# file in the NDK -> name in the APK. Android only extracts files called lib*.so.
BINARIES = {
    "bin/clang-" + CLANG: "libpx_clang.so",
    "bin/lld": "libpx_lld.so",
    "bin/llvm-objcopy": "libpx_objcopy.so",
    "bin/llvm-ar": "libpx_ar.so",          # also llvm-ranlib, by the name it is started by
    "lib/libLLVM.so": "libLLVM.so",
    "lib/libclang-cpp.so": "libclang-cpp.so",
    "lib/libedit.so": "libedit.so",
    "lib/libncurses.so": "libncurses.so",
    "lib/libxml2.so": "libxml2.so",
}
# versioned names Android would not extract
RENAMED = {"libedit.so.0": "libedit.so", "libncurses.so.6": "libncurses.so", "libxml2.so.2": "libxml2.so"}

root = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
jni = os.path.join(root, "app/src/main/jniLibs/arm64-v8a")
assets = os.path.join(root, "app/src/main/assets")


def tool(name):
    found = shutil.which(name) or next(iter(sorted(glob.glob("/usr/bin/" + name + "-*"), reverse=True)), None)
    if not found:
        sys.exit(name + " is not installed")
    return found


def run(*args):
    subprocess.run(args, check=True)


def write_sysroot(llvm):
    """assets/toolchain.zip: headers, and for each ABI the libraries to link with."""
    wanted = ["sysroot/usr/include", "lib/clang/" + CLANG + "/include"]
    rt = "lib/clang/" + CLANG + "/lib/linux/"
    for triple, builtins, folder in ABIS:
        lib = "sysroot/usr/lib/" + triple + "/"
        wanted += [lib + API, lib + "libc++_static.a", lib + "libc++abi.a",
                   rt + "libclang_rt.builtins-" + builtins + "-android.a",
                   rt + folder + "/libunwind.a", rt + folder + "/libatomic.a"]
    with zipfile.ZipFile(os.path.join(assets, "toolchain.zip"), "w", zipfile.ZIP_DEFLATED) as out:
        for entry in wanted:
            path = os.path.join(llvm, entry)
            if not os.path.exists(path):
                sys.exit("missing in the NDK: " + entry)
            files = [path] if os.path.isfile(path) else [
                os.path.join(d, n) for d, _, names in os.walk(path) for n in names]
            for f in sorted(files):
                out.write(f, os.path.relpath(f, llvm))     # links are stored as copies


def main():
    strip, patchelf = tool("llvm-strip"), tool("patchelf")
    with tempfile.TemporaryDirectory() as tmp:
        archive = sys.argv[1] if len(sys.argv) > 1 else os.path.join(tmp, "ndk.tar.xz")
        if len(sys.argv) <= 1:
            print("downloading", URL)
            urllib.request.urlretrieve(URL, archive)
        digest = hashlib.sha256()
        with open(archive, "rb") as f:
            for block in iter(lambda: f.read(1 << 20), b""):
                digest.update(block)
        if digest.hexdigest() != SHA256:
            sys.exit("checksum mismatch: " + digest.hexdigest())

        print("unpacking")
        with tarfile.open(archive) as tar:
            tar.extractall(tmp, filter="tar")
        llvm = os.path.join(tmp, "android-ndk-r30/toolchains/llvm/prebuilt/linux-arm64")

        shutil.rmtree(jni, ignore_errors=True)
        os.makedirs(jni)
        for source, name in BINARIES.items():
            out = os.path.join(jni, name)
            shutil.copyfile(os.path.join(llvm, source), out)
            os.chmod(out, 0o755)
            run(strip, "--strip-unneeded", out)
            for old, new in RENAMED.items():
                run(patchelf, "--replace-needed", old, new, out)    # no-op if not needed

        os.makedirs(assets, exist_ok=True)
        write_sysroot(llvm)
        shutil.copyfile(os.path.join(llvm, "NOTICE"), os.path.join(assets, "NOTICE"))

    # every library a tool needs is either in the APK or part of Android
    have = set(os.listdir(jni)) | {"libc.so", "libm.so", "libdl.so", "liblog.so", "libz.so"}
    for name in os.listdir(jni):
        needed = subprocess.run([patchelf, "--print-needed", os.path.join(jni, name)],
                                check=True, capture_output=True, text=True).stdout.split()
        missing = [n for n in needed if n not in have]
        if missing:
            sys.exit(name + " needs " + ", ".join(missing))
    for name in sorted(os.listdir(jni)):
        print(name, os.path.getsize(os.path.join(jni, name)) >> 20, "MB")
    print("toolchain.zip", os.path.getsize(os.path.join(assets, "toolchain.zip")) >> 20, "MB")


if __name__ == "__main__":
    main()
