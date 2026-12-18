# nextlib-media3ext — программное видео (эксперимент A09)

Подключён 2026-11-17 как **экспериментальный** программный видеодекодер: `io.github.anilbeesetti:nextlib-media3ext:1.11.1-0.18.0`, Maven Central.
Исходники: https://github.com/anilbeesetti/nextlib/tree/v1.11.1-0.18.0 (commit `d774e7e6d65204d409dc679ab173c67030d4a7d4`). Лицензия GPL-3.0 (POM, `LICENSE` рядом, FFmpeg собран с `--enable-version3`). GPLv3 разрешена решением владельца.

SHA-256 AAR: `5895b62ddef43653894a16f8a705a5781c868443423ef02f7d226484da8c61a4`.

Состав AAR: четыре ABI (arm64-v8a, armeabi-v7a, x86, x86_64); на ABI `libmedia3ext.so`, `libavcodec.so`, `libavutil.so`, `libswresample.so`, `libswscale.so`, `libass.so` (≈10.2 МБ arm64, ≈9.2 МБ armv7). `libass.so` — обязательная зависимость `libmedia3ext.so` (DT_NEEDED), удалить нельзя. 64-bit LOAD alignment 0x4000. Consumer ProGuard сохраняет native-методы и `VideoDecoderOutputBuffer`; minified release (R8) собирается.

Сборочный скрипт `ffmpeg/setup.sh` этого тега: FFmpeg `9.0.1` (runtime сообщает `Lavc63.1.101`), dav1d 1.5.4, libass 0.17.5 и его зависимости (freetype, fribidi, harfbuzz, fontconfig, expat). Декодеры: vorbis opus flac alac pcm_mulaw pcm_alaw mp3 amrnb amrwb aac ac3 eac3 dca mlp truehd h264 hevc mpeg2video mpegvideo vp8 vp9 libdav1d.

Используется **только** `FfmpegVideoRenderer`. Приоритет над MediaCodec даётся MPEG-4 Part 2 с SD-разрешением, для остальных форматов используется аппаратный приоритет (см. `PlaybackRenderers.kt`). Аудио/субтитровые рендереры nextlib не регистрируются: аудио остаётся на `io.put:media3-ffmpeg-decoder` (решение владельца 2026-11-17: два независимых FFmpeg). Коллизий имён `.so` нет: io.put — статичный `libffmpegJNI.so`.

Вывод на Surface — CPU-конвертация swscale в RGBA_8888: HDR-метаданные теряются, tone mapping нет.

Не сделано: независимая пересборка и побитовое сравнение бинарников (NDK не установлен); архив соответствующих исходников точных версий для распространения APK (GPL требует их предоставления) — до A10 подготовить и приложить вместе с этим каталогом.

## Пересборка видео для A09

Из закреплённого AAR остаётся `libass.so`. Сборка заменяет четыре FFmpeg-библиотеки (`libavcodec`, `libavutil`, `libswresample`, `libswscale`) и `libmedia3ext.so` на каждый ABI. Локальные Java и JNI передают размеры кадра и codec private data для DivX 3 и VC-1/WMV3. Стоковый FFmpeg AAR не регистрировал MPEG-4 Part 2, VC-1 и MJPEG. Декодеры звука из AAR nextlib по-прежнему не регистрируются в плеере.

- Исходники FFmpeg 9.0.1 и dav1d 1.5.4 проверяются SHA-256 в [build-codecs.sh](build-codecs.sh). NDK r28b (Linux x86_64), Min API 28, NASM, Meson 1.11.1, Ninja, Make, pkg-config. FFmpeg собран с `--enable-version3` без `--enable-gpl` (LGPLv3). `LOAD` alignment 16 КиБ.
- `ffmpeg-9.0.1-android.zip` SHA-256 `3b3b804e81b8527cf6153429546cd3878763c8e1f952a1e244c3286a3bcbd193`. ABI: armeabi-v7a, arm64-v8a, x86, x86_64. В debug присутствуют все четыре ABI, в release только ARM.
- Воспроизведение сборки: `build-codecs.sh /tmp/plasma-codecs "$NDK" /tmp/plasma-codecs/rebuilt`. Затем `build-jni.sh /tmp/plasma-codecs "$NDK" /tmp/plasma-codecs/rebuilt "$NEXTLIB_AAR"`, где `NEXTLIB_AAR` — исходный Maven AAR с SHA-256, указанным выше. Упаковать каждый файл из `rebuilt/<abi>/*.so` в ZIP с путём `jni/<abi>/<имя>`. В AAR проверяются наличие ровно 20 замен и удаление старых классов `FfmpegLibrary`, его загрузчика и `FfmpegVideoDecoder`. Побитовое сравнение на другом хосте не проводилось.
