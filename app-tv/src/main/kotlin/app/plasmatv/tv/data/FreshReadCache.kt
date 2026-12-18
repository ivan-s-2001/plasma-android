package app.plasmatv.tv.data

/**
 * A60-6 (пункт 2): кеш короткой свежести повторных чтений. Несколько чтений одного ключа подряд
 * в пределах окна [windowMs] возвращают уже прочитанное значение вместо повторного похода к серверу;
 * после окна следующий читает заново. Ключ привязывает запись к цели (адрес/учётная запись), поэтому
 * смена цели naturally начинает новое чтение, а не отдаёт значение старой цели.
 *
 * Инвалидация явная: мутация (запись, отзыв устройства) или смена цели removes запись, и следующий
 * читает свежее значение. Ошибка загрузки не кэшируется — следующий чит повторяет попытку.
 *
 * Параллельные чтения одного ключа не сливаются (это не single-flight): окно свежести убирает
 * повторные последовательные чтения, которые и дают дубли на практике.
 */
internal class FreshReadCache<T>(
    private val windowMs: Long,
    private val now: () -> Long = System::currentTimeMillis,
) {
    private val lock = Any()
    private val entries = HashMap<Any, Entry<T>>()

    /**
     * A60-6 FIX (F1): поколение инвалидаций. [invalidate] и [clear] увеличивают его, а [getOrLoad]
     * запоминает поколение до загрузки и записывает результат в кеш только если поколение не
     * изменилось за время [load]. Иначе чтение, начатое до мутации, после её завершения записало бы
     * устаревшее значение со свежей меткой на всё окно. Вызывающему результат возвращается в любом случае.
     */
    private var generation = 0L

    /** Возвращает свежее значение [key] или читает его через [load] и кладёт в кеш. */
    suspend fun getOrLoad(key: Any, load: suspend () -> T): T {
        val (fresh, generationAtLoad) = synchronized(lock) {
            entries[key]?.takeIf { now() - it.atMs < windowMs } to generation
        }
        if (fresh != null) return fresh.value
        val value = load()
        synchronized(lock) {
            if (generationAtLoad == generation) entries[key] = Entry(value, now())
        }
        return value
    }

    /** Убирает запись [key]: следующий чит [key] читает заново. */
    fun invalidate(key: Any) {
        synchronized(lock) { entries.remove(key); generation++ }
    }

    /** Убирает все записи (смена аккаунта/цели или выход). */
    fun clear() {
        synchronized(lock) { entries.clear(); generation++ }
    }
}

private class Entry<T>(val value: T, val atMs: Long)

/** A60-6 (пункт 2): окно свежести повторных чтений — несколько секунд, общая константа. */
internal const val FRESH_READ_WINDOW_MS = 5_000L