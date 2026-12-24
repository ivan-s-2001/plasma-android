#!/usr/bin/env bash
# Rebuild the NextLib JNI with codec dimensions, linking the rebuilt FFmpeg libraries.
set -euo pipefail

here=$(cd "$(dirname "$0")" && pwd)
work=$(realpath "${1:?Usage: build-jni.sh WORKDIR ANDROID_NDK_ROOT OUTPUT_DIR NEXTLIB_AAR}")
ndk=$(realpath "${2:?}")
output=$(realpath "${3:?}")
aar=$(realpath "${4:?}")
toolchain="$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin"

commit=d774e7e6d65204d409dc679ab173c67030d4a7d4
source="$work/nextlib"
if [[ ! -d "$source/.git" ]]; then
    git clone --depth 1 --branch v1.11.1-0.18.0 https://github.com/anilbeesetti/nextlib.git "$source"
fi
[[ $(git -C "$source" rev-parse HEAD) == "$commit" ]]
if git -C "$source" apply --check "$here/video-context.patch" 2>/dev/null; then
    git -C "$source" apply "$here/video-context.patch"
else
    git -C "$source" apply --reverse --check "$here/video-context.patch"
fi
printf '%s  %s\n' 5895b62ddef43653894a16f8a705a5781c868443423ef02f7d226484da8c61a4 "$aar" | sha256sum --check
headers="$work/libass-headers"
mkdir -p "$headers/ass"
for header in ass.h ass_types.h; do
    if [[ ! -f "$headers/ass/$header" ]]; then
        curl --fail --location "https://raw.githubusercontent.com/libass/libass/0.17.5/libass/$header" -o "$headers/ass/$header"
    fi
done
(
    cd "$headers/ass"
    sha256sum --check <<'SUMS'
04582aa925d4ed2d1206f21915d382584e8b49c50a6b88419d4112f4f88d24da  ass.h
b3ac4ad4d655f4d90e5e8d05cc2868ce17e5ff89ef1fe76cabcc8f3093e6134b  ass_types.h
SUMS
)
for abi in arm64-v8a armeabi-v7a x86 x86_64; do
    case "$abi" in
        arm64-v8a) triple=aarch64-linux-android ;;
        armeabi-v7a) triple=armv7a-linux-androideabi ;;
        x86) triple=i686-linux-android ;;
        x86_64) triple=x86_64-linux-android ;;
    esac
    target="$work/build-$abi"
    unzip -p "$aar" "jni/$abi/libass.so" > "$target/libass.so"
    "$toolchain/${triple}28-clang++" \
        -std=c++17 -O2 -pipe -fPIC -shared -static-libstdc++ \
        -Wl,-soname,libmedia3ext.so,-z,max-page-size=16384 \
        -I"$work/ffmpeg-9.0.1" -I"$target/ffmpeg" -I"$headers" \
        "$source/media3ext/src/main/cpp/"*.cpp \
        -L"$output/$abi" -L"$target" \
        -lavcodec -lavutil -lswresample -lswscale -lass -llog -landroid -ljnigraphics -lz \
        -o "$output/$abi/libmedia3ext.so"
    "$toolchain/llvm-strip" "$output/$abi/libmedia3ext.so"
done
