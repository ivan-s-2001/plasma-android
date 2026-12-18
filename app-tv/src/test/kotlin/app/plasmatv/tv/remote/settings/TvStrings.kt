package app.plasmatv.tv.remote.settings

import app.plasmatv.remote.protocol.LocalizedText
import app.plasmatv.tv.R
import app.plasmatv.tv.data.SettingText
import java.io.File
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/** The app's own string files, read without Android: what ApplicationSettingsStore gets from resources. */
internal object TvStrings {
    private val names: Map<Int, String> by lazy { R.string::class.java.fields.associate { it.getInt(null) to it.name } }
    private val russian by lazy { read("values") }
    // As on a device: a string without a translation falls back to the default file.
    private val english by lazy { russian + read("values-en") }

    private fun read(folder: String): Map<String, String> {
        val files = listOf("src/main/res/$folder", "app-tv/src/main/res/$folder").map(::File).first { it.isDirectory }
            .listFiles { file -> file.extension == "xml" }.orEmpty()
        val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
        return files.flatMap { file ->
            val nodes = parser.parse(file).getElementsByTagName("string")
            (0 until nodes.length).map { nodes.item(it) as Element }.map { it.getAttribute("name") to it.textContent }
        }.toMap()
    }

    fun label(text: SettingText): LocalizedText = when (text) {
        is SettingText.Literal -> LocalizedText(text.text, text.text)
        is SettingText.Resource -> {
            val name = names.getValue(text.id)
            fun value(strings: Map<String, String>) = strings.getValue(name).replace("%1\$d", text.number.toString())
            LocalizedText(value(russian), value(english))
        }
    }
}
