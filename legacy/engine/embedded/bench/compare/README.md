# Сравнение торрентных движков на ПК

Стенд задачи 215: один клиент и одни сиды для `nuvio-engine` (N), `cash94/rqbit` внутри MonoServer (R) и `ikatson/rqbit` (U). Результаты и выводы — в [ENGINE-COMPARE](../../../../../docs/research/ENGINE-COMPARE.md).

Всё работает внутри `unshare -Urn` без внешней сети: сиды, трекер, движок и клиент не могут выйти в публичные DHT и трекеры. Нужны Linux с разрешёнными user namespaces, `ip`, `tc`, `nft`, Python 3 с libtorrent, Rust, CMake и Ninja.

## Сборка

`$BENCH` — каталог вне git. В нём лежат клоны и сборки: `nuvio` (тег `v0.1.9-plasma.2`), `monoserver-rust` (ветка `rust` репозитория `cash94/MonoServer`, коммит `7b0fb9f6`) и каталоги `target-n`, `target-u`. Libtorrent 2.0.16 (с патчем из клона), Boost 1.86.0 и OpenSSL 3.5.10 берутся из исходников с суммами, которые закреплены в CI `nuvio-engine`.

```sh
cmake -S "$BENCH/nuvio" -B "$BENCH/build-nuvio" -G Ninja -DCMAKE_BUILD_TYPE=Release \
    -DNUVIO_ENGINE_ENABLE_LIBTORRENT=ON -DNUVIO_ENGINE_VERSION_STRING=0.1.9-plasma.2 \
    -DFETCHCONTENT_SOURCE_DIR_NUVIO_BOOST="$BENCH/deps/boost/boost_1_86_0" \
    -DFETCHCONTENT_SOURCE_DIR_NUVIO_LIBTORRENT="$BENCH/deps/lt/libtorrent-rasterbar-2.0.16" \
    -DOPENSSL_ROOT_DIR="$BENCH/deps/openssl/install" -DOPENSSL_USE_STATIC_LIBS=ON \
    -DCMAKE_DISABLE_FIND_PACKAGE_PkgConfig=ON
ninja -C "$BENCH/build-nuvio"

NUVIO_SOURCE_DIR="$BENCH/nuvio" NUVIO_BUILD_DIR="$BENCH/build-nuvio" \
    OPENSSL_DIR="$BENCH/deps/openssl/install" CARGO_TARGET_DIR="$BENCH/target-n" \
    cargo build --release --manifest-path legacy/engine/embedded/bench/compare/nuvio-server/Cargo.toml
CARGO_TARGET_DIR="$BENCH/target-u" \
    cargo build --release --manifest-path legacy/engine/embedded/bench/compare/rqbit-server/Cargo.toml
cargo build --release --locked --manifest-path "$BENCH/monoserver-rust/rust/Cargo.toml"
```

Вариант `R-unpaced` берёт копию MonoServer того же коммита из `$BENCH/monoserver-unpaced`, где в `rust/src/engine.rs` заменено `paced_requests: true` на `false`.

[`size-lib`](size-lib/src/lib.rs) — проба размера библиотеки: `cargo build --release --target <тройка>` с линкером и `CC` из NDK 29.0.14206865 (API 28), затем `llvm-strip --strip-unneeded`. Для U в копии крейта меняются `git` и `rev` на `ikatson/rqbit` `4309d387`.

`Cargo.lock` обвязок в git не хранится: движки закреплены коммитом или тегом, остальные зависимости Cargo выбирает заново.

## Запуск

Нужен `buffering.mp4` из [стенда буфера](../README.md). Файл только читается; в каталоге результатов создаётся жёсткая ссылка, поэтому каталог должен быть на той же файловой системе.

```sh
python3 legacy/engine/embedded/bench/compare/run.py "$BENCH/main60" --bench "$BENCH" \
    --media "$FIXTURE/buffering.mp4" --netem 60ms 1% --rounds 5 \
    --variants N,R,R-checked,U --max-busy 0.35
python3 legacy/engine/embedded/bench/compare/run.py "$BENCH/checks" --bench "$BENCH" \
    --media "$FIXTURE/buffering.mp4" --netem 60ms 1% --variants N,R,U \
    --checks close-before-metadata,seed-loss,two-streams
python3 legacy/engine/embedded/bench/compare/run.py "$BENCH/magnet" --bench "$BENCH" \
    --media "$FIXTURE/buffering.mp4" --netem 60ms 1% --variants N,R,U --public --checks magnet
```

Медленный пир — `--slow-seed 128` (КиБ/с второго сида); для `magnet` нужен `--public`. Таблицы p50 / p95 и сырые строки: `python3 legacy/engine/embedded/bench/compare/summary.py "$BENCH/main60/results.jsonl"`.

Повторный запуск той же команды продолжает прерванную серию: законченные прогоны без чужой нагрузки пропускаются. Каждый результат — строка `results.jsonl`; прогон с долей занятого CPU выше `--max-busy` + 0,1 помечается `loaded` и повторяется, не больше четырёх раз.

## Варианты

| Вариант | Что это |
| --- | --- |
| `N` | настройки приложения: RAM, хранение 256 МиБ, кеш 64 МиБ, профиль BALANCED |
| `R` | MonoServer: кеш 256 МиБ, 120 соединений, DHT, UPnP, uTP и доп. трекеры выключены |
| `R-checked` | то же с `ResponsiveMode=false`: отдаются только проверенные куски |
| `R-unpaced` | MonoServer без темпа запросов по пиру |
| `R-default` | настройки MonoServer по умолчанию по памяти и соединениям |
| `U` | `librqbit` с примером RAM-хранилища без вытеснения, `only_files=[]`, 120 пиров, окно запросов 500 |
| `U-disk` | то же с файловым хранилищем |
| `U-default` | всё по умолчанию: диск, вся раздача, окно запросов 128 |
| `U-w32`, `U-w128` | `U` с другим окном запросов |

Клиент один: один HTTP-поток с `Range`, чтение приостанавливается при буфере 64 МиБ, скорость воспроизведения — длина файла / 220 с, старт после 1 с медиа, после остановки — после 2 с (как в `PlayerLoadControl`). Клиент сравнивает каждый принятый байт с файлом. Это не Media3: декодер, контейнер и чтение индекса MP4 не моделируются.

Задержка и потери `netem` стоят на TCP сидов; между ними и движком — ретранслятор через Unix-сокеты, поэтому движок не видит TCP-потерь, а uTP на этом стенде не проверяется.
