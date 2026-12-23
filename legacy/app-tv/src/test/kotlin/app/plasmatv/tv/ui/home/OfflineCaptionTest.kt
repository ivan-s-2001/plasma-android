package app.plasmatv.tv.ui.home

import java.io.File
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * REV-A59-P5 F4 / REV-A58-POLISH F4: в офлайн-состоянии подпись «Ещё …» карточки «Продолжить просмотр»
 * стоит под карточкой (state-home-offline.html), а не внутри затемнённого низа обложки. Флаг opt-in у
 * общей карточки; широкие up-next карточки (8.19) сохраняют подпись внутри по reco-home-continue.html.
 */
class OfflineCaptionTest {
    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        while (dir.parentFile != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        return dir
    }

    private fun source(path: String): String = File(repoRoot(), path).readText()

    @Test fun `the shared card can draw the caption below the cover`() {
        val card = source("ui/design/src/main/kotlin/app/plasmatv/design/MediaArtworkCard.kt")
        assertTrue("MediaArtworkCard should accept captionBelow", "captionBelow: Boolean" in card)
        assertTrue("inside the gradient the caption must respect the flag",
            "if (!captionBelow)" in card || "caption?.takeIf { !captionBelow }" in card)
        assertTrue("below the cover the caption is drawn for continuing cards",
            "continuing && captionBelow" in card)
    }

    @Test fun `PosterCard forwards the flag to the shared card`() {
        val poster = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/components/PosterCard.kt")
        assertTrue("PosterCard should accept captionBelow", "captionBelow: Boolean" in poster)
        assertTrue("PosterCard should pass captionBelow", "captionBelow = captionBelow" in poster)
    }

    @Test fun `the offline continue row moves the caption below the card`() {
        val home = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/HomeScreen.kt")
        assertTrue("HomeScreen should pass the offline flag to the continue card",
            "captionBelow = offline && next == null" in home)
    }
}