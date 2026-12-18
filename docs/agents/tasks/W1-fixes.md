# W1-fixes — исправления после ревью и приёмки (A45, A37, A34)

Общие условия: `docs/agents/tasks/W1-common.md`, `AGENTS.md`. Каждый исполнитель берёт ТОЛЬКО свою группу (указана при запуске).
Исполнители: claude `claude-sonnet-5-5`. Причина: окно Codex исчерпано до 23:06, Claude свободен (6%); ревью исправлений сделает Codex (другое семейство).
Ключ TMDB для эмулятора: скопировать `./local.properties` в корень worktree (в .gitignore; не коммитить, значение не печатать).

## FX-A45 (effort `high`; эмулятор порт 5562)
Старт: `git checkout -b <своя ветка>` от `contributor/w1-a45` (`git merge contributor/w1-a45` в свою ветку, затем `git merge main`). Контракт: `docs/agents/tasks/A45.md`; находки: `docs/agents/reviews/W1-a37-a45.md` — исправить №1, 2, 7, 8, 9.
- №7: следующий запуск ждёт только сохранения позиции; освобождение сессии не блокирует UI (без `join` на `releaseWithRetry`).
- №8: выбор origin и действие «Назад» вынести из composable в чистую функцию/класс состояния и покрыть тестами все строки таблицы A45 п.4 + сценарии находок №1 (автоподбор → список файлов → Назад → карточка, без пустого экрана; пересоздание активити) и №2 («К раздачам» на подготовке → список раздач).
- №3, решение оркестратора: Watch Next по DS открывает карточку с продолжением — не менять. Новое: карточка, открытая deep link-ом без экранов приложения ниже в стеке, по «Назад» завершает активити (выход в лаунчер; ответ владельца 2026-11-29). Разрешено менять `MainActivity.kt` и `ui/navigation/**` для этого; тест.
- Эмулятор: пути №1 и №2, плюс deep link `adb -s emulator-5562 shell am start -a android.intent.action.VIEW -d 'plasma://title/<mediaKey>' app.plasmatv.tv.debug` → Назад → лаунчер (`mResumedActivity` не приложения).
- Проверки: `./gradlew :app-tv:testDebugUnitTest test :app-tv:assembleDebug :app-tv:lintDebug` → BUILD SUCCESSFUL.

## FX-A37 (effort `medium`; эмулятор не нужен)
Старт: своя ветка от `contributor/w1-a37` + `git merge main`. Контракт: `docs/agents/tasks/A37.md`; исправить находки №4, 5, 6, 10, 11, 12, 13, 14, 15, 16 из `docs/agents/reviews/W1-a37-a45.md`.
- №10, решение: «Назад» только закрывает диалог; версию скрывает только кнопка «Позже».
- №6: найденное обновление переживает уход с главной и пересоздание активити (держать в репозитории/ViewModel уровня приложения, не в `remember`); `checked_at` писать только после успешной проверки.
- №13: «Закрыть» в «Что нового» достижима с пульта.
- Проверки: `./gradlew :app-tv:testDebugUnitTest test :app-tv:assembleDebug :app-tv:lintDebug` → BUILD SUCCESSFUL; новые тесты по №5, 6, 10, 11, 12, 16.

## FX-A34 (effort `medium`; эмулятор порт 5560)
Старт: ветка от `main`. Исправить расхождения онбординга из `docs/checks/a34-onboarding/README.md`: все высокие и средние; низкие — если правка ≤10 строк. Эталон — макеты `docs/design/design/screens/onb-*.html` и DS 8.13 (при расхождении прав DS).
- Границы: `app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/**`, строки `res/values*/strings.xml`; в `:ui:design` — только новые токены в `Tokens.kt`, если числа нет (существующие не менять). Нельзя: логику профилей/синхронизации, другие экраны.
- English: все строки онбординга из ресурсов, без смешения языков.
- Приёмка: повторить шаги отчёта на `tv34` (порт 5560, `pm clear` перед запуском), скриншоты в `docs/checks/a34-onboarding/fix/`, таблица в `docs/checks/a34-onboarding/README.md` новым разделом «Повторная проверка 2026-11-29»: расхождение → исправлено/осталось (dp). onb-2b/2c — «не проверяемо без облака».
- Проверки: `./gradlew :app-tv:testDebugUnitTest :app-tv:assembleDebug :app-tv:lintDebug` → BUILD SUCCESSFUL; `git diff main...HEAD | grep -E '^\+.*([0-9]+\.dp|Color\(0x)' | grep -v Tokens.kt` → пусто.

## Для всех
Коммит в свою ветку; worker_done по формату AGENTS.md; стоп-условие — `orca orchestration ask`.
