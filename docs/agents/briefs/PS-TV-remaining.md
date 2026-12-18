# Plasma Sync на ТВ: остаток после PS-T1/PS-T2

Дата: 2026-12-07. Срез: merge `2a479c2` входит в текущий HEAD `3bea5ad`.
План T3–T5 и зависимости: `docs/research/plasma-sync-server.md:278–284`.
Ниже предложения задач, а не новые статусы реализации.

## T3 — интеграция приложения

- Уже есть: провайдер, Keystore vault, Room-курсор, discovery, фабрика `plasma-sync`, контроллер и запуск восстановления: `app-tv/src/main/kotlin/app/plasmatv/tv/di/AppContainer.kt:137–147,171–180`.
- Контроллер открывает маршрут по `serverId`, выполняет login/connect/confirm, pause, signOut и сброс grant при изменении адреса: `app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/PlasmaSyncController.kt:15–47`. У провайдера есть проверка сервера, login, список и отзыв устройств: `providers/sync/plasma-sync/src/main/kotlin/app/plasmatv/providers/sync/plasmasync/PlasmaSyncProvider.kt:42–58,73–83`.
- Телефон уже вызывает login; если нужен выбор набора, возвращается `CONFIRMATION_REQUIRED`: `app-tv/src/main/kotlin/app/plasmatv/tv/remote/settings/ApplicationSettingsStore.kt:45–56`. Завершение выбора на ТВ относится к T4 ниже.
- Доказательства прежних проверок: `docs/agents/reports/FIX-PS-T2.md:44–51`; ревью запускало Android probe с login и восстановлением Keystore: `docs/agents/reviews/REV-PS-T2.md:185–191`.
- Оставшееся: повторно подтвердить интеграцию на актуальном HEAD вместе с T4; отдельную повторную реализацию фабрики и контроллера план не требует (`docs/research/plasma-sync-server.md:240,280`). Строка A33 называет PS-T1/T2 работой в процессе, а историческая строка утверждает отсутствие кода в main: `docs/10-roadmap.md:97,240`; это расходится с кодом выше.

**Предложение контракта T3:** цель — принять существующую интеграцию и закрыть обнаруженные при проверке пробелы; файлы — перечисленные `AppContainer.kt`, `PlasmaSyncController.kt`, тесты `app-tv` и `providers/sync/plasma-sync` по результатам проверки, статус — `docs/10-roadmap.md`. Приёмка: `./gradlew test`, `./gradlew :app-tv:assembleDebug`; восстановление маршрута, login, адрес и выбор без потери локальных данных проверены адресными тестами (`docs/research/plasma-sync-server.md:240,255,280`).

## T4 — настройки и первый запуск

- Уже есть Google-сценарий настроек и выбор данных: `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SyncSettings.kt:173–195,219–225`. В онбординге есть карточка своего сервера, но она отключена; Google-выбор реализован отдельно: `app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingSync.kt:105–123,142–154,175–185`.
- Нет TV-панели Plasma Sync и строки провайдера в существующем UI настроек: список добавления содержит Google, OneDrive и Яндекс (`app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SyncSettings.kt:192–195`); отсутствие строки также зафиксировано в `docs/agents/reviews/REV-PS-T2.md:189–191`.
- Требуются discovery с ручным адресом, пароль, имя устройства, проверка, подключение, детали и отзыв устройств, а также открытие этой панели из онбординга: `docs/research/plasma-sync-server.md:252–256`. Проверка до входа не раскрывает число устройств (`docs/research/plasma-sync-server.md:256`).
- Макет устарел: `docs/design/design/screens/settings-sync-server.html:34` показывает токен из веб-панели и число устройств до подключения; действующий парольный вход и отмена кодов закреплены в `docs/11-decisions.md:54–62,340`. DS 8.12/8.13 также описывает «Скоро» и токен (`docs/design/18-design-system.md:414–420,423–428`), тогда как актуальная спецификация задаёт парольный сценарий.

**Предложение контракта T4:** цель — общий доступный с пульта ТВ поток настроек и онбординга; файлы — `app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SyncSettings.kt`, `app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingSync.kt`, подключающие экраны и ресурсы, `docs/design/design/screens/settings-sync-server.html`, `docs/design/18-design-system.md`, тесты и при необходимости токены `ui/design`. Приёмка — все поля, обнаружение и ручной адрес, ошибки, повторный вход, устройства/отзыв, оба направления выбора и отмена; `tv34`: снимок против актуального макета ±4 dp, фокус на каждом шаге и длинное русское имя (`docs/research/plasma-sync-server.md:256,281`).

## Выбор данных с обеих сторон

- Продуктовая спецификация прямо требует один выбор набора при наличии данных с обеих сторон (`docs/14-sync.md:128–133`); последствия замены каждой стороны определены в `docs/14-sync.md:54–56`. Общий механизм возвращает `DatasetChoice`, когда автоматическое присоединение неприменимо (`docs/22-sync-contract.md:94`); контроллер Plasma уже предоставляет `confirm(choice, useServer)` (`app-tv/src/main/kotlin/app/plasmatv/tv/data/sync/PlasmaSyncController.kt:21–35`).
- В TV-коде существует диалог только для Google с двумя вариантами и датами (`app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SyncSettings.kt:219–225`); телефон при необходимости выбора сообщает ошибку подтверждения (`app-tv/src/main/kotlin/app/plasmatv/tv/remote/settings/ApplicationSettingsStore.kt:51–56`). Отдельного Plasma-диалога в показанных настройках и онбординге нет (`app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SyncSettings.kt:192–195`; `app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingSync.kt:150–154`).
- В перечисленных макетах `settings-sync*.html` и экране сервера отдельный экран этого выбора не обнаружен; DS 8.12/8.13 описывает обзор, вход и восстановление, но не рисует выбор двух наборов (`docs/design/18-design-system.md:412–430`; `docs/design/design/screens/settings-sync-server.html:34`). Нужен согласованный макет состояния выбора как часть T4; продуктовая семантика уже определена.

## T5 — сквозная проверка

- Уже проверено: JVM-сценарии конкуренции, потери ACK, повтора страницы и второго маршрута с имитацией Drive (`docs/agents/reports/FIX-PS-T1.md:9,36–41,50–52`); на `tv34` — вход и восстановление grant против Go-сервера, но не живой mDNS (`docs/agents/reviews/REV-PS-T2.md:185–187,205–214`).
- Нет подтверждённого сквозного обмена двух эмуляторов с контейнером, выключенным отправителем, отзывом и возвратом после offline; живые DNS-SD и Drive рядом с Plasma Sync остаются отдельными проверками (`docs/agents/reports/FIX-PS-T1.md:50–54`; `docs/research/plasma-sync-server.md:271,282`).
- Риски: QEMU user-mode NAT и отключённый mDNS в предыдущем probe не доказывают работу обнаружения в LAN (`docs/agents/reviews/REV-PS-T2.md:205–207`); версия сервера через discovery может остаться неизвестной (`docs/agents/reports/FIX-PS-T1.md:10,52–53`). Несколько маршрутов и поколения имеют открытые вопросы (`docs/14-sync.md:199`). Физический ТВ и читаемость с дивана → A02, не проверено (`docs/agents/reviews/REV-PS-T2.md:211–214`).

**Предложение контракта T5:** цель — воспроизводимый обмен через выпущенный контейнер и два ТВ-клиента; файлы — `docs/agents/reports/` для отчёта, при необходимости `app-tv/src/androidTest/` для probe и `docs/10-roadmap.md` для статуса. Приёмка: указать версию образа и команды; проверить оба направления первоначальной замены, обмен с выключенным отправителем, отзыв, offline/возврат и сохранность локальных данных; отдельно отметить возможности сети для mDNS и второй маршрут (`docs/research/plasma-sync-server.md:271,282`; `docs/10-roadmap.md:43`; `docs/agents/reports/FIX-PS-T1.md:52`). Физический ТВ → A02.
