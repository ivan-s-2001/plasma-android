# LAN-синхронизация: реализация и проверки

> **Архив.** Исторический документ от 2026-11-23. Не нормативен: действующие правила — [14-sync.md](../14-sync.md). Отменённые выводы перечислены в [11-decisions.md → Отменено](../11-decisions.md#отменено).

> **Архив.** LAN-синхронизация исключена 2026-11-21. Код, instrumentation и runner удалены 2026-11-23. Команды ниже зафиксированы для исторической ревизии.

Дата: 2026-11-18. Статус: проверенный транспорт и data path, **не завершённая A14**. Основа — [концепция](../14-sync.md), [технический контракт](../22-sync-contract.md).

## Что добавлено

- Android `LanIdentity`: постоянная EC P-256 identity в Android Keystore; private key не экспортируется. Mutual TLS проверяет pin сертификата на обеих сторонах. Неизвестный peer не становится доверенным после NSD.
- LAN wire v2: переговоры версии/режима, защищённые TLS кадры DATA/ERROR, typed failures (включая BOOTSTRAP_REQUIRED), до 64 двусторонних раундов за соединение. Batch ограничен и числом событий, и сериализованными bytes. ACK связан с конкретным batch; частичный успех сохраняется при дальнейшем обрыве. morePending сообщает об остатке.
- Отмена закрывает accept/read/handshake до завершения coroutine. SocketException из закрытия при отмене преобразуется в CancellationException, не отменяет родительский application scope как ошибка.
- Передача согласованного снимка блоками по 128 KiB с AEAD и проверкой полного набора. Максимум 32 MiB / 256 блоков. Оборванный/переставленный/смешанный набор не применяется. Preview отделён от явной замены с проверкой expected local snapshot. Источник не держит Room transaction во время сети.
- NSD advertisement/discovery/resolve: `_plasmatv-sync._tcp`, TXT protocol=2. Группа/ключи не публикуются. Адрес/порт из NSD — недоверенные кандидаты. По завершении Flow/Advertisement освобождаются ресурсы. Ручной адрес поддерживается транспортом.
- Изолированный instrumentation `LanSyncProbe` и воспроизводимый host runner `tools/check-lan-sync.py`.

## Среда и метод

Android Emulator **37.2.13.0**. Существующий AVD tv34 (`emulator-5554`, API34 x86) и запущенный tv28 (`emulator-5556`, API28 x86). tv28 запущен read-only, без сохранения snapshot. APK debug и instrumentation ставились через install -r; данные приложения не очищались.

Две независимые Android-системы, отдельные процессы, отдельные Room DB (`lan-sync-probe-a.db` / `lan-sync-probe-b.db`) и Keystore identities. Тестовые группа/ключ синтетические, фиксированы только в androidTest; production runtime их не использует. Fingerprints публичны. Основная history.db, избранное и настройки не используются тестовым сценарием; приложение force-stop в сценарии — только debug на эмуляторах.

Путь связи: клиент Android → `10.0.2.2:18751` → host ADB TCP forward → сервер Android `:17851`. Хост переносит TLS bytes, не применяет merge и не расшифровывает пакеты. Между двумя Android-процессами проходят настоящий mutual TLS, шифрованные пакеты и устойчивые Room commits. Это **не** доказательство прямой связи через домашний Wi-Fi/Ethernet, multicast между эмуляторами или отсутствия client isolation роутера.

Один и тот же набор полностью прошёл в обеих расстановках:

| Сервер | Клиент | Результат |
| --- | --- | --- |
| tv34 / API34 / emulator-5554 | tv28 / API28 / emulator-5556 | PASS |
| tv28 / API28 / emulator-5556 | tv34 / API34 / emulator-5554 | PASS |

NSD проверялся **отдельно на каждом эмуляторе**: register → discover собственный service → resolve ожидаемого port → закрытие flow/advertisement. Cross-emulator multicast discovery не проверялся. В основном LAN-тесте используется ручной endpoint, не результат NSD.

## Что фактически прошло

| Сценарий | Наблюдаемое поведение |
| --- | --- |
| Более 600 событий, несколько batches | Одна exchange дренирует обе стороны; morePending=false; канонические снимки имеют одинаковый SHA-256 |
| Независимые записи и конфликт прогресса | Избранное/просмотренность двух устройств сохраняются; progress=100000 с timestamp200 побеждает progress=900000 с timestamp100 |
| Неизвестное действие/секция | Opaque событие остаётся pending на обеих сторонах, не применяется, проходит snapshot/compaction |
| Повторный exchange после новых процессов | uploaded=0/downloaded=0; receipt пережил завершение процесса instrumentation |
| Второй маршрут доставки | Те же ID проходят ещё раз, число событий и состояние не меняются |
| Неверный pin сервера | AUTHORIZATION; корректный следующий клиент работает |
| Неодобренный клиентский сертификат | AUTHORIZATION; mutual authentication не обходится |
| Оборванный кадр / неизвестный tag | Соединение закрывается, listener продолжает обслуживать следующие запросы |
| Потерянный ACK | Receiver уже committed, sender намеренно не сохраняет ACK; повтор не создаёт новых событий |
| Tombstone и более позднее добавление | Удаление сходится, старое состояние не восстанавливает запись; явный re-add с timestamp400 восстанавливает |
| Очистка progress | Версия секции убирает progress на обеих сторонах; остальные секции остаются; новое действие progress сохраняется |
| Реальный process death | После заголовка неполного кадра выполняется am force-stop сервера, затем клиента; новые процессы повторяют exchange, state/receipts сохранены |
| Отмена accept и зависшего TLS клиента | Обе операции cancelAndJoin завершаются внутри 2 с на API28 и API34 |
| Новое поколение после compaction | Старый пакет получает BOOTSTRAP_REQUIRED, не подмешивается; клиент получает снимок по TLS, явно выбирает remote-wins, затем состояния сходятся и обычный exchange продолжается |
| NSD на каждом устройстве | Advertisement/discovery/resolve/close проходят; discovery не добавляет pins |

Процесс умирает во время **неполного входящего кадра**; это не проверка убийства ровно посреди SQLite commit и не эмуляция потери питания. Доказательство устойчивого commit/потерянного ACK — отдельный сценарий. Эмуляторные результаты не заменяют Google TV, 4K HDR.

## Найденные и исправленные ошибки

1. Старый completion handler закрывал socket слишком поздно: blocking accept/read препятствовал завершению job. Теперь отменяемый дочерний watcher закрывает resource на отмене; IOException при отмене возвращает CancellationException. Проверено JVM и Android сценариями.
2. Conscrypt для Keystore TLS подписи вызывает NONEwithECDSA с уже вычисленным TLS digest. Без DIGEST_NONE Keystore возвращал INCOMPATIBLE_DIGEST. Разрешение добавлено; TLS digest/cipher verification не отключались. Это требование [официального API KeyGenParameterSpec](https://developer.android.com/reference/android/security/keystore/KeyGenParameterSpec.Builder#setDigests(java.lang.String...)).
3. Сертификат notAfter=2100 на API28 x86 интерпретировался как истёкший в 1963 году; клиент отклонял handshake. Срок новых сертификатов — до пяти лет, с верхней границей 2037. Существующая подтверждённая identity автоматически не заменяется; обновление pins/ротация — отдельный сценарий.
4. Пакет раньше ограничивался только числом событий. Теперь ограничивается также реальным UTF-8 размером wire payload.
5. Ошибка поколения на сервере раньше выглядела для клиента как OFFLINE. Теперь возвращается typed ERROR внутри аутентифицированного TLS.

Дополнительные первичные источники: [Android Keystore](https://developer.android.com/privacy-and-security/keystore), [Android NSD](https://developer.android.com/develop/connectivity/wifi/use-nsd), [Android Emulator networking](https://developer.android.com/studio/run/emulator-networking). Сторонний код не заимствован.

## Воспроизведение

Нужны уже загруженные API28/API34 AVD, JDK/SDK из README. Runner устанавливает debug/test APK и **останавливает debug-приложение** на обоих выбранных устройствах. Запускать на тестовых эмуляторах без активного просмотра. Он пересоздаёт только probe DB, в конце удаляет созданный TCP forward.

```sh
./gradlew :core:sync:test :app-tv:assembleDebug :app-tv:assembleDebugAndroidTest
python3 tools/check-lan-sync.py --a emulator-5554 --b emulator-5556
python3 tools/check-lan-sync.py --a emulator-5556 --b emulator-5554
./gradlew :app-tv:testDebugUnitTest :app-tv:lintDebug
```

Фактический итог: **20 JVM sync-тестов**, **65 Android unit-тестов**, 0 failures/errors/skips; assembleDebug/assembleDebugAndroidTest/lintDebug успешны. Два полных эмуляторных прогона завершились `LAN EMULATOR CHECKS PASSED`. Snapshot JVM-тест отдельно отвергает неполные, переставленные и дублированные блоки без изменения локального набора.

## Что ещё не было готово в этом срезе

Application runtime/lifecycle, retries/pause и хранение доступа реализованы следующим этапом: [отчёт](../24-sync-runtime.md). Ниже сохранена граница исходной LAN-проверки.

Пользовательский enrollment/подтверждение pins и защищённая передача group key; UI первоначального выбора наборов; включение listener/discovery/scheduler в lifecycle приложения; durable active-generation publication между LAN и Google; автоматические retry/backoff/pause и статусный UI; ротация/исключение/выход из группы и работа с recovery в приложении. TLS private key уже в Keystore, но это не реализация полного lifecycle ключа группы.

Snapshot fetch реализован, однако обычный runtime пока не объявляет/принимает active generation автоматически. В probe remote-wins выбирается **явно**, а не утверждается одна из пяти открытых продуктовых политик. Полномочия исключения и выбор конкурентных полных замен не приняты этим экспериментом.

Google OAuth credentials/consent/grant и проверка квот конкретного проекта по-прежнему внешний блокер живого Google-теста. Остальная перечисленная интеграция — работа в репозитории, не внешний блокер. Навигация и файлы UI другого агента не менялись; коммитов/публикаций нет.
