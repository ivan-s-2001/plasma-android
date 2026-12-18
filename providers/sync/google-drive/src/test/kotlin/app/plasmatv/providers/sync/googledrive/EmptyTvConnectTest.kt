package app.plasmatv.providers.sync.googledrive

import app.plasmatv.core.sync.*
import java.util.UUID
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.runBlocking
import kotlinx.serialization.json.JsonPrimitive
import org.junit.Assert.*
import org.junit.Test

/**
 * Owner decision 2026-12-10: a TV that holds only what onboarding wrote — one profile and its
 * settings — is an empty TV. It takes the cloud set as-is: no question, no upload of its own
 * profile. A register or a second profile is user data again: the question returns and nothing
 * is lost while it is open. An empty cloud still receives the local set as before.
 */
class EmptyTvConnectTest {

    /** One device: the local set, the runtime, the link store and its routes. */
    private class Rig(scope: CoroutineScope, group: String, generation: String? = null, device: String = "sim-$group") {
        val core = SyncCore(object : SyncStore {
            val state = SyncState(group, device, generation ?: "generation-$group")
            override suspend fun <T> transaction(block: (SyncState) -> T) = synchronized(state) { block(state) }
        })
        val runtime = SyncRuntime(scope, core, object : SyncRuntimeStore {
            override val revisions = kotlinx.coroutines.flow.emptyFlow<Pair<Long, Long>>()
            override suspend fun loadStatus() = emptyMap<String, ProviderStatus>()
            override suspend fun saveStatus(state: Map<String, ProviderStatus>) = Unit
        })
        private val links = mutableMapOf<String, String>()
        val linkStore = object : ProviderLinkStore {
            override suspend fun read(providerId: String) = links[providerId]
            override suspend fun write(providerId: String, value: String) { links[providerId] = value }
            override suspend fun transaction(block: suspend () -> Unit) = block()
        }
        fun route(id: String, destination: SyncDestination) = SyncConnections(runtime, linkStore,
            mapOf(id to { _: String -> destination })).open(id, id, "fixture-credential")
        suspend fun shutdown() = runtime.shutdown()
    }

    private fun B2Drive.dataset() = destination()

    /** What onboarding writes: one profile and its interface language, nothing else. */
    private suspend fun onboardingProfile(core: SyncCore): String {
        val id = UUID.randomUUID().toString()
        core.change(Address("profiles", id), JsonPrimitive("{\"name\":\"Гость\",\"color\":\"blue\"}"))
        core.change(Address(profileSection(id, "settings"), "ui.language"), JsonPrimitive("ru-RU"))
        return id
    }

    /** Пункт 1: ТВ только с записями онбординга — пустой. Облачный набор принимается молча,
     *  свой профиль не уходит в облако, облако не перепубликовывается. */
    @Test fun `an onboarding-only TV takes the cloud set without a question`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val googleDrive = B2Drive()
        val google = googleDrive.dataset()
        try {
            // Набор другого ТВ: профиль и регистр — пользовательские данные.
            val seed = Rig(scope, "cloud-home", device = "sim-seed")
            val seedProfile = UUID.randomUUID().toString()
            seed.core.change(Address("profiles", seedProfile), JsonPrimitive("{\"name\":\"Seed\"}"))
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route("google", google).connect())
            val cloudGeneration = seed.core.datasetIdentity().second

            // Этот ТВ: только онбординг — один профиль и его язык.
            val tv = Rig(scope, "tv-home")
            val tvProfile = onboardingProfile(tv.core)
            val route = tv.route("google", google)

            assertNull("an empty TV is not asked", route.connect())

            val records = tv.core.snapshot().records
            assertTrue("the cloud register arrived", records.any { it.address.section == "favorites" && it.address.entity == "cloud-title" })
            assertTrue("the cloud profile arrived", records.any { it.address.section == "profiles" && it.address.entity == seedProfile })
            assertFalse("the local profile was not uploaded", records.any { it.address.entity == tvProfile })
            assertEquals("the cloud set was not republished", cloudGeneration, requireNotNull(google.inspect()).generation)
            assertEquals("the TV joined the cloud group", "cloud-home", tv.core.datasetIdentity().first)
            assertTrue("the route is linked", route.linked())
        } finally {
            scope.cancel()
        }
    }

    /** Пункт 2: онбординг плюс одна запись истории — уже пользовательские данные. Вопрос
     *  задаётся, ничего не теряется, облако не тронуто до ответа. */
    @Test fun `onboarding plus one history record asks the question and keeps everything`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val googleDrive = B2Drive()
        val google = googleDrive.dataset()
        try {
            val seed = Rig(scope, "cloud-home", device = "sim-seed")
            val seedProfile = UUID.randomUUID().toString()
            seed.core.change(Address("profiles", seedProfile), JsonPrimitive("{\"name\":\"Seed\"}"))
            seed.core.change(Address("favorites", "cloud-title"), JsonPrimitive(true))
            assertNull(seed.route("google", google).connect())
            val cloudGeneration = seed.core.datasetIdentity().second

            val tv = Rig(scope, "tv-home")
            val tvProfile = onboardingProfile(tv.core)
            tv.core.change(Address("favorites", "tv-title"), JsonPrimitive(true))
            val route = tv.route("google", google)

            val choice = route.connect()
            assertNotNull("a register makes the TV worth asking about", choice)
            assertTrue(requireNotNull(choice).cloudExists)

            val records = tv.core.snapshot().records
            assertTrue("the history record stayed", records.any { it.address.entity == "tv-title" })
            assertTrue("the profile stayed", records.any { it.address.section == "profiles" && it.address.entity == tvProfile })
            assertEquals("the question did not move the TV", "tv-home", tv.core.datasetIdentity().first)
            assertEquals("the cloud is untouched until the answer", cloudGeneration, requireNotNull(google.inspect()).generation)
            assertFalse("nothing was linked without an answer", route.linked())
        } finally {
            scope.cancel()
        }
    }

    /** Пункт 3: облако пусто — как и прежде, публикация локального набора без вопроса. */
    @Test fun `an empty cloud still receives the local set as before`() = runBlocking {
        val scope = CoroutineScope(Dispatchers.Default)
        val googleDrive = B2Drive()
        val google = googleDrive.dataset()
        try {
            val tv = Rig(scope, "tv-home")
            val tvProfile = onboardingProfile(tv.core)
            val route = tv.route("google", google)

            assertNull("an empty cloud publishes without a question", route.connect())

            val cut = requireNotNull(google.inspect())
            assertEquals("the local set was published", "tv-home", cut.group)
            assertTrue("the onboarding profile went up with the set", cut.cloudHasUserData)
            assertTrue("the route is linked", route.linked())
            assertTrue("the local profile stayed local",
                tv.core.snapshot().records.any { it.address.section == "profiles" && it.address.entity == tvProfile })
        } finally {
            scope.cancel()
        }
    }
}
