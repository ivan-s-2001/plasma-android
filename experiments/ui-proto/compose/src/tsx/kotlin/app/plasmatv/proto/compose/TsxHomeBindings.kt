package app.plasmatv.proto.compose

import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn

/**
 * Порт ядра для сгенерированного дерева (задача 199d, исследование 8.2 п.2):
 * снимок — из ProtoAppState (данные фикстуры и фокус навигации), действия —
 * в существующую навигацию прототипа. HTTP/хранилище порт не передаёт
 * (раздел 4 исследования): адрес картинки разрешает хост через baseUrl.
 */
class TsxHomeBindings(private val state: ProtoAppState, scope: CoroutineScope) : HomePort {

    /** Снимок входа: данные фикстуры, текущий герой и состояние меню рельса. */
    private data class Snapshot(
        val loadError: String?,
        val rows: List<FixtureRow>?,
        val hero: FixtureItem?,
        val menuOpen: Boolean,
        val focusRow: Int,
    )

    override val snapshots: StateFlow<HomeUi> = snapshotFlow {
        Snapshot(state.loadError, state.rows, state.currentItem(), state.menuOpen, state.focusRow)
    }.map { s ->
        when {
            s.loadError != null -> HomeUi.Error(s.loadError, canRetry = true)
            s.rows == null -> HomeUi.Loading
            else -> {
                val heroItem = s.hero ?: s.rows.firstOrNull()?.items?.firstOrNull()
                if (heroItem == null) {
                    HomeUi.Empty("Нет данных фикстуры")
                } else {
                    // 199e: состояние меню рельса — в снимке, чтобы дерево могло
                    // рисовать затемнение/виньетку по макету (CONTRACT §3).
                    HomeUi.Ready(hero = heroUi(heroItem), rows = s.rows.map(::rowUi), menuOpen = s.menuOpen, focusRow = s.focusRow)
                }
            }
        }
    }.stateIn(scope, SharingStarted.Eagerly, HomeUi.Loading)

    /** ArtworkRef — ключ кеша; полный URL разрешает хост (CONTRACT §2). */
    override fun artworkUrl(ref: ArtworkRef?): String =
        if (ref == null) "" else resolveUrl(state.baseUrl, ref.key)

    /** OK на карточке: ID реально сфокусированной карточки из реестра. */
    override fun open(id: String) = state.openById(id)

    /**
     * Повтор загрузки фикстуры — вне объёма спайка: ошибка только от сервера
     * фикстуры, перезапуск делает MainActivity.
     */
    override fun retry() = Unit

    /** Прототип имеет одну секцию (home); рельс ничего не переключает. */
    override fun navigate(section: SectionUi) = Unit

    private fun heroUi(item: FixtureItem): HeroUi = HeroUi(
        id = item.id,
        title = item.title,
        meta = "${item.year} · рейтинг ${item.rating}",
        overview = item.overview,
        backdrop = ArtworkRef(item.backdrop),
    )

    private fun rowUi(row: FixtureRow): RowUi = RowUi(
        id = row.id,
        title = row.title,
        cards = row.items.map { CardUi(it.id, it.title, ArtworkRef(it.poster)) },
    )
}