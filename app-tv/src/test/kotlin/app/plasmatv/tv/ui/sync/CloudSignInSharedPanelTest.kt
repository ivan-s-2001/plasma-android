package app.plasmatv.tv.ui.sync

import app.plasmatv.providers.sync.objectstore.ProviderAuthError
import app.plasmatv.providers.sync.objectstore.ProviderAuthPhase
import app.plasmatv.tv.R
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A48, п.2 (основание: ревью W2-a34, P3 — вход в облако продублирован между онбордингом и настройками):
 * красные тесты выноса общей панели. Панель OAuth пишется один раз, говорит ресурсами (значит,
 * локализуема), а копия онбординга удалена; модель состояний «фаза → строка» одна для обоих мест.
 * После выноса эти тесты зелёные и остаются таковыми.
 */
class CloudSignInSharedPanelTest {
    private val cyrillic = Regex("[А-Яа-яЁё]")

    private fun root(): File {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        while (dir.parentFile != null && !File(dir, "settings.gradle.kts").exists()) dir = dir.parentFile
        return dir
    }

    private fun source(path: String) = File(root(), path).readText()

    @Test fun `the cloud sign-in panel is written once`() {
        // QR входа в облако (не QR пула телефона в RemoteSection) — маркеры: QRCodeWriter и фаза входа.
        val copies = File(root(), "app-tv/src/main/kotlin").walkTopDown()
            .filter { it.extension == "kt" }
            .filter { val src = it.readText(); "QRCodeWriter" in src && "ProviderAuthPhase" in src }
            .toList()
        assertEquals("копии панели входа: ${copies.map { it.name }}", 1, copies.size)
    }

    @Test fun `onboarding opens the shared panel instead of its own copy`() {
        val src = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingSync.kt")
        assertTrue("онбординг зовёт CloudAuthorizationPanel", src.contains("CloudAuthorizationPanel("))
        assertFalse("копия CloudSignIn удалена", src.contains("CloudSignIn"))
    }

    @Test fun `the shared panel speaks resources, not Russian literals`() {
        val src = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/CloudAuthorizationPanel.kt")
        val offenders = src.lineSequence().withIndex().filter { (_, line) ->
            val code = line.trimStart()
            !code.startsWith("//") && !code.startsWith("*") && !code.startsWith("/*") &&
                cyrillic.containsMatchIn(line.substringBefore(" // "))
        }.map { (index, _) -> index + 1 }.toList()
        assertEquals("русские литералы в строках панели: $offenders", emptyList<Int>(), offenders)
    }

    @Test fun `the state model maps every phase to its message resource`() {
        // Ожидание кода и недоступность в сборке: у каждого хранилища своя строка.
        assertEquals(R.string.profile_onb_signin_requesting, signInMessage(ProviderAuthPhase.REQUESTING_CODE, null, CloudService.GOOGLE_DRIVE))
        assertEquals(R.string.profile_onb_signin_unavailable, signInMessage(ProviderAuthPhase.CONFIGURATION_REQUIRED, null, CloudService.GOOGLE_DRIVE))
        assertEquals(R.string.onedrive_signin_unavailable, signInMessage(ProviderAuthPhase.CONFIGURATION_REQUIRED, null, CloudService.ONEDRIVE))
        assertEquals(R.string.yandex_signin_unavailable, signInMessage(ProviderAuthPhase.CONFIGURATION_REQUIRED, null, CloudService.YANDEX_DISK))
        // Отказ и истечение кода: строки общие.
        assertEquals(R.string.profile_onb_signin_denied, signInMessage(ProviderAuthPhase.DENIED, null, CloudService.YANDEX_DISK))
        assertEquals(R.string.profile_onb_signin_expired, signInMessage(ProviderAuthPhase.EXPIRED, null, CloudService.GOOGLE_DRIVE))
        // Повторный вход: у каждого хранилища своя строка.
        assertEquals(R.string.profile_onb_signin_again, signInMessage(ProviderAuthPhase.REAUTH_REQUIRED, null, CloudService.GOOGLE_DRIVE))
        assertEquals(R.string.onedrive_signin_again, signInMessage(ProviderAuthPhase.REAUTH_REQUIRED, null, CloudService.ONEDRIVE))
        assertEquals(R.string.yandex_signin_again, signInMessage(ProviderAuthPhase.REAUTH_REQUIRED, null, CloudService.YANDEX_DISK))
        // Ошибки входа: сеть/таймаут и лимит — по хранилищу, хранилище/прочее — общие строки.
        assertEquals(R.string.profile_onb_signin_network, signInMessage(ProviderAuthPhase.ERROR, ProviderAuthError.NETWORK, CloudService.GOOGLE_DRIVE))
        assertEquals(R.string.onedrive_signin_network, signInMessage(ProviderAuthPhase.ERROR, ProviderAuthError.TIMEOUT, CloudService.ONEDRIVE))
        assertEquals(R.string.yandex_signin_network, signInMessage(ProviderAuthPhase.ERROR, ProviderAuthError.NETWORK, CloudService.YANDEX_DISK))
        assertEquals(R.string.profile_onb_signin_quota, signInMessage(ProviderAuthPhase.ERROR, ProviderAuthError.QUOTA, CloudService.GOOGLE_DRIVE))
        assertEquals(R.string.onedrive_signin_quota, signInMessage(ProviderAuthPhase.ERROR, ProviderAuthError.QUOTA, CloudService.ONEDRIVE))
        assertEquals(R.string.profile_onb_signin_storage, signInMessage(ProviderAuthPhase.ERROR, ProviderAuthError.STORAGE, CloudService.GOOGLE_DRIVE))
        assertEquals(R.string.profile_onb_signin_failed, signInMessage(ProviderAuthPhase.ERROR, ProviderAuthError.INVALID_RESPONSE, CloudService.YANDEX_DISK))
        // Успех и отмена показывают вводный экран: у каждого хранилища своя строка.
        assertEquals(R.string.profile_onb_signin_intro, signInMessage(ProviderAuthPhase.SIGNED_OUT, null, CloudService.GOOGLE_DRIVE))
        assertEquals(R.string.onedrive_signin_intro, signInMessage(ProviderAuthPhase.SIGNED_OUT, null, CloudService.ONEDRIVE))
        assertEquals(R.string.yandex_signin_intro, signInMessage(ProviderAuthPhase.SIGNED_OUT, null, CloudService.YANDEX_DISK))
        // Экран ожидания: нет сети по хранилищу, тихое ожидание общее.
        assertEquals(R.string.profile_onb_signin_offline_waiting, signInWaitingMessage(CloudService.GOOGLE_DRIVE, offline = true))
        assertEquals(R.string.onedrive_signin_offline_waiting, signInWaitingMessage(CloudService.ONEDRIVE, offline = true))
        assertEquals(R.string.yandex_signin_offline_waiting, signInWaitingMessage(CloudService.YANDEX_DISK, offline = true))
        assertEquals(R.string.profile_onb_signin_waiting, signInWaitingMessage(CloudService.YANDEX_DISK, offline = false))
    }

    @Test fun `authorization completion respects new-grant guard for TV-BUG-1`() {
        assertTrue(shouldCompleteAuthorization(ProviderAuthPhase.AUTHORIZED, "cred-1", initialCredential = null, waitForNewGrant = false))
        assertFalse(shouldCompleteAuthorization(ProviderAuthPhase.AUTHORIZED, "cred-1", initialCredential = "cred-1", waitForNewGrant = true))
        assertTrue(shouldCompleteAuthorization(ProviderAuthPhase.AUTHORIZED, "cred-2", initialCredential = "cred-1", waitForNewGrant = true))
        assertFalse(shouldCompleteAuthorization(ProviderAuthPhase.WAITING, "cred-2", initialCredential = "cred-1", waitForNewGrant = true))
    }

    @Test fun `switch recovery waits for a new grant after timeout before completing sign-in`() {
        val source = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/SyncSwitchPrompt.kt")
        assertTrue("reauthentication must reject the stale authorized credential until a new grant arrives",
            source.contains("CloudAuthorizationPanel(controller, service, waitForNewGrant = true)"))
    }

    @Test fun `waiting status keeps offline warning when polling hits network error`() {
        assertEquals(WaitingStatus.Message(R.string.profile_onb_signin_offline_waiting),
            signInWaitingStatus(CloudService.GOOGLE_DRIVE, ProviderAuthError.NETWORK, remainingSeconds = 120))
        assertEquals(WaitingStatus.Message(R.string.onedrive_signin_offline_waiting),
            signInWaitingStatus(CloudService.ONEDRIVE, ProviderAuthError.TIMEOUT, remainingSeconds = 0))
        assertEquals(WaitingStatus.Countdown(2, 5),
            signInWaitingStatus(CloudService.YANDEX_DISK, error = null, remainingSeconds = 125))
        assertEquals(WaitingStatus.Message(R.string.profile_onb_signin_waiting),
            signInWaitingStatus(CloudService.YANDEX_DISK, error = null, remainingSeconds = 0))
    }

    @Test fun `both entry points wire completion, new-grant guard, cancellation and waiting status`() {
        val panel = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/sync/CloudAuthorizationPanel.kt")
        assertTrue("панель проверяет переход через shouldCompleteAuthorization", panel.contains("shouldCompleteAuthorization("))
        assertTrue("панель вызывает onAuthorized", panel.contains("onAuthorized()"))
        assertTrue("панель отменяет вход при выходе из композиции", panel.contains("controller.cancelSignIn()"))
        assertTrue("панель выбирает статус ожидания через signInWaitingStatus", panel.contains("signInWaitingStatus("))

        val onboarding = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/profile/OnboardingSync.kt")
        assertTrue("онбординг открывает сравнение по успеху", onboarding.contains("CloudAuthStyle.ONBOARDING) { compare(cloud) }"))

        val settings = source("app-tv/src/main/kotlin/app/plasmatv/tv/ui/settings/SyncSettings.kt")
        assertTrue("настройки передают waitForNewGrant и открывают сравнение",
            settings.contains("waitForNewGrant = cloud.needsSignIn) { compare(cloud) }"))
    }
}
