package app.plasmatv.tv.remote

import android.app.Activity
import android.app.Instrumentation
import android.content.Intent
import android.os.Bundle
import app.plasmatv.core.model.profile.ProfileColor
import app.plasmatv.core.model.source.SearchServerId
import app.plasmatv.core.model.source.SearchServerType
import app.plasmatv.tv.PlasmaApp
import app.plasmatv.tv.data.SettingKeys
import app.plasmatv.tv.data.ownServer
import app.plasmatv.tv.data.prepend
import app.plasmatv.tv.data.profile.PinResult
import java.io.InputStream
import java.net.InetAddress
import java.net.ServerSocket
import java.net.Socket
import java.net.URLDecoder
import java.util.concurrent.ConcurrentHashMap
import kotlin.concurrent.thread
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*

/**
 * A56 end to end (docs/checks/a56-phone-now-settings). The real app, the A51 server and the A52/A53
 * bridge run on the emulator; only TMDB, Jackett and TorrServer are a loopback stand. The host drives
 * the phone web app over `adb forward` and reads what the TV itself sees from `files/a56-tv.json`.
 * The stand streams `files/a56-video.mp4`: a switch to the next episode needs a rendered video frame.
 * To run, copy this file into androidTest and register the instrumentation (see README). It prints
 * no credentials; the host writes the expected password to `files/a56-expected`.
 */
class RemotePhoneProbe : Instrumentation() {
    override fun onCreate(arguments: Bundle?) { super.onCreate(arguments); start() }
    override fun onStart() {
        val result = Bundle()
        var stage = "launch"
        try {
            val launch = targetContext.packageManager.getLeanbackLaunchIntentForPackage(targetContext.packageName)!!
            startActivitySync(launch.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TASK))
            val app = (targetContext.applicationContext as PlasmaApp).container
            val files = targetContext.filesDir
            listOf("a56-control.json", "a56-tv.json", "a56-expected", "a56-done").forEach { files.resolve(it).delete() }
            runBlocking(Dispatchers.IO) { withTimeout(20 * 60_000L) {
                stage = "profiles"
                app.profileSetup.await()
                app.finishOnboarding()
                // A clean install has no profile yet.
                val first = app.profiles.profiles.first().firstOrNull()?.id ?: app.profiles.create("Профиль 1", ProfileColor.lavender)
                check(app.activateProfile(first) == PinResult.Accepted)
                val pin = (1000..9999).random().toString()
                app.profiles.create("Аня", ProfileColor.mint, pin)
                PhoneStand(files.resolve("a56-video.mp4").readBytes()).use { stand ->
                    stage = "settings"
                    val server = ownServer(SearchServerId.own(), stand.url, SearchServerType.JACKETT, "Стенд")
                    app.settings.set(SettingKeys.PLAYER_PACKAGE, "")
                    app.settings.set(SettingKeys.TMDB_KEY, "stand")
                    app.settings.set(SettingKeys.TMDB_PROXY_URL, stand.url)
                    app.settings.set(SettingKeys.TORRSERVER_URL, stand.url)
                    app.settings.set(SettingKeys.TORRSERVER_USER, "a56-user")
                    app.settings.updateSearchServers({ it.prepend(listOf(server)) })
                    stage = "listen"
                    val controller = app.remoteServer
                    controller.setEnabled(true)
                    val listening = controller.state.first { it.status == RemoteServerStatus.Listening }
                    val port = java.net.URI(listening.addresses.first()).port
                    try {
                        stage = "serve"
                        var code: String? = null
                        while (!files.resolve("a56-done").exists()) {
                            val state = controller.state.value
                            // A code is always open, so that a repeated host run can pair again.
                            if (state.pairing == null) controller.openPairing()
                            val pairing = controller.state.value.pairing
                            if (pairing != null && pairing.code != code) {
                                code = pairing.code
                                write("a56-control.json", buildJsonObject { put("code", pairing.code); put("pin", pin); put("port", port) })
                            }
                            val settings = app.settings.current()
                            val entry = app.activePlayback.active.value
                            val playback = entry?.let { withContext(Dispatchers.Main.immediate) { it.controller.state.value } }
                            val expected = files.resolve("a56-expected").takeIf { it.exists() }?.readText()?.trim()
                            val history = app.history.observeAll().first()
                            write("a56-tv.json", buildJsonObject {
                                put("profile", app.profiles.profiles.first().firstOrNull { it.id == app.currentProfile.id.value }?.name)
                                if (entry != null && playback != null) putJsonObject("playback") {
                                    put("session", entry.sessionId); put("media", entry.media.key); put("playing", playback.playing)
                                    put("positionMs", playback.positionMs); put("episode", playback.episode?.let { "${it.season}x${it.episode}" })
                                }
                                put("passwordSet", settings.torrServerPassword.isNotEmpty())
                                put("passwordMatches", expected != null && settings.torrServerPassword == expected)
                                put("quality", settings.autoPick.quality?.name ?: "ANY")
                                put("devices", controller.state.value.devices.size)
                                putJsonArray("history") { history.first.map { it.entityKey }.distinct().forEach(::add) }
                                putJsonArray("favorites") { app.favorites.items.first().forEach { add(it.id.key) } }
                            })
                            delay(300)
                        }
                    } finally {
                        withContext(NonCancellable) {
                            withContext(Dispatchers.Main.immediate) { app.closePlayback?.invoke() }
                            controller.setEnabled(false)
                            controller.state.first { it.status == RemoteServerStatus.Disabled }
                        }
                    }
                }
            } }
            listOf("a56-control.json", "a56-tv.json", "a56-expected", "a56-done").forEach { files.resolve(it).delete() }
            result.putString("stream", "RemotePhoneProbe OK: served the phone until done, server disabled\n")
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("stream", "RemotePhoneProbe FAILED at $stage (${e.javaClass.simpleName}; details redacted)\n")
            finish(Activity.RESULT_CANCELED, result)
        }
    }

    private fun write(name: String, value: JsonObject) {
        val temporary = targetContext.filesDir.resolve("$name.tmp")
        temporary.writeText(value.toString())
        check(temporary.renameTo(targetContext.filesDir.resolve(name)))
    }
}

/** The parts of the TMDB proxy, a Jackett server and TorrServer MatriX that one film and one series need. */
private class PhoneStand(private val media: ByteArray) : AutoCloseable {
    private val socket = ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))
    val url = "http://127.0.0.1:${socket.localPort}"
    private val film = "a".repeat(40)
    private val series = "b".repeat(40)
    private val torrents: MutableSet<String> = ConcurrentHashMap.newKeySet()

    init {
        thread(isDaemon = true) {
            while (!socket.isClosed) {
                val client = try { socket.accept() } catch (_: Exception) { break }
                thread(isDaemon = true) { client.use { runCatching { serve(it) } } }
            }
        }
    }

    override fun close() = socket.close()

    private fun serve(client: Socket) {
        val input = client.getInputStream()
        val request = input.line().split(' ')
        val headers = generateSequence { input.line().takeIf(String::isNotEmpty) }
            .associate { it.substringBefore(':').trim().lowercase() to it.substringAfter(':').trim() }
        val body = ByteArray(headers["content-length"]?.toInt() ?: 0)
        var read = 0
        while (read < body.size) read += input.read(body, read, body.size - read).also { check(it > 0) }
        val path = request[1].substringBefore('?')
        val query = request[1].substringAfter('?', "")
        when {
            path == "/echo" -> client.reply(200, "text/plain", "MatriX.152".toByteArray())
            path == "/torrents" -> torrents(client, body.decodeToString())
            path.startsWith("/stream/") -> stream(client, headers["range"])
            path == "/3/movie/910001" -> client.json("""{"id":910001,"title":"Проба фильма","release_date":"2025-01-01","runtime":3,"backdrop_path":"/a56-film.jpg"}""")
            path == "/3/tv/910002" -> client.json("""{"id":910002,"name":"Проба сериала","first_air_date":"2024-01-01","backdrop_path":"/a56-series.jpg","seasons":[{"season_number":1,"name":"Сезон 1","episode_count":2}],"last_episode_to_air":{"episode_number":2,"season_number":1,"name":"Долгая проба","air_date":"2024-01-08"}}""")
            path == "/3/tv/910002/season/1" -> client.json("""{"episodes":[{"episode_number":1,"season_number":1,"name":"Первая проба","air_date":"2024-01-01"},{"episode_number":2,"season_number":1,"name":"Долгая проба","air_date":"2024-01-08"}]}""")
            path.endsWith("/api/v2.0/indexers/all/results") -> {
                val asked = URLDecoder.decode(query, "UTF-8").lowercase()
                val (title, hash, category) = if ("сериал" in asked) Triple("Проба сериала S01 1080p WEB-DL", series, 5000)
                    else Triple("Проба фильма (2025) 1080p WEB-DL", film, 2000)
                client.json("""{"Results":[{"Title":"$title","MagnetUri":"magnet:?xt=urn:btih:$hash","Size":${media.size},"Seeders":42,"Category":[$category]}]}""")
            }
            else -> client.reply(404, "application/json", "{}".toByteArray())
        }
    }

    private fun torrents(client: Socket, body: String) {
        fun field(name: String) = Regex("\"$name\"\\s*:\\s*\"([^\"]*)\"").find(body)?.groupValues?.get(1)
        fun torrent(hash: String): String {
            val files = if (hash == series) listOf("Proba.S01E01.mp4", "Proba.S01E02.mp4") else listOf("probe.mp4")
            val stats = files.mapIndexed { index, name -> """{"id":${index + 1},"path":"Probe/$name","length":${media.size}}""" }.joinToString(",")
            return """{"hash":"$hash","name":"Probe","stat":3,"file_stats":[$stats]}"""
        }
        when (field("action")) {
            "list" -> client.json(torrents.joinToString(",", "[", "]", transform = ::torrent))
            "add" -> { torrents += field("link").orEmpty().substringAfter("btih:").take(40).lowercase(); client.json("{}") }
            "get" -> field("hash")?.takeIf { it in torrents }?.let { client.json(torrent(it)) } ?: client.reply(404, "application/json", "{}".toByteArray())
            "drop" -> { torrents -= field("hash").orEmpty(); client.json("{}") }
            else -> client.reply(400, "application/json", "{}".toByteArray())
        }
    }

    private fun stream(client: Socket, range: String?) {
        val from = range?.substringAfter('=')?.substringBefore('-')?.toInt() ?: 0
        val to = range?.substringAfter('-')?.toIntOrNull()?.coerceAtMost(media.size - 1) ?: (media.size - 1)
        client.reply(if (range == null) 200 else 206, "video/mp4", media, from, to - from + 1,
            if (range == null) "" else "Content-Range: bytes $from-$to/${media.size}\r\n")
    }

    private fun Socket.json(text: String) = reply(200, "application/json", text.toByteArray())

    private fun Socket.reply(code: Int, type: String, body: ByteArray, offset: Int = 0, length: Int = body.size, extra: String = "") {
        val head = "HTTP/1.1 $code Stand\r\nContent-Type: $type\r\nContent-Length: $length\r\nAccept-Ranges: bytes\r\n" +
            "${extra}Connection: close\r\n\r\n"
        getOutputStream().apply { write(head.toByteArray()); write(body, offset, length); flush() }
    }

    private fun InputStream.line(): String {
        val line = StringBuilder()
        while (true) {
            val next = read()
            check(next >= 0)
            if (next == '\n'.code) return line.toString().trimEnd('\r')
            line.append(next.toChar())
        }
    }
}
