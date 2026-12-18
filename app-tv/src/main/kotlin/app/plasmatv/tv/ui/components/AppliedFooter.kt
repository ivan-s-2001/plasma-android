package app.plasmatv.tv.ui.components

/** Footer of the filter sheets: [applied] («Применяется сразу», in the language of the screen), with the count once it is known (never a «считаем…» placeholder). */
internal fun appliedFooter(applied: String, count: String?): String = if (count == null) applied else "$applied · $count"
