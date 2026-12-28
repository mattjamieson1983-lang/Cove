#!/usr/bin/env python3
"""Prepare the native files from JunkFood02's aria2c 0.18.1 Android distribution."""
import argparse
import hashlib
from io import BytesIO
from pathlib import Path
import shutil
import tempfile
from urllib.request import urlopen
from zipfile import ZIP_DEFLATED, ZipFile, ZipInfo

REPOSITORY = "https://repo.maven.apache.org/maven2/io/github/junkfood02/youtubedl-android"
VERSION = "0.18.1"
PACKAGES = {
    "aria2c": "1dc1fff42d18b42ba9a60a5688530d7f14dda8bf9450178b18ccd84a1bff4311",
    "library": "579b5fb480892b1abc2b218c2089699d52759cc8d7ba256bf876453f0365faef",
}
ABIS = ("arm64-v8a", "x86_64")
ARIA_LIBRARIES = {
    "libcares.so": "libcares.so",
    "libc++_shared.so": "libc++_shared.so",
    "libgmp.so": "libgmp.so",
    "libgnutls.so": "libgnutls.so",
    "libhogweed.so.6": "libhogweed.so.6.11",
    "libiconv.so": "libiconv.so",
    "libidn2.so": "libidn2.so",
    "libnettle.so.8": "libnettle.so.8.11",
    "libunistring.so": "libunistring.so",
    "libxml2.so.16": "libxml2.so.16.0.6",
}
SUPPORT_LIBRARIES = {
    "libandroid-support.so": "libandroid-support.so",
    "libz.so.1": "libz.so.1.3.1",
}


def digest(path):
    with path.open("rb") as stream:
        return hashlib.file_digest(stream, "sha256").hexdigest()


def verified_aar(cache, package):
    path = cache / f"{package}-{VERSION}.aar"
    if not path.exists():
        url = f"{REPOSITORY}/{package}/{VERSION}/{path.name}"
        with urlopen(url, timeout=90) as response, path.open("wb") as output:
            shutil.copyfileobj(response, output)
    if digest(path) != PACKAGES[package]:
        raise SystemExit(f"SHA-256 mismatch for {path}. Remove the cached archive and retry.")
    return path


def prepare(cache, target, abis):
    with ZipFile(verified_aar(cache, "aria2c")) as aria, ZipFile(verified_aar(cache, "library")) as support:
        for abi in abis:
            output = target / abi
            output.mkdir(parents=True, exist_ok=True)
            prefix = f"jni/{abi}/"
            executable = output / "libaria2c.so"
            executable.write_bytes(aria.read(prefix + executable.name))
            executable.chmod(0o755)
            # Materialize the SONAME aliases as files, using the matching binaries.
            # Only the libraries used by aria2 are shipped, including two shims
            # from the companion package.
            with (
                ZipFile(BytesIO(aria.read(prefix + "libaria2c.zip.so"))) as dependencies,
                ZipFile(BytesIO(support.read(prefix + "libpython.zip.so"))) as shims,
                ZipFile(output / "libcove_aria2_deps.so", "w", ZIP_DEFLATED, compresslevel=9) as bundle,
            ):
                for archive, files in ((dependencies, ARIA_LIBRARIES), (shims, SUPPORT_LIBRARIES)):
                    for name, entry in files.items():
                        bundle.writestr(ZipInfo(name), archive.read("usr/lib/" + entry),
                                        compress_type=ZIP_DEFLATED, compresslevel=9)
            print(f"Prepared aria2 for {abi} in {output}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--abi", choices=ABIS, action="append", help="Prepare only the selected ABI.")
    parser.add_argument("--cache-dir", type=Path, help="Reuse these verified Maven archives.")
    args = parser.parse_args()
    target = Path(__file__).resolve().parents[1] / "app/src/main/jniLibs"
    if args.cache_dir:
        args.cache_dir.mkdir(parents=True, exist_ok=True)
        prepare(args.cache_dir, target, args.abi or ABIS)
    else:
        with tempfile.TemporaryDirectory(prefix="cove-aria2-") as cache:
            prepare(Path(cache), target, args.abi or ABIS)


if __name__ == "__main__":
    main()
