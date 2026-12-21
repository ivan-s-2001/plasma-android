package app.plasmatv.design

import androidx.compose.ui.graphics.Color
import androidx.compose.ui.unit.DpSize
import androidx.compose.ui.unit.dp
import androidx.compose.animation.core.CubicBezierEasing

object PlasmaColors {
    val Bg = Color(0xFF0A0A0F); val Surface1 = Color(0xFF121219); val Surface2 = Color(0xFF1A1A23)
    val Surface3 = Color(0xFF24242F); val Surface4 = Color(0xFF2F2F3B)
    val Stroke = Color(0xFF34343F); val StrokeStrong = Color(0xFF66637A)
    val TextPrimary = Color(0xFFF4F3F8); val TextSecondary = Color(0xFFB9B7C6); val TextTertiary = Color(0xFF8A889C)
    val Focus = Color.White; val OnFocus = Bg
    /** Muted secondary text on a white focused fill (A59-P6; player-releases `#3A3946` on `#FFFFFF`). */
    val OnFocusSecondary = Color(0xFF3A3946)
    val Plasma = Color(0xFFC7B6F7); val PlasmaText = Color(0xFFCDBFF8); val PlasmaContainer = Color(0xFF2B2645)
    /**
     * Around the video (letterbox/pillarbox): pure black, never a UI tone. Near-black like [Bg] makes
     * local dimming / OLED / HDR panels light the bars, and they look grey.
     */
    val Video = Color.Black
    val CinemaPanel = Color(0xFF1E252D)
    val CinemaAccent = Color(0xFF229FFF)
    val Success = Color(0xFF46D39A); val Warning = Color(0xFFFFB547); val Danger = Color(0xFFFF6B6B)
}
object PlasmaSpace {
    val Zero = 0.dp
    val x1 = 4.dp; val x2 = 8.dp; val x3 = 12.dp; val x4 = 16.dp; val x5 = 20.dp
    val x6 = 24.dp; val x8 = 32.dp; val x10 = 40.dp; val x12 = 48.dp; val x16 = 64.dp
    val ContentStart = 112.dp; val RailCollapsed = 72.dp; val RailExpanded = 240.dp
    val SafeTop = 28.dp; val SafeEnd = 48.dp
    val WatchBadgeInset = 6.dp; val EpisodeBadgeInset = 7.dp
    /** Plasma Sync sheet (8.12): rows 6 dp apart, check block padded 10 dp with a 6 dp icon gap. */
    val SheetGap = 6.dp; val NoteVertical = 10.dp; val NoteIconGap = 6.dp
    /** Rows of one settings page (`settings-*.html`: 14 px between 104 px rows). */
    val SettingsGap = 7.dp
    /**
     * Gap between the cards of a home row, 12 dp as in `home.html`: a card reserves [PlasmaSize.FocusOutset] on its trailing
     * edge for the focus frame (`plasmaFocus(reserveWidth)`), the row adds the rest (A58-POLISH: it was 12 dp on top of the 4 dp).
     */
    val RowGap = x3 - PlasmaSize.FocusOutset
    val RowFadeStart = RailCollapsed; val RowFadeEnd = ContentStart - x3
    // A59-P6: spacing with no token (audit A59; mockups px ÷ 2 = dp).
    /** Gap below the search top row (`search.html`: 52 px). */
    val SearchGap = 26.dp
    /** Bottom of the file tag row while season tabs are absent (`file-select.html`). */
    val TagRowBottom = 26.dp
    /** Gap between rows of text and chips (`file-select`: 6 px; `file-select-map`: 6 px). */
    val LineGap = 3.dp
    /** Small gap and padding (`file-select-map` chips: 10 px; season dot and its indent). */
    val MinorGap = 5.dp
    /** Row padding and small gaps (`file-select-map` rows: 20 px; PIN digits: 20 px). */
    val RowPadding = 10.dp
    /** Row padding and small gaps (`file-select` rows: 12 px; dash of the «add profile» circle). */
    val SmallGap = 6.dp
    // A59-P6: profile form, files screen and season-tab spacing (audit A59).
    /** Profile form: gap between the title and the content; PIN-screen error bottom inset. */
    val FormGap = 18.dp
    /** Profile tile gap, files-screen top inset and the tag row's minimum height. */
    val TileGap = 22.dp
    /** Gap between the avatar column and the fields of the profile form. */
    val ColumnGap = 56.dp
    /** Season-tab horizontal content padding (`file-select-map` season chips). */
    val SeasonTabPadding = 9.dp
    /** Vertical padding inside the small pill badge of a server row (`settings-search`). */
    val BadgeVertical = 2.dp
    /** Breathing room inside the profile color swatch button (`profile-edit` color row). */
    val SwatchPadding = 3.dp
}
object PlasmaFocusMetrics { const val PosterScale = 1.06f; const val HistoryScale = 1.04f; const val PlayerIconScale = 1.08f }
object PlasmaSize {
    val PosterWidth = 112.dp; val PosterHeight = 168.dp; val ExpandedPoster = 299.dp
    val GridWidth = 116.dp; val GridHeight = 174.dp; val SearchPosterWidth = 98.dp; val SearchPosterHeight = 147.dp
    /** Height of the top of the home screen under a status banner («Нет интернета»), `state-home-offline.html`: the first shelf starts 150 dp down. */
    val BannerZone = 150.dp
    val ContinueWidth = 216.dp; val ContinueHeight = 122.dp; val HeroHeight = 300.dp
    val ArtworkHeight = 360.dp; val HeroTextWidth = 520.dp; val DetailTitleWidth = 520.dp
    /** Widths of the bars that stand for tabs still loading (genres, subgenres). */
    val SkeletonTabWidths = listOf(56.dp, 96.dp, 156.dp, 128.dp, 112.dp, 108.dp, 164.dp)
    /**
     * Header of «Раздачи» (A59-P1-FIX-2): the chips with a server name stop at these widths, so a long name of a user server
     * cannot take the room of the two title lines or of «Источник»; the column of the lines keeps at least [HeaderColumnMin].
     */
    val NoticeChipMax = 180.dp; val SourceChipMax = 220.dp; val HeaderColumnMin = 120.dp
    val Button = 44.dp; val Chip = 36.dp; val Icon = 20.dp; val RailIcon = 18.dp
    val RailItem = 40.dp; val RailItemWidth = 200.dp; val Brand = 26.dp
    /** Sync indicator (ДС 7.8, макеты `sync-indicator-*` px ÷ 2): свёрнутый спиннер 32 px, раскрытый 24 px,
      *  галочка и значок «нет связи» 28 px; зарезервированная зона под логотипом — пункты меню не сдвигаются. */
    val SyncIndicatorSpinner = 16.dp; val SyncIndicatorSpinnerSmall = 12.dp; val SyncIndicatorMark = 14.dp
    val SyncIndicatorZone = 20.dp
    /** Фиксированная высота блока «Обновляем данные…» (`sync-indicator-home.html`: 260 px): ряды ниже не прыгают. */
    val SyncAwareBlock = 130.dp
    /** Step of the rail icons in both states: the item [RailItem] and a gap of 8 dp (ДС 7.1), so the icons do not jump when the rail opens. */
    val RailStep = 48.dp
    val FocusWidth = 2.dp; val FocusInset = 3.dp; val FocusShadow = 24.dp
    val FocusOutset = FocusInset + FocusWidth / 2
    val StepperLabel = 96.dp
    val PersonPhoto = 88.dp; val PersonWidth = 112.dp; val EpisodeWidth = 192.dp; val EpisodeHeight = 108.dp
    val DialogHeight = 440.dp; val Dialog = 440.dp
    /** Row of the device list of Plasma Sync as the loading state reserves it: two lines of the subtitle (67 dp on tv34), not the 56 dp minimum. */
    val DeviceRowReserve = 68.dp
    val SettingsMenu = 280.dp; val SettingRow = 56.dp; val ProviderPlate = 32.dp; val SettingsNavItem = 44.dp
    /**
     * Upper bound of a setting value shown on the right of a row with a description
     * (REV-Q3B-TAILS P1): a long server path truncates within this share, so the label and the
     * description keep their own width and the row keeps its normal height.
     */
    val SettingValueMax = 160.dp
    /** Row of a settings page (`settings-*.html`: 104 px; 18-design-system.md 8.5 «SettingRow 52 dp»). */
    val SettingsPageRow = 52.dp
    /** Profile tile of «Настройки → Профили» (`settings-profiles.html`: 128 px, avatar 80 px). */
    val ProfileTile = 64.dp; val ProfileTileAvatar = 40.dp
    val SwitchWidth = 44.dp; val SwitchHeight = 24.dp; val SwitchKnob = 18.dp; val StatusDot = 9.dp
    val NoteIcon = 16.dp
    /** Values of a setting on its card (settings-engine.html). */
    val SettingSegment = 30.dp; val SettingSegmentWidth = 90.dp; val SegmentInset = 3.dp
    val TitleReserve = 40.dp; val SearchField = 44.dp
    val Progress = 4.dp; val ContinueProgress = 3.dp; val Sheet = 320.dp
    /** Right panel of Settings (servers, providers, engine, pickers): one width, not 350 / 340 / 320 by screen (audit A59). */
    val SettingsSheet = 320.dp
    val TmdbSourceForm = 448.dp
    // Player (18-design-system.md 8.7)
    val PlayerTopShade = 150.dp; val PlayerBottomShade = 230.dp; val PlayerControl = 44.dp; val PlayerPlay = 56.dp
    val PlayerIcon = 20.dp; val PlayerPlayIcon = 26.dp; val ProgressThumb = 12.dp; val PlayerSheet = 360.dp
    val NextCard = 360.dp; val PrepareColumn = 440.dp; val StepIcon = 22.dp; val StepRing = 2.dp
    val ErrorColumn = 500.dp; val ErrorIcon = 40.dp
    // Player 2026-11-20: icons without containers, floating panels.
    val PlayerTopShade2 = 130.dp; val PlayerBottomShade2 = 170.dp; val PlayerIconZone = 36.dp; val PlayerPlayZone = 42.dp
    val PlayerLineIcon = 18.dp; val PlayerPlayGlyph = 20.dp; val StatIcon = 13.dp; val PlayerThumb = 10.dp; val PlayerThumbFocused = 14.dp
    val CinemaSettings = 488.dp; val PlayerTrack = 3.dp; val PlayerPanel = 300.dp; val PanelRow = 40.dp; val PanelStepper = 28.dp
    val BufferRing = 32.dp; val BufferBar = 180.dp; val PrepareBar = 220.dp
    /** Room under the splash column for the hint and a gap: the reserved stall zone and its button never reach the hint (A41-REST 3). */
    val PrepareBottom = 52.dp
    /** Stall zone of the splash, reserved from the first frame: warning, gap and button (A41-REST 3). */
    val PrepareStall = 74.dp
    /**
     * Heights reserved by the splash lines above the stall zone, in draw order (ДС 8.7, mockup px ÷ 2):
     * the two-line title box (52 sp lines), the subtitle and the stage (18 sp), the search pill (16 sp with
     * 8 sp padding), the thin bar (2 dp), the statistics and the file count (16 sp).
     */
    val PrepareLineHeights = listOf(104.dp, 18.dp, 18.dp, 32.dp, 2.dp, 16.dp, 16.dp)
    /** Height of the TMDB title logo on the card and on the splash (ДС 8.2, 8.7): the line of the displayL title it replaces. */
    val TitleLogo = 48.dp
    // Watch status (7.3a) and history (8.8)
    val WatchBadge = 22.dp; val ResumeBar = 120.dp; val ResumeBarHeight = 3.dp; val EpisodeNumberBadge = 20.dp; val WatchRing = 14.dp; val WatchCheck = 12.dp; val ExpandedProgress = 4.dp
    val HistoryWidth = 188.dp; val HistoryHeight = 106.dp
    // Content states (8.14), file rows (8.9), dialogs (8.15)
    // Context menu (8.15), filter panel (8.15), screensaver (8.18)
    val RatingBadge = 20.dp
    val ContextMenu = 280.dp; val MenuBorder = 1.dp; val FilterRow = 48.dp
    val ScreensaverArtWidth = 520.dp; val ScreensaverArtHeight = 292.dp
    val FileNumber = 32.dp; val StateColumn = 450.dp; val StatePlate = 60.dp; val StateIcon = 32.dp; val DashedPlaceholder = 100.dp
    /** Dashed outlines: profile «+» tile (stroke, dash, gap) and the review chip (dash and gap). */
    val AddDashStroke = 2.dp; val AddDashOn = 6.dp; val AddDashOff = 4.dp; val ReviewDash = 2.dp
    // A59-P6: dimensions that had no token (audit A59, mockups px ÷ 2 = dp).
    // Player choice panel and its rows (8.7; player-releases 680 px, player-episodes 160×90 px, row 100 px).
    val ChoicePanel = 340.dp; val PanelReleaseRow = 50.dp
    val PanelEpisodeThumb = 80.dp; val PanelEpisodeThumbHeight = 45.dp
    /** Episode row of the releases panel (8.7: «строка 56 dp: кадр 80 × 45 dp»); same height as [SettingRow], distinct component. */
    val PanelEpisodeRow = 56.dp
    /** «Источник» row of the releases panel and the search history pill (8.7: SettingRow 32 dp; 8.4). */
    val PanelSourceRow = 32.dp
    /** Search-server row of «Настройки → Поиск раздач» (8.21: ServerRow 36 dp). */
    val ServerRowHeight = 36.dp
    /** Loading placeholder row of the releases panel while results load. */
    val SkeletonRow = 44.dp
    /** Bar of the episode-list skeleton of the releases panel: bar 48 + gap 8 = row step [PanelEpisodeRow] (A59-P6-MERGE, main A59-P1-FIX 6). */
    val EpisodeSkeletonRow = 48.dp
    /** Skeleton of the season tabs of the releases panel: three tabs of 96 dp while the seasons load (A59-P6-MERGE). */
    val EpisodeTabSkeleton = listOf(96.dp, 96.dp, 96.dp)
    /** Season chip of the manual episode mapping (`file-select-map`). */
    val SeasonTab = 26.dp
    /** Compact release tag of the releases panel (8.7: «теги … компактные, 15 dp»); the full tag is 22 dp. */
    val CompactTag = 15.dp
    /** Action row of the search-server sheet (`settings-search-own`: min-height 80 px); a compact [SettingRow]. */
    val ServerActionRow = 40.dp
    /** Icon box of a compact file row whose file is unknown (no thumbnail). */
    val CompactUnknownIcon = 36.dp
    /** Row of the search notice banner (`SearchNotice`). */
    val NoticeRow = 44.dp
    /** Compact action button inside [NoticeRow] (`releases-switching.html`: 64 px). */
    val NoticeButton = 32.dp
    // Torrent file rows (8.9; file-select 288×162 px) and compact/unknown rows (16:9).
    val FileThumb = 144.dp; val FileThumbHeight = 81.dp
    val CompactThumb = 96.dp; val CompactThumbHeight = 54.dp
    // Manual episode mapping (file-select-map 860 px; row 84 dp).
    val MappingPanel = 430.dp; val MappingRow = 84.dp
    // Profile PIN keypad (profile-pin: key 120×96 px, digit 88×104 px, avatar 184 px).
    val PinAvatar = 92.dp; val PinColumn = 330.dp; val PinGap = 66.dp
    val PinDigit = 44.dp; val PinDigitHeight = 52.dp; val PinKey = 60.dp; val PinKeyHeight = 48.dp
    // Profile avatars (18-design-system.md 8.20: 110 picker, 140 form, 72 dialog, 40 settings).
    val PickerAvatar = 110.dp; val DialogAvatar = 72.dp
    /** Edit glyph over avatars in profile manage mode (8.20 «Управлять профилями», иконка edit). */
    val EditIcon = 24.dp
    // Wide sheets, dialogs and labels (details-desc-sheet 760 px; onb-2c-who row; search suggestion).
    val DescriptionSheet = 380.dp; /** «Источник раздач» on the releases screen (8.21); in Settings the same list uses [SettingsSheet]. */ val SourceSheet = 360.dp; val DeleteDialog = 470.dp
    val TagMaxWidth = 104.dp; val SearchLabelMax = 480.dp; val PickerRowMax = 830.dp
}
/** Phone remote on the TV (18-design-system.md 8.16, mockups settings-remote, remote-connected). */
object PlasmaRemote {
    /** Pairing QR code without its white margin. */
    val PairingQr = 100.dp
    /** «Телефон подключён» toast and the plate of its icon. */
    val ToastWidth = 310.dp; val ToastPlate = 36.dp
}
/** Update dialog (18-design-system.md 8.18, mockups update-*). */
object PlasmaUpdate {
    val Width = 460.dp
    /** 24 dp inside the 1 dp edge. */
    val Padding = 25.dp
    val Gap = 9.dp
    /** Space added to [Gap] above the block. */
    val ListTop = 3.dp; val NoteTop = 3.dp; val ProgressTop = 7.dp; val ActionsTop = 6.dp
    val ActionGap = 10.dp; val BulletIndent = 15.dp; val TitleIcon = 22.dp
    val ProgressHeight = 6.dp; val ProgressTextTop = 6.dp
    const val ProgressTrack = .12f
}
/** First start (18-design-system.md 8.13, mockups onb-*). Positions are in the 960 × 540 viewport. */
object PlasmaOnboarding {
    val Margin = 80.dp; val LogoTop = 36.dp; val LogoWidth = 87.dp; val LogoHeight = 28.dp
    val StepTop = 46.dp; val StepHeight = 14.dp; val SegmentWidth = 36.dp; val SegmentHeight = 3.dp; val SegmentGap = 5.dp
    val SegmentRadius = 2.dp; val StepTextGap = 7.dp
    /** displayM sits lower than the mockup title; the title is lifted by this, the description is not. */
    val TitleLift = 6.dp
    val TitleTop = 110.dp; val DescriptionWidth = 550.dp; val ContentTop = 210.dp; val FooterTop = 460.dp; val FooterGap = 10.dp
    val ErrorWidth = 320.dp
    val ChoiceWidth = 320.dp; val ChoiceHeight = 83.dp; val ChoiceGap = 20.dp; val ChoiceTextGap = 3.dp
    val Radio = 20.dp; val RadioDot = 10.dp; val RadioStroke = 1.5.dp
    val CompactCardHeight = 67.dp; val ProviderPlate = 36.dp; val ProviderRadius = 10.dp
    val BadgeHeight = 18.dp; val BadgePadding = 7.dp; val BadgeRadius = 5.dp
    val Avatar = 140.dp; val AvatarGap = 48.dp; val AvatarLabelGap = 10.dp; val CreatedAvatar = 38.dp
    val FormWidth = 500.dp; val FieldWidth = 360.dp; val FieldHeight = 44.dp; val FieldLabelGap = 6.dp
    val ColorSize = 44.dp; val ColorGap = 12.dp; val ColorInset = 4.dp
    val TorrentColumn = 310.dp; val TorrentGap = 28.dp; val TorrentPanel = 462.dp; val PanelPadding = 14.dp; val PanelGap = 6.dp
    val PanelHeader = 18.dp; val ServerRow = 48.dp; val ServerRowRadius = 9.dp; val ServerList = 102.dp; val ServerIcon = 19.dp
    val StatusHeight = 24.dp; val StatusIcon = 15.dp; val Spinner = 11.dp; val SpinnerStroke = 1.5.dp
    val ChipGap = 6.dp; val GroupLabelGap = 7.dp; val GroupGap = 19.dp
    val RestoreColumn = 384.dp; val RestoreRowPadding = 11.dp; val RestoreIcon = 16.dp
    val PickerTile = 134.dp; val TileWidth = 140.dp; val TileGap = 28.dp; val TileTop = 14.dp
    val Qr = 174.dp
    val PickerLogoWidth = 150.dp; val PickerLogoHeight = 37.dp
}
/** Static backgrounds of the profile screens and the two spots of the first start (mockups onb-*). */
object PlasmaBackdrop {
    val ProfileGlow = Color(0xFF211A38); val SpotTop = Color(0xFF221E36); val SpotBottom = Color(0xFF1A1430)
}
/**
 * Overlays on top of a video frame or backdrop. Panels and cards themselves are opaque (6.1, rule 5):
 * translucency stays only where an image or the video is really visible under it.
 */
object PlasmaScrim {
    const val Glass = .8f; const val Sheet = .97f; const val Card = .95f; const val Shade = .9f
    const val SheetDim = .45f; const val PrepareDim = .82f; const val ErrorDim = .85f
    const val Track = .2f; const val Buffer = .35f
    const val Badge = .85f; const val WatchTrack = .25f; const val WatchedDim = .2f
    const val TopShade = .8f; const val PanelDim = .25f; const val Panel = .9f; const val BufferingDim = .35f; const val PlayerBuffer = .4f
    /** Dialog (8.15): dim of the screen under an opaque dialog card. */
    const val DialogDim = .7f
    /** Context menu and filter panel (8.15): dim of the screen under them. */
    const val MenuDim = .5f
    /** Value half of the rating badge (7.5), over artwork. */
    const val RatingValue = .12f
    /** Screensaver (8.18): artwork and clock over pure black. */
    const val ScreensaverArt = .4f; const val ScreensaverClock = .6f
}
/** Bars of the home hero while it loads (`state-home-loading.html`, px / 2): title, meta line, three lines of the overview. */
object PlasmaSkeleton {
    val HeroTitle = DpSize(260.dp, 36.dp)
    val HeroMeta = DpSize(380.dp, 16.dp)
    val HeroLines = listOf(DpSize(500.dp, 15.dp), DpSize(470.dp, 15.dp), DpSize(300.dp, 15.dp))
}
object PlasmaShape {
    /** Rating badge (7.5). */
    val Badge = 5.dp
    val Xs = 4.dp; val Sm = 8.dp; val Md = 12.dp; val Panel = 16.dp; val Lg = 20.dp
}
object PlasmaMotion {
    const val Fast = 150; const val Medium = 200; const val Slow = 250; const val HeroDwell = 700L; const val HeroFade = 400; const val PosterDwell = 1_500L
    /** Stable focus before the expandable card starts its backdrop request: no request work in the key frame or while flipping through a row. Part of [PosterDwell], not added to it. */
    const val BackdropRequest = 250L
    const val ToastMs = 3_000L
    const val ControlsHide = 5_000L; const val SeekCommit = 700L; const val NextCountdown = 10
    val Easing = CubicBezierEasing(0.2f, 0f, 0f, 1f)
}
