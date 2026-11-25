package io.openhue.codegen.emit

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.LIST
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.UNIT
import io.openhue.codegen.EndpointGroup
import io.openhue.codegen.Ir
import io.openhue.codegen.OpKind
import io.openhue.codegen.Operation

internal val MUST_USE_RETURN_VALUES = ClassName("kotlin", "MustUseReturnValues")
internal val IGNORABLE_RETURN_VALUE = ClassName("kotlin", "IgnorableReturnValue")
private val HTTP_METHOD = ClassName("io.ktor.http", "HttpMethod")
private val ENCODE_PATH_PART = MemberName("io.ktor.http", "encodeURLPathPart", isExtension = true)

/**
 * Emits one `<Rtype>Api` class per endpoint group, with exactly the operations the spec defines on its paths, and
 * `GeneratedHueClient` exposing each group as a property. The root `/clip/v2/resource` lists [HueResource]s.
 */
class EndpointEmitter(
    val modelPackage: String,
    val apiPackage: String,
    val runtimePackage: String = "io.openhue.kmp",
) {
    private val hueHttp = ClassName(runtimePackage, "HueHttp")
    private val writeResult = ClassName(runtimePackage, "HueWriteResult")
    private val hueResource = ClassName(modelPackage, HUE_RESOURCE)
    private val hueResourceSerializer = ClassName(modelPackage, HUE_RESOURCE_SERIALIZER)

    fun emit(ir: Ir): List<FileSpec> = ir.endpoints.map(::emitGroup) + emitClient(ir.endpoints)

    private fun emitGroup(group: EndpointGroup): FileSpec {
        val spec = TypeSpec.classBuilder(group.className)
            .addModifiers(KModifier.PUBLIC)
            .primaryConstructor(
                FunSpec.constructorBuilder().addModifiers(KModifier.INTERNAL).addParameter("http", hueHttp).build()
            )
            .addProperty(PropertySpec.builder("http", hueHttp, KModifier.PRIVATE).initializer("http").build())
            .addKdoc("Operations on `%L`.", group.operations.first().path.removeSuffix("/{id}"))
        group.operations.forEach { spec.addFunction(function(it)) }
        return file(apiPackage, group.className).addAnnotation(MUST_USE_RETURN_VALUES).addType(spec.build()).build()
    }

    private fun function(op: Operation): FunSpec {
        val method = when (op.kind) {
            OpKind.LIST, OpKind.GET -> "GET"
            OpKind.CREATE -> "POST"
            OpKind.UPDATE -> "PUT"
            OpKind.DELETE -> "DELETE"
        }
        val name = op.kind.name.lowercase()
        val fn =
            FunSpec.builder(name).addModifiers(KModifier.PUBLIC, KModifier.SUSPEND).addKdoc("`%L %L`", method, op.path)
        val isItem = op.kind == OpKind.GET || op.kind == OpKind.UPDATE || op.kind == OpKind.DELETE
        val prefix = if (isItem) {
            require(op.path.endsWith("/{id}")) { "${op.path}: item path without a trailing {id}" }
            fn.addParameter("id", STRING)
            op.path.removeSuffix("{id}")
        } else {
            op.path
        }

        fun body(): ClassName =
            ClassName(modelPackage, op.bodyModel ?: error("${op.path}: $method without a request body"))

        fun item(): ClassName =
            ClassName(modelPackage, op.itemModel ?: error("${op.path}: $method without a data item model"))
        when (op.kind) {
            OpKind.LIST -> if (op.path == ROOT_PATH) {
                fn.returns(LIST.parameterizedBy(hueResource))
                    .addStatement("return http.list(%S, %T)", prefix, hueResourceSerializer)
            } else {
                fn.returns(LIST.parameterizedBy(item()))
                    .addStatement("return http.list(%S, %T.serializer())", prefix, item())
            }

            OpKind.GET -> fn.returns(item())
                .addStatement("return http.single(%S + id.%M(), %T.serializer())", prefix, ENCODE_PATH_PART, item())

            OpKind.CREATE -> fn.addParameter("body", body()).returns(writeResult).addAnnotation(IGNORABLE_RETURN_VALUE)
                .addStatement("return http.write(%T.Post, %S, body, %T.serializer())", HTTP_METHOD, prefix, body())

            OpKind.UPDATE -> fn.addParameter("body", body()).returns(writeResult).addAnnotation(IGNORABLE_RETURN_VALUE)
                .addStatement(
                    "return http.write(%T.Put, %S + id.%M(), body, %T.serializer())",
                    HTTP_METHOD,
                    prefix,
                    ENCODE_PATH_PART,
                    body()
                )

            OpKind.DELETE -> fn.returns(writeResult).addAnnotation(IGNORABLE_RETURN_VALUE)
                .addStatement(
                    "return http.write<%T>(%T.Delete, %S + id.%M(), null, null)",
                    UNIT,
                    HTTP_METHOD,
                    prefix,
                    ENCODE_PATH_PART
                )
        }
        return fn.build()
    }

    private fun emitClient(groups: List<EndpointGroup>): FileSpec {
        val spec = TypeSpec.classBuilder(GENERATED_CLIENT)
            .addModifiers(KModifier.PUBLIC, KModifier.ABSTRACT)
            .addKdoc("Every CLIP v2 endpoint group in the spec, one property each.")
            .primaryConstructor(
                FunSpec.constructorBuilder().addModifiers(KModifier.INTERNAL).addParameter("http", hueHttp).build()
            )
            .addProperty(PropertySpec.builder("http", hueHttp, KModifier.INTERNAL).initializer("http").build())
        for (group in groups) {
            val api = ClassName(apiPackage, group.className)
            spec.addProperty(
                PropertySpec.builder(group.property, api, KModifier.PUBLIC)
                    .initializer("%T(http)", api)
                    .addKdoc("`%L`", group.operations.first().path.removeSuffix("/{id}"))
                    .build(),
            )
        }
        val resourceTypes = ClassName(apiPackage, ResourceTypesEmitter.NAME)
        spec.addProperty(
            PropertySpec.builder("resourceTypes", resourceTypes, KModifier.PUBLIC)
                .initializer("%T(http)", resourceTypes)
                .addKdoc("Every resource type, addressed by its `type` string.")
                .build(),
        )
        return file(apiPackage, GENERATED_CLIENT).addType(spec.build()).build()
    }

    private companion object {
        const val ROOT_PATH = "/clip/v2/resource"
        const val GENERATED_CLIENT = "GeneratedHueClient"
    }
}
