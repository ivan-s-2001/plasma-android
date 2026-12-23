package app.plasmatv.tv.remote

import android.app.Activity
import android.app.Instrumentation
import android.os.Bundle
import app.plasmatv.remote.protocol.*
import app.plasmatv.remote.server.RemoteLimits
import app.plasmatv.tv.PlasmaApp
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.serialization.json.*
import okhttp3.*
import okhttp3.RequestBody.Companion.toRequestBody
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit

/** Runs the real Android controller, assets, DataStore and CIO. Never prints credentials or payloads. */
class RemoteServerProbe : Instrumentation() {
    private var mode: String? = null
    private var holdMs = 0L
    private var stage = "init"
    override fun onCreate(arguments: Bundle?) {
        mode = arguments?.getString("mode")
        holdMs = arguments?.getString("holdMs")?.toLongOrNull()?.coerceIn(0, 30_000) ?: 0
        super.onCreate(arguments); start()
    }
    override fun onStart() {
        val result = Bundle()
        try {
            stage = "launch"
            val launch = targetContext.packageManager.getLeanbackLaunchIntentForPackage(targetContext.packageName)!!
            startActivitySync(launch.addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK))
            stage = "application"
            runBlocking(Dispatchers.IO) { withTimeout(90_000) {
                when (mode) { "bridge", "profiles" -> bridge(); "storage" -> storageRecovery(); null -> verify(); else -> persistence() }
            } }
            result.putString("stream", if (mode == null) "RemoteServerProbe OK: disabled, assets, pair, unauthorized, origin, CSRF, WS sequence, revoke, disable\n"
                else if (mode == "bridge") "RemoteServerProbe OK: real A52 profiles.list and A53 settings.schema over HTTP\n"
                else if (mode == "profiles") "RemoteServerProbe OK: profile create/update/delete/clearPin, confirmation and stale revision over HTTP\n"
                else if (mode == "storage") "RemoteServerProbe OK: StorageError notification, port closed, storage repaired, retry recovered\n"
                else "RemoteServerProbe OK: session persistence\n")
            finish(Activity.RESULT_OK, result)
        } catch (e: Throwable) {
            result.putString("stream", "RemoteServerProbe FAILED at $stage (${e.javaClass.simpleName}; details redacted)\n")
            finish(Activity.RESULT_CANCELED, result)
        }
    }
    /** The host corrupts this probe's SessionStore while the process is stopped. */
    private suspend fun storageRecovery() {
        val container = (targetContext.applicationContext as PlasmaApp).container
        val controller = container.remoteServer
        try {
            container.profileSetup.await()
            container.finishOnboarding()
            container.profiles.profiles.first().firstOrNull()?.let { container.activateProfile(it.id) }
            stage = "storage-error"
            val error = controller.state.first { it.status == RemoteServerStatus.StorageError }
            check(error.addresses.isEmpty())
            try {
                java.net.Socket("127.0.0.1", 8095).use { error("Listener remains open") }
            } catch (_: java.io.IOException) {}
            delay(1000)
            val screenshot = checkNotNull(uiAutomation.takeScreenshot())
            try {
                targetContext.filesDir.resolve("a51-storage-error.png").outputStream().use {
                    screenshot.compress(android.graphics.Bitmap.CompressFormat.PNG, 100, it)
                }
            } finally { screenshot.recycle() }
            stage = "storage-repair"
            check(targetContext.noBackupFilesDir.resolve("remote-sessions.preferences_pb").delete())
            controller.retry()
            controller.state.first { it.status == RemoteServerStatus.Listening }
        } finally {
            controller.setEnabled(false)
            controller.state.first { it.status == RemoteServerStatus.Disabled }
            targetContext.noBackupFilesDir.resolve("a51-probe-session.enc").delete()
        }
    }
    private suspend fun bridge() {
        val container = (targetContext.applicationContext as PlasmaApp).container
        container.profileSetup.await()
        val controller = container.remoteServer
        val http = OkHttpClient()
        try {
            stage = "bridge-listen"
            controller.setEnabled(true)
            val listening = controller.state.first { it.status == RemoteServerStatus.Listening }
            val base = "http://127.0.0.1:${java.net.URI(listening.addresses.first()).port}"
            controller.openPairing()
            val code = controller.state.first { it.pairing != null }.pairing!!.code
            val paired = Request.Builder().url("$base/api/pair").post(buildJsonObject { put("code", code) }.toString().toRequestBody()).build()
            val cookie = http.newCall(paired).execute().use { check(it.code == 200); it.header("Set-Cookie")!!.substringBefore(';') }
            val csrf = http.newCall(Request.Builder().url("$base/api/state").header("Cookie", cookie).build()).execute()
                .use { check(it.code == 200); it.header("X-CSRF-Token")!! }
            for (type in listOf("profiles.list", "settings.schema")) {
                stage = "bridge-$type"
                val body = buildJsonObject { put("id", java.util.UUID.randomUUID().toString()); put("type", type); put("args", buildJsonObject {}) }
                val response = http.newCall(Request.Builder().url("$base/api/commands").header("Cookie", cookie)
                    .header("X-CSRF-Token", csrf).post(body.toString().toRequestBody()).build()).execute().use {
                    check(it.code == 200); Json.parseToJsonElement(it.body.string()).jsonObject
                }
                check("result" in response && "error" !in response)
                val result = response.getValue("result").jsonObject
                if (type == "profiles.list") check("profile" in result)
                else check(result.getValue("fields").jsonArray.none { it.jsonObject["key"]?.jsonPrimitive?.content == "remote.enabled" })
            }
            if (mode == "profiles") {
                suspend fun snapshot(): JsonObject = http.newCall(Request.Builder().url("$base/api/state").header("Cookie", cookie).build())
                    .execute().use { Json.parseToJsonElement(it.body.string()).jsonObject.getValue("profile").jsonObject }
                fun command(type: String, args: JsonObject, revision: Long, confirmed: Boolean = true): JsonObject {
                    stage = "profiles-$type"
                    val body = buildJsonObject {
                        put("id", java.util.UUID.randomUUID().toString()); put("type", type); put("args", args)
                        put("expectedProfileRevision", revision); put("confirmed", confirmed)
                    }
                    return http.newCall(Request.Builder().url("$base/api/commands").header("Cookie", cookie).header("X-CSRF-Token", csrf)
                        .post(body.toString().toRequestBody()).build()).execute().use { check(it.code == 200); Json.parseToJsonElement(it.body.string()).jsonObject }
                }
                fun revision(profile: JsonObject) = profile.getValue("revision").jsonPrimitive.long
                fun result(response: JsonObject): JsonObject { check("error" !in response); return response.getValue("result").jsonObject.getValue("profile").jsonObject }
                val initial = snapshot()
                val created = result(command("profiles.create", buildJsonObject {
                    put("name", "Проверочный профиль"); put("color", "mint"); put("language", "en-US"); put("newPin", "1234")
                }, revision(initial)))
                val id = created.getValue("profiles").jsonArray.map { it.jsonObject }.single {
                    p -> initial.getValue("profiles").jsonArray.none { it.jsonObject["id"] == p["id"] }
                }.getValue("id").jsonPrimitive.content
                val edited = result(command("profiles.update", buildJsonObject {
                    put("profileId", id); put("name", "Новое имя"); put("color", "sky"); put("pin", "1234")
                }, revision(created)))
                val row = edited.getValue("profiles").jsonArray.single { it.jsonObject["id"]?.jsonPrimitive?.content == id }.jsonObject
                check(row["name"]?.jsonPrimitive?.content == "Новое имя" && row["language"]?.jsonPrimitive?.content == "en-US")
                val args = buildJsonObject { put("profileId", id) }
                check(command("profiles.clearPin", args, revision(edited), false)["error"]?.jsonObject?.get("code")?.jsonPrimitive?.content == "CONFIRMATION_REQUIRED")
                check(command("profiles.clearPin", args, revision(initial))["error"]?.jsonObject?.get("code")?.jsonPrimitive?.content == "PROFILE_CHANGED")
                check(command("profiles.delete", args, revision(edited), false)["error"]?.jsonObject?.get("code")?.jsonPrimitive?.content == "CONFIRMATION_REQUIRED")
                check(command("profiles.delete", args, revision(initial))["error"]?.jsonObject?.get("code")?.jsonPrimitive?.content == "PROFILE_CHANGED")
                check(snapshot() == edited)
                val cleared = result(command("profiles.clearPin", args, revision(edited)))
                check(!cleared.getValue("profiles").jsonArray.single { it.jsonObject["id"]?.jsonPrimitive?.content == id }.jsonObject.getValue("hasPin").jsonPrimitive.boolean)
                val deleted = result(command("profiles.delete", args, revision(cleared)))
                check(deleted.getValue("profiles").jsonArray.none { it.jsonObject["id"]?.jsonPrimitive?.content == id })
                if (deleted.getValue("profiles").jsonArray.size == 1) {
                    val last = buildJsonObject { put("profileId", deleted.getValue("profiles").jsonArray.single().jsonObject.getValue("id")) }
                    check(command("profiles.delete", last, revision(deleted))["error"]?.jsonObject?.get("code")?.jsonPrimitive?.content == "LAST_PROFILE")
                    check(snapshot() == deleted)
                }
            }
        } finally {
            controller.setEnabled(false)
            controller.state.first { it.status == RemoteServerStatus.Disabled }
            http.dispatcher.executorService.shutdown(); http.connectionPool.evictAll()
        }
    }
    private suspend fun persistence() {
        val controller = (targetContext.applicationContext as PlasmaApp).container.remoteServer
        val file = targetContext.noBackupFilesDir.resolve("a51-probe-session.enc")
        val vault = app.plasmatv.tv.data.SecretStore()
        val http = OkHttpClient()
        try {
            controller.setEnabled(true)
            val listening = controller.state.first { it.status == RemoteServerStatus.Listening }
            val base = "http://127.0.0.1:${java.net.URI(listening.addresses.first()).port}"
            if (mode == "prepare") {
                controller.openPairing()
                val code = controller.state.first { it.pairing != null }.pairing!!.code
                val request = Request.Builder().url("$base/api/pair").post(buildJsonObject { put("code", code) }.toString().toRequestBody()).build()
                val cookie = http.newCall(request).execute().use { check(it.code == 200); it.header("Set-Cookie")!!.substringBefore(';') }
                file.writeText(vault.encrypt(cookie))
                delay(holdMs)
            } else {
                val cookie = checkNotNull(vault.decrypt(file.readText()))
                http.newCall(Request.Builder().url("$base/api/state").header("Cookie", cookie).build()).execute().use { check(it.code == 200) }
                file.delete(); controller.setEnabled(false)
                controller.state.first { it.status == RemoteServerStatus.Disabled }
            }
        } finally { http.dispatcher.executorService.shutdown(); http.connectionPool.evictAll() }
    }
    private suspend fun verify() {
        val container = (targetContext.applicationContext as PlasmaApp).container
        val controller = container.remoteServer
        val http = OkHttpClient.Builder().callTimeout(5, TimeUnit.SECONDS).build()
        val eventSource = MutableSharedFlow<BackendEvent>()
        controller.attachBackend(object : RemoteBackend {
            override val events: Flow<BackendEvent> = eventSource
            override suspend fun snapshot() = BackendSnapshot(ProfileSnapshot(null, 0, emptyList()), null,
                Connections(ConnectionStatus.notConfigured, ConnectionStatus.notConfigured, ConnectionStatus.notConfigured), Revisions(0, 0, 0))
            override suspend fun execute(command: Command, client: ClientInfo): CommandOutcome =
                CommandOutcome.Failure(command.id, RemoteError(ErrorCode.UNSUPPORTED, "Probe"))
            override suspend fun operation(operationId: String, client: ClientInfo): Operation? = null
        })
        try {
            stage = "disable"
            controller.setEnabled(false)
            controller.state.first { it.status == RemoteServerStatus.Disabled }
            controller.setEnabled(true)
            stage = "listen"
            val listening = controller.state.first { it.status == RemoteServerStatus.Listening || it.status == RemoteServerStatus.BindError }
            check(listening.status == RemoteServerStatus.Listening)
            val port = java.net.URI(listening.addresses.first()).port
            val base = "http://127.0.0.1:$port"
            delay(holdMs)
            stage = "assets"
            fun request(path: String, body: String? = null, cookie: String? = null, origin: String? = null): Response {
                val builder = Request.Builder().url(base + path)
                if (body != null) builder.post(body.toRequestBody())
                cookie?.let { builder.header("Cookie", it) }; origin?.let { builder.header("Origin", it) }
                return http.newCall(builder.build()).execute()
            }
            request("/").use { check(it.code == 200); check(it.body.string().contains("<html")) }
            request("/api/state").use { check(it.code == 401) }
            controller.openPairing()
            stage = "pair"
            val pairing = controller.state.first { it.pairing != null }.pairing!!
            val paired = request("/api/pair", buildJsonObject { put("code", pairing.code) }.toString())
            val cookie = paired.use { check(it.code == 200); it.header("Set-Cookie")!!.substringBefore(';') }
            val csrf = request("/api/state", cookie = cookie).use { check(it.code == 200); it.header("X-CSRF-Token")!! }
            stage = "origin-CSRF"
            request("/api/state", cookie = cookie, origin = "http://foreign.invalid").use { check(it.code == 403) }
            request("/api/commands", "{}", cookie).use { check(it.code == 403) }
            val messages = LinkedBlockingQueue<String>()
            val closed = CompletableDeferred<Unit>()
            val open = CompletableDeferred<Unit>()
            val socket = http.newWebSocket(Request.Builder().url(base.replace("http:", "ws:") + "/api/events")
                .header("Cookie", cookie).header("Sec-WebSocket-Protocol", "csrf.$csrf").build(), object : WebSocketListener() {
                override fun onOpen(webSocket: WebSocket, response: Response) { open.complete(Unit) }
                override fun onMessage(webSocket: WebSocket, text: String) { messages.add(text) }
                override fun onClosing(webSocket: WebSocket, code: Int, reason: String) { webSocket.close(code, null); closed.complete(Unit) }
                override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) { open.completeExceptionally(IllegalStateException("WS failed")); closed.complete(Unit) }
            })
            stage = "WS-open"
            open.await(); delay(100)
            stage = "WS-event"
            eventSource.emit(BackendEvent("library.changed", LibraryChangedEvent(1)))
            check(messages.poll(5, TimeUnit.SECONDS)?.contains("sequence") == true)
            val device = controller.state.first { it.devices.isNotEmpty() }.devices.single()
            stage = "revoke"
            controller.revoke(device.id)
            val revoked = messages.poll(5, TimeUnit.SECONDS) ?: error("Missing revoke")
            check(revoked.contains("session.revoked") && !revoked.contains("sequence"))
            closed.await(); socket.cancel()
            request("/api/state", cookie = cookie).use { check(it.code == 401) }
            controller.setEnabled(false)
            stage = "port-closed"
            controller.state.first { it.status == RemoteServerStatus.Disabled }
            try { request("/").close(); error("Port remains open") } catch (_: java.io.IOException) {}
        } finally {
            controller.setEnabled(false)
            http.dispatcher.executorService.shutdown(); http.connectionPool.evictAll()
        }
    }
}
