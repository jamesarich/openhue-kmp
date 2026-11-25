package io.openhue.codegen.emit

import io.openhue.codegen.IrBuilder
import io.openhue.codegen.NamingOverrides
import io.openhue.codegen.SpecLoader
import java.nio.file.Path
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class EndpointEmitterTest {
    private fun fragment(name: String): Path = Path.of(javaClass.getResource("/fragments/$name.yaml")!!.toURI())

    // Catches: functions emitted for methods the spec does not define on a path (a `create` or `delete` that can only
    // fail on the bridge), a defined one left out, or a write whose warnings the caller is forced to consume.
    @Test
    fun getPutItemAndGetCollectionYieldListGetUpdate() {
        val ir = IrBuilder(
            SpecLoader.load(fragment("endpoints")),
            NamingOverrides(emptyMap(), mapOf("light" to "lights"))
        ).build()
        val files = EndpointEmitter("io.openhue.kmp.model", "io.openhue.kmp.api").emit(ir)
        val file = files.singleOrNull { it.name == "LightApi" } ?: error("no LightApi in ${files.map { it.name }}")
        // Layout-insensitive: KotlinPoet's line breaks and keyword escaping are not what this test pins.
        val text = file.toString().replace("`", "").replace(Regex("\\s+"), " ")

        val functions = Regex("""fun (\w+)\(""").findAll(text).map { it.groupValues[1] }.toList()
        assertEquals(listOf("list", "get", "update"), functions, text)
        assertTrue("@file:MustUseReturnValues" in text, text)
        assertTrue("public suspend fun list(): List<LightGet>" in text, text)
        assertTrue("public suspend fun get(id: String): LightGet" in text, text)
        assertTrue(
            "@IgnorableReturnValue public suspend fun update(id: String, body: LightPut): HueWriteResult" in text,
            text
        )
    }
}
