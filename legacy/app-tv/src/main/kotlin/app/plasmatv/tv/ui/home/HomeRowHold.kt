package app.plasmatv.tv.ui.home

import app.plasmatv.core.model.media.MediaId
import app.plasmatv.tv.ui.FocusHeld
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.HomeRow

/**
 * Обновление рядов главной по таблице §7 исследования startup-sync-freshness-2026-12 (ДС 7.8,
 * решение владельца 2026-12-16): состав под фокусом ждёт ухода фокуса ([FocusHeld], как A58),
 * прогресс/статус и всё вне фокуса приземляются сразу; появление/опустение ряда, который стоит
 * выше или на месте фокуса, откладывается — вставка/удаление там сдвигает строки под курсором —
 * и приземляется, когда фокус приходит на него или выше ([approach]), либо когда фокуса нет.
 *
 * [shown] — текущее значение строки, [publish] — приземление, [focused] — строка с фокусом,
 * [place] — логическое место строки в списке рядов (0: верхняя строка); ряды каталога ниже рядов
 * истории — у них место больше любого ряда из истории.
 */
class HomeRowHold(
    private val shown: (String) -> HomeRow?,
    private val publish: (String, HomeRow?) -> Unit,
    private val focused: () -> String?,
    private val place: (String) -> Int,
) {
    private val userChanges = mutableMapOf<String, MutableMap<MediaId, Any>>()

    fun hasUserChanges(sectionId: String): Boolean = !userChanges[sectionId].isNullOrEmpty()

    fun userChanged(sectionId: String, media: MediaId, token: Any) {
        if (media in ids(shown(sectionId))) userChanges.getOrPut(sectionId) { mutableMapOf() }[media] = token
    }

    fun userChangeRolledBack(sectionId: String, media: MediaId, token: Any) {
        val changes = userChanges[sectionId] ?: return
        if (changes[media] === token) changes.remove(media)
    }

    private fun ids(row: HomeRow?): List<MediaId> =
        (row?.state as? LoadState.Content)?.value.orEmpty().map { it.id }

    private val pending = HashMap<String, HomeRow?>()
    /** [FocusHeld] не хранит null (релиз через `!!`): опустение ряда — значение-обёртка. */
    private class HeldRow(val row: HomeRow?)
    private val held = FocusHeld<HeldRow>(land = { id, held -> publish(id, held.row) })

    /**
     * [row] — новое значение строки [sectionId]. Состав под фокусом держится ([FocusHeld]);
     * появление/опустение ряда на месте фокуса или ниже фокуса откладывается ([pending]),
     * остальное приземляется сразу. При [replacingPlaceholder] карточки скрыты под блоком:
     * непустой список заменяет их сразу, сохраняя сам ряд на месте.
     */
    fun submit(sectionId: String, row: HomeRow?, replacingPlaceholder: Boolean = false) {
        val current = shown(sectionId)
        val changesByUser = userChanges[sectionId]
        val before = ids(current)
        val after = ids(row)
        val confirmed = changesByUser.orEmpty().keys.filter { id ->
            id !in after || current?.continueEntries?.get(id)?.episode != row?.continueEntries?.get(id)?.episode ||
                current?.upNext?.get(id)?.episode != row?.upNext?.get(id)?.episode
        }.toSet()
        val userOnly = confirmed.isNotEmpty() && before.filterNot(confirmed::contains) == after.filterNot(confirmed::contains)
        val force = userOnly || (replacingPlaceholder && before.isNotEmpty() && after.isNotEmpty())
        val countChanged = (current == null) != (row == null)
        val focusRow = focused()
        if (!force && countChanged && focusRow != null && focusRow != sectionId && place(focusRow) >= place(sectionId)) {
            pending[sectionId] = row
            return
        }
        pending.remove(sectionId)
        // Опустение ряда под собственным фокусом — смена состава (таблица §7): не выдёргивать карточку
        // из-под курсора, [FocusHeld] держит до ухода фокуса.
        val changes = replacesShownCards(current, row) || (countChanged && focused() == sectionId)
        held.submit(sectionId, HeldRow(row), force = force, changes = changes)
        if (shown(sectionId) == row) changesByUser?.keys?.removeAll(confirmed)
    }

    /**
     * Фокус пришёл в строку [sectionId] (null: нет): отложенные строки, вставка которых больше не
     * сдвигает фокус (фокус на месте ряда или выше него, либо фокуса нет), приземляются;
     * отложенное под фокусом — ждёт ухода.
     */
    fun approach(sectionId: String?) {
        // Menu focus can move to the row below before the write begins.
        if (sectionId == null || (held.focused != null && held.focused != sectionId)) userChanges.clear()
        pending.keys.filter { sectionId == null || place(sectionId) <= place(it) }.toList()
            .forEach { publish(it, pending.remove(it)) }
        held.focus(sectionId)
    }

    /** Конфигурация сменилась: строки пересобираются, отложенное не удерживается. */
    fun clearPending() {
        pending.clear()
        userChanges.clear()
    }
}
