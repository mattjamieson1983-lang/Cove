#!/usr/bin/env bash
# Build the two Android command-line tools used by yt-dlp.
set -euo pipefail

project="$(cd "$(dirname "${BASH_SOURCE[0]}")/.." && pwd)"
: "${ANDROID_NDK_HOME:?Set ANDROID_NDK_HOME to the Android NDK r29 directory}"
: "${COVE_FFMPEG_WORK:=$project/build/ffmpeg}"
mkdir -p "$COVE_FFMPEG_WORK"
work="$(cd "$COVE_FFMPEG_WORK" && pwd)"
version=8.1.4
digest=8155bdaf6640bfcec206d543a152832d1737a225eb64edf7d9e4f912f0f04bac
archive="$work/ffmpeg-$version.tar.xz"
if [[ ! -f "$archive" ]]; then
    curl --fail --location --silent --show-error "https://ffmpeg.org/releases/ffmpeg-$version.tar.xz" -o "$archive.partial"
    mv "$archive.partial" "$archive"
fi
printf '%s  %s\n' "$digest" "$archive" | sha256sum --check
src="$work/ffmpeg-$version"
if [[ ! -f "$src/configure" ]]; then
    tar -xJf "$archive" -C "$work"
fi

tools="$(cd "$ANDROID_NDK_HOME/toolchains/llvm/prebuilt/linux-x86_64/bin" && pwd)"
if (( $# == 0 )); then
    set -- arm64-v8a x86_64
fi
for abi in "$@"; do
    case "$abi" in
        arm64-v8a) arch=aarch64; target=aarch64-linux-android ;;
        x86_64) arch=x86_64; target=x86_64-linux-android ;;
        *) printf 'Unsupported ABI: %s\n' "$abi" >&2; exit 1 ;;
    esac
    build="$work/$abi"
    mkdir -p "$build"
    output="$project/app/src/main/jniLibs/$abi"
    mkdir -p "$output"
    (
        cd "$build"
        "$src/configure" \
            --target-os=android --arch="$arch" --enable-cross-compile \
            --cc="$tools/${target}29-clang" --ar="$tools/llvm-ar" \
            --nm="$tools/llvm-nm" --ranlib="$tools/llvm-ranlib" --strip="$tools/llvm-strip" \
            --enable-pic --extra-ldflags='-pie -Wl,-z,max-page-size=16384' \
            --disable-debug --disable-doc --disable-autodetect --disable-network \
            --disable-ffplay --disable-x86asm --disable-everything \
            --enable-protocol=file,pipe,crypto \
            --enable-demuxer=aac,ac3,eac3,flac,flv,matroska,mov,mp3,mpegts,ogg,wav \
            --enable-muxer=adts,flac,flv,ipod,matroska,mov,mp3,mp4,mpegts,ogg,opus,wav,webm \
            --enable-parser=aac,av1,flac,h264,hevc,mpegaudio,opus,vp8,vp9 \
            --enable-decoder=aac,ac3,alac,av1,eac3,flac,h264,hevc,mp3,opus,pcm_s16le,vorbis,vp8,vp9 \
            --enable-encoder=wrapped_avframe,pcm_s16le \
            --enable-bsf=aac_adtstoasc,av1_metadata,extract_extradata,h264_metadata,h264_mp4toannexb,hevc_mp4toannexb,setts,vp9_superframe \
            --enable-filter=anull,format,null,setpts,asetpts
        make -j"${COVE_FFMPEG_JOBS:-2}" ffmpeg ffprobe
        install -m 0755 ffmpeg "$output/libffmpeg.so"
        install -m 0755 ffprobe "$output/libffprobe.so"
    )
done
