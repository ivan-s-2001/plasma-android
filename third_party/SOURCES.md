# Исходники и пересборка нативных компонентов

Проверено 2026-12-16; ссылки ниже отвечали HTTP 200. Наличие ссылок и рецептов не подтверждает независимую пересборку или полноту комплекта соответствующих исходников для распространения APK.

## media3-ffmpeg-decoder 1.11.1+1

- Лицензия обёртки Apache-2.0, FFmpeg LGPL-2.1-or-later. [Обёртка, commit 1d9e66a](https://github.com/putdotio/media3-ffmpeg-decoder/tree/1d9e66a310e8cac6d4cfa6f637ffa75fba7a3063); [FFmpeg n7.1.5, commit 3a0867c](https://github.com/FFmpeg/FFmpeg/tree/3a0867c2bfda4a4d4309ca1a8cbdc6175e67f587); [соответствующий архив исходников](https://repo.maven.apache.org/maven2/io/put/media3-ffmpeg-decoder/1.11.1+1/media3-ffmpeg-decoder-1.11.1+1-ffmpeg-source.tar.xz), SHA-256 `0198a2e4acb18991679f054144e2ff045abf89f0d68d8a41588240240917a5f8`.
- Пересборка: распаковать архив и выполнить `jni/build_ffmpeg.sh "$PWD" "$NDK" "$host" "$min_sdk" $(sed -n 's/^ffmpegDecoders=//p' gradle.properties)` из его корня; затем перелинковать JNI по `BUILD.txt` в архиве. NDK 28.2.13676358; замена `.so` и переподпись APK описаны в [README](media3-ffmpeg-decoder/README.md).
- Полные флаги по ABI — [ffmpeg-build.txt](media3-ffmpeg-decoder/ffmpeg-build.txt): `--disable-everything`, static, без `--enable-gpl` и `--enable-version3`; аудио vorbis, opus, flac, alac, pcm_mulaw, pcm_alaw, mp3, amrnb, amrwb, aac, ac3, eac3, dca, mlp, truehd. Патч поставщика `ffmpeg-lgpl-only.patch` уже применён в архиве; GPL-файлы удалены, изменения перечислены в [NOTICE](media3-ffmpeg-decoder/NOTICE). Патчи Plasma не установлены.

## nextlib-media3ext 1.11.1-0.18.0

- Обёртка GPL-3.0; пересобранный FFmpeg — LGPL-3.0, dav1d — BSD-2-Clause. [Nextlib, commit d774e7e](https://github.com/anilbeesetti/nextlib/tree/d774e7e6d65204d409dc679ab173c67030d4a7d4), [FFmpeg n9.0.1](https://github.com/FFmpeg/FFmpeg/tree/n9.0.1), [dav1d 1.5.4](https://github.com/videolan/dav1d/tree/1.5.4), [libass 0.17.5](https://github.com/libass/libass/tree/0.17.5).
- Пересборка: `third_party/nextlib-media3ext/build-codecs.sh "$WORK" "$NDK" "$OUT"`, затем `third_party/nextlib-media3ext/build-jni.sh "$WORK" "$NDK" "$OUT" "$NEXTLIB_AAR"`; входной AAR, зависимости, упаковка и ABI описаны в [README](nextlib-media3ext/README.md). Скрипт сохраняет `libass.so` из AAR. [Upstream setup.sh на теге v1.11.1-0.18.0](https://github.com/anilbeesetti/nextlib/blob/d774e7e6d65204d409dc679ab173c67030d4a7d4/ffmpeg/setup.sh) собирает libass как shared, зависимости — статически, и скачивает исходники релизными архивами (ссылки в командах ниже): [freetype 2.14.1](https://github.com/freetype/freetype/tree/VER-2-14-1), [fribidi 1.0.16](https://github.com/fribidi/fribidi/tree/v1.0.16), [harfbuzz 14.4.0](https://github.com/harfbuzz/harfbuzz/tree/14.4.0), [fontconfig 2.16.0](https://gitlab.freedesktop.org/fontconfig/fontconfig/-/tree/2.16.0), [expat 2.8.4](https://github.com/libexpat/libexpat/tree/R_2_8_4), [libunibreak 7.0](https://github.com/adah1972/libunibreak/tree/libunibreak_7_0). Сопоставление бинаря AAR с этими исходниками и независимая пересборка не подтверждены.
- До релиза приложить к GitHub Release рядом с APK исходные архивы этих библиотек — те самые, что скачивает upstream `setup.sh` (ссылки проверены, HTTP 200, 2026-12-16). Архивы по тегам не доказывают, что `libass.so` в AAR собран из них, поэтому одновременно проверить соответствие конкретному AAR (пересборка по README). Команды в чистом каталоге:

```sh
mkdir -p release-sources && cd release-sources
curl -fLO https://github.com/libass/libass/releases/download/0.17.5/libass-0.17.5.tar.xz
curl -fLO https://download.savannah.gnu.org/releases/freetype/freetype-2.14.1.tar.xz
curl -fLO https://github.com/fribidi/fribidi/releases/download/v1.0.16/fribidi-1.0.16.tar.xz
curl -fLO https://github.com/harfbuzz/harfbuzz/releases/download/14.4.0/harfbuzz-14.4.0.tar.xz
curl -fLO https://www.freedesktop.org/software/fontconfig/release/fontconfig-2.16.0.tar.xz
curl -fLO https://github.com/libexpat/libexpat/releases/download/R_2_8_4/expat-2.8.4.tar.xz
curl -fLO https://github.com/adah1972/libunibreak/releases/download/libunibreak_7_0/libunibreak-7.0.tar.gz
# try_signal (подмодуль libtorrent deps/try_signal) — archive GitHub подмодуль не содержит
git clone https://github.com/arvidn/try_signal.git try_signal-src
git -C try_signal-src archive --format=tar.gz --prefix=try_signal-105cce5/ -o ../try_signal-105cce5.tar.gz 105cce59972f925a33aa6b1c3109e4cd3caf583d
rm -rf try_signal-src
```

- [Флаги](nextlib-media3ext/build-codecs.sh): `--disable-everything --enable-version3 --enable-libdav1d`, shared, без `--enable-gpl`; список всех аудио-, видео- и субтитровых декодеров находится в массиве `decoders` скрипта. Наш [video-context.patch](nextlib-media3ext/video-context.patch) передаёт размеры кодеку; локальные Java/JNI-адаптации описаны в README.
- `ffmpeg-9.0.1-android.zip` — бинарный архив, не исходники: 20 `.so` для четырёх ABI, SHA-256 `3b3b804e81b8527cf6153429546cd3878763c8e1f952a1e244c3286a3bcbd193`.

## playback-compat и lib-decoder-av1 1.11.1

- Адаптации плеера GPL-3.0: [TorrStream v1.1.41, commit b7019a9](https://github.com/cash94/TorrStream-Android/tree/b7019a9a131de842bb8df1c43075f07f075e29c1), отдельная правка v1.1.43 [commit b82283e](https://github.com/cash94/TorrStream-Android/tree/b82283e91bd650401466d95b62709b6e280d0057). Изменения Plasma — адаптированные исходники приложения; см. [README](playback-compat/README.md) и заголовки файлов.
- AAR содержит Media3 1.11.1 Apache-2.0, [JNI commit 2482810](https://github.com/androidx/media/tree/24828101670d958a045d833e99997862ebfc5e9a), [dav1d 1.5.1](https://github.com/videolan/dav1d/tree/1.5.1) BSD-2-Clause и [cpu_features v0.10.1](https://github.com/google/cpu_features/tree/v0.10.1) Apache-2.0. Java — [Media3 1.11.1](https://github.com/androidx/media/tree/1.11.1).
- В checkout TorrStream указанного commit: `ANDROID_HOME="$ANDROID_SDK_ROOT" tools/av1-decoder/build.sh` по [рецепту](https://github.com/cash94/TorrStream-Android/blob/b7019a9a131de842bb8df1c43075f07f075e29c1/tools/av1-decoder/build.sh); NDK 26.1.10909125, CMake 3.22.1, JDK 17, Meson, Ninja, NASM. Скрипт заменяет JNI файлами указанного commit для P010; собственных патчей к AAR не установлено. Побитовое совпадение не проверено.

## nuvio-engine-android 0.1.9-plasma.1

- Движок GPL-3.0-or-later; [форк, commit 25eb119](https://github.com/plasma-media/nuvio-engine/tree/25eb1196bd3a98aa2ffeab31056338eedee40814), тег `v0.1.9-plasma.1`. Android: [libtorrent 2.0.16, commit 0a49da5](https://github.com/arvidn/libtorrent/tree/0a49da5d07a961b8f3e423a3a2ca83517ad8b37d) BSD-3-Clause, [OpenSSL 3.5.10](https://github.com/openssl/openssl/tree/openssl-3.5.10) Apache-2.0, [Boost 1.86.0](https://github.com/boostorg/boost/tree/boost-1.86.0) BSL-1.0, [try_signal, commit 105cce5](https://github.com/arvidn/try_signal/commit/105cce59972f925a33aa6b1c3109e4cd3caf583d): gitlink `deps/try_signal` в указанном commit libtorrent (проверено через GitHub API). Обычный архив GitHub не включает содержимое подмодуля; архив для релиза — команды выше.
- В чистом checkout форка с SDK/NDK и JDK 21: `NUVIO_ENGINE_VERSION=0.1.9-plasma.1 python3 scripts/build-android-aar.py --require-clean --all-cpus --jobs "$(nproc)" --min-free-gib 4 --output "$OUT" --work "$WORK"` по [release workflow](https://raw.githubusercontent.com/plasma-media/nuvio-engine/25eb1196bd3a98aa2ffeab31056338eedee40814/.github/workflows/release.yml). NDK 29.0.14206865, CMake 4.1.2; SHA-256 и четыре ABI — [README движка](../engine/embedded/README.md).
- Патчи форка: `cmake/patches/libtorrent-2.0.16-nuvio.patch` (интеграция, хранилище, поток и TLS), а также изменение генератора build-info OpenSSL; остальные изменения форка — в указанном commit. Воспроизводимость на независимом хосте не проверена.
