package io.openhue.codegen.emit

import io.openhue.codegen.EnumDef
import io.openhue.codegen.Ir
import io.openhue.codegen.ModelDef
import io.openhue.codegen.PrimitiveKind
import io.openhue.codegen.PropertyDef
import io.openhue.codegen.Role
import io.openhue.codegen.TypeRef
import kotlin.test.Test
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ModelEmitterTest {
    private val string = TypeRef.Primitive(PrimitiveKind.STRING)

    private fun property(json: String, kotlin: String, type: TypeRef, nullable: Boolean = true) =
        PropertyDef(json, kotlin, type, nullable, doc = null)

    private val lightGet = ModelDef(
        name = "LightGet",
        role = Role.GET,
        properties = listOf(
            property("id", "id", string, nullable = false),
            property("type", "type", string, nullable = false),
            property("on", "on", TypeRef.Model("On")),
            property("color_temperature", "colorTemperature", TypeRef.Model("LightColorTemperature")),
            property("mode", "mode", TypeRef.Enum("LightMode")),
            property("identify", "identify", TypeRef.FreeForm),
        ),
        isResource = true,
        doc = null,
    )

    private val lightMode = EnumDef("LightMode", listOf("normal", "streaming"), doc = null)
    private val archetype = EnumDef("LightArchetype", listOf("3dspace", "classic_bulb"), doc = null)

    private fun emitted(name: String): String {
        val ir = Ir(
            models = listOf(lightGet),
            enums = listOf(lightMode, archetype),
            resources = emptyList(),
            endpoints = emptyList()
        )
        val files = ModelEmitter("io.openhue.kmp.model").emit(ir)
        val text =
            files.singleOrNull { it.name == name }?.toString() ?: error("no file $name in ${files.map { it.name }}")
        // Layout-insensitive: KotlinPoet's line breaks and keyword escaping are not what these tests pin.
        return text.replace("`", "").replace(Regex("\\s+"), " ")
    }

    // Catches: snake_case wire names serialized under the Kotlin name (`colorTemperature`), which the bridge ignores.
    @Test
    fun serialNamePerProperty() {
        val text = emitted("LightGet")
        assertTrue(
            "@SerialName(\"color_temperature\") public val colorTemperature: LightColorTemperature? = null" in text,
            text
        )
        assertTrue("@SerialName(\"id\") public val id: String," in text, text)
        assertTrue("@Serializable public data class LightGet(" in text, text)
    }

    // Catches: a missing `= null`, so an absent field fails to decode, or a default on `id`/`type`, which hides a broken payload.
    @Test
    fun nullablePropertiesDefaultToNull() {
        val text = emitted("LightGet")
        assertTrue("public val on: On? = null," in text, text)
        assertTrue("public val mode: LightMode? = null," in text, text)
        assertTrue("public val id: String," in text, text)
        assertTrue("public val type: String," in text, text)
    }

    // Catches: enums emitted as Kotlin `enum class`, which throws on a value newer than the spec instead of keeping it.
    @Test
    fun enumIsOpenValueClassWithCompanionConstants() {
        val text = emitted("LightMode")
        assertFalse("enum class" in text, text)
        assertTrue(
            Regex("""@Serializable @JvmInline public value class LightMode\( ?public val value: String,? ?\)""").containsMatchIn(
                text
            ),
            text
        )
        assertTrue("public companion object {" in text, text)
        assertTrue("public val Normal: LightMode = LightMode(\"normal\")" in text, text)
        assertTrue("public val Streaming: LightMode = LightMode(\"streaming\")" in text, text)
        val archetypeText = emitted("LightArchetype")
        assertTrue("public val V3dspace: LightArchetype = LightArchetype(\"3dspace\")" in archetypeText, archetypeText)
        assertTrue(
            "public val ClassicBulb: LightArchetype = LightArchetype(\"classic_bulb\")" in archetypeText,
            archetypeText
        )
    }

    // Catches: free-form objects (`identify: {}`) typed as a generated empty class or `Map<String, String>`, which drops or rejects content.
    @Test
    fun freeFormIsJsonObject() {
        val text = emitted("LightGet")
        assertTrue("import kotlinx.serialization.json.JsonObject" in text, text)
        assertTrue("public val identify: JsonObject? = null" in text, text)
    }
}
