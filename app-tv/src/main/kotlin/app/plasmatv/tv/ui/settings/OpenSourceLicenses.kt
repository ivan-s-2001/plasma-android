package app.plasmatv.tv.ui.settings

import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.platform.LocalContext
import androidx.tv.material3.MaterialTheme
import androidx.tv.material3.Text
import app.plasmatv.design.LazyOptionSheet
import app.plasmatv.design.OptionRow
import app.plasmatv.design.OptionSheet
import app.plasmatv.design.PlasmaSpace
import app.plasmatv.design.SkeletonTextLine
import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.rememberProfileText
import java.io.IOException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class LicenseEntry(
    val id: String,
    val name: String,
    val version: String = "",
    val license: String = "",
    val assets: List<String> = emptyList(),
    val raw: String = "",
)

private val licenseJson = Json { ignoreUnknownKeys = true }

internal fun parseLicenseManifest(rawJson: String): List<LicenseEntry> =
    licenseJson.decodeFromString(rawJson)

internal data class LicenseListFocusTarget(val id: String, val index: Int)

internal fun resolveLicenseListFocusTarget(
    entries: List<LicenseEntry>?,
    lastOpenedId: String?,
): LicenseListFocusTarget? {
    if (entries.isNullOrEmpty()) return null
    val index = lastOpenedId?.let { id -> entries.indexOfFirst { it.id == id } }?.takeIf { it >= 0 } ?: 0
    return LicenseListFocusTarget(id = entries[index].id, index = index)
}

@Composable
internal fun OpenSourceLicenses(onDismiss: () -> Unit) {
    val text = rememberProfileText()
    val context = LocalContext.current
    val manifest by produceState<List<LicenseEntry>?>(null, context) {
        value = withContext(Dispatchers.IO) {
            try {
                context.assets.open("licenses/manifest.json").bufferedReader().use {
                    parseLicenseManifest(it.readText())
                }
            } catch (_: IOException) {
                emptyList()
            }
        }
    }
    var selected by remember { mutableStateOf<LicenseEntry?>(null) }
    var lastOpenedId by remember { mutableStateOf<String?>(null) }
    val listState = rememberLazyListState()
    val license = selected
    if (license == null) {
        val restoreFocus = remember { FocusRequester() }
        val entries = manifest
        val focusTarget = remember(entries, lastOpenedId) {
            resolveLicenseListFocusTarget(entries, lastOpenedId)
        }
        LazyOptionSheet(
            text(R.string.about_notices),
            onDismiss,
            closeLabel = text(R.string.about_done),
            listState = listState,
            initialFocus = restoreFocus,
            focusReady = entries != null,
            focusKey = focusTarget?.id,
            initialScrollIndex = focusTarget?.index,
        ) {
            when {
                entries == null -> items(LICENSE_SKELETON_LINES, contentType = { "skeleton" }) { index ->
                    SkeletonTextLine(if (index % 3 == 2) .6f else 1f, MaterialTheme.typography.bodySmall)
                }
                entries.isEmpty() -> item(contentType = "error") {
                    Text(text(R.string.about_license_error))
                }
                else -> items(entries, key = { it.id }, contentType = { "license" }) { entry ->
                    val detail = listOf(entry.version, entry.license)
                        .filter { it.isNotBlank() }
                        .joinToString(" · ")
                        .ifBlank { null }
                    OptionRow(
                        entry.name,
                        detail,
                        false,
                        { lastOpenedId = entry.id; selected = entry },
                        modifier = if (entry.id == focusTarget?.id) Modifier.focusRequester(restoreFocus) else Modifier,
                    )
                }
            }
        }
    } else {
        val blocks by produceState<List<String>?>(null, context, license) {
            value = withContext(Dispatchers.IO) {
                try {
                    val streams = if (license.raw == "license_inter") listOf("") else license.assets
                    streams.flatMap { path ->
                        val stream = if (path.isEmpty()) {
                            context.resources.openRawResource(app.plasmatv.design.R.raw.license_inter)
                        } else {
                            context.assets.open("licenses/$path")
                        }
                        stream.bufferedReader().useLines { lines ->
                            lines.chunked(18).map { it.joinToString("\n") }.toList()
                        }
                    }
                } catch (_: IOException) {
                    emptyList()
                }
            }
        }
        OptionSheet(
            license.name,
            { selected = null },
            scrollWithArrows = true,
            bodySpacing = PlasmaSpace.x1,
            footer = text(R.string.about_license_scroll),
        ) {
            val content = blocks
            when {
                // Lines of text still to come, not the word «Загрузка» (A59-P1 L9).
                content == null -> repeat(LICENSE_SKELETON_LINES) {
                    SkeletonTextLine(if (it % 3 == 2) .6f else 1f, MaterialTheme.typography.bodySmall)
                }
                content.isEmpty() -> Text(text(R.string.about_license_error))
                else -> content.forEach { Text(it, style = MaterialTheme.typography.bodySmall) }
            }
        }
    }
}

private const val LICENSE_SKELETON_LINES = 9
