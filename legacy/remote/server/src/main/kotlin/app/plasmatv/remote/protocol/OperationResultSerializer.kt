package app.plasmatv.remote.protocol

import kotlinx.serialization.KSerializer
import kotlinx.serialization.Serializable
import kotlinx.serialization.descriptors.SerialDescriptor
import kotlinx.serialization.encoding.Decoder
import kotlinx.serialization.encoding.Encoder
import kotlinx.serialization.json.*

@Serializable
private data class OperationResultWire(val commandType: String, val result: JsonObject)

/** Operations retain the command type so their result has the same DTO as a direct reply. */
object OperationResultSerializer : KSerializer<OperationResult> {
    override val descriptor: SerialDescriptor = OperationResultWire.serializer().descriptor
    override fun deserialize(decoder: Decoder): OperationResult {
        val wire = decoder.decodeSerializableValue(OperationResultWire.serializer())
        val result = ProtocolCodec.json.decodeFromJsonElement(
            (ProtocolRegistry.commands[wire.commandType]
                ?: throw kotlinx.serialization.SerializationException("Unsupported operation result")).result, wire.result)
        return OperationResult(wire.commandType, result)
    }
    override fun serialize(encoder: Encoder, value: OperationResult) {
        val obj = ProtocolCodec.encodeOutcome(value.commandType, CommandOutcome.Result("", value.result))
        encoder.encodeSerializableValue(OperationResultWire.serializer(),
            OperationResultWire(value.commandType, obj.getValue("result").jsonObject))
    }
}
