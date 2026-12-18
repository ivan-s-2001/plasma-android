# OneDrive: вход, токены и хранение набора

> **Цель:** описать конфигурацию OneDrive, раскладку данных в папке приложения и границы проверок.
> **Статус:** действует
> **Обновлено:** 2026-12-07 · **Решения:** 2026-11-23, 2026-11-30, 2026-12-07
> **Связанные:** [продуктовые правила](14-sync.md), [формат](22-sync-contract.md), [API провайдеров](28-sync-provider-api.md), [Google OAuth](26-google-oauth.md)

Задача A31; статус — в [дорожной карте](10-roadmap.md). Модуль `:providers:sync:onedrive`, тип и routeId — `onedrive`. Общие с Google Drive части (раскладка набора B2 `CloudFolderDestination`, сессия device flow `DeviceAuthSession`, типы авторизации) — в `:providers:sync:object-store`. Ядро `:core:sync` не менялось.

## Регистрация приложения

Решение владельца 2026-12-07: приложение Entra для любых организаций и личных учётных записей Microsoft, общедоступный клиент (public client flows включены), без секрета и redirect URI. Делегированные права Microsoft Graph: `Files.ReadWrite.AppFolder`, `offline_access`, `User.Read`.

Client ID передаётся через `PLASMA_ONEDRIVE_CLIENT_ID` или `plasma.onedriveClientId` в игнорируемом `local.properties` и попадает в `BuildConfig`. Значение не коммитится и не приводится в документах. Без него сборка проходит, а OneDrive в настройках и онбординге показан недоступным; запросы не отправляются.

## Вход и токены

`MicrosoftDeviceOAuth` обращается к `https://login.microsoftonline.com/common/oauth2/v2.0/devicecode` и `/token` ([Microsoft device code flow](https://learn.microsoft.com/en-us/entra/identity-platform/v2-oauth2-device-code)). Запрашиваются три права из регистрации.

| Ответ | Поведение |
| --- | --- |
| `authorization_pending` | Ждать выданный сервером интервал |
| `slow_down` | Увеличить интервал на 5 с |
| `authorization_declined`, `access_denied` | «Доступ не разрешён» |
| `expired_token` | «Срок действия кода истёк» |
| `invalid_client`, `unauthorized_client`, `invalid_scope` | Ошибка конфигурации сборки |
| `invalid_grant`, `interaction_required`, `consent_required` | Нужен повторный вход |
| HTTP 429, 5xx, таймаут | Временная ошибка, опрос продолжается с задержкой |

Microsoft не поддерживает `verification_uri_complete`: QR открывает `verification_uri`, код вводится на телефоне. Адрес показывается, только если это HTTPS-страница доменов `microsoft.com`, `microsoftonline.com` или `live.com`. Личные учётные записи при `/common` проходят на телефоне повторный вход — это поведение Microsoft.

Токены хранит `OneDriveTokenVault` в отдельном файле `sync-onedrive-grant.enc` (Keystore, `noBackupFilesDir`), область DEVICE. В SHARED, UI state, `toString` и ошибки они не попадают. Обновление — `grant_type=refresh_token`; выданный новый refresh token заменяет прежний. Отозванное пользователем согласие даёт `invalid_grant` и переводит ТВ в «Нужен вход» без удаления данных.

**Выход и отзыв.** «Выйти на этом ТВ» удаляет локальный grant. У Microsoft identity platform нет endpoint отзыва токена публичного клиента, а отзыв всех сеансов пользователя затронул бы другие приложения, поэтому сетевого отзыва нет. Согласие пользователь удаляет сам: личная учётная запись — `account.live.com/consent/Manage`, рабочая — `myapplications.microsoft.com`.

## Данные в OneDrive

Только папка приложения `/me/drive/special/approot` ([Using app folder](https://learn.microsoft.com/en-us/graph/onedrive-sharepoint-appfolder)); в OneDrive пользователя это `Apps/<имя регистрации>`. Подпапки совпадают с namespaces Drive: `plasma-dataset-v2`, `plasma-snapshot-v2`, `plasma-packet-v2-<generation>`. Формат объектов и выбор активного поколения — как в [контракте](22-sync-contract.md).

- Каждая запись создаёт новый файл `<имя>_<UUID>.json`: пути в OneDrive уникальны, повтор имени заменил бы объект. Если подпапки нет и загрузка вернула 404, она создаётся и загрузка повторяется. Объектами считаются только файлы с таким именем: остальное, что пользователь положил в папку, пропускается.
- Список читается целиком по `@odata.nextLink` и сортируется по `createdDateTime`, затем по id. `nextLink` принимается только с адреса Graph. Delta query не используется: объекты неизменяемы, а набору нужен полный список.
- «Пусто» означает только отсутствие подпапки на первой странице при отвечающей папке приложения. Обрыв перечисления и недоступная папка приложения — ошибки.
- Скачивание идёт по 302 на предварительно авторизованную ссылку без `Authorization`; ссылка не сохраняется и не логируется.
- id файлов личного OneDrive содержат `!`; проверка ID объекта (`OBJECT_ID`) их принимает.

| HTTP | Результат маршрута |
| --- | --- |
| 401 | Один refresh и повтор, затем `AUTHORIZATION` |
| 429, 503 с `Retry-After` ≤ 20 с | Пауза и повтор того же запроса, не более двух раз |
| 429, 503 с большим `Retry-After` | `QUOTA`; до конца паузы запросы не отправляются ([throttling](https://learn.microsoft.com/en-us/graph/throttling)) |
| 403 `quotaLimitReached` и подобные, 507, 509 | `QUOTA` |
| прочий 403 | `AUTHORIZATION` |
| 404 | `BOOTSTRAP_REQUIRED` |
| 408, 504 / 423 / прочие 5xx | `TIMEOUT` / `TEMPORARY_FAILURE` / `OFFLINE` |

Пауза записывается до ожидания: если вызывающий отменил операцию, следующая дождётся остатка. Перед отправкой дедлайн перечитывается: пересекающийся запрос мог продлить паузу. Она держится в памяти процесса и после перезапуска не сохраняется.

## Проверки

JVM: `:providers:sync:onedrive:test` — настоящие HTTP-запросы к MockWebServer с синтетическими значениями. Это не проверка сервиса Microsoft. Результаты прогона и эмулятора — [отчёт A31](agents/reports/A31.md).

## Открытые вопросы

Q1: Подтверждён ли живой сценарий с настоящей учётной записью: согласие, refresh, создание подпапок загрузкой по пути, листинг, 302 при скачивании и получение вторым ТВ — отдельно для личной и рабочей записи? Для рабочей записи [Get special folder](https://learn.microsoft.com/en-us/graph/api/drive-get-specialfolder) называет минимальным правом `Files.Read`, а не `Files.ReadWrite.AppFolder`.

Q2: Предлагать ли вход в OneDrive с пульта телефона? Сейчас команда `sync.connect` [пульта](15-phone-remote.md) принимает только Google Drive.
