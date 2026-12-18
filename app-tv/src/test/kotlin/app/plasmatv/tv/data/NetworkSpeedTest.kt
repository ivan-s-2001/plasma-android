package app.plasmatv.tv.data

import app.plasmatv.core.model.media.Artwork
import app.plasmatv.core.model.media.MediaDetails
import app.plasmatv.core.model.media.MediaId
import app.plasmatv.core.model.media.MediaSummary
import app.plasmatv.core.model.media.MediaType
import app.plasmatv.core.model.source.AttributeSource
import app.plasmatv.core.model.source.AutoPick
import app.plasmatv.core.model.source.AutoPickPreferences
import app.plasmatv.core.model.source.Detected
import app.plasmatv.core.model.source.DynamicRange
import app.plasmatv.core.model.source.InfoHash
import app.plasmatv.core.model.source.ProviderId
import app.plasmatv.core.model.source.SourceCandidate
import app.plasmatv.core.model.source.TorrentLocator
import app.plasmatv.core.model.source.TvCapabilities
import app.plasmatv.core.model.source.VideoCodec
import app.plasmatv.core.model.source.VideoResolution
import app.plasmatv.core.model.source.VoiceKind
import app.plasmatv.core.sync.Address
import app.plasmatv.core.sync.DEVICE_SPEED_SECTION
import app.plasmatv.core.sync.Event
import app.plasmatv.core.sync.SyncCore
import app.plasmatv.core.sync.SyncState
import app.plasmatv.core.sync.SyncStore
import app.plasmatv.core.sync.isDeviceSpeedKey
import app.plasmatv.core.sync.syncJson
import app.plasmatv.tv.playback.SessionSpeedMeasurement
import app.plasmatv.tv.ui.details.WatchPick
import app.plasmatv.tv.ui.details.WatchPickSearch
import java.time.Instant
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class NetworkSpeedTest {
    private class MemorySyncStore(device: String, group: String = "g1", gen: String = "gen0") : SyncStore {
        var state = SyncState(group, device, gen)
        override suspend fun <T> transaction(block: (SyncState) -> T): T {
            val copy = syncJson.decodeFromString(
                SyncState.serializer(),
                syncJson.encodeToString(SyncState.serializer(), state),
            )
            val result = block(copy)
            state = copy
            return result
        }
    }

    @Test fun ringBufferCapsAtNAndEvictsOldest() {
        var summary = NetworkSpeedSummary()
        for (i in 1..12) {
            summary = summary.append(i * 10.0, NetworkKind.WIFI)
        }
        assertEquals(NetworkSpeedSummary.DEFAULT_MAX_SAMPLES, summary.samples.size)
        assertEquals(listOf(30.0, 40.0, 50.0, 60.0, 70.0, 80.0, 90.0, 100.0, 110.0, 120.0), summary.samples.map { it.mbps })

        // Invalid values are ignored.
        val unchanged = summary
            .append(0.0, NetworkKind.WIFI)
            .append(-5.0, NetworkKind.WIFI)
            .append(Double.NaN, NetworkKind.WIFI)
            .append(Double.POSITIVE_INFINITY, NetworkKind.WIFI)
        assertEquals(summary, unchanged)
    }

    @Test fun medianFiltersByNetworkTypeAndRequiresAtLeastTwoSessions() {
        var summary = NetworkSpeedSummary()
            .append(90.0, NetworkKind.ETHERNET)
            .append(100.0, NetworkKind.ETHERNET)
            .append(110.0, NetworkKind.ETHERNET)
            .append(25.0, NetworkKind.WIFI)

        // Only 1 Wi-Fi sample -> null, even though Ethernet has 3.
        assertNull(summary.measuredMbps(NetworkKind.WIFI))
        assertEquals(100.0, summary.measuredMbps(NetworkKind.ETHERNET)!!, 0.001)

        // 2nd Wi-Fi sample -> even median (25 + 35) / 2 = 30.0.
        summary = summary.append(35.0, NetworkKind.WIFI)
        assertEquals(30.0, summary.measuredMbps(NetworkKind.WIFI)!!, 0.001)

        // 3rd Wi-Fi sample -> odd median of [25, 35, 80] = 35.0 (outlier trimmed).
        summary = summary.append(80.0, NetworkKind.WIFI)
        assertEquals(35.0, summary.measuredMbps(NetworkKind.WIFI)!!, 0.001)
    }

    @Test fun linkCapAppliesWifiAndEthernetFactorsAndColdStartFallback() {
        val empty = NetworkSpeedSummary()
        // Cold start + weak Wi-Fi (40 Mbps PHY -> 20 Mbps cap < 60 Mbps default) -> 20 Mbps.
        assertEquals(20.0, empty.effectiveSpeedMbps(NetworkLinkInfo(NetworkKind.WIFI, 40_000))!!, 0.001)
        // Cold start + fast Wi-Fi (300 Mbps PHY -> 150 Mbps cap > 60 Mbps default) -> 60 Mbps.
        assertEquals(AutoPick.DEFAULT_USER_SPEED_MBPS, empty.effectiveSpeedMbps(NetworkLinkInfo(NetworkKind.WIFI, 300_000))!!, 0.001)
        // Cold start + Ethernet 100 Mbps PHY -> 85 Mbps cap > 60 Mbps default -> 60 Mbps.
        assertEquals(AutoPick.DEFAULT_USER_SPEED_MBPS, empty.effectiveSpeedMbps(NetworkLinkInfo(NetworkKind.ETHERNET, 100_000))!!, 0.001)
        // Cold start + Ethernet 50 Mbps PHY -> 42.5 Mbps cap < 60 Mbps default -> 42.5 Mbps.
        assertEquals(42.5, empty.effectiveSpeedMbps(NetworkLinkInfo(NetworkKind.ETHERNET, 50_000))!!, 0.001)
        // Unknown network -> null.
        assertNull(empty.effectiveSpeedMbps(null))

        val measured = NetworkSpeedSummary()
            .append(90.0, NetworkKind.ETHERNET)
            .append(100.0, NetworkKind.ETHERNET)
            .append(45.0, NetworkKind.WIFI)
            .append(55.0, NetworkKind.WIFI)

        // Measured 95 Mbps on Ethernet capped by 100 Mbps PHY * 0.85 = 85 Mbps.
        assertEquals(85.0, measured.effectiveSpeedMbps(NetworkLinkInfo(NetworkKind.ETHERNET, 100_000))!!, 0.001)
        // Measured 95 Mbps on Gigabit Ethernet (850 Mbps cap) -> 95 Mbps.
        assertEquals(95.0, measured.effectiveSpeedMbps(NetworkLinkInfo(NetworkKind.ETHERNET, 1_000_000))!!, 0.001)
        // Measured 50 Mbps on Wi-Fi with 60 Mbps PHY (cap 30 Mbps) -> 30 Mbps.
        assertEquals(30.0, measured.effectiveSpeedMbps(NetworkLinkInfo(NetworkKind.WIFI, 60_000))!!, 0.001)
        // Measured 50 Mbps on Wi-Fi with unknown link bandwidth -> 50 Mbps.
        assertEquals(50.0, measured.effectiveSpeedMbps(NetworkLinkInfo(NetworkKind.WIFI, null))!!, 0.001)
    }

    @Test fun fingerprintIsStableHashedAndContainsNoPlaintextDeviceName() {
        val k1 = DeviceSpeedFingerprint.compute("Sony", "BRAVIA 4K UR3", "Гостиная ТВ")
        val k2 = DeviceSpeedFingerprint.compute("  sony ", "bravia 4k ur3", " гостиная тв ")
        val kOther = DeviceSpeedFingerprint.compute("Sony", "BRAVIA 4K UR3", "Спальня ТВ")

        assertEquals(k1, k2)
        assertNotEquals(k1, kOther)
        assertTrue(isDeviceSpeedKey(k1))
        assertFalse(k1.contains("sony", ignoreCase = true))
        assertFalse(k1.contains("bravia", ignoreCase = true))
        assertFalse(k1.contains("гостиная", ignoreCase = true))
    }

    @Test fun jsonRoundTripAndTolerantDecodingOfFutureOrCorruptEntries() {
        val original = NetworkSpeedSummary()
            .append(33.34, NetworkKind.WIFI)
            .append(88.86, NetworkKind.ETHERNET)
        val encoded = original.toJson()
        val raw = encoded.toString()
        assertFalse(raw.contains("deviceName"))
        assertFalse(raw.contains("ssid", ignoreCase = true))

        assertEquals(
            listOf(SpeedSample(33.3, NetworkKind.WIFI), SpeedSample(88.9, NetworkKind.ETHERNET)),
            NetworkSpeedSummary.fromJson(encoded).samples,
        )

        // Future field, unknown network type, and malformed entry are skipped without crashing.
        val futureJson = buildJsonObject {
            put("v", 2)
            put("extraFutureField", "ignored")
            putJsonArray("samples") {
                addJsonObject { put("mbps", 42.0); put("net", "wifi"); put("future", true) }
                addJsonObject { put("mbps", 50.0); put("net", "cellular") }
                addJsonObject { put("mbps", -10.0); put("net", "wifi") }
                addJsonObject { put("mbps", "bad"); put("net", "ethernet") }
                addJsonObject { put("mbps", 75.5); put("net", "ethernet") }
            }
        }
        assertEquals(
            listOf(SpeedSample(42.0, NetworkKind.WIFI), SpeedSample(75.5, NetworkKind.ETHERNET)),
            NetworkSpeedSummary.fromJson(futureJson).samples,
        )
        assertEquals(NetworkSpeedSummary(), NetworkSpeedSummary.fromJson(JsonPrimitive("corrupt")))
    }

    @Test fun storeIgnoresOtherTvSummariesAndRecoversOwnSummaryAfterReset() = runTest {
        val dispatcher = StandardTestDispatcher(testScheduler)
        val tv1Key = DeviceSpeedFingerprint.compute("Google", "Chromecast", "Living Room")
        val tv2Key = DeviceSpeedFingerprint.compute("Sony", "BRAVIA", "Bedroom")

        val storeBefore = MemorySyncStore("device-before-reset")
        val coreBefore = SyncCore(storeBefore, clock = { 1_000L })
        val recordsFlow1 = MutableStateFlow<List<Event>>(emptyList())

        // Write another TV's summary into the same sync group.
        coreBefore.change(
            Address(DEVICE_SPEED_SECTION, tv2Key),
            NetworkSpeedSummary().append(120.0, NetworkKind.ETHERNET).append(130.0, NetworkKind.ETHERNET).toJson(),
        )

        val speedStoreBefore = NetworkSpeedStore(
            readRecords = { coreBefore.nonProgressRecords() },
            observeRecords = { recordsFlow1 },
            writeRecord = { entity, value ->
                coreBefore.change(Address(DEVICE_SPEED_SECTION, entity), value)
                recordsFlow1.value = coreBefore.nonProgressRecords()
            },
            deviceKeyProvider = { tv1Key },
            scope = backgroundScope,
            linkInfo = { NetworkLinkInfo(NetworkKind.WIFI, 300_000) },
            ioDispatcher = dispatcher,
            logInfo = {},
            logWarn = { _, _ -> },
        )
        runCurrent()

        // TV1 must NOT use TV2's 125 Mbps Ethernet summary.
        assertEquals(AutoPick.DEFAULT_USER_SPEED_MBPS, speedStoreBefore.effectiveSpeedMbps()!!, 0.001)

        speedStoreBefore.recordSessionSuspend(SessionSpeedMeasurement(22.0, NetworkKind.WIFI, 8))
        speedStoreBefore.recordSessionSuspend(SessionSpeedMeasurement(26.0, NetworkKind.WIFI, 10))
        assertEquals(24.0, speedStoreBefore.effectiveSpeedMbps()!!, 0.001)

        // Simulate factory reset: new SyncCore with new deviceId restores cloud snapshot.
        val cloudSnapshot = coreBefore.snapshot()
        val storeAfter = MemorySyncStore("device-after-reset", group = "new-group", gen = "new-gen")
        val coreAfter = SyncCore(storeAfter, clock = { 2_000L })
        coreAfter.joinRemoteGroup(cloudSnapshot, coreAfter.snapshot())
        val recordsFlow2 = MutableStateFlow(coreAfter.nonProgressRecords())

        val speedStoreAfter = NetworkSpeedStore(
            readRecords = { coreAfter.nonProgressRecords() },
            observeRecords = { recordsFlow2 },
            writeRecord = { entity, value ->
                coreAfter.change(Address(DEVICE_SPEED_SECTION, entity), value)
                recordsFlow2.value = coreAfter.nonProgressRecords()
            },
            deviceKeyProvider = { tv1Key },
            scope = backgroundScope,
            linkInfo = { NetworkLinkInfo(NetworkKind.WIFI, 300_000) },
            ioDispatcher = dispatcher,
            logInfo = {},
            logWarn = { _, _ -> },
        )
        runCurrent()

        // Recovered TV1 picks up its own 24.0 Mbps Wi-Fi summary!
        assertEquals(24.0, speedStoreAfter.effectiveSpeedMbps()!!, 0.001)
    }

    @Test fun watchPickSearchPassesMeasuredSpeedToAutoPick() = runTest {
        val hashA = InfoHash.parse("1111111111111111111111111111111111111111")!!
        val hashB = InfoHash.parse("2222222222222222222222222222222222222222")!!
        // 173 min movie:
        // heavy = 36 GiB (~29.9 Mbps) -> playable at 60 Mbps (40 Mbps safe), NOT playable at 25 Mbps (16.7 Mbps safe)
        // light = 11.5 GiB (~9.5 Mbps) -> playable at 25 Mbps
        val heavy = SourceCandidate(
            providerId = ProviderId("test"),
            sourceId = "heavy",
            title = "Movie 2026 4K HDR10 HEVC Дубляж",
            trackers = listOf("rutracker"),
            locator = TorrentLocator.Magnet("magnet:?xt=urn:btih:${hashA.hex}", hashA),
            detailsUrl = null,
            sizeBytes = 36L * 1024 * 1024 * 1024,
            seeders = 200,
            peers = 20,
            observedAt = Instant.EPOCH,
            publishDate = null,
            resolution = Detected(VideoResolution.UHD_4K, AttributeSource.PROVIDER),
            dynamicRange = setOf(DynamicRange.HDR10),
            dynamicRangeSource = AttributeSource.PROVIDER,
            videoCodec = Detected(VideoCodec.HEVC, AttributeSource.PROVIDER),
            voices = listOf("Дубляж"),
            audioLanguages = listOf("rus"),
            seasons = emptySet(),
            kinds = emptySet(),
            releaseYear = 2026,
        )
        val light = heavy.copy(
            sourceId = "light",
            title = "Movie 2026 4K HDR10 HEVC Дубляж Light",
            locator = TorrentLocator.Magnet("magnet:?xt=urn:btih:${hashB.hex}", hashB),
            sizeBytes = 11_500_000_000L,
        )
        val details = MediaDetails(
            MediaSummary(
                MediaId.tmdb(MediaType.MOVIE, 1),
                "Movie",
                "Movie",
                2026,
                null,
                emptyList(),
                null,
                Artwork(null, null),
            ),
            null,
            173,
            null,
            null,
            emptyList(),
            emptyList(),
        )
        val prefs = AutoPickPreferences(qualities = setOf(VideoResolution.UHD_4K), voices = setOf(VoiceKind.DUB))
        val tv = TvCapabilities(setOf(DynamicRange.HDR10), setOf(VideoCodec.HEVC, VideoCodec.H264))

        // At 60 Mbps default, heavy is picked first.
        val fastPicker = WatchPickSearch(
            search = { _, _ -> listOf(light, heavy) },
            capabilities = { tv },
            measuredSpeed = { 60.0 },
        )
        fastPicker.run("ep", true, prefs, details, null)
        assertEquals("heavy", (fastPicker.state.value as WatchPick.Picked).ranked.first().sourceId)

        // At 25 Mbps measured speed, light is picked first.
        val slowPicker = WatchPickSearch(
            search = { _, _ -> listOf(light, heavy) },
            capabilities = { tv },
            measuredSpeed = { 25.0 },
        )
        slowPicker.run("ep", true, prefs, details, null)
        assertEquals("light", (slowPicker.state.value as WatchPick.Picked).ranked.first().sourceId)
    }
}
