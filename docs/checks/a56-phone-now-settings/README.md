# A56: телефон — «Сейчас», «Моё», профиль на ТВ, «Настройки»

> **Архив.** Исторический документ от 2026-12-01. Не нормативен: действующие правила — [пульт телефона](../../15-phone-remote.md). Отменённые выводы перечислены в [11-decisions.md → Отменено](../../11-decisions.md#отменено).

Задача [A15-7](../../agents/tasks/A15-7.md). Проверено на mock (headless Chrome на хосте) и насквозь: Chrome → `adb forward` → сервер A51 → мост A52/A53 → приложение на эмуляторе `tv34`. TMDB, Jackett и TorrServer в сквозном прогоне — loopback-стенд внутри эмулятора, не настоящие сервисы.

## Что сделано

- `remote-web/src/screens/{now,mine,profile,settings}/`: экраны и логика без Solid под vitest.
- `remote-web/src/components/`: аватар, нижний лист, подтверждение, слежение за запуском (`preparation.ts`).
- «Сейчас»: плеер с перемоткой по отпусканию, дорожки, статистика, «Остановить» с `confirmed: true`, этапы подготовки, ошибка запуска, ручной выбор и внешний плеер.
- «Моё»: «Продолжить просмотр», избранное, история (удаление с подтверждением, отметка «просмотрено»), подгрузка страниц.
- Лист «Профиль на ТВ»: ПИН, отсчёт блокировки, `UNSUPPORTED`, закрытие при смене профиля на ТВ.
- «Настройки»: разделы и формы только из `settings.schema`, секрет только на запись, проверка TorrServer, вход в Google Диск; «Поиск раздач» — заглушка (A22).
- Несохранённый ввод живёт только в памяти: переживает потерю связи и перезапуск ТВ, удаляется при смене профиля и отзыве сессии.

## Решения координатора 2026-12-01

Сработало стоп-условие: схема A53 отдавала сырые коды вариантов и не давала данных макета. Принят вариант A:

1. Узкая правка `app-tv` без изменения протокола v1: подписи вариантов ru/en из строк приложения, `reco.resetAt` убран из схемы телефона, мост заполняет `episodeTitle` и `backdropUrl`.
2. Подпись раздела — статус раздела или подключения, иначе выбранные значения первых полей.
3. «Расширения» и «О приложении» не показываются; «Профили» открывает лист переключения.
4. **Отдельная задача:** управление профилями с телефона (`profiles.create`, `profiles.update`, `profiles.delete`, `profiles.clearPin`). Сейчас его не покрывает ни одна задача.

## Найдено сквозным прогоном и исправлено

| Дефект | Причина | Исправление |
| --- | --- | --- |
| После «Смотреть на ТВ» и выбора раздачи телефон не переходил на «Сейчас» (код A55) | эффект в `main.tsx` отменял запуск на **любое** событие ТВ; настоящий ТВ присылает `operation.progress` раньше ответа на `play.*` | эффект реагирует только на смену экрана или ревизии профиля; mock теперь шлёт событие до ответа — без правки `shoot.mjs` A55 падает, с ней 65/65 |
| Вместо названия на «Сейчас» — `tmdb:tv:…`, нет кадра | экран плеера не получает их при запуске с телефона | мост берёт название и backdrop из каталога (шире списка из решения 1: добавлено название) |

## Проверки

Прогоны 2026-12-01, из корня worktree. Node 24.15.0, pnpm 12.5.1, Vitest 5.1.2, JDK 21.0.13.1, Gradle 9.9.1.

| Команда | Код | Время | Результат |
| --- | --- | --- | --- |
| `pnpm --dir remote-web install --frozen-lockfile` | 0 | < 1 с | lockfile не менялся |
| `pnpm --dir remote-web test` | 0 | 11 с | 25 файлов, 361 тест |
| `pnpm --dir remote-web build` | 0 | < 1 с | `tsc` + `vite build` |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug :app-tv:assembleDebugAndroidTest --rerun-tasks` | 0 | 65 с | 187 задач выполнено; 791 тест, 0 падений, 4 skipped (live) |
| `node docs/checks/a56-phone-now-settings/shoot.mjs` | 0 | 61 с | 100 из 100, консоль чистая ([results.json](results.json)) |
| `node docs/checks/a56-phone-now-settings/compare.mjs` | 0 | 12 с | 61 элемент, вне ±4 pt — 0, максимум 2,0 pt ([compare.md](compare.md)) |
| копия `shoot.mjs` A55 (регресс) | 0 | 145 с | 65 из 65, консоль чистая |
| копия `compare.mjs` A55 (регресс) | 0 | 13 с | 51 элемент, вне допуска — 0 |
| `node docs/checks/a56-phone-now-settings/e2e.mjs` (`tv34`), итоговый прогон 1 | 1 | 47 с | 16 из 18: приложение на ТВ упало (см. ниже) |
| то же, прогон 2 на тех же APK после `pm clear` | 0 | 50 с | 42 из 42, в `logcat -b crash` пусто |
| то же после `git merge main` с A57 (новый сервер и экраны пульта на ТВ) | 0 | 43 с | 42 из 42, в `logcat -b crash` пусто |
| то же после последнего `git merge main` (`8d8e6ce`) | 0 | 42 с | 42 из 42, в `logcat -b crash` пусто ([e2e-results.json](e2e-results.json)) |

`git merge main` выполнен трижды: A57 (конфликты `strings.xml` — сохранены обе группы строк), решения о Plasma Sync, затем `8d8e6ce` (файл без видео, проба моста, `HttpCalls`). Gradle, probe и последний сквозной прогон — после третьего; веб-проверки — после второго, третий веб-код не менял. Падения по пути:

- Gradle после первого merge — код 1, 79 с: `HttpTransportTest` в `:remote:server`, пока `adb forward` занимал порт 8095; без forward прошло.
- `compare.mjs` — код 1: гонка удаления временного профиля Chrome в `browser.mjs`; добавлены повторы удаления.

### Сквозной прогон

Эмулятор `tv34` (API 34), `-avd tv34 -read-only -no-snapshot-save -no-window -port 5600`. Проверено на стороне ТВ: пароль сохранён и равен введённому на телефоне; пауза, перемотка, ±10 с, продолжение и «Стоп»; следующая серия; избранное и удаление из истории; неверный ПИН не меняет профиль, верный меняет. Значения пароля нет в DOM, хранилищах и консоли телефона, в ответах `settings.get`, `settings.schema`, снимке и `adb logcat -d`. Экран ТВ показывает пароль маской: [e2e-tv-password-set.png](e2e-tv-password-set.png) (переход по меню — вручную `adb shell input keyevent`).

Запуск: временный probe сам включает сервер, открывает сопряжение и поднимает стенд, ручных действий на ТВ не нужно. Экраны «Пульт с телефона» (A57) появились в `main` позже и этим прогоном не проверяются.

```sh
cp docs/checks/a56-phone-now-settings/RemotePhoneProbe.kt app-tv/src/androidTest/kotlin/app/plasmatv/tv/remote/
# в app-tv/src/androidTest/AndroidManifest.xml добавить instrumentation app.plasmatv.tv.remote.RemotePhoneProbe
./gradlew :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest
# установить оба APK; видео стенда (переход к следующей серии ждёт видеокадр):
ffmpeg -f lavfi -i testsrc=size=320x180:rate=10:duration=180 -f lavfi -i sine=frequency=330:duration=180:sample_rate=22050 -c:v libx264 -profile:v baseline -pix_fmt yuv420p -crf 34 -c:a aac -ac 1 -movflags +faststart -shortest a56-video.mp4
adb -s emulator-5600 push a56-video.mp4 /data/local/tmp/
adb -s emulator-5600 shell 'run-as app.plasmatv.tv.debug mkdir -p files && run-as app.plasmatv.tv.debug cp /data/local/tmp/a56-video.mp4 files/'
adb -s emulator-5600 forward tcp:8095 tcp:8095
adb -s emulator-5600 shell am instrument -w app.plasmatv.tv.debug.test/app.plasmatv.tv.remote.RemotePhoneProbe &
SERIAL=emulator-5600 node docs/checks/a56-phone-now-settings/e2e.mjs
adb -s emulator-5600 shell 'run-as app.plasmatv.tv.debug touch files/a56-done'
```

Перед прогоном — `adb shell pm clear app.plasmatv.tv.debug`.

### Падение приложения ТВ — найдено здесь, исправлено в `main`

В итоговом прогоне 1 (до последнего merge) процесс приложения завершился через секунду после старта фильма: `NetworkOnMainThreadException`, [стек](crash-httpcalls.txt): `OkHttpClient.execute` закрывал отменённый ответ на главном потоке. Изменения A56 этот путь не трогают, это гонка: из всех сквозных прогонов упал один. Тот же дефект исправлен в `main` отдельной задачей (`5ccb598`, [отчёт](../2026-12-01-A57-fixprobe.md)); после merge сквозной прогон и probe прошли без крашей.

### Прежние probe на `tv34`

После последнего merge, сборка с ключом TMDB, тот же эмулятор после сквозного прогона:

| Probe | Код | Время | Результат |
| --- | --- | --- | --- |
| `RemoteSettingsProbe` | 0 | 8 с | OK |
| `RemoteServerProbe` | 0 | 3 с | OK |
| `RemoteServerProbe -e mode bridge` | 0 | 3 с | OK |
| `RemoteBridgeProbe` | 0 | 48 с | OK целиком |

Результат `am instrument` определяется строкой probe, а не кодом выхода. Падения прогонов до последнего merge:

- `RemoteBridgeProbe` с ключом TMDB дважды падал: `:528` — главный экран успел записать в `reco_cache` настоящие данные `tmdb:tv:1` вместо фейка probe (запись `airing:tmdb:tv:1` с временем прогона); таймаут на замене плеера поверх истории фильма `910001`, оставленной `RemotePhoneProbe`. Изоляцию пробы исправил `5ccb598`.
- `RemoteSettingsProbe` один раз упал на сборке без ключа (`:151`, лишнее событие ревизии), причина не разобрана. Повторный запуск без очистки падает по построению (`:149`, значение уже записано).

## Экран → снимки → расхождения с макетом

Снимки mock — `<имя>.png`, рядом с макетом — `compare-<экран>.png` (макет слева). `--safe-top: 44px` имитирует статусную полосу макета.

| Экран | Снимки | Δ, pt | Видимые расхождения |
| --- | --- | --- | --- |
| Сейчас | [рядом](compare-now.png), [сериал](now-series.png), [фильм](now-movie.png), [пауза](now-paused.png), [перетаскивание](now-dragging.png), [дорожки](now-audio-sheet.png), [стоп](now-stop-confirm.png), [пусто](now-empty.png), [подготовка](now-preparing.png), [ошибка](now-launch-failed.png), [ручной выбор](now-manual.png), [нет связи](now-offline.png), [длинное, 360](now-long-360.png), [с ТВ](e2e-now-series.png) | 0 | В макете полоса буфера не согласована с «Буфер 42 с»; приложение рисует по данным. У фильма «следующая серия» недоступна. Этапы подготовки, ошибка и ручной выбор макета не имеют |
| Моё | [рядом](compare-mine.png), [избранное](mine.png), [история](mine-history.png), [действия](mine-history-actions.png), [удаление](mine-remove-confirm.png), [пусто](mine-empty.png), [ошибка](mine-error.png), [загрузка](mine-loading.png), [нет связи](mine-offline.png), [нет профиля](mine-no-profile.png), [длинные, 360](mine-long-360.png) | 0 | В «Истории» вместо шеврона кнопка действий (макета вкладки нет). В карточке сериала в избранном нет числа сезонов (нет в протоколе) |
| Профиль | [рядом](compare-profile.png), [лист](profile.png), [неверный ПИН](profile-pin-wrong.png), [блокировка](profile-pin-locked.png), [`UNSUPPORTED`](profile-unsupported.png), [сменён](profile-switched.png) | ≤ 2 | Подпись внизу ведёт на ТВ, а не в «Настройки → Профили» телефона. «Переключить» недоступна до четырёх цифр |
| Настройки | [рядом](compare-settings.png), [список](settings.png), [EN](settings-en.png), [360](settings-360-no-inset.png), [загрузка](settings-loading.png), [заглушка поиска](settings-search-stub.png), [воспроизведение](playback.png), [низ](playback-bottom.png), [интерфейс](interface.png), [каталог](catalog.png), [с ТВ](e2e-settings.png) | 0 | Состав и подписи — из схемы: есть «Каталог», нет «Расширений» и «О приложении»; «1080p · Дубляж, Многоголосый (ПМ)», «Заставка: Через 5 мин · Русский»; у «Поиска раздач» нет имени сервера (A22). Внизу сохранён выбор языка телефона. Выбор — системный список, макета форм нет |
| TorrServer | [рядом](compare-settings-torrserver.png), [ввод](torrserver.png), [без пароля](torrserver-unset.png), [задан](torrserver-secret-set.png), [замена](torrserver-replace.png), [очистка](torrserver-clear-confirm.png), [успех](torrserver-ok.png), [ошибка](torrserver-error.png), [нужен повторный ввод](torrserver-reentry.png), [отказ ТВ](torrserver-refused.png), [нет связи](torrserver-offline.png) | 0 | Адрес показан так, как хранит ТВ (`http://…/`). Настоящий `settings.test` не присылает версию и задержку (mock присылает) |
| Синхронизация | [раздел](sync.png), [код](sync-code.png), [не настроено](sync-unavailable.png) | — | Макета нет |

Поля схемы, которые форма не смогла отрисовать: нет. Типы `integer`, `decimal`, `json` в схеме ТВ не встречаются и проверены на фикстуре A50 (`render.test.ts`).

## Изменения вне каталогов A56

| Файл | Что и почему |
| --- | --- |
| `app-tv`: `SettingsRepository`, `RemoteSettingsHandler`, `ApplicationSettingsStore`, `SettingsValidation`, `strings.xml` (ru, en), `AppContainer.applicationContext` | подписи вариантов, без `reco.resetAt`; поле заставки названо «Заставка», как на ТВ |
| `app-tv`: `SettingsScreen.kt` | `screensaverLabel` и `VOICE_LANGUAGES` стали `internal` — тест сверяет с ними строки |
| `app-tv`: `RemoteBackendImpl`, `RemoteMapping`, `ActivePlaybackRegistry` | название, кадр, `episodeTitle`, `LibraryItem.backdropUrl` |
| `remote-web/src/main.tsx` | экраны и лист профиля подключены; исправлена отмена запуска |
| `components/{api,session,sheet,paths,format,Icon,Sheet,Header,ui.css}`, `style.css` | аддитивно: `confirmed`, `retryAfterMs`, учёт операций; лист убирает свою запись истории, если экран пересоздан; аватар открывает лист вместо `/settings/profile` |
| `screens/Placeholder.tsx` | удалена заглушка A54 |
| `remote-web/mock/` | `tv.ts` и сценарии `movie, series, prepare, prepfail, manual, secretset, noswitch, locked`; три профиля; событие запуска до ответа на `play.*` |
| `docs/15-phone-remote.md` | подписи вариантов, профили, данные моста |

## Не проверено и риски

- Android Chrome, iOS Safari (в частности, открывается ли клавиатура сама при выборе профиля с ПИН и вкладка входа Google), Google TV, 4K HDR → A02, не проверено. API 28 не запускался.
- Настоящие Google Диск, TMDB, Jackett, TorrServer сквозным сценарием не вызывались (приложение само обращалось к TMDB с ключом сборки); `sync.connect` проверен только на mock.
- Отзыв сессии и смена профиля с пульта ТВ во время открытого телефона насквозь не прогонялись (mock; отзыв — `RemoteServerProbe`).
- [Решение 2026-12-01](../../11-decisions.md#2026-12-01-владелец-сервер-plasma-sync--стек-транспорт-и-вход) допускает ввод пароля Plasma Sync с телефона: это часть A33, раздел «Синхронизация» телефона сейчас знает только Google Диск (контракт v1).
- Английская подпись субтитров взята из строк первого запуска ТВ («English, if no English audio»), хотя поведение следует языку профиля.
- Заданный `http`-прокси TMDB: картинки на телефоне блокирует CSP сервера (`img-src 'self' https:`), будут заглушки.
- В подготовке запуска причина отказа показана по коду ошибки: тексты ТВ — технические английские строки.
- Новые английские названия переводов (многоголосый, двухголосый, одноголосый, любительский) на ТВ не показываются; их стоит просмотреть владельцу.
