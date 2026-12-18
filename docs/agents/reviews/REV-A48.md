# REV-A48 — общая панель входа в облака

2026-12-15. Автор Qwen, `contributor/q-a48` на `b79d3f0e`. Срез `git diff main...HEAD`, `main` на `1ccb7966`, общая база `e858e16a`. Три коммита A48, шесть файлов (`+532/−136`). Задание `.orchestration/queue/89-a48.md` в основном checkout. [Отчёт A48](../reports/A48.md), [основание W2-a34 P3](W2-a34-code.md).

**Вердикт — merge после правок.** Совместить общую панель с ожиданием нового гранта из TV-BUG-1 и закрыть пробелы в проверках перехода после входа и отображения потери связи.

## Критерии приёмки

| Критерий | Результат | Свидетельство |
| --- | --- | --- |
| Тесты-характеристики до выноса проходят на старом коде и перенесены без правок | Частично | Первый коммит добавляет тесты ресурсов RU/EN, `DeviceAuthSession` и `CloudSyncController`. `git diff --exit-code a798017a b79d3f0e -- '*CloudSignInContractTest.kt'` вернул `0`. Покрытие переходов самих панелей частичное, см. P1-2. [CloudSignInContractTest.kt:58](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/sync/CloudSignInContractTest.kt#L58) |
| Оба экрана используют одну панель | Выполнено | Онбординг вызывает `ONBOARDING`, настройки используют `SETTINGS` по умолчанию. Вынесены QR, отсчёт, адрес, сообщения и работа с эффектами. [OnboardingSync.kt:243](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingSync.kt#L243), [SyncSettings.kt:349](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SyncSettings.kt#L349), [CloudAuthorizationPanel.kt:86](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/CloudAuthorizationPanel.kt#L86) |
| Запрос кода, код и адрес, завершение, ошибка, отмена и отсутствие связи | Выполнено по коду ветки A48 | Переход по `AUTHORIZED` вызывает `compare`, выход из композиции отменяет вход, сетевой сбой при опросе оставляет QR и код и меняет статус; отказ, истечение срока, сбой на старте и недоступность в сборке имеют отдельные сообщения. [CloudAuthorizationPanel.kt:89](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/CloudAuthorizationPanel.kt#L89) |
| Локализация общей панели для трёх хранилищ | Выполнено по коду и ресурсам | `rememberProfileText()` берёт язык профиля. Внутренние тексты, обратный отсчёт, подпись QR и кнопка повторного запроса идут из ресурсов RU/EN. При профиле EN содержимое панели настроек теперь английское. Русские заголовок и подсказка внешнего листа находятся в `SyncSettings.kt` вне вынесенной панели. [ProfileText.kt:34](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/ProfileText.kt#L34), [CloudService.kt:44](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/CloudService.kt#L44), [SyncSettings.kt:349](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SyncSettings.kt#L349) |
| «Нужен вход» после TV-BUG-1 и совместимость с A22 | Частично | Один конфликт с TV-BUG-1, см. P1-1. `git diff --name-only 27138b7e..1ccb7966` показывает изменения A22 только в `remote-web/` и документации. Общих файлов и изменений интерфейса вызова панели со стороны A22 нет. |
| Снимки до/после на tv34, допуск ±1 dp | Не проверено | Автор остановился по условию занятого adb. Запуск эмулятора в этом ревью исключён заданием. |

## Находки

### P1-1 · ПОДТВЕРЖДЕНО · A48 конфликтует с защитой повторного входа TV-BUG-1

`git merge-tree --write-tree main HEAD` вернул `1` и `CONFLICT (content)` только для `CloudAuthorizationPanel.kt`. В `main` коммит `cad9c064` (влит в `27138b7e`) добавляет `waitForNewGrant`, запоминает исходный `credentialId` и при повторном входе открывает сравнение только с новым грантом (`CloudAuthorizationPanel.kt:38–52` на `1ccb7966`). `SyncSettings.kt:260–268,367–370` на том же коммите запускает принудительный вход по «Войти снова» и передаёт `waitForNewGrant = cloud.needsSignIn`. [Подпись и эффект в A48](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/CloudAuthorizationPanel.kt#L86).

Сигнатуры можно совместить, но сохранения одного параметра недостаточно. Если оставить эффект A48, при открытии листа на ещё опубликованном `AUTHORIZED` со старым грантом `onAuthorized` сразу откроет лист сравнения. Уход панели из композиции вызывает `cancelSignIn`, поэтому принудительный запрос кода может прерваться до подтверждения на телефоне. Это следствие кода, проверенное статически. Вариант с файлом A48 целиком также оставляет неразрешённый именованный аргумент в настройках. Критерий исправления: общая панель сохраняет оба оформления, настройки ждут нового гранта при «Войти снова», обычный вход по-прежнему запускает сравнение при успехе. Проверить оба пути повторного входа, из настроек и обязательного окна (`SyncSwitchPrompt.kt:168–190` на `1ccb7966`).

### P1-2 · ПОДТВЕРЖДЕНО · тесты не ловят разрыв между состоянием и экраном

В `CloudSignInContractTest` успех проверяется через фазу и сохранённый грант, а закрытие листов имитируется прямым вызовом `cancelSignIn` у контроллера. `CloudSignInSharedPanelTest` проверяет ключи ресурсов и наличие имени панели в исходнике. Это проверяет состояние и переводы независимо, а переходы должны дополнительно проверять, какой эффект или текст панель выбирает по состоянию. M2 убирает переход к сравнению после успешного входа, оставляя пустое тело `AUTHORIZED` и открытый лист. M3 заменяет предупреждение о потере связи при показанном коде обычным ожиданием. Результаты ниже. Критерий исправления: обе точки входа имеют проверяемые переходы успеха и отмены, состояние `WAITING` с сетевой ошибкой показывает код и явное предупреждение. [CloudSignInContractTest.kt:174](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/sync/CloudSignInContractTest.kt#L174), [CloudSignInContractTest.kt:247](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/sync/CloudSignInContractTest.kt#L247), [CloudSignInSharedPanelTest.kt:38](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/sync/CloudSignInSharedPanelTest.kt#L38), [CloudAuthorizationPanel.kt:92](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/CloudAuthorizationPanel.kt#L92), [CloudAuthorizationPanel.kt:121](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/CloudAuthorizationPanel.kt#L121).

## Прогоны

Прогоны 2026-12-15, время по Алматы (UTC). Git 2.56.1, JDK 21.0.13.1, Gradle 9.9.1, Kotlin 2.4.21, AGP 9.5.1, Android SDK `android-37.0`, `minSdk 28`.

| Команда | Код выхода | Время | Ключевой результат |
| --- | --- | --- | --- |
| `git merge-tree --write-tree main HEAD` | `1` | Менее 1 с | `CONFLICT (content)` для `CloudAuthorizationPanel.kt`. Индекс и рабочая копия не менялись. |
| `./gradlew :app-tv:testDebugUnitTest --tests '*CloudSignInContractTest*'` на `a798017a` во временной копии | `0` | 2 мин 1 с, 01:23:09–01:25:11 | `BUILD SUCCESSFUL`, в JUnit XML 9 тестов, 0 падений, 0 пропущенных. |
| `./gradlew test :app-tv:assembleDebug :app-tv:lintDebug` на `b79d3f0e`, один запуск | `0` | 4 мин 10 с, 01:22:14–01:26:24 | `BUILD SUCCESSFUL in 4m 9s`, 101 задача выполнена, 118 из кеша. В JUnit XML 1699 тестов, включая 6 пропущенных, 0 падений и ошибок. `:app-tv:testDebugUnitTest FROM-CACHE` включает все 15 целевых тестов без пропусков и падений. Lint 0 ошибок, 53 предупреждения, 1 подсказка. Собран `app-tv-debug.apk` (171 565 245 байт). |

## Мутации

Во временной копии из `git archive`, отдельно для каждой мутации, команда `./gradlew :app-tv:testDebugUnitTest --tests '*CloudSignInContractTest*' --tests '*CloudSignInSharedPanelTest*' --tests '*CloudCodeFontTest*'`. После каждого прогона исходник восстановлен из оригинала. Рабочая ветка содержит только файл ревью.

| Мутация | Код выхода и время | Результат |
| --- | --- | --- |
| M1. Для `ERROR` с `NETWORK`/`TIMEOUT` подставить общий ресурс ошибки входа вместо сообщения провайдера | `1`, 17,28 с | Убита. `CloudSignInSharedPanelTest > the state model maps every phase to its message resource FAILED` на строке 68, 1 из 15 тестов упал с `AssertionError`. |
| M2. Оставить обработчик эффекта `AUTHORIZED` пустым | `0`, 9,28 с | **Выжила**, все 15 тестов зелёные. |
| M3. В ветке `WAITING` с ошибкой передать `offline = false` | `0`, 7,33 с | **Выжила**, все 15 тестов зелёные. |

## Визуальная проверка

Сверка кода с предшествующими композициями и макетами. В настройках сохранились моноширинный код, отключение лигатур, дополнительный отступ и статичное кольцо. В онбординге оставлен обычный `displayMedium`. QR использует прежние токены размеров и отступов, строится на `Dispatchers.Default`. Новых литералов `.dp` или цветов нет. Геометрия в пределах ±1 dp, фокус и его возврат после «Назад», различимость состояний и размещение длинного русского текста на экране остаются непроверенными. [Дизайн-система, 8.12](../../design/18-design-system.md#812-синхронизация), [макет входа в настройках](../../design/design/screens/settings-sync-signin.html), [макет шага 2](../../design/design/screens/onb-2-sync.html).

## Заявления отчёта автора

«Характеристика поведения обоих мест» подтверждена для ресурсов и общего контроллера. Строки `signInIntro` в тесте относятся к `SIGNED_OUT`. Фактический успех вызывает `compare` и закрывает лист при тихом подключении либо открывает выбор данных. Это различие важно для формулировки «успех/возврат к вводному» в отчёте A48. [CloudSignInContractTest.kt:72](../../../app-tv/src/test/kotlin/app/plasmatv/tv/ui/sync/CloudSignInContractTest.kt#L72), [CloudAuthorizationPanel.kt:92](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/CloudAuthorizationPanel.kt#L92), [OnboardingSync.kt:165](../../../app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingSync.kt#L165).

Автор отдельно указал, что кадры до/после отсутствуют. В ревью выполнен гейт из задания ревью, а результат для `:app-tv:compileDebugAndroidTestKotlin` приведён только в авторском отчёте. [A48](../reports/A48.md).

## Что осталось

Сборка и прогоны интегрированной версии после разрешения конфликта, эмуляторная проверка двух листов и повторного входа, живые облака. Аппаратная приёмка → A02, не проверено. Открытых вопросов по объёму ревью нет. Изменённый файл `docs/agents/reviews/REV-A48.md`.
