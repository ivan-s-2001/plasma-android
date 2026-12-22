package app.plasmatv.core.model.source

import java.time.Instant
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

class AutoPickTest {
    private val sdrTv = TvCapabilities(emptySet(), setOf(VideoCodec.H264, VideoCodec.HEVC))
    private val hdrTv = TvCapabilities(setOf(DynamicRange.HDR10, DynamicRange.DOLBY_VISION), setOf(VideoCodec.H264, VideoCodec.HEVC))
    private val prefs = AutoPickPreferences()

    private var counter = 0
    private fun release(
        title: String = "Фильм (2026) WEB-DL 1080p | Дубляж",
        resolution: VideoResolution? = VideoResolution.FULL_HD,
        ranges: Set<DynamicRange> = emptySet(),
        codec: VideoCodec? = null,
        voices: List<String> = emptyList(),
        languages: List<String> = emptyList(),
        seeders: Int? = 50,
        peers: Int? = 1,
        size: Long? = 10L shl 30,
        seasons: Set<Int> = emptySet(),
        kinds: Set<ReleaseKind> = emptySet(),
        videoBitrateBps: Long? = null,
    ): SourceCandidate {
        val hex = (++counter).toString(16).padStart(40, '0')
        return SourceCandidate(
            ProviderId("test"), hex, title, listOf("tracker"),
            TorrentLocator.Magnet("magnet:?xt=urn:btih:$hex", InfoHash.parse(hex)!!), null, size, seeders, peers,
            Instant.EPOCH, null, resolution?.let { Detected(it, AttributeSource.TITLE) }, ranges,
            if (ranges.isEmpty()) null else AttributeSource.TITLE, codec?.let { Detected(it, AttributeSource.TITLE) },
            voices, languages, seasons, kinds, null,
            videoBitrateBps = videoBitrateBps?.let { Detected(it, AttributeSource.PROVIDER) },
        )
    }

    private fun gib(value: Double): Long = (value * (1L shl 30)).toLong()

    private fun picked(result: AutoPickResult) = (result as AutoPickResult.Picked).ranked
    private fun failure(result: AutoPickResult) = (result as AutoPickResult.NotFound).failure

    @Test
    fun `manual choice keeps autoselection order and includes the other releases`() {
        val dubbed = release(title = "Фильм 1080p Дубляж", seeders = 15)
        val multi = release(title = "Фильм 1080p MVO", seeders = 40)
        val hd = release(resolution = VideoResolution.HD, seeders = 100)
        val tooFew = release(seeders = 2)
        val candidates = listOf(hd, multi, tooFew, dubbed)
        val matched = picked(AutoPick.choose(candidates, prefs, sdrTv))
        assertEquals(listOf(dubbed, multi), matched)
        assertEquals(matched + listOf(hd, tooFew), AutoPick.rankForSelection(candidates, prefs, sdrTv))
    }

    @Test
    fun `empty list is a failure with a reason`() {
        val result = AutoPick.choose(emptyList(), prefs, sdrTv) as AutoPickResult.NotFound
        assertEquals(AutoPickFailure.NO_RELEASES, result.failure)
        assertTrue(result.reason.isNotBlank())
    }

    @Test
    fun `tv support comes before quality - HDR and DV only with support`() {
        val dv = release("Фильм 1080p DV | Дубляж", ranges = setOf(DynamicRange.DOLBY_VISION))
        val hdr = release("Фильм 1080p HDR10 | Дубляж", ranges = setOf(DynamicRange.HDR10))
        val result = AutoPick.choose(listOf(dv, hdr), prefs, sdrTv) as AutoPickResult.NotFound
        assertEquals(AutoPickFailure.UNSUPPORTED, result.failure)
        assertTrue(result.reason, "Dolby Vision" in result.reason)
        assertEquals(setOf(dv, hdr), picked(AutoPick.choose(listOf(dv, hdr), prefs, hdrTv)).toSet())
    }

    @Test
    fun `hybrid DV with HDR10 base plays on an HDR10-only tv, pure DV does not`() {
        val hdr10Tv = TvCapabilities(setOf(DynamicRange.HDR10), sdrTv.codecs)
        val hybrid = release(ranges = setOf(DynamicRange.DOLBY_VISION, DynamicRange.HDR10))
        val pure = release(ranges = setOf(DynamicRange.DOLBY_VISION))
        assertEquals(listOf(hybrid), picked(AutoPick.choose(listOf(pure, hybrid), prefs, hdr10Tv)))
    }

    @Test
    fun `HDR switched off in settings is rejected even on a capable tv`() {
        val result = AutoPick.choose(listOf(release(ranges = setOf(DynamicRange.HDR10))), prefs.copy(allowHdr = false), hdrTv)
        assertEquals(AutoPickFailure.UNSUPPORTED, failure(result))
        assertTrue("выключены" in (result as AutoPickResult.NotFound).reason)
    }

    @Test
    fun `undecodable codec is rejected, unknown codec is not guessed away`() {
        val av1 = release(codec = VideoCodec.AV1)
        val unknown = release(codec = null)
        assertEquals(listOf(unknown), picked(AutoPick.choose(listOf(av1, unknown), prefs, sdrTv)))
        assertEquals(AutoPickFailure.UNSUPPORTED, failure(AutoPick.choose(listOf(av1), prefs, sdrTv)))
    }

    @Test
    fun `higher and unknown resolutions do not qualify, other qualities are named`() {
        val uhd = release(resolution = VideoResolution.UHD_4K)
        val unknown = release(resolution = null)
        val result = AutoPick.choose(listOf(uhd, unknown), prefs, sdrTv) as AutoPickResult.NotFound
        assertEquals(AutoPickFailure.NO_QUALITY, result.failure)
        assertEquals("Нет раздач в 1080p, есть 4K.", result.reason)
    }

    @Test
    fun `4K falls back when the only 4K is explicitly upscaled`() {
        val upscale = release("Firefly 2160p [handmade Upscale AI] | Дубляж", VideoResolution.UHD_4K)
        val fullHd = release()
        assertEquals(listOf(fullHd), picked(AutoPick.choose(
            listOf(upscale, fullHd), prefs.copy(qualities = setOf(VideoResolution.UHD_4K)), sdrTv,
        )))
    }

    @Test
    fun `any quality prefers the best supported resolution`() {
        val hd = release(resolution = VideoResolution.HD, size = 1)
        val uhd = release(resolution = VideoResolution.UHD_4K, size = 100)
        assertEquals(listOf(uhd, hd), picked(AutoPick.choose(listOf(hd, uhd), prefs.copy(qualities = emptySet()), sdrTv)))
    }

    @Test
    fun `eligible chosen resolutions share a tier and missing ones descend one rung at a time`() {
        val uhd = release("4K MVO", VideoResolution.UHD_4K)
        val fhd = release()
        val hd = release(resolution = VideoResolution.HD)
        val sd = release(resolution = VideoResolution.SD)
        val fourK = prefs.copy(qualities = setOf(VideoResolution.UHD_4K))
        val mixed = fourK.copy(qualities = setOf(VideoResolution.UHD_4K, VideoResolution.HD))

        assertEquals(listOf(fhd), picked(AutoPick.choose(listOf(fhd), fourK, sdrTv)))
        assertEquals(listOf(hd), picked(AutoPick.choose(listOf(sd, hd), fourK, sdrTv)))
        assertEquals(listOf(uhd, fhd), picked(AutoPick.choose(listOf(fhd, uhd),
            fourK.copy(qualities = setOf(VideoResolution.FULL_HD, VideoResolution.UHD_4K)), sdrTv)))
        assertEquals(listOf(hd), picked(AutoPick.choose(listOf(fhd, hd), mixed, sdrTv)))
        assertEquals(listOf(fhd), picked(AutoPick.choose(listOf(sd, fhd), mixed, sdrTv)))
        assertEquals(listOf(sd), picked(AutoPick.choose(listOf(sd), mixed, sdrTv)))
        val unknown = release(resolution = null)
        assertEquals(AutoPickFailure.NO_QUALITY, failure(AutoPick.choose(listOf(unknown), fourK, sdrTv)))
        assertEquals(listOf(uhd, fhd, unknown), picked(AutoPick.choose(listOf(unknown, fhd, uhd),
            prefs.copy(qualities = emptySet()), sdrTv)))
    }

    @Test
    fun `descent keeps every hard filter and reports the closest failed tier`() {
        val fourK = prefs.copy(qualities = setOf(VideoResolution.UHD_4K), voices = setOf(VoiceKind.DUB))
        val uhd = release("Film 2160p | Дубляж", VideoResolution.UHD_4K, seasons = setOf(1))
        val fhd = release(seasons = setOf(1))
        val wrongVoice = uhd.copy(title = "Film 2160p MVO")
        val few = uhd.copy(seeders = 1)
        val context = AutoPickContext(episode = 2)
        for (rejected in listOf(
            wrongVoice, few, uhd.copy(videoCodec = Detected(VideoCodec.AV1, AttributeSource.TITLE)),
            uhd.copy(seasons = setOf(2)), uhd.copy(title = "Film S01E01 2160p Дубляж"),
        )) {
            assertEquals(rejected.title, listOf(fhd), picked(
                AutoPick.choose(listOf(rejected, fhd), fourK, sdrTv, 1, context),
            ))
        }
        val lowerFew = fhd.copy(seeders = 1)
        val lowerWrongVoice = fhd.copy(title = "Film 1080p MVO")
        assertEquals(AutoPickFailure.NO_VOICE, failure(AutoPick.choose(listOf(wrongVoice, lowerFew), fourK, sdrTv)))
        assertEquals(AutoPickFailure.FEW_SEEDERS, failure(AutoPick.choose(listOf(few, lowerWrongVoice), fourK, sdrTv)))
        val onlyAbove = AutoPick.choose(listOf(uhd),
            fourK.copy(qualities = setOf(VideoResolution.HD, VideoResolution.FULL_HD)), sdrTv) as AutoPickResult.NotFound
        assertEquals("Нет раздач в 1080p или 720p, есть 4K.", onlyAbove.reason)
    }

    @Test
    fun `old rare 4K counts unique hashes for the episode before voice and seeder checks`() {
        val uhd = release("Светлячок (1 сезон: 1-14 серии из 14) / Firefly / 2002-2003 / ПМ / 4K, SDR, HEVC / WEB-DL (2160p) | LostFilm",
            VideoResolution.UHD_4K, seasons = setOf(1))
        val fhd = release(seasons = setOf(1))
        val few = release("Firefly BDRip 2160p Дубляж", VideoResolution.UHD_4K, seeders = 1, seasons = setOf(1))
        val wrongVoice = release("Firefly WEBRip 2160p", VideoResolution.UHD_4K, seasons = setOf(1))
        val signed = release("Firefly 2160p Topaz ПМ", VideoResolution.UHD_4K, seasons = setOf(1))
        val fourK = prefs.copy(qualities = setOf(VideoResolution.UHD_4K))
        fun best(vararg extra: SourceCandidate, year: Int? = 2014) = picked(AutoPick.choose(
            listOf(uhd, fhd) + extra, fourK, sdrTv, 1, AutoPickContext(episode = 2, releaseYear = year),
        )).first()

        assertEquals(fhd, best(few, signed, uhd.copy(providerId = ProviderId("another"))))
        assertEquals(fhd, best(few, wrongVoice.copy(seasons = setOf(2))))
        assertEquals(fhd, best(few, wrongVoice.copy(title = "Firefly S01E01 2160p")))
        assertEquals(uhd, best(few, wrongVoice))
        assertEquals(listOf(uhd, fhd), AutoPick.rankForSelection(listOf(uhd, fhd, few, wrongVoice), fourK,
            sdrTv, 1, AutoPickContext(episode = 2, releaseYear = 2014)) { it == few || it == wrongVoice })
        assertEquals(uhd, best(year = 2015))
        assertEquals(uhd, best(year = null))
        assertEquals(listOf(signed), picked(AutoPick.choose(listOf(signed), fourK, sdrTv)))
        assertEquals(listOf(fhd, signed), AutoPick.rankForSelection(listOf(signed, fhd), fourK, sdrTv))
    }

    @Test
    fun `Breaking Bad SDR web release stays preferred among many 4K copies of the same season`() {
        val web = release(
            "Во все тяжкие (2 сезон: 1-13 серии из 13) / Breaking Bad / 2009 / 4K, HEVC, SDR / WEB-DL (2160p)",
            VideoResolution.UHD_4K, voices = listOf("ПМ"), seasons = setOf(2),
        )
        val few = release("Breaking Bad S02 2160p WEB-DL ПМ", VideoResolution.UHD_4K, seeders = 1, seasons = setOf(2))
        val wrongVoice = release("Breaking Bad S02 2160p SDR", VideoResolution.UHD_4K, seasons = setOf(2))
        val fullHd = release("Breaking Bad S02 1080p ПМ", seasons = setOf(2))
        assertEquals(listOf(web), picked(AutoPick.choose(
            listOf(web, few, wrongVoice, fullHd), prefs.copy(qualities = setOf(VideoResolution.UHD_4K)), sdrTv,
            season = 2, context = AutoPickContext(episode = 3, releaseYear = 2009),
        )))
    }

    @Test
    fun `disc and HDR protect rare old 4K but not signed upscales`() {
        val fhd = release()
        val context = AutoPickContext(releaseYear = 2004)
        val fourK = prefs.copy(qualities = setOf(VideoResolution.UHD_4K))
        fun selected(title: String, vararg ranges: DynamicRange): SourceCandidate {
            val uhd = release(title, VideoResolution.UHD_4K, ranges = ranges.toSet())
            return picked(AutoPick.choose(listOf(uhd, fhd), fourK, hdrTv, context = context)).first()
        }

        listOf(
            "Друзья (1-10 сезоны: 1-234 серии из 234) / Friends / 1994-1996 / ПМ (Нота), СТ / 4K, HEVC, HDR, Dolby Vision P8 / Blu-Ray Remux (2160p) | Нота",
            "Олдбой / Oldboy (2003) BDRemux 4K 2160p H.265 HDR10 Dolby Vision Ukr/Eng/Kor | Sub Ukr/Eng [Remastered, ArrowVision] | Дубляж",
            "Film 2160p Blu-Ray | Дубляж", "Film UHD | Дубляж", "Film 2160p BDRemux | Дубляж",
            "Film 2160p HDR | Дубляж", "Film 2160p HDR10 | Дубляж", "Film 2160p HDR10+ | Дубляж",
            "Film 2160p Dolby Vision | Дубляж",
        ).forEach { title -> assertEquals(title, selected(title).title) }

        assertEquals("Film 2160p Дубляж", selected("Film 2160p Дубляж", DynamicRange.HDR10).title)
        assertEquals(fhd, selected("Ночной дозор (2004) BDRip 2160p от Custom Remastered | 4K | SDR | Дубляж"))
        assertEquals(fhd, selected("Film 2160p WEBRip Дубляж"))
        assertEquals(fhd, selected("Scrubs S09 (2009 - 2010) - 2160p HDR Ai Upscale 5.1 MultiSub MKV -Mesc | Дубляж", DynamicRange.HDR))
        val upscaledHd = fhd.copy(title = "Брат (1997) WEBRip | UpScale | Дубляж")
        val sd = release(resolution = VideoResolution.SD)
        assertEquals(listOf(sd), picked(AutoPick.choose(listOf(upscaledHd, sd), prefs, sdrTv)))
    }

    @Test
    fun `quality outranks voice - a dubbed 720p is not picked over a voiced 1080p`() {
        val dub720 = release("Фильм 720p Дубляж", resolution = VideoResolution.HD)
        val mvo1080 = release("Фильм 1080p MVO")
        assertEquals(listOf(mvo1080), picked(AutoPick.choose(listOf(dub720, mvo1080), prefs, sdrTv)))
    }

    @Test
    fun `voice priority follows kind order, a studio name alone is not a kind`() {
        val mvo = release("Фильм 1080p MVO", size = 1)
        val dub = release("Фильм 1080p Дубляж", size = 2)
        val amateur = release("Фильм 1080p | L1", size = 0)
        val studio = release("Фильм 1080p", voices = listOf("LostFilm"), size = 0)
        assertEquals(listOf(dub, mvo), picked(AutoPick.choose(listOf(mvo, dub, amateur, studio), prefs, sdrTv)))
        val all = prefs.copy(voices = VoiceKind.entries.toSet())
        assertEquals(listOf(dub, mvo, amateur), picked(AutoPick.choose(listOf(amateur, mvo, studio, dub), all, sdrTv)))
    }

    @Test
    fun `unknown voice gets no bonus and does not pass a voice preference`() {
        val unknown = release("Film.2026.1080p.WEB-DL", size = 1)
        val result = AutoPick.choose(listOf(unknown), prefs, sdrTv) as AutoPickResult.NotFound
        assertEquals(AutoPickFailure.NO_VOICE, result.failure)
        assertEquals("Нет раздач с дубляжом или многоголосым переводом.", result.reason)
        // «Любая озвучка» accepts it.
        assertEquals(listOf(unknown), picked(AutoPick.choose(listOf(unknown), prefs.copy(voices = emptySet()), sdrTv)))
    }

    @Test
    fun `voice from provider list counts, translation in another reported language does not`() {
        val providerDub = release("Film 1080p", voices = listOf("Дубляж"))
        val ukrainian = release("Film 1080p Дубляж", languages = listOf("ukr"))
        assertEquals(listOf(providerDub), picked(AutoPick.choose(listOf(providerDub, ukrainian), prefs, sdrTv)))
    }

    @Test
    fun `seeders threshold - unknown seeders do not pass`() {
        val few = release(seeders = 4)
        val unknown = release(seeders = null)
        val result = AutoPick.choose(listOf(few, unknown), prefs, sdrTv) as AutoPickResult.NotFound
        assertEquals(AutoPickFailure.FEW_SEEDERS, result.failure)
        assertEquals("Подходящие раздачи есть, но у них меньше 5 сидов (лучшая — 4).", result.reason)
        val enough = release(seeders = 5)
        assertEquals(listOf(enough), picked(AutoPick.choose(listOf(few, unknown, enough), prefs, sdrTv)))
    }

    @Test
    fun `tie is broken by higher playable bitrate within group, unknown size last`() {
        val higher = release(size = 16L shl 30)
        val lower = release(size = 8L shl 30)
        val unknown = release(size = null)
        assertEquals(listOf(higher, lower, unknown), picked(AutoPick.choose(listOf(lower, unknown, higher), prefs, sdrTv)))
    }

    @Test
    fun `series release without the season is skipped`() {
        val s1 = release(seasons = setOf(1))
        val unknownSeasons = release(seasons = emptySet())
        assertEquals(listOf(unknownSeasons), picked(AutoPick.choose(listOf(s1, unknownSeasons), prefs, sdrTv, season = 2)))
        val result = AutoPick.choose(listOf(s1), prefs, sdrTv, season = 2) as AutoPickResult.NotFound
        assertEquals(AutoPickFailure.NO_SEASON, result.failure)
        assertEquals("Нет раздач, где есть сезон 2.", result.reason)
    }

    @Test
    fun `voice kinds from words, abbreviations and tracker codes`() {
        assertEquals(setOf(VoiceKind.DUB), TitleAttributeParser.voices("Интерстеллар / 2014 / ДБ / 4K"))
        assertEquals(setOf(VoiceKind.MVO, VoiceKind.ORIGINAL), TitleAttributeParser.voices("1080p | MVO, Оригинал"))
        assertEquals(setOf(VoiceKind.AVO), TitleAttributeParser.voices("АП (Гоблин)"))
        assertEquals(setOf(VoiceKind.DUB), TitleAttributeParser.voices("UHD BDRip-HEVC 1080p | HDR | D | IMAX"))
        assertEquals(setOf(VoiceKind.DUB, VoiceKind.DVO, VoiceKind.VO, VoiceKind.AVO, VoiceKind.AMATEUR),
            TitleAttributeParser.voices("Фильм (2014) BDRip 1080p | D, P2, P1 | A | L2 | Sub"))
        assertEquals(setOf(VoiceKind.AMATEUR), TitleAttributeParser.voices("Любительский (многоголосый)"))
        assertEquals(setOf(VoiceKind.AMATEUR), TitleAttributeParser.voices("Любительская двухголосая"))
        assertEquals(setOf(VoiceKind.MVO), TitleAttributeParser.voices("Профессиональный (многоголосый закадровый)"))
        assertEquals(setOf(VoiceKind.VO), TitleAttributeParser.voices("Профессиональный (одноголосый)"))
        // Plain «одноголосый» says nothing about who voiced it; codes outside «|» are just letters.
        assertEquals(emptySet<VoiceKind>(), TitleAttributeParser.voices("Одноголосый закадровый"))
        assertEquals(emptySet<VoiceKind>(), TitleAttributeParser.voices("Plan A / D-Day (2014) 1080p"))
        assertEquals(emptySet<VoiceKind>(), TitleAttributeParser.voices("Пмж / Дубай / Капсула / по мотивам / пд"))
    }

    // --- Research §7 fixtures & owner 2026-12-16 balance rules ---

    private fun odysseyFixture(): List<SourceCandidate> = listOf(
        // #1 old / #6 new: 6.01 GiB AV1 SDR (5.0 Mbit/s, 4.16 video -> 4.78 total)
        release(
            title = "Одиссея (2026) BDRip [AV1/2160p] [4K, SDR] | Дубляж",
            resolution = VideoResolution.UHD_4K,
            ranges = emptySet(),
            codec = VideoCodec.AV1,
            seeders = 38,
            peers = 1,
            size = gib(6.01),
            videoBitrateBps = 4_160_000L,
        ),
        // #2 old / #4 new: 11.58 GiB HEVC HDR (9.6 Mbit/s, 7.75 video -> 8.91 total)
        release(
            title = "Одиссея (2026) IMAX BDRip 4K, HEVC, HDR | Дубляж",
            resolution = VideoResolution.UHD_4K,
            ranges = setOf(DynamicRange.HDR),
            codec = VideoCodec.HEVC,
            seeders = 32,
            peers = 1,
            size = gib(11.58),
            videoBitrateBps = 7_750_000L,
        ),
        // #3 old / #5 new: 15.23 GiB HEVC SDR (12.6 Mbit/s)
        release(
            title = "Одиссея (2026) HDRip 4K, HEVC, SDR | Дубляж",
            resolution = VideoResolution.UHD_4K,
            ranges = emptySet(),
            codec = VideoCodec.HEVC,
            seeders = 18,
            peers = 1,
            size = gib(15.23),
        ),
        // #4 old / #3 new: 24.01 GiB HEVC HDR10 (19.9 Mbit/s)
        release(
            title = "Одиссея (2026) UHD BDRip 4K | HDR10 | D | Jaskier",
            resolution = VideoResolution.UHD_4K,
            ranges = setOf(DynamicRange.HDR10),
            codec = VideoCodec.HEVC,
            seeders = 1583,
            peers = 4094,
            size = gib(24.01),
        ),
        // #5 old / #1 new (DV TV): 36.07 GiB HEVC DV+HDR10+ (29.9 Mbit/s)
        release(
            title = "Одиссея (2026) BDRip 4K DV + HDR10+ + HDR10 | Дубляж",
            resolution = VideoResolution.UHD_4K,
            ranges = setOf(DynamicRange.DOLBY_VISION, DynamicRange.HDR10_PLUS, DynamicRange.HDR10),
            codec = VideoCodec.HEVC,
            seeders = 225,
            peers = 19,
            size = gib(36.07),
        ),
        // #6 old / #2 new (DV TV), #1 new (HDR10 TV): 38.44 GiB HEVC HDR (31.9 Mbit/s)
        release(
            title = "Одиссея (2026) IMAX BDRip 4K, HEVC, HDR | Дубляж",
            resolution = VideoResolution.UHD_4K,
            ranges = setOf(DynamicRange.HDR),
            codec = VideoCodec.HEVC,
            seeders = 270,
            peers = 36,
            size = gib(38.44),
        ),
        // #7 old / #7 new: 86.36 GiB HEVC DV+HDR10+ Remux (71.6 Mbit/s)
        release(
            title = "Одиссея (2026) IMAX UHD BDRemux 4K DV + HDR10+ | Дубляж",
            resolution = VideoResolution.UHD_4K,
            ranges = setOf(DynamicRange.DOLBY_VISION, DynamicRange.HDR10_PLUS, DynamicRange.HDR10),
            codec = VideoCodec.HEVC,
            seeders = 648,
            peers = 219,
            size = gib(86.36),
        ),
    )

    @Test
    fun `fixture 7_1 odyssey on DV TV and HDR10 TV matches research`() {
        val c = odysseyFixture()
        val av1Sdr = c[0]
        val hdr11 = c[1]
        val sdr15 = c[2]
        val hdr24 = c[3]
        val dv36 = c[4]
        val hdr38 = c[5]
        val dvRemux86 = c[6]
        val p4k = prefs.copy(qualities = setOf(VideoResolution.UHD_4K))
        val dvTv = TvCapabilities(
            setOf(DynamicRange.DOLBY_VISION, DynamicRange.HDR10_PLUS, DynamicRange.HDR10),
            setOf(VideoCodec.H264, VideoCodec.HEVC, VideoCodec.AV1),
        )
        val hdr10Tv = TvCapabilities(
            setOf(DynamicRange.HDR10),
            setOf(VideoCodec.H264, VideoCodec.HEVC, VideoCodec.AV1),
        )
        val ctx = AutoPickContext(runtimeMinutes = 173)

        // Default 60 Mbit/s on DV TV: 36.07 GiB DV wins, 86.36 GiB DV Remux is last (#7).
        assertEquals(
            listOf(dv36, hdr38, hdr24, hdr11, sdr15, av1Sdr, dvRemux86),
            picked(AutoPick.choose(c, p4k, dvTv, context = ctx)),
        )

        // Default 60 Mbit/s on HDR10-only TV: DV bonus is not applied, 38.44 GiB HDR wins.
        assertEquals(
            listOf(hdr38, dv36, hdr24, hdr11, sdr15, av1Sdr, dvRemux86),
            picked(AutoPick.choose(c, p4k, hdr10Tv, context = ctx)),
        )

        // Slow network (25 Mbit/s): 36 GiB DV (29.9 > 25) is demoted, 11.58 GiB HDR (playable) wins.
        assertEquals(
            hdr11,
            picked(AutoPick.choose(c, p4k, dvTv, context = ctx.copy(measuredSpeedMbps = 25.0))).first(),
        )
    }

    @Test
    fun `fixture 7_2 severance season 1 matches research at 60 and 25 mbps`() {
        val hevc10 = release(
            title = "Разделение (Сезон 1) [1-9 из 9] / ДБ, СТ / HEVC / WEBRip (1080p)",
            codec = VideoCodec.HEVC, seeders = 7, peers = 0, size = gib(10.78), seasons = setOf(1),
        )
        val webdl35 = release(
            title = "Разделение (Сезон 1) [1-9 из 9] / ДБ (Невафильм) / WEB-DL (1080p)",
            codec = VideoCodec.H264, seeders = 286, peers = 61, size = gib(35.53), seasons = setOf(1),
        )
        val bdrip53 = release(
            title = "Разделение (Сезон 1) [1-9 из 9] / ДБ, 4×ПМ / BDRip (1080p)",
            codec = VideoCodec.H264, seeders = 84, peers = 114, size = gib(53.23), seasons = setOf(1),
            videoBitrateBps = 14_000_000L,
        )
        val remux99 = release(
            title = "Разделение (Сезон 1) [1-9 из 9] / ДБ, 4×ПМ / Blu-Ray Remux (1080p)",
            codec = VideoCodec.H264, seeders = 39, peers = 8, size = gib(99.62), seasons = setOf(1),
            videoBitrateBps = 28_000_000L,
        )
        val candidates = listOf(hevc10, webdl35, bdrip53, remux99)
        val ctx = AutoPickContext(runtimeMinutes = 49, seasonEpisodeCounts = mapOf(1 to 9), episode = 1)

        // Default 60 Mbit/s: 53.23 GiB BDRip (HIGH) > 35.53 GiB WEB-DL (HIGH) > 99.62 GiB Remux (NORMAL) > 10.78 GiB HEVC (UNDER_FLOOR).
        assertEquals(
            listOf(bdrip53, webdl35, remux99, hevc10),
            picked(AutoPick.choose(candidates, prefs, sdrTv, season = 1, context = ctx)),
        )

        // Slow network 25 Mbit/s (V_eff/1.5 = 16.67 Mbit/s):
        // webdl35 (11.5, playable, OPTIMAL) #1 > hevc10 (3.5, playable, UNDER_FLOOR) #2 >
        // bdrip53NoProbe (17.3, !playable, fits V_eff) #3 > remux99 (32.2 > 25, !fits) #4.
        val bdrip53NoProbe = bdrip53.copy(videoBitrateBps = null)
        assertEquals(
            listOf(webdl35, hevc10, bdrip53NoProbe, remux99),
            picked(AutoPick.choose(listOf(hevc10, webdl35, bdrip53NoProbe, remux99), prefs, sdrTv, season = 1, context = ctx.copy(measuredSpeedMbps = 25.0))),
        )
    }

    @Test
    fun `fixture 7_3 chinatown 1974 low seeders picks normal-swarm BDRip`() {
        val rip8 = release("Китайский квартал (1974) BDRip 1080p | MVO", codec = VideoCodec.H264, seeders = 7, peers = 1, size = gib(7.95))
        val rip14 = release("Китайский квартал (1974) BDRip 1080p | MVO", codec = VideoCodec.H264, seeders = 10, peers = 0, size = gib(14.21))
        val rip17Ru = release("Китайский квартал (1974) BDRip 1080p | MVO", codec = VideoCodec.H264, seeders = 24, peers = 4, size = gib(17.29))
        val rip17Kz = release("Китайский квартал (1974) BDRip 1080p | MVO", codec = VideoCodec.H264, seeders = 5, peers = 0, size = gib(17.29))
        val remux44 = release("Китайский квартал (1974) BDRemux 1080p | MVO", codec = VideoCodec.H264, seeders = 7, peers = 2, size = gib(44.25))
        val remux47 = release("Китайский квартал (1974) BDRemux 1080p | MVO", codec = VideoCodec.H264, seeders = 11, peers = 4, size = gib(47.42))
        val ctx = AutoPickContext(runtimeMinutes = 131)

        assertEquals(
            listOf(rip17Ru, rip8, rip14, rip17Kz, remux47, remux44),
            picked(AutoPick.choose(listOf(rip8, rip14, rip17Ru, rip17Kz, remux44, remux47), prefs, sdrTv, context = ctx)),
        )
    }

    @Test
    fun `owner rule 1 - DV between V_eff over K_margin and V_eff keeps priority over playable HDR10`() {
        val p4k = prefs.copy(qualities = setOf(VideoResolution.UHD_4K))
        // V_user = 60 Mbit/s, HIGH seeders => V_eff = 60, V_eff / 1.5 = 40.
        // DV has B_total = 43.48 * 1.15 = 50.0 Mbit/s (40 < 50 <= 60 => !playable, fitsWithoutMargin = true).
        // HDR10 has B_total = 26.09 * 1.15 = 30.0 Mbit/s (playable = true).
        val dvTight = release(
            "Фильм 4K DV | Дубляж", VideoResolution.UHD_4K, setOf(DynamicRange.DOLBY_VISION, DynamicRange.HDR10),
            VideoCodec.HEVC, seeders = 120, peers = 20, videoBitrateBps = 43_480_000L,
        )
        val hdr10Safe = release(
            "Фильм 4K HDR10 | Дубляж", VideoResolution.UHD_4K, setOf(DynamicRange.HDR10),
            VideoCodec.HEVC, seeders = 120, peers = 20, videoBitrateBps = 26_090_000L,
        )
        assertEquals(listOf(dvTight, hdr10Safe), picked(AutoPick.choose(listOf(hdr10Safe, dvTight), p4k, hdrTv)))
    }

    @Test fun `Cinema stability prioritizes a safe same quality release without silently reducing resolution`() {
        val p4k = prefs.copy(qualities = setOf(VideoResolution.UHD_4K))
        val heavy = release("4K DV | Дубляж", VideoResolution.UHD_4K, setOf(DynamicRange.DOLBY_VISION),
            VideoCodec.HEVC, seeders = 120, videoBitrateBps = 56_500_000L)
        val safe4k = release("4K HDR10 | Дубляж", VideoResolution.UHD_4K, setOf(DynamicRange.HDR10),
            VideoCodec.HEVC, seeders = 120, videoBitrateBps = 26_000_000L)
        val safeHd = release(codec = VideoCodec.H264, seeders = 120, videoBitrateBps = 10_000_000L)
        val ctx = AutoPickContext(measuredSpeedMbps = 54.0, preferStablePlayback = true)
        assertEquals(safe4k, picked(AutoPick.choose(listOf(heavy, safe4k, safeHd), p4k, hdrTv, context = ctx)).first())
        assertEquals(heavy, picked(AutoPick.choose(listOf(heavy, safeHd), p4k, hdrTv, context = ctx)).first())
        assertEquals(heavy, picked(AutoPick.choose(listOf(heavy), p4k, hdrTv, context = ctx)).first())
    }

    @Test
    fun `owner rule 1 - DV exceeding V_eff drops below playable HDR10 and SDR`() {
        val p4k = prefs.copy(qualities = setOf(VideoResolution.UHD_4K))
        // V_user = 60 Mbit/s, HIGH seeders => V_eff = 60.
        // DV has B_total = 56.52 * 1.15 = 65.0 Mbit/s (> 60 => demoted).
        val dvTooHeavy = release(
            "Фильм 4K DV Remux | Дубляж", VideoResolution.UHD_4K, setOf(DynamicRange.DOLBY_VISION, DynamicRange.HDR10),
            VideoCodec.HEVC, seeders = 200, peers = 50, videoBitrateBps = 56_520_000L,
        )
        val hdr10Safe = release(
            "Фильм 4K HDR10 | Дубляж", VideoResolution.UHD_4K, setOf(DynamicRange.HDR10),
            VideoCodec.HEVC, seeders = 100, peers = 10, videoBitrateBps = 26_090_000L,
        )
        val sdrSafe = release(
            "Фильм 4K SDR | Дубляж", VideoResolution.UHD_4K, emptySet(),
            VideoCodec.HEVC, seeders = 100, peers = 10, videoBitrateBps = 17_390_000L,
        )
        assertEquals(
            listOf(hdr10Safe, sdrSafe, dvTooHeavy),
            picked(AutoPick.choose(listOf(dvTooHeavy, sdrSafe, hdr10Safe), p4k, hdrTv)),
        )
    }

    @Test
    fun `owner rule 2 - remux is not demoted when measured speed allows it with margin`() {
        val p4k = prefs.copy(qualities = setOf(VideoResolution.UHD_4K))
        val dvTv = TvCapabilities(setOf(DynamicRange.DOLBY_VISION, DynamicRange.HDR10), setOf(VideoCodec.HEVC))
        val bdrip = release(
            "Одиссея 4K DV BDRip | Дубляж", VideoResolution.UHD_4K, setOf(DynamicRange.DOLBY_VISION, DynamicRange.HDR10),
            VideoCodec.HEVC, seeders = 225, peers = 19, size = gib(36.07),
        )
        val remux = release(
            "Одиссея 4K DV BDRemux | Дубляж", VideoResolution.UHD_4K, setOf(DynamicRange.DOLBY_VISION, DynamicRange.HDR10),
            VideoCodec.HEVC, seeders = 648, peers = 219, size = gib(86.36),
        )
        // At 150 Mbit/s: V_eff / 1.5 = 100 Mbit/s >= 71.6 Mbit/s => remux is playable, OVER_CEILING == OPTIMAL => remux wins.
        assertEquals(
            listOf(remux, bdrip),
            picked(AutoPick.choose(listOf(bdrip, remux), p4k, dvTv, context = AutoPickContext(runtimeMinutes = 173, measuredSpeedMbps = 150.0))),
        )
        // At 90 Mbit/s: V_eff / 1.5 = 60 < 71.6 <= 90 => remux is !playable, BDRip is playable => BDRip wins.
        assertEquals(
            listOf(bdrip, remux),
            picked(AutoPick.choose(listOf(remux, bdrip), p4k, dvTv, context = AutoPickContext(runtimeMinutes = 173, measuredSpeedMbps = 90.0))),
        )
    }

    @Test
    fun `owner rule 4 - incomplete series pack is excluded from autopick but kept below in selection list`() {
        val incomplete = release(
            title = "Разделение (Сезон 2) [02x01 из 10] WEB-DL 1080p | Дубляж",
            seeders = 500, size = gib(4.0), seasons = setOf(2),
        )
        val partial = release(
            title = "Разделение (Сезон 2) [1-4 из 10] WEB-DL 1080p | Дубляж",
            seeders = 300, size = gib(16.0), seasons = setOf(2),
        )
        val complete = release(
            title = "Разделение (Сезон 2) [1-10 из 10] WEB-DL 1080p | Дубляж",
            seeders = 50, size = gib(40.0), seasons = setOf(2),
        )
        val ctx = AutoPickContext(runtimeMinutes = 50, seasonEpisodeCounts = mapOf(2 to 10), episode = 5)

        assertEquals(listOf(complete), picked(AutoPick.choose(listOf(incomplete, partial, complete), prefs, sdrTv, season = 2, context = ctx)))
        assertEquals(
            listOf(complete, incomplete, partial),
            AutoPick.rankForSelection(listOf(incomplete, partial, complete), prefs, sdrTv, season = 2, context = ctx),
        )
        val notFound = AutoPick.choose(listOf(incomplete, partial), prefs, sdrTv, season = 2, context = ctx) as AutoPickResult.NotFound
        assertEquals(AutoPickFailure.NO_SEASON, notFound.failure)
        assertTrue("серия 5" in notFound.reason)
    }

    @Test
    fun `missing runtime falls back to default duration and null seeders with minSeeders 0 use low group`() {
        val tiny = release(size = gib(2.0), seeders = 100) // ~2.6 Mbit/s at 110 min => UNDER_FLOOR for 1080p H264 (< 5)
        val normal = release(size = gib(10.0), seeders = 40) // ~13 Mbit/s at 110 min => OPTIMAL
        assertEquals(listOf(normal, tiny), picked(AutoPick.choose(listOf(tiny, normal), prefs, sdrTv)))

        val noSeeders = release(seeders = null, size = gib(10.0))
        val healthy = release(seeders = 30, size = gib(10.0))
        val relaxed = prefs.copy(minSeeders = 0)
        assertEquals(listOf(healthy, noSeeders), picked(AutoPick.choose(listOf(noSeeders, healthy), relaxed, sdrTv)))
    }

    @Test
    fun `codec efficiency K_codec favors HEVC over slightly higher-bitrate H264 in same band`() {
        // Both 1080p OPTIMAL, HIGH seeders, playable:
        // HEVC 12 Mbit/s video -> B_total = 13.8, B_eff = 13.8 * 1.45 = 20.01
        // H264 14 Mbit/s video -> B_total = 16.1, B_eff = 16.1 * 1.00 = 16.10
        val hevc = release("Фильм 1080p HEVC | Дубляж", codec = VideoCodec.HEVC, seeders = 100, videoBitrateBps = 12_000_000L)
        val h264 = release("Фильм 1080p AVC | Дубляж", codec = VideoCodec.H264, seeders = 100, videoBitrateBps = 14_000_000L)
        assertEquals(listOf(hevc, h264), picked(AutoPick.choose(listOf(h264, hevc), prefs, sdrTv)))
    }

    @Test
    fun `congested weak swarm penalty lowers effective speed`() {
        // Both 1080p H264, B_total = 11.5 Mbit/s (10 Mbit/s video), 15 seeders (LOW):
        // Uncongested (15 seeders, 20 peers): S_eff = 15 + 5 = 20 => V_eff = 30 => V_eff/1.8 = 16.67 => playable = true
        // Congested (15 seeders, 100 peers > 4*15): S_eff = 10.5 => V_eff = 15.75 => V_eff/1.8 = 8.75 => playable = false
        val congested = release("Фильм 1080p AVC | Дубляж", codec = VideoCodec.H264, seeders = 15, peers = 100, videoBitrateBps = 10_000_000L)
        val healthy = release("Фильм 1080p AVC | Дубляж", codec = VideoCodec.H264, seeders = 15, peers = 20, videoBitrateBps = 10_000_000L)
        assertEquals(listOf(healthy, congested), picked(AutoPick.choose(listOf(congested, healthy), prefs, sdrTv)))
    }
}
