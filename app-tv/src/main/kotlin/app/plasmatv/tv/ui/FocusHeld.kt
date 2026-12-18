package app.plasmatv.tv.ui

/**
 * Обновление, которое меняет то, что пользователь видит под фокусом, не приземляется, пока фокус в
 * строке (A58; ДС 7.8, research startup-sync-freshness-2026-12.md §7): остальные строки приземляются
 * сразу, прогресс/статус под фокусом — тоже сразу. Один механизм для всех рядоподобных фидов;
 * «изменился ли состав» решает вызывающий (сравнение показанного и нового значения).
 *
 * [land] приземляет значение: сразу из [submit], при уходе фокуса из [focus].
 */
class FocusHeld<V>(private val land: (key: String, value: V) -> Unit) {
    private val held = HashMap<String, V>()

    /** Ключ, в котором фокус (null: нет); [submit] держит только при совпадении. */
    var focused: String? = null
        private set

    /** Фокус пришёл в [key] (null: нет): отложенное обновление других строк приземляется сейчас. */
    fun focus(key: String?) {
        focused = key
        held.keys.filter { it != key }.toList().forEach { land(it, held.remove(it)!!) }
    }

    /**
     * [value] — новое значение [key]. Приземляется сразу, когда [force] (повтор держит свою плитку),
     * когда фокус не в [key], или когда [changes] — состав под фокусом не изменился (следующая
     * страница, прогресс/статус); иначе ждёт, пока [focus] уйдёт с [key].
     */
    fun submit(key: String, value: V, force: Boolean, changes: Boolean) {
        if (force || focused != key || !changes) { held.remove(key); land(key, value) } else held[key] = value
    }
}