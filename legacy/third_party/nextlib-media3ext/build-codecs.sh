#!/usr/bin/env bash
# Rebuild the FFmpeg shared libraries loaded by the pinned NextLib JNI.
set -euo pipefail

work=${1:?Usage: build-codecs.sh WORKDIR ANDROID_NDK_ROOT OUTPUT_DIR [ABI]}
ndk=${2:?}
out=${3:?}
abis=(arm64-v8a armeabi-v7a x86 x86_64)
if [[ $# == 4 ]]; then abis=("$4"); fi
mkdir -p "$work" "$out"
work=$(realpath "$work")
out=$(realpath "$out")
toolchain=$(realpath "$ndk/toolchains/llvm/prebuilt/linux-x86_64/bin")
jobs=${PLASMA_CODEC_JOBS:-4}

ffmpeg_archive=ffmpeg-9.0.1.tar.gz
dav1d_archive=dav1d-1.5.4.tar.gz
download() {
    local file=$1 url=$2 checksum=$3
    [[ -f "$work/$file" ]] || curl --fail --location --retry 3 "$url" -o "$work/$file"
    printf '%s  %s\n' "$checksum" "$work/$file" | sha256sum --check
}
download "$ffmpeg_archive" "https://ffmpeg.org/releases/$ffmpeg_archive" \
    657dbf258cce6c0681714b6e40b8ca69e988c67ecfc2f7aab47574e6ebaceb38
download "$dav1d_archive" "https://code.videolan.org/videolan/dav1d/-/archive/1.5.4/$dav1d_archive" \
    a1d5b63d2d38ec9bd03acf643caa51fa22edd1e89c5a109c4807717216bbec07
for source in "$ffmpeg_archive" "$dav1d_archive"; do
    [[ -d "$work/${source%.tar.gz}" ]] || tar -xzf "$work/$source" -C "$work"
done

decoders=(
    vorbis opus flac alac pcm_mulaw pcm_alaw mp3 amrnb amrwb aac ac3 eac3 dca mlp truehd
    h264 hevc mpeg2video mpegvideo vp8 vp9 libdav1d pgssub dvdsub dvbsub
    mpeg4 h263 msmpeg4v1 msmpeg4v2 msmpeg4v3 vc1 wmv3 mpeg1video mjpeg
)
for abi in "${abis[@]}"; do
    asm=()
    case "$abi" in
        arm64-v8a) triple=aarch64-linux-android; arch=aarch64; cpu=armv8-a; family=aarch64 ;;
        armeabi-v7a) triple=armv7a-linux-androideabi; arch=arm; cpu=armv7-a; family=arm ;;
        x86) triple=i686-linux-android; arch=x86; cpu=i686; family=x86; asm=(--disable-asm) ;;
        x86_64) triple=x86_64-linux-android; arch=x86_64; cpu=x86-64; family=x86_64 ;;
        *) printf 'Unsupported ABI %s\n' "$abi" >&2; exit 1 ;;
    esac
    abi_dir="$work/build-$abi"
    prefix="$abi_dir/dav1d-install"
    mkdir -p "$abi_dir/ffmpeg"
    cat > "$abi_dir/cross.ini" <<CROSS
[binaries]
c = '$toolchain/${triple}28-clang'
ar = '$toolchain/llvm-ar'
strip = '$toolchain/llvm-strip'
nasm = '$(command -v nasm)'
[properties]
needs_exe_wrapper = true
[host_machine]
system = 'android'
cpu_family = '$family'
cpu = '$cpu'
endian = 'little'
CROSS
    if [[ ! -f "$prefix/lib/libdav1d.a" ]]; then
        meson setup "$abi_dir/dav1d" "$work/dav1d-1.5.4" --cross-file "$abi_dir/cross.ini" \
            --prefix "$prefix" --libdir lib --buildtype release --default-library static \
            -Db_staticpic=true -Denable_tests=false -Denable_tools=false -Denable_examples=false
        ninja -C "$abi_dir/dav1d" -j "$jobs" install
    fi
    (
        cd "$abi_dir/ffmpeg"
        PKG_CONFIG_PATH= PKG_CONFIG_LIBDIR="$prefix/lib/pkgconfig" "$work/ffmpeg-9.0.1/configure" \
            --enable-cross-compile --target-os=android --arch="$arch" --cpu="$cpu" \
            --cc="$toolchain/${triple}28-clang" --cxx="$toolchain/${triple}28-clang++" \
            --ar="$toolchain/llvm-ar" --nm="$toolchain/llvm-nm" --ranlib="$toolchain/llvm-ranlib" \
            --strip="$toolchain/llvm-strip" --x86asmexe="$(command -v nasm)" \
            --extra-cflags="-O3 -fPIC" --extra-ldflags="-Wl,-z,max-page-size=16384" \
            --pkg-config-flags=--static --enable-shared --disable-static --disable-symver \
            --disable-doc --disable-programs --disable-debug --disable-autodetect --disable-everything \
            --disable-avdevice --disable-avformat --disable-avfilter --disable-network \
            --enable-version3 --enable-swresample --enable-swscale --enable-libdav1d \
            "${asm[@]}" --enable-decoder="$(IFS=,; echo "${decoders[*]}")"
        make -j "$jobs"
        mkdir -p "$out/$abi"
        for lib in avcodec avutil swresample swscale; do
            "$toolchain/llvm-strip" -o "$out/$abi/lib$lib.so" "lib$lib/lib$lib.so"
        done
        cp ffbuild/config.log "$abi_dir/config.log"
    )
done
