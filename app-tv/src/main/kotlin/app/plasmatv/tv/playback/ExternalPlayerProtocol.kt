package app.plasmatv.tv.playback

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import okhttp3.HttpUrl.Companion.toHttpUrlOrNull

internal data class ExternalProgress(val positionMs: Long, val durationMs: Long, val ended: Boolean = false)

internal enum class ExternalPlayerProtocol(vararg val packages: String) {
    VIMU("net.gtvbox.videoplayer", "net.gtvbox.vimuhd", "net.gtvbox.vimu"),
    VLC("org.videolan.vlc", "org.videolan.vlc.debug"),
    MX("com.mxtech.videoplayer.ad", "com.mxtech.videoplayer.pro", "com.mxtech.videoplayer.beta"),
    JUST("com.brouken.player"),
    JUST_PLUS("com.justplus.player", "com.lampaua.player", "com.syntex.player"),
    MPV("is.xyz.mpv", "is.xyz.mpv.debug", "is.xyz.mpv.nightly", "live.mehiz.mpvkt"),
    NEXT("dev.anilbeesetti.nextplayer", "dev.anilbeesetti.nextplayer.debug"),
    NOVA("org.courville.nova"),
    DDD("top.rootu.dddplayer"),
    UPLAYER("com.uapplication.uplayer", "com.uapplication.uplayer.beta");

    fun configure(intent: Intent, positionMs: Long, title: String?) {
        val position = positionMs.coerceIn(0, Int.MAX_VALUE.toLong()).toInt()
        title?.takeIf { it.isNotBlank() }?.let { intent.putExtra("title", it) }
        when (this) {
            VIMU -> intent.putExtra("startfrom", position).putExtra("forceresume", false)
            VLC -> intent.putExtra("position", positionMs).putExtra("from_start", positionMs == 0L)
            MPV -> if (position > 0) intent.putExtra("position", position) else Unit
            UPLAYER -> intent.putExtra("resume", positionMs).putExtra("video", intent.dataString)
            DDD -> intent.putExtra("position", positionMs).putExtra("return_result", true)
            MX -> intent.putExtra("position", position.coerceAtLeast(1)).putExtra("return_result", true)
            JUST, JUST_PLUS, NEXT, NOVA -> intent.putExtra("position", position).putExtra("return_result", true)
        }
    }

    fun accepts(action: String?): Boolean = when (this) {
        VIMU -> action == null || packages.any { "$it.result" == action }
        VLC -> packages.any { "$it.player.result" == action }
        MPV -> action == "live.mehiz.mpvkt.ui.player.PlayerActivity.result" ||
            packages.any { "$it.MPVActivity.result" == action }
        DDD -> action == "top.rootu.dddplayer.intent.result.VIEW"
        UPLAYER -> packages.any { "$it.result" == action }
        JUST_PLUS -> action == MX_RESULT || action?.let { it.endsWith(".result") && forPackage(it.removeSuffix(".result")) == JUST_PLUS } == true
        MX, JUST, NEXT, NOVA -> action == MX_RESULT
    }

    fun failed(code: Int, action: String?, endBy: String?): Boolean = when (this) {
        VIMU -> code == 4
        VLC -> code in 2..5 && accepts(action)
        MX, NEXT -> code == Activity.RESULT_FIRST_USER && accepts(action)
        JUST_PLUS -> endBy == "error" && accepts(action)
        else -> false
    }

    fun progress(code: Int, action: String?, position: Long?, duration: Long?, endBy: String?, ended: Boolean): ExternalProgress? {
        if (!accepts(action)) return null
        if (this == VIMU) {
            return when (code) {
                Activity.RESULT_FIRST_USER -> complete(duration)
                Activity.RESULT_CANCELED, 2, 3 -> partial(position, duration)
                else -> null
            }
        }
        if (code != Activity.RESULT_OK || endBy in setOf("error", "cancelled")) return null
        val completed = when (this) {
            MPV -> position == null && duration == null
            DDD, JUST_PLUS -> endBy == "completion" || endBy == "playback_completion"
            UPLAYER -> ended
            MX, JUST, NEXT, NOVA -> endBy == "playback_completion"
            VLC, VIMU -> false
        }
        if (completed) return complete(duration)
        val progress = partial(position, duration) ?: return null
        // NOVA substitutes position + 1 s for an unknown duration. That would mark most stops
        // as watched under our credits policy even though the player reported no completion.
        return if (this == NOVA && progress.durationMs - progress.positionMs == 1_000L)
            progress.copy(durationMs = 0) else progress
    }

    companion object {
        private const val MX_RESULT = "com.mxtech.intent.result.VIEW"

        fun forPackage(name: String): ExternalPlayerProtocol? = entries.firstOrNull { protocol ->
            name in protocol.packages || protocol == JUST_PLUS && protocol.packages.any { name == "$it.beta" || name == "$it.debug" }
        }
    }
}

/** One item of the external player menu: builds of the same app. */
internal class SupportedPlayer(val title: String, val packages: List<String>) {
    constructor(title: String, protocol: ExternalPlayerProtocol) : this(title, protocol.packages.toList())
}

private fun justPlusBuilds(name: String) = listOf(name, "$name.beta", "$name.debug")

/** Every package here is also declared in the manifest queries, otherwise Android hides the installed app. */
internal val supportedPlayers = listOf(
    SupportedPlayer("ViMu", ExternalPlayerProtocol.VIMU),
    SupportedPlayer("VLC", ExternalPlayerProtocol.VLC),
    SupportedPlayer("MX Player", ExternalPlayerProtocol.MX),
    SupportedPlayer("Just Player", ExternalPlayerProtocol.JUST),
    SupportedPlayer("Just+", justPlusBuilds("com.justplus.player")),
    SupportedPlayer("Lampa UA", justPlusBuilds("com.lampaua.player")),
    SupportedPlayer("Syntex", justPlusBuilds("com.syntex.player")),
    SupportedPlayer("mpv", listOf("is.xyz.mpv", "is.xyz.mpv.debug", "is.xyz.mpv.nightly")),
    SupportedPlayer("mpvKt", listOf("live.mehiz.mpvkt")),
    SupportedPlayer("Next Player", ExternalPlayerProtocol.NEXT),
    SupportedPlayer("NOVA", ExternalPlayerProtocol.NOVA),
    SupportedPlayer("DDD Player", ExternalPlayerProtocol.DDD),
    SupportedPlayer("UPlayer", ExternalPlayerProtocol.UPLAYER),
)

private fun partial(position: Long?, duration: Long?): ExternalProgress? =
    if (position != null && duration != null && position in 1..duration) ExternalProgress(position, duration) else null

private fun complete(duration: Long?): ExternalProgress {
    val total = duration?.coerceAtLeast(0) ?: 0L
    return ExternalProgress(total, total, ended = true)
}

internal fun ExternalPlayerProtocol.readProgress(
    code: Int, result: Intent?, launchedUrl: String, actionOverride: String? = null,
): ExternalProgress? = runCatching {
    val action = actionOverride ?: result?.action
    if (!accepts(action)) return null
    val extras = result?.extras
    val returnedUrl = result?.dataString ?: extras?.getString("extra_uri") ?: extras?.getString("uri")
    if (returnedUrl != null && returnedUrl != launchedUrl &&
        returnedUrl.toHttpUrlOrNull()?.let { it == launchedUrl.toHttpUrlOrNull() } != true
    ) return null
    val modernJustPlus = this == ExternalPlayerProtocol.JUST_PLUS && action != "com.mxtech.intent.result.VIEW"
    if (modernJustPlus && extras?.getInt("index", -1) != 0) return null
    val position = when {
        this == ExternalPlayerProtocol.VLC -> extras.milliseconds("extra_position")
        modernJustPlus -> extras.justPlusTime("position")
        else -> extras.milliseconds("position")
    }
    val duration = when {
        this == ExternalPlayerProtocol.VLC -> extras.milliseconds("extra_duration")
        modernJustPlus -> extras.justPlusTime("duration")
        else -> extras.milliseconds("duration")
    }
    progress(code, action, position, duration, extras?.getString("end_by"), extras?.getBoolean("isEnded") == true)
}.getOrNull()

@Suppress("DEPRECATION")
private fun Bundle?.milliseconds(key: String): Long? = when (val value = this?.get(key)) {
    is Int -> value.toLong()
    is Long -> value
    else -> null
}

private fun Bundle?.justPlusTime(key: String): Long? =
    milliseconds("${key}_ms") ?: this?.getInt("${key}_sec", -1)?.toLong()?.times(1_000)
