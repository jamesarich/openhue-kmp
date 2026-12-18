package io.openhue.codegen

import io.swagger.v3.oas.models.OpenAPI
import io.swagger.v3.oas.models.Operation as SpecOperation
import io.swagger.v3.oas.models.media.Schema

/**
 * Turns the spec into an [Ir]. Inline shapes are named `<owner stem><Property>`; a name is claimed once, and a
 * second claim is an error unless it is a Get/Put/Post twin (shared when equal, role-suffixed otherwise).
 */
class IrBuilder(private val spec: OpenAPI, private val overrides: NamingOverrides) {
    private val schemas: Map<String, Schema<*>> = spec.components?.schemas.orEmpty()
    private val models = mutableListOf<ModelDef>()
    private val enums = mutableListOf<EnumDef>()
    private val claims = HashMap<String, Claim>()
    private val componentNames = HashMap<String, String>()
    private val freeFormUsed = HashSet<String>()

    private sealed interface Shape
    private data class ObjectShape(val properties: Map<String, TypeRef>) : Shape
    private data class EnumShape(val values: List<String>) : Shape

    /** [role] and [shape] are null for components, which never share a name. */
    private class Claim(val source: String, val role: Role?, val shape: Shape?)

    /** Where an inline shape sits: [path] is its override key (`LightGet.dynamics`), [stem] the owner's naming stem. */
    private class Site(val path: String, val stem: String, val property: String, val role: Role)

    private enum class Kind { MODEL, ENUM, PRIMITIVE, FREE_FORM, ARRAY, ANY }

    fun build(): Ir {
        val emitted = schemas.keys.filter { it !in ENVELOPE && it != EVENT }
        for (key in emitted) {
            when (kindOf(schemas.getValue(key))) {
                Kind.MODEL, Kind.ENUM -> {
                    val name = name(key, key)
                    claim(name, Claim(key, null, null))
                    componentNames[key] = name
                }

                else -> Unit
            }
        }
        val ordered = emitted.sortedBy { ROLE_ORDER.indexOf(roleOf(it)) }
        for (key in ordered) {
            val schema = schemas.getValue(key)
            when (kindOf(schema)) {
                Kind.MODEL -> models += componentModel(key, schema)
                Kind.ENUM -> enums += EnumDef(componentNames.getValue(key), enumValues(schema), schema.description)
                else -> Unit
            }
        }
        // Event itself is not emitted, but resolving its inline `type` registers that enum.
        schemas[EVENT]?.properties?.get("type")
            ?.let { val _ = typeOf(it, Site("$EVENT.type", EVENT, "type", Role.OTHER)) }
        val unused = overrides.freeForm.keys - freeFormUsed
        check(unused.isEmpty()) {
            "freeForm entries in codegen/naming-overrides.yaml match no property: ${
                unused.sorted().joinToString()
            }"
        }
        val endpoints = endpoints()
        val resources = endpoints.flatMap { (rtype, group) ->
            group.operations.filter { rtype != ROOT && it.kind == OpKind.LIST }.map {
                ResourceBinding(rtype, it.itemModel ?: error("${it.path}: no data item model"))
            }
        }
        return Ir(models.toList(), enums.toList(), resources, endpoints.map { it.second })
    }

    private fun name(key: String, derived: String): String = with(overrides) { nameFor(key, derived) }

    private fun claim(name: String, claim: Claim) {
        claims[name]?.let { throw NameCollisionException(name, listOf(it.source, claim.source)) }
        claims[name] = claim
    }

    private fun componentModel(key: String, schema: Schema<*>): ModelDef {
        val name = componentNames.getValue(key)
        val role = roleOf(key)
        val isResource = derivesFromResource(key)
        val stem = stemOf(name)
        val properties = flatten(schema).map { (json, property) ->
            val identity =
                (isResource && json in RESOURCE_IDENTITY) || (key == RESOURCE_IDENTIFIER && json in REFERENCE_IDENTITY)
            val type = if (isResource && json in RESOURCE_IDENTITY) {
                TypeRef.Primitive(PrimitiveKind.STRING)
            } else {
                typeOf(property, Site("$key.$json", stem, json, role))
            }
            PropertyDef(json, camelCase(json), type, nullable = !identity, doc = property.description)
        }
        return ModelDef(name, role, properties, isResource, schema.description)
    }

    private fun typeOf(schema: Schema<*>, site: Site): TypeRef {
        if (site.path in overrides.freeForm) {
            freeFormUsed += site.path
            val resolved = schema.`$ref`?.let { schemas[refKey(it)] } ?: schema
            return if (kindOf(resolved) == Kind.ARRAY) TypeRef.ListOf(TypeRef.FreeForm) else TypeRef.FreeForm
        }
        (schema.`$ref` ?: soleAllOfRef(schema))?.let { return refType(refKey(it), site) }
        return when (kindOf(schema)) {
            Kind.ENUM -> inlineEnum(schema, site)
            Kind.MODEL -> inlineModel(schema, site)
            Kind.FREE_FORM -> TypeRef.FreeForm
            Kind.ANY -> TypeRef.AnyValue
            Kind.ARRAY -> TypeRef.ListOf(typeOf(schema.items ?: error("${site.path}: array without items"), site))
            Kind.PRIMITIVE -> primitive(schema, site.path)
        }
    }

    /** The target of an `allOf` that wraps exactly one `$ref` and adds nothing, or null. */
    private fun soleAllOfRef(schema: Schema<*>): String? =
        schema.allOf?.singleOrNull()?.`$ref`?.takeIf { schema.properties.isNullOrEmpty() }

    private fun refType(key: String, site: Site): TypeRef {
        val target = schemas[key] ?: error("${site.path}: unknown component $key")
        return when (kindOf(target)) {
            Kind.MODEL -> TypeRef.Model(componentNames[key] ?: error("${site.path}: $key is not emitted"))
            Kind.ENUM -> TypeRef.Enum(componentNames[key] ?: error("${site.path}: $key is not emitted"))
            Kind.FREE_FORM -> TypeRef.FreeForm
            Kind.ANY -> TypeRef.AnyValue
            Kind.ARRAY -> TypeRef.ListOf(
                typeOf(
                    target.items ?: error("$key: array without items"),
                    Site(key, key, "", Role.OTHER)
                )
            )

            Kind.PRIMITIVE -> primitive(target, key)
        }
    }

    private fun inlineModel(schema: Schema<*>, site: Site): TypeRef {
        val base = name(site.path, site.stem + pascalCase(site.property))
        val properties = flatten(schema).map { (json, property) ->
            PropertyDef(
                json,
                camelCase(json),
                typeOf(property, Site("${site.path}.$json", base, json, site.role)),
                true,
                property.description
            )
        }
        val name = claimInline(base, site, ObjectShape(properties.associate { it.jsonName to it.type }))
        if (models.none { it.name == name }) models += ModelDef(name, site.role, properties, false, schema.description)
        return TypeRef.Model(name)
    }

    private fun inlineEnum(schema: Schema<*>, site: Site): TypeRef {
        val values = enumValues(schema)
        val name = claimInline(name(site.path, site.stem + pascalCase(site.property)), site, EnumShape(values))
        if (enums.none { it.name == name }) enums += EnumDef(name, values, schema.description)
        return TypeRef.Enum(name)
    }

    /** Returns the name the shape at [site] is emitted under, sharing or role-suffixing for Get/Put/Post twins. */
    private fun claimInline(base: String, site: Site, shape: Shape): String {
        val claim = Claim(site.path, site.role, shape)
        val existing = claims[base] ?: return base.also { claims[it] = claim }
        if (!isTwin(existing, site.role)) throw NameCollisionException(base, listOf(existing.source, site.path))
        if (existing.shape == shape) return base
        val suffixed = base + site.role.suffix
        val other = claims[suffixed] ?: return suffixed.also { claims[it] = claim }
        if (isTwin(other, site.role) && other.shape == shape) return suffixed
        throw NameCollisionException(suffixed, listOf(other.source, site.path))
    }

    private fun isTwin(existing: Claim, role: Role): Boolean =
        existing.role != null && existing.role != Role.OTHER && role != Role.OTHER && existing.role != role

    private fun primitive(schema: Schema<*>, where: String): TypeRef.Primitive = TypeRef.Primitive(
        when (schema.type) {
            "string" -> PrimitiveKind.STRING
            "boolean" -> PrimitiveKind.BOOLEAN
            "integer" -> if (schema.format == "int64") PrimitiveKind.LONG else PrimitiveKind.INT
            "number" -> PrimitiveKind.DOUBLE
            else -> error("$where: unsupported schema type '${schema.type}'")
        },
    )

    private fun kindOf(schema: Schema<*>): Kind = when {
        !schema.enum.isNullOrEmpty() -> Kind.ENUM
        !schema.properties.isNullOrEmpty() || schema.allOf != null -> Kind.MODEL
        schema.type == "array" -> Kind.ARRAY
        schema.type == "object" || schema.additionalProperties == true -> Kind.FREE_FORM
        // An empty schema (`items: {}`) accepts any JSON value.
        schema.type == null && schema.`$ref` == null && schema.oneOf == null && schema.anyOf == null -> Kind.ANY
        else -> Kind.PRIMITIVE
    }

    private fun enumValues(schema: Schema<*>): List<String> = schema.enum.map { it.toString() }

    /** allOf parts in order, then own properties; a later declaration replaces an earlier one in place. */
    private fun flatten(schema: Schema<*>): Map<String, Schema<*>> {
        val out = LinkedHashMap<String, Schema<*>>()
        schema.allOf?.forEach { part ->
            val resolved = part.`$ref`?.let { schemas[refKey(it)] ?: error("unknown component $it") } ?: part
            out.putAll(flatten(resolved))
        }
        schema.properties?.let { out.putAll(it) }
        return out
    }

    private fun derivesFromResource(key: String): Boolean =
        key in RESOURCE_ROOTS || schemas[key]?.allOf.orEmpty()
            .any { part -> part.`$ref`?.let { derivesFromResource(refKey(it)) } == true }

    private fun refKey(ref: String): String = ref.substringAfterLast('/')

    private fun endpoints(): List<Pair<String, EndpointGroup>> {
        val operations = LinkedHashMap<String, MutableList<Operation>>()
        for ((path, item) in spec.paths.orEmpty()) {
            if (path != PREFIX && !path.startsWith("$PREFIX/")) continue
            val segments = path.removePrefix(PREFIX).split('/').filter { it.isNotEmpty() }
            require(segments.size <= 2) { "$path: unsupported resource path" }
            val rtype = segments.firstOrNull() ?: ROOT
            val isItem = segments.size == 2
            val normalized = if (isItem) "$PREFIX/$rtype/{id}" else path
            val methods = listOf("get" to item.get, "post" to item.post, "put" to item.put, "delete" to item.delete)
            require(item.patch == null && item.head == null && item.options == null && item.trace == null) {
                "$path: unsupported method"
            }
            for ((method, op) in methods) {
                if (op == null) continue
                operations.getOrPut(rtype) { mutableListOf() } += Operation(
                    opKind(path, isItem, method),
                    normalized,
                    bodyModel(path, op),
                    itemModel(op)
                )
            }
        }
        return operations.map { (rtype, ops) ->
            val property = overrides.endpointProperties[rtype] ?: throw MissingEndpointNameException(rtype)
            rtype to EndpointGroup(property, pascalCase(rtype) + "Api", ops)
        }
    }

    private fun opKind(path: String, isItem: Boolean, method: String): OpKind = when (isItem to method) {
        false to "get" -> OpKind.LIST
        false to "post" -> OpKind.CREATE
        true to "get" -> OpKind.GET
        true to "put" -> OpKind.UPDATE
        true to "delete" -> OpKind.DELETE
        else -> error("$path: unsupported ${method.uppercase()}")
    }

    private fun bodyModel(path: String, op: SpecOperation): String? {
        val schema = op.requestBody?.content?.get(JSON)?.schema ?: return null
        val ref = schema.`$ref` ?: error("$path: inline request body; give it a component")
        return componentNames[refKey(ref)] ?: error("$path: body ${refKey(ref)} is not emitted")
    }

    private fun itemModel(op: SpecOperation): String? {
        val schema = op.responses?.get("200")?.content?.get(JSON)?.schema ?: return null
        val ref = flatten(schema)["data"]?.items?.`$ref` ?: return null
        return componentNames[refKey(ref)]
    }

    private companion object {
        const val PREFIX = "/clip/v2/resource"
        const val ROOT = "resource"
        const val JSON = "application/json"
        const val EVENT = "Event"
        const val RESOURCE_IDENTIFIER = "ResourceIdentifier"
        val ROLE_ORDER = listOf(Role.GET, Role.PUT, Role.POST, Role.OTHER)
        val RESOURCE_ROOTS = setOf("Resource", "ResourceOwned")
        val RESOURCE_IDENTITY = setOf("id", "type")
        val REFERENCE_IDENTITY = setOf("rid", "rtype")

        /** Replaced by the hand-written HueResponse and HueError. */
        val ENVELOPE = setOf("response", "Error", "ErrorResponse", "ApiResponse")
    }
}
