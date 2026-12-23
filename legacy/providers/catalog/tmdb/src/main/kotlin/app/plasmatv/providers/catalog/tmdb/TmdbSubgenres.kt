package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.MediaType

/**
 * One curated subgenre row of the provider's built-in set. [id] is the subgenre id exposed to the
 * app (opaque there, ADR 006) and doubles as the only TMDB keyword of the row; [keywordIds] is what
 * discover sends as `with_keywords`, `|`-joined if a row ever grows more than one keyword.
 */
internal data class TmdbSubgenreRow(
    val id: Long,
    val nameRu: String,
    val nameEn: String,
    val keywordIds: List<Long> = listOf(id),
)

/**
 * Built-in subgenre sets: TMDB genre → curated keyword rows. Data of the TMDB provider (ADR 006,
 * decision of 2026-11-29), from the owner-approved draft `docs/research/subgenres-draft.md` with
 * live counts verified 2026-11-30: 73 movie rows + 54 series rows = 127. Genres marked «нет» there
 * (series News 10763, series Western 37) and unknown genres have no rows.
 */
internal object TmdbSubgenres {

    /** Rows of [genreId] in display order; empty for a genre without subgenres. */
    fun rows(type: MediaType, genreId: Int): List<TmdbSubgenreRow> = table(type)[genreId].orEmpty()

    /** All rows of [type] across genres, display order of the draft. */
    fun rows(type: MediaType): List<TmdbSubgenreRow> = table(type).values.flatten()

    /**
     * Keyword ids behind subgenre [subgenreId] inside genre [genreId] of [type], or null when the
     * combination is unknown (discover answers `CatalogError.NotFound`). A null [genreId] accepts
     * the id in any genre of the type.
     */
    fun keywordsOf(type: MediaType, genreId: Int?, subgenreId: String): List<Long>? {
        val id = subgenreId.trim().toLongOrNull() ?: return null
        val rows = genreId?.let { rows(type, it) } ?: rows(type)
        return rows.firstOrNull { it.id == id }?.keywordIds
    }

    /** `with_keywords` value of a subgenre's keyword set, `|`-joined: TMDB reads it as OR. */
    fun withKeywordsParameter(keywordIds: List<Long>): String = keywordIds.joinToString("|")

    private fun table(type: MediaType) = if (type == MediaType.MOVIE) MOVIE else SERIES

    private val MOVIE: Map<Int, List<TmdbSubgenreRow>> = mapOf(
        28 to listOf( // боевик
            TmdbSubgenreRow(779, "Боевые искусства", "martial arts"),
            TmdbSubgenreRow(9715, "Супергерои", "superhero"),
            TmdbSubgenreRow(470, "Шпионские", "spy"),
            TmdbSubgenreRow(9748, "Месть", "revenge"),
        ),
        12 to listOf( // приключения
            TmdbSubgenreRow(10349, "Выживание", "survival"),
            TmdbSubgenreRow(6956, "Поиски сокровищ", "treasure hunt"),
            TmdbSubgenreRow(12988, "Пираты", "pirate"),
            TmdbSubgenreRow(9882, "Космос", "space"),
        ),
        16 to listOf( // мультфильм
            TmdbSubgenreRow(210024, "Аниме", "anime"),
            TmdbSubgenreRow(10121, "Кукольная и покадровая анимация", "stop motion"),
            TmdbSubgenreRow(161919, "Анимация для взрослых", "adult animation"),
        ),
        35 to listOf( // комедия
            TmdbSubgenreRow(8201, "Сатира", "satire"),
            TmdbSubgenreRow(9253, "Эксцентрические комедии", "slapstick comedy"),
            TmdbSubgenreRow(9716, "Стендап", "stand-up comedy"),
            TmdbSubgenreRow(9799, "Романтические комедии", "romcom"),
            TmdbSubgenreRow(10123, "Чёрные комедии", "dark comedy"),
        ),
        80 to listOf( // криминал
            TmdbSubgenreRow(10391, "Мафия", "mafia"),
            TmdbSubgenreRow(10714, "Серийные убийцы", "serial killer"),
            TmdbSubgenreRow(10051, "Ограбления", "heist"),
            TmdbSubgenreRow(6149, "Полицейские", "police"),
        ),
        99 to listOf( // документальный
            TmdbSubgenreRow(18330, "Природа", "nature"),
            TmdbSubgenreRow(5565, "Биографии", "biography"),
            TmdbSubgenreRow(283297, "О музыке", "music"),
            TmdbSubgenreRow(33722, "Реальные преступления", "true crime"),
            TmdbSubgenreRow(6078, "Политика", "politics"),
        ),
        18 to listOf( // драма
            TmdbSubgenreRow(10683, "Взросление", "coming of age"),
            TmdbSubgenreRow(10235, "Семейные отношения", "family relationships"),
            TmdbSubgenreRow(33519, "Судебные", "courtroom"),
            TmdbSubgenreRow(208788, "Медицинские", "medical drama"),
        ),
        10751 to listOf( // семейный
            TmdbSubgenreRow(6054, "Дружба", "friendship"),
            TmdbSubgenreRow(207317, "Рождественские", "christmas"),
            TmdbSubgenreRow(3205, "Сказки", "fairy tale"),
        ),
        14 to listOf( // фэнтези
            TmdbSubgenreRow(2343, "Магия", "magic"),
            TmdbSubgenreRow(616, "Ведьмы", "witch"),
            TmdbSubgenreRow(12554, "Драконы", "dragon"),
            TmdbSubgenreRow(3205, "Сказки", "fairy tale"),
        ),
        36 to listOf( // история
            TmdbSubgenreRow(1956, "Вторая мировая война", "world war ii"),
            TmdbSubgenreRow(5049, "Древний Рим", "ancient rome"),
            TmdbSubgenreRow(41406, "Средневековье", "middle ages (476-1453)"),
            TmdbSubgenreRow(5565, "Биографии", "biography"),
        ),
        27 to listOf( // ужасы
            TmdbSubgenreRow(3133, "Вампиры", "vampire"),
            TmdbSubgenreRow(12377, "Зомби", "zombie"),
            TmdbSubgenreRow(162846, "Призраки", "ghost"),
            TmdbSubgenreRow(12339, "Слэшеры", "slasher"),
        ),
        10402 to listOf( // музыка
            TmdbSubgenreRow(4344, "Мюзиклы", "musical"),
            TmdbSubgenreRow(11700, "Рок-музыка", "rock music"),
            TmdbSubgenreRow(1416, "Джаз", "jazz"),
        ),
        9648 to listOf( // детектив
            TmdbSubgenreRow(207046, "Загадки убийств", "murder mystery"),
            TmdbSubgenreRow(703, "Сыщики", "detective"),
            TmdbSubgenreRow(5340, "Расследования", "investigation"),
            TmdbSubgenreRow(6152, "Сверхъестественные тайны", "supernatural"),
        ),
        10749 to listOf( // мелодрама
            TmdbSubgenreRow(128, "Любовный треугольник", "love triangle"),
            TmdbSubgenreRow(157303, "Первая любовь", "first love"),
            TmdbSubgenreRow(9799, "Романтические комедии", "romcom"),
        ),
        878 to listOf( // фантастика
            TmdbSubgenreRow(4379, "Путешествия во времени", "time travel"),
            TmdbSubgenreRow(9951, "Инопланетяне", "alien"),
            TmdbSubgenreRow(4565, "Антиутопии", "dystopia"),
            TmdbSubgenreRow(14544, "Роботы", "robot"),
        ),
        10770 to listOf( // телевизионный фильм
            TmdbSubgenreRow(207317, "Рождественские", "christmas"),
            TmdbSubgenreRow(5565, "Биографии", "biography"),
            TmdbSubgenreRow(207046, "Загадки убийств", "murder mystery"),
            TmdbSubgenreRow(10235, "Семейные отношения", "family relationships"),
        ),
        53 to listOf( // триллер
            TmdbSubgenreRow(12565, "Психологические", "psychological thriller"),
            TmdbSubgenreRow(10410, "Заговоры", "conspiracy"),
            TmdbSubgenreRow(470, "Шпионские", "spy"),
            TmdbSubgenreRow(9748, "Месть", "revenge"),
        ),
        10752 to listOf( // военный
            TmdbSubgenreRow(1956, "Вторая мировая война", "world war ii"),
            TmdbSubgenreRow(2504, "Первая мировая война", "world war i"),
            TmdbSubgenreRow(179585, "Гражданская война в США", "american civil war"),
            TmdbSubgenreRow(162365, "Военные", "military"),
        ),
        37 to listOf( // вестерн
            TmdbSubgenreRow(155291, "Ковбои", "cowboy"),
            TmdbSubgenreRow(156212, "Спагетти-вестерны", "spaghetti western"),
            TmdbSubgenreRow(9503, "Вне закона", "outlaw"),
        ),
    )

    private val SERIES: Map<Int, List<TmdbSubgenreRow>> = mapOf(
        10759 to listOf( // боевик и приключения
            TmdbSubgenreRow(779, "Боевые искусства", "martial arts"),
            TmdbSubgenreRow(9715, "Супергерои", "superhero"),
            TmdbSubgenreRow(470, "Шпионские", "spy"),
            TmdbSubgenreRow(10349, "Выживание", "survival"),
        ),
        16 to listOf( // мультфильм
            TmdbSubgenreRow(210024, "Аниме", "anime"),
            TmdbSubgenreRow(10121, "Кукольная и покадровая анимация", "stop motion"),
            TmdbSubgenreRow(161919, "Анимация для взрослых", "adult animation"),
        ),
        35 to listOf( // комедия
            TmdbSubgenreRow(8201, "Сатира", "satire"),
            TmdbSubgenreRow(9253, "Эксцентрические комедии", "slapstick comedy"),
            TmdbSubgenreRow(9716, "Стендап", "stand-up comedy"),
            TmdbSubgenreRow(9799, "Романтические комедии", "romcom"),
            TmdbSubgenreRow(10123, "Чёрные комедии", "dark comedy"),
        ),
        80 to listOf( // криминал
            TmdbSubgenreRow(10391, "Мафия", "mafia"),
            TmdbSubgenreRow(10714, "Серийные убийцы", "serial killer"),
            TmdbSubgenreRow(10051, "Ограбления", "heist"),
            TmdbSubgenreRow(6149, "Полицейские", "police"),
        ),
        99 to listOf( // документальный
            TmdbSubgenreRow(18330, "Природа", "nature"),
            TmdbSubgenreRow(5565, "Биографии", "biography"),
            TmdbSubgenreRow(33722, "Реальные преступления", "true crime"),
            TmdbSubgenreRow(6078, "Политика", "politics"),
        ),
        18 to listOf( // драма
            TmdbSubgenreRow(10683, "Взросление", "coming of age"),
            TmdbSubgenreRow(10235, "Семейные отношения", "family relationships"),
            TmdbSubgenreRow(33519, "Судебные", "courtroom"),
            TmdbSubgenreRow(208788, "Медицинские", "medical drama"),
        ),
        10751 to listOf( // семейный
            TmdbSubgenreRow(6054, "Дружба", "friendship"),
            TmdbSubgenreRow(207317, "Рождественские", "christmas"),
            TmdbSubgenreRow(3205, "Сказки", "fairy tale"),
            TmdbSubgenreRow(10235, "Семейные отношения", "family relationships"),
        ),
        10762 to listOf( // детский
            TmdbSubgenreRow(18257, "Познавательные", "educational"),
            TmdbSubgenreRow(10873, "Школьные", "school"),
            TmdbSubgenreRow(6054, "Дружба", "friendship"),
            TmdbSubgenreRow(2343, "Магия", "magic"),
        ),
        9648 to listOf( // детектив
            TmdbSubgenreRow(207046, "Загадки убийств", "murder mystery"),
            TmdbSubgenreRow(703, "Сыщики", "detective"),
            TmdbSubgenreRow(5340, "Расследования", "investigation"),
            TmdbSubgenreRow(6152, "Сверхъестественные тайны", "supernatural"),
        ),
        // 10763 Новости: «нет» in the draft — no rows.
        10764 to listOf( // реалити-шоу
            TmdbSubgenreRow(250845, "Соревнования", "reality competition"),
            TmdbSubgenreRow(1918, "Кулинарные", "cooking"),
            TmdbSubgenreRow(13043, "Знакомства", "dating"),
        ),
        10765 to listOf( // НФ и фэнтези
            TmdbSubgenreRow(4379, "Путешествия во времени", "time travel"),
            TmdbSubgenreRow(9951, "Инопланетяне", "alien"),
            TmdbSubgenreRow(2343, "Магия", "magic"),
            TmdbSubgenreRow(9715, "Супергерои", "superhero"),
        ),
        10766 to listOf( // мыльная опера
            TmdbSubgenreRow(128, "Любовный треугольник", "love triangle"),
            TmdbSubgenreRow(293016, "Мелодраматические", "melodrama"),
            TmdbSubgenreRow(9840, "Романтические истории", "romance"),
        ),
        10767 to listOf( // ток-шоу
            TmdbSubgenreRow(6562, "Знаменитости", "celebrity"),
            TmdbSubgenreRow(6078, "Политика", "politics"),
            TmdbSubgenreRow(8201, "Сатира", "satire"),
            TmdbSubgenreRow(1918, "Кулинарные", "cooking"),
        ),
        10768 to listOf( // война и политика
            TmdbSubgenreRow(1956, "Вторая мировая война", "world war ii"),
            TmdbSubgenreRow(6078, "Политика", "politics"),
            TmdbSubgenreRow(162365, "Военные", "military"),
            TmdbSubgenreRow(2106, "Холодная война", "cold war"),
        ),
        // 37 вестерн: «нет» in the draft — no rows.
    )
}
