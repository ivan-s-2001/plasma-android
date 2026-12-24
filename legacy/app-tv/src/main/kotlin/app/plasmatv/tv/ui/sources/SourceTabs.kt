package app.plasmatv.tv.ui.sources

import app.plasmatv.core.model.provider.AdapterInfo
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.tv.data.SearchEndpointSettings
import app.plasmatv.tv.ui.LoadState
import app.plasmatv.tv.ui.loadState
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

internal data class SourceTab(
    val adapterId: String,
    val results: LoadState<List<SourceCandidate>>,
)

/** One request for the visible tab. Completed responses are cached for this title's screen. */
internal class SourceTabs(
    private val scope: CoroutineScope,
    val options: List<AdapterInfo>,
    private val rememberSelection: (String) -> Unit,
    private val dynamicOptions: Boolean = false,
    private val search: suspend (String, Map<String, SearchEndpointSettings>, Boolean) -> List<SourceCandidate>,
) {
    private val _tab = MutableStateFlow<SourceTab?>(null)
    val tab = _tab.asStateFlow()
    private var endpoints: Map<String, SearchEndpointSettings> = emptyMap()
    private val results = mutableMapOf<String, LoadState<List<SourceCandidate>>>()
    private var visible = false
    private var job: Job? = null

    fun available(settings: Map<String, SearchEndpointSettings>): List<AdapterInfo> =
        if (dynamicOptions) settings.map { (id, endpoint) -> AdapterInfo(id, endpoint.label ?: id) }
        else options.filter { settings[it.id]?.url?.isNotBlank() == true }

    fun show(settings: Map<String, SearchEndpointSettings>, initialId: String) {
        val configured = available(settings)
        val previous = _tab.value?.adapterId
        val current = sequenceOf(previous, initialId).filterNotNull().firstOrNull { id -> configured.any { it.id == id } }
            ?: configured.firstOrNull()?.id
        val endpointChanged = previous != current || (current != null && endpoints[current] != settings[current])
        results.keys.removeAll { endpoints[it] != settings[it] }
        endpoints = settings
        visible = true
        if (endpointChanged) cancelSearch()
        if (current == null) _tab.value = null else activate(current)
    }

    /**
     * Results another screen state already loaded for [id] with [settings] (the «Смотреть» pick), so
     * opening the list does not search again. Ignored once the tabs are shown or [id] has results.
     */
    fun prefill(id: String, settings: Map<String, SearchEndpointSettings>, found: List<SourceCandidate>) {
        if (visible || (endpoints[id] == settings[id] && results[id] is LoadState.Content) || available(settings).none { it.id == id }) return
        if (results.isNotEmpty() && endpoints != settings) results.clear()
        endpoints = settings
        results[id] = LoadState.Content(found)
    }

    suspend fun forPlayback(id: String, config: Map<String, SearchEndpointSettings>): List<SourceCandidate> {
        if (endpoints[id] == config[id]) {
            (results[id] as? LoadState.Content)?.let { return it.value }
        }
        return search(id, config, false).also { found ->
            currentCoroutineContext().ensureActive()
            prefill(id, config, found)
        }
    }

    fun hide() {
        visible = false
        cancelSearch()
    }

    fun select(id: String) {
        if (!visible || _tab.value?.adapterId == id || available(endpoints).none { it.id == id }) return
        cancelSearch()
        rememberSelection(id)
        activate(id)
    }

    fun stop() { cancelSearch() }

    fun reload() {
        val id = _tab.value?.adapterId ?: return
        cancelSearch()
        results.remove(id)
        activate(id, refresh = true)
    }

    private fun cancelSearch() {
        job?.cancel()
        job = null
    }

    private fun activate(id: String, refresh: Boolean = false) {
        _tab.value = SourceTab(id, results[id] ?: LoadState.Loading)
        if (!visible || id in results || job?.isActive == true) return
        val config = endpoints
        job = scope.launch {
            val result = loadState { search(id, config, refresh) }
            ensureActive()
            results[id] = result
            _tab.value = SourceTab(id, result)
        }
    }
}
