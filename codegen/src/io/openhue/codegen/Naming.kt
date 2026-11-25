package io.openhue.codegen

/** `color_temperature` -> `ColorTemperature`, `id_v1` -> `IdV1`. */
internal fun pascalCase(wire: String): String =
    wire.split('_', '-', ' ', '.').filter { it.isNotEmpty() }
        .joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }

/** `color_temperature` -> `colorTemperature`, `on` -> `on`. */
internal fun camelCase(wire: String): String = pascalCase(wire).replaceFirstChar(Char::lowercaseChar)

/** The role a component plays, read from its name suffix. */
internal fun roleOf(componentName: String): Role = when {
    componentName.endsWith("Get") -> Role.GET
    componentName.endsWith("Put") -> Role.PUT
    componentName.endsWith("Post") -> Role.POST
    else -> Role.OTHER
}

/** `LightGet` -> `Light`: the stem inline shapes are named from. */
internal fun stemOf(componentName: String): String = when (roleOf(componentName)) {
    Role.GET -> componentName.removeSuffix("Get")
    Role.PUT -> componentName.removeSuffix("Put")
    Role.POST -> componentName.removeSuffix("Post")
    Role.OTHER -> componentName
}

internal val Role.suffix: String
    get() = when (this) {
        Role.GET -> "Get"
        Role.PUT -> "Put"
        Role.POST -> "Post"
        Role.OTHER -> ""
    }

/**
 * The emitted name for the shape at [key] (a component name or `Owner.property` path): the override, else [derived].
 */
context(overrides: NamingOverrides)
internal fun nameFor(key: String, derived: String): String = overrides.schemaNames[key] ?: derived
