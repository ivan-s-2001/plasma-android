# Измерительный стенд прототипов UI (CONTRACT §5)

`measure.py` — сценарный измеритель, общий для всех прототипов (веб/Solid,
Flutter, Compose). Только стандартная библиотека Python 3; adb — через `subprocess`.
Юнит-тесты разборов: `python3 -m unittest discover -s measure` (образцы — реальные
выводы adb-команд, записаны с эмулятора tv34).

## Запуск

```sh
python3 measure/measure.py --serial emulator-5554 \
    --package app.plasmatv.proto.web \
    --activity app.plasmatv.proto.web/.MainActivity \
    --base-url http://10.0.2.2:8765/ \
    --runs 2 --warm-runs 1 --out results/<дата>-<устройство>-<метка>
```

Порядок фаз — CONTRACT §5.1–§5.8: предусловие → холодный старт ×runs → тёплый
старт ×warm-runs → память → скролл-сценарий → кадры/фокус → плеер → проверка
утечек → summary.json/summary.md.

## baseUrl и холодный/тёплый кеш (CONTRACT §2)

Фикстура (данные, картинки, видео) раздаётся по HTTP из `--base-url`
(`fixture/serve.py`); baseUrl передаётся приложению через `am start -W --es
baseUrl <url>`. Холодные прогоны: `pm clear <пакет>` перед каждым запуском
(дисковый кеш приложения пуст) — метки `cold-N`. Тёплые: только `am force-stop`, кеш
сохранён между запусками — метки `warm-N`. Оба набора пишутся в summary
(`coldStart` / `warmStart`), каждый с `totalTimeMs` и `readyMs`.

## Предусловие (CONTRACT §5.1)

`dumpsys activity activities` → `ResumedActivity … <package>` проверяется ПЕРЕД
каждой серией клавиш (скролл, плеер, каждый цикл утечек). Не совпало — ABORTED
(exit 2), причина в summary.json. Холодный старт (`am start -W`) клавишами не
пользуется, поэтому перед ним проверка не выполняется. Системные настройки скрипт
не меняет.

## Методика таймингов

### Холодный старт → READY home (CONTRACT §5.2)

`am force-stop` → sleep 2 с → `logcat -c` → замер времени устройства
(`date +%s%3N`) → `am start -W` (TotalTime записывается) → опрос logcat до
`READY home`. `readyMs` = время устройства на маркере − время устройства перед
запуском. Погрешность: накладные расходы adb-команды `date` (~100–300 мс) и
инъекции `am start`; оба таймстемпа с одного часового пояса устройства, смещение
часов хоста не влияет.

### Key → FOCUS (CONTRACT §5.5)

Каждая клавиша инъектируется одной shell-командой:
`log -p i -t UIPROTO KEY_<имя>; input keyevent <код>`. Маркер KEY получает
таймстемп устройства перед инъекцией. `FOCUS <itemId>` логирует приложение
из `requestAnimationFrame` или post-frame callback после отрисовки кольца (CONTRACT §4).
Латентность = FOCUS(device) − KEY(device): оба таймстемпа с часов устройства,
смещение часов хоста не требуется. Интервал включает запуск `input keyevent`,
доставку в Activity и отрисовку состояния фокуса в JS или Flutter до `Log.i`.
Смещение часов хост↔устройство оценивается один раз при старте
(`date +%s%3N` сразу после чтения хост-времени; погрешность = RTT adb) и записано
в summary.json как `clockOffsetMs` — справочно, для проверки согласованности.

Примечание tv34: `input keyevent 23` — это KEYCODE_DPAD_CENTER, а не ENTER;
ENTER — 66 (KEYCODE_ENTER). Проверено эмпирически; в коде `KEY_ENTER = 66`.

### Кадры (CONTRACT §5.5, исправление 2026-12-18)

Пустой FrameTimeline — дефект эмулятора, а не результат; порядок источников:

1. `dumpsys SurfaceFlinger --list` во время скролла: перечисляются слои,
   содержащие имя пакета (окно приложения); вывод сохранён.
2. Для каждого такого слоя `dumpsys SurfaceFlinger --latency <layer>`: строки
   «desired actual frame» (наноактивности), actual != 0 — реальный кадр;
   интервалы между кадрами → p50/p95. Первый слой с кадрами становится
   источником (`frames.source = surfaceflinger-latency:<layer>`). На Android 36
   имя извлекается из `RequestedLayerState{…}`. Для Flutter приоритет у буфера
   SurfaceView (BLAST), который также измеряется во время показа оверлея плеера.
3. Трейс perfetto с `android.surfaceflinger.frametimeline` (конфиг
   `measure/frametimeline.pbtx`) снимается на весь скролл-сценарий и на фазу
   плеера и сохраняется как сырой артефакт (`perfetto-<фаза>.pbtx`). Размер
   <2 КБ (только метаданные) помечается как `empty: true` + отметка в
   `notAvailable` — дефект, не результат.
4. Если кадров нет ни в одном слое — в `notAvailable` явно пишется «эмулятор
   не выдаёт кадров» (код-путь сохранён для ТВ).
5. `dumpsys gfxinfo <pkg> framestats` остаётся справочным источником для фазы
   плеера (сводка по окну: Total frames, Janky, перцентили 50/95/99).

На tv34 (GPU swiftshader) трейс скролла пуст (~780 байт, только метаданные) —
зафиксировано как ограничение эмулятора; трейс плеера содержит данные (~187 КБ).

- Конфиг perfetto подаётся через stdin (`perfetto -c - --txt --out …`): чтение
  файла-конфига из /data/local/tmp на tv34 отклоняется (SELinux, errno 13);
  вывод — в /data/misc/perfetto-traces/, забирается `adb pull`.

### Память (CONTRACT §5.3)

`ps -A` → процессы приложения по имени пакета (`<pkg>` и `<pkg>:sandboxed_process*`)
и по UID (`dumpsys package` → userId, если присутствует). На каждый pid —
`dumpsys meminfo <pid>`, строка TOTAL, первая колонка — Pss Total (Кб).
Итог: суммарный PSS + PSS каждого процесса.

Ограничение tv34: WebView-рендерер живёт как изолированный процесс системного
WebView (`com.google.android.webview:sandboxed_process0`, UID `u0_i*`, родитель —
webview_zygote) и не атрибутируется к приложению ни по имени, ни по UID;
в summary попадает только главный процесс приложения.

### Плеер и утечки (CONTRACT §5.6–§5.7)

Плеер: OK → `READY details` → OK → `READY player`; оверлей каждые 2 с в течение
30 с (любая клавиша показывает оверлей); gfxinfo + PSS во время воспроизведения;
Back×2. Утечки: 20 циклов home → details → player (5 с) → back → back;
PSS после циклов 1, 10, 20; буфер logcat очищается перед каждым циклом, чтобы
`wait_marker` не находил устаревшие маркеры.

## Вывод

`summary.json` — все числа; `summary.md` — таблица «Показатель | Значение»;
сырые файлы (am-start, logcat, meminfo, gfxinfo, perfetto) — в том же каталоге.
Данные синтетические, приватных значений логи не содержат (CONTRACT §5.8).

## Бюджеты (CONTRACT §5, против Compose)

PSS ≤ +20 МиБ; холодный готовый p95 ≤ +250 мс; фокус p95 ≤ 100 мс;
кадр p95 ≤ 33.3 мс, включая видео.
