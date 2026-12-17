"""Build the terminal JNI library in the project's x86_64 Linux development shell."""

import fcntl
import hashlib
import os
from pathlib import Path
import subprocess
import sys
import tempfile
import zipfile

app = Path(__file__).resolve().parent
cache = app.parent / ".gradle/goblinvt"
cache.mkdir(parents=True, exist_ok=True)
# Concurrent Gradle variants share the extracted sources and Zig install prefixes.
lock = (cache / "build.lock").open("a")
fcntl.flock(lock, fcntl.LOCK_EX)
output = Path(sys.argv[1]).resolve()
release = "https://release.files.ghostty.org/libghostty-vt/1.1.0"


def unpack(name, url, sha256):
    directory = cache / name
    if directory.exists():
        return directory
    with tempfile.TemporaryDirectory(dir=cache) as tmp:
        archive = Path(tmp) / "archive"
        subprocess.run(["curl", "-fsSL", "--retry", "3", url, "-o", archive], check=True)
        with archive.open("rb") as stream:
            if hashlib.file_digest(stream, "sha256").hexdigest() != sha256:
                raise SystemExit(f"Checksum mismatch for {url}")
        if url.endswith(".zip"):
            # Zig supplies Clang and LLD. Only the NDK's Android sysroot is needed.
            with zipfile.ZipFile(archive) as ndk:
                for entry in ndk.namelist():
                    if "/sysroot/usr/" in entry:
                        ndk.extract(entry, tmp)
        else:
            subprocess.run(["tar", "xf", archive, "-C", tmp], check=True)
        (Path(tmp) / directory.name).rename(directory)
    return directory


source = unpack("libghostty-vt-1.1.0", f"{release}/libghostty-vt-1.1.0.tar.gz",
                "e6bc7f1299b57c74c61fbf8d8a05cc102974d0a848731dae568bb7a362eee570")
deps = unpack("libghostty-vt-1.1.0-deps", f"{release}/libghostty-vt-1.1.0-deps.tar.gz",
              "a4165a3ad16193a0740eb77d1b1379d43cfd90f42d42a89bf74ce21794eb5ac8")
zig = unpack("zig-x86_64-linux-0.17.0", "https://ziglang.org/download/0.17.0/zig-x86_64-linux-0.17.0.tar.xz",
             "1cbe9df9f27e6b78d14ccbca43b6703a404ef79ef1c463de901d7f088d4e2026") / "zig"
ndk = unpack("android-ndk-r28c", "https://dl.google.com/android/repository/android-ndk-r28c-linux.zip",
             "dfb20d396df28ca02a8c708314b814a4d961dc9074f9a161932746f815aa552f")
os.environ["ANDROID_NDK_HOME"] = str(ndk)
sysroot = ndk / "toolchains/llvm/prebuilt/linux-x86_64/sysroot"

# Without SIMD, Ghostty otherwise builds without libc and its Wuffs module
# supplies hidden calloc/free stubs that also intercept the JNI bridge.
module = source / "src/build/GhosttyZig.zig"
contents = module.read_text()
setting = ".link_libc = if (cfg.simd) true else null,"
if setting in contents:
    module.write_text(contents.replace(setting, ".link_libc = true,"))

for arch, abi in (("aarch64", "arm64-v8a"), ("x86_64", "x86_64")):
    triple = f"{arch}-linux-android"
    target = f"{triple}.35"  # Highest API in r28c, below the app's minSdk.
    prefix = cache / arch
    subprocess.run([
        zig, "build", "--system", deps, f"-Dtarget={target}", "-Doptimize=ReleaseSmall",
        "-Dsimd=false", "--prefix", prefix,
    ], cwd=source, check=True)

    crt = sysroot / "usr/lib" / triple / "35"
    include = sysroot / "usr/include"
    dest = output / abi
    dest.mkdir(parents=True, exist_ok=True)
    library = dest / "libgoblinvt.so"
    subprocess.run([
        zig, "cc", "-target", target, f"--sysroot={sysroot}", "-nostdlib",
        "-isystem", include / triple, "-isystem", include,
        "-I", prefix / "include", "-DGHOSTTY_STATIC", "-fPIC", "-O2", "-shared",
        "-Wl,-soname,libgoblinvt.so", "-Wl,-z,max-page-size=16384", "-Wl,-z,defs",
        crt / "crtbegin_so.o", app / "src/main/cpp/terminal.c",
        prefix / "lib/libghostty-vt.a", crt / "libc.so", crt / "libm.so", crt / "liblog.so",
        crt / "crtend_so.o", "-o", library,
    ], check=True)

    symbols = subprocess.check_output(["nm", "-D", library], text=True)
    for allocator in ("calloc", "free"):
        if f" U {allocator}@LIBC" not in symbols:
            raise SystemExit(f"{abi}: {allocator} did not resolve to Android libc")
