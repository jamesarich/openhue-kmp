package io.openhue.codegen.emit

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.LIST
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.SET
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.UNIT
import com.squareup.kotlinpoet.joinToCode
import io.openhue.codegen.EndpointGroup
import io.openhue.codegen.Ir
import io.openhue.codegen.OpKind
import io.openhue.codegen.Operation

private val HTTP_METHOD = ClassName("io.ktor.http", "HttpMethod")
private val ENCODE_PATH_PART = MemberName("io.ktor.http", "encodeURLPathPart", isExtension = true)
private val STRING_SET = SET.parameterizedBy(STRING)

/**
 * Emits `HueResourceTypes`: every resource type with an endpoint, addressed by its CLIP v2 `type` string, for callers
 * that choose the type at runtime. Writes decode their body strictly through the type's own request model.
 */
class ResourceTypesEmitter(
    private val modelPackage: String,
    private val apiPackage: String,
    runtimePackage: String = "io.openhue.kmp",
) {
    private val hueHttp = ClassName(runtimePackage, "HueHttp")
    private val writeResult = ClassName(runtimePackage, "HueWriteResult")
    private val strictBody = MemberName(runtimePackage, "strictBody")
    private val hueResource = ClassName(modelPackage, HUE_RESOURCE)
    private val hueResourceSerializer = ClassName(modelPackage, HUE_RESOURCE_SERIALIZER)

    fun emit(ir: Ir): FileSpec {
        val typed = ir.endpoints.mapNotNull { group -> rtypeOf(group)?.let { it to group } }.sortedBy { it.first }
        val modelFields = ir.models.associate { model -> model.name to model.properties.map { it.jsonName } }

        fun op(group: EndpointGroup, kind: OpKind): Operation? = group.operations.firstOrNull { it.kind == kind }

        // A request model whose only field is `type` can change nothing, so its type is not offered for update.
        val updates = typed.mapNotNull { (rtype, group) ->
            op(group, OpKind.UPDATE)?.takeIf { modelFields[it.bodyModel].orEmpty().any { field -> field != "type" } }
                ?.let { rtype to it }
        }
        val creates = typed.mapNotNull { (rtype, group) -> op(group, OpKind.CREATE)?.let { rtype to it } }
        val deletes = typed.mapNotNull { (rtype, group) -> op(group, OpKind.DELETE)?.let { rtype to it } }

        val spec = TypeSpec.classBuilder(NAME)
            .addModifiers(KModifier.PUBLIC)
            .addKdoc(
                "Every resource type with an endpoint, by its CLIP v2 `type`, for callers that choose the type at " +
                    "runtime. Writes decode their body strictly through the type's request model: an empty body or " +
                    "a field the spec does not define is an [IllegalArgumentException], as is an operation the type " +
                    "does not support. Values are not range-checked; the bridge reports those.",
            )
            .primaryConstructor(
                FunSpec.constructorBuilder().addModifiers(KModifier.INTERNAL).addParameter("http", hueHttp).build(),
            )
            .addProperty(PropertySpec.builder("http", hueHttp, KModifier.PRIVATE).initializer("http").build())
            .addProperty(typeSet("all", "Every type with an endpoint.", typed.map { it.first }))
            .addProperty(typeSet("updatable", "Types [update] accepts.", updates.map { it.first }))
            .addProperty(typeSet("creatable", "Types [create] accepts.", creates.map { it.first }))
            .addProperty(typeSet("deletable", "Types [delete] accepts.", deletes.map { it.first }))
            .addFunction(read("list", LIST.parameterizedBy(hueResource), withId = false))
            .addFunction(read("get", hueResource, withId = true))
            .addFunction(write("update", updates, withId = true, withBody = true))
            .addFunction(write("create", creates, withId = false, withBody = true))
            .addFunction(write("delete", deletes, withId = true, withBody = false))
            .addFunction(
                FunSpec.builder("unsupported").addModifiers(KModifier.PRIVATE)
                    .addParameter("operation", STRING).addParameter("type", STRING).addParameter("types", STRING_SET)
                    .returns(ClassName("kotlin", "Nothing"))
                    .addStatement(
                        "throw IllegalArgumentException(%P)",
                        "cannot \$operation \"\$type\"; types that support it: \${types.sorted().joinToString()}",
                    )
                    .build(),
            )
        return file(apiPackage, NAME).addType(spec.build()).build()
    }

    private fun rtypeOf(group: EndpointGroup): String? {
        val path = group.operations.first().path.removeSuffix("/{id}")
        return path.removePrefix("$RESOURCE_PATH/").takeIf { path.startsWith("$RESOURCE_PATH/") }
    }

    private fun typeSet(name: String, doc: String, types: List<String>) =
        PropertySpec.builder(name, STRING_SET, KModifier.PUBLIC)
            .initializer(CodeBlock.of("setOf(%L)", types.map { CodeBlock.of("%S", it) }.joinToCode()))
            .addKdoc(doc)
            .build()

    private fun read(name: String, returns: com.squareup.kotlinpoet.TypeName, withId: Boolean): FunSpec {
        val fn = FunSpec.builder(name).addModifiers(KModifier.PUBLIC, KModifier.SUSPEND).addParameter("type", STRING)
        if (withId) fn.addParameter("id", STRING)
        fn.returns(returns).addStatement("if (type !in all) unsupported(%S, type, all)", name)
        val path = if (withId) {
            CodeBlock.of("%S + type + \"/\" + id.%M()", "$RESOURCE_PATH/", ENCODE_PATH_PART)
        } else {
            CodeBlock.of("%S + type", "$RESOURCE_PATH/")
        }
        val call = if (withId) "single" else "list"
        return fn.addStatement("return http.$call(%L, %T)", path, hueResourceSerializer)
            .addKdoc(if (withId) "One resource of [type]." else "Every resource of [type].")
            .build()
    }

    private fun write(name: String, ops: List<Pair<String, Operation>>, withId: Boolean, withBody: Boolean): FunSpec {
        val fn = FunSpec.builder(name).addModifiers(KModifier.PUBLIC, KModifier.SUSPEND).addParameter("type", STRING)
        if (withId) fn.addParameter("id", STRING)
        if (withBody) fn.addParameter("body", JSON_OBJECT)
        val set = when (name) {
            "update" -> "updatable"
            "create" -> "creatable"
            else -> "deletable"
        }
        val body = CodeBlock.builder().beginControlFlow("return when (type)")
        for ((rtype, op) in ops) {
            val path = if (withId) {
                CodeBlock.of("%S + id.%M()", "$RESOURCE_PATH/$rtype/", ENCODE_PATH_PART)
            } else {
                CodeBlock.of("%S", "$RESOURCE_PATH/$rtype")
            }
            val method = when (op.kind) {
                OpKind.CREATE -> "Post"
                OpKind.UPDATE -> "Put"
                else -> "Delete"
            }
            if (withBody) {
                val model = ClassName(modelPackage, op.bodyModel ?: error("${op.path}: $name without a body model"))
                body.addStatement(
                    "%S -> http.write(%T.$method, %L, %M(body, %T.serializer()), %T.serializer())",
                    rtype,
                    HTTP_METHOD,
                    path,
                    strictBody,
                    model,
                    model,
                )
            } else {
                body.addStatement("%S -> http.write<%T>(%T.$method, %L, null, null)", rtype, UNIT, HTTP_METHOD, path)
            }
        }
        body.addStatement("else -> unsupported(%S, type, $set)", name).endControlFlow()
        return fn.returns(writeResult).addAnnotation(IGNORABLE_RETURN_VALUE).addCode(body.build())
            .addKdoc("`%L` on [type]'s endpoint.", HTTP_VERBS.getValue(name))
            .build()
    }

    companion object {
        const val NAME = "HueResourceTypes"
        private const val RESOURCE_PATH = "/clip/v2/resource"
        private val HTTP_VERBS = mapOf("update" to "PUT", "create" to "POST", "delete" to "DELETE")
    }
}
