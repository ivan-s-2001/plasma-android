# Plasma

[English](README.en.md) · **Русский**

![Plasma — каталог, плеер и управление с телефона](docs/readme/hero.png)

> **Plasma создана для работы без аккаунта Plasma и серверов проекта.** У TMDB, публичных серверов поиска, Google Drive, OneDrive и Яндекс Диска своя инфраструктура. Если разработка остановится, установленные копии смогут работать с доступными сервисами и вашей конфигурацией — своим JacRed или Jackett, встроенным движком или своим TorrServer, облачным хранилищем или сервером Plasma Sync.

**Нативный медиаклиент для Android TV и Google TV · Android 9+**

[**Скачать APK**](https://github.com/plasma-media/plasma-android/releases) · [Первый запуск](#первый-запуск)

## Возможности

- 🎙️ **Каталог TMDB** — находите фильмы и сериалы голосом, если ТВ поддерживает распознавание речи.
- 🔎 **Поиск раздач** — переключайте серверы JacRed и Jackett, фильтруйте по качеству и озвучке.
- 🎯 **Автовыбор раздачи** — нажмите «Смотреть», и Plasma подберёт вариант по вашим предпочтениям.
- ▶️ **Встроенный плеер** — смотрите во время загрузки и переключайте дорожки и субтитры.
- ✨ **HDR, Dolby Vision и AFR** — режим вывода зависит от файла и возможностей ТВ.
- ⏭️ **Следующая серия** — при включённом автовыборе плеер может найти её в другой раздаче.
- 🔖 **Продолжить просмотр** — вернитесь к сохранённой позиции, в том числе через Watch Next на совместимом лаунчере.
- 👥 **Свои профили** — история, избранное и рекомендации для каждого зрителя.
- ☁️ **Синхронизация** — переносите прогресс и избранное между устройствами.
- 📱 **Пульт с телефона** — ищите и запускайте видео в браузере в домашней сети.

![Главная с открытым меню, карточка фильма, демо-раздачи и плеер](docs/readme/screens-ru.jpg)

## Установка и обновления

1. Скачайте APK из [GitHub Releases](https://github.com/plasma-media/plasma-android/releases). Если архитектура неизвестна, выберите универсальный ARM APK.
2. Передайте файл на ТВ, откройте его и подтвердите установку.
3. Новые версии можно проверить и установить в **Настройки → О приложении**.

Для выпуска загрузите черновик командой `python3 tools/release.py --notes notes.md --draft`.
Команда `python3 tools/release.py --publish` делает черновик текущей `appVersion` публичным и затем отправляет подписанный фид обновлений в `plasma-media/services`. Путь к ключу фида задаётся через `PLASMA_SERVICES_KEY`.

## Первый запуск

1. Выберите язык и создайте профиль.
2. Выберите встроенный движок или укажите адрес своего TorrServer. Оставьте автоматический поиск раздач либо добавьте свой сервер.
3. Откройте фильм или серию и нажмите **Смотреть**. Для ручного выбора откройте **Другие раздачи**.

## FAQ

- **Почему у фильма нет раздач?** TMDB показывает каталог. Раздачи зависят от сервера поиска и фильтров.
- **Обязательна ли синхронизация?** Нет, история и избранное доступны локально.
- **Как подключить телефон?** Включите **Пульт с телефона** на ТВ и отсканируйте QR-код. Оба устройства должны быть в одной сети.

## Сборка

JDK 21 и Android SDK с `platforms;android-37.0`.

Команды Gradle запускать из папки `legacy/`.

```sh
./gradlew :app-tv:assembleDebug
```

[Документация проекта](docs/README.md)

## Лицензия

[GPL-3.0-or-later](LICENSE) · [Сторонние компоненты](THIRD_PARTY_NOTICES.md) · [Исходники нативных компонентов](legacy/third_party/SOURCES.md)

## Благодарности

- [LAMPA](https://github.com/yumata/lampa) — путь от каталога до серии.
- [TorrStream Android](https://github.com/cash94/TorrStream-Android) — ориентир и источник адаптаций для плеера.
- [TorrFrame](https://github.com/HolyMayhem/TorrFrame) — идеи нативного ТВ-клиента.
- [NuvioTV](https://github.com/NuvioMedia/NuvioTV) — главная и горизонтальные ряды.
- [Stremio](https://www.stremio.com/), [Kodi / Elementum](https://elementumorg.github.io/) и [CloudStream](https://github.com/recloudstream/cloudstream) — разные подходы к библиотеке и источникам.
- [Jellyfin Android TV](https://github.com/jellyfin/jellyfin-androidtv), [Wholphin](https://github.com/damontecres/Wholphin) и [Moonfin](https://github.com/mattsigal/Moonfin) — примеры ТВ-медиатек.
- [TorrServer](https://github.com/YouROK/TorrServer), [JacRed](https://github.com/jacred-fdb/jacred) и [Jackett](https://github.com/Jackett/Jackett) — внешний движок и серверы поиска.
- [nuvio-engine](https://github.com/NuvioMedia/nuvio-engine) — основа [встроенного движка Plasma](https://github.com/plasma-media/nuvio-engine).

Plasma не содержит и не предоставляет медиаконтент. Вы отвечаете за выбор источников.

[![TMDB](docs/readme/tmdb.png)](https://www.themoviedb.org/)

This product uses the TMDB API but is not endorsed or certified by TMDB.
