package app.plasmatv.tv.data

/**
 * Идентичность endpoint'а TorrServer: адрес и учётные данные, с которых прочитан снимок настроек
 * и на которые он должен быть записан обратно (REV-PQ1 P0). Экран «Параметры TorrServer» привязывает
 * снимок к цели: смена любого поля сбрасывает снимок и перечитывает настройки, запись уходит только
 * на адрес, с которого модель читалась. [user] и [password] уже нормализованы (пустые → null,
 * повторный ввод пароля → user null) и являются секретами: в [toString] не печатаются.
 */
data class TorrServerTarget(
    val url: String,
    val user: String? = null,
    val password: String? = null,
) {
    override fun toString(): String = "TorrServerTarget(<redacted>)"
}
