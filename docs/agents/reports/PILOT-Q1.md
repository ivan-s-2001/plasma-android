# PILOT-Q1 — отчёт

Задача: клиент настроек TorrServer (`/settings`) в `:engine:torrserver`. Контракт: `docs/agents/tasks/PILOT-Q1.md`.

## 1. Исходники TorrServer (шаг 1)

Последний релизный тег: **MatriX.152** (опубликован 2026-11-27).

- `server/settings/btsets.go`: <https://github.com/YouROK/TorrServer/blob/MatriX.152/server/settings/btsets.go>
- `server/web/api/settings.go`: <https://github.com/YouROK/TorrServer/blob/MatriX.152/server/web/api/settings.go>

API `POST /settings` (из `settings.go`, MatriX.152): тело `{"action":"get"}` → 200 с JSON
`BTSets`; `{"action":"set","sets":{…}}` → 200 (пустое тело), `sets` обязателен, иначе 400;
`{"action":"def"}` → сброс к умолчаниям, 200. Авторизация — Basic (как у всего API).
У `BTSets` нет JSON-тегов, поэтому Go сериализует поля **именами полей Go** (`CacheSize`, `PreloadCache`, …).

### Типизированные поля модели (имя Go → поле модели)

| Поле сервера | Тип Go | Поле модели | Смысл / умолчание |
| --- | --- | --- | --- |
| `CacheSize` | int64 | `cacheSizeBytes` | размер кеша, байты; деф. 64 MB |
| `ReaderReadAHead` | int | `readerReadAheadPercent` | упреждающее чтение, %; деф. 95 |
| `PreloadCache` | int | `preloadCachePercent` | предзагрузка, %; деф. 50 |
| `UseDisk` | bool | `useDisk` | использовать диск |
| `TorrentsSavePath` | string | `torrentsSavePath` | путь сохранения |
| `RemoveCacheOnDrop` | bool | `removeCacheOnDrop` | удалять кеш при закрытии |
| `ConnectionsLimit` | int | `connectionsLimit` | лимит соединений; деф. 25 |
| `DownloadRateLimit` | int | `downloadRateLimitKbs` | лимит скорости загрузки, КБ/с; 0 = без лимита |
| `UploadRateLimit` | int | `uploadRateLimitKbs` | лимит скорости отдачи, КБ/с; 0 = без лимита |
| `DisableUpload` | bool | `disableUpload` | отключить отдачу |
| `RetrackersMode` | int | `retrackersMode` | 0 — не добавлять, 1 — добавлять (деф.), 2 — удалять, 3 — заменять |

Неизвестные поля сервера (в т.ч. другие поля `BTSets`: `EnableDLNA`, `TMDBSettings`,
`DefaultTrackers`, `TrackTimecode` и т. д., а также поля будущих версий) хранятся в скрытом
`JsonObject` модели и при `set` отправляются без изменений.

## 2. Ход работы

- **Шаг 1.** Изучены исходники TorrServer MatriX.152 (`btsets.go`, `settings.go`); поля и тег записаны выше. Коммит `cbdd5b1`.
- **Шаг 2.** Модель `TorrServerSettings` (`engine/torrserver/.../TorrServerSettings.kt`): 11 типизированных
  полей + скрытый `raw: JsonObject` (не входит в конструктор, `toString()` и `copy()`-сигнатуру);
  `TorrServerSettingsClient.get()` (`TorrServerSettingsClient.kt`) с разбором полей через
  `fromRaw` (пропущенные сервером поля — значение по умолчанию). Общий HTTP-код движка
  (`requestBuilder` с авторизацией, `call`, `httpError`, `MAX_BODY_BYTES`) вынесен в internal-функции
  `TorrServerEngine.kt`; поведение движка не изменилось (20 его тестов зелёные). Тесты 1 и 3 (get).
  Коммит `c28c1d0`.
- **Шаг 3.** `set(settings)`: тело — полный объект (исходный `raw` + только изменённые через `copy()`
  типизированные поля; пропущенные сервером поля не дописываются, если пользователь их не менял);
  `resetToDefaults()`: `def` + результат `get()`. Тесты 2, 3 + граничный случай пропущенных полей.
  Коммит `1a575ce`.
- **Шаг 4.** Тесты 4–7: валидация (проценты 0..100, неотрицательные лимиты/размер →
  `IllegalArgumentException`, запрос не уходит), 401/500/не-JSON/пустое тело → `TorrentEngineException`
  нужного вида, отмена корутины → `CancellationException` (не ошибка движка), basic-заголовок как у
  `TorrServerEngine`, учётные данные не попадают в `toString()`. Проверено мутациями: удаление
  сохранения `raw` в `set` валит 3 теста, удаление валидации — 1 тест. Коммит `0ab68b3`.
- **Шаг 5.** `git merge main` — уже актуально (ветка от актуального main). Команды раздела 8 повторены,
  отчёт заполнен.

Реализовано строго в границах `engine/torrserver`: новые файлы `TorrServerSettings.kt`,
`TorrServerSettingsClient.kt`, `TorrServerSettingsClientTest.kt`, фикстура `settings-get.json`;
точечные правки `TorrServerEngine.kt` (вынос общего HTTP-кода) и README фикстур.

## 3. Проверки

Дата: 2026-12-06. Команды раздела 8 (полная сборка и эмулятор по контракту не запускались):

| Команда | Код выхода | Время | Результат |
| --- | --- | --- | --- |
| `./gradlew :engine:torrserver:test --rerun` | 0 | 4.0 c | 30 тестов: 20 `TorrServerEngineTest`, 9 `TorrServerSettingsClientTest`, 1 `LiveTorrServerSmokeTest` пропущен (нужны внешние переменные) |
| `./gradlew :engine:torrserver:compileKotlin` | 0 | 0.7 c | успешно |

Что НЕ проверено: реальный TorrServer (live-тест `LiveTorrServerSmokeTest` не запускался, переменные
заданы не были); экран `/settings` (по контракту только слой данных); поведение на TorrServer Silo
(реализация только для MatriX API).

Сомнения и решения, которые стоит ревьюверить (п. 1–3 уточнены по ревью REV-PILOT-Q1, см. раздел 4):

1. **Отслеживание изменённых полей.** Контракт (п. 4.3 «поверх записать только типизированные поля»
   и п. 5 «пропущенное поле не дописывается, если пользователь его не менял») реализован сравнением
   итоговых значений с исходным снимком сервера (`changedFieldNames()` против `raw`). Прямого
   публичного конструктора нет (internal): модель без снимка сервера `set` отклоняет
   `IllegalArgumentException` до HTTP — частичная запись недоступна даже в обход `copy()`.
   Для будущего UI достаточно `get()` → `copy()` → `set()`.
2. **`set` с пустым объектом.** Модель без снимка (ни `raw`, ни изменений) `set` отклоняет до HTTP.
   Пустой объект на сервере при этом не равен сбросу: `sets` применяется целиком, нулевая структура
   даёт нулевые настройки с частичной нормализацией (нулевые `CacheSize` и `ConnectionsLimit`
   нормализуются, `ReaderReadAHead` ограничен 5..100), а полный комплект умолчаний загружает
   действие `def`.
3. **Несоответствие типа поля в ответе.** Значение, которое не разбирается как целевой тип
   (например, `CacheSize` — нечисловая строка), трактуется как «поле отсутствует»: значение по
   умолчанию, в `set` не дописывается (сырое значение сервера сохранится в снимке). Обобщение
   «любое несовпадение типа → поле отсутствует» неверно для числовых строк: `"128"` читается
   как 128. Отдельной ошибкой это не считается.
4. **`retrackersMode` не валидируется** — контракт требует валидировать только проценты и
   неотрицательные лимиты/размер; режим — селектор 0..3 из исходников, но жёсткая граница не
   задана контрактом.
5. `TorrServerSettings` не data class: `equals`/`hashCode` — по ссылке. Значимое сравнение полей
   в контракте не требовалось.
6. Фикстура `settings-get.json` собрана из исходников MatriX.152 (Go без JSON-тегов → имена полей
   Go), а не снята с живого сервера; это помечено в README фикстур.

## 4. Исправления по ревью REV-PILOT-Q1 (задача PILOT-Q1-FIX)

Ветка та же (`contributor/pq1-torrserver-settings`). Коммит после каждого пункта; после каждого
пункта `./gradlew :engine:torrserver:test` — зелёные (20 `TorrServerEngineTest` +
`TorrServerSettingsClientTest`, 1 `LiveTorrServerSmokeTest` пропущен без внешних переменных).

1. **P1 частичная запись** (`297873d`). Конструктор `TorrServerSettings` стал internal; `raw` —
   nullable снимок сервера, заполняется только `fromRaw` и переносится `copy()`. `set` принимает
   только модель со снимком (`get`/`resetToDefaults`), иначе `IllegalArgumentException` до HTTP.
   Тест проверяет попытку обхода через `copy()` и неизменный `requestCount`.
2. **P1 секреты в причине** (`98a3248`). Ошибка разбора не сохраняет `SerializationException`
   причиной: сообщение парсера цитирует весь вход, включая ключи. Тест проверяет всю цепочку
   исключений (`stackTraceToString()`) на отсутствие маркера из `TMDBSettings.APIKey`.
3. **P2 тест отмены** (`31f3d68`). Результат и исключение фиксируются внутри вызывающей корутины;
   ожидание начала запроса — сигнал латча из диспетчера мока, без задержек. Мутация «`get` ловит
   отмену и возвращает значение» валит тест (раздел 5).
4. **P2 протокол** (`a9b3245`). Диспетчер записывает метод и путь; тест требует, чтобы все вызовы
   были POST `/settings`. В фикстуре все 11 типизированных значений отличаются от умолчаний
   модели, поэтому тест разбора доказывает чтение из ответа. Добавлен `settings-def.json`:
   `resetToDefaults` обязан вернуть ответ своего внутреннего `get`, а не снимок до сброса.
   Round-trip меняет также `DownloadRateLimit` (покрытие write-стороны маппинга).
5. **P2 главный поток** (`0b108b3`). Сборка и сериализация тела `set` перенесены в
   `withContext(ioDispatcher)`. Отдельного теста нет: подтверждается осмотром кода и тем, что
   существующие тесты не изменились (перенос не меняет поведение, только поток сборки).
6. **P3 флаги правок** (`013337b`). Накопительный `changedFields` заменён на `changedFieldNames()`:
   итоговые типизированные значения сравниваются с состоянием сервера в `raw` (умолчание, если
   поле пропущено). «Поменял и вернул исходное» не попадает в `sets` при любой длине цепочки
   `copy()`; покрыто тестом.
7. **P3 отчёт** (`52da03e`). Сомнения 1–3 раздела 3 уточнены по замечанию ревью; добавлены
   разделы 4–5.

## 5. Мутационные проверки после исправлений

2026-12-06. Для каждой строки менялся только указанный фрагмент, запускалась
`./gradlew :engine:torrserver:test --tests '*TorrServerSettingsClientTest'` (13 тестов), затем
исходник восстанавливался (`git checkout`); рабочее дерево после каждого отката чистое. Все шесть
мутаций роняют тесты — в исходном пилоте выжили отмена и подмена пути/имени поля.

| Мутация | Exit | Время | Упавшие тесты |
| --- | ---: | ---: | --- |
| (а) `set` теряет неизвестное поле (убрать перенос снимка в `sets`) | 1 | 2.0 с | round-trip, тела set/def, пропущенные поля, «изменил и вернул» — 4 теста |
| (б) валидация отключена (убрать `validateForSet()`) | 1 | 2.1 с | `invalid values fail validation before any request is sent` |
| (в) `get` ловит `CancellationException` и возвращает значение | 1 | 2.1 с | `cancelling during a request surfaces as CancellationException` |
| (г) путь `/settings` заменён на `/setting` | 1 | 2.1 с | `every call is a POST to the settings path` |
| (д) имя `DownloadRateLimit` опечатано, чтение (`fromRaw`) | 1 | 2.2 с | `get parses a real MatriX response into typed fields and keeps unknown ones` |
| (д, дополнительно) то же опечатание, запись (`typedSettingJson`) | 1 | 2.0 с | `set round-trips unknown fields unchanged and overwrites only the changed ones` |

Финальные прогоны, 2026-12-06, после отката всех мутаций и `git merge main` («Уже актуально»,
exit 0 — main входит в историю ветки):

| Команда | Exit | Время | Результат |
| --- | ---: | ---: | --- |
| `./gradlew :engine:torrserver:test --rerun` | 0 | 3.0 с | 34 теста: 20 `TorrServerEngineTest`, 13 `TorrServerSettingsClientTest` прошли, 1 `LiveTorrServerSmokeTest` пропущен (нужны внешние переменные) |
| `./gradlew :engine:torrserver:compileKotlin` | 0 | 0.4 с | успешно |

Что НЕ проверено: реальный TorrServer (live-тест не запускался); поток сборки тела `set`
(п. 5) — осмотром кода, без отдельного теста. Эмулятор и физический ТВ для этой задачи не
требовались: правки только в `engine/torrserver` и отчёте.