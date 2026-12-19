package app.plasmatv.proto.compose

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos

/**
 * tsx-флейвор (задача 199e): сгенерированное дерево Home
 * (tools/tsx-ui-compiler из experiments/ui-proto/tsx/Home.tsx) + порт из
 * ProtoAppState. Клавиши дома маршрутизируются тем же ProtoAppState, что у
 * reference (rememberedColumns, меню рельса); зона материализует карточки и
 * даёт реальный фокус по ID через реестр TsxFocusRegistry (исполнитель §7:
 * запрос в runCatching, повтор по кадрам до подтверждения).
 *
 * READY home (CONTRACT §2/§4, как у reference): фокус на r0i0 и все
 * смонтированные постеры первой строки декодированы — состояние картинок
 * приходит через реестр (PosterImage → TsxFocusRegistry.posterLoaded).
 */
@Composable
fun HomeEntry(state: ProtoAppState) {
    val scope = rememberCoroutineScope()
    val actions = remember(state) { TsxHomeBindings(state, scope) }
    val snapshot by actions.snapshots.collectAsState()
    var readyLogged by remember { mutableStateOf(false) }

    LaunchedEffect(snapshot, state.focusRow, state.focusCol, state.menuOpen, state.menuIndex) {
        if (snapshot !is HomeUi.Ready) return@LaunchedEffect
        if (state.menuOpen) {
            // Фокус на секцию меню по индексу (как railRequesters у reference).
            val section = SectionUi.entries.getOrNull(state.menuIndex)
            if (section != null) {
                val target = "rail.${section.wire}"
                var attempts = 0
                while (attempts < 40 && TsxFocusRegistry.focusedId != target) {
                    withFrameNanos { }
                    TsxFocusRegistry.request(target)
                    attempts++
                }
            }
            return@LaunchedEffect
        }
        // Фокус на карточку навигации по ID (колонка из rememberedColumns).
        val target = "r${state.focusRow}i${state.focusCol}"
        var attempts = 0
        while (attempts < 40 && TsxFocusRegistry.focusedId != target) {
            withFrameNanos { }
            TsxFocusRegistry.request(target)
            attempts++
        }
        // READY home: фокус на r0i0 + все смонтированные постеры первой строки.
        if (readyLogged || state.focusRow != 0 || state.focusCol != 0 ||
            TsxFocusRegistry.focusedId != "r0i0") return@LaunchedEffect
        val row0 = state.rows?.getOrNull(0)
        var waited = 0
        while (row0 != null && waited < 120 && row0.items.any {
                it.poster != null && !TsxFocusRegistry.isPosterLoaded(it.poster)
            }) {
            withFrameNanos { }
            waited++
        }
        withFrameNanos { ProtoLog.readyHome() }
        readyLogged = true
    }

    HomeScreen(snapshot = snapshot, section = SectionUi.HOME, actions = actions)
}