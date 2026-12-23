# Plasma

**English** · [Русский](README.md)

![Plasma — catalog, player and phone remote](docs/readme/hero.png)

> **Plasma is built to run without a Plasma account or project-hosted servers.** TMDB, public search servers, Google Drive, OneDrive and Yandex Disk run on their own infrastructure. If development stops, installed copies can keep working with available services and your own setup, including JacRed or Jackett, the built-in engine or your TorrServer, and cloud storage or your Plasma Sync server.

**Native media client for Android TV and Google TV · Android 9+**

[**Download the APK**](https://github.com/plasma-media/plasma-android/releases) · [First launch](#first-launch)

## Features

- 🎙️ **TMDB catalog** — find movies and series by voice when your TV supports speech recognition.
- 🔎 **Release search** — switch JacRed or Jackett servers and filter by quality and audio.
- 🎯 **Automatic release selection** — press Watch and let Plasma pick a release using your preferences.
- ▶️ **Built-in player** — play while downloading and switch audio tracks or subtitles.
- ✨ **HDR, Dolby Vision and AFR** — output depends on your file and TV.
- ⏭️ **Next episode** — with automatic selection on, the player can find it in another release.
- 🔖 **Continue watching** — return to your saved position, including through Watch Next on compatible launchers.
- 👥 **Personal profiles** — history, favorites and recommendations for each viewer.
- ☁️ **Sync** — carry progress and favorites across devices.
- 📱 **Phone remote** — find and start videos in your browser on the home network.

![Home with its menu open, movie details, sample releases and the player](docs/readme/screens-en.jpg)

## Installation and updates

1. Download the APK from [GitHub Releases](https://github.com/plasma-media/plasma-android/releases). Choose the universal ARM APK if you are unsure of the architecture.
2. Transfer it to your TV, open it and confirm installation.
3. Check for and install updates under **Settings → About**.

## First launch

1. Choose a language and create a profile.
2. Choose the built-in engine or enter your TorrServer address. Keep automatic release search or add your own server.
3. Open a movie or an episode and select **Watch**. Choose **Other releases** to pick a source yourself.

## FAQ

- **Why are there no releases for a movie?** TMDB supplies the catalog. Releases depend on the search server and your filters.
- **Do I need sync?** No, history and favorites are available locally.
- **How do I connect my phone?** Enable **Phone remote** on your TV and scan the QR code. Keep both devices on the same network.

## Building

JDK 21 and the Android SDK with `platforms;android-37.0`.

Run Gradle commands from the `legacy/` folder.

```sh
./gradlew :app-tv:assembleDebug
```

[Project documentation](docs/README.md)

## License

[GPL-3.0-or-later](LICENSE) · [Third-party components](THIRD_PARTY_NOTICES.md) · [Native component sources](legacy/third_party/SOURCES.md)

## Acknowledgments

- [LAMPA](https://github.com/yumata/lampa) — the flow from browsing to choosing an episode.
- [TorrStream Android](https://github.com/cash94/TorrStream-Android) — playback reference and source of player adaptations.
- [TorrFrame](https://github.com/HolyMayhem/TorrFrame) — ideas for a native TV client.
- [NuvioTV](https://github.com/NuvioMedia/NuvioTV) — home screen and horizontal rows.
- [Stremio](https://www.stremio.com/), [Kodi / Elementum](https://elementumorg.github.io/) and [CloudStream](https://github.com/recloudstream/cloudstream) — approaches to libraries and sources.
- [Jellyfin Android TV](https://github.com/jellyfin/jellyfin-androidtv), [Wholphin](https://github.com/damontecres/Wholphin) and [Moonfin](https://github.com/mattsigal/Moonfin) — TV media library references.
- [TorrServer](https://github.com/YouROK/TorrServer), [JacRed](https://github.com/jacred-fdb/jacred) and [Jackett](https://github.com/Jackett/Jackett) — external engine and search servers.
- [nuvio-engine](https://github.com/NuvioMedia/nuvio-engine) — the basis for [Plasma's built-in engine](https://github.com/plasma-media/nuvio-engine).

Plasma does not contain or provide media. You are responsible for the sources you choose.

[![TMDB](docs/readme/tmdb.png)](https://www.themoviedb.org/)

This product uses the TMDB API but is not endorsed or certified by TMDB.
