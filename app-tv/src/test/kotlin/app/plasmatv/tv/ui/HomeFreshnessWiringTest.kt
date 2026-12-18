package app.plasmatv.tv.ui

import java.io.File
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * Щели 2 и 3 исследования: проводка механизмов свежести на экранах — рекомендации главной применяются
 * по политике фокуса (без «заморозки» после постановки фокуса), каталог во время «догоняем» показывает
 * блок «Обновляем данные…» и не переключается автоматически. Проверка по исходному тексту (как
 * [app.plasmatv.tv.ui.DangerDialogTest]): Compose-тестов на JVM здесь нет.
 */
class HomeFreshnessWiringTest {
    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        while (dir.parentFile != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        return dir
    }

    private fun source(path: String) = File(repoRoot(), path).readText()

    @Test fun `home applies a new recommendation calculation regardless of focus landing`() {
        val screen = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/HomeScreen.kt")
        assertTrue(screen.contains("vm.recommendationsChanged.collect { vm.showRecommendations() }"))
        assertFalse("щель 2: ряд рекомендаций не «замораживается» после постановки фокуса",
            screen.contains("if (!focusLanded)"))
    }

    @Test fun `home rows go through the focus policy`() {
        val vm = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/CatalogViewModels.kt")
        assertTrue(vm.contains("hold.submit(FOR_YOU_SECTION_ID"))
        assertTrue(vm.contains("hold.submit(CONTINUE_SECTION_ID"))
        assertTrue(vm.contains("hold.approach(sectionId)"))
        assertTrue("щель 2: главная берёт «догоняем» из единого источника свежести",
            vm.contains("container.freshness.state"))
    }

    @Test fun `home shows the sync block for the recommendation row while catching up`() {
        val screen = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/home/HomeScreen.kt")
        assertTrue(screen.contains("SyncAwareSection(catchingUp = true, caption = text(R.string.sync_section_caption_home)"))
    }

    @Test fun `catalog shows the sync block for «Для вас» while catching up and keeps the section`() {
        val screen = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/catalog/BrowseScreens.kt")
        assertTrue(screen.contains("SyncAwareSection(catchingUp = true, caption = text(R.string.sync_section_caption_catalog)"))
        val vm = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/catalog/BrowseViewModels.kt")
        assertTrue(vm.contains("source.catchingUp.collect"))
        assertTrue("каталог не переключается с «Для вас» автоматически: после обмена пересобирается тот же раздел",
            vm.contains("if (f.sort == CatalogSort.FOR_YOU && catalog != null) apply(f)"))
    }
}