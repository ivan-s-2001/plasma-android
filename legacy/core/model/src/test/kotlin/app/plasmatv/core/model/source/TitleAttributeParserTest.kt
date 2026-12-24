package app.plasmatv.core.model.source

import app.plasmatv.core.model.source.DynamicRange.*
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** Titles are taken verbatim from jac-red.ru responses unless stated otherwise. */
class TitleAttributeParserTest {
    private fun parse(t: String) = TitleAttributeParser.parse(t)

    @Test
    fun `only explicit upscale markers are recognized`() {
        val signed = listOf(
            "Светлячок / Firefly (2002-2003) BDRip [AV1/2160p] [4K, SDR, 10-bit] (сезон 1, серии 1-14 из 14) [handmade Upscale AI]",
            "Lostfilm, Tycoon, Ю. Сербин [handmade AI]",
            "Scrubs S09 (2009 - 2010) - 2160p HDR Ai Upscale 5.1 MultiSub MKV -Mesc",
            "Брат (1997) WEBRip | UpScale",
            "Lost (2004-2005) WEB-DLRip | AV1 SDR, 10-bit | Локализованная версия | hand made Upscale AI",
            "up-scale", "upscaled", "АПСКЕЙЛ", "hand made AI", "Topaz", "нейросетевой",
        )
        val ordinary = listOf("AI", "ИИ", "A.I. Artificial Intelligence", "Road House [BDRemux 1080p] [4k Restoration]",
            "Remastered", "Enhanced", "Hybrid", "Custom")
        signed.forEach { assertTrue(it, TitleAttributeParser.parse(it).upscale) }
        ordinary.forEach { assertFalse(it, TitleAttributeParser.parse(it).upscale) }
        assertEquals(VideoResolution.FULL_HD, TitleAttributeParser.parse(ordinary[3]).resolution)
    }

    @Test
    fun `explicit 1080p wins over UHD token`() {
        val a = parse("Интерстеллар / Interstellar (2014) UHD BDRip-HEVC 1080p от RIPS CLUB | HDR | D | IMAX")
        assertEquals(VideoResolution.FULL_HD, a.resolution)
        assertEquals(setOf(HDR), a.dynamicRange)
        assertEquals(VideoCodec.HEVC, a.codec)
    }

    @Test
    fun `4K token without explicit lines`() {
        assertEquals(VideoResolution.UHD_4K, parse("Интерстеллар / Interstellar (IMAX Edition) / 2014 / ДБ / 4K, HEVC, HDR / Hybrid").resolution)
    }

    @Test
    fun `resolution in brackets with codec`() {
        val a = parse("Интерстеллар / Interstellar (2014) BDRip [AV1/2160p] [4K, HDR10, 10-bit] [IMAX Edition]")
        assertEquals(VideoResolution.UHD_4K, a.resolution)
        assertEquals(setOf(HDR10), a.dynamicRange)
        assertEquals(VideoCodec.AV1, a.codec)
    }

    @Test
    fun `dolby vision spellings`() {
        assertTrue(DOLBY_VISION in parse("UHD BDRemux 2160p | 4K | HDR | IMAX Edition | Dolby Vision Profile 8 | D").dynamicRange)
        assertTrue(DOLBY_VISION in parse("Interstellar.2014.PROPER.IMAX.1080p.UHD.BluRay.x265.HDR.DV.DD+5.1").dynamicRange)
        assertTrue(DOLBY_VISION in parse("4K, HEVC, HDR, Dolby Vision P8, Hybrid").dynamicRange)
        assertTrue(DOLBY_VISION in parse("IMAX UHD BDRemux 2160p HDR DV Ukr/Eng").dynamicRange)
    }

    @Test
    fun `dv with hdr10 plus`() {
        assertEquals(
            setOf(DOLBY_VISION, HDR10_PLUS),
            parse("Interstellar.2014.2160p.PROPER.IMAX.REMUX.DV HDR10+.TrueHD.7.1.Atmos").dynamicRange,
        )
    }

    @Test
    fun `HDRip is not HDR and DVO is not Dolby Vision`() {
        val a = parse("Интерстеллар / Interstellar (2014) HDRip-AVC от DoMiNo | IMAX Edition | Лицензия")
        assertTrue(a.dynamicRange.isEmpty())
        assertEquals(VideoCodec.H264, a.codec)
        assertNull(a.resolution)
        assertTrue(parse("Во все тяжкие / BDRip 1080p] Dub + DVO (LostFilm, Кубик в Кубе) + AVO").dynamicRange.isEmpty())
        assertTrue(parse("Sample DVDRip").dynamicRange.isEmpty())
    }

    @Test
    fun `explicit sdr`() {
        val a = parse("Интерстеллар / Interstellar (2014) BDRip | SDR, 10-bit | IMAX")
        assertTrue(a.explicitSdr)
        assertTrue(a.dynamicRange.isEmpty())
    }

    @Test
    fun `scene style codec with space`() {
        val a = parse("Breaking Bad S03E09 Kafkaesque 2160p NF WEB-DL DDP5 1 H 265-XEBEC")
        assertEquals(VideoCodec.HEVC, a.codec)
        assertEquals(VideoResolution.UHD_4K, a.resolution)
        assertFalse(a.explicitSdr)
    }

    @Test
    fun `numbers inside other tokens are not resolutions`() {
        assertNull(parse("Sample 10800p 1080pp x1080p").resolution)
    }

    @Test
    fun `subtitle languages are whole words of the field`() {
        // REV-A59-P5 F5: fragments of a longer word are not languages.
        assertEquals(listOf("jpn", "eng"), TitleAttributeParser.subtitleLanguages("Movie Sub [Japanese, English]"))
        assertEquals(listOf("jpn", "eng"), TitleAttributeParser.subtitleLanguages("Movie Subs: Japanese, Eng"))
        assertEquals(listOf("rus", "deu"), TitleAttributeParser.subtitleLanguages("Movie Sub Russian, German"))
        assertEquals(emptyList<String>(), TitleAttributeParser.subtitleLanguages("Movie Subs: HD, Rip"))
    }

    @Test
    fun `subtitle abbreviations and ISO codes are kept`() {
        assertEquals(listOf("eng"), TitleAttributeParser.subtitleLanguages("Movie ESub"))
        assertEquals(listOf("rus", "eng"), TitleAttributeParser.subtitleLanguages("Movie [Sub: Rus, Eng]"))
        assertEquals(listOf("rus", "eng"), TitleAttributeParser.subtitleLanguages("movie subs: rus, eng"))
        assertEquals(listOf("ukr", "deu", "fra"), TitleAttributeParser.subtitleLanguages("Movie Sub [Ukr, Deu, Fra]"))
    }

    @Test
    fun `episode range parses common tracker formats`() {
        assertEquals(EpisodeRange(null, 1..10), TitleAttributeParser.episodeRange("Сериал (1-10 серии) 1080p"))
        assertEquals(EpisodeRange(2, 1..6), TitleAttributeParser.episodeRange("Show [02x01-06] WEB-DL 1080p"))
        assertEquals(EpisodeRange(1, 1..9), TitleAttributeParser.episodeRange("Severance S01E01-E09 1080p BDRip"))
        assertEquals(EpisodeRange(1, 1..9), TitleAttributeParser.episodeRange("Severance S01E01-09 1080p BDRip"))
        assertEquals(EpisodeRange(2, 1..1), TitleAttributeParser.episodeRange("Разделение [02x01 из 10] WEB-DL"))
        assertEquals(EpisodeRange(2, 1..5), TitleAttributeParser.episodeRange("Разделение [02х01-05 из 10] WEB-DL"))
        assertEquals(EpisodeRange(null, 1..9), TitleAttributeParser.episodeRange("Разделение (Сезон 1) [1-9 из 9] BDRip"))
        assertEquals(EpisodeRange(null, 1..6), TitleAttributeParser.episodeRange("Сериал / Серии: 1-6 из 10 / 1080p"))
        assertEquals(EpisodeRange(2, 5..5), TitleAttributeParser.episodeRange("Show.S02E05.1080p.WEB-DL"))
        assertEquals(EpisodeRange(2, 1..1), TitleAttributeParser.episodeRange("Show 02x01 1080p"))
        assertEquals(EpisodeRange(null, 3..3), TitleAttributeParser.episodeRange("Сериал / 3 серия / 1080p"))
        assertEquals(EpisodeRange(null, 1..8), TitleAttributeParser.episodeRange("Сериал / Эпизоды 1–8 / 1080p"))
        assertEquals(9, TitleAttributeParser.parse("Severance S01E01-E09 1080p").episodeRange?.count)
    }

    @Test
    fun `episode range ignores seasons, years, codecs, and aspect ratios`() {
        assertNull(TitleAttributeParser.episodeRange("Во все тяжкие (1-5 сезоны) 2008-2013 BDRip 1080p"))
        assertNull(TitleAttributeParser.episodeRange("Одиссея (2026) 4K, HEVC, HDR / 10-bit"))
        assertNull(TitleAttributeParser.episodeRange("Фильм (2024) 1920x1080 / 16x9 / 4x3 / x265"))
        assertNull(TitleAttributeParser.episodeRange("Show S01E01-S02E05 1080p"))
    }
}
