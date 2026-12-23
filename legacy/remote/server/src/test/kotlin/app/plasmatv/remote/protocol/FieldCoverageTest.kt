package app.plasmatv.remote.protocol

import java.io.File
import kotlinx.serialization.ExperimentalSerializationApi
import kotlinx.serialization.descriptors.*
import kotlinx.serialization.json.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalSerializationApi::class)
class FieldCoverageTest {
    @Test fun `goldens exercise every DTO field and scenario category`() {
        val root = File(System.getProperty("remote.fixtures"))
        val expected = mutableSetOf<String>()
        val seen = mutableSetOf<String>()
        val described = mutableSetOf<String>()
        fun dynamic(d: SerialDescriptor) = d.serialName.startsWith("kotlinx.serialization.json.")
        // "Operation?" and "Operation" are the same wire type.
        fun name(d: SerialDescriptor) = d.serialName.removeSuffix("?")
        fun describe(d: SerialDescriptor) {
            if (dynamic(d) || !described.add(name(d))) return
            for (i in 0 until d.elementsCount) {
                if (d.kind == StructureKind.CLASS) expected += "${name(d)}.${d.getElementName(i)}"
                describe(d.getElementDescriptor(i))
            }
        }
        fun visit(d: SerialDescriptor, value: JsonElement) {
            if (dynamic(d) || value === JsonNull) return
            when (d.kind) {
                StructureKind.CLASS -> {
                    if (name(d) == Operation.serializer().descriptor.serialName) assertConsistent(value as JsonObject)
                    for (i in 0 until d.elementsCount) {
                        val key = d.getElementName(i)
                        (value as JsonObject)[key]?.let {
                            seen += "${name(d)}.$key"
                            visit(d.getElementDescriptor(i), it)
                        }
                    }
                }
                StructureKind.LIST -> (value as JsonArray).forEach { visit(d.getElementDescriptor(0), it) }
                StructureKind.MAP -> (value as JsonObject).values.forEach { visit(d.getElementDescriptor(1), it) }
                else -> Unit
            }
        }
        val roots = ProtocolRegistry.commands.values.flatMap { listOf(it.args.descriptor, it.result.descriptor) } +
            ProtocolRegistry.events.values.map { it.descriptor } + listOf(StateSnapshot.serializer().descriptor,
                Operation.serializer().descriptor, RemoteError.serializer().descriptor)
        roots.forEach(::describe)
        val operationStates = mutableSetOf<String>()
        val actions = mutableSetOf<String>()
        val snapshots = mutableSetOf<String>()
        val settingTypes = mutableSetOf<String>()
        for (file in root.walkTopDown().filter { it.extension == "json" }) {
            val obj = ProtocolCodec.json.parseToJsonElement(file.readText()).jsonObject
            when (file.parentFile.name) {
                "commands" -> if ("args" in obj) {
                    val type = obj.getValue("type").jsonPrimitive.content
                    visit(ProtocolRegistry.commands.getValue(type).args.descriptor, obj.getValue("args"))
                    if (type == "playback.command") actions += obj.getValue("args").jsonObject.getValue("action").jsonPrimitive.content
                } else {
                    val type = file.name.removeSuffix(".response.json")
                    visit(ProtocolRegistry.commands.getValue(type).result.descriptor, obj.getValue("result"))
                    if (type == "settings.schema") settingTypes += obj.getValue("result").jsonObject.getValue("fields")
                        .jsonArray.map { it.jsonObject.getValue("type").jsonPrimitive.content }
                }
                "events" -> visit(ProtocolRegistry.events.getValue(obj.getValue("type").jsonPrimitive.content).descriptor, obj.getValue("data"))
                "snapshots" -> { visit(StateSnapshot.serializer().descriptor, obj); snapshots += file.nameWithoutExtension }
                "operations" -> { visit(Operation.serializer().descriptor, obj); operationStates += obj.getValue("state").jsonPrimitive.content }
                "errors" -> visit(RemoteError.serializer().descriptor, obj.getValue("error"))
            }
        }
        assertEquals("Fields absent from all goldens", emptySet<String>(), expected - seen)
        assertEquals(OperationState.entries.map { it.name }.toSet(), operationStates)
        assertEquals(PlaybackAction.entries.map { it.name }.toSet(), actions)
        assertEquals(SettingType.entries.map { it.name }.toSet(), settingTypes)
        assertEquals(setOf("idle", "series", "no-profile"), snapshots)
    }

    private fun assertConsistent(operation: JsonObject) {
        val state = operation.getValue("state").jsonPrimitive.content
        assertEquals("$operation", state == "succeeded", "result" in operation)
        assertEquals("$operation", state == "failed", "error" in operation)
    }
}
