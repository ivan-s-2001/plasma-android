package app.plasmatv.providers.catalog.tmdb

import app.plasmatv.core.model.media.MediaType
import org.junit.Assert.assertEquals
import org.junit.Test

/**
 * Etalon of the owner-approved draft `docs/research/subgenres-draft.md` (verified against the
 * document by review W7): every genre, row order, keyword id and both names. The data is curated,
 * so it must not drift silently — a change needs the owner's approval and this list together.
 */
class TmdbSubgenresDataTest {
    private fun row(id: Long, ru: String, en: String) = TmdbSubgenreRow(id, ru, en)

    private val movie: Map<Int, List<TmdbSubgenreRow>> = mapOf(
        28 to listOf(
            row(779, "Боевые искусства", "martial arts"), row(9715, "Супергерои", "superhero"),
            row(470, "Шпионские", "spy"), row(9748, "Месть", "revenge"),
        ),
        12 to listOf(
            row(10349, "Выживание", "survival"), row(6956, "Поиски сокровищ", "treasure hunt"),
            row(12988, "Пираты", "pirate"), row(9882, "Космос", "space"),
        ),
        16 to listOf(
            row(210024, "Аниме", "anime"), row(10121, "Кукольная и покадровая анимация", "stop motion"),
            row(161919, "Анимация для взрослых", "adult animation"),
        ),
        35 to listOf(
            row(8201, "Сатира", "satire"), row(9253, "Эксцентрические комедии", "slapstick comedy"),
            row(9716, "Стендап", "stand-up comedy"), row(9799, "Романтические комедии", "romcom"),
            row(10123, "Чёрные комедии", "dark comedy"),
        ),
        80 to listOf(
            row(10391, "Мафия", "mafia"), row(10714, "Серийные убийцы", "serial killer"),
            row(10051, "Ограбления", "heist"), row(6149, "Полицейские", "police"),
        ),
        99 to listOf(
            row(18330, "Природа", "nature"), row(5565, "Биографии", "biography"),
            row(283297, "О музыке", "music"), row(33722, "Реальные преступления", "true crime"),
            row(6078, "Политика", "politics"),
        ),
        18 to listOf(
            row(10683, "Взросление", "coming of age"), row(10235, "Семейные отношения", "family relationships"),
            row(33519, "Судебные", "courtroom"), row(208788, "Медицинские", "medical drama"),
        ),
        10751 to listOf(
            row(6054, "Дружба", "friendship"), row(207317, "Рождественские", "christmas"),
            row(3205, "Сказки", "fairy tale"),
        ),
        14 to listOf(
            row(2343, "Магия", "magic"), row(616, "Ведьмы", "witch"),
            row(12554, "Драконы", "dragon"), row(3205, "Сказки", "fairy tale"),
        ),
        36 to listOf(
            row(1956, "Вторая мировая война", "world war ii"), row(5049, "Древний Рим", "ancient rome"),
            row(41406, "Средневековье", "middle ages (476-1453)"), row(5565, "Биографии", "biography"),
        ),
        27 to listOf(
            row(3133, "Вампиры", "vampire"), row(12377, "Зомби", "zombie"),
            row(162846, "Призраки", "ghost"), row(12339, "Слэшеры", "slasher"),
        ),
        10402 to listOf(
            row(4344, "Мюзиклы", "musical"), row(11700, "Рок-музыка", "rock music"), row(1416, "Джаз", "jazz"),
        ),
        9648 to listOf(
            row(207046, "Загадки убийств", "murder mystery"), row(703, "Сыщики", "detective"),
            row(5340, "Расследования", "investigation"), row(6152, "Сверхъестественные тайны", "supernatural"),
        ),
        10749 to listOf(
            row(128, "Любовный треугольник", "love triangle"), row(157303, "Первая любовь", "first love"),
            row(9799, "Романтические комедии", "romcom"),
        ),
        878 to listOf(
            row(4379, "Путешествия во времени", "time travel"), row(9951, "Инопланетяне", "alien"),
            row(4565, "Антиутопии", "dystopia"), row(14544, "Роботы", "robot"),
        ),
        10770 to listOf(
            row(207317, "Рождественские", "christmas"), row(5565, "Биографии", "biography"),
            row(207046, "Загадки убийств", "murder mystery"), row(10235, "Семейные отношения", "family relationships"),
        ),
        53 to listOf(
            row(12565, "Психологические", "psychological thriller"), row(10410, "Заговоры", "conspiracy"),
            row(470, "Шпионские", "spy"), row(9748, "Месть", "revenge"),
        ),
        10752 to listOf(
            row(1956, "Вторая мировая война", "world war ii"), row(2504, "Первая мировая война", "world war i"),
            row(179585, "Гражданская война в США", "american civil war"), row(162365, "Военные", "military"),
        ),
        37 to listOf(
            row(155291, "Ковбои", "cowboy"), row(156212, "Спагетти-вестерны", "spaghetti western"),
            row(9503, "Вне закона", "outlaw"),
        ),
    )

    private val series: Map<Int, List<TmdbSubgenreRow>> = mapOf(
        10759 to listOf(
            row(779, "Боевые искусства", "martial arts"), row(9715, "Супергерои", "superhero"),
            row(470, "Шпионские", "spy"), row(10349, "Выживание", "survival"),
        ),
        16 to listOf(
            row(210024, "Аниме", "anime"), row(10121, "Кукольная и покадровая анимация", "stop motion"),
            row(161919, "Анимация для взрослых", "adult animation"),
        ),
        35 to listOf(
            row(8201, "Сатира", "satire"), row(9253, "Эксцентрические комедии", "slapstick comedy"),
            row(9716, "Стендап", "stand-up comedy"), row(9799, "Романтические комедии", "romcom"),
            row(10123, "Чёрные комедии", "dark comedy"),
        ),
        80 to listOf(
            row(10391, "Мафия", "mafia"), row(10714, "Серийные убийцы", "serial killer"),
            row(10051, "Ограбления", "heist"), row(6149, "Полицейские", "police"),
        ),
        99 to listOf(
            row(18330, "Природа", "nature"), row(5565, "Биографии", "biography"),
            row(33722, "Реальные преступления", "true crime"), row(6078, "Политика", "politics"),
        ),
        18 to listOf(
            row(10683, "Взросление", "coming of age"), row(10235, "Семейные отношения", "family relationships"),
            row(33519, "Судебные", "courtroom"), row(208788, "Медицинские", "medical drama"),
        ),
        10751 to listOf(
            row(6054, "Дружба", "friendship"), row(207317, "Рождественские", "christmas"),
            row(3205, "Сказки", "fairy tale"), row(10235, "Семейные отношения", "family relationships"),
        ),
        10762 to listOf(
            row(18257, "Познавательные", "educational"), row(10873, "Школьные", "school"),
            row(6054, "Дружба", "friendship"), row(2343, "Магия", "magic"),
        ),
        9648 to listOf(
            row(207046, "Загадки убийств", "murder mystery"), row(703, "Сыщики", "detective"),
            row(5340, "Расследования", "investigation"), row(6152, "Сверхъестественные тайны", "supernatural"),
        ),
        10764 to listOf(
            row(250845, "Соревнования", "reality competition"), row(1918, "Кулинарные", "cooking"),
            row(13043, "Знакомства", "dating"),
        ),
        10765 to listOf(
            row(4379, "Путешествия во времени", "time travel"), row(9951, "Инопланетяне", "alien"),
            row(2343, "Магия", "magic"), row(9715, "Супергерои", "superhero"),
        ),
        10766 to listOf(
            row(128, "Любовный треугольник", "love triangle"), row(293016, "Мелодраматические", "melodrama"),
            row(9840, "Романтические истории", "romance"),
        ),
        10767 to listOf(
            row(6562, "Знаменитости", "celebrity"), row(6078, "Политика", "politics"),
            row(8201, "Сатира", "satire"), row(1918, "Кулинарные", "cooking"),
        ),
        10768 to listOf(
            row(1956, "Вторая мировая война", "world war ii"), row(6078, "Политика", "politics"),
            row(162365, "Военные", "military"), row(2106, "Холодная война", "cold war"),
        ),
    )

    @Test
    fun `movie rows match the approved draft`() {
        assertEquals(73, TmdbSubgenres.rows(MediaType.MOVIE).size)
        for ((genre, expected) in movie) assertEquals("movie genre $genre", expected, TmdbSubgenres.rows(MediaType.MOVIE, genre))
    }

    @Test
    fun `series rows match the approved draft`() {
        assertEquals(54, TmdbSubgenres.rows(MediaType.SERIES).size)
        for ((genre, expected) in series) assertEquals("series genre $genre", expected, TmdbSubgenres.rows(MediaType.SERIES, genre))
    }
}
