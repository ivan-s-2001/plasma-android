# Media3 FFmpeg audio decoder

Принят для playback 2026-11-16: `io.put:media3-ffmpeg-decoder:1.11.1+1`, Maven Central.
Исходники обёртки: https://github.com/putdotio/media3-ffmpeg-decoder/tree/1d9e66a310e8cac6d4cfa6f637ffa75fba7a3063 (tag `v1.11.1+1`).
Проверены LICENSE (Apache-2.0), NOTICE и публикационные/сборочные скрипты этого commit.

В AAR: четыре `libffmpegJNI.so` (arm64-v8a, armeabi-v7a, x86_64, x86), Java-классы Media3 1.11.1; minSdk 26, у Plasma TV 28.
Лицензии/NOTICE и `ffmpeg-build.txt` находятся в **classes.jar**, `META-INF/media3-ffmpeg-decoder/`; их копии сохранены рядом с этим файлом. Они также проверены в debug и minified unsigned release APK (assembleRelease с R8 прошла). FFmpeg LGPL-2.1-or-later, wrapper Apache-2.0. This software is based in part on the work of the Independent JPEG Group.

Соответствующие исходники и инструкции сборки/перелинковки:
https://repo.maven.apache.org/maven2/io/put/media3-ffmpeg-decoder/1.11.1+1/media3-ffmpeg-decoder-1.11.1+1-ffmpeg-source.tar.xz

SHA-256 проверенных загрузок:
- AAR: `4add5b75fc8bfe95d668a345861b3d75ce87bf25fb3618109be4c6e5036a3a10`
- ffmpeg-source.tar.xz: `0198a2e4acb18991679f054144e2ff045abf89f0d68d8a41588240240917a5f8`

Архив содержит модифицированный FFmpeg n7.1.5 (`3a0867c2bfda4a4d4309ca1a8cbdc6175e67f587`), JNI/сборочные скрипты Media3 (`8c6678b657ede1e7883fc164ef73ed483c7796c3`), LGPL patch и BUILD.txt. NDK 28.2.13676358. Проверены наличие исходников и инструкций; независимая пересборка и побитовое совпадение бинарников **не проверены** (NDK здесь не установлен). Upstream verify проверяет compiled sources/licenses, ABI, декодеры и публикацию; результат upstream не выдаётся за локальный запуск.

64-bit ELF LOAD alignment проверяется `readelf -lW`: 0x4000. Запрещено удалять notices packaging-excludes. Пользователь может собрать JNI по BUILD.txt и заменить `lib/<ABI>/libffmpegJNI.so` в APK, затем переподписать своей подписью и установить (для иной подписи потребуется удалить прежнюю установку, предварительно сохранив данные). Ограничений на модификацию и обратную разработку этих LGPL-частей не вводится. При распространении APK прикладывать этот каталог, доступные соответствующие исходники точной версии и инструкции замены; одна Maven-зависимость не закрывает всю релизную проверку лицензий A10.

Техническое основание выбора: версия совпадает с Media3, все четыре ABI, runtime-проверка FFmpeg AAC/AC3/EAC3/DTS на x86_64. Jellyfin имеет GPL-разрешение владельца, но последний найденный тег 1.9.0+1 не совпадает с нашим Media3 1.11.1; смешивать эти версии не требуется. Это технический выбор, не возобновление отменённого ограничения GPL.

FFmpeg собран только с аудиодекодерами. ExperimentalFfmpegVideoRenderer из classes.jar не регистрируется и не означает наличие HEVC/HDR-декодера.
