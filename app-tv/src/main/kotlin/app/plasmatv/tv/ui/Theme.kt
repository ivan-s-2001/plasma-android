package app.plasmatv.tv.ui

import androidx.compose.runtime.Composable

@Composable
fun PlasmaTheme(reducedMotion: Boolean = false, content: @Composable () -> Unit) {
    app.plasmatv.design.PlasmaTheme(reducedMotion = reducedMotion, content = content)
}
