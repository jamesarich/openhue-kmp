package io.openhue.codegen

data class Ir(
    val models: List<ModelDef>,
    val enums: List<EnumDef>,
    val resources: List<ResourceBinding>,
    val endpoints: List<EndpointGroup>,
)

enum class Role { GET, PUT, POST, OTHER }

data class ModelDef(
    val name: String,
    val role: Role,
    val properties: List<PropertyDef>,
    val isResource: Boolean,
    val doc: String?,
)

data class PropertyDef(
    val jsonName: String,
    val kotlinName: String,
    val type: TypeRef,
    val nullable: Boolean,
    val doc: String?,
)

enum class PrimitiveKind { STRING, INT, LONG, DOUBLE, BOOLEAN }

sealed interface TypeRef {
    data class Primitive(val kind: PrimitiveKind) : TypeRef
    data class Model(val name: String) : TypeRef
    data class Enum(val name: String) : TypeRef
    data class ListOf(val item: TypeRef) : TypeRef
    data object FreeForm : TypeRef
    data object AnyValue : TypeRef
}

data class EnumDef(val name: String, val values: List<String>, val doc: String?)

/** `rtype` is the path segment of `/clip/v2/resource/{rtype}`; `model` is the emitted name of its item model. */
data class ResourceBinding(val rtype: String, val model: String)

data class EndpointGroup(val property: String, val className: String, val operations: List<Operation>)

/** `path` always names its parameter `{id}`; `itemModel` is the item type of the response `data` array. */
data class Operation(val kind: OpKind, val path: String, val bodyModel: String?, val itemModel: String?)

enum class OpKind { LIST, GET, CREATE, UPDATE, DELETE }

class NameCollisionException(val name: String, val sources: List<String>) : RuntimeException(
    "Generated name '$name' is claimed by ${sources.joinToString()}. " +
        "Add a schemaNames entry to codegen/naming-overrides.yaml.",
)

class MissingEndpointNameException(val rtype: String) : RuntimeException(
    "No endpointProperties entry for '$rtype' in codegen/naming-overrides.yaml.",
)
