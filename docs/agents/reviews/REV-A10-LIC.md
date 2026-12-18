# REV-A10-LIC — экран лицензий и генерация

**Вердикт — merge после правок.** Один и тот же набор заявленных входов даёт разные тексты npm-лицензий, часть уведомлений отсутствует на экране, а тест полноты пропускает общий пробел генератора и его контрольного списка.

Ревью от 2026-12-15. Автор Gemini, ветка `a10-lic-licenses-screen` на `24349c37`, сравнение `main...HEAD` от общей базы `287a4559` (`main` на `3fc83cf9`). Критерии взяты из `.orchestration/queue/116-licenses.md` и задания ревью. [Отчёт автора](../reports/A10-LIC.md), [инвентаризация](../reports/RELEASE-INVENTORY.md).

## Критерии приёмки

| Пункт | Результат | Свидетельство |
| --- | --- | --- |
| Генерация из реального `releaseRuntimeClasspath` и поставка манифеста | Выполнено для текущего внешнего графа | Независимый просмотр дал 139 уникальных внешних координат и три локальных AAR. Все 142 ID есть в контрольном списке и манифесте. В каждом APK гейта 145 записей. `gradle/licenses.gradle.kts:589–621`, `app-tv/build.gradle.kts:65–72`. |
| Офлайн, воспроизводимость, Configuration Cache, скорость | Частично | Офлайн-прогоны сохраняют и переиспользуют Configuration Cache. Прогретая задача `UP-TO-DATE`. Два npm-файла меняются в зависимости от состояния `node_modules`. `gradle/licenses.gradle.kts:64–66,335–355`. |
| Точные тексты по POM и содержимому артефактов | Частично | 10 координат сверены ниже. У ExoplayerHdrUtils тип MIT определён верно, текст в его записи неполный. `gradle/licenses.gradle.kts:154–170,520–529,554`. |
| Notices движка, native и production-бандла телефона | Частично | Все шесть файлов движка и четыре файла аудиодекодера совпадают с AAR. Есть пропуски в доступном на экране наборе NextLib и веб-пакетов, а также неверный заголовок playback-compat. `gradle/licenses.gradle.kts:218–365`. |
| Новый артефакт без лицензии останавливает сборку, тест контролирует полноту | Частично | M1 и M2 остановили генерацию, M3 пережил принудительный запуск теста. `gradle/licenses.gradle.kts:104–126,195–204,210–214`, `OpenSourceLicensesTest.kt:107–120`. |
| Чтение вне главного потока, время жизни ресурсов, объём работы UI | Частично | Чтение и разбор выполняются на `Dispatchers.IO`, потоки закрываются, состояние принадлежит композиции. Экран сразу компонует 145 строк. `OpenSourceLicenses.kt:43–88,93–126`, `Panels.kt:96–97`. |

## Находки

| Важность и вердикт | Место | Сценарий и свидетельство | Критерий правки |
| --- | --- | --- | --- |
| P1 · ПОДТВЕРЖДЕНО | `gradle/licenses.gradle.kts:64–66,335–355,586`, `app-tv/build.gradle.kts:29–41,65–74` | Два принудительных запуска с установленным npm-деревом дали одинаковые SHA-256. Третий с теми же заявленными входами и временно убранным `node_modules` изменил ровно два npm-текста. В гейт-APK попали именно сокращённые тексты без строки copyright. Штатная установка npm идёт отдельной задачей без зависимости со стороны генератора, а файлы LICENSE из неё отсутствуют среди входов генератора. Полные MIT-тексты уже лежат в APK в `assets/remote/licenses/Solid.txt`, однако обе строки экрана открывают сокращённые копии. | Брать полные лицензии одной закреплённой версии из объявленных входов. Чистая и прогретая офлайн-генерация должны дать одинаковые байты. |
| P1 · ПОДТВЕРЖДЕНО | `gradle/licenses.gradle.kts:154–170,520–529,554` | Модуль `com.suyashbelekar:exoplayerhdrutils:0.3.0` помечен MIT по POM. В его AAR нет LICENSE, поэтому экран открывает шаблон без copyright и полного отказа от гарантий и ответственности. Закреплённый upstream LICENSE полный, его копия уже поставляется как `hdr-LICENSE` в другой записи playback-compat. [LICENSE конкретного коммита](https://raw.githubusercontent.com/suyash192/ExoplayerHdrUtils/fa119aa4a9ad915c4489339ce946828a0601ec68/LICENSE). | Собственная запись модуля открывает полный текст с атрибуцией. Сокращённый шаблон не проходит проверку полноты. |
| P1 · ПОДТВЕРЖДЕНО | `gradle/licenses.gradle.kts:278–303,335–364,576–586` | В ARM64 APK есть `libass.so` и семь лицензий из NextLib AAR в `assets/native-dependencies/`, включая libass, FriBidi, FreeType и libunibreak. Запись NextLib открывает только три локальных текста. Для телефона production sourcemap указывает на `@solidjs/signals@2.0.4`, а JS побайтно совпал с APK. Уведомление signals есть в `assets/remote/licenses/Solid.txt`, записи или ссылки на него с экрана нет. | Сделать доступными с экрана notices поставленных native-компонентов и всех реально вошедших в веб-бандл пакетов. |
| P1 · ПОДТВЕРЖДЕНО | `gradle/licenses.gradle.kts:104–115,210–214`, `OpenSourceLicensesTest.kt:107–120`, `app-tv/build.gradle.kts:73–75` | Генератор составляет ожидаемые ID в том же цикле, что и манифест. M3 имитирует пропуск `androidx.media3:media3-container:1.11.1` на входе цикла. После удаления ID из обоих выходов тест сначала оказался `UP-TO-DATE`, затем при `--rerun` реально выполнился и дал 4/4 зелёных. Проверки контрольных координат и минимального размера списка также прошли. M1 и M2 подтверждают, что генератор отклоняет новые артефакты без лицензии, когда они доходят до проверки. | Сверять манифест с независимо полученным списком фактических артефактов. Объявить проверяемые файлы входами проверки, чтобы изменения инвалидировали предыдущий результат. |
| P2 · ПОДТВЕРЖДЕНО | `gradle/licenses.gradle.kts:313,327`, `third_party/playback-compat/cpu-features-LICENSE:2` | Заголовок и метка playback-compat указывают BSD для cpu-features и не упоминают Apache-2.0. Сам файл cpu-features содержит Apache-2.0, в том числе в сгенерированном уведомлении. | Согласовать метки с опубликованными текстами. |
| P2 · ВЕРОЯТНО | `OpenSourceLicenses.kt:61–88`, `Panels.kt:96–97,115–118` | При получении манифеста и при возврате из текста `Column.verticalScroll` компонует и измеряет сразу 145 строк. На холодном входе скелетон может получить первый кадр раньше результата, поэтому одноразовый эффект `OptionSheet` выбирает нижнюю кнопку, пока целевая строка ещё отсутствует. При возврате из текста манифест уже доступен и `lastOpenedId` указывает на прежнюю строку. Фактический фокус и время кадра остались без замера. | Ограничить работу видимой областью и проверить D-pad после асинхронной загрузки и возврата из текста. [Требования производительности](../../27-ui-performance.md). |

## Выборочная сверка 10 координат

Проверены локальные POM разрешённых версий, родительские POM при наследовании, содержимое JAR/AAR и сгенерированные тексты в ARM64 release APK. Отсутствие встроенного LICENSE означает отсутствие файлов `LICENSE*` / `NOTICE*` / `COPYING*` в архиве и его `classes.jar` в рамках этой сверки.

| Артефакт | POM / LICENSE | Результат в APK |
| --- | --- | --- |
| `com.github.seancfoley:ipaddress:5.6.2` | Apache-2.0 в POM | Apache-2.0 из локального полного текста. |
| `com.google.zxing:core:3.5.3` | Apache-2.0 в `zxing-parent:3.5.3` | Apache-2.0 из локального полного текста. |
| `androidx.media3:media3-exoplayer:1.11.1` | Apache-2.0 в POM | Полный стандартный текст Apache-2.0. |
| `io.ktor:ktor-server-cio-jvm:3.6.2` | Apache-2.0 в POM | Полный стандартный текст Apache-2.0. |
| `com.squareup.okhttp3:okhttp-android:5.5.1` | Apache-2.0 в POM | Полный стандартный текст Apache-2.0. |
| `org.jetbrains.kotlin:kotlin-stdlib:2.4.21` | Apache-2.0 в POM | Полный стандартный текст Apache-2.0. |
| `com.google.guava:guava:33.3.1-android` | Apache-2.0 в `guava-parent:33.3.1-android` | Полный стандартный текст Apache-2.0. |
| `org.slf4j:slf4j-api:2.0.20` | MIT через `slf4j-parent` и `slf4j-bom`, JAR `META-INF/LICENSE.txt` | Совпадает с JAR, включая уведомление QOS.ch. |
| `androidx.datastore:datastore-preferences-external-protobuf:1.3.0` | BSD-3-Clause в POM и в LICENSE внутри `classes.jar` | Совпадает с текстом AAR. |
| `com.suyashbelekar:exoplayerhdrutils:0.3.0` | MIT в POM и в LICENSE закреплённого коммита | Шаблон без copyright автора и полного текста. |

## Native-уведомления и распространение

- SHA-256 AAR nuvio-engine совпал с `gradle/engine.properties`. Все шесть файлов `LICENSE/NOTICE` из `classes.jar!/META-INF/` присутствуют в сгенерированном уведомлении с исходным содержимым после обрезания конечных пробелов. Пути относятся к форку Plasma, версия `0.1.8-plasma.1`. Проверка полного соответствующего комплекта исходников движка и приложения остаётся частью выпуска. [Контракт движка](../../../engine/embedded/README.md), [GPLv3 §6](https://gcc.gnu.org/onlinedocs/libstdc%2B%2B/manual/appendix_gpl.html).
- Четыре файла уведомлений `io.put:media3-ffmpeg-decoder:1.11.1+1`, включая LGPL-2.1-or-later и NOTICE с точкой доступа к соответствующим исходникам, побайтно совпали с копиями в AAR до форматирования генератором. APK также сохраняет оригинальные ресурсы META-INF, включая `ffmpeg-build.txt`. README содержит точную ссылку на исходники, инструкцию замены и переподписи. Фактическую доступность соответствующих исходников вместе с выпускаемым APK и успешную перелинковку этим ревью не подтверждали. [Проверенный артефакт и инструкция](../../../third_party/media3-ffmpeg-decoder/README.md), [LGPLv2.1 §6](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.dbk).
- NextLib показывает GPLv3, LGPLv3 и dav1d, playback-compat — GPLv3 и пять локальных текстов, включая ошибочно подписанный cpu-features. Полный комплект для распространения включает соответствующие исходники и применимый способ модификации или перелинковки LGPL-частей. Полнота такого комплекта остаётся открыта для релизного A10. [NextLib и рецепт сборки](../../../third_party/nextlib-media3ext/README.md), [playback-compat](../../../third_party/playback-compat/README.md), [LGPLv3 §4](https://www.gnu.org/software/libunistring/manual/libunistring.html).

## Прогоны

Все 2026-12-15. JDK 21.0.13.1, Gradle 9.9.1, AGP 9.5.1, Kotlin 2.4.21, Serialization 1.13.0, Node 24.15.0, pnpm 12.5.1, Vite 8.4.0.

| Команда | Код, время, результат |
| --- | --- |
| `./gradlew test :app-tv:assembleDebug :app-tv:assembleRelease` | 0, 35,697 с. Единственный прогон гейта, `BUILD SUCCESSFUL`, 298 задач, Configuration Cache сохранён. Генерация и `:app-tv:testDebugUnitTest` взяты `FROM-CACHE`. Выпущены debug и unsigned release APK, по три ABI-варианта. |
| `./gradlew :app-tv:generateLicenseNotices --offline --no-build-cache --configuration-cache --rerun-tasks` | 0 / 0 / 0, 4,018 / 3,425 / 3,610 с. Первый прогон сохранил Configuration Cache, два следующих переиспользовали его. Время включает перезапуск генератора, проверки AAR и патча NextLib. Первые два прогона дали один набор хешей. Третий, без `node_modules`, отличался только хешами `npm-_solidjs_web-2.0.4.txt` и `npm-solid-js-2.0.4.txt` и совпал с гейт-APK. |
| `./gradlew :app-tv:generateLicenseNotices --offline --no-build-cache --configuration-cache` | 0, 1,043 с. Configuration Cache переиспользован, генерация `UP-TO-DATE` даже после возвращения `node_modules`. Сравнительный замер полной сборки с main не выполнялся. |
| `./gradlew :app-tv:testDebugUnitTest --tests '*OpenSourceLicensesTest*' --offline --no-build-cache` | 0, 5,534 с, 4/4. |
| `./gradlew :app-tv:reviewReleaseArtifacts --offline --no-configuration-cache -I <init>` | 0, 1,240 с. Временная диагностическая задача читала `incoming.artifactView` с фильтром внешних модулей и файлов и сопоставляла ID с выходами генерации. Выведено 140 внешних записей, 139 уникальных после дедупликации `androidx.core:core`, плюс три локальных AAR. Множества совпали. Первое диагностическое чтение без исключения внутренних проектных компонентов завершилось с exit 1 за 7,866 с из-за неоднозначности вариантов `:ui:design`. |
| В `remote-web`: `NODE_ENV=production SOURCE_DATE_EPOCH=0 REMOTE_WEB_OUT=<tmp> node node_modules/vite/bin/vite.js build --mode production --sourcemap hidden` | 0, 3,330 с. JS побайтно совпал с ARM64 release APK, SHA-256 `897414ea47d3463348f3ef63b139301c86bd038489d77ce4211441fc66060641`. Sourcemap показывает только три npm-пакета в JS: solid-js, @solidjs/web и @solidjs/signals. |

## Мутации

Временные init-скрипты, Maven-репозиторий и фикстуры находились вне Git. В M3 правились и восстанавливались только два файла в `app-tv/build/generated/licenses/`.

| Мутация | Команда и результат |
| --- | --- |
| M1. Добавлен `releaseRuntimeOnly("review.fixture:no-license:1.0")`. Локальный Maven-репозиторий содержит JAR без LICENSE/NOTICE и POM без `licenses`. | `./gradlew :app-tv:generateLicenseNotices --offline --no-build-cache --no-configuration-cache -I <init>`, exit 1, 8,096 с. Генератор отклонил `review.fixture:no-license:1.0` с `No license metadata found`. |
| M2. Добавлен `releaseRuntimeOnly(files("no-license.jar"))` с тем же JAR. | Та же команда с вариантом добавления локального файла, exit 1, 2,958 с. Генератор отклонил `no-license.jar` с `Unmapped local file artifact`. |
| M3. Существующий `androidx.media3:media3-container:1.11.1` удалён из манифеста и ожидаемых ID одновременно. | `./gradlew :app-tv:testDebugUnitTest --tests '*OpenSourceLicensesTest*' --offline --no-build-cache -x :app-tv:generateLicenseNotices`, exit 0, 2,587 с, тест `UP-TO-DATE`. Повтор с `--rerun` у задачи теста, exit 0, 2,771 с, новый XML показал 4/4 и прошедшую проверку полноты. **Мутация выжила.** |

## UI и ограничения проверки

Путь `AboutSection.kt:101,107` открывает панель по существующей строке настроек. Проверка кода подтверждает использование токенов, `produceState` в композиции, `withContext(Dispatchers.IO)`, `use` для манифеста и `useLines` для текста. Долгоживущих ссылок на `Context` или статического кеша записей в диффе нет. Состояния загрузки, ошибки чтения и содержимого предусмотрены. JSON ошибки разбора не входят в ветку `IOException`, такой вход в собранных APK не наблюдался.

Эмулятор и физический ТВ исключены заданием. Скриншоты, читаемость длинных названий, фактический фокус, прокрутка, плавность и утечки по замерам не проверены. Аппаратные пункты → A02, не проверено. Отдельный `lintDebug`, тесты live-сервисов и выпуск подписанного APK выходили за гейт ревью.

## Сверка отчёта автора

- Заявления об `--offline`, Configuration Cache, 145 записях, шести движковых текстах и сбое на обычном неизвестном артефакте подтверждены в указанных сценариях.
- Покрытие 142 ID, заявленное в отчёте автора, описывает результат сравнения двух файлов одного генератора. M3 показала, что это сравнение не выявляет общий пропуск. Две записи прямых npm-зависимостей есть. В реальном бандле также присутствует signals, а содержание двух показанных лицензий зависит от порядка установки.
- Авторский гейт включает `lintDebug`. Единственный прогон ревью прошёл в заданном объёме без lint. Авторский тайминговый сбой в этом прогоне не повторился.

## Вопросы и границы

Публикация соответствующих исходников и проверка перелинковки относятся к релизной приёмке. Изменён только этот отчёт. Проверка локальных ссылок `python3 docs/agents/check-links.py docs/agents/reviews/REV-A10-LIC.md` прошла, exit 0 за 0,069 с.
