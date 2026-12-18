package app.plasmatv.remote.protocol

import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.json.*

/** kotlinx.serialization accepts quoted numbers/booleans; the wire contract does not. */
@OptIn(ExperimentalSerializationApi::class)
internal fun requireWireTypes(value: JsonElement, descriptor: SerialDescriptor) {
    if (descriptor.serialName.removeSuffix("?") in setOf(
            "kotlinx.serialization.json.JsonElement", "kotlinx.serialization.json.JsonPrimitive")) return
    if (value === JsonNull) { require(descriptor.isNullable); return }
    when (descriptor.kind) {
        PrimitiveKind.STRING, PrimitiveKind.CHAR, SerialKind.ENUM -> require(value is JsonPrimitive && value.isString)
        PrimitiveKind.BOOLEAN -> require(value is JsonPrimitive && !value.isString && value.booleanOrNull != null)
        is PrimitiveKind -> require(value is JsonPrimitive && !value.isString && value.doubleOrNull != null)
        StructureKind.LIST -> {
            require(value is JsonArray)
            value.forEach { requireWireTypes(it, descriptor.getElementDescriptor(0)) }
        }
        StructureKind.MAP -> {
            require(value is JsonObject)
            value.values.forEach { requireWireTypes(it, descriptor.getElementDescriptor(1)) }
        }
        StructureKind.CLASS, StructureKind.OBJECT -> {
            require(value is JsonObject)
            for (i in 0 until descriptor.elementsCount) {
                value[descriptor.getElementName(i)]?.let { requireWireTypes(it, descriptor.getElementDescriptor(i)) }
            }
        }
        else -> error("Unsupported protocol descriptor")
    }
}
