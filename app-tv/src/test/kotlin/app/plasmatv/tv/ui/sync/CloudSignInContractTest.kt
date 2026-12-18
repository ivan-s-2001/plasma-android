package app.plasmatv.tv.ui.sync

import app.plasmatv.core.sync.ProviderLinkStore
import app.plasmatv.core.sync.ProviderStatus
import app.plasmatv.core.sync.SyncConnections
import app.plasmatv.core.sync.SyncCore
import app.plasmatv.core.sync.SyncDestination
import app.plasmatv.core.sync.SyncRuntime
import app.plasmatv.core.sync.SyncRuntimeStore
import app.plasmatv.core.sync.SyncState
import app.plasmatv.core.sync.SyncStore
import app.plasmatv.providers.sync.objectstore.DeviceAuthSession
import app.plasmatv.providers.sync.objectstore.DeviceCode
import app.plasmatv.providers.sync.objectstore.DeviceOAuthApi
import app.plasmatv.providers.sync.objectstore.OAuthFailure
import app.plasmatv.providers.sync.objectstore.OAuthGrant
import app.plasmatv.providers.sync.objectstore.Poll
import app.plasmatv.providers.sync.objectstore.ProviderAuthError
import app.plasmatv.providers.sync.objectstore.ProviderAuthPhase
import app.plasmatv.providers.sync.objectstore.TokenVault
import app.plasmatv.providers.sync.objectstore.Tokens
import app.plasmatv.tv.R
import app.plasmatv.tv.data.sync.CloudSyncController
import app.plasmatv.tv.ui.TestStrings
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancel
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * A48, п.1 (основание: ревью W2-a34, P3 — вход в облако продублирован в онбординге и настройках):
 * характеристика поведения обоих мест до выноса общей панели. Compose-теста на JVM здесь нет
 * (как в [app.plasmatv.tv.ui.ProfileLanguageScreensTest]), поэтому контракт делится на две части:
 * (1) тексты состояний — русские ожидания ниже построчно равны литералам панели настроек, которые
 * совпадают с ресурсами онбординга (сверено), английские — ресурсам values-en; (2) машина состояний,
 * которую оба места крутят через контроллер и провайдер. Тесты зелёные на старом коде и не меняются
 * после п.2: ресурсы и контроллер вынос не трогает.
 */
class CloudSignInContractTest {
    private val cyrillic = Regex("[А-Яа-яЁё]")

    // --- 1. Тексты состояний: RU — то, что показывают оба места; EN — ресурсы онбординга. ---

    @Test fun `the Russian text of every sign-in state is shown by both places`() {
        // Ожидание кода.
        assertEquals("Запрашиваем код входа…", TestStrings.ru(R.string.profile_onb_signin_requesting))
        // Код показан: подпись кода, QR каждого хранилища, счёт действия и ожидание.
        assertEquals("Код для телефона", TestStrings.ru(R.string.profile_onb_signin_code))
        assertEquals("QR-код для входа в Google", TestStrings.ru(R.string.profile_onb_signin_qr))
        assertEquals("QR-код для входа в Microsoft", TestStrings.ru(R.string.onedrive_signin_qr))
        assertEquals("QR-код для входа в Яндекс", TestStrings.ru(R.string.yandex_signin_qr))
        assertEquals("Ждём подтверждения…", TestStrings.ru(R.string.profile_onb_signin_waiting))
        assertEquals("Ждём подтверждения · код действует 12:34", TestStrings.ru(R.string.profile_onb_signin_expires, 12, 34))
        // Нет сети в ожидании кода: код остаётся, сообщается об отсутствии связи.
        assertEquals("Нет связи с Google · продолжаем ждать", TestStrings.ru(R.string.profile_onb_signin_offline_waiting))
        assertEquals("Нет связи с Microsoft · продолжаем ждать", TestStrings.ru(R.string.onedrive_signin_offline_waiting))
        assertEquals("Нет связи с Яндексом · продолжаем ждать", TestStrings.ru(R.string.yandex_signin_offline_waiting))
        // Успех и отмена возвращают вводный экран; ошибка — фазы отказа.
        assertEquals("Войдите в Google для обмена через личное хранилище.", TestStrings.ru(R.string.profile_onb_signin_intro))
        assertEquals("Войдите в Microsoft для обмена через личное хранилище.", TestStrings.ru(R.string.onedrive_signin_intro))
        assertEquals("Войдите в Яндекс для обмена через личное хранилище.", TestStrings.ru(R.string.yandex_signin_intro))
        assertEquals("Доступ не разрешён. Можно повторить вход.", TestStrings.ru(R.string.profile_onb_signin_denied))
        assertEquals("Срок действия кода истёк. Получите новый код.", TestStrings.ru(R.string.profile_onb_signin_expired))
        assertEquals("Войдите в Google повторно.", TestStrings.ru(R.string.profile_onb_signin_again))
        assertEquals("Войдите в Microsoft повторно.", TestStrings.ru(R.string.onedrive_signin_again))
        assertEquals("Войдите в Яндекс повторно.", TestStrings.ru(R.string.yandex_signin_again))
        assertEquals("Нет связи с Google. Повторите позже.", TestStrings.ru(R.string.profile_onb_signin_network))
        assertEquals("Нет связи с Microsoft. Повторите позже.", TestStrings.ru(R.string.onedrive_signin_network))
        assertEquals("Нет связи с Яндексом. Повторите позже.", TestStrings.ru(R.string.yandex_signin_network))
        assertEquals("Google временно ограничил запросы. Повторите позже.", TestStrings.ru(R.string.profile_onb_signin_quota))
        assertEquals("Microsoft временно ограничил запросы. Повторите позже.", TestStrings.ru(R.string.onedrive_signin_quota))
        assertEquals("Яндекс временно ограничил запросы. Повторите позже.", TestStrings.ru(R.string.yandex_signin_quota))
        assertEquals("Не удалось сохранить данные входа.", TestStrings.ru(R.string.profile_onb_signin_storage))
        assertEquals("Не удалось выполнить вход. Повторите попытку.", TestStrings.ru(R.string.profile_onb_signin_failed))
        assertEquals("В этой сборке вход в Google Диск недоступен.", TestStrings.ru(R.string.profile_onb_signin_unavailable))
        assertEquals("В этой сборке вход в OneDrive недоступен.", TestStrings.ru(R.string.onedrive_signin_unavailable))
        assertEquals("В этой сборке вход в Яндекс Диск недоступен.", TestStrings.ru(R.string.yandex_signin_unavailable))
        // Кнопка повторного запроса кода.
        assertEquals("Получить код", TestStrings.ru(R.string.profile_onb_signin_get_code))
    }

    @Test fun `the English text of every sign-in state exists without Cyrillic`() {
        val texts = listOf(
            R.string.profile_onb_signin_requesting, R.string.profile_onb_signin_code,
            R.string.profile_onb_signin_qr, R.string.onedrive_signin_qr, R.string.yandex_signin_qr,
            R.string.profile_onb_signin_waiting, R.string.profile_onb_signin_denied,
            R.string.profile_onb_signin_expired, R.string.profile_onb_signin_again,
            R.string.onedrive_signin_again, R.string.yandex_signin_again,
            R.string.profile_onb_signin_network, R.string.onedrive_signin_network, R.string.yandex_signin_network,
            R.string.profile_onb_signin_quota, R.string.onedrive_signin_quota, R.string.yandex_signin_quota,
            R.string.profile_onb_signin_storage, R.string.profile_onb_signin_failed,
            R.string.profile_onb_signin_intro, R.string.onedrive_signin_intro, R.string.yandex_signin_intro,
            R.string.profile_onb_signin_unavailable, R.string.onedrive_signin_unavailable, R.string.yandex_signin_unavailable,
            R.string.profile_onb_signin_get_code,
            R.string.profile_onb_signin_offline_waiting, R.string.onedrive_signin_offline_waiting, R.string.yandex_signin_offline_waiting,
        )
        for (id in texts) {
            val text = TestStrings.en(id)
            assertTrue("$id is empty", text.isNotBlank())
            assertFalse("$id in English has Cyrillic: $text", cyrillic.containsMatchIn(text))
        }
        assertEquals("Requesting a sign-in code…", TestStrings.en(R.string.profile_onb_signin_requesting))
        assertEquals("Code for your phone", TestStrings.en(R.string.profile_onb_signin_code))
        assertEquals("Waiting for approval · code valid for 12:34", TestStrings.en(R.string.profile_onb_signin_expires, 12, 34))
        assertEquals("Waiting for approval…", TestStrings.en(R.string.profile_onb_signin_waiting))
        assertEquals("Can't reach Google · still waiting", TestStrings.en(R.string.profile_onb_signin_offline_waiting))
        assertEquals("Get a code", TestStrings.en(R.string.profile_onb_signin_get_code))
    }

    // --- 2. Машина состояний: DeviceAuthSession, которую провайдеры крутят из beginSignIn обоих мест. ---

    private class FakeApi(
        private val beforeStart: suspend () -> Unit = {},
        private val startFailure: OAuthFailure? = null,
        private val pollFailure: ProviderAuthError? = null,
        private val answer: Poll = Poll.Pending,
    ) : DeviceOAuthApi {
        override suspend fun start(): DeviceCode {
            beforeStart()
            startFailure?.let { throw it }
            return DeviceCode("fixture-device-code", "TV-1234", "https://microsoft.com/devicelogin",
                900, 1, "https://microsoft.com/devicelogin?user_code=TV-1234")
        }

        override suspend fun poll(code: DeviceCode): Poll {
            pollFailure?.let { throw OAuthFailure(it) }
            return answer
        }

        override suspend fun refresh(refreshToken: String) = Tokens("fixture-access", "fixture-refresh", 3600)
    }

    private class MemoryVault : TokenVault {
        var grant: OAuthGrant? = null
        override suspend fun load() = grant
        override suspend fun save(grant: OAuthGrant) { this.grant = grant }
        override suspend fun clear() { grant = null }
    }

    private fun session(api: DeviceOAuthApi, vault: TokenVault = MemoryVault(), sleep: suspend (Long) -> Unit = { delay(it) }) =
        DeviceAuthSession(api, vault, "fixture-client", clock = { 0 }, sleep = sleep)

    @Test fun `the code is requested, then shown with the address and its lifetime`() = runBlocking { withTimeout(30_000) {
        val start = CompletableDeferred<Unit>()
        val api = FakeApi(beforeStart = { start.await() })
        val owner = session(api, sleep = { awaitCancellation() })
        val job = launch { owner.authorize() }
        // Ожидание кода: фаза запроса, пока сервис не ответил.
        assertEquals(ProviderAuthPhase.REQUESTING_CODE, owner.state.first { it.phase == ProviderAuthPhase.REQUESTING_CODE }.phase)
        start.complete(Unit)
        // Код показан: код, адрес, полный адрес и срок действия.
        val waiting = owner.state.first { it.phase == ProviderAuthPhase.WAITING }
        assertEquals("TV-1234", waiting.userCode)
        assertEquals("https://microsoft.com/devicelogin", waiting.verificationUrl)
        assertEquals("https://microsoft.com/devicelogin?user_code=TV-1234", waiting.completeUrl)
        assertEquals(900_000L, waiting.expiresAtMs)
        job.cancelAndJoin()
    } }

    @Test fun `the phone grant authorizes the storage`() = runBlocking { withTimeout(30_000) {
        val vault = MemoryVault()
        val api = FakeApi(answer = Poll.Granted(Tokens("fixture-access", "fixture-refresh", 3600)))
        val owner = session(api, vault, sleep = {})
        owner.authorize()
        // Успех: хранилище авторизовано, grant сохранён.
        assertEquals(ProviderAuthPhase.AUTHORIZED, owner.state.value.phase)
        assertNotNull(vault.grant)
    } }

    @Test fun `a refused or expired code ends in its own phase`() = runBlocking { withTimeout(30_000) {
        val denied = session(FakeApi(answer = Poll.Denied), sleep = {})
        denied.authorize()
        assertEquals(ProviderAuthPhase.DENIED, denied.state.value.phase)
        assertEquals(ProviderAuthError.DENIED, denied.state.value.error)
        val expired = session(FakeApi(answer = Poll.Expired), sleep = {})
        expired.authorize()
        assertEquals(ProviderAuthPhase.EXPIRED, expired.state.value.phase)
    } }

    @Test fun `a network failure while waiting keeps the code and reports no connection`() = runBlocking { withTimeout(30_000) {
        val api = FakeApi(pollFailure = ProviderAuthError.NETWORK)
        val owner = session(api, sleep = { delay(20) })
        val job = launch { owner.authorize() }
        // Нет сети в ожидании: код остаётся на экране, состояние несёт ошибку связи.
        val waiting = owner.state.first { it.error == ProviderAuthError.NETWORK }
        assertEquals(ProviderAuthPhase.WAITING, waiting.phase)
        assertEquals("TV-1234", waiting.userCode)
        job.cancelAndJoin()
    } }

    @Test fun `a network failure at the start is an error phase`() = runBlocking { withTimeout(30_000) {
        val owner = session(FakeApi(startFailure = OAuthFailure(ProviderAuthError.NETWORK)), sleep = {})
        owner.authorize()
        assertEquals(ProviderAuthPhase.ERROR, owner.state.value.phase)
        assertEquals(ProviderAuthError.NETWORK, owner.state.value.error)
        val storage = session(FakeApi(startFailure = OAuthFailure(ProviderAuthError.STORAGE)), sleep = {})
        storage.authorize()
        assertEquals(ProviderAuthPhase.ERROR, storage.state.value.phase)
        assertEquals(ProviderAuthError.STORAGE, storage.state.value.error)
    } }

    @Test fun `cancelling the wait leaves the storage signed out`() = runBlocking { withTimeout(30_000) {
        val owner = session(FakeApi(), sleep = { awaitCancellation() })
        val job = launch { owner.authorize() }
        owner.state.first { it.phase == ProviderAuthPhase.WAITING }
        // Отмена: закрытие панели снимает вход, хранилище снова «Войдите…» (вводный экран).
        job.cancelAndJoin()
        assertEquals(ProviderAuthPhase.SIGNED_OUT, owner.state.value.phase)
    } }

    // --- 3. Оба места крутят контроллер одинаково: открытие просит код, закрытие отменяет вход. ---

    private class MemoryStore(group: String) : SyncStore {
        private val state = SyncState(group, "fixture-device", "fixture-generation-$group")
        override suspend fun <T> transaction(block: (SyncState) -> T): T = synchronized(state) { block(state) }
    }

    private class FixtureProvider(private val session: DeviceAuthSession) : app.plasmatv.providers.sync.objectstore.CloudProvider {
        override val type = "fixture-cloud"
        override val id = "fixture-route"
        override val configured = true
        override val state = session.state
        override suspend fun restore() = session.restore()
        override suspend fun authorize() = session.authorize()
        override suspend fun credentialId() = session.credentialId()
        override suspend fun signOut() = session.forgetLocalAuthorization()
        override fun destination(credentialId: String): SyncDestination =
            throw UnsupportedOperationException("the sheet flow never opens a route")
    }

    @Test fun `both sheets ask the code on open and cancel it on close`() = runBlocking { withTimeout(30_000) {
        val api = FakeApi()
        val owner = session(api, sleep = { awaitCancellation() })
        val provider = FixtureProvider(owner)
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val core = SyncCore(MemoryStore("fixture-local"), clock = { 100 })
        val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        })
        val links = object : ProviderLinkStore {
            private var value: String? = null
            override suspend fun read(providerId: String) = value
            override suspend fun write(providerId: String, value: String) { this.value = value }
            override suspend fun transaction(block: suspend () -> Unit) = block()
        }
        val controller = CloudSyncController(scope, SyncConnections(runtime, links, emptyMap()), provider)
        try {
            // Открытие листа: beginSignIn доходит до кода на экране.
            controller.beginSignIn()
            val waiting = controller.authState.first { it.phase == ProviderAuthPhase.WAITING }
            assertEquals("TV-1234", waiting.userCode)
            // Закрытие листа: cancelSignIn снимает вход — состояние уходит из ожидания.
            controller.cancelSignIn()
            assertEquals(ProviderAuthPhase.SIGNED_OUT, controller.authState.first { it.phase != ProviderAuthPhase.WAITING }.phase)
            // Повторное открытие снова просит код.
            controller.beginSignIn()
            assertEquals(ProviderAuthPhase.WAITING, controller.authState.first { it.phase == ProviderAuthPhase.WAITING }.phase)
            controller.cancelSignIn()
        } finally {
            controller.close()
            runtime.shutdown()
            scope.cancel()
        }
    } }
}