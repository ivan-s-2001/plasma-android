package app.plasmatv.tv.ui.details

/** The jobs of the crew the catalog names (the TMDB provider words them in Russian); other roles are character names. */
internal enum class CrewRole { DIRECTOR, WRITER, COMPOSER, CINEMATOGRAPHER }

internal fun crewRole(role: String?): CrewRole? = when (role) {
    "Режиссёр", "Director" -> CrewRole.DIRECTOR
    "Сценарий", "Writer", "Screenplay" -> CrewRole.WRITER
    "Композитор", "Original Music Composer" -> CrewRole.COMPOSER
    "Оператор", "Director of Photography" -> CrewRole.CINEMATOGRAPHER
    else -> null
}
