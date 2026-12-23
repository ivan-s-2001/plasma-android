package app.plasmatv.tv.playback

import app.plasmatv.tv.R
import app.plasmatv.tv.data.SubtitleDefault
import app.plasmatv.tv.ui.files.sanitizeLabel
import app.plasmatv.tv.ui.profile.UiText
import java.util.Locale

enum class TrackKind { AUDIO, TEXT }

/** Player-independent view of one selectable track. [group]/[track] index the player's Tracks. */
data class TrackOption(
    val kind: TrackKind,
    val group: Int,
    val track: Int,
    val language: String?,
    val label: String?,
    val mime: String?,
    val channels: Int,
    val selected: Boolean,
    val supported: Boolean,
    val forced: Boolean,
    val external: Boolean,
    val sampleRate: Int = -1,
) {
    val key: String get() = "${kind.name}:$group:$track"
}

/** Remembered choice per media (a series shares one). Matched by language + label, never by index. */
data class TrackPreference(
    val audioLanguage: String?,
    val audioLabel: String?,
    val textLanguage: String?,
    val textLabel: String?,
    val textOff: Boolean,
)

sealed interface TextChoice {
    data object Off : TextChoice
    data class Select(val option: TrackOption) : TextChoice
    /** Leave the player's default. */
    data object Keep : TextChoice
}

object TrackRules {
    /** Interface language: Russian audio is preferred, Russian subtitles fill in for other audio. */
    const val PREFERRED_LANGUAGE = "ru"

    fun lang(code: String?): String? = code?.lowercase()?.substringBefore('-')?.let {
        when (it) { "rus" -> "ru"; "eng" -> "en"; "ukr" -> "uk"; "und", "" -> null; else -> it }
    }

    /** Audio to select for a remembered preference, or null to keep the player's choice. */
    fun pickAudio(options: List<TrackOption>, pref: TrackPreference?): TrackOption? {
        val audio = options.filter { it.kind == TrackKind.AUDIO && it.supported }
        if (pref == null || (pref.audioLanguage == null && pref.audioLabel == null)) return null
        return audio.firstOrNull { lang(it.language) == lang(pref.audioLanguage) && sanitizeLabel(it.label) == sanitizeLabel(pref.audioLabel) }
            ?: audio.firstOrNull { pref.audioLabel != null && sanitizeLabel(it.label) == sanitizeLabel(pref.audioLabel) }
            ?: audio.firstOrNull { pref.audioLanguage != null && lang(it.language) == lang(pref.audioLanguage) }
    }

    /**
     * Remembered subtitles first. Without a preference: when the selected audio is not Russian,
     * turn on Russian full subtitles if present; otherwise keep the player's default.
     */
    fun pickText(options: List<TrackOption>, pref: TrackPreference?, selectedAudio: TrackOption?,
                 language: String = PREFERRED_LANGUAGE, defaults: SubtitleDefault? = null): TextChoice {
        val text = options.filter { it.kind == TrackKind.TEXT && it.supported }
        if (pref != null) {
            if (pref.textOff) return TextChoice.Off
            if (pref.textLanguage != null || pref.textLabel != null) {
                val match = text.firstOrNull { lang(it.language) == lang(pref.textLanguage) && sanitizeLabel(it.label) == sanitizeLabel(pref.textLabel) }
                    ?: text.firstOrNull { pref.textLanguage != null && lang(it.language) == lang(pref.textLanguage) && !it.forced }
                return match?.let { TextChoice.Select(it) } ?: TextChoice.Keep
            }
        }
        val audioLang = lang(selectedAudio?.language)
        if (defaults == SubtitleDefault.OFF || (defaults == SubtitleDefault.IF_AUDIO_DIFFERS && audioLang == language))
            return TextChoice.Off
        if (defaults == SubtitleDefault.ALWAYS || (selectedAudio != null && audioLang != language)) {
            val matching = text.filter { lang(it.language) == language }
            (matching.firstOrNull { !it.forced } ?: matching.firstOrNull())?.let { return TextChoice.Select(it) }
        }
        return TextChoice.Keep
    }

    fun preferenceFrom(audio: TrackOption?, text: TrackOption?, textOff: Boolean) = TrackPreference(
        audioLanguage = lang(audio?.language), audioLabel = audio?.label?.let { sanitizeLabel(it) },
        textLanguage = if (textOff) null else lang(text?.language),
        textLabel = if (textOff) null else text?.label?.let { sanitizeLabel(it) },
        textOff = textOff,
    )

    fun displayName(option: TrackOption): String {
        val language = lang(option.language)?.let { code ->
            Locale.forLanguageTag(code).getDisplayLanguage(Locale.forLanguageTag("ru")).takeIf { it.isNotBlank() && it != code }
                ?.replaceFirstChar { it.titlecase(Locale.forLanguageTag("ru")) } ?: code
        }
        val label = sanitizeLabel(option.label).takeIf {
            it.isNotEmpty() && !it.equals(language, ignoreCase = true) && it.lowercase() !in LANGUAGE_WORDS
        }
        val format = when (option.kind) {
            TrackKind.AUDIO -> listOfNotNull(audioCodecName(option.mime), option.channels.takeIf { it > 0 }?.let(::channelsName))
            TrackKind.TEXT -> listOfNotNull(textFormatName(option.mime), "внешние".takeIf { option.external }, "только надписи".takeIf { option.forced })
        }.joinToString(if (option.kind == TrackKind.TEXT) ", " else " ")
        return listOfNotNull(language ?: "Язык не указан", label, format.ifEmpty { null }, "не поддерживается".takeIf { !option.supported })
            .joinToString(" · ")
    }

    /** Short title for the player pill and sheet, as in the design: "RU · LostFilm". */
    internal fun shortName(option: TrackOption, text: UiText? = null): String {
        val code = lang(option.language)
        val label = sanitizeLabel(option.label).takeIf { it.isNotEmpty() && it.lowercase() !in LANGUAGE_WORDS &&
            !it.equals(code?.let { c -> Locale.forLanguageTag(c).getDisplayLanguage(Locale.forLanguageTag("ru")) }, ignoreCase = true) }
        val forced = (text?.invoke(R.string.player_track_forced) ?: "Форсированные").takeIf { option.kind == TrackKind.TEXT && option.forced && label == null }
        val displayLabel = if (option.kind == TrackKind.AUDIO && label.equals("Original", ignoreCase = true)) {
            text?.invoke(R.string.player_track_original) ?: "Оригинал"
        } else label
        return listOfNotNull(code?.uppercase() ?: (text?.invoke(R.string.player_language_unknown) ?: "Язык не указан"), displayLabel ?: forced).joinToString(" · ")
    }

    /** Second line of a sheet row: codec/channels or subtitle format; the reason when unusable. */
    internal fun details(option: TrackOption, text: UiText? = null): String? = listOfNotNull(
        when (option.kind) {
            TrackKind.AUDIO -> listOfNotNull(audioCodecName(option.mime), option.channels.takeIf { it > 0 }?.let { channelsName(it, text) },
                option.sampleRate.takeIf { it > 0 }?.let {
                    val khz = java.math.BigDecimal.valueOf(it.toLong(), 3).stripTrailingZeros().toPlainString()
                    text?.invoke(R.string.player_track_khz, khz) ?: (khz.replace('.', ',') + " кГц")
                })
            TrackKind.TEXT -> listOfNotNull(textFormatName(option.mime), (text?.invoke(R.string.player_track_external) ?: "внешние").takeIf { option.external },
                (text?.invoke(R.string.player_track_forced_sub) ?: "только надписи").takeIf { option.forced })
        }.joinToString(" · ").ifEmpty { null },
        (text?.invoke(R.string.player_track_unsupported) ?: "не поддерживается этим устройством").takeIf { !option.supported },
    ).joinToString(" · ").ifEmpty { null }

    /** Labels that only repeat the language add nothing to the display name. */
    private val LANGUAGE_WORDS = setOf("ru", "rus", "russian", "рус", "русский", "en", "eng", "english", "англ", "английский",
        "uk", "ukr", "ua", "ukrainian", "укр", "украинский", "und", "unknown")

    private fun channelsName(n: Int, text: UiText? = null) = when (n) {
        1 -> "1.0"; 2 -> "2.0"; 6 -> "5.1"; 8 -> "7.1"
        else -> text?.invoke(R.string.player_track_channels, n) ?: "$n кан."
    }

    fun audioCodecName(mime: String?): String? = when (mime) {
        "audio/mp4a-latm" -> "AAC"; "audio/ac3" -> "AC-3"; "audio/eac3" -> "E-AC-3"; "audio/eac3-joc" -> "E-AC-3 Atmos"
        "audio/vnd.dts" -> "DTS"; "audio/vnd.dts.hd" -> "DTS-HD"; "audio/true-hd" -> "TrueHD"; "audio/mpeg" -> "MP3"
        "audio/opus" -> "Opus"; "audio/vorbis" -> "Vorbis"; "audio/flac" -> "FLAC"; "audio/raw" -> "PCM"; else -> null
    }

    private fun textFormatName(mime: String?): String? = when (mime) {
        "application/x-subrip" -> "SRT"; "text/x-ssa" -> "ASS"; "text/vtt" -> "VTT"; "application/pgs" -> "PGS"
        "application/vobsub" -> "VobSub"; "application/ttml+xml" -> "TTML"; "application/dvbsubs" -> "DVB"; else -> null
    }

    /** «2160p HEVC HDR10», «2160p Dolby Vision» of the selected video track; null when unknown. */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun videoFormat(tracks: androidx.media3.common.Tracks): String? {
        val f = selected(tracks, androidx.media3.common.C.TRACK_TYPE_VIDEO) ?: return null
        return videoLabel(f.width, f.height, f.sampleMimeType, f.colorInfo?.colorTransfer)
    }

    /**
     * Resolution class by either side, so a scope 4K frame (3832×1600) is 2160p and not 1440p;
     * PQ/HLG transfer adds HDR10/HLG unless the codec already says Dolby Vision.
     */
    @androidx.annotation.OptIn(androidx.media3.common.util.UnstableApi::class)
    fun videoLabel(width: Int, height: Int, mime: String?, colorTransfer: Int?): String? {
        val long = maxOf(width, height); val short = minOf(width, height)
        val resolution = short.takeIf { it > 0 }?.let { h ->
            when {
                long >= 3200 || h >= 2000 -> "2160p"; long >= 2400 || h >= 1300 -> "1440p"
                long >= 1700 || h >= 1000 -> "1080p"; long >= 1200 || h >= 700 -> "720p"; else -> "${h}p"
            }
        }
        val codec = videoCodecName(mime)
        val hdr = when (colorTransfer) {
            androidx.media3.common.C.COLOR_TRANSFER_ST2084 -> "HDR10"
            androidx.media3.common.C.COLOR_TRANSFER_HLG -> "HLG"
            else -> null
        }.takeIf { mime != "video/dolby-vision" }
        return listOfNotNull(resolution, codec, hdr).joinToString(" ").ifEmpty { null }
    }

    /** «AC-3 5.1» of the selected audio track; null when unknown. */
    fun audioFormat(tracks: androidx.media3.common.Tracks): String? {
        val f = selected(tracks, androidx.media3.common.C.TRACK_TYPE_AUDIO) ?: return null
        return listOfNotNull(audioCodecName(f.sampleMimeType), f.channelCount.takeIf { it > 0 }?.let(::channelsName)).joinToString(" ").ifEmpty { null }
    }

    fun videoCodecName(mime: String?): String? = when (mime) {
        "video/hevc" -> "HEVC"; "video/avc" -> "H.264"; "video/av01" -> "AV1"; "video/x-vnd.on2.vp9" -> "VP9"
        "video/dolby-vision" -> "Dolby Vision"; "video/mpeg2" -> "MPEG-2"; "video/mp4v-es" -> "MPEG-4"; else -> null
    }

    private fun selected(tracks: androidx.media3.common.Tracks, type: Int): androidx.media3.common.Format? =
        tracks.groups.firstOrNull { it.type == type && it.isSelected }?.let { g ->
            (0 until g.length).firstOrNull { g.isTrackSelected(it) }?.let { g.getTrackFormat(it) }
        }
}
