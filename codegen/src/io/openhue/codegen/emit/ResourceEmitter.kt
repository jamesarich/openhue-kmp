package io.openhue.codegen.emit

import com.squareup.kotlinpoet.AnnotationSpec
import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.CodeBlock
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.MemberName
import com.squareup.kotlinpoet.ParameterSpec
import com.squareup.kotlinpoet.ParameterizedTypeName.Companion.parameterizedBy
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeSpec
import com.squareup.kotlinpoet.joinToCode
import io.openhue.codegen.Ir
import io.openhue.codegen.PrimitiveKind
import io.openhue.codegen.TypeRef

internal const val HUE_RESOURCE = "HueResource"
internal const val HUE_RESOURCE_SERIALIZER = "HueResourceSerializer"

private val K_SERIALIZER = ClassName("kotlinx.serialization", "KSerializer")
private val DESERIALIZATION_STRATEGY = ClassName("kotlinx.serialization", "DeserializationStrategy")
private val SERIALIZATION_EXCEPTION = ClassName("kotlinx.serialization", "SerializationException")
private val SERIAL_DESCRIPTOR = ClassName("kotlinx.serialization.descriptors", "SerialDescriptor")
private val BUILD_CLASS_DESCRIPTOR = MemberName("kotlinx.serialization.descriptors", "buildClassSerialDescriptor")
private val DECODER = ClassName("kotlinx.serialization.encoding", "Decoder")
private val ENCODER = ClassName("kotlinx.serialization.encoding", "Encoder")
private val JSON_DECODER = ClassName("kotlinx.serialization.json", "JsonDecoder")
private val JSON_ENCODER = ClassName("kotlinx.serialization.json", "JsonEncoder")
private val JSON_PRIMITIVE = ClassName("kotlinx.serialization.json", "JsonPrimitive")

/**
 * Emits `sealed interface HueResource`, implemented by every Get model a `/clip/v2/resource/{rtype}` collection
 * returns, and a serializer keyed on `type` that decodes any other type, or a known type whose JSON does not fit its
 * model, to `HueResource.Unknown` with its JSON intact.
 */
class ResourceEmitter(val modelPackage: String) {
    private val hueResource = ClassName(modelPackage, HUE_RESOURCE)
    private val unknown = hueResource.nestedClass("Unknown")

    /** Returns [modelFiles] with each bound model implementing `HueResource`, plus `HueResource.kt`. */
    fun emit(ir: Ir, modelFiles: List<FileSpec>): List<FileSpec> {
        val rtypesByModel = ir.resources.groupBy({ it.model }, { it.rtype })
        for (model in rtypesByModel.keys) {
            val def = ir.models.singleOrNull { it.name == model } ?: error("resource model $model is not emitted")
            for (identity in IDENTITY) {
                val property = def.properties.singleOrNull { it.jsonName == identity }
                val isString = property?.type == TypeRef.Primitive(PrimitiveKind.STRING)
                check(property != null && !property.nullable && isString) {
                    "resource model $model needs a non-null String '$identity' to implement $HUE_RESOURCE"
                }
            }
        }
        val rewritten = modelFiles.map { if (it.name in rtypesByModel) implementResource(it) else it }
        return rewritten + emitResource(rtypesByModel)
    }

    private fun implementResource(file: FileSpec): FileSpec {
        val type = file.members.filterIsInstance<TypeSpec>().single()
        val builder = type.toBuilder().addSuperinterface(hueResource)
        builder.propertySpecs.replaceAll {
            if (it.name in IDENTITY) it.toBuilder().addModifiers(KModifier.OVERRIDE).build() else it
        }
        val implemented = builder.build()
        return file.toBuilder().apply { members.replaceAll { if (it === type) implemented else it } }.build()
    }

    private fun emitResource(rtypesByModel: Map<String, List<String>>): FileSpec {
        val serializer = ClassName(modelPackage, HUE_RESOURCE_SERIALIZER)
        return file(modelPackage, HUE_RESOURCE)
            .addType(resourceInterface(serializer))
            .addType(serializerObject(serializer, rtypesByModel))
            .build()
    }

    private fun resourceInterface(serializer: ClassName): TypeSpec = TypeSpec.interfaceBuilder(hueResource)
        .addModifiers(KModifier.PUBLIC, KModifier.SEALED)
        .addAnnotation(AnnotationSpec.builder(SERIALIZABLE).addMember("with = %T::class", serializer).build())
        .addKdoc(
            "A CLIP v2 resource of any type, as listed by `/clip/v2/resource` and carried in events. Known types " +
                "decode to their Get model, chosen by `type`; any other type decodes to [Unknown], and so does a " +
                "known type whose JSON does not fit its model, so one odd resource never fails a whole list or " +
                "event batch.",
        )
        .addProperty(PropertySpec.builder("id", STRING, KModifier.PUBLIC).build())
        .addProperty(PropertySpec.builder("type", STRING, KModifier.PUBLIC).build())
        .addType(unknownType())
        .build()

    private fun unknownType(): TypeSpec = TypeSpec.classBuilder(unknown)
        .addModifiers(KModifier.PUBLIC, KModifier.DATA)
        .addSuperinterface(hueResource)
        .addKdoc(
            "A resource of a type this spec version does not know, or of a known type whose JSON does not fit " +
                "its Get model. [json] is the whole object as the bridge sent it.",
        )
        .primaryConstructor(
            FunSpec.constructorBuilder()
                .addParameter("id", STRING)
                .addParameter("type", STRING)
                .addParameter("json", JSON_OBJECT)
                .build(),
        )
        .addProperty(PropertySpec.builder("id", STRING, KModifier.OVERRIDE).initializer("id").build())
        .addProperty(PropertySpec.builder("type", STRING, KModifier.OVERRIDE).initializer("type").build())
        .addProperty(PropertySpec.builder("json", JSON_OBJECT, KModifier.PUBLIC).initializer("json").build())
        .build()

    private fun serializerObject(serializer: ClassName, rtypesByModel: Map<String, List<String>>): TypeSpec =
        TypeSpec.objectBuilder(serializer)
            .addModifiers(KModifier.INTERNAL)
            .addSuperinterface(K_SERIALIZER.parameterizedBy(hueResource))
            .addProperty(
                PropertySpec.builder("descriptor", SERIAL_DESCRIPTOR, KModifier.OVERRIDE)
                    .initializer("%M(%S)", BUILD_CLASS_DESCRIPTOR, "$modelPackage.$HUE_RESOURCE")
                    .build(),
            )
            .addFunction(
                FunSpec.builder("deserialize").addModifiers(KModifier.OVERRIDE)
                    .addParameter("decoder", DECODER).returns(hueResource)
                    .addCode(deserializeBody(rtypesByModel)).build(),
            )
            .addFunction(
                FunSpec.builder("serialize").addModifiers(KModifier.OVERRIDE)
                    .addParameter("encoder", ENCODER).addParameter(ParameterSpec("value", hueResource))
                    .addCode(serializeBody(rtypesByModel.keys)).build(),
            )
            .addFunction(
                FunSpec.builder("string").addModifiers(KModifier.PRIVATE)
                    .receiver(JSON_OBJECT).addParameter("key", STRING).returns(STRING.copy(nullable = true))
                    .addStatement("return (get(key) as? %T)?.takeIf { it.isString }?.content", JSON_PRIMITIVE)
                    .build(),
            )
            .build()

    private fun deserializeBody(rtypesByModel: Map<String, List<String>>): CodeBlock {
        val decode = CodeBlock.builder()
            .addStatement(
                "val input = decoder as? %T ?: throw %T(%S)",
                JSON_DECODER, SERIALIZATION_EXCEPTION, "$HUE_RESOURCE can only be decoded from JSON",
            )
            .addStatement(
                "val json = input.decodeJsonElement() as? %T ?: throw %T(%S)",
                JSON_OBJECT, SERIALIZATION_EXCEPTION, "a resource must be a JSON object",
            )
            .addStatement(
                "val type = json.string(%S) ?: throw %T(%S)",
                "type",
                SERIALIZATION_EXCEPTION,
                "a resource needs a string 'type'"
            )
            .beginControlFlow("val known: %T? = when (type)", DESERIALIZATION_STRATEGY.parameterizedBy(hueResource))
        for ((model, rtypes) in rtypesByModel) {
            val labels = rtypes.map { CodeBlock.of("%S", it) }.joinToCode(", ")
            decode.addStatement("%L -> %T.serializer()", labels, ClassName(modelPackage, model))
        }
        return decode.addStatement("else -> null")
            .endControlFlow()
            .beginControlFlow("if (known != null)")
            .beginControlFlow("try")
            .addStatement("return input.json.decodeFromJsonElement(known, json)")
            .nextControlFlow("catch (e: %T)", SERIALIZATION_EXCEPTION)
            .addStatement("// A shape the spec does not describe: kept as Unknown so its siblings still decode.")
            .endControlFlow()
            .endControlFlow()
            .addStatement(
                "return %T(json.string(%S) ?: throw %T(%S), type, json)",
                unknown, "id", SERIALIZATION_EXCEPTION, "a resource needs a string 'id'",
            )
            .build()
    }

    private fun serializeBody(models: Set<String>): CodeBlock {
        val encode = CodeBlock.builder()
            .addStatement(
                "val output = encoder as? %T ?: throw %T(%S)",
                JSON_ENCODER, SERIALIZATION_EXCEPTION, "$HUE_RESOURCE can only be encoded to JSON",
            )
            .beginControlFlow("val element = when (value)")
        for (model in models) {
            val type = ClassName(modelPackage, model)
            encode.addStatement("is %T -> output.json.encodeToJsonElement(%T.serializer(), value)", type, type)
        }
        return encode.addStatement("is %T -> value.json", unknown)
            .endControlFlow()
            .addStatement("output.encodeJsonElement(element)")
            .build()
    }

    private companion object {
        val IDENTITY = setOf("id", "type")
    }
}
