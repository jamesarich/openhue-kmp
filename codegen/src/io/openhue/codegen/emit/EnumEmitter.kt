package io.openhue.codegen.emit

import com.squareup.kotlinpoet.ClassName
import com.squareup.kotlinpoet.FileSpec
import com.squareup.kotlinpoet.FunSpec
import com.squareup.kotlinpoet.KModifier
import com.squareup.kotlinpoet.PropertySpec
import com.squareup.kotlinpoet.STRING
import com.squareup.kotlinpoet.TypeSpec
import io.openhue.codegen.EnumDef

/**
 * Emits an open enum: a `@JvmInline value class` over the wire string, serialized as that bare string, with one
 * companion constant per known value. A value newer than the spec decodes and re-encodes unchanged.
 */
class EnumEmitter(private val modelPackage: String) {
    fun emit(enum: EnumDef): FileSpec {
        val type = ClassName(modelPackage, enum.name)
        val names = enum.values.map { it to constantName(it) }
        names.groupBy { it.second }.values.firstOrNull { it.size > 1 }?.let { clash ->
            error("${enum.name}: values ${clash.map { it.first }} all map to the constant ${clash.first().second}")
        }
        val companion = TypeSpec.companionObjectBuilder().addModifiers(KModifier.PUBLIC)
        for ((wire, name) in names) {
            companion.addProperty(
                PropertySpec.builder(name, type, KModifier.PUBLIC).initializer("%T(%S)", type, wire).build(),
            )
        }
        val spec = TypeSpec.classBuilder(type)
            .addModifiers(KModifier.PUBLIC, KModifier.VALUE)
            .addAnnotation(SERIALIZABLE)
            .addAnnotation(JVM_INLINE)
            .primaryConstructor(FunSpec.constructorBuilder().addParameter("value", STRING).build())
            .addProperty(PropertySpec.builder("value", STRING, KModifier.PUBLIC).initializer("value").build())
            .addType(companion.build())
        enum.doc?.let { spec.addKdoc("%L", kdoc(it)) }
        return file(modelPackage, enum.name).addType(spec.build()).build()
    }

    /** `classic_bulb` -> `ClassicBulb`; a leading digit gets a `V` prefix (`3dspace` -> `V3dspace`). */
    private fun constantName(wire: String): String {
        val words = wire.split(Regex("[^A-Za-z0-9]+")).filter { it.isNotEmpty() }
        require(words.isNotEmpty()) { "enum value '$wire' has no letters or digits to name a constant after" }
        val name = words.joinToString("") { it.replaceFirstChar(Char::uppercaseChar) }
        return if (name.first().isDigit()) "V$name" else name
    }
}
