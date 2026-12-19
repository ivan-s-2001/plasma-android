package app.plasmatv.proto.compose

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import app.plasmatv.proto.compose.screens.DetailsScreen
import app.plasmatv.proto.compose.screens.PlayerScreen

/**
 * Переключение экранов (CONTRACT §3). Главная — через HomeEntry: в flavor
 * reference это исходная ветка задачи 194 (loading/error + ручной экран),
 * в flavor tsx — сгенерированное дерево (задача 199d, исследование 8.2).
 * Детали и плеер — общие функции для обоих flavors.
 */
@Composable
fun ProtoApp(state: ProtoAppState) {
    Box(Modifier.fillMaxSize().background(ProtoColors.Bg)) {
        when (state.screen) {
            Screen.HOME -> HomeEntry(state)
            Screen.DETAILS -> DetailsScreen(state)
            Screen.PLAYER -> PlayerScreen(state)
        }
    }
}