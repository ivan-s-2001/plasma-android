package app.plasmatv.proto.compose.screens

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.Icon
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateMapOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.focusRestorer
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.tv.material3.Text
import app.plasmatv.proto.compose.FixtureItem
import app.plasmatv.proto.compose.FixtureRow
import app.plasmatv.proto.compose.ProtoAppState
import app.plasmatv.proto.compose.ProtoColors
import app.plasmatv.proto.compose.ProtoLog
import app.plasmatv.proto.compose.ProtoMotion
import app.plasmatv.proto.compose.ProtoScrim
import app.plasmatv.proto.compose.ProtoSize
import app.plasmatv.proto.compose.ProtoSpace
import app.plasmatv.proto.compose.R
import app.plasmatv.proto.compose.components.ShimmerBox
import app.plasmatv.proto.compose.resolveUrl
import coil3.compose.AsyncImage
import coil3.compose.AsyncImagePainter
import kotlinx.coroutines.launch

/**
 * Home (CONTRACT §3.1): рельс слева (80/260 dp), герой с кроссфейдом после
 * dwell 250 мс, 8 горизонтальных рядов по 40 постеров (150×225 dp, зазор 16 dp).
 * Фокус — реальный Compose-фокус; FOCUS-маркер — на первом кадре с кольцом
 * (onFocusChanged + withFrameNanos, CONTRACT §4). READY home — когда постеры
 * первой строки декодированы (не скелетоны) и нарисованы.
 *
 * CONTRACT §3 «Visual effects are mandatory» (макеты home.html /
 * home-menu-open.html): backdrop FULL-BLEED за всем экраном (прижат к правому
 * краю, 800×380 dp), два градиентных скрима, виньетка рельса, затемнение при
 * раскрытом меню, ряды поверх нижней части backdrop-зоны, градиент под
 * подписями карточек, тень и масштаб фокуса карточки.
 */
@Composable
fun HomeScreen(state: ProtoAppState, rows: List<FixtureRow>) {
    val listState = rememberLazyListState()
    val scope = rememberCoroutineScope()
    val cardRequesters = remember {
        Array(ProtoAppState.ROW_COUNT) { Array(ProtoAppState.COL_COUNT) { androidx.compose.ui.focus.FocusRequester() } }
    }
    val railRequesters = remember {
        Array(ProtoAppState.MENU_COUNT) { androidx.compose.ui.focus.FocusRequester() }
    }
    var readyLogged by remember { mutableStateOf(false) }
    // Состояния картинок первой строки: READY home только когда все декодированы.
    val row0States = remember { mutableStateMapOf<Int, AsyncImagePainter.State>() }
    var row0Version by remember { mutableStateOf(0) }

    // Фокус-цель: строка прокручивается в видимую зону, фокус запрашивается
    // после кадра (узел смонтирован) и повторяется, пока onFocusChanged не
    // подтвердит фокус на карточке (исполнитель §7: requestFocus в runCatching;
    // ok=true означает «запрос отправлен», а не «фокус приземлился»).
    LaunchedEffect(state.focusRow, state.focusCol, state.menuOpen, state.menuIndex) {
        if (state.menuOpen) {
            runCatching { railRequesters[state.menuIndex].requestFocus() }
            return@LaunchedEffect
        }
        listState.scrollToItem(state.focusRow)
        val expectedId = rows.getOrNull(state.focusRow)?.items?.getOrNull(state.focusCol)?.id
        var attempts = 0
        while (attempts < 40) {
            withFrameNanos { }
            runCatching { cardRequesters[state.focusRow][state.focusCol].requestFocus() }
            if (state.focusedItemId == expectedId) break
            attempts++
        }
    }

    // READY home (CONTRACT §2/§4): data.json загружен, постеры первой строки
    // декодированы и нарисованы, фокус на r0i0 — маркер на кадре отрисовки.
    LaunchedEffect(row0Version, state.focusedItemId) {
        if (readyLogged || state.focusedItemId != "r0i0") return@LaunchedEffect
        if (row0States.isEmpty()) return@LaunchedEffect
        if (row0States.values.all { it is AsyncImagePainter.State.Success }) {
            readyLogged = true
            withFrameNanos { ProtoLog.readyHome() }
        }
    }

    Box(Modifier.fillMaxSize()) {
        // CONTRACT §3: backdrop FULL-BLEED — за всем экраном, включая рельс и
        // ряды; прижат к правому краю, 800×380 dp (~1600×760 px макета).
        // Кроссфейд — альфа-смешение двух слоёв; скримы рисуются сверху.
        HeroBackdrop(state)
        // Левый горизонтальный скрим поверх backdrop: макет 90deg #0A0A0F 0px,
        // EB 760px, 99 1180px, 00 1600px → в dp 0/380/590/800.
        Box(
            Modifier
                .align(Alignment.TopStart)
                .width(ProtoSize.ScrimHWidth)
                .fillMaxHeight()
                .background(
                    Brush.horizontalGradient(
                        0f to ProtoScrim.H0,
                        0.475f to ProtoScrim.H760,
                        0.7375f to ProtoScrim.H1180,
                        1f to ProtoScrim.H1600,
                    ),
                ),
        )
        // Нижний вертикальный скрим, уходящий в ряды: макет 180deg 00 380px →
        // #0A0A0F 760px → в dp прозрачный до 190, bg к 380.
        Box(
            Modifier.fillMaxSize().background(
                Brush.verticalGradient(
                    0.3519f to Color.Transparent,
                    0.7037f to ProtoColors.Bg,
                ),
            ),
        )
        // Hero-текст поверх скримов (макет: left 112dp, top 64dp, ширина 520dp).
        HeroText(state)
        // CONTRACT §3: ряды перекрывают нижнюю часть backdrop-зоны (полупрозрачная
        // композиция, не отдельная непрозрачная панель). ROWS_TOP 270dp: заголовок
        // + карточка = 531 < 540 — подписи карточек видны в вьюпорте.
        LazyColumn(
            state = listState,
            modifier = Modifier
                .align(Alignment.TopStart)
                .padding(top = ProtoSize.RowsTop),
            contentPadding = PaddingValues(start = ProtoSpace.ContentStart, bottom = ProtoSpace.x8),
            verticalArrangement = Arrangement.spacedBy(ProtoSize.RowGap),
            // CONTRACT §3.1: строки вне видимой области плюс экран вперёд
            // не материализуются — окно виртуализации Lazy по умолчанию.
        ) {
            items(rows.size) { rowIndex ->
                HomeRow(
                    state = state,
                    row = rows[rowIndex],
                    rowIndex = rowIndex,
                    cardRequesters = cardRequesters,
                    row0States = row0States,
                    onRow0State = { row0Version++ },
                    scope = scope,
                )
            }
        }
        // CONTRACT §3: при раскрытом рельсе — полноэкранное затемнение как в
        // макете home-menu-open.html (90deg #0A0A0F 0px, F2 400px, B3 640px,
        // 66 1000px, 40 100% → в dp 0/200/320/500/960).
        if (state.menuOpen) {
            Box(
                Modifier.fillMaxSize().background(
                    Brush.horizontalGradient(
                        0f to ProtoScrim.Menu0,
                        0.2083f to ProtoScrim.Menu200,
                        0.3333f to ProtoScrim.Menu320,
                        0.5208f to ProtoScrim.Menu500,
                        1f to ProtoScrim.MenuEnd,
                    ),
                ),
            )
        } else {
            // Виньетка рельса (макет home.html, z4 над контентом): 90deg D9 0px,
            // 8C 110px, 00 260px → в dp 0/55/130.
            Box(
                Modifier
                    .align(Alignment.TopStart)
                    .width(ProtoSize.RailScrimWidth)
                    .fillMaxHeight()
                    .background(
                        Brush.horizontalGradient(
                            0f to ProtoScrim.Rail0,
                            0.4231f to ProtoScrim.Rail110,
                            1f to ProtoScrim.Rail260,
                        ),
                    ),
            )
        }
        // Рельс поверх контента (выравнивание — в области Box дома).
        Box(Modifier.align(Alignment.TopStart)) {
            Rail(state, railRequesters)
        }
    }
}

@Composable
private fun Rail(state: ProtoAppState, railRequesters: Array<androidx.compose.ui.focus.FocusRequester>) {
    val railIcons = listOf(
        R.drawable.ic_rail_home,
        R.drawable.ic_rail_catalog,
        R.drawable.ic_rail_search,
        R.drawable.ic_rail_favorites,
        R.drawable.ic_rail_history,
        R.drawable.ic_rail_settings,
    )
    // CONTRACT §3.1: свёрнут 80 dp, раскрыт 260 dp на фокусе.
    val railWidth by animateDpAsState(
        targetValue = if (state.menuOpen) ProtoSize.RailExpanded else ProtoSize.RailCollapsed,
        animationSpec = tween(200),
        label = "rail-width",
    )
    // CONTRACT §3 / макет home.html: nav background:transparent — меню — часть
    // экрана, затемнение даёт виньетка/скрим, а не непрозрачная панель.
    Column(
        modifier = Modifier
            .width(railWidth)
            .fillMaxHeight()
            .padding(top = ProtoSpace.SafeTop),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.spacedBy(ProtoSpace.x2),
    ) {
        railIcons.forEachIndexed { index, icon ->
            val focused = state.menuOpen && state.menuIndex == index
            Box(
                modifier = Modifier
                    .size(ProtoSize.RailItem)
                    .onFocusChanged { fs -> if (fs.isFocused) state.menuIndex = index }
                    .focusRequester(railRequesters[index])
                    .focusable()
                    // Кольцо/заливка — только на фокусе; border(0.dp) на свёрнутом
                    // рельсе рисовал волосяную линию (проверено скриншотом).
                    .then(
                        if (focused) {
                            Modifier
                                .border(ProtoSize.FocusRingWidth, ProtoColors.Focus, CircleShape)
                                .background(ProtoColors.PlasmaContainer, CircleShape)
                        } else {
                            Modifier
                        },
                    ),
                contentAlignment = Alignment.Center,
            ) {
                Icon(
                    painter = painterResource(icon),
                    contentDescription = null,
                    modifier = Modifier.size(ProtoSize.RailIcon),
                    tint = ProtoColors.TextPrimary,
                )
            }
        }
    }
}

/**
 * Backdrop героя — FULL-BLEED слой (CONTRACT §3): прижат к правому краю,
 * 800×380 dp, за всем экраном. Кроссфейд 250 мс после dwell 250 мс — альфа-
 * смешение двух слоёв; скелетон-шимер, пока фон не декодирован (CONTRACT §2).
 */
@Composable
private fun BoxScope.HeroBackdrop(state: ProtoAppState) {
    val focused = state.currentItem()
    var heroCurrent by remember { mutableStateOf<FixtureItem?>(null) }
    var heroIncoming by remember { mutableStateOf<FixtureItem?>(null) }
    var heroLoaded by remember { mutableStateOf(false) }
    var heroIncomingLoaded by remember { mutableStateOf(false) }

    val currentAlpha by animateFloatAsState(
        targetValue = if (heroLoaded) 1f else 0f,
        animationSpec = tween(ProtoMotion.ImageFadeMs),
        label = "hero-image-fade",
    )
    val incomingAlpha by animateFloatAsState(
        targetValue = if (heroIncoming != null) 1f else 0f,
        animationSpec = tween(ProtoMotion.HeroFadeMs),
        label = "hero-crossfade",
    )

    // CONTRACT §3.1: кроссфейд 250 мс после устойчивого фокуса 250 мс (dwell).
    // Incoming-фон ждёт декодирования (до 3 с), чтобы кроссфейд не рисовал пустоту.
    LaunchedEffect(focused?.id) {
        val next = focused ?: return@LaunchedEffect
        kotlinx.coroutines.delay(ProtoMotion.HeroDwellMs)
        val cur = heroCurrent
        if (cur == null || cur.id == next.id) {
            heroCurrent = next
            heroLoaded = false
        } else {
            heroIncoming = next
            heroIncomingLoaded = false
            var waitedMs = 0L
            while (!heroIncomingLoaded && waitedMs < 3_000L) {
                kotlinx.coroutines.delay(50)
                waitedMs += 50
            }
            kotlinx.coroutines.delay(ProtoMotion.HeroFadeMs.toLong() + 60L)
            heroCurrent = next
            heroIncoming = null
            heroLoaded = true // новый фон уже декодирован через incoming-слой
        }
    }

    Box(
        Modifier
            .align(Alignment.TopEnd)
            .width(ProtoSize.HeroBackdropWidth)
            .height(ProtoSize.HeroBackdropHeight)
            .clip(RoundedCornerShape(0.dp)),
    ) {
        heroCurrent?.let { item ->
            AsyncImage(
                model = resolveUrl(state.baseUrl, item.backdrop),
                contentDescription = null,
                modifier = Modifier.matchParentSize().alpha(currentAlpha),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                onSuccess = {
                    if (heroCurrent?.id == item.id) heroLoaded = true
                },
            )
        }
        // CONTRACT §2: скелетон-шимер героя, пока его фон не декодирован.
        if (!heroLoaded) {
            ShimmerBox(Modifier.matchParentSize())
        }
        heroIncoming?.let { item ->
            AsyncImage(
                model = resolveUrl(state.baseUrl, item.backdrop),
                contentDescription = null,
                modifier = Modifier.matchParentSize().alpha(incomingAlpha),
                contentScale = androidx.compose.ui.layout.ContentScale.Crop,
                onSuccess = { heroIncomingLoaded = true },
            )
        }
    }
}

/** Hero-текст поверх скримов: название, год/рейтинг, описание (макет home.html). */
@Composable
private fun BoxScope.HeroText(state: ProtoAppState) {
    val item = state.currentItem() ?: return
    Column(
        Modifier
            .align(Alignment.TopStart)
            .width(ProtoSize.HeroTextWidth)
            .padding(start = ProtoSpace.ContentStart, top = ProtoSize.HeroTextTop),
    ) {
        Text(
            item.title,
            color = ProtoColors.TextPrimary,
            fontSize = 34.sp,
            fontWeight = FontWeight.Bold,
            maxLines = 2,
        )
        Spacer(Modifier.height(ProtoSpace.x2))
        Text(
            "${item.year} · рейтинг ${item.rating}",
            color = ProtoColors.TextSecondary,
            fontSize = 13.sp,
        )
        Spacer(Modifier.height(ProtoSpace.x4))
        Text(
            item.overview,
            color = ProtoColors.TextSecondary,
            fontSize = 15.sp,
            maxLines = 3,
        )
    }
}

@Composable
private fun HomeRow(
    state: ProtoAppState,
    row: FixtureRow,
    rowIndex: Int,
    cardRequesters: Array<Array<androidx.compose.ui.focus.FocusRequester>>,
    row0States: androidx.compose.runtime.snapshots.SnapshotStateMap<Int, AsyncImagePainter.State>,
    onRow0State: () -> Unit,
    scope: kotlinx.coroutines.CoroutineScope,
) {
    Column(Modifier.focusRestorer()) {
        Text(
            row.title,
            color = ProtoColors.TextSecondary,
            fontSize = 16.sp,
            modifier = Modifier.padding(bottom = ProtoSize.RowTitleGap),
        )
        LazyRow(
            horizontalArrangement = Arrangement.spacedBy(ProtoSize.PosterGap),
            contentPadding = PaddingValues(end = ProtoSpace.x8),
            // CONTRACT §3.1: карточки вне видимой области плюс экран вперёд
            // не материализуются — окно виртуализации Lazy по умолчанию.
            // (beyondViewportPageCount в Compose 1.12 отсутствует — см. REPORT.)
        ) {
            items(row.items.size) { col ->
                PosterCard(
                    state = state,
                    item = row.items[col],
                    requester = cardRequesters[rowIndex][col],
                    scope = scope,
                    onCardState = if (rowIndex == 0) {
                        { s -> row0States[col] = s; onRow0State() }
                    } else {
                        null
                    },
                )
            }
        }
    }
}

@Composable
private fun PosterCard(
    state: ProtoAppState,
    item: FixtureItem,
    requester: androidx.compose.ui.focus.FocusRequester,
    scope: kotlinx.coroutines.CoroutineScope,
    onCardState: ((AsyncImagePainter.State) -> Unit)?,
) {
    var loaded by remember { mutableStateOf(false) }
    var isFocused by remember { mutableStateOf(false) }
    val fadeAlpha by animateFloatAsState(
        targetValue = if (loaded) 1f else 0f,
        animationSpec = tween(ProtoMotion.ImageFadeMs),
        label = "poster-fade",
    )
    // CONTRACT §3.1: фокус — масштаб 1.1 за 150 мс.
    val scale by animateFloatAsState(
        targetValue = if (isFocused) ProtoMotion.CardScale else 1f,
        animationSpec = tween(ProtoMotion.CardScaleMs),
        label = "poster-scale",
    )
    Box(
        modifier = Modifier
            .width(ProtoSize.PosterWidth)
            .height(ProtoSize.PosterHeight)
            // onFocusChanged до фокус-цели в цепочке: наблюдатель смотрит на
            // узел с целью, а не на её детей (иначе колбэк не приходит).
            .onFocusChanged { focusState ->
                if (focusState.isFocused) {
                    isFocused = true
                    state.focusedItemId = item.id
                    // CONTRACT §4: FOCUS — на первом кадре, где рисуется кольцо.
                    scope.launch { withFrameNanos { ProtoLog.focus(item.id) } }
                } else if (isFocused) {
                    isFocused = false
                    if (state.focusedItemId == item.id) state.focusedItemId = null
                }
            }
            .focusRequester(requester)
            .focusable()
            .graphicsLayer {
                scaleX = scale
                scaleY = scale
            }
            .clip(RoundedCornerShape(ProtoSize.CardRadius))
            // Кольцо и тень — только на фокусе: border(0.dp) в этой версии
            // Compose рисует волосяную линию (проверено скриншотом гейт-пары).
            .then(
                if (isFocused) {
                    Modifier
                        .border(ProtoSize.FocusRingWidth, ProtoColors.Focus, RoundedCornerShape(ProtoSize.CardRadius))
                        .shadow(
                            elevation = ProtoMotion.CardShadowElevation.dp,
                            shape = RoundedCornerShape(ProtoSize.CardRadius),
                            clip = false,
                            ambientColor = Color.Black.copy(alpha = 0.6f),
                            spotColor = Color.Black.copy(alpha = 0.6f),
                        )
                } else {
                    Modifier
                },
            ),
    ) {
        // CONTRACT §2: скелетон-шимер карточки, пока постер не декодирован;
        // затем появление картинки за 150 мс.
        if (!loaded) {
            ShimmerBox(Modifier.matchParentSize())
        }
        AsyncImage(
            model = resolveUrl(state.baseUrl, item.poster),
            contentDescription = null,
            modifier = Modifier.matchParentSize().alpha(fadeAlpha),
            contentScale = androidx.compose.ui.layout.ContentScale.Crop,
            onLoading = { onCardState?.invoke(it) },
            onSuccess = {
                loaded = true
                onCardState?.invoke(it)
            },
            onError = { onCardState?.invoke(it) },
        )
        // CONTRACT §3: нижний градиент под подписью карточки (макет home.html:
        // 180deg #0A0A0F00 0% → #0A0A0FE6 100%; на фокусной карточке слой с 45%).
        Box(
            Modifier
                .align(Alignment.BottomStart)
                .fillMaxWidth()
                .fillMaxHeight(0.55f)
                .background(
                    Brush.verticalGradient(
                        0f to Color.Transparent,
                        1f to ProtoScrim.CaptionEnd,
                    ),
                ),
        )
        // Подпись карточки (макет: у нижнего края, до 3 строк, #FFFFFFE6).
        // NOTE: синтетический постер gen.py сам печатает название (артефакт
        // фикстуры, не эффект прототипа); подпись прототипа — поверх скрима.
        Text(
            item.title,
            modifier = Modifier
                .align(Alignment.BottomCenter)
                .padding(horizontal = ProtoSpace.x2, vertical = ProtoSpace.x2),
            color = ProtoColors.CaptionText,
            fontSize = 12.sp,
            fontWeight = FontWeight.Bold,
            textAlign = TextAlign.Center,
            maxLines = 3,
        )
    }
}