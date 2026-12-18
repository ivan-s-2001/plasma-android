package app.plasmatv.remote.protocol

import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalSerializationApi::class)
class FixturesTest {
    private val fixtures = File(System.getProperty("remote.fixtures"))
    private val json = ProtocolCodec.json
    private fun tree(file: File) = json.parseToJsonElement(file.readText()).jsonObject

    @Test fun `every golden file round trips with its registered serializer`() {
        val files = fixtures.walkTopDown().filter { it.extension == "json" }.toList()
        assertTrue(files.isNotEmpty())
        for (file in files) {
            val input = tree(file)
            val output: JsonElement = when (file.parentFile.name) {
                "pair" -> when {
                    file.name.endsWith("request.json") -> {
                        val key = if (file.name.startsWith("code.")) "code" else "token"
                        assertEquals(setOf(key), input.keys)
                        assertTrue(input.getValue(key).jsonPrimitive.isString)
                        if (key == "code") assertTrue(input.getValue(key).jsonPrimitive.content.matches(Regex("[0-9]{6}")))
                        else assertTrue(input.getValue(key).jsonPrimitive.content.isNotEmpty())
                        input
                    }
                    file.name == "success.response.json" -> {
                        assertEquals(setOf("deviceId", "csrfToken"), input.keys)
                        input.values.forEach { assertTrue(it.jsonPrimitive.isString) }
                        input
                    }
                    else -> {
                        assertEquals(JsonNull, input["id"])
                        ProtocolCodec.encodeOutcome("", ProtocolCodec.decodeOutcome("", input))
                    }
                }
                "commands" -> if (file.name.endsWith("request.json")) {
                    val decoded = ProtocolCodec.decodeCommand(file.readText())
                    assertTrue("${file.name}: $decoded", decoded is CommandDecode.Valid)
                    ProtocolCodec.encodeCommand((decoded as CommandDecode.Valid).command)
                } else {
                    val type = file.name.removeSuffix(".response.json")
                    ProtocolCodec.encodeOutcome(type, ProtocolCodec.decodeOutcome(type, input))
                }
                "errors", "outcomes" -> ProtocolCodec.encodeOutcome("catalog.search",
                    ProtocolCodec.decodeOutcome("catalog.search", input))
                "events" -> ProtocolCodec.encodeEvent(ProtocolCodec.decodeEvent(input))
                "snapshots" -> json.encodeToJsonElement(StateSnapshot.serializer(),
                    json.decodeFromJsonElement(StateSnapshot.serializer(), input))
                "operations" -> json.encodeToJsonElement(Operation.serializer(),
                    json.decodeFromJsonElement(Operation.serializer(), input))
                else -> error("Unclassified fixture: $file")
            }
            assertEquals(file.name, input, output)
        }
    }

    @Test fun `registry coverage includes every command event and error`() {
        val requests = fixtures.resolve("commands").listFiles()!!.filter { it.name.endsWith("request.json") }
        assertEquals(ProtocolRegistry.commands.keys, requests.map { tree(it).getValue("type").jsonPrimitive.content }.toSet())
        for (type in ProtocolRegistry.commands.keys) {
            assertTrue(fixtures.resolve("commands/$type.response.json").isFile)
        }
        assertEquals(ProtocolRegistry.events.keys,
            fixtures.resolve("events").listFiles()!!.map { tree(it).getValue("type").jsonPrimitive.content }.toSet())
        assertEquals(ErrorCode.entries.map { it.name }.toSet(),
            fixtures.resolve("errors").listFiles()!!.map { tree(it).getValue("error").jsonObject.getValue("code").jsonPrimitive.content }.toSet())
    }

    @Test fun `unknown type returns unsupported and unknown fields are ignored`() {
        val original = tree(fixtures.resolve("commands/catalog.search.request.json"))
        val unknown = JsonObject(original + ("type" to JsonPrimitive("future.command")))
        assertEquals(ErrorCode.UNSUPPORTED, (ProtocolCodec.decodeCommand(unknown.toString()) as CommandDecode.Rejected).error.code)
        val extended = JsonObject(original + ("future" to JsonPrimitive(true)) +
            ("args" to JsonObject(original.getValue("args").jsonObject + ("future" to JsonPrimitive(true)))))
        val command = (ProtocolCodec.decodeCommand(extended.toString()) as CommandDecode.Valid).command
        assertEquals(original, ProtocolCodec.encodeCommand(command))
        assertEquals(4294967297L, command.expectedProfileRevision)
    }

    @Test fun `malformed requests return bad request without raw input`() {
        val original = tree(fixtures.resolve("commands/catalog.search.request.json"))
        val invalid = listOf("{", "[]", "null", "{}",
            JsonObject(original - "id").toString(), JsonObject(original - "args").toString(),
            JsonObject(original + ("id" to JsonPrimitive("not-a-uuid"))).toString(),
            JsonObject(original + ("args" to buildJsonObject {})).toString(),
            JsonObject(original + ("confirmed" to JsonPrimitive("yes"))).toString())
        invalid.forEach { input ->
            val result = ProtocolCodec.decodeCommand(input)
            assertTrue("$input: $result", result is CommandDecode.Rejected)
            assertEquals(ErrorCode.BAD_REQUEST, (result as CommandDecode.Rejected).error.code)
        }
    }

    @Test fun `secret arguments and containing commands redact their strings`() {
        val marker = "do-not-log-this-fixture"
        val args = listOf(SecretSetArgs("fixture.key", marker), ProfilesSwitchArgs("p", marker),
            ProfilesCreateArgs("p", "lavender", newPin = marker),
            ProfilesUpdateArgs("p", "p", "lavender", pin = marker, newPin = marker),
            ProfilesDeleteArgs("p", marker), SettingsUpdateArgs(mapOf("torrserver.password" to JsonPrimitive(marker))))
        args.forEach { value ->
            assertFalse(value.toString().contains(marker))
            assertFalse(Command("id", "type", value).toString().contains(marker))
        }
        assertFalse(SyncConnectResult(marker, marker).toString().contains(marker))
    }

    @Test fun `response descriptors contain no secret value fields`() {
        val visited = mutableSetOf<String>()
        fun check(descriptor: SerialDescriptor) {
            if (!visited.add(descriptor.serialName)) return
            for (i in 0 until descriptor.elementsCount) {
                val name = descriptor.getElementName(i)
                assertFalse("${descriptor.serialName}.$name", name.lowercase() in
                    setOf("secret", "password", "apikey", "pin", "newpin", "salt", "pinhash"))
                check(descriptor.getElementDescriptor(i))
            }
        }
        ProtocolRegistry.commands.values.forEach { check(it.result.descriptor) }
        ProtocolRegistry.events.values.forEach { check(it.descriptor) }
        check(StateSnapshot.serializer().descriptor)
        check(Operation.serializer().descriptor)
    }

    @Test fun `response envelope rejects ambiguous variants`() {
        val obj = tree(fixtures.resolve("outcomes/accepted.json"))
        val ambiguous = JsonObject(obj + ("error" to json.encodeToJsonElement(RemoteError(ErrorCode.INTERNAL, "fixture"))))
        assertThrows(IllegalArgumentException::class.java) { ProtocolCodec.decodeOutcome("catalog.search", ambiguous) }
    }

    @Test fun `quoted boolean and numeric operands are rejected throughout commands`() {
        val replacements = listOf("playback.command.seek" to ("positionMs" to "5"),
            "catalog.season" to ("season" to "1"), "history.markWatched" to ("watched" to "false"))
        for ((name, field) in replacements) {
            val original = tree(fixtures.resolve("commands/$name.request.json"))
            val obj = JsonObject(original + ("args" to JsonObject(original.getValue("args").jsonObject +
                (field.first to JsonPrimitive(field.second)))))
            assertEquals(ErrorCode.BAD_REQUEST, (ProtocolCodec.decodeCommand(obj.toString()) as CommandDecode.Rejected).error.code)
        }
        val original = tree(fixtures.resolve("commands/catalog.search.request.json"))
        for ((key, value) in listOf("confirmed" to "true", "expectedProfileRevision" to "5")) {
            assertEquals(ErrorCode.BAD_REQUEST, (ProtocolCodec.decodeCommand(JsonObject(original +
                (key to JsonPrimitive(value))).toString()) as CommandDecode.Rejected).error.code)
        }
    }

    @Test fun `unknown operation result uses serialization exception`() {
        assertThrows(kotlinx.serialization.SerializationException::class.java) {
            json.decodeFromString(OperationResult.serializer(), """{"commandType":"future.command","result":{}}""")
        }
        val reply = tree(fixtures.resolve("commands/catalog.search.response.json"))
        assertThrows(kotlinx.serialization.SerializationException::class.java) { ProtocolCodec.decodeOutcome("future.command", reply) }
    }

    @Test fun `transport controls have no global cursor and backend cannot publish revocation`() {
        val message = ProtocolCodec.decodeEvent(tree(fixtures.resolve("events/session.revoked.json")))
        assertTrue(message is SessionRevokedMessage)
        assertFalse("sequence" in ProtocolCodec.encodeEvent(message))
        assertThrows(IllegalArgumentException::class.java) { BackendEvent("session.revoked", SessionRevokedEvent("fixture")) }
        assertFalse(BackendSnapshot.serializer().descriptor.elementNames().contains("sequence"))
    }

    private fun SerialDescriptor.elementNames() = (0 until elementsCount).map { getElementName(it) }

    @Test fun `UUID normalization and optional catalog filters are explicit`() {
        val obj = tree(fixtures.resolve("commands/catalog.browse.request.json"))
        val edited = JsonObject(obj + ("id" to JsonPrimitive("ABCDEFAB-0000-4000-8000-000000000001")) +
            ("args" to JsonObject(obj.getValue("args").jsonObject - "filters")))
        val command = (ProtocolCodec.decodeCommand(edited.toString()) as CommandDecode.Valid).command
        assertEquals("abcdefab-0000-4000-8000-000000000001", command.id)
        assertNull((command.args as CatalogBrowseArgs).filters)
    }
}
