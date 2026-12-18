package app.plasmatv.core.model.provider

/** Stable registration ID and display name. IDs outlive endpoint and credential changes. */
data class AdapterInfo(val id: String, val title: String)

data class AdapterRegistration<Config, Adapter>(
    val info: AdapterInfo,
    val create: (Config) -> Adapter,
)

/** The host owns registration and configuration. Adapters receive only their own inputs. */
class AdapterRegistry<Config, Adapter>(registrations: List<AdapterRegistration<Config, Adapter>>) {
    val options = registrations.map { it.info }
    private val byId = registrations.associateBy { it.info.id }

    init {
        require(options.isNotEmpty() && options.all { it.id.isNotBlank() })
        require(byId.size == options.size) { "Duplicate adapter ID" }
    }

    fun selected(id: String?): AdapterInfo = byId[id]?.info ?: options.first()

    fun open(id: String, config: Config): Adapter? = byId[id]?.create?.invoke(config)
}
