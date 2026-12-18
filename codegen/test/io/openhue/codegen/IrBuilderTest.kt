package io.openhue.codegen

import io.openhue.codegen.TypeRef.Primitive
import java.nio.file.Path
import kotlin.io.path.exists
import kotlin.io.path.readLines
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class IrBuilderTest {
    private fun fragment(name: String): Path = Path.of(javaClass.getResource("/fragments/$name.yaml")!!.toURI())

    private fun build(name: String, overrides: NamingOverrides = NamingOverrides.NONE): Ir =
        IrBuilder(SpecLoader.load(fragment(name)), overrides).build()

    private fun Ir.model(name: String): ModelDef =
        models.singleOrNull { it.name == name } ?: error("no model $name in ${models.map { it.name }}")

    private fun ModelDef.property(json: String): PropertyDef =
        properties.singleOrNull { it.jsonName == json } ?: error("no property $json in $name")

    // Catches: allOf parts dropped or flattened out of order, so LightGet loses Resource/ResourceOwned fields.
    @Test
    fun allOfFlattensOwnedAndOwnProperties() {
        val light = build("all-of").model("LightGet")
        assertEquals(listOf("type", "id", "id_v1", "owner", "on", "service_id"), light.properties.map { it.jsonName })
        assertEquals(TypeRef.Model("ResourceIdentifier"), light.property("owner").type)
        assertEquals(TypeRef.Model("On"), light.property("on").type)
        assertEquals("idV1", light.property("id_v1").kotlinName)
        assertTrue(light.isResource)
        assertEquals(Role.GET, light.role)
    }

    // Catches: inline objects named after the full owner (LightGetDimming) or left untyped.
    @Test
    fun inlineObjectNamedOwnerPlusProperty() {
        val ir = build("inline-object")
        assertEquals(TypeRef.Model("LightDimming"), ir.model("LightGet").property("dimming").type)
        val dimming = ir.model("LightDimming")
        assertEquals(listOf("brightness", "min_dim_level"), dimming.properties.map { it.jsonName })
        assertEquals("Dimming state", dimming.doc)
        assertFalse(dimming.isResource)
    }

    // Catches: inline enums emitted as plain strings, losing the known values.
    @Test
    fun inlineEnumNamedOwnerPlusProperty() {
        val ir = build("inline-enum")
        assertEquals(TypeRef.Enum("LightMode"), ir.model("LightGet").property("mode").type)
        assertEquals(listOf(EnumDef("LightMode", listOf("normal", "streaming"), null)), ir.enums)
    }

    // Catches: a silent numeric suffix or overwrite when an inline shape and a component share a name.
    @Test
    fun nameCollisionFailsWithBothSources() {
        val e = assertFailsWith<NameCollisionException> { build("collision") }
        assertEquals("LightDynamics", e.name)
        assertEquals(setOf("LightDynamics", "LightGet.dynamics"), e.sources.toSet())
        assertTrue(e.message!!.contains("naming-overrides.yaml"))
    }

    // Catches: a schemaNames entry that is read but not applied to the inline shape it names.
    @Test
    fun overrideResolvesCollision() {
        val ir = build("collision", NamingOverrides(mapOf("LightGet.dynamics" to "LightDynamicsGet"), emptyMap()))
        assertEquals(TypeRef.Model("LightDynamicsGet"), ir.model("LightGet").property("dynamics").type)
        assertEquals(listOf("speed", "speed_valid"), ir.model("LightDynamicsGet").properties.map { it.jsonName })
        assertEquals(listOf("duration", "speed"), ir.model("LightDynamics").properties.map { it.jsonName })
    }

    // Catches: a Put shape that differs from its Get twin overwriting it, or equal twins emitted twice.
    @Test
    fun getAndPutInlineShareOnlyWhenEqual() {
        val ir = build("get-put-inline")
        assertEquals(TypeRef.Model("ButtonMetadata"), ir.model("ButtonGet").property("metadata").type)
        assertEquals(TypeRef.Model("ButtonMetadata"), ir.model("ButtonPut").property("metadata").type)
        assertEquals(TypeRef.Model("ButtonButton"), ir.model("ButtonGet").property("button").type)
        assertEquals(TypeRef.Model("ButtonButtonPut"), ir.model("ButtonPut").property("button").type)
        assertEquals(listOf("last_event", "repeat_interval"), ir.model("ButtonButton").properties.map { it.jsonName })
        assertEquals(listOf("repeat_interval"), ir.model("ButtonButtonPut").properties.map { it.jsonName })
        assertEquals(1, ir.models.count { it.name == "ButtonMetadata" })
    }

    // Catches: `identify: {}` and free-form maps emitted as empty classes that drop their payload.
    @Test
    fun emptyObjectIsFreeForm() {
        val device = build("free-form").model("DeviceGet")
        assertEquals(TypeRef.FreeForm, device.property("identify").type)
        assertEquals(TypeRef.FreeForm, device.property("extra").type)
    }

    // Catches: an empty schema (openhue-api 1.3 `characteristics: {items: {}}`) failing generation as an untyped
    // primitive, or narrowed to JsonObject so a non-object element fails to decode.
    @Test
    fun emptySchemaIsAnyValue() {
        val candidate = build("any-value").model("MotionAreaCandidateGet")
        assertEquals(TypeRef.ListOf(TypeRef.AnyValue), candidate.property("characteristics").type)
        assertEquals(TypeRef.AnyValue, candidate.property("raw").type)
    }

    // Catches: a property whose spec type the bridge contradicts (firmware 1978688000 sends `dependees` items as
    // `{target, level, type}`, not ResourceIdentifier) still typed from the spec, so decoding the whole resource fails.
    @Test
    fun freeFormOverrideReplacesContradictedType() {
        val overrides = NamingOverrides(
            emptyMap(),
            emptyMap(),
            mapOf("BehaviorInstanceGet.dependees" to "a", "BehaviorInstanceGet.target" to "b")
        )
        val instance = build("free-form-override", overrides).model("BehaviorInstanceGet")
        assertEquals(TypeRef.ListOf(TypeRef.FreeForm), instance.property("dependees").type)
        assertEquals(TypeRef.FreeForm, instance.property("target").type)
        assertEquals(TypeRef.Model("ResourceIdentifier"), instance.property("owner").type)
    }

    // Catches: a misspelled or stale freeForm key silently ignored, leaving the contradicted spec type in place.
    @Test
    fun unusedFreeFormOverrideFails() {
        val overrides = NamingOverrides(emptyMap(), emptyMap(), mapOf("BehaviorInstanceGet.dependee" to "a"))
        val e = assertFailsWith<IllegalStateException> { build("free-form-override", overrides) }
        assertTrue("BehaviorInstanceGet.dependee" in e.message.orEmpty(), e.message)
    }

    // Catches: Brightness/Mirek emitted as wrapper classes instead of numbers on the wire.
    @Test
    fun primitiveComponentResolvesToPrimitive() {
        val ir = build("primitive-component")
        assertEquals(Primitive(PrimitiveKind.DOUBLE), ir.model("Dimming").property("brightness").type)
        assertEquals(Primitive(PrimitiveKind.INT), ir.model("ColorTemperature").property("mirek").type)
        assertEquals(setOf("Dimming", "ColorTemperature"), ir.models.map { it.name }.toSet())
        assertTrue(ir.enums.isEmpty())
    }

    // Catches: `number` mapped to Float or Int, which loses brightness precision such as 58.3975.
    @Test
    fun numberWithoutFormatIsDouble() {
        val numbers = build("numbers").model("Numbers")
        assertEquals(Primitive(PrimitiveKind.DOUBLE), numbers.property("speed").type)
        assertEquals(Primitive(PrimitiveKind.INT), numbers.property("duration").type)
    }

    // Catches: int64 values overflowing an Int.
    @Test
    fun int64IsLong() {
        assertEquals(Primitive(PrimitiveKind.LONG), build("numbers").model("Numbers").property("timestamp").type)
    }

    // Catches: a one-value `type` enum turning the resource discriminator into an enum class.
    @Test
    fun resourceTypeEnumStaysString() {
        val ir = build("resource-type")
        val type = ir.model("DeviceGet").property("type")
        assertEquals(Primitive(PrimitiveKind.STRING), type.type)
        assertFalse(type.nullable)
        assertTrue(ir.enums.isEmpty())
    }

    // Catches: trusting the spec's `required` lists, which the real bridge violates.
    @Test
    fun everythingNullableExceptIdentity() {
        val ir = build("all-of")
        val light = ir.model("LightGet")
        assertTrue(light.property("on").nullable)
        assertTrue(light.property("owner").nullable)
        assertFalse(light.property("id").nullable)
        assertFalse(light.property("type").nullable)
        assertTrue(ir.model("On").property("on").nullable)
        val identifier = ir.model("ResourceIdentifier")
        assertFalse(identifier.property("rid").nullable)
        assertFalse(identifier.property("rtype").nullable)
    }

    // Catches: the rtype map missing or pointing at the response envelope instead of the item model.
    @Test
    fun resourceBindingFromPath() {
        val overrides = NamingOverrides(emptyMap(), mapOf("resource" to "resources", "light" to "lights"))
        assertEquals(listOf(ResourceBinding("light", "LightGet")), build("binding", overrides).resources)
    }

    // Catches: endpoint properties derived from the path (`light`) instead of the reviewed table (`lights`).
    @Test
    fun endpointPropertyFromTable() {
        val ir = build("endpoints", NamingOverrides(emptyMap(), mapOf("light" to "lights")))
        val group = ir.endpoints.single()
        assertEquals("lights", group.property)
        assertEquals("LightApi", group.className)
        assertEquals(
            listOf(
                Operation(OpKind.LIST, "/clip/v2/resource/light", null, "LightGet"),
                Operation(OpKind.GET, "/clip/v2/resource/light/{id}", null, "LightGet"),
                Operation(OpKind.UPDATE, "/clip/v2/resource/light/{id}", "LightPut", "ResourceIdentifier"),
            ),
            group.operations,
        )
    }

    // Catches: a new collection path in a spec bump getting a guessed name nobody reviewed.
    @Test
    fun missingEndpointEntryFails() {
        val e = assertFailsWith<MissingEndpointNameException> { build("endpoints") }
        assertEquals("light", e.rtype)
    }

    // Catches: spec parameter names (`{sceneId}`) leaking into emitted paths and signatures.
    @Test
    fun pathParameterAlwaysId() {
        val ir = build("path-param", NamingOverrides(emptyMap(), mapOf("smart_scene" to "smartScenes")))
        val group = ir.endpoints.single()
        assertEquals("SmartSceneApi", group.className)
        assertEquals(
            listOf(
                Operation(OpKind.CREATE, "/clip/v2/resource/smart_scene", "SmartScenePost", "ResourceIdentifier"),
                Operation(OpKind.DELETE, "/clip/v2/resource/smart_scene/{id}", null, "ResourceIdentifier"),
            ),
            group.operations,
        )
    }

    // Catches: Event flattened into a class that drops every resource payload, or EventType lost with it.
    @Test
    fun eventSkippedButEventTypeEmitted() {
        val ir = build("event")
        assertNull(ir.models.firstOrNull { it.name.startsWith("Event") })
        assertEquals(listOf(EnumDef("EventType", listOf("add", "delete", "error", "update"), null)), ir.enums)
    }

    // Catches: a spec bump or generator change that breaks naming, drops a resource type, or emits
    // envelope classes (`Error` would shadow kotlin.Error and duplicate the hand-written HueError).
    @Test
    fun fullSpecBuilds() {
        val root = generateSequence(Path.of("").toAbsolutePath()) { it.parent }
            .first { it.resolve("spec/openhue.yaml").exists() }
        val specFile = root.resolve("spec/openhue.yaml")
        val ir = IrBuilder(
            SpecLoader.load(specFile),
            NamingOverrides.load(root.resolve("codegen/naming-overrides.yaml"))
        ).build()

        val collectionPath = Regex("""^ {2}/clip/v2/resource/([a-z_]+):$""")
        val rtypes = specFile.readLines().mapNotNull { collectionPath.find(it)?.groupValues?.get(1) }
        assertEquals(rtypes.size, ir.resources.size)
        assertEquals(rtypes.toSet(), ir.resources.map { it.rtype }.toSet())

        val names = ir.models.map { it.name } + ir.enums.map { it.name }
        assertEquals(names.size, names.toSet().size, "duplicate names")
        assertTrue(
            names.none { it.last().isDigit() || "AllOf" in it },
            names.filter { it.last().isDigit() || "AllOf" in it }.toString()
        )
        assertTrue(names.none { it in setOf("Error", "ErrorResponse", "ApiResponse", "Event", "response") })
        assertEquals(rtypes.size + 1, ir.endpoints.size)
    }
}
