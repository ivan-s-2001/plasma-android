package app.plasmatv.tv.ui

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Test
import java.io.File

/**
 * A59-P6: вне `src/main` модуля `:ui:design` нет литералов размеров (`.dp`) и цветов (`Color(…)`).
 * Проверяются все исходные наборы продакшн-кода всех модулей (`main`, `debug`, `release`, …),
 * кроме тестовых (`test`, `androidTest`, `testFixtures`): там литералы — тестовые данные.
 * Исключений нет: значения рисования штриха — токены `PlasmaSize.Dash*`.
 * Динамический `.dp` (например `shift.value.dp`) не литерал дизайн-значения и не проверяется.
 * Сканируется весь текст файла, не строки: перенос после `Color(` или `.` не скрывает литерал.
 */
class DesignTokensCheckTest {
    @Test fun noSizeOrColorLiteralsOutsideUiDesign() {
        val root = repoRoot()
        val violations = mutableListOf<String>()
        for (file in productionSources(root)) {
            val rel = file.relativeTo(root).path
            violations += findLiterals(file.readText()).map { "$rel:${it.first}: ${it.second}" }
        }
        if (violations.isNotEmpty()) {
            fail("Вне :ui:design найдены литералы размеров или цветов (A59-P6):\n" + violations.joinToString("\n"))
        }
    }

    // Мутации ревью REV-A59-P6 и другие допустимые формы Kotlin: каждая обязана ловиться.
    @Test fun scannerCatchesEveryLiteralForm() {
        val mutants = listOf(
            "val a = 24.dp",
            "val a = 2.5.dp",
            "val a = .5.dp",
            "val a = 1_000.dp",
            "val a = 1e2.dp",
            "val a = 24f.dp",
            "val a = 0x18.dp",
            "val a = (24).dp",
            "val a = 24 .dp",
            "val a = 24\n    .dp",
            "val a = 24.dp // dashPathEffect",
            "Stroke(width = 99.dp.toPx(), pathEffect = PathEffect.dashPathEffect(f))",
            "val a = Dp(24f)",
            "val c = Color(0xFF123456)",
            "val c = Color (0xFF123456)",
            "val c = Color(\n    0xFF123456)",
            "val c = Color(0xFF_12_34_56)",
            "val c = Color(0xFF123456L)",
            "val c = Color(255, 0, 0)",
            "val c = Color(red = 1f, green = 0f, blue = 0f)",
            "val c = Color(0.1f, 0.2f, 0.3f)",
        )
        for (m in mutants) assertTrue("литерал не пойман: $m", findLiterals(m).isNotEmpty())
    }

    @Test fun scannerIgnoresDynamicAndTokenValues() {
        val clean = listOf(
            "val a = shift.value.dp",
            "val a = PlasmaSpace.x4",
            "val a = n.dp",
            "val a = (n + 1).dp",
            "val c = Color.Transparent",
            "val c = Color(PlasmaColors.Bg.value)",
            "val c = Color(argb)",
        )
        for (m in clean) assertEquals("ложное срабатывание: $m", emptyList<Pair<Int, String>>(), findLiterals(m))
    }

    private val sizeForms = listOf(
        Regex("""(?<![\w.])(?:0[xX][0-9a-fA-F_]+|(?:\d[\d_]*)?\.?\d[\d_]*(?:[eE][+-]?\d+)?[fFdDlL]?)\s*\.\s*dp\b"""),
        Regex("""\(\s*[\d_.xXa-fA-F]+[fFlL]?\s*\)\s*\.\s*dp\b"""),
        Regex("""\bDp\s*\(\s*[\d.]"""),
    )
    private val colorForms = Regex("""\bColor\s*\(\s*(?:0[xX]|\d|\.\d|red\s*=)""")

    private fun findLiterals(text: String): List<Pair<Int, String>> {
        val hits = sortedMapOf<Int, String>()
        val patterns = sizeForms + colorForms
        for (p in patterns) {
            for (m in p.findAll(text)) {
                val line = text.substring(0, m.range.first).count { it == '\n' } + 1
                hits.putIfAbsent(line, m.value.replace(Regex("""\s+"""), " ").trim())
            }
        }
        return hits.toList()
    }

    private fun repoRoot(): File {
        var dir = File(System.getProperty("user.dir")).absoluteFile
        while (dir.parentFile != null && !File(dir, "settings.gradle.kts").exists()) {
            dir = dir.parentFile
        }
        return dir
    }

    private val skipDirs = setOf("build", "node_modules", ".git", ".gradle", "third_party", "tools", "experiments")
    private val testSets = setOf("test", "androidTest", "testFixtures")

    private fun productionSources(root: File): List<File> {
        val designMain = File(root, "ui/design/src/main").canonicalFile
        val result = mutableListOf<File>()
        fun walk(dir: File) {
            for (child in dir.listFiles().orEmpty()) {
                if (!child.isDirectory) continue
                if (child.name in skipDirs) continue
                if (child.parentFile.name == "src") {
                    if (child.name in testSets || child.canonicalFile == designMain) continue
                    child.walkTopDown().filter { it.isFile && it.extension == "kt" }.forEach { result += it }
                } else {
                    walk(child)
                }
            }
        }
        walk(root)
        return result
    }
}
