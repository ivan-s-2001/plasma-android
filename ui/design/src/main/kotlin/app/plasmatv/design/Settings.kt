package app.plasmatv.design

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.focusGroup
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusProperties
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.withStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.tv.material3.*

/** General interface icons (settings, states); player icons are [PlayerIcon]. */
enum class PlasmaIcon(internal val res: Int) {
    Catalog(R.drawable.ic_set_catalog), Movie(R.drawable.ic_movie), Search(R.drawable.ic_sources), Server(R.drawable.ic_set_server),
    Play(R.drawable.ic_set_play), Sync(R.drawable.ic_retry), Display(R.drawable.ic_set_display),
    Info(R.drawable.ic_set_info), Tune(R.drawable.ic_set_tune), Chevron(R.drawable.ic_chevron_right),
    Check(R.drawable.ic_check), Error(R.drawable.ic_error), Close(R.drawable.ic_close), Find(R.drawable.ic_nav_search),
    Bookmark(R.drawable.ic_nav_bookmark), BookmarkActive(R.drawable.ic_nav_bookmark_active), WifiOff(R.drawable.ic_wifi_off), Cloud(R.drawable.ic_cloud), CloudOff(R.drawable.ic_cloud_off), Add(R.drawable.ic_add),
    Mic(R.drawable.ic_mic), Phone(R.drawable.ic_phone), Sort(R.drawable.ic_swap_vert), ExpandMore(R.drawable.ic_expand_more), Delete(R.drawable.ic_delete),
    SearchUnknown(R.drawable.ic_search_unknown), SearchSlow(R.drawable.ic_search_slow),
    SearchKey(R.drawable.ic_search_key), SearchLimit(R.drawable.ic_search_limit), SearchOff(R.drawable.ic_search_off),
    Pin(R.drawable.ic_search_pin),
    Open(R.drawable.ic_open), History(R.drawable.ic_nav_history), Sparkle(R.drawable.ic_sparkle), Shield(R.drawable.ic_shield), Block(R.drawable.ic_block),
    Cache(R.drawable.ic_set_cache), Upload(R.drawable.ic_set_upload), Download(R.drawable.ic_set_download),
    Lock(R.drawable.ic_lock), Edit(R.drawable.ic_edit),
    Gauge(R.drawable.ic_set_gauge), Start(R.drawable.ic_set_start), Forward(R.drawable.ic_set_forward),
    Disk(R.drawable.ic_set_disk), Trash(R.drawable.ic_set_trash), Route(R.drawable.ic_set_route),
    Folder(R.drawable.ic_set_folder), Person(R.drawable.ic_set_person),
    Audio(R.drawable.ic_player_audio), Subtitles(R.drawable.ic_player_subtitles),
}

@Composable
fun PlasmaIconImage(icon: PlasmaIcon, modifier: Modifier = Modifier, size: androidx.compose.ui.unit.Dp = PlasmaSize.Icon,
                    tint: Color = LocalContentColor.current) {
    Icon(painterResource(icon.res), contentDescription = null, modifier = modifier.size(size), tint = tint)
}

/** Status is never only colour: a dot always comes with text (18-design-system.md 7.7). */
enum class StatusLevel(val color: Color) {
    Ok(PlasmaColors.Success), Warning(PlasmaColors.Warning), Error(PlasmaColors.Danger),
    Busy(PlasmaColors.Plasma), Neutral(PlasmaColors.TextTertiary),
}

@Composable
fun StatusDot(level: StatusLevel, modifier: Modifier = Modifier) {
    Box(modifier.size(PlasmaSize.StatusDot).background(level.color, CircleShape))
}

/** First block of a settings section: what state the thing is in, with details below. */
@Composable
fun StatusCard(level: StatusLevel, title: String, detail: String?, modifier: Modifier = Modifier,
               action: (@Composable () -> Unit)? = null) {
    Row(modifier.fillMaxWidth().background(PlasmaColors.Surface2, RoundedCornerShape(PlasmaShape.Lg))
        .padding(horizontal = PlasmaSpace.x5, vertical = PlasmaSpace.x4), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1)) {
            Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.x2)) {
                StatusDot(level)
                Text(title, style = MaterialTheme.typography.titleLarge)
            }
            detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary) }
        }
        action?.let { Spacer(Modifier.width(PlasmaSpace.x4)); it() }
    }
}

/** Sync provider (8.12): icon on a `surface4` plate, name, account/address, status with a dot on the right. */
@Composable
fun ProviderRow(icon: PlasmaIcon, title: String, detail: String?, status: String?, level: StatusLevel?,
                onClick: () -> Unit, modifier: Modifier = Modifier, enabled: Boolean = true, inSheet: Boolean = false,
                /** A name chosen by the user (a server found in the network) wraps in full: `Int.MAX_VALUE`. */
                titleMaxLines: Int = 1) {
    Button(onClick = onClick, enabled = enabled,
        modifier = modifier.fillMaxWidth().heightIn(min = PlasmaSize.SettingRow).plasmaFocus(rowShape, 1f),
        shape = ButtonDefaults.shape(rowShape), contentPadding = PaddingValues(horizontal = PlasmaSpace.x4, vertical = PlasmaSpace.x3),
        scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = if (inSheet) Color.Transparent else PlasmaColors.Surface2,
            contentColor = PlasmaColors.TextPrimary, focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus,
            disabledContainerColor = Color.Transparent, disabledContentColor = PlasmaColors.TextTertiary)) {
        // Focused row is white: the plate becomes a light 8 % tint of the dark content colour (mockup settings-sync).
        val focused = LocalContentColor.current == PlasmaColors.OnFocus
        Box(Modifier.size(PlasmaSize.ProviderPlate).background(if (focused) PlasmaColors.OnFocus.copy(alpha = .08f) else PlasmaColors.Surface4,
            RoundedCornerShape(PlasmaShape.Sm)),
            contentAlignment = Alignment.Center) { PlasmaIconImage(icon) }
        Spacer(Modifier.width(PlasmaSpace.x4))
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.titleMedium, maxLines = titleMaxLines, overflow = TextOverflow.Ellipsis)
            detail?.let { Text(it, style = MaterialTheme.typography.bodyMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                color = LocalContentColor.current.copy(alpha = .72f)) }
        }
        if (status != null) {
            Spacer(Modifier.width(PlasmaSpace.x3))
            level?.let { StatusDot(it); Spacer(Modifier.width(PlasmaSpace.x2)) }
            Text(status, style = MaterialTheme.typography.bodyMedium, maxLines = 1,
                color = if (level == StatusLevel.Warning) PlasmaColors.Warning else LocalContentColor.current.copy(alpha = .72f))
        }
        Spacer(Modifier.width(PlasmaSpace.x3))
        PlasmaIconImage(PlasmaIcon.Chevron)
    }
}

private val rowShape = RoundedCornerShape(PlasmaShape.Sm)

/** Section of the settings list: icon, title and a short status on the right. */
@Composable
fun SettingsNavItem(icon: PlasmaIcon, title: String, selected: Boolean, onClick: () -> Unit, modifier: Modifier = Modifier,
                    status: String? = null, level: StatusLevel? = null,
                    /** Test seam (REV-PQ1 P2-6): the title's real [TextLayoutResult] as the component lays it out. */
                    onTitleLayout: (TextLayoutResult) -> Unit = {}) {
    Button(onClick = onClick, modifier = modifier.fillMaxWidth().height(PlasmaSize.SettingsNavItem).plasmaFocus(rowShape, 1f),
        shape = ButtonDefaults.shape(rowShape), contentPadding = PaddingValues(horizontal = PlasmaSpace.x4),
        scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = if (selected) PlasmaColors.Surface2 else Color.Transparent,
            contentColor = PlasmaColors.TextPrimary, focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus)) {
        PlasmaIconImage(icon)
        Spacer(Modifier.width(PlasmaSpace.x3))
        // One line, so every row is 44 dp and the rhythm of the list never changes (A59-P2 3). The title takes the room it
        // needs first; a status that does not fit after it (a server name chosen by the user) is cut, not the title.
        Text(title, style = MaterialTheme.typography.titleMedium, maxLines = 1, overflow = TextOverflow.Ellipsis,
            onTextLayout = onTitleLayout)
        Spacer(Modifier.weight(1f))
        if (status != null) {
            Spacer(Modifier.width(PlasmaSpace.x2))
            level?.let { StatusDot(it); Spacer(Modifier.width(PlasmaSpace.x2)) }
            Text(status, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                color = LocalContentColor.current.copy(alpha = .72f))
        }
    }
}

/**
 * H2 of a settings page (18-design-system.md 8.5): the section name, or «Раздел › Вложенный экран» on a nested
 * page, where the parent is tertiary (`#8A889C` in the mockups) and the current screen primary.
 */
@Composable
fun SettingsPageTitle(title: String, modifier: Modifier = Modifier, parent: String? = null,
                      bottomGap: Dp = PlasmaSpace.x1) {
    val text = if (parent == null) AnnotatedString(title) else buildAnnotatedString {
        withStyle(SpanStyle(color = PlasmaColors.TextTertiary)) { append(parent); append(" › ") }
        append(title)
    }
    Text(text, style = MaterialTheme.typography.titleLarge, modifier = modifier.padding(bottom = bottomGap))
}

/** A settings page: its H2, then the rows one [PlasmaSpace.SettingsGap] apart. Every page of the section list starts this way. */
@Composable
fun SettingsPage(title: String, modifier: Modifier = Modifier, parent: String? = null, content: @Composable ColumnScope.() -> Unit) {
    CompositionLocalProvider(LocalSettingRowHeight provides PlasmaSize.SettingsPageRow) {
        Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(PlasmaSpace.SettingsGap)) {
            SettingsPageTitle(title, parent = parent)
            content()
        }
    }
}

/** Minimum height of a [SettingRow]; a [SettingsPage] sets the 52 dp of the mockups, other screens keep their own. */
val LocalSettingRowHeight = staticCompositionLocalOf { PlasmaSize.SettingRow }

/**
 * Profile of «Профили» (`settings-profiles.html`): avatar, name and one caption (Текущий · ПИН · Изменить).
 * The width comes from the caller, so that three tiles share a row.
 */
@Composable
fun ProfileTile(name: String, caption: String, onClick: () -> Unit, modifier: Modifier = Modifier,
                avatar: @Composable () -> Unit) {
    Button(onClick = onClick, modifier = modifier.height(PlasmaSize.ProfileTile).plasmaFocus(rowShape, 1f),
        shape = ButtonDefaults.shape(rowShape), contentPadding = PaddingValues(horizontal = PlasmaSpace.x3),
        scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = PlasmaColors.Surface2, contentColor = PlasmaColors.TextPrimary,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus)) {
        // The button's own row sits at the top: the content is centred in the tile explicitly.
        Row(Modifier.fillMaxHeight(), verticalAlignment = Alignment.CenterVertically) {
            avatar()
            Spacer(Modifier.width(PlasmaSpace.x3))
            Column(Modifier.weight(1f), verticalArrangement = Arrangement.Center) {
                // REV-A59-P3-2 F3: the tile keeps the common width, so a long name reads in two lines
                // with an ellipsis and the whole name stays in the semantics.
                Text(name, style = MaterialTheme.typography.titleMedium, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    modifier = Modifier.semantics { contentDescription = name })
                Text(caption, style = MaterialTheme.typography.bodySmall, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    color = LocalContentColor.current.copy(alpha = .72f))
            }
        }
    }
}

/**
 * A row of tiles that are one [columns]th of the page wide each; with more tiles the row scrolls. The scrolling row
 * clips its sides, so it is laid out wider by the focus frame on both sides and the frame of an edge tile stays
 * visible while the tiles themselves line up with the rows of the page.
 */
@Composable
fun SettingsTileRow(modifier: Modifier = Modifier, columns: Int = 3, content: LazyListScope.(tileWidth: Dp) -> Unit) {
    val bleed = PlasmaSize.FocusOutset
    BoxWithConstraints(modifier.fillMaxWidth().layout { measurable, constraints ->
        val side = bleed.roundToPx()
        val placeable = measurable.measure(constraints.copy(minWidth = constraints.maxWidth + 2 * side,
            maxWidth = constraints.maxWidth + 2 * side))
        layout(constraints.maxWidth, placeable.height) { placeable.place(-side, 0) }
    }) {
        val gap = PlasmaSpace.SettingsGap
        val tile = (maxWidth - bleed * 2 - gap * (columns - 1)) / columns
        LazyRow(contentPadding = PaddingValues(horizontal = bleed), horizontalArrangement = Arrangement.spacedBy(gap)) { content(tile) }
    }
}

/** Vertical padding of a [SettingRow] of [height]: 4 dp in a compact row, 8 dp in a normal one. */
private fun settingRowPadding(height: Dp): Dp = if (height < PlasmaSize.SettingRow) PlasmaSpace.x1 else PlasmaSpace.x2

/** The room for the text of a [SettingRow] of [height] inside its own padding. */
fun settingRowLabelMinHeight(height: Dp): Dp = height - settingRowPadding(height) * 2

/** Editable setting: OK opens its editor (arrows never open the keyboard). */
@Composable
fun SettingRow(label: String, value: String?, onClick: () -> Unit, modifier: Modifier = Modifier,
               icon: PlasmaIcon? = null, enabled: Boolean = true, height: androidx.compose.ui.unit.Dp = LocalSettingRowHeight.current,
               /** `Int.MAX_VALUE` for a user-given name that must stay readable in full. */
               valueMaxLines: Int = 2,
               labelMaxLines: Int = Int.MAX_VALUE,
               horizontalPadding: Dp = PlasmaSpace.x4,
               labelAsCaption: Boolean = false,
               trailing: (@Composable () -> Unit)? = null) {
    Button(onClick = onClick, enabled = enabled,
        modifier = modifier.fillMaxWidth().heightIn(min = height).plasmaFocus(rowShape, 1f),
        shape = ButtonDefaults.shape(rowShape), contentPadding = PaddingValues(horizontal = horizontalPadding,
            vertical = settingRowPadding(height)),
        scale = ButtonDefaults.scale(focusedScale = 1f),
        colors = ButtonDefaults.colors(containerColor = PlasmaColors.Surface2, contentColor = PlasmaColors.TextPrimary,
            focusedContainerColor = PlasmaColors.Focus, focusedContentColor = PlasmaColors.OnFocus,
            disabledContainerColor = PlasmaColors.Surface1, disabledContentColor = PlasmaColors.TextTertiary)) {
        icon?.let { PlasmaIconImage(it); Spacer(Modifier.width(PlasmaSpace.x4)) }
        // The text column fills the room inside the padding, so a label without a value is centred, not pressed to the top.
        Column(Modifier.weight(1f).heightIn(min = settingRowLabelMinHeight(height)), verticalArrangement = Arrangement.Center) {
            Text(label, style = if (labelAsCaption) MaterialTheme.typography.bodySmall else MaterialTheme.typography.titleMedium,
                color = if (labelAsCaption) LocalContentColor.current.copy(alpha = .72f) else LocalContentColor.current,
                maxLines = labelMaxLines, overflow = TextOverflow.Ellipsis)
            value?.let { Text(it, style = if (labelAsCaption) MaterialTheme.typography.titleMedium else MaterialTheme.typography.bodyMedium,
                maxLines = valueMaxLines, overflow = TextOverflow.Ellipsis,
                color = if (labelAsCaption) LocalContentColor.current else LocalContentColor.current.copy(alpha = .72f)) }
        }
        Spacer(Modifier.width(PlasmaSpace.x3))
        if (trailing != null) trailing() else PlasmaIconImage(PlasmaIcon.Chevron)
    }
}

/** On/off setting: OK toggles it; the state is also written next to the switch. */
@Composable
fun SwitchRow(label: String, description: String?, checked: Boolean, onCheckedChange: (Boolean) -> Unit,
              modifier: Modifier = Modifier, icon: PlasmaIcon? = null) {
    SettingRow(label, description, { onCheckedChange(!checked) }, modifier, icon) {
        Box(Modifier.size(PlasmaSize.SwitchWidth, PlasmaSize.SwitchHeight)
            .background(if (checked) PlasmaColors.Plasma else PlasmaColors.Surface4, CircleShape)
            .padding(horizontal = (PlasmaSize.SwitchHeight - PlasmaSize.SwitchKnob) / 2),
            contentAlignment = if (checked) Alignment.CenterEnd else Alignment.CenterStart) {
            Box(Modifier.size(PlasmaSize.SwitchKnob).background(if (checked) PlasmaColors.Bg else PlasmaColors.TextTertiary, CircleShape))
        }
    }
}

/**
 * Result of a check inside a sheet (8.12, `settings-sync-server-*.html`): coloured icon and title on
 * `surface2`, then one explanation. Never focusable; the colour always comes with an icon and text (7.7).
 */
@Composable
fun StatusNote(icon: PlasmaIcon, title: String, text: String?, tint: Color, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth().background(PlasmaColors.Surface2, RoundedCornerShape(PlasmaShape.Md))
        .padding(horizontal = PlasmaSpace.x3, vertical = PlasmaSpace.NoteVertical).semantics(mergeDescendants = true) {},
        verticalArrangement = Arrangement.spacedBy(PlasmaSpace.x1)) {
        Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.NoteIconGap)) {
            PlasmaIconImage(icon, size = PlasmaSize.NoteIcon, tint = tint)
            Text(title, style = MaterialTheme.typography.titleMedium, color = tint)
        }
        text?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary) }
    }
}

/** Caption of a group of rows inside a sheet («Найдены в сети», «Устройства · 3»). */
@Composable
fun SheetLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall.copy(fontWeight = FontWeight.SemiBold),
        color = PlasmaColors.TextTertiary, modifier = modifier.padding(start = PlasmaSpace.x2, top = PlasmaSpace.x1))
}

/** Caption of a group of rows on a settings page («Кеш», «Сеть», «Буфер»). */
@Composable
fun SettingGroupLabel(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold),
        color = PlasmaColors.TextSecondary, modifier = modifier.padding(top = PlasmaSpace.x1))
}

/** Page note about when changes take effect (`settings-engine.html`). Never focusable; one line of detail. */
@Composable
fun InlineNotice(icon: PlasmaIcon, title: String, detail: String, modifier: Modifier = Modifier,
                 tint: Color = PlasmaColors.TextSecondary) {
    val shape = RoundedCornerShape(PlasmaShape.Md)
    Row(modifier.fillMaxWidth().background(PlasmaColors.Surface1, shape).border(PlasmaSize.MenuBorder, PlasmaColors.Surface3, shape)
        .padding(horizontal = PlasmaSpace.x3, vertical = PlasmaSpace.x2).semantics(mergeDescendants = true) {},
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(PlasmaSpace.NoteVertical)) {
        PlasmaIconImage(icon, size = PlasmaSize.RailIcon, tint = tint)
        Column(Modifier.weight(1f)) {
            Text(title, style = MaterialTheme.typography.bodyMedium.copy(fontWeight = FontWeight.SemiBold))
            Text(detail, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextSecondary,
                maxLines = 1, overflow = TextOverflow.Ellipsis)
        }
    }
}

/**
 * Setting with a few exclusive values on one card. OK picks a value; entering the card by arrows lands on the
 * chosen one, so passing through never changes anything. Right stops at the last value.
 */
@Composable
fun SegmentedSetting(icon: PlasmaIcon, title: String, description: String, labels: List<String>, selected: Int,
                     onSelected: (Int) -> Unit, modifier: Modifier = Modifier, focus: FocusRequester? = null) {
    val own = remember { FocusRequester() }
    val chosen = focus ?: own
    Column(modifier.fillMaxWidth().background(PlasmaColors.Surface2, rowShape)
        .padding(horizontal = PlasmaSpace.x4, vertical = PlasmaSpace.x2),
        verticalArrangement = Arrangement.spacedBy(PlasmaSpace.SheetGap)) {
        Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically) {
            PlasmaIconImage(icon)
            Spacer(Modifier.width(PlasmaSpace.x4))
            Column {
                Text(title, style = MaterialTheme.typography.titleMedium)
                Text(description, style = MaterialTheme.typography.bodyMedium, color = PlasmaColors.TextSecondary)
            }
        }
        SegmentedTabs(labels, selected, onSelected,
            Modifier.padding(start = PlasmaSize.Icon + PlasmaSpace.x4)
                .focusProperties {
                    onEnter = { chosen.requestFocus() }
                    onExit = { if (requestedFocusDirection == FocusDirection.Right) cancelFocusChange() }
                }
                .focusGroup(),
            containerColor = PlasmaColors.Surface1, itemHeight = PlasmaSize.SettingSegment,
            itemMinWidth = PlasmaSize.SettingSegmentWidth, inset = PlasmaSize.SegmentInset, selectedFocus = chosen)
    }
}

/** Secondary explanation under a group of settings. */
@Composable
fun Footnote(text: String, modifier: Modifier = Modifier) {
    Text(text, style = MaterialTheme.typography.bodySmall, color = PlasmaColors.TextTertiary, modifier = modifier)
}

/** Secrets: masked, with the last characters so the user can tell which key is stored ("•••• 4F2A"). */
fun maskSecret(value: String): String = if (value.length <= 4) "••••" else "•••• " + value.takeLast(4)
