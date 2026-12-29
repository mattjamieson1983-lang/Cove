#!/usr/bin/env python3
"""Build the XML dependency wheels used by Streamlink with 16 KB ELF alignment."""

import argparse
import base64
import csv
import hashlib
from io import StringIO
import os
from pathlib import Path
import shutil
import subprocess
from urllib.request import urlopen
from zipfile import ZIP_DEFLATED, ZipFile


ROOT = Path(__file__).resolve().parent.parent
ABIS = {"arm64-v8a": "aarch64-linux-android", "x86_64": "x86_64-linux-android"}
SOURCES = {
    "libxml2": ("2.13.9", "a2c9ae7b770da34860050c309f903221c67830c86e4a7e760692b803df95143a"),
    "libxslt": ("1.1.43", "5a3d6b383ca5afc235b171118e90f5ff6aa27e9fea3303065231a6d403f0183a"),
}


def sources(work, name):
    version, expected = SOURCES[name]
    filename = f"{name}-{version}.tar.xz"
    archive = work / filename
    if not archive.exists():
        partial = archive.with_suffix(".part")
        base = ".".join(version.split(".")[:2])
        with urlopen(f"https://download.gnome.org/sources/{name}/{base}/{filename}", timeout=30) as source:
            with partial.open("wb") as output:
                shutil.copyfileobj(source, output)
        partial.replace(archive)
    with archive.open("rb") as stream:
        if hashlib.file_digest(stream, "sha256").hexdigest() != expected:
            raise ValueError(f"Unexpected SHA-256 for {filename}")
    # Verify and extract pinned source before running that source's build system.
    source = work / f"{name}-{version}"
    if not (source / "configure").exists():
        subprocess.run(["tar", "-xJf", archive, "-C", work], check=True)
    return source


def build(name, source, work, prefix, toolchain, target, jobs):
    build_dir = work / name
    build_dir.mkdir(parents=True, exist_ok=True)
    env = {**os.environ, "CC": str(toolchain / f"{target}29-clang"),
           "AR": str(toolchain / "llvm-ar"), "RANLIB": str(toolchain / "llvm-ranlib"),
           "STRIP": str(toolchain / "llvm-strip"), "CFLAGS": "-O2 -fPIC",
           "LDFLAGS": "-Wl,-z,max-page-size=16384 -Wl,-z,common-page-size=16384",
           "PKG_CONFIG_LIBDIR": str(prefix / "lib/pkgconfig")}
    if name == "libxml2":
        flags = ["--with-legacy", "--without-lzma", "--without-icu", "--without-readline"]
        names = ["libxml2"]
    else:
        flags = [f"--with-libxml-prefix={prefix}", "--without-crypto"]
        names = ["libxslt", "libexslt"]
    # Chaquopy's lxml extensions link against the unversioned Android SONAMEs.
    libtool = []
    for library in names:
        flags_for_library = "-no-undefined -avoid-version"
        for directory in (source, source / library):
            exports = directory / f"{library}.syms"
            if exports.is_file():
                flags_for_library += f" -Wl,--undefined-version,--version-script={exports}"
                break
        libtool.append(f"{library}_la_LDFLAGS={flags_for_library}")
    subprocess.run([source / "configure", f"--host={target}", f"--prefix={prefix}",
                    "--enable-shared", "--disable-static", "--without-python", *flags],
                   check=True, cwd=build_dir, env=env)
    subprocess.run(["make", f"-j{jobs}", *libtool], check=True, cwd=build_dir, env=env)
    subprocess.run(["make", "install", *libtool], check=True, cwd=build_dir, env=env)
    return names


def wheel(name, source, prefix, names, abi, output):
    version, _ = SOURCES[name]
    package = f"chaquopy_{name}"
    tag = f"py3-none-android_29_{abi.replace('-', '_')}"
    metadata = f"{package}-{version}.dist-info"
    path = output / f"{package}-{version}-{tag}.whl"
    entries = {f"chaquopy/lib/{library}.so": (prefix / "lib" / f"{library}.so").read_bytes()
               for library in names}
    dependency = f"Requires-Dist: chaquopy-libxml2 == {SOURCES['libxml2'][0]}\n" if name == "libxslt" else ""
    entries[f"{metadata}/METADATA"] = (
        f"Metadata-Version: 2.4\nName: chaquopy-{name}\nVersion: {version}\nLicense-File: Copyright\n"
        f"{dependency}\n").encode()
    entries[f"{metadata}/WHEEL"] = (
        f"Wheel-Version: 1.0\nGenerator: Cove\nRoot-Is-Purelib: false\nTag: {tag}\n").encode()
    entries[f"{metadata}/licenses/Copyright"] = (source / "Copyright").read_bytes()
    records = StringIO()
    rows = csv.writer(records, lineterminator="\n")
    with ZipFile(path.with_suffix(".tmp"), "w", ZIP_DEFLATED) as archive:
        for filename, data in entries.items():
            archive.writestr(filename, data)
            digest = base64.urlsafe_b64encode(hashlib.sha256(data).digest()).decode().rstrip("=")
            rows.writerow((filename, f"sha256={digest}", len(data)))
        rows.writerow((f"{metadata}/RECORD", "", ""))
        archive.writestr(f"{metadata}/RECORD", records.getvalue())
    path.with_suffix(".tmp").replace(path)
    print(path, flush=True)


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--ndk", type=Path, default=os.environ.get("ANDROID_NDK_HOME"))
    parser.add_argument("--abi", action="append", choices=ABIS)
    parser.add_argument("--work-dir", type=Path, default=ROOT / "build/streamlink-xml")
    parser.add_argument("--jobs", type=int, default=4)
    args = parser.parse_args()
    if args.ndk is None:
        parser.error("Set ANDROID_NDK_HOME or pass --ndk with the Android NDK r29 directory.")
    toolchain = args.ndk.resolve() / "toolchains/llvm/prebuilt/linux-x86_64/bin"
    work = args.work_dir.resolve()
    work.mkdir(parents=True, exist_ok=True)
    output = ROOT / "app/streamlink-wheels"
    output.mkdir(parents=True, exist_ok=True)
    trees = {name: sources(work, name) for name in SOURCES}
    for abi in args.abi or ABIS:
        target = ABIS[abi]
        abi_work = work / abi
        prefix = abi_work / "prefix"
        for name, source in trees.items():
            names = build(name, source, abi_work, prefix, toolchain, target, args.jobs)
            wheel(name, source, prefix, names, abi, output)


if __name__ == "__main__":
    main()
