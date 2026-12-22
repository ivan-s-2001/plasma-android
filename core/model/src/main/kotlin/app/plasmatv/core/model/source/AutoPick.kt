package app.plasmatv.core.model.source

import kotlin.math.floor

/**
 * What «Смотреть» may choose (18-design-system.md 8.10). Shared between the user's devices.
 *
 * Defaults: 1080p and Дубляж + ПМ in Russian (settings-autopick.html, owner 2026-11-24); 5 seeders
 * (chosen 2026-11-24 on the owner's request: below that a 1080p stream at 8–15 Mbit/s often loads
 * slower than it plays); HDR only when this TV supports it. Translation is chosen by kind, not by
 * studio (owner 2026-11-24).
 */
data class AutoPickPreferences(
    /** Off: «Смотреть» opens the release list. */
    val enabled: Boolean = true,
    /** Preferred resolutions; empty is «Любое» (the best supported first). */
    val qualities: Set<VideoResolution> = setOf(VideoResolution.FULL_HD),
    /** Accepted translation kinds; empty is «Любая озвучка». Priority follows [VoiceKind] order. */
    val voices: Set<VoiceKind> = setOf(VoiceKind.DUB, VoiceKind.MVO),
    /** ISO 639-1 language of a translation; checked only when the provider reports audio languages. */
    val voiceLanguage: String = "ru",
    val minSeeders: Int = 5,
    /** False: never pick HDR / Dolby Vision, even on a TV that supports it. */
    val allowHdr: Boolean = true,
)

/**
 * Optional metadata for bitrate/pack evaluation in [AutoPick] without breaking pure functions.
 * Absent values fall back to conservative defaults (`docs/research/autopick-balance-2026-12.md`).
 */
data class AutoPickContext(
    /** Movie runtime or typical episode runtime in minutes (from TMDB). */
    val runtimeMinutes: Int? = null,
    /** Episode counts per season (from TMDB `SeasonSummary`), used to estimate pack duration. */
    val seasonEpisodeCounts: Map<Int, Int> = emptyMap(),
    /** Measured effective network speed in Mbit/s; null falls back to [AutoPick.DEFAULT_USER_SPEED_MBPS]. */
    val measuredSpeedMbps: Double? = null,
    /** Requested episode number within `season` (1-based); incomplete packs without it are excluded. */
    val episode: Int? = null,
    /** Release year of the requested season, falling back to the title year. */
    val releaseYear: Int? = null,
    /** Cinema: prefer sources with a bandwidth margin over HDR/quality priorities within accepted preferences. */
    val preferStablePlayback: Boolean = false,
)

/** What this device can show and decode; probed on the device, never assumed. */
data class TvCapabilities(
    val dynamicRanges: Set<DynamicRange>,
    val codecs: Set<VideoCodec>,
)

/** Why nothing was picked, reported for the closest nonempty resolution tier. */
enum class AutoPickFailure { NO_RELEASES, NO_SEASON, UNSUPPORTED, NO_QUALITY, NO_VOICE, FEW_SEEDERS }

sealed interface AutoPickResult {
    /** [ranked] is never empty: the best first, then fallbacks for «попробовать следующую раздачу». */
    data class Picked(val ranked: List<SourceCandidate>) : AutoPickResult {
        init { require(ranked.isNotEmpty()) }
        val best: SourceCandidate get() = ranked.first()
    }

    /** [reason] is the Russian fallback; [availableResolutions] describes a quality mismatch. */
    data class NotFound(
        val failure: AutoPickFailure,
        val reason: String,
        val availableResolutions: List<VideoResolution> = emptyList(),
        val season: Int? = null,
        val episode: Int? = null,
        val hdrDisabled: Boolean = false,
        val unsupportedFormats: List<String> = emptyList(),
        val bestSeeders: Int? = null,
    ) : AutoPickResult
}

internal enum class SeederGroup(val rank: Int) { LOW(0), NORMAL(1), HIGH(2) }

internal enum class BitrateBand(val rank: Int) { UNDER_FLOOR(0), OVER_CEILING(1), OPTIMAL(2) }

/**
 * Pure release choice for «Смотреть» (18-design-system.md 8.10, owner decision 2026-12-16,
 * `docs/research/autopick-balance-2026-12.md`).
 *
 * Hard filter: season & episode coverage → TV support (HDR/DV only with support, known codec must
 * be decodable) → translation kind → seeders ≥ minimum, applied within each resolution tier.
 *
 * Ranking order (owner 2026-12-16): resolution → translation kind → HDR tier
 * (demoted only when `B_total > V_eff`, without `K_margin`) → playable (`B_total ≤ V_eff / K_margin`)
 * → bitrate band (`OVER_CEILING` equals `OPTIMAL` while `playable`) → seeder group → bitrate within
 * group (higher `B_eff` while `playable`, smaller `B_total / V_eff` otherwise) → seeders → peers.
 */
object AutoPick {
    // §4.3: cold-start default network speed when no measurements exist yet (60 Mbit/s allows up to
    // 40 Mbit/s average bitrate with 1.5x margin while protecting against 70-90 Mbit/s UHD remuxes).
    const val DEFAULT_USER_SPEED_MBPS = 60.0

    // §1.1, §6.2: audio tracks + container overhead multiplier over raw video stream bitrate.
    internal const val VIDEO_TO_TOTAL_BITRATE_FACTOR = 1.15

    // §6.2, §6.5: fallback durations when TMDB runtime and ffprobe bitrate are absent.
    internal const val DEFAULT_MOVIE_RUNTIME_MINUTES = 110
    internal const val DEFAULT_EPISODE_RUNTIME_MINUTES = 45

    // §1.2: codec visual efficiency factors K_codec (used only for visual quality comparison B_eff).
    internal const val CODEC_EFFICIENCY_H264 = 1.00
    internal const val CODEC_EFFICIENCY_HEVC = 1.45
    internal const val CODEC_EFFICIENCY_AV1 = 1.65

    // §1.2: total bitrate floor (under-compressed threshold) and ceiling (remux boundary) in Mbit/s.
    internal const val FLOOR_4K_HEVC_MBPS = 12.0
    internal const val CEILING_4K_HEVC_MBPS = 45.0
    internal const val FLOOR_4K_AV1_MBPS = 9.0
    internal const val CEILING_4K_AV1_MBPS = 38.0
    internal const val FLOOR_4K_H264_MBPS = 18.0
    internal const val CEILING_4K_H264_MBPS = 60.0

    internal const val FLOOR_1080P_H264_MBPS = 5.0
    internal const val CEILING_1080P_H264_MBPS = 24.0
    internal const val FLOOR_1080P_HEVC_MBPS = 3.5
    internal const val CEILING_1080P_HEVC_MBPS = 18.0
    internal const val FLOOR_1080P_AV1_MBPS = 2.8
    internal const val CEILING_1080P_AV1_MBPS = 15.0

    internal const val FLOOR_720P_H264_MBPS = 2.5
    internal const val CEILING_720P_H264_MBPS = 12.0
    internal const val FLOOR_720P_HEVC_AV1_MBPS = 1.8
    internal const val CEILING_720P_HEVC_AV1_MBPS = 9.0

    // Conservative SD fallback scaled below §1.2 720p bounds.
    internal const val FLOOR_SD_H264_MBPS = 1.5
    internal const val CEILING_SD_H264_MBPS = 8.0
    internal const val FLOOR_SD_HEVC_AV1_MBPS = 1.0
    internal const val CEILING_SD_HEVC_AV1_MBPS = 6.0

    // §2.3, §6.2: seeder group boundaries.
    internal const val SEEDER_GROUP_NORMAL_MIN = 20
    internal const val SEEDER_GROUP_HIGH_MIN = 80

    // §3, §6.2: leecher impact on effective seeders S_eff.
    internal const val CONGESTION_PEER_RATIO = 4
    internal const val CONGESTION_SEEDER_PENALTY = 0.7
    internal const val PEER_CONTRIBUTION_FACTOR = 0.25

    // §2.3, §6.2: conservative p25 swarm speed estimates V_swarm in Mbit/s.
    internal const val LOW_SWARM_MBPS_PER_SEEDER = 1.5
    internal const val NORMAL_SWARM_BASE_MBPS = 30.0
    internal const val NORMAL_SWARM_SLOPE_MBPS = 1.0
    internal const val NORMAL_SWARM_CAP_MBPS = 80.0

    // §2.2, §6.2: VBR + protocol overhead safety margins K_margin.
    internal const val MARGIN_STABLE_SWARM = 1.5
    internal const val MARGIN_LOW_SWARM = 1.8

    // §6.2, owner 2026-12-16: HDR tiers supported by the TV; DEMOTED when B_total > V_eff (or unknown).
    internal const val HDR_TIER_DEMOTED = -1
    internal const val HDR_TIER_SDR = 0
    internal const val HDR_TIER_HDR10 = 1
    internal const val HDR_TIER_HDR10_PLUS = 2
    internal const val HDR_TIER_DV = 3

    private const val EARLIEST_COMMON_4K_RELEASE_YEAR = 2015
    private const val MAX_RARE_4K_RELEASES = 2

    private val SERIES_KINDS = setOf(
        ReleaseKind.SERIES,
        ReleaseKind.ANIMATED_SERIES,
        ReleaseKind.DOCUMENTARY_SERIES,
        ReleaseKind.TV_SHOW,
    )

    internal data class Evaluated(
        val candidate: SourceCandidate,
        val voiceRank: Int,
        val totalBitrateMbps: Double?,
        val effectiveBitrateMbps: Double,
        val seederGroup: SeederGroup,
        val effectiveSpeedMbps: Double,
        val playable: Boolean,
        val effectiveHdrTier: Int,
        val effectiveBitrateBand: BitrateBand,
    ) {
        val bitrateToSpeedRatio: Double
            get() = totalBitrateMbps?.let { it / effectiveSpeedMbps } ?: Double.POSITIVE_INFINITY
    }

    /** [exclude] removes unavailable choices while retaining them in the rare 4K count. */
    fun choose(
        candidates: List<SourceCandidate>,
        prefs: AutoPickPreferences,
        tv: TvCapabilities,
        season: Int? = null,
        context: AutoPickContext = AutoPickContext(),
        exclude: (SourceCandidate) -> Boolean = { false },
    ): AutoPickResult {
        if (candidates.isEmpty()) return notFound(AutoPickFailure.NO_RELEASES, prefs, emptyList())
        // A release that reports its seasons and lacks this one cannot contain the episode.
        val inSeason = if (season == null) candidates else candidates.filter { matchesSeason(it, season) }
        if (inSeason.isEmpty()) return notFound(AutoPickFailure.NO_SEASON, prefs, emptyList(), season)
        // Owner 2026-12-16: incomplete series packs whose title range omits the wanted episode are excluded.
        val withEpisode = if (season == null || context.episode == null) inSeason
            else inSeason.filter { matchesEpisode(it, season, context.episode) }
        if (withEpisode.isEmpty()) {
            return AutoPickResult.NotFound(
                AutoPickFailure.NO_SEASON,
                "Нет раздач, где есть сезон $season, серия ${context.episode}.",
                season = season, episode = context.episode,
            )
        }
        val available = withEpisode.filterNot(exclude)
        if (available.isEmpty()) return notFound(AutoPickFailure.NO_RELEASES, prefs, emptyList())
        val supported = available.filter { supports(it, prefs, tv) }
        if (supported.isEmpty()) {
            // Everything was HDR the user switched off, though this TV could show some of it.
            val hdrOff = !prefs.allowHdr && available.any { supports(it, prefs.copy(allowHdr = true), tv) }
            return if (hdrOff) AutoPickResult.NotFound(AutoPickFailure.UNSUPPORTED,
                "Есть только раздачи с HDR или Dolby Vision, а они выключены в настройках.", hdrDisabled = true)
            else notFound(AutoPickFailure.UNSUPPORTED, prefs, available)
        }
        val signedUpscales = withEpisode.filterTo(hashSetOf()) { TitleAttributeParser.isUpscale(it.title) }
        val rare4k = context.releaseYear?.let { it < EARLIEST_COMMON_4K_RELEASE_YEAR } == true &&
            withEpisode.asSequence()
                .filter { it.resolution?.value == VideoResolution.UHD_4K && it !in signedUpscales }
                .distinctBy { it.infoHash ?: (it.providerId to it.sourceId) }
                .take(MAX_RARE_4K_RELEASES + 1)
                .count() <= MAX_RARE_4K_RELEASES
        val (upscaled, ordinary) = supported.partition {
            it in signedUpscales || (rare4k && it.resolution?.value == VideoResolution.UHD_4K &&
                it.dynamicRange.isEmpty() && !TitleAttributeParser.hasHdr(it.title) &&
                !TitleAttributeParser.hasUhdDisc(it.title))
        }

        var nearestFailure: AutoPickResult? = null
        val stableOrder = compareByDescending<Evaluated> { it.playable }.then(rankingOrder)
        for (tier in resolutionTiers(ordinary, prefs.qualities) + resolutionTiers(upscaled, prefs.qualities)) {
            if (tier.isEmpty()) continue
            val voiced = if (prefs.voices.isEmpty()) tier else tier.filter { voiceRank(it, prefs) != null }
            val seeded = if (prefs.minSeeders <= 0) voiced else voiced.filter { (it.seeders ?: -1) >= prefs.minSeeders }
            if (seeded.isNotEmpty()) {
                val evaluated = seeded.map { evaluate(it, prefs, tv, season, context) }
                // Keep the user's resolution tier: stability changes ordering within it, not the
                // selected quality. Lower tiers remain the existing fallback for absent releases.
                return AutoPickResult.Picked(evaluated
                    .sortedWith(if (context.preferStablePlayback) stableOrder else rankingOrder)
                    .map { it.candidate })
            }
            if (nearestFailure == null) {
                nearestFailure = if (voiced.isEmpty()) notFound(AutoPickFailure.NO_VOICE, prefs, tier)
                else notFound(AutoPickFailure.FEW_SEEDERS, prefs, voiced)
            }
        }
        return nearestFailure ?: notFound(AutoPickFailure.NO_QUALITY, prefs, supported)
    }

    private fun resolutionTiers(
        candidates: List<SourceCandidate>,
        qualities: Set<VideoResolution>,
    ): List<List<SourceCandidate>> {
        if (qualities.isEmpty()) return listOf(candidates)
        val highest = qualities.maxOf { it.lines }
        val lower = VideoResolution.entries.asReversed().filter { it.lines < highest && it !in qualities }
        return listOf(candidates.filter { it.resolution?.value in qualities }) +
            lower.map { resolution -> candidates.filter { it.resolution?.value == resolution } }
    }

    /**
     * Same prefix as «Смотреть», with the remaining releases available for manual choice.
     * [exclude] applies the user's list filters after counting the title's 4K releases.
     */
    fun rankForSelection(
        candidates: List<SourceCandidate>,
        prefs: AutoPickPreferences,
        tv: TvCapabilities?,
        season: Int? = null,
        context: AutoPickContext = AutoPickContext(),
        exclude: (SourceCandidate) -> Boolean = { false },
    ): List<SourceCandidate> {
        val preferred = if (tv == null) emptyList()
            else (choose(candidates, prefs, tv, season, context, exclude) as? AutoPickResult.Picked)?.ranked.orEmpty()
        val selected = preferred.toHashSet()
        return preferred + candidates.filterNot { it in selected || exclude(it) }.sortedByDescending { it.seeders ?: -1 }
    }

    internal fun evaluate(
        c: SourceCandidate,
        prefs: AutoPickPreferences,
        tv: TvCapabilities,
        season: Int?,
        context: AutoPickContext,
    ): Evaluated {
        val episodeRange = TitleAttributeParser.episodeRange(c.title)
        val totalBitrate = totalBitrateMbps(c, season, context, episodeRange)
        val codec = effectiveCodec(c)
        val kCodec = codecEfficiency(codec)
        val bEff = (totalBitrate ?: 0.0) * kCodec

        val seeders = c.seeders ?: 0
        val peers = (c.peers ?: 0).coerceAtLeast(0)
        val group = seederGroup(seeders)
        val sEff = effectiveSeeders(seeders, peers)
        val vUser = context.measuredSpeedMbps?.takeIf { it > 0.0 } ?: DEFAULT_USER_SPEED_MBPS
        // §2.3: at HIGH seeders (≥ 80) the swarm is saturated and V_eff is limited by V_user.
        val vEff = when (group) {
            SeederGroup.HIGH -> vUser
            SeederGroup.NORMAL -> minOf(
                minOf(NORMAL_SWARM_CAP_MBPS, NORMAL_SWARM_BASE_MBPS + (sEff - SEEDER_GROUP_NORMAL_MIN) * NORMAL_SWARM_SLOPE_MBPS),
                vUser,
            )
            SeederGroup.LOW -> minOf(sEff * LOW_SWARM_MBPS_PER_SEEDER, vUser)
        }
        val kMargin = if (group == SeederGroup.LOW) MARGIN_LOW_SWARM else MARGIN_STABLE_SWARM
        val playable = totalBitrate != null && totalBitrate <= vEff / kMargin
        val fitsWithoutMargin = totalBitrate != null && totalBitrate <= vEff

        val rawHdrTier = hdrTier(c, prefs, tv)
        // Owner 2026-12-16: HDR tier keeps priority between V_eff / K_margin and V_eff;
        // demoted only when B_total > V_eff (or bitrate is unknown).
        val effectiveHdrTier = if (fitsWithoutMargin) rawHdrTier else HDR_TIER_DEMOTED

        val rawBand = bitrateBand(totalBitrate, c.resolution?.value, codec)
        // Owner 2026-12-16: when V_eff allows a remux with margin (playable), OVER_CEILING is not
        // demoted relative to OPTIMAL; the ceiling penalty applies only when !playable.
        val effectiveBand = if (playable && rawBand == BitrateBand.OVER_CEILING) BitrateBand.OPTIMAL else rawBand

        return Evaluated(
            candidate = c,
            voiceRank = voiceRank(c, prefs) ?: Int.MAX_VALUE,
            totalBitrateMbps = totalBitrate,
            effectiveBitrateMbps = bEff,
            seederGroup = group,
            effectiveSpeedMbps = vEff,
            playable = playable,
            effectiveHdrTier = effectiveHdrTier,
            effectiveBitrateBand = effectiveBand,
        )
    }

    private val rankingOrder = Comparator<Evaluated> { a, b ->
        val resCmp = (b.candidate.resolution?.value?.lines ?: 0).compareTo(a.candidate.resolution?.value?.lines ?: 0)
        if (resCmp != 0) return@Comparator resCmp
        val voiceCmp = a.voiceRank.compareTo(b.voiceRank)
        if (voiceCmp != 0) return@Comparator voiceCmp

        val hdrCmp = b.effectiveHdrTier.compareTo(a.effectiveHdrTier)
        if (hdrCmp != 0) return@Comparator hdrCmp

        val playableCmp = b.playable.compareTo(a.playable)
        if (playableCmp != 0) return@Comparator playableCmp

        val bandCmp = b.effectiveBitrateBand.rank.compareTo(a.effectiveBitrateBand.rank)
        if (bandCmp != 0) return@Comparator bandCmp

        val groupCmp = b.seederGroup.rank.compareTo(a.seederGroup.rank)
        if (groupCmp != 0) return@Comparator groupCmp

        val bitrateCmp = if (a.playable) {
            b.effectiveBitrateMbps.compareTo(a.effectiveBitrateMbps)
        } else {
            a.bitrateToSpeedRatio.compareTo(b.bitrateToSpeedRatio)
        }
        if (bitrateCmp != 0) return@Comparator bitrateCmp

        val seedersCmp = (b.candidate.seeders ?: 0).compareTo(a.candidate.seeders ?: 0)
        if (seedersCmp != 0) return@Comparator seedersCmp

        (b.candidate.peers ?: 0).compareTo(a.candidate.peers ?: 0)
    }

    private fun matchesSeason(c: SourceCandidate, season: Int): Boolean {
        if (c.seasons.isNotEmpty()) return season in c.seasons
        val titleSeason = TitleAttributeParser.episodeRange(c.title)?.season
        return titleSeason == null || titleSeason == season
    }

    private fun matchesEpisode(c: SourceCandidate, season: Int, episode: Int): Boolean {
        val range = TitleAttributeParser.episodeRange(c.title) ?: return true
        return when {
            range.season != null -> range.season != season || episode in range.episodes
            // A seasonless episode range (e.g. "1-6 из 10") applies to single-season releases;
            // multi-season packs may list total episodes across seasons.
            c.seasons.size <= 1 -> episode in range.episodes
            else -> true
        }
    }

    private fun totalBitrateMbps(
        c: SourceCandidate,
        season: Int?,
        context: AutoPickContext,
        episodeRange: EpisodeRange?,
    ): Double? {
        c.videoBitrateBps?.value?.takeIf { it > 0 }?.let { bps ->
            return (bps / 1_000_000.0) * VIDEO_TO_TOTAL_BITRATE_FACTOR
        }
        val sizeBytes = c.sizeBytes?.takeIf { it > 0 } ?: return null
        val isSeries = season != null ||
            context.seasonEpisodeCounts.isNotEmpty() ||
            c.seasons.isNotEmpty() ||
            episodeRange != null ||
            c.kinds.any { it in SERIES_KINDS }
        val durationMinutes = if (!isSeries) {
            (context.runtimeMinutes?.takeIf { it > 0 } ?: DEFAULT_MOVIE_RUNTIME_MINUTES).toDouble()
        } else {
            val episodeRuntime = (context.runtimeMinutes?.takeIf { it > 0 } ?: DEFAULT_EPISODE_RUNTIME_MINUTES).toDouble()
            val episodeCount = episodeCountForPack(c, episodeRange, context.seasonEpisodeCounts)
            episodeCount * episodeRuntime
        }
        return (sizeBytes * 8.0) / (durationMinutes * 60.0 * 1_000_000.0)
    }

    private fun episodeCountForPack(
        c: SourceCandidate,
        episodeRange: EpisodeRange?,
        seasonEpisodeCounts: Map<Int, Int>,
    ): Int {
        if (episodeRange != null) return episodeRange.count
        if (c.seasons.isNotEmpty()) {
            val sum = c.seasons.sumOf { seasonEpisodeCounts[it]?.takeIf { count -> count > 0 } ?: 0 }
            if (sum > 0) return sum
        }
        return 1
    }

    private fun effectiveCodec(c: SourceCandidate): VideoCodec = c.videoCodec?.value
        ?: if (c.resolution?.value == VideoResolution.UHD_4K || c.dynamicRange.isNotEmpty()) VideoCodec.HEVC
        else VideoCodec.H264

    private fun codecEfficiency(codec: VideoCodec): Double = when (codec) {
        VideoCodec.H264 -> CODEC_EFFICIENCY_H264
        VideoCodec.HEVC -> CODEC_EFFICIENCY_HEVC
        VideoCodec.AV1 -> CODEC_EFFICIENCY_AV1
    }

    private fun bitrateBounds(resolution: VideoResolution?, codec: VideoCodec): Pair<Double, Double> = when (resolution) {
        VideoResolution.UHD_4K -> when (codec) {
            VideoCodec.HEVC -> FLOOR_4K_HEVC_MBPS to CEILING_4K_HEVC_MBPS
            VideoCodec.AV1 -> FLOOR_4K_AV1_MBPS to CEILING_4K_AV1_MBPS
            VideoCodec.H264 -> FLOOR_4K_H264_MBPS to CEILING_4K_H264_MBPS
        }
        VideoResolution.FULL_HD -> when (codec) {
            VideoCodec.H264 -> FLOOR_1080P_H264_MBPS to CEILING_1080P_H264_MBPS
            VideoCodec.HEVC -> FLOOR_1080P_HEVC_MBPS to CEILING_1080P_HEVC_MBPS
            VideoCodec.AV1 -> FLOOR_1080P_AV1_MBPS to CEILING_1080P_AV1_MBPS
        }
        VideoResolution.HD -> when (codec) {
            VideoCodec.H264 -> FLOOR_720P_H264_MBPS to CEILING_720P_H264_MBPS
            VideoCodec.HEVC, VideoCodec.AV1 -> FLOOR_720P_HEVC_AV1_MBPS to CEILING_720P_HEVC_AV1_MBPS
        }
        VideoResolution.SD, null -> when (codec) {
            VideoCodec.H264 -> FLOOR_SD_H264_MBPS to CEILING_SD_H264_MBPS
            VideoCodec.HEVC, VideoCodec.AV1 -> FLOOR_SD_HEVC_AV1_MBPS to CEILING_SD_HEVC_AV1_MBPS
        }
    }

    private fun bitrateBand(totalBitrateMbps: Double?, resolution: VideoResolution?, codec: VideoCodec): BitrateBand {
        if (totalBitrateMbps == null) return BitrateBand.UNDER_FLOOR
        val (floor, ceiling) = bitrateBounds(resolution, codec)
        return when {
            totalBitrateMbps < floor -> BitrateBand.UNDER_FLOOR
            totalBitrateMbps > ceiling -> BitrateBand.OVER_CEILING
            else -> BitrateBand.OPTIMAL
        }
    }

    private fun seederGroup(seeders: Int): SeederGroup = when {
        seeders >= SEEDER_GROUP_HIGH_MIN -> SeederGroup.HIGH
        seeders >= SEEDER_GROUP_NORMAL_MIN -> SeederGroup.NORMAL
        else -> SeederGroup.LOW
    }

    private fun effectiveSeeders(seeders: Int, peers: Int): Double {
        if (seeders <= 0) return 1.0
        return if (seeders < SEEDER_GROUP_NORMAL_MIN && peers > CONGESTION_PEER_RATIO * seeders) {
            seeders * CONGESTION_SEEDER_PENALTY
        } else {
            (seeders + minOf(seeders, floor(PEER_CONTRIBUTION_FACTOR * peers).toInt())).toDouble()
        }
    }

    internal fun hdrTier(c: SourceCandidate, prefs: AutoPickPreferences, tv: TvCapabilities): Int {
        if (!prefs.allowHdr || c.dynamicRange.isEmpty()) return HDR_TIER_SDR
        val ranges = c.dynamicRange
        val tvRanges = tv.dynamicRanges
        return when {
            DynamicRange.DOLBY_VISION in ranges && DynamicRange.DOLBY_VISION in tvRanges -> HDR_TIER_DV
            DynamicRange.HDR10_PLUS in ranges && DynamicRange.HDR10_PLUS in tvRanges -> HDR_TIER_HDR10_PLUS
            DynamicRange.HDR10 in tvRanges && (
                DynamicRange.HDR10 in ranges ||
                    DynamicRange.HDR in ranges ||
                    DynamicRange.HDR10_PLUS in ranges
                ) -> HDR_TIER_HDR10
            else -> HDR_TIER_SDR
        }
    }

    /** Translation kinds the provider or the title names; empty when none is stated. */
    fun voiceKinds(candidate: SourceCandidate): Set<VoiceKind> =
        (candidate.voices.flatMap(TitleAttributeParser::voices) + TitleAttributeParser.voices(candidate.title)).toSet()

    internal fun supports(c: SourceCandidate, prefs: AutoPickPreferences, tv: TvCapabilities): Boolean {
        val codec = c.videoCodec?.value
        if (codec != null && codec !in tv.codecs) return false
        val ranges = c.dynamicRange
        if (ranges.isEmpty()) return true
        if (!prefs.allowHdr) return false
        val hdr10 = DynamicRange.HDR10 in tv.dynamicRanges
        // Each declared layer is a way to play the file; one supported layer is enough (DV + HDR10 hybrids).
        return ranges.any { range ->
            when (range) {
                DynamicRange.DOLBY_VISION -> DynamicRange.DOLBY_VISION in tv.dynamicRanges
                // HDR10+ carries an HDR10 base layer; a generic «HDR» is treated as its most common form.
                DynamicRange.HDR10_PLUS -> DynamicRange.HDR10_PLUS in tv.dynamicRanges || hdr10
                DynamicRange.HDR10, DynamicRange.HDR -> hdr10
            }
        }
    }

    private fun voiceRank(c: SourceCandidate, prefs: AutoPickPreferences): Int? {
        val kinds = voiceKinds(c)
        val language = ISO_639_2[prefs.voiceLanguage.lowercase()] ?: prefs.voiceLanguage.lowercase()
        // A translation in another language does not count when the provider says which languages it has.
        val languageOk = c.audioLanguages.isEmpty() || language in c.audioLanguages
        return VoiceKind.entries.indexOfFirst { kind ->
            kind in prefs.voices && kind in kinds && (kind == VoiceKind.ORIGINAL || languageOk)
        }.takeIf { it >= 0 }
    }

    private fun notFound(failure: AutoPickFailure, prefs: AutoPickPreferences, rest: List<SourceCandidate>, season: Int? = null): AutoPickResult =
        AutoPickResult.NotFound(failure, reason(failure, prefs, rest, season),
            availableResolutions = if (failure == AutoPickFailure.NO_QUALITY) availableResolutions(rest) else emptyList(),
            season = season,
            unsupportedFormats = if (failure == AutoPickFailure.UNSUPPORTED) rest.flatMap(::formatLabels).distinct() else emptyList(),
            bestSeeders = if (failure == AutoPickFailure.FEW_SEEDERS) rest.maxOfOrNull { it.seeders ?: 0 } else null,
        )

    private fun availableResolutions(candidates: List<SourceCandidate>): List<VideoResolution> =
        candidates.mapNotNull { it.resolution?.value }.distinct().sortedByDescending { it.lines }

    /** One sentence: what is missing, and what there is instead when it helps to decide. */
    internal fun reason(failure: AutoPickFailure, prefs: AutoPickPreferences, rest: List<SourceCandidate>, season: Int?): String = when (failure) {
        AutoPickFailure.NO_RELEASES -> "Поиск не нашёл ни одной раздачи."
        AutoPickFailure.NO_SEASON -> if (season != null) "Нет раздач, где есть сезон $season." else "Нет раздач с нужным сезоном."
        AutoPickFailure.UNSUPPORTED -> {
            val formats = rest.flatMap { formatLabels(it) }.distinct()
            "Есть только раздачи в форматах, которые этот ТВ не воспроизводит" +
                (if (formats.isNotEmpty()) ": ${formats.joinToString(", ")}." else ".")
        }
        AutoPickFailure.NO_QUALITY -> {
            val other = availableResolutions(rest).map(::qualityLabel)
            "Нет раздач в ${joinRu(prefs.qualities.sortedByDescending { it.lines }.map(::qualityLabel), "или")}" +
                (if (other.isNotEmpty()) ", есть ${joinRu(other)}." else ".")
        }
        AutoPickFailure.NO_VOICE -> {
            val wanted = VoiceKind.entries.filter { it in prefs.voices }.map { voiceWord(it) }
            "Нет раздач с ${joinRu(wanted, "или")}" + "."
        }
        AutoPickFailure.FEW_SEEDERS -> {
            val best = rest.maxOf { it.seeders ?: 0 }
            "Подходящие раздачи есть, но у них меньше ${prefs.minSeeders} сидов" +
                (if (best > 0) " (лучшая — $best)." else ".")
        }
    }

    fun qualityLabel(resolution: VideoResolution): String = when (resolution) {
        VideoResolution.UHD_4K -> "4K"
        VideoResolution.FULL_HD -> "1080p"
        VideoResolution.HD -> "720p"
        VideoResolution.SD -> "SD"
    }

    private fun formatLabels(c: SourceCandidate): List<String> = buildList {
        val ranges = c.dynamicRange
        if (DynamicRange.DOLBY_VISION in ranges) add("Dolby Vision")
        else if (ranges.isNotEmpty()) add("HDR")
        c.videoCodec?.value?.let { if (it != VideoCodec.H264) add(it.name) }
    }

    private fun voiceWord(kind: VoiceKind) = when (kind) {
        VoiceKind.DUB -> "дубляжом"
        VoiceKind.MVO -> "многоголосым переводом"
        VoiceKind.DVO -> "двухголосым переводом"
        VoiceKind.VO -> "одноголосым переводом"
        VoiceKind.AVO -> "авторским переводом"
        VoiceKind.AMATEUR -> "любительским переводом"
        VoiceKind.ORIGINAL -> "оригинальной дорожкой"
    }

    private fun joinRu(items: List<String>, last: String = "и"): String =
        if (items.size <= 1) items.joinToString() else items.dropLast(1).joinToString(", ") + " $last " + items.last()

    private val ISO_639_2 = mapOf("ru" to "rus", "en" to "eng", "uk" to "ukr")
}
