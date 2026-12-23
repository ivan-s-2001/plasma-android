package app.plasmatv.tv.playback

import androidx.media3.common.C
import androidx.media3.common.Tracks
import androidx.media3.common.util.UnstableApi
import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.UiText

/** Report track selection, not audible output: a selected track alone cannot prove sound. */
@androidx.annotation.OptIn(UnstableApi::class)
internal fun audioTrackStatus(tracks: Tracks): AudioTrackStatus? =
    if (tracks.groups.isEmpty()) null else AudioTrackStatus(tracks.groups
        .filter { it.type == C.TRACK_TYPE_AUDIO }.flatMap { group ->
            (0 until group.length).map { index ->
                val format = group.getTrackFormat(index)
                AudioTrackInfo(format.sampleMimeType, format.language, format.channelCount,
                    group.isTrackSupported(index), group.isTrackSelected(index))
            }
        })

@ConsistentCopyVisibility
data class AudioTrackStatus internal constructor(internal val tracks: List<AudioTrackInfo>) {
    internal fun message(text: UiText): String? = audioTrackStatus(known = true, tracks, text)
}

internal data class AudioTrackInfo(
    val mime: String?, val language: String?, val channels: Int,
    val supported: Boolean, val selected: Boolean,
)

internal fun audioTrackStatus(known: Boolean, audio: List<AudioTrackInfo>, text: UiText): String? {
    if (!known) return null
    if (audio.isEmpty()) return text(R.string.player_audio_status_missing)
    val selected = audio.firstOrNull { it.selected }
    if (selected != null) {
        val summary = listOfNotNull(
            audioFormatName(selected.mime, text),
            selected.language?.takeUnless { it == "und" },
            selected.channels.takeIf { it > 0 }?.let { text(R.string.player_track_channels, it) },
        ).joinToString(" · ")
        return text(R.string.player_audio_status_selected, summary)
    }
    if (audio.any { it.supported }) return text(R.string.player_audio_status_unselected)
    val formats = audio.map { audioFormatName(it.mime, text) }.distinct().joinToString(", ")
    return text(R.string.player_audio_status_unsupported, formats)
}

private fun audioFormatName(mime: String?, text: UiText): String = when (mime) {
    "audio/mp4a-latm" -> "AAC"
    "audio/ac3" -> "AC-3"
    "audio/eac3" -> "E-AC-3"
    "audio/eac3-joc" -> "E-AC-3 JOC"
    "audio/vnd.dts" -> "DTS"
    "audio/vnd.dts.hd" -> "DTS-HD"
    "audio/true-hd" -> "TrueHD"
    "audio/mpeg" -> "MP3"
    "audio/opus" -> "Opus"
    "audio/vorbis" -> "Vorbis"
    "audio/flac" -> "FLAC"
    "audio/raw" -> "PCM"
    else -> text(R.string.player_audio_unknown_format) // Never display arbitrary metadata supplied by a remote source.
}
