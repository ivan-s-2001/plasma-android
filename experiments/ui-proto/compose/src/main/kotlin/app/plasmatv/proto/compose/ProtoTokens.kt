package app.plasmatv.proto.compose

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.dp

/**
 * Токены, скопированные из ui/design/src/main/kotlin/app/plasmatv/design/Tokens.kt
 * (Plasma 1.0.0) + размеры CONTRACT §3. Прототип не зависит от основных модулей.
 */
object ProtoColors {
    val Bg = Color(0xFF0A0A0F) // PlasmaColors.Bg
    val Surface1 = Color(0xFF121219)
    val Surface2 = Color(0xFF1A1A23)
    val Surface3 = Color(0xFF24242F)
    val Surface4 = Color(0xFF2F2F3B)
    val Stroke = Color(0xFF34343F)
    val TextPrimary = Color(0xFFF4F3F8)
    val TextSecondary = Color(0xFFB9B7C6)
    val TextTertiary = Color(0xFF8A889C)
    val Focus = Color.White // PlasmaColors.Focus
    val Plasma = Color(0xFFC7B6F7)
    val PlasmaContainer = Color(0xFF2B2645)
    val Video = Color.Black // PlasmaColors.Video
    // Подпись карточки (макет home.html: #FFFFFFE6).
    val CaptionText = Color.White.copy(alpha = 0.90f)
}

/**
 * Значения скримов/градиентов макетов (CONTRACT §3, owner 2026-12-19).
 * Исходник — инлайн-стили макетов docs/design/design/screens (дом, детали,
 * плеер); правило масштаба ДС 18 §2: px макета ÷ 2 = dp; alpha —
 * шестнадцатеричные компоненты макета
 * (EB=0.92, 99=0.60, D9=0.85, 8C=0.55, F2=0.95, B3=0.70, 66=0.40, 40=0.25,
 * CC=0.80, E6=0.90).
 */
object ProtoScrim {
    // Левый горизонтальный скрим поверх backdrop (home.html/details-movie.html):
    // 90deg #0A0A0F 0px, EB 760px, 99 1180px, 00 1600px → в dp 0/380/590/800.
    val H0 = Color(0xFF0A0A0F)
    val H760 = H0.copy(alpha = 0.92f)
    val H1180 = H0.copy(alpha = 0.60f)
    val H1600 = Color.Transparent
    // Виньетка рельса (home.html, z4): D9 0px, 8C 110px, 00 260px → в dp 0/55/130.
    val Rail0 = H0.copy(alpha = 0.85f)
    val Rail110 = H0.copy(alpha = 0.55f)
    val Rail260 = Color.Transparent
    // Затемнение при раскрытом меню (home-menu-open.html, z4, вся ширина):
    // 90deg #0A0A0F 0px, F2 400px, B3 640px, 66 1000px, 40 100% → в dp 0/200/320/500/960.
    val Menu0 = H0
    val Menu200 = H0.copy(alpha = 0.95f)
    val Menu320 = H0.copy(alpha = 0.70f)
    val Menu500 = H0.copy(alpha = 0.40f)
    val MenuEnd = H0.copy(alpha = 0.25f)
    // Нижний градиент под подписью карточки (home.html): 180deg 00 0% → E6 100%.
    val CaptionEnd = H0.copy(alpha = 0.90f)
    // Плеер (player.html): верхний shade CC 0% → 00 100% (260px = 130dp);
    // нижний 00 0% → B3 60% → E6 100% (340px = 170dp).
    val PlayerTop = H0.copy(alpha = 0.80f)
    val PlayerBottom60 = H0.copy(alpha = 0.70f)
    val PlayerBottomEnd = H0.copy(alpha = 0.90f)
}

object ProtoSpace {
    val x1 = 4.dp
    val x2 = 8.dp
    val x3 = 12.dp
    val x4 = 16.dp
    val x5 = 20.dp
    val x6 = 24.dp
    val x8 = 32.dp
    val ContentStart = 112.dp // PlasmaSpace.ContentStart
    val SafeTop = 28.dp // PlasmaSpace.SafeTop
    val SafeEnd = 48.dp // PlasmaSpace.SafeEnd
}

object ProtoSize {
    // CONTRACT §3.1: постер 150×225 dp, зазор 16 dp.
    val PosterWidth = 150.dp
    val PosterHeight = 225.dp
    val PosterGap = 16.dp
    val RowGap = 32.dp
    val RowTitleHeight = 24.dp
    val RowTitleGap = 12.dp
    // CONTRACT §3.1: герой 300 dp; рельс 80/260 dp.
    val HeroHeight = 300.dp
    val RailCollapsed = 80.dp
    val RailExpanded = 260.dp
    // CONTRACT §3.1: кольцо фокуса 3 dp белое.
    val FocusRingWidth = 3.dp
    val CardRadius = 8.dp
    val RailIcon = 18.dp // PlasmaSize.RailIcon
    val RailItem = 40.dp // PlasmaSize.RailItem
    val PlayerIcon = 20.dp // PlasmaSize.PlayerIcon
    val PlayerPlayIcon = 26.dp // PlasmaSize.PlayerPlayIcon
    val Progress = 4.dp // PlasmaSize.Progress
    val Button = 44.dp // PlasmaSize.Button
    // CONTRACT §3 визуальные эффекты (макеты, px ÷ 2, ДС 18 §2):
    // backdrop прижат к правому краю ~1600×760px → 800×380dp, покрывает верх ~760px.
    val HeroBackdropWidth = 800.dp
    val HeroBackdropHeight = 380.dp
    // Левый скрим 1600px → 800dp; виньетка рельса 260px → 130dp.
    val ScrimHWidth = 800.dp
    val RailScrimWidth = 130.dp
    // Ряды перекрывают нижнюю часть backdrop-зоны (как веб-прототип, ROWS_TOP 270):
    // заголовок ряда 24 + зазор 12 + карточка 225 = 270+261 = 531 < 540 — подписи видны.
    val RowsTop = 270.dp
    // Details: backdrop макета 1360×1080px → 680dp × весь экран.
    val DetailsBackdropWidth = 680.dp
    // Player: верхний shade 260px → 130dp, нижний 340px → 170dp.
    val PlayerTopShade = 130.dp
    val PlayerBottomShade = 170.dp
    // Hero-текст макета: left 224px (112dp), top 128px → 64dp, ширина 1040px → 520dp.
    val HeroTextWidth = 520.dp
    val HeroTextTop = 64.dp
}

object ProtoMotion {
    const val CardScaleMs = 150 // CONTRACT §3.1: масштаб 1.1 за 150 мс
    const val CardScale = 1.1f
    const val HeroDwellMs = 250L // CONTRACT §3.1: кроссфейд через 250 мс после устойчивого фокуса
    const val HeroFadeMs = 250
    const val ImageFadeMs = 150 // CONTRACT §2: появление картинки за 150 мс после скелетона
    const val OverlayIdleMs = 4_000L // CONTRACT §3.3: оверлей прячется через 4 с простоя
    const val SeekStepMs = 10_000L // CONTRACT §3.3: ±10 с
    const val OverlayPollMs = 500L
    // Масштабы фокуса из макетов (CONTRACT §3, п. про эффекты):
    // кнопки деталей 1.04 (details-movie.html), кнопки плеера 1.08 (player.html).
    const val DetailsFocusScale = 1.04f
    const val PlayerFocusScale = 1.08f
    // Тени макетов в эквиваленте elevation Compose: 0 16px 48px rgba(0,0,0,.6)
    // → карточка 16.dp (размытие ≈ 24dp); плеер 0 12px 32px rgba(0,0,0,.5) → 8.dp.
    const val CardShadowElevation = 16f
    const val PlayerShadowElevation = 8f
}