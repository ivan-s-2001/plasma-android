package app.plasmatv.tv.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.runBlocking
import org.junit.Assert.*
import org.junit.Test

class PlasmaSyncSecretGuardTest {
    /**
     * The real repository without its Android constructor: no DataStore, Room or Keystore exists,
     * so a write that gets past the guard fails with something other than IllegalArgumentException.
     */
    private fun repositoryWithoutStorage(): SettingsRepository {
        val unsafe = Class.forName("sun.misc.Unsafe").getDeclaredField("theUnsafe")
            .apply { isAccessible = true }.get(null)
        val repository = unsafe.javaClass.getMethod("allocateInstance", Class::class.java)
            .invoke(unsafe, SettingsRepository::class.java) as SettingsRepository
        SettingsRepository::class.java.getDeclaredField("ioDispatcher").apply { isAccessible = true }
            .set(repository, Dispatchers.Unconfined as CoroutineDispatcher)
        return repository
    }

    private fun assertRejected(write: suspend SettingsRepository.(Map<SettingDefinition, String>) -> Unit) {
        listOf(SettingKeys.PLASMA_PASSWORD, SettingKeys.PLASMA_TOKEN).forEach { key ->
            val failure = runCatching { runBlocking { repositoryWithoutStorage().write(mapOf(key to "x")) } }.exceptionOrNull()
            assertTrue("${key.name}: $failure", failure is IllegalArgumentException)
        }
    }

    @Test fun setAllRejectsPlasmaPasswordAndToken() = assertRejected { setAll(it) }

    @Test fun setRemoteRejectsPlasmaPasswordAndToken() = assertRejected { setRemote(it, null) }
}
