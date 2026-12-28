# aria2 in Cove

**Use aria2** in **Download options** enables aria2 1.37.0 for eligible direct audio and video files handled by yt-dlp over HTTP or HTTPS. Cove uses up to four connections for larger files and checks the device’s download storage budget as it transfers data. HLS, DASH, subtitles, and gallery-dl transfers use their usual downloaders. Cove bundles the native executable in the same APK. The option is off by default.

## Reproduce the APK inputs

Run `python3 tools/prepare-aria2.py` before assembling Cove. Pass `--abi arm64-v8a` for a phone-only build. The script verifies the SHA-256 digests of the 0.18.1 packages and extracts the ARM64 and x86-64 executables and supporting libraries. Android installs the executable from the APK’s native library directory. While it runs, Cove points it to a private directory with the matching libraries.

Cove uses only the native archive contents from these two Maven artifacts. The downloader bridge lives in Cove’s own source. [aria2c package](https://repo.maven.apache.org/maven2/io/github/junkfood02/youtubedl-android/aria2c/0.18.1/) · [Support package](https://repo.maven.apache.org/maven2/io/github/junkfood02/youtubedl-android/library/0.18.1/) · [Android packaging project](https://github.com/JunkFood02/youtubedl-android#aria2c)

## Native sources and licenses

aria2 is copyright Tatsuhiro Tsujikawa and contributors and is available under GPL version 2 or later. The source package for this library set is in the **Assets** section of the Cove release. The upstream source links and the pinned Termux build recipe tree are listed below. [Cove releases](https://github.com/mattjamieson1983-lang/Cove/releases) · [Termux build recipes and patches](https://github.com/termux/termux-packages/tree/824f6cede85d4cb87064beb66f0d3e2ba471398a/packages)

| Component | Version | Source |
| --- | --- | --- |
| aria2 | 1.37.0 | [aria2 releases](https://github.com/aria2/aria2/releases/tag/release-1.37.0) |
| GnuTLS | 3.8.10 | [GnuTLS source](https://www.gnupg.org/ftp/gcrypt/gnutls/v3.8/gnutls-3.8.10.tar.xz) |
| Nettle and Hogweed | 3.10.2 | [Nettle source](https://ftp.gnu.org/gnu/nettle/nettle-3.10.2.tar.gz) |
| GNU MP | 6.3.0 | [GMP source](https://ftp.gnu.org/gnu/gmp/gmp-6.3.0.tar.xz) |
| c-ares | 1.34.5 | [c-ares source](https://github.com/c-ares/c-ares/tree/v1.34.5) |
| libiconv | 1.18 | [libiconv source](https://ftp.gnu.org/gnu/libiconv/libiconv-1.18.tar.gz) |
| libidn2 | 2.3.8 | [libidn2 source](https://ftp.gnu.org/gnu/libidn/libidn2-2.3.8.tar.gz) |
| libunistring | 1.3 | [libunistring source](https://ftp.gnu.org/gnu/libunistring/libunistring-1.3.tar.xz) |
| libxml2 | 2.14.6 | [libxml2 source](https://download.gnome.org/sources/libxml2/2.14/libxml2-2.14.6.tar.xz) |
| zlib | 1.3.1 | [zlib source](https://github.com/madler/zlib/tree/v1.3.1) |
| Android support and wcwidth | 29 and 4 | [Android support source](https://github.com/termux/libandroid-support/tree/v29) · [wcwidth source](https://github.com/termux/wcwidth/tree/v4) |
| libc++ | Android NDK r28c | [Android LLVM sources](https://android.googlesource.com/toolchain/llvm-project/+/97a699bf4812a18fb657c2779f5296a4ab2694d2/libcxx/) |

The license texts are bundled in `assets/aria2-licenses`. [Read the license notices](../app/src/main/assets/aria2-licenses)
