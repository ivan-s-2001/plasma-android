package app.plasmatv.remote.protocol

import java.util.UUID
import kotlinx.serialization.KSerializer
import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.*

data class Command(
    val id: String,
    val type: String,
    val args: CommandArgs,
    val confirmed: Boolean? = null,
    val expectedProfileRevision: Long? = null,
)

sealed interface CommandOutcome {
    val id: String?
    data class Result(override val id: String, val result: CommandResult) : CommandOutcome
    data class Accepted(override val id: String, val operationId: String) : CommandOutcome
    data class Failure(override val id: String?, val error: RemoteError) : CommandOutcome
}

sealed interface EventMessage { val type: String; val data: EventData }
data class RemoteEvent(val epoch: String, val sequence: Long, override val type: String, override val data: EventData) : EventMessage
data class SessionRevokedMessage(override val data: SessionRevokedEvent) : EventMessage {
    override val type: String = "session.revoked"
}
/** Backend only emits domain changes; the transport stamps and broadcasts them. */
data class BackendEvent(val type: String, val data: EventData) {
    init { require(type in ProtocolRegistry.events && type != "session.revoked") }
}

sealed interface CommandDecode {
    data class Valid(val command: Command) : CommandDecode
    /** id is null if the envelope did not contain a usable UUID. No raw input in errors. */
    data class Rejected(val id: String?, val error: RemoteError) : CommandDecode
}

/** Explicit wire codecs: responses use the original request type, absent from response JSON. */
object ProtocolCodec {
    val json = Json { ignoreUnknownKeys = true }

    fun decodeCommand(text: String): CommandDecode {
        var id: String? = null
        return try {
            val obj = json.parseToJsonElement(text).jsonObject
            id = obj.requiredString("id").also { require(UUID.fromString(it).toString() == it.lowercase()) }.lowercase()
            val type = obj.requiredString("type")
            val definition = ProtocolRegistry.commands[type]
                ?: return CommandDecode.Rejected(id, RemoteError(ErrorCode.UNSUPPORTED, "Unsupported command"))
            requireWireTypes(obj.getValue("args"), definition.args.descriptor)
            val args = json.decodeFromJsonElement(definition.args, obj.getValue("args"))
            obj["confirmed"]?.let { require(it is JsonPrimitive && !it.isString && it.booleanOrNull != null) }
            obj["expectedProfileRevision"]?.let { require(it is JsonPrimitive && !it.isString && it.longOrNull != null) }
            val confirmed = obj["confirmed"]?.let { json.decodeFromJsonElement<Boolean>(it) }
            val revision = obj["expectedProfileRevision"]?.let { json.decodeFromJsonElement<Long>(it) }
            CommandDecode.Valid(Command(id, type, args, confirmed, revision))
        } catch (_: IllegalArgumentException) {
            CommandDecode.Rejected(id, RemoteError(ErrorCode.BAD_REQUEST, "Invalid command"))
        } catch (_: NoSuchElementException) {
            CommandDecode.Rejected(id, RemoteError(ErrorCode.BAD_REQUEST, "Invalid command"))
        }
    }

    fun encodeCommand(command: Command): JsonObject {
        val definition = ProtocolRegistry.commands.getValue(command.type)
        return buildJsonObject {
            put("id", command.id); put("type", command.type)
            val encoded = encode(definition.args, command.args)
            val playback = command.args as? PlaybackCommandArgs
            put("args", if (playback?.action == PlaybackAction.subtitles && playback.trackId == null)
                JsonObject(encoded.jsonObject + ("trackId" to JsonNull)) else encoded)
            command.confirmed?.let { put("confirmed", it) }
            command.expectedProfileRevision?.let { put("expectedProfileRevision", it) }
        }
    }

    fun decodeOutcome(type: String, obj: JsonObject): CommandOutcome {
        require(listOf("result", "operationId", "error").count { it in obj } == 1)
        val id = if ("error" in obj && obj["id"] === JsonNull) null else obj.requiredString("id")
        return when {
            "error" in obj -> CommandOutcome.Failure(id, json.decodeFromJsonElement(obj.getValue("error")))
            "operationId" in obj -> CommandOutcome.Accepted(requireNotNull(id), obj.requiredString("operationId"))
            else -> CommandOutcome.Result(requireNotNull(id), json.decodeFromJsonElement(
                (ProtocolRegistry.commands[type] ?: throw SerializationException("Unsupported command result")).result, obj.getValue("result")))
        }
    }

    fun encodeOutcome(type: String, outcome: CommandOutcome): JsonObject = buildJsonObject {
        put("id", outcome.id?.let(::JsonPrimitive) ?: JsonNull)
        when (outcome) {
            is CommandOutcome.Result -> put("result", encode(ProtocolRegistry.commands.getValue(type).result, outcome.result))
            is CommandOutcome.Accepted -> put("operationId", outcome.operationId)
            is CommandOutcome.Failure -> put("error", json.encodeToJsonElement(outcome.error))
        }
    }

    fun decodeEvent(obj: JsonObject): EventMessage {
        val type = obj.requiredString("type")
        val serializer = ProtocolRegistry.events[type] ?: throw SerializationException("Unsupported event")
        if (type == "session.revoked") {
            require("epoch" !in obj && "sequence" !in obj)
            return SessionRevokedMessage(json.decodeFromJsonElement(obj.getValue("data")))
        }
        return RemoteEvent(obj.requiredString("epoch"), json.decodeFromJsonElement(obj.getValue("sequence")),
            type, json.decodeFromJsonElement(serializer, obj.getValue("data")))
    }

    fun encodeEvent(event: EventMessage): JsonObject = buildJsonObject {
        if (event is RemoteEvent) {
            require(event.type != "session.revoked")
            put("epoch", event.epoch); put("sequence", event.sequence)
        }
        put("type", event.type)
        put("data", encode(ProtocolRegistry.events.getValue(event.type), event.data))
    }

    private fun JsonObject.requiredString(key: String): String {
        val value = getValue(key).jsonPrimitive
        require(value.isString)
        return value.content
    }

    @Suppress("UNCHECKED_CAST")
    private fun <T> encode(serializer: KSerializer<out T>, value: T): JsonElement =
        json.encodeToJsonElement(serializer as KSerializer<T>, value)
}
