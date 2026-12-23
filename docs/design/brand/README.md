# Plasma TV — бренд-ассеты

> **Цель:** описать бренд-ассеты и их подключение.
> **Статус:** действует
> **Обновлено:** 2026-12-23 · **Решения:** 2026-11-17, 2026-12-23
> **Связанные:** [дизайн-система](../18-design-system.md), [дизайн-пакет](../README.md)

Пути от корня репозитория: `docs/design/brand/svg/` — SVG-исходники, `docs/design/brand/png/` — PNG-версии, `docs/design/brand/android/res/` — Android-ресурсы, `docs/design/brand/store/` — материалы магазина. Пути ниже относительны к `docs/design/brand/`; пути ресурсов в таблице — к `android/res/`, кроме `store/` и `svg/`.

Бренд Plasma 2.0 — в [v2/](v2/README.md) (решение 2026-12-23); этот документ описывает бренд 1.x.

Знак: строчная «p», в чаше которой вырезан play-треугольник. В логотипе знак служит первой буквой: «[p]lasma».
Шрифт словесного знака — Inter Display Bold (SIL OFL 1.1), переведён в кривые; шрифт в приложение для логотипа не нужен.

## Подключение в app-tv (и будущем телефонном приложении)

1. Скопировать `docs/design/brand/android/res/*` в `legacy/app-tv/src/main/res/` (пути от корня репозитория).
2. AndroidManifest `<application>`:
   ```xml
   android:icon="@mipmap/ic_launcher"
   android:roundIcon="@mipmap/ic_launcher_round"
   android:banner="@drawable/tv_banner"
   ```
3. Splash (androidx.core:core-splashscreen, minSdk 28):
   `windowSplashScreenBackground=@color/plasma_splash_background`,
   `windowSplashScreenAnimatedIcon=@drawable/ic_launcher_foreground`.
4. Логотип в rail: `@drawable/ic_plasma_mark` (градиент) или `ic_plasma_mark_mono` (tint).

| Файл | Назначение |
| --- | --- |
| `mipmap-anydpi-v26/ic_launcher(_round).xml` | Adaptive icon (телефон, Google TV), с monochrome-слоем для тематических иконок Android 13+ |
| `drawable/ic_launcher_{foreground,background,monochrome}.xml` | Слои 108×108 dp, знак в safe zone 66 dp |
| `drawable-xhdpi/tv_banner.png` | Баннер лаунчера Android TV, 320×180 dp (640×360 px) |
| `store/playstore-icon-512.png` | Иконка магазина/релизной страницы |
| `store/tv-banner-1280x720.png` | Баннер для страницы релиза/Google Play TV |
| `svg/*` | Исходники: знак, логотипы (цвет/моно/на чёрном), иконки в масках |

Цвета: фон `#0A0A0F`, градиент знака `#9B5CFF → #FF4D9D` (снизу-слева вверх-вправо). Градиент — только для знака; в UI акцент сплошной `#A46BFF`.

## Открытые вопросы

Нет.
