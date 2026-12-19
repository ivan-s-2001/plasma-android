package app.plasmatv.proto.compose

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.style.TextAlign
import app.plasmatv.proto.compose.components.ShimmerBox
import app.plasmatv.proto.compose.screens.HomeScreen

/**
 * reference-флейвор (задача 199d, исследование 8.2 п.1): исходная ветка Home
 * задачи 194 — полный скелетон до прихода data.json, экран ошибки загрузки,
 * затем ручной HomeScreen. Функции перенесены из ProtoApp.kt без изменений.
 */
@Composable
fun HomeEntry(state: ProtoAppState) {
    when {
        state.loadError != null -> ErrorScreen(state.loadError!!)
        state.rows == null -> HomeSkeleton()
        else -> HomeScreen(state, state.rows!!)
    }
}

@Composable
private fun HomeSkeleton() {
    // CONTRACT §2: полный скелетон дома, пока data.json не пришёл.
    Column(Modifier.fillMaxSize().padding(start = ProtoSpace.ContentStart, top = ProtoSpace.SafeTop)) {
        ShimmerBox(Modifier.fillMaxWidth().height(ProtoSize.HeroHeight))
        ShimmerBox(Modifier.fillMaxWidth().padding(top = ProtoSpace.x8).height(ProtoSize.PosterHeight))
        ShimmerBox(Modifier.fillMaxWidth().padding(top = ProtoSpace.x8).height(ProtoSize.PosterHeight))
    }
}

@Composable
private fun ErrorScreen(message: String) {
    Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
        Text(
            "Не удалось загрузить фикстуру: $message",
            color = ProtoColors.TextSecondary,
            textAlign = TextAlign.Center,
            modifier = Modifier.padding(ProtoSpace.x8),
        )
    }
}