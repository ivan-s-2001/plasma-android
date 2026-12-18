package app.plasmatv.tv.playback

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Test

class ExternalPlayerProtocolTest {
    private val stopped = ExternalProgress(120_000, 600_000)
    private val completed = ExternalProgress(0, 0, true)

    @Test fun `known packages select the appropriate contract`() {
        val packages = mapOf(
            "net.gtvbox.vimuhd" to ExternalPlayerProtocol.VIMU,
            "org.videolan.vlc" to ExternalPlayerProtocol.VLC,
            "com.mxtech.videoplayer.pro" to ExternalPlayerProtocol.MX,
            "com.brouken.player" to ExternalPlayerProtocol.JUST,
            "com.justplus.player.beta" to ExternalPlayerProtocol.JUST_PLUS,
            "is.xyz.mpv.nightly" to ExternalPlayerProtocol.MPV,
            "live.mehiz.mpvkt" to ExternalPlayerProtocol.MPV,
            "dev.anilbeesetti.nextplayer" to ExternalPlayerProtocol.NEXT,
            "org.courville.nova" to ExternalPlayerProtocol.NOVA,
            "com.uapplication.uplayer.beta" to ExternalPlayerProtocol.UPLAYER,
            "top.rootu.dddplayer" to ExternalPlayerProtocol.DDD,
        )
        for ((name, protocol) in packages) assertEquals(name, protocol, ExternalPlayerProtocol.forPackage(name))
        assertNull(ExternalPlayerProtocol.forPackage("org.xbmc.kodi"))
    }

    @Test fun `interruption records milliseconds for each result action`() {
        val actions = mapOf(
            ExternalPlayerProtocol.VLC to "org.videolan.vlc.player.result",
            ExternalPlayerProtocol.MX to "com.mxtech.intent.result.VIEW",
            ExternalPlayerProtocol.JUST to "com.mxtech.intent.result.VIEW",
            ExternalPlayerProtocol.JUST_PLUS to "com.justplus.player.result",
            ExternalPlayerProtocol.NEXT to "com.mxtech.intent.result.VIEW",
            ExternalPlayerProtocol.NOVA to "com.mxtech.intent.result.VIEW",
            ExternalPlayerProtocol.MPV to "is.xyz.mpv.MPVActivity.result",
            ExternalPlayerProtocol.UPLAYER to "com.uapplication.uplayer.beta.result",
            ExternalPlayerProtocol.DDD to "top.rootu.dddplayer.intent.result.VIEW",
        )
        for ((protocol, action) in actions) {
            assertEquals(protocol.name, stopped, protocol.progress(-1, action, 120_000, 600_000, "user", false))
            assertNull(protocol.name, protocol.progress(0, action, 120_000, 600_000, "user", false))
            assertNull(protocol.name, protocol.progress(-1, action, 610_000, 600_000, "user", false))
        }
        for (code in listOf(0, 2, 3)) {
            assertEquals(stopped, ExternalPlayerProtocol.VIMU.progress(code, null, 120_000, 600_000, null, false))
        }
        assertEquals(stopped, ExternalPlayerProtocol.MPV.progress(-1,
            "live.mehiz.mpvkt.ui.player.PlayerActivity.result", 120_000, 600_000, null, false))
    }

    @Test fun `only a documented completion can mark a video watched without a timeline`() {
        assertEquals(completed, ExternalPlayerProtocol.VIMU.progress(1, null, null, null, null, false))
        assertEquals(completed, ExternalPlayerProtocol.MPV.progress(-1, "is.xyz.mpv.MPVActivity.result", null, null, null, false))
        assertEquals(completed, ExternalPlayerProtocol.JUST_PLUS.progress(-1, "com.justplus.player.result", null, null, "completion", false))
        assertEquals(completed, ExternalPlayerProtocol.DDD.progress(-1, "top.rootu.dddplayer.intent.result.VIEW", null, null, "completion", false))
        for (protocol in listOf(ExternalPlayerProtocol.MX, ExternalPlayerProtocol.JUST, ExternalPlayerProtocol.NEXT, ExternalPlayerProtocol.NOVA)) {
            assertEquals(completed, protocol.progress(-1, "com.mxtech.intent.result.VIEW", null, null, "playback_completion", false))
            assertNull(protocol.progress(-1, "com.mxtech.intent.result.VIEW", null, null, "user", false))
        }
        assertNull(ExternalPlayerProtocol.VLC.progress(-1, "org.videolan.vlc.player.result", null, null, null, false))
        assertNull(ExternalPlayerProtocol.MPV.progress(-1, null, null, null, null, false))
        assertNull(ExternalPlayerProtocol.MPV.progress(-1, "is.xyz.mpv.MPVActivity.result", 0, 0, null, false))
        assertNull(ExternalPlayerProtocol.JUST_PLUS.progress(-1, "com.justplus.player.result", 120_000, 600_000, "error", false))
    }

    @Test fun `NOVA can report progress before the duration is known`() {
        assertEquals(ExternalProgress(120_000, 0),
            ExternalPlayerProtocol.NOVA.progress(-1, "com.mxtech.intent.result.VIEW", 120_000, 121_000, null, false))
    }

    @Test fun `every supported package is in one menu item and declared in the manifest`() {
        val menu = supportedPlayers.flatMap { it.packages }
        assertEquals(menu.distinct(), menu)
        assertEquals(emptyList<String>(), ExternalPlayerProtocol.entries.flatMap { it.packages.toList() } - menu.toSet())
        val manifest = java.io.File("src/main/AndroidManifest.xml").readText()
        for (name in menu) {
            assert(ExternalPlayerProtocol.forPackage(name) != null) { name }
            assert("<package android:name=\"$name\" />" in manifest) { name }
        }
    }
}
