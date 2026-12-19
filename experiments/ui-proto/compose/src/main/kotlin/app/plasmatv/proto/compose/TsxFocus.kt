package app.plasmatv.proto.compose

import androidx.compose.ui.focus.FocusRequester

/**
 * Реестр фокус-целей сгенерированной зоны (задача 199d, исследование 8.2 п.2).
 * Карточки генерируемого дерева регистрируют FocusRequester по focusId; хост
 * запрашивает реальный фокус по ID навигации и берёт ID для OK-действия.
 * Сгенерированный код (только flavor tsx) вызывает register/setFocused/clear/
 * posterLoaded; MainActivity — focusedId для OK. В reference-флейворе реестр
 * не используется (R8 удаляет неиспользуемый код).
 */
object TsxFocusRegistry {
    private val targets = mutableMapOf<String, FocusRequester>()
    private val loadedPosters = mutableSetOf<String>()

    /** ID реально сфокусированной карточки (ставится onFocusChanged зоны). */
    var focusedId: String? = null
        private set

    fun register(focusId: String, requester: FocusRequester) {
        targets[focusId] = requester
    }

    fun setFocused(focusId: String) {
        focusedId = focusId
    }

    fun clear(focusId: String) {
        if (focusedId == focusId) focusedId = null
    }

    fun posterLoaded(key: String) {
        loadedPosters.add(key)
    }

    fun isPosterLoaded(key: String): Boolean = loadedPosters.contains(key)

    /**
     * Исполнитель §7: requestFocus без защиты бросает на несмонтированном
     * узле — запрос в runCatching, повтор до подтверждения снаружи.
     */
    fun request(focusId: String): Boolean =
        runCatching { targets[focusId]?.requestFocus() }.getOrNull() ?: false
}