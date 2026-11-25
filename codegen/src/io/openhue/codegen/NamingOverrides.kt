package io.openhue.codegen

import io.swagger.v3.core.util.Yaml
import java.nio.file.Path
import kotlin.io.path.readText

/**
 * `schemaNames` keys are a component name (`LightDynamics`) or the dotted location of an inline shape
 * (`LightGet.dynamics`); `endpointProperties` keys are the `{rtype}` of each collection path, `resource` for the root.
 * `freeForm` keys are property locations (`BehaviorInstanceGet.dependees`) whose spec type the bridge contradicts;
 * each becomes a `JsonObject` (a `List<JsonObject>` for an array), and the value records what the bridge sends.
 */
data class NamingOverrides(
    val schemaNames: Map<String, String>,
    val endpointProperties: Map<String, String>,
    val freeForm: Map<String, String> = emptyMap(),
) {
    companion object {
        val NONE: NamingOverrides = NamingOverrides(emptyMap(), emptyMap())

        fun load(path: Path): NamingOverrides {
            val root = Yaml.mapper().readTree(path.readText())
            fun section(name: String): Map<String, String> {
                val node = root?.get(name) ?: return emptyMap()
                require(node.isObject) { "$path: '$name' must be a mapping" }
                return node.properties().associate { (key, value) ->
                    require(value.isTextual) { "$path: '$name.$key' must be a string" }
                    key to value.asText()
                }
            }
            return NamingOverrides(section("schemaNames"), section("endpointProperties"), section("freeForm"))
        }
    }
}
