package app.plasmatv.tv.ui

import app.plasmatv.tv.R
import app.plasmatv.tv.ui.profile.UiText
import java.io.File
import java.util.Locale
import javax.xml.parsers.DocumentBuilderFactory
import org.w3c.dom.Element

/**
 * The resources of one language read from the XML files, for tests on the JVM (there is no Android `Resources` here):
 * `values/` and, for English, `values-en/` over it. Plural rules are those of Russian (one / few / many) and English (one / other).
 */
internal class TestStrings private constructor(private val english: Boolean) : UiText {
    private val locale = if (english) Locale.ENGLISH else Locale.forLanguageTag("ru")
    private val strings = mutableMapOf<String, String>()
    private val plurals = mutableMapOf<String, Map<String, String>>()

    init {
        for (folder in if (english) listOf("values", "values-en") else listOf("values")) {
            val dir = listOf("src/main/res/$folder", "app-tv/src/main/res/$folder").map(::File).first { it.isDirectory }
            val parser = DocumentBuilderFactory.newInstance().newDocumentBuilder()
            for (file in dir.listFiles { f -> f.extension == "xml" }.orEmpty()) {
                val root = parser.parse(file).documentElement
                for (i in 0 until root.childNodes.length) {
                    val node = root.childNodes.item(i) as? Element ?: continue
                    when (node.tagName) {
                        "string" -> strings[node.getAttribute("name")] = unescape(node.textContent)
                        "plurals" -> plurals[node.getAttribute("name")] = (0 until node.childNodes.length)
                            .mapNotNull { node.childNodes.item(it) as? Element }.associate { it.getAttribute("quantity") to unescape(it.textContent) }
                    }
                }
            }
        }
    }

    private fun unescape(text: String) = text.replace("\\'", "'").replace("\\\"", "\"").replace("\\n", "\n")

    private fun nameOf(type: Class<*>, id: Int) = type.fields.first { it.getInt(null) == id }.name

    override fun invoke(id: Int, vararg args: Any): String {
        val name = nameOf(R.string::class.java, id)
        val text = checkNotNull(strings[name]) { "нет строки $name" }
        return if (args.isEmpty()) text else String.format(locale, text, *args)
    }

    override fun plural(id: Int, quantity: Int, vararg args: Any): String {
        val name = nameOf(R.plurals::class.java, id)
        val forms = checkNotNull(plurals[name]) { "нет plurals $name" }
        val form = if (english) (if (quantity == 1) "one" else "other") else when {
            quantity % 100 in 11..14 -> "many"
            quantity % 10 == 1 -> "one"
            quantity % 10 in 2..4 -> "few"
            else -> "many"
        }
        return String.format(Locale.ROOT, forms[form] ?: forms.getValue("other"), *args)
    }

    companion object {
        val ru: TestStrings by lazy { TestStrings(false) }
        val en: TestStrings by lazy { TestStrings(true) }
    }
}
