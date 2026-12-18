# Google Drive: OAuth, токены и самостоятельные проверки

> **Цель:** описать конфигурацию Google OAuth и границы её проверок.
> **Статус:** действует
> **Обновлено:** 2026-12-07 · **Решения:** 2026-11-21, 2026-11-23
> **Связанные:** [продуктовые правила](14-sync.md), [формат](22-sync-contract.md), [планировщик](24-sync-runtime.md)

Исходное описание от 2026-11-18 с результатами 2026-11-23. Дополняет [контракт](22-sync-contract.md) и [application runtime](24-sync-runtime.md). Статус A14 — в [дорожной карте](10-roadmap.md); граница реального Google grant — см. Q1.

## OAuth и хранение токенов

`GoogleDeviceOAuth` использует настоящие endpoints Google device/code, token, revoke. Scope — только `https://www.googleapis.com/auth/drive.file`. Запросы идут через HTTP client приложения, без собственного backend и без WebView. Production endpoints фиксированы; для проверок допускается только loopback HTTP. Redirects отключены: POST с client credential и Bearer не пересылаются на другой URL.

Обработаны официальные ответы Google: HTTP428/authorization_pending, HTTP403/slow_down и access_denied, expired_token, invalid_client/unauthorized_client/invalid_scope, admin-policy/org ограничения, rate_limit_exceeded, HTTP429/5xx/timeout, неверный JSON/поля/типы. В typed errors и UI не попадает тело ответа/exception message. verification_url валидируется как HTTPS Google URL, отображается без изменения; user_code не преобразуется. Device code, access и refresh token не входят в UI state/toString.

`DeviceAuthSession` (общая с [OneDrive](33-onedrive-oauth.md), модуль `:providers:sync:object-store`):

- выдерживает выданный сервером polling interval, включая первый запрос; slow_down увеличивает интервал на 5 с;
- ограничивает ожидание сроком действия кода по монотонным часам; pending/network/quota не создают бесконечный быстрый цикл;
- отмена закрывает HTTP в том числе при зависшем теле ответа, удаляет challenge из UI; уже устойчиво принятую авторизацию не «откатывает»;
- хранит новый grant до объявления AUTHORIZED; первый вход без refresh token требует нового разрешения, не берёт refresh token другого аккаунта;
- сериализует refresh: параллельные запросы одного grant не создают несколько обновлений;
- сохраняет старый refresh token, если Google не вернул новый; при ротации сохраняет новый до повторного Drive-запроса;
- отказ HTTP 4xx в обновлении доступа, включая invalid_grant, переводит сохранённый grant в reauthRequired без удаления пользовательских данных. Ошибки сети, таймаут и ограничение частоты сохраняют grant для повтора;
- выдаёт AccessToken capability, привязанную к случайному credentialId. После нового входа старая capability не получает токен нового аккаунта;
- отдельно поддерживает явный Google revoke и локальное забывание. Network failure revoke не выдаётся за успех; encrypted grant остаётся для retry. Revoke работает и после удаления build client configuration, потому что этот endpoint требует только token.

`GoogleTokenVault` — отдельный AtomicFile в noBackupFilesDir, целиком зашифрованный существующим Android Keystore AES-GCM `SecretStore`. Один owner на файл. Есть числовой лимит чтения/записи, проверка формата и обязательных полей; повреждение не превращается в пустую авторизацию. При clear проверяются также backup/new файлы. Для безопасного одновременного использования SecretStore создание его wrapping key сериализовано; существующий alias/ключ не заменяются.

OAuth credentials не добавлены в Room, snapshots, event payloads, fixtures или логи. Тестовые credential values генерируются во время запуска, не берутся из реальных аккаунтов. Scope/value и payload fields для протокольных проверок синтетические; они не являются настоящими Google grants.

## Drive и runtime

`GoogleDriveStorage` создаёт видимую папку `__plasma` при публикации. На другом ТВ находит её по приватной метке приложения среди папок владельца. Переименование сохраняет метку. Если помеченных папок две (одновременное создание на двух ТВ), используется самая ранняя по `createdTime`. Для прежнего локального grant скрытого хранилища требуется новый вход и выбор набора. Bearer только в Authorization header. На 401 выполняет не более одного refresh/retry; второй отказ требует повторного входа. 403 различает quota/rate/storage ограничения и permission/authorization ошибки. 404 требует bootstrap, HTTP429/507 — quota, HTTP408/504 — timeout. LIST имеет pagination с защитой от повторяющегося page token. Media bytes сохраняются без преобразования в UTF-8; размеры ограничены. Backend для хранения данных владельца не добавляется.

`AppContainer.googleSync` использует `CloudSyncController` для входа, а `RouteConnection` для согласия и привязки назначения. Провайдер восстанавливает сохранённую авторизацию. OAuth и первоначальное решение о dataset разделены:

1. `beginSignIn` запускает отменяемый OAuth Device Flow. После отказа в доступе настройки и обязательное окно показывают «Нужен вход в Google». В окне можно заново войти или отключить Google только на этом ТВ.
2. После входа `connect` читает активное облачное поколение и подключает ТВ без вопросов, если исход однозначен (пустой Drive, пустой ТВ или тот же набор). Доступ к данным даёт сам Google-аккаунт: подтверждения с другого ТВ и кодов нет (решение владельца 2026-11-23).
3. Только когда данные есть с обеих сторон, `connect` возвращает выбор с датами, а `confirm` выполняет выбранную замену. Полный протокол описан в [контракте](22-sync-contract.md).
4. Связь хранит идентификатор grant и groupId. При старте маршрут восстанавливается с этим grant; подписанный ТВ без связи подключается сам.
5. `pause` останавливает обмен через Google Drive. `revokeAuthorization` отдельно отзывает OAuth. Локальные данные и облачная копия сохраняются.

Google revocation может затронуть остальные scopes/clients того же Google project по правилам Google; это отдельное явное действие. Никакого автоматического revoke при сбое сети/отключении провайдера нет.

Нативная панель в «Настройки → Синхронизация» показывает QR, исходный адрес, user code и время до истечения. QR открывает `verification_uri_complete`, если его вернёт Google, иначе исходный verification URL без изменений. Эксперимент 2026-11-23: страница `https://www.google.com/device?user_code=…` показывает код в поле только для чтения (`data-is-prefill="true"`), но на телефоне владельца после «Продолжить» Google снова открыл пустое поле ввода, в том числе когда QR сначала вёл на выбор аккаунта (`AccountChooser?continue=…`). Подстановка кода не работает, она удалена; код вводится на телефоне вручную. [Google TV device flow](https://developers.google.com/identity/protocols/oauth2/limited-input-device#step-3-display-the-user-code), [RFC 8628 §3.3.1](https://www.rfc-editor.org/rfc/rfc8628#section-3.3.1). Отмена прекращает polling.

## Конфигурация сборки

Нужен OAuth client типа **TVs and Limited Input devices**, включённый Drive API и consent configuration проекта владельца. Client ID/client secret передаются через окружение:

```sh
PLASMA_GOOGLE_CLIENT_ID=<client-id>
PLASMA_GOOGLE_CLIENT_SECRET=<client-secret>
```

Либо в игнорируемом local.properties: `plasma.googleClientId` / `plasma.googleClientSecret`. Значения не приводятся в документации и не коммитятся. Оба должны быть заданы вместе; без них debug собирается, OAuth показывает CONFIGURATION_REQUIRED и не посылает запрос с пустым client ID. BuildConfig содержит эти значения: установленный TV client не может гарантировать конфиденциальность своего client secret, что прямо учитывает модель Google. Это не server master key группы.

Команда `python3 tools/check-google-device-scope.py` проверяет запрос кода для `drive.file`. С локально настроенным клиентом Google выдал HTTP 200 и device challenge. Пользовательское согласие и обмен файлами проверяются отдельно.

## Проверки — разные уровни доказательства

### JVM и HTTP

Проверены реальные HTTP requests к MockWebServer, а не только заранее возвращённые результаты интерфейса: form encoding/scopes, Google HTTP428/403, refresh/revoke, redirect rejection, malformed/error responses, cancel при зависшем теле. Session-тесты проверяют polling times, slow_down, expiry, cancellation, single-flight refresh, invalid_grant persistence, отсутствие смешивания grants разных входов, безопасные toString.

Интеграционный HTTP тест соединяет Drive 401 → настоящий OAuth REST refresh → durable TokenVault save → повторный Drive GET с новым Bearer; refresh token не теряется. Drive 403 quota/permission и ограничение одного retry проверены отдельно.

Изменён общий `core:network.execute`: cancellable child закрывает OkHttp call на отмене. Поэтому дополнительно выполнены тесты TMDB, torrent-search и TorrServer, а не только sync-модуля.

### Эмуляторы API28 и API34

`GoogleOAuthProbe` поднимает локальный HTTP fixture внутри Android, исполняет настоящий GoogleDeviceOAuth/DeviceAuthSession HTTP код, использует реальный Android Keystore и генерирует synthetic credential values во время запуска. Это **не** положительный тест Google service/account.

На каждом устройстве выполняются flow (pending → slow_down → grant → один параллельный refresh → revoke → cancel stalled response), persist, настоящий am force-stop, затем restore новым процессом и очистка probe vault. Основной OAuth vault и пользовательская БД не используются.

Воспроизводимый runner:

```sh
python3 tools/check-google-oauth.py --serial emulator-5554 --serial emulator-5556
```

Runner устанавливает debug/test APK и проверяет синтетический OAuth через сеть и Keystore, затем пользовательское подключение и обмен через Drive-адаптер с синтетическими HTTP-ответами. Он использует изолированные тестовые БД и файлы. Исторические результаты LAN приведены в [архиве](checks/23-lan-sync-checks.md).

## Оставшаяся граница

Статус подключения настроек — A14 в [дорожной карте](10-roadmap.md). TV OAuth client зарегистрирован, получение challenge проверено 2026-11-23. Приложение в Google Auth Platform — «In production» без проверки бренда (решение 2026-12-17, [решения](11-decisions.md)). Пользовательский grant и живой обмен файлами — см. Q1. Ротации и исключения устройств нет (решение 2026-11-23); отключение и отзыв Google-доступа — отдельные действия.

## Первичные источники

Проверены 2026-11-18: [Google TV device flow](https://developers.google.com/identity/protocols/oauth2/limited-input-device), [OAuth policies](https://developers.google.com/identity/protocols/oauth2/policies), [Drive appDataFolder](https://developers.google.com/workspace/drive/api/guides/appdata), [Drive errors](https://developers.google.com/workspace/drive/api/guides/handle-errors), [Drive quota/billing](https://developers.google.com/workspace/drive/api/guides/limits). В OAuth transport новых библиотек нет; криптографические примитивы остаются платформенными JCA/Keystore.

## Исторические результаты 2026-11-18

- **37 sync JVM-тестов**, 0 failures/errors/skips. **65 Android unit-тестов**, 0 failures/errors/skips.
- Дополнительно: core:model 15, TMDB 17, torrent-search 36, TorrServer 21 тест. Всего в итоговых отчётах 191 test case: 188 прошли, 3 live-теста пропущены без внешних тестовых endpoint/credentials; failures/errors нет. Это не результаты живых TMDB/TorrServer/Google аккаунтов.
- Debug APK, instrumentation APK, lintDebug успешны. Lint: 0 errors, 4 warnings. Проверки общего HTTP helper включали перечисленные модули.
- Историческая сборка с LAN (провайдер удалён 2026-11-23): полный LAN runner **дважды PASS**: API34 server/API28 client и API28 server/API34 client, включая >600 событий, lost ACK, rogue pin/client, partial frames, process death, удаления/re-add/clear, NSD self-discovery и encrypted snapshot bootstrap нового поколения.
- Финальный OAuth runner: API28 и API34 **flow PASS, persist PASS, restore PASS**; между persist и restore выполнялся настоящий am force-stop. На обоих устройствах тогда же **automatic LAN + independent storage pause PASS** (историческая сборка) в двух изолированных app runtime.
- Настоящий Google endpoint: **HTTP401 invalid_client** для случайного незарегистрированного client ID. Это исключительно negative probe, положительного grant не получено.
- Нативная authorization panel компилируется; визуальная/D-pad приёмка именно этой панели не выполнялась. Она не встроена в изменяемые другим агентом Settings/навигацию.
- Временный tv28 остановлен после тестов. Использовались `--no-daemon`, in-process Kotlin compiler, два Gradle workers и heap 1536 MiB; собственные постоянные Gradle/Kotlin daemon от этих прогонов не оставлены. В момент cleanup обнаружены отдельные Gradle/Kotlin процессы с heap 4 GiB и новый AVD tvnav навигационной задачи; они не останавливались. Ранее работавший tv34 не закрывался. Пользовательские/навигационные процессы других задач не завершались.
- `git diff --check` чисто; коммитов/публикации нет. Изменения навигационного агента оставлены на месте.


## Проверка 2026-11-23

Исторический срез probe до удаления кодов восстановления; к текущему подключению применяется правило без кодов связывания из [концепции](14-sync.md).

На Android TV API 28 и 34 прошли OAuth flow, persist и restore после force-stop. На обоих эмуляторах новый `SyncRuntimeProbe` прошёл подключение к пустому Drive, отдельную авторизацию получателя, ввод кода восстановления, обе стороны замены, восстановление привязки и локальные записи после отключения. Тест использует синтетические HTTP-ответы. Положительный вход в Google с реальным аккаунтом — см. Q1.

### Живой запрос к Google после настройки клиента

С зарегистрированным TV OAuth client Google вернул HTTP 400 `invalid_scope` для `https://www.googleapis.com/auth/drive.appdata` и его алиаса `drive.appfolder`. Для `openid` и `https://www.googleapis.com/auth/drive.file` тот же endpoint выдал device challenge (HTTP 200). Отказ происходит до пользовательского согласия и расходится со [списком разрешённых TV scopes у Google](https://developers.google.com/identity/protocols/oauth2/limited-input-device#allowed-scopes). После сохранения обоих scopes результат повторился. Discovery Google подтвердил адрес device endpoint. Запрос двух scopes `drive.file drive.appdata` вместе тоже вернул `invalid_scope`. `drive.file` относится к обычным файлам Drive. Владелец согласовал видимую папку `__plasma` и прямую синхронизацию без инфраструктуры Plasma TV.


## Открытые вопросы

Q1: Подтверждён ли пользовательский Google grant и полный живой сценарий: вход, refresh, LIST/CREATE/GET в `__plasma` и получение вторым ТВ после выключения отправителя? Device challenge от зарегистрированного клиента и synthetic probes недостаточны; критерии — [контракт](22-sync-contract.md), статус A14 — [дорожная карта](10-roadmap.md).

Q2: Подтверждены ли quota/billing settings проекта для требуемой границы расходов? Публичная документация и challenge такой гарантии не дают — [контракт](22-sync-contract.md#открытые-вопросы).
